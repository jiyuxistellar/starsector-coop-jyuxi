package internal.p5.start;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.net.CoopConnectionRole;
import coop.net.CoopNetPump;
import coop.newgame.CoopWorldSettings;
import coop.seed.CoopSeedSync;
import java.util.*;
import static internal.p5.start.SingleTrial.*;
import static internal.p5.start.SceneSpace.*;

/** One transient observer for a newly selected campaign. No input, transfer or combat callbacks. */
final class FirstContact implements EveryFrameScript {
    private final SectorAPI world;
    private final CoopConnectionRole role;
    private final CampaignFleetAPI original;
    private final Party ships;
    private String campaign, owner, session, other, lease;
    private boolean done, asking, confirmed;
    private CampaignFleetAPI selectedGuest;
    private Party selectedShips;
    private String previous="";
    private long nextCheck;

    FirstContact(SectorAPI world, CoopConnectionRole role, CampaignFleetAPI original, Party ships) {
        this.world=world;
        this.role=role;
        this.original=original;
        this.ships=ships;
    }
    @Override public boolean isDone(){ return done; }
    @Override public boolean runWhilePaused(){ return true; }

    private static String gateCode(String value) {
        return switch(value){
            case "仅限两席" -> "SCENE_01";
            case "原战役或原席已改变" -> "SCENE_02";
            case "原舰或星系已改变" -> "SCENE_03";
            case "同房客席和原生镜像" -> "SCENE_04";
            case "客席起始原舰名册及位置" -> "SCENE_05";
            case "已离开原房间" -> "SCENE_06";
            case "房间不唯一" -> "SCENE_07";
            case "新局或角色不符" -> "SCENE_08";
            case "无法显示两席核对" -> "SCENE_09";
            case "既有记录或版本不符合" -> "SCENE_10";
            case "普通房间就绪" -> "SCENE_11";
            case "未能核实场景 " -> "SCENE_12";
            case "本人及房间身份" -> "SCENE_13";
            case "核对后客席或原舰已改变" -> "SCENE_14";
            case "目标未能唯一核实，不再创建" -> "SCENE_15";
            case "等待房主目标的唯一可见镜像" -> "SCENE_16";
            case "联机初始化" -> "SCENE_17";
            case "起始区域或航路不安全" -> "SCENE_18";
            case "返回星图" -> "SCENE_19";
            case "非普通模式或职责变化" -> "SCENE_20";
            default -> "UNCLASSIFIED";
        };
    }
    private void waitFor(String label) {
        if (!label.equals(previous)) { coop.presence.Flight.log("START","WAIT_SCENE","CHANGE","HOLD","PRECONDITION","", "",owner,"","gate",gateCode(label));log(role + " WAIT " + label); previous=label; }
    }
    private void halt(String why) {
        done=true;
        coop.presence.Flight.log("START","SCENE_HALT","CHECK","HOLD","STOP_SCENE","","",owner,"","gate",gateCode(why));log(role+" HALT "+why);
        if (world==Global.getSector() && world.getCampaignUI()!=null)
            world.getCampaignUI().addMessage("单敌试航已停止，请保留当前现场。"+why);
    }

    @Override public void advance(float amount) {
        if (done || asking || saving) return;
        if (world!=Global.getSector() || world!=fresh) { done=true; return; }
        long now=System.nanoTime();
        if (nextCheck!=0 && now-nextCheck<0) return;
        nextCheck=now+250_000_000L;
        try { inspect(); }
        catch (RuntimeException | LinkageError e) { coop.presence.Flight.caught("SCENE_EXCEPTION","STOP_SCENE",e);halt("未能核实场景 "+e.getClass().getSimpleName()); }
    }

