package coop.launcher;

import org.json.JSONObject;
import java.util.Map;

/**
 * Game-management boundary consumed by the local browser transport.
 *
 * <p>The implementation owns game files, validation and native processes. The
 * bridge owns HTTP, authentication and explicit operation confirmation. Keep
 * these related operations together rather than creating a port per endpoint.
 * Implementations return fresh response objects; callers may add API metadata.
 */
public interface BrowserGameOperations {
    JSONObject progress() throws Exception;
    JSONObject status() throws Exception;
    JSONObject verify() throws Exception;
    JSONObject logs(int maxLines) throws Exception;
    JSONObject roomStatus() throws Exception;
    JSONObject detect(String path) throws Exception;
    JSONObject install(boolean includeOptional) throws Exception;
    JSONObject rollback() throws Exception;
    JSONObject launch() throws Exception;
    default JSONObject launchSakuraGuest(String host, int port) throws Exception { return launch(); }
    /** Managed, launch-only tunnel settings; older backends must fail closed. */
    default JSONObject launchWithNetwork(Map<String,String> properties) throws Exception {
        if (properties == null || !properties.isEmpty())
            throw new UnsupportedOperationException("当前后端不支持 Steam 联机启动参数");
        return launch();
    }
    JSONObject openLogFolder() throws Exception;
    JSONObject exportLogs(boolean includeSave) throws Exception;
    /** Optional local file-manager integration; a diagnostic export remains saved if unsupported. */
    default JSONObject revealExport(String filename) throws Exception {
        throw new UnsupportedOperationException("当前后端未提供报告文件夹打开功能；可复制本机路径手动打开");
    }
}
