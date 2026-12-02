package coop.input;

import com.fs.starfarer.api.campaign.*;
import java.lang.invoke.*;
import java.util.*;
import java.util.function.BiConsumer;

/** Audited public native Core UI operations; no private fields or reflective Method/Proxy API. */
final class CoopNativeCoreUi implements CoopCoreUiHotkeys.Access {
    private static final MethodHandles.Lookup LOOKUP=MethodHandles.publicLookup();
    private static final String PREFIX="com.fs.starfarer.";
    private record Shape(String core,String tabs,String listener,String focus,String focusOwner){}
    private static final List<Shape> SHAPES=List.of(
            new Shape("ui.newui.L","ui.newui.thissuper","ui.ooOo","ui.O0Oo",PREFIX+"ui.S"),
            new Shape("ui.newui.L","ui.newui.thissuper","ui.U","ui.W",PREFIX+"ui.supersuper"),
            new Shape("ui.newui.for","ui.newui.OOOo","ui.U","ui.Stringsuper","com.fs.starfarer.ui.oOOoOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOOO"));
    private static final Map<CoreUITabId,Integer> NATIVE_LISTENERS=Map.of(CoreUITabId.CHARACTER,2,
            CoreUITabId.FLEET,3,CoreUITabId.REFIT,4,CoreUITabId.CARGO,5,CoreUITabId.INTEL,7,CoreUITabId.OUTPOSTS,8);
    private static final ClassValue<Optional<Family>> FAMILIES=new ClassValue<>(){
        @Override protected Optional<Family> computeValue(Class<?> type){
            for(var shape:SHAPES)try{return Optional.of(new Family(type.getClassLoader(),shape));}
            catch(ReflectiveOperationException|RuntimeException|LinkageError ignored){}
            return Optional.empty();
        }
    };
    private static final class Family {
        final Class<?> core,listener;
        final MethodHandle buttons,button,getListener,setListener,action,current,focus,dismiss;
        final Map<CoreUITabId,Class<?>> nativeListeners=new EnumMap<>(CoreUITabId.class);
        final ClassValue<Optional<MethodHandle>> roots,interactions;
        Family(ClassLoader loader,Shape shape)throws ReflectiveOperationException{
            core=Class.forName(PREFIX+shape.core(),false,loader);
            var tabs=Class.forName(PREFIX+shape.tabs(),false,loader);
            var nativeButton=Class.forName(PREFIX+"ui.n",false,loader);
            listener=Class.forName(PREFIX+shape.listener(),false,loader);
            buttons=LOOKUP.findVirtual(core,"getButtons",MethodType.methodType(tabs));
            button=LOOKUP.findVirtual(tabs,"getButton",MethodType.methodType(nativeButton,Object.class));
            getListener=LOOKUP.findVirtual(nativeButton,"getListener",MethodType.methodType(listener));
            setListener=LOOKUP.findVirtual(nativeButton,"setListener",MethodType.methodType(void.class,listener));
            action=LOOKUP.findVirtual(listener,"actionPerformed",MethodType.methodType(void.class,Object.class,Object.class));
            current=LOOKUP.findVirtual(core,"getCurrentTabId",MethodType.methodType(Object.class));
            dismiss=LOOKUP.findVirtual(core,"dismiss",MethodType.methodType(void.class,int.class));
            // The legacy core has a no-op dismiss; only the audited new core with its power control links.
            LOOKUP.findVirtual(core,"getPowerButton",MethodType.methodType(nativeButton));
            focus=LOOKUP.findStatic(Class.forName(PREFIX+shape.focus(),false,loader),"Ó00000",
                    MethodType.methodType(Class.forName(shape.focusOwner(),false,loader)));
            for(var entry:NATIVE_LISTENERS.entrySet())nativeListeners.put(entry.getKey(),Class.forName(core.getName()+"$"+entry.getValue(),false,loader));
            roots=getters("getCore");interactions=getters("getCoreUI");
        }
        private ClassValue<Optional<MethodHandle>> getters(String name){
            return new ClassValue<>(){
                @Override protected Optional<MethodHandle> computeValue(Class<?> type){
                    try{return Optional.of(LOOKUP.findVirtual(type,name,MethodType.methodType(core)));}
                    catch(ReflectiveOperationException|RuntimeException|LinkageError ex){return Optional.empty();}
                }
            };
        }
    }
    private static Family family(Object object){return FAMILIES.get(object.getClass()).orElseThrow(()->new IllegalStateException("Unsupported native Core UI"));}
    private static Object call(MethodHandle handle,Object... args){
        try{return handle.invokeWithArguments(args);}
        catch(RuntimeException|Error ex){throw ex;}catch(Throwable ex){throw new IllegalStateException(ex);}
    }
    @Override public Object core(CampaignUIAPI ui){
        var family=FAMILIES.get(ui.getClass()).orElse(null);if(family==null)return null;
        var dialog=ui.getCurrentInteractionDialog();Object owner=dialog==null?ui:dialog;
        var getter=(dialog==null?family.roots:family.interactions).get(owner.getClass()).orElse(null);
        if(getter==null)return null;Object result=call(getter,owner);
        return result!=null&&family.core.isInstance(result)?result:null;
    }
    @Override public Object button(Object core,CoreUITabId tab){var f=family(core);Object tabs=call(f.buttons,core);return tabs==null?null:call(f.button,tabs,tab);}
    @Override public Object listener(Object button){return call(family(button).getListener,button);}
    @Override public void listener(Object button,Object listener){call(family(button).setListener,button,listener);}
    @Override public boolean nativeListener(Object core,CoreUITabId tab,Object listener){return listener!=null&&listener.getClass()==family(core).nativeListeners.get(tab);}
    @Override public Object wrap(Object core,BiConsumer<Object,Object> callback){
        try{
            var target=LOOKUP.findVirtual(BiConsumer.class,"accept",MethodType.methodType(void.class,Object.class,Object.class)).bindTo(callback);
            return MethodHandleProxies.asInterfaceInstance(family(core).listener,target);
        }catch(ReflectiveOperationException ex){throw new IllegalStateException(ex);}
    }
    @Override public void invoke(Object core,Object listener,Object event,Object custom){call(family(core).action,listener,event,custom);}
    @Override public Object currentTab(Object core){return call(family(core).current,core);}
    @Override public boolean focused(Object core){return call(family(core).focus)!=null;}
    @Override public void dismiss(Object core){call(family(core).dismiss,core,0);}
}
