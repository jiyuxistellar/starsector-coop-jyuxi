package coop.fleet;

import com.fs.graphics.util.Fader;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** Calls the delivered adapter through the supplied engine's actual script restriction filter. */
class CoopCampaignRing281Test {
    @ParameterizedTest
    @ValueSource(ints={2,3,4})
    void actualScriptFilterAllowsSteadyPlayerRingsAcrossMovementPauseAndProtectionRefresh(int players) throws Throwable {
        Class<?> settings=Class.forName("com.fs.starfarer.settings.StarfarerSettings");
        var savedFields=new ArrayList<Field>();var savedValues=new ArrayList<Object>();
        try {
            for(Field field:settings.getDeclaredFields())if(Modifier.isStatic(field.getModifiers())&&field.getType()==JSONObject.class){
                field.setAccessible(true);savedFields.add(field);savedValues.add(field.get(null));field.set(null,new JSONObject("{\"devMode\":false}"));
            }
            ClassLoader parent=getClass().getClassLoader();
            Class<?> filterType=null;
            for(String name:new String[]{"new","B","OoOO"})try{
                Class<?> candidate=Class.forName("com.fs.starfarer.loading.scripts."+name);
                if(ClassLoader.class.isAssignableFrom(candidate)){candidate.getConstructor(ClassLoader.class);filterType=candidate;break;}
            }catch(ClassNotFoundException | NoSuchMethodException ignored){}
            assertNotNull(filterType,"supported RC8 script restriction class");
            ClassLoader filter=(ClassLoader)filterType.getConstructor(ClassLoader.class).newInstance(parent);
            assertThrows(SecurityException.class,()->filter.loadClass("java.lang.reflect.Method"),"actual engine restriction is active");
            var denied=new ArrayList<String>();
            ClassLoader restricted=new ClassLoader(filter){
                @Override protected Class<?> loadClass(String name,boolean resolve)throws ClassNotFoundException{
                    synchronized(getClassLoadingLock(name)){
                        if(name.equals("coop.fleet.CoopPlayerPresenceVisuals")){
                            Class<?> type=findLoadedClass(name);
                            if(type==null)try(var input=parent.getResourceAsStream(name.replace('.','/')+".class")){
                                if(input==null)throw new ClassNotFoundException(name);byte[] bytes=input.readAllBytes();type=defineClass(name,bytes,0,bytes.length);
                            }catch(java.io.IOException ex){throw new ClassNotFoundException(name,ex);}
                            if(resolve)resolveClass(type);return type;
                        }
                        try{return super.loadClass(name,resolve);}catch(SecurityException ex){denied.add(name);throw ex;}
                    }
                }
            };
            Class<?> helper=restricted.loadClass("coop.fleet.CoopPlayerPresenceVisuals");
            var access=MethodHandles.privateLookupIn(helper,MethodHandles.lookup());
            var create=access.findConstructor(helper,MethodType.methodType(void.class));
            var apply=access.findVirtual(helper,"apply",MethodType.methodType(void.class,CampaignFleetAPI.class));
            NativeFleet[] remote=new NativeFleet[players-1];Object[] adapters=new Object[remote.length];
            for(int i=0;i<remote.length;i++){remote[i]=new NativeFleet();adapters[i]=create.invoke();}
            NativeFleet npc=new NativeFleet();float npcLow=1,npcHigh=0;
            for(int frame=0;frame<300;frame++){
                float dt=frame>=100&&frame<145 ? 0f:1/60f;
                for(int i=0;i<remote.length;i++){
                    NativeFleet f=remote[i];
                    if(frame%15==0)f.fleet.setNoEngaging(1f);
                    // Native/UI changes happen before the pump's post-native presence pass.
                    f.circle.fadeOut();f.selection.setBounceDown(true);f.selection.fadeIn();
                    f.fleet.forceSensorFaderBrightness((frame%3)*.2f);f.fleet.forceSensorContactFaderBrightness(.1f);
                    f.circle.advance(dt);f.selection.advance(dt);f.pulse.advance(dt);
                    apply.invoke(adapters[i],f.fleet);
                    assertEquals(1f,f.circle.getBrightness(),0);assertEquals(0f,f.selection.getBrightness(),0);assertEquals(0f,f.pulse.getBrightness(),0);
                    assertEquals(1f,f.fleet.getSensorFaderBrightness(),0);assertEquals(1f,f.fleet.getSensorContactFaderBrightness(),0);
                    assertFalse(f.fleet.canBeEngaged(),"visual stability does not clear the native engagement guard");
                    assertEquals(Boolean.TRUE,f.fleet.getAlwaysUseSensorFaderBrightness());
                }
                if(frame%15==0)npc.fleet.setNoEngaging(1f);npc.pulse.advance(dt);
                npcLow=Math.min(npcLow,npc.pulse.getBrightness());npcHigh=Math.max(npcHigh,npc.pulse.getBrightness());
            }
            assertTrue(npcHigh-npcLow>.9f,"unrelated NPC retains native pulse");
            assertTrue(denied.isEmpty(),()->"adapter tried blocked reflection: "+denied);
        }finally{for(int i=0;i<savedFields.size();i++)savedFields.get(i).set(null,savedValues.get(i));}
    }

    @Test void publicHandleGetterRejectsWrongReturnTypeAndUnsupportedAlias() {
        assertThrows(NoSuchMethodException.class,()->CoopPlayerPresenceVisuals.circleFaderMethod(WrongFader.class));
    }
    public static class WrongFader {public String Ó00000(){return "not a native fader";}}

    private static final class NativeFleet {
        final com.fs.starfarer.campaign.fleet.CampaignFleet fleet;
        final Fader circle,selection,pulse=new Fader(0,.1f,.1f,true,true);
        NativeFleet()throws Throwable {
            Class<?> unsafeType=Class.forName("sun.misc.Unsafe");Field uf=unsafeType.getDeclaredField("theUnsafe");uf.setAccessible(true);Object unsafe=uf.get(null);
            var allocate=unsafeType.getMethod("allocateInstance",Class.class);
            fleet=(com.fs.starfarer.campaign.fleet.CampaignFleet)allocate.invoke(unsafe,com.fs.starfarer.campaign.fleet.CampaignFleet.class);
            Class<?> type=fleet.getClass().getMethod("getIndicator").getReturnType();Object indicator=allocate.invoke(unsafe,type);
            for(Field field:type.getDeclaredFields())if(field.getType()==Fader.class){field.setAccessible(true);field.set(indicator,new Fader(.2f,.25f,.25f));}
            circle=(Fader)CoopPlayerPresenceVisuals.circleFaderMethod(type).invoke(indicator);selection=(Fader)type.getMethod("ô00000").invoke(indicator);
            Field indicatorField=fleet.getClass().getSuperclass().getDeclaredField("indicator");indicatorField.setAccessible(true);indicatorField.set(fleet,indicator);
            Field pulseField=fleet.getClass().getDeclaredField("noCombatPulse");pulseField.setAccessible(true);pulseField.set(fleet,pulse);
        }
    }
}
