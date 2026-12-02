package coop.launcher;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

/** Identifies the installed localization resources after the engine has matched a known RC8 build. */
final class CoopChineseEdition {
    private static final String VERSION = "2026.10.15";
    private static final String VERSION_LABEL = " v" + VERSION;
    record Details(String label, String warning) {}
    private record Face(String branch, String name, List<Asset> assets) {}
    private record Asset(String name, long size, String hash) {
        boolean matches(Path core) {
            Path file = core.resolve(name);
            try {
                for (Path parent = file.getParent(); !parent.equals(core); parent = parent.getParent()) {
                    if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) return false;
                }
                return Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) == size
                        && CoopEngineProfiles.sha256(file).equals(hash);
            } catch (IOException unreadable) {
                return false;
            }
        }
    }

    private static final List<Face> FONTS = List.of(
            new Face("master", "黑体版", List.of(
                    new Asset("graphics/fonts/insignia15LTaa.fnt", 798179, "84249d93b16405e59c9e86659a7f27b498479bb5ea66c97047a95f9292c18f9e"),
                    new Asset("graphics/fonts/insignia15LTaa_0.png", 3554573, "9ef4e10dfe0a10cdfed4883d42b955b9cc1b440deda795b77f5fb4d78c42ab2e"),
                    new Asset("graphics/fonts/insignia21LTaa.fnt", 798604, "7a2f9be74905b305c1edb8afa50c40d438ff5e5d9af2f76676b51d283b49eecb"),
                    new Asset("graphics/fonts/insignia21LTaa_0.png", 3926770, "e45e15dfb92512f9a12f41d31b9b876c211e9d1d54619df8c27fdfe76639a432"),
                    new Asset("graphics/fonts/insignia25LTaa.fnt", 798724, "17752380387adea5daa891761abc8950726026e84e3059bb350a3268065fa204"),
                    new Asset("graphics/fonts/insignia25LTaa_0.png", 5989004, "93f617bb7bdbe60ec8925503091c69fb57948bc018e98da48a6d44281c55ce3e"))),
            new Face("font-simsong", "宋体版", List.of(
                    new Asset("graphics/fonts/insignia15LTaa.fnt", 943661, "2d88449c997e59c5a713c564915598435b96e09b686fa47ee06283474f5ad409"),
                    new Asset("graphics/fonts/insignia15LTaa_0.png", 3772528, "317258389cd17580d982633f47ac7589e476680c59e9827dee24f15d724c602c"),
                    new Asset("graphics/fonts/insignia21LTaa.fnt", 928324, "3ad30eca5d99552f2beb01883fb068a219df679f486dc6e15316f2b6e20e23b1"),
                    new Asset("graphics/fonts/insignia21LTaa_0.png", 4474498, "3ac589da001b52ddd60b36d6cede830905067a8e53e2ac1ed08c3830fdb408fa"),
                    new Asset("graphics/fonts/insignia25LTaa.fnt", 928243, "1134c531da1bae46952e1f956e688997d1c4e16746f13012c0193b3cf6ed6924"),
                    new Asset("graphics/fonts/insignia25LTaa_0.png", 4958807, "4d13e55ffce33d0839d87e215e4095c8d4bf40fdbe63416b6f837b6b4080a7e9"))),
            new Face("font-zongyi", "综艺体版", List.of(
                    new Asset("graphics/fonts/insignia15LTaa.fnt", 816501, "9e0e5f78b7070c08dc08a971b90589d7789c6e32d49666dd4091de60ab481f27"),
                    new Asset("graphics/fonts/insignia15LTaa_0.png", 832190, "3d07d22b23b72f890c7fc0a4fe74f9c82ab5a472006193b40dbb3e1837b35fc1"),
                    new Asset("graphics/fonts/insignia21LTaa.fnt", 816932, "3f4a074357989e8bc419f280f0b9e393dd54cce36a2a3a910b3316932ed08846"),
                    new Asset("graphics/fonts/insignia21LTaa_0.png", 1011139, "8c80fa878b2453f539a682680d7d9b939be4e9004521a2e79bdb5bac15f1224f"),
                    new Asset("graphics/fonts/insignia25LTaa.fnt", 816853, "3b6ffdd7f9f70a85ff467096841cc47c3dd4d26c52459124a8e1802d8aa664bc"),
                    new Asset("graphics/fonts/insignia25LTaa_0.png", 1179645, "db9df54a4fe8660df8f216d1efb4226c8b68337139a8369771e28a45f0729533"))));
    private static final List<Asset> OPTIMIZED_RESOURCES = List.of(
            new Asset("graphics/fonts/dyn_font/chars.txt", 33472, "df678595d49b1d0e0b49124a0a94f97483f5c5860c672ad5e01cde3f77c49dab"),
            new Asset("graphics/fonts/dyn_font/typefaces.dat", 9195573, "515de16c7d9313bc42436733f6d2632bc1bc995df0dad62f5be1790294955afa"),
            new Asset("native/windows/ss_dyn_font.dll", 2102272, "b86114d8224be4d6317028bb6188f7cfccea08c0c50e3da450e4a8f3366b5477"),
            new Asset("native/windows/ssime.dll", 274944, "19c102bfba0fd79ae15fda1c3058283abf21d9347b02926c19f5f081752a5f3e"));

    private CoopChineseEdition() {}

    static Details ordinary(Path core) {
        for (Face font : FONTS) {
            // The default HUD descriptor and its matching atlas identify the displayed typeface.
            if (!font.assets().get(0).matches(core) || !font.assets().get(1).matches(core)) continue;
            var warnings = new ArrayList<String>();
            if (font.assets().stream().skip(2).anyMatch(asset -> !asset.matches(core))) {
                warnings.add("21 或 25 号字体与此版原包不同，游戏将使用本机字体。");
            }
            checkBranch(core, font.branch(), warnings);
            return new Details("中文汉化" + font.name() + VERSION_LABEL, String.join(" ", warnings));
        }
        return new Details("中文汉化版" + VERSION_LABEL,
                "默认字体与三份原包不同，已按本机的中文引擎识别。");
    }

    static Details optimized(Path core) {
        var warnings = new ArrayList<String>();
        var changed = OPTIMIZED_RESOURCES.stream().filter(asset -> !asset.matches(core)).map(Asset::name).toList();
        if (!changed.isEmpty()) {
            warnings.add("以下优化版文件缺失或已修改，可能影响动态字体或中文输入，可从同版汉化包恢复："
                    + String.join("、", changed) + "。");
        }
        checkBranch(core, "startup-optimization", warnings);
        return new Details("中文汉化优化测试版" + VERSION_LABEL, String.join(" ", warnings));
    }

    private static void checkBranch(Path core, String expected, List<String> warnings) {
        Path file = core.resolve("localization_version.json");
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return;
        try (var stream = Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS)) {
            byte[] data = stream.readNBytes(16_385);
            if (data.length > 16_384) throw new IOException("oversized localization metadata");
            var meta = new JSONObject(new String(data, StandardCharsets.UTF_8).replaceFirst("^\uFEFF", ""));
            if (!expected.equals(meta.optString("branch")) || !VERSION.equals(meta.optString("version"))
                    || !CoopEngineProfiles.GAME_VERSION.equals(meta.optString("game_version"))) {
                warnings.add("汉化版本文件与实际引擎或字体不一致，请核对是否混装。");
            }
        } catch (IOException | JSONException malformed) {
            warnings.add("汉化版本文件无法读取，已按实际文件识别。");
        }
    }
}
