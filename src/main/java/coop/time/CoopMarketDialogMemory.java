package coop.time;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.impl.campaign.missions.CheapCommodityMission;
import com.fs.starfarer.api.impl.campaign.missions.HandMeDownFreighter;
import com.fs.starfarer.api.impl.campaign.missions.SurplusShipHull;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import java.lang.ref.WeakReference;
import coop.util.CoopLog;
import java.util.*;

/** Preserve the audited zero-duration LOCAL menu variables which native dock dialogs expect
 * to survive their normally paused lifetime. Positive timers and other scopes still run.
 * Values are never restored/replayed, only the expiration of unchanged owned entries.
 */
public final class CoopMarketDialogMemory {
    // Nex C/D's faction-directory groups use native zero lifetime while its menu is paused.
    private static final String DIRECTORY_GROUPS="$nex_factionDirectoryGroups";
    private static final Set<String> MENU_KEYS=Set.of("$menuState","$tradeMode","$lastTradeMode",DIRECTORY_GROUPS);
    // Native BaseHubMission.set gives these LOCAL bar/contact route selectors zero lifetime.
    // Audited against RC8 rules.csv conditions. In particular loss of $mcb_barEvent selects
    // contact_accept/decline instead of the bar callbacks, although no mission hub exists.
    private static final Set<String> BAR_ROUTE_KEYS=Set.of("$cheapCom_barEvent","$cpc_barEvent",
            "$hijack_barEvent","$mcb_barEvent","$proCom_barEvent","$ucb_barEvent");
    // Native BaseCustomBounty.accept and showBountyDetail both consume this selection later.
    // rules.csv writes it with zero duration; the task id and native return handle own its lease.
    private static final Map<String,String> BOUNTY_SELECTION_KEYS=Map.of(
            "$mcb_difficulty","mcb","$ucb_difficulty","ucb");
    private static final Set<String> BOUNTY_DIFFICULTIES=Set.of("LOW","NORMAL","HIGH");

    // Audited static offer inputs consumed by native post-accept rules. Player assets and
    // qualification results are deliberately absent: native checks must read those live.
    private static final Map<String,String> TASK_ASSET_KEYS=Map.ofEntries(
            Map.entry("$cheapCom_variation","cheapCom"),Map.entry("$cheapCom_commodityId","cheapCom"),
            Map.entry("$cheapCom_quantity","cheapCom"),Map.entry("$cheapCom_totalPrice","cheapCom"),
            Map.entry("$cheapCom_ref2","cheapCom"),
            Map.entry("$hmdf_price","hmdf"),Map.entry("$hmdf_member","hmdf"),Map.entry("$hmdf_ref2","hmdf"),
            Map.entry("$sShip_price","sShip"),Map.entry("$sShip_member","sShip"),Map.entry("$sShip_ref2","sShip"),
            Map.entry("$hijack_price","hijack"),Map.entry("$hijack_member","hijack"),Map.entry("$hijack_marines","hijack"));
    private static final Set<String> TASK_OBJECT_KEYS=Set.of("$cheapCom_ref2","$hmdf_ref2","$sShip_ref2",
            "$hmdf_member","$sShip_member","$hijack_member");
    private boolean currentTaskAsset(String key,boolean barTask){
        return barTask && TASK_ASSET_KEYS.get(key).equals(memory.get("$missionId"));
    }
    private static boolean validTaskAsset(String key,Object value){
        return switch(key){
            case "$cheapCom_ref2" -> value instanceof CheapCommodityMission;
            case "$hmdf_ref2" -> value instanceof HandMeDownFreighter;
            case "$sShip_ref2" -> value instanceof SurplusShipHull;
            case "$hmdf_member","$sShip_member","$hijack_member" -> value instanceof FleetMemberAPI;
            case "$cheapCom_variation" -> value instanceof String text&&(text.equals("LOCAL")||text.equals("REMOTE"));
            case "$cheapCom_commodityId" -> value instanceof String;
            default -> value instanceof String||value instanceof Number;
        };
    }

