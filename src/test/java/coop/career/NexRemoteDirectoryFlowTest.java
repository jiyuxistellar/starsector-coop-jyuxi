package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopNexRemoteDirectory;
import com.fs.starfarer.api.util.Misc;
import coop.career.fixtures.CareerEngineFixture;
import coop.colony.CoopColonyProvenance;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexRemoteDirectoryFlowTest {
    @Test void eachLateJoiningGuestCanOnlyOpenCurrentOwnedColoniesThroughTheNativeMenu() throws Exception {
        try (var engine = new NexFleetDispatchFixture()) {
            var first = port("first","A");
            var second = port("second","B");
            var legacy = port("legacy",null);
            var markets = List.of(first,second,legacy);
            var active = Map.of(first.getId(),first,second.getId(),second,legacy.getId(),legacy);
            var a = new View(engine,"A",markets,active);
            var b = new View(engine,"B",markets,active);
            assertFalse(a.action("available"));
            assertFalse(b.action("available"));
            a.join();
            assertTrue(a.action("available"));
            assertFalse(b.action("available"));
            a.open(first);
            b.join();
            b.open(second);

            CoopColonyProvenance.record(first,"B");
            assertFalse(a.action("available"));
            assertFalse(a.action("open"));
            assertEquals(first.getCommDirectory(),a.opened.get());
            b.use();
            assertEquals(List.of(first,second),NexRemoteContacts.available(b.sector,"B"));
            assertTrue(NexRemoteContacts.available(b.sector,"A").isEmpty());
            var coldB = new View(engine,"B",markets,active);
            assertFalse(coldB.action("open"));
            coldB.join();
            assertEquals(List.of(first,second),NexRemoteContacts.available(coldB.sector,"B"));
            assertTrue(coldB.action("open"));
            assertEquals(List.of("first","second","返回"),List.copyOf(coldB.options.keySet()));
            coldB.menu.optionSelected("first",coldB.options.get("first"));
            assertSame(first.getCommDirectory(),coldB.opened.get());
        }
    }

    private static MarketAPI port(String id,String owner) {
        var flags = memory(new LinkedHashMap<>());
        var directory = proxy(CommDirectoryAPI.class,(method,args) -> null);
        var token = proxy(SectorEntityToken.class,(method,args) -> "isAlive".equals(method) ? true : null);
        var market = proxy(MarketAPI.class,(method,args) -> switch (method) {
            case "getId", "getName" -> id;
            case "isInEconomy", "isPlayerOwned" -> true;
            case "getFactionId" -> Factions.PLAYER;
            case "getCommDirectory" -> directory;
            case "getPrimaryEntity" -> token;
            case "getMemoryWithoutUpdate" -> flags;
            default -> null;
        });
        CoopColonyProvenance.record(market,owner);
        return market;
    }

    private static final class View {
        final SectorAPI sector;
        final CoopSessionState session;
        final CareerChannel channel;
        final CoopNexRemoteDirectory menu = new CoopNexRemoteDirectory();
        final Map<String,Object> options = new LinkedHashMap<>();
        final AtomicReference<CommDirectoryAPI> opened = new AtomicReference<>();
        final InteractionDialogAPI dialog;

        View(NexFleetDispatchFixture engine,String owner,List<MarketAPI> markets,Map<String,MarketAPI> active) {
            var save = new LinkedHashMap<String,Object>();
            var basis = CareerEngineFixture.sector(save,new ArrayList<IntelInfoPlugin>());
            var economy = proxy(EconomyAPI.class,(method,args) -> switch (method) {
                case "getMarketsCopy" -> markets;
                case "getMarket" -> active.get(args[0]);
                default -> null;
            });
            sector = proxy(SectorAPI.class,(method,args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> engine.sector.getPlayerFleet();
                case "getMemoryWithoutUpdate" -> basis.getMemoryWithoutUpdate();
                case "getEconomy" -> economy;
                case "getIntelManager" -> basis.getIntelManager();
                case "getClock" -> engine.sector.getClock();
                default -> null;
            });
            session = new CoopSessionState(() -> owner);
            session.startGuest(owner);
            session.guestAcceptLobby("lobby",new CoopPlayerInfo("host","Host"));
            session.guestAcceptHandshake("room","lease-"+owner);
            session.recordSeedLock(17L,"seed","fingerprint");
            channel = new CareerChannel(new CareerChannelRecoveryEdgeTest.RecordingTransport(),session,() -> 10000L,() -> true,() -> sector);
            var panel = proxy(OptionPanelAPI.class,(method,args) -> switch (method) {
                case "clearOptions" -> { options.clear(); yield null; }
                case "addOption" -> { options.put((String)args[0],args[1]); yield null; }
                default -> null;
            });
            dialog = proxy(InteractionDialogAPI.class,(method,args) -> switch (method) {
                case "getInteractionTarget" -> markets.get(0).getPrimaryEntity();
                case "getOptionPanel" -> panel;
                case "showCommDirectoryDialog" -> { opened.set((CommDirectoryAPI)args[0]);yield null; }
                default -> null;
            });
        }

        void use() { Global.setSector(sector); }

        void join() {
            use();
            session.releaseLobby();
            channel.tick();
            CoopCareerIntel.attach(sector,channel);
        }

        boolean action(String option) {
            use();
            return menu.execute("coopNexRemoteDirectoryOpen",dialog,Misc.tokenize(option),Map.of());
        }

        void open(MarketAPI market) {
            assertTrue(action("open"));
            assertEquals(List.of(market.getName(),"返回"),List.copyOf(options.keySet()));
            menu.optionSelected(market.getName(),options.get(market.getName()));
            assertSame(market.getCommDirectory(),opened.get());
        }
    }
}
