package coop.combat;
import coop.net.CoopMessages;
import coop.career.CoopEncounterRounds;
import coop.fleet.CoopFleetSnapshot;
import java.util.*;
import static coop.combat.CoopDelegatedReceipt.*;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;

class CoopTerminalRecoveryTest {
 static final String sid="room", actor="A", parent=CoopBattleIdentity.createId(sid,actor,1), id=CoopBattleIdentity.createId(sid,actor,2), target="npc";
 static final class Cut extends RuntimeException {}
 // One interrupted write. No altered map remains after the cut.
 static class Once extends LinkedHashMap<String,String>{
  Once(Map<String,String> m){super(m);}
  public boolean remove(Object k,Object v){throw new Cut();}
  public String remove(Object k){throw new Cut();}
 }
 static void require(boolean ok){if(!ok)throw new AssertionError();}
 @SuppressWarnings("unchecked") static Map<String,Object> cold(Map<String,Object> d){
  var xml=new XStream(new DomDriver()); XStream.setupDefaultSecurity(xml);
  return (Map<String,Object>)xml.fromXML(xml.toXML(d));
 }
 static CoopMessages.Message report(int count,int seq){
  List<CoopFleetSnapshot.Member> members=new ArrayList<>();
  for(int n=0;n<count;n++)members.add(new CoopFleetSnapshot.Member("ship"+n,"lasher","lasher_Standard",count>1?"x".repeat(15100):"Friend","",.7f,1f,"","","",false,0,"","",""));
  var r=new CoopBattleResult(id,actor,"WIN",1,List.of(),List.of(new CoopBattleResult.SurvivingFleet(target,members,true)));
  return CoopMessages.battleResult(sid,seq,0,id,actor,"WIN",1,r.encodeBody()).withSenderId(actor);
 }
 @org.junit.jupiter.params.ParameterizedTest
 @org.junit.jupiter.params.provider.ValueSource(strings={"control","H-index","A-outbox"})
 void recoverWithoutSecondEdit(String mode){
  var msg=report(1,17);String hash=signature(msg);
  Map<String,Object> a=new LinkedHashMap<>(), h=new LinkedHashMap<>();
  await(a,msg,actor);await(a,report(1,18),actor);a=cold(a);
  var fields=new HashMap<String,String>();attach(a,actor,id,hash,sid,fields);
  require("17".equals(fields.get("sequence")) && msg.payloadJson().equals(fields.get("report")));
  var wrong=new HashMap<String,String>();attach(a,actor,id,hash,"other",wrong);require(wrong.isEmpty());
  CoopEncounterRounds.seal(h,parent,"",actor,actor,Set.of(actor,"B"),List.of(target));
  CoopEncounterRounds.seal(h,id,parent,actor,actor,Set.of(actor),List.of(target));
  CoopWorldEvidence.grant(h,sid,actor,"L2",parent,id,Set.of(actor),target,"v","test");
  h.put("coop.delegatedBattleJournal.v1",new LinkedHashMap<>(Map.of(id+":phase","CLOSED",id+":outcome","WIN",id+":settlement","WORLD_PENDING")));
  CoopWorldEvidence.returned(h,id,actor,"WIN","L2",Map.of(),"test");
  require(!CoopWorldEvidence.witness(h,msg,"L1","v"));
  require(CoopWorldEvidence.witness(h,msg,"L2","v"));
  require(!has(h,id));h=cold(h);
  require("17".equals(CoopWorldEvidence.read(h,id).get("sequence")));var saved=CoopWorldEvidence.begin(h,id,actor,hash,"v");require(saved!=null && saved.seq()==17);
  int[] calls={0};
  require(CoopWorldEvidence.edit(h,id,target,()->{calls[0]++;return true;}));
  CoopWorldEvidence.writeFinished(h,saved);
  if(mode.equals("H-index"))h.put(CoopWorldEvidence.INDEX,new Once(table(h,CoopWorldEvidence.INDEX)));
  try{CoopWorldEvidence.applied(h,saved);require(!mode.equals("H-index"));}
  catch(Cut ex){require(mode.equals("H-index"));h.put(CoopWorldEvidence.INDEX,new LinkedHashMap<>(table(h,CoopWorldEvidence.INDEX)));}
  h=cold(h);a=cold(a);
  require(confirmed(h,actor,id,hash)&&!confirmed(h,"B",id,hash));
  require(CoopWorldEvidence.begin(h,id,actor,hash,"v")==null);
  require(!CoopWorldEvidence.finishOriginal(h,id,actor,hash));
  received(a,actor,id,"0".repeat(64));require(table(a,WAIT).containsKey(id));
  if(mode.equals("A-outbox"))a.put(OUTBOX,new Once(table(a,OUTBOX)));
  try{received(a,actor,id,hash);require(!mode.equals("A-outbox"));}
  catch(Cut ex){require(mode.equals("A-outbox"));a.put(OUTBOX,new LinkedHashMap<>(table(a,OUTBOX)));}
  a=cold(a);
  if(mode.equals("A-outbox")){
   var box=table(a,OUTBOX);
   String old=box.get(id);
   received(a,"B",id,hash);received(a,actor,parent,hash);received(a,actor,id,"0".repeat(64));
   require(old.equals(box.get(id)));
   box.put(id,old.replace("Friend","Other"));
   require(!old.equals(box.get(id)));
   recoverAcknowledged(a,actor);
   require(box.containsKey(id));
   box.put(id,old);
   recoverAcknowledged(a,actor);
   require(!box.containsKey(id));
  }
  received(a,actor,id,hash);a=cold(a);h=cold(h);
  if(mode.equals("H-index")){
   var idx=table(h,CoopWorldEvidence.INDEX);
   idx.put(target,parent);
   require(CoopWorldEvidence.blocked(h,target) && parent.equals(idx.get(target)));
   idx.put(target,id);
   var receipts=table(h,KEY);
   String original=receipts.put(id,fact("B",id,hash));
   require(CoopWorldEvidence.blocked(h,target) && id.equals(idx.get(target)));
   receipts.put(id,original);
  }
  boolean blocked=CoopWorldEvidence.blocked(h,target), stale=table(a,OUTBOX).containsKey(id);
  boolean denied=false;try{CoopWorldEvidence.grant(h,sid,actor,"L2","next",CoopBattleIdentity.createId(sid,actor,3),Set.of(actor),target,"v2","test");}catch(IllegalStateException ex){denied=true;} require(denied==blocked);
  boolean got=fact(actor,id,hash).equals(table(a,GOT).get(id)),waiting=table(a,WAIT).containsKey(id);
  String state=(String)CoopWorldEvidence.read(h,id).get("state");
  boolean ok=!blocked&&!stale&&got&&!waiting&&calls[0]==1&&"APPLIED".equals(state);
  require(ok);
  System.out.printf("%s %s state=%s targetBlocked=%s nextGrantDenied=%s edits=%d GOT=%s WAIT=%s OUTBOX=%s%n",mode,ok?"PASS":"FAIL",state,blocked,denied,calls[0],got,waiting,stale);
 }
}
