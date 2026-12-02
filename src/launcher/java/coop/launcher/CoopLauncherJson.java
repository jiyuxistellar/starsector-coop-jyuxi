package coop.launcher;

import org.json.JSONException;
import org.json.JSONObject;

/** Reads JSON files written by either the game or a UTF-8 editor that emits a BOM. */
final class CoopLauncherJson {
    private CoopLauncherJson() { }

    static boolean hasUtf8Bom(String text) {
        return text != null && text.startsWith("\uFEFF");
    }

    static JSONObject parse(String text) throws JSONException {
        return new JSONObject(hasUtf8Bom(text) ? text.substring(1) : text);
    }
}
