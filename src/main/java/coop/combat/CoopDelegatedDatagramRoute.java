package coop.combat;

import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Set;

/** Routing rules for a host relaying a guest-run battle. Has no socket, clock or room state of its own. */
final class CoopDelegatedDatagramRoute {
    private CoopDelegatedDatagramRoute() {}

    static String frameBattle(CoopMessages.DatagramSection section) {
        String body = CoopCombatStreamWire.untarget(section.body());
        var chunk = CoopCombatStreamWire.matches(body)
                ? CoopCombatStreamWire.chunk(body, section.chunk())
                : CoopCombatAuthorityFrameTransfer.decodeChunk(body, section.chunk());
        return new String(Base64.getUrlDecoder().decode(chunk.battleToken()), StandardCharsets.UTF_8);
    }

    static boolean ownsInput(CoopCombatInputCommand input, String sender, String session, String lease) {
        return sender.equals(input.playerId()) && session.equals(input.sessionId()) && lease.equals(input.peerSessionId());
    }

    static Set<String> frameRecipients(CoopDelegatedBattleCoordinator.Binding binding, Set<String> available,
                                       Set<String> withdrawn, CoopMessages.DatagramSection section) {
        var recipients = new LinkedHashSet<>(binding.replicas());
        recipients.retainAll(available);
        recipients.removeAll(withdrawn);
        String target = CoopCombatStreamWire.targetBody(section.body());
        if (!target.isEmpty()) recipients.removeIf(player -> !CoopMessages.wireToken(player).equals(target));
        return recipients;
    }

    static String forwardedPacket(String session, String host, CoopMessages.Type type, CoopMessages.DatagramSection section) {
        String packet = CoopMessages.datagram(CoopMessages.wireToken(session), CoopMessages.wireToken(host),
                type, section.epoch(), section.sentGameTimeMillis(), section.chunk(), CoopCombatStreamWire.untarget(section.body()));
        if (CoopMessages.utf8Length(packet) > CoopMessageTransport.MAX_DATAGRAM_BYTES)
            throw new IllegalArgumentException("delegated relay MTU");
        return packet;
    }
}
