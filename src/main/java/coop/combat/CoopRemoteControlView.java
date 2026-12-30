package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.listeners.CampaignInputListener;
import com.fs.starfarer.api.campaign.listeners.CampaignUIRenderingListener;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import coop.combat.CoopCombatAuthorityFrame.EntityState;
import coop.ui.CoopRemoteControlCanvas;
import coop.util.CoopLog;
import org.lwjgl.input.Keyboard;

import java.util.*;

/**
 * One guest, one lease, one campaign listener. This overlay owns its own input and draws
 * over the original interaction dialog. It never opens a combat engine, changes the
 * campaign menu or writes a ship, combat result, fleet balance or pause state.
 */
final class CoopRemoteControlView implements CoopRemoteDesk, CampaignInputListener, CampaignUIRenderingListener {
    interface Output {
        boolean valid();
        boolean pilot(CoopCombatInputCommand input);
        default String flightBlock(){return "";}
        default void suspendFlight(){}
        default boolean initial(CoopCombatInputCommand input){return false;}
        default boolean finish(String manifest){return false;}
        default boolean support(long seq){return false;}
        boolean order(CoopFleetCommand.Action action, String controlled, String target);
    }

    private final String session, battle, authority, player, lease;
    private final Map<String,Integer> costs;
    private final List<String> roster;
    private final Map<String,FleetMemberAPI> local = new HashMap<>();
    private final Set<String> deployed = new HashSet<>();
    private final Output output;
    private final CoopRemoteTacticalMap map;
    private final CoopCombatPilotInputCollector collector = new CoopCombatPilotInputCollector();
    private ListenerManagerAPI listeners;
    private SectorAPI sector;
    private InteractionDialogAPI original;
    private CampaignFleetAPI fleet;
    private InteractionDialogPlugin plugin;
    private SectorEntityToken contact;
    private boolean closed, failed, drawn, polled, active;
    private long sequence;
    long lastSequence(){return sequence;}
    void resumeAfter(long previous){sequence=Math.max(previous,sequence);}
    private boolean initial,done;
    void deploymentPhase(boolean awaiting,boolean completed){
        boolean changed=initial!=awaiting || done!=completed;
        if(initial!=awaiting){
            resetPilot();
            requested="";
            if(!awaiting)notice("开战后按 Enter 接管本舰","Enter to pilot a deployed ship");
        }
        initial=awaiting;done=completed;
        map.deploymentPhase(awaiting,completed);
        if(changed && awaiting)notice(completed?"部署已确认，等待房主开战":"Enter 逐舰部署，F 确认部署完成",
                completed?"Ready. Waiting for host":"Enter deploy. F confirm deployment");
    }
    private int index, shield = -1;
    private float available;
    private String pilot = "", requested = "", target = "", message = "";
    private CoopCombatAuthorityFrame frame;

    CoopRemoteControlView(String session,String battle,String authority,String player,String lease,
                          Map<String,Integer> memberCosts,int budget,Output output) {
        this(session,battle,authority,player,lease,memberCosts,budget,output,new CoopRemoteControlCanvas());
    }

    CoopRemoteControlView(String session,String battle,String authority,String player,String lease,
                          Map<String,Integer> memberCosts,int budget,Output output,CoopRemoteControlCanvas surface) {
        for (String value : List.of(session,battle,authority,player,lease))
            if (value.isBlank()) throw new IllegalArgumentException("missing remote control scope");
        if (player.equals(authority) || memberCosts.isEmpty() || memberCosts.entrySet().stream()
                .anyMatch(e -> e.getKey().isBlank() || e.getValue()<0 || e.getValue()>10000))
            throw new IllegalArgumentException("invalid guest deployment manifest");
        this.session=session; this.battle=battle; this.authority=authority; this.player=player; this.lease=lease;
        this.output=Objects.requireNonNull(output);
        roster=memberCosts.keySet().stream().sorted().toList();
        costs=Map.copyOf(memberCosts);
        map=new CoopRemoteTacticalMap(surface);
        budget(budget);
    }

