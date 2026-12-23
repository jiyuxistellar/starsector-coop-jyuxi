package coop.career;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import coop.campaign.CoopBarSync;
import coop.fleet.CoopGuestMirrorHandle;
import coop.util.CoopLog;

import java.util.*;
import java.util.function.BiPredicate;

/** Accept one original temporary bar offer on the host, using the same order ledger as permanent contacts. */
final class NexBarContracts {
    private static final String PREFIX=NexMissionWork.PREFIX+"bar.";
    private static final String ADVERTISEMENT="nexBarContract";
    private static final Set<String> SUPPORTED=Set.of("nex_dcom","tabo");
    private final SectorAPI sector;
    private final BiPredicate<String,String> docked;
    private final Map<String, Offer> seen=new LinkedHashMap<>();
    private final Map<String, String> consumed;

    private record Offer(String market, String spec, long seed, String quote) {
        String id() { return PREFIX+CareerBoard.hash(market+"|"+spec+"|"+seed); }
        String consumptionKey() { return CareerBoard.hash(spec+"|"+seed); }
        List<String> wire() { return List.of(spec,Long.toString(seed),quote); }
    }

    NexBarContracts(SectorAPI sector,BiPredicate<String,String> docked) {
        this.sector=sector;
        this.docked=docked;
        consumed=CareerBoard.table(sector.getPersistentData(),"nexAcceptedBarOffers");
    }

    static BaseHubMission local(InteractionDialogAPI dialog,String id) {
        if(id==null || !SUPPORTED.contains(id) || dialog==null || dialog.getInteractionTarget()==null)return null;
        var site=dialog.getInteractionTarget();
        var person=site.getActivePerson();
        var market=site.getMarket();
        if(person==null || market==null || person.getMarket()!=market || site.getMemoryWithoutUpdate()==null
                || !(site.getMemoryWithoutUpdate().get("$BarCMD") instanceof BarCMD menu)) return null;
        var bar=menu.getWrapperFor(id);
        if(bar==null || !id.equals(bar.getSpecId()) || !(bar.getMission() instanceof BaseHubMission original)
                || !original.isBarEvent() || original.getPerson()!=person || !id.equals(original.getMissionId())
                || original.getCurrentStage()!=null || !NexMilitaryContract.supported(original)) return null;
        return original;
    }

    static void advertise(InteractionDialogAPI dialog,Map<String,Object> message) {
        if(dialog==null || dialog.getInteractionTarget()==null || dialog.getPlugin()==null || dialog.getPlugin().getMemoryMap()==null)return;
        var frame=dialog.getPlugin().getMemoryMap().get(MemKeys.LOCAL);
        if(frame==null)return;
        String spec=frame.getString("$missionId");
        var mission=local(dialog,spec);
        if(mission==null)return;
        var site=dialog.getInteractionTarget();
        var bar=((BarCMD)site.getMemoryWithoutUpdate().get("$BarCMD")).getWrapperFor(spec);
        Long seed=CoopBarSync.readEventSeed(bar);
        String proof=NexMilitaryContract.barQuote(mission);
        if(seed!=null && proof!=null)message.put(ADVERTISEMENT,new Offer(site.getMarket().getId(),spec,seed,proof).wire());
    }

    void observe(String actor,Map<String,Object> message) {
        seen.remove(actor);
        if(!(message.get("dockMarket") instanceof String market) || market.isBlank() || market.length()>160
                || !(message.get(ADVERTISEMENT) instanceof List<?> values) || values.size()!=3
                || !(values.get(0) instanceof String spec) || !SUPPORTED.contains(spec)
                || !(values.get(1) instanceof String seed) || !seed.matches("-?[0-9]{1,19}")
                || !(values.get(2) instanceof String proof) || !proof.matches("[a-f0-9-]{36}"))return;
        try {seen.put(actor,new Offer(market,spec,Long.parseLong(seed),proof));}
        catch(NumberFormatException malformed){/* An invalid seed cannot identify a native offer. */}
    }

