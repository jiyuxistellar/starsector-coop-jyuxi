package coop.campaign;
import org.junit.jupiter.api.Test;

import java.nio.file.*;
import java.util.*;
import java.security.MessageDigest;
import javax.imageio.ImageIO;
import static org.junit.jupiter.api.Assertions.*;
/** Preload integrity checks. These do not start OpenGL or certify Windows gameplay. */
class CoopD11DSPreloadResourceTest {
 static final Path FIXTURES=Path.of("src/test/resources/coop/d11ds");
 @Test void everyDeclaredHullmodSpriteResolvesToNativeOrPackagedResource()throws Exception{
  var resources=new HashSet<>(Files.readAllLines(FIXTURES.resolve("native-hullmod-resources.txt")));
  var rows=csv(Files.readString(Path.of("data/hullmods/hull_mods.csv")));assertTrue(rows.size()>1);
  int spriteIndex=rows.get(0).indexOf("sprite"),idIndex=rows.get(0).indexOf("id");assertTrue(spriteIndex>=0&&idIndex>=0);
  for(int i=1;i<rows.size();i++){var row=rows.get(i);var sprite=row.get(spriteIndex);assertTrue(resources.contains(sprite)||Files.isRegularFile(Path.of(sprite)),"unresolvable preload sprite for "+row.get(idIndex)+": "+sprite);}

 }
 @Test void theIncorrectHullmodIdBasedFilenameDoesNotExistInNativeResources()throws Exception{
  var resources=Files.readAllLines(FIXTURES.resolve("native-hullmod-resources.txt"));assertFalse(resources.contains("graphics/hullmods/expanded_cargo_holds.png"));assertTrue(resources.contains("graphics/hullmods/expanded_cargo.png"));
 }
 @Test void actualNativeCargoIconDecodesAndMatchesRecordedBytes()throws Exception{
  var bytes=Base64.getMimeDecoder().decode(Files.readString(FIXTURES.resolve("expanded_cargo.png.base64.txt")));var image=ImageIO.read(new java.io.ByteArrayInputStream(bytes));assertNotNull(image);assertTrue(image.getWidth()>0&&image.getHeight()>0);
  assertEquals(Files.readString(FIXTURES.resolve("expanded_cargo.sha256")).trim(),HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
 }
 static List<List<String>> csv(String text){
  var result=new ArrayList<List<String>>();List<String> row=new ArrayList<>();var field=new StringBuilder();boolean quoted=false;
  for(int i=0;i<text.length();i++){char c=text.charAt(i);
   if(quoted){if(c=='"'){if(i+1<text.length()&&text.charAt(i+1)=='"'){field.append('"');i++;}else quoted=false;}else field.append(c);}
   else if(c=='"')quoted=true;
   else if(c==','){row.add(field.toString());field.setLength(0);}
   else if(c=='\n'){row.add(field.toString());field.setLength(0);result.add(row);row=new ArrayList<>();}
   else if(c!='\r')field.append(c);
  }
  assertFalse(quoted,"unterminated quoted CSV field");if(field.length()>0||!row.isEmpty()){row.add(field.toString());result.add(row);}return result;
 }

}
