package coop.career;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.listeners.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.impl.campaign.graid.GroundRaidObjectivePlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD.RaidType;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopStoryChainGate;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.lwjgl.util.vector.Vector2f;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class MarketRaidContractCrossTest {
    private final SectorAPI previous=Global.getSector();
    private final SettingsAPI settings=Global.getSettings();
    private final FactoryAPI factory=Global.getFactory();
    private final CargoAPI loot=proxy(CargoAPI.class,(n,a)->null);
    @BeforeEach void setup(){Global.setSettings(ApiProxies.whiteSettings());Global.setFactory(proxy(FactoryAPI.class,(n,a)->n.equals("createCargo")?loot:null));}
    @AfterEach void restore(){Global.setSector(previous);Global.setSettings(settings);Global.setFactory(factory);}

    static class Port {
        final Map<String,Object> save=new HashMap<>();
        final MemoryAPI world=ApiProxies.memory(new HashMap<>()), memory=ApiProxies.memory(new HashMap<>()), giver=ApiProxies.memory(new HashMap<>());
        final List<Object> registered=new ArrayList<>();
        final ListenerManagerAPI listeners=proxy(ListenerManagerAPI.class,(n,a)->switch(n){
            case "addListener"->{registered.add(a[0]);yield null;}
            case "removeListener"->{registered.remove(a[0]);yield null;}
            case "getListeners"->registered.stream().filter(((Class<?>)a[0])::isInstance).toList();
            case "hasListenerOfClass"->registered.stream().anyMatch(((Class<?>)a[0])::isInstance);
            default->null;});
        final List<CampaignFleetAPI> patrols=new ArrayList<>();
        final LocationAPI system=proxy(LocationAPI.class,(n,a)->switch(n){
            case "getFleets" -> patrols;case "createToken" -> proxy(SectorEntityToken.class,(op,args)->null);default -> null;});
        final Vector2f point=new Vector2f();
        final FactionAPI faction=proxy(FactionAPI.class,(n,a)->n.equals("getId")?"independent":null);
        final MarketAPI[] pair=new MarketAPI[2];
        final SectorEntityToken[] sites=new SectorEntityToken[2];
        final CampaignFleetAPI personal=fleet(), mirror=fleet();
        final Map<String,CampaignFleetAPI> fleets=new LinkedHashMap<>();
        final Set<String> online=new HashSet<>(FourPlayerCareerOrdersTest.ROOM);
        final Set<String> battling=new HashSet<>();
        long now=100;
        boolean targetDocked=true;
        boolean targetInEconomy=true;
        boolean targetDecivilized;
        String targetFaction="independent";
        final InteractionDialogAPI dialog=proxy(InteractionDialogAPI.class,(n,a)->n.equals("getInteractionTarget")?sites[0]:null);
        final CampaignUIAPI ui=proxy(CampaignUIAPI.class,(n,a)->n.equals("getCurrentInteractionDialog")?dialog:null);
        final EconomyAPI econ=proxy(EconomyAPI.class,(n,a)->n.equals("getMarket")?"target".equals(a[0])?pair[0]:"issuer".equals(a[0])?pair[1]:null:null);
        final SectorAPI sector=proxy(SectorAPI.class,(n,a)->switch(n){
            case "getPersistentData"->save;case "getMemoryWithoutUpdate"->world;case "getListenerManager"->listeners;
            case "getEconomy"->econ;case "getCampaignUI"->ui;case "getPlayerFleet"->personal;case "getHyperspace"->system;
            case "getAllLocations"->List.of(system);
            case "getEntityById"->patrols.stream().filter(f->f.getId().equals(a[0])).findFirst().orElse(null);default->null;});
        Port(String player,boolean guest){
            for(int i=0;i<2;i++){
                int ix=i;String id=i==0?"target":"issuer";
                sites[i]=proxy(SectorEntityToken.class,(n,a)->switch(n){
                    case "getId"->id;case "getMarket"->pair[ix];case "getContainingLocation"->system;case "getLocation"->point;
                    case "isAlive"->true;default->null;});
                pair[i]=proxy(MarketAPI.class,(n,a)->switch(n){
                    case "getPrimaryEntity"->sites[ix];case "getId"->id;case "isInEconomy"->ix!=0 || targetInEconomy;
                    case "isPlanetConditionMarketOnly"->ix==0 && targetDecivilized;
                    case "getFactionId"->ix==0?targetFaction:"independent";
                    case "getMemoryWithoutUpdate"->ix==0?memory:giver;default->null;});
            }
            world.set(CoopStoryChainGate.GUEST_MEMORY_FLAG,guest);
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,player);
            for (String seat:FourPlayerCareerOrdersTest.ROOM) fleets.put(seat,seat.equals(player)?personal:
                    proxy(CampaignFleetAPI.class,(n,a)->switch(n){
                        case "isAlive" -> true;case "getLocation" -> point;case "getContainingLocation" -> system;
                        case "getBattle" -> battling.contains(seat)?proxy(BattleAPI.class,(op,args)->null):null;default -> null; }));
        }
        CampaignFleetAPI fleet(){return proxy(CampaignFleetAPI.class,(n,a)->switch(n){
            case "isAlive"->true;case "getContainingLocation"->system;case "getLocation"->point;default->null;});}
        MarketRaidContracts contracts(CareerTransfers ledger){
            return new MarketRaidContracts(sector,"H",ledger,fleets::get,
                    (p,m)->m.equals(targetDocked?"target":"issuer"),online::contains,()->now,()->1000L);
        }
        PersonAPI issuer(){return proxy(PersonAPI.class,(n,a)->switch(n){
            case "getId"->"source1";case "getFaction"->faction;case "getMemoryWithoutUpdate"->giver;
            case "getName"->new FullName("One","Two",FullName.Gender.MALE);case "getGender"->FullName.Gender.MALE;
            case "getMarket"->pair[1];default->null;});}
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"OFFER", "PERMITTED", "WITNESS"})
    void changingTheWarehouseTargetInvalidatesTheOldPermissionAcrossReload(String interruptedAt) throws Exception {
        var previous = Global.getSector();
        try {
            var port = new Port("H", false);
            Global.setSector(port.sector);
            var mission = new DisruptCompetitorMission();
            mission.setMissionId("dcom");
            var refs = Map.<String, IntelInfoPlugin>of("warehouse", mission);
            port.save.put(NativeCareerMissions.REFERENCES, refs);
            CareerBoard.table(port.save, "owners").put("warehouse", "H");
            port.giver.set("$dcom_ref", mission);
            port.memory.set("$dcom_ref", mission);
            NativeContactProductionLifecycleTest.field(DisruptCompetitorMission.class, mission, "market", port.pair[0]);
            FourPlayerFieldReviewTest.field(mission, "currentStage", DisruptCompetitorMission.Stage.DISRUPT);
            FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
            FourPlayerFieldReviewTest.field(mission, "personOverride", port.issuer());
            mission.setCreditReward(37_000);
            mission.setXPReward(700);
            mission.connectWithMemoryFlag(DisruptCompetitorMission.Stage.DISRUPT, DisruptCompetitorMission.Stage.COMPLETED,
                    port.memory, "$dcom_completed");
            var ledger = new CareerTransfers(port.save, "H");
            var adapter = port.contracts(ledger);
            assertTrue(adapter.assign("warehouse", mission, "B"));
            assertNull(adapter.choice("warehouse", mission, "A", "B"));
            var journal = CareerBoard.table(port.save, "marketRaidContracts");
            var original = coop.net.CoopJson.parseObject(journal.get("warehouse"));
            var permit = CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(original.get("effect")));
            if (!"OFFER".equals(interruptedAt)) {
                var option = adapter.choice("warehouse", mission, "B", "B");
                assertNotNull(option);
                adapter.execute("warehouse", mission, "B", "B", option.id());
                assertTrue(ledger.isQueued(permit.id()));
                if ("WITNESS".equals(interruptedAt)) {
                    ledger.acknowledge("B", permit.id(), "APPLIED");
                    // A save can retain the received witness before the native stage consumes it.
                    var snapshot = coop.net.CoopJson.parseObject(journal.get("warehouse"));
                    snapshot.put("state", "WITNESS");
                    journal.put("warehouse", coop.compat.CoopNexCommandLedger.json(snapshot));
                }
            }
            port.targetInEconomy = false;
            adapter = port.contracts(ledger);
            adapter.advance(refs);
            ledger.acknowledge("B", permit.id(), "APPLIED");
            adapter.advance(refs);
            assertNull(adapter.choice("warehouse", mission, "B", "B"));
            assertEquals(DisruptCompetitorMission.Stage.DISRUPT, mission.getCurrentStage());
            assertFalse(port.memory.getBoolean("$dcom_completed"));
            assertTrue(ledger.pending("B").stream().noneMatch(effect -> "CREDITS".equals(effect.kind()) || "XP".equals(effect.kind())));
            if (!"OFFER".equals(interruptedAt)) assertTrue(ledger.isQueued(MarketRaidObjective.withdrawal(permit).id()));

            port.targetInEconomy = true;
            port.targetFaction = "persean";
            adapter = port.contracts(ledger);
            adapter.advance(refs);
            var renewed = adapter.choice("warehouse", mission, "B", "B");
            assertNotNull(renewed);
            adapter.execute("warehouse", mission, "B", "B", renewed.id());
            var fresh = ledger.pending("B").stream().filter(effect -> MarketRaidObjective.GRANT.equals(effect.kind())).findFirst().orElseThrow();
            assertNotEquals(permit.id(), fresh.id());
            assertNotEquals(permit.payload(), fresh.payload());
            assertEquals("B", CareerBoard.table(port.save, "owners").get("warehouse"));
            assertTrue(ledger.pending("A").isEmpty());
            assertTrue(ledger.pending("H").isEmpty());
        } finally {
            Global.setSector(previous);
        }
    }

    @TestFactory Stream<DynamicTest> nativeHostPickupCanBeSharedWithEachGuest() {
        return Stream.of("A","B","C").flatMap(guest->Stream.of(false,true).map(jail->DynamicTest.dynamicTest(guest+" host jail="+jail,()->{
            var h=new Port("H",false);Global.setSector(h.sector);
            var ledger=new CareerTransfers(h.save,"room");
            var mission=mission(h,jail);
            var adapter=h.contracts(ledger);
            adapter.observe("job",mission);
            h.memory.set(jail?"$jabr_needToReturn":"$extr_needToReturn",true);
            mission.checkStageChangesAndTriggers(null,null);
            assertEquals(jail?JailbreakMission.Stage.RETURN:ExtractionMission.Stage.RETURN,mission.getCurrentStage());
            assertTrue(adapter.choices("job",mission,guest,"").isEmpty());
            var origins=CareerBoard.table(h.save,"marketRaidHostStarts");
            origins.remove("job");assertTrue(adapter.choices("job",mission,"H","").isEmpty());
            origins.put("job","H");
            adapter=h.contracts(ledger);
            var share=adapter.choices("job",mission,"H","").get(0);
            adapter.execute("job",mission,"H","",share.id());
            assertEquals(0,mission.getCreditsReward());
            var take=adapter.choices("job",mission,guest,"H").get(0);
            adapter.execute("job",mission,guest,"H",take.id());
            adapter=h.contracts(new CareerTransfers(h.save,"room"));
            h.targetDocked=false;
            var deliver=adapter.choices("job",mission,guest,guest).get(0);
            adapter.execute("job",mission,guest,guest,deliver.id());
            assertEquals(jail?JailbreakMission.Stage.COMPLETED:ExtractionMission.Stage.COMPLETED,mission.getCurrentStage());
            if (!jail) {
                var success=new BaseHubMission.HubMissionResult();success.success=true;FourPlayerFieldReviewTest.field(mission,"result",success);
            }
            assertNotNull(mission.getResult());
            assertTrue(mission.getResult().success);
            adapter.advance(Map.of("job",mission));
            var firstReceipt=ledger.pending(guest);
            var reopened=h.contracts(new CareerTransfers(h.save,"room"));
            reopened.execute("job",mission,guest,guest,deliver.id());
            reopened.advance(Map.of("job",mission));
            assertEquals(firstReceipt,ledger.pending(guest));
            assertEquals(37000,ledger.pending(guest).stream().filter(e->"CREDITS".equals(e.kind())).mapToInt(CareerTransfers.Effect::quantity).sum());
            assertTrue(ledger.pending("H").isEmpty());
        })));
    }
    static class NativeOperation extends MarketCMD {
        long resolve(InteractionDialogAPI d,List<GroundRaidObjectivePlugin> selected){
            dialog=d;temp=new TempData();temp.objectives=selected;performRaid(new Random(3),1f);return temp.xpGained;
        }
    }
    @TestFactory Stream<DynamicTest> threeAssignmentsAndAllExtractionLocations(){
        return Stream.of("A","B","C").flatMap(owner->Stream.of("dcom","jabr","COLONY","PIRATE_BASE","LUDDIC_PATH_BASE").map(mode->
                DynamicTest.dynamicTest(owner+" "+mode,()->{
            var h=new Port("H",false);var g=new Port(owner,true);Global.setSector(h.sector);
            boolean warehouse=mode.equals("dcom"), jail=mode.equals("jabr");
            BaseHubMission m=warehouse?new DisruptCompetitorMission():jail?new JailbreakMission():new ExtractionMission();
            String family=warehouse?"dcom":jail?"jabr":"extr";m.setMissionId(family);
            Object from=warehouse?DisruptCompetitorMission.Stage.DISRUPT:jail?JailbreakMission.Stage.JAILBREAK:ExtractionMission.Stage.EXTRACT;
            Object completed=warehouse?DisruptCompetitorMission.Stage.COMPLETED:jail?JailbreakMission.Stage.COMPLETED:ExtractionMission.Stage.COMPLETED;
            Object carry=warehouse?completed:jail?JailbreakMission.Stage.RETURN:ExtractionMission.Stage.RETURN;
            String ref="$"+family+"_ref";
            h.save.put(NativeCareerMissions.REFERENCES,Map.of("job",m));h.giver.set(ref,m);h.memory.set(ref,m);
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"market",h.pair[0]);
            if(!warehouse)NativeContactProductionLifecycleTest.field(m.getClass(),m,"danger",MarketCMD.RaidDangerLevel.HIGH);
            if(!jail&&!warehouse)NativeContactProductionLifecycleTest.field(m.getClass(),m,"variation",ExtractionMission.Variation.valueOf(mode));
            FourPlayerFieldReviewTest.field(m,"currentStage",from);
            if(warehouse)FourPlayerFieldReviewTest.field(m,"doNotEndMission",true);
            else m.setSuccessStage(completed);
            FourPlayerFieldReviewTest.field(m,"personOverride",h.issuer());m.setCreditReward(37000);m.setXPReward(700);
            m.connectWithMemoryFlag(from,carry,h.memory,"$"+family+(warehouse?"_completed":"_needToReturn"));
            if(!warehouse)m.connectWithMemoryFlag(carry,completed,h.giver,"$"+family+"_completed");
            var hostBook=new CareerTransfers(h.save,"host");var handler=h.contracts(hostBook);
            assertTrue(handler.assign("job",m,owner));assertFalse(handler.assign("job",m,"H"));assertEquals(0,m.getCreditsReward());
            assertNull(handler.choice("job",m,"H",owner));
            var action=handler.choice("job",m,owner,owner);assertNotNull(action);handler.execute("job",m,owner,owner,action.id());
            var grant=hostBook.pending(owner).get(0);assertEquals(MarketRaidObjective.GRANT,grant.kind());
            Global.setSector(g.sector);var guestBook=new CareerTransfers(g.save,"guest");
            for(String other:FourPlayerCareerOrdersTest.ROOM)if(!owner.equals(other))assertEquals("REFUSED",guestBook.apply(other,grant,g.personal));
            assertEquals("WAIT",guestBook.apply(owner,grant,g.personal));
            var listener=g.listeners.getListeners(MarketRaidObjective.class).get(0);
            var goals=new ArrayList<GroundRaidObjectivePlugin>();
            listener.modifyRaidObjectives(g.pair[1],g.sites[1],goals,RaidType.VALUABLE,10,9);
            listener.modifyRaidObjectives(g.pair[0],g.sites[0],goals,RaidType.DISRUPT,10,9);
            assertTrue(goals.isEmpty());
            listener.modifyRaidObjectives(g.pair[0],g.sites[0],goals,RaidType.VALUABLE,10,9);
            listener.modifyRaidObjectives(g.pair[0],g.sites[0],goals,RaidType.VALUABLE,10,9);assertEquals(1,goals.size());
            var selected=goals.get(0);var event=new GroundRaidObjectivesListener.RaidResultData();
            event.market=g.pair[0];event.entity=g.sites[0];event.type=RaidType.VALUABLE;event.objectives=goals;
            selected.setMarinesAssigned(selected.getMarinesRequired()-1);
            event.xpGained=new NativeOperation().resolve(g.dialog,goals);assertEquals(0,event.xpGained);
            listener.reportRaidObjectivesAchieved(event,g.dialog,Map.of());assertEquals("WAIT",guestBook.apply(owner,grant,g.personal));
            selected.setMarinesAssigned(selected.getMarinesRequired());
            event.xpGained=new NativeOperation().resolve(g.dialog,goals);assertEquals(warehouse||mode.endsWith("BASE")?5000:3000,event.xpGained);
            listener.reportRaidObjectivesAchieved(event,g.dialog,Map.of());
            assertEquals("APPLIED",new CareerTransfers(g.save,"guest").apply(owner,grant,g.personal));
            Global.setSector(h.sector);hostBook.acknowledge("H",grant.id(),"APPLIED");assertEquals("PENDING",hostBook.status(grant.id()));
            hostBook.acknowledge(owner,grant.id(),"APPLIED");
            handler=h.contracts(hostBook);handler.advance(Map.of("job",m));assertEquals(carry,m.getCurrentStage());
            if(!warehouse){
                assertNull(handler.choice("job",m,owner,owner));h.targetDocked=false;
                var handover=handler.choice("job",m,owner,owner);assertNotNull(handover);
                handler.execute("job",m,owner,owner,handover.id());assertEquals(completed,m.getCurrentStage());
            }
            if(warehouse){
                var success=new BaseHubMission.HubMissionResult();success.success=true;FourPlayerFieldReviewTest.field(m,"result",success);
            }
            assertTrue(m.getResult().success);
            handler.advance(Map.of("job",m));h.contracts(hostBook).advance(Map.of("job",m));
            assertTrue(hostBook.pending("H").isEmpty());
            assertEquals(37000,hostBook.pending(owner).stream().filter(e->e.kind().equals("CREDITS")).mapToInt(CareerTransfers.Effect::quantity).sum());
            assertEquals(700,hostBook.pending(owner).stream().filter(e->e.kind().equals("XP")).mapToInt(CareerTransfers.Effect::quantity).sum());
        })));
    }

    static Stream<Arguments> extractionFailures() {
        return Arrays.stream(ExtractionMission.Variation.values()).flatMap(variant->
                Stream.of("NO_MARINES","LATE_WITNESS","DECIVILIZED").map(mode->Arguments.of(variant,mode)));
    }

    @ParameterizedTest @MethodSource("extractionFailures")
    void extractionFailureOrTimeoutNeverTurnsAnOldPermitIntoCustody(ExtractionMission.Variation variant,String mode) throws Exception {
        var host=new Port("H",false);
        var guest=new Port("A",true);
        Global.setSector(host.sector);
        var original=(ExtractionMission)mission(host,false);
        NativeContactProductionLifecycleTest.field(ExtractionMission.class,original,"variation",variant);
        FourPlayerFieldReviewTest.field(original,"doNotEndMission",false);
        original.setSuccessStage(ExtractionMission.Stage.COMPLETED);
        original.addFailureStages(ExtractionMission.Stage.FAILED);
        original.addNoPenaltyFailureStages(ExtractionMission.Stage.FAILED_DECIV);
        original.connectWithMarketDecivilized(ExtractionMission.Stage.EXTRACT,ExtractionMission.Stage.FAILED_DECIV,host.pair[0]);
        original.setTimeLimit(ExtractionMission.Stage.FAILED,ExtractionMission.MISSION_DAYS,null,ExtractionMission.Stage.RETURN);
        original.setRepPersonChangesVeryLow();
        original.setRepFactionChangesVeryLow();
        var roster=Map.<String,IntelInfoPlugin>of("job",original);
        var transfers=new CareerTransfers(host.save,"H");
        var handler=host.contracts(transfers);
        assertTrue(handler.assign("job",original,"A"));
        var action=handler.choice("job",original,"A","A");
        handler.execute("job",original,"A","A",action.id());
        var permit=transfers.pending("A").get(0);

        Global.setSector(guest.sector);
        var pocket=new CareerTransfers(guest.save,"A");
        assertEquals("WAIT",pocket.apply("A",permit,guest.personal));
        if (mode.equals("NO_MARINES")) {
            var listener=guest.listeners.getListeners(MarketRaidObjective.class).get(0);
            var goals=new ArrayList<GroundRaidObjectivePlugin>();
            listener.modifyRaidObjectives(guest.pair[0],guest.sites[0],goals,RaidType.VALUABLE,10,9);
            assertEquals(1,goals.size());
            var target=goals.get(0);
            target.setMarinesAssigned(target.getMarinesRequired()-1);
            var failed=new GroundRaidObjectivesListener.RaidResultData();
            failed.market=guest.pair[0];failed.entity=guest.sites[0];failed.type=RaidType.VALUABLE;failed.objectives=goals;
            failed.xpGained=new NativeOperation().resolve(guest.dialog,goals);
            assertEquals(0,failed.xpGained);
            listener.reportRaidObjectivesAchieved(failed,guest.dialog,Map.of());
            assertEquals("WAIT",pocket.apply("A",permit,guest.personal));
        }

        Global.setSector(host.sector);
        if (mode.equals("DECIVILIZED")) {
            host.targetDecivilized=true;
            host.targetInEconomy=false;
            original.checkStageChangesAndTriggers(null,null);
            assertEquals(ExtractionMission.Stage.FAILED_DECIV,original.getCurrentStage());
        } else {
            if (mode.equals("LATE_WITNESS")) {
                transfers.acknowledge("A",permit.id(),"APPLIED");
                var journal=CareerBoard.table(host.save,"marketRaidContracts");
                var saved=coop.net.CoopJson.parseObject(journal.get("job"));
                saved.put("state","WITNESS");
                journal.put("job",coop.compat.CoopNexCommandLedger.json(saved));
            }
            FourPlayerFieldReviewTest.field(original,"elapsed",ExtractionMission.MISSION_DAYS+1f);
        }
        var reloaded=new CareerTransfers(host.save,"H");
        handler=host.contracts(reloaded);
        handler.advance(roster);
        assertEquals(mode.equals("DECIVILIZED")?ExtractionMission.Stage.FAILED_DECIV:ExtractionMission.Stage.FAILED,original.getCurrentStage());
        assertFalse(original.getResult().success);
        assertFalse(host.memory.getBoolean("$extr_needToReturn"));
        assertTrue(handler.choices("job",original,"A","A").isEmpty());
        assertTrue(handler.choices("job",original,"B","A").isEmpty());
        assertEquals(mode.equals("DECIVILIZED")?0:2,
                reloaded.pending("A").stream().filter(e->e.kind().equals(CoopGuestMilitaryBountyStanding.KIND)).count());
        for (var seat:FourPlayerCareerOrdersTest.ROOM) {
            assertTrue(reloaded.pending(seat).stream().noneMatch(e->e.kind().equals("CREDITS")||e.kind().equals("XP")));
            if (!seat.equals("A")) assertTrue(reloaded.pending(seat).isEmpty());
        }
        var removal=reloaded.pending("A").stream().filter(e->e.kind().equals(MarketRaidObjective.WITHDRAW)).findFirst().orElseThrow();
        Global.setSector(guest.sector);
        assertEquals("APPLIED",pocket.apply("A",removal,guest.personal));
        assertEquals("REFUSED",new CareerTransfers(guest.save,"A").apply("A",permit,guest.personal));
    }
    @TestFactory Stream<DynamicTest> parleyChargesOnlyTheActorAndRefundsAnExpiredQuote(){
        return Stream.of("A","B","C").flatMap(actor->Stream.of("jabr","extr").flatMap(family->Stream.of(false,true).map(expired->
                DynamicTest.dynamicTest(actor+" "+family+" expired="+expired,()->{
            var h=new Port("H",false);Global.setSector(h.sector);
            boolean jail=family.equals("jabr");
            BaseHubMission m=jail?new JailbreakMission():new ExtractionMission();m.setMissionId(family);
            Object from=jail?JailbreakMission.Stage.JAILBREAK:ExtractionMission.Stage.EXTRACT;
            Object carry=jail?JailbreakMission.Stage.RETURN:ExtractionMission.Stage.RETURN;
            Object done=jail?JailbreakMission.Stage.COMPLETED:ExtractionMission.Stage.COMPLETED;
            String ref="$"+family+"_ref", target="$"+family+"_target", pickup="$"+family+"_needToReturn";
            h.save.put(NativeCareerMissions.REFERENCES,Map.of("job",m));h.giver.set(ref,m);h.memory.set(ref,m);h.memory.set(target,true);
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"market",h.pair[0]);
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"storyCost",19000);
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"danger",MarketCMD.RaidDangerLevel.HIGH);
            if(!jail)NativeContactProductionLifecycleTest.field(m.getClass(),m,"variation",ExtractionMission.Variation.COLONY);
            FourPlayerFieldReviewTest.field(m,"currentStage",from);FourPlayerFieldReviewTest.field(m,"personOverride",h.issuer());
            if (jail) m.setSuccessStage(done);
            else FourPlayerFieldReviewTest.field(m,"doNotEndMission",true);
            m.connectWithMemoryFlag(from,carry,h.memory,pickup);
            m.setStageOnMemoryFlag(done,h.giver,"$"+family+"_completed");
            var ledger=new CareerTransfers(h.save,"room");var contracts=h.contracts(ledger);
            assertTrue(contracts.assign("job",m,actor));
            String action=contracts.choices("job",m,actor,actor).get(1).id();
            for(var other:FourPlayerCareerOrdersTest.ROOM) if(!other.equals(actor)){
                assertTrue(contracts.choices("job",m,other,actor).isEmpty());
                contracts.execute("job",m,other,actor,action);
            }
            h.memory.set(pickup,true);m.checkStageChangesAndTriggers(null,null);assertEquals(from,m.getCurrentStage());
            contracts.execute("job",m,actor,actor,action);
            var pay=ledger.pending(actor);assertEquals(1,pay.size());
            assertEquals("CREDITS",pay.get(0).kind());assertEquals(-19000,pay.get(0).quantity());
            var reloaded=h.contracts(ledger);var missions=Map.<String,IntelInfoPlugin>of("job",m);
            reloaded.advance(missions);assertEquals(from,m.getCurrentStage());
            ledger.acknowledge(actor,pay.get(0).id(),"APPLIED");reloaded.advance(missions);
            var charge=ledger.pending(actor);assertEquals(1,charge.size());
            assertEquals(NativeStoryPointReceipt.KIND,charge.get(0).kind());
            assertEquals(jail?NativeStoryPointReceipt.JAIL:NativeStoryPointReceipt.EXTRACTION,charge.get(0).item());
            assertEquals(-1,charge.get(0).quantity());
            if(expired)h.memory.unset(target);
            ledger.acknowledge(actor,charge.get(0).id(),"APPLIED");reloaded.advance(missions);reloaded.advance(missions);
            for(var other:FourPlayerCareerOrdersTest.ROOM)if(!other.equals(actor))assertTrue(ledger.pending(other).isEmpty());
            if(expired){
                assertEquals(from,m.getCurrentStage());
                assertEquals(Map.of("CREDITS",19000,NativeStoryPointReceipt.KIND,1),
                        ledger.pending(actor).stream().collect(Collectors.toMap(CareerTransfers.Effect::kind,CareerTransfers.Effect::quantity)));
            }else{
                assertEquals(carry,m.getCurrentStage());assertTrue(ledger.pending(actor).isEmpty());
                h.targetDocked=false;
                var deliver=reloaded.choices("job",m,actor,actor).get(0);
                reloaded.execute("job",m,actor,actor,deliver.id());assertEquals(done,m.getCurrentStage());
                if (jail) assertTrue(m.getResult().success);
            }
        }))));
    }
    @TestFactory Stream<DynamicTest> rescuedPeopleChangeHandsAcrossFourSeats() {
        return Stream.of("A","B","C").flatMap(from->FourPlayerCareerOrdersTest.ROOM.stream().filter(to->!to.equals(from))
                .flatMap(to->Stream.of(false,true).flatMap(jail->Stream.of(false,true).map(offline->DynamicTest.dynamicTest(
                        from+" -> "+to+" jail="+jail+" grace="+offline,()->{
            var h=new Port("H",false);Global.setSector(h.sector);
            var ledger=new CareerTransfers(h.save,"room");
            var mission=returning(h,ledger,from,jail);
            var missions=Map.<String,IntelInfoPlugin>of("job",mission);
            var owners=CareerBoard.table(h.save,"owners");
            var adapter=h.contracts(ledger);
            assertTrue(adapter.choices("job",mission,to,from).isEmpty());
            if (offline) {
                h.online.remove(from);adapter.advance(missions);
                h.now+=999;assertTrue(adapter.choices("job",mission,to,from).isEmpty());
                h.online.add(from);adapter.advance(missions);
                h.now+=2;assertTrue(adapter.choices("job",mission,to,from).isEmpty());
                h.online.remove(from);adapter.advance(missions);h.now+=1000;
            } else {
                var offer=adapter.choices("job",mission,from,from).get(0);
                assertTrue(offer.id().startsWith("MISSION_PORT_CUSTODY."));
                adapter.execute("job",mission,from,from,offer.id());
                var stale=adapter.choices("job",mission,to,from).get(0);
                var cancel=adapter.choices("job",mission,from,from).get(0);
                adapter.execute("job",mission,from,from,cancel.id());
                adapter.execute("job",mission,from,from,adapter.choices("job",mission,from,from).get(0).id());
                adapter.execute("job",mission,to,from,stale.id());assertEquals(from,owners.get("job"));
            }
            h.battling.add(from);assertTrue(adapter.choices("job",mission,to,from).isEmpty());h.battling.remove(from);
            var take=adapter.choices("job",mission,to,from).get(0);
            adapter.execute("job",mission,to,from,take.id());assertEquals(to,owners.get("job"));
            adapter=h.contracts(ledger);
            owners.put("job",from);adapter.advance(missions);assertEquals(to,owners.get("job"));
            adapter.execute("job",mission,from,to,take.id());assertEquals(to,owners.get("job"));
            h.targetDocked=false;
            for(String seat:FourPlayerCareerOrdersTest.ROOM)if(!to.equals(seat))assertTrue(adapter.choices("job",mission,seat,to).isEmpty());
            var deliver=adapter.choices("job",mission,to,to).get(0);
            assertEquals("MISSION_PORT_RETURN",deliver.id());
            adapter.execute("job",mission,to,to,deliver.id());
            assertEquals(jail?JailbreakMission.Stage.COMPLETED:ExtractionMission.Stage.COMPLETED,mission.getCurrentStage());
            var success=new BaseHubMission.HubMissionResult();success.success=true;FourPlayerFieldReviewTest.field(mission,"result",success);
            adapter.advance(missions);h.contracts(ledger).advance(missions);
            for(String seat:FourPlayerCareerOrdersTest.ROOM) {
                assertEquals(seat.equals(to)?37000:0,ledger.pending(seat).stream().filter(e->"CREDITS".equals(e.kind()))
                        .mapToInt(CareerTransfers.Effect::quantity).sum());
                assertEquals(seat.equals(to)?700:0,ledger.pending(seat).stream().filter(e->"XP".equals(e.kind()))
                        .mapToInt(CareerTransfers.Effect::quantity).sum());
            }
        })))));
    }

    @TestFactory Stream<DynamicTest> onlyTheCurrentCarrierCanSurrenderToTheOriginalMercenary() {
        return FourPlayerCareerOrdersTest.ROOM.stream().map(recipient->DynamicTest.dynamicTest(recipient+" mercenary",()->{
            var h=new Port("H",false);Global.setSector(h.sector);
            var ledger=new CareerTransfers(h.save,"room");
            String from="A".equals(recipient)?"B":"A";
            var mission=returning(h,ledger,from,true);
            var adapter=h.contracts(ledger);
            adapter.execute("job",mission,from,from,adapter.choices("job",mission,from,from).get(0).id());
            adapter.execute("job",mission,recipient,from,adapter.choices("job",mission,recipient,from).get(0).id());
            var values=ApiProxies.memory(new HashMap<>(Map.of("$fwt_ref",mission,"$jabr_ref",mission,"$fwt_wantsThing",true,
                    "$fwt_aggressive",true,"$fwt_missionFailTrigger","FWTDefaultFailTrigger","$fwt_payment","0",
                    "$fwt_originalFaction",Factions.MERCENARY,MemFlags.MEMORY_KEY_MAKE_HOSTILE,true)));
            var flags=(MemoryAPI)java.lang.reflect.Proxy.newProxyInstance(MemoryAPI.class.getClassLoader(),new Class<?>[]{MemoryAPI.class},
                    (proxy,method,args)->method.getName().equals("getRequired")?Set.of():method.invoke(values,args));
            var merc=proxy(CampaignFleetAPI.class,(n,a)->switch(n){
                case "isAlive" -> true;case "getContainingLocation" -> h.system;case "getLocation" -> h.point;
                case "getId" -> "original-merc";case "getFaction" -> h.faction;case "getMemoryWithoutUpdate" -> flags;default -> null;});
            h.patrols.add(merc);
            var comm=proxy(InteractionDialogAPI.class,(n,a)->n.equals("getInteractionTarget")?merc:null);
            assertTrue(CoopCareerIntel.blocksNativeStoryChoice(h.sector,comm,Map.of(),"fwt_accept"));
            assertFalse(CoopCareerIntel.blocksNativeStoryChoice(h.sector,comm,Map.of(),"cutCommLink"));
            flags.set("$jabr_ref",new JailbreakMission());assertEquals(1,adapter.choices("job",mission,recipient,recipient).size());
            flags.set("$jabr_ref",mission);
            var surrender=adapter.choices("job",mission,recipient,recipient).get(1);
            assertTrue(JailbreakMercenaryDeal.isChoice(surrender.id()));
            for(String seat:FourPlayerCareerOrdersTest.ROOM)if(!seat.equals(recipient))adapter.execute("job",mission,seat,recipient,surrender.id());
            assertEquals(JailbreakMission.Stage.RETURN,mission.getCurrentStage());
            mission.addFailureStages(JailbreakMission.Stage.FAILED);
            FourPlayerFieldReviewTest.field(mission,"doNotEndMission",false);
            adapter.execute("job",mission,recipient,recipient,surrender.id());
            assertEquals(JailbreakMission.Stage.FAILED,mission.getCurrentStage());assertFalse(mission.getResult().success);
            assertFalse(flags.getBoolean("$fwt_wantsThing"));assertTrue(flags.getBoolean(MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
            assertTrue(flags.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN));
            adapter=h.contracts(ledger);adapter.execute("job",mission,recipient,recipient,surrender.id());
            for(String seat:FourPlayerCareerOrdersTest.ROOM)assertTrue(ledger.pending(seat).stream().noneMatch(e->"CREDITS".equals(e.kind())||"XP".equals(e.kind())));
        }));
    }

    private BaseHubMission returning(Port h,CareerTransfers ledger,String actor,boolean jail) throws Exception {
        var mission=mission(h,jail);
        var adapter=h.contracts(ledger);
        assertTrue(adapter.assign("job",mission,actor));
        adapter.execute("job",mission,actor,actor,adapter.choices("job",mission,actor,actor).get(0).id());
        ledger.acknowledge(actor,ledger.pending(actor).get(0).id(),"APPLIED");
        adapter.advance(Map.of("job",mission));
        assertEquals(jail?JailbreakMission.Stage.RETURN:ExtractionMission.Stage.RETURN,mission.getCurrentStage());
        return mission;
    }

    private BaseHubMission mission(Port h,boolean jail) throws Exception {
        BaseHubMission mission=jail?new JailbreakMission():new ExtractionMission();
        String family=jail?"jabr":"extr";
        Object from=jail?JailbreakMission.Stage.JAILBREAK:ExtractionMission.Stage.EXTRACT;
        Object carry=jail?JailbreakMission.Stage.RETURN:ExtractionMission.Stage.RETURN;
        Object done=jail?JailbreakMission.Stage.COMPLETED:ExtractionMission.Stage.COMPLETED;
        mission.setMissionId(family);mission.setCreditReward(37000);mission.setXPReward(700);
        h.save.put(NativeCareerMissions.REFERENCES,Map.of("job",mission));h.giver.set("$"+family+"_ref",mission);h.memory.set("$"+family+"_ref",mission);
        NativeContactProductionLifecycleTest.field(mission.getClass(),mission,"market",h.pair[0]);
        NativeContactProductionLifecycleTest.field(mission.getClass(),mission,"danger",MarketCMD.RaidDangerLevel.HIGH);
        if(!jail)NativeContactProductionLifecycleTest.field(mission.getClass(),mission,"variation",ExtractionMission.Variation.COLONY);
        FourPlayerFieldReviewTest.field(mission,"currentStage",from);FourPlayerFieldReviewTest.field(mission,"personOverride",h.issuer());
        if (jail) mission.setSuccessStage(done);
        else FourPlayerFieldReviewTest.field(mission,"doNotEndMission",true);
        mission.connectWithMemoryFlag(from,carry,h.memory,"$"+family+"_needToReturn");
        mission.setStageOnMemoryFlag(done,h.giver,"$"+family+"_completed");
        return mission;
    }
    @TestFactory Stream<DynamicTest> expiredGrantCannotBeResumedAfterReorderedDelivery(){
        return Stream.of("A","B","C").flatMap(owner->Stream.of(true,false).map(cancelFirst->DynamicTest.dynamicTest(owner+" "+cancelFirst,()->{
            var world=new Port(owner,true);Global.setSector(world.sector);
            var book=new CareerTransfers(world.save,"room");
            var grant=new CareerTransfers.Effect("port.raid."+UUID.randomUUID(),owner,MarketRaidObjective.GRANT,"dcom",
                    new MarketRaidObjective.Terms("target","independent",MarketCMD.RaidDangerLevel.MEDIUM,5000).wire(),1);
            if(!cancelFirst)assertEquals("WAIT",book.apply(owner,grant,world.personal));
            assertEquals("APPLIED",book.apply(owner,MarketRaidObjective.withdrawal(grant),world.personal));
            assertEquals("REFUSED",book.apply(owner,grant,world.personal));assertTrue(world.registered.isEmpty());
        })));
    }
    @TestFactory Stream<DynamicTest> waitingForEightFieldOperationsDoesNotBlockOtherReceipts() {
        return FourPlayerCareerOrdersTest.ROOM.stream().map(owner->DynamicTest.dynamicTest(owner,()->{
            var book=new CareerTransfers(new LinkedHashMap<>(),"room");
            for(String seat:FourPlayerCareerOrdersTest.ROOM)for(int i=0;i<23;i++)
                book.queue(new CareerTransfers.Effect(seat+"."+i,seat,"CREDITS","","",1));
            var seen=new HashSet<String>();
            for(int page=0;page<3;page++)for(var effect:book.pending(owner)){assertEquals(owner,effect.player());seen.add(effect.id());}
            assertEquals(23,seen.size());assertEquals(8,book.pending(owner).size());
            for(String id:seen)book.acknowledge(owner,id,"APPLIED");
            assertTrue(book.pending(owner).isEmpty());
        }));
    }
}
