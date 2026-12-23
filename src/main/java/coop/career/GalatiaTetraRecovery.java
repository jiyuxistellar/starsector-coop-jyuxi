package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageSpecialInteraction.SalvageSpecialDialogPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.save.CoopGuestSnapshotStore;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** Identifies the authored RC8 graveyard slots and keeps native recovery tied to the room reservation. */
final class GalatiaTetraRecovery {
    static final String RECOVER = "coopGalatiaTetraRecover";
    private static final String PREFIX = "galatia.tetra.";
    private static final Map<Integer, String> SLOTS = Map.of(
            200, "wolf_Assault", 270, "lasher_CS", 300, "kite_Standard", 350, "kite_Standard",
            375, "tarsus_d_Standard", 400, "buffalo2_FS", 450, "hammerhead_Balanced",
            500, "condor_Support", 525, "dram_Light");

    private GalatiaTetraRecovery() { }

    static boolean isKey(String address) {
        return address != null && address.startsWith(PREFIX);
    }

    private static String slot(SectorEntityToken tetra, SectorEntityToken wreck) {
        if (tetra == null || wreck == null || wreck.getOrbitFocus() != tetra
                || !Entities.WRECK.equals(wreck.getCustomEntityType())
                || !(wreck.getCustomPlugin() instanceof DerelictShipEntityPlugin original)
                || original.getData() == null || original.getData().ship == null) return null;
        float radius = wreck.getCircularOrbitRadius();
        int index = (int) radius;
        String expected = SLOTS.get(index);
        return radius == index && expected != null && expected.equals(original.getData().ship.variantId)
                ? PREFIX + index : null;
    }

    static String key(SectorAPI sector, SectorEntityToken wreck) {
        if (wreck == null || !Entities.WRECK.equals(wreck.getCustomEntityType())) return null;
        var galatia = sector.getStarSystem("galatia");
        if (galatia == null || wreck.getContainingLocation() != galatia) return null;
        var address = slot(galatia.getEntityById("tetra"), wreck);
        return address == null || resolve(sector, address) != wreck ? null : address;
    }

    static SectorEntityToken resolve(SectorAPI sector, String address) {
        var galatia = sector.getStarSystem("galatia");
        var tetra = galatia == null ? null : galatia.getEntityById("tetra");
        var entities = tetra == null ? null : galatia.getEntitiesWithTag(Tags.SALVAGEABLE);
        if (entities == null) return null;
        SectorEntityToken found = null;
        for (var entity : entities) if (address.equals(slot(tetra, entity))) {
            if (found != null) return null;
            found = entity;
        }
        return found;
    }

    static List<String> retired(SectorAPI sector) {
        var retired = new ArrayList<String>();
        for (int index : SLOTS.keySet().stream().sorted().toList()) {
            String address = PREFIX + index;
            if ("DONE".equals(SharedWreckSalvage.operation(sector, address).get("state"))) retired.add(address);
        }
        return retired;
    }

    static long recovered(SectorAPI sector) {
        return retired(sector).stream().filter(address -> {
            var record = SharedWreckSalvage.operation(sector, address);
            return record.get("request") instanceof String raw
                    && RECOVER.equals(SharedWreckSalvage.Attempt.read(CoopJson.parseObject(raw)).operation());
        }).count();
    }

    static void retire(SectorAPI sector, String address) {
        var target = resolve(sector, address);
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        if (dialog != null && dialog.getInteractionTarget() == target) return;
        if (target != null && target.isAlive() && !target.isExpired() && !target.hasTag(Tags.FADING_OUT_AND_EXPIRING))
            Misc.fadeAndExpire(target, .1f);
    }

    static boolean available(SectorEntityToken wreck) {
        return data(wreck) != null;
    }

    private static ShipRecoverySpecial.ShipRecoverySpecialData data(SectorEntityToken wreck) {
        var raw = wreck == null ? null : Misc.getSalvageSpecial(wreck);
        return raw instanceof ShipRecoverySpecial.ShipRecoverySpecialData ships && ships.ships.size() == 1 ? ships : null;
    }

    private static String memberId(String address) {
        return "coop_tetra_" + address.substring(PREFIX.length());
    }

    static boolean localRecovered(CampaignFleetAPI fleet, String address) {
        if (!isKey(address) || fleet == null || fleet.getFleetData() == null) return false;
        return fleet.getFleetData().getMembersListCopy().stream().anyMatch(member -> memberId(address).equals(member.getId()));
    }

    static boolean archivedRecovered(SectorAPI sector, String actor, String address) {
        var snapshot = CoopGuestSnapshotStore.latest(actor);
        if (snapshot == null) snapshot = CoopGuestSnapshotStore.archived(sector.getPersistentData(), actor, false);
        return snapshot != null && snapshot.getShips().stream().anyMatch(ship -> memberId(address).equals(ship.getFleetMemberId()));
    }

    static boolean open(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, String address,
                        Consumer<Boolean> finished) {
        return openMember(dialog, scopes, memberId(address), finished);
    }

    static boolean openMember(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, String member,
                              Consumer<Boolean> finished) {
        var ships = data(dialog.getInteractionTarget());
        if (ships == null) return false;
        ships.ships.get(0).fleetMemberId = member;
        var special = new NativeRecovery(finished);
        var plugin = new SalvageSpecialDialogPlugin(dialog.getPlugin(), special, ships, scopes);
        dialog.setPlugin(plugin);
        plugin.init(dialog);
        return true;
    }

    private static final class NativeRecovery extends ShipRecoverySpecial {
        private final Consumer<Boolean> finished;
        private boolean reported;

        NativeRecovery(Consumer<Boolean> finished) { this.finished = finished; }

        @Override public void optionSelected(String text, Object id) {
            super.optionSelected(text, id);
            if (!reported && (!recovered.isEmpty() || isDone())) {
                reported = true;
                finished.accept(!recovered.isEmpty());
            }
        }
    }
}
