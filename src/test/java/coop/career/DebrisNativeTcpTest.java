package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData;
import com.fs.starfarer.api.impl.campaign.procgen.themes.SalvageEntityGeneratorOld;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopSharedDebris;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.*;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.testing.ApiProxies.proxy;
import static coop.compat.CoopNexCommandLedger.json;

/** H registration is supplied by the fixture. No network-originated order creation. */
class DebrisNativeTcpTest extends DebrisTcpHarness {
    final DebrisHandoffTest same=new DebrisHandoffTest();
    DebrisNativeTcpTest() { f=same.f; }
    static DropData drop(String item) {
        var d=new DropData();
        d.chances=4; d.maxChances=7; d.addCommodity(item,1);
        return d;
    }
    @BeforeEach void open() throws Exception {
        CoopGuestMirrorHandle.clear();
        same.open();
        var engine=coop.career.fixtures.CareerEngineFixture.sector(f.host,new ArrayList<>());
        var stock=Global.getSector();
        Global.setSector(DebrisHostJournalTest.with(SectorAPI.class,stock,
                Map.of("getMemoryWithoutUpdate",engine.getMemoryWithoutUpdate(),"getMemory",engine.getMemory(),
                        "getIntelManager",engine.getIntelManager(),"getCampaignUI",engine.getCampaignUI())));
        f.world.terrainRandom.add(drop("metals"));
        var wrong=SalvageEntityGeneratorOld.getSalvageSpec(Entities.DEBRIS_FIELD_SHARED);
        wrong.getDropRandom().add(drop("food"));
        CoopGuestMirrorHandle.publish("A",f.a.actor);
        CoopGuestMirrorHandle.publish("B",f.b.actor);
    }
    @AfterEach void close() throws Exception {
        try { closeRoom(); } finally { CoopGuestMirrorHandle.clear(); same.close(); }
    }
    void prepare() {
        f.journal.reserve(f.ticket,f.a.actor,f.world.field);
        f.journal.holdGuest(f.ticket,f.a.sector,"A");
    }
    String click(MissionTcpRoom312.End who,int field) throws Exception {
        Global.setSector(worlds.get(who));
        var receiver=channel(who);
        receiver.accepted(null);
        assertNotNull(CoopCareerIntel.attach(Global.getSector(),receiver));
        var lines=new ArrayList<String>();
        var options=proxy(OptionPanelAPI.class,(name,args)->null);
        var text=proxy(TextPanelAPI.class,(name,args)->{
            if ("addPara".equals(name)) lines.add((String)args[0]);
            return null;
        });
        // Guest has a different object and a different drop table. Only the location and field agree.
        var world=new SharedDebrisSalvageTest.World(2);
        world.terrainRandom.add(drop("fuel"));
        var memory=world.fields.get(field).getEntity().getMemoryWithoutUpdate();
        memory.set(MemFlags.SALVAGE_DEBRIS_FIELD,world.fields.get(field));
        var target=proxy(SectorEntityToken.class,(name,args)->switch(name) {
            case "getMemoryWithoutUpdate" -> memory;
            case "getCustomEntityType" -> Entities.DEBRIS_FIELD_SHARED;
            case "getDropRandom" -> world.terrainRandom;
            default -> null;
        });
        var dialog=proxy(InteractionDialogAPI.class,(name,args)->switch(name) {
            case "getInteractionTarget" -> target;
            case "getTextPanel" -> text;
            case "getOptionPanel" -> options;
            default -> null;
        });
        var cmd=new CoopSharedDebris();
        assertTrue(cmd.execute("coopSharedDebrisSalvage",dialog,Misc.tokenize("matches salSalvage"),Map.of()));
        assertTrue(lines.isEmpty());
        assertTrue(cmd.execute("coopSharedDebrisSalvage",dialog,Misc.tokenize("run salSalvage"),Map.of()));
        return String.join(" ",lines);
    }
    @ParameterizedTest @ValueSource(ints={2,3})
    void originalRuleCommandOverTcpUsesOnlyThePinnedTerrainAndKeyedMirror(int seats) throws Exception {
        prepare();
        var a=connect(seats);
        assertTrue(click(a,1).contains("暂不能"));
        assertTrue(click(a,0).contains("本人原预约"));
        click(a,0);
        waitFor(()->!parts(a).isEmpty());
        assertFalse(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()),channel(a).notice());
        assertEquals(COMMITTED,f.journal.inspect(f.ticket));
        var proof=f.proofs().get(f.ticket.id());
        assertNotNull(proof);
        var goods=same.receive(f.a,1600,1);
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"metals",5f,"ore",20f),goods);
        assertEquals(1000f,f.b.hold.resources());
        assertTrue(f.world.field.isScavenged());
        var own=room.host.net.received.stream().filter(m->m.type()==CoopMessages.Type.CAREER
                && CoopJson.parseObject(m.payloadJson()).containsKey("nativeReservation")).toList();
        assertEquals(1,own.size());
        var first=own.get(0);
        assertFalse(first.payloadJson().contains("metals"));
        assertFalse(first.payloadJson().contains("fuel"));
        int count=parts(a).size();
        assertTrue(a.net.sendToPeerIfConnected(room.host.id(),CoopMessages.career(a.session.sessionId(),
                a.net.nextSeq(),room.now.get(),first.payloadJson())));
        waitFor(()->parts(a).size()>count);
        assertEquals(proof,f.proofs().get(f.ticket.id()));
        assertTrue(f.a.cards().isEmpty());
        assertEquals(goods,f.a.hold.goods);
        assertEquals(870,worlds.get(room.host).getPlayerFleet().getCargo().getCrew());
        // The original transfer id pins the old unclaimed image. After claims it must be
        // invalidated, not spliced into a transfer of a different revision.
        assertTrue(parts(a).get(0).payloadJson().contains("part"));
        var late=CoopJson.parseObject(parts(a).get(count).payloadJson());
        assertTrue(late.containsKey("error"));
        assertFalse(late.containsKey("part"));
        var newPull=CoopJson.parseObject(first.payloadJson());
        newPull.put("request",UUID.randomUUID().toString());
        assertTrue(a.net.sendToPeerIfConnected(room.host.id(),CoopMessages.career(a.session.sessionId(),
                a.net.nextSeq(),room.now.get(),json(newPull))));
        waitFor(()->parts(a).size()>count+1);
        var newReply=CoopJson.parseObject(parts(a).get(count+1).payloadJson());
        assertTrue(newReply.containsKey("part"));
        var raw=CoopJson.parseObject(new String(Base64.getDecoder().decode((String)newReply.get("part")),
                java.nio.charset.StandardCharsets.UTF_8));
        assertEquals(f.archived("A").encodeBody(),raw.get("snapshot"));
        assertEquals(proof,raw.get("proof"));
        System.out.println("B16 NATIVE seats="+seats+" ticket="+f.ticket.id()+" goods="+goods+" proof="+proof);
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3,4,5})
    void missingOrChangedTerrainAndFleetStayUncharged(int fault) throws Exception {
        prepare();
        switch (fault) {
            case 0 -> f.world.terrainRandom.clear();
            case 1 -> f.world.field.getParams().baseSalvageXP=100;
            case 2 -> f.world.field.getParams().defenderProb=1;
            case 3 -> CoopGuestMirrorHandle.clearIfSame("A",f.a.actor);
            case 4 -> f.a.hold.goods.put("crew",499f);
            case 5 -> f.world.terrainRandom.get(0).chances+=9;
        }
        String original=f.archived("A").encodeBody();
        var a=connect(3);
        assertTrue(click(a,0).contains("本人原预约"));
        waitFor(()->!parts(a).isEmpty());
        assertTrue(channel(a).notice().contains("保留"));
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        assertEquals(original,f.archived("A").encodeBody());
        assertEquals(BEFORE,f.journal.inspect(f.ticket));
        assertFalse(f.world.field.isScavenged());
        assertTrue(f.proofs().isEmpty());
    }
    @Test void noLiveAdmissionOrForgedResult() throws Exception {
        var a=connect(3);
        assertTrue(click(a,0).contains("暂不能"));
        var s=a.session.sessionId();
        var body=json(Map.of("kind",CareerFleetRecovery.PULL,"request",UUID.randomUUID().toString(),
                "lease",s+"|"+a.session.peerSessionId(),"slot",DebrisReturnTransfer.SLOT,
                "offset",0,"stamp",f.ticket.id(),"nativeReservation",Map.of("id",f.ticket.id(),"batch","invented")));
        assertTrue(a.net.sendToPeerIfConnected(room.host.id(),CoopMessages.career(s,a.net.nextSeq(),room.now.get(),body)));
        waitFor(()->!parts(a).isEmpty());
        assertTrue(CoopJson.parseObject(parts(a).get(0).payloadJson()).containsKey("error"));
        assertTrue(f.proofs().isEmpty());
        assertTrue(CareerBoard.table(f.host,"debrisOperations").isEmpty());
        assertEquals(1000f,f.a.hold.resources());
    }

    @ParameterizedTest @ValueSource(booleans={true,false})
    void bothGuestsUseDialogOnSameTerrainWithoutRerollingTheInterruptedParent(boolean remote) throws Exception {
        var cuts=new java.util.concurrent.atomic.AtomicInteger();
        f.host.put("coop.career.debrisOperations.v1",new LinkedHashMap<String,String>(){
            @Override public String put(String id,String raw) {
                String result=super.put(id,raw);
                if (id.equals(f.ticket.id()) && cuts.get()==0 && CoopDebrisFence.checked(raw).containsKey("emptyAfterDebit")) {
                    cuts.incrementAndGet();
                    throw new IllegalStateException("B16_TEST_CUT_AFTER_VERIFIED_DEBIT");
                }
                return result;
            }
        });
        f.journal=new DebrisHostJournal(f.host,"campaign","branch-1");
        if (remote) f.journal.registerRemote(f.ticket,f.a.actor,f.world.field);
        else prepare();
        var a=connect(3);
        if (remote) observeOffer(a);
        assertTrue(click(a,0).contains("本人原预约"));
        waitFor(()->!parts(a).isEmpty());
        assertEquals(1,cuts.get());
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        assertTrue(CoopGuestFleetImage.portableSalvage(f.archived("A")).isEmpty());
        assertTrue(CoopJson.parseObject(parts(a).get(0).payloadJson()).containsKey("error"));
        Global.setSector(worlds.get(room.host));
        var proof=f.proofs().get(f.ticket.id());
        var charged=f.archived("A").encodeBody();
        same.addStock();
        var b=room.ends.get(2);
        if (remote) {
            f.journal.registerRemote(same.b,f.b.actor,f.world.field);
            observeOffer(b);
        } else same.book();
        assertTrue(click(b,0).contains("本人原预约"));
        waitFor(()->!parts(b).isEmpty());
        assertEquals(COMMITTED,f.journal.inspect(same.b));
        assertEquals(DEBIT,f.journal.inspect(f.ticket));
        assertEquals(charged,f.archived("A").encodeBody());
        var goods=same.receive(f.b,800,2);
        assertEquals(Map.of("crew",500f,"heavy_machinery",500f,"supplies",7f,"metals",2f),goods);
        assertFalse(f.world.field.isScavenged());
        assertTrue(click(a,0).contains("本人原预约"));
        waitFor(()->parts(a).size()>1);
        assertEquals(COMMITTED,f.journal.inspect(f.ticket));
        assertTrue(f.world.field.isScavenged());
        assertEquals(5f,same.receive(f.a,900,1).get("metals"));
        assertEquals(proof,f.proofs().get(f.ticket.id()));
        assertEquals(2,f.proofs().size());
        same.reload();
        for (var g:List.of(f.a,f.b)) {
            var late=f.new Guest(g.id,false);
            late.restore(f.archived(g.id));
            assertEquals(g.hold.goods,late.hold.goods);
            assertTrue(late.cards().isEmpty());
        }
        System.out.println("B16 NATIVE-HANDOFF remote="+remote+" A="+f.ticket.id()+" B="+same.b.id()+" goodsA="+f.a.hold.goods+" goodsB="+goods);
    }
    static List<CoopMessages.Message> offers(MissionTcpRoom312.End e) {
        return e.net.received.stream().filter(m -> m.type()==CoopMessages.Type.CAREER
                && DebrisNativeResume.OFFER.equals(CoopJson.parseObject(m.payloadJson()).get("kind"))).toList();
    }
    void sync(MissionTcpRoom312.End actor,String lease) {
        var sid=actor.session.sessionId();
        var body=json(Map.of("kind","SYNC","cursor",0,"view","","lease",sid+"|"+lease));
        assertTrue(actor.net.sendToPeerIfConnected(room.host.id(),
                CoopMessages.career(sid,actor.net.nextSeq(),room.now.get(),body)));
    }
    void observeOffer(MissionTcpRoom312.End actor) throws Exception {
        int n=offers(actor).size();
        sync(actor,actor.session.peerSessionId());
        waitFor(()->offers(actor).size()>n);
        String raw=offers(actor).get(n).payloadJson();
        var msg=CoopJson.parseObject(raw);
        assertEquals(Set.of("kind","lease","reservation"),msg.keySet());
        var reservation=coop.compat.CoopNexCommandLedger.map(msg.get("reservation"));
        assertEquals(Set.of("ticket","challenge","revision","before"),reservation.keySet());
        assertFalse(raw.contains("metals") || raw.contains("\"ore\"") || raw.contains("batch")
                || raw.contains("cargo") || raw.contains("receipt") || raw.contains("seed"));
        assertFalse(CoopDebrisCargo.localHold(worlds.get(actor).getPersistentData()));
    }
    @ParameterizedTest @ValueSource(ints={2,3})
    void onlyHRegistersAndTheOriginalGuestAcknowledgesFromItsOwnDialog(int seats) throws Exception {
        f.journal.registerRemote(f.ticket,f.a.actor,f.world.field);
        var a=connect(seats);
        sync(a,"previous");
        if (seats==3) sync(room.ends.get(2),room.ends.get(2).session.peerSessionId());
        observeOffer(a);
        assertEquals(1,offers(a).size());
        if (seats==3) assertTrue(offers(room.ends.get(2)).isEmpty());
        assertTrue(click(a,1).contains("暂不能"));
        assertTrue(f.proofs().isEmpty());
        assertEquals(BEFORE,f.journal.inspect(f.ticket));
        assertTrue(click(a,0).contains("本人原预约"));
        waitFor(()->!parts(a).isEmpty());
        assertEquals(COMMITTED,f.journal.inspect(f.ticket),channel(a).notice());
        assertFalse(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        var image=f.archived("A").encodeBody();
        var received=same.receive(f.a,1600,1);
        assertEquals(Map.of("crew",497f,"heavy_machinery",489f,"metals",5f,"ore",20f),received);
        assertTrue(click(a,0).contains("暂不能"));
        assertEquals(1,f.proofs().size());
        System.out.println("B16 PAIR seats="+seats+" id="+f.ticket.id()+" posted="+
                coop.handshake.CoopChecksum.sha256Text(image)+" goods="+received);
    }
    @ParameterizedTest @ValueSource(ints={0,1,2,3})
    void advertisementAloneCannotAuthorizeDebit(int change) throws Exception {
        f.journal.registerRemote(f.ticket,f.a.actor,f.world.field);
        String before=f.archived("A").encodeBody();
        var a=connect(3);
        observeOffer(a);
        var payload=CoopJson.parseObject(offers(a).get(0).payloadJson());
        var offer=coop.compat.CoopNexCommandLedger.map(payload.get("reservation"));
        if (change==0) f.a.hold.goods.put("ore",19f);
        if (change==1) room.now.addAndGet(15001L);
        if (change==2) f.a.sector.getPersistentData().put("coop.seedString","other");
        if (change==3) f.a.sector.getPersistentData().put("coop.localPlayerId","B");
        assertTrue(click(a,0).contains("暂不能"));
        assertFalse(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        String sid=a.session.sessionId();
        var fake=Map.of("id",f.ticket.id(),"site",f.ticket.site(),"before",offer.get("before"),
                "revision",offer.get("revision"),"receipt",offer.get("challenge"));
        String request=json(Map.of("kind",CareerFleetRecovery.PULL,"request",UUID.randomUUID().toString(),
                "lease",sid+"|"+a.session.peerSessionId(),"slot",DebrisReturnTransfer.SLOT,"offset",0,
                "stamp",f.ticket.id(),DebrisNativeResume.KEY,fake));
        assertTrue(a.net.sendToPeerIfConnected(room.host.id(),CoopMessages.career(sid,a.net.nextSeq(),room.now.get(),request)));
        waitFor(()->!parts(a).isEmpty());
        assertTrue(CoopJson.parseObject(parts(a).get(0).payloadJson()).containsKey("error"));
        assertEquals(BEFORE,f.journal.inspect(f.ticket));
        assertEquals(before,f.archived("A").encodeBody());
        assertTrue(f.proofs().isEmpty());
        assertFalse(f.world.field.isScavenged());
    }
    @Test void lostPairReceiptUsesTheOriginalArchiveToAbortWithoutRefund() throws Exception {
        f.journal.registerRemote(f.ticket,f.a.actor,f.world.field);
        String before=f.archived("A").encodeBody();
        var a=connect(2);
        observeOffer(a);
        var payload=CoopJson.parseObject(offers(a).get(0).payloadJson());
        var offer=coop.compat.CoopNexCommandLedger.map(payload.get("reservation"));
        // The local hold landed but the first receipt did not leave the client.
        Global.setSector(f.a.sector);
        CoopDebrisCargo.holdOffered(f.a.sector,"A","campaign","seed",f.ticket.binding(),
                (String)offer.get("revision"),(String)offer.get("before"),(String)offer.get("challenge"));
        assertTrue(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()));
        assertEquals(BEFORE,f.journal.inspect(f.ticket));
        request(a);
        waitFor(()->!parts(a).isEmpty());
        assertFalse(CoopDebrisCargo.localHold(f.a.sector.getPersistentData()),channel(a).notice());
        assertEquals(ABORTED,f.journal.inspect(f.ticket));
        assertEquals(before,f.archived("A").encodeBody());
        assertEquals(Map.of("crew",500f,"heavy_machinery",500f,"ore",20f),f.a.hold.goods);
        assertFalse(f.world.field.isScavenged());
        assertTrue(f.proofs().isEmpty());
    }
}
