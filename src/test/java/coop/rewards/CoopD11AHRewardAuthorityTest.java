package coop.rewards;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import coop.session.*;
import coop.rewards.CoopRewardJson.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;

class CoopD11AHRewardAuthorityTest {
    record Wire(String to,CoopMessages.Message message){}
    static class Transport extends Net {
        final List<Wire> queue=new ArrayList<>();
        Transport(CoopConnectionRole role,String id){super(role,id);}
        public void send(CoopMessages.Message m){super.send(m);queue.add(new Wire("",sent.get(sent.size()-1)));}
        public boolean sendToPeerIfConnected(String to,CoopMessages.Message m){super.send(m);queue.add(new Wire(to,sent.get(sent.size()-1)));return true;}
    }
    static class End {
        final CoopSessionState session=new CoopSessionState();final World world=new World();Transport net;CoopSharedRewardService rewards;
        void init(CoopConnectionRole role){net=new Transport(role,session.localPlayerId());rewards=new CoopSharedRewardService(net,session);}
        String id(){return session.localPlayerId();}void use(){Global.setSector(world.sector);}
    }
    static class Party implements AutoCloseable {
        final SectorAPI old=Global.getSector();final End host=new End(),a=new End(),b,c;
        final List<End> all,guests;
        Party(){this(4);}
        Party(int n){
            if(n<2||n>4)throw new IllegalArgumentException("room size");
            b=n>=3?new End():null;
            c=n==4?new End():null;
            all=n==2?List.of(host,a):n==3?List.of(host,a,b):List.of(host,a,b,c);
            guests=all.subList(1,n);
            host.session.startHost("主机");for(End e:guests){e.session.startGuest(e==a?"客机A":e==b?"客机B":"客机C");host.session.hostAcceptGuest(new CoopPlayerInfo(e.id(),"客机"),3);String sid=host.session.hostAcceptHandshakeForPeer(e.id());e.session.guestAcceptLobby(host.session.provisionalLobbyId(),new CoopPlayerInfo(host.id(),"主机"));e.session.guestAcceptHandshake(sid,"lease-"+e.id());e.init(CoopConnectionRole.GUEST);}host.init(CoopConnectionRole.HOST);host.use();}
        String permit(Set<String> players){host.use();String id=host.rewards.authorizeBattle("npc",a.id(),players);for(End e:guests)deliver(host,e);return id;}
        void deliver(End from,End to){var rows=from.net.queue.stream().filter(w->to==host?w.to().isEmpty():w.to().equals(to.id())).toList();from.net.queue.removeAll(rows);to.use();for(var w:rows)to.rewards.handle(w.message());}
        ObjectValue pool(){var stored=(Map<String,String>)host.world.saved.get("coop.sharedRewardPools.v1");return new ObjectValue(stored.values().iterator().next());}
        void cargo(String permit,Set<String> players){a.use();var stock=new ArrayList<>(List.of(stack("supplies",20)));a.rewards.inBattle(permit,()->a.rewards.captureCargo(loot(stock),()->{},players));assertTrue(stock.isEmpty());}
        public void close(){Global.setSector(old);}
    }

