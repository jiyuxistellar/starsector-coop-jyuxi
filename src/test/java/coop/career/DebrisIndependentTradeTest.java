package coop.career;

import coop.save.*;
import com.fs.starfarer.api.campaign.SectorAPI;
import static coop.career.DebrisHostJournalTest.with;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.save.CoopGuestSnapshotStore.rememberComplete;
import static coop.compat.CoopNexCommandLedger.json;
import static org.junit.jupiter.api.Assertions.*;

/** Synthetic copies only. A has no primary or backup. B trades a portion of a proven extra stack. */
class DebrisIndependentTradeTest {
    final DebrisD17HandoffTest d=new DebrisD17HandoffTest();
    final DebrisHandoffTest h=d.h;
    final DebrisHostJournalTest f=d.f;
    @BeforeEach void open()throws Exception{d.open();}
    @AfterEach void close(){d.close();}

    @Test void bSellsSomeOfItsRemainderBeforeTheHostFindsTheOriginalEvidence()throws Exception{
        withSale("held");
    }
    @ParameterizedTest @ValueSource(strings={"prior","consumed","blank","lostRevision","consumed1","consumed2","blank1","blank2"})
    void saleAndArchiveRepair(String mode)throws Exception { withSale(mode); }

    static Map<String,Object> unpack(CoopGuestSnapshot snapshot)throws Exception{
        try(var in=new java.util.zip.GZIPInputStream(new java.io.ByteArrayInputStream(
                Base64.getDecoder().decode(snapshot.getFleetImage())))){
            return coop.net.CoopJson.parseObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));
        }
    }
    static int depth(Object rev){return ((List<?>)((Map<?,?>)rev).get("path")).size();}

    static List<?> check(String step,CoopGuestSnapshot shot,int size,Map<String,Object> initial)throws Exception{
        var image=unpack(shot);
        for(var field:List.of("credits","walletRevision","assetCheckpoint"))
            assertEquals(initial.get(field),image.get(field),field);
        var path=(List<?>)((Map<?,?>)image.get("cargoRevision")).get("path");
        assertEquals(size,path.size());
        assertEquals(250000d,shot.getCredits());
        System.out.println("D17 trade "+step+" depth="+size+" revision="+path.get(size-1)+" at="+shot.getCapturedAtMillis()
                +" wallet="+image.get("walletRevision")+" personal="+image.get("assetCheckpoint")+" cr="+shot.getCredits()
                +" cargo="+image.get("cargo"));
        return path;
    }
    private void withSale(String mode)throws Exception {
        var initial=unpack(d.parent);
        var prefix=check(mode+" A",d.parent,33,initial);
        var pre=check("H before",f.archived("A"),34,initial);
        assertEquals(prefix,pre.subList(0,33));
        d.cut();
        var post=check("H debit",f.archived("A"),35,initial);
        assertEquals(pre,post.subList(0,34));
        var id=f.ticket.id();
        assertEquals(d.original,f.proofs().remove(id));
        var backup=CareerBoard.table(f.host,"debrisResultCopies").remove(id);
        assertEquals(d.original,backup);
        h.reload();d.configure();
        assertEquals(RECONCILING,f.journal.advance(f.ticket));
        assertEquals(RECONCILING,f.journal.cancel(f.ticket));
        assertNull(DebrisReturnTransfer.offer(f.host,"campaign","seed","A",id));
        assertTrue(DebrisEvidence.cards(f.host,"H",true).get(0).choices().isEmpty());
        var debited=f.archived("A").encodeBody();
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertFalse(CoopDebrisFence.busy(f.host,"B"));
        h.denied();
        h.addStock();
        d.pair(h.b,f.b);
        assertEquals(DEBIT,f.journal.advance(h.b));f.finish(h.b);
        assertFalse(f.journal.syncGuest(f.ticket,f.b.sector,"B"));
        assertTrue(f.journal.syncGuest(h.b,f.b.sector,"B"));
        assertEquals(84f,h.receive(f.b,600,2).get("supplies"));
        var port=coop.campaign.DebrisCheckoutPort.forSecondGuest();
        port.trade(f.b.sector,Map.of(),Map.of("supplies",2f),80f);
        var ask=port.poll(f.b.sector).get(0);
        var late=port.deliver(f.host,ask).get(0);
        port.restart();
        port.finish(f.b.sector,port.deliver(f.host,ask).get(0));
        port.finish(f.b.sector,late);
        assertEquals(7f,port.stock().get("supplies"));
        assertEquals(250080f,f.b.hold.credits.get());
        assertEquals(82f,f.b.hold.goods.get("supplies"));
        assertTrue(rememberComplete(f.host,f.b.capture(30000)));
        String trade=json(f.host.get(DebrisMarketRecoveryTest.HOST));
        assertFalse(trade.isBlank());assertNotEquals("null",trade);
        var bBefore=f.archived("B").encodeBody();
        h.reload();d.configure();
        assertEquals(debited,f.archived("A").encodeBody());
        assertEquals(RECONCILING,f.journal.advance(f.ticket));
        assertFalse(f.journal.restoreEvidence(f.ticket,f.proofs().get(h.b.id())));
        assertFalse(f.journal.restoreEvidence(f.ticket,backup+" "));
        assertNull(DebrisReturnTransfer.offer(f.host,"campaign","seed","A",id));
        // Return exactly the saved copy to the independent fixture slot. Only H may use it.
        CareerBoard.table(f.host,"debrisResultCopies").put(id,backup);
        var card=DebrisEvidence.cards(f.host,"H",true).get(0);
        var action=card.choices().get(0);
        DebrisEvidence.request(f.host,"B",false,card,action);
        assertFalse(f.proofs().containsKey(id));
        assertTrue(DebrisEvidence.request(f.host,"H",true,card,action).contains("已补回"));
        assertTrue(DebrisEvidence.request(f.host,"H",true,card,action).contains("已变化"));
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        f.finish(f.ticket);
        var returning=f.a;
        byte[] receipt=DebrisReturnTransfer.offer(f.host,"campaign","seed","A",id).wire();
        if(mode.equals("held")){
            assertTrue(f.journal.syncGuest(f.ticket,f.a.sector,"A"));
            assertFalse(f.journal.syncGuest(f.ticket,f.a.sector,"A"));
        } else {
            returning=f.new Guest("A",false);
            var data=returning.sector.getPersistentData();
            data.put("coop.campaignId","campaign");data.put("coop.localPlayerId","A");data.put("coop.seedString","seed");
            returning.restore(mode.startsWith("blank")?f.archived("A"):d.parent);
            if (mode.startsWith("consumed")){
                for (int i=1;i<=2;i++){
                    returning.hold.goods.put("supplies",52f-i);
                    var actual=check("A consumed "+returning.hold.goods,returning.capture(30000+i),33+i,initial);
                    assertEquals(prefix,actual.subList(0,prefix.size()));
                    prefix=actual;
                    assertNotEquals(post.subList(0,33+i),actual);
                    assertEquals(trade,json(f.host.get(DebrisMarketRecoveryTest.HOST)));
                }
            }
            if(mode.equals("lostRevision")){
                var refused=new AbstractMap<String,Object>(){
                    public Set<Entry<String,Object>> entrySet(){return data.entrySet();}
                    boolean lost;
                    public Object put(String key,Object value){
                        if(!lost && key.equals(DebrisD17HandoffTest.KEY)){lost=true;return data.get(key);}
                        return data.put(key,value);
                    }
                };
                var proxy=with(SectorAPI.class,returning.sector,Map.of("getPersistentData",refused));
                var answer=DebrisReturnTransfer.apply(proxy,"campaign","seed","A",id,receipt,()->true,DebrisNativeResume::restorePosted);
                assertTrue(refused.lost);
                assertTrue(answer.contains("仍需"),answer);
                assertTrue(CoopDebrisCargo.localHold(data));
                assertEquals(33,depth(data.get(DebrisD17HandoffTest.KEY)));
                assertEquals(51f,returning.hold.goods.get("supplies"));
                assertEquals(33f,returning.hold.goods.get("heavy_machinery"));
                assertTrue(returning.cards().isEmpty());
                var interrupted=CoopDebrisFence.checked((String)data.get(DebrisD17HandoffTest.HOLD)).get("phase");
                System.out.println("D17 interrupted="+interrupted);
                assertEquals("PRE_SUPPLY",interrupted);
            }
            if(!mode.startsWith("blank")){
                var answer=DebrisReturnTransfer.apply(returning.sector,"campaign","seed","A",id,receipt,()->true,
                        mode.equals("lostRevision")?null:DebrisNativeResume::restorePosted);
                assertTrue(answer.contains("已按"),answer);
            }
        }
        float supplies=mode.startsWith("consumed")?50f:51f;
        assertEquals(29f,returning.hold.goods.get("heavy_machinery"));
        var image=returning.capture(31000);
        var rebased=check("A debit "+returning.hold.goods,image,mode.startsWith("consumed")?36:35,initial);
        assertEquals(post,rebased.subList(0,35));
        assertTrue(rememberComplete(f.host,image));
        int taken=mode.endsWith("1")?1:mode.endsWith("2")?2:0;
        if(taken>0){
            var cards=returning.cards();
            assertEquals(3,cards.size());
            for(int i=0;i<taken;i++){
                assertEquals("打捞物资已入舱",returning.claim(cards.get(i)));
                assertTrue(rememberComplete(f.host,returning.capture(31100+i)));
            }
            var partial=Map.copyOf(returning.hold.goods);
            h.reload();d.configure();
            var fresh=f.new Guest("A",false);
            var data=fresh.sector.getPersistentData();
            data.put("coop.campaignId","campaign");data.put("coop.localPlayerId","A");data.put("coop.seedString","seed");
            fresh.restore(f.archived("A"));
            assertEquals(partial,fresh.hold.goods);
            for(int i=0;i<taken;i++)fresh.claim(cards.get(i));
            assertEquals(partial,fresh.hold.goods);
            assertEquals(3-taken,fresh.cards().size());
            assertEquals(trade,json(f.host.get(DebrisMarketRecoveryTest.HOST)));
            assertEquals(bBefore,f.archived("B").encodeBody());
            System.out.println("D17 cut="+mode+" partial="+partial+" stillDue="+fresh.cards().size());
            returning=fresh;
        }
        var a=h.receive(returning,32000,3-taken);
        assertEquals(Map.of("crew",258f,"heavy_machinery",31f,"supplies",supplies,"metals",8f,"fuel",96f),a);
        assertEquals(250000f,returning.hold.credits.get());
        for(int i=0;i<2;i++){
            h.reload();
            assertEquals(backup,f.proofs().get(id));
            assertEquals(2,f.proofs().size());
            assertEquals(COMMITTED,f.journal.advance(h.b));
            assertEquals(COMMITTED,f.journal.advance(f.ticket));
            assertEquals(trade,json(f.host.get(DebrisMarketRecoveryTest.HOST)));
            assertEquals(bBefore,f.archived("B").encodeBody());
            port.restart();
            port.finish(f.b.sector,port.deliver(f.host,ask).get(0));
            port.finish(f.b.sector,late);
            assertEquals(trade,json(f.host.get(DebrisMarketRecoveryTest.HOST)));
            assertEquals(7f,port.stock().get("supplies"));
            assertEquals(250080f,f.b.hold.credits.get());
            assertEquals(82f,f.b.hold.goods.get("supplies"));
            for(var seat:List.of(returning,f.b)){
                var probe=f.new Guest(seat.id,false);
                var data=probe.sector.getPersistentData();
                data.put("coop.campaignId","campaign");data.put("coop.localPlayerId",seat.id);data.put("coop.seedString","seed");
                probe.restore(f.archived(seat.id));
                var replay=DebrisReturnTransfer.apply(probe.sector,"campaign","seed",seat.id,id,receipt,()->true,DebrisNativeResume::restorePosted);
                assertTrue(replay.contains("仍需"),replay);
                System.out.println("D17 cold="+i+" mode="+mode+" op="+id+" seat="+seat.id+" stock="+probe.hold.goods
                        +" cash="+probe.hold.credits.get()+" receipts="+f.proofs().size()+" market="+coop.handshake.CoopChecksum.sha256Text(trade));
                assertEquals(seat.hold.goods,probe.hold.goods);
                assertEquals(seat.hold.credits.get(),probe.hold.credits.get());
                assertTrue(probe.cards().isEmpty());
                assertFalse(CoopDebrisFence.busy(f.host,seat.id));
            }
        }
        System.out.println("B16 missing both recovered op="+id+" B sold 2 cash="+f.b.hold.credits.get()+
                " shelf="+port.stock()+" B="+f.b.hold.goods+" A="+a);
    }
}
