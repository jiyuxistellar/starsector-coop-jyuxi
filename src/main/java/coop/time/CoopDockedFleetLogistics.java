package coop.time;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.listeners.CampaignInputListener;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.input.InputEventAPI;
import java.util.*;
import java.util.function.BooleanSupplier;

/** One local fleet's logistics hold. No cargo restoration, resource grants, world pause or time debt. */
public final class CoopDockedFleetLogistics implements CampaignInputListener {
    static final String KEY="coop_docked_logistics_hold";
    interface Installer {AutoCloseable install(CampaignFleetAPI fleet,BooleanSupplier hold)throws Exception;}
    private final Installer installer;private final BooleanSupplier session;
    private final Set<MutableStat> paused=Collections.newSetFromMap(new IdentityHashMap<>());
    private SectorAPI registered;private CampaignFleetAPI fleet,failedFleet;private AutoCloseable handle;private Object installedModule;
    private boolean enabled,saving,warned;
    public CoopDockedFleetLogistics(BooleanSupplier session){this(session,(fleet,hold)->coop.presence.CoopDockedLogistics.install(fleet,hold));}
    CoopDockedFleetLogistics(BooleanSupplier session,Installer installer){this.session=session;this.installer=installer;}
    private boolean shouldHold(SectorAPI sector,CampaignFleetAPI expected){
        return enabled&&!saving&&session.getAsBoolean()&&sector!=null&&sector.getPlayerFleet()==expected
                &&expected!=null&&expected.getBattle()==null&&CoopMarketTradePolicy.declinesBattleInvitation(sector.getCampaignUI());
    }
    public void sync(SectorAPI sector,boolean active){
        enabled=active;
        try{
        if(registered!=null&&(registered!=sector||!active)){
            try{var manager=registered.getListenerManager();if(manager!=null)manager.removeListener(this);}catch(RuntimeException|LinkageError ignored){}
            registered=null;release();failedFleet=null;
        }
        if(active&&registered==null&&sector!=null){var manager=sector.getListenerManager();if(manager!=null){manager.addListener(this,true);registered=sector;}}
        }catch(RuntimeException|LinkageError ex){
            if(!warned){warned=true;coop.util.CoopLog.warn(getClass(),"Coop docked logistics input listener unavailable; other input handling retained",ex);}
        }
        tick(sector);
    }
    void tick(SectorAPI sector){
        try{
            var current=sector==null?null:sector.getPlayerFleet();
            if(!shouldHold(sector,current)){release();return;}
            if(fleet!=current){release();if(failedFleet==current)return;fleet=current;}
            if(handle!=null&&fleet.getLogistics()!=installedModule){
                handle.close();handle=null;installedModule=null;
            }
            if(handle==null){
                var expected=fleet;var world=sector;
                handle=Objects.requireNonNull(installer.install(fleet,()->shouldHold(world,expected)),"logistics handle");
                installedModule=fleet.getLogistics();
                coop.util.CoopLog.info(getClass(),"Coop docked local fleet logistics held; world clock unchanged");
            }
            var wanted=Collections.newSetFromMap(new IdentityHashMap<MutableStat,Boolean>());
            var data=fleet.getFleetData();var members=data==null?null:data.getMembersListCopy();
            if(members!=null)for(var member:members)if(member!=null&&member.getStats()!=null){
                wanted.add(member.getStats().getRepairRatePercentPerDay());
                wanted.add(member.getStats().getBaseCRRecoveryRatePercentPerDay());
            }
            wanted.remove(null);
            for(var stat:new ArrayList<>(paused))if(!wanted.contains(stat)){stat.unmodify(KEY);paused.remove(stat);}
            for(var stat:wanted){paused.add(stat);stat.modifyMult(KEY,0f);}
        }catch(Exception|LinkageError ex){
            failedFleet=fleet;release();
            if(!warned){warned=true;coop.util.CoopLog.warn(getClass(),"Coop docked logistics hold unavailable; native behavior retained",ex);}
        }
    }
    public void release(){
        // Clear our modifiers only. Other mods, player repair flags and purchased cargo are untouched.
        for(var stat:new ArrayList<>(paused))try{stat.unmodify(KEY);}catch(RuntimeException|LinkageError ignored){}
        paused.clear();
        if(handle!=null)try{handle.close();coop.util.CoopLog.info(getClass(),"Coop docked local fleet logistics released; no consumption catchup");}catch(Exception|LinkageError ex){if(!warned){warned=true;coop.util.CoopLog.warn(getClass(),"Coop docked logistics cleanup failed",ex);}}
        handle=null;installedModule=null;fleet=null;
    }
    public void beforeSave(){saving=true;release();}
    public void afterSave(SectorAPI sector){saving=false;tick(sector);}
    @Override public int getListenerInputPriority(){return Integer.MAX_VALUE;}
    @Override public void processCampaignInputPreCore(List<InputEventAPI> events){tick(Global.getSector());}
    @Override public void processCampaignInputPreFleetControl(List<InputEventAPI> events){tick(Global.getSector());}
    @Override public void processCampaignInputPostCore(List<InputEventAPI> events){}
}