    @Test void oneGuestGetsAllLootWithoutHostClaimOrRewardPopupAndHostReceivesItsAssets(){try(var p=new Party()){
        String ticket=p.permit(Set.of(p.a.id()));p.cargo(ticket,Set.of(p.a.id()));p.deliver(p.a,p.host);var state=p.pool();assertEquals(Set.of(p.a.id()),CoopRewardCampaignLedger.strings(state.getJSONArray("players")));assertTrue(state.getBoolean("resolved"));assertFalse(state.getJSONObject("claims").has(p.host.id()));
        p.deliver(p.host,p.a);assertEquals(20,p.a.world.cargoItems.get("supplies"));assertTrue(p.host.world.cargoItems.isEmpty());assertNoPopup(p.a);
        AtomicInteger prompts=new AtomicInteger();var ui=api(CampaignUIAPI.class,(m,a)->{if(m.equals("showInteractionDialog"))prompts.incrementAndGet();return null;});
        Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?p.host.world.saved:m.equals("getCampaignUI")?ui:m.equals("getPlayerFleet")?p.host.world.fleet:null));p.host.rewards.tick();assertEquals(0,prompts.get());
        p.a.use();p.a.rewards.tick();p.deliver(p.a,p.host);var assets=(Map<String,String>)p.host.world.saved.get(CoopRewardCampaignLedger.ASSETS);var inventory=new ObjectValue(assets.get(p.a.id())).getJSONObject("inventory");assertEquals(20,inventory.getJSONArray("cargo").getJSONObject(0).getDouble("quantity"));assertTrue(p.host.world.saved.containsKey(CoopRewardCampaignLedger.DELIVERIES));assertTrue(p.host.world.cargoItems.isEmpty());
    }}
    @Test void onlyGuestAAndBChooseAndRollWhileHostAndGuestCStayOut(){try(var p=new Party()){
        Set<String> players=Set.of(p.a.id(),p.b.id());String ticket=p.permit(players);p.cargo(ticket,players);p.deliver(p.a,p.host);assertFalse(p.pool().getBoolean("resolved"));p.deliver(p.host,p.a);p.deliver(p.host,p.b);
        assertNoPopup(p.host);String id=p.pool().getString("id");p.a.use();p.a.rewards.submitChoice(id,Set.of("cargo-0"));p.b.use();p.b.rewards.submitChoice(id,Set.of("cargo-0"));p.deliver(p.a,p.host);p.deliver(p.b,p.host);var pool=p.pool();assertTrue(pool.getBoolean("resolved"));var award=pool.getJSONArray("awards").getJSONObject(0);assertTrue(players.contains(award.getString("winner")));assertEquals(players,keys(award.getJSONObject("rolls")));p.host.use();assertThrows(IllegalArgumentException.class,()->p.host.rewards.submitChoice(id,Set.of("cargo-0")));
        p.deliver(p.host,p.a);p.deliver(p.host,p.b);p.deliver(p.host,p.c);assertEquals(20,p.a.world.cargoItems.getOrDefault("supplies",0f)+p.b.world.cargoItems.getOrDefault("supplies",0f));assertTrue(p.host.world.cargoItems.isEmpty());assertTrue(p.c.world.cargoItems.isEmpty());assertFalse(p.c.world.saved.containsKey("coop.sharedRewardPools.v1"));
    }}
    private static Set<String> keys(ObjectValue value){Set<String> ids=new HashSet<>();for(var i=value.keys();i.hasNext();)ids.add((String)i.next());return ids;}
    @Test void singleGuestRecoveredShipReturnsToGuestAndNeverHostFleet(){var factory=Global.getFactory();var settings=Global.getSettings();try(var p=new Party()){
        var ship=ship();Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createFleetMember")?ship:null));Global.setSettings(api(SettingsAPI.class,(m,a)->m.equals("createEmptyVariant")?ship.getVariant():m.equals("getHullSpec")?ship.getHullSpec():null));
        String ticket=p.permit(Set.of(p.a.id()));p.a.use();p.a.rewards.inBattle(ticket,()->p.a.rewards.captureShips(List.of(ship),p.a.world.ships::addAll,Set.of(p.a.id())));assertTrue(p.a.world.ships.isEmpty());p.deliver(p.a,p.host);p.deliver(p.host,p.a);assertEquals(List.of(ship),p.a.world.ships);assertTrue(p.host.world.ships.isEmpty());
        p.a.use();p.a.rewards.tick();p.deliver(p.a,p.host);var assets=(Map<String,String>)p.host.world.saved.get(CoopRewardCampaignLedger.ASSETS);assertEquals("captured-ship",new ObjectValue(assets.get(p.a.id())).getJSONObject("inventory").getJSONArray("ships").getJSONObject(0).getString("memberId"));
    }finally{Global.setFactory(factory);Global.setSettings(settings);}}
    @Test void guestCannotClearNativeLootWithoutHostPermit(){try(var p=new Party()){p.a.use();var rows=new ArrayList<>(List.of(stack("supplies",20)));assertThrows(IllegalArgumentException.class,()->p.a.rewards.captureCargo(loot(rows),()->{},Set.of(p.a.id())));assertEquals(1,rows.size());}}
    @Test void producerCannotAddHostOrOtherGuestToAnAuthorizedPool(){try(var p=new Party()){String ticket=p.permit(Set.of(p.a.id()));p.a.use();var rows=new ArrayList<>(List.of(stack("supplies",20)));assertThrows(IllegalArgumentException.class,()->p.a.rewards.inBattle(ticket,()->p.a.rewards.captureCargo(loot(rows),()->{},Set.of(p.a.id(),p.c.id()))));assertEquals(1,rows.size());}}
    @Test void duplicateOfferAndAuthoritativeStateDoNotDuplicateSoloRewards(){try(var p=new Party()){
        String ticket=p.permit(Set.of(p.a.id()));p.cargo(ticket,Set.of(p.a.id()));var offer=p.a.net.queue.get(0).message();p.deliver(p.a,p.host);p.host.use();p.host.rewards.handle(offer);p.deliver(p.host,p.a);assertEquals(20,p.a.world.cargoItems.get("supplies"));assertEquals(1,((Map<?,?>)p.host.world.saved.get("coop.sharedRewardPools.v1")).size());
    }}
    @Test void assetOutboxSurvivesReceiverRecreationAndStopsAfterHostAck(){try(var p=new Party()){
        String ticket=p.permit(Set.of(p.a.id()));p.cargo(ticket,Set.of(p.a.id()));p.deliver(p.a,p.host);p.deliver(p.host,p.a);p.a.use();p.a.rewards.tick();var report=p.a.net.queue.stream().filter(w->body(w.message()).getString("action").equals("ASSETS")).findFirst().orElseThrow().message();p.a.net.queue.clear();new CoopSharedRewardService(p.a.net,p.a.session).tick();assertTrue(p.a.net.queue.stream().anyMatch(w->body(w.message()).getString("action").equals("ASSETS")));p.deliver(p.a,p.host);p.host.use();p.host.rewards.handle(report);p.deliver(p.host,p.a);p.a.net.queue.clear();p.a.use();new CoopSharedRewardService(p.a.net,p.a.session).tick();assertFalse(p.a.net.queue.stream().anyMatch(w->body(w.message()).getString("action").equals("ASSETS")));
    }}
    @Test void foreignGuestCannotPublishAnotherPlayersAssetReport(){try(var p=new Party()){
        String ticket=p.permit(Set.of(p.a.id()));p.cargo(ticket,Set.of(p.a.id()));p.deliver(p.a,p.host);p.deliver(p.host,p.a);p.a.use();p.a.rewards.tick();var report=p.a.net.queue.stream().filter(w->body(w.message()).getString("action").equals("ASSETS")).findFirst().orElseThrow().message();p.host.use();assertThrows(IllegalArgumentException.class,()->p.host.rewards.handle(new CoopMessages.Message(report.type(),report.sessionId(),report.seq(),report.sentAtMillis(),report.payloadJson(),p.c.id())));assertFalse(p.host.world.saved.containsKey(CoopRewardCampaignLedger.ASSETS));
    }}
    @Test void hostDoesNotAcceptNegativeOrUnsupportedRewardDescriptors(){try(var p=new Party()){
        String ticket=p.permit(Set.of(p.a.id()));p.cargo(ticket,Set.of(p.a.id()));var offer=p.a.net.queue.get(0).message();var value=body(offer);value.getJSONObject("pool").getJSONArray("items").getJSONObject(0).put("quantity",-1);p.host.use();var changed=new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,p.host.session.sessionId(),9,1,new ObjectValue().put("body",value.toString()).toString(),p.a.id());assertThrows(IllegalArgumentException.class,()->p.host.rewards.handle(changed));assertTrue(p.host.world.cargoItems.isEmpty());
    }}
    @Test void missingGuestPermitIsRecoveredBySynchronization(){try(var p=new Party()){
        p.permit(Set.of(p.a.id()));p.a.world.saved.remove(CoopRewardCampaignLedger.PERMITS);p.a.use();p.a.rewards.tick();p.deliver(p.a,p.host);p.deliver(p.host,p.a);p.a.use();assertFalse(p.a.rewards.permitForTarget("npc").isEmpty());
    }}
    private static void assertNoPopup(End e){var count=new AtomicInteger();var ui=api(CampaignUIAPI.class,(m,a)->{if(m.equals("showInteractionDialog"))count.incrementAndGet();return null;});Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?e.world.saved:m.equals("getCampaignUI")?ui:m.equals("getPlayerFleet")?e.world.fleet:null));e.rewards.tick();assertEquals(0,count.get());}
    @Test void invalidDeliveryReceiptDoesNotConfirmAssets(){try(var p=new Party()){
        String ticket=p.permit(Set.of(p.a.id()));p.cargo(ticket,Set.of(p.a.id()));p.deliver(p.a,p.host);p.deliver(p.host,p.a);p.a.use();p.a.rewards.tick();var report=p.a.net.queue.stream().filter(w->body(w.message()).getString("action").equals("ASSETS")).findFirst().orElseThrow().message();var changed=body(report).put("receipts",new ArrayValue().put(p.pool().getString("id")+":unawarded"));p.host.use();assertThrows(IllegalArgumentException.class,()->p.host.rewards.handle(new CoopMessages.Message(report.type(),report.sessionId(),report.seq(),report.sentAtMillis(),new ObjectValue().put("body",changed.toString()).toString(),p.a.id())));assertFalse(p.host.world.saved.containsKey(CoopRewardCampaignLedger.ASSETS));
    }}
    @Test void incompleteCargoCaptureDoesNotSendAnApparentlyCompleteAssetReport(){try(var p=new Party()){
        String ticket=p.permit(Set.of(p.a.id()));p.cargo(ticket,Set.of(p.a.id()));p.deliver(p.a,p.host);p.deliver(p.host,p.a);p.a.net.queue.clear();
        var bad=api(CargoStackAPI.class,(m,a)->switch(m){case "getSize"->1f;case "getType"->CargoAPI.CargoItemType.RESOURCES;case "getDisplayName"->"custom";case "getData"->new Object();default->null;});
        var cargo=api(CargoAPI.class,(m,a)->m.equals("getStacksCopy")?List.of(bad):m.equals("getCredits")?p.a.world.credits:null);var fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getCargo")?cargo:m.equals("getFleetData")?p.a.world.fleetData:null);Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?p.a.world.saved:m.equals("getPlayerFleet")?fleet:null));p.a.rewards.tick();assertFalse(p.a.net.queue.stream().anyMatch(w->body(w.message()).getString("action").equals("ASSETS")));assertFalse(((Map<?,?>)p.a.world.saved.get("coop.sharedRewardDirtyAssets.v1")).isEmpty());
    }}
    @Test void olderAssetRevisionCannotOverwriteNewerInventory(){try(var p=new Party()){
        String ticket=p.permit(Set.of(p.a.id()));p.cargo(ticket,Set.of(p.a.id()));p.deliver(p.a,p.host);p.deliver(p.host,p.a);p.a.use();p.a.rewards.tick();var old=p.a.net.queue.stream().filter(w->body(w.message()).getString("action").equals("ASSETS")).findFirst().orElseThrow().message();p.a.world.cargoItems.put("supplies",15f);p.a.rewards.inBattle(ticket,()->{});new CoopSharedRewardService(p.a.net,p.a.session).tick();p.deliver(p.a,p.host);p.host.use();p.host.rewards.handle(old);var assets=(Map<String,String>)p.host.world.saved.get(CoopRewardCampaignLedger.ASSETS);assertEquals(15,new ObjectValue(assets.get(p.a.id())).getJSONObject("inventory").getJSONArray("cargo").getJSONObject(0).getDouble("quantity"));
    }}
    static ObjectValue body(CoopMessages.Message m){return new ObjectValue(CoopMessages.payload(m).requiredString("body"));}
}
