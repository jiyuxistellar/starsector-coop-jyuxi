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
        while (deferredInbound.size()<CAMPAIGN_DEFERRAL_LIMIT && (entry = transport.pollInboundEntry()) != null) {
            if (CoopMessageRoutingPolicy.isTerminalRejectType(entry.message().type())) {
                dispatch.accept(entry);
            } else {
                defer(entry);
            }
        }
        if(deferredInbound.size()>=CAMPAIGN_DEFERRAL_LIMIT)
            while((entry=transport.pollTerminalVerdict())!=null)dispatch.accept(entry);
    }

    // Classify only the exact wire format produced by syncPermits. Never dispatch
    // a reward while a cut is being taken. Failed decoding must stay fail-closed.
    private static String rewardKind(CoopMessages.Message msg) {
        if (msg.type()!=CoopMessages.Type.REWARD_POOL) return "";
        try {
            var envelope=CoopJson.parseObject(msg.payloadJson());
            if (envelope.size()!=1 || !(envelope.get("body") instanceof String wire)) return "OTHER";
            var body=CoopJson.parseObject(wire);
            if ("SYNC".equals(body.get("action")) && body.size()==2
                    && body.get("permits") instanceof java.util.List<?> ids && ids.size()<=256
                    && ids.stream().allMatch(x->x instanceof String id && !id.isBlank() && id.length()<=512))
                return "QUERY";
            if(body.get("action") instanceof String a) return switch(a) {
                case "OFFER","CLAIM","ACK","ASSETS","ASSET_ACK","PERMIT","STATE" -> a;
                default -> "OTHER";
            };
        } catch (IllegalArgumentException malformed) { return "OTHER"; }
        return "OTHER";
    }

    private static boolean blocksSave(CoopMessages.Message msg,String kind){
        var type=msg.type();
        if ("QUERY".equals(kind)||type==CoopMessages.Type.MARK)return false;
        if(type==CoopMessages.Type.FACTION_REL_DELTA
                && "ASK".equals(CoopMessages.payload(msg).raw().get("diplomacySync")))return false;
        return CoopMessages.isReliableOneShot(type)||type==CoopMessages.Type.BATTLE_RESULT
                ||type==CoopMessages.Type.DELEGATED_BATTLE||type==CoopMessages.Type.REWARD_POOL
                ||type==CoopMessages.Type.SESSION_LEAVE;
    }
    // A failed cut or combat drain already removed this work from the transport, not from
    // the campaign FIFO. A later save must use the same policy even with no reply to poll.
    void checkDeferredBeforeSave(){
        var pending=deferredInbound.firstMatching(x->blocksSave(x.message(),rewardKind(x.message())));
        if(pending==null)return;
        var message=pending.message();
        CoopLog.info(CoopInboundSchedule.class,"Coop save held by deferred type="+message.type()
                +" reward="+rewardKind(message)+" seq="+message.seq());
        throw new IllegalStateException("仍有待处理的联机业务，请处理后重新保存 "+message.type());
    }

    void drainSave(Consumer<CoopNetService.Inbound> receiver) {
        for (int i=0;i<64;i++) {
            if (deferredInbound.size()>=CAMPAIGN_DEFERRAL_LIMIT)
                throw new IllegalStateException("联机业务队列已满，请稍后保存");
            var entry=transport.pollInboundEntry();
            if (entry==null) return;
            var type=entry.message().type();
            if (type==CoopMessages.Type.SAVE_CUT_REPLY) receiver.accept(entry);
            else if (CoopReconnectInbox.isControl(type)) dispatch.accept(entry);
            else {
                defer(entry);
                String kind=rewardKind(entry.message());
                if (!kind.isEmpty()) {
                    CoopLog.info(CoopInboundSchedule.class,"Coop save deferred reward="+kind+" seq="+entry.message().seq());
                }
                if(blocksSave(entry.message(),kind))
                    throw new IllegalStateException("保存前有待核联机业务，请处理后重试 " + type);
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
        while(deferredInbound.size()>=CAMPAIGN_DEFERRAL_LIMIT && dispatched<COMBAT_DISPATCH_LIMIT && polled<COMBAT_POLL_LIMIT) {
            var entry=transport.pollCombatEntry();
            if(entry==null)break;
            polled++;
            dispatch.accept(entry);
            dispatched++;
        }
        noteCapacity();
        return new CombatDrain(dispatched, scannedDeferred, polled, deferredInbound.size());
    }

    void prepend(CoopMessages.Message message, long generation) {
        // During a resume the socket can already have queued many more campaign messages.
        // Return the displaced tail ahead of them, retaining its original provenance and FIFO order.
        if(deferredInbound.size()>=CAMPAIGN_DEFERRAL_LIMIT) {
            var tail=deferredInbound.pollLast();
            if(CoopMessageRoutingPolicy.isCombatInboundType(tail.message().type())){
                transport.returnCombatFront(tail);
            }else transport.returnCampaignFront(tail);
        }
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
                    + " resume and combat controls remain serviceable");
        }
    }
}
