package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import coop.ui.CoopBitmapFont;
import coop.util.CoopLog;
import java.awt.Color;

/** Small battle-owned counter for deployment and the time before a local flagship exists. */
final class CoopDeploymentPointsHud {
    private static final Color TEXT = new Color(150, 220, 255, 245);
    private CoopBitmapFont font;
    private boolean attempted, unavailable;

    void clear() { font = null; attempted = unavailable = false; }

    void render(CombatEngineAPI engine, String text) {
        if (unavailable || engine == null || text == null || text.isBlank() || Global.getSettings() == null) return;
        try {
            if (!attempted) {
                attempted = true;
                font = CoopBitmapFont.load("graphics/fonts/insignia15LTaa.fnt");
            }
            if (font == null) return;
            float width = Global.getSettings().getScreenWidth();
            float height = Global.getSettings().getScreenHeight();
            // ASCII DP label also works with the original non-Chinese font atlas.
            font.draw(text, Math.max(16, (width - font.width(text)) / 2), height - 70, TEXT);
        } catch (Exception | LinkageError ex) {
            unavailable = true;
            CoopLog.warn(getClass(), "Coop extra deployment counter unavailable; native bar and ship status retained", ex);
        }
    }
}
