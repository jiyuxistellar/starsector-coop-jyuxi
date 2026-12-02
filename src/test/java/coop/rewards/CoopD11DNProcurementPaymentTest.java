package coop.rewards;
import com.fs.starfarer.api.impl.campaign.missions.ProcurementMission;
import com.fs.starfarer.api.impl.campaign.intel.ProcurementMissionIntel;
import coop.presence.CoopMissionResultAccess;
import org.junit.jupiter.api.Test;
import static coop.rewards.CoopD11DMNativeMissionAccessTest.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11DNProcurementPaymentTest {
    @Test void nativeRulePaymentUsesQuantityTimesAgreedUnitPrice()throws Exception{var mission=(ProcurementMission)blank(ProcurementMission.class);set(ProcurementMission.class,mission,"quantity",120);set(ProcurementMission.class,mission,"pricePerUnit",500);assertEquals(60000,CoopMissionResultAccess.procurementContractPayment(mission));}
    @Test void exactNativeQuantityAndPriceAreKeptRatherThanUsingMarketBaseCost()throws Exception{var mission=(ProcurementMission)blank(ProcurementMission.class);set(ProcurementMission.class,mission,"quantity",35);set(ProcurementMission.class,mission,"pricePerUnit",141);assertEquals(4935,CoopMissionResultAccess.procurementContractPayment(mission));}
    @Test void oldPublicProcurementUsesTheSameFloatToIntPaymentAsItsNativeCallback()throws Exception{var mission=(ProcurementMissionIntel)blank(ProcurementMissionIntel.class);set(ProcurementMissionIntel.class,mission,"baseReward",12345.9f);assertEquals(12345,CoopMissionResultAccess.procurementIntelPayment(mission));}
    @Test void impossibleOverflowDoesNotBecomeAValidPayment()throws Exception{var mission=(ProcurementMission)blank(ProcurementMission.class);set(ProcurementMission.class,mission,"quantity",Integer.MAX_VALUE);set(ProcurementMission.class,mission,"pricePerUnit",1000);assertThrows(ArithmeticException.class,()->CoopMissionResultAccess.procurementContractPayment(mission));}
}
