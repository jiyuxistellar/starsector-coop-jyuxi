package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.TriTachyonDeal;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel.ContactState;
import com.fs.starfarer.api.impl.campaign.intel.events.TriTachyonHostileActivityFactor;
import coop.career.CareerBoard.Card;
import coop.career.CareerBoard.Choice;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;

/** Uses the stock Tri-Tachyon agreement for the shared campaign and its bilateral market effects. */
final class CrisisTradePartnership {
    static final String PREFIX = "tri-tachyon-partnership.";
    private static final String DECISION = PREFIX + "decision";
    private static final String AGREEMENT = "agreement";
    private static final String TITLE = "速子科技战略伙伴协议";
    private static final String TERMS = "无须预付款。双方殖民地按对方殖民地总规模获得通达性。";

    private enum State {
        PENDING("等待房主裁决"), APPLYING("正在确认原生协议"), APPLIED("原生协议已生效"),
        REJECTED("房主已驳回"), STALE("原生签约条件已变化"), REVIEW("原生协议待核对");

        final String label;
        State(String label) { this.label = label; }
    }

    private record Offer(PersonAPI person, MarketAPI market) {
        String id() { return PREFIX + CareerBoard.hash(json(List.of(person.getId(), market.getId()))); }
    }

    private record Proposal(String nonce, String offer, String owner, String market, State state) {
        Proposal with(State next) { return new Proposal(nonce, offer, owner, market, next); }
        String serialize() {
            return json(Map.of("nonce", nonce, "offer", offer, "owner", owner, "market", market, "state", state.name()));
        }
        static Proposal parse(String raw) {
            if (raw == null) return null;
            var row = CoopJson.parseObject(raw);
            return new Proposal((String) row.get("nonce"), (String) row.get("offer"), (String) row.get("owner"),
                    (String) row.get("market"), State.valueOf((String) row.get("state")));
        }
    }

    private final SectorAPI sector;
    private final String host;
    private final Function<String, CampaignFleetAPI> actors;
    private final Map<String, String> journal;

    CrisisTradePartnership(SectorAPI sector, String host, Function<String, CampaignFleetAPI> actors) {
        this.sector = sector;
        this.host = host;
        this.actors = actors;
        journal = CareerBoard.table(sector.getPersistentData(), "tradePartnership");
    }

    List<Card> cards(String viewer) {
        var rows = new ArrayList<Card>();
        var proposal = current();
        if (proposal != null) {
            List<Choice> choices = List.of();
            if (host.equals(viewer) && proposal.state() == State.PENDING) {
                choices = offer(proposal.owner(), proposal.offer()) == null ? List.of(new Choice("REJECT", "驳回提议"))
                        : List.of(new Choice("APPROVE", "批准签约"), new Choice("REJECT", "驳回提议"));
            }
            String status = proposal.state().label;
            if (proposal.state() == State.APPLIED && Global.getSector() == sector
                    && sector.getPlayerMemoryWithoutUpdate() != null && TriTachyonDeal.brokeDeal()) {
                status = "原生协议已解除";
            }
            rows.add(Card.of(DECISION, 8, TITLE, TERMS, proposal.owner(), proposal.market(), status,
                    proposal.nonce(), choices));
        }
        if (mayPropose(proposal)) for (var offer : offers(viewer)) {
            var name = offer.person().getNameString();
            String details = name == null || name.isBlank() ? TERMS : name + " · " + TERMS;
            rows.add(Card.of(offer.id(), 8, TITLE, details, viewer, offer.market().getId(), "可提议签约",
                    proposal == null ? "" : proposal.nonce(), List.of(new Choice("PROPOSE", "通过联系人提议签约"))));
        }
        return List.copyOf(rows);
    }

    String execute(String player, String card, String choice) {
        var prior = current();
        if ("PROPOSE".equals(choice) && mayPropose(prior)) {
            var offer = offer(player, card);
            if (offer == null) return "原生签约条件已变化";
            var proposal = new Proposal(UUID.randomUUID().toString(), offer.id(), player, offer.market().getId(), State.PENDING);
            save(proposal);
            return "签约提议已记录";
        }
        if (!host.equals(player) || !DECISION.equals(card) || prior == null || prior.state() != State.PENDING)
            return "该提议无法裁决";
        if ("REJECT".equals(choice)) return complete(prior, State.REJECTED);
        if (!"APPROVE".equals(choice)) return "无效的签约操作";
        if (offer(prior.owner(), prior.offer()) == null) return complete(prior, State.STALE);
        var applying = prior.with(State.APPLYING);
        save(applying);
        return apply(applying);
    }

    void advance() {
        var proposal = current();
        if (proposal == null) return;
        if (proposal.state() == State.APPLYING) apply(proposal);
        if (proposal.state() == State.PENDING && offer(proposal.owner(), proposal.offer()) == null) complete(proposal, State.STALE);
    }

    private String apply(Proposal proposal) {
        try {
            var nativeDeal = TriTachyonDeal.get();
            if (confirmed(nativeDeal)) {
                // The stock constructor may have been interrupted during its immediate economy update.
                nativeDeal.economyUpdated();
                return complete(proposal, State.APPLIED);
            }
            if (nativeDeal != null || TriTachyonDeal.hasDeal()) return complete(proposal, State.REVIEW);
            if (offer(proposal.owner(), proposal.offer()) == null) return complete(proposal, State.STALE);
            var created = new TriTachyonDeal(null);
            return complete(proposal, confirmed(created) ? State.APPLIED : State.REVIEW);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Native Tri-Tachyon partnership completion is pending", ex);
            return State.APPLYING.label;
        }
    }

