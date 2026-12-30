package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.combat.BattleCreationContext;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import coop.compat.CoopEncounterBattleIdentity;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.compat.CoopStationMarketDialog;
import coop.util.CoopLog;

/**
 * A remote pilot never receives a local backFromEngagement. Keep the original
 * guest contact until the authority returns or admission is revoked. A listener
 * disappearing is not proof that the campaign player has left that contact.
 */
final class CoopRemoteCampaignRelease {
    // RC8 publishes getInstance() before init. Its initial return state is
    // Title Screen (so isMission() alone is true) and it already owns a
    // BattleCreationContext with four null endpoints. A residual clock
    // requires two campaign observations of the same unbound engine.
    // Never call getPlayerShip(), which can create a player ship.
    private final CombatEngineAPI engine;
    private final BattleCreationContext creation;

    // Only campaign pump observations count. Repeated READY or diagnostics
    // in the same pump must never manufacture a second clock witness.
    private record Times(float total,float running,float frame) {
        static Times read(CombatEngineAPI e){
            return new Times(e.getTotalElapsedTime(true),e.getTotalElapsedTime(false),e.getElapsedInLastFrame());
        }
        boolean zero(){return total==0 && running==0 && frame==0;}
        boolean sane(){
            return Float.isFinite(total) && Float.isFinite(running) && Float.isFinite(frame)
                    && total>=running && running>=0 && frame>=0;
        }
        String values(){return total+"/"+running+"/"+frame;}
    }

    static final class CampaignWatch {
        private final java.util.function.BooleanSupplier bound;
        CampaignWatch(java.util.function.BooleanSupplier bound){this.bound=bound;}
        private record Sample(SectorAPI sector,CampaignFleetAPI player,CombatEngineAPI engine,
                              BattleCreationContext context,Times times,boolean unbound,long tick) {
            boolean sameOwner(Sample s){
                return s!=null && s.engine==engine && s.context==context && s.sector==sector && s.player==player;
            }
        }
        private Sample previous,current;
        void clear(){previous=current=null;}
        void observe(SectorAPI sector,long now){
            try{
                var e=Global.getCombatEngine();
                if(e==null || sector==null || sector!=Global.getSector() || Global.getCurrentState()!=GameState.CAMPAIGN){
                    clear();return;
                }
                var ctx=e.getContext();
                var player=sector.getPlayerFleet();
                var times=Times.read(e);
                boolean clear=!times.zero() && times.sane() && player!=null && e.isMission()
                        && "CLOCK".equals(engineBlock(e,ctx,times)) && sector==Global.getSector()
                        && player==sector.getPlayerFleet();
                previous=current;
                current=new Sample(sector,player,e,ctx,times,clear,now);
            }catch(RuntimeException | LinkageError unavailable){clear();}
        }
        private Times proof(SectorAPI sector,CampaignFleetAPI player,CombatEngineAPI e,BattleCreationContext ctx){
            var c=current;var p=previous;
            if(c==null || !c.sameOwner(p) || bound.getAsBoolean() || !c.unbound || !p.unbound || p.tick>=c.tick || c.sector!=sector
                    || c.player!=player || c.engine!=e || c.context!=ctx || !p.times.equals(c.times))return null;
            return c.times;
        }
        boolean awaitingSecond(SectorAPI sector){
            var c=current;var p=previous;
            try{
                return c!=null && c.unbound && !bound.getAsBoolean() && sector==c.sector
                        && c.engine==Global.getCombatEngine() && sector.getPlayerFleet()==c.player
                        && (!c.sameOwner(p) || !p.unbound || p.tick>=c.tick);
            }catch(RuntimeException | LinkageError unavailable){return true;}
        }
        String trend(){
            var c=current;var p=previous;
            if(c==null)return "none";
            if(!c.sameOwner(p))return "first";
            if(!c.times.equals(p.times))return "moving";
            return c.unbound && p.unbound && p.tick<c.tick?"residual":"unconfirmed";
        }
        String change(CombatEngineAPI e){
            var c=current;var p=previous;
            if(c==null || c.engine!=e)return "none";
            if(!c.sameOwner(p))return "new";
            return p.times.values()+"->"+c.times.values()+"/"+(c.tick-p.tick)+"ms"
                    +"/unbound="+p.unbound+"/"+c.unbound;
        }
    }

