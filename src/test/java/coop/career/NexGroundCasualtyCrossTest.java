package coop.career;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.intel.groundbattle.IndustryForBattle;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;

public class NexGroundCasualtyCrossTest {
    private static final String OWNER_TAG="coop.ground.nativeSource.v1";

    @TestFactory Stream<DynamicTest> nativeArmyRecoveryRequiresTheSameActorUnitAndOrder(){
        return Stream.of("H","A","B","C").flatMap(owner->Stream.of("H","A","B","C").flatMap(claimant->
                Stream.of(0f,.5f).flatMap(rate->Stream.of(false,true).map(near->DynamicTest.dynamicTest(owner+"/"+claimant+"/"+rate+"/"+near,()->{
                    String row=NexGroundDeployment.casualty("paid-order",owner,"native-unit",37,5,rate,near);
                    int[] parts=NexGroundDeployment.recovery(row,"paid-order",claimant,"native-unit",100,15);
                    if(owner.equals(claimant))assertArrayEquals(new int[]{near?Math.round(37*rate):0,near?Math.round(5*rate):0},parts);
                    else assertNull(parts);
                    assertNull(NexGroundDeployment.recovery(row,"other-order",owner,"native-unit",100,15));
                    assertNull(NexGroundDeployment.recovery(row,"paid-order",owner,"other-unit",100,15));
                })))));
    }

    @AfterEach void clearMirrors(){CoopGuestMirrorHandle.clear();}

    @TestFactory Stream<DynamicTest> anOwnedDeploymentFollowsOnlyItsReconnectedPilot(){
        return Stream.of("A","B","C").flatMap(owner->Stream.of("live","offline","station","battle","jump","despawning","host","foreign").map(mode->
                DynamicTest.dynamicTest(owner+" rebind "+mode,()->{
            CoopGuestMirrorHandle.clear();
            var original=fleet(owner+"-old","");
            var current=fleet(owner+"-new",mode);
            var h=fleet("host","");
            var save=new HashMap<String,Object>();
            var unit=new Unit(original);
            String stampedOwner=mode.equals("foreign")?"different":owner;
            unit.data.put(OWNER_TAG,CoopNexCommandLedger.json(List.of(stampedOwner,original.getId())));
            var intel=new Battle(unit);
            save.put("coop.career.nexGroundBattleRefs.v1",Map.of("battle",intel));
            CareerBoard.table(save,"nexGroundDeployment").put("order",CoopNexCommandLedger.json(Map.ofEntries(
                    Map.entry("id","order"),Map.entry("actor",owner),Map.entry("battle","battle"),Map.entry("industry","site"),
                    Map.entry("quote","revision"),Map.entry("marines",70),Map.entry("supplies",2),Map.entry("state","DEPLOYED"),
                    Map.entry("unit",unit.id),Map.entry("withdrawalTurn",0),Map.entry("refundedMarines",0))));
            var sector=proxy(SectorAPI.class,(n,a)->switch(n){case "getPlayerFleet"->h;case "getPersistentData"->save;default->null;});
            var adapter=new NexGroundDeployment(sector,"H",new CareerTransfers(save,"room"),()->true);
            for(String observer:List.of("A","B","C"))if(!observer.equals(owner))CoopGuestMirrorHandle.publish(observer,fleet(observer,""));
            if(!mode.equals("offline"))CoopGuestMirrorHandle.publish(owner,mode.equals("host")?h:current);
            assertSame(mode.equals("live")||mode.equals("foreign")?current:null,NexGroundDeployment.recoveryFleet(sector,owner));
            assertEquals(!mode.equals("foreign"),NexGroundDeployment.sameUnitSource(unit.data,owner,original));
            adapter.observeTurn(intel,2,true);
            assertSame(mode.equals("live")?current:original,unit.getFleet());
            assertEquals(mode.equals("live")?1:0,unit.rebindings);
            assertEquals(!mode.equals("foreign"),NexGroundDeployment.sameUnitSource(unit.data,owner,unit.getFleet()));
            adapter.observeTurn(intel,3,true);
            assertEquals(mode.equals("live")?1:0,unit.rebindings);
        })));
    }

    private static CampaignFleetAPI fleet(String id,String mode){
        var location=proxy(LocationAPI.class,(n,a)->null);
        return proxy(CampaignFleetAPI.class,(n,a)->switch(n){
            case "getId"->id;case "isAlive"->true;case "isStationMode"->mode.equals("station");
            case "getContainingLocation"->location;case "isInHyperspaceTransition"->mode.equals("jump");
            case "isDespawning"->mode.equals("despawning");
            case "getBattle"->mode.equals("battle")?proxy(BattleAPI.class,(method,args)->null):null;default->null;
        });
    }

    public static final class Unit {
        public final String id="owned-unit";
        public final Map<String,Object> data=new HashMap<>();
        private CampaignFleetAPI fleet;
        int rebindings;
        Unit(CampaignFleetAPI fleet){this.fleet=fleet;}
        public boolean isPlayer(){return false;}
        public CampaignFleetAPI getFleet(){return fleet;}
        public void setFleet(CampaignFleetAPI target){fleet=target;rebindings++;}
        public boolean isWithdrawing(){return false;}
        public IndustryForBattle getDestination(){return null;}
    }

    public static final class Battle extends BaseIntelPlugin {
        private final List<Unit> units;
        Battle(Unit unit){units=List.of(unit);}
        public List<Unit> getAllUnits(){return units;}
    }
}
