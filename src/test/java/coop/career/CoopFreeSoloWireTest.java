package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import coop.combat.*;
import coop.net.*;
import coop.save.CoopGuestSnapshotStore;
import java.util.*;
import static coop.testing.ApiProxies.proxy;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.net.CoopMessages.Type.*;
import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.*;

/** Real three-seat loopback transport, deterministic campaign inputs and no live game. */
class CoopFreeSoloWireTest extends DebrisTcpHarness {
    String previous;
    @BeforeEach void open() throws Exception {
        previous=System.setProperty("coop.soloFreeV1","true");
        CoopGuestSnapshotStore.clear();f=new DebrisHostJournalTest();f.setUp();
    }
    @AfterEach void close() throws Exception {
        if(previous==null)System.clearProperty("coop.soloFreeV1");else System.setProperty("coop.soloFreeV1",previous);
        closeRoom();f.cleanUp();CoopGuestSnapshotStore.clear();
    }
    private static CoopMessages.Message update(CoopMessages.Message m,Map<String,?> fields) {
        var body=new LinkedHashMap<>(CoopJson.parseObject(m.payloadJson()));body.putAll(fields);
        return new CoopMessages.Message(m.type(),m.sessionId(),m.seq(),m.sentAtMillis(),json(body));
    }
    @Test void authenticatedASelectsBeforeWinAndQueriesTheSameChild() throws Exception {
        var a=connect(3);f.host.put("coop.seedString","seed");var host=room.host;var b=room.ends.get(2);
        String sid=host.session.sessionId(),target="b290";
        var member=proxy(FleetMemberAPI.class,(m,x)->switch(m) {
            case "getId"->"pirate";
            case "getHullSpec"->proxy(ShipHullSpecAPI.class,(n,y)->n.equals("getHullId")?"wolf":null);
            case "getVariant"->proxy(ShipVariantAPI.class,(n,y)->n.equals("getHullVariantId")?"wolf_Hull":null);
            case "getStatus"->proxy(FleetMemberStatusAPI.class,(n,y)->n.equals("getHullFraction")?.85f:null);
            case "getRepairTracker"->proxy(RepairTrackerAPI.class,(n,y)->n.equals("getCR")?.65f:null);
            default->null;
        });
        var data=proxy(FleetDataAPI.class,(m,x)->switch(m){case "getNumMembers"->1;case "getMembersListCopy"->List.of(member);default->null;});
        var faction=proxy(FactionAPI.class,(m,x)->m.equals("getId")?"pirates":null);
        CampaignFleetAPI[] fleet={null};
        var location=proxy(LocationAPI.class,(m,x)->switch(m){case "getFleets"->List.of(fleet[0]);case "getId"->"system";default->null;});
        fleet[0]=proxy(CampaignFleetAPI.class,(m,x)->switch(m){
            case "getId"->target;case "isAlive"->true;case "getFleetData"->data;
            case "getFaction"->faction;case "getContainingLocation"->location;default->null;
        });
        var sector=DebrisHostJournalTest.with(SectorAPI.class,worlds.get(host),Map.of("getAllLocations",List.of(location)));
        worlds.put(host,sector);Global.setSector(sector);
        var field=CoopNetPump.class.getDeclaredField("battleBridge");field.setAccessible(true);
        var bridge=(CoopBattleBridge)field.get(host.pump);
        var method=CoopBattleBridge.class.getDeclaredMethod("rewardService");method.setAccessible(true);
        var hr=(coop.rewards.CoopSharedRewardService)method.invoke(bridge);
        var permit=hr.authorizeBattle(target,a.id(),Set.of(a.id()));
        var parent=CoopBattleIdentity.createId(sid,a.id(),112);
        var child=CoopBattleIdentity.createId(sid,a.id(),291);
        var begin=CoopMessages.battleBegin(sid,a.net.nextSeq(),room.now.get(),parent,a.id(),"Corvus","Raid",target,
                CoopMessages.BattleKind.PLAYER,permit);
        a.net.send(update(begin,Map.of("soloFreeV1","1")));
        waitFor(()->a.net.received.stream().anyMatch(m->m.type()==BATTLE_INVITE_DECLINE && m.payloadJson().contains("OFFER")));
        var offer=a.net.received.stream().filter(m->m.type()==BATTLE_INVITE_DECLINE && m.payloadJson().contains("OFFER")).findFirst().orElseThrow();
        var args=new LinkedHashMap<>(CoopMessages.payload(offer).raw());
        args.put("operation",UUID.randomUUID().toString());args.put("action","SELECT");
        args.put("member","A-ship");args.put("child",child);
        args.put("menu",UUID.randomUUID().toString());args.put("action","OFFER");
        a.net.send(new CoopMessages.Message(BATTLE_INVITE_REQUEST,sid,a.net.nextSeq(),room.now.get(),json(args)));
        args.put("action","SELECT");
        a.net.send(new CoopMessages.Message(BATTLE_INVITE_REQUEST,sid,a.net.nextSeq(),room.now.get(),json(args)));
        waitFor(()->a.net.received.stream().anyMatch(m->m.type()==BATTLE_INVITE_DECLINE&&m.payloadJson().contains("WAIT_WIN")));
        a.net.send(update(CoopMessages.battleEnd(sid,a.net.nextSeq(),room.now.get(),parent,a.id(),"WIN"),Map.of("soloMember","A-ship")));
        a.net.send(new CoopMessages.Message(BATTLE_INVITE_REQUEST,sid,a.net.nextSeq(),room.now.get(),json(args)));
        waitFor(()->a.net.received.stream().anyMatch(m->m.type()==BATTLE_INVITE_DECLINE&&m.payloadJson().contains("SELECTED")));
        Global.setSector(sector);assertEquals("SOLO",bridge.saveHold("",""));
        args.put("action","QUERY");
        a.net.send(new CoopMessages.Message(BATTLE_INVITE_REQUEST,sid,a.net.nextSeq(),room.now.get(),json(args)));
        b.net.send(CoopMessages.battleInvite(sid,b.net.nextSeq(),room.now.get(),false,target,55));
        waitFor(()->a.net.received.stream().filter(m->m.type()==BATTLE_INVITE_DECLINE&&m.payloadJson().contains("SELECTED")).count()==2
                &&b.net.received.stream().anyMatch(m->m.type()==BATTLE_INVITE_DECLINE&&m.payloadJson().contains("b290")));
        assertTrue(b.net.received.stream().noneMatch(m->m.payloadJson().contains((String)args.get("operation"))));
        args.put("action","ENTRY");
        a.net.send(update(CoopMessages.battleBegin(sid,a.net.nextSeq(),room.now.get(),child,a.id(),"Corvus","Raid",target,
                CoopMessages.BattleKind.PLAYER,permit),Map.of("soloFreeV1","1","soloFreeEntry",args)));
        waitFor(()->bridge.isAnyCoopBattleActive());
        a.net.send(update(CoopMessages.battleEnd(sid,a.net.nextSeq(),room.now.get(),child,a.id(),"WIN"),Map.of("soloMember","A-ship")));
        args.put("action","QUERY");
        a.net.send(new CoopMessages.Message(BATTLE_INVITE_REQUEST,sid,a.net.nextSeq(),room.now.get(),json(args)));
        waitFor(()->a.net.received.stream().anyMatch(m->m.type()==BATTLE_INVITE_DECLINE&&m.payloadJson().contains("ENTERED")));
        Global.setSector(sector);assertEquals("SOLO",bridge.saveHold("",""));
        var finalResult=new CoopBattleResult(child,a.id(),"WIN",1,List.of(target),List.of());
        assertTrue(bridge.canApplyEncounterTargets(finalResult));
        bridge.reconciledBounty(finalResult);assertEquals("",bridge.saveHold("",""));
        assertFalse(bridge.holdsBattleEncounterTargetId(target));
        assertFalse(f.host.containsKey("coop.career.guestForceReceipts.v1"));
        System.out.println("N04 TCP H+A+B A WAIT_WIN -> SELECTED x2 / B rejected -> child BEGIN -> child WIN -> ENTERED -> terminal");
    }
}
