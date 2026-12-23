package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.GateCMD;
import coop.compat.CoopNexCommandLedger;
import coop.util.CoopLog;

import java.util.List;
import java.util.Map;

/** Replicates permission to use the gate network after the one original device is integrated. */
public final class JanusGateAccess {
    private static final String INSTALLATION = "janusInstallation";
    private static final String ACCESSED = "janusIntegrated";
    private static final String AWARD = "janusAward";
    private static final String SCANNED = "gateRegistry";
    private static final int GATE_PAGE_SIZE = 64;
    private final SectorAPI sector;
    private CareerTransfers.Effect personalAward;
    private int gatePage;

    JanusGateAccess(SectorAPI sector) { this.sector = sector; }

    void resetOffer() { personalAward = null; gatePage = 0; }

    void writeGuest(String player, CareerTransfers transfers, Map<String, Object> request) {
        String campaign = RoomStoryUnlocks.campaign(sector.getPersistentData());
        if (!campaign.isBlank() && personalAward != null && player.equals(personalAward.player())
                && transfers.localApplied(personalAward) && hasIntegratedDevice(sector)) {
            request.put(INSTALLATION, personalAward.id());
            request.put("janusCampaign", campaign);
        }
        var local = gateIds();
        request.put("gateRegistryRevision", CareerBoard.hash(CoopNexCommandLedger.json(local)));
        request.put("gateRegistryPage", gatePage);
    }

    void snapshot(String player, Map<String, Object> request, Map<String, Object> reply,
                  CareerEntitlements entitlements, boolean currentConnection) {
        var save = sector.getPersistentData();
        String campaign = RoomStoryUnlocks.campaign(save);
        if (campaign.isBlank()) return;
        var facts = CareerBoard.table(save, INSTALLATION);
        if (!facts.containsKey(campaign)) {
            var entitlement = entitlements.completedAward(player, NativeJanusConclusion.JANUS_AWARD);
            if (canPublishNativeAccess(sector) && hasIntegratedDevice(sector)) facts.put(campaign, "native");
            else if (isJanus(entitlement)) {
                if (currentConnection && campaign.equals(request.get("janusCampaign")) && entitlement.id().equals(request.get(INSTALLATION)))
                    facts.put(campaign, entitlement.id());
                else reply.put(AWARD, entitlement.wire());
            }
        }
        if (facts.containsKey(campaign)) {
            grant();
            reply.put(ACCESSED, "true");
        }
        var gates = gateIds();
        String gateRevision = CareerBoard.hash(CoopNexCommandLedger.json(gates));
        // Use the guest's cursor only while both sides agree on the registry revision.
        if (!gates.isEmpty() && !gateRevision.equals(request.get("gateRegistryRevision"))) {
            long rawPage = request.get("gateRegistryPage") instanceof Number number ? number.longValue() : 0;
            int pages = (gates.size() + GATE_PAGE_SIZE - 1) / GATE_PAGE_SIZE;
            int start = (int) (Math.max(0, rawPage) % pages) * GATE_PAGE_SIZE;
            reply.put(SCANNED, gates.subList(start, Math.min(gates.size(), start + GATE_PAGE_SIZE)));
            reply.put("gateRegistryPage", rawPage);
        }
        if (!reply.isEmpty()) reply.put("campaign", campaign);
    }

    void receive(String player, Map<String, Object> reply) {
        String campaign = RoomStoryUnlocks.campaign(sector.getPersistentData());
        if (campaign.isBlank() || !campaign.equals(reply.get("campaign"))) return;
        if ("true".equals(reply.get(ACCESSED))) {
            grant();
            personalAward = null;
        } else if (reply.get(AWARD) instanceof Map<?, ?> row) {
            var effect = CareerTransfers.Effect.parse(CoopNexCommandLedger.map(row));
            if (isJanus(effect) && player.equals(effect.player())) personalAward = effect;
        }
        if (Global.getSector() != sector || !(reply.get(SCANNED) instanceof List<?> ids) || ids.size() > GATE_PAGE_SIZE) return;
        if (reply.get("gateRegistryPage") instanceof Number page && page.longValue() == gatePage)
            gatePage = gatePage == Integer.MAX_VALUE ? 0 : gatePage + 1;
        for (var id : ids) if (id instanceof String gateId && gateId.length() <= 160) {
            var gate = sector.getEntityById(gateId);
            if (!isGate(gate) || !gateId.equals(gate.getId())) continue;
            if (!GateEntityPlugin.isScanned(gate)) {
                gate.getMemoryWithoutUpdate().set(GateEntityPlugin.GATE_SCANNED, true);
                GateEntityPlugin.addGateScanned();
            }
            if (!GateEntityPlugin.getGateData().scanned.contains(gate)) {
                try { GateCMD.notifyScanned(gate); }
                catch (RuntimeException | LinkageError ex) { CoopLog.warn(getClass(), "Could not refresh the original gate display", ex); }
            }
        }
    }

    private List<String> gateIds() {
        Object saved = sector.getPersistentData().get(GateEntityPlugin.GATE_DATA);
        if (!(saved instanceof GateEntityPlugin.GateData gateData)) return List.of();
        return gateData.scanned.stream().filter(JanusGateAccess::isGate).filter(GateEntityPlugin::isScanned)
                .map(SectorEntityToken::getId).filter(id -> id != null && !id.isBlank() && id.length() <= 160)
                .distinct().sorted().toList();
    }

    private void grant() {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null) return;
        if (!memory.getBoolean(GateEntityPlugin.GATES_ACTIVE)) memory.set(GateEntityPlugin.GATES_ACTIVE, true);
        if (!memory.getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES) || memory.getExpire(GateEntityPlugin.PLAYER_CAN_USE_GATES) >= 0f)
            memory.set(GateEntityPlugin.PLAYER_CAN_USE_GATES, true);
    }

    /** The stock temporary Magec flags are personal until the original chapter has ended. */
    public static boolean canPublishNativeAccess(SectorAPI sector) {
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        var memory = sector.getMemoryWithoutUpdate();
        if (!memory.getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES) || memory.getExpire(GateEntityPlugin.PLAYER_CAN_USE_GATES) >= 0f)
            return false;
        if (memory.getBoolean("$gaATG_missionCompleted")) return true;
        return !memory.getBoolean("$gaATG_foundZal") && !(memory.get("$gaATG_ref") instanceof GAAtTheGates);
    }

    private static boolean hasIntegratedDevice(SectorAPI sector) {
        var memory = sector.getMemoryWithoutUpdate();
        var fleet = sector.getPlayerFleet();
        return memory != null && memory.getBoolean(GateEntityPlugin.GATES_ACTIVE)
                && memory.getBoolean(GateEntityPlugin.PLAYER_CAN_USE_GATES) && memory.getExpire(GateEntityPlugin.PLAYER_CAN_USE_GATES) < 0f
                && fleet != null && fleet.getCargo() != null && fleet.getCargo().getQuantity(CargoAPI.CargoItemType.SPECIAL,
                new SpecialItemData(Items.JANUS, null)) == 0f;
    }

    private static boolean isGate(SectorEntityToken gate) {
        return gate != null && gate.getMemoryWithoutUpdate() != null && gate.getCustomPlugin() instanceof GateEntityPlugin
                && !gate.getMemoryWithoutUpdate().getBoolean("$gateExploded");
    }

    private static boolean isJanus(CareerTransfers.Effect effect) {
        return effect != null && "SPECIAL".equals(effect.kind()) && Items.JANUS.equals(effect.item())
                && effect.payload().isEmpty() && effect.quantity() == 1;
    }
}