    // Write-only from the point of view of authorization. A fresh observation
    // follows one check down the stack. Neither the token nor the bridge keeps it.
    static final class Observation {
        String stage="CONTACT", reason="CONTACT_UNAVAILABLE",engine="NOT_READ";
        String ref="NOT_READ",ctx="NOT_READ",clock="NOT_READ",proof="NOT_CHECKED";
        String ships="NOT_READ",target="NOT_READ",sides="NOT_READ",state="NOT_READ";
        String samples="none",sampleProof="NOT_CHECKED";
        boolean reject(String why){reason=why;return false;}
        void error(){
            reason=stage+"_READ_ERROR";
            switch(stage){
                case "SHIPS" -> ships="ERR";
                case "CLOCK" -> clock="ERR";
                case "CONTEXT" -> ctx="ERR";
                case "TARGET_BATTLE" -> target="ERR";
                case "ROSTER" -> sides="ERR";
            }
        }
        String details(){
            return " observation=decision decisionReason="+reason+" state="+state+" ref="+ref+" ctx="+ctx
                    +" clock="+clock+" samples="+samples+" sampleProof="+sampleProof+" residualProof="+proof
                    +" hulls="+ships+" target="+target+" roster="+sides;
        }
    }

    private static String id(Object value){
        return value==null?"null":Integer.toHexString(System.identityHashCode(value));
    }
    private static String read(java.util.function.Supplier<?> getter){
        try{return String.valueOf(getter.get());}
        catch(RuntimeException | LinkageError unavailable){return "ERR";}
    }
    // Keep diagnostics independent of authority decisions and never ask for
    // a player ship or resolve a lazy FleetMember. No fleet IDs are logged.
    private static String hulls(java.util.List<com.fs.starfarer.api.combat.ShipAPI> ships){
        if(ships==null)return "null";
        int n=ships.size(),own=0,other=0,member=0,unknown=0;
        for(int i=0;i<Math.min(n,16);i++){
            try{
                var ship=ships.get(i);
                int side=ship.getOriginalOwner();
                if(side==0)own++;else if(side==1)other++;
                var memberId=ship.getFleetMemberId();
                if(memberId!=null && !memberId.isBlank())member++;
            }catch(RuntimeException | LinkageError failure){unknown++;}
        }
        return n+"[first16:0="+own+",1="+other+",member="+member+",err="+unknown+"]";
    }
    static String evidence(CampaignWatch watch,SectorAPI sector){
        String info=" state="+read(Global::getCurrentState)+" sector="+id(sector)
                +" menu="+read(()->sector.getCampaignUI().isShowingMenu())
                +" tab="+read(()->sector.getCampaignUI().getCurrentCoreTab())
                +" encounter="+read(()->{
                    var d=sector.getCampaignUI().getCurrentInteractionDialog();
                    if(d==null)return "none";
                    if(!(CoopStationFleetIdentity.encounterTarget(d) instanceof CampaignFleetAPI target))return "noTarget";
                    var t=new CoopRemoteCampaignRelease(sector,d,target,null,new Observation());
                    return id(d)+"/"+id(t.battle)+"/gate="+(t.gate!=null && t.gate.ownsNativeDialog())
                            +"/same="+t.sameContact()+"/player="+(t.battle!=null && original(t.player.getBattle())==t.battle)
                            +"/target="+(t.battle!=null && original(target.getBattle())==t.battle)
                            +"/requested="+(t.gate!=null && t.gate.hasRequestedNativeBattleEntry());
                });
        CombatEngineAPI e;
        try{e=Global.getCombatEngine();}catch(RuntimeException | LinkageError fault){return info+" ref=ERR";}
        if(e==null)return info+" ref=null";
        return info+" ref="+id(e)+" ctx="+read(()->id(e.getContext()))
                +" endpoints="+read(()->{var c=e.getContext();return c==null?"null":
                    (c.getPlayerFleet()!=null)+"/"+(c.getOtherFleet()!=null)+"/"+(c.getPlayerGoal()!=null)+"/"+(c.getOtherGoal()!=null);})
                +" clock="+read(()->e.getTotalElapsedTime(true))+"/"+read(()->e.getTotalElapsedTime(false))
                +"/"+read(e::getElapsedInLastFrame)+" samples="+watch.change(e)
                +" pause="+read(e::isPaused)+" combat="+read(e::isInCampaign)
                +" sim="+read(e::isSimulation)+"/"+read(e::isInCampaignSim)+"/"+read(e::isInMissionSim)
                +" mission="+read(e::isMission)+"/"+read(()->e.getMissionId()!=null)
                +" ui="+read(()->e.getCombatUI()!=null)+" over="+read(e::isCombatOver)+" hulls="+read(()->hulls(e.getShips()));
    }

