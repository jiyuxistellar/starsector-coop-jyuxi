package coop.fleet;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Live handles for the partner's player-mirror fleets (Phase 27 M3).
 *
 * <p>Most V1 consumers intentionally ask for {@link #current()}, i.e. the primary remote player's
 * mirror. The multi-player path also needs {@link #current(String)} and {@link #allCurrent()} so a
 * second mirror can never overwrite the first player's identity in an unrelated subsystem. The
 * primary is stable in join order while alive and rolls over only when that player leaves or the
 * handle becomes invalid.
 *
 * <p>Campaign-thread only; mirrors are created, advanced, and disposed by the pump on that thread.
 */
public final class CoopGuestMirrorHandle {

    private static CampaignFleetAPI legacyMirror;
    private static String primaryPlayerId;
    private static final LinkedHashMap<String, CampaignFleetAPI> playerMirrors = new LinkedHashMap<>();
    private static final Map<CampaignFleetAPI, Map<String, String>> sourceIds = new java.util.WeakHashMap<>();

    private CoopGuestMirrorHandle() {
    }

    /** Legacy handle used by the single-player path and by the occasional low-frequency re-resolve. */
    public static void publish(CampaignFleetAPI fleet) {
        legacyMirror = fleet;
    }

    /** Publishes the mirror under its authenticated owner id; the first live owner remains primary. */
    public static void publish(String playerId, CampaignFleetAPI fleet) {
        if (playerId == null || playerId.trim().isEmpty() || fleet == null) {
            publish(fleet);
            return;
        }
        String id = playerId.trim();
        playerMirrors.put(id, fleet);
        if(coop.presence.Flight.on()) coop.presence.Flight.log("BATTLE","MIRROR_OWNER","CHANGE","INFO","PUBLISHED","","",id,"","fleet",coop.presence.Flight.ref(fleet));
        if (primaryPlayerId == null || !isInWorld(playerMirrors.get(primaryPlayerId))) {
            primaryPlayerId = id;
        }
    }

    /** The roster builder updates this same engine-to-owner map when the live mirror is rebuilt. */
    public static void publish(String playerId, CampaignFleetAPI fleet, Map<String, String> rosterIds) {
        publish(playerId, fleet);
        sourceIds.put(fleet, rosterIds);
        if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","MIRROR_ROSTER","CHANGE","INFO","MAP_ATTACHED","","",playerId,"","fleet",coop.presence.Flight.ref(fleet),"map",coop.presence.Flight.ref(rosterIds));
    }

    /** Settlement must never use the legacy “engine id is the original id” fallback.
     * A single source hull also cannot be represented by two different engine members. */
    public static boolean confirmsSource(String owner, CampaignFleetAPI fleet, String engine, String original) {
        if (fleet == null || playerMirrors.get(owner) != fleet || engine == null || engine.isBlank()
                || original == null || original.isBlank()) return mirrorEvidence(owner,fleet,engine,original,"PLAYER_OR_ID",false);
        var roster = sourceIds.get(fleet);
        if (roster == null || !original.equals(roster.get(engine))) return mirrorEvidence(owner,fleet,engine,original,"ORIGINAL_MISMATCH",false);
        for (var entry : roster.entrySet())
            if (!engine.equals(entry.getKey()) && original.equals(entry.getValue())) return mirrorEvidence(owner,fleet,engine,original,"DUPLICATE_SOURCE",false);
        for (var entry : playerMirrors.entrySet())
            if (!owner.equals(entry.getKey()) && entry.getValue() == fleet) return mirrorEvidence(owner,fleet,engine,original,"MULTIPLE_OWNERS",false);
        return mirrorEvidence(owner,fleet,engine,original,"CONFIRMED",true);
    }

    public static String sourceMemberId(CampaignFleetAPI fleet, String localMemberId) {
        if (localMemberId == null) return null;
        var roster = sourceIds.get(fleet);
        return roster == null ? localMemberId : roster.get(localMemberId);
    }

    /** Observation only. Neither resolve a fallback mirror nor evict a published one. */
    public static CampaignFleetAPI publishedForObservation(String owner) {
        return playerMirrors.get(owner);
    }

    /** Read-only identity check, without discovery or eviction. */
    public static String bindingStatus(String owner, CampaignFleetAPI source){
        var current=playerMirrors.get(owner);
        return current==null?"UNPUBLISHED":current!=source?"OTHER_FLEET":"BOUND";
    }

    private static boolean mirrorEvidence(String owner,CampaignFleetAPI fleet,String engine,String original,String reason,boolean valid){
        if(coop.presence.Flight.on()) coop.presence.Flight.log("BATTLE","MIRROR_UNIQUE","CHANGE",valid?"OK":"HOLD",reason,"","",owner,original,"fleet",coop.presence.Flight.ref(fleet),"engine",coop.presence.Flight.hash("engine",engine),"actual",valid);
        return valid;
    }

    private static void noteClear(String owner){
        coop.presence.Flight.log("BATTLE","MIRROR_RELEASE","WRITE","INFO","UNPUBLISH","","",owner,"");
        try{coop.util.CoopLog.info(CoopGuestMirrorHandle.class,"Coop CR unpublish owner="
                +coop.handshake.CoopChecksum.sha256Text(coop.compat.CoopNexCommandLedger.json(owner)).substring(0,12));}
        catch(RuntimeException|LinkageError ignored){}
    }

    public static void clear() {
        for(String owner:playerMirrors.keySet())noteClear(owner);
        legacyMirror = null;
        primaryPlayerId = null;
        playerMirrors.clear();
        sourceIds.clear();
    }

    /** Legacy identity-only clear; an NPC mirror cannot clear a player handle unless it is that exact object. */
    public static void clearIfSame(CampaignFleetAPI fleet) {
        if (fleet == null) {
            return;
        }
        if (legacyMirror == fleet) {
            legacyMirror = null;
        }
        List<String> remove = new ArrayList<>();
        for (Map.Entry<String, CampaignFleetAPI> entry : playerMirrors.entrySet()) {
            if (entry.getValue() == fleet) {
                remove.add(entry.getKey());
            }
        }
        for (String id : remove) {
            noteClear(id);
            playerMirrors.remove(id);
            if (id.equals(primaryPlayerId)) {
                primaryPlayerId = null;
            }
        }
        choosePrimaryIfNeeded();
    }

    /** Clears one player's keyed handle without disturbing any other player's mirror. */
    public static void clearIfSame(String playerId, CampaignFleetAPI fleet) {
        if (playerId == null || playerId.trim().isEmpty() || fleet == null) {
            clearIfSame(fleet);
            return;
        }
        String id = playerId.trim();
        if (playerMirrors.get(id) == fleet) {
            noteClear(id);
            playerMirrors.remove(id);
            if (id.equals(primaryPlayerId)) {
                primaryPlayerId = null;
            }
        }
        if (legacyMirror == fleet) {
            legacyMirror = null;
        }
        choosePrimaryIfNeeded();
    }

    /** The primary remote player's live mirror, or null. Constant-time in the normal path. */
    public static CampaignFleetAPI current() {
        choosePrimaryIfNeeded();
        if (primaryPlayerId != null) {
            CampaignFleetAPI fleet = playerMirrors.get(primaryPlayerId);
            if (isInWorld(fleet)) {
                return fleet;
            }
        }
        if (!isInWorld(legacyMirror)) {
            legacyMirror = null;
        }
        return legacyMirror;
    }

    /** The live mirror belonging to exactly {@code playerId}; never falls back to another player's fleet. */
    public static CampaignFleetAPI current(String playerId) {
        if (playerId == null) {
            return null;
        }
        CampaignFleetAPI fleet = playerMirrors.get(playerId);
        if (!isInWorld(fleet)) {
            if (fleet != null && playerMirrors.get(playerId) == fleet) {
                CampaignFleetAPI removed = playerMirrors.remove(playerId);
                if (coop.presence.Flight.on()) coop.presence.Flight.log("BATTLE","MIRROR_EXPIRE_ONE","WRITE","INFO",
                        removed == null ? "EMPTY_RETURN" : "REMOVED","","",playerId,"","removed",removed != null,"fleet",coop.presence.Flight.ref(removed));
                if (playerId.equals(primaryPlayerId)) {
                    primaryPlayerId = null;
                }
                choosePrimaryIfNeeded();
            }
            return null;
        }
        return fleet;
    }

    /** Campaign-thread visit without allocating a per-frame snapshot. Visitors do not change the registry. */
    static void visitLiveFleets(java.util.function.Consumer<CampaignFleetAPI> visitor) {
        boolean any = false;
        for (CampaignFleetAPI fleet : playerMirrors.values()) {
            if (isInWorld(fleet)) {
                visitor.accept(fleet);
                any = true;
            }
        }
        if (!any && isInWorld(legacyMirror)) visitor.accept(legacyMirror);
    }

    /** Immutable live snapshot for consumers that need to walk every accepted remote player. */
    public static Map<String, CampaignFleetAPI> allCurrent() {
        List<String> stale = new ArrayList<>();
        LinkedHashMap<String, CampaignFleetAPI> live = new LinkedHashMap<>();
        for (Map.Entry<String, CampaignFleetAPI> entry : playerMirrors.entrySet()) {
            if (isInWorld(entry.getValue())) {
                live.put(entry.getKey(), entry.getValue());
            } else {
                stale.add(entry.getKey());
            }
        }
        for (String id : stale) {
            CampaignFleetAPI removed = playerMirrors.remove(id);
            if (coop.presence.Flight.on()) coop.presence.Flight.log("BATTLE","MIRROR_EXPIRE_BATCH","WRITE","INFO",
                    removed == null ? "EMPTY_RETURN" : "REMOVED","","",id,"","removed",removed != null,"fleet",coop.presence.Flight.ref(removed));
            if (id.equals(primaryPlayerId)) {
                primaryPlayerId = null;
            }
        }
        choosePrimaryIfNeeded();
        return Collections.unmodifiableMap(live);
    }

    /**
     * Authoritative re-resolve: one sector scan, whose result becomes the legacy/primary handle when
     * no keyed player handle is available. Multi-player consumers should use {@link #current(String)}.
     */
    public static CampaignFleetAPI reresolve(SectorAPI sector) {
        CampaignFleetAPI found = scan(sector);
        if (primaryPlayerId == null || !isInWorld(playerMirrors.get(primaryPlayerId))) {
            legacyMirror = found;
        }
        return current();
    }

    /** The Phase 8 player mirror, identified by its {@code $coopMirrorFleet} memory flag. */
    static CampaignFleetAPI scan(SectorAPI sector) {
        if (sector == null) {
            return null;
        }
        List<LocationAPI> locations = CoopLocations.all(sector);
        for (int i = 0; i < locations.size(); i++) {
            LocationAPI location = locations.get(i);
            if (location == null) {
                continue;
            }
            List<CampaignFleetAPI> fleets = location.getFleets();
            if (fleets == null) {
                continue;
            }
            for (int f = 0; f < fleets.size(); f++) {
                CampaignFleetAPI fleet = fleets.get(f);
                if (fleet == null) {
                    continue;
                }
                MemoryAPI memory = fleet.getMemoryWithoutUpdate();
                if (memory != null && memory.getBoolean(CoopNpcFleetReplicator.PLAYER_MIRROR_TAG)) {
                    return fleet;
                }
            }
        }
        return null;
    }

    private static void choosePrimaryIfNeeded() {
        if (primaryPlayerId != null && isInWorld(playerMirrors.get(primaryPlayerId))) {
            return;
        }
        primaryPlayerId = null;
        for (Map.Entry<String, CampaignFleetAPI> entry : playerMirrors.entrySet()) {
            if (isInWorld(entry.getValue())) {
                primaryPlayerId = entry.getKey();
                return;
            }
        }
    }

    private static boolean isInWorld(CampaignFleetAPI fleet) {
        if (fleet == null) {
            return false;
        }
        try {
            if (!fleet.isAlive()) {
                return false;
            }
            LocationAPI location = fleet.getContainingLocation();
            return location != null;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }
}
