package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import coop.fleet.CoopMirrorTags;

import java.util.LinkedHashSet;
import java.util.Set;

/** The native help option is available on the intended caller's copy of its responder. */
public final class CoopDistressAid {
    private static final String AID = "$distressResponse";
    private static final String CALLER = "$coop_distress_caller";
    private static final String USED = "coop.distressAidUsed.v1";

    private CoopDistressAid() {}

    static void bind(CampaignFleetAPI fleet, String player) {
        var memory = fleet.getMemoryWithoutUpdate();
        memory.set(CALLER, player);
        memory.unset(AID);
    }

    static void clear(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        memory.unset(CALLER);
        memory.unset(AID);
    }

    public static String caller(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        return memory == null ? null : memory.getString(CALLER);
    }

    public static void mirror(CampaignFleetAPI fleet, String hostId, String caller, String localPlayer) {
        var memory = fleet == null ? null : fleet.getMemoryWithoutUpdate();
        if (memory == null || !hostId.equals(memory.getString(CoopMirrorTags.NPC_MIRROR_TAG))) return;
        if (caller != null && caller.equals(localPlayer) && !used(false).contains(receipt(caller, hostId))) {
            memory.set(CALLER, caller);
            memory.set(AID, true);
        } else if (memory.contains(CALLER)) {
            clear(fleet);
        }
    }

    /** Native acceptance, refusal and scam handling each clear the response flag. */
    public static void observeOption(SectorEntityToken target, Runnable option) {
        var memory = target instanceof CampaignFleetAPI fleet ? fleet.getMemoryWithoutUpdate() : null;
        String id = memory == null ? null : memory.getString(CoopMirrorTags.NPC_MIRROR_TAG);
        String caller = memory == null ? null : memory.getString(CALLER);
        boolean offered = id != null && caller != null && memory.getBoolean(AID);
        try {
            option.run();
        } finally {
            if (offered && !memory.getBoolean(AID)) used(true).add(receipt(caller, id));
        }
    }

    private static String receipt(String player, String id) {
        return player.length() + ":" + player + id;
    }

    @SuppressWarnings("unchecked")
    private static Set<String> used(boolean create) {
        var sector = Global.getSector();
        var saved = sector == null ? null : sector.getPersistentData();
        if (saved == null) return create ? new LinkedHashSet<>() : Set.of();
        Object value = create ? saved.computeIfAbsent(USED, ignored -> new LinkedHashSet<String>()) : saved.get(USED);
        return value instanceof Set<?> ids ? (Set<String>) ids : create ? new LinkedHashSet<>() : Set.of();
    }
}
