package coop.newgame;

import coop.testing.NexWorldgen300;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Finite preparation-protocol tests. No sockets, native world generation or player admission
 * are simulated here. Confirmation freshness and launch gating belong to the launcher tests. */
class CoopWorldSetupExchange302Test {
    private static final String TICKET="0123456789abcdef".repeat(4);
    private static final String OTHER_TICKET="fedcba9876543210".repeat(4);
    private static String nonce(int seat) {return String.format("%064x",seat+1);}

    private static JSONObject payload() throws Exception {
        return new JSONObject().put("seed","MN-987654321")
                .put("sectorSize","normal").put("starAge","mixed")
                .put("campaignId","fixture302-prepared-campaign")
                .put("nexWorldgen",NexWorldgen300.profile().encode())
                .put("coreVersion","0.2.102");
    }

    @Test void validNativeCreationProfileRoundTripsWithoutLosingAnyBytes() throws Exception {
        String expected=payload().toString();
        var host=new CoopWorldSetupExchange(TICKET,expected);
        String request=CoopWorldSetupExchange.request(TICKET,nonce(0));
        assertFalse(request.contains(TICKET),"wire requests prove possession without publishing the invitation ticket");
        String response=host.respond(request);
        assertNotNull(response);
        assertFalse(response.contains(TICKET));
        assertEquals(expected,CoopWorldSetupExchange.verify(TICKET,nonce(0),response));
        var received=new JSONObject(CoopWorldSetupExchange.verify(TICKET,nonce(0),response));
        assertEquals(NexWorldgen300.profile(),coop.config.CoopNexWorldgenData.decode(received.getString("nexWorldgen")));
        assertEquals("MN-987654321",received.getString("seed"));
        assertEquals("fixture302-prepared-campaign",received.getString("campaignId"));
    }

    @ParameterizedTest @ValueSource(ints={2,3,4})
    void twoThroughFourPlayersReceiveOneCoherentOfferWithIndependentChallenges(int players) throws Exception {
        String expected=payload().toString();
        var host=new CoopWorldSetupExchange(TICKET,expected);
        var responses=new ArrayList<String>();
        var nonces=new HashSet<String>();
        for(int seat=1;seat<players;seat++) {
            String challenge=nonce(seat);assertTrue(nonces.add(challenge));
            String response=host.respond(CoopWorldSetupExchange.request(TICKET,challenge));
            assertNotNull(response);responses.add(response);
            assertEquals(expected,CoopWorldSetupExchange.verify(TICKET,challenge,response));
        }
        assertEquals(players-1,responses.size());
        for(int i=0;i<responses.size();i++)for(int j=0;j<responses.size();j++)if(i!=j) {
            String wrongChallenge=nonce(j+1),response=responses.get(i);
            assertThrows(IllegalArgumentException.class,()->CoopWorldSetupExchange.verify(TICKET,wrongChallenge,response),
                    "a reply for one guest's request must not satisfy another request");
        }
    }

    @Test void changedRequestNonceOrProofNeverReleasesTheOffer() throws Exception {
        var host=new CoopWorldSetupExchange(TICKET,payload().toString());
        var changedNonce=new JSONObject(CoopWorldSetupExchange.request(TICKET,nonce(0))).put("nonce",nonce(1));
        assertNull(host.respond(changedNonce.toString()));
        var changedProof=new JSONObject(CoopWorldSetupExchange.request(TICKET,nonce(0))).put("proof","0".repeat(64));
        assertNull(host.respond(changedProof.toString()));
        var changedProtocol=new JSONObject(CoopWorldSetupExchange.request(TICKET,nonce(0))).put("coopWorldSetup",2);
        assertNull(host.respond(changedProtocol.toString()));
        assertNotNull(host.respond(CoopWorldSetupExchange.request(TICKET,nonce(0))),
                "one malformed attempt cannot consume the immutable offer for legitimate guests");
    }

    @Test void changedReplyBodyNonceProofAndProtocolAreRejected() throws Exception {
        var host=new CoopWorldSetupExchange(TICKET,payload().toString());
        String response=host.respond(CoopWorldSetupExchange.request(TICKET,nonce(0)));
        assertNotNull(response);
        var alteredPayload=payload().put("seed","MN-987654322").toString();
        for(var mutation:List.of(
                new JSONObject(response).put("payload",alteredPayload),
                new JSONObject(response).put("nonce",nonce(1)),
                new JSONObject(response).put("proof","0".repeat(64)),
                new JSONObject(response).put("coopWorldSetup",2))) {
            String changed=mutation.toString();
            assertThrows(IllegalArgumentException.class,()->CoopWorldSetupExchange.verify(TICKET,nonce(0),changed));
        }
        assertEquals(payload().toString(),CoopWorldSetupExchange.verify(TICKET,nonce(0),response));
    }

    @Test void anotherInvitationCannotReadOrAuthenticateThisRoomsOffer() throws Exception {
        var host=new CoopWorldSetupExchange(TICKET,payload().toString());
        assertNull(host.respond(CoopWorldSetupExchange.request(OTHER_TICKET,nonce(0))));
        String response=host.respond(CoopWorldSetupExchange.request(TICKET,nonce(0)));
        assertThrows(IllegalArgumentException.class,()->CoopWorldSetupExchange.verify(OTHER_TICKET,nonce(0),response));
    }