    private boolean currentBountySelection(String key,boolean barTask){
        return barTask && BOUNTY_SELECTION_KEYS.get(key).equals(memory.get("$missionId"));
    }
    private static boolean sameOwned(String key,Object current,Object pinned){
        return DIRECTORY_GROUPS.equals(key)||TASK_OBJECT_KEYS.contains(key)
                ?current==pinned:Objects.equals(current,pinned);
    }
    private InteractionDialogAPI dialog;
    private MemoryAPI memory;
    private final Map<String,Object> pinned=new LinkedHashMap<>();
    private boolean saving, warned;
    private final CoopBarDialogMemory barMemory = new CoopBarDialogMemory();

    private static final String BAR_RETURN_KEY="$BarCMD";
    private record BarReturnPin(InteractionDialogAPI dialog,SectorEntityToken target,
                                MemoryAPI memory,String key,BarCMD value) { }
    private BarReturnPin barReturn;
    private boolean barReturnPinned;
    // Identity comparison is explicit; these tombstones retain no native command/dialog/world.
    private final List<WeakReference<BarCMD>> retiredBarReturns=new ArrayList<>();

    public void tick(SectorAPI sector) {
        if(saving)return;
        try {
            var ui=sector==null?null:sector.getCampaignUI();
            var current = ui == null ? null : ui.getCurrentInteractionDialog();
            if (!CoopMarketTradePolicy.declinesBattleInvitation(ui)
                    && !CoopBarDialogMemory.isNativeBarPage(current)) current = null;
            var map=current==null?null:current.getPlugin().getMemoryMap();
            var local=map==null?null:map.get("local");
            if(current!=dialog || local!=memory){releaseLocal();dialog=current;memory=local;}
            syncBarReturn(current,map);
            boolean barTask=barReturn!=null&&barReturn.dialog()==current&&sameBarEntry(barReturn);
            barMemory.update(current, map, barTask ? barReturn.value() : null);
            if(memory==null || memory.getKeys()==null)return;
            // The routing lease belongs to this live native bar task, not the whole market.
            // Consumption, a person/menu transition or target change must release it immediately.
            for(var it=pinned.entrySet().iterator();it.hasNext();){
                var entry=it.next();
                if(BAR_ROUTE_KEYS.contains(entry.getKey())&&!barTask
                        || BOUNTY_SELECTION_KEYS.containsKey(entry.getKey())
                                && !currentBountySelection(entry.getKey(),barTask)
                        || TASK_ASSET_KEYS.containsKey(entry.getKey())&&!currentTaskAsset(entry.getKey(),barTask)){
                    if(memory.contains(entry.getKey())&&memory.getExpire(entry.getKey())<0f
                            &&sameOwned(entry.getKey(),memory.get(entry.getKey()),entry.getValue()))memory.expire(entry.getKey(),0f);
                    it.remove();
                }
            }
            // Respect explicit unset, replacement, and a newly assigned positive-duration timer.
            pinned.entrySet().removeIf(e->!memory.contains(e.getKey())
                    || memory.getExpire(e.getKey())>0f
                    || !sameOwned(e.getKey(),memory.get(e.getKey()),e.getValue()));
            for(String key:new ArrayList<>(memory.getKeys())) {
                if((MENU_KEYS.contains(key)||barTask&&BAR_ROUTE_KEYS.contains(key)
                        &&memory.get(key) instanceof Boolean
                        ||BOUNTY_SELECTION_KEYS.containsKey(key)&&currentBountySelection(key,barTask)
                                &&memory.get(key) instanceof String difficulty&&BOUNTY_DIFFICULTIES.contains(difficulty)
                        ||TASK_ASSET_KEYS.containsKey(key)&&currentTaskAsset(key,barTask)
                                &&validTaskAsset(key,memory.get(key)))
                        && memory.contains(key) && memory.getExpire(key)==0f) {
                    Object value=memory.get(key);
                    memory.expire(key,-1f);
                    boolean first=!pinned.containsKey(key);pinned.put(key,value);
                    if(first && key.equals("$menuState"))CoopLog.info(getClass(),
                            "Coop pinned native market menu state while world advances value="+value);
                }
            }
        } catch(RuntimeException | LinkageError ex) {
            if(!warned){warned=true;CoopLog.warn(getClass(),"Coop market dialog memory protection unavailable",ex);}
        }
    }
    private void releaseLocal() {
        if(memory!=null)for(var e:pinned.entrySet()) {
            try {
                if(memory.contains(e.getKey()) && memory.getExpire(e.getKey())<0f
                        && sameOwned(e.getKey(),memory.get(e.getKey()),e.getValue()))memory.expire(e.getKey(),0f);
            }catch(RuntimeException | LinkageError ex) {
                if(!warned){warned=true;CoopLog.warn(getClass(),"Coop could not release market rule timer",ex);}
            }
        }
        pinned.clear();memory=null;dialog=null;
    }
    private boolean sameBarEntry(BarReturnPin pin){
        return pin.memory().contains(pin.key())&&pin.memory().get(pin.key())==pin.value();
    }
    private boolean retiredBarReturn(BarCMD value){
        boolean found=false;
        for(var it=retiredBarReturns.iterator();it.hasNext();){
            var old=it.next().get();if(old==null)it.remove();else if(old==value)found=true;
        }
        return found;
    }
    private void warnBarReturn(RuntimeException ex){
        if(!warned){warned=true;CoopLog.warn(getClass(),"Coop native bar return lifetime protection unavailable",ex);}
    }
    private void restoreBarReturnExpiry(){
        if(barReturn==null||!barReturnPinned)return;
        try{
            if(sameBarEntry(barReturn)&&barReturn.memory().getExpire(barReturn.key())<0f)
                barReturn.memory().expire(barReturn.key(),0f);
            barReturnPinned=false;
        }catch(RuntimeException ex){warnBarReturn(ex);}
    }
    private void clearBarReturn(boolean retire){
        if(barReturn==null)return;
        try{
            if(retire&&sameBarEntry(barReturn)&&!retiredBarReturn(barReturn.value()))
                retiredBarReturns.add(new WeakReference<>(barReturn.value()));
            restoreBarReturnExpiry();
        }catch(RuntimeException ex){warnBarReturn(ex);}
        finally{barReturn=null;barReturnPinned=false;}
    }
    private void syncBarReturn(InteractionDialogAPI current,Map<String,MemoryAPI> map){
        try{
            retiredBarReturns.removeIf(ref->ref.get()==null);
            // Consumed/replaced entries are forgotten, never replayed. The same native BarCMD
            // may legitimately write a fresh return key for the next task in this same dialog.
            if(barReturn!=null&&(!sameBarEntry(barReturn)
                    ||barReturn.memory().getExpire(barReturn.key())>0f))clearBarReturn(false);
            var target=current==null?null:current.getInteractionTarget();
            var scope=map==null?null:map.get(map.containsKey("entity")?"entity":"local");
            Object value=scope!=null&&scope.contains(BAR_RETURN_KEY)?scope.get(BAR_RETURN_KEY):null;
            BarCMD command=value instanceof BarCMD bar&&bar.getMemoryMap()==map?bar:null;
            if(barReturn!=null&&(barReturn.dialog()!=current||barReturn.target()!=target
                    ||barReturn.memory()!=scope||barReturn.value()!=command))clearBarReturn(true);
            if(current==null||target==null||scope==null||command==null||retiredBarReturn(command))return;
            if(scope.getExpire(BAR_RETURN_KEY)==0f){
                scope.expire(BAR_RETURN_KEY,-1f);
                barReturn=new BarReturnPin(current,target,scope,BAR_RETURN_KEY,command);barReturnPinned=true;
            }else if(!barReturnPinned){
                // A pre-existing permanent entry, including one changed externally during save,
                // is not this protector's negative expiry to restore.
                barReturn=null;
            }
        }catch(RuntimeException ex){warnBarReturn(ex);}
    }
    public void release(){releaseLocal();clearBarMemory();clearBarReturn(true);}
    /** The serialized save must contain vanilla expiration, never this transient pin.
     * Keep only the bar scope witness so afterSave can distinguish the same valid dialog
     * from an unconsumed command whose dialog/target changed while saving. */
    public void beforeSave(){releaseLocal();clearBarMemory();restoreBarReturnExpiry();saving=true;}
    private void clearBarMemory() {
        try { barMemory.clear(); }
        catch (RuntimeException | LinkageError ex) {
            if (!warned) { warned = true; CoopLog.warn(getClass(), "Coop could not release native bar memory", ex); }
        }
    }
    public void afterSave(SectorAPI sector){saving=false;tick(sector);}
}
