package coop.launcher;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Locale;

/**
 * Human-visible checksum for the three inputs that define a fresh co-op sector: seed, sector size,
 * and star age. The same inputs always produce the same code, independent of machine or locale.
 *
 * <p>This is an integrity label for the configuration, not a proof that every mod in the game uses
 * deterministic world generation. The in-game sector fingerprint remains the final check after both
 * clients have generated their sectors.
 */
public final class CoopWorldSetupCode {
    private static final String DOMAIN = "starsector-coop-world-setup-v1";
    private static final String PREFIX = "SCW1-";

    private CoopWorldSetupCode() {
    }

    /** Returns an empty string for incomplete/invalid inputs; otherwise a short stable code. */
    public static String create(String seed, String sectorSize, String starAge) {
        String cleanSeed = seed == null ? "" : seed.trim();
        String size = normalize(sectorSize);
        String age = normalize(starAge);
        if (cleanSeed.isEmpty() || CoopSeeds.validate(cleanSeed) != null
                || !(size.equals("small") || size.equals("normal"))
                || !(age.equals("young") || age.equals("average") || age.equals("old")
                    || age.equals("mixed"))) {
            return "";
        }
        String canonical = DOMAIN + "\n" + cleanSeed + "\n" + size + "\n" + age;
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.getBytes(StandardCharsets.UTF_8));
            return PREFIX + HexFormat.of().withUpperCase().formatHex(digest, 0, 8);
        } catch (Exception ex) {
            throw new IllegalStateException("SHA-256 is unavailable", ex);
        }
    }

    /** A clear validation error, or {@code null} when the supplied code matches the settings. */
    public static String mismatch(String code, String seed, String sectorSize, String starAge) {
        String expected = create(seed, sectorSize, starAge);
        String supplied = code == null ? "" : code.trim().toUpperCase(Locale.ROOT);
        if (expected.isEmpty()) {
            return "the seed, sector size, or star age is missing or invalid";
        }
        if (!expected.equals(supplied)) {
            return "the world setup code does not match the invite's seed, sector size, and star age";
        }
        return null;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