    @Test void requestAndResponseProofsCannotBeReusedInTheOppositeDirection() throws Exception {
        var host=new CoopWorldSetupExchange(TICKET,payload().toString());
        String request=CoopWorldSetupExchange.request(TICKET,nonce(0));
        String response=host.respond(request);
        assertNull(host.respond(response));
        assertThrows(IllegalArgumentException.class,()->CoopWorldSetupExchange.verify(TICKET,nonce(0),request));
    }

    @Test void invitationAndNonceMustBeCompleteCanonicalRandomValues() throws Exception {
        assertTrue(CoopWorldSetupExchange.validTicket(TICKET));
        for(String invalid:List.of("","x".repeat(64),"a".repeat(63),"a".repeat(65),TICKET.toUpperCase()," "+TICKET)) {
            assertFalse(CoopWorldSetupExchange.validTicket(invalid));
            String expected=payload().toString();
            assertThrows(IllegalArgumentException.class,()->new CoopWorldSetupExchange(invalid,expected));
            assertThrows(IllegalArgumentException.class,()->CoopWorldSetupExchange.request(invalid,nonce(0)));
            assertThrows(IllegalArgumentException.class,()->CoopWorldSetupExchange.request(TICKET,invalid));
        }
        assertFalse(CoopWorldSetupExchange.validTicket(null));
    }

    @Test void malformedAndOversizedInputCannotBeAcceptedAsAReadyOffer() throws Exception {
        var host=new CoopWorldSetupExchange(TICKET,payload().toString());
        for(String malformed:List.of("","{}","[]","{\"coopWorldSetup\":1}","{\"broken\":","x".repeat(2*1024*1024))) {
            assertNull(host.respond(malformed));
            assertThrows(IllegalArgumentException.class,()->CoopWorldSetupExchange.verify(TICKET,nonce(0),malformed));
        }
        for(String malformedPayload:List.of("","[]","{\"broken\":","x".repeat(2*1024*1024)))
            assertThrows(IllegalArgumentException.class,()->new CoopWorldSetupExchange(TICKET,malformedPayload));
        assertNull(host.respond(null));
        assertThrows(IllegalArgumentException.class,()->CoopWorldSetupExchange.verify(TICKET,nonce(0),null));
        assertThrows(IllegalArgumentException.class,()->new CoopWorldSetupExchange(TICKET,null));
    }

    @Test void payloadLimitUsesUtf8BytesAndOrdinaryUnicodeStillRoundTrips() throws Exception {
        String ordinary=payload().put("displayHint","房主准备好了，客机确认后生成世界。\n\\\"").toString();
        var host=new CoopWorldSetupExchange(TICKET,ordinary);
        assertEquals(ordinary,CoopWorldSetupExchange.verify(TICKET,nonce(0),host.respond(CoopWorldSetupExchange.request(TICKET,nonce(0)))));
        String byteOversize=new JSONObject().put("text","中".repeat(22000)).toString();
        assertTrue(byteOversize.length()<65536,"this input distinguishes character count from UTF-8 byte count");
        assertThrows(IllegalArgumentException.class,()->new CoopWorldSetupExchange(TICKET,byteOversize));
    }

    @Test void everySharedWorldChangeProducesANewConfirmationRevision() throws Exception {
        var original=payload();String raw=original.toString();String revision=CoopWorldSetupExchange.revision(raw);
        assertEquals(64,revision.length());
        assertEquals(revision,CoopWorldSetupExchange.revision(raw));
        assertEquals("44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a",CoopWorldSetupExchange.revision("{}"));
        for(var change:List.of(
                new JSONObject(raw).put("seed","MN-987654322"),
                new JSONObject(raw).put("sectorSize","small"),
                new JSONObject(raw).put("starAge","young"),
                new JSONObject(raw).put("campaignId","fixture302-another-campaign"),
                new JSONObject(raw).put("nexWorldgen",""),
                new JSONObject(raw).put("coreVersion","0.2.103")))
            assertNotEquals(revision,CoopWorldSetupExchange.revision(change.toString()));
        // A pure signed reply is a snapshot, not freshness confirmation. The launcher must
        // compare a newly fetched revision before launch; crypto alone cannot revoke old offers.
        var oldHost=new CoopWorldSetupExchange(TICKET,raw);
        String oldResponse=oldHost.respond(CoopWorldSetupExchange.request(TICKET,nonce(0)));
        var newHost=new CoopWorldSetupExchange(TICKET,new JSONObject(raw).put("campaignId","fixture302-reloaded").toString());
        String newResponse=newHost.respond(CoopWorldSetupExchange.request(TICKET,nonce(1)));
        String oldPayload=CoopWorldSetupExchange.verify(TICKET,nonce(0),oldResponse);
        String newPayload=CoopWorldSetupExchange.verify(TICKET,nonce(1),newResponse);
        assertNotEquals(CoopWorldSetupExchange.revision(oldPayload),CoopWorldSetupExchange.revision(newPayload));
    }
}