    private void inspect() {
        if (!SEED.equals(world.getSeedString()) || !"normal".equals(CoopWorldSettings.currentSectorSize())
                || !"mixed".equals(CoopWorldSettings.currentSectorAge()) || world.getPlayerFleet()!=original
                || !(role.name()+"/"+CONFIG).equals(world.getPersistentData().get(KEY+"origin"))) {
            halt("新局或角色不符"); return;
        }
        CoopNetPump pump=null;
        for (var script:world.getTransientScripts()) if (script instanceof CoopNetPump found) {
            if (pump!=null) { halt("房间不唯一"); return; }
            pump=found;
        }
        if (pump==null) { waitFor("联机初始化"); return; }
        var state=pump.sessionStateForBridge();
        var service=pump.netServiceForBridge();
        if (state.requiresRemoteBattleProof() || state.conflictingRemoteModes()
                || state.role()!=CoopConnectionRole.NONE && state.role()!=role
                || service.role()!=CoopConnectionRole.NONE && service.role()!=role) {
            halt("非普通模式或职责变化"); return;
        }
        boolean active=service.isConnected() && state.role()==role && service.role()==role
                && state.handshakeValidated() && state.lobbyReleased() && pump.gameplaySessionActiveForBridge()
                && SEED.equals(state.seedString()) && state.seedLong()!=null;
        if (!active) {
            if (campaign!=null) halt("已离开原房间");
            else waitFor("普通房间就绪");
            return;
        }
        String here=CoopSeedSync.currentCampaignId(), me=CoopSeedSync.currentLocalPlayerId();
        String sid=state.sessionId(), peer=state.remotePlayerId(), currentLease=state.peerSessionId();
        if (host(role)) {
            var rows=state.peerRegistry().snapshot();
            if (rows.size()!=1 || !rows.get(0).playerId().equals(peer)) { halt("仅限两席"); return; }
            currentLease=rows.get(0).peerSessionId();
        }
        if (here.isBlank() || me.isBlank() || !me.equals(state.localPlayerId()) || sid==null || sid.isBlank()
                || peer==null || peer.isBlank() || peer.equals(me) || currentLease==null || currentLease.isBlank()) {
            waitFor("本人及房间身份");return;
        }
        var book=world.getPersistentData();
        if (campaign==null) {
            if (!supported() || book.containsKey(Journal.grant(here,me)) || book.containsKey(Journal.target(here))) {
                halt("既有记录或版本不符合"); return;
            }
            campaign=here; owner=me;session=sid;other=peer;lease=currentLease;
            book.put(Journal.grant(here,me), "INITIALIZED/"+CONFIG);
            coop.presence.Flight.log("START","ROOM_READY","READ","OK","NORMAL_NATIVE","","",owner,"","world",coop.presence.Flight.hash("world",here),"room",coop.presence.Flight.hash("room",sid),"peer",coop.presence.Flight.hash("actor",peer),"role",role);
            log(role+" BOUND fresh grant; no inventory changes");
        }
        if (!campaign.equals(here) || !owner.equals(me) || !session.equals(sid) || !other.equals(peer)
                || !lease.equals(currentLease) || !("INITIALIZED/"+CONFIG).equals(book.get(Journal.grant(here,me)))) {
            halt("原战役或原席已改变");return;
        }
        if (pump.preparingRoomSave() || saving || world.isInFastAdvance() || world.getCampaignUI()==null
                || CoopNetPump.blockingScreenOpenForBridge(world)) { waitFor("返回星图"); return; }
        var zone=world.getStarSystem(SYSTEM);
        if (zone==null || world.getCurrentLocation()!=zone || !ready(original)
                || !ships.equals(party(original,true,null))) { halt("原舰或星系已改变"); return; }

        if (!host(role)) {
            String id=mirrorId(zone,original);
            if (id==null) { waitFor("等待房主目标的唯一可见镜像"); return; }
            coop.presence.Flight.log("START","TARGET_MIRROR","READ","OK","MIRROR_ONLY",id,"",owner,"","room",coop.presence.Flight.hash("room",sid),"world",coop.presence.Flight.hash("world",here),"count",1);
            log("GUEST MIRROR hostFleetId="+id+" count=1");
            world.getCampaignUI().addMessage("单敌试航已看到房主同步的海盗舰队，请按本局分工行动。");
            done=true;return;
        }
        var view=SingleEnemyGate.read(world,SEED).orElse(null);
        if (view==null || !other.equals(view.guest()) || view.hostFleet()!=original
                || !campaign.equals(view.campaign()) || !owner.equals(view.owner())) {
            waitFor("同房客席和原生镜像");return;
        }
        var guest=view.guestMirror();
        var guestShips=party(guest,true,other);
        if (guestShips==null || !atStart(guest,false)) { waitFor("客席起始原舰名册及位置"); return; }
        if (confirmed && (selectedGuest!=guest || !guestShips.equals(selectedShips))) {
            halt("核对后客席或原舰已改变");return;
        }
        if (!clear(zone,original,guest,0)) { halt("起始区域或航路不安全"); return; }
        if (!confirmed) {
            // Shared world settings contain no scene choice. Roster names alone cannot attest consent.
            selectedGuest=guest; selectedShips=guestShips; asking=true;
            boolean shown=world.getCampaignUI().showConfirmDialog(
                    "已核到双方试航原舰。请先核实客席也在本次新建时确认了单敌试航，且当前为同一个测试包。双方准备好后才布置一次海盗舰队。未核实请停止。",
                    "两席已核实，布置敌军","停止本场",
                    ()->{ coop.presence.Flight.log("START","HOST_CONFIRM","CALLBACK","OK","HUMAN_CONFIRM","","",owner,"");confirmed=true; asking=false; }, ()->{ asking=false; done=true;coop.presence.Flight.log("START","HOST_CANCEL","CALLBACK","SKIP","DECLINED","","",owner,""); log("HOST canceled"); });
            coop.presence.Flight.log("START","HUMAN_CHECK","RETURN",shown?"INFO":"HOLD","DIALOG_RETURNED","","",owner,"","actual",shown);
            if (!shown) halt("无法显示两席核对");
            return;
        }
        // Reached only on another campaign iteration after a fresh full read, never from the dialog callback.
        done=true;
        coop.presence.Flight.log("START","TARGET_ONCE","BEFORE","INFO","CHECKS_PASSED","","",owner,"","room",coop.presence.Flight.hash("room",sid));
        String id=Journal.once(book,here,()->create(zone,guest));
        if (id==null) { halt("目标未能唯一核实，不再创建"); return; }
        coop.presence.Flight.log("START","TARGET_CREATED","READBACK","OK","ONE_TARGET",id,"",owner,"","room",coop.presence.Flight.hash("room",sid),"world",coop.presence.Flight.hash("world",here),"count",1,"x",X,"y",Y);
        log("HOST CREATED hostFleetId="+id+" count=1 slot=T1");
        world.getCampaignUI().addMessage("单敌试航已布置一支海盗舰队。请核实客席可见并自行接敌。");
    }

