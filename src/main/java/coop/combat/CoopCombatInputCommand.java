package coop.combat;

import coop.campaign.CoopDelimited;

import java.util.List;
import java.util.Objects;

/**
 * Versioned guest-to-authority pilot intent for one controlled ship.
 *
 * <p>This is an input intent, not a claim about what the ship actually did. The authority must
 * validate sender identity, the host-issued per-peer session lease, battle identity, and explicit
 * entity ownership before applying it to the local CombatEngine. Clients never mutate health,
 * transforms, hits, or battle results from this payload.
 */
public record CoopCombatInputCommand(String sessionId, String battleId, String playerId,
                                     String peerSessionId,
                                     long inputSequence, long clientSimulationMillis,
                                     String controlledEntityId, float throttle, float strafe, float turn,
                                     long weaponGroupMask, int shieldCommand,
                                     boolean ventRequested, boolean systemActivationRequested,
                                     String targetEntityId, boolean hasAim, float aimX, float aimY, String deployedMembers, boolean turnToCursor, boolean autopilot, long autofireGroupMask, int selectedWeaponGroup) {
    public static final int VERSION = 7;
    public static final int MAX_BODY_CHARS = 4 * 1024;
    private static final String HEADER = "I";
    // Reserved non-ship identity carried in the existing V7 envelope. It may convey deployment
    // and relinquish piloting, never movement, aim or a weapon/system action for a real hull.
    public static String deploymentIdentity(String player){return new CoopBattleEntityId(player,"deployment-manifest").wireKey();}
    public boolean deploymentOnly(){
        return deploymentIdentity(playerId).equals(controlledEntityId)&&autopilot
            &&throttle==0&&strafe==0&&turn==0&&weaponGroupMask==0&&shieldCommand==-1
            &&!ventRequested&&!systemActivationRequested&&targetEntityId.isEmpty()&&!hasAim
            &&!turnToCursor&&autofireGroupMask==-1&&selectedWeaponGroup==-1;
    }

    /** V6 callers do not change native automatic-fire selections. */
    public CoopCombatInputCommand(String sessionId,String battleId,String playerId,String peerSessionId,
            long inputSequence,long clientSimulationMillis,String controlledEntityId,float throttle,float strafe,float turn,
            long weaponGroupMask,int shieldCommand,boolean ventRequested,boolean systemActivationRequested,
            String targetEntityId,boolean hasAim,float aimX,float aimY,String deployedMembers,boolean turnToCursor,boolean autopilot) {
        this(sessionId,battleId,playerId,peerSessionId,inputSequence,clientSimulationMillis,controlledEntityId,throttle,strafe,turn,
            weaponGroupMask,shieldCommand,ventRequested,systemActivationRequested,targetEntityId,hasAim,aimX,aimY,deployedMembers,turnToCursor,autopilot,-1,-1);
    }
    public CoopCombatInputCommand withWeaponControl(long automatic,int selected) {
        return new CoopCombatInputCommand(sessionId,battleId,playerId,peerSessionId,inputSequence,clientSimulationMillis,controlledEntityId,
            throttle,strafe,turn,weaponGroupMask,shieldCommand,ventRequested,systemActivationRequested,targetEntityId,hasAim,aimX,aimY,
            deployedMembers,turnToCursor,autopilot,automatic,selected);
    }
    /** V5 source compatibility. */
    public CoopCombatInputCommand(String sessionId,String battleId,String playerId,String peerSessionId,
            long inputSequence,long clientSimulationMillis,String controlledEntityId,float throttle,float strafe,float turn,
            long weaponGroupMask,int shieldCommand,boolean ventRequested,boolean systemActivationRequested,
            String targetEntityId,boolean hasAim,float aimX,float aimY,String deployedMembers,boolean turnToCursor) {
        this(sessionId,battleId,playerId,peerSessionId,inputSequence,clientSimulationMillis,controlledEntityId,throttle,strafe,turn,
            weaponGroupMask,shieldCommand,ventRequested,systemActivationRequested,targetEntityId,hasAim,aimX,aimY,deployedMembers,turnToCursor,false);
    }
    public CoopCombatInputCommand withAutopilot(boolean enabled){return new CoopCombatInputCommand(sessionId,battleId,playerId,peerSessionId,inputSequence,clientSimulationMillis,controlledEntityId,throttle,strafe,turn,weaponGroupMask,shieldCommand,ventRequested,systemActivationRequested,targetEntityId,hasAim,aimX,aimY,deployedMembers,turnToCursor,enabled,autofireGroupMask,selectedWeaponGroup);}
    public CoopCombatInputCommand {
        if(autofireGroupMask< -1||autofireGroupMask>127||selectedWeaponGroup< -1||selectedWeaponGroup>6)
            throw new IllegalArgumentException("invalid weapon control selection");
        deployedMembers=deployedMembers==null?"":deployedMembers;
        if(deployedMembers.length()>512 || CoopCombatStringListCodec.unpack(deployedMembers).size()>12)
            throw new IllegalArgumentException("deployment page too large");
        sessionId = requireText(sessionId, "sessionId");
        battleId = requireText(battleId, "battleId");
        playerId = requireText(playerId, "playerId");
        peerSessionId = requireText(peerSessionId, "peerSessionId");
        controlledEntityId = requireText(controlledEntityId, "controlledEntityId");
        targetEntityId = targetEntityId == null ? "" : targetEntityId.trim();
        if (inputSequence < 0) throw new IllegalArgumentException("inputSequence must be non-negative");
        if (clientSimulationMillis < 0) throw new IllegalArgumentException("clientSimulationMillis must be non-negative");
        if (!Float.isFinite(aimX) || !Float.isFinite(aimY) || Math.abs(aimX)>1_000_000f || Math.abs(aimY)>1_000_000f)
            throw new IllegalArgumentException("invalid aim coordinate");
        throttle = axis(throttle, "throttle");
        strafe = axis(strafe, "strafe");
        turn = axis(turn, "turn");
        if (shieldCommand < -1 || shieldCommand > 1) {
            throw new IllegalArgumentException("shieldCommand must be -1 (unchanged), 0 (off), or 1 (on)");
        }
    }

    /** V4 source compatibility: callers without the cursor-steering flag keep manual turning. */
    public CoopCombatInputCommand(String sessionId,String battleId,String playerId,String peerSessionId,
            long inputSequence,long clientSimulationMillis,String controlledEntityId,float throttle,float strafe,float turn,
            long weaponGroupMask,int shieldCommand,boolean ventRequested,boolean systemActivationRequested,
            String targetEntityId,boolean hasAim,float aimX,float aimY,String deployedMembers) {
        this(sessionId,battleId,playerId,peerSessionId,inputSequence,clientSimulationMillis,controlledEntityId,
            throttle,strafe,turn,weaponGroupMask,shieldCommand,ventRequested,systemActivationRequested,targetEntityId,
            hasAim,aimX,aimY,deployedMembers,false);
    }
    public CoopCombatInputCommand withTurnToCursor(boolean enabled) {
        return new CoopCombatInputCommand(sessionId,battleId,playerId,peerSessionId,inputSequence,clientSimulationMillis,
            controlledEntityId,throttle,strafe,turn,weaponGroupMask,shieldCommand,ventRequested,systemActivationRequested,
            targetEntityId,hasAim,aimX,aimY,deployedMembers,enabled,autopilot,autofireGroupMask,selectedWeaponGroup);
    }

    public CoopCombatInputCommand(String sessionId,String battleId,String playerId,String peerSessionId,
            long inputSequence,long clientSimulationMillis,String controlledEntityId,float throttle,float strafe,float turn,
            long weaponGroupMask,int shieldCommand,boolean ventRequested,boolean systemActivationRequested,
            String targetEntityId,boolean hasAim,float aimX,float aimY) {
        this(sessionId,battleId,playerId,peerSessionId,inputSequence,clientSimulationMillis,controlledEntityId,
            throttle,strafe,turn,weaponGroupMask,shieldCommand,ventRequested,systemActivationRequested,targetEntityId,
            hasAim,aimX,aimY,"");
    }
    public CoopCombatInputCommand withDeployment(java.util.List<String> ids) {
        return new CoopCombatInputCommand(sessionId,battleId,playerId,peerSessionId,inputSequence,clientSimulationMillis,
            controlledEntityId,throttle,strafe,turn,weaponGroupMask,shieldCommand,ventRequested,systemActivationRequested,
            targetEntityId,hasAim,aimX,aimY,CoopCombatStringListCodec.pack(ids),turnToCursor,autopilot,autofireGroupMask,selectedWeaponGroup);
    }

    /** V2 callers have no cursor; the authority uses a finite forward-facing fallback. */
    public CoopCombatInputCommand(String sessionId, String battleId, String playerId,
            String peerSessionId, long inputSequence, long clientSimulationMillis,
            String controlledEntityId, float throttle, float strafe, float turn,
            long weaponGroupMask, int shieldCommand, boolean ventRequested,
            boolean systemActivationRequested, String targetEntityId) {
        this(sessionId,battleId,playerId,peerSessionId,inputSequence,clientSimulationMillis,
                controlledEntityId,throttle,strafe,turn,weaponGroupMask,shieldCommand,
                ventRequested,systemActivationRequested,targetEntityId,false,0f,0f);
    }
    public CoopCombatInputCommand withAim(org.lwjgl.util.vector.Vector2f aim) {
        if (aim == null || !Float.isFinite(aim.x) || !Float.isFinite(aim.y)
                || Math.abs(aim.x)>1_000_000f || Math.abs(aim.y)>1_000_000f) return this;
        return new CoopCombatInputCommand(sessionId,battleId,playerId,peerSessionId,inputSequence,
                clientSimulationMillis,controlledEntityId,throttle,strafe,turn,weaponGroupMask,
                shieldCommand,ventRequested,systemActivationRequested,targetEntityId,true,aim.x,aim.y,deployedMembers,turnToCursor,autopilot,autofireGroupMask,selectedWeaponGroup);
    }

    /** Source-compatible constructor for older headless call sites; live network code must pass its lease explicitly. */
    public CoopCombatInputCommand(String sessionId, String battleId, String playerId,
                                  long inputSequence, long clientSimulationMillis,
                                  String controlledEntityId, float throttle, float strafe, float turn,
                                  long weaponGroupMask, int shieldCommand,
                                  boolean ventRequested, boolean systemActivationRequested,
                                  String targetEntityId) {
        this(sessionId, battleId, playerId, sessionId + ":legacy-" + playerId,
                inputSequence, clientSimulationMillis, controlledEntityId, throttle, strafe, turn,
                weaponGroupMask, shieldCommand, ventRequested, systemActivationRequested, targetEntityId);
    }

    /** Compact body; the outer sender token is still the transport authentication source. */
    public String encodeBody() {
        String body = HEADER + '|' + VERSION
                + '|' + CoopDelimited.field(sessionId)
                + '|' + CoopDelimited.field(battleId)
                + '|' + CoopDelimited.field(playerId)
                + '|' + CoopDelimited.field(peerSessionId)
                + '|' + inputSequence
                + '|' + clientSimulationMillis
                + '|' + CoopDelimited.field(controlledEntityId)
                + '|' + throttle
                + '|' + strafe
                + '|' + turn
                + '|' + weaponGroupMask
                + '|' + shieldCommand
                + '|' + (ventRequested ? '1' : '0')
                + '|' + (systemActivationRequested ? '1' : '0')
                + '|' + CoopDelimited.field(targetEntityId)
                + '|' + (hasAim ? '1' : '0') + '|' + aimX + '|' + aimY + '|' + CoopDelimited.field(deployedMembers) + '|' + (turnToCursor ? '1' : '0') + '|' + (autopilot ? '1' : '0') + '|' + autofireGroupMask + '|' + selectedWeaponGroup;
        if (body.length() > MAX_BODY_CHARS) throw new IllegalArgumentException("combat input body exceeds " + MAX_BODY_CHARS + " chars");
        return body;
    }

    public static CoopCombatInputCommand decodeBody(String body) {
        Objects.requireNonNull(body, "body");
        if (body.length() > MAX_BODY_CHARS) throw new IllegalArgumentException("combat input body exceeds " + MAX_BODY_CHARS + " chars");
        List<String> fields = CoopDelimited.split(body);
        if ((fields.size() != 17 && fields.size() != 20 && fields.size()!=21 && fields.size()!=22 && fields.size()!=23 && fields.size()!=25) || !HEADER.equals(fields.get(0))) throw new IllegalArgumentException("invalid combat input body");
        int version = parseInt(fields.get(1), "version");
        if ((version < 2 || version > VERSION) || fields.size() != (version == 2 ? 17 : version==3 ? 20 : version==4 ? 21 : version==5 ? 22 : version==6 ? 23 : 25)) throw new IllegalArgumentException("unsupported combat input version: " + version);
        return new CoopCombatInputCommand(
                fields.get(2), fields.get(3), fields.get(4), fields.get(5),
                parseLong(fields.get(6), "inputSequence"), parseLong(fields.get(7), "clientSimulationMillis"),
                fields.get(8), parseFloat(fields.get(9), "throttle"), parseFloat(fields.get(10), "strafe"),
                parseFloat(fields.get(11), "turn"), parseLong(fields.get(12), "weaponGroupMask"),
                parseInt(fields.get(13), "shieldCommand"), parseBoolean(fields.get(14), "ventRequested"),
                parseBoolean(fields.get(15), "systemActivationRequested"), fields.get(16), version >= 3 && parseBoolean(fields.get(17), "hasAim"),
                version >= 3 ? parseFloat(fields.get(18), "aimX") : 0f,
                version >= 3 ? parseFloat(fields.get(19), "aimY") : 0f, version>=4 ? fields.get(20) : "", version>=5 && parseBoolean(fields.get(21),"turnToCursor"), version>=6 && parseBoolean(fields.get(22),"autopilot"),version>=7?parseLong(fields.get(23),"autofireGroupMask"):-1,version>=7?parseInt(fields.get(24),"selectedWeaponGroup"):-1);
    }

    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name);
        String text = value.trim();
        if (text.isEmpty()) throw new IllegalArgumentException(name + " must not be blank");
        return text;
    }
    private static float axis(float value, String name) {
        if (!Float.isFinite(value)) throw new IllegalArgumentException(name + " must be finite");
        return Math.max(-1f, Math.min(1f, value));
    }
    private static int parseInt(String raw, String name) {
        try { return Integer.parseInt(raw.trim()); } catch (RuntimeException ex) { throw new IllegalArgumentException("invalid " + name, ex); }
    }
    private static long parseLong(String raw, String name) {
        try { return Long.parseLong(raw.trim()); } catch (RuntimeException ex) { throw new IllegalArgumentException("invalid " + name, ex); }
    }
    private static float parseFloat(String raw, String name) {
        try { return Float.parseFloat(raw.trim()); } catch (RuntimeException ex) { throw new IllegalArgumentException("invalid " + name, ex); }
    }
    private static boolean parseBoolean(String raw, String name) {
        if ("1".equals(raw)) return true;
        if ("0".equals(raw)) return false;
        throw new IllegalArgumentException("invalid " + name);
    }
}
