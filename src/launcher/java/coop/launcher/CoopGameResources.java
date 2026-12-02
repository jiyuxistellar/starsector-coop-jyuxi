package coop.launcher;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Verifies only shipped gameplay data and graphics. Player saves and overrides live outside this inventory. */
final class CoopGameResources {
    private CoopGameResources() { }

    static String problem(Path root) {
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return "缺少 Coop 游戏资源目录";
        try (var input = CoopGameResources.class.getResourceAsStream("gamefiles.sha256")) {
            if (input == null) return "启动器缺少游戏资源校验清单";
            var lines = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8));
            boolean rulesListed = false;
            String line;
            while ((line = lines.readLine()) != null) {
                int delimiter = line.indexOf("  ");
                if (delimiter != 64) return "启动器的游戏资源校验清单损坏";
                String name = line.substring(delimiter + 2);
                Path relative = Path.of(name);
                if (!(name.startsWith("data/") || name.startsWith("graphics/")) || !relative.normalize().equals(relative)) {
                    return "启动器的游戏资源校验路径无效";
                }
                if (name.equals("data/campaign/rules.csv")) rulesListed = true;
                Path file = root;
                for (Path component : relative) {
                    file = file.resolve(component);
                    if (Files.isSymbolicLink(file)) return "游戏资源含符号链接：" + name;
                }
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) return "缺少游戏资源：" + name;
                if (!CoopEngineProfiles.sha256(file).equals(line.substring(0, delimiter))) return "游戏资源与发行包不同：" + name;
            }
            return rulesListed ? "" : "启动器的游戏资源校验清单缺少战役规则";
        } catch (IOException failure) {
            return "无法读取游戏资源：" + failure.getMessage();
        }
    }
}
