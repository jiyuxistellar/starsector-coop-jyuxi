package coop.combat;

import com.fs.starfarer.api.combat.ShipAIConfig;
import com.fs.starfarer.api.combat.ShipAIPlugin;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.combat.ShipCommand;
import com.fs.starfarer.api.combat.ShipwideAIFlags;

/**
 * Host-side AI adapter for one validated remote-owned mirror ship.
 *
 * <p>Starsector documents ShipAPI.giveCommand as a method for ShipAIPlugin implementations. This
 * wrapper therefore applies pilot input from advance(). With no fresh authenticated input it stays
 * neutral unless the owner explicitly issued a validated fleet command; only then may the retained
 * AI advance. Resumed piloting revokes that permission. The previous AI is also retained for cleanup
 * when the shared battle or session ends.
 */
final class CoopCombatPilotShipAI implements ShipAIPlugin {
    private final ShipAPI ship;
    private final ShipAIPlugin previousAI;
    // RC8 returns an engine wrapper from getShipAI(), not necessarily the
    // plugin passed to setShipAI(). Bind its identity at our own installation.
    private ShipAIPlugin installed;
    void install() {
        ship.setShipAI(this);
        ShipAIPlugin visible = ship.getShipAI();
        installed = visible == previousAI ? null : visible;
    }
    boolean attached(ShipAPI candidate, ShipAIPlugin visible) {
        return candidate == ship && visible != null && (visible == this || visible == installed);
    }
    private final ShipAIConfig fallbackConfig = new ShipAIConfig();
    private final ShipwideAIFlags fallbackFlags = new ShipwideAIFlags();
    private CoopCombatInputCommand input;
    private boolean fleetCommandAIEnabled;
    private boolean fleetCommandTargetSet;
    private CoopTacticalOrder tacticalOrder;
    private final java.util.ArrayDeque<CoopCombatInputCommand> discreteActions=new java.util.ArrayDeque<>();
    private String actionLease="";
    private long processedActions;
    void setDiscreteActions(java.util.List<CoopCombatInputCommand> actions){for(var action:actions){if(discreteActions.size()>=16)break;discreteActions.addLast(action);}}
    private long lastActionSequence = Long.MIN_VALUE;
    private boolean reliableActions;private final java.util.LinkedHashSet<Long> processedReliable=new java.util.LinkedHashSet<>();
    void reliableActions(){reliableActions=true;}


    CoopCombatPilotShipAI(ShipAPI ship, ShipAIPlugin previousAI) {
        this.ship = ship;
        this.previousAI = previousAI;
    }

    boolean controls(ShipAPI candidate) { return ship == candidate; }

    void setInput(CoopCombatInputCommand input) {
        this.input = input;
        // The bridge may deliver more than one snapshot before AI.advance().
        if(input==null || input.autopilot())discreteActions.clear();
        if (input != null) {
            fleetCommandAIEnabled = false;
            clearFleetCommandTarget(); // resumed piloting revokes the previous tactical target too
            setTacticalOrder(null);
        }
    }

    void setFleetCommandTarget(ShipAPI target) {
        setTargetOverride(target);
        fleetCommandTargetSet = target != null;
    }

    void clearFleetCommandTarget() {
        if (!fleetCommandTargetSet) return;
        fleetCommandTargetSet = false;
        setTargetOverride(null);
    }

    boolean nativePilotEngaged(){ return input!=null && input.autopilot() && previousAI!=null; }
    boolean canAcceptFleetCommand() { return input == null && previousAI != null; }

    void enableFleetCommandAI() {
        if (canAcceptFleetCommand()) fleetCommandAIEnabled = true;
    }

    void setTacticalOrder(CoopTacticalOrder order) {
        if (order != null && !canAcceptFleetCommand()) throw new IllegalStateException("ship is being piloted");
        if (tacticalOrder != null && tacticalOrder.action() == CoopFleetCommand.Action.ASSAULT_OWNED)
            getAIFlags().unsetFlag(ShipwideAIFlags.AIFlags.DO_NOT_BACK_OFF);
        tacticalOrder = order;
        if (order != null) enableFleetCommandAI();
    }

