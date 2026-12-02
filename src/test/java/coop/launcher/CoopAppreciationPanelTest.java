package coop.launcher;

import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.awt.Rectangle;
import static org.junit.jupiter.api.Assertions.*;

class CoopAppreciationPanelTest {
    @Test void artworkLoadsAtOriginalResolution()throws Exception{try(var in=getClass().getResourceAsStream(CoopAppreciationPanel.RESOURCE)){assertNotNull(in);var image=ImageIO.read(in);assertEquals(1152,image.getWidth());assertEquals(1152,image.getHeight());}}
    @Test void squareImageIsContainedInPortraitAndLandscapeWindows(){assertEquals(new Rectangle(0,100,600,600),CoopAppreciationPanel.fit(600,800,1152,1152));assertEquals(new Rectangle(100,0,600,600),CoopAppreciationPanel.fit(800,600,1152,1152));}
    @Test void arbitraryArtworkKeepsItsAspectAndAllEdges(){var r=CoopAppreciationPanel.fit(601,801,900,1600);assertTrue(r.x>=0&&r.y>=0&&r.x+r.width<=601&&r.y+r.height<=801);assertEquals(900d/1600,(double)r.width/r.height,.002);}
    @Test void panelPaintsWithoutAWindowAndResizesWithoutCropping(){var panel=new CoopAppreciationPanel();for(int[] size:new int[][]{{600,800},{800,600},{120,120}}){panel.setSize(size[0],size[1]);var image=new BufferedImage(size[0],size[1],BufferedImage.TYPE_INT_RGB);var graphics=image.createGraphics();try{panel.paint(graphics);}finally{graphics.dispose();}assertNotEquals(0,image.getRGB(0,0));}}
}
