package coop.input;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.input.InputEventAPI;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiConsumer;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopCoreUiHotkeys283Test {
 @SuppressWarnings("unchecked") static <T>T api(Class<T> type,java.util.function.BiFunction<String,Object[],Object> f){
  return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class[]{type},(p,m,a)->{
   if(m.getName().equals("equals"))return p==a[0];if(m.getName().equals("hashCode"))return System.identityHashCode(p);
   Object v=f.apply(m.getName(),a);return v!=null?v:coop.testing.ProxyDefaults.defaultValue(m.getReturnType());
  });
 }
 static InputEventAPI key(boolean down,boolean repeat,boolean consumed){return api(InputEventAPI.class,(m,a)->switch(m){case "isKeyboardEvent"->true;case "isKeyDownEvent"->down;case "isRepeat"->repeat;case "isConsumed"->consumed;default->null;});}
 static final class Core {
  final EnumMap<CoreUITabId,Button> buttons=new EnumMap<>(CoreUITabId.class);CoreUITabId tab;
  int opens,reselects,delegated,dismisses,confirmations,saves;boolean focus,savePrompt,throwAfterSave;
  Core(){for(var tab:CoreUITabId.values())buttons.put(tab,new Button(new Original(this,tab)));}
 }
 static final class Button {Object listener;Button(Object listener){this.listener=listener;}}
 static final class Original implements BiConsumer<Object,Object> {
  final Core core;final CoreUITabId tab;Original(Core core,CoreUITabId tab){this.core=core;this.tab=tab;}
  public void accept(Object e,Object custom){
   core.delegated++;if(core.focus)return;
   if(core.tab==tab){if(tab==CoreUITabId.MAP){core.dismisses++;core.tab=null;return;}core.reselects++;}
   else core.opens++;core.tab=tab;
  }
 }
 static final class Rig implements CoopCoreUiHotkeys.Access,AutoCloseable {
  Core selected=new Core();boolean active=true,menu,failInstallOnce,failEligibility;int installs;
  final CampaignUIAPI ui=api(CampaignUIAPI.class,(m,a)->m.equals("isShowingMenu")?menu:null);
  final SectorAPI sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null);
  final CoopCoreUiHotkeys runtime=new CoopCoreUiHotkeys(()->active,this);
  Rig(){Global.setSector(sector);}
  public Object core(CampaignUIAPI ui){if(failEligibility)throw new IllegalStateException("injected lookup failure");return selected;}
  public Object button(Object core,CoreUITabId tab){return ((Core)core).buttons.get(tab);}
  public Object listener(Object b){return ((Button)b).listener;}
  public void listener(Object b,Object value){((Button)b).listener=value;installs++;if(failInstallOnce){failInstallOnce=false;throw new IllegalStateException("setter registered then failed");}}
  public boolean nativeListener(Object c,CoreUITabId tab,Object listener){return listener instanceof Original o&&o.core==c&&o.tab==tab;}
  public Object wrap(Object c,BiConsumer<Object,Object> action){return action;}
  @SuppressWarnings("unchecked") public void invoke(Object c,Object listener,Object event,Object custom){((BiConsumer<Object,Object>)listener).accept(event,custom);}
  public Object currentTab(Object c){return ((Core)c).tab;}
  public boolean focused(Object c){return ((Core)c).focus;}
  public void dismiss(Object c){var core=(Core)c;core.dismisses++;
   if(core.tab==CoreUITabId.REFIT){if(core.savePrompt){core.confirmations++;return;}core.saves++;}
   if(core.throwAfterSave)throw new IllegalStateException("native close failed after side effect");core.tab=null;
  }
  void sync(){runtime.sync(sector,true);}
  void syncOpen(){selected.tab=CoreUITabId.CHARACTER;sync();}
  void press(CoreUITabId tab,Object event){invoke(selected,selected.buttons.get(tab).listener,event,"native-custom");}
  public void close(){runtime.close();Global.setSector(null);}
 }
 @Test void firstOpenDifferentPageAndRepeatedPageKeyFollowExactlyOneNativeAction(){
  try(var r=new Rig()){r.sync();var c=r.selected;assertEquals(0,r.installs,"no page means no button scanning or installs");
   for(var tab:CoreUITabId.values()){
    int opens=c.opens,dismisses=c.dismisses;r.press(tab,key(true,false,false));assertEquals(tab,c.tab);assertEquals(opens+1,c.opens);r.sync();
    r.press(tab,key(true,false,false));assertNull(c.tab);assertEquals(dismisses+1,c.dismisses);
    r.press(tab,key(true,false,false));assertEquals(tab,c.tab);assertEquals(opens+2,c.opens,"reopen reaches native fresh page path");
    r.press(tab,key(true,false,false));assertNull(c.tab);
   }
   assertEquals(0,c.reselects);
   r.press(CoreUITabId.CARGO,key(true,false,false));r.press(CoreUITabId.FLEET,key(true,false,false));assertEquals(CoreUITabId.FLEET,c.tab);
  }
 }
 @Test void mouseProgrammaticAndMapListenersRetainTheirOriginalBehavior(){
  try(var r=new Rig()){Object map=r.selected.buttons.get(CoreUITabId.MAP).listener;r.syncOpen();assertSame(map,r.selected.buttons.get(CoreUITabId.MAP).listener);
   var c=r.selected;c.tab=CoreUITabId.CARGO;r.press(c.tab,new Object());r.press(c.tab,null);
   assertEquals(2,c.reselects);assertEquals(0,c.dismisses);
   c.tab=CoreUITabId.MAP;r.press(c.tab,new Object());assertNull(c.tab);assertEquals(1,c.dismisses);
  }
 }
 @Test void focusedTypingConsumedInputAndRepeatNeverCloseOrRefreshSamePage(){
  try(var r=new Rig()){r.syncOpen();var c=r.selected;c.tab=CoreUITabId.CHARACTER;c.focus=true;
   r.press(c.tab,key(true,false,false));assertEquals(0,c.dismisses);assertEquals(0,c.reselects);c.focus=false;
   r.press(c.tab,key(true,true,false));r.press(c.tab,key(false,true,false));r.press(c.tab,key(true,false,true));
   assertEquals(0,c.dismisses);assertEquals(0,c.reselects);assertEquals(0,c.delegated);
   // Native shortcut dispatch does not emit key-up; an external callback still delegates normally.
   r.press(c.tab,key(false,false,false));assertEquals(0,c.dismisses);assertEquals(1,c.delegated);
  }
 }
 @Test void refitCloseKeepsNativeSaveConfirmationAndNeverCallsReselect(){
  try(var r=new Rig()){r.syncOpen();var c=r.selected;c.tab=CoreUITabId.REFIT;c.savePrompt=true;
   r.press(c.tab,key(true,false,false));assertEquals(1,c.dismisses);assertEquals(1,c.confirmations);assertEquals(CoreUITabId.REFIT,c.tab);
   assertEquals(0,c.saves);assertEquals(0,c.delegated);assertEquals(0,c.reselects);
   // Cancel belongs to the native confirmation, so this adapter leaves the page intact.
   c.savePrompt=false;r.press(c.tab,key(true,false,false));assertEquals(1,c.saves);assertNull(c.tab);assertEquals(0,c.delegated);
  }
 }
 @Test void nativeCloseFailureAfterSaveDoesNotFallbackIntoRefresh(){
  try(var r=new Rig()){r.syncOpen();var c=r.selected;c.tab=CoreUITabId.REFIT;c.throwAfterSave=true;
   r.press(c.tab,key(true,false,false));assertEquals(1,c.saves);assertEquals(1,c.dismisses);assertEquals(0,c.delegated);assertEquals(0,c.reselects);assertEquals(1,r.runtime.failures());
  }
 }
 @Test void failedScopeLookupCannotInvokeAnUnprovenOldScreen(){
  try(var r=new Rig()){r.syncOpen();var c=r.selected;c.tab=CoreUITabId.CARGO;r.failEligibility=true;
   r.press(c.tab,key(true,false,false));assertEquals(0,c.dismisses);assertEquals(0,c.delegated);assertEquals(0,c.reselects);r.failEligibility=false;
  }
 }
 @Test void disabledBindingsOldCoreAndClosedCallbacksCannotModifyOldUi(){
  try(var r=new Rig()){r.syncOpen();var old=r.selected;old.tab=CoreUITabId.FLEET;Object callback=old.buttons.get(old.tab).listener;
   r.selected=new Core();r.invoke(old,callback,key(true,false,false),null);assertEquals(0,old.dismisses);assertEquals(0,old.delegated);
   r.syncOpen();r.invoke(old,callback,key(true,false,false),null);assertEquals(0,old.delegated);
   var next=r.selected;next.tab=CoreUITabId.CARGO;Object current=next.buttons.get(next.tab).listener;r.active=false;
   r.invoke(next,current,key(true,false,false),null);assertEquals(0,next.dismisses);assertEquals(0,next.delegated);
   r.active=true;r.runtime.close();r.invoke(next,current,key(true,false,false),null);assertEquals(0,next.delegated);r.sync();
   assertTrue(next.buttons.get(CoreUITabId.CARGO).listener instanceof Original);
  }
 }
 @Test void replacingGlobalSectorBeforeCallbackDoesNotTouchOutgoingCore(){
  try(var r=new Rig()){r.syncOpen();r.selected.tab=CoreUITabId.CHARACTER;Global.setSector(api(SectorAPI.class,(m,a)->null));
   r.press(r.selected.tab,key(true,false,false));assertEquals(0,r.selected.delegated);assertEquals(0,r.selected.dismisses);
  }
 }
 @Test void otherModsBeforeAndAfterBindingAreNeverOverwrittenOrReclaimed(){
  try(var r=new Rig()){var c=r.selected;BiConsumer<Object,Object> external=(e,b)->{};c.buttons.get(CoreUITabId.CARGO).listener=external;
   r.syncOpen();assertSame(external,c.buttons.get(CoreUITabId.CARGO).listener);
   c.buttons.get(CoreUITabId.REFIT).listener=external;int writes=r.installs;r.sync();r.sync();assertEquals(writes,r.installs);
   r.runtime.close();assertSame(external,c.buttons.get(CoreUITabId.CARGO).listener);assertSame(external,c.buttons.get(CoreUITabId.REFIT).listener);
  }
 }
 @Test void menuOpenedBetweenSyncAndCallbackPreventsPageAction(){
  try(var r=new Rig()){r.syncOpen();r.menu=true;r.press(CoreUITabId.CHARACTER,key(true,false,false));
   assertEquals(0,r.selected.dismisses);assertEquals(0,r.selected.delegated);
  }
 }
 @Test void partialNativeSetterFailureIsRolledBackAndCanRetryWithoutOrphan(){
  try(var r=new Rig()){Object original=r.selected.buttons.get(CoreUITabId.CHARACTER).listener;r.failInstallOnce=true;r.syncOpen();
   assertSame(original,r.selected.buttons.get(CoreUITabId.CHARACTER).listener);assertEquals(1,r.runtime.failures());
   r.sync();assertNotSame(original,r.selected.buttons.get(CoreUITabId.CHARACTER).listener);r.runtime.close();assertSame(original,r.selected.buttons.get(CoreUITabId.CHARACTER).listener);
  }
 }
}
