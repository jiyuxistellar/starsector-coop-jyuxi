package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import coop.compat.CoopNexMarketCompat;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.session.CoopPeerSessionRegistry.Status;
import coop.session.CoopSessionState;
import coop.util.CoopLog;

import java.util.Objects;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/** Applies incoming market lines once and relays successful canonical engine mutations. */
final class CoopMarketTransactionReceiver {
    private final CoopMessageTransport service;
    private final CoopSessionState session;
    private final LongSupplier clock;
    private final CoopCampaignMarketRuntime.CampaignPort campaign;
    private final CoopCampaignMarketSession<?> state;
    private final CoopMarketInventory inventory;
    private final CoopMarketPeople people;
    private final CoopStoredShipDetails hulls;
    private final Predicate<String> storageSyncBlocked;
    private final Class<?> logSource;

    CoopMarketTransactionReceiver(CoopMessageTransport service, CoopSessionState session, LongSupplier clock,
            CoopCampaignMarketRuntime.CampaignPort campaign, CoopCampaignMarketSession<?> state,
            CoopMarketInventory inventory, CoopMarketPeople people, CoopStoredShipDetails hulls,
            Predicate<String> storageSyncBlocked, Class<?> logSource) {
        this.service = service;
        this.session = session;
        this.clock = clock;
        this.campaign = campaign;
        this.state = state;
        this.inventory = inventory;
        this.people = people;
        this.hulls = hulls;
        this.storageSyncBlocked = storageSyncBlocked;
        this.logSource = logSource;
    }

    void receive(CoopMessages.Message message) {
        var role = service.role();
        if ((role != CoopConnectionRole.HOST && role != CoopConnectionRole.GUEST) || !campaign.active()) return;
        boolean host = role == CoopConnectionRole.HOST;
        if (host && !rememberLine(message)) {
            CoopLog.warn(logSource, "Coop MARKET_TXN ignored as a duplicate delivery sender=" + message.senderId()
                    + " seq=" + message.seq());
            return;
        }
        var payload = CoopMessages.payload(message);
        String submarket = payload.requiredString("submarketId");
        String wireMarket = payload.requiredString("marketId");
        String localMarket = state.ids().toLocal(wireMarket);
        if (!inventory.isSharedSubmarket(submarket)) {
            if (host) CoopLog.warn(logSource, "Coop MARKET_TXN refused: submarket=" + submarket
                    + " at market=" + localMarket + " is not a shared inventory");
            return;
        }
        if (!host && (isStorage(submarket) && storageSyncBlocked.test(localMarket) || !rememberLine(message))) return;

        var kind = CoopMarketSync.ItemKind.valueOf(payload.requiredString("kind"));
        int qty = Math.toIntExact(payload.requiredLong("qty"));
        String item = payload.requiredString("itemId");
        String detail = payload.requiredString("detail");
        boolean hire = CoopPersonDetail.roleOf(kind) != null;
        String actor = "";
        if (host) {
            actor = payload.requiredString("actingPlayerId");
            if (Submarkets.GENERIC_MILITARY.equals(submarket)
                    && !permitsMilitary(message.senderId(), actor, localMarket, submarket, kind, item, qty, detail)) return;
            if (hire && !Submarkets.SUBMARKET_OPEN.equals(submarket)) {
                CoopLog.warn(logSource, "Coop MARKET_TXN refused: a " + kind + " hire can only happen at "
                        + Submarkets.SUBMARKET_OPEN + ", not submarket=" + submarket + " at market=" + localMarket);
                return;
            }
        }
        float price = payload.requiredFloat("unitPrice");
        var line = new CoopMarketSync.Transaction(localMarket, submarket, kind, item, qty, price, detail);
        if (host && !prepareCanonicalInventory(line)) return;
        if (!applyNative(line, hire)) return;
        state.sync().applyTransaction(line);
        if (host) {
            if (!isStorage(submarket)) campaign.trade(actor, localMarket, (long) (line.qty() * line.unitPrice()));
            relay(message.senderId(), wireMarket, line, actor);
        }
    }

