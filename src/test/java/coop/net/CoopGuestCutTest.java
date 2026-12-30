package coop.net;
import org.junit.jupiter.api.Test;
import java.util.*;
import coop.save.CoopGuestSnapshot;
import static org.junit.jupiter.api.Assertions.*;

class CoopGuestCutTest {
    final CoopGuestCut cut=new CoopGuestCut();
    static final String id="b07c8d54-3845-4562-9309-46d499f1fd34";
    String key=CoopSaveExchange.binding(id,"A","lease");
    static CoopGuestSnapshot snapshot(int supplies){
        var s=new CoopGuestSnapshot();s.setCampaignId("D3");s.setPlayerId("A");
        s.setCredits(269377);s.setCargo(List.of(new CoopGuestSnapshot.CargoStack("RESOURCES","supplies",supplies)));
        return s;
    }
    @Test void runningCampaignSupplyConsumptionAfterReceiptCannotPassAtWrite(){
        for(var delta:List.of(new int[]{198,195},new int[]{127,119})){
            assertTrue(cut.start("room",id,key,38388,0,snapshot(delta[0])));
            assertTrue(cut.hold("room","A","lease",9500));
            assertFalse(cut.commit("room","prior"));
            assertTrue(cut.commit("room",id));
            assertFalse(cut.commit("room",id));
            assertThrows(IllegalStateException.class,()->cut.verify(snapshot(delta[1])));
            assertDoesNotThrow(()->cut.verify(snapshot(delta[0])));
            cut.reset();
        }
    }
    @Test void retransmissionCannotRearmAfterAbortOrExtendSilence(){
        assertTrue(cut.start("r",id,key,9,1,snapshot(1)));
        cut.cancel("another",10);assertTrue(cut.active());
        cut.cancel(key,11);assertFalse(cut.active());
        assertFalse(cut.start("r",id,key,9,5,snapshot(1)));
        assertTrue(cut.start("r",id,key,12,6,snapshot(1)));
        assertTrue(cut.start("r",id,key,13,55000,snapshot(1)));
        assertFalse(cut.hold("r","A","lease",60006));
        assertFalse(cut.commit("r",id));
    }
    @Test void staleCommitCannotConsumeAnotherLeaseOrRoom(){
        cut.start("r",id,key,9,1,snapshot(1));
        assertFalse(cut.hold("r","A","rotated",5));
        assertFalse(cut.commit("r",id));
        assertTrue(cut.start("s",id,key,1,1,snapshot(2)));
        assertFalse(cut.commit("r",id));
        assertTrue(cut.commit("s",id));
        assertFalse(cut.start("s","other","k",2,2,snapshot(2)));
        cut.cancel(key,9);assertTrue(cut.writing());
        assertFalse(cut.hold("s","B","lease",3));
    }
    @Test void cancelledProbesOnlyAddressTheSeatsActuallyPolled(){
        var a=new CoopSaveExchange.Seat("lease",1,0);
        var ex=new CoopSaveExchange("r",id,"D","seed",Map.of("A",a,"B",a),()->0L);
        ex.probe("A",1);ex.probe("A",2);
        Map<String,String> out=new HashMap<>();ex.cancelProbes(out::put);
        assertEquals(Set.of("A"),out.keySet());
        assertTrue(out.get("A").contains(key));assertTrue(out.get("A").contains("abort"));
    }

