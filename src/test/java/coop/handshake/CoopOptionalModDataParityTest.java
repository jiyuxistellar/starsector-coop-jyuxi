package coop.handshake;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopOptionalModDataParityTest {
 @Test void allUploadedModTextDataIsCoveredAndLineEndingsNormalize(){
  assertEquals(119,CoopOptionalModDataParity.paths("nexerelin").size());
  assertEquals(3,CoopOptionalModDataParity.paths("lw_lazylib").size());
  assertEquals(23,CoopOptionalModDataParity.paths("MagicLib").size());
  for(String id:List.of("nexerelin","lw_lazylib","MagicLib")){
   var a=new LinkedHashMap<String,String>();var b=new LinkedHashMap<String,String>();var reads=new ArrayList<String>();
   CoopOptionalModDataParity.capture(id,a,(path,mod)->{assertEquals(id,mod);reads.add(path);return "setting=1\r\n";});
   CoopOptionalModDataParity.capture(id,b,(path,mod)->"setting=1\n");
   assertEquals(CoopOptionalModDataParity.paths(id),reads);assertEquals(a,b);
  }
 }
 @Test void oneChangedRuleOrConfigurationChangesTheHandshakeDigest(){
  for(String id:List.of("nexerelin","lw_lazylib","MagicLib")){
   var a=new LinkedHashMap<String,String>();var b=new LinkedHashMap<String,String>();
   String changed=CoopOptionalModDataParity.paths(id).get(0);
   CoopOptionalModDataParity.capture(id,a,(path,mod)->"same");
   CoopOptionalModDataParity.capture(id,b,(path,mod)->path.equals(changed)?"changed":"same");
   assertNotEquals(a,b);
  }
 }
 @Test void unreadableDataIsExplicitAndUnknownModsAreUnaffected(){
  var a=new LinkedHashMap<String,String>();CoopOptionalModDataParity.capture("nexerelin",a,(p,m)->null);
  assertTrue(a.get(CoopOptionalModDataParity.KEY).startsWith("UNAVAILABLE:optional-data:"));
  var b=new LinkedHashMap<String,String>();CoopOptionalModDataParity.capture("other",b,(p,m)->{fail("not an audited mod");return null;});assertTrue(b.isEmpty());
 }
}
