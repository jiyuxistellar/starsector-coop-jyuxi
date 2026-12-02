package coop.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import coop.util.CoopLog;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.List;
import org.lwjgl.BufferUtils;
import org.lwjgl.opengl.GL11;

/** Adds the co-op UI's Chinese glyphs only to positively identified stock RC8 bitmap fonts. */
public final class CoopNativeChineseFonts {
    private static final String SUPPLEMENT = "graphics/coop/cjk/";
    private static final String STOCK = "graphics/fonts/";
    private record FontRegistry(String className, String registerMethod) {}
    // Each pair is the actual target of SettingsAPI.loadFont in a supported RC8 engine.
    private static final List<FontRegistry> RC8_REGISTRIES = List.of(
            new FontRegistry("com.fs.graphics.super.D", "super"),
            new FontRegistry("com.fs.graphics.A.D", "super"),
            new FontRegistry("com.fs.graphics.A.String", "o00000"));
    // The native font registry, like the texture registry, belongs to the application GL context.
    private static Map<String,String> installed = Map.of();

    private CoopNativeChineseFonts() {}

    public static void install() {
        SettingsAPI settings = Global.getSettings();
        if (settings == null) return;
        Map<String,String> current = new HashMap<>();
        try {
            MethodHandle register = null;
            for (String row : settings.loadText(SUPPLEMENT + "fonts.txt").lines().toList()) {
                if (row.isBlank()) continue;
                String[] f = row.trim().split("\\s+");
                String stock = STOCK + f[0] + ".fnt";
                String asset = SUPPLEMENT + f[0] + ".fnt";
                try {
                    if (!matchesStock(settings.loadText(stock), f[1])) continue;
                    if (register == null) {
                        register = fontRegistration(settings.getClass().getClassLoader());
                    }
                    preparePage(settings, STOCK + f[2], SUPPLEMENT + "coop_" + f[0] + ".png",
                            Integer.parseInt(f[3]), Integer.parseInt(f[4]), Integer.parseInt(f[5]), Integer.parseInt(f[6]));
                    register.invokeExact(stock, asset);
                    current.put(stock, asset);
                } catch (VirtualMachineError | ThreadDeath fatal) {
                    throw fatal;
                } catch (Throwable unavailable) {
                    CoopLog.warn(CoopNativeChineseFonts.class, "Coop could not extend native bitmap font " + stock, unavailable);
                }
            }
        } catch (Exception | LinkageError unavailable) {
            CoopLog.warn(CoopNativeChineseFonts.class, "Coop native bitmap font fallback unavailable", unavailable);
        }
        installed = Map.copyOf(current);
        if (!installed.isEmpty()) CoopLog.info(CoopNativeChineseFonts.class,
                "Coop extended " + installed.size() + " stock native bitmap fonts for Chinese campaign text");
    }

    static MethodHandle fontRegistration(ClassLoader loader) throws ReflectiveOperationException {
        var signature = MethodType.methodType(void.class, String.class, String.class);
        for (FontRegistry candidate : RC8_REGISTRIES) {
            try {
                var registry = Class.forName(candidate.className(), false, loader);
                return MethodHandles.publicLookup().findStatic(registry, candidate.registerMethod(), signature);
            } catch (ClassNotFoundException | NoSuchMethodException otherBuild) {
                // The shipped RC8 engines use different names for this two-argument registration call.
            }
        }
        throw new NoSuchMethodException("No supported RC8 bitmap font registration method");
    }

    static String hudAsset(String path) {
        return installed.getOrDefault(path,path);
    }

    static boolean matchesStock(String text, String expected) throws java.security.NoSuchAlgorithmException {
        // Game resource readers may normalize newlines or retain the UTF-8 BOM.
        String normal = text.replace("\uFEFF","").lines().map(String::trim)
                .filter(s -> !s.isEmpty()).collect(java.util.stream.Collectors.joining("\n"));
        return expected.equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(normal.getBytes(StandardCharsets.UTF_8))));
    }

    private static void preparePage(SettingsAPI settings, String stock, String extended,
                                    int stockWidth, int stockHeight, int width, int height) throws Exception {
        int binding = GL11.glGetInteger(GL11.GL_TEXTURE_BINDING_2D);
        GL11.glPushClientAttrib(GL11.GL_CLIENT_PIXEL_STORE_BIT);
        try {
            settings.loadTexture(stock);
            settings.loadTexture(extended);
            int src = settings.getSprite(stock).getTextureId();
            int dst = settings.getSprite(extended).getTextureId();
            if (src <= 0 || dst <= 0 || src == dst) throw new IllegalStateException("Missing native texture");
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, src);
            int sw = dimension(GL11.GL_TEXTURE_WIDTH), sh = dimension(GL11.GL_TEXTURE_HEIGHT);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, dst);
            int dw = dimension(GL11.GL_TEXTURE_WIDTH), dh = dimension(GL11.GL_TEXTURE_HEIGHT);
            // Both pages must have the same image scale, including RC8's low-resolution mode.
            if (sw <= 0 || sh <= 0 || sw > stockWidth || sh > stockHeight ||
                    (long) sw * width != (long) dw * stockWidth ||
                    (long) sh * height != (long) dh * stockHeight)
                throw new IllegalStateException("Incompatible native bitmap page sizes " + sw+"x"+sh+" and "+dw+"x"+dh);
            ByteBuffer rgba = BufferUtils.createByteBuffer(Math.multiplyExact(Math.multiplyExact(sw,sh),4));
            for (int flag : new int[]{GL11.GL_PACK_ROW_LENGTH,GL11.GL_PACK_SKIP_ROWS,GL11.GL_PACK_SKIP_PIXELS,
                    GL11.GL_UNPACK_ROW_LENGTH,GL11.GL_UNPACK_SKIP_ROWS,GL11.GL_UNPACK_SKIP_PIXELS}) GL11.glPixelStorei(flag,0);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT,1);
            GL11.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT,1);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, src);
            GL11.glGetTexImage(GL11.GL_TEXTURE_2D,0,GL11.GL_RGBA,GL11.GL_UNSIGNED_BYTE,rgba);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D,dst);
            // Font metrics count rows down from the top. OpenGL numbers rows up from the bottom.
            GL11.glTexSubImage2D(GL11.GL_TEXTURE_2D,0,0,dh-sh,sw,sh,GL11.GL_RGBA,GL11.GL_UNSIGNED_BYTE,rgba);
        } finally {
            GL11.glPopClientAttrib();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D,binding);
        }
    }

    private static int dimension(int property) {
        return GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D,0,property);
    }
}