    @Override public boolean open(SectorAPI current) {
        if (closed || failed || sector!=null || current==null || Global.getSector()!=current) return false;
        sector=current;
        try {
            listeners=sector.getListenerManager();
            fleet=sector.getPlayerFleet();
            if (listeners==null || fleet==null || fleet.getFleetData()==null || sector.getCampaignUI()==null) return false;
            // A torn remove must not claim the next round. Never remove another live view.
            for (var previous : List.copyOf(listeners.getListeners(CoopRemoteControlView.class)))
                if (previous.closed) previous.close();
            if (listeners.hasListenerOfClass(getClass())) return false;
            original=sector.getCampaignUI().getCurrentInteractionDialog();
            if (original==null) return false;
            plugin=original.getPlugin();
            contact=original.getInteractionTarget();
            if (contact==null || plugin==null) return false;
            for (var ship : fleet.getFleetData().getMembersListCopy()) {
                if (ship==null || !costs.containsKey(ship.getId())) continue;
                if (ship.isFighterWing() || local.putIfAbsent(ship.getId(),ship)!=null) return false;
            }
            if (local.size()!=costs.size()) return false;
            listeners.addListener(this,true);
            if (!bound()) { close(); return false; }
            return true;
        } catch (RuntimeException | LinkageError ex) {
            fail("register",ex);
            close();
            return false;
        }
    }

    private boolean attached() {
        return !closed && listeners!=null && sector==Global.getSector()
                && listeners==sector.getListenerManager() && listeners.hasListener(this)
                && fleet==sector.getPlayerFleet() && sector.getCampaignUI()!=null
                && sector.getCampaignUI().getCurrentInteractionDialog()==original
                && original.getPlugin()==plugin && original.getInteractionTarget()==contact;
    }

    private boolean bound() { return !failed && attached(); }

    @Override public boolean valid() {
        try {
            if (!bound()) return false;
            return output.valid();
        } catch (RuntimeException | LinkageError ex) {
            fail("scope",ex);
            return false;
        }
    }

    // Registration alone is insufficient. RC8 dispatches pre-core even on frames with no key events.
    @Override public boolean ready() { return drawn && polled && valid(); }

    @Override public boolean commit() {
        if (!ready()) return false;
        active=true;
        return true;
    }

    @Override public void close() {
        closed=true;
        active=polled=drawn=false;
        resetPilot();
        requested="";
        frame=null;
        deployed.clear();
        local.clear();
        original=null;
        plugin=null;
        contact=null;
        sector=null;
        fleet=null;
        if (listeners==null) return;
        try {
            if (listeners.hasListener(this)) listeners.removeListener(this);
            if (!listeners.hasListener(this)) listeners=null;
        } catch (RuntimeException | LinkageError ex) {
            // Revocation already took effect. A second close may retry only this exact registration.
            CoopLog.warn(getClass(),"Remote input listener inert, removal interrupted",ex);
        }
    }

    private void fail(String stage, Throwable ex) {
        if (failed) return;
        failed=true;
        resetPilot();
        CoopLog.warn(getClass(),"Remote control disabled during "+stage,ex);
    }

    boolean accept(CoopCombatAuthorityFrame next) {
        if (!active || next==null || !valid() || !session.equals(next.sessionId()) || !battle.equals(next.battleId())
                || !authority.equals(next.authorityPlayerId())
                || frame!=null && next.authorityTick()<=frame.authorityTick()) return false;
        frame=next;
        if (hostile(target)==null) target="";
        if (!pilot.isEmpty()){
            String key=new CoopBattleEntityId(player,pilot).wireKey();
            if(next.removals().stream().anyMatch(e->key.equals(e.entityId())))interrupt("REMOVED");
            else if(own(pilot)!=null)missingFrames=0;
            else if(next.entities().stream().anyMatch(e->key.equals(e.entityId())) || ++missingFrames>2)
                interrupt("SHIP");
            else blocked("FRAME_WAIT");
        }
        return true;
    }

