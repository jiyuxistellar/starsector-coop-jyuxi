package coop.net;

import coop.util.CoopLog;

import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** Owns the campaign FIFO and the two priority lanes available during a native battle. */
final class CoopInboundSchedule {
    private static final int CONNECTION_CONTROL = 0;
    private static final int BATTLE_WORK = 1;
    private static final int COMBAT_DISPATCH_LIMIT = 48;
    private static final int COMBAT_POLL_LIMIT = 64;
    private static final int CAMPAIGN_DEFERRAL_LIMIT = 8192;

    record CombatDrain(int dispatched, int scannedDeferred, int polled, int deferred) { }

    private final CoopNetService transport;
    private final Consumer<CoopNetService.Inbound> dispatch;
    private final UnaryOperator<CoopNetService.Inbound> freezeReceipt;
    private final CoopReconnectInbox<CoopNetService.Inbound> deferredInbound = new CoopReconnectInbox<>(2);
    private boolean combatDeferredOverflowWarned;

    CoopInboundSchedule(CoopNetService transport, Consumer<CoopNetService.Inbound> dispatch,
            UnaryOperator<CoopNetService.Inbound> freezeReceipt) {
        this.transport = transport;
        this.dispatch = dispatch;
        this.freezeReceipt = freezeReceipt;
    }

    void drainTerminalRejectsBeforeDrop() {
        CoopNetService.Inbound entry;
        while ((entry = transport.pollInboundEntry()) != null) {
            if (CoopMessageRoutingPolicy.isTerminalRejectType(entry.message().type())) {
                dispatch.accept(entry);
            } else {
                defer(entry);
            }
        }
    }

    void drainCampaign() {
        // A resume encountered during dispatch can prepend traffic to this same FIFO.
        while (true) {
            var deferred = deferredInbound.poll();
            if (deferred != null) {
                dispatch.accept(deferred);
                continue;
            }
            var entry = transport.pollInboundEntry();
            if (entry == null) return;
            dispatch.accept(freezeReceipt.apply(entry));
        }
    }

    CombatDrain drainCombat() {
        int dispatched = 0;
        int scannedDeferred = 0;
        // Alternate transport and deferred control within the same dispatch budget.
        while (dispatched < COMBAT_DISPATCH_LIMIT) {
            boolean hadDeferred = dispatchDeferred(CONNECTION_CONTROL);
            if (hadDeferred) {
                dispatched++;
                scannedDeferred++;
            }
            if (dispatched == COMBAT_DISPATCH_LIMIT) break;
            var entry = transport.pollReconnectControlInboundEntry();
            if (entry != null) {
                dispatch.accept(entry);
                dispatched++;
            } else if (!hadDeferred) {
                break;
            }
        }
        while (dispatched < COMBAT_DISPATCH_LIMIT && dispatchDeferred(BATTLE_WORK)) {
            dispatched++;
            scannedDeferred++;
        }
        int polled = 0;
        while (dispatched < COMBAT_DISPATCH_LIMIT && polled < COMBAT_POLL_LIMIT
                && deferredInbound.size() < CAMPAIGN_DEFERRAL_LIMIT) {
            var entry = transport.pollInboundEntry();
            if (entry == null) break;
            polled++;
            if (CoopMessageRoutingPolicy.isCombatInboundType(entry.message().type())) {
                dispatch.accept(entry);
                dispatched++;
            } else {
                defer(entry);
            }
        }
        noteCapacity();
        return new CombatDrain(dispatched, scannedDeferred, polled, deferredInbound.size());
    }

    void prepend(CoopMessages.Message message, long generation) {
        deferredInbound.addFirst(lane(message.type()), new CoopNetService.Inbound(message, generation),
                CoopMessageRoutingPolicy.isCombatInboundType(message.type()));
    }

    void clear() {
        deferredInbound.clear();
        combatDeferredOverflowWarned = false;
    }

    private void defer(CoopNetService.Inbound entry) {
        var type = entry.message().type();
        deferredInbound.add(lane(type), freezeReceipt.apply(entry), CoopMessageRoutingPolicy.isCombatInboundType(type));
    }

    private boolean dispatchDeferred(int lane) {
        var entry = deferredInbound.pollControl(slot -> slot == lane);
        if (entry == null) return false;
        dispatch.accept(entry);
        return true;
    }

    private static int lane(CoopMessages.Type type) {
        return CoopReconnectInbox.isControl(type) ? CONNECTION_CONTROL : BATTLE_WORK;
    }

    private void noteCapacity() {
        if (deferredInbound.size() < CAMPAIGN_DEFERRAL_LIMIT) {
            combatDeferredOverflowWarned = false;
        } else if (!combatDeferredOverflowWarned) {
            combatDeferredOverflowWarned = true;
            CoopLog.warn(CoopNetPump.class, "Coop combat inbound deferral reached its safety cap="
                    + CAMPAIGN_DEFERRAL_LIMIT + "; campaign polling is paused to retain events;"
                    + " connection-resume controls remain serviceable");
        }
    }
}
