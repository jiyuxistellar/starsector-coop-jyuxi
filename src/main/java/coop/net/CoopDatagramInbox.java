package coop.net;

import coop.fleet.CoopNpcFleetMotion;
import coop.util.CoopLog;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/** Receives both transports' state packets. The deferral queue and stream epochs belong to one pump. */
final class CoopDatagramInbox {
    interface Port {
        boolean matchesSession(String token);
        String playerForToken(String token);
        boolean routeDelegated(String player, CoopMessages.Datagram datagram, long now);
        void combatInput(String player, CoopMessages.Datagram datagram);
        void authorityFrame(String player, CoopMessages.Datagram datagram);
        boolean receivesCampaignAuthority(String player);
        void fleetTick(String player, CoopMessages.DatagramSection section);
        void relayedFleetTick(String senderToken, CoopMessages.DatagramSection section);
        void fleetMotion(CoopMessages.DatagramSection section, List<CoopNpcFleetMotion> motion);
    }

    private static final int POLL_LIMIT = 64;
    private static final int DEFERRED_LIMIT = 512;
    private static final long LOG_INTERVAL_MILLIS = 10_000L;
    private final ArrayDeque<String> deferred = new ArrayDeque<>();
    private final CoopDatagramWatermark watermark = new CoopDatagramWatermark();
    private final CoopNetService transport;
    private final LongSupplier clock;
    private final CoopLinkQuality link;
    private final CoopWiretap wiretap;
    private final Port port;
    private long failures, mismatches, nextFailureLog, nextMismatchLog;
    private boolean overflowWarned;

    CoopDatagramInbox(CoopNetService transport, LongSupplier clock, CoopLinkQuality link,
                      CoopWiretap wiretap, Port port) {
        this.transport = transport;
        this.clock = clock;
        this.link = link;
        this.wiretap = wiretap;
        this.port = port;
    }

    void resetStreams() {
        watermark.reset();
        deferred.clear();
        overflowWarned = false;
    }

    void resetSender(String senderToken) {
        watermark.resetSender(senderToken);
        deferred.removeIf(raw -> {
            try {
                return senderToken.equals(CoopMessages.parseDatagramHeader(raw).senderId());
            } catch (IllegalArgumentException malformed) {
                return true;
            }
        });
    }

    CoopDatagramWatermark watermark() { return watermark; }
    long decodeFailures() { return failures; }
    long senderMismatches() { return mismatches; }

    void drainCombat() { drainCombat(() -> false); }

    // Leave complete datagrams in the bounded transport until a decoder poll frees room.
    // The reliable recovery/control lane is pumped independently, including while held.
    void drainCombat(java.util.function.BooleanSupplier defer) {
        for (int i = 0; i < POLL_LIMIT && !defer.getAsBoolean(); i++) {
            String raw = transport.pollDatagram();
            if (raw == null) break;
            receiveCombat(raw);
        }
        if (deferred.size() < DEFERRED_LIMIT / 2) overflowWarned = false;
    }

    void drainCampaign() {
        for (int i = 0; i < POLL_LIMIT; i++) {
            String raw = deferred.isEmpty() ? transport.pollDatagram() : deferred.removeFirst();
            if (raw == null) return;
            receiveCampaign(raw);
        }
    }

    private void receiveCombat(String raw) {
        try {
            var datagram = CoopMessages.parseDatagram(raw);
            String player = senderForLocalDispatch(datagram);
            if (player == null) return;
            switch (datagram.type()) {
                case COMBAT_INPUT -> port.combatInput(player, datagram);
                case COMBAT_AUTHORITY_FRAME -> port.authorityFrame(player, datagram);
                default -> defer(raw);
            }
        } catch (RuntimeException | LinkageError failure) {
            noteFailure("Coop dropped malformed combat datagram", failure);
        }
    }