    List<CareerBoard.Card> cards(String actor) {
        var offer=seen.get(actor);
        var port=present(actor,offer);
        if(port==null || consumed.containsKey(offer.consumptionKey()))return List.of();
        return List.of(CareerBoard.Card.of(offer.id(),10,"nex_dcom".equals(offer.spec())?"酒馆产业破坏委托":"酒馆战术轰炸委托",
                port.getName()+" · 核对同一份原版报价后接取",actor,offer.market(),"可接取",offer.quote(),
                List.of(new CareerBoard.Choice("acceptBar","以本人身份接下当前报价"))));
    }

    private MarketAPI present(String actor,Offer offer) {
        if(offer==null || sector.getEconomy()==null || !docked.test(actor,offer.market()))return null;
        var fleet=CoopGuestMirrorHandle.current(actor);
        var market=sector.getEconomy().getMarket(offer.market());
        return fleet!=null && fleet.getBattle()==null && !fleet.isInHyperspaceTransition() && NexMissionSite.current(market,sector)
                && NativeCareerMissions.near(fleet,market.getPrimaryEntity())?market:null;
    }

    boolean owns(CareerBoard.Card card) {return card.id().startsWith(PREFIX);}

    interface Accept { String run(String actor,BaseHubMission mission,Runnable original); }

    String accept(String actor,CareerBoard.Card card,String option,Accept accept) {
        var offer=seen.get(actor);
        var market=present(actor,offer);
        if(market==null || !actor.equals(card.owner()) || !offer.id().equals(card.id()) || !"acceptBar".equals(option)
                || !cards(actor).contains(card))return "酒馆、停靠状态或报价已经变化";
        var ui=sector.getCampaignUI();
        if(ui==null || ui.getCurrentInteractionDialog()!=null)return "房主当前有原生对话，请稍后重新核对酒馆报价";
        var data=PortsideBarData.getInstance();
        if(data==null)return "当前没有这份原生酒馆委托";
        var candidates=data.getEvents().stream().filter(event -> event!=null && event.getClass()==HubMissionBarEventWrapper.class)
                .map(event -> (HubMissionBarEventWrapper)event).filter(bar -> offer.spec().equals(bar.getSpecId())
                        && Objects.equals(CoopBarSync.readEventSeed(bar),offer.seed()) && (bar.getShownAt()==null || bar.getShownAt()==market)).toList();
        if(candidates.size()!=1)return "原生酒馆报价已经更新";
        var bar=candidates.get(0);
        if(bar.getMission()!=null)return "酒馆报价正在使用，请稍后重试";
        BaseHubMission mission=null;
        try {
            if(!bar.shouldShowAtMarket(market) || !(bar.getMission() instanceof BaseHubMission nativeMission)
                    || !NexMilitaryContract.supported(nativeMission))return "该市场不再提供此原生委托";
            mission=nativeMission;
            mission.createAndAbortIfFailed(market,true);
            if(mission.isMissionCreationAborted() || mission.getPerson()==null || mission.getPerson().getMarket()!=market
                    || !offer.quote().equals(NexMilitaryContract.barQuote(mission)))return "房主的原生目标或报价已变化";
            final BaseHubMission original=mission;
            return accept.run(actor,mission,()->{
                consumed.put(offer.consumptionKey(),actor);
                original.accept(null,null);
                if(original.getCurrentStage()!=null)BarEventManager.getInstance().notifyWasInteractedWith(bar);
            });
        } catch(RuntimeException | LinkageError error) {
            CoopLog.warn(NexBarContracts.class,"Native bar mission could not be accepted",error);
            return "原生酒馆委托结果待核对";
        } finally {
            if(!consumed.containsKey(offer.consumptionKey()) && (mission==null || mission.getCurrentStage()==null))bar.abortMission();
        }
    }

    void clear() {seen.clear();}
}
