package coop.newgame;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.characters.CharacterCreationData;
import com.fs.starfarer.api.Script;
import org.junit.jupiter.api.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopD11DVResourcesTest {
 interface Call{Object run(String n,Object[] a);}
 @SuppressWarnings("unchecked") static <T>T api(Class<T> type,Call c){return (T)java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(self,m,a)->c.run(m.getName(),a==null?new Object[0]:a));}
 @Test void nativeAutofillIsIncludedInTheFinalTotalNotAddedTwice(){
  var q=new HashMap<String,Float>(Map.of("fuel",10365f,"crew",12860f,"supplies",5880f,"metals",13f));
  var cargo=api(CargoAPI.class,(m,a)->switch(m){case "getCommodityQuantity"->q.getOrDefault(a[0],0f);case "getFuel"->q.get("fuel");case "getCrew"->q.get("crew").intValue();case "getSupplies"->q.get("supplies");case "removeCommodity"->{q.merge((String)a[0],-(float)a[1],Float::sum);yield null;}case "addCommodity"->{q.merge((String)a[0],(float)a[1],Float::sum);yield null;}default->null;});
  CoopPerformanceStartResources.apply(cargo);CoopPerformanceStartResources.apply(cargo);assertEquals(Map.of("fuel",6910f,"crew",7190f,"supplies",5870f,"metals",13f),q);
 }
 @Test void repeatedPerformanceChoiceRegistersOnlyOnePostCreationScript(){
  var custom=new HashMap<String,Object>();var scripts=new ArrayList<Script>();var data=api(CharacterCreationData.class,(m,a)->switch(m){case "getCustomData"->custom;case "addScript"->{scripts.add((Script)a[0]);yield null;}default->null;});CoopPerformanceStartResources.register(data);CoopPerformanceStartResources.register(data);assertEquals(1,scripts.size());
 }
}
