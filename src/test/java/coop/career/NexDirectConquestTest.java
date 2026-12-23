package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import coop.career.fixtures.CareerEngineFixture;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.intel.groundbattle.GroundBattleIntel;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.proxy;
import static coop.testing.ApiProxies.memory;
import static org.junit.jupiter.api.Assertions.*;

class NexDirectConquestTest {
    @Test void marketConfirmationKeepsOneMusterOrderAcrossReconnectAndStillAcceptsOnlyItsOwnersReceipt() throws Exception {
        var beforeSector = Global.getSector();
        var beforeSettings = Global.getSettings();
        try {
            var config = new JSONObject().put("builtInFactions", new JSONArray())
                    .put("industries",new JSONObject()).put("conditions",new JSONObject()).put("abilities",new JSONObject())
                    .put("unitTypes",new JSONObject()).put("plugins",new JSONObject()).put("natoAlphabet",new JSONArray());
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
                case "getMergedJSONForMod" -> config;
                case "getMergedSpreadsheetDataForMod" -> new JSONArray();
                case "getFloat" -> 3f;
                case "getColor" -> java.awt.Color.WHITE;
                default -> null;
            }));
            var save = new HashMap<String, Object>();
            var engine = CareerEngineFixture.sector(save, new ArrayList<>());
            var location = proxy(LocationAPI.class, (method, args) -> null);
            var site = proxy(SectorEntityToken.class, (method, args) -> switch (method) {
                case "getId" -> "original-center";
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
            var defender = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? "defender" : null);
            var player = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? Factions.PLAYER : null);
            var currentFaction = new AtomicReference<>(defender);
            var flags = memory(new HashMap<>());
            var market = proxy(MarketAPI.class, (method, args) -> switch (method) {
                case "getId", "getName" -> "open_market";
                case "isInEconomy" -> true;
                case "getSize" -> 4;
                case "getPrimaryEntity" -> site;
                case "getFaction" -> currentFaction.get();
                case "getFactionId" -> currentFaction.get().getId();
                case "getMemoryWithoutUpdate" -> flags;
                case "getConnectedEntities" -> Set.of(site);
                default -> null;
            });
            var economy = proxy(EconomyAPI.class, (method, args) -> switch (method) {
                case "getMarketsCopy" -> List.of(market);
                case "getMarket" -> "open_market".equals(args[0]) ? market : null;
                default -> null;
            });
            var host = stationed(location, new Vector2f(6000, 0));
            var publishedHost = new AtomicReference<CampaignFleetAPI>(host);
            var scripts = new ArrayList<EveryFrameScript>();
            var attached = new ArrayList<>();
            var listeners = proxy(ListenerManagerAPI.class, (name, args) -> switch (name) {
                case "hasListener" -> attached.contains(args[0]);
                case "addListener" -> { attached.add(args[0]); yield null; }
                default -> null;
            });
            var sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getEconomy" -> economy;
                case "getIntelManager" -> engine.getIntelManager();
                case "getPlayerFleet" -> publishedHost.get();
                case "getMemoryWithoutUpdate" -> engine.getMemoryWithoutUpdate();
                case "getListenerManager" -> listeners;
                case "getScripts" -> List.copyOf(scripts);
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "getGenericPlugins" -> proxy(GenericPluginManagerAPI.class, (name, values) -> null);
                case "getFaction" -> Factions.PLAYER.equals(args[0]) ? player : defender;
                default -> null;
            });
            Global.setSector(sector);
            var a = stationed(location, new Vector2f());
            var b = stationed(location, new Vector2f());
            CoopGuestMirrorHandle.publish("A", a);
            CoopGuestMirrorHandle.publish("B", b);
            CoopGuestMirrorHandle.publish("C", stationed(location, new Vector2f(6000, 0)));
            var transfers = new CareerTransfers(save, "H");
            var invasion = new NexDirectConquest(sector, transfers);
            var first = invasion.marketCards("A").get(0);
            var second = invasion.marketCards("B").get(0);
            assertTrue(invasion.marketCards("C").isEmpty());
            assertTrue(invasion.chooseMarket("A", first, NexDirectConquest.START).contains("已登记本人入侵"));
            assertTrue(invasion.chooseMarket("B", second, NexDirectConquest.START).contains("变化"));
            var proof = transfers.pending("A").get(0);
            assertEquals(NexDirectConquest.PROOF, proof.kind());
            transfers.acknowledge("B", proof.id(), "APPLIED");
            assertEquals("PENDING", transfers.status(proof.id()));
            CoopGuestMirrorHandle.clearIfSame("A", a);

            var reopened = new NexDirectConquest(sector, new CareerTransfers(save, "H"));
            reopened.advanceMarketOrders();
            assertTrue(reopened.marketCards("B").isEmpty());
            CoopGuestMirrorHandle.publish("A", a);
            reopened.advanceMarketOrders();
            assertEquals(List.of(proof), new CareerTransfers(save, "H").pending("A"));
            var cancel = reopened.marketCards("A").get(0);
            assertEquals("已取消未登陆的入侵", reopened.chooseMarket("A", cancel, NexDirectConquest.CANCEL_LANDING));
            assertEquals(second.target(), reopened.marketCards("B").get(0).target());
            assertEquals("入侵已撤销", reopened.marketCards("A").stream().filter(row -> row.id().contains("receipt.")).findFirst().orElseThrow().state());

            var nativeBattle = new AtomicReference<NexDirectConquest.Battle>();
            var world = new NexDirectConquest(sector, transfers, battle -> {
                assertTrue(nativeBattle.compareAndSet(null, battle));
                assertSame(market, battle.getMarket());
                engine.getIntelManager().addIntel(battle);
                publishedHost.set(host);
                throw new IllegalStateException("interrupted right after the native battle was registered");
            });
            var bQuote = world.marketCards("B").get(0);
            assertTrue(world.chooseMarket("B", bQuote, NexDirectConquest.START).contains("已登记本人入侵"));
            var bMuster = transfers.pending("B").get(0);
            transfers.acknowledge("B", bMuster.id(), "APPLIED");
            publishedHost.set(null);
            world.advanceMarketOrders();
            publishedHost.set(host);
            var battle = nativeBattle.get();
            assertNotNull(battle);
            assertSame(player, battle.getSide(true).getFaction());
            assertSame(defender, battle.getSide(false).getFaction());
            assertTrue(engine.getIntelManager().getIntel().contains(battle));
            assertEquals("STARTING", world.marketCards("B").get(0).state());
            assertTrue(scripts.isEmpty());
            assertFalse(flags.getBoolean(MemFlags.MEMORY_KEY_PLAYER_HOSTILE_ACTIVITY_NEAR_MARKET));
            var reloadedBattle = new NexDirectConquest(sector, new CareerTransfers(save, "H"));
            reloadedBattle.advanceMarketOrders();
            reloadedBattle.advanceMarketOrders();
            assertEquals("FIGHTING", reloadedBattle.marketCards("B").get(0).state());
            assertEquals(List.of(battle), scripts);
            assertSame(market, coop.compat.CoopNexPublicAccess.invoke(battle, "getMarket"));
            assertSame(battle.getIndustries(), coop.compat.CoopNexPublicAccess.invoke(battle, "getIndustries"));
            assertEquals(battle.getTurnNum(), NexGroundDeployment.turn(battle));
            assertEquals(false, coop.compat.CoopNexPublicAccess.invoke(battle, "isResolving"));
            assertEquals(1L, attached.stream().filter(listener -> listener == battle).count());
            assertTrue(flags.getBoolean(MemFlags.MEMORY_KEY_PLAYER_HOSTILE_ACTIVITY_NEAR_MARKET));
            assertEquals(1L, transfers.pending("B").stream().filter(effect -> effect.kind().equals(AgentStandingReceipt.KIND)).count());

            var proofField = NexDirectConquest.Battle.class.getDeclaredField("contributed");
            proofField.setAccessible(true);
            proofField.setBoolean(battle, true);
            var outcome = GroundBattleIntel.class.getDeclaredField("outcome");
            outcome.setAccessible(true);
            outcome.set(battle, GroundBattleIntel.BattleOutcome.ATTACKER_VICTORY);
            String tx = bMuster.id().substring(0, 36);
            flags.set("$coopDirectConquestOccupation", "different-capture");
            currentFaction.set(player);
            reloadedBattle.advanceMarketOrders();
            assertNull(flags.get("$coop_colony_proven_owner"));
            assertEquals("REVIEW", reloadedBattle.marketCards("B").get(0).state());
            flags.set("$coopDirectConquestOccupation", tx);
            reloadedBattle.advanceMarketOrders();
            reloadedBattle.advanceMarketOrders();
            assertEquals("B", flags.get("$coop_colony_proven_owner"));
            assertEquals("攻方获胜", reloadedBattle.marketCards("B").get(0).state());
            assertEquals(1, reloadedBattle.marketCards("B").size());
            assertTrue(reloadedBattle.marketCards("C").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(beforeSector);
            Global.setSettings(beforeSettings);
        }
    }

    private static CampaignFleetAPI stationed(LocationAPI location, Vector2f spot) {
        return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
            case "isAlive" -> true;
            case "getLocation" -> spot;
            case "getContainingLocation" -> location;
            default -> null;
        });
    }

    @Test void aDirectInvasionCanOnlyMusterFromTheNamedSeatAtTheCurrentOriginalMarket() {
        var original=Global.getSector();
        try {
            var fleet=new AtomicReference<CampaignFleetAPI>();
            var port=new AtomicReference<MarketAPI>();
            var marines=new AtomicInteger(25);
            var spot=new Vector2f(6000,0);
            var location=proxy(LocationAPI.class,(name,args) -> null);
            var site=proxy(SectorEntityToken.class,(name,args) -> switch (name) {
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f(30,0);
                default -> null;
            });
            var market=proxy(MarketAPI.class,(name,args) -> switch (name) {
                case "getId" -> "original_market";
                case "isInEconomy" -> true;
                case "getPrimaryEntity" -> site;
                default -> null;
            });
            var economy=proxy(EconomyAPI.class,(name,args) -> "getMarket".equals(name) && "original_market".equals(args[0])?port.get():null);
            var sector=proxy(SectorAPI.class,(name,args) -> switch (name) {
                case "getEconomy" -> economy;
                case "getPlayerFleet" -> fleet.get();
                default -> null;
            });
            var cargo=proxy(CargoAPI.class,(name,args) -> "getMarines".equals(name)?marines.get():null);
            var actor=proxy(CampaignFleetAPI.class,(name,args) -> switch (name) {
                case "getContainingLocation" -> location;
                case "getLocation" -> spot;
                case "isAlive" -> true;
                case "getCargo" -> cargo;
                default -> null;
            });
            Global.setSector(sector);
            var ledger=new CareerTransfers(new HashMap<>(),"H");
            for (String seat:List.of("H","A","B","C")) {
                var proof=new CareerTransfers.Effect(UUID.randomUUID()+".conquest.muster",seat,NexDirectConquest.PROOF,"","original_market",1);
                ledger.queue(proof);
                String other=seat.equals("B")?"C":"B";
                ledger.acknowledge(other,proof.id(),"APPLIED");
                assertEquals("PENDING",ledger.status(proof.id()));
                fleet.set(null); port.set(market); spot.set(30,0); marines.set(25);
                assertEquals("WAIT",ledger.apply(seat,proof,actor));
                fleet.set(actor);
                assertEquals("REFUSED",ledger.apply(other,proof,actor));
                spot.set(6000,0);
                assertEquals("REFUSED",ledger.apply(seat,proof,actor));
                spot.set(30,0);
                port.set(null);
                assertEquals("REFUSED",ledger.apply(seat,proof,actor));
                port.set(market);
                marines.set(0);
                assertEquals("REFUSED",ledger.apply(seat,proof,actor));
                marines.set(25);
                assertEquals("APPLIED",ledger.apply(seat,proof,actor));
                assertEquals(25,marines.get());
                ledger.acknowledge(seat,proof.id(),"APPLIED");
                assertTrue(ledger.pending(seat).isEmpty());
            }
        } finally { Global.setSector(original); }
    }
}
