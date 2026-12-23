package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.fleets.RouteLocationCalculator;
import com.fs.starfarer.api.impl.campaign.intel.group.BlockadeFGI;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_FleetRequest;
import coop.colony.CoopColonyProvenance;
import exerelin.campaign.fleets.InvasionFleetManager;
import exerelin.campaign.intel.colony.ColonyActionStage;
import exerelin.campaign.intel.colony.ColonyExpeditionIntel;
import exerelin.campaign.intel.defensefleet.DefenseFleetIntel;
import exerelin.campaign.intel.fleets.BlockadeWrapperIntel;
import exerelin.campaign.intel.fleets.OffensiveFleetIntel;
import exerelin.campaign.intel.fleets.ReliefFleetIntelAlt;
import exerelin.campaign.intel.raid.BaseStrikeIntel;
import exerelin.campaign.intel.raid.NexRaidIntel;
import exerelin.utilities.NexUtilsMarket;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import static coop.career.NexPersonalDispatches.*;

/** Loaded only against the confirmed D API. Reuse its own target catalogue and price formula. */
final class NexDispatchNative extends Nex_FleetRequest implements NexPersonalDispatches.Native {
    public boolean port(MarketAPI m) {
        return m.isInEconomy() && m.getPrimaryEntity()!=null && m.getContainingLocation()!=null
                && !m.getContainingLocation().isHyperspace() && !m.hasCondition(Conditions.ABANDONED_STATION) && NexUtilsMarket.hasWorkingSpaceport(m);
    }
    public int maxFleetPoints() {
        var manager=InvasionFleetManager.getManager();
        if(manager==null)return 0;
        float stock=manager.getFleetRequestStock(), limit=Global.getSettings().getFloat("nex_fleetRequestMaxFP");
        return Float.isFinite(stock) && Float.isFinite(limit) ? (int)Math.min(limit,stock) : 0;
    }

    public List<Terms> quote(Kind kind, MarketAPI origin, FactionAPI sponsor, int desired) {
        if(origin==null || sponsor==null)return List.of();
        this.source=origin;this.faction=kind==Kind.RELIEF?origin.getFaction():sponsor;
        this.fleetType=FleetType.valueOf(kind.name());
        this.memory=Global.getFactory().createMemory();
        var manager=InvasionFleetManager.getManager();
        if(manager==null)return List.of();
        float stock=manager.getFleetRequestStock();
        if(!Float.isFinite(stock)||kind!=Kind.RELIEF&&(desired<MIN_FP||desired>maxFleetPoints()))return List.of();
        var result=new ArrayList<Terms>();
        for(var m:getValidTargets()) {
            if(m==null||m==origin && kind!=Kind.DEFENSE||m.getPrimaryEntity()==null||m.getFaction()==null||m.getId()==null||m.getId().isBlank()||m.getId().length()>160)continue;
            if (kind==Kind.COLONY && (m.isInEconomy() || marketAtSavedPlanet(m.getPrimaryEntity())!=m)) continue;
            if ((kind==Kind.BASESTRIKE || kind==Kind.RAID) && !NexMissionSite.current(m,Global.getSector())) continue;
            if (fleetType.isAggressive && (faction == m.getFaction() || m.getFaction().isPlayerFaction())) continue;
            if((kind==Kind.DEFENSE || kind==Kind.RELIEF) && faction.isHostileTo(m.getFaction())) continue;
            if(m.getPrimaryEntity().getContainingLocation()==null
                    || RouteLocationCalculator.findJumpPointToUse(faction,m.getPrimaryEntity())==null)continue;
            target=m;fp=kind==Kind.RELIEF?new ReliefFleetIntelAlt(origin,m).calcFP():desired;
            if(fp<1||fp>stock)continue;
            float price=updateCost();
            if(!Float.isFinite(price)||price<1||price>100_000_000)continue;
            result.add(new Terms(kind,origin,m,faction.getId(),m.getFactionId(),fp,Math.round(price),scopedRaid(kind)));
        }
        result.sort(Comparator.comparing(t->t.target().getId()));return result;
    }

    static boolean scopedRaid(Kind kind) {
        return kind==Kind.RAID;
    }

    static final class PersonalRelief extends ReliefFleetIntelAlt {
        private final String requestedFaction;
        private boolean waitingDelivery;
        private boolean deliveryStarted;

        PersonalRelief(MarketAPI origin,MarketAPI target) {
            super(origin,target);
            requestedFaction=target.getFactionId();
        }

