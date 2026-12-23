package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.missions.BaseDisruptIndustry;
import com.fs.starfarer.api.impl.campaign.missions.TacticallyBombardColony;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import exerelin.campaign.intel.missions.Nex_DisruptIndustry;
import exerelin.campaign.intel.missions.Nex_TacticallyBombardColony;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.stream.Stream;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexBarContractCrossTest {
    @TestFactory Stream<DynamicTest> exactTemporaryIssuerAndStockQuoteAcrossAllSeats(){
        return List.of("A","B","C").stream().flatMap(actor->List.of("nex_dcom","tabo").stream().map(spec->
                DynamicTest.dynamicTest(actor+" "+spec,()->verify(actor,spec))));
    }

    private void verify(String actor,String spec) throws Exception {
        var oldFactory=Global.getFactory();var oldSettings=Global.getSettings();var prior=Global.getSector();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
            var fixture=new MarketRaidContractCrossTest.Port("H",false);
            var ui=proxy(CampaignUIAPI.class,(method,args)->null);
            var sector=proxy(SectorAPI.class,(method,args)->switch(method){
                case "getCampaignUI" -> ui;case "getPersistentData" -> fixture.save;case "getEconomy" -> fixture.econ;
                case "getMemoryWithoutUpdate" -> fixture.world;case "getPlayerFleet" -> fixture.personal;default -> null;
            });
            Global.setSector(sector);
            var original=new HubMissionBarEventWrapper(spec);
            long seed=-3343253L;
            NativeContactProductionLifecycleTest.field(HubMissionBarEventWrapper.class,original,"seed",seed);
            var stock=new PortsideBarData();stock.addEvent(original);
            var person=fixture.issuer();
            boolean disrupt=spec.equals("nex_dcom");
            BaseHubMission mission=disrupt?new Nex_DisruptIndustry():new Nex_TacticallyBombardColony();
            mission.setMissionId(spec);mission.setCreditReward(28000);
            FourPlayerFieldReviewTest.field(mission,"personOverride",person);
            FourPlayerFieldReviewTest.field(mission,"isBarEvent",true);
            var factory=disrupt?BaseDisruptIndustry.class:TacticallyBombardColony.class;
            var industry=proxy(Industry.class,(method,args)->method.equals("getId")?"militarybase":null);
            var target=proxy(MarketAPI.class,(method,args)->switch(method){
                case "getId" -> "target";case "getFactionId" -> "independent";case "getFaction" -> fixture.faction;
                case "getIndustry" -> industry;default -> null;
            });
            NativeContactProductionLifecycleTest.field(factory,mission,"market",target);
            if(disrupt){
                NativeContactProductionLifecycleTest.field(factory,mission,"industry",industry);
                NativeContactProductionLifecycleTest.field(factory,mission,"disruptDays",30);
            }
            NativeContactProductionLifecycleTest.field(HubMissionBarEventWrapper.class,original,"mission",mission);
            var targetMemory=fixture.memory;
            targetMemory.set("$BarCMD",new BarCMD(){
                @Override public HubMissionBarEventWrapper getWrapperFor(String id){return spec.equals(id)?original:null;}
            });
            var localMemory=proxy(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(name,args)->name.equals("getString")?spec:null);
            var plugin=proxy(InteractionDialogPlugin.class,(name,args)->name.equals("getMemoryMap")?Map.of(MemKeys.LOCAL,localMemory):null);
            var venue=proxy(SectorEntityToken.class,(method,args)->switch(method){
                case "getActivePerson" -> person;case "getMarket" -> person.getMarket();case "getMemoryWithoutUpdate" -> targetMemory;default -> null;
            });
            var dialog=proxy(InteractionDialogAPI.class,(name,args)->switch(name){
                case "getPlugin" -> plugin;case "getInteractionTarget" -> venue;default -> null;
            });
            assertSame(mission,NexBarContracts.local(dialog,spec));
            Map<String,Object> message=new LinkedHashMap<>(Map.of("dockMarket","issuer"));
            NexBarContracts.advertise(dialog,message);
            String quote=NexMilitaryContract.barQuote(mission);
            assertNotNull(quote);assertEquals(List.of(spec,Long.toString(seed),quote),message.get("nexBarContract"));
            mission.setCreditReward(29000);assertNotEquals(quote,NexMilitaryContract.barQuote(mission));
            CoopGuestMirrorHandle.publish(actor,fixture.mirror);
            var handler=new NexBarContracts(sector,(player,market)->actor.equals(player)&&market.equals("issuer"));
            for(var player:List.of("H","A","B","C"))handler.observe(player,message);
            for(var player:List.of("H","A","B","C"))if(!actor.equals(player))assertTrue(handler.cards(player).isEmpty());
            var card=handler.cards(actor).get(0);
            var stale=new LinkedHashMap<>(message);stale.put("nexBarContract",List.of(spec,"10",quote));
            handler.observe(actor,stale);
            assertEquals("酒馆、停靠状态或报价已经变化",handler.accept(actor,card,"acceptBar",(p,m,run)->fail("stale")));
            handler.observe(actor,message);
            assertEquals("酒馆报价正在使用，请稍后重试",handler.accept(actor,card,"acceptBar",(p,m,run)->fail("busy")));
            assertSame(mission,original.getMission());assertNull(mission.getCurrentStage());
            var consumed=CareerBoard.table(fixture.save,"nexAcceptedBarOffers");
            consumed.put(CareerBoard.hash(spec+"|"+seed),actor);
            var restored=new NexBarContracts(sector,(player,market)->true);restored.observe(actor,message);
            assertTrue(restored.cards(actor).isEmpty());
        }finally{
            CoopGuestMirrorHandle.clear();Global.setFactory(oldFactory);Global.setSettings(oldSettings);Global.setSector(prior);
        }
    }
}
