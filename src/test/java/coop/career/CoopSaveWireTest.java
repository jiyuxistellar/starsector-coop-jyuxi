package coop.career;
import com.fs.starfarer.api.Global;
import coop.net.*;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.List;
import coop.save.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopSaveWireTest extends DebrisTcpHarness {
    @BeforeEach void begin() throws Exception {
        CoopGuestSnapshotStore.clear();
        f=new DebrisHostJournalTest(); f.setUp();
    }
    @AfterEach void end() throws Exception {
        coop.seed.CoopWorldIdentityRegistry.invalidate();
        closeRoom(); f.cleanUp(); CoopGuestSnapshotStore.clear();
    }
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;
    final String[] owners={"league","league","league"};
    private final java.util.Map<com.fs.starfarer.api.campaign.SectorAPI,coop.seed.CoopWorldIdentity.Index> indexed=new java.util.IdentityHashMap<>();
    void selectWorld(com.fs.starfarer.api.campaign.SectorAPI s) {
        Global.setSector(s);
        coop.seed.CoopWorldIdentityRegistry.install(s,indexed.get(s));
        assertNotNull(coop.seed.CoopWorldIdentityRegistry.currentOrNull(s));
    }
    void replaceWorld(MissionTcpRoom312.End end,com.fs.starfarer.api.campaign.SectorAPI sector) throws Exception {
        worlds.put(end,sector);
        indexed.put(sector,coop.seed.CoopWorldIdentity.capture(sector));
    }
    private void worldViews() throws Exception {
        var graph=new coop.testing.GraphWorld299.World();
        for(int i=0;i<room.ends.size();i++) {
            int node=i;
            var e=room.ends.get(i);
            var market=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.econ.MarketAPI.class,(name,args)->switch(name){
                case "getId"->"test";
                case "getFactionId"->owners[node];
                default->null;
            });
            var economy=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.econ.EconomyAPI.class,
                    (name,args)->name.equals("getMarketsCopy")?java.util.List.of(market):null);
            var player=worlds.get(e).getPlayerFaction();
            if(player==null || player.getId()==null) player=DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.FactionAPI.class,player,java.util.Map.of("getId","player"));
            worlds.put(e,DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.SectorAPI.class,worlds.get(e),
                    java.util.Map.of("getAllFactions",java.util.List.of(player),"getPlayerFaction",player,"getEconomy",economy,
                            "getStarSystems",graph.sector.getStarSystems(),"getAllLocations",graph.sector.getAllLocations())));
            var world=worlds.get(e);
            indexed.put(world,coop.seed.CoopWorldIdentity.capture(world));
        }
    }
    void setup(boolean hold) throws Exception {
        if (hold) {
            f.host.put("coop.seedString","seed");
            f.a.sector.getPersistentData().putAll(java.util.Map.of("coop.localPlayerId","A","coop.seedString","seed","coop.campaignId","campaign"));
            f.journal.reserve(f.ticket,f.a.actor,f.world.field);
            f.journal.holdGuest(f.ticket,f.a.sector,"A");
            f.journal.calculate(f.ticket,f.a.actor,f.target(0,true));
            assertEquals(DebrisHostJournal.Step.DEBIT,f.journal.advance(f.ticket));
        }
        connect(3);worldViews();
        var method=CoopNetPump.class.getDeclaredMethod("drainInbound");
        method.setAccessible(true);
        for (var e:room.ends.subList(1,3)) {
            worlds.get(e).getPersistentData().put("coop.campaignId","campaign");
        }
        selectWorld(worlds.get(room.host));
        var hook=CoopNetPump.class.getDeclaredField("saveIdle");hook.setAccessible(true);
        hook.set(room.host.pump,(Runnable)()->{
            try {
                room.io();
                for (var e:room.ends.subList(1,3)) {
                    selectWorld(worlds.get(e));method.invoke(e.pump);
                }
                room.io();Thread.sleep(2);
            } catch(Exception ex) {throw new AssertionError(ex);}
            finally {selectWorld(worlds.get(room.host));}
        });
    }
    @Test void sameLeaseAndImageCannotHideMarketOwnedByDifferentFaction() throws Exception {
        setup(false);
        owners[2]="different";
        var pump=room.host.pump;
        assertThrows(IllegalStateException.class,()->pump.preflightRoomSave(worlds.get(room.host)));
        pump.finishRoomSave(false);assertFalse(f.host.containsKey("coop.room.saveCut.v1"));
        System.out.println("WORLD-CUT seat=B marketMismatch=true published=0");
    }
    @Test void lateOwnershipChangeCannotReuseGuestResponses() throws Exception {
        setup(false);
        var pump=room.host.pump;var sector=worlds.get(room.host);
        pump.preflightRoomSave(sector);
        assertTrue(CoopGuestSnapshotStore.writeInto(f.host));owners[0]="late";
        assertThrows(IllegalStateException.class,()->pump.captureRoomSave(sector));
        pump.finishRoomSave(false);assertFalse(f.host.containsKey("coop.room.saveCut.v1"));
    }
    @Test void currentPilotSendsTwoFullProgressImagesAcrossRealLoopback() throws Exception {
        setup(false);
        var actor=room.ends.get(1);
        int[] points={4};
        var stats=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.characters.MutableCharacterStatsAPI.class,
                (method,args)->switch(method) {
                    case "getLevel"->2;
                    case "getStoryPoints"->points[0];
                    case "getSkillsCopy"->java.util.List.of();
                    default->null;
                });
        worlds.put(actor,DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.SectorAPI.class,worlds.get(actor),
                java.util.Map.of("getPlayerStats",stats)));
        var send=CoopNetPump.class.getDeclaredMethod("sendForceFrame",java.util.Map.class);send.setAccessible(true);
        String op=java.util.UUID.randomUUID().toString();
        String revision="";
        for(String side:java.util.List.of("BEFORE","AFTER")) {
            Global.setSector(worlds.get(actor));
            var frame=(CoopGuestFleetImage.ForceImage)send.invoke(actor.pump,java.util.Map.of(
                    "forceRound","test","forceId",op,"forceBind","no-live-battle","forceStage",side));
            assertNotNull(frame);
            waitFor(()->frame.equals(CoopGuestFleetImage.forceImage(CoopGuestSnapshotStore.latest(actor.id()))));
            if ("AFTER".equals(side))assertEquals(revision,frame.parent());
            revision=frame.revision();assertEquals(points[0],frame.points());
            assertFalse(f.host.containsKey("coop.career.guestForceReceipts.v1"));
            points[0]--;
        }
        System.out.println("GUEST-FORCE transport=TCP endpoints=H+A+B fullProgress=4->3 noBattleNoReceipt=true");
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"ticket","before","revision"})
    void validButDifferentHoldCannotSignForHostOrder(String key) throws Exception {
        setup(true);
        var local=f.a.sector.getPersistentData();
        String id="coop.guestSnapshots.debrisHold.v1";
        var row=CoopDebrisFence.checked((String)local.get(id));
        row.put(key,switch(key) {
            case "ticket" -> f.newTicket("A","debris").binding();
            case "revision" -> java.util.UUID.randomUUID().toString();
            default -> "9".repeat(64);
        });
        String hash=coop.handshake.CoopChecksum.sha256Text(coop.compat.CoopNexCommandLedger.json(row));
        local.put(id,coop.compat.CoopNexCommandLedger.json(java.util.Map.of("data",row,"hash",hash)));
        var pump=room.host.pump;
        String before=f.archived("A").encodeBody();
        var err=assertThrows(IllegalStateException.class,()->pump.preflightRoomSave(worlds.get(room.host)));
        assertTrue(err.getMessage().contains("B16"),err.getMessage());
        pump.finishRoomSave(false);
        assertFalse(f.host.containsKey("coop.room.saveCut.v1"));
        assertEquals(before,f.archived("A").encodeBody());
        assertEquals(DebrisHostJournal.Step.DEBIT,f.journal.inspect(f.ticket));
    }

    @Test void sharedDeadlineTwoIndependentArchives() throws Exception { cut(false,false); }
    @Test void sealedSalvageKeepsHostCopyAndOtherSeat() throws Exception { cut(true,false); }
    @Test void postCollectionArchiveReplaced() throws Exception { cut(false,true); }
    void cut(boolean hold,boolean change) throws Exception {
        setup(hold);
        var sector=worlds.get(room.host);
        var pump=room.host.pump;
        var original=CoopGuestSnapshotStore.lastComplete(f.host,"A").encodeBody();
        f.host.put("coop.career.wireProof",new java.util.LinkedHashMap<>(java.util.Map.of("receipt","ok")));
        f.host.put("coop.diktatEncounter.v1.test","order");
        f.host.put("coop.diktatPatrolDamage.v1.test","receipt");
        pump.preflightRoomSave(sector);
        assertTrue(CoopGuestSnapshotStore.writeInto(f.host));
        if (change) {
            f.host.remove(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY);
            assertThrows(IllegalStateException.class,()->pump.captureRoomSave(sector));
            pump.finishRoomSave(false);assertFalse(f.host.containsKey("coop.room.saveCut.v1"));return;
        }
        pump.captureRoomSave(sector);
        String marker=f.host.get("coop.room.saveCut.v1").toString();
        for (String id:java.util.List.of("A","B")) {
            var live=CoopGuestSnapshotStore.lastComplete(f.host,id);
            if (hold && "A".equals(id)) assertEquals(original,live.encodeBody());
            else assertEquals(room.host.session.sessionId(),live.getSessionId());
            assertTrue(marker.contains(coop.handshake.CoopChecksum.sha256Text(live.encodeBody())));
            assertFalse(marker.contains(room.host.session.peerRegistry().peerSessionId(id)));
        }
        assertEquals(hold,marker.contains("RECONCILING"));
        pump.finishRoomSave(true);
        var manifest=CoopJson.parseObject(marker.substring(64));
        var seats=CoopJson.parseObject((String)manifest.get("seats"));
        String wire=(String)seats.get("sharedWorld");
        assertNotEquals(seats.get("appliedWorld"),wire);
        assertTrue(wire.contains("events.gates"));
        for (var reply:((java.util.Map<?,?>)manifest.get("responses")).values())
            assertEquals(coop.handshake.CoopChecksum.sha256Text(wire),((java.util.List<?>)reply).get(5));
        var wrong=marker.substring(64).replace(coop.handshake.CoopChecksum.sha256Text(wire),coop.handshake.CoopChecksum.sha256Text((String)seats.get("appliedWorld")));
        f.host.put("coop.room.saveCut.v1",coop.handshake.CoopChecksum.sha256Text(wrong)+wrong);
        assertFalse(CoopNetPump.verifySavedRoom(f.host));
        f.host.put("coop.room.saveCut.v1",marker);
        assertTrue(CoopNetPump.verifySavedRoom(f.host));
        owners[0]="changedAfterLoad";assertFalse(CoopNetPump.verifySavedRoom(f.host));
        owners[0]="league";assertTrue(CoopNetPump.verifySavedRoom(f.host));
        var xs=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
        xs.allowTypesByWildcard(new String[]{"coop.save.CoopGuestSnapshot**"});
        var relevant=new java.util.LinkedHashMap<String,Object>();
        var covered=(java.util.Map<?,?>)CoopJson.parseObject(marker.substring(64)).get("domains");
        f.host.forEach((k,v)->{if (k.equals("coop.room.saveCut.v1") || covered.containsKey(k)) relevant.put(k,v);});
        var file=directory.resolve("room-domains.xml");
        java.nio.file.Files.writeString(file,xs.toXML(relevant));
        for(int r=0;r<2;r++) {
            @SuppressWarnings("unchecked") var reloaded=(java.util.Map<String,Object>)xs.fromXML(java.nio.file.Files.readString(file));
            Global.setSector(DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.SectorAPI.class,sector,
                    java.util.Map.of("getPersistentData",reloaded)));
            assertTrue(CoopNetPump.verifySavedRoom(reloaded));
            if (hold) {
                for(String k:java.util.List.of("coop.career.debrisBranch.v1","coop.seedString")) {
                    Object prior=reloaded.put(k,"different");
                    assertNotNull(prior); assertFalse(CoopNetPump.verifySavedRoom(reloaded));
                    reloaded.put(k,prior);assertTrue(CoopNetPump.verifySavedRoom(reloaded));
                }
                var proof=(java.util.List<?>)((java.util.Map<?,?>)manifest.get("responses")).get("A");
                String body=marker.substring(64).replace((String)proof.get(6),"2".repeat(64));
                reloaded.put("coop.room.saveCut.v1",coop.handshake.CoopChecksum.sha256Text(body)+body);
                assertFalse(CoopNetPump.verifySavedRoom(reloaded));
                reloaded.put("coop.room.saveCut.v1",marker);assertTrue(CoopNetPump.verifySavedRoom(reloaded));
            }
            owners[0]="stale-after-reopen";
            assertFalse(CoopNetPump.verifySavedRoom(reloaded));
            owners[0]="league";
            assertTrue(CoopNetPump.verifySavedRoom(reloaded));
            for(String id:java.util.List.of("coop.diktatEncounter.v1.test","coop.diktatPatrolDamage.v1.test")) {
                Object stamp=reloaded.remove(id);assertNotNull(stamp);assertFalse(CoopNetPump.verifySavedRoom(reloaded));
                reloaded.put(id,stamp);assertTrue(CoopNetPump.verifySavedRoom(reloaded));
            }
            var row=reloaded.remove("coop.career.wireProof");
            assertFalse(CoopNetPump.verifySavedRoom(reloaded));
            reloaded.put("coop.career.wireProof",java.util.Map.of("receipt","changed"));
            assertFalse(CoopNetPump.verifySavedRoom(reloaded));
            reloaded.put("coop.career.wireProof",row);
            assertTrue(CoopNetPump.verifySavedRoom(reloaded));
            var snapshot=CoopGuestSnapshotStore.archived(reloaded,"B",false);
            snapshot.setCredits(snapshot.getCredits()+1);
            assertFalse(CoopNetPump.verifySavedRoom(reloaded));
            Global.setSector(sector);
            assertTrue(CoopNetPump.verifySavedRoom(f.host));
        }
        assertTrue(room.host.net.received.stream().filter(m->m.type()==CoopMessages.Type.SAVE_CUT_REPLY)
                .map(CoopMessages.Message::senderId).distinct().count()==2);
        System.out.println("G0 indexed=true TCP 2-replies checked Cold-domain-read=twice");
        System.out.println("SAVE_WIRE H+A+B verified hold="+hold);
    }
    @Test void d11OriginalEnvelopeRequiresRealChildBegin() throws Exception {
        setup(false);
        var host=room.host;var actor=room.ends.get(1);
        var session=host.session.sessionId();
        String target="7df3421e-16c9-4b4e-9eee-3035f801aef4";
        String round=coop.combat.CoopBattleIdentity.createId(session,actor.id(),550);
        String child=coop.combat.CoopBattleIdentity.createId(session,actor.id(),1034);
        var data=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.FleetDataAPI.class,(m,a)->"getNumMembers".equals(m)?3:null);
        var enemy=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.CampaignFleetAPI.class,(m,a)->switch(m) {
            case "getId"->target; case "getFleetData"->data; case "isAlive"->true; default->null;
        });
        var loc=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.LocationAPI.class,(m,a)->"getFleets".equals(m)?java.util.List.of(enemy):null);
        var h=DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.SectorAPI.class,worlds.get(host),
                java.util.Map.of("getAllLocations",java.util.List.of(loc)));
        worlds.put(host,h);Global.setSector(h);
        var b=CoopNetPump.class.getDeclaredField("battleBridge");b.setAccessible(true);
        var bridge=b.get(host.pump);
        var rs=bridge.getClass().getDeclaredMethod("rewardService");rs.setAccessible(true);
        var rewards=(coop.rewards.CoopSharedRewardService)rs.invoke(bridge);
        var permit=rewards.authorizeBattle(target,actor.id(),java.util.Set.of(actor.id()));
        var tag=coop.handshake.CoopChecksum.sha256Text(coop.compat.CoopNexCommandLedger.json(
                java.util.List.of(session,round,actor.id(),actor.session.peerSessionId(),target,permit)));
        var op="13ab3893-76c6-43c8-8f1f-c5eebfb8f3d4";
        var now=room.now;
        int[] points={19};
        var stats=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.characters.MutableCharacterStatsAPI.class,
                (method,args)->switch(method) {
                    case "getLevel"->2;case "getStoryPoints"->points[0];case "getSkillsCopy"->java.util.List.of();default->null;
                });
        worlds.put(actor,DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.SectorAPI.class,worlds.get(actor),
                java.util.Map.of("getPlayerStats",stats)));
        var send=CoopNetPump.class.getDeclaredMethod("sendForceFrame",java.util.Map.class);send.setAccessible(true);
        var key="coop.career.guestForceReceipts.v1";
        for (var r:java.util.List.of(round,child)) {
            Global.setSector(worlds.get(actor));
            actor.net.send(CoopMessages.battleBegin(session,actor.net.nextSeq(),now.get(),r,actor.id(),"Salamanca","Fast Picket",target,CoopMessages.BattleKind.PLAYER,permit));
            waitFor(()->host.net.received.stream().anyMatch(m->m.type()==CoopMessages.Type.BATTLE_BEGIN && m.payloadJson().contains(r)));
            if (r.equals(child))assertTrue(f.host.get(key).toString().contains("ENTERED"));
            var end=CoopMessages.battleEnd(session,actor.net.nextSeq(),now.get(),r,actor.id(),"WIN");
            var fields=new java.util.LinkedHashMap<>(CoopJson.parseObject(end.payloadJson()));
            fields.put("soloMember","deployed-ship");
            actor.net.send(new CoopMessages.Message(end.type(),session,end.seq(),end.sentAtMillis(),coop.compat.CoopNexCommandLedger.json(fields)));
            waitFor(()->host.net.received.stream().anyMatch(m->m.type()==CoopMessages.Type.BATTLE_END && m.payloadJson().contains(r)));
            if (r.equals(child))break;
            now.addAndGet(18009);
            for(String stage:java.util.List.of("PREPARE","CHECK","AFTER","RETRY")){
                Global.setSector(worlds.get(actor));
                var receipt=(CoopGuestFleetImage.ForceImage)send.invoke(actor.pump,java.util.Map.of(
                        "forceRound",round,"forceId",op,"forceBind",tag,"forceStage",stage,"forceChild",child));
                assertNotNull(receipt);
                if(stage.equals("PREPARE")){
                    waitFor(()->actor.net.received.stream().anyMatch(m->m.type()==CoopMessages.Type.BATTLE_INVITE_DECLINE
                            && m.payloadJson().contains(receipt.digest()) && m.payloadJson().contains(op)));
                    assertFalse(f.host.containsKey(key));
                }
                if(stage.equals("CHECK"))points[0]--;
            }
            waitFor(()->actor.net.received.stream().anyMatch(m->m.type()==CoopMessages.Type.BATTLE_INVITE_DECLINE && !m.payloadJson().contains("prepared") && m.payloadJson().contains(op)));
            assertTrue(f.host.get(key).toString().contains("PAID"));assertEquals(18,points[0]);
        }
        var solo=bridge.getClass().getDeclaredField("soloReturns");solo.setAccessible(true);
        var hostLedger=solo.get(bridge);
        var close=hostLedger.getClass().getDeclaredMethod("reconciled",java.util.Map.class,String.class,String.class,java.util.Set.class);
        close.setAccessible(true);
        for(int i=0;i<2;i++)close.invoke(hostLedger,f.host,actor.id(),child,java.util.Set.of(target));
        assertTrue(f.host.get(key).toString().contains("SETTLED"));
        System.out.println("D11 TCP 19->18 parent WIN 18009ms child BEGIN + END, reconciliation callback x2");
    }

    private final Map<String,Object> request=Map.of("field","example","place","system","seal","seedAndParams");
    private final java.util.concurrent.atomic.AtomicInteger activations=new java.util.concurrent.atomic.AtomicInteger();
    private String install(int count,boolean triggered) {
        String first=null;
        for(int i=0;i<count;i++){
            var w=worlds.get(room.ends.get(i));
            if(i==0){
                assertSame(f.host,w.getPersistentData());
                first=SignalFixture.record(w,request,triggered,"A",activations);
            } else SignalFixture.rows(w).put(SignalFixture.key(request),first);
        }
        return first;
    }
    @Test void differentGuestSignalCannotPublish(){
        assertDoesNotThrow(()->setup(false));
        String claim=install(2,true);
        assertNotNull(claim);
        var pump=room.host.pump;
        var sector=worlds.get(room.host);
        assertThrows(IllegalStateException.class,()->pump.preflightRoomSave(sector));
        pump.finishRoomSave(false);
        assertFalse(f.host.containsKey("coop.room.saveCut.v1"));
        assertEquals(1,activations.get());
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void firedOrInertWithUnissuedOrder(boolean active) throws Exception {
        setup(true);
        String claim=install(3,active);
        var sector=worlds.get(room.host);
        var pump=room.host.pump;
        pump.preflightRoomSave(sector);
        assertTrue(CoopGuestSnapshotStore.writeInto(f.host));
        pump.captureRoomSave(sector);
        pump.finishRoomSave(true);
        String marker=f.host.get("coop.room.saveCut.v1").toString();
        assertTrue(marker.contains("RECONCILING"));
        assertTrue(CoopNetPump.verifySavedRoom(f.host));
        var manifest=CoopJson.parseObject(marker.substring(64));
        var covered=(Map<?,?>)manifest.get("domains");
        assertTrue(covered.containsKey("coop.career.debrisTransmitters.v1"));
        var relevant=new LinkedHashMap<String,Object>();
        f.host.forEach((k,v)->{if (k.equals("coop.room.saveCut.v1") || covered.containsKey(k)) relevant.put(k,v);});
        var xs=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());
        xs.allowTypesByWildcard(new String[]{"coop.save.CoopGuestSnapshot**"});
        var file=directory.resolve("signal.xml");
        java.nio.file.Files.writeString(file,xs.toXML(relevant));
        String id=SignalFixture.key(request);
        coop.seed.CoopWorldIdentityRegistry.invalidate();
        for(int r=0;r<2;r++){
            @SuppressWarnings("unchecked") var disk=(Map<String,Object>)xs.fromXML(java.nio.file.Files.readString(file));
            var fresh=DebrisHostJournalTest.with(com.fs.starfarer.api.campaign.SectorAPI.class,sector,
                         Map.of("getPersistentData",disk));
            Global.setSector(fresh);
            assertSame(disk,Global.getSector().getPersistentData());
            assertTrue(CoopNetPump.verifySavedRoom(disk));
            var rows=SignalFixture.rows(fresh);
            assertEquals(claim,rows.get(id));
            for(String conflict:List.of("DISPATCHING",claim.replace("\"A\"","\"B\""),claim+" ")){
                rows.put(id,conflict);
                assertFalse(CoopNetPump.verifySavedRoom(disk));
                assertEquals(marker,disk.get("coop.room.saveCut.v1"));
                assertEquals(conflict,rows.get(id));
            }
            rows.clear();assertFalse(CoopNetPump.verifySavedRoom(disk));
            rows.put(id,claim);
            assertTrue(CoopNetPump.verifySavedRoom(disk));
            assertEquals(claim,SignalFixture.record(fresh,request,!active,"B",activations));
            assertEquals(active?1:0,activations.get());
            assertTrue(CoopNetPump.verifySavedRoom(disk));
        }
        Global.setSector(sector);
        assertTrue(CoopNetPump.verifySavedRoom(f.host));
        assertEquals(2,room.host.net.received.stream().filter(m->m.type()==CoopMessages.Type.SAVE_CUT_REPLY).map(CoopMessages.Message::senderId).distinct().count());
    }
}
