import java.util.*;
import java.lang.reflect.*;
public class Views {
 static String type(Class<?> t) {return t.getCanonicalName();}
 public static void main(String[] argv)throws Exception{
  System.out.println("package coop.career;\n\n/** Generated from public RC8 API method signatures by Views.java. No native behavior is emulated.\n * Unknown projections abort the order before a real inventory can be mutated. */");
  System.out.println("@SuppressWarnings({\"unchecked\",\"rawtypes\",\"deprecation\"})\nfinal class DebrisViews {");
  for(String n:List.of("CampaignFleetAPI","CargoAPI","SectorEntityToken","TextPanelAPI","rules.MemoryAPI","InteractionDialogAPI")){
   var api=Class.forName("com.fs.starfarer.api.campaign."+n);
   System.out.println("    abstract static class "+api.getSimpleName()+" implements "+type(api)+" {");
   var map=new TreeMap<String,Method>();
   for(var m:api.getMethods())if(Modifier.isAbstract(m.getModifiers())){
    var args=new StringJoiner(",");int i=0;
    for(var p:m.getParameterTypes())args.add(type(p)+" p"+(i++));
    var key=m.getName()+"("+args+")";
    var old=map.get(key);if(old==null||old.getReturnType().isAssignableFrom(m.getReturnType()))map.put(key,m);
   }
   for(var e:map.entrySet())System.out.println("        @Override public "+type(e.getValue().getReturnType())+" "+e.getKey()+"{throw new IllegalStateException(\"unexpected RC8 "+e.getValue().getName()+"\");}");
   System.out.println("    }");
  }
  System.out.println("}");
 }
}