    void objectives(Map<String,Integer> markers){map.objectives(markers);}
    void budget(int left){budget((float)left);}
    void budget(float left) {
        if (!Float.isFinite(left) || left<0 || left>CoopSharedDeploymentPool.CAPACITY)
            throw new IllegalArgumentException("invalid remaining deployment points");
        available=left;
    }

    /** Host acknowledgement, never inferred from the shared deployment meter. */
    void deployed(String member) {
        if (closed || !active || !costs.containsKey(member)) return;
        if(!deployed.add(member))return;
        if (requested.equals(member)) {
            requested="";
            if(initial)notice("已确认部署，F 确认清单","Deployed. F to confirm roster");
            else notice("已确认部署，按 Enter 接管","Deployed. Enter to pilot");
        }
    }
    void rejectedDeployment(){requested="";}
    void notice(String zh,String en) { notice(map.label(zh,en)); }

    void notice(String value) {
        if (!closed && value!=null) message=value.substring(0,Math.min(128,value.length()));
    }

    private EntityState own(String member) {
        if (frame==null || !deployed.contains(member)) return null;
        var id=new CoopBattleEntityId(player,member).wireKey();
        for (var e : frame.entities())
            if (e.entityId().equals(id) && e.ownerPlayerId().equals(player) && e.alive()
                    && e.kind()==CoopSharedCombatFrame.EntityKind.SHIP
                    && e.side()==CoopSharedCombatFrame.Side.FRIENDLY) return e;
        return null;
    }

    private EntityState hostile(String id) {
        if (frame!=null && !id.isEmpty())
            for (var e : frame.entities()) if (e.entityId().equals(id) && map.enemy(e)) return e;
        return null;
    }

    @Override public int getListenerInputPriority() { return Integer.MAX_VALUE; }
    @Override public void processCampaignInputPreFleetControl(List<InputEventAPI> events) {}
    @Override public void processCampaignInputPostCore(List<InputEventAPI> events) {}

    @Override public void processCampaignInputPreCore(List<InputEventAPI> events) {
        if (closed || events==null) return;
        boolean originalBatch=false;
        try {
            if (!attached()) return;
            originalBatch=true;
            if (failed) return;
            boolean linked=output.valid();
            polled=linked;
            if (!linked && !pilot.isEmpty()){
                String reason=output.flightBlock();
                interrupt(reason.isEmpty()?"LINK":reason);
            }
            for (var event : events) {
                if (event==null) continue;
                if (event.isConsumed()) {
                    // A menu can take a release even after a valid press.
                    if (event.isKeyUpEvent() || event.isMouseUpEvent()) collector.releaseControls();
                    continue;
                }
                if (drawn && linked) route(event);
            }
            if (active && !initial && drawn && linked && !pilot.isEmpty() && valid()) sendFlight();
        } catch (RuntimeException | LinkageError ex) {
            fail("input",ex);
        } finally {
            // RC8 forwards unconsumed events to the FID in this same callback. Guard the
            // entire queue on a failed send/link check, and until the bridge calls close().
            if (originalBatch) for (var event : events) {
                try {
                    if (event!=null && !event.isConsumed() && (event.isMouseEvent() || event.isKeyboardEvent()))
                        event.consume();
                } catch (RuntimeException | LinkageError ex) {
                    fail("input consumption",ex);
                }
            }
        }
    }

