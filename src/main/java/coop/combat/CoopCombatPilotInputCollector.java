package coop.combat;

import com.fs.starfarer.api.input.InputEventAPI;

import java.util.List;

/** Captures vanilla control bindings into a compact, network-safe pilot intent. */
final class CoopCombatPilotInputCollector {
    // RC8 CombatEngine.isUIAutopilotOn negates the native UI result. U is
    // provisional. Automatic takeover on retreat or a flagship change has no key edge.
    void afterNativeUi(com.fs.starfarer.api.combat.CombatEngineAPI engine) {
        autopilot=!engine.isUIAutopilotOn();
    }
    private boolean autopilot;
    boolean autopilot(){return autopilot;}
    private boolean accelerate;
    private boolean reverse;
    private boolean decelerate;
    private boolean turnLeft;
    private boolean turnRight;
    private boolean strafeKey;
    private boolean strafeLeft;
    private boolean strafeRight;
    private boolean fire;
    private boolean mouseFire,fireFromMouse;
    void sampleMouse(){
        try{if(org.lwjgl.input.Mouse.isCreated()){boolean held=org.lwjgl.input.Mouse.isButtonDown(0);mouseFire=held;if(fireFromMouse&&!held)fire=false;}}catch(RuntimeException|LinkageError ignored){}
    }
    private boolean shieldToggleRequested;
    private int selectedGroup;
    private long autofireMask=-1;
    int selectedGroup(){return selectedGroup;}
    long autofireMask(){return autofireMask;}
    void sampleWeaponGroups(com.fs.starfarer.api.combat.ShipAPI ship){
        // X holds automatic fire without changing the player's group preferences.
        // Send the effective mask through the existing input protocol; releasing the
        // native hold restores the sampled preferences on the next input frame.
        if(ship!=null&&ship.isHoldFire()){autofireMask=0;return;}
        var groups=ship==null?null:ship.getWeaponGroupsCopy();if(groups==null||groups.isEmpty())return;
        long mask=0;for(int i=0;i<groups.size()&&i<7;i++)if(groups.get(i)!=null&&groups.get(i).isAutofiring())mask|=1L<<i;
        autofireMask=mask;
    }
    private boolean selectionPending;
    private boolean targetRequested;
    private boolean ventRequested;
    private boolean systemActivationRequested,systemHeld;
    boolean heldGuidance(com.fs.starfarer.api.combat.ShipAPI ship){var system=ship==null?null:ship.getSystem();return systemHeld&&system!=null&&"mote_control".equals(system.getId());}

    void capture(List<InputEventAPI> events) {
        if (events == null) return;
        for (InputEventAPI event : events) {
            if (event == null) continue;
            // UI may consume releases; never leave a held action latched after it.
            try{if(event.isLMBUpEvent()){fire=false;mouseFire=false;}}catch(RuntimeException|LinkageError ignored){}
            if(up(event,"SHIP_USE_SYSTEM"))systemHeld=false;
            if(event.isConsumed()){
                // A UI that took focus after a manual press can consume its release.
                // Never accept a consumed press or clear an unrelated held control.
                if(up(event,"SHIP_ACCELERATE"))accelerate=false;
                if(up(event,"SHIP_ACCELERATE_BACKWARDS"))reverse=false;
                if(up(event,"SHIP_DECELERATE"))decelerate=false;
                if(up(event,"SHIP_TURN_LEFT"))turnLeft=false;
                if(up(event,"SHIP_TURN_RIGHT"))turnRight=false;
                if(up(event,"SHIP_STRAFE_KEY"))strafeKey=false;
                if(up(event,"SHIP_STRAFE_LEFT_NOTURN"))strafeLeft=false;
                if(up(event,"SHIP_STRAFE_RIGHT_NOTURN"))strafeRight=false;
                if(up(event,"SHIP_FIRE"))fire=false;
                continue;
            }
            captureAutopilotEvent(event);
            set(event, "SHIP_ACCELERATE", value -> accelerate = value);
            set(event, "SHIP_ACCELERATE_BACKWARDS", value -> reverse = value);
            set(event, "SHIP_DECELERATE", value -> decelerate = value);
            set(event, "SHIP_TURN_LEFT", value -> turnLeft = value);
            set(event, "SHIP_TURN_RIGHT", value -> turnRight = value);
            set(event, "SHIP_STRAFE_KEY", value -> strafeKey = value);
            set(event, "SHIP_STRAFE_LEFT_NOTURN", value -> strafeLeft = value);
            set(event, "SHIP_STRAFE_RIGHT_NOTURN", value -> strafeRight = value);
            set(event, "SHIP_FIRE", value -> fire = value);
            // Default mouse firing/shields are mouse events, not necessarily keyboard control events.
            if (event.isLMBDownEvent()) {fire=true;mouseFire=true;fireFromMouse=true;}
            if (event.isLMBUpEvent()) {fire=false;mouseFire=false;}
            if (event.isRMBDownEvent() || activated(event,"SHIP_SHIELDS")) shieldToggleRequested=!shieldToggleRequested;
            for (int i = 0; i < 7; i++) {
                String suffix = Integer.toString(i + 1);
                if (activated(event, "SHIP_SELECT_GROUP_" + suffix)) setSelectedGroup(i);
            }
            if (!event.isRepeat()&&activated(event,"SHIP_TARGET_SHIP")) {targetRequested=true;event.consume();}
            if (activated(event, "SHIP_VENT_FLUX")) ventRequested = true;
            set(event,"SHIP_USE_SYSTEM",value->systemHeld=value);
            if (activated(event, "SHIP_USE_SYSTEM")) systemActivationRequested = true;
        }
    }

