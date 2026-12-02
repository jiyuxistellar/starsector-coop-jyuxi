package coop.campaign;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.*;
import com.fs.starfarer.api.ui.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.campaign.CoopD11ASBountyTest.api;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DPHostNavigationTest {
 @Test void hostIndexPreservesNativeIntelAndScriptsAndRemovesOnlyItself(){
  var list=new ArrayList<IntelInfoPlugin>();var nativeIntel=api(IntelInfoPlugin.class,(m,a)->null);list.add(nativeIntel);
  var manager=api(IntelManagerAPI.class,(m,a)->switch(m){case "getIntel"->new ArrayList<>(list);case "addIntel"->{list.add((IntelInfoPlugin)a[0]);yield null;}case "removeIntel"->{list.remove(a[0]);yield null;}default->null;});
  var sector=api(SectorAPI.class,(m,a)->switch(m){case "getIntelManager"->manager;case "removeScript"->throw new AssertionError("host native bounty script must remain");default->null;});
  var rows=List.of(CoopD11AUBountyTest.rich());CoopHostBountySync.reconcileHost(sector,rows);CoopHostBountySync.reconcileHost(sector,rows);
  assertEquals(2,list.size());assertSame(nativeIntel,list.get(0));var nav=(CoopHostBountySync.Navigator)list.get(1);assertEquals("联合悬赏导航",nav.getName());
  CoopHostBountySync.reconcileHost(sector,List.of());assertEquals(List.of(nativeIntel),list);
 }
 @Test void hostClickUsesSameLocalPublishedClueAsGuestWithoutMutatingWorld(){
  var old=Global.getSector();try{
   var location=api(StarSystemAPI.class,(m,a)->m.equals("getId")?"sys":null);
   var clue=api(SectorEntityToken.class,(m,a)->m.equals("getContainingLocation")?location:null);var courses=new ArrayList<Object>();
   Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getEntityById"->"planet".equals(a[0])?clue:null;case "getAllLocations","getStarSystems"->List.of(location);case "layInCourseFor"->{courses.add(a[0]);yield null;}default->null;}));
   var row=CoopD11AUBountyTest.rich();var nav=new CoopHostBountySync.Navigator(List.of(row));nav.buttonPressConfirmed(CoopHostBountySync.Navigator.PREFIX+row.id(),null);
   new CoopHostBountySync.Mirror(row).buttonPressConfirmed(CoopHostBountySync.Mirror.NAVIGATE,null);assertEquals(List.of(clue,clue),courses);
   nav.buttonPressConfirmed(CoopHostBountySync.Navigator.PREFIX+"removed",null);assertEquals(2,courses.size());
   assertFalse(nav.doesButtonHaveConfirmDialog(CoopHostBountySync.Navigator.PREFIX+row.id()));
   var xml=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver()).toXML(nav);assertFalse(xml.contains("<cached>"));
  }finally{Global.setSector(old);coop.fleet.CoopLocations.invalidate();}
 }
 @Test void missingLocationDisablesHostButtonAndGuestButtonLabelRemainsUnchanged(){
  var old=Global.getSector();try{Global.setSector(null);List<String> labels=new ArrayList<>();List<Boolean> enabled=new ArrayList<>();
   var button=api(ButtonAPI.class,(m,a)->{if(m.equals("setEnabled"))enabled.add((Boolean)a[0]);return null;});
   var tooltip=api(TooltipMakerAPI.class,(m,a)->{if(m.equals("addButton")){labels.add((String)a[0]);return button;}return null;});
   var row=CoopD11AUBountyTest.rich();new CoopHostBountySync.Navigator(List.of(row)).createSmallDescription(tooltip,260,800);
   new CoopHostBountySync.Mirror(row).createSmallDescription(tooltip,260,800);assertEquals(List.of("一键导航","设为导航目标"),labels);assertEquals(List.of(false,false),enabled);
  }finally{Global.setSector(old);coop.fleet.CoopLocations.invalidate();}
 }
}
