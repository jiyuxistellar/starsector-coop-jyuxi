package coop.campaign;
import org.junit.jupiter.api.Test;
import java.util.*;
import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.campaign.CoopHostBountySync.*;

class CoopD11ASBountyTest {
 interface Call{Object apply(String name,Object[] args);}
 @SuppressWarnings("unchecked") static <T>T api(Class<T> type,Call call){return (T)java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(self,m,args)->{if(m.getDeclaringClass()==Object.class)return switch(m.getName()){case "hashCode"->System.identityHashCode(self);case "equals"->self==args[0];default->type.getSimpleName();};Object v=call.apply(m.getName(),args==null?new Object[0]:args);if(v!=null||!m.getReturnType().isPrimitive())return v;if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==float.class)return 0f;if(m.getReturnType()==int.class)return 0;if(m.getReturnType()==long.class)return 0L;return null;});}

 static Row row(String id){return new Row(id,"悬赏 中文","fleet-1","system-1","planet-1",150000,30);}
 @Test void descriptorsPreserveTargetFleetLocationClueAndPayout(){var list=List.of(row("bounty:fleet-1"));assertEquals(list,decode(encode(list)));}
 @Test void duplicateBountyIdsAreRejected(){String one=encode(List.of(row("same")));assertThrows(IllegalArgumentException.class,()->decode(one.substring(0,one.length()-1)+","+one.substring(1)));}
 @Test void hostileHugeRowsAndNegativeRewardsAreRejected(){assertThrows(IllegalArgumentException.class,()->new Row("id","t","f","l","c",-1,3));assertThrows(IllegalArgumentException.class,()->new Row("id","t","f","l","c",3,Float.NaN));assertThrows(IllegalArgumentException.class,()->decode(" ".repeat(96001)));}
 @Test void tooManyRowsAreRejected(){assertThrows(IllegalArgumentException.class,()->encode(Collections.nCopies(129,row("same"))));}
 @Test void repeatedSnapshotsUpdateExistingIntelAndRemovalEndsListing(){List<IntelInfoPlugin> list=new ArrayList<>();var manager=api(IntelManagerAPI.class,(m,a)->{if(m.equals("getIntel"))return list;if(m.equals("addIntel"))list.add((IntelInfoPlugin)a[0]);if(m.equals("removeIntel"))list.remove(a[0]);return null;});var sector=api(SectorAPI.class,(m,a)->m.equals("getIntelManager")?manager:null);reconcile(sector,List.of(row("one")));var first=list.get(0);reconcile(sector,List.of(new Row("one","updated","fleet-1","system-1","planet-1",1,5)));assertEquals(1,list.size());assertSame(first,list.get(0));assertEquals("updated（共享悬赏）",((Mirror)first).getName());var previous=Global.getSector();try{var clock=api(CampaignClockAPI.class,(m,a)->null);Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getClock")?clock:null));assertTrue(((Mirror)first).getIntelTags(null).contains(com.fs.starfarer.api.impl.campaign.ids.Tags.INTEL_BOUNTY));}finally{Global.setSector(previous);}reconcile(sector,List.of());assertTrue(list.isEmpty());}
 @Test void emptyHostDoesNotInventNpcTargets(){assertTrue(targets(null).isEmpty());assertTrue(capture(null).isEmpty());}
 @Test void invalidSnapshotCannotPartiallyChangeIntel(){List<IntelInfoPlugin> list=new ArrayList<>();var manager=api(IntelManagerAPI.class,(m,a)->{if(m.equals("getIntel"))return list;if(m.equals("addIntel"))list.add((IntelInfoPlugin)a[0]);return null;});var sector=api(SectorAPI.class,(m,a)->m.equals("getIntelManager")?manager:null);reconcile(sector,List.of(row("one")));assertThrows(IllegalArgumentException.class,()->reconcile(sector,decode("[{bad]")));assertEquals(1,list.size());}
}
