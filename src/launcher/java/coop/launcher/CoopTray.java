package coop.launcher;

import java.awt.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import javax.imageio.ImageIO;
import javax.swing.*;

/** Windows notification-area integration; uses the supplied artwork and the existing shutdown path. */
final class CoopTray implements AutoCloseable {
    private TrayIcon icon;
    private CoopSwingTrayMenu popup;
    static CoopSwingTrayMenu menu(Font font,Runnable show,Runnable shutdown) {
        return CoopSwingTrayMenu.create(font,"显示启动器","退出启动器",show,shutdown);
    }
    static BufferedImage artwork() throws java.io.IOException {
        try(var stream=CoopTray.class.getResourceAsStream("/coop/launcher/tray-icon.png")) {
            if(stream==null)throw new java.io.IOException("Launcher icon resource missing");
            var image=ImageIO.read(stream);if(image==null)throw new java.io.IOException("Invalid icon");return image;
        }
    }
    static CoopTray install(JFrame frame,Runnable shutdown) {
        CoopTray tray=new CoopTray();
        try {
            BufferedImage image=artwork();frame.setIconImage(image);
            if(!SystemTray.isSupported())return tray;
            Runnable show=()->SwingUtilities.invokeLater(()->{frame.setVisible(true);frame.setExtendedState(JFrame.NORMAL);frame.toFront();frame.requestFocus();});
            tray.popup=menu(CoopTheme.uiFont(Font.PLAIN,13),show,()->SwingUtilities.invokeLater(shutdown));
            tray.icon=new TrayIcon(image,frame.getTitle());tray.icon.setImageAutoSize(true);
            tray.icon.addMouseListener(tray.popup.triggerListener());
            tray.icon.addActionListener(e->show.run());SystemTray.getSystemTray().add(tray.icon);
            frame.addWindowStateListener(e->{if((e.getNewState()&Frame.ICONIFIED)!=0 && tray.icon!=null)frame.setVisible(false);});
        }catch(java.io.IOException|AWTException|RuntimeException ex){tray.close();}
        return tray;
    }
    @Override public void close(){if(popup!=null)popup.close();if(icon!=null){try{SystemTray.getSystemTray().remove(icon);}catch(RuntimeException ignored){}icon=null;}}
}
