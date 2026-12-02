package coop.input;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.input.InputEventAPI;
import java.util.*;
import java.util.function.*;

/** Changes only an already-selected native page's keyboard activation into its normal close. */
public final class CoopCoreUiHotkeys implements AutoCloseable {
    interface Access {
        Object core(CampaignUIAPI ui);
        Object button(Object core,CoreUITabId tab);
        Object listener(Object button);
        void listener(Object button,Object listener);
        boolean nativeListener(Object core,CoreUITabId tab,Object listener);
        Object wrap(Object core,BiConsumer<Object,Object> action);
        void invoke(Object core,Object listener,Object event,Object custom);
        Object currentTab(Object core);
        boolean focused(Object core);
        void dismiss(Object core);
    }
    // MAP already toggles through its original native listener.
    private static final List<CoreUITabId> TABS=List.of(CoreUITabId.CHARACTER,CoreUITabId.FLEET,
            CoreUITabId.REFIT,CoreUITabId.CARGO,CoreUITabId.INTEL,CoreUITabId.OUTPOSTS);
    private final BooleanSupplier active;
    private final Access access;
    private final EnumMap<CoreUITabId,Binding> bindings=new EnumMap<>(CoreUITabId.class);
    private SectorAPI sector;
    private CampaignUIAPI ui;
    private Object core;
    private boolean closed;
    private long failures;
    private static final class Binding {
        final Object core,button,original;final CoreUITabId tab;
        Object wrapper;boolean owned=true,retired;
        Binding(Object core,Object button,Object original,CoreUITabId tab){this.core=core;this.button=button;this.original=original;this.tab=tab;}
    }
    public CoopCoreUiHotkeys(BooleanSupplier active){this(active,new CoopNativeCoreUi());}
    CoopCoreUiHotkeys(BooleanSupplier active,Access access){this.active=Objects.requireNonNull(active);this.access=Objects.requireNonNull(access);}
    public void sync(SectorAPI sector,boolean enabled){
        if(closed)return;
        if(!enabled||sector==null){release();return;}
        try{
            var nextUi=sector.getCampaignUI();Object nextCore=nextUi==null?null:access.core(nextUi);
            if(this.sector!=sector||ui!=nextUi||core!=nextCore){release();this.sector=sector;ui=nextUi;core=nextCore;}
            // First opening remains native. Scan tab controls only while a page exists.
            if(core==null||access.currentTab(core)==null)return;
            for(var tab:TABS){
                Object button=access.button(core,tab);var old=bindings.get(tab);
                if(old!=null&&old.button!=button){restore(old);bindings.remove(tab);old=null;}
                if(button==null)continue;
                if(old!=null){if(access.listener(button)!=old.wrapper)old.owned=false;continue;}
                Object original=access.listener(button);
                if(!access.nativeListener(core,tab,original))continue;
                var binding=new Binding(core,button,original,tab);
                binding.wrapper=access.wrap(core,(event,custom)->activated(binding,event,custom));
                bindings.put(tab,binding);
                try{access.listener(button,binding.wrapper);}
                catch(RuntimeException|LinkageError ex){restore(binding);bindings.remove(tab);throw ex;}
            }
        }catch(RuntimeException|LinkageError ex){failures++;}
    }
    private void activated(Binding binding,Object event,Object custom){
        boolean dismiss=false;
        if(closed||binding.retired)return;
        try{
            if(!active.getAsBoolean()||sector==null||Global.getSector()!=sector||sector.getCampaignUI()!=ui
                    ||ui==null||ui.isShowingMenu()||core!=binding.core||access.core(ui)!=binding.core)return;
            if(binding.owned&&access.listener(binding.button)==binding.wrapper
                    &&access.currentTab(binding.core)==binding.tab&&event instanceof InputEventAPI input&&input.isKeyboardEvent()){
                // Native button dispatch normally excludes these. Keep direct/late callbacks safe too.
                if(input.isConsumed()||input.isRepeat())return;
                if(input.isKeyDownEvent()){
                    // Every original native tab listener has this same focus-owner guard.
                    if(access.focused(binding.core))return;
                    dismiss=true;
                }
            }
        }catch(RuntimeException|LinkageError ex){failures++;return;}
        if(dismiss){
            // This may open a native save/weapon-group confirmation. Once attempted,
            // never reselect the tab as a fallback after a partially executed close.
            try{access.dismiss(binding.core);}catch(RuntimeException|LinkageError ex){failures++;}
        }else delegate(binding,event,custom);
    }
    private void delegate(Binding binding,Object event,Object custom){
        try{access.invoke(binding.core,binding.original,event,custom);}
        catch(RuntimeException|LinkageError ex){failures++;}
    }
    private void restore(Binding binding){
        binding.owned=false;binding.retired=true;
        try{if(access.listener(binding.button)==binding.wrapper)access.listener(binding.button,binding.original);}
        catch(RuntimeException|LinkageError ex){failures++;}
    }
    private void release(){for(var binding:bindings.values())restore(binding);bindings.clear();sector=null;ui=null;core=null;}
    @Override public void close(){if(closed)return;closed=true;release();}
    long failures(){return failures;}
}
