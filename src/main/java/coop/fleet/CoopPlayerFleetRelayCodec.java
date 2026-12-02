package coop.fleet;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Objects;

/**
 * Wire codec for host-attested, guest-originated fleet motion relays (Phase 27 M4).
 *
 * <p>The datagram envelope identifies the host because the host is the authenticated immediate
 * sender. This inner record preserves which guest actually authored the tick. The identity is
 * URL-safe Base64 so it cannot collide with the body delimiter; the tick body remains byte-for-byte
 * the compact {@link CoopFleetSnapshot.Tick#encode()} representation.
 */
public final class CoopPlayerFleetRelayCodec {
    private static final String PREFIX = "PFR1\n";

    private CoopPlayerFleetRelayCodec() {
    }

    public record Relay(String playerId, String encodedTick) {
        public Relay {
            playerId = requireText(playerId, "playerId");
            encodedTick = requireText(encodedTick, "encodedTick");
        }
    }

    public static String encode(String playerId, String encodedTick) {
        String id = requireText(playerId, "playerId");
        String tick = requireText(encodedTick, "encodedTick");
        String encodedId = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(id.getBytes(StandardCharsets.UTF_8));
        return PREFIX + encodedId + "\n" + tick;
    }

    public static Relay decode(String encoded) {
        Objects.requireNonNull(encoded, "encoded");
        if (!encoded.startsWith(PREFIX)) {
            throw new IllegalArgumentException("Unknown player fleet relay version");
        }
        int separator = encoded.indexOf('\n', PREFIX.length());
        if (separator < 0 || separator == PREFIX.length()) {
            throw new IllegalArgumentException("Malformed player fleet relay identity");
        }
        final String playerId;
        try {
            byte[] bytes = Base64.getUrlDecoder().decode(encoded.substring(PREFIX.length(), separator));
            playerId = new String(bytes, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException("Malformed player fleet relay identity", ex);
        }
        String tick = encoded.substring(separator + 1);
        if (playerId.trim().isEmpty() || tick.trim().isEmpty()) {
            throw new IllegalArgumentException("Player fleet relay identity and tick must be non-empty");
        }
        return new Relay(playerId, tick);
    }

    private static String requireText(String value, String label) {
        if (value == null || value.trim().isEmpty()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
        return value.trim();
    }
}
