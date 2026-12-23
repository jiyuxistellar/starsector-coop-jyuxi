package coop.career;

import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.career.NexColonyAdministration.Change.*;

class NexAdministrationCrossTest {
    @TestFactory Stream<DynamicTest> onlyTheFoundingSeatCanChangeAutonomy() {
        return FourPlayerCareerOrdersTest.ROOM.stream().flatMap(owner->FourPlayerCareerOrdersTest.ROOM.stream().map(actor->
            DynamicTest.dynamicTest("colonial owner "+owner+" / applicant "+actor,()->{
                for(boolean owned:List.of(false,true)) {
                    var expected=owner.equals(actor)?(owned?GRANT:REVOKE):null;
                    assertEquals(expected,NexColonyAdministration.eligible(actor,owner,true,owned,false,false,false,false));
                    assertNull(NexColonyAdministration.eligible(actor,owner,true,owned,true,false,false,false));
                }
                assertEquals(owner.equals(actor)?CEDE:null,NexColonyAdministration.eligible(actor,owner,false,true,false,true,false,true));
                assertNull(NexColonyAdministration.eligible(actor,owner,false,true,false,false,false,true));
            })));
    }
    @Test void onlyAFreeGovernorSlotWithPersonalCommissionAndNativeEligibilityCanBeBought() {
        for(String seat:FourPlayerCareerOrdersTest.ROOM) {
            assertEquals(BUY,NexColonyAdministration.eligible(seat,null,false,false,false,true,true,false));
            assertNull(NexColonyAdministration.eligible(seat,null,false,false,false,false,true,false));
            assertNull(NexColonyAdministration.eligible(seat,null,false,false,false,true,false,false));
            assertNull(NexColonyAdministration.eligible(seat,null,false,false,false,true,true,true));
        }
    }
    @Test void allNativeCancellationStagesAndChangedAllianceTerms() {
        for(int i=0;i<5;i++)assertEquals(List.of(1000,1000,670,330,0).get(i),NexDispatchNative.refundAtStage(i,1000));
        Object left=new Object(),right=new Object(),other=new Object();
        assertTrue(NexTimedProposals.compatible(null,null,null,null));
        assertTrue(NexTimedProposals.compatible(null,right,right,null));
        assertTrue(NexTimedProposals.compatible(left,right,left,right));
        assertFalse(NexTimedProposals.compatible(left,right,left,other));
        assertFalse(NexTimedProposals.compatible(left,left,left,left));
    }

    @Test void paidAggressionUsesTheNativeActionAndLimitsOnlyThePayersStanding() {
        for (var kind : NexPersonalDispatches.Kind.values()) {
            assertEquals(kind == NexPersonalDispatches.Kind.RAID, NexDispatchNative.scopedRaid(kind));
        }
        assertEquals(com.fs.starfarer.api.campaign.RepLevel.HOSTILE,
                NexPersonalDispatches.standingLimit(NexPersonalDispatches.Kind.BASESTRIKE));
        assertEquals(com.fs.starfarer.api.campaign.RepLevel.INHOSPITABLE,
                NexPersonalDispatches.standingLimit(NexPersonalDispatches.Kind.BLOCKADE));
        assertNull(NexPersonalDispatches.standingLimit(NexPersonalDispatches.Kind.DEFENSE));
        var transfers = new CareerTransfers(new java.util.HashMap<>(), "host");
        for (String actor : List.of("A", "B", "C")) {
            var id = "dispatch.standing." + CareerBoard.hash(actor);
            var effect = new CareerTransfers.Effect(id, actor, NexPersonalDispatches.STANDING, "independent", "HOSTILE", 1);
            transfers.queue(effect);
            transfers.acknowledge("H", effect.id(), "APPLIED");
            assertEquals(List.of(effect), transfers.pending(actor));
            transfers.acknowledge(actor, effect.id(), "APPLIED");
            assertTrue(transfers.pending(actor).isEmpty());
        }
        assertTrue(transfers.pending("H").isEmpty());
    }

