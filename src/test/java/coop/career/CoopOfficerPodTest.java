package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.characters.*;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageSpecialInteraction.SalvageSpecialDialogPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.CryopodOfficerGen;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.SleeperPodsSpecial;
import com.fs.starfarer.api.ui.LabelAPI;
import coop.testing.ApiProxies;
import coop.save.CoopGuestFleetImage;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotFactory;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopOfficerPodTest {
    private final SectorAPI previous=Global.getSector();
    private final SettingsAPI settings=Global.getSettings();
    private final FactoryAPI factory=Global.getFactory();
    @BeforeEach void settings(){Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void reset(){Global.setSector(previous);Global.setSettings(settings);Global.setFactory(factory);}

    @TestFactory Stream<DynamicTest> oneOfficerAcrossFourSeats() {
        return FourPlayerCareerOrdersTest.ROOM.stream().map(owner->DynamicTest.dynamicTest(owner+" original pod",()->{
            var shared=new HashMap<String,Object>();
            var member=new Pod(owner);
            var replies=new ArrayList<Map<String,Object>>();
            SharedWreckSalvage.Route delayed=(attempt,verb)->{
                String result=SharedWreckSalvage.arbitrate(shared,owner,attempt,verb,true);
                if(!"CLAIM".equals(verb))return result;
                var reply=new LinkedHashMap<String,Object>(attempt.wire());reply.put("decision",result);replies.add(reply);
                return null;
            };
            var panel=member.open(delayed);
            assertFalse(panel.isDone());
            panel.optionSelected(null,SleeperPodsSpecial.OPEN);assertTrue(member.officers.isEmpty());assertEquals(1,replies.size());
            for(String other:FourPlayerCareerOrdersTest.ROOM) if(!other.equals(owner)) {
                var competitor=new Pod(other);
                var otherPanel=competitor.open((attempt,verb)->SharedWreckSalvage.arbitrate(shared,other,attempt,verb,true));
                otherPanel.optionSelected(null,SleeperPodsSpecial.OPEN);
                assertTrue(competitor.officers.isEmpty());assertFalse(otherPanel.isDone());
            }
            Global.setSector(member.sector);
            var salvage=new SharedWreckSalvage.Attempt("original-pod",UUID.randomUUID().toString(),"salPerform");
            assertEquals("DENIED",SharedWreckSalvage.arbitrate(shared,"observer",salvage,"CLAIM",true));
            SharedWreckSalvage.result(member.sector,"observer",replies.get(0));assertTrue(member.officers.isEmpty());
            SharedWreckSalvage.result(member.sector,owner,replies.get(0));
            var reopened=member.open(delayed);
            reopened.optionSelected(null,SleeperPodsSpecial.OPEN);assertTrue(reopened.isDone());
            assertEquals(1,member.officers.size());assertSame(member.officer,member.officers.get(0).getPerson());
            member.open(delayed).optionSelected(null,SleeperPodsSpecial.OPEN);assertEquals(1,member.officers.size());
            for(String other:FourPlayerCareerOrdersTest.ROOM)if(!other.equals(owner)){
                var observer=new Pod(other);
                var stale=observer.open((attempt,verb)->SharedWreckSalvage.arbitrate(shared,other,attempt,verb,true));
                stale.optionSelected(null,SleeperPodsSpecial.OPEN);assertTrue(stale.isDone());assertTrue(observer.officers.isEmpty());
            }
            assertEquals("GRANTED",SharedWreckSalvage.arbitrate(shared,"observer",salvage,"CLAIM",true));
        }));
    }

    @Test void aChangedNativeOfficerCannotConsumeTheReservationAndCargoPodsKeepStockHandling() throws Exception {
        var shared=new HashMap<String,Object>();var world=new Pod("A");
        var grants=new ArrayList<Map<String,Object>>();
        var panel=world.open((attempt,verb)->{
            var result=SharedWreckSalvage.arbitrate(shared,"A",attempt,verb,true);
            if(!"CLAIM".equals(verb))return result;
            var reply=new LinkedHashMap<String,Object>(attempt.wire());reply.put("decision",result);grants.add(reply);return null;
        });
        panel.optionSelected(null,SleeperPodsSpecial.OPEN);
        SharedWreckSalvage.result(world.sector,"A",grants.get(0));
        world.memory.set(MemFlags.SALVAGE_SPECIAL_DATA,new SleeperPodsSpecial.SleeperPodsSpecialData(SleeperPodsSpecial.SleeperSpecialType.CREW,2,3));
        panel.optionSelected(null,SleeperPodsSpecial.OPEN);
        assertTrue(world.officers.isEmpty());assertFalse(panel.isDone());
        assertFalse(CoopOfficerPod.available(world.sector,world.dialog,world.scopes,"A",(attempt,verb)->"GRANTED",()->true,false));
        var next=new SharedWreckSalvage.Attempt("original-pod",UUID.randomUUID().toString(),SharedWreckSalvage.OFFICER_POD);
        assertEquals("GRANTED",SharedWreckSalvage.arbitrate(shared,"B",next,"CLAIM",true));
    }

    @Test void aNativeOfficerAlreadyWrittenBeforeAnInterruptionIsNeverAddedTwice() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        var original = CareerAssetCheckpointTest.archiveOfficer();
        original.setId("original-cryopod-officer");
        original.setName(new FullName("Lyra","Reed", FullName.Gender.FEMALE));
        original.setFaction("player");
        original.setPersonality("steady");
        original.setPortraitSprite("graphics/portraits/portrait10.png");
        original.getStats().setLevel(4);
        original.getStats().setXP(280000);
        original.getStats().setSkillLevel("helmsmanship",2f);
        var issuer = new Pod("A", original);
        var guest = new Pod("A", original);
        var outbox = new ArrayList<SharedWreckSalvage.Attempt>();
        var guestPanel = guest.open((attempt, verb) -> {
            if ("DONE".equals(verb)) { outbox.add(attempt); return null; }
            return SharedWreckSalvage.arbitrate(issuer.sector,"A",issuer.fleet,attempt,verb,10);
        });
        guest.failAfterOfficerAdded = true;
        guestPanel.optionSelected(null, SleeperPodsSpecial.OPEN);
        assertEquals(1, guest.officers.size());
        assertSame(guest.officer, guest.officers.get(0).getPerson());
        assertEquals(1, guest.memory.getInt(CryopodOfficerGen.EXCEPTIONAL_OFFICERS_CREATED_KEY));
        assertEquals(1, outbox.size());
        var pending = outbox.get(0);
        var competitor = new SharedWreckSalvage.Attempt(pending.key(), UUID.randomUUID().toString(),
                SharedWreckSalvage.OFFICER_POD);
        assertEquals("DENIED", SharedWreckSalvage.arbitrate(issuer.sector,"B",issuer.fleet,competitor,"CLAIM",11));

        var before = new CareerAssetCheckpointTest.Assets("A",0);
        before.officers.addAll(guest.officers);
        WreckLootReceipts.restore(before.sector,"A",WreckLootReceipts.portable(guest.sector,"A")).run();
        var snapshot = CoopGuestSnapshotFactory.capture(before.sector,"room","A","Guest","campaign","seed",1_000);
        assertFalse(snapshot.getFleetImage().isEmpty());
        var after = new CareerAssetCheckpointTest.Assets("A",0);
        String result=CoopGuestFleetImage.restore(after.sector,CoopGuestSnapshot.decodeBody(snapshot.encodeBody()));
        assertEquals("",result);
        var restored=after.officers.get(0).getPerson();
        assertEquals(original.getId(),restored.getId());
        assertEquals(original.getNameString(),restored.getNameString());
        assertEquals("steady",restored.getPersonalityAPI().getId());
        assertEquals(4,restored.getStats().getLevel());
        assertEquals(280000L,restored.getStats().getXP());
        assertEquals(2f,restored.getStats().getSkillLevel("helmsmanship"));

        var reopened = new Pod("A", original);
        reopened.officers.addAll(after.officers);
        reopened.memory.set(CryopodOfficerGen.EXCEPTIONAL_OFFICERS_CREATED_KEY, 1);
        WreckLootReceipts.restore(reopened.sector,"A",WreckLootReceipts.portable(after.sector,"A")).run();
        SharedWreckSalvage.Route route = (attempt,verb) ->
                SharedWreckSalvage.arbitrate(issuer.sector,"A",issuer.fleet,attempt,verb,12);
        SharedWreckSalvage.flush(reopened.sector, "A", route);
        reopened.open(route).optionSelected(null, SleeperPodsSpecial.OPEN);
        assertEquals(List.of(restored),reopened.officers.stream().map(OfficerDataAPI::getPerson).toList());
        assertEquals(1,reopened.memory.getInt(CryopodOfficerGen.EXCEPTIONAL_OFFICERS_CREATED_KEY));
        assertEquals("TAKEN",SharedWreckSalvage.arbitrate(issuer.sector,"B",issuer.fleet,competitor,"CLAIM",13));
    }

    private static final class Pod {
        final String owner;
        final Map<String,Object> save=new HashMap<>();
        final MemoryAPI memory=ApiProxies.memory(new HashMap<>());
        final Map<String,MemoryAPI> scopes=Map.of(MemKeys.ENTITY,memory);
        final List<OfficerDataAPI> officers=new ArrayList<>();
        boolean failAfterOfficerAdded;
        final PersonAPI officer;
        final LocationAPI where=proxy(LocationAPI.class,(n,a)->null);
        final SectorEntityToken wreck=proxy(SectorEntityToken.class,(n,a)->switch(n){
            case "isAlive"->true;case "getId"->"original-pod";case "getCustomEntityType"->Entities.WRECK;
            case "getLocation"->new Vector2f();case "getContainingLocation"->where;case "getMemoryWithoutUpdate"->memory;default->null;
        });
        final FleetDataAPI roster=proxy(FleetDataAPI.class,(n,a)->switch(n){
            case "getOfficersCopy" -> new ArrayList<>(officers);
            case "addOfficer" -> {
                officers.add(CareerAssetCheckpointTest.archiveOfficerData((PersonAPI) a[0]));
                if (failAfterOfficerAdded) throw new IllegalStateException("offline interruption after native officer write");
                yield null;
            }
            default->null;
        });
        final CargoAPI cargo=proxy(CargoAPI.class,(n,a)->null);
        final CampaignFleetAPI fleet=proxy(CampaignFleetAPI.class,(n,a)->switch(n){
            case "isAlive" -> true;case "getLocation" -> new Vector2f();case "getContainingLocation" -> where;
            case "getCargo" -> cargo;case "getFleetData" -> roster;default->null;
        });
        final SectorAPI sector=proxy(SectorAPI.class,(n,a)->switch(n){
            case "getPersistentData" -> save;case "getPlayerFleet" -> fleet;case "getMemoryWithoutUpdate" -> memory;
            case "getRules" -> proxy(RulesAPI.class,(method,args)->method.equals("performTokenReplacement")?args[1]:null);
            case "getEntityById" -> "original-pod".equals(a[0])?wreck:null;default->null;
        });
        final TextPanelAPI text=proxy(TextPanelAPI.class,(n,a)->n.equals("addParagraph")?proxy(LabelAPI.class,(op,args)->null):null);
        final OptionPanelAPI options=proxy(OptionPanelAPI.class,(n,a)->null);
        InteractionDialogPlugin plugin;
        final InteractionDialogAPI dialog=proxy(InteractionDialogAPI.class,(n,a)->switch(n){
            case "getInteractionTarget"->wreck;case "getPlugin"->plugin;case "setPlugin"->{plugin=(InteractionDialogPlugin)a[0];yield null;}
            case "getTextPanel"->text;case "getOptionPanel"->options;default->null;
        });

        Pod(String owner) {
            this(owner,proxy(PersonAPI.class,(n,a)->switch(n){
                case "getId" -> owner+"-original-officer";case "getName" -> new FullName("Native","Officer",FullName.Gender.FEMALE);
                case "getStats" -> proxy(MutableCharacterStatsAPI.class,(method,args)->method.equals("getLevel")?4:null);default->null;
            }));
        }

        Pod(String owner, PersonAPI officer) {
            this.owner=owner;
            this.officer=officer;
            memory.set(MemFlags.SALVAGE_SPECIAL_DATA,new SleeperPodsSpecial.SleeperPodsSpecialData(SleeperPodsSpecial.SleeperSpecialType.OFFICER,officer));
        }

        SleeperPodsSpecial open(SharedWreckSalvage.Route route) throws Exception {
            Global.setSector(sector);
            plugin=proxy(InteractionDialogPlugin.class,(n,a)->n.equals("getMemoryMap")?scopes:null);
            assertTrue(CoopOfficerPod.available(sector,dialog,scopes,owner,route,()->true,true));
            var field=SalvageSpecialDialogPlugin.class.getDeclaredField("special");field.setAccessible(true);
            return (SleeperPodsSpecial)field.get(plugin);
        }
    }
}