    void captureAutopilot(List<InputEventAPI> events){if(events!=null)for(var event:events)captureAutopilotEvent(event);}
    private void captureAutopilotEvent(InputEventAPI event){if(event!=null&&!event.isConsumed()&&!event.isRepeat()&&down(event,"C2_TOGGLE_AUTOPILOT"))autopilot=!autopilot;}
    void setSelectedGroup(int index) {
        if (index >= 0 && index < 7) { selectedGroup = index; selectionPending=true; }
    }

    void observeSelectedGroup(int index) {
        if(index<0||index>=7)return;
        if(selectionPending){if(index==selectedGroup)selectionPending=false;return;}
        selectedGroup=index;
    }
    boolean takeTargetRequest(){boolean value=targetRequested;targetRequested=false;return value;}

    State state() {
        float throttle = (accelerate ? 1f : 0f) - (reverse ? 1f : 0f);
        if (decelerate && !accelerate && !reverse) throttle = -0.5f;
        float turn = (turnRight ? 1f : 0f) - (turnLeft ? 1f : 0f);
        float strafe = (strafeRight ? 1f : 0f) - (strafeLeft ? 1f : 0f);
        if (strafeKey) {
            strafe = turn;
            turn = 0f;
        }
        long groups = (fire||mouseFire) ? (1L << selectedGroup) : 0L;
        return new State(throttle, strafe, turn, groups, -1,
                ventRequested, systemActivationRequested,shieldToggleRequested,strafeKey);
    }

    State snapshotAndClearTransientRequests() {
        State current = state();
        ventRequested = false;
        systemActivationRequested = false;
        shieldToggleRequested=false;
        return current;
    }

    void reset() { autopilot=false; releaseControls(); }

    void releaseControls() {
        accelerate = reverse = decelerate = turnLeft = turnRight = strafeKey = false;
        strafeLeft = strafeRight = fire = mouseFire = fireFromMouse = false;
        selectedGroup = 0; autofireMask=-1; selectionPending=false; targetRequested=false;
        ventRequested = systemActivationRequested = shieldToggleRequested = systemHeld = false;
    }

    private static void set(InputEventAPI event, String control, java.util.function.Consumer<Boolean> setter) {
        if (down(event, control)) setter.accept(true);
        if (up(event, control)) setter.accept(false);
    }

    private static boolean down(InputEventAPI event, String control) {
        try { return event.isControlDownEvent(control); }
        catch (RuntimeException | LinkageError ignored) { return false; }
    }

    private static boolean up(InputEventAPI event, String control) {
        try { return event.isControlUpEvent(control); }
        catch (RuntimeException | LinkageError ignored) { return false; }
    }

    private static boolean activated(InputEventAPI event, String control) {
        // isControlActivated polls a held binding globally, even on unrelated mouse-motion events.
        // Discrete actions must be edges, otherwise a held RMB repeatedly toggles shield intent.
        return down(event,control);
    }

    record State(float throttle, float strafe, float turn, long weaponGroupMask,
                 int shieldCommand, boolean ventRequested, boolean systemActivationRequested, boolean shieldToggleRequested, boolean turnToCursor) { }
}
