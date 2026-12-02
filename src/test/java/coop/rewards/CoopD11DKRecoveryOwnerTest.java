package coop.rewards;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.fleet.CoopGuestMirrorHandle;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DKRecoveryOwnerTest {
 @Test void remoteRecoveryIdentityIsSavedBeforeTheMirrorCanBeRemoved(){try(var r=new Rig()){
  var ship=ship();var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(ship):null);var fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getFleetData"->data;case "isAlive"->true;case "getContainingLocation"->api(LocationAPI.class,(n,b)->null);default->null;});
  CoopGuestMirrorHandle.publish(r.gs.localPlayerId(),fleet);r.h.setRecoveryOwner(m->m==ship?new CoopSharedRewardService.RecoveryOwner(r.gs.localPlayerId(),"guest-original"):null);r.h.rememberLocalRecoveryFleet();
  CoopGuestMirrorHandle.clear();r.h.setRecoveryOwner(m->null);r.host.snapshot.add(ship);
  var owner=r.h.recoveryOwnerFor(ship);assertEquals(r.gs.localPlayerId(),owner.playerId());assertEquals("guest-original",owner.memberId());
 }finally{CoopGuestMirrorHandle.clear();}}
}
