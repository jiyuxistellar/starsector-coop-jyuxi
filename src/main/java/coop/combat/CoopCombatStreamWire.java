package coop.combat;

import coop.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Independently applicable entity batches, with bounded compression and fragmentation. */
public final class CoopCombatStreamWire {
    static final String PREFIX="CEF3|";
    static final int MAX_RECORD_BYTES=128*1024,MAX_PENDING=64;
    private CoopCombatStreamWire(){}
    public static boolean matches(String body){return body!=null&&unseal(body).startsWith(PREFIX);}
    public static CoopCombatAuthorityFrameTransfer.Chunk chunk(String body,int index){
        body=unseal(body);if(!matches(body))throw new IllegalArgumentException("wrong stream packet");
        return CoopCombatAuthorityFrameTransfer.decodeChunk("CAF1|"+body.substring(5),index);
    }
    static List<String> encode(byte[] raw,String battle,String session,String sender,long serial,long now){
        if(raw.length>MAX_RECORD_BYTES)throw new IllegalArgumentException("stream record exceeds cap");
        byte[] compressed=CoopCombatAuthorityFrameTransfer.compress(raw);
        return encodeCompressed(compressed,battle,session,sender,serial,now);
    }
    static List<String> encodeCompressed(byte[] compressed,String battle,String session,String sender,long serial,long now){
        return encodeWithTokens(compressed,Base64.getUrlEncoder().withoutPadding().encodeToString(battle.getBytes(StandardCharsets.UTF_8)),CoopMessages.wireToken(session),CoopMessages.wireToken(sender),serial,now);
    }
    static List<String> encodeWithTokens(byte[] compressed,String token,String sessionToken,String senderToken,long serial,long now){return encodeWithTokens(compressed,token,sessionToken,senderToken,"",serial,now);}
    static List<String> encodeWithTokens(byte[] compressed,String token,String sessionToken,String senderToken,String epochToken,long serial,long now){
        String epochHead=epochToken.isEmpty()?"":"CEA1|"+epochToken+"|";
        if(compressed.length>MAX_RECORD_BYTES)throw new IllegalArgumentException("compressed stream cap");
        long crc=CoopCombatAuthorityFrameTransfer.checksum(compressed);
        int width=700,count;
        for(;;){count=(compressed.length+width-1)/width;if(count<1||count>CoopMessages.MAX_DATAGRAM_CHUNKS)throw new IllegalArgumentException("stream fragment cap");
            String head=epochHead+PREFIX+token+'|'+serial+'|'+(count-1)+'|'+count+'|'+Long.toHexString(crc)+'|';
            int header=CoopMessages.datagram(sessionToken,senderToken,CoopMessages.Type.COMBAT_AUTHORITY_FRAME,serial,now,count-1,head).length();
            int available=CoopNetService.MAX_DATAGRAM_BYTES-header-22; // CTF1 + fixed 16-character recipient token
            int next=Math.min(700,available*3/4);if(next<64)throw new IllegalArgumentException("battle identity exceeds MTU budget");if(next>=width)break;width=next;
        }
        var packets=new ArrayList<String>();
        for(int i=0;i<count;i++){
            String body=epochHead+PREFIX+token+'|'+serial+'|'+i+'|'+count+'|'+Long.toHexString(crc)+'|'
                +Base64.getEncoder().withoutPadding().encodeToString(Arrays.copyOfRange(compressed,i*width,Math.min(compressed.length,(i+1)*width)));
            String packet=CoopMessages.datagram(sessionToken,senderToken,CoopMessages.Type.COMBAT_AUTHORITY_FRAME,serial,now,i,body);
            if(CoopMessages.utf8Length(packet)>CoopNetService.MAX_DATAGRAM_BYTES)throw new IllegalArgumentException("stream MTU");
            packets.add(packet);
        }
        return packets;
    }
    static String epochToken(String body){if(body==null||!body.startsWith("CEA1|"))return "";int end=body.indexOf('|',5);if(end!=21)throw new IllegalArgumentException("combat epoch header");return body.substring(5,end);}
    static String unseal(String body){if(body==null||!body.startsWith("CEA1|"))return body;epochToken(body);return body.substring(22);}
    static String targetBody(String body){if(!body.startsWith("CTF1|"))return "";int end=body.indexOf('|',5);if(end<6||end>100)throw new IllegalArgumentException("targeted frame header");return body.substring(5,end);}
    static String untarget(String body){return body.startsWith("CTF1|")?body.substring(body.indexOf('|',5)+1):body;}
    static String targetPacket(String packet,String player){var d=CoopMessages.parseDatagram(packet);if(d.sections().size()!=1)throw new IllegalArgumentException("targeted section count");var row=d.sections().get(0);String body="CTF1|"+CoopMessages.wireToken(player)+"|"+row.body();var result=CoopMessages.datagram(d.token(),d.senderId(),d.type(),row.epoch(),row.sentGameTimeMillis(),row.chunk(),body);if(CoopMessages.utf8Length(result)>CoopNetService.MAX_DATAGRAM_BYTES)throw new IllegalArgumentException("targeted frame MTU");return result;}
    static final class Assembly {
        final String battle;
        private final LinkedHashMap<Long,Pending> pending=new LinkedHashMap<>();
        private final LinkedHashSet<Long> done=new LinkedHashSet<>();
        private long newest=-1;
        private static final class Pending {
            long crc,at;int count,total,got;byte[][] parts;
            Pending(CoopCombatAuthorityFrameTransfer.Chunk c,long now){crc=c.checksum();count=c.count();at=now;parts=new byte[count][];}
        }
        Assembly(String battle){this.battle=battle;}
        byte[] accept(String body,int index,long serial,long now){
            var c=chunk(body,index);
            if(c.authorityTick()!=serial||!battle.equals(CoopCombatAuthorityFrameTransfer.decodeBattleToken(c.battleToken())))throw new IllegalArgumentException("stream scope/sequence");
            if(done.contains(serial)||serial<newest-2048)return null;
            newest=Math.max(newest,serial);
            pending.entrySet().removeIf(e->now-e.getValue().at>1500||e.getKey()<newest-2048);
            var p=pending.get(serial);
            if(p==null){while(pending.size()>=MAX_PENDING)pending.remove(pending.keySet().iterator().next());p=new Pending(c,now);pending.put(serial,p);}
            if(p.crc!=c.checksum()||p.count!=c.count()){pending.remove(serial);throw new IllegalArgumentException("mixed stream fragments");}
            byte[] part=c.bytes();
            if(p.parts[index]!=null){if(!Arrays.equals(part,p.parts[index]))throw new IllegalArgumentException("conflicting stream fragment");return null;}
            if(p.total+part.length>MAX_RECORD_BYTES)throw new IllegalArgumentException("compressed stream cap");
            p.parts[index]=part;p.total+=part.length;p.got++;
            if(p.got!=p.count)return null;
            pending.remove(serial);byte[] compressed=new byte[p.total];int offset=0;
            for(byte[] bytes:p.parts){System.arraycopy(bytes,0,compressed,offset,bytes.length);offset+=bytes.length;}
            if(CoopCombatAuthorityFrameTransfer.checksum(compressed)!=p.crc)throw new IllegalArgumentException("stream checksum");
            byte[] raw=CoopCombatAuthorityFrameTransfer.decompress(compressed,MAX_RECORD_BYTES);
            done.add(serial);while(done.size()>2048)done.remove(done.iterator().next());return raw;
        }
        int pending(){return pending.size();}
    }
}
