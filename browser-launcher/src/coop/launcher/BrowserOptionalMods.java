package coop.launcher;

import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/** Audited optional-mod identities and the game's commented metadata format. */
final class BrowserOptionalMods {
    record Spec(String label, String id, List<String> versions, List<String> requires) {
        String version() { return versions.get(versions.size() - 1); }
        boolean supports(String installed) { return versions.stream().anyMatch(installed::equalsIgnoreCase); }
        String labelWithVersions() {
            if (versions.size() == 1) return label + " " + version() + "（可选适配版本）";
            return label + " " + String.join("（支持）、", versions) + "（支持）";
        }
    }
    static final List<Spec> SUPPORTED = List.of(
            new Spec("LazyLib", "lw_lazylib", List.of("3.0.0"), List.of()),
            new Spec("MagicLib", "MagicLib", List.of("1.5.6"), List.of("lw_lazylib")),
            new Spec("Nexerelin", "nexerelin", coop.config.CoopNexVersions.SUPPORTED, List.of("lw_lazylib", "MagicLib")));

    private BrowserOptionalMods() { }

    static Spec spec(String label) {
        return SUPPORTED.stream().filter(s -> s.label().equals(label)).findFirst().orElseThrow();
    }

    static JSONObject parse(String text) throws JSONException {
        return coop.config.CoopModMetadata.parse(text);
    }

    static String version(JSONObject metadata) throws JSONException {
        return coop.config.CoopModMetadata.version(metadata);
    }
}
