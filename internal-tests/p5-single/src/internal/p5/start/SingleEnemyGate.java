package internal.p5.start;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopConnectionRole;
import coop.net.CoopNetPump;
import coop.seed.CoopSeedSync;
import coop.session.CoopPeerSessionRegistry;
import java.util.Objects;
import java.util.Optional;

/** Test-addon integration input only. Read on the campaign thread. No writes, no spawn and no grant.
 * The caller owns the new-game-only selection ticket, host identity pin, mode, site and journal guards.
 * Never keep a returned view across frames. Match peer id to the current host-side lobby roster.
 */
public final class SingleEnemyGate {
    private SingleEnemyGate() {}
    public record HostView(String campaign, String owner, String guest, CampaignFleetAPI hostFleet,
                           CampaignFleetAPI guestMirror) {}
    public static Optional<HostView> read(SectorAPI sector, String expectedSeed) {
        if (sector == null || sector != Global.getSector() || expectedSeed == null || expectedSeed.isBlank()
                || !expectedSeed.equals(sector.getSeedString())) return waiting("SEED_OR_SECTOR");
        CoopNetPump pump = null;
        for (var script : sector.getTransientScripts()) if (script instanceof CoopNetPump p) {
            if (pump != null) return waiting("MULTIPLE_PUMPS");
            pump = p;
        }
        if (pump == null || !pump.gameplaySessionActiveForBridge()) return waiting("PUMP_NOT_READY");
        var state = pump.sessionStateForBridge();
        var service = pump.netServiceForBridge();
        if (state.role() != CoopConnectionRole.HOST || service.role() != CoopConnectionRole.HOST
                || !service.isConnected() || !state.lobbyReleased()
                || state.sessionId() == null || state.sessionId().isBlank()
                || !expectedSeed.equals(state.seedString())) return waiting("ROOM_OR_SEED");
        var campaign = CoopSeedSync.currentCampaignId();
        var owner = CoopSeedSync.currentLocalPlayerId();
        if (campaign == null || campaign.isBlank() || owner == null || owner.isBlank()
                || !owner.equals(state.localPlayerId())) return waiting("CAMPAIGN_OR_OWNER");
        var peers = state.peerRegistry().snapshot();
        if (peers.size() != 1) return waiting("PEER_COUNT");
        var peer = peers.get(0);
        if (peer.status() != CoopPeerSessionRegistry.Status.CONNECTED || !peer.handshakeValidated()
                || !peer.seedLocked() || !state.sessionId().equals(peer.sessionId())
                || !Objects.equals(state.seedLong(), peer.seedLong()) || !expectedSeed.equals(peer.seedString())
                || owner.equals(peer.playerId())) return waiting("PEER_NOT_READY");
        var host = sector.getPlayerFleet();
        var guest = CoopGuestMirrorHandle.publishedForObservation(peer.playerId());
        if (!free(host))return waiting(host==null?"HOST_MISSING":"HOST_BUSY");
        if (!free(guest))return waiting(guest==null?"MIRROR_MISSING":"MIRROR_BUSY");
        if (host == guest || host.getContainingLocation() == null
                || host.getContainingLocation() != guest.getContainingLocation())return waiting("LOCATION_OR_IDENTITY");
        coop.presence.Flight.log("START","SINGLE_GATE","CHANGE","OK","HOST_GATE_ONLY","","",owner,"");
        return Optional.of(new HostView(campaign, owner, peer.playerId(), host, guest));
    }
    private static Optional<HostView> waiting(String at){
        coop.presence.Flight.log("START","SINGLE_GATE","CHANGE","HOLD",at,"","","","");
        return Optional.empty();
    }
    private static boolean free(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning()
                && !fleet.isInHyperspaceTransition() && fleet.getBattle() == null && !fleet.isStationMode();
    }
}