    @Test void onlyTheCurrentOwnersProbeCanCarryCommissions() {
        var exchange=new CoopSaveExchange("r",id,"D","seed",Map.of("A",new CoopSaveExchange.Seat("lease",1,0)),()->0L);
        exchange.requireWorld("{\"relations\":\"d\",\"cursor\":\"epoch/1\"}");
        var rows=List.of(List.of("site33.95ef","comm_relay_makeshift","pirates","0|0|0|0|0"));
        var fields=CoopJson.parseObject(exchange.probe("A",13,"",rows));
        assertEquals(rows,CoopSaveExchange.commissions(key,13,"epoch/1",fields));
        assertThrows(IllegalStateException.class,()->CoopSaveExchange.commissions(key,14,"epoch/1",fields));
        assertThrows(IllegalStateException.class,()->CoopSaveExchange.commissions(key,13,"epoch/2",fields));
        assertThrows(IllegalStateException.class,()->CoopSaveExchange.commissions(
                CoopSaveExchange.binding(id,"A","newLease"),13,"epoch/1",fields));
        assertTrue(cut.newer("r",13));assertTrue(cut.start("r",id,key,13,1,snapshot(2)));
        cut.cancel(key,16);assertFalse(cut.newer("r",15));assertTrue(cut.newer("r",17));
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(longs={59000,59999,60000,60001,75000,89999,90000})
    void leaseChangeBetweenTwoFramesRequiresFreshVerdictAndExactOriginalAssets(long elapsed){
        var original=snapshot(33);
        assertTrue(cut.start("r",id,key,1613,0,original));
        cut.attest("A","g1",original);
        // First frame after the stall already has a replacement lease.
        assertFalse(cut.hold("r","A","next",elapsed));
        assertFalse(cut.commit("r",id));
        assertTrue(cut.parked());
        assertFalse(cut.retained("r","B",elapsed));
        assertFalse(cut.retained("foreign","A",elapsed));
        assertTrue(cut.retained("r","A",elapsed));
        var nonce=cut.ask("r","A","next",elapsed);
        assertFalse(nonce.isBlank());
        assertFalse(cut.confirm("r","A","lease",id,nonce,elapsed+1));
        assertFalse(cut.confirm("r","A","next","another",nonce,elapsed+1));
        assertTrue(cut.confirm("r","A","next",id,nonce,elapsed+1));
        assertFalse(cut.confirm("r","A","next",id,nonce,elapsed+1));
        assertThrows(IllegalStateException.class,()->cut.verifyRecovered("g1",snapshot(32)));
        assertThrows(IllegalStateException.class,()->cut.verifyRecovered("g2",original));
        assertDoesNotThrow(()->cut.verifyRecovered("g1",original));
        cut.finish();
        assertTrue(cut.done(id));
        assertFalse(cut.start("r",id,key,1618,elapsed+2,original));
    }

    @Test void evenAnUnexpectedProbeFromAnotherRoomCannotInterruptTheDiskWriter(){
        assertTrue(cut.start("r",id,key,1,0,snapshot(33)));
        assertFalse(cut.start("r","foreign",key,2,1,snapshot(33)));
        assertTrue(cut.commit("r",id));
        assertFalse(cut.start("r",id,key,3,2,snapshot(33)));
        assertFalse(cut.start("another","new","new-key",1,3,snapshot(12)));
        assertTrue(cut.writing());
        assertTrue(cut.hold("r","A","lease",90000));
        assertThrows(IllegalStateException.class,()->cut.verify(snapshot(12)));
        cut.finish();
        assertFalse(cut.canPrepare("r",id,4));
        assertTrue(cut.canPrepare("another","new",1));
    }

    @Test void completedCutCannotBeRearmedByItsProbeAfterAnotherPublication(){
        var original=snapshot(33);
        for(var batch:List.of(id,"next")){
            assertTrue(cut.start("r",batch,CoopSaveExchange.binding(batch,"A","lease"),
                    id.equals(batch)?1:3,0,original));
            assertTrue(cut.commit("r",batch));
            cut.finish();
        }
        assertFalse(cut.start("r",id,key,5,90000,original));
        assertFalse(cut.commit("r",id));
        assertTrue(cut.start("r","fresh",CoopSaveExchange.binding("fresh","A","lease"),6,90001,original));
    }

    @Test void aChangedOwnerOrInterruptedWriteCannotBeResumedThroughRotation(){
        for(boolean writing:List.of(false,true)){
            cut.reset();
            assertTrue(cut.start("r",id,key,1,0,snapshot(33)));
            cut.attest("A","g1",snapshot(33));
            if(writing)assertTrue(cut.commit("r",id));
            assertFalse(cut.hold("r",writing?"A":"B","new",1));
            assertFalse(cut.parked());
            assertEquals("",cut.ask("r","A","new",2));
        }
    }

    private void expired(){
        var data=snapshot(33);
        cut.start("r",id,key,1613,0,data);
        cut.attest("A","g1",data);
        assertTrue(cut.hold("r","A","lease",59999));
        assertFalse(cut.hold("r","A","lease",60000));
        assertTrue(cut.parked());
        assertTrue(cut.awaitingVerdict(60000));assertFalse(cut.awaitingVerdict(180000));
        assertFalse(cut.commit("r",id));
    }
    @Test void sb08FreshConfirmationCanWriteOnlyOnceAndStillChecksWorldAndWallet(){
        expired();
        String token=cut.ask("r","A","lease",67353);
        assertFalse(token.isEmpty());
        assertFalse(cut.confirm("r","B","lease",id,token,67354));
        assertFalse(cut.confirm("other","A","lease",id,token,67354));
        assertFalse(cut.confirm("r","A","wrong",id,token,67354));
        assertFalse(cut.confirm("r","A","lease",id,"stale",67354));
        assertFalse(cut.confirm("r","A","lease",id,token,72353));
        String renewed=cut.ask("r","A","new",72354);
        assertFalse(cut.confirm("r","A","new",id,token,72355));
        assertTrue(cut.confirm("r","A","new",id,renewed,72355));
        assertFalse(cut.confirm("r","A","new",id,renewed,72355));
        assertThrows(IllegalStateException.class,()->cut.verifyRecovered("g2",snapshot(33)));
        assertThrows(IllegalStateException.class,()->cut.verifyRecovered("g1",snapshot(32)));
        var next=snapshot(33);next.setCapturedAtMillis(72500);
        assertDoesNotThrow(()->cut.verifyRecovered("g1",next));
        cut.finish();
        assertFalse(cut.start("r",id,key,2000,90000,next));
        assertFalse(cut.confirm("r","A","new",id,renewed,73000));
    }
    @Test void expiredProbeCannotBeRearmedAndNewerBatchCancelsOldChallenge(){
        expired();
        var token=cut.ask("r","A","lease",67000);
        assertFalse(cut.start("r",id,key,1614,67001,snapshot(33)));
        assertTrue(cut.start("r","next","other",1616,67002,snapshot(35)));
        assertFalse(cut.confirm("r","A","lease",id,token,67003));
        assertTrue(cut.commit("r","next"));
    }
    @Test void sb08ResumeCannotUseEarlyVerdictOrKeepAnExpiredProofWhileWaitingForImage(){
        expired();
        String old=cut.ask("r","A","lease",67000);
        assertFalse(cut.permitChallenge(false));
        assertFalse(cut.confirm("r","A","lease",id,old,67001));
        assertTrue(cut.awaitingVerdict(72002));
        assertTrue(cut.permitChallenge(true));
        String fresh=cut.ask("r","A","lease",72003);
        assertNotEquals(old,fresh);
        assertFalse(cut.confirm("r","A","lease",id,old,72004));
        assertTrue(cut.confirm("r","A","lease",id,fresh,72004));
        assertFalse(cut.permitChallenge(true));
        assertFalse(cut.confirm("r","A","lease",id,fresh,72005));
        cut.reset();expired();
        assertFalse(cut.permitChallenge(false));
        assertTrue(cut.ask("r","A","lease",180000).isEmpty());
    }
    @Test void destroyedProofAndAbortedGenerationStayClosed(){
        expired();
        assertFalse(cut.retained("r","A",180000));
        var token=cut.ask("r","A","lease",67000);
        cut.cancel(key,1616);
        assertFalse(cut.confirm("r","A","lease",id,token,67001));
        assertFalse(cut.commit("r",id));
    }

    @Test void heldAccountMustKeepTheSameOrderAndActualAssetsUntilWrite() {
        assertTrue(cut.start("s",id,key,1,10,snapshot(33)));
        cut.rememberReceipt("a".repeat(64));
        assertTrue(cut.commit("s",id));
        cut.verify(snapshot(33));cut.verifyReceipt("a".repeat(64));
        assertThrows(IllegalStateException.class,()->cut.verify(snapshot(32)));
        assertThrows(IllegalStateException.class,()->cut.verifyReceipt(""));
        assertThrows(IllegalStateException.class,()->cut.verifyReceipt("b".repeat(64)));
    }
}
