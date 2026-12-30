package coop.net;

import static coop.net.CoopMessages.*;
import static org.junit.jupiter.api.Assertions.*;

/** A wire peer for older one-sided fixtures. The staged frame cannot grant a lease. */
final class ResumeExchange {
    static boolean proposal(Message m) {
        return m.type()==Type.SESSION_RESUME_ACCEPT && "PROPOSE".equals(payload(m).optionalString("resumeStep",""));
    }
    static Message applied(Message offer, String id, String original) {
        assertTrue(proposal(offer));
        var fields=payload(offer);
        String installed=fields.requiredString("peerSessionId");
        assertNotEquals(original,installed);
        assertEquals(installed,fields.requiredString("installed"));
        var request=withResumePeerLease(sessionResumeRequest(offer.sessionId(),offer.seq()+1,
                offer.sentAtMillis(),id),original);
        return resumeStep(request,"APPLIED",fields.requiredString("grantId"),installed).withSenderId(id);
    }
    static Message phase(Message m,String phase) {
        var lease=payload(m).optionalString("peerSessionId","");
        if(lease.isEmpty()) {
            lease="renewed-"+m.seq();
            m=withResumePeerLease(m,lease);
        }
        return resumeStep(m,phase,"offer-"+m.seq(),lease);
    }
}
