package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.FactionCommissionIntel;
import com.fs.starfarer.api.util.Misc;
import coop.colony.CoopColonyProvenance;
import coop.colony.CoopColonyEarnings;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import exerelin.campaign.intel.BuyColonyIntel;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

import static coop.compat.CoopNexCommandLedger.json;

/** Transfers administration of the original market without re-buying or prematurely ending its accounting cycle. */
final class NexGovernorshipHandoff {
    static final String PREFIX=NexMissionWork.PREFIX+"governorshipHandoff.";
    private final SectorAPI sector;
    private final String host;
    private final BiPredicate<String,String> dock;
    private final Supplier<Map<String,String>> participants;
    private final Map<String,String> proposals;
    private final Map<String,MarketAPI> references;

    private record Proposal(String id,String market,String faction,String from,String to){
        String wire(){return json(List.of(id,market,faction,from,to));}
        static Proposal decode(String raw){
            var fields=(List<?>)CoopJson.parse(raw);
            return new Proposal((String)fields.get(0),(String)fields.get(1),(String)fields.get(2),
                    (String)fields.get(3),(String)fields.get(4));
        }
    }
    record Authority(String contract,FactionCommissionIntel nativeContract) {}
    @SuppressWarnings("unchecked")
    NexGovernorshipHandoff(SectorAPI sector,String host,BiPredicate<String,String> dock,Supplier<Map<String,String>> participants){
        this.sector=sector;this.host=host;this.dock=dock;this.participants=participants;
        proposals=CareerBoard.table(sector.getPersistentData(),"nexGovernorshipHandoffs");
        references=(Map<String,MarketAPI>)sector.getPersistentData().computeIfAbsent("coop.nex.governorshipHandoffMarkets.v1",
                ignored -> new java.util.LinkedHashMap<>());
    }
    private Authority authority(String actor,String faction){
        if (Factions.PLAYER.equals(faction)) return new Authority("",null);
        if (host.equals(actor) && sector==Global.getSector() && sector.getCharacterData()!=null) {
            var nativeContract=Misc.getCommissionIntel();
            return nativeContract!=null && !nativeContract.isEnding() && !nativeContract.isEnded()
                    && faction.equals(Misc.getCommissionFactionId())?new Authority("",nativeContract):null;
        }
        String contract=PersonalCommissions.activeContract(sector,actor,faction);
        return contract.isEmpty()?null:new Authority(contract,null);
    }
    static boolean propertyMatches(MarketAPI market,String faction,String expectedOwner){
        return market!=null && market.isInEconomy() && market.isPlayerOwned()
                && faction.equals(market.getFactionId()) && expectedOwner.equals(CoopColonyProvenance.owner(market));
    }
    private boolean available(MarketAPI market,String actor){
        if (!NexMissionSite.current(market,sector) || market.isHidden() || !propertyMatches(market,market.getFactionId(),actor)) return false;
        if (Factions.PLAYER.equals(market.getFactionId())) return true;
        return BuyColonyIntel.getOngoingIntel(market) instanceof NexColonyAdministration.PersonalGovernorship seat
                && actor.equals(seat.owner) && !seat.isEnding() && !seat.isEnded() && authority(actor,market.getFactionId())!=null;
    }
    private boolean at(String actor,MarketAPI market) {
        CampaignFleetAPI fleet=host.equals(actor)?sector.getPlayerFleet():CoopGuestMirrorHandle.current(actor);
        return fleet!=null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle()==null && !fleet.isInHyperspaceTransition()
                && dock.test(actor,market.getId()) && NativeCareerMissions.near(fleet,market.getPrimaryEntity());
    }
    private boolean original(Proposal proposal,MarketAPI market){
        return references.get(proposal.market())==market && market!=null && proposal.faction().equals(market.getFactionId())
                && available(market,proposal.from());
    }
    List<CareerBoard.Card> cards(String actor){
        if (sector.getEconomy()==null) return List.of();
        var rows=new ArrayList<CareerBoard.Card>();
        var seats=participants.get();
        for (var market:sector.getEconomy().getMarketsCopy()) {
            var options=new ArrayList<CareerBoard.Choice>();
            String revision=market.getFactionId();
            String note=market.getName();
            String raw=proposals.get(market.getId());
            if (raw==null) {
                if (!available(market,actor) || !at(actor,market)) continue;
                for (var entry:seats.entrySet()) if (!actor.equals(entry.getKey()) && authority(entry.getKey(),market.getFactionId())!=null) {
                    options.add(new CareerBoard.Choice("offer."+CareerBoard.hash(entry.getKey()),"将管理权委托给 "+entry.getValue()));
                }
            } else {
                var offer=Proposal.decode(raw);
                if (!original(offer,market)) continue;
                revision=offer.id();
                if (actor.equals(offer.from())) {
                    options.add(new CareerBoard.Choice("withdraw","撤回给 "+seats.getOrDefault(offer.to(),offer.to())+" 的交接"));
                } else if (actor.equals(offer.to()) && authority(actor,offer.faction())!=null && at(actor,market)) {
                    note+=" · 由 "+seats.getOrDefault(offer.from(),offer.from())+" 移交";
                    options.add(new CareerBoard.Choice("accept","本人接管原市场的行政事务"));
                }
            }
            if (!options.isEmpty()) rows.add(CareerBoard.Card.of(PREFIX+CareerBoard.hash(market.getId()),7,"殖民地行政移交",note,
                    actor,market.getId(),raw==null?"可申请":"待接管",revision,options));
        }
        return rows;
    }
    String choose(String actor,CareerBoard.Card card,String option){
        if (!cards(actor).contains(card) || card.choices().stream().noneMatch(choice -> option.equals(choice.id()))) return "原市场或行政身份已变化";
        var market=sector.getEconomy().getMarket(card.target());
        String id=market.getId(),raw=proposals.get(id);
        if (raw==null && option.startsWith("offer.")) {
            String target=participants.get().keySet().stream().filter(seat -> !actor.equals(seat)
                    && option.equals("offer."+CareerBoard.hash(seat)) && authority(seat,market.getFactionId())!=null).findFirst().orElse(null);
            if (target==null) return "接手人的行政资格已变化";
            var offer=new Proposal(UUID.randomUUID().toString(),id,market.getFactionId(),actor,target);
            references.put(id,market);proposals.put(id,offer.wire());
            return "已提交行政移交，接手人可在原港确认";
        }
        if (raw==null) return "原行政移交已变化";
        var offer=Proposal.decode(raw);
        if ("withdraw".equals(option) && actor.equals(offer.from())) {
            close(id);return "已撤回本人的行政移交";
        }
        var authority=authority(actor,offer.faction());
        if (!"accept".equals(option) || !actor.equals(offer.to()) || !original(offer,market) || authority==null) return "原行政移交已失效";
        CoopColonyEarnings.beforeHandoff(sector,market,offer.from());
        if (!Factions.PLAYER.equals(offer.faction())
                && BuyColonyIntel.getOngoingIntel(market) instanceof NexColonyAdministration.PersonalGovernorship office)
            office.handoff(actor,authority);
        CoopColonyProvenance.record(market,actor);
        NexColonyAdministration.noteHandoff(market,offer.id());
        close(id);
        return "原市场的行政管理权已移交给本人";
    }
    private void close(String market){proposals.remove(market);references.remove(market);}
    void advance(){
        if (sector.getEconomy()==null) return;
        for (String id:List.copyOf(proposals.keySet())) {
            var proposal=Proposal.decode(proposals.get(id));
            if (!original(proposal,sector.getEconomy().getMarket(id))) close(id);
        }
    }
}
