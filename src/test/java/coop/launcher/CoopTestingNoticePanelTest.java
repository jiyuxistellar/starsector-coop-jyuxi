package coop.launcher;
import org.junit.jupiter.api.Test;
import javax.swing.*;
import java.awt.*;
import java.awt.image.BufferedImage;
import static org.junit.jupiter.api.Assertions.*;
class CoopTestingNoticePanelTest {
 @Test void exactUserTextIsPresentAndReadableWithoutEditing() throws Exception {
  SwingUtilities.invokeAndWait(()->{
   var panel=new CoopTestingNoticePanel();var text=(JTextArea)panel.getComponent(0);
   assertEquals("准备好与星海重逢。整理你的航行配置。下一次远航从这里开始。群星之间，不再独自远航。\n本模组并非售卖模组。如果遇到了有人售卖给你的话，看到此文字请去找他退款。\n本模组还在持续开发中，敬请期待。",text.getText());
   assertFalse(text.isEditable());assertTrue(text.getLineWrap());assertFalse(text.isOpaque());
  });
 }
 @Test void textFitsNarrowAndScaledLayoutsAndRendersPreview() throws Exception {
  SwingUtilities.invokeAndWait(()->{
   for(int size:new int[]{12,18,24}){
    var panel=new CoopTestingNoticePanel();var text=(JTextArea)panel.getComponent(0);
    text.setFont(new Font(Font.DIALOG,Font.PLAIN,size));panel.setSize(776,200);panel.setSize(776,panel.getPreferredSize().height);panel.doLayout();
    try {var last=text.modelToView2D(text.getDocument().getLength());assertNotNull(last);assertTrue(last.getMaxY()<=text.getHeight(),"notice must not clip at font size "+size);}catch(javax.swing.text.BadLocationException ex){throw new AssertionError(ex);}
    var image=new BufferedImage(776,panel.getHeight(),BufferedImage.TYPE_INT_RGB);var g=image.createGraphics();g.setColor(Color.WHITE);g.fillRect(0,0,image.getWidth(),image.getHeight());panel.paint(g);g.dispose();
    if(size==18)try{var path=java.nio.file.Path.of("reports/D11BO/launcher_notice_preview.png");java.nio.file.Files.createDirectories(path.getParent());javax.imageio.ImageIO.write(image,"png",path.toFile());}catch(java.io.IOException ex){throw new AssertionError(ex);}
   }
  });
 }
}