    void restore() {
        input = null;discreteActions.clear();
        fleetCommandAIEnabled = false;
        clearFleetCommandTarget();
        setTacticalOrder(null);
        try {
            if (ship != null) {
                if (previousAI != null) ship.setShipAI(previousAI);
                else ship.resetDefaultAI();
            }
        } catch (RuntimeException | LinkageError ignored) {
            // The engine may have removed the ship already; this is best-effort lifecycle cleanup.
        }
    }

    @Override
    public void advance(float amount) {
        advances++;
        CoopCombatInputCommand current = input;
        try {
            if (ship == null || !CoopFleetCommandScope.commandHull(ship)) {
                // The native object can change between the bridge sample and this AI advance.
                setInput(null);
                return;
            }
            var all=ship.getAllWeapons();if(all!=null)for(var weapon:all)if(weapon!=null)weapon.setForceFireOneFrame(false);
            if (current == null) {
                if (fleetCommandAIEnabled && previousAI != null) {
                    if (tacticalOrder != null && !tacticalOrder.validFor(ship)) setTacticalOrder(null);
                    if (tacticalOrder != null && tacticalOrder.action() == CoopFleetCommand.Action.ASSAULT_OWNED)
                        getAIFlags().setFlag(ShipwideAIFlags.AIFlags.DO_NOT_BACK_OFF, .35f);
                    advanceNativeAI(amount);
                    if (tacticalOrder != null) tacticalOrder.steer(ship);
                }
                return;
            }
            if(current.autopilot()){discreteActions.clear();if(previousAI!=null)advanceNativeAI(amount);return;}
            if(current.hasAim() && ship.getMouseTarget()!=null)
                ship.getMouseTarget().set(current.aimX(),current.aimY());
            var manualGroups=ship.getWeaponGroupsCopy();
            if(manualGroups!=null&&current.autofireGroupMask()>=0)for(int i=0;i<manualGroups.size()&&i<7;i++){
                var group=manualGroups.get(i);if(group==null)continue;
                // Native player ships override the selected automatic group; this mirror has an AI.
                boolean automatic=i!=current.selectedWeaponGroup()&&(current.autofireGroupMask()&(1L<<i))!=0;
                if(automatic!=group.isAutofiring()){if(automatic)group.toggleOn();else group.toggleOff();}
            }
            int selected=current.selectedWeaponGroup();
            if(selected<0&&current.weaponGroupMask()!=0)selected=Long.numberOfTrailingZeros(current.weaponGroupMask());
            if(selected>=0&&selected<7)safeGive(ShipCommand.SELECT_GROUP,selected);
            float throttle = current.throttle();
            if (throttle > 0.15f) safeGive(ShipCommand.ACCELERATE, 0);
            else if (throttle < -0.75f) safeGive(ShipCommand.ACCELERATE_BACKWARDS, 0);
            else if (throttle < -0.15f) safeGive(ShipCommand.DECELERATE, 0);
            float turn = current.turnToCursor() && current.hasAim() ? cursorTurn(current) : current.turn();
            if (turn > 0.15f) safeGive(ShipCommand.TURN_RIGHT, 0);
            else if (turn < -0.15f) safeGive(ShipCommand.TURN_LEFT, 0);
            if (current.strafe() > 0.15f) safeGive(ShipCommand.STRAFE_RIGHT, 0);
            else if (current.strafe() < -0.15f) safeGive(ShipCommand.STRAFE_LEFT, 0);
            for (int group = 0; group < 7; group++) {
                if ((current.weaponGroupMask() & (1L << group)) != 0L) {
                    safeGive(ShipCommand.FIRE, group);
                    fireNativeGroup(group);
                }
            }
            if (current.shieldCommand()>=0) {
                boolean raised=ship.getShield()!=null ? ship.getShield().isOn() : ship.isPhased();
                if (raised!=(current.shieldCommand()==1)) safeGive(ShipCommand.TOGGLE_SHIELD_OR_PHASE_CLOAK,0);
            }
            while(!discreteActions.isEmpty()){var action=discreteActions.removeFirst();
                if(samePilot(action,current)&&action.weaponGroupMask()!=0){long edge=action.weaponGroupMask()&~current.weaponGroupMask();
                    for(int group=0;group<7;group++)if((edge&(1L<<group))!=0){safeGive(ShipCommand.FIRE,group);fireNativeGroup(group);}}
                applyDiscreteAction(action,current);
            }
            if(!reliableActions||ship.getSystem()!=null&&"mote_control".equals(ship.getSystem().getId()))applyDiscreteAction(current,current);
            // The bridge resolves targetEntityId through its authority-owned ship registry.
        } catch (RuntimeException | LinkageError ex) {
            // A faulty or modded ship must not crash the whole combat frame. Stop applying controls;
            // the bridge will restore the prior AI at a battle/session edge.
            if(failures++==0)coop.util.CoopLog.warn(CoopCombatPilotShipAI.class,"Coop authority pilot execution failed; neutralizing this frame",ex);
            input = null;
        }
    }