    private boolean rememberLine(CoopMessages.Message message) {
        // The first arrival owns the additive mutation for this session and sender sequence.
        return state.recordApplied(message.senderId(), message.seq());
    }

    static boolean authenticatedActor(CoopSessionState session, String player) {
        if (player == null || player.isBlank()) return false;
        return session.peerRegistry().find(player).map(peer -> peer.handshakeValidated() && peer.seedLocked()
                && peer.status() != Status.DISCONNECTED && Objects.equals(session.sessionId(), peer.sessionId())).orElse(false);
    }

    private boolean permitsMilitary(String sender, String actor, String marketId, String submarket,
            CoopMarketSync.ItemKind kind, String item, int qty, String detail) {
        try {
            if (!authenticatedActor(session, sender) || !sender.equals(actor)) return false;
            var market = inventory.findMarket(marketId);
            var access = CoopMilitaryMarketAccess.forActor(Global.getSector(), market == null ? null : market.getSubmarket(submarket), sender);
            if (access != null && access.permits(kind, item, qty, detail, session.localPlayerId(), inventory, hulls)) return true;
            CoopLog.warn(logSource, "Coop military transaction refused for " + sender + " at " + marketId);
        } catch (RuntimeException | LinkageError invalid) {
            CoopLog.warn(logSource, "Could not validate military market transaction at " + marketId, invalid);
        }
        return false;
    }

    private boolean prepareCanonicalInventory(CoopMarketSync.Transaction line) {
        var market = inventory.findMarket(line.marketId());
        if (market == null) {
            CoopLog.warn(logSource, "Coop MARKET_TXN dropped: no host-side market for id=" + line.marketId()
                    + " submarket=" + line.submarketId() + " " + line.kind() + ":" + line.itemId()
                    + " qty=" + line.qty() + (line.detail().isEmpty() ? "" : " (carrying a ship detail)") + "; the line is lost");
            return false;
        }
        // A stored item may arrive before the separately polled locker unlock.
        if (isStorage(line.submarketId()) && !CoopNexMarketCompat.freeStorage(market)
                && CoopStorageUnlock.unlock(Global.getSector(), market)) {
            CoopLog.info(logSource, "Coop storage unlocked at market=" + line.marketId()
                    + " by a guest transaction arriving before the STORAGE_UNLOCK poll");
        }
        return true;
    }

    private boolean applyNative(CoopMarketSync.Transaction line, boolean hire) {
        if (hire) {
            return Submarkets.SUBMARKET_OPEN.equals(line.submarketId()) && people.applyHireToEngine(line.marketId(), line.itemId());
        }
        return inventory.applyItemDeltaToEngine(line.marketId(), line.submarketId(), line.kind(), line.itemId(), line.qty(), line.detail());
    }

    private void relay(String origin, String wireMarket, CoopMarketSync.Transaction line, String actor) {
        var relay = CoopMessages.marketTxn(session.sessionId(), service.nextSeq(), clock.getAsLong(),
                wireMarket, line.submarketId(), line.kind().name(), line.itemId(), line.qty(), line.unitPrice(), actor, line.detail());
        for (var peer : session.peerRegistry().snapshot()) {
            if (peer.status() == Status.CONNECTED && peer.handshakeValidated() && peer.seedLocked()
                    && !peer.playerId().equals(origin)) service.sendToPeerIfConnected(peer.playerId(), relay);
        }
        CoopLog.info(logSource, "Coop applied MARKET_TXN market=" + line.marketId()
                + " submarket=" + line.submarketId() + " " + line.kind() + ":" + line.itemId() + " qty=" + line.qty());
    }

    private static boolean isStorage(String submarket) {
        return Submarkets.SUBMARKET_STORAGE.equals(submarket);
    }
}
