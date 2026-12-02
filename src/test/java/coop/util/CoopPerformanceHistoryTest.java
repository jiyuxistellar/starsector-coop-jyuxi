package coop.util;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopPerformanceHistoryTest {
 @TempDir Path temp;
 static final Clock NOW=Clock.fixed(Instant.parse("2026-11-11T15:00:00Z"),ZoneOffset.UTC);
 CoopPerformanceHistory writer(String session){return new CoopPerformanceHistory(temp,512,session,NOW);}
 @Test void rotationKeepsBothGenerationsBoundedAndRepeatsEnvironmentAndUtcHeader()throws Exception{
  try(var h=writer("run-one")){for(int i=0;i<12;i++)h.append("ENV gcCollectors=[fixture]",List.of("STAGE sample="+i+" "+"x".repeat(100)));}
  for(String n:List.of(CoopPerformanceHistory.CURRENT,CoopPerformanceHistory.PREVIOUS)){
   Path p=temp.resolve(n);assertTrue(Files.size(p)<=512);String s=Files.readString(p);
   assertTrue(s.startsWith("2026-11-11T15:00:00Z SESSION=run-one"));assertTrue(s.contains("ENV gcCollectors=[fixture]"));
  }
 }
 @Test void reopenAppendsNewRunBoundaryAndCloseCannotReopen()throws Exception{
  var first=writer("one");first.append("ENV",List.of("STAGE first"));first.close();byte[] saved=Files.readAllBytes(temp.resolve(CoopPerformanceHistory.CURRENT));
  first.append("ENV",List.of("late"));assertArrayEquals(saved,Files.readAllBytes(temp.resolve(CoopPerformanceHistory.CURRENT)));
  try(var next=writer("two")){next.append("ENV",List.of("STAGE second"));}
  String body=Files.readString(temp.resolve(CoopPerformanceHistory.CURRENT));assertTrue(body.contains("SESSION=one"));assertTrue(body.contains("SESSION=two"));assertTrue(body.contains("STAGE second"));
 }
 @Test void errorsDoNotFollowLinksAndARepairedDirectoryCanRecover()throws Exception{
  Path current=temp.resolve(CoopPerformanceHistory.CURRENT);Files.createDirectory(current);
  try(var h=writer("retry")){assertThrows(java.io.IOException.class,()->h.append("ENV",List.of("stage")));Files.delete(current);h.append("ENV",List.of("recovered"));}
  Path outside=Files.createTempFile("coop-history-outside-",".txt");try{
   Files.writeString(outside,"untouched");Files.delete(current);Files.createSymbolicLink(current,outside);
   try(var h=writer("unsafe")){assertThrows(java.io.IOException.class,()->h.append("ENV",List.of("forbidden")));}
   assertThrows(java.io.IOException.class,()->CoopPerformanceHistory.readTail(current,512));assertEquals("untouched",Files.readString(outside));
   Files.delete(current);Files.createSymbolicLink(temp.resolve(CoopPerformanceHistory.PREVIOUS),outside);
   try(var h=writer("unsafe-previous")){assertThrows(java.io.IOException.class,()->h.append("ENV",List.of("forbidden")));}
  }finally{Files.deleteIfExists(outside);}
 }
 @Test void parentLinksAreRejectedAndSourceByteRangesAreExact()throws Exception{
  Path directory=Files.createDirectory(temp.resolve("real")),link=temp.resolve("linked");Files.createSymbolicLink(link,directory);
  try(var h=new CoopPerformanceHistory(link,512,"parent",NOW)){assertThrows(java.io.IOException.class,()->h.append("ENV",List.of("forbidden")));}
  Path log=temp.resolve("test.log");byte[] bytes="0123456789简体中文".getBytes(java.nio.charset.StandardCharsets.UTF_8);Files.write(log,bytes);
  var slice=CoopPerformanceHistory.readTail(log,7);assertEquals(bytes.length,slice.originalBytes());assertEquals(bytes.length-7,slice.startByte());assertEquals(bytes.length,slice.endByte());assertTrue(slice.truncated());assertArrayEquals(Arrays.copyOfRange(bytes,bytes.length-7,bytes.length),slice.bytes());
  var full=CoopPerformanceHistory.readTail(log,512);assertEquals(0,full.startByte());assertFalse(full.truncated());assertArrayEquals(bytes,full.bytes());
 }
 @Test void oversizedExistingFileIsNotPromotedToAnUnboundedRotatedGeneration()throws Exception{
  Path current=temp.resolve(CoopPerformanceHistory.CURRENT);Files.writeString(current,"x".repeat(513));
  try(var h=writer("oversized")){assertThrows(java.io.IOException.class,()->h.append("ENV",List.of("stage")));}
  assertEquals(513,Files.size(current));assertFalse(Files.exists(temp.resolve(CoopPerformanceHistory.PREVIOUS)));
 }
 @Test void oversizedOrMultilineBatchesCannotBreakTheFileBound()throws Exception{
  try(var h=writer("bounds")){assertThrows(java.io.IOException.class,()->h.append("ENV",List.of("x".repeat(512))));assertThrows(java.io.IOException.class,()->h.append("ENV",List.of("injected\nline")));assertFalse(Files.exists(temp.resolve(CoopPerformanceHistory.CURRENT)));h.append("ENV",List.of("valid"));}
 }
}