    private final CampaignWatch witness;
    private final Times residual;
    private static String engineBlock(CombatEngineAPI e,BattleCreationContext ctx,Times times) {
        return engineBlock(e,ctx,times,null);
    }

    private static String engineBlock(CombatEngineAPI e,BattleCreationContext ctx,Times times,Observation out) {
        if(out!=null)out.stage="STATE";
        if(Global.getSettings()==null)return "STATE";
        var state=Global.getCurrentState();
        if(out!=null)out.state=String.valueOf(state);
        if(state!=GameState.CAMPAIGN)return "STATE";
        if(e==null)return "";
        if(out!=null)out.stage="ENGINE_FLAGS";
        if(e.isSimulation() || e.isInCampaignSim() || e.isInMissionSim())return "SIM";
        if(e.isInCampaign() || e.getMissionId()!=null)return "BOUND";
        if(ctx==null)return "UNKNOWN";
        if(out!=null)out.stage="ENDPOINTS";
        if(ctx.getPlayerFleet()!=null || ctx.getOtherFleet()!=null
                || ctx.getPlayerGoal()!=null || ctx.getOtherGoal()!=null)return "CONTEXT";
        if(out!=null)out.stage="COMBAT_UI";
        if(e.getCombatUI()!=null || e.isCombatOver())return "UI_OR_END";
        if(out!=null)out.stage="SHIPS";
        var ships=e.getShips();
        if(ships==null){
            if(out!=null)out.ships="null";
            return out==null?"SHIPS":"SHIPS_NULL";
        }
        if(!ships.isEmpty()){
            if(out!=null)out.ships="NONEMPTY:"+read(()->hulls(ships));
            return out==null?"SHIPS":"SHIPS_PRESENT";
        }
        if(out!=null){out.ships="0";out.stage="ENGINE";}
        if(e!=Global.getCombatEngine())return "CHANGED";
        if(out!=null)out.stage="CONTEXT";
        if(ctx!=e.getContext())return "CHANGED";
        if(out!=null)out.stage="STATE";
        return Global.getCurrentState()==GameState.CAMPAIGN?(times.zero()?"":"CLOCK"):"CHANGED";
    }

    static String engineStatus(){
        try{
            var e=Global.getCombatEngine();
            String block=engineBlock(e,e==null?null:e.getContext(),e==null?null:Times.read(e));
            return block.isEmpty()?(e==null?"NONE":"IDLE"):block;
        }catch(RuntimeException | LinkageError unavailable){return "UNREADABLE";}
    }

    static boolean engineAvailable(){
        String status=engineStatus();
        return "NONE".equals(status) || "IDLE".equals(status);
    }

    // An FID can remain the current dialog behind the refit screen or
    // the escape menu. isShowingDialog() itself is normal for this FID.
    static boolean unobscured(SectorAPI sector) {
        try {
            if(sector==null || sector!=Global.getSector() || Global.getCurrentState()!=GameState.CAMPAIGN)return false;
            var ui=sector.getCampaignUI();
            return ui!=null && !ui.isShowingMenu() && ui.getCurrentCoreTab()==null;
        } catch(RuntimeException | LinkageError unavailable){return false;}
    }

    static boolean foreground(SectorAPI sector,InteractionDialogAPI dialog) {
        try {
            return dialog!=null && unobscured(sector)
                    && sector.getCampaignUI().getCurrentInteractionDialog()==dialog;
        } catch(RuntimeException | LinkageError unavailable){return false;}
    }

    boolean clockWitness(){return residual!=null;}

    boolean canOperate() {return canOperate(new Observation());}
    boolean canOperate(Observation out) {
        if(!foreground(sector,dialog))return out.reject("FOREGROUND");
        if(!canPrepare(out))return false;
        if(residual!=null && !residual.equals(witness.proof(sector,player,engine,creation)))
            return out.reject("WITNESS_CHANGED");
        return true;
    }

