package coop.campaign;
import coop.net.CoopMessages;
import coop.testing.FakeCreditEngine;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11BPDirectedCreditsTest {
 static class Wallet extends FakeCreditEngine {
  final Map<String,String> journal=new LinkedHashMap<>();boolean writable=true;
  Wallet(){super(10000);}
  @Override public boolean addCredits(long n){return writable&&super.addCredits(n);}
  @Override public Map<String,String> creditJournal(String id){return journal;}
 }
 record Packet(String from,String to,CoopDirectedCreditTransfer.Envelope e){}
 static class Room {
  List<String> ids=List.of("host","a","b","c");Set<String> online=new HashSet<>(ids);
  Map<String,Wallet> wallets=new LinkedHashMap<>();Map<String,CoopDirectedCreditTransfer> nodes=new HashMap<>();
  ArrayDeque<Packet> packets=new ArrayDeque<>();long now=1000,sequence;
  Room(){for(String id:ids){wallets.put(id,new Wallet());create(id);}}
  void create(String id){nodes.put(id,new CoopDirectedCreditTransfer(wallets.get(id),new CoopDirectedCreditTransfer.Context(){
   public String localId(){return id;}public String hostId(){return "host";}public boolean host(){return id.equals("host");}public boolean active(){return online.contains(id)&&online.contains("host");}
   public List<CoopDirectedCreditTransfer.Recipient> players(){return ids.stream().map(x->new CoopDirectedCreditTransfer.Recipient(x,x.equals("host")?"房主":"同名玩家")).toList();}
   public boolean online(String target){return online.contains(target);}public String mintId(){return "tx-"+(++sequence);}
   public long now(){return Room.this.now;}
   public boolean send(String target,CoopDirectedCreditTransfer.Envelope e){if(!online.contains(target))return false;packets.add(new Packet(id,target,e));return true;}
  }));}
  void deliver(Packet p){var wire=CoopDirectedCreditTransfer.message("room",++sequence,now,p.e).withSenderId(p.from);assertTrue(CoopDirectedCreditTransfer.directed(wire));nodes.get(p.to).handle(wire.senderId(),CoopDirectedCreditTransfer.Envelope.parse(wire.payloadJson()));}
  void drain(){int budget=1000;while(!packets.isEmpty()){assertTrue(budget-->0);deliver(packets.remove());}}
  void tick(){now+=2100;for(var n:nodes.values())n.tick();drain();}
 }
 @Test void allTwelveDirectionsInAFourPlayerRoomPayOnlyTheSelectedPlayer(){
  for(String from:List.of("host","a","b","c"))for(String to:List.of("host","a","b","c"))if(!from.equals(to)){
   var r=new Room();assertEquals(CoopCreditTransfer.Result.SENT,r.nodes.get(from).send(to,500));r.drain();
   for(String id:r.ids)assertEquals(id.equals(from)?9500:id.equals(to)?10500:10000,r.wallets.get(id).credits,from+" -> "+to+" changed "+id);
  }
 }
 @Test void duplicatesAtEveryStageNeverDuplicateMoney(){
  var r=new Room();r.nodes.get("a").send("b",500);int budget=200;
  while(!r.packets.isEmpty()){assertTrue(budget-->0);var p=r.packets.remove();r.deliver(p);r.deliver(p);}
  assertEquals(9500,r.wallets.get("a").credits);assertEquals(10500,r.wallets.get("b").credits);assertEquals(10000,r.wallets.get("host").credits);
 }
 @Test void offlineOrSelfOrUnknownRecipientDoesNotDebit(){
  var r=new Room();r.online.remove("b");for(String id:List.of("b","a","missing"))assertEquals(CoopCreditTransfer.Result.NO_RECIPIENT,r.nodes.get("a").send(id,100));
  assertEquals(10000,r.wallets.get("a").credits);assertTrue(r.packets.isEmpty());
 }
 @Test void disconnectBeforeHostAcceptsCausesOneExplicitRefund(){
  var r=new Room();r.nodes.get("a").send("b",500);var request=r.packets.peek();r.online.remove("b");r.drain();r.deliver(request);r.drain();assertEquals(10000,r.wallets.get("a").credits);assertEquals(10000,r.wallets.get("b").credits);
 }
 @Test void lostReceiptAndReconnectDoNotProduceARefundOrADuplicateCredit(){
  var r=new Room();r.nodes.get("a").send("b",500);r.deliver(r.packets.remove());r.deliver(r.packets.remove());
  assertEquals(10500,r.wallets.get("b").credits);r.packets.clear();r.online.remove("b");r.tick();
  assertEquals(9500,r.wallets.get("a").credits);assertEquals(10500,r.wallets.get("b").credits);
  r.online.add("b");r.tick();r.tick();assertEquals(9500,r.wallets.get("a").credits);assertEquals(10500,r.wallets.get("b").credits);
 }
 @Test void persistedJournalsRecoverPendingTransferAfterControllersAreRecreated(){
  var r=new Room();r.nodes.get("a").send("b",500);r.deliver(r.packets.remove());r.deliver(r.packets.remove());r.packets.clear();
  for(String id:r.ids)r.create(id);r.tick();assertEquals(9500,r.wallets.get("a").credits);assertEquals(10500,r.wallets.get("b").credits);
  assertTrue(r.wallets.get("a").journal.values().stream().anyMatch(s->s.contains("COMMITTED")));
 }
 @Test
 void aDisconnectedSameNamedRecipientDoesNotBlockOtherGiftsOrReceiveTwiceOnRejoin() {
  var room = new Room();
  assertEquals(CoopCreditTransfer.Result.SENT, room.nodes.get("a").send("b", 500));
  var firstRequest = room.packets.remove();
  room.deliver(firstRequest);
  var interruptedDelivery = room.packets.remove();
  assertEquals("b", interruptedDelivery.to());
  room.online.remove("b");
  room.deliver(firstRequest);

  assertEquals(CoopCreditTransfer.Result.SENT, room.nodes.get("c").send("a", 700));
  assertEquals(CoopCreditTransfer.Result.SENT, room.nodes.get("host").send("c", 400));
  room.drain();
  for (String player : room.ids) room.create(player);
  room.tick();
  assertEquals(1, room.nodes.get("a").pendingCount());
  assertEquals(0, room.nodes.get("c").pendingCount());
  assertEquals(0, room.nodes.get("host").pendingCount());
  assertEquals(List.of(9_600L, 10_200L, 10_000L, 9_700L),
          room.ids.stream().map(player -> room.wallets.get(player).credits).toList());

  room.online.add("b");
  room.deliver(interruptedDelivery);
  room.deliver(interruptedDelivery);
  room.deliver(firstRequest);
  room.tick();
  assertEquals(0, room.nodes.get("a").pendingCount());
  assertEquals(List.of(9_600L, 10_200L, 10_500L, 9_700L),
          room.ids.stream().map(player -> room.wallets.get(player).credits).toList());
 }
 @Test void missingRecipientWalletIsNotAcknowledgedUntilItCanActuallyCredit(){
  var r=new Room();r.wallets.get("b").writable=false;r.nodes.get("a").send("b",500);r.drain();assertEquals(10000,r.wallets.get("b").credits);
  r.wallets.get("b").writable=true;r.tick();assertEquals(10500,r.wallets.get("b").credits);
 }
 @Test void forgedOriginsAndNonHostDeliveryOrCompletionAreRejected(){
  var r=new Room();var e=new CoopDirectedCreditTransfer.Envelope("fake","a","b",500,"REQUEST");
  r.nodes.get("host").handle("c",e);r.nodes.get("b").handle("a",e.stage("DELIVER"));assertTrue(r.packets.isEmpty());assertEquals(10000,r.wallets.get("b").credits);
  r.nodes.get("a").send("b",500);var real=r.packets.peek().e;r.nodes.get("a").handle("c",real.stage("REJECTED"));assertEquals(9500,r.wallets.get("a").credits);
  r.drain();assertEquals(10500,r.wallets.get("b").credits);
 }
 @Test void aLedgerCannotBeReusedForAnotherRecipientOrAmount(){
  var r=new Room();r.nodes.get("a").send("b",500);var p=r.packets.peek();r.drain();
  r.nodes.get("host").handle("a",new CoopDirectedCreditTransfer.Envelope(p.e.ledgerId(),"a","c",900,"REQUEST"));r.drain();assertEquals(10000,r.wallets.get("c").credits);
 }
 @Test void invalidAmountsAreRejectedBeforeDebitAndFractionalWireAmountsAreNotTruncated(){
  var r=new Room();for(int n:new int[]{0,-1,CoopCreditTransfer.MAX_AMOUNT+1})assertEquals(CoopCreditTransfer.Result.BAD_AMOUNT,r.nodes.get("a").send("b",n));
  var e=new CoopDirectedCreditTransfer.Envelope("x","a","b",1,"REQUEST");assertThrows(IllegalArgumentException.class,()->CoopDirectedCreditTransfer.Envelope.parse(e.json().replace("\"transferAmount\":1","\"transferAmount\":1.5")));assertEquals(10000,r.wallets.get("a").credits);
 }
}
