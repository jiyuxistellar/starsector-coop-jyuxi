package coop.time;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.listeners.CampaignInputListener;
import com.fs.starfarer.api.input.InputEventAPI;
import coop.util.CoopLog;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Keeps native continuing-dialog input state separate from the room host's world pause.
 * CampaignState calls PreCore before the native UI and PreFleetControl afterwards.
 * No input is consumed, no native dialog is replaced, no engine class is patched.
 */
public final class CoopHostMarketUiClock implements CampaignInputListener {
    private final BooleanSupplier active, worldPaused;
    private final Runnable protectDialogMemory;
    private InteractionDialogAPI dialog;
    private boolean nativePaused, inputPhase;
    // Standalone clocks work before registration; an explicit owner disable retires late callbacks.
    private boolean memoryProtectionEnabled=true;
    private boolean managePause=true;
    private boolean warnedBarFacts;
    private SectorAPI registered;

    public CoopHostMarketUiClock(BooleanSupplier active, BooleanSupplier worldPaused) {
        this(active,worldPaused,()->{});
    }
    public CoopHostMarketUiClock(BooleanSupplier active, BooleanSupplier worldPaused, Runnable protectDialogMemory) {
        this.active=active; this.worldPaused=worldPaused;this.protectDialogMemory=protectDialogMemory;
    }
    public void sync(SectorAPI sector, boolean enabled) {
        sync(sector, enabled, true);
    }
    public void sync(SectorAPI sector, boolean enabled, boolean managePause) {
        memoryProtectionEnabled=enabled;
        if (this.managePause != managePause) reset();
        this.managePause = managePause;
        if (registered!=null && (registered!=sector || !enabled)) {
            var listeners=registered.getListenerManager();
            if(listeners!=null)listeners.removeListener(this);
            registered=null; reset();
        }
        if(enabled && registered==null && sector!=null && sector.getListenerManager()!=null) {
            sector.getListenerManager().addListener(this,true); registered=sector;
        }
    }
    private static InteractionDialogAPI tradingDialog(SectorAPI sector) {
        return sector!=null && (CoopMarketTradePolicy.isTrading(sector.getCampaignUI())
                || CoopMarketTradePolicy.continuesWorldForCommission(sector.getCampaignUI())
                || CoopJumpUiPolicy.continuesWorld(sector.getCampaignUI()))
                ? sector.getCampaignUI().getCurrentInteractionDialog() : null;
    }
    private void reset(){dialog=null;inputPhase=false;}
    @Override public int getListenerInputPriority(){return Integer.MAX_VALUE;}
    @Override public void processCampaignInputPreCore(List<InputEventAPI> events) {
        if(!memoryProtectionEnabled || !active.getAsBoolean()){reset();return;}
        var sector=Global.getSector();
        refreshBarFacts(sector,events);
        if(!managePause){reset();return;}
        var current=tradingDialog(sector);
        if(current==null){reset();return;}
        if(dialog!=current){dialog=current;nativePaused=sector.isPaused();}
        if(sector.isPaused()!=nativePaused){sector.setPaused(nativePaused); coop.presence.Flight.changeFlag("DIALOG_LOCAL",nativePaused);}
        inputPhase=true;
    }
    private void refreshBarFacts(SectorAPI sector,List<InputEventAPI> events) {
        if(sector==null || events==null || events.isEmpty())return;
        try {
            if(events.stream().anyMatch(event -> event!=null && (event.isKeyDownEvent() || event.isKeyUpEvent()
                    || event.isLMBDownEvent() || event.isLMBUpEvent())))
                CoopBarDialogMemory.refreshListingFacts(sector.getCampaignUI());
        } catch(RuntimeException | LinkageError ex) {
            if(!warnedBarFacts){warnedBarFacts=true;CoopLog.warn(getClass(),"Coop could not refresh native bar market facts",ex);}
        }
    }
    @Override public void processCampaignInputPreFleetControl(List<InputEventAPI> events) {
        finishInput(Global.getSector());
    }
    @Override public void processCampaignInputPostCore(List<InputEventAPI> events) { }
    public void finishInput(SectorAPI sector) {
        // Bar/details pages can write zero-duration native rule state without entering the
        // private trading pause phase. Protect it after native input, before world memory advances.
        if(!inputPhase){
            if(memoryProtectionEnabled && sector!=null && active.getAsBoolean())protectDialogMemory.run();
            return;
        }
        inputPhase=false;
        if(!active.getAsBoolean() || sector==null){reset();return;}
        protectDialogMemory.run();
        if(tradingDialog(sector)!=dialog){reset();return;}
        nativePaused=sector.isPaused();
        boolean paused=worldPaused.getAsBoolean();
        if(coop.presence.Flight.on())coop.presence.Flight.log("PAUSE","TRADE_RESTORE","CHANGE","INFO","NATIVE_LOCAL","","","","","pausedBefore",nativePaused,"paused",paused,"market",true,"scope","WORLD");
        if(sector.isPaused()!=paused){sector.setPaused(paused); coop.presence.Flight.changeFlag("MARKET_WORLD",paused);}
    }
    /** Called only by the existing host pause coordinator, before the next engine world step. */
    public void applyWorldPause(SectorAPI sector, boolean paused) {
        protectDialogMemory.run();
        var current=active.getAsBoolean()?tradingDialog(sector):null;
        if(current==null)reset();
        else if(current!=dialog){dialog=current;nativePaused=sector.isPaused();}
        // A rare missing PreFleetControl callback must not leave a private UI phase in the world.
        if(inputPhase && current==dialog){nativePaused=sector.isPaused();inputPhase=false;}
        if(sector.isPaused()!=paused){sector.setPaused(paused); coop.presence.Flight.changeFlag("MARKET_WORLD",paused);}
    }
}
