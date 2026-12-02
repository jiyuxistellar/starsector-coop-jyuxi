package coop.config;

import java.util.List;

/** Version contract shared by the game and the local launcher. */
public final class CoopNexVersions {
    public static final List<String> SUPPORTED = List.of("0.12.2c", "0.12.2d");

    private static final java.util.regex.Pattern UPPER_RELEASE = java.util.regex.Pattern.compile(
            "(?<![A-Za-z0-9])(?:0\\.12\\.)?2([CD])(?![A-Za-z0-9])");

    private CoopNexVersions() { }

    public static boolean supports(String version) {
        return version != null && SUPPORTED.stream().anyMatch(v -> v.equalsIgnoreCase(version.trim()));
    }

    public static String identity(String version) {
        if (version != null) {
            for (String supported : SUPPORTED) if (supported.equalsIgnoreCase(version.trim())) return supported;
        }
        return version;
    }

    /** Preserve all bytes except the recognized release suffix in the effective metadata version. */
    public static String normalizedMetadata(String raw, String reported) {
        String expected = identity(reported);
        if (!supports(reported) || expected.equals(reported.trim())) return raw;
        try {
            if (!reported.trim().equals(CoopModMetadata.version(CoopModMetadata.parse(raw)))) return raw;
            var suffix = UPPER_RELEASE.matcher(raw);
            while (suffix.find()) {
                int offset = suffix.start(1);
                String candidate = raw.substring(0, offset) + Character.toLowerCase(raw.charAt(offset)) + raw.substring(offset + 1);
                if (expected.equals(CoopModMetadata.version(CoopModMetadata.parse(candidate)))) return candidate;
            }
        } catch (org.json.JSONException unavailable) {
            // Keep exact content parity when the version cannot be located unambiguously.
        }
        return raw;
    }
}