    private boolean sameEngine(Observation out){
        out.stage="ENGINE";
        out.ref=id(engine);
        if(engine!=Global.getCombatEngine())return out.reject("ENGINE_CHANGED");
        out.ctx=id(creation);
        out.sampleProof=residual==null?"ABSENT":"MATCH";
        out.stage="CLOCK";
        var times=engine==null?null:Times.read(engine);
        if(times!=null){
            out.clock=times.values();
            out.samples=witness==null?"none":witness.change(engine);
            out.engine=times.zero()?"IDLE":"CLOCK";
        }else out.engine="NONE";
        String reason=engineBlock(engine,creation,times,out);
        if(!reason.isEmpty() && !"CLOCK".equals(reason))return out.reject("ENGINE_"+reason);
        if(residual==null){
            out.proof=times==null || times.zero()?"NOT_REQUIRED":"ABSENT";
            if(!reason.isEmpty())return out.reject("ENGINE_CLOCK");
            return true;
        }
        out.stage="MISSION";
        boolean proved="CLOCK".equals(reason) && residual.equals(times) && engine.isMission();
        out.proof=proved?"MATCH":"MISMATCH";
        return proved || out.reject("ENGINE_CLOCK_CHANGED");
    }

    private final SectorAPI sector;
    private final CampaignFleetAPI player, target;
    private final String stationId;
    boolean ownsStation(String market){
        return !released && sector==Global.getSector() && market!=null && !market.isBlank()
                && (CoopStationFleetIdentity.PREFIX+market).equals(stationId);
    }
    private final InteractionDialogAPI dialog;
    private final SectorEntityToken contact;
    private final InteractionDialogPlugin plugin;
    private final CoopFleetInteractionDialogWrapper gate;
    private final Object context;
    private final BattleAPI battle;
    private boolean retiring, releasing, released, interrupted, singlePair;
    private Boolean ongoing;
    private boolean originReported;
    private Boolean originalOngoing(){
        return gate.originalOngoing(target,battle);
    }

    private CoopRemoteCampaignRelease(SectorAPI sector, InteractionDialogAPI dialog, CampaignFleetAPI target,CampaignWatch watch,Observation out) {
        out.stage="ENGINE";
        engine=Global.getCombatEngine();
        out.ref=id(engine);
        out.stage="CONTEXT";
        creation=engine==null?null:engine.getContext();
        out.ctx=id(creation);
        out.stage="CONTACT";
        this.sector = sector;
        this.dialog = dialog;
        this.target = target;
        // Capture the original station before a campaign update can replace its root fleet.
        stationId = CoopStationFleetIdentity.id(target);
        player = sector.getPlayerFleet();
        witness=watch;
        residual=watch==null || engine==null?null:watch.proof(sector,player,engine,creation);
        contact = dialog.getInteractionTarget();
        plugin = dialog.getPlugin();
        gate = plugin instanceof CoopFleetInteractionDialogWrapper w ? w
                : plugin instanceof CoopStationMarketDialog station ? station.continuationGate() : null;
        context = plugin == null ? null : plugin.getContext();
        battle = contactBattle();
    }

    static CoopRemoteCampaignRelease capture(SectorAPI sector, InteractionDialogAPI dialog) {
        return capture(sector,dialog,null);
    }

    static CoopRemoteCampaignRelease capture(SectorAPI sector,InteractionDialogAPI dialog,CampaignWatch watch) {
        return capture(sector,dialog,watch,new Observation());
    }
    static CoopRemoteCampaignRelease capture(SectorAPI sector,InteractionDialogAPI dialog,CampaignWatch watch,Observation out) {
        try {
            if (sector == null || sector != Global.getSector() || dialog == null || sector.getCampaignUI() == null
                    || sector.getCampaignUI().getCurrentInteractionDialog() != dialog){
                out.reject("OWNER");return null;
            }
            if(!(CoopStationFleetIdentity.encounterTarget(dialog) instanceof CampaignFleetAPI target)){
                out.reject("TARGET");return null;
            }
            var token = new CoopRemoteCampaignRelease(sector,dialog,target,watch,out);
            return token.valid(out) ? token : null;
        } catch (RuntimeException | LinkageError unavailable) {
            out.error();
            return null;
        }
    }

    private BattleAPI contactBattle() {
        return context instanceof FleetEncounterContextPlugin c ? original(c.getBattle()) : null;
    }

    private static BattleAPI original(BattleAPI b) { return CoopEncounterBattleIdentity.original(b); }

