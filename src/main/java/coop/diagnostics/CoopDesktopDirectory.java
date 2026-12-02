package coop.diagnostics;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/** Resolves the player's actual Desktop. No shell configuration is executed or hidden fallback used. */
public final class CoopDesktopDirectory {
    private static final int CONFIG_LIMIT = 65536;
    private static final Pattern DESKTOP = Pattern.compile("^\\s*XDG_DESKTOP_DIR\\s*=\\s*\"((?:[^\"\\\\]|\\\\.)*)\"\\s*(?:#.*)?$");
    private CoopDesktopDirectory() { }

    public static Path directory() throws IOException {
        String platform = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        String homeValue = System.getProperty("user.home", "");
        if (homeValue.isBlank()) throw new IOException("无法找到桌面：系统未提供用户目录");
        Path home = Path.of(homeValue).toAbsolutePath().normalize();
        String known = "";
        if (platform.startsWith("windows")) {
            try { known = windowsDesktop(); }
            catch (IOException | RuntimeException unavailable) {
                throw new IOException("无法读取 Windows 实际桌面位置，报告未改存到其他文件夹", unavailable);
            }
        }
        String config = "";
        if (!platform.startsWith("windows") && !platform.contains("mac")) {
            String configured = System.getenv("XDG_CONFIG_HOME");
            Path folder = configured != null && !configured.isBlank() && Path.of(configured).isAbsolute()
                    ? Path.of(configured) : home.resolve(".config");
            Path file = folder.resolve("user-dirs.dirs");
            if (Files.exists(file)) {
                if (!Files.isRegularFile(file) || Files.size(file) > CONFIG_LIMIT)
                    throw new IOException("无法读取桌面位置：XDG 配置不是普通文件或过大");
                config = Files.readString(file, StandardCharsets.UTF_8);
            }
        }
        Path selected = select(platform, home, known, config);
        try {
            Path real = selected.toRealPath();
            if (!Files.isDirectory(real, LinkOption.NOFOLLOW_LINKS)) throw new IOException("桌面不是目录");
            return real;
        } catch (IOException failure) {
            throw new IOException("无法保存到桌面：" + selected + "；请检查桌面是否可访问，未改存到其他文件夹", failure);
        }
    }

    /** Pure location policy; Windows input is an OS Known Folder response, not a client request. */
    public static Path select(String platform, Path home, String knownWindowsDesktop, String xdgConfig) throws IOException {
        String os = platform.toLowerCase(Locale.ROOT);
        Path selected;
        if (os.startsWith("windows")) {
            if (knownWindowsDesktop == null || knownWindowsDesktop.isBlank())
                throw new IOException("Windows 未能提供实际桌面位置，未改存到其他文件夹");
            selected = Path.of(knownWindowsDesktop.strip().replace("\ufeff", ""));
        } else if (os.contains("mac")) selected = home.resolve("Desktop");
        else {
            selected = home.resolve("Desktop");
            for (String line : (xdgConfig == null ? "" : xdgConfig).split("\\R")) {
                if (!line.stripLeading().startsWith("XDG_DESKTOP_DIR")) continue;
                var match = DESKTOP.matcher(line);
                if (!match.matches()) throw new IOException("桌面 XDG 配置格式无效，不会执行其中的命令");
                String raw = match.group(1);
                if (raw.contains("`") || raw.contains("$(") || raw.indexOf('\0') >= 0)
                    throw new IOException("桌面 XDG 配置包含不支持的表达式");
                String value = raw.replace("\\\"", "\"").replace("\\\\", "\\");
                if (value.equals("$HOME") || value.equals("${HOME}")) value = home.toString();
                else if (value.startsWith("$HOME/")) value = home.resolve(value.substring(6)).toString();
                else if (value.startsWith("${HOME}/")) value = home.resolve(value.substring(8)).toString();
                if (value.contains("$")) throw new IOException("桌面 XDG 配置包含未知变量");
                selected = Path.of(value); break;
            }
        }
        if (!selected.isAbsolute() || !os.startsWith("windows")
                && selected.toAbsolutePath().normalize().equals(home.toAbsolutePath().normalize()))
            throw new IOException("桌面位置无效或已被系统禁用，未改存到用户目录");
        return selected.toAbsolutePath().normalize();
    }

    private static String windowsDesktop() throws IOException {
        Path output = Files.createTempFile("coop-desktop-", ".txt");
        Process process = null;
        try {
            // A fixed, noninteractive .NET Known Folder query handles Desktop redirection/OneDrive.
            String command = "[Console]::OutputEncoding=[Text.UTF8Encoding]::new($false);"
                    + "[Environment]::GetFolderPath([Environment+SpecialFolder]::DesktopDirectory)";
            process = new ProcessBuilder("powershell.exe", "-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", command)
                    .redirectOutput(output.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            if (!process.waitFor(4, TimeUnit.SECONDS)) { process.destroyForcibly(); throw new IOException("Windows 桌面位置查询超时"); }
            if (process.exitValue() != 0 || Files.size(output) > CONFIG_LIMIT) throw new IOException("Windows 桌面位置查询失败");
            return Files.readString(output, StandardCharsets.UTF_8).strip();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt(); throw new IOException("桌面位置查询已取消", interrupted);
        } finally {
            if (process != null && process.isAlive()) {
                process.destroyForcibly();
                try { process.waitFor(250, TimeUnit.MILLISECONDS); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            }
            try { Files.deleteIfExists(output); }
            catch (IOException stillOpen) { output.toFile().deleteOnExit(); }
        }
    }
}
