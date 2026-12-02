package coop.launcher;

import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.json.JSONObject;

/** Owns launcher transport selection independently of optional providers. */
final class BrowserTransportSettings {
    private final Path file;
    private JSONObject value;
    BrowserTransportSettings(Path state, JSONObject legacy) throws Exception {
        file=state.resolve("transport.json");
        value=new JSONObject().put("connectionMode",legacy.optString("connectionMode","direct"))
                .put("role",legacy.optString("role","host")).put("port",legacy.optInt("port",7777));
        if(Files.exists(file,LinkOption.NOFOLLOW_LINKS)) {
            try { if(Files.isSymbolicLink(file)||Files.size(file)>4096)throw new Exception();
                JSONObject saved=new JSONObject(Files.readString(file));validate(saved);value=saved;
            } catch(Exception invalid) { value.put("connectionMode","direct"); }
        }
        validate(value);
    }
    static void validate(JSONObject v) throws Exception {
        if(!Set.of("direct","steam","sakura").contains(v.getString("connectionMode"))
                ||!Set.of("host","guest").contains(v.getString("role"))
                ||v.getInt("port")<1||v.getInt("port")>65535)throw new IllegalArgumentException("连接方式配置无效。");
    }
    synchronized JSONObject config() throws Exception {return new JSONObject(value.toString());}
    synchronized void remember(JSONObject room) throws Exception {
        JSONObject next=new JSONObject().put("connectionMode",room.getString("connectionMode"))
                .put("role",room.getString("role")).put("port",room.getInt("port"));validate(next);
        if(Files.isSymbolicLink(file))throw new java.io.IOException("连接方式配置不能为符号链接。");
        CoopAtomicFiles.writeAtomically(file,next.toString().getBytes(StandardCharsets.UTF_8));value=next;
    }
}