        private boolean keepOriginalDestination() {
            if (deliveryStarted || endReason!=null || isEnding() || isEnded()) return false;
            var sector=Global.getSector();
            if (sector==null || sector.getEconomy()==null) return false;
            // Earlier saves carry Nexerelin's saved target faction without this extra field.
            String recipient=requestedFaction==null ? targetFactionId : requestedFaction;
            var indexed=sector.getEconomy().getMarket(target.getId());
            if (!target.isInEconomy() || indexed!=null && indexed!=target
                    || !java.util.Objects.equals(recipient,target.getFactionId())) {
                endEvent(EndReason.TARGET_DESTROYED);
                return false;
            }
            return indexed==target;
        }

        @Override public void advanceImpl(float amount) {
            if (!keepOriginalDestination()) return;
            if (waitingDelivery && fleet!=null && fleet.isAlive()) deliver();
            else super.advanceImpl(amount);
        }

        @Override protected void deliver() {
            if (!keepOriginalDestination()) {
                waitingDelivery=!deliveryStarted && endReason==null && !isEnding() && !isEnded();
                return;
            }
            waitingDelivery=false;
            deliveryStarted=true;
            try {
                super.deliver();
            } catch (RuntimeException ex) {
                endAfterDelay();
                coop.util.CoopLog.warn(getClass(),"Original relief delivery needs readback",ex);
            }
        }

        int cancellationRefund(int fee) { return Math.round(fee*(assembling ? 1f : 0.75f)); }
        void recall() { if (endReason == null) endEvent(EndReason.OTHER); }
        Result result(int fee){
            if(endReason==null)return deliveryStarted ? new Result("DELIVERY_NEEDS_READBACK",-1) : null;
            int refund=endReason.isCancelled()?cancellationRefund(fee):0;
            return new Result(endReason.name(),refund);
        }
    }
    static final class PersonalColony extends ColonyExpeditionIntel {
        private final String payer;

        PersonalColony(FactionAPI sponsor,MarketAPI origin,MarketAPI target,float fp,float days,String payer) {
            super(sponsor,origin,target,fp,days);
            this.payer=payer;
            setPlayerSpawned(Factions.PLAYER.equals(sponsor.getId()));
        }

        @Override public void init() {
            super.init();
            if (action==null) return;
            var landing=new PersonalColonyLanding(this);
            landing.setAbortFP(action.getAbortFP());
            stages.set(getStageIndex(action),landing);
            action=landing;
        }

        private boolean canEstablish() {
            if (getOutcome()!=null || isEnding() || isEnded()) return false;
            var market=marketAtSavedPlanet(getTargetPlanet());
            if (market==null) {
                terminateEvent(OffensiveOutcome.MARKET_NO_LONGER_EXISTS);
                return false;
            }
            if (market.isInEconomy() || !market.isPlanetConditionMarketOnly()) {
                setColonyOutcome(ColonyOutcome.QUEUE_JUMPED);
                terminateEvent(OffensiveOutcome.FAIL);
                return false;
            }
            return true;
        }

        @Override public void checkForTermination() {
            if (canEstablish()) super.checkForTermination();
        }

        @Override public void createColony() {
            var market=getTarget();
            super.createColony();
            if (!NexMissionSite.current(market,Global.getSector()) || !getFaction().getId().equals(market.getFactionId()))
                throw new IllegalStateException("Original colony could not be confirmed");
            if (isPlayerSpawned()) {
                if (!market.isPlayerOwned()) throw new IllegalStateException("Player colony ownership missing");
                CoopColonyProvenance.record(market,payer);
            }
        }
    }

    private static final class PersonalColonyLanding extends ColonyActionStage {
        private final PersonalColony expedition;

        PersonalColonyLanding(PersonalColony expedition) {
            super(expedition);
            this.expedition=expedition;
        }

        @Override public void performRaid(CampaignFleetAPI fleet,MarketAPI market) {
            if (market==getTarget() && expedition.canEstablish()) super.performRaid(fleet,market);
        }
    }

