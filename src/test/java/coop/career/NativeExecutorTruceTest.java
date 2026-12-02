package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.awt.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NativeExecutorTruceTest {
    private static final String TRUCE_FLAG = MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE + "_pk";
    private SectorAPI previous;
    private SettingsAPI previousSettings;

    @BeforeEach void remember() {
        previous = Global.getSector();
        previousSettings = Global.getSettings();
        Global.setSettings(proxy(SettingsAPI.class, (m, a) -> switch (m) {
            case "getFloat" -> 1f;
            case "getColor" -> Color.WHITE;
            case "getInt" -> 1;
            case "getBoolean", "isDevMode" -> false;
            default -> null;
        }));
    }
    @AfterEach void restore() {
        Global.setSector(previous);
        Global.setSettings(previousSettings);
    }

    @Test void stockRangeAndRemainingDurationApplyOnlyOnceOnTheCanonicalHostAfterTheHold() {
        var f = new Fixture();
        assertFalse(f.truce.allowed("A", f.owner, f.agreement));
        f.transfers.acknowledge("A", f.effect.id(), "APPLIED");
        for (String other : List.of("B", "C", "D")) assertFalse(f.truce.allowed(other, f.owner, f.agreement));
        f.ownerPosition.x = 400f;
        assertFalse(f.truce.allowed("A", f.owner, f.agreement));
        f.ownerPosition.x = 0f;
        assertTrue(f.truce.allowed("A", f.owner, f.agreement));
        assertFalse(f.truce.confirm("A", new NativeExecutorTruce.Proof(f.agreement, 20L)));
        assertFalse(f.truce.confirm("A", new NativeExecutorTruce.Proof(f.agreement, 0L)));
        var proof = new NativeExecutorTruce.Proof(f.agreement, 3L);
        f.time = 4L;
        assertFalse(f.truce.confirm("B", proof));
        assertFalse(f.truce.confirm("A", proof));
        var reloaded = new NativeExecutorTruce(f.sector, new CareerTransfers(f.saved, "host"), "host");
        f.held = f.battle;
        reloaded.advance();
        assertFalse(f.nearMemory.api.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
        assertFalse(reloaded.confirm("A", proof));
        f.held = null;
        f.nearPosition.x = 20_001f;
        f.tooFarPosition.x = 19_999f;
        f.time = 5L;
        reloaded.advance();
        assertTrue(f.nearMemory.api.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
        assertEquals(6f, f.nearMemory.api.getExpire(TRUCE_FLAG));
        assertFalse(f.tooFarMemory.api.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
        assertFalse(f.otherFactionMemory.api.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
        assertTrue(reloaded.confirm("A", proof));
        f.time = 6L;
        reloaded.advance();
        assertEquals(6f, f.nearMemory.api.getExpire(TRUCE_FLAG));
    }

    @Test void overdueNativeNegotiationCannotRenewTheTruceAfterReconnecting() {
        var f = new Fixture();
        f.transfers.acknowledge("A", f.effect.id(), "APPLIED");
        assertTrue(f.truce.allowed("A", f.owner, f.agreement));
        var proof = new NativeExecutorTruce.Proof(f.agreement, f.time);
        f.time = 10L;
        assertTrue(f.truce.confirm("A", proof));
        f.truce.advance();
        assertFalse(f.nearMemory.api.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
        assertTrue(f.truce.confirm("A", proof));
    }

    private static final class Fixture {
        final Map<String, Object> saved = new LinkedHashMap<>();
        final CareerTransfers transfers = new CareerTransfers(saved, "host");
        final CareerTransfers.Effect effect = new CareerTransfers.Effect("personal.original", "A", "SPECIAL", Items.PLANETKILLER, "", 1);
        final NativeExecutorTruce.Agreement agreement =
                new NativeExecutorTruce.Agreement(effect.id(), "diktat-target", Ranks.POST_OUTPOST_COMMANDER, true);
        final List<CampaignFleetAPI> fleets = new ArrayList<>();
        final Vector2f ownerPosition = new Vector2f();
        final Vector2f nearPosition = new Vector2f(19_999f, 0f);
        final Vector2f tooFarPosition = new Vector2f(20_001f, 0f);
        final FlagMemory nearMemory = new FlagMemory(), tooFarMemory = new FlagMemory(), otherFactionMemory = new FlagMemory();
        final BattleAPI battle = proxy(BattleAPI.class, (m, a) -> null);
        final CampaignFleetAPI owner;
        final SectorAPI sector;
        final NativeExecutorTruce truce;
        BattleAPI held;
        long time = 1L;

        Fixture() {
            var location = proxy(LocationAPI.class, (m, a) -> m.equals("getFleets") ? fleets : null);
            var market = new MarketAPI[1];
            var target = proxy(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getId" -> "diktat-target";
                case "getMarket" -> market[0];
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "getRadius" -> 100f;
                default -> null;
            });
            var diktat = faction(Factions.DIKTAT);
            var officer = proxy(PersonAPI.class, (m, a) -> switch (m) {
                case "getId" -> "official";
                case "getFaction" -> diktat;
                case "getMarket" -> market[0];
                case "getPostId" -> Ranks.POST_OUTPOST_COMMANDER;
                default -> null;
            });
            var entry = proxy(CommDirectoryEntryAPI.class, (m, a) -> switch (m) {
                case "getEntryData" -> officer;
                case "isHidden" -> false;
                default -> null;
            });
            var comms = proxy(CommDirectoryAPI.class, (m, a) -> switch (m) {
                case "getEntryForPerson" -> a[0] == officer ? entry : null;
                case "getEntriesCopy" -> List.of(entry);
                default -> null;
            });
            market[0] = proxy(MarketAPI.class, (m, a) -> switch (m) {
                case "getId" -> "diktat-market";
                case "isInEconomy" -> true;
                case "getPrimaryEntity" -> target;
                case "getCommDirectory" -> comms;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (m, a) -> "getMarket".equals(m) && "diktat-market".equals(a[0]) ? market[0] : null);
            var clock = proxy(CampaignClockAPI.class, (m, a) -> switch (m) {
                case "getTimestamp" -> time;
                case "getElapsedDaysSince" -> (float) (time - (Long) a[0]);
                default -> null;
            });
            owner = proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> ownerPosition;
                case "getRadius" -> 100f;
                default -> null;
            });
            sector = proxy(SectorAPI.class, (m, a) -> switch (m) {
                case "getPersistentData" -> saved;
                case "getClock" -> clock;
                case "getEconomy" -> economy;
                case "getEntityById" -> "diktat-target".equals(a[0]) ? target
                        : fleets.stream().filter(fleet -> fleet.getId().equals(a[0])).findFirst().orElse(null);
                default -> null;
            });
            Global.setSector(sector);
            fleets.add(fleet(diktat, nearMemory, "near", nearPosition));
            fleets.add(fleet(diktat, tooFarMemory, "far", tooFarPosition));
            fleets.add(fleet(faction(Factions.HEGEMONY), otherFactionMemory, "other", new Vector2f(500f, 0f)));
            transfers.queue(effect);
            truce = new NativeExecutorTruce(sector, transfers, "host");
        }

        private CampaignFleetAPI fleet(FactionAPI faction, FlagMemory memory, String id, Vector2f position) {
            return proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "getFaction" -> faction;
                case "getId" -> id;
                case "getLocation" -> position;
                case "getBattle" -> memory == nearMemory ? held : null;
                case "getMemoryWithoutUpdate" -> memory.api;
                case "isAlive" -> true;
                default -> null;
            });
        }

        private static FactionAPI faction(String id) {
            return proxy(FactionAPI.class, (m, a) -> m.equals("getId") ? id : null);
        }
    }

    private static final class FlagMemory {
        final Map<String, Object> values = new LinkedHashMap<>();
        final Map<String, Float> ttl = new LinkedHashMap<>();
        final MemoryAPI api = proxy(MemoryAPI.class, (m, a) -> switch (m) {
            case "get" -> values.get(a[0]);
            case "getBoolean" -> Boolean.TRUE.equals(values.get(a[0]));
            case "contains" -> values.containsKey(a[0]);
            case "getExpire" -> ttl.getOrDefault(a[0], -1f);
            case "set" -> {
                values.put((String) a[0], a[1]);
                if (a.length > 2) ttl.put((String) a[0], (Float) a[2]);
                yield null;
            }
            case "expire" -> { ttl.put((String) a[0], (Float) a[1]); yield null; }
            case "unset" -> { values.remove(a[0]); ttl.remove(a[0]); yield null; }
            default -> null;
        });
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> result) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) ->
                switch (method.getName()) {
                    case "equals" -> self == args[0];
                    case "hashCode" -> System.identityHashCode(self);
                    default -> result.apply(method.getName(), args);
                }));
    }
}
