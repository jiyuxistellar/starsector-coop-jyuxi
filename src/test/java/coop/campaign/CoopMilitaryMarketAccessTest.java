package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.submarkets.MilitarySubmarketPlugin;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ProxyDefaults;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class CoopMilitaryMarketAccessTest {
    private final SectorAPI priorSector = Global.getSector();
    private final SettingsAPI priorSettings = Global.getSettings();

    @AfterEach
    void restoreGlobals() {
        Global.setSector(priorSector);
        Global.setSettings(priorSettings);
    }

    @Test
    void stockAndHostTransactionsUseTheAuthenticatedBuyersOwnCommission() {
        var f = new Fixture();
        var inventory = new CoopMarketInventory(f.session, new CoopMarketIds(), null, () -> false, null, getClass());
        var canonical = List.of(
                new CoopMarketSync.StockItem(CoopMarketSync.ItemKind.WEAPON, "restricted", 2, 0),
                new CoopMarketSync.StockItem(CoopMarketSync.ItemKind.WEAPON, "ordinary", 2, 0));
        var a = CoopMilitaryMarketAccess.forActor(f.sector, f.shop, "A");
        var b = CoopMilitaryMarketAccess.forActor(f.sector, f.shop, "B");
        assertNotNull(a);
        assertNotNull(b);
        assertEquals(canonical, a.visibleStock(canonical, "host", inventory));
        assertEquals(List.of(canonical.get(1)), b.visibleStock(canonical, "host", inventory));

        f.trade("B", "A", "restricted", 1, 15);
        f.trade("B", "B", "restricted", 1, 16);
        f.trade("C", "C", "restricted", 1, 17);
        assertEquals(2, f.restricted);
        f.trade("A", "A", "restricted", 3, 18);
        assertEquals(2, f.restricted, "buying more than native stock must be rejected");
        f.trade("A", "A", "restricted", 1, 19);
        f.trade("A", "A", "restricted", 1, 19);
        assertEquals(1, f.restricted, "replayed native report cannot debit stock twice");
        f.trade("B", "B", "ordinary", 1, 20);
        assertEquals(1, f.ordinary, "vanilla low tier does not require a commission");

        f.commissions.remove("A");
        f.trade("A", "A", "restricted", 1, 21);
        assertEquals(1, f.restricted, "now the former commission cannot authorize the resale screen's pending report");
    }

    @Test
    void favorableStandingIsStillTheNativeShopFloor() {
        var f = new Fixture();
        f.standing = RepLevel.NEUTRAL;
        assertNull(CoopMilitaryMarketAccess.forActor(f.sector, f.shop, "A"));
        f.standing = RepLevel.FAVORABLE;
        assertNotNull(CoopMilitaryMarketAccess.forActor(f.sector, f.shop, "A"));
        f.trade("A", "A", "restricted", 1, 40);
        assertEquals(2, f.restricted, "having commissioned access never waives the native item standing");
    }

    private static final class Fixture {
        final Map<String, Object> save = new LinkedHashMap<>();
        final Map<String, String> commissions = new HashMap<>();
        final CoopSessionState session = new CoopSessionState();
        final SubmarketAPI shop;
        final SectorAPI sector;
        final CoopCampaignReplicator campaign;
        RepLevel standing = RepLevel.COOPERATIVE;
        int restricted = 2;
        int ordinary = 2;

        Fixture() {
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> null));
            save.put("coop.career.commissions.v1", commissions);
            commissions.put("A", CoopNexCommandLedger.json(Map.of("faction", "navy")));
            commissions.put("C", CoopNexCommandLedger.json(Map.of("faction", "other")));

            var faction = proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getId" -> "navy";
                case "getRelationshipLevel" -> standing;
                case "getCustomBoolean" -> true;
                default -> null;
            });
            var player = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? Factions.PLAYER : null);
            var gun = weapon("restricted", 2);
            var tool = weapon("ordinary", 0);
            var cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
                case "getStacksCopy" -> List.of(stack(gun, restricted), stack(tool, ordinary));
                case "removeWeapons" -> {
                    if ("restricted".equals(args[0])) restricted -= (int) args[1];
                    else ordinary -= (int) args[1];
                    yield null;
                }
                default -> null;
            });
            var policy = new MilitarySubmarketPlugin();
            MarketAPI[] marketRef = {null};
            shop = proxy(SubmarketAPI.class, (method, args) -> switch (method) {
                case "getMarket" -> marketRef[0];
                case "getFaction" -> faction;
                case "getSpecId" -> Submarkets.GENERIC_MILITARY;
                case "getPlugin" -> policy;
                case "getCargoNullOk", "getCargo" -> cargo;
                default -> null;
            });
            marketRef[0] = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId" -> "station";
                case "getFaction" -> faction;
                case "hasSubmarket" -> Submarkets.GENERIC_MILITARY.equals(args[0]);
                case "getSubmarket" -> shop;
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (method, args) -> method.equals("getMarket") ? marketRef[0] : null);
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getFaction", "getPlayerFaction" -> player;
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                default -> null;
            });
            Global.setSector(sector);
            session.startHost("Host");
            session.adoptLocalPlayerId("host");
            for (String guest : List.of("A", "B", "C")) {
                session.hostAcceptGuest(new CoopPlayerInfo(guest, guest), 3);
                session.hostAcceptHandshakeForPeer(guest);
                session.recordHostSeedLockOfferForPeer(guest, 1, "seed", "fingerprint");
                assertTrue(session.confirmPeerSeedLock(guest));
            }
            campaign = new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.HOST), session, () -> 50L);
        }

        void trade(String sender, String acting, String id, int quantity, long seq) {
            campaign.handle(CoopMessages.marketTxn(session.sessionId(), seq, 0,
                    "station", Submarkets.GENERIC_MILITARY, "WEAPON", id, quantity, 0f, acting).withSenderId(sender));
        }

        private static WeaponSpecAPI weapon(String id, int tier) {
            return proxy(WeaponSpecAPI.class, (method, args) -> switch (method) {
                case "getWeaponId" -> id;
                case "getTier" -> tier;
                default -> null;
            });
        }

        private static CargoStackAPI stack(WeaponSpecAPI weapon, int amount) {
            return proxy(CargoStackAPI.class, (method, args) -> switch (method) {
                case "isWeaponStack" -> true;
                case "getWeaponSpecIfWeapon" -> weapon;
                case "getSize" -> (float) amount;
                default -> null;
            });
        }
    }

    private static <T> T proxy(Class<T> type, BiFunction<String, Object[], Object> answers) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (proxy, method, args) -> {
            Object answer = answers.apply(method.getName(), args);
            return answer == null ? ProxyDefaults.defaultValue(method.getReturnType()) : answer;
        }));
    }
}
