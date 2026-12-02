package coop.combat;
import coop.session.CoopSessionState;
/** Player-visible identity only; never used to authorize a command or choose a battle owner. */
final class CoopBattlePlayerLabels {
 static String name(CoopSessionState session,String id){
  String value=null;
  if(id!=null&&id.equals(session.localPlayerId()))value=session.localName();
  else if(id!=null&&id.equals(session.remotePlayerId()))value=session.remoteName();
  if(value==null||value.isBlank()){var peer=id==null?null:session.peerRegistry().find(id).orElse(null);if(peer!=null)value=peer.name();}
  if(value==null||value.isBlank())return "联机玩家";
  return value.replace('\n',' ').replace('\r',' ').strip();
 }
 static String confirmed(CoopSessionState session,String id){return name(session,id)+"已确认加入战斗";}
 private CoopBattlePlayerLabels(){}
}