    /** BasicShipAI requires that it is the currently assigned controller, even when delegated. */
    private void advanceNativeAI(float amount) {
        if(previousAI==null)return;
        ship.setShipAI(previousAI);
        try { previousAI.advance(amount); }
        finally { install(); }
    }

    private static boolean samePilot(CoopCombatInputCommand a,CoopCombatInputCommand b){return a.sessionId().equals(b.sessionId())&&a.battleId().equals(b.battleId())&&a.playerId().equals(b.playerId())&&a.peerSessionId().equals(b.peerSessionId())&&a.controlledEntityId().equals(b.controlledEntityId());}
    private void applyDiscreteAction(CoopCombatInputCommand action,CoopCombatInputCommand current){
        if(!action.ventRequested()&&!action.systemActivationRequested())return;
        if(!action.sessionId().equals(current.sessionId())||!action.battleId().equals(current.battleId())
                ||!action.playerId().equals(current.playerId())||!action.peerSessionId().equals(current.peerSessionId())
                ||!action.controlledEntityId().equals(current.controlledEntityId()))return;
        if(!actionLease.equals(current.peerSessionId())){actionLease=current.peerSessionId();lastActionSequence=Long.MIN_VALUE;processedReliable.clear();}
        if(reliableActions){if(!processedReliable.add(action.inputSequence()))return;while(processedReliable.size()>512)processedReliable.remove(processedReliable.iterator().next());}else if(action.inputSequence()<=lastActionSequence)return;
        if(action.ventRequested())safeGive(ShipCommand.VENT_FLUX,0);
        if(action.systemActivationRequested())safeGive(ShipCommand.USE_SYSTEM,0);
        lastActionSequence=action.inputSequence();processedActions++;
    }

    /** Match native mouse-facing steering with a braking allowance; movement axes stay independent. */
    private float cursorTurn(CoopCombatInputCommand command) {
        var at=ship.getLocation();if(at==null)return 0f;
        double dx=command.aimX()-at.x,dy=command.aimY()-at.y;
        if(dx*dx+dy*dy<1)return 0f;
        double desired=Math.toDegrees(Math.atan2(dy,dx));
        double error=((desired-ship.getFacing())%360+540)%360-180;
        float speed=ship.getAngularVelocity(),deceleration=ship.getTurnDeceleration();
        double stop=deceleration>0?speed*Math.abs(speed)/(2*deceleration):0;
        double steer=error-stop;
        if(Math.abs(error)<.5&&Math.abs(speed)<1)return 0f;
        return steer>0?-1f:steer<0?1f:0f;
    }

    /** Drive only the authenticated pilot's selected group. Never spawn a second damage projectile. */
    private long advances,failures,commandFailures;
    private long nativeFireRequests,fireGroupAttempts,missingGroups,disabledWeapons,fallbackGroups;
    String diagnostics(){return "advances="+advances+",failures="+failures+",commandFailures="+commandFailures+",autopilot="+(input!=null&&input.autopilot())+",throttle="+(input==null?0:input.throttle())+",mask="+(input==null?0:input.weaponGroupMask())+",autofireMask="+(input==null?-1:input.autofireGroupMask())+",selectedGroup="+(input==null?-1:input.selectedWeaponGroup())+",nativeFireRequests="+nativeFireRequests+",processedDiscreteActions="+processedActions+",fireGroupAttempts="+fireGroupAttempts+",missingGroups="+missingGroups+",disabledWeapons="+disabledWeapons+",fallbackGroups="+fallbackGroups;}

