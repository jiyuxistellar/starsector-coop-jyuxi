package coop.compat;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopNexWorldgenProfileTest {
 private Map<String,Object> fields(){Map<String,Object> m=new HashMap<>();for(String f:CoopNexWorldgenProfile.FIELDS)m.put(f,1);return m;}
 @Test void sharedChangesMatterAndPersonalChoicesAreExcluded(){var m=fields();String original=CoopNexWorldgenProfile.canonical(m);m.put("startingFleet","different");assertEquals(original,CoopNexWorldgenProfile.canonical(m));m.put("numSystems",20);assertNotEquals(original,CoopNexWorldgenProfile.canonical(m));}
 @Test void factionOrderIsCanonicalAndMissingFieldsFail(){var m=fields();m.put("factions",new LinkedHashMap<>(Map.of("b",false,"a",true)));String a=CoopNexWorldgenProfile.canonical(m);m.put("factions",new TreeMap<>(Map.of("a",true,"b",false)));assertEquals(a,CoopNexWorldgenProfile.canonical(m));m.remove("skipStory");assertThrows(IllegalArgumentException.class,()->CoopNexWorldgenProfile.canonical(m));}
 @Test void suppliedNexHasAllTwentySixAuditedFields()throws Exception{Class<?> c=Class.forName("exerelin.campaign.ExerelinSetupData");assertNotNull(c.getMethod("getInstance"));assertEquals(26,CoopNexWorldgenProfile.FIELDS.size());for(String f:CoopNexWorldgenProfile.FIELDS)assertNotNull(c.getField(f));}
}
