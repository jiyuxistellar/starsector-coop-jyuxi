package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec;
import coop.net.CoopJson;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.career.DebrisHostJournalTest.with;
import static coop.save.CoopGuestSnapshotStore.rememberComplete;
import static org.junit.jupiter.api.Assertions.*;

/** D3 G17. The field, inputs and accident come from the D17cut numbers.
 * Generated operation, parties and live supply history. No campaign deserialization. */
class DebrisD17HandoffTest {
    final DebrisHandoffTest h=new DebrisHandoffTest();
    final DebrisHostJournalTest f=h.f;
    static final String KEY="coop.recovery.cargoRevision."+coop.handshake.CoopChecksum.sha256Text("A");
    static final long SEED=-4861357031604208517L;
    static final String HOLD="coop.guestSnapshots.debrisHold.v1";
    CoopGuestSnapshot parent;
    Map<String,Object> save;
    String original;
    Map<String,Object> proof;

    void configure()throws Exception{
        var field=f.world.field;var params=field.getParams();
        params.bandWidthInEngine=238.58966f;
        params.baseDensity=1f;
        params.baseSalvageXP=0;
        var basic=new SalvageEntityGenDataSpec.DropData();basic.group="basic";basic.value=6192;
        f.world.terrainValue.add(basic);
        Global.setSector(with(SectorAPI.class,Global.getSector(),Map.of("getEconomy",DebrisHistoricTerrainTest.prices())));
    }
    @BeforeEach void open() throws Exception {
        h.open();
        configure();
        f.world.field.getParams().density=0x1.9a0a62p-4f;
        f.world.field.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED,SEED);
        for(var seat:List.of(f.a,f.b)){
            seat.hold.goods.remove("ore");
            seat.hold.goods.putAll(Map.of("crew",258f,"heavy_machinery",33f,"fuel",93f,
                    "supplies",seat==f.a?52f:77f));
            seat.hold.credits.set(250000f);
            if(seat==f.a) {
                // Build a measured prefix of the same depth, without copying old revision IDs.
                for(int i=30;i>0;--i){
                    seat.hold.goods.put("supplies",52f+i);
                    seat.capture(219+30-i);
                }
                seat.hold.goods.put("supplies",52f);
            }
            assertTrue(rememberComplete(f.host,seat.capture(300)));
        }
        save=f.a.sector.getPersistentData();
        parent=f.archived("A");
        assertEquals(33,((List<?>)((Map<?,?>)save.get(KEY)).get("path")).size());
        f.a.hold.goods.put("supplies",51f);
        assertTrue(rememberComplete(f.host,f.a.capture(400)));
    }
    @AfterEach void close(){h.close();}

    void pair(DebrisHostJournal.Ticket t,DebrisHostJournalTest.Guest seat){
        var actor=seat==f.a?f.a.actor:h.visitor();
        var field=f.world.field;
        f.journal.registerRemote(t,actor,field);
        var offer=DebrisNativeResume.offer(f.host,seat.id,"campaign","seed");
        assertEquals(t.binding(),offer.get("ticket"));
        var host=Global.getSector();
        try {
            Global.setSector(seat.sector);
            CoopDebrisCargo.holdOffered(seat.sector,seat.id,"campaign","seed",t.binding(),
                    (String)offer.get("revision"),(String)offer.get("before"),(String)offer.get("challenge"));
        }finally{ Global.setSector(host); }
        var hash=CoopJson.parseObject((String)seat.sector.getPersistentData().get(HOLD)).get("hash");
        assertTrue(f.journal.confirmOffer(t,(String)hash,()->true));
        assertTrue(f.journal.beginRegistered(t,actor,()->true));
        assertFalse(f.journal.beginRegistered(t,actor,()->true));
    }
    void cut(){
        pair(f.ticket,f.a);
        original=f.proofs().get(f.ticket.id());
        proof=CoopJson.parseObject(original);
        System.out.println("D17 AUTO op="+f.ticket.id()+" debit="+proof.get("debit")+" end="+proof.get("end")+" batch="+proof.get("batch"));
        assertEquals(new CoopDebrisArchive.Materials(0,4),CoopDebrisArchive.Materials.read(proof.get("debit")));
        assertEquals("0x0.0p0:811218241962667596:1",proof.get("end"));
        var stacks=new TreeMap<String,Float>();
        for(var raw:(List<?>)CoopJson.parseObject((String)proof.get("batch")).get("assets")){
            var item=(Map<?,?>)raw;
            assertEquals("A",item.get("player"));
            assertTrue(((String)item.get("id")).startsWith("wreck-loot:"+f.ticket.id()+":"));
            assertNull(stacks.put((String)item.get("item"),((Number)item.get("qty")).floatValue()));
        }
        assertEquals(Map.of("metals",8f,"heavy_machinery",2f,"fuel",3f),stacks);
        assertEquals(SEALED,f.journal.inspect(f.ticket));
        assertEquals(DEBIT,f.journal.advance(f.ticket));
        assertEquals(new CoopDebrisArchive.Materials(258,29),CoopDebrisArchive.materials(f.archived("A")));
        assertTrue(CoopGuestFleetImage.portableSalvage(f.archived("A")).isEmpty());
        assertEquals(33f,f.a.hold.goods.get("heavy_machinery"));
    }

    private void reload()throws Exception{
        h.reload();configure();
    }
    private static final Map<String,Float> B_START=Map.of("supplies",77f,"fuel",93f,"crew",258f,"heavy_machinery",33f);
    private static final Map<String,Float> B_FINISH=Map.of("supplies",84f,"fuel",93f,"crew",258f,"heavy_machinery",33f,"metals",2f);
    private void takeover(boolean positive,boolean damaged)throws Exception{
        String aDebited=f.archived("A").encodeBody();
        String bBefore=f.archived("B").encodeBody();
        reload();
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        if(damaged){
            f.proofs().remove(f.ticket.id());
            assertEquals(RECONCILING,f.journal.advance(f.ticket));
            assertNull(DebrisReturnTransfer.offer(f.host,"campaign","seed","A",f.ticket.id()));
        }
        var start=SharedDebrisSalvage.cursor(f.world.field,false);
        assertEquals("B16 no independent remainder",assertThrows(IllegalStateException.class,
                ()->f.journal.registerRemote(h.b,h.visitor(),f.world.field)).getMessage());
        assertFalse(f.proofs().containsKey(h.b.id()));
        assertEquals(bBefore,f.archived("B").encodeBody());
        assertEquals(B_START,f.b.hold.goods);
        if(positive){
            h.addStock();
            pair(h.b,f.b);
            assertEquals(DEBIT,f.journal.advance(h.b));f.finish(h.b);
            assertFalse(f.journal.syncGuest(f.ticket,f.b.sector,"B"));
            assertTrue(f.journal.syncGuest(h.b,f.b.sector,"B"));
            assertEquals(B_FINISH,h.receive(f.b,600,2));
            assertEquals(0f,CoopDebrisArchive.Materials.read(CoopJson.parseObject(f.proofs().get(h.b.id())).get("debit")).machinery());
            assertFalse(CoopDebrisFence.busy(f.host,"B"));
            assertEquals(start,SharedDebrisSalvage.cursor(f.world.field,false));
            if(damaged)assertFalse(f.journal.restoreEvidence(f.ticket,f.proofs().get(h.b.id())));
        }
        assertEquals(aDebited,f.archived("A").encodeBody());
        reload();
        if(damaged){
            assertEquals(RECONCILING,f.journal.cancel(f.ticket));
            assertFalse(f.journal.restoreEvidence(f.ticket,original+"x"));
            var cards=DebrisEvidence.cards(f.host,"H",true);
            assertEquals(1,cards.size());var c=cards.get(0);
            assertTrue(DebrisEvidence.request(f.host,"H",true,c,c.choices().get(0)).contains("已补回"));
        }
        assertEquals(original,f.proofs().get(f.ticket.id()));
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertEquals(MANIFEST,f.journal.advance(f.ticket));
        reload();
        assertEquals(MANIFEST,f.journal.inspect(f.ticket));
        assertEquals(COMMITTED,f.journal.advance(f.ticket));
        assertEquals(COMMITTED,f.journal.cancel(f.ticket));
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertEquals(proof.get("end"),SharedDebrisSalvage.cursor(f.world.field,false).wire());
        assertEquals(positive?2:1,f.proofs().size());
    }

    private DebrisHostJournalTest.Guest restore(CoopGuestSnapshot image)throws Exception{
        var g=f.new Guest(image.getPlayerId(),false);
        var data=g.sector.getPersistentData();
        data.put("coop.campaignId","campaign");data.put("coop.localPlayerId",g.id);data.put("coop.seedString","seed");
        g.restore(image);
        return g;
    }
    private String recover(DebrisHostJournalTest.Guest g,byte[] receipt) {
        return DebrisReturnTransfer.apply(g.sector,"campaign","seed",g.id,f.ticket.id(),receipt,()->true,
                DebrisNativeResume::restorePosted);
    }

    void cold(DebrisHostJournalTest.Guest a,Map<String,Float> expected,byte[] receipt,boolean positive)throws Exception{
        var proofSet=Map.copyOf(f.proofs());
        for(int i=0;i<2;i++){
            reload();
            assertEquals(COMMITTED,f.journal.advance(f.ticket));
            assertFalse(f.journal.beginRegistered(f.ticket,a.actor,()->true));
            assertEquals(proofSet,f.proofs());
            assertEquals(proof.get("end"),SharedDebrisSalvage.cursor(f.world.field,false).wire());
            var prior=restore(f.archived("A"));var other=restore(f.archived("B"));
            assertTrue(prior.cards().isEmpty());assertTrue(other.cards().isEmpty());
            assertFalse(CoopDebrisFence.busy(f.host,"A"));assertFalse(CoopDebrisFence.busy(f.host,"B"));
            assertTrue(recover(prior,receipt).contains("仍需"));
            assertTrue(recover(other,receipt).contains("仍需"));
            assertEquals(expected,prior.hold.goods);
            assertEquals(a.hold.credits.get(),prior.hold.credits.get());
            assertEquals(positive?B_FINISH:B_START,other.hold.goods);
            assertEquals(250000f,other.hold.credits.get());
            if(positive)assertEquals(COMMITTED,f.journal.advance(h.b));
            System.out.println("D17 COLD generation="+i+" op="+f.ticket.id()+" A="+prior.hold.goods+" cash="+prior.hold.credits.get()
                    +" B="+other.hold.goods+" proofs="+proofSet.size()+" cursor="+proof.get("end"));
        }
    }

    @ParameterizedTest @ValueSource(strings={"noRemainder","positive","repair","empty","interrupt","same","prior","lostSteps","fuel","forged","wallet"})
    void threeSeatsDebitedParentAndLateReservation(String mode)throws Exception{
        cut();
        boolean positive=!mode.equals("noRemainder");
        takeover(positive,mode.equals("repair"));
        var offer=DebrisReturnTransfer.offer(f.host,"campaign","seed","A",f.ticket.id());
        assertNotNull(offer);
        var receipt=offer.wire();
        var late=restore(mode.equals("empty")?f.archived("A"):parent);
        var stock=late.hold.goods;
        float balance=Set.of("empty","prior","same").contains(mode)?51f:45f;
        if(!mode.equals("empty")){
            assertEquals(52f,stock.get("supplies"));assertEquals(33f,stock.get("heavy_machinery"));
            if(!mode.equals("prior")) {
                if(!mode.equals("same")){
                    if(mode.equals("fuel"))stock.put("fuel",92f);
                    stock.put("supplies",49f);late.capture(701);
                    stock.put("fuel",93f);
                    stock.put("supplies",46f);late.capture(702);
                }
                stock.put("supplies",balance);var head=late.capture(703);
                if(mode.equals("lostSteps")){late=restore(head);stock=late.hold.goods;}
                if(mode.equals("wallet"))late.hold.credits.set(249999f);
                if(mode.equals("forged")){
                    var data=late.sector.getPersistentData();
                    var rev=(Map<?,?>)data.get(KEY);
                    var path=new ArrayList<>((List<?>)rev.get("path"));
                    path.remove(path.size()-2);
                    data.put(KEY,Map.of("path",path,"inventory",rev.get("inventory")));
                }
            }
            var before=Map.copyOf(stock);
            var interrupted=mode.equals("interrupt");
            late.hold.interruptAfterLoss=interrupted;
            var answer=recover(late,receipt);
            System.out.println("D17 RECOVER mode="+mode+" op="+f.ticket.id()+" before="+before+" after="+stock+" answer="+answer);
            if(Set.of("lostSteps","fuel","wallet","forged").contains(mode)){
                assertTrue(answer.contains("仍需"));
                assertEquals(before,stock);assertTrue(late.cards().isEmpty());
                assertFalse(CoopDebrisCargo.localHold(late.sector.getPersistentData()));
                assertTrue(CoopDebrisFence.busy(f.host,"A"));
                assertEquals(original,f.proofs().get(f.ticket.id()));
                assertEquals(B_FINISH,f.b.hold.goods);
                return;
            }
            if(interrupted){
                assertTrue(answer.contains("仍需"));
                assertTrue(CoopDebrisCargo.localHold(late.sector.getPersistentData()));
                answer=DebrisReturnTransfer.apply(late.sector,"campaign","seed","A",f.ticket.id(),receipt,()->true);
            }
            assertTrue(answer.contains("已按"),answer);
        }
        assertEquals(Map.of("crew",258f,"heavy_machinery",29f,"supplies",balance,"fuel",93f),stock);
        assertTrue(rememberComplete(f.host,late.capture(1000)));
        assertFalse(CoopDebrisFence.busy(f.host,"A"));
        var expected=Map.of("crew",258f,"heavy_machinery",31f,"supplies",balance,"fuel",96f,"metals",8f);
        assertEquals(expected,h.receive(late,1100,3));
        assertEquals(250000f,late.hold.credits.get());
        cold(late,expected,receipt,positive);
    }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void marketBetweenDebitAndReturnKeepsTheOriginalSaleAndRewardSeparate(boolean buy)throws Exception{
        cut();
        var port=new coop.campaign.DebrisCheckoutPort();
        var stock=port.stock();stock.put("heavy_machinery",12f);
        var g=f.a;
        if(buy)port.trade(g.sector,Map.of("heavy_machinery",2f),Map.of(),-300f);
        else port.trade(g.sector,Map.of("supplies",2f),Map.of("heavy_machinery",3f),250f);
        assertTrue(port.poll(g.sector).isEmpty());
        takeover(true,false);
        var receipt=DebrisReturnTransfer.offer(f.host,"campaign","seed","A",f.ticket.id()).wire();
        Global.setSector(g.sector);
        String ans=DebrisReturnTransfer.apply(g.sector,"campaign","seed","A",f.ticket.id(),receipt,()->true);
        assertTrue(ans.contains("原市场订单"),ans);
        port.restart();
        var req=port.poll(g.sector).get(0);
        var lost=port.deliver(f.host,req).get(0);
        String checkout=coop.compat.CoopNexCommandLedger.json(f.host.get(DebrisMarketRecoveryTest.HOST));
        var repeated=port.deliver(f.host,req).get(0);
        port.finish(g.sector,repeated);port.finish(g.sector,lost);
        assertEquals(buy?10f:15f,port.stock().get("heavy_machinery"));
        assertEquals(buy?5f:3f,port.stock().get("supplies"));
        assertEquals(buy?249700f:250250f,g.hold.credits.get());
        assertEquals(buy?31f:26f,g.hold.goods.get("heavy_machinery"));
        assertTrue(rememberComplete(f.host,g.capture(30000)));
        var expected=Map.of("crew",258f,"heavy_machinery",buy?33f:28f,"supplies",buy?51f:53f,"fuel",96f,"metals",8f);
        assertEquals(expected,h.receive(g,30100,3));
        cold(g,expected,receipt,true);
        assertEquals(checkout,coop.compat.CoopNexCommandLedger.json(f.host.get(DebrisMarketRecoveryTest.HOST)));
        assertEquals(buy?10f:15f,port.stock().get("heavy_machinery"));
        System.out.println("D17 MARKET buy="+buy+" op="+f.ticket.id()+" shelf="+port.stock()+" final="+expected);
    }

    @ParameterizedTest @ValueSource(strings={"held","atDebit","atSupply","late","walletFork","duringLoss"})
    void unknownCashChangeCannotReleaseTheHoldAndStrandTheHost(String cut)throws Exception{
        cut();takeover(true,false);
        var receipt=DebrisReturnTransfer.offer(f.host,"campaign","seed","A",f.ticket.id()).wire();
        var late=Set.of("held","walletFork","duringLoss").contains(cut)?f.a:restore(parent);
        var data=late.sector.getPersistentData();
        if(cut.equals("atDebit")){
            late.hold.goods.put("supplies",45f);late.capture(701);
        }
        if(cut.equals("atDebit")||cut.equals("atSupply")){
            late.hold.interruptAfterLoss=true;
            assertTrue(recover(late,receipt).contains("仍需"));
            assertTrue(CoopDebrisCargo.localHold(data));
        }
        var before=Map.copyOf(late.hold.goods);
        var sector=late.sector;
        var walletKey="coop.recovery.walletRevision."+coop.handshake.CoopChecksum.sha256Text("A");
        var wallet=(Map<?,?>)data.get(walletKey);
        if(cut.equals("walletFork")){
            assertNotNull(wallet);
            data.put(walletKey,Map.of("path",List.of(UUID.randomUUID().toString()),"inventory",wallet.get("inventory")));
        }else if(cut.equals("duringLoss")){
            var cargoType=com.fs.starfarer.api.campaign.CargoAPI.class;
            var cargo=cargoType.cast(java.lang.reflect.Proxy.newProxyInstance(cargoType.getClassLoader(),
                    new Class<?>[]{cargoType},(p,m,a)->{
                        var result=m.invoke(late.hold.cargo,a);
                        if(m.getName().equals("removeCommodity")&&"heavy_machinery".equals(a[0]))late.hold.credits.set(249999f);
                        return result;
                    }));
            var fleet=with(com.fs.starfarer.api.campaign.CampaignFleetAPI.class,sector.getPlayerFleet(),Map.of("getCargo",cargo));
            sector=with(SectorAPI.class,sector,Map.of("getPlayerFleet",fleet));
        }else late.hold.credits.set(249999f);
        var answer=cut.equals("late")?recover(late,receipt)
                :DebrisReturnTransfer.apply(sector,"campaign","seed","A",f.ticket.id(),receipt,()->true);
        boolean posted=false;
        if(answer.contains("已按"))posted=rememberComplete(f.host,late.capture(710));
        System.out.println("D17 CASH cut="+cut+" before="+before+" after="+late.hold.goods+" answer="+answer
                +" Hposted="+posted+" Hbusy="+CoopDebrisFence.busy(f.host,"A")+" Aheld="+CoopDebrisCargo.localHold(data));
        assertTrue(answer.contains("仍需"));
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        if(cut.equals("duringLoss"))assertEquals(29f,late.hold.goods.get("heavy_machinery"));
        else assertEquals(before,late.hold.goods);
        assertEquals(cut.equals("walletFork")?250000f:249999f,late.hold.credits.get());
        assertTrue(late.cards().isEmpty());
        assertEquals(!cut.equals("late"),CoopDebrisCargo.localHold(data));
        // Remove only the controlled conflicting input, then retry the same order.
        late.hold.credits.set(250000f);
        if(cut.equals("walletFork"))data.put(walletKey,wallet);
        var retry=cut.equals("late")?recover(late,receipt)
                :DebrisReturnTransfer.apply(late.sector,"campaign","seed","A",f.ticket.id(),receipt,()->true);
        assertTrue(retry.contains("已按"),retry);
        assertEquals(29f,late.hold.goods.get("heavy_machinery"));
        assertTrue(rememberComplete(f.host,late.capture(1000)));
        var expected=Map.of("crew",258f,"heavy_machinery",31f,"supplies",cut.equals("atDebit")?45f:51f,"fuel",96f,"metals",8f);
        assertEquals(expected,h.receive(late,1100,3));cold(late,expected,receipt,true);
    }

    @ParameterizedTest @ValueSource(strings={"supplyWallet","supplyAssets","machineryAssets"})
    void aSecondLedgerChangeStopsBeforeTheNextPhysicalWrite(String cut)throws Exception{
        cut();takeover(true,false);
        var receipt=DebrisReturnTransfer.offer(f.host,"campaign","seed","A",f.ticket.id()).wire();
        var g=restore(parent);
        var data=g.sector.getPersistentData();
        var wallet=CareerAssetCheckpoint.portable(g.sector,g.id);
        var walletKey="coop.recovery.walletRevision."+coop.handshake.CoopChecksum.sha256Text(g.id);
        var originalWallet=data.get(walletKey);
        var trigger=cut.startsWith("supply")?"supplies":"heavy_machinery";
        var cargoType=com.fs.starfarer.api.campaign.CargoAPI.class;
        var writes=new ArrayList<String>();
        var cargo=cargoType.cast(java.lang.reflect.Proxy.newProxyInstance(cargoType.getClassLoader(),
                new Class<?>[]{cargoType},(p,m,a)->{
                    var result=m.invoke(g.hold.cargo,a);
                    if(m.getName().equals("removeCommodity")){
                        writes.add((String)a[0]);
                        if(trigger.equals(a[0])){
                            if(cut.equals("supplyWallet")){
                                data.put(walletKey,Map.of("inventory",((Map<?,?>)originalWallet).get("inventory"),
                                        "path",List.of(UUID.randomUUID().toString())));
                            }else CareerAssetCheckpoint.notePlanetkiller(data,g.id);
                        }
                    }
                    return result;
                }));
        var fleet=with(com.fs.starfarer.api.campaign.CampaignFleetAPI.class,g.sector.getPlayerFleet(),Map.of("getCargo",cargo));
        var sector=with(SectorAPI.class,g.sector,Map.of("getPlayerFleet",fleet));
        var answer=DebrisReturnTransfer.apply(sector,"campaign","seed",g.id,f.ticket.id(),receipt,()->true,
                DebrisNativeResume::restorePosted);
        boolean posted=answer.contains("已按") && rememberComplete(f.host,g.capture(710));
        var hold=data.get(HOLD);
        var phase=hold==null?"released":CoopDebrisFence.checked((String)hold).get("phase");
        System.out.println("D17 LEDGER cut="+cut+" writes="+writes+" goods="+g.hold.goods+
                " phase="+phase+" posted="+posted+" busy="+CoopDebrisFence.busy(f.host,g.id)+" answer="+answer);
        assertTrue(answer.contains("仍需"));
        assertTrue(CoopDebrisFence.busy(f.host,g.id));
        assertEquals(trigger.equals("supplies")?"CREW":"MANIFEST",phase);
        assertEquals(250000f,g.hold.credits.get());
        assertEquals(51f,g.hold.goods.get("supplies"));
        assertEquals(trigger.equals("supplies")?33f:29f,g.hold.goods.get("heavy_machinery"));
        assertTrue(g.cards().isEmpty());
        var before=Map.copyOf(g.hold.goods);
        assertTrue(DebrisReturnTransfer.apply(g.sector,"campaign","seed",g.id,f.ticket.id(),receipt,()->true).contains("仍需"));
        assertEquals(before,g.hold.goods);
        assertEquals(hold,data.get(HOLD));
        assertEquals(original,f.proofs().get(f.ticket.id()));
        // Revert only the injected fork. Keep the actual physical debit and durable stage.
        data.put(walletKey,originalWallet);
        CareerAssetCheckpoint.prepareRestore(g.sector,g.id,wallet).run();
        var retry=DebrisReturnTransfer.apply(g.sector,"campaign","seed",g.id,f.ticket.id(),receipt,()->true);
        assertTrue(retry.contains("已按"),retry);
        assertFalse(CoopDebrisCargo.localHold(data));
        assertEquals(29f,g.hold.goods.get("heavy_machinery"));
        assertTrue(rememberComplete(f.host,g.capture(1000)));
        var expected=Map.of("crew",258f,"heavy_machinery",31f,"supplies",51f,"fuel",96f,"metals",8f);
        assertEquals(expected,h.receive(g,1100,3));
        cold(g,expected,receipt,true);
    }
}