    private void route(InputEventAPI event) {
        boolean pressed=event.isKeyDownEvent() && !event.isRepeat();
        if (pressed) {
            int key=event.getEventValue();
            if (key==Keyboard.KEY_UP || key==Keyboard.KEY_DOWN) {
                index=Math.floorMod(index+(key==Keyboard.KEY_UP?-1:1),roster.size());
                return;
            }
            if (key==Keyboard.KEY_RETURN || key==Keyboard.KEY_NUMPADENTER) {
                if (active && frame!=null) select();
                return;
            }
            if(active && frame!=null && initial && key==Keyboard.KEY_F){
                if(!done && !deployed.isEmpty() && requested.isEmpty()
                        && output.finish(CoopRemoteControlAuthority.manifest(deployed)))
                    notice("等待部署完成回执","Waiting for confirmation");
                else if(!done)notice("请先核对本人实派舰船和回执","Check your ships and receipts");
                return;
            }
            if(active && frame!=null && !initial && key==Keyboard.KEY_INSERT){
                if(!output.support(++sequence))notice("支援未发送","Reinforcement not sent");
                return;
            }
            if (key==Keyboard.KEY_TAB) { map.toggleScale(); return; }
        }
        if (!active || frame==null || initial) return;
        if (event.isMouseEvent()) map.pointer(event.getX(),event.getY());
        if (pressed) {
            switch (event.getEventValue()) {
                case Keyboard.KEY_F6 -> { order(CoopFleetCommand.Action.CAPTURE_OBJECTIVE);return; }
                case Keyboard.KEY_F7 -> { order(CoopFleetCommand.Action.DEFEND_OBJECTIVE);return; }
                case Keyboard.KEY_R -> { target=map.nearest(frame); return; }
                case Keyboard.KEY_J -> { order(CoopFleetCommand.Action.SEARCH_AND_DESTROY); return; }
                case Keyboard.KEY_K -> { order(CoopFleetCommand.Action.ENGAGE_TARGET); return; }
                case Keyboard.KEY_F8 -> { order(CoopFleetCommand.Action.AVOID_TARGET);return; }
                case Keyboard.KEY_H -> { order(CoopFleetCommand.Action.ESCORT_TARGET);return; }
                case Keyboard.KEY_BACK -> {
                    if (event.isShiftDown()) order(CoopFleetCommand.Action.FULL_RETREAT);
                    return;
                }
            }
        }
        if (!pilot.isEmpty()) collector.capture(List.of(event));
    }

    private void order(CoopFleetCommand.Action action) {
        String member=roster.get(index);
        var own=own(member);
        boolean escort=action==CoopFleetCommand.Action.ESCORT_TARGET;
        String aim=action.objective()?map.nearestObjective()
                :escort && own!=null?map.escort(frame,own.entityId()):action.shipTarget()?target:"";
        if (own==null || action.objective() && aim.isBlank()
                || action.shipTarget() && (escort ? aim.isEmpty() : hostile(aim)==null)) {
            notice(map.label("请选择已部署舰船及有效目标","Select deployed ship and valid target"));
            return;
        }
        if (pilot.equals(member) && action!=CoopFleetCommand.Action.FULL_RETREAT) {
            notice("请选择未接管的舰船","Order an unpiloted escort or switch ships first");
            return;
        }
        if (pilot.equals(member) && !collector.autopilot()) {
            notice("请先切换自动驾驶","Switch to autopilot first");
            return;
        }
        message=map.label("等待指令回执","Waiting for order receipt");
        if (!output.order(action,own.entityId(),aim))
            notice(map.label("指令未发送","Order not sent"));
    }

    private void select() {
        String member=roster.get(index);
        if(initial && done){notice("部署已确认","Deployment already confirmed");return;}
        if (deployed.contains(member)) {
            if(initial){notice("开战后再接管本舰，F 确认清单","Pilot after start. F to confirm roster");return;}
            if (own(member)==null) { notice(map.label("等待本舰战场数据","Waiting for ship frame")); return; }
            if(!pilot.isEmpty())output.suspendFlight();
            resetPilot();
            pilot=member;
            notice(map.label("已接管本舰","Pilot engaged"));
            return;
        }
        var originalMember=local.get(member);
        float price=originalMember==null?Float.NaN:originalMember.getDeploymentPointsCost();
        if(!Float.isFinite(price) || price<0 || (int)Math.ceil(price)!=costs.get(member)
                || available<price) { notice(map.label("部署点不足或舰船费用已变化","Insufficient DP or changed ship cost")); return; }
        if (fleet.getFleetData().getMembersListCopy().stream().noneMatch(ship -> ship==originalMember
                && member.equals(ship.getId()) && ship.canBeDeployedForCombat())) {
            notice(map.label("本舰当前不可部署","Ship unavailable"));
            return;
        }
        var command=new CoopCombatInputCommand(session,battle,player,lease,++sequence,frame.simulationMillis(),
                CoopCombatInputCommand.deploymentIdentity(player),0,0,0,0,-1,false,false,"")
                .withAutopilot(true).withDeployment(List.of(member));
        requested=member;
        message=map.label("等待部署回执","Waiting for deployment receipt");
        if(!(initial?output.initial(command):output.pilot(command))) {
            requested="";
            notice(map.label("部署未发送，按 Enter 重试","Not sent. Enter to retry"));
        }
    }

