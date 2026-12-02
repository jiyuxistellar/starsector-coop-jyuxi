package coop.rewards;

import com.fs.starfarer.api.Global;
import coop.career.CoopGuestMilitaryBounty;
import coop.combat.CoopBattleIdentity;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessageTransport;
import coop.session.CoopSessionState;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;

import static coop.rewards.CoopRewardJson.ArrayValue;
import static coop.rewards.CoopRewardJson.ObjectValue;

/** Bridges native solo combat with the room's original mission and preserves the result for reconnect. */
final class CoopSoloMilitaryBounty {
    private static final String OUTBOX = "coop.militaryBountySoloOutbox.v1";
    private static final String REPORT = "MCB_SOLO_REPORT";
    private static final String ACK = "MCB_SOLO_ACK";
    private static final int CAPACITY = 32;
    private final CoopMessageTransport service;
    private final CoopSessionState session;
    private final CoopRewardCampaignLedger ledger;
    private final BiConsumer<String, ObjectValue> send;
    private BiPredicate<String,String> targetAvailable = (target, round) -> true;
    private long nextSend;

    CoopSoloMilitaryBounty(CoopMessageTransport service, CoopSessionState session, CoopRewardCampaignLedger ledger,
                          BiConsumer<String, ObjectValue> send) {
        this.service = service;
        this.session = session;
        this.ledger = ledger;
        this.send = send;
    }

    void targetAvailable(BiPredicate<String,String> predicate) {
        targetAvailable = predicate;
    }

    boolean bound(String permit, String player, String round, String target) {
        var nominated = ledger.permit(permit);
        return nominated != null && nominated.has("soloMilitarySession") && nominated.getString("battle").isEmpty()
                && nominated.getString("target").equals(target) && nominated.getString("producer").equals(player)
                && CoopRewardCampaignLedger.strings(nominated.getJSONArray("players")).equals(Set.of(player))
                && CoopBattleIdentity.belongsTo(round, nominated.getString("soloMilitarySession"), player)
                && nominated.getString("authority").equals(host() ? session.localPlayerId() : session.remotePlayerId());
    }

    void witness(String permit, String round, String target, Set<String> members) {
        if (host() || members.isEmpty() || members.size() > 256 || !bound(permit, session.localPlayerId(), round, target)) return;
        var outbox = outbox(true);
        String key = permit + ":" + round;
        if (outbox.containsKey(key) || outbox.size() >= CAPACITY) return;
        var proof = new ObjectValue().put("action", REPORT).put("permit", permit).put("round", round).put("target", target)
                .put("members", new ArrayValue(new TreeSet<>(members))).put("returned", false);
        outbox.put(key, proof.toString());
        send.accept("", proof);
    }

    void returned(String round, Set<String> involved) {
        if (host()) return;
        var rows = outbox(false);
        for (var entry : rows.entrySet()) {
            var proof = new ObjectValue(entry.getValue());
            if (!round.equals(proof.getString("round")) || !involved.contains(proof.getString("target"))) continue;
            proof.put("returned", true);
            entry.setValue(proof.toString());
            send.accept("", proof);
        }
    }

    void tick(long now) {
        if (host() || now < nextSend) return;
        nextSend = now + 5000;
        for (String saved : outbox(false).values()) {
            var proof = new ObjectValue(saved);
            if (bound(proof.getString("permit"), session.localPlayerId(), proof.getString("round"), proof.getString("target")))
                send.accept("", proof);
        }
    }

    boolean handle(String action, ObjectValue proof, String sender) {
        if (!REPORT.equals(action) && !ACK.equals(action)) return false;
        String permit = proof.getString("permit");
        String round = proof.getString("round");
        String target = proof.getString("target");
        if (REPORT.equals(action) && host()) {
            var peer = session.peerRegistry().find(sender).orElse(null);
            if (peer == null || !peer.seedLocked() || !peer.handshakeValidated() || !service.isPeerConnected(sender)
                    || !session.sessionId().equals(peer.sessionId()) || !bound(permit, sender, round, target)) return true;
            var members = proof.getJSONArray("members");
            if (members.length() < 1 || members.length() > 256) return true;
            var ids = CoopRewardCampaignLedger.strings(members);
            if (ids.size() != members.length() || ids.stream().anyMatch(id -> id.isBlank() || id.length() > 256)) return true;
            var sector = Global.getSector();
            boolean returned = proof.getBoolean("returned");
            if (returned && CoopGuestMilitaryBounty.confirmSoloReturn(sector, session.localPlayerId(), round, sender, target)) {
                acknowledge(sender, proof);
            } else if (targetAvailable.test(target, round)) {
                boolean witnessed = CoopGuestMilitaryBounty.witnessSolo(sector, session.localPlayerId(), round, sender, target, ids);
                if (returned) {
                    if (witnessed) CoopGuestMilitaryBounty.confirmSoloReturn(sector, session.localPlayerId(), round, sender, target);
                    acknowledge(sender, proof);
                }
            }
        } else if (ACK.equals(action) && !host() && sender.equals(session.remotePlayerId())) {
            var rows = outbox(false);
            String key = permit + ":" + round;
            var saved = rows.get(key);
            if (saved != null) {
                var pending = new ObjectValue(saved);
                if (pending.getBoolean("returned") && round.equals(pending.getString("round"))
                        && target.equals(pending.getString("target"))) rows.remove(key);
            }
        }
        return true;
    }

    private void acknowledge(String player, ObjectValue proof) {
        send.accept(player, new ObjectValue().put("action", ACK).put("permit", proof.getString("permit"))
                .put("round", proof.getString("round")).put("target", proof.getString("target")));
    }

    private boolean host() {
        return service.role() == CoopConnectionRole.HOST;
    }

    @SuppressWarnings("unchecked")
    private Map<String, String> outbox(boolean create) {
        var sector = Global.getSector();
        if (sector == null) return Map.of();
        var save = sector.getPersistentData();
        var raw = create ? save.computeIfAbsent(OUTBOX, ignored -> new LinkedHashMap<String, String>()) : save.get(OUTBOX);
        return raw instanceof Map<?, ?> rows ? (Map<String, String>) rows : Map.of();
    }
}
