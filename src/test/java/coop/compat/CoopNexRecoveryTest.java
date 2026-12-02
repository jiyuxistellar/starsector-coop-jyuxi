package coop.compat;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import org.junit.jupiter.api.Test;
import java.lang.reflect.Proxy;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class CoopNexRecoveryTest {
 @Test void invalidNewCampaignNeverReusesPreviousCampaignExecutor(){
  var first=new HashMap<String,Object>();var host=new coop.session.CoopSessionState();host.startHost("host");
  var ledger=new CoopNexCommandLedger(first);ledger.submit(host.localPlayerId(),"request",CoopNexCommandLedgerTest.offer("unit"));
  var next=new HashMap<String,Object>();next.put(CoopNexCommandLedger.KEY,42L);
  var sector=new java.util.concurrent.atomic.AtomicReference<>(CoopNexCommandChannelSocketTest.sector(first));
  var calls=new java.util.concurrent.atomic.AtomicInteger();var service=new coop.net.CoopNetService(3);
  try{var channel=new CoopNexCommandChannel(service,host,()->10000,()->true,sector::get,()->true,(s,d)->new CoopNexCommandChannelSocketTest.Native(s,d,calls));
   channel.tick();sector.set(CoopNexCommandChannelSocketTest.sector(next));
   for(int i=0;i<2;i++)assertThrows(IllegalStateException.class,()->channel.decide(host.localPlayerId(),"request",true));
   assertEquals(0,calls.get());assertEquals(CoopNexCommandLedger.Status.WAITING,new CoopNexCommandLedger(first).find(host.localPlayerId(),"request").status());
  }finally{service.shutdown();}
 }
 @Test void nativeIdsSurviveScannerRecreationAndRetiredIdsAreNotReused(){var data=new HashMap<String,Object>();var sector=CoopNexCommandChannelSocketTest.sector(data);Object one=new Object(),two=new Object();String first=CoopNexStableIds.id(sector,one,"NEXGB",()->"fallback");assertEquals(first,CoopNexStableIds.id(sector,one,"NEXGB",()->"bad"));Set<Object> live=Collections.newSetFromMap(new IdentityHashMap<>());live.add(two);CoopNexStableIds.prune(sector,"NEXGB",live);assertNotEquals(first,CoopNexStableIds.id(sector,two,"NEXGB",()->"bad"));}
 @Test void sandboxCodecsDoNotReferenceJavaIo()throws Exception {for(String domain:List.of("Diplomacy","Operation","GroundBattle","CovertAction")){String name="/coop/compat/CoopNexerelin"+domain+"Codec.class";try(var in=getClass().getResourceAsStream(name)){assertNotNull(in);assertFalse(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.ISO_8859_1).contains("java/io/"),domain);}}}
 @Test void engineScriptLoaderWinsOverHiddenLauncherContext(){SettingsAPI old=Global.getSettings();ClassLoader context=Thread.currentThread().getContextClassLoader();ClassLoader script=getClass().getClassLoader();try{SettingsAPI settings=(SettingsAPI)Proxy.newProxyInstance(SettingsAPI.class.getClassLoader(),new Class[]{SettingsAPI.class},(p,m,a)->m.getName().equals("getScriptClassLoader")?script:null);Global.setSettings(settings);Thread.currentThread().setContextClassLoader(new ClassLoader(null){});assertSame(script,CoopNexerelinCompat.scriptClassLoader());}finally{Global.setSettings(old);Thread.currentThread().setContextClassLoader(context);}}
}
