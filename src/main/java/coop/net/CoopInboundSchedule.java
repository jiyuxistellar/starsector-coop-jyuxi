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
            Object action;
            try {
                var body=CoopJson.parseObject(wire);
                if ("SYNC".equals(body.get("action")) && body.size()==2
                        && body.get("permits") instanceof java.util.List<?> ids && ids.size()<=256
                        && ids.stream().allMatch(x->x instanceof String id && !id.isBlank() && id.length()<=512))
                    return "QUERY";
                action=body.get("action");
            } catch (IllegalArgumentException notIntegral) {
                // The inner reward JSON also carries fractions (e.g. hull) and booleans.
                // Label a mutation only. This path cannot qualify a message as a query.
                action=rewardLabel(wire);
            }
            if(action instanceof String a) return switch(a) {
                case "CR_STATE","CR_OFFER","CR_RECEIVED","CR_ACK","OFFER","CLAIM","ACK","ASSETS","ASSET_ACK","PERMIT","STATE","LOSS_STATE","LOSS_ACK","LOSS_OFFER" -> a;
                default -> "OTHER";
            };
        } catch (IllegalArgumentException malformed) { return "OTHER"; }
        return "OTHER";
    }

    private static Object rewardLabel(String wire) {
        // Bound the engine JSON reader before it recurses. Only double-quoted
        // strings and standard containers are emitted by the reward writer.
        int depth=0;
        boolean quoted=false;
        for(int i=0;i<wire.length();i++){
            char c=wire.charAt(i);
            if(quoted && c=='\\'){i++;continue;}
            if(c=='"'){quoted=!quoted;continue;}
            if(quoted)continue;
            if(c=='{' || c=='['){if(++depth>64)return null;}
            else if(c=='}' || c==']'){if(--depth<0)return null;}
            else if(c=='(' || c=='\'' || c=='/')return null;
        }
        if(depth!=0 || quoted)return null;
        try{return new org.json.JSONObject(wire).opt("action");}
        catch(org.json.JSONException malformed){return null;}
    }

    private static boolean blocksSave(CoopMessages.Message msg,String kind){
        var type=msg.type();
        if(type==CoopMessages.Type.CAREER)return true;
        if ("QUERY".equals(kind)||type==CoopMessages.Type.MARK)return false;
        if(type==CoopMessages.Type.FACTION_REL_DELTA
                && "ASK".equals(CoopMessages.payload(msg).raw().get("diplomacySync")))return false;
        return CoopMessages.isReliableOneShot(type)||type==CoopMessages.Type.BATTLE_RESULT
                ||type==CoopMessages.Type.DELEGATED_BATTLE||type==CoopMessages.Type.REWARD_POOL
                ||type==CoopMessages.Type.SESSION_LEAVE;
    }
    // Only label the actual pending wire operation, never infer that a reward was
    // credited or lost from its arrival. Keep unrecognised bodies behind the same veto.
    private static String pendingDescription(CoopMessages.Message message, String kind) {
        if(message.type()==CoopMessages.Type.DELEGATED_BATTLE){
            try {
                if(CoopJson.parseObject(message.payloadJson()).get("action") instanceof String a)
                    kind=switch(a){
                        case "WORLD_PREPARE","WORLD_REVIEW","WORLD_RECEIPT","NEX_MILESTONE_LOSSES",
                                "NEX_MILESTONE_LOSSES_ACK" -> a;
                        default -> "OTHER";
                    };
            } catch(IllegalArgumentException malformed){kind="OTHER";}
        }
        String reason=switch(kind) {
            case "CLAIM" -> "领取请求待处理";
            case "ACK" -> "领奖回执待核";
            case "CR_STATE","CR_OFFER","CR_RECEIVED","CR_ACK" -> "战备核销待处理";
            case "LOSS_ACK","NEX_MILESTONE_LOSSES_ACK" -> "战损回执待核";
            case "LOSS_STATE","LOSS_OFFER","NEX_MILESTONE_LOSSES" -> "战损原单待核";
            case "WORLD_PREPARE","WORLD_REVIEW","WORLD_RECEIPT" -> "世界战果凭据待核";
            case "ASSETS","ASSET_ACK" -> "资产同步待核";
            default -> message.type()==CoopMessages.Type.BATTLE_RESULT?"战果待核":"联机消息待处理";
        };
        return reason+" "+message.type()+(kind.isEmpty()?"":"/"+kind)+" #"+message.seq();
    }
    // A failed cut or combat drain already removed this work from the transport, not from
    // the campaign FIFO. A later save must use the same policy even with no reply to poll.
    void checkDeferredBeforeSave(){
        var pending=deferredInbound.firstMatching(x->blocksSave(x.message(),rewardKind(x.message())));
        if(pending==null)return;
        var message=pending.message();
        String kind=rewardKind(message);
        CoopLog.info(CoopInboundSchedule.class,"Coop save held by deferred type="+message.type()
                +" reward="+kind+" seq="+message.seq());
        CoopCareerCutTrace.record("SAVE_DEFERRED_BLOCK",message,pending.connectionGeneration(),-1,message.senderId());
        throw new IllegalStateException("仍有待处理的联机业务，请处理后重新保存 "+pendingDescription(message,kind));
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
                if(blocksSave(entry.message(),kind)) {
                    CoopCareerCutTrace.record("SAVE_NEW_BLOCK",entry.message(),entry.connectionGeneration(),-1,entry.message().senderId());
                    throw new IllegalStateException("保存前有待核联机业务，请处理后重试 " + pendingDescription(entry.message(),kind));
                }
            }
        }
    }

    // One guest SYNC can fan out into hundreds of separately reliable responses.
    // Pace the request BEFORE executing it. Retain the campaign FIFO (including
    // its original connection provenance), never discard or merge a transaction.
    private boolean paced;
    void drainCampaign() {
        int requests=0;
        while (true) {
            var entry=deferredInbound.poll();
            if(entry!=null && coop.presence.Flight.on() && entry.message().type()==CoopMessages.Type.CAREER) CoopCareerCutTrace.record("DEFERRED_POLL",entry.message(),entry.connectionGeneration(),-1,entry.message().senderId());
            if(entry==null){
                entry=transport.pollInboundEntry();
                if(entry==null){paced=false;return;}
                entry=freezeReceipt.apply(entry);
            }
            if(entry.message().type()==CoopMessages.Type.CAREER){
                int depth=transport.writableQueueDepth();
                if(depth>=256 || requests>=32 || requests>=2 && sync(entry.message())){
                    deferredInbound.addFirst(BATTLE_WORK,entry,false);
                    if(coop.presence.Flight.on()) CoopCareerCutTrace.record("PACE_RETURN",entry.message(),entry.connectionGeneration(),-1,entry.message().senderId());
                    if(!paced)CoopLog.info(getClass(),"Coop CAREER pace queued="+depth
                            +" deferred="+deferredInbound.size()+" handled="+requests);
                    paced=true;
                    // Use exactly the same control lanes as a native battle.
                    drainCombat();
                    return;
                }
                requests++;
            }
            dispatch.accept(entry);
        }
    }
    private static boolean sync(CoopMessages.Message message){
        try{return "SYNC".equals(CoopJson.parseObject(message.payloadJson()).get("kind"));}
        catch(IllegalArgumentException malformed){return false;}
    }

    CombatDrain drainCombat() { return drainCombat(false); }

    // A cancelled deployment overlay may remain open for many frames.
    // Do not execute stale battle work, new offers, or campaign transactions
    // on it. Retain their original FIFO nodes and receipt provenance.
    CombatDrain drainCombat(boolean connectionOnly) {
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
        while (!connectionOnly && dispatched < COMBAT_DISPATCH_LIMIT && dispatchDeferred(BATTLE_WORK)) {
            dispatched++;
            scannedDeferred++;
        }
        int polled = 0;
        while (dispatched < COMBAT_DISPATCH_LIMIT && polled < COMBAT_POLL_LIMIT
                && deferredInbound.size() < CAMPAIGN_DEFERRAL_LIMIT) {
            var entry = transport.pollInboundEntry();
            if (entry == null) break;
            polled++;
            var type=entry.message().type();
            if (connectionOnly ? (CoopReconnectInbox.isControl(type) || switch (type) {
                case PING, PONG, LINK_STATUS, RELIABLE_ACK, SESSION_LEAVE -> true;
                default -> false;
            }) : CoopMessageRoutingPolicy.isCombatInboundType(type)) {
                dispatch.accept(entry);
                dispatched++;
            } else {
                defer(entry);
            }
        }
        while(!connectionOnly && deferredInbound.size()>=CAMPAIGN_DEFERRAL_LIMIT && dispatched<COMBAT_DISPATCH_LIMIT && polled<COMBAT_POLL_LIMIT) {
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
        CoopCareerCutTrace.wire("DEFER",entry.message(),entry.connectionGeneration(),-1,entry.message().senderId());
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