    public IntelInfoPlugin create(Terms q,String payer) {
        var a=q.origin();var b=q.target();float p=q.fp();
        var f=q.sponsor().equals(a.getFactionId()) ? a.getFaction() : Global.getSector().getFaction(q.sponsor());
        if (f == null) throw new IllegalStateException("Dispatch faction unavailable");
        float days=getTimeToLaunch(p,FleetType.valueOf(q.kind().name()));
        return switch(q.kind()){
            case RELIEF -> new PersonalRelief(a,b);
            case DEFENSE -> new DefenseFleetIntel(f,a,b,p,days);
            case BASESTRIKE -> new BaseStrikeIntel(f,a,b,p,days);
            case COLONY -> new PersonalColony(f,a,b,p,days,payer);
            case BLOCKADE -> {
                var blockade = new BlockadeWrapperIntel(f, a, b, p, days);
                if (!f.isHostileTo(b.getFaction())) blockade.setAbortIfNonHostile(false);
                yield blockade;
            }
            case RAID -> q.scopedRaid() ? new NexAuthorizedRaid(f,a,b,p,days) : new NexRaidIntel(f,a,b,p,days);
        };
    }
    public boolean launch(IntelInfoPlugin event,Terms q) {
        var manager=InvasionFleetManager.getManager();float stock=manager.getFleetRequestStock();
        if(!Float.isFinite(stock)||stock<q.fp())return false;
        if(event instanceof PersonalRelief relief) relief.init();
        else {
            var expedition=(OffensiveFleetIntel)event;
            // The faction runs the event. The per-owner journal issues all payments and cancellation refunds.
            expedition.init();
        }
        if(event.isEnded() || event.isEnding())return false;
        manager.modifyFleetRequestStock(-q.fp());
        if(Float.compare(manager.getFleetRequestStock(),stock-q.fp())!=0)throw new IllegalStateException("Fleet request stock disagrees");
        return true;
    }
    static int refundAtStage(int stage,int fee) {
        if (stage <= 1) return fee;
        if (stage == 2) return Math.round(fee*0.67f);
        return stage == 3 ? Math.round(fee*0.33f) : 0;
    }
    private static int blockadeStage(BlockadeFGI group) {
        if (group.isCurrent(GenericRaidFGI.PREPARE_ACTION)) return 1;
        if (group.isCurrent(GenericRaidFGI.TRAVEL_ACTION)) return 2;
        if (group.isCurrent(GenericRaidFGI.PAYLOAD_ACTION)) return 3;
        if (group.isCurrent(GenericRaidFGI.RETURN_ACTION)) return 4;
        return group.isSpawnedFleets() ? 4 : 1;
    }
    public int cancellationRefund(IntelInfoPlugin event,int fee) {
        if (event == null || event.isEnding() || event.isEnded() || result(event,fee) != null) return -1;
        if (event instanceof PersonalRelief relief) return relief.cancellationRefund(fee);
        if (event instanceof BlockadeWrapperIntel blockade) {
            if (blockade.fgi == null || blockade.fgi.isEnding() || blockade.fgi.isEnded()) return -1;
            int stage=blockadeStage(blockade.fgi);
            return stage<4 ? refundAtStage(stage,fee) : -1;
        }
        return event instanceof OffensiveFleetIntel fleet ? refundAtStage(fleet.getCurrentStage(),fee) : -1;
    }
    public void cancel(IntelInfoPlugin event) {
        if (event instanceof PersonalRelief relief) relief.recall();
        else if (event instanceof OffensiveFleetIntel fleet && fleet.getOutcome() == null) fleet.abortStrategicAction();
    }
    public Result cancellationResult(IntelInfoPlugin event,int fee,int quotedRefund) {
        if (event instanceof BlockadeWrapperIntel blockade && blockade.fgi!=null && blockade.fgi.isAborted())
            return new Result("CANCELLED_BY_OWNER",quotedRefund);
        return result(event,fee);
    }
    public Result result(IntelInfoPlugin event,int fee) {
        if(event instanceof PersonalRelief relief) {
            var result=relief.result(fee);
            return result==null && relief.isEnded()?new Result("ENDED_WITHOUT_RECORDED_OUTCOME",-1):result;
        }
        if (!(event instanceof OffensiveFleetIntel intel)) return null;
        var outcome=intel.getOutcome();
        if (event instanceof ColonyExpeditionIntel colony && outcome==OffensiveFleetIntel.OffensiveOutcome.SUCCESS) {
            var market=marketAtSavedPlanet(colony.getTargetPlanet());
            boolean established=colony.getColonyOutcome()==ColonyExpeditionIntel.ColonyOutcome.SUCCESS
                    && NexMissionSite.current(market,Global.getSector()) && colony.getFaction().getId().equals(market.getFactionId());
            if (event instanceof PersonalColony paid && paid.isPlayerSpawned())
                established=established && market.isPlayerOwned() && paid.payer.equals(CoopColonyProvenance.owner(market));
            return established ? new Result("SUCCESS",0) : new Result("COLONY_NEEDS_READBACK",-1);
        }
        if (event instanceof BlockadeWrapperIntel blockade && blockade.fgi!=null) {
            var group=blockade.fgi;
            if (outcome!=null) return new Result(outcome.name(),outcome.isCancelled()?refundAtStage(blockadeStage(group),fee):0);
            if (group.isSucceeded()) return new Result("SUCCESS",0);
            if (group.isFailed()) return new Result("TASK_FORCE_DEFEATED",0);
            if (group.isEnded()) return new Result("ENDED_WITHOUT_RECORDED_OUTCOME",-1);
        }
        if(outcome==null)return intel.isEnded()?new Result("ENDED_WITHOUT_RECORDED_OUTCOME",-1):null;
        return new Result(outcome.name(),outcome.isCancelled() ? refundAtStage(intel.getCurrentStage(),fee) : 0);
    }
}