    /** TCP fallback and UDP share exactly the same ordering and replay filters. */
    void receiveCampaign(String raw) {
        try {
            var datagram = CoopMessages.parseDatagram(raw);
            wiretap.recordReceive(raw, datagram);
            String player = senderForLocalDispatch(datagram);
            if (player == null) return;
            var sections = datagram.sections();
            if (!sections.isEmpty()) {
                link.noteInboundDatagram(datagram.senderId(), sections.get(sections.size() - 1).epoch(), clock.getAsLong());
            }
            // A guest controlling H's battle stays in campaign. Combat chunks share
            // a tick, so route the whole packet through the combat assembler, whose
            // own scene/tick/chunk checks must run before any campaign watermark.
            if (datagram.type() == CoopMessages.Type.COMBAT_AUTHORITY_FRAME
                    && port.receivesCampaignAuthority(player)) {
                port.authorityFrame(player, datagram);
                return;
            }
            applyFreshSections(player, datagram);
        } catch (RuntimeException | LinkageError failure) {
            noteFailure("Failed to apply coop fleet datagram", failure);
        }
    }

    /** Validate the session and resolve the unique sender before any per-sender state is written. */
    private String senderForLocalDispatch(CoopMessages.Datagram datagram) {
        if (!port.matchesSession(datagram.token())) return null;
        String player = port.playerForToken(datagram.senderId());
        if (player == null) {
            noteSenderMismatch(datagram.senderId());
            return null;
        }
        if (port.routeDelegated(player, datagram, Math.max(0L, clock.getAsLong()))) return null;
        return player;
    }

    private void applyFreshSections(String player, CoopMessages.Datagram datagram) {
        // A delta may use the previous section as its base even when that section is a duplicate.
        var motion = decodeMotion(datagram);
        boolean[] fresh = watermark.acceptedMask(datagram);
        if (datagram.type() == CoopMessages.Type.FLEET_SNAPSHOT && fresh.length > 0 && fresh[fresh.length - 1])
            link.noteStateSampleArrival(clock.getAsLong());
        for (int i = 0; i < fresh.length; i++) {
            if (!fresh[i]) continue;
            var section = datagram.sections().get(i);
            switch (datagram.type()) {
                case FLEET_SNAPSHOT -> port.fleetTick(player, section);
                case PLAYER_FLEET_RELAY -> port.relayedFleetTick(datagram.senderId(), section);
                case NPC_FLEET_MOTION -> port.fleetMotion(section, motion.get(i));
                default -> { }
            }
        }
    }

    private static List<List<CoopNpcFleetMotion>> decodeMotion(CoopMessages.Datagram datagram) {
        if (datagram.type() != CoopMessages.Type.NPC_FLEET_MOTION) return List.of();
        List<String> bodies = new ArrayList<>(datagram.sections().size());
        for (var section : datagram.sections()) bodies.add(section.body());
        return CoopNpcFleetMotion.decodeDatagram(bodies);
    }

    private void defer(String raw) {
        if (deferred.size() >= DEFERRED_LIMIT) {
            deferred.removeFirst();
            if (!overflowWarned) {
                overflowWarned = true;
                CoopLog.warn(CoopNetPump.class, "Coop combat datagram deferral reached cap="
                        + DEFERRED_LIMIT + "; oldest state packets are being shed");
            }
        }
        deferred.addLast(raw);
    }

    void noteSenderMismatch(String token) {
        mismatches++;
        long now = clock.getAsLong();
        if (now < nextMismatchLog) return;
        nextMismatchLog = now + LOG_INTERVAL_MILLIS;
        CoopLog.warn(CoopNetPump.class, "Coop dropped a state datagram from senderId=" + token
                + ", which is not this session's partner (" + mismatches + " total)");
    }

    private void noteFailure(String reason, Throwable failure) {
        failures++;
        long now = clock.getAsLong();
        if (now < nextFailureLog) return;
        nextFailureLog = now + LOG_INTERVAL_MILLIS;
        CoopLog.warn(CoopNetPump.class, reason + " (" + failures + " total)", failure);
    }
}