    private boolean sameCampaign(){return sameCampaign(new Observation());}
    private boolean sameCampaign(Observation out) {
        if(Global.getSector()!=sector)return out.reject("OWNER");
        if(!sameEngine(out))return false;
        out.stage="CAMPAIGN";
        out.reason="CAMPAIGN";
        return sector.getCampaignUI() != null
                && player != null && player == sector.getPlayerFleet()
                && gate != null && !gate.hasRequestedNativeBattleEntry()
                && !(plugin instanceof CoopStationMarketDialog s && s.hasBattleReturn());
    }

    private boolean sameContact(){return sameContact(new Observation());}
    private boolean sameContact(Observation out) {
        if(sector.getCampaignUI().getCurrentInteractionDialog()!=dialog || plugin==null
                || dialog.getPlugin()!=plugin || dialog.getInteractionTarget()!=contact
                || plugin.getContext()!=context || CoopStationFleetIdentity.encounterTarget(dialog)!=target)
            return out.reject("CONTACT_CHANGED");
        if(!gate.ownsNativeDialog())return out.reject("GATE");
        if(context instanceof FleetEncounterContext c){
            if(c.getLastEngagementOutcome()!=null)return out.reject("OUTCOME");
            if(c.isEngagedInActualBattle())return out.reject("ACTUAL");
            if(c.isEngagedInHostilities())return out.reject("HOSTILITIES");
            if(c.isOtherFleetHarriedPlayer())return out.reject("HARRIED");
        }
        return true;
    }

    private boolean originalEntry(){return originalEntry(new Observation());}
    private boolean originalEntry(Observation out) {
        if(!sameCampaign(out))return false;
        out.stage="CONTACT";
        if(!sameContact(out))return false;
        if(target==player || contactBattle()!=battle)return out.reject("CONTACT_BATTLE_MISMATCH");
        out.stage="PLAYER_BATTLE";
        if(original(player.getBattle())!=battle)return out.reject("PLAYER_BATTLE_MISMATCH");
        out.stage="TARGET_BATTLE";
        boolean matches=original(target.getBattle())==battle;
        out.target=Boolean.toString(matches);
        if(!matches)return out.reject("TARGET_BATTLE_MISMATCH");
        if(residual!=null){
            if(battle==null || !(context instanceof FleetEncounterContext))return out.reject("NATIVE_CONTEXT");
            out.stage="ROSTER";
            var own=battle.getPlayerSide();
            if(own==null){out.sides="player:null";return out.reject("ROSTER_NULL");}
            if(own.stream().noneMatch(f->f==player)){out.sides="player:missing";return out.reject("ROSTER_MISMATCH");}
            var other=battle.getNonPlayerSide();
            if(other==null){out.sides="target:null";return out.reject("ROSTER_NULL");}
            if(other.stream().noneMatch(f->f==target)){out.sides="target:missing";return out.reject("ROSTER_MISMATCH");}
            out.sides="MATCH";
        }
        out.stage="NATIVE";
        if(battle==null)return true;
        if(!(gate.nativeDelegate() instanceof FleetInteractionDialogPluginImpl))return out.reject("NATIVE");
        if(battle.isDone())return out.reject("DONE");
        return battle.isInvolved(player) && battle.isInvolved(target) || out.reject("SIDES");
    }

    // An empty ordinary FID is a cleanup token only.
    boolean canPrepare(){return canPrepare(new Observation());}
    boolean canPrepare(Observation out) {
        if(battle==null && !(contact!=target && plugin instanceof CoopStationMarketDialog))return out.reject("NO_BATTLE");
        return valid(out);
    }
    boolean valid(){return valid(new Observation());}
    boolean valid(Observation out) {
        try {
            if(retiring)return out.reject("RETIRING");
            return originalEntry(out);
        } catch(RuntimeException | LinkageError unavailable){
            out.error();return false;
        }
    }

    private boolean detached() {
        return player.getBattle() == null && (battle == null || battle.isDone() || !battle.isInvolved(player));
    }

    // RC8 latches cleanUpBattle before calling BattleAPI.leave. A second
    // cleanUpBattle after an exception is a no-op. Never reset that latch.
    private boolean onlyOriginalPair(boolean leaving) {
        var friendly = battle.getPlayerSide();
        var opposing = battle.getNonPlayerSide();
        return friendly != null && opposing != null && opposing.size() == 1 && opposing.get(0) == target
                && (leaving && friendly.isEmpty() || friendly.size() == 1 && friendly.get(0) == player);
    }