    private int missingFrames;
    private String waiting="";
    private int interruptions;
    private void traceFlight(String reason){
        if(++interruptions<=16 || Integer.bitCount(interruptions)==1)
            CoopLog.info(getClass(),"Coop remote pilot seat="+Integer.toHexString(player.hashCode())
                    +" ship="+Integer.toHexString(pilot.hashCode())+" seq="+sequence
                    +" tick="+(frame==null?-1:frame.authorityTick())+" reason="+reason);
    }
    private void interrupt(String reason){
        if(!pilot.isEmpty()){
            traceFlight(reason);
            output.suspendFlight();
        }
        resetPilot();
    }
    private boolean blocked(String reason){
        if(reason.isEmpty())return false;
        if(!Set.of("PAUSE_UNKNOWN","PAUSED","SYNC","FRAME_WAIT").contains(reason)){
            interrupt(reason);
            return true;
        }
        // Retain only the explicit selection and autopilot mode. No held key,
        // transient action, targeting intent or redundancy packet crosses the gap.
        collector.releaseControls();
        target="";shield=-1;
        if(waiting.isEmpty()){
            traceFlight(reason);
            output.suspendFlight();
            notice("操控暂缓，等待暂停解除或同步完成","Input held for pause or synchronization");
        }
        waiting=reason;
        return true;
    }
    private void resetPilot() {
        waiting="";missingFrames=0;
        collector.reset();
        pilot=target="";
        shield=-1;
    }

    private void sendFlight() {
        EntityState own=own(pilot);
        if (own==null) { blocked("FRAME_WAIT"); return; }
        if(blocked(output.flightBlock()))return;
        var state=collector.snapshotAndClearTransientRequests();
        if (collector.takeTargetRequest()) target=map.nearest(frame);
        if (state.shieldToggleRequested()) shield=(shield<0?own.shieldActive():shield==1)?0:1;
        var command=new CoopCombatInputCommand(session,battle,player,lease,++sequence,frame.simulationMillis(),
                own.entityId(),state.throttle(),state.strafe(),state.turn(),state.weaponGroupMask(),shield,
                state.ventRequested(),state.systemActivationRequested(),target)
                .withAim(map.aim()).withTurnToCursor(state.turnToCursor())
                .withAutopilot(collector.autopilot()).withWeaponControl(-1,collector.selectedGroup());
        if (!output.pilot(command)) {
            if(blocked(output.flightBlock()))return;
            interrupt("SEND_REJECTED");
            notice(map.label("控制中断，按 Enter 重新接管","Control interrupted. Enter to resume"));
        } else if(!waiting.isEmpty()){
            waiting="";
            traceFlight("RESUMED");
            notice("操控同步已恢复","Input synchronized");
        }
    }

    @Override public void renderInUICoordsBelowUI(ViewportAPI viewport) {}
    @Override public void renderInUICoordsAboveUIBelowTooltips(ViewportAPI viewport) {}

    @Override public void renderInUICoordsAboveUIAndTooltips(ViewportAPI viewport) {
        if (closed || failed) return;
        try {
            if (!bound()) return;
            boolean linked=output.valid();
            var status=new CoopRemoteTacticalMap.Status(linked,active,battle,frame,player,available,
                    roster,costs,local,deployed,index,own(pilot),target,collector.autopilot(),collector.selectedGroup(),message);
            map.paint(status);
            drawn=linked;
        } catch (Exception | LinkageError ex) {
            fail("presentation",ex);
        }
    }
}
