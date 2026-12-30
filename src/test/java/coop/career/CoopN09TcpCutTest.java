package coop.career;
import coop.net.*;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.net.MissionTcpRoom312.End;
import coop.save.*;
import coop.rewards.*;
import coop.combat.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopN09TcpCutTest {
    private final CoopSaveWireTest env=new CoopSaveWireTest();
    private End h,a,b;
    private final String marker="coop.room.saveCut.v1";
    private final String loss="shared:N09:B";
    private String old;
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;
    private final com.thoughtworks.xstream.XStream xml=new com.thoughtworks.xstream.XStream(
            new com.thoughtworks.xstream.io.xml.DomDriver());
    private final Map<End,String> initial=new HashMap<>();
    private final Map<Long,String> generations=new TreeMap<>();
    private String pool,battle;
    private Object order;

    private java.nio.file.Path file(End e,long sequence){
        return directory.resolve(e.id()+"-"+sequence+".xml");
    }
    private void archive(End e,CoopGuestSnapshot image){
        var state=new LinkedHashMap<String,Object>();
        var header=CoopJson.parseObject(((String)data(h).get(marker)).substring(64));
        long batch=(Long)header.get("sequence");
        var signed=(Map<?,?>)header.get("domains");
        data(e).forEach((k,v)->{
            if(e==h?(k.equals(marker)||signed.containsKey(k)):
                    k.startsWith("coop.sharedReward")||k.startsWith("coop.delegatedWorld")
                    ||k.startsWith("coop.appliedSharedLoss:")||k.startsWith("coop.confirmedHullLoss:"))state.put(k,v);
        });
        if(e!=h)state.put("personalImage",image.encodeBody());
        try{
            var encoded=xml.toXML(state);
            java.nio.file.Files.writeString(file(e,batch),encoded,java.nio.file.StandardOpenOption.CREATE_NEW);
            if(batch==1)initial.put(e,encoded);
            if(e==h)generations.put(batch,(String)data(h).get(marker));
        } catch(java.io.IOException ex){ throw new AssertionError(ex); }
    }
    @SuppressWarnings("unchecked")
    private Map<String,Object> read(End e,long batch) throws Exception {
        return (Map<String,Object>)xml.fromXML(java.nio.file.Files.readString(file(e,batch)));
    }
    private static Object entry(Map<String,Object> rows,String table,String id){
        return ((Map<?,?>)rows.getOrDefault(table,Map.of())).get(id);
    }
    private void reopen(long batch) throws Exception {
        var host=read(h,batch);
        var original=generations.get(batch);
        assertEquals(original,host.get(marker));
        var header=CoopJson.parseObject(original.substring(64));
        assertEquals(batch==1?"":coop.handshake.CoopChecksum.sha256Text(generations.get(batch-1)),header.get("parent"));
        Global.setSector(DebrisHostJournalTest.with(SectorAPI.class,env.worlds.get(h),Map.of("getPersistentData",host)));
        assertTrue(CoopNetPump.verifySavedRoom(host));
        boolean settled=batch>1;
        for(var guest:List.of(a,b)){
            var local=read(guest,batch);
            var image=CoopGuestSnapshot.decodeBody((String)local.get("personalImage"));
            assertEquals(guest.id(),image.getPlayerId());
            assertEquals(CoopGuestSnapshotStore.lastComplete(host,guest.id()).encodeBody(),image.encodeBody());
            var qty=image.getCargo().stream().filter(x->"supplies".equals(x.getId()))
                    .mapToDouble(CoopGuestSnapshot.CargoStack::getQuantity).sum();
            assertEquals(guest==a&&settled?2d:0d,qty);
            assertEquals(1,image.getShips().size());
            assertEquals(guest==b&&settled?.25f:.33f,image.getShips().get(0).getHullFraction());
            if(!settled)continue;
            if(guest==a){
                assertEquals("APPLIED",entry(local,"coop.sharedRewardReceipts.v1",pool+":cargo-0"));
                assertEquals("APPLIED",entry(host,"coop.sharedRewardDeliveryConfirmations.v1","A:"+pool+":cargo-0"));
                assertNull(entry(local,"coop.delegatedWorldQueries.v1",battle));
                assertEquals(entry(host,"coop.delegatedWorldReceipts.v1",battle),entry(local,"coop.delegatedWorldReplies.v1",battle));
            }else{
                assertEquals(true,local.get("coop.appliedSharedLoss:"+loss));
                assertNotNull(local.get("coop.confirmedHullLoss:"+loss));
                assertEquals(order,entry(host,"coop.ownerLossAcks.v1",loss));
            }
        }
        if(settled){
            var mix=read(h,batch-1);
            var key="coop.guestFleetSnapshots.v2";
            Object same=host.put(key,mix.get(key));
            assertFalse(CoopNetPump.verifySavedRoom(host));
            host.put(key,same);
            assertTrue(CoopNetPump.verifySavedRoom(host));
            var row=host.remove("coop.ownerLossAcks.v1");
            assertNotNull(row);
            assertFalse(CoopNetPump.verifySavedRoom(host));
            host.put("coop.ownerLossAcks.v1",row);
            assertTrue(CoopNetPump.verifySavedRoom(host));
        }
        System.out.println("N09 cold XML H+A+B generation="+batch+" signedImages=2 suppliesA="+(settled?2:0)
                +" hullB="+(settled?".25":".33")+" paired=true");
    }
    @BeforeEach void start() throws Exception {
        com.thoughtworks.xstream.XStream.setupDefaultSecurity(xml);
        xml.allowTypesByWildcard(new String[]{"coop.save.CoopGuestSnapshot**"});
        env.begin();env.setup(false);
        Global.setSettings(DebrisHostJournalTest.with(SettingsAPI.class,Global.getSettings(),Map.of("getCurrentState",GameState.CAMPAIGN)));
        h=env.room.host; a=env.room.ends.get(1); b=env.room.ends.get(2);equip(a);equip(b);
    }
    // Complete the stock API fixture required for ASSETS. The owner has a
    // writable hull and repair tracker, not a no-op loss handler.
    private void equip(End e) throws Exception {
        var before=env.worlds.get(e);
        var fleet=before.getPlayerFleet();
        var ship=fleet.getFlagship();
        var model=N09AwardDriver.model();
        var variant=DebrisHostJournalTest.with(com.fs.starfarer.api.combat.ShipVariantAPI.class,model.getVariant(),
                Map.of("getTags",ship.getVariant().getTags(),"getHullVariantId",ship.getVariant().getHullVariantId(),
                        "getSModdedBuiltIns",ship.getVariant().getSModdedBuiltIns()));
        var hull=DebrisHostJournalTest.with(FleetMemberAPI.class,ship,Map.of("getHullSpec",model.getHullSpec(),
                "getVariant",variant,"getStatus",model.getStatus(),"getRepairTracker",model.getRepairTracker()));
        var members=DebrisHostJournalTest.with(FleetDataAPI.class,fleet.getFleetData(),Map.of("getMembersListCopy",List.of(hull)));
        var hold=fleet.getCargo();
        var supplies=(CargoAPI)java.lang.reflect.Proxy.newProxyInstance(CargoAPI.class.getClassLoader(),new Class<?>[]{CargoAPI.class},
                (proxy,method,args)->method.getName().equals("getStacksCopy")?hold.getStacksCopy().stream()
                        .map(row->DebrisHostJournalTest.with(CargoStackAPI.class,row,Map.of("getDisplayName",row.getCommodityId())))
                        .toList():method.invoke(hold,args));
        var adjusted=DebrisHostJournalTest.with(CampaignFleetAPI.class,fleet,
                Map.of("getFleetData",members,"getFlagship",hull,"getCargo",supplies));
        var ui=coop.testing.ApiProxies.proxy(CampaignUIAPI.class,(m,args)->{
            if(m.equals("autosave"))writeGuest(e);
            return null;
        });
        env.replaceWorld(e,DebrisHostJournalTest.with(SectorAPI.class,before,Map.of("getPlayerFleet",adjusted,"getCampaignUI",ui)));
    }

    private void writeGuest(End e){
        var sector=env.worlds.get(e);
        CoopNativeWrite.begin(sector);
        e.pump.captureRoomSave(sector);
        var image=CoopGuestSnapshotFactory.capture(sector,e.session.sessionId(),e.id(),e.session.localName(),
                "campaign",e.session.seedString(),env.room.now.get());
        assertNotNull(image);
        assertEquals(CoopGuestSnapshotStore.lastComplete(data(h),e.id()).encodeBody(),image.encodeBody());
        archive(e,image);
        e.pump.finishRoomSave(true);
        CoopNativeWrite.complete(sector);
    }

    private void publish() throws Exception {
        select(h);
        assertTrue(h.pump.announcePublication());
        settle();
        var tick=CoopNetPump.class.getDeclaredMethod("tickSaveCheckpoint");
        tick.setAccessible(true);
        var field=CoopNetPump.class.getDeclaredField("publicationReceipts");
        field.setAccessible(true);
        var receipts=field.get(h.pump);
        var complete=receipts.getClass().getDeclaredMethod("complete");
        complete.setAccessible(true);
        for(var guest:List.of(a,b)){
            assertEquals(false,complete.invoke(receipts));
            select(guest);
            tick.invoke(guest.pump);
            settle();
        }
        assertEquals(true,complete.invoke(receipts));
    }
    @AfterEach void close() throws Exception {env.end();}
    private void select(End e){ env.selectWorld(env.worlds.get(e)); }
    private Map<String,Object> data(End e){ return env.worlds.get(e).getPersistentData(); }
    private Object value(End e,String table,String id){return entry(data(e),table,id);}
    private CoopBattleBridge bridge(End e) throws Exception {
        var field=CoopNetPump.class.getDeclaredField("battleBridge");field.setAccessible(true);
        return (CoopBattleBridge)field.get(e.pump);
    }
    private CoopSharedRewardService service(End e) throws Exception {
        var method=CoopBattleBridge.class.getDeclaredMethod("rewardService");method.setAccessible(true);
        return (CoopSharedRewardService)method.invoke(bridge(e));
    }
    private void step(End...seats) throws Exception {
        var method=CoopNetPump.class.getDeclaredMethod("drainInbound");method.setAccessible(true);
        env.room.io();
        for(var e:seats){select(e);method.invoke(e.pump);}
        env.room.io();Thread.sleep(3);
    }
    private void settle() throws Exception {
        for(int i=0;i<12;i++)step(h,a,b);
    }
    private void deny(String reason) throws Exception {
        select(h);
        for(int i=0;i<4;i++)step();
        for(int i=0;i<2;i++){
            var err=assertThrows(IllegalStateException.class,()->h.pump.preflightRoomSave(env.worlds.get(h)));
            System.out.println("N09 refuse "+err.getMessage());
            h.pump.finishRoomSave(false);
            assertTrue(err.getMessage().contains(reason),err.getMessage());
            assertEquals(old,data(h).get(marker));
            assertEquals(3,initial.size());
            for(var e:List.of(h,a,b))assertEquals(initial.get(e),java.nio.file.Files.readString(file(e,1)));
            assertEquals(1,generations.size());
        }
    }
    private String save() throws Exception {
        select(h);
        env.room.now.addAndGet(100);
        h.pump.preflightRoomSave(env.worlds.get(h));
        assertTrue(CoopGuestSnapshotStore.writeInto(data(h)));
        h.pump.captureRoomSave(env.worlds.get(h));
        archive(h,null);
        h.pump.finishRoomSave(true);
        assertTrue(CoopNetPump.verifySavedRoom(data(h)));
        var id=(String)data(h).get(marker);
        assertNotNull(id);
        publish();
        return id;
    }
    @Test void threeActualDeliveriesRetainTheLastCutUntilCampaignDispatch() throws Exception {
        old=save();
        select(h);
        pool=N09AwardDriver.offer(service(h),h,a);
        settle();
        select(h);
        var hull=env.worlds.get(b).getPlayerFleet().getFlagship();
        var deliver=N09AwardDriver.damage(service(h),h,b,"N09",hull.getId());
        order=value(h,"coop.ownerLossOutbox.v1",loss);
        assertNotNull(order);
        battle=N09ReviewDriver.missedReceipt(data(h),data(a),a);
        select(a);
        assertEquals(pool,service(a).pendingPools().get(0).id());
        service(a).submitChoice(pool,Set.of("cargo-0"));
        deny("领取请求待处理 REWARD_POOL/CLAIM");
        assertNotNull(value(a,"coop.delegatedWorldQueries.v1",battle));
        assertEquals(order,value(h,"coop.ownerLossOutbox.v1",loss));
        assertFalse(env.f.a.hold.goods.containsKey("supplies"));
        settle();
        assertEquals(2f,env.f.a.hold.goods.get("supplies"));
        select(a);N09AwardDriver.accept(service(a));
        deny("资产同步待核 REWARD_POOL/ASSETS");
        assertNull(value(h,"coop.sharedRewardDeliveryConfirmations.v1","A:"+pool+":cargo-0"));
        assertNotNull(value(a,"coop.sharedRewardAssetOutbox.v1",h.id()+":A"));
        assertEquals(order,value(h,"coop.ownerLossOutbox.v1",loss));
        settle();
        assertNotNull(value(h,"coop.sharedRewardDeliveryConfirmations.v1","A:"+pool+":cargo-0"));
        assertTrue(N09AwardDriver.received((String)value(h,"coop.sharedRewardPools.v1",pool),"A"));
        select(h);
        assertEquals(.33f,hull.getStatus().getHullFraction());
        deliver.run();
        for(int i=0;i<200 && !data(b).containsKey("coop.appliedSharedLoss:"+loss);i++)step(b);
        assertEquals(true,data(b).get("coop.appliedSharedLoss:"+loss));
        assertEquals(.25f,hull.getStatus().getHullFraction());
        deny("战损回执待核 REWARD_POOL/LOSS_ACK");
        assertNotNull(value(a,"coop.delegatedWorldQueries.v1",battle));
        assertNull(value(h,"coop.ownerLossAcks.v1",loss));
        settle();
        assertEquals(order,value(h,"coop.ownerLossAcks.v1",loss));
        assertNull(value(h,"coop.ownerLossOutbox.v1",loss));
        select(a);
        N09ReviewDriver.ask(bridge(a),env.room.now.get());
        deny("世界战果凭据待核 DELEGATED_BATTLE/WORLD_REVIEW");
        assertNull(value(a,"coop.delegatedWorldReplies.v1",battle));
        assertNotNull(value(a,"coop.delegatedWorldQueries.v1",battle));
        settle();
        assertEquals(value(h,"coop.delegatedWorldReceipts.v1",battle),value(a,"coop.delegatedWorldReplies.v1",battle));
        assertNull(value(a,"coop.delegatedWorldQueries.v1",battle));
        assertNotNull(value(h,"coop.delegatedWorldReceipts.v1",battle));
        for(var k:List.of("coop.sharedRewardUnconfirmedGrants.v1","coop.sharedRewardDirtyAssets.v1",
                "coop.sharedRewardAssetOutbox.v1","coop.sharedRewardPendingClaims.v1","coop.delegatedWorldOutbox.v1"))
            assertTrue(((Map<?,?>)data(a).getOrDefault(k,Map.of())).isEmpty(),k);
        var next=save();
        var after=save();
        assertNotEquals(old,next); assertNotEquals(next,after);
        CoopGuestSnapshotStore.clear();
        for(long batch=1;batch<=3;batch++)reopen(batch);
        assertEquals(2f,env.f.a.hold.goods.get("supplies"));
    }
}
