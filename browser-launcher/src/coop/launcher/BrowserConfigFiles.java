package coop.launcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.regex.Pattern;
import org.json.JSONException;
import org.json.JSONObject;

/** Bounded file parsing with safe, file-scoped diagnostics; never repairs or replaces input. */
final class BrowserConfigFiles {
    private static final Pattern POSITION = Pattern.compile("at \\d+ \\[character \\d+ line \\d+\\]");
    private BrowserConfigFiles() { }

    static JSONObject read(Path path, String label, boolean modInfo) throws IOException {
        return parse(readText(path, label), label, modInfo);
    }

    static JSONObject parse(String text, String label, boolean modInfo) throws IOException {
        if (text == null) return new JSONObject();
        try { return modInfo ? BrowserOptionalMods.parse(text) : CoopLauncherJson.parse(text); }
        catch (JSONException failure) { throw invalid(label, failure); }
    }

    static String readText(Path path, String label) throws IOException {
        try {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException();
            if (Files.size(path) > 2 * 1024 * 1024)
                throw new IOException(label + "：文件超出 2 MiB 读取限制；已保留原文件");
            return Files.readString(path);
        } catch (IOException failure) {
            if (failure.getMessage() != null && failure.getMessage().startsWith(label + "：")) throw failure;
            throw new IOException(label + "：无法读取文件，请检查文件和权限；已保留原文件", failure);
        }
    }

    static IOException invalid(String label, Exception failure) {
        var position = POSITION.matcher(String.valueOf(failure.getMessage()));
        String detail = position.find() ? "（" + position.group() + "）" : "";
        // JSON exceptions can contain property names/values, including passwords. Retain only position.
        return new IOException(label + "：JSON 格式错误" + detail + "；已保留原文件", failure);
    }
}
