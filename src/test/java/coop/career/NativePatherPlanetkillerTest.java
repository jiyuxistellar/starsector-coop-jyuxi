package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.intel.events.LuddicPathHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.rulecmd.HA_CMD;
import com.fs.starfarer.campaign.rules.Memory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NativePatherPlanetkillerTest {
    private SectorAPI previous;
    private SettingsAPI previousSettings;

    @BeforeEach void remember() {
        previous = Global.getSector();
        previousSettings = Global.getSettings();
        Global.setSettings(proxy(SettingsAPI.class, (m, a) -> switch (m) {
            case "getFloat" -> 1f;
            case "getInt" -> 25;
            case "getBoolean" -> false;
            default -> null;
        }));
    }
    @AfterEach void restore() {
        Global.setSector(previous);
        Global.setSettings(previousSettings);
    }

    @Test void onlyTheDeliveredOriginalOwnerMayObtainAndConfirmTheStockAgreement() {
        var f = new Fixture();
        var handoff = f.handoff();
        assertNotNull(handoff);
        assertFalse(f.host.prove("A", handoff));
        for (String other : List.of("B", "C", "D")) assertFalse(f.host.authorize(other, f.fleet, handoff));
        assertFalse(f.host.authorize("A", f.fleet, handoff));
        f.transfers.acknowledge("A", f.award.id(), "APPLIED");
        f.position.x = 1500f;
        assertFalse(f.host.authorize("A", f.fleet, handoff));
        f.position.x = 0f;
        assertFalse(f.host.authorize("A", f.fleet,
                new NativePatherPlanetkiller.Handoff(f.award.id(), "wrong-market", handoff.role())));
        assertTrue(f.host.authorize("A", f.fleet, handoff));
        assertFalse(f.host.prove("B", handoff));
        assertFalse(f.host.prove("A", new NativePatherPlanetkiller.Handoff(f.award.id(), handoff.target(), Ranks.POST_BASE_COMMANDER)));
        assertFalse(f.host.prove("A", handoff));
        var resumed = new NativePatherPlanetkiller(f.sector, new CareerTransfers(f.data, "S"), "S");
        assertFalse(HA_CMD.playerHasPatherAgreement());
        f.raidInBattle = true;
        resumed.advance();
        assertTrue(f.raidAborts.isEmpty());
        assertFalse(HA_CMD.playerHasPatherAgreement());
        f.raidInBattle = false;
        resumed.advance();
        assertEquals(1, f.raidAborts.size());
        assertFalse(f.raidAborts.get(0));
        assertTrue(HA_CMD.playerHasPatherAgreement());
        assertTrue(HA_CMD.playerPatherAgreementIsPermanent());
        assertTrue(resumed.prove("A", handoff));
        assertFalse(resumed.authorize("A", f.fleet, handoff));
        resumed.advance();
        assertEquals(1, f.raidAborts.size());
    }

    @Test void invalidOrAmbiguousCommOfficerCannotAuthorizeTheNativeContact() {
        var f = new Fixture();
        f.transfers.acknowledge("A", f.award.id(), "APPLIED");
        var handoff = f.handoff();
        f.hidden = true;
        assertNull(f.handoff());
        assertFalse(f.host.authorize("A", f.fleet, handoff));
        f.hidden = false;
        f.ambiguous = true;
        assertFalse(f.host.authorize("A", f.fleet, handoff));
        f.ambiguous = false;
        assertTrue(f.host.authorize("A", f.fleet, handoff));
    }

    @Test void interruptedNativeStandDownDoesNotGrantAgreementBeforeTheOriginalRaidCanFinish() {
        var f = new Fixture();
        var handoff = f.handoff();
        f.transfers.acknowledge("A", f.award.id(), "APPLIED");
        assertTrue(f.host.authorize("A", f.fleet, handoff));
        assertFalse(f.host.prove("A", handoff));
        f.failNextStandDown = true;
        f.host.advance();
        assertFalse(HA_CMD.playerHasPatherAgreement());
        assertFalse(HA_CMD.playerPatherAgreementIsPermanent());
        assertTrue(f.raidAborts.isEmpty());

        var reopened = new NativePatherPlanetkiller(f.sector, new CareerTransfers(f.data, "S"), "S");
        f.raidInBattle = true;
        assertFalse(reopened.prove("A", handoff));
        assertFalse(HA_CMD.playerHasPatherAgreement());
        assertTrue(f.raidAborts.isEmpty());
        f.raidInBattle = false;
        assertFalse(reopened.prove("B", handoff));
        assertTrue(reopened.prove("A", handoff));
        assertTrue(reopened.prove("A", handoff));
        assertTrue(HA_CMD.playerPatherAgreementIsPermanent());
        assertEquals(List.of(false), f.raidAborts);
    }

    private static final class Fixture {
        final Map<String, Object> data = new LinkedHashMap<>();
        final CareerTransfers transfers = new CareerTransfers(data, "S");
        final CareerTransfers.Effect award = new CareerTransfers.Effect("personal.original", "A", "SPECIAL", Items.PLANETKILLER, "", 1);
        final Memory global = new Memory();
        final Memory player = new Memory();
        final Vector2f position = new Vector2f();
        final List<Boolean> raidAborts = new ArrayList<>();
        final SectorAPI sector;
        final NativePatherPlanetkiller host;
        final CampaignFleetAPI fleet;
        final SectorEntityToken target;
        final PersonAPI commander;
        boolean hidden, ambiguous, raidInBattle, failNextStandDown;

        Fixture() {
            var location = proxy(LocationAPI.class, (m, a) -> null);
            var faction = proxy(FactionAPI.class, (m, a) -> "getId".equals(m) ? Factions.LUDDIC_PATH : null);
            var marketRef = new MarketAPI[1];
            var targetRef = new SectorEntityToken[1];
            var personMemory = new Memory();
            commander = proxy(PersonAPI.class, (m, a) -> switch (m) {
                case "getMarket" -> marketRef[0];
                case "getFaction" -> faction;
                case "getPostId" -> Ranks.POST_OUTPOST_COMMANDER;
                case "getMemoryWithoutUpdate" -> personMemory;
                default -> null;
            });
            var entry = proxy(CommDirectoryEntryAPI.class, (m, a) -> switch (m) {
                case "getEntryData" -> commander;
                case "isHidden" -> hidden;
                default -> null;
            });
            var comms = proxy(CommDirectoryAPI.class, (m, a) -> switch (m) {
                case "getEntryForPerson" -> a[0] == commander ? entry : null;
                case "getEntriesCopy" -> ambiguous ? List.of(entry, entry) : List.of(entry);
                default -> null;
            });
            marketRef[0] = proxy(MarketAPI.class, (m, a) -> switch (m) {
                case "getId" -> "path-market";
                case "isInEconomy" -> true;
                case "getPrimaryEntity" -> targetRef[0];
                case "getCommDirectory" -> comms;
                default -> null;
            });
            target = proxy(SectorEntityToken.class, (m, a) -> switch (m) {
                case "getId" -> "path-market-target";
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "getRadius" -> 100f;
                case "getMarket" -> marketRef[0];
                default -> null;
            });
            targetRef[0] = target;
            fleet = proxy(CampaignFleetAPI.class, (m, a) -> switch (m) {
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> position;
                case "getRadius" -> 100f;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (m, a) -> m.equals("getMarket") && "path-market".equals(a[0]) ? marketRef[0] : null);
            var intel = proxy(IntelManagerAPI.class, (m, a) -> m.equals("getIntel") ? List.of() : null);
            sector = proxy(SectorAPI.class, (m, a) -> switch (m) {
                case "getPersistentData" -> data;
                case "getMemoryWithoutUpdate" -> global;
                case "getPlayerMemoryWithoutUpdate" -> player;
                case "getEconomy" -> economy;
                case "getEntityById" -> "path-market-target".equals(a[0]) ? target : null;
                case "getIntelManager" -> intel;
                default -> null;
            });
            Global.setSector(sector);
            var battle = proxy(BattleAPI.class, (m, a) -> null);
            var raidingFleet = proxy(CampaignFleetAPI.class, (m, a) -> "getBattle".equals(m) && raidInBattle ? battle : null);
            global.set(LuddicPathHostileActivityFactor.ATTACK_KEY, new GenericRaidFGI(null) {
                @Override public List<CampaignFleetAPI> getFleets() { return List.of(raidingFleet); }
                @Override public void finish(boolean abort) {
                    if (failNextStandDown) {
                        failNextStandDown = false;
                        throw new IllegalStateException("native raid stand-down interrupted");
                    }
                    raidAborts.add(abort);
                }
            });
            transfers.queue(award);
            host = new NativePatherPlanetkiller(sector, transfers, "S");
        }

        NativePatherPlanetkiller.Handoff handoff() {
            return NativePatherPlanetkiller.contact(sector, award.id(), target, commander);
        }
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
