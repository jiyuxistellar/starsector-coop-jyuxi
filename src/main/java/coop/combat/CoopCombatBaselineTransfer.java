package coop.combat;
import java.nio.ByteBuffer;
import java.security.*;
import java.util.*;
/** A bounded, authenticated outer control transaction owns this parser. No native objects. */
final class CoopCombatBaselineTransfer {
 static final int MAX_BYTES=2*1024*1024,PART_BYTES=18000,MAX_PARTS=128;
 record Prepared(List<String> parts,int bytes,String sha256){Prepared{parts=List.copyOf(parts);}}
 static Prepared pack(List<byte[]> batches){
  if(batches.isEmpty()||batches.size()>4096)throw new IllegalArgumentException("baseline batch count");
  long size=4;for(var b:batches){size+=4L+b.length;if(size>MAX_BYTES)throw new IllegalArgumentException("baseline bound");}
  var out=ByteBuffer.allocate((int)size);out.putInt(batches.size());for(var b:batches)out.putInt(b.length).put(b);
  byte[] raw=out.array();var parts=new ArrayList<String>();for(int p=0;p<raw.length;p+=PART_BYTES)parts.add(Base64.getEncoder().encodeToString(Arrays.copyOfRange(raw,p,Math.min(raw.length,p+PART_BYTES))));return new Prepared(parts,raw.length,hash(raw));
 }

 private final byte[][] parts;private final int bytes;private final String hash;private int seen,total;
 CoopCombatBaselineTransfer(int count,int bytes,String hash){if(count<1||count>MAX_PARTS||bytes<4||bytes>MAX_BYTES||hash==null||!hash.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("baseline header");parts=new byte[count][];this.bytes=bytes;this.hash=hash;}
 void part(int index,String value){if(index<0||index>=parts.length||value.length()>PART_BYTES*2)throw new IllegalArgumentException("baseline part");var b=Base64.getDecoder().decode(value);if(b.length>PART_BYTES)throw new IllegalArgumentException("baseline part size");if(parts[index]!=null){if(!Arrays.equals(parts[index],b))throw new IllegalArgumentException("changed baseline part");return;}if(total+b.length>bytes)throw new IllegalArgumentException("baseline aggregate size");parts[index]=b;total+=b.length;seen++;}
 boolean complete(){return seen==parts.length&&total==bytes;}
 List<byte[]> finish(){if(!complete())throw new IllegalStateException("incomplete baseline");
  byte[] raw=new byte[bytes];int offset=0;for(var p:parts){System.arraycopy(p,0,raw,offset,p.length);offset+=p.length;}
  if(!hash(raw).equals(hash))throw new IllegalArgumentException("baseline checksum");var in=ByteBuffer.wrap(raw);int count=in.getInt();if(count<1||count>4096)throw new IllegalArgumentException("baseline batch count");var result=new ArrayList<byte[]>();
  for(int n=0;n<count;n++){if(in.remaining()<4)throw new IllegalArgumentException("baseline truncated");int size=in.getInt();if(size<0||size>in.remaining())throw new IllegalArgumentException("baseline record size");byte[] b=new byte[size];in.get(b);result.add(b);}if(in.hasRemaining())throw new IllegalArgumentException("baseline trailing bytes");return List.copyOf(result);
 }

 private static String hash(byte[] bytes){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(NoSuchAlgorithmException e){throw new IllegalStateException(e);}}
}
