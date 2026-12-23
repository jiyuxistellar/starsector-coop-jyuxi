package coop.compat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import org.junit.jupiter.api.*;
import java.util.*;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DWNativeOptionsTest {
 static <T>T raw(Class<T> c)throws Exception{var f=sun.misc.Unsafe.class.getDeclaredField("theUnsafe");f.setAccessible(true);return (T)((sun.misc.Unsafe)f.get(null)).allocateInstance(c);}
 @Test void actualNativePanelReportsAPlainExistingOptionAsHavingAConfirmation()throws Exception{
  var cls=Class.forName("com.fs.starfarer.ui.newui.OoOO");var panel=(OptionPanelAPI)raw(cls);
  var row=Class.forName("com.fs.starfarer.ui.newui.OoOO$o").getConstructor(String.class,Object.class,java.awt.Color.class,String.class).newInstance("让他们走",OptionId.LET_THEM_GO,java.awt.Color.WHITE,null);
  var key=raw(Class.forName("com.fs.starfarer.ui.n"));var map=new IdentityHashMap<Object,Object>();map.put(key,row);var field=cls.getDeclaredField(coop.Rc8Fixture.name("void.String$if","ØÒØO00"));field.setAccessible(true);field.set(panel,map);
  assertTrue(panel.hasOption(OptionId.LET_THEM_GO));assertTrue(panel.optionHasConfirmDelegate(OptionId.LET_THEM_GO),"native lookup does not examine a confirmation delegate");
  var nativePlugin=raw(FleetInteractionDialogPluginImpl.class);var wrapper=new CoopFleetInteractionDialogWrapper(nativePlugin,null);wrapper.attachExisting(api(InteractionDialogAPI.class,(m,a)->m.equals("getOptionPanel")?panel:null));
  assertTrue(wrapper.canRelayContinuationOption(OptionId.LET_THEM_GO));var forced=Class.forName("com.fs.starfarer.ui.newui.OoOO$o").getConstructor(String.class,Object.class,java.awt.Color.class,String.class).newInstance("强行交战",OptionId.FORCE_ENGAGE,java.awt.Color.WHITE,null);map.put(raw(Class.forName("com.fs.starfarer.ui.n")),forced);assertFalse(wrapper.canRelayContinuationOption(OptionId.FORCE_ENGAGE),"non-whitelisted confirmed/story choice remains protected");
 }
}