    @Test void neutralRaidTermsSurviveTheWireAndNeverFollowAReplacementMarketOrDefender() {
        var defender=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.FactionAPI.class,(name,args)->null);
        var otherFaction=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.FactionAPI.class,(name,args)->null);
        var actual=new java.util.concurrent.atomic.AtomicReference<>(defender);
        java.util.function.BiFunction<String,Object[],Object> marketState=(name,args)->switch(name) {
            case "getId" -> "same-id";
            case "getFaction" -> actual.get();
            case "isInEconomy" -> true;
            default -> null;
        };
        var original=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.econ.MarketAPI.class,marketState);
        var duplicate=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.econ.MarketAPI.class,marketState);
        assertTrue(NexAuthorizedRaid.matchesTarget(original,original,defender,original));
        assertFalse(NexAuthorizedRaid.matchesTarget(original,duplicate,defender,original));
        assertFalse(NexAuthorizedRaid.matchesTarget(original,original,defender,duplicate));
        actual.set(otherFaction);
        assertFalse(NexAuthorizedRaid.matchesTarget(original,original,defender,original));

        var signed=java.util.Map.of("scopedRaid",1);
        var encoded=coop.compat.CoopNexCommandLedger.json(signed);
        assertTrue(NexPersonalDispatches.scopedOrder(coop.net.CoopJson.parseObject(encoded)));
        assertFalse(NexPersonalDispatches.scopedOrder(java.util.Map.of()));
    }

    @Test void mercenaryRetainerAndMissingShipsUseTheSameSignedNativeBalance() {
        assertEquals(25_000, NexPersonalMercenaries.netPayment(50_000, 0, .5f, .8f));
        assertEquals(25_000, NexPersonalMercenaries.netPayment(50_000, -10_000, .5f, .8f));
        assertEquals(17_000, NexPersonalMercenaries.netPayment(50_000, 10_000, .5f, .8f));
        assertEquals(-7_000, NexPersonalMercenaries.netPayment(50_000, 40_000, .5f, .8f));
    }

    @TestFactory Stream<DynamicTest> originalBuyerCommissionControlsTheNativeIntel() {
        return FourPlayerCareerOrdersTest.ROOM.stream().map(buyer->DynamicTest.dynamicTest("governor "+buyer,()->{
            var old=com.fs.starfarer.api.Global.getSector();
            try {
                var data=new java.util.HashMap<String,Object>();
                var values=new java.util.HashMap<String,Object>();
                var mem=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,(n,a)->switch(n){
                    case "getString","get"->values.get(a[0]);case "set"->{values.put((String)a[0],a[1]);yield null;}default->null;});
                boolean[] alive={true};
                var market=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.econ.MarketAPI.class,(n,a)->switch(n) {
                    case "getFactionId"->"hegemony";case "getMemoryWithoutUpdate"->mem;
                    case "isInEconomy"->alive[0];case "isPlayerOwned"->true;default->null;});
                var sector=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.SectorAPI.class,(n,a)->n.equals("getPersistentData")?data:null);
                com.fs.starfarer.api.Global.setSector(sector);
                var contracts=CareerBoard.table(data,"commissions");
                for(String seat:FourPlayerCareerOrdersTest.ROOM)
                    contracts.put(seat,coop.compat.CoopNexCommandLedger.json(java.util.Map.of("id","id-"+seat,"player",seat,"faction","hegemony")));
                var reasons=new java.util.ArrayList<exerelin.campaign.intel.BuyColonyIntel.Status>();
                var intel=new NexColonyAdministration.PersonalGovernorship(market,buyer,"id-"+buyer) {
                    @Override public void cancel(Status why){reasons.add(why);}
                };
                for(String seat:FourPlayerCareerOrdersTest.ROOM)if(!seat.equals(buyer))contracts.remove(seat);
                intel.checkCancel();assertTrue(reasons.isEmpty());assertEquals(buyer,coop.colony.CoopColonyProvenance.owner(market));
                contracts.put(buyer,coop.compat.CoopNexCommandLedger.json(java.util.Map.of("id","renewed","player",buyer,"faction","hegemony")));
                intel.checkCancel();assertEquals(java.util.List.of(exerelin.campaign.intel.BuyColonyIntel.Status.RESIGNED_COMMISSION),reasons);
                alive[0]=false;intel.checkCancel();assertEquals(exerelin.campaign.intel.BuyColonyIntel.Status.DESTROYED,reasons.get(1));
            } finally {com.fs.starfarer.api.Global.setSector(old);}
        }));
    }
    @Test void onlyPlanetsHaveSharedMiningExhaustion() {
        var old=com.fs.starfarer.api.Global.getSettings();
        var json=new org.json.JSONObject();
        var array=new org.json.JSONArray();
        com.fs.starfarer.api.Global.setSettings(coop.testing.ApiProxies.proxy(com.fs.starfarer.api.SettingsAPI.class,(n,a)->switch(n){
            case "loadJSON","getMergedJSON","getMergedJSONForMod"->json;case "getMergedSpreadsheetDataForMod"->array;default->null;}));
        try {
        var idless=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.AsteroidAPI.class,(n,a)->null);
        var named=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.AsteroidAPI.class,(n,a)->n.equals("getId")?"named":null);
        for(var asteroid:List.of(idless,named)) {
            assertEquals("",NexMiningDepletion.depletionAddress(null,asteroid));
            assertEquals(0f,exerelin.campaign.MiningHelperLegacy.getExhaustion(asteroid));
        }
        var planet=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.PlanetAPI.class,(n,a)->n.equals("getId")?"mine":null);
        assertEquals("mine",NexMiningDepletion.depletionAddress(null,planet));
        } finally {com.fs.starfarer.api.Global.setSettings(old);}
    }


    @org.junit.jupiter.api.Test void anUnrelatedSavedIntelCannotCancelOrRefundAnotherPlayersDispatch(){
        var adapter=new NexDispatchNative();
        var other=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.comm.IntelInfoPlugin.class,(name,args)->null);
        assertNull(adapter.result(other,1000));assertNull(adapter.result(null,1000));
        assertEquals(-1,adapter.cancellationRefund(other,1000));assertEquals(-1,adapter.cancellationRefund(null,1000));
    }
}