    private String create(StarSystemAPI zone,CampaignFleetAPI guest) {
        CampaignFleetAPI f=patrol();
        f.setLocation(X,Y);
        if (!clear(zone,original,guest,f.getRadius()) || !f.getFaction().isHostileTo(original.getFaction())
                || !f.getFaction().isHostileTo(guest.getFaction())) return null;
        String id=f.getId();
        if (id==null || id.isBlank() || zone.getFleets().stream().anyMatch(x->id.equals(x.getId())||matchesEnemy(x))) return null;
        float hRange=original.getMaxSensorRangeToDetect(f), gRange=guest.getMaxSensorRangeToDetect(f);
        if (!(hRange>0f && gRange>0f) || !Float.isFinite(hRange) || !Float.isFinite(gRange)) return null;
        coop.presence.Flight.log("START","TARGET_RANGE","BEFORE","INFO","SENSOR_RANGE_ONLY",id,"",owner,"","room",coop.presence.Flight.hash("room",session),"world",coop.presence.Flight.hash("world",campaign),"host",hRange,"guest",gRange);
        zone.addEntity(f);
        f.setLocation(X,Y);
        f.addAssignment(FleetAssignment.HOLD, zone.createToken(X,Y), 0.20f);
        if (f.getContainingLocation()!=zone || f.getAI()==null || !ready(f) || !matchesEnemy(f)
                || !f.isHostileTo(original) || !f.isHostileTo(guest)
                || zone.getFleets().stream().filter(e->id.equals(e.getId())).count()!=1
                || zone.getFleets().stream().noneMatch(e->e==f)) return null;
        log("HOST T1 pos="+f.getLocation()+" nativeRange="+original.getMaxSensorRangeToDetect(f)
                +" mirrorRange="+guest.getMaxSensorRangeToDetect(f)+" visibleNow="+f.isVisibleToSensorsOf(original));
        return id;
    }
}