    private void fireNativeGroup(int index) {
        fireGroupAttempts++;
        var groups=ship.getWeaponGroupsCopy();var group=groups==null||index>=groups.size()?null:groups.get(index);
        var weapons=group==null?null:group.getWeaponsCopy();
        com.fs.starfarer.api.loading.WeaponGroupType type=group==null?null:group.getType();
        com.fs.starfarer.api.combat.WeaponAPI active=group==null?null:group.getActiveWeapon();
        if(weapons==null||weapons.isEmpty()){
            var variant=ship.getVariant();var specs=variant==null?null:variant.getWeaponGroups();
            if(specs==null||index>=specs.size()){missingGroups++;return;}
            var spec=specs.get(index);type=spec.getType();var slots=spec.getSlots();
            var resolved=new java.util.ArrayList<com.fs.starfarer.api.combat.WeaponAPI>();
            var all=ship.getAllWeapons();if(all!=null)for(var w:all)if(w!=null&&w.getSlot()!=null&&slots.contains(w.getSlot().getId()))resolved.add(w);
            weapons=resolved;fallbackGroups++;
        }
        if(active==null&&type==com.fs.starfarer.api.loading.WeaponGroupType.ALTERNATING)
            for(var candidate:weapons)if(candidate!=null&&!candidate.isDisabled()){active=candidate;break;}
        for(var weapon:weapons){if(weapon==null)continue;if(weapon.isDisabled()){disabledWeapons++;continue;}
            if(type==com.fs.starfarer.api.loading.WeaponGroupType.ALTERNATING&&weapon!=active)continue;
            weapon.setForceNoFireOneFrame(false);weapon.setForceFireOneFrame(true);nativeFireRequests++;
        }
    }

    private void safeGive(ShipCommand command, int group) {
        try {
            // WeaponGroup.advanceLinked retains this coordinate until its later engine update.
            // A null FIRE point can crash there, outside this adapter's try/catch.
            org.lwjgl.util.vector.Vector2f aim = input != null && input.hasAim()
                    ? new org.lwjgl.util.vector.Vector2f(input.aimX(),input.aimY()) : null;
            if (aim == null || !Float.isFinite(aim.x) || !Float.isFinite(aim.y)) {
                var at = ship.getLocation();
                double angle = Math.toRadians(ship.getFacing());
                aim = new org.lwjgl.util.vector.Vector2f((at == null ? 0f : at.x) + (float)Math.cos(angle)*1000f,
                        (at == null ? 0f : at.y) + (float)Math.sin(angle)*1000f);
            }
            ship.giveCommand(command, new org.lwjgl.util.vector.Vector2f(aim), group);
        }
        catch (RuntimeException | LinkageError ex) {if(commandFailures++==0)coop.util.CoopLog.warn(CoopCombatPilotShipAI.class,"Coop native pilot command failed",ex);}
    }

    @Override
    public void setDoNotFireDelay(float amount) {
        if (previousAI != null) try { previousAI.setDoNotFireDelay(amount); } catch (RuntimeException | LinkageError ignored) { }
    }

    @Override
    public void forceCircumstanceEvaluation() {
        if (previousAI != null) try { previousAI.forceCircumstanceEvaluation(); } catch (RuntimeException | LinkageError ignored) { }
    }

    @Override
    public boolean needsRefit() {
        try { return previousAI != null && previousAI.needsRefit(); }
        catch (RuntimeException | LinkageError ignored) { return false; }
    }

    @Override
    public ShipwideAIFlags getAIFlags() {
        if (previousAI != null) {
            try {
                ShipwideAIFlags flags = previousAI.getAIFlags();
                if (flags != null) return flags;
            } catch (RuntimeException | LinkageError ignored) { }
        }
        return fallbackFlags;
    }

    @Override
    public void cancelCurrentManeuver() {
        if (previousAI != null) try { previousAI.cancelCurrentManeuver(); } catch (RuntimeException | LinkageError ignored) { }
    }

    @Override
    public ShipAIConfig getConfig() {
        if (previousAI != null) {
            try {
                ShipAIConfig config = previousAI.getConfig();
                if (config != null) return config;
            } catch (RuntimeException | LinkageError ignored) { }
        }
        return fallbackConfig;
    }

    @Override
    public void setTargetOverride(ShipAPI target) {
        if (previousAI != null) try { previousAI.setTargetOverride(target); } catch (RuntimeException | LinkageError ignored) { }
    }
}