    private boolean confirmed(TriTachyonDeal deal) {
        return deal != null && deal == TriTachyonDeal.get() && TriTachyonDeal.hasDeal()
                && !deal.isEnded() && !deal.isEnding() && sector.getIntelManager().getIntel(TriTachyonDeal.class).contains(deal);
    }

    private Offer offer(String actor, String id) {
        return offers(actor).stream().filter(offer -> offer.id().equals(id)).findFirst().orElse(null);
    }

    private List<Offer> offers(String actor) {
        if (!negotiable()) return List.of();
        var fleet = actors.apply(actor);
        if (fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null
                || fleet.isInHyperspaceTransition()) return List.of();
        var offers = new ArrayList<Offer>();
        for (var raw : sector.getIntelManager().getIntel(ContactIntel.class)) {
            if (!(raw instanceof ContactIntel contact) || contact.isEnded() || contact.isEnding() || contact.isHidden()
                    || (contact.getState() != ContactState.PRIORITY && contact.getState() != ContactState.NON_PRIORITY)) continue;
            var person = contact.getPerson();
            if (person == null || person.getFaction() == null || !Factions.TRITACHYON.equals(person.getFaction().getId())
                    || person.getImportance() == null || person.getImportance().ordinal() < PersonImportance.HIGH.ordinal()
                    || person.getId() == null || person.getId().isBlank()) continue;
            var market = person.getMarket();
            if (market == null || market.getId() == null || !market.isInEconomy() || market.hasCondition(Conditions.DECIVILIZED)
                    || sector.getEconomy().getMarket(market.getId()) != market || market.getPrimaryEntity() == null
                    || contact.getMapLocation(null) != market.getPrimaryEntity()
                    || !NativeCareerMissions.near(fleet, market.getPrimaryEntity())) continue;
            var directory = market.getCommDirectory();
            var entry = directory == null ? null : directory.getEntryForPerson(person);
            if (entry == null || entry.isHidden() || entry.getEntryData() != person) continue;
            var offer = new Offer(person, market);
            if (offers.stream().noneMatch(existing -> Objects.equals(existing.id(), offer.id()))) offers.add(offer);
        }
        return offers;
    }

    private boolean negotiable() {
        if (Global.getSector() != sector || sector.getMemoryWithoutUpdate() == null
                || sector.getPlayerMemoryWithoutUpdate() == null || sector.getEconomy() == null
                || sector.getIntelManager() == null || sector.getFaction(Factions.TRITACHYON) == null) return false;
        var playerFaction = sector.getFaction(Factions.PLAYER);
        return playerFaction != null && !playerFaction.isAtBest(Factions.TRITACHYON, RepLevel.HOSTILE)
                && TriTachyonHostileActivityFactor.isPlayerCounterRaidedTriTach()
                && !TriTachyonDeal.hasDeal() && !TriTachyonDeal.brokeDeal() && TriTachyonDeal.get() == null;
    }

    static List<Integer> colonySizes(SectorAPI sector) {
        int player=0, corporation=0;
        for (var market:sector.getEconomy().getMarketsCopy()) {
            if (market.hasCondition(Conditions.DECIVILIZED)) continue;
            if (Factions.PLAYER.equals(market.getFactionId())) player+=market.getSize();
            if (Factions.TRITACHYON.equals(market.getFactionId())) corporation+=market.getSize();
        }
        return List.of(player,corporation);
    }

    static void mirrorAccessibility(SectorAPI sector,boolean active,Object sizes) {
        if (sector!=Global.getSector() || sector.getEconomy()==null) return;
        int player=0, corporation=0;
        if (active) {
            if (!(sizes instanceof List<?> row) || row.size()!=2
                    || !(row.get(0) instanceof Number first) || !(row.get(1) instanceof Number second)
                    || first.longValue()<0 || first.longValue()>100_000 || second.longValue()<0 || second.longValue()>100_000)
                return;
            player=first.intValue();
            corporation=second.intValue();
        }
        var localDeal=TriTachyonDeal.get();
        if (localDeal!=null) sector.getEconomy().removeUpdateListener(localDeal);
        var playerFaction=sector.getPlayerFaction();
        var corporateFaction=sector.getFaction(Factions.TRITACHYON);
        for (var market:sector.getEconomy().getMarketsCopy()) {
            var access=market.getAccessibilityMod();
            if (access==null) continue;
            int counterpartSize=0;
            FactionAPI counterpart=null;
            if (Factions.TRITACHYON.equals(market.getFactionId())) {
                counterpartSize=player;
                counterpart=playerFaction;
            } else if (Factions.PLAYER.equals(market.getFactionId())) {
                counterpartSize=corporation;
                counterpart=corporateFaction;
            }
            var modifier=access.getFlatBonus(TriTachyonDeal.ACCESS_MOD_ID);
            if (counterpartSize==0 || counterpart==null) {
                if (modifier!=null) access.unmodifyFlat(TriTachyonDeal.ACCESS_MOD_ID);
            } else {
                float value=counterpartSize*TriTachyonDeal.MARKET_SIZE_TO_ACCESSIBILITY;
                String label="Strategic partnership with "+counterpart.getDisplayName();
                if (modifier==null || modifier.value!=value || !label.equals(modifier.desc))
                    access.modifyFlat(TriTachyonDeal.ACCESS_MOD_ID,value,label);
            }
        }
    }

    private Proposal current() { return Proposal.parse(journal.get(AGREEMENT)); }
    private void save(Proposal proposal) { journal.put(AGREEMENT, proposal.serialize()); }
    private String complete(Proposal proposal, State state) {
        save(proposal.with(state));
        return state.label;
    }
    private static boolean mayPropose(Proposal proposal) {
        return proposal == null || proposal.state() == State.STALE || proposal.state() == State.REJECTED;
    }
}
