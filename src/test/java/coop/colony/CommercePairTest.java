package coop.colony;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.colony.FacilityWitness789Test.*;

/** D3-01 (H/B vs A) and the distinct D3-02 single-delta control. */
class CommercePairTest {
    private static final String H01=H.replace("C|comm_relay|true","C|luddic_majority|true\nC|comm_relay|true");
    private static final String A01=B.replace("player-B","player-A");

    @Test void exactHostPairIsDistinctFromCommerceAlone() {
        assertFalse(CoopColonyRecovery.onlyMissingCommerce(decode(A01),decode(H01)));
        assertTrue(CoopColonyRecovery.onlyMissingCommerceAndMajority(decode(A01),decode(H01)));
        assertTrue(CoopColonyRecovery.onlyMissingCommerce(decode(B),decode(H)));
        assertFalse(CoopColonyRecovery.onlyMissingCommerceAndMajority(decode(B),decode(H)));
        assertFalse(CoopColonyRecovery.onlyMissingCommerceAndMajority(decode(A),decode(H)));
        assertFalse(CoopColonyRecovery.onlyMissingCommerceAndMajority(decode(H01),decode(H01)));
    }

    @Test void editsOtherConditionsAndRoleReversalStayIsolated() {
        for (String t : new String[]{H01.replace("luddic_majority|true","luddic_majority|false"),
                H01.replace("luddic_majority","ruins_scattered"),H01.replace("C|hot|true","C|hot|false"),
                H01.replace("I|commerce||","I|commerce|gamma_core|"),H01.replace("planet_2","planet_3"),
                H01.replace("I|farming||false","I|farming||true"),H01.replace("S|open_market","S|black_market"),
                H01.replace("C|hot|true","C|hot|true\nC|luddic_majority|true"),
                H01.replace("FULL","NONE"),H01.replace("player|5","player|6")}) {
            assertNotEquals(t,H01);
            assertFalse(CoopColonyRecovery.onlyMissingCommerceAndMajority(decode(A01),decode(t)),t);
        }
        assertFalse(CoopColonyRecovery.onlyMissingCommerceAndMajority(decode(H01),decode(A01)));
    }
}
