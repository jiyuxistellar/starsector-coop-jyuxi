package coop.combat;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.List;

/** Existing wire representation, independent of networking and native combat adapters. */
final class CoopCombatStringListCodec {
    private CoopCombatStringListCodec() { }

    static List<String> unpack(String value) {
        if (value == null || value.isEmpty()) return List.of();
        List<String> result = new ArrayList<>();
        for (String token : value.split(",", -1)) {
            result.add(new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8));
        }
        return result;
    }

    static String pack(Collection<String> values) {
        List<String> tokens = new ArrayList<>();
        for (String value : values) {
            tokens.add(Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8)));
        }
        return String.join(",", tokens);
    }
}
