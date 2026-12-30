package coop.ui;

import com.fs.starfarer.api.Global;
import org.lwjgl.opengl.GL11;

import java.awt.Color;

/** UI-coordinate canvas. Owns no game view, pause state, object handles or textures. */
public class CoopRemoteControlCanvas {
    private CoopBitmapFont font;

    public float width() { return Global.getSettings().getScreenWidth(); }
    public float height() { return Global.getSettings().getScreenHeight(); }
    public boolean chinese() { return font.hasGlyph('舰'); }

    public void begin() throws Exception {
        if (font == null) {
            font = CoopBitmapFont.load(CoopNativeChineseFonts.hudAsset("graphics/fonts/insignia15LTaa.fnt"));
            if (font == null || font.textureId() <= 0 || !font.hasGlyph('A'))
                throw new IllegalStateException("remote control font unavailable");
        }
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_COLOR_BUFFER_BIT);
        try {
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glDisable(GL11.GL_DEPTH_TEST);
            GL11.glDisable(GL11.GL_SCISSOR_TEST);
            GL11.glDisable(GL11.GL_CULL_FACE);
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        } catch (RuntimeException | LinkageError ex) {
            end();
            throw ex;
        }
    }

    public void end() { GL11.glPopAttrib(); }

    private static void color(Color tint) {
        GL11.glColor4ub((byte)tint.getRed(), (byte)tint.getGreen(), (byte)tint.getBlue(), (byte)tint.getAlpha());
    }

    public void line(float x, float y, float x2, float y2, Color tint) {
        color(tint);
        GL11.glBegin(GL11.GL_LINES);
        GL11.glVertex2f(x,y);
        GL11.glVertex2f(x2,y2);
        GL11.glEnd();
    }

    public void fill(float x, float y, float w, float h, Color tint) {
        color(tint);
        GL11.glRectf(x,y,x+w,y+h);
    }

    public void text(float x, float y, float maxWidth, String value, Color tint) {
        int n = Math.min(value.length(), 128);
        while (n > 0 && font.width(value.substring(0,n)) > maxWidth) n--;
        font.draw(value.substring(0,n),x,y,tint);
    }
}
