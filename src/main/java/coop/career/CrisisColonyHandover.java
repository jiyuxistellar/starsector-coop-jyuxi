package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.group.KnightsOfLuddTakeoverExpedition;
import com.fs.starfarer.api.util.Misc;
import coop.colony.CoopColonyProvenance;
import coop.combat.CoopBattleBridge;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Only the documented owner of the live target can surrender it to its original Knights armada. */
final class CrisisColonyHandover {
    static final String PREFIX = "knights-handover.";
    private static final String RECEIPT = "$coopKnightsHandover";
    private static final CareerBoard.Choice HANDOVER = new CareerBoard.Choice("VOLUNTARY", "把原殖民地交给卢德教会");
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String,String> pending;

    CrisisColonyHandover(SectorAPI sector, String host, CareerTransfers transfers) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.pending = CareerBoard.table(sector.getPersistentData(),"knightsColonyHandovers");
    }

    private record Handover(String receipt,String owner,String market,String site,String armada,
                            String factionBefore,String contact,boolean nativeDone) {
        String save() {
            return json(List.of(receipt,owner,market,site,armada,factionBefore,contact,nativeDone?1:0));
        }

        static Handover read(String raw) {
            var fields = (List<?>)CoopJson.parse(raw);
            return new Handover((String)fields.get(0),(String)fields.get(1),(String)fields.get(2),
                    (String)fields.get(3),(String)fields.get(4),(String)fields.get(5),(String)fields.get(6),
                    ((Number)fields.get(7)).intValue()==1);
        }

        Handover completed() {
            return new Handover(receipt,owner,market,site,armada,factionBefore,contact,true);
        }
    }

    private record Contact(KnightsOfLuddTakeoverExpedition expedition, MarketAPI market, CampaignFleetAPI armada) {
        CareerBoard.Card card(String owner) {
            String key = market.getId() + "|" + armada.getId();
            return CareerBoard.Card.of(PREFIX + CareerBoard.hash(key), 8, "卢德骑士接管",
                    "向原远征舰队交出 " + market.getName() + "。交接将改变殖民地归属并解除行政职务。",
                    owner, market.getId(), "待本人决定", key, List.of(HANDOVER));
        }
    }

    static boolean ownerMaySurrender(MarketAPI target, String actor, String host) {
        if (target == null || !target.isPlayerOwned() || !target.isInEconomy()) return false;
        String proven = CoopColonyProvenance.owner(target);
        return proven == null || proven.isBlank() ? host.equals(actor) : proven.equals(actor);
    }

    private boolean ready(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isInHyperspaceTransition()
                && fleet.getBattle() == null && fleet.getContainingLocation() != null;
    }

    private KnightsOfLuddTakeoverExpedition currentExpedition() {
        var memory = sector.getMemoryWithoutUpdate();
        return memory != null && memory.get(KnightsOfLuddTakeoverExpedition.KEY) instanceof KnightsOfLuddTakeoverExpedition expedition
                ? expedition : null;
    }

    private Contact find(String actor) {
        var expedition = currentExpedition();
        if (expedition == null || expedition.isSucceeded() || expedition.isAborted() || expedition.isFailed()
                || expedition.isEnding() || expedition.isEnded() || expedition.getBlockadeParams() == null) return null;
        var target = expedition.getBlockadeParams().specificMarket;
        if (!ownerMaySurrender(target, actor, host) || sector.getEconomy() == null || sector.getEconomy().getMarket(target.getId()) != target
                || target.getPrimaryEntity() == null || target.getPrimaryEntity().getId() == null
                || pending.containsKey(target.getId())) return null;
        var visitor = host.equals(actor) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(actor);
        if (!ready(visitor)) return null;
        var bridge = CoopBattleBridge.active();
        for (var fleet : expedition.getFleets()) {
            if (!ready(fleet) || fleet == visitor || fleet.getId() == null || fleet.getFaction() == null
                    || !Factions.LUDDIC_CHURCH.equals(fleet.getFaction().getId())
                    || !fleet.getMemoryWithoutUpdate().getBoolean(KnightsOfLuddTakeoverExpedition.ARMADA)
                    || !NativeCareerMissions.near(visitor, fleet)
                    || fleet.getVisibilityLevelTo(visitor) == null || fleet.getVisibilityLevelTo(visitor) == VisibilityLevel.NONE
                    || bridge != null && bridge.holdsCampaignTargetId(fleet.getId())) continue;
            return new Contact(expedition, target, fleet);
        }
        return null;
    }

    List<CareerBoard.Card> cards(String actor) {
        var contact = find(actor);
        return contact == null ? List.of() : List.of(contact.card(actor));
    }

    String execute(String actor, CareerBoard.Card card, String choice) {
        var contact = find(actor);
        if (!HANDOVER.id().equals(choice) || contact == null || !contact.card(actor).equals(card))
            return "远征舰队或殖民地归属已变化";
        var market = contact.market();
        String receipt = UUID.randomUUID().toString();
        var commander = contact.armada().getCommander();
        String person = commander == null ? null : PersonalStoryStanding.payload(commander, Factions.LUDDIC_CHURCH, .25f, null);
        var plan = new Handover(receipt,actor,market.getId(),market.getPrimaryEntity().getId(),contact.armada().getId(),
                market.getFactionId(),person==null?"":person,false);
        market.getMemoryWithoutUpdate().set(RECEIPT, receipt);
        pending.put(plan.market(),plan.save());
        return resume(plan) ? "已由卢德教会接管原殖民地，本人的声望回执已登记" : "原生接管结果正在核对";
    }

    void advance() {
        for (String saved : List.copyOf(pending.values())) resume(Handover.read(saved));
    }

    private boolean resume(Handover plan) {
        if (sector.getEconomy()==null) return false;
        var market = sector.getEconomy().getMarket(plan.market());
        if (market==null || market.getPrimaryEntity()==null || !plan.site().equals(market.getPrimaryEntity().getId())
                || !plan.receipt().equals(market.getMemoryWithoutUpdate().getString(RECEIPT))) return false;
        var expedition = currentExpedition();
        CampaignFleetAPI armada = originalArmada(plan,market,expedition);
        try {
            if (!plan.nativeDone()) {
                if (armada==null || !canFinishTakeover(plan,market,expedition,armada)) return false;
                expedition.performTakeover(true);
                if (!settled(market)) return false;
                plan = plan.completed();
                pending.put(plan.market(),plan.save());
            }
            if (!settled(market)) return false;
            finish(plan,market,armada);
            return true;
        } catch (RuntimeException | LinkageError failure) {
            CoopLog.warn(CrisisColonyHandover.class,"Could not settle the original Knights handover at " + plan.market(),failure);
            return false;
        }
    }

    private CampaignFleetAPI originalArmada(Handover plan,MarketAPI market,KnightsOfLuddTakeoverExpedition expedition) {
        if (expedition==null || expedition.getBlockadeParams()==null || expedition.getBlockadeParams().specificMarket!=market
                || expedition.getFleets()==null) return null;
        return expedition.getFleets().stream().filter(fleet -> fleet!=null && plan.armada().equals(fleet.getId()))
                .findFirst().orElse(null);
    }

    private boolean canFinishTakeover(Handover plan, MarketAPI market, KnightsOfLuddTakeoverExpedition expedition,
                                      CampaignFleetAPI armada) {
        if (!Factions.LUDDIC_CHURCH.equals(market.getFactionId())
                && (!plan.factionBefore().equals(market.getFactionId()) || !ownerMaySurrender(market,plan.owner(),host))) return false;
        if (!ready(armada) || armada.getFaction()==null || !Factions.LUDDIC_CHURCH.equals(armada.getFaction().getId())
                || !armada.getMemoryWithoutUpdate().getBoolean(KnightsOfLuddTakeoverExpedition.ARMADA)
                || expedition.isAborted() || expedition.isFailed() || expedition.isEnded()) return false;
        var bridge = CoopBattleBridge.active();
        return bridge==null || !bridge.holdsCampaignTargetId(plan.armada());
    }

    private static boolean settled(MarketAPI market) {
        return !market.isPlayerOwned() && Factions.LUDDIC_CHURCH.equals(market.getFactionId());
    }

    private void finish(Handover plan,MarketAPI market,CampaignFleetAPI armada) {
        CoopColonyProvenance.clear(market);
        if (armada!=null) {
            var memory = armada.getMemoryWithoutUpdate();
            Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "kolt", false, -1);
            Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE_WHILE_TOFF, "kolt", false, -1);
            Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, "kolt", true, -1);
            if (armada.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().forceTargetReEval();
        }
        String faction = PersonalStoryStanding.payload(null,Factions.LUDDIC_CHURCH,.25f,null);
        transfers.queue(new CareerTransfers.Effect(plan.receipt()+".storyrep.0",plan.owner(),PersonalStoryStanding.KIND,"",faction,1));
        if (!plan.contact().isEmpty())
            transfers.queue(new CareerTransfers.Effect(plan.receipt()+".storyrep.1",plan.owner(),PersonalStoryStanding.KIND,"",plan.contact(),1));
        market.getMemoryWithoutUpdate().unset(RECEIPT);
        pending.remove(plan.market());
    }
}
