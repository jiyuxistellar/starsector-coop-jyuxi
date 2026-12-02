package coop.launcher;

import javax.imageio.ImageIO;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.IOException;

/** Displays the user's exact artwork with containment, including its border and QR quiet zone. */
final class CoopAppreciationPanel extends JPanel {
    static final String RESOURCE="/coop/launcher/appreciation.png";
    private final BufferedImage artwork;
    CoopAppreciationPanel(){
        setBackground(Color.WHITE);
        try(var in=getClass().getResourceAsStream(RESOURCE)){
            if(in==null)throw new IOException("赞赏图片缺失");artwork=ImageIO.read(in);
            if(artwork==null)throw new IOException("赞赏图片无法读取");
        }catch(IOException ex){throw new IllegalStateException("无法载入赞赏图片",ex);}
        setPreferredSize(new Dimension(620,620));
        getAccessibleContext().setAccessibleName("赞赏图片");
    }
    static Rectangle fit(int width,int height,int imageWidth,int imageHeight){
        if(width<=0||height<=0||imageWidth<=0||imageHeight<=0)return new Rectangle();
        double scale=Math.min((double)width/imageWidth,(double)height/imageHeight);
        int w=Math.max(1,(int)Math.floor(imageWidth*scale)),h=Math.max(1,(int)Math.floor(imageHeight*scale));
        return new Rectangle((width-w)/2,(height-h)/2,w,h);
    }
    @Override protected void paintComponent(Graphics graphics){
        super.paintComponent(graphics);Graphics2D g=(Graphics2D)graphics.create();
        try{var b=fit(getWidth(),getHeight(),artwork.getWidth(),artwork.getHeight());g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,RenderingHints.VALUE_INTERPOLATION_BICUBIC);g.drawImage(artwork,b.x,b.y,b.width,b.height,null);}finally{g.dispose();}
    }
}
