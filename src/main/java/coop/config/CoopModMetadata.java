package coop.config;

import org.json.JSONException;
import org.json.JSONObject;

/** Reads the commented metadata format accepted by the game. */
public final class CoopModMetadata {
    private CoopModMetadata() { }
    /** Only mod_info.json uses this dialect; bridge settings and authenticated JSON stay strict. */
    public static JSONObject parse(String text) throws JSONException {
        StringBuilder out = new StringBuilder(text.length());
        char quote = 0;
        boolean escaped = false, line = false, block = false;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i), next = i + 1 < text.length() ? text.charAt(i + 1) : 0;
            if (i == 0 && c == '\ufeff') continue;
            if (line) {
                if (c == '\n' || c == '\r') { line = false; out.append(c); }
                else out.append(' ');
            } else if (block) {
                if (c == '*' && next == '/') { block = false; out.append("  "); i++; }
                else out.append(c == '\n' || c == '\r' ? c : ' ');
            } else if (quote != 0) {
                out.append(c);
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == quote) quote = 0;
            } else if (c == '"' || c == '\'') {
                quote = c; out.append(c);
            } else if (c == '#' || c == '/' && next == '/') {
                line = true; out.append(' ');
                if (c == '/') { out.append(' '); i++; }
            } else if (c == '/' && next == '*') {
                block = true; out.append("  "); i++;
            } else out.append(c);
        }
        if (block) throw new JSONException("mod_info.json 注释未结束");
        return new JSONObject(out.toString());
    }

    public static String version(JSONObject metadata) throws JSONException {
        Object value = metadata.opt("version");
        String result;
        if (value instanceof String s) result = s.trim();
        else if (value instanceof JSONObject v) {
            result = component(v, "major") + "." + component(v, "minor") + "." + component(v, "patch");
        } else return "";
        if (result.length() > 64 || result.chars().anyMatch(Character::isISOControl))
            throw new JSONException("模组版本号无效");
        return result;
    }

    private static String component(JSONObject value, String name) throws JSONException {
        Object part = value.opt(name);
        if (!(part instanceof Number) && !(part instanceof String))
            throw new JSONException("模组版本缺少 " + name);
        String text = part.toString().trim();
        if (text.isEmpty() || !text.matches("[A-Za-z0-9_-]+")) throw new JSONException("模组版本字段无效：" + name);
        return text;
    }
}