    private boolean detachOriginal() {
        if (!interrupted) {
            if (detached()) return true;
            if (battle == null || !originalEntry()) return false;
            singlePair = onlyOriginalPair(false);
            if(singlePair)ongoing=originalOngoing();
            try {
                // In particular let the stock FID distinguish an ongoing NPC
                // battle from a temporary player encounter.
                if (!singlePair) {
                    // A temporary FID may have ongoingBattle=false even with
                    // additional fleets. Stock cleanup would finish them all.
                    // Leave only our player and retain every other attachment.
                    var friendly=battle.getPlayerSide();
                    var enemy=battle.getNonPlayerSide();
                    if(friendly==null || enemy==null || friendly.stream().noneMatch(f->f==player)
                            || enemy.stream().noneMatch(f->f==target) || !originalEntry())return false;
                    battle.leave(player,false);
                    if(!sameCampaign() || !detached())return false;
                    player.getFleetData().setSyncNeeded();
                    player.getFleetData().syncIfNeeded();
                } else if (contact == target) {
                    if (!CoopFleetInteractionDialogWrapper.prepareRejectedDismissal(dialog, player)) return false;
                } else {
                    ((FleetInteractionDialogPluginImpl) gate.nativeDelegate()).cleanUpBattle();
                }
                return detached();
            } catch (RuntimeException | LinkageError failure) {
                interrupted = true;
                throw failure;
            }
        }
        if (contactBattle() != battle) return false;
        if (!detached()) {
            if (!originalEntry()) return false;
            battle.leave(player, false);
        }
        if (!sameCampaign() || !detached()) return false;
        // Only this player's temporary two-fleet contact can be finished by
        // recovery. In particular, never finish a continuing NPC encounter.
        if (singlePair && !battle.isDone() && ongoing==null){
            if(!originReported)CoopLog.warn(getClass(),"Coop interrupted contact waiting for native disposition origin=UNKNOWN");
            originReported=true;
            return false;
        }
        if (singlePair && Boolean.FALSE.equals(ongoing) && !battle.isDone()) {
            if (!sameContact() || contactBattle() != battle || original(target.getBattle()) != battle
                    || !onlyOriginalPair(true)) return false;
            battle.finish(BattleAPI.BattleSide.NO_JOIN, false);
            if (!battle.isDone()) return false;
        }
        if (!sameCampaign() || !detached()) return false;
        player.getFleetData().setSyncNeeded();
        player.getFleetData().syncIfNeeded();
        interrupted = false;
        return true;
    }

    boolean release() {
        if (released) return true;
        if (releasing) return false;
        retiring = releasing = true;
        try {
            if (!unobscured(sector) || !sameCampaign()) return false;
            if (sector.getCampaignUI().getCurrentInteractionDialog() == null){
                if(!detached() || sector.getCampaignUI().isShowingDialog())return false;
                if(interrupted){
                    // An exception after leave may race a native dismissal. Never
                    // finish an invisible battle or infer release from a missing UI.
                    if(battle==null || !battle.isDone() || battle.isInvolved(player)
                            || battle.isPlayerInvolved() || original(target.getBattle())!=null)return false;
                    player.getFleetData().setSyncNeeded();
                    player.getFleetData().syncIfNeeded();
                    if(!sameCampaign() || !detached() || sector.getCampaignUI().getCurrentInteractionDialog()!=null
                            || sector.getCampaignUI().isShowingDialog())return false;
                    interrupted=false;
                }
                return released=true;
            }
            if (!sameContact() || !detachOriginal() || !sameCampaign()) return false;
            if (sector.getCampaignUI().getCurrentInteractionDialog() == null)
                return released = detached() && !sector.getCampaignUI().isShowingDialog();
            if (!sameContact()) return false;
            var remaining = contactBattle();
            if (remaining != null && remaining != battle) return false;
            var opponent = original(target.getBattle());
            if (opponent != null && opponent != battle) return false;
            if (!gate.releaseRemoteEntry(dialog) || !sameCampaign() || !sameContact() || !detached()) return false;
            dialog.dismiss();
            return released = sameCampaign() && detached() && sector.getCampaignUI().getCurrentInteractionDialog() == null
                    && !sector.getCampaignUI().isShowingDialog();
        } catch (RuntimeException | LinkageError unavailable) {
            CoopLog.warn(CoopRemoteCampaignRelease.class, "Guest contact release awaits original readback", unavailable);
            return false;
        } finally {
            releasing = false;
        }
    }
}
