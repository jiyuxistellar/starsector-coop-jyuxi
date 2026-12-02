package coop.launcher;

import java.awt.*;
import java.net.URI;
import java.nio.file.Path;
import javax.imageio.ImageIO;

/** Optional operating-system tray. All launcher panels remain in the browser. */
final class BrowserTray implements AutoCloseable {
    private TrayIcon icon;
    private CoopSwingTrayMenu popup;
    private final java.util.concurrent.atomic.AtomicBoolean closed=new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean opening=new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean stopping=new java.util.concurrent.atomic.AtomicBoolean();
    static Font menuFont() { return CoopTheme.uiFont(Font.PLAIN,13); }
    static CoopSwingTrayMenu menu(Font font,Runnable show,Runnable stop) {
        return CoopSwingTrayMenu.create(font,"打开星际共航启动器","退出桥接服务（游戏继续运行）",show,stop);
    }
    static BrowserTray install(String url,Path artwork,Runnable stop) {
        BrowserTray tray=new BrowserTray();
        try {
            if(GraphicsEnvironment.isHeadless()||!SystemTray.isSupported())return tray;
            Image image=ImageIO.read(artwork.toFile());if(image==null)return tray;
            tray.popup=menu(menuFont(),()->tray.show(url),()->{
                if(!tray.closed.get()&&tray.stopping.compareAndSet(false,true))new Thread(stop,"coop-bridge-exit").start();
            });
            tray.icon=new TrayIcon(image,"星际共航浏览器启动器");
            tray.icon.setImageAutoSize(true);tray.icon.addActionListener(e->tray.show(url));
            tray.icon.addMouseListener(tray.popup.triggerListener());
            SystemTray.getSystemTray().add(tray.icon);
        }catch(Exception|LinkageError e){tray.close();System.out.println("系统托盘不可用；桥接服务继续运行。");}
        return tray;
    }
    private void show(String url) {
        if(closed.get()||!opening.compareAndSet(false,true))return;
        Thread worker=new Thread(()->{try{if(!closed.get())open(url);}finally{opening.set(false);}},"coop-browser-open");
        worker.setDaemon(true);worker.start();
    }
    static boolean open(String url) {
        try {
            URI uri=URI.create(url);
            if(!"http".equals(uri.getScheme()) || !"127.0.0.1".equals(uri.getHost()) || uri.getPort()<1
                    || uri.getRawUserInfo()!=null || uri.getRawQuery()!=null || uri.getRawFragment()!=null
                    || !(uri.getRawPath().isEmpty() || uri.getRawPath().equals("/")))return false;
            if(Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                try{Desktop.getDesktop().browse(uri);return true;}catch(Exception ignored){}
            }
            String platform=BrowserPlatform.currentPlatform();
            String[] command=switch(platform) {
                case "windows" -> new String[]{"rundll32.exe","url.dll,FileProtocolHandler",url};
                case "macos" -> new String[]{"/usr/bin/open",url};
                case "linux" -> new String[]{"xdg-open",url};
                default -> null;
            };
            if(command==null)return false;
            Process process=new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            // A successfully invoked browser helper may live with the browser or exit at once.
            return !process.waitFor(2,java.util.concurrent.TimeUnit.SECONDS) || process.exitValue()==0;
        }catch(Exception|LinkageError ignored){return false;}
    }
    @Override public void close(){if(!closed.compareAndSet(false,true))return;if(popup!=null)popup.close();if(icon!=null){try{SystemTray.getSystemTray().remove(icon);}catch(RuntimeException ignored){}icon=null;}}
}
