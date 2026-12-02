package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.*;
import exerelin.campaign.intel.merc.MercContractIntel;
import org.junit.jupiter.api.Test;
import java.lang.reflect.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopNexTerminalCaptureTest {
    // Constructorless API fixture, never presented as a running Nex campaign.
    public static class Contract extends MercContractIntel {
        boolean ended,ending;
        public Contract(){super("unused-test-constructor");}
        @Override public boolean isEnded(){return ended;}
        @Override public boolean isEnding(){return ending;}
    }
    static Contract fixture()throws Exception{
        Class<?> c=Class.forName("sun.misc.Unsafe");Field field=c.getDeclaredField("theUnsafe");field.setAccessible(true);
        return (Contract)c.getMethod("allocateInstance",Class.class).invoke(field.get(null),Contract.class);
    }
    static SectorAPI sector(Map<String,Object> data,List<IntelInfoPlugin> intel){
        var manager=(IntelManagerAPI)Proxy.newProxyInstance(IntelManagerAPI.class.getClassLoader(),new Class[]{IntelManagerAPI.class},(p,m,a)->m.getName().equals("getIntel")?intel:null);
        return (SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},(p,m,a)->switch(m.getName()){case "getPersistentData"->data;case "getIntelManager"->manager;default->null;});
    }
    @Test void removalBetweenPollsStillCapturesTheKnownNativeObjectAfterItEnds()throws Exception{
        var data=new HashMap<String,Object>();var list=new ArrayList<IntelInfoPlugin>();Contract contract=fixture();list.add(contract);var sector=sector(data,list);var journal=new CoopNexEventJournal(data,true);
        new CoopNexTerminalCapture().capture(sector,journal);assertEquals(0,journal.cursor());list.clear();contract.ended=true;
        new CoopNexTerminalCapture().capture(sector,journal);assertEquals(1,journal.cursor());assertEquals("MERC_CONTRACT",journal.events().get(0).domain());assertTrue(((Map<?,?>)data.get(CoopNexTerminalCapture.REFS)).isEmpty());
    }
    @Test void disappearingOrEndingDoesNotInventCompletionOrRewards()throws Exception{
        var data=new HashMap<String,Object>();var list=new ArrayList<IntelInfoPlugin>();Contract contract=fixture();list.add(contract);contract.ending=true;var sector=sector(data,list);var journal=new CoopNexEventJournal(data,true);var capture=new CoopNexTerminalCapture();capture.capture(sector,journal);list.clear();capture.capture(sector,journal);assertTrue(journal.events().isEmpty());assertEquals(1,((Map<?,?>)data.get(CoopNexTerminalCapture.REFS)).size());
    }
    @Test void repeatedNativeEndedObjectKeepsOneStableEvent()throws Exception{var data=new HashMap<String,Object>();Contract c=fixture();c.ended=true;var sector=sector(data,new ArrayList<>(List.of(c)));var journal=new CoopNexEventJournal(data,true);for(int i=0;i<4;i++)new CoopNexTerminalCapture().capture(sector,journal);assertEquals(1,journal.cursor());}
    @Test void trackedNexTypesExposeTheActualEndedApi()throws Exception{for(String name:CoopNexTerminalCapture.nativeTypes()){var c=Class.forName(name,false,getClass().getClassLoader());assertNotNull(c.getMethod("isEnded"));}}
    @Test void journalRoundTripsThroughTheGamesActualXStream(){var data=new LinkedHashMap<String,Object>();var h=new CoopNexEventJournal(data,true);h.append("GROUND","one","地面战","VICTORY");var xs=new com.thoughtworks.xstream.XStream(new com.thoughtworks.xstream.io.xml.DomDriver());Object restored=xs.fromXML(xs.toXML(data));@SuppressWarnings("unchecked")var journal=new CoopNexEventJournal((Map<String,Object>)restored,true);assertEquals(h.events(),journal.events());assertEquals(h.stream(),journal.stream());}
}
