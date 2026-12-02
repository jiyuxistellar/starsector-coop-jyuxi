package coop.combat;
import coop.net.CoopMessages;
import coop.net.CoopNetService;
import java.util.List;
/** Previous plus current pilot intent, within the existing datagram format and MTU. */
final class CoopCombatInputRedundancy {
    private CoopCombatInputCommand previous;private long previousAt;
    private long redundantPackets,omittedPackets;
    String encode(CoopCombatInputCommand current,long now){
        String token=CoopMessages.wireToken(current.sessionId()),sender=CoopMessages.wireToken(current.playerId());
        var next=new CoopMessages.DatagramSection(current.inputSequence(),now,0,current.encodeBody());
        var sections=List.of(next);
        if(previous!=null&&previous.sessionId().equals(current.sessionId())&&previous.battleId().equals(current.battleId())
                &&previous.playerId().equals(current.playerId())&&previous.peerSessionId().equals(current.peerSessionId())
                &&previous.controlledEntityId().equals(current.controlledEntityId())&&current.inputSequence()>previous.inputSequence()
                &&now>=previousAt&&now-previousAt<=150){
            var pair=List.of(new CoopMessages.DatagramSection(previous.inputSequence(),previousAt,0,previous.encodeBody()),next);
            if(CoopMessages.datagramBytes(token,sender,CoopMessages.Type.COMBAT_INPUT,pair)<=CoopNetService.MAX_DATAGRAM_BYTES){sections=pair;redundantPackets++;}else omittedPackets++;
        }
        previous=current;previousAt=now;
        return CoopMessages.datagram(token,sender,CoopMessages.Type.COMBAT_INPUT,sections);
    }
    long redundantPackets(){return redundantPackets;}
    long omittedPackets(){return omittedPackets;}
    void clear(){previous=null;previousAt=0;redundantPackets=omittedPackets=0;}
}
