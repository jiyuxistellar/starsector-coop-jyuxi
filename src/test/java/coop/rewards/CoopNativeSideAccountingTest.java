package coop.rewards;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import coop.combat.CoopBattleEntityId;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Controlled native probes. A difference is evidence for review, never a settlement pass. */
class CoopNativeSideAccountingTest {
    private final SettingsAPI settings=Global.getSettings();
    private final FactoryAPI factory=Global.getFactory();

    @BeforeEach void start(){
        Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("getFloat")?.25f:null));
        Global.setFactory(api(FactoryAPI.class,(m,a)->switch(m){
            case "createCrewComposition" -> crew(0);
            case "createCargo" -> cargo(new int[]{0});
            default -> null;
        }));
    }
    @AfterEach void end(){Global.setFactory(factory);Global.setSettings(settings);}

    static class Ledger extends FleetEncounterContext {
        void applyCost(EngagementResultForFleetAPI side){applyCREffect(side);}
        // Fix the otherwise random recoverable fraction. RC8 still chooses source and amount to remove.
        @Override protected float computeLossFraction(FleetMemberAPI member,EngagementResultForFleetAPI side,float hp,float damage){
            return .75f;
        }
    }
    static CrewCompositionAPI crew(float n) {
        var count=new float[]{n};
        return api(CrewCompositionAPI.class,(m,a)->switch(m){
            case "getCrew" -> count[0];
            case "removeAllCrew","clear" -> {count[0]=0;yield null;}
            case "setCrew" -> {count[0]=((Number)a[0]).floatValue();yield null;}
            case "addCrew" -> {count[0]+=((Number)a[0]).floatValue();yield null;}
            default -> null;
        });
    }
    static CargoAPI cargo(int[] count) {
        return api(CargoAPI.class,(m,a)->switch(m){
            case "removeItems" -> {assertEquals("crew",a[1]);count[0]-=((Number)a[2]).intValue();yield null;}
            case "getMaxPersonnel" -> 1000f;
            case "getTotalCrew","getCrew" -> count[0];
            case "getStacksCopy" -> List.of();
            case "getCredits" -> new com.fs.starfarer.api.util.MutableValue(0);
            default -> null;
        });
    }
    static CampaignFleetAPI fleet(int[] count,boolean local){
        var cargo=cargo(count);
        var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of():null);
        return api(CampaignFleetAPI.class,(m,a)->switch(m){
            case "getCargo"->cargo;case "isPlayerFleet"->local;case "getFleetData"->data;default->null;
        });
    }
    static EngagementResultForFleetAPI side(CampaignFleetAPI fleet,FleetMemberAPI member,String branch){
        return api(EngagementResultForFleetAPI.class,(m,a)->switch(m){
            case "getFleet" -> fleet;
            case "getReserves","getDisabled","getRetreated","getDeployed","getDestroyed" ->
                    m.equals("get"+branch)?List.of(member):List.of();
            default -> null;
        });
    }
    @ParameterizedTest @ValueSource(strings={"Deployed","Retreated","Reserves"})
    void g01RuntimeProbeSeparatesNativeDeploymentExpenseFromTheSealedReceipt(String branch){
        try(var r=new CoopSharedRewardServiceTest.Rig()){
            float[] cr={.7f};
            var tracker=api(RepairTrackerAPI.class,(m,a)->switch(m){
                case "getCR","getBaseCR"->cr[0];
                case "applyCREvent"->{cr[0]+=(float)a[0];yield null;}
                default->null;
            });
            var member=api(FleetMemberAPI.class,(m,a)->switch(m){
                case "getId"->"original";case "getRepairTracker"->tracker;case "getDeployCost"->.10f;default->null;
            });
            var nativeSide=fleet(new int[]{258},false);
            var b=api(BattleAPI.class,(m,a)->m.equals("getSourceFleet")?nativeSide:null);
            var owner=r.gs.localPlayerId();
            var binding=new CoopEncounterRecovery(r.hs);
            var origin=binding.bind(b,"G01",Set.of(r.hs.localPlayerId(),owner),"",false);
            if(!branch.equals("Reserves"))binding.observe(b,"G01",new CoopBattleEntityId(owner,"original").wireKey(),
                    Coop274RecoverySettlementTest.ship(member,new boolean[]{false}));
            var sealed=binding.finish(origin);
            var nativeCode=new Ledger();nativeCode.setBattle(b);
            var side=side(nativeSide,member,branch);
            var result=api(com.fs.starfarer.api.combat.EngagementResultAPI.class,(m,a)->switch(m){
                case "getBattle"->b;case "getLoserResult"->side;default->null;
            });
            if(!branch.equals("Reserves"))assertTrue(binding.readiness(result).get(0).contains(
                    "rawCR=0.7 deployCost=0.1 destroyed=false disabled=false source=other memberCrew=? sourceCrew=258"));
            nativeCode.applyCost(side);
            float expected=switch(branch){case "Deployed"->.60f;case "Retreated"->.575f;default->.70f;};
            assertEquals(expected,cr[0],.0001f);
            assertSame(sealed,binding.finish(origin));
            if(!branch.equals("Reserves"))assertTrue(binding.readiness(result).get(0).contains(
                    "nativeCR="+cr[0]+" sealedCR=0.7 rawCR="+cr[0]));
            if(branch.equals("Reserves"))assertTrue(sealed.get(0).survivors().isEmpty());
            else assertEquals(.7f,sealed.get(0).survivors().get(0).cr());
            System.out.println("G01 CONTROLLED "+branch+" native="+cr[0]+" sealed="+sealed.get(0).survivors());
        }
    }
    @ParameterizedTest @ValueSource(strings={"mirror","host","none"})
    void g19NativeCasualtyDebitsOnlyTheFleetReportedAsSource(String kind){
        int[] host={258},guest={258};
        var h=fleet(host,true);var a=fleet(guest,false);
        var original=crew(34);
        var hp=api(FleetMemberStatusAPI.class,(m,x)->null);
        var member=api(FleetMemberAPI.class,(m,x)->switch(m){
            case "getId"->"a361";case "getCrewComposition"->original;case "getStatus"->hp;default->null;
        });
        var battle=api(BattleAPI.class,(m,x)->switch(m){
            case "getSourceFleet"->kind.equals("none")?null:kind.equals("host")?h:a;
            case "getPlayerSide"->List.of(h,a);default->null;
        });
        var context=new Ledger();context.setBattle(battle);
        context.calculateAndApplyCrewLosses(side(h,member,"Destroyed"),true);
        assertEquals(kind.equals("host")?224:258,host[0]);
        assertEquals(kind.equals("mirror")?224:258,guest[0]);
        System.out.println("G19 CONTROLLED source="+kind+" H="+host[0]+" mirror="+guest[0]);
    }
}
