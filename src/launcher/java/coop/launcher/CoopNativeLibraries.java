package coop.launcher;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.List;

final class CoopNativeLibraries {
    private static final String LIBRARY_PATH = "-Djava.library.path=";
    private CoopNativeLibraries() { }

    static void verify(Path root, Path core, String platform, List<String> arguments) throws IOException {
        String configured = null;
        for (String arg : arguments) {
            if (arg.startsWith(LIBRARY_PATH)) configured = arg.substring(LIBRARY_PATH.length());
        }
        if (configured == null || configured.isBlank()) throw new IOException("启动参数未指定原生库目录");
        Path folder = core.resolve(configured.replace('\\', '/')).normalize().toRealPath();
        if (!folder.startsWith(root.toRealPath()) || !Files.isDirectory(folder)) throw new IOException("原生库路径无效");
        List<String> required = switch (platform) {
            case "windows" -> List.of("lwjgl64.dll", "OpenAL64.dll", "jinput-dx8_64.dll", "jinput-raw_64.dll");
            case "linux" -> List.of("liblwjgl64.so", "libopenal64.so", "libjinput-linux64.so");
            case "macos" -> List.of("liblwjgl.jnilib", "openal.dylib", "libjinput-osx.jnilib");
            default -> throw new IOException("未知原生库平台");
        };
        for (String name : required) {
            Path file = folder.resolve(name);
            if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) || Files.size(file) < 64) {
                throw new IOException("缺少或损坏的原生库：" + name);
            }
            try (var in = new java.io.DataInputStream(Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS))) {
                int magic = in.readInt();
                boolean valid = switch (platform) {
                    case "windows" -> (magic >>> 16) == 0x4d5a;
                    case "linux" -> magic == 0x7f454c46 && in.readUnsignedByte() == 2;
                    default -> magic == 0xcafebabe || magic == 0xcafebabf || magic == 0xcffaedfe
                            || magic == 0xfeedfacf || magic == 0xbebafeca || magic == 0xbfbafeca;
                };
                if (!valid) throw new IOException("原生库格式与游戏不匹配：" + name);
            }
        }
    }
}
