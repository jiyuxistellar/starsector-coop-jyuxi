package coop.colony;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

/** D3-02 refusal, anonymised snapshot payloads from the on-disk colony journal. */
class FacilityWitness789Test {
    static CoopColonyRecovery.Snapshot decode(String text) {
        String[] pair=text.strip().split("\n---\n");
        return new CoopColonyRecovery.Snapshot(CoopColonySync.decode(pair[0]),CoopColonyManagement.decode(pair[1]));
    }
    static final String H="""
H|baseline:system_15b5:planet_2|FOUNDED|system_15b5:planet_2|market_system_15b5:planet_2|player-H|Epsilon Warmunadoc I|player|5|false|FULL|true
C|hot|true
C|habitable|true
C|farmland_adequate|true
C|extreme_weather|true
C|organics_common|true
C|solar_array|true
C|population_5|true
C|comm_relay|true
C|nex_faction_condition|true
I|population
I|spaceport
I|patrolhq
I|battlestation
I|waystation
I|grounddefenses
I|mining
I|farming
I|commerce
S|local_resources
S|storage
S|open_market
---
H|baseline:system_15b5:planet_2|market_system_15b5:planet_2|player-H|false|false|false|false
I|population||false|NONE|||
I|spaceport||false|NONE|||
I|patrolhq||false|NONE|||
I|battlestation||false|NONE|||
I|waystation||false|NONE|||
I|grounddefenses||false|NONE|||
I|mining||false|NONE|||
I|farming||false|NONE|||
I|commerce||false|NONE|||
""";
    static final String A="""
H|baseline:system_15b5:planet_2|FOUNDED|system_15b5:planet_2|market_system_15b5:planet_2|player-A|Epsilon Warmunadoc I|player|5|false|FULL|true
C|hot|true
C|habitable|true
C|farmland_adequate|true
C|extreme_weather|true
C|organics_common|true
C|solar_array|true
C|population_5|true
C|luddic_majority|true
C|comm_relay|true
C|nex_faction_condition|true
I|population
I|spaceport
I|patrolhq
I|battlestation
I|waystation
I|grounddefenses
I|mining
I|farming
I|commerce
S|local_resources
S|storage
S|open_market
---
H|baseline:system_15b5:planet_2|market_system_15b5:planet_2|player-A|false|false|false|false
I|population||false|NONE|||
I|spaceport||false|NONE|||
I|patrolhq||false|NONE|||
I|battlestation||false|NONE|||
I|waystation||false|NONE|||
I|grounddefenses||false|NONE|||
I|mining||false|NONE|||
I|farming||false|NONE|||
I|commerce||false|NONE|||
""";
    static final String B="""
H|baseline:system_15b5:planet_2|FOUNDED|system_15b5:planet_2|market_system_15b5:planet_2|player-B|Epsilon Warmunadoc I|player|5|false|FULL|true
C|hot|true
C|habitable|true
C|farmland_adequate|true
C|extreme_weather|true
C|organics_common|true
C|solar_array|true
C|population_5|true
C|nex_faction_condition|true
C|comm_relay|true
I|population
I|spaceport
I|patrolhq
I|battlestation
I|waystation
I|grounddefenses
I|mining
I|farming
S|local_resources
S|storage
---
H|baseline:system_15b5:planet_2|market_system_15b5:planet_2|player-B|false|false|false|false
I|population||false|NONE|||
I|spaceport||false|NONE|||
I|patrolhq||false|NONE|||
I|battlestation||false|NONE|||
I|waystation||false|NONE|||
I|grounddefenses||false|NONE|||
I|mining||false|NONE|||
I|farming||false|NONE|||
""";

    @Test void exactCommercialDeltaIncludingNativeOpenMarket() {
        assertTrue(CoopColonyRecovery.onlyMissingCommerce(decode(B),decode(H)));
        assertFalse(CoopColonyRecovery.onlyMissingCommerce(decode(H),decode(B)));
        assertFalse(CoopColonyRecovery.onlyMissingCommerce(decode(A),decode(H)));
        for(String wrong:new String[]{H.replace("commerce||","commerce|alpha_core|"),H.replace("I|commerce||false","I|commerce||true"),
                H.replace("Warmunadoc","other"),H.replace("open_market","black_market"),
                H.replace("C|habitable|true","C|habitable|false"),H.replace("farming","mining")}) {
            assertNotEquals(H,wrong);
            assertFalse(CoopColonyRecovery.onlyMissingCommerce(decode(B),decode(wrong)));
        }
    }
}
