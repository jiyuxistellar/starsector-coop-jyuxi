package coop.net;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import coop.combat.*;
import coop.fleet.CoopMirrorTags;
import coop.rewards.*;
import coop.testing.RecordingNetService;
import coop.testing.TestSessions;
import java.util.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.net.Coop274LossPumpTest.api;
import static coop.rewards.CoopAssetPairTrace.field;
import static org.junit.jupiter.api.Assertions.*;

/** Known-gap witness. The origin receipt must remain immutable. No automatic adjustment is authorized. */
class CoopAssetPairContinuityTest {
    static final class Native extends FleetEncounterContext {
        void charge(EngagementResultForFleetAPI side){applyCREffect(side);}
    }
    static final String ROUND="retreat-pair", MEMBER="pilot-hull";
    static final class Hull {
        float cr=.7f,hull=1;
        int writes;
        final FleetMemberAPI member;
        final CampaignFleetAPI fleet;
        Hull(boolean mirror) {
            var tracker=api(RepairTrackerAPI.class,(m,a)->switch(m){
                case "getCR","getBaseCR"->cr;
                case "applyCREvent"->{cr+=(float)a[0];yield null;}
                case "setCR"->{writes++;cr=(float)a[0];yield null;}
                default->null;
            });
            var status=api(FleetMemberStatusAPI.class,(m,a)->switch(m){
                case "getHullFraction"->hull;case "setHullFraction"->{hull=(float)a[0];yield null;}default->null;
            });
            member=api(FleetMemberAPI.class,(m,a)->switch(m){
                case "getId"->mirror?"engine-variant":MEMBER;
                case "getRepairTracker"->tracker;case "getStatus"->status;
                case "getDeployCost"->.1f;default->null;
            });
            var memory=api(MemoryAPI.class,(m,a)->m.equals("getBoolean")&&mirror&&CoopMirrorTags.PLAYER_MIRROR_TAG.equals(a[0]));
            var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(member):null);
            var cargo=api(CargoAPI.class,(m,a)->m.equals("getCrew")?258:null);
            fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getFleetData"->data;case "getCargo"->cargo;case "getMemoryWithoutUpdate"->memory;
                case "isPlayerFleet"->!mirror;default->null;
            });
        }
    }
    private static CoopMessages.Message sealAndSend(){
        var h=TestSessions.activeHostSession();h.releaseLobby();
        var net=new RecordingNetService(CoopConnectionRole.HOST);net.connectedPeerIds.add(h.remotePlayerId());
        var host=new CoopSharedRewardService(net,h);
        var saved=new LinkedHashMap<String,Object>();
        var home=new Hull(false);var mirror=new Hull(true);
        Global.setSector(api(SectorAPI.class,(m,a)->switch(m){
            case "getPlayerFleet"->home.fleet;case "getPersistentData"->saved;default->null;
        }));
        Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){
            case "getFloat"->.25f;case "getCurrentState"->GameState.CAMPAIGN;case "getColor"->java.awt.Color.WHITE;default->null;
        }));
        Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?home.fleet.getCargo():null));
        CoopBattleAssetAudit.roster(h,ROUND);
        assertTrue(saved.isEmpty());
        var battle=api(BattleAPI.class,(m,a)->m.equals("getSourceFleet")?mirror.fleet:null);
        var side=api(EngagementResultForFleetAPI.class,(m,a)->switch(m){
            case "getFleet"->mirror.fleet;case "getRetreated"->List.of(mirror.member);
            case "getDisabled","getDestroyed","getDeployed","getReserves"->List.of();default->null;
        });
        var result=api(EngagementResultAPI.class,(m,a)->switch(m){
            case "getBattle"->battle;case "getLoserResult"->side;default->null;
        });
        var ship=api(ShipAPI.class,(m,a)->switch(m){
            case "getFleetMember"->mirror.member;case "getCurrentCR"->.7f;
            case "getMaxHitpoints"->100f;case "getHitpoints"->81f;default->null;
        });
        host.bindRecoveryEncounter(battle,ROUND,Set.of(h.localPlayerId(),h.remotePlayerId()),"");
        host.observeRecoveryParticipant(battle,ROUND,new CoopBattleEntityId(h.remotePlayerId(),MEMBER).wireKey(),ship);
        var sealed=host.finishRecoveryRound(battle);
        host.auditNativeReadiness(result,false);
        var context=new Native();context.setBattle(battle);context.charge(side);
        host.auditNativeReadiness(result,true);
        assertSame(sealed,host.finishRecoveryRound(battle));
        assertEquals(.575f,mirror.cr,.0001f);assertEquals(.7f,sealed.get(0).survivors().get(0).cr());
        host.tick();
        var sent=net.strictRoutes.get(h.remotePlayerId()).stream()
                .filter(m->m.type()==CoopMessages.Type.REWARD_POOL&&m.payloadJson().contains("LOSS_STATE")).toList();
        assertEquals(1,sent.size());var msg=sent.get(0);
        return new CoopMessages.Message(msg.type(),msg.sessionId(),msg.seq(),msg.sentAtMillis(),msg.payloadJson(),h.localPlayerId());
    }
    private static void install(Coop274LossPumpTest.Rig owner,Hull hull){
        var initial=Global.getSector();
        Global.setSector(api(SectorAPI.class,(m,a)->switch(m){
            case "getPlayerFleet"->hull.fleet;case "getPersistentData"->owner.disk;case "getCampaignUI"->initial.getCampaignUI();default->null;
        }));
        owner.pump.installAllyFleetOpsForTest(()->CoopAllyLossApplier.ops(hull.fleet));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void g01SameRetreatOrderReachesOriginalExactlyOnceWhileNativeDeltaRemainsUnsettled(boolean trace)throws Exception{
        var old=Global.getSector();var settings=Global.getSettings();var factory=Global.getFactory();
        String prior=System.getProperty("coop.crSettlementV1");
        try(var log=new CoopAssetPairTrace(trace)){
            System.setProperty("coop.crSettlementV1","false");
            var packet=sealAndSend();
            var disk=new Coop274LossPumpTest.Disk();
            try(var owner=new Coop274LossPumpTest.Rig(disk)){
                var hull=new Hull(false);install(owner,hull);
                assertEquals(packet.sessionId(),owner.session.sessionId());
                owner.bridge.handle(packet);
                assertEquals(1,hull.writes);assertEquals(.81f,hull.hull,.0001f);
                assertEquals(.7f,hull.cr);assertEquals(1,owner.acks());assertEquals(true,disk.get(owner.receipt(ROUND)));
                hull.cr=.31f;owner.bridge.handle(packet);
                assertEquals(.31f,hull.cr);assertEquals(1,hull.writes);
            }
            for(int i=0;i<2;i++){
                // New pumps, fresh owner fleet and reloaded immutable receipt values. No game process.
                var next=new Coop274LossPumpTest.Disk();
                for(var entry:disk.entrySet())if(entry.getValue() instanceof String||entry.getValue() instanceof Boolean)
                    next.put(entry.getKey(),entry.getValue());
                disk=next;
                try(var owner=new Coop274LossPumpTest.Rig(disk)){
                    var cold=new Hull(false);cold.cr=.31f;cold.hull=.81f;install(owner,cold);
                    owner.bridge.handle(packet);
                    assertEquals(.31f,cold.cr);assertEquals(0,cold.writes);assertEquals(1,owner.acks());
                }
            }
            if(!trace){assertTrue(log.lines.isEmpty());return;}
            var seal=log.one("stage=TACTICAL ","sealed=0.7");
            var charged=log.one("stage=NATIVE_AFTER ","cr=0.575 ","source=mirror");
            var owner=log.one("stage=OWNER_AFTER ","cr=0.7 ","source=local","hull=0.81");
            for(String key:List.of("op","session","round","member","owner")){
                assertEquals(field(seal,key),field(charged,key));assertEquals(field(seal,key),field(owner,key));
            }
            assertNotEquals(field(charged,"seat"),field(owner,"seat"));
            assertEquals(field(owner,"owner"),field(owner,"seat"));
            assertFalse(log.lines.stream().anyMatch(l->l.contains("unavailable=")));
        }finally{if(prior==null)System.clearProperty("coop.crSettlementV1");else System.setProperty("coop.crSettlementV1",prior);Global.setSector(old);Global.setSettings(settings);Global.setFactory(factory);}
    }
}
