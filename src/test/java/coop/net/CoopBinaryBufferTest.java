package coop.net;
import org.junit.jupiter.api.Test;
import java.io.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopBinaryBufferTest {
 @Test void matchesJdkModifiedUtfAndPrimitives()throws Exception {
  var raw=new ByteArrayOutputStream();var out=new DataOutputStream(raw);var bounded=new CoopBinaryBuffer.Writer(4096);
  for(String s:new String[]{"ascii","中文","\0","\ud83d\ude80","\ud800"}){out.writeUTF(s);bounded.writeUTF(s);}
  out.writeLong(Long.MIN_VALUE);bounded.writeLong(Long.MIN_VALUE);out.writeFloat(Float.NaN);bounded.writeFloat(Float.NaN);
  assertArrayEquals(raw.toByteArray(),bounded.toByteArray());var in=new CoopBinaryBuffer.Reader(raw.toByteArray());
  for(String s:new String[]{"ascii","中文","\0","\ud83d\ude80","\ud800"})assertEquals(s,in.readUTF());
  assertEquals(Long.MIN_VALUE,in.readLong());assertTrue(Float.isNaN(in.readFloat()));assertEquals(0,in.available());
 }
 @Test void rejectsOverflowTruncationAndBadUtf(){
  assertThrows(IllegalArgumentException.class,()->new CoopBinaryBuffer.Writer(2).writeInt(1));
  assertThrows(IllegalArgumentException.class,()->new CoopBinaryBuffer.Reader(new byte[]{0,2,(byte)0xc0}).readUTF());
  assertThrows(IllegalArgumentException.class,()->new CoopBinaryBuffer.Reader(new byte[]{0,2,(byte)0xc0,1}).readUTF());
  assertThrows(IllegalArgumentException.class,()->new CoopBinaryBuffer.Writer(100).writeUTF("x".repeat(65536)));
 }
}
