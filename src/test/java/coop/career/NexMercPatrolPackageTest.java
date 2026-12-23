package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MonthlyReport;
import com.fs.starfarer.api.campaign.listeners.EconomyTickListener;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import exerelin.campaign.intel.hostileactivity.MercPackageIntel;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexMercPatrolPackageTest {
    @Test void allGuestSignersKeepTheirOwnRetainerDuesAndUnpaidTerminationWithoutASecondNativePackage() throws Exception {
        checkPatrolClock(0L);
    }

    @Test void nativeDatesCheckPatrolClock() throws Exception {
        checkPatrolClock(-55658736000000L);
    }

    private void checkPatrolClock(long shift) throws Exception {
        var prior = Global.getSector();
        var settings = Global.getSettings();
        try {
            Global.setSettings(proxy(SettingsAPI.class,(method,args) -> "getFloat".equals(method) ? 4f : null));
            var seats = List.of("H","A","B","C");
            for (String actor : seats.subList(1,4)) {
                var f = new Fixture(actor);
                f.time.addAndGet(shift);
                var office = f.office();
                var window = new HashMap<String,Object>();
                NexMercPatrolPackage.advertise(f.sector,window);
                f.confirmVisible.set(false);
                var clicked = new HashMap<String,Object>();
                NexMercPatrolPackage.advertise(f.sector,clicked);
                assertTrue(clicked.isEmpty());
                assertEquals("aim-market",NexMercPatrolPackage.localDesk(f.sector,f.sector.getCampaignUI().getCurrentInteractionDialog()));
                for (String seat : seats) office.observe(seat,window);
                var offer = office.cards(actor).get(0);
                for (String wrong : seats) if (!actor.equals(wrong)) {
                    assertTrue(office.cards(wrong).isEmpty());
                    office.execute(wrong,offer,"hire");
                }
                office.execute(actor,offer,"hire");
                var debit = f.transfers.pending(actor).get(0);
                assertEquals(-100000,debit.quantity());
                assertEquals("aim-market",debit.item());
                assertEquals("REFUSED",f.transfers.apply("H",debit,f.fleet));
                f.transfers.acknowledge("H",debit.id(),"APPLIED");
                office.advance();
                assertNull(MercPackageIntel.getInstance());
                assertEquals("APPLIED",f.transfers.apply(actor,debit,f.fleet));
                assertEquals("APPLIED",f.transfers.apply(actor,debit,f.fleet));
                f.transfers.acknowledge(actor,debit.id(),"APPLIED");
                office = f.office();
                office.advance();
                office.advance();
                var contract = MercPackageIntel.getInstance();
                assertNotNull(contract);
                assertEquals(200000f,f.wallet.get());
                assertEquals(1,f.scripts.size());
                assertTrue(office.cards("H").isEmpty());
                assertEquals(270f,f.cooldown.get());
                f.scripts.get(0).reportEconomyTick(1);
                f.scripts.get(0).reportEconomyTick(1);
                var dues = f.transfers.pending(actor).get(0);
                assertEquals(NexMercPatrolPackage.DUES,dues.kind());
                assertEquals("APPLIED",f.transfers.apply(actor,dues,f.fleet));
                assertEquals("APPLIED",f.transfers.apply(actor,dues,f.fleet));
                var previous = SharedData.getData().getPreviousReport();
                var current = SharedData.getData().getCurrentReport();
                assertEquals(25000f,current.getNode(MonthlyReport.OUTPOSTS,dues.id()).upkeep);
                assertEquals(200000f,f.wallet.get());

                NexMercPatrolPackage.mirror(f.sector,office.status(actor));
                f.time.set(shift+1044L);
                previous.setDebt(1000);
                previous.setTimestamp(shift+1043L);
                Map<String,Object> debt = new HashMap<>();
                NexMercPatrolPackage.advertise(f.sector,debt);
                office.observe(actor,debt);
                assertFalse(contract.isEnding());
                f.time.set(shift+1060L);
                office.observe(actor,debt);
                assertFalse(contract.isEnding());
                previous.setTimestamp(shift+1059L);
                NexMercPatrolPackage.advertise(f.sector,debt);
                for (String wrong : seats) if (!actor.equals(wrong)) {
                    office.observe(wrong,debt);
                    assertFalse(contract.isEnding());
                    assertTrue(f.transfers.pending(wrong).isEmpty());
                }
                office.observe(actor,debt);
                assertTrue(contract.isEnding());
                office.advance();
                assertFalse(office.reserved());
                assertTrue(office.cards(actor).isEmpty());
            }
        } finally { Global.setSector(prior); Global.setSettings(settings); }
    }

    private static final class Fixture {
        final Map<String,Object> save = new HashMap<>();
        final Map<String,Object> flags = new HashMap<>();
        final AtomicBoolean confirmVisible = new AtomicBoolean(true);
        final AtomicReference<Float> cooldown = new AtomicReference<>(0f);
        final AtomicLong time = new AtomicLong(1000L);
        final MutableValue wallet = new MutableValue(300000f);
        final SectorAPI sector;
        final CampaignFleetAPI fleet;
        final String payer;
        final CareerTransfers transfers = new CareerTransfers(save,"room");
        final List<EconomyTickListener> scripts = new ArrayList<>();

        Fixture(String payer) throws Exception {
            this.payer = payer;
            var world = proxy(MemoryAPI.class,(method,args) -> switch(method) {
                case "get" -> flags.get(args[0]);
                case "getBoolean" -> Boolean.TRUE.equals(flags.get(args[0]));
                case "set" -> {
                    flags.put((String)args[0],args[1]);
                    if ("$nex_HAmercPackage_onCooldown".equals(args[0]) && args.length > 2) cooldown.set(((Number)args[2]).floatValue());
                    yield null;
                }
                case "unset" -> flags.remove(args[0]);
                default -> null;
            });
            var access = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
            access.setAccessible(true);
            world.set(HostileActivityEventIntel.KEY,((sun.misc.Unsafe)access.get(null)).allocateInstance(HostileActivityEventIntel.class));
            var location = proxy(LocationAPI.class,(method,args) -> null);
            var marketRef = new AtomicReference<MarketAPI>();
            var nativeRep = proxy(PersonAPI.class,(method,args) -> switch (method) {
                case "getId" -> "original-aim";
                case "getMarket" -> marketRef.get();
                case "getPostId" -> "nex_AIM_representative";
                case "getMemoryWithoutUpdate" -> ApiProxies.memory(new HashMap<>(Map.of("$nex_isAIMRep",true)));
                default -> null;
            });
            var entityMem = ApiProxies.memory(new HashMap<>(Map.of("$tradeMode","OPEN")));
            var site = proxy(SectorEntityToken.class,(method,args) -> switch (method) {
                case "getId" -> "aim-entity";
                case "getActivePerson" -> nativeRep;
                case "getMarket" -> marketRef.get();
                case "getMemoryWithoutUpdate" -> entityMem;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "isAlive" -> true;
                default -> null;
            });
            var entry = proxy(CommDirectoryEntryAPI.class,(method,args) -> null);
            var directory = proxy(CommDirectoryAPI.class,(method,args) -> "getEntryForPerson".equals(method) ? entry : null);
            var market = proxy(MarketAPI.class,(method,args) -> switch(method) {
                case "getId" -> "aim-market";
                case "getPrimaryEntity" -> site;
                case "getPeopleCopy" -> List.of(nativeRep);
                case "getCommDirectory" -> directory;
                case "isInEconomy" -> true;
                default -> null;
            });
            marketRef.set(market);
            var economy = proxy(EconomyAPI.class,(method,args) -> "getMarket".equals(method) && "aim-market".equals(args[0]) ? market : null);
            var options = proxy(OptionPanelAPI.class,(method,args) -> "hasOption".equals(method)
                    ? confirmVisible.get() && NexMercPatrolPackage.CONFIRM.equals(args[0]) : null);
            var rules = Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),new Class<?>[]{InteractionDialogPlugin.class,RuleBasedDialog.class},
                    (self,method,args) -> null);
            var dialog = proxy(InteractionDialogAPI.class,(method,args) -> switch (method) {
                case "getPlugin" -> rules;
                case "getInteractionTarget" -> site;
                case "getOptionPanel" -> options;
                default -> null;
            });
            var ui = proxy(CampaignUIAPI.class,(method,args) -> "getCurrentInteractionDialog".equals(method) ? dialog : null);
            var cargo = proxy(CargoAPI.class,(method,args) -> "getCredits".equals(method) ? wallet : null);
            var fleetData = proxy(FleetDataAPI.class,(method,args) -> null);
            fleet = proxy(CampaignFleetAPI.class,(method,args) -> switch (method) {
                case "isAlive" -> true;
                case "getLocation" -> new Vector2f();
                case "getContainingLocation" -> location;
                case "getCargo" -> cargo;
                case "getFleetData" -> fleetData;
                default -> null;
            });
            var listeners = ApiProxies.listenerManager(new ArrayList<>());
            var intel = CareerEngineFixture.sector(save,new ArrayList<>()).getIntelManager();
            var clock = proxy(CampaignClockAPI.class,(method,args) -> switch (method) {
                case "getTimestamp" -> time.get();
                case "getCycle" -> 208;
                case "getMonth" -> 3;
                case "getElapsedDaysSince" -> (float)(time.get()-(Long)args[0]);
                default -> null;
            });
            sector = proxy(SectorAPI.class,(method,args) -> switch (method) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> world;
                case "getPlayerFleet" -> fleet;
                case "getEconomy" -> economy;
                case "getCampaignUI" -> ui;
                case "getIntelManager" -> intel;
                case "getListenerManager" -> listeners;
                case "getClock" -> clock;
                case "addScript" -> { scripts.add((EconomyTickListener)args[0]); yield null; }
                default -> null;
            });
            Global.setSector(sector);
        }

        NexMercPatrolPackage office() {return new NexMercPatrolPackage(sector,transfers,actor -> fleet,(actor,port) -> payer.equals(actor) && "aim-market".equals(port));}
    }
}
