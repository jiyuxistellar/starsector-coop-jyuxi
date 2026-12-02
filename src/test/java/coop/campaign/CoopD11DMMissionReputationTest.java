package coop.campaign;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.*;
import coop.net.*;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.campaign.CoopD11CWSharedReputationTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11DMMissionReputationTest {
    final SectorAPI old=Global.getSector();
    @AfterEach void restore(){Global.setSector(old);}
    static class Giver {
        float rel;boolean present;int writes;
        RelationshipAPI relationship=api(RelationshipAPI.class,(m,a)->switch(m){case "getRel"->rel;case "setRel"->{rel=(float)a[0];writes++;yield null;}default->null;});
        PersonAPI person=api(PersonAPI.class,(m,a)->switch(m){case "getId"->"task-giver";case "getRelToPlayer"->relationship;default->null;});
        Map<String,Object> data=new HashMap<>();
        SectorAPI sector=api(SectorAPI.class,(m,a)->switch(m){case "getPersistentData"->data;case "getImportantPeople"->api(ImportantPeopleAPI.class,(n,b)->n.equals("getPerson")&&present?person:null);default->null;});
    }
    @Test void generatedGiverRewardIsRetainedAndLaterAppliedInTwoThreeFourPlayerRooms(){
        for(int count=2;count<=4;count++){
            var room=new CoopD11CWSharedReputationTest.Room(count);var members=new ArrayList<CoopD11CWSharedReputationTest.Member>();members.add(room.host);members.addAll(room.guests);var worlds=new IdentityHashMap<CoopD11CWSharedReputationTest.Member,Giver>();for(var m:members)worlds.put(m,new Giver());
            var actor=room.guests.get(room.guests.size()-1);var own=worlds.get(actor);own.present=true;own.rel=.05f;Global.setSector(own.sector);actor.rep.onPlayerReputationChange(own.person,.05f);
            for(var packet:room.drain(actor)){Global.setSector(worlds.get(room.host).sector);room.host.rep.handle(packet.withSenderId(actor.session.localPlayerId()));}
            for(var packet:room.drain(room.host))for(var g:room.guests){Global.setSector(worlds.get(g).sector);g.rep.handle(packet.withSenderId(room.host.session.localPlayerId()));}
            for(var member:members){var w=worlds.get(member);w.present=true;Global.setSector(w.sector);member.rep=new CoopCampaignReplicator(member.net,member.session,()->200000L);member.rep.tickPlayerRepSync();assertEquals(.05f,w.rel,.0001f);}
        }
    }
    @Test void factionTaskRewardUsesExistingCanonicalSharingAndDoesNotMultiplyByPlayerCount(){var room=new CoopD11CWSharedReputationTest.Room(4);var actor=room.guests.get(1);actor.change("hegemony",.05f);room.submit(actor);room.broadcast();room.assertAll("hegemony",.05f);}
    @Test void repeatedCanonicalPersonUpdateSetsValueRatherThanAddingReward(){var room=new CoopD11CWSharedReputationTest.Room(3);var g=room.guests.get(0);var world=new Giver();world.present=true;Global.setSector(world.sector);var packet=CoopMessages.repDelta(room.host.session.sessionId(),20,1,"PERSON","task-giver",.05f,.05f);g.rep.handle(packet);g.rep.handle(packet);assertEquals(.05f,world.rel,.0001f);assertEquals(1,world.writes);}
}
