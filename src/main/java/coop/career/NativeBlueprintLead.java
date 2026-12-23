package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.FleetTypes;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.BlueprintIntel;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;

import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** The original contact generates the item, location, price and competitors on the buyer's campaign. */
public final class NativeBlueprintLead extends BlueprintIntel {
    static final String ID = "sitm";
    private enum Closed { REFUNDED }
    private static final VarHandle LEGACY_ITEM = LegacyRuinsRelay.field(BlueprintIntel.class, "item", SpecialItemData.class);
    private static final VarHandle LEGACY_PRICE = LegacyRuinsRelay.field(BlueprintIntel.class, "price", int.class);
    private static final VarHandle LEGACY_SITE = LegacyRuinsRelay.field(BlueprintIntel.class, "entity", SectorEntityToken.class);
    private static final VarHandle LEGACY_SYSTEM = LegacyRuinsRelay.field(BlueprintIntel.class, "system", StarSystemAPI.class);

    private String sharedQuote;
    private float beforePurchase;
    private boolean remoteBuyer;
    private boolean worldCopy;
    private boolean suppressLocalPather;

    @Override
    public void accept(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        SectorAPI sector = Global.getSector();
        var channel = CoopCareerIntel.blueprintChannel(sector);
        if (!worldCopy && channel != null && dialog != null) {
            var quote = capture(sector, this, UUID.randomUUID().toString(), false);
            if (quote != null && stockPrice(quote)) {
                sharedQuote = json(quote.wire());
                beforePurchase = sector.getPlayerFleet().getCargo().getCredits().get();
                remoteBuyer = channel.blueprintGuest();
                if (remoteBuyer) getTriggers().clear();
                else bindCompetitors(this, system);
            }
        }
        super.accept(dialog, scopes);
        if (sharedQuote != null) sector.getListenerManager().removeListener(this);
    }

    @Override
    public void addSpecialItemDropOnlyUseInAcceptImplNotUndoneOnAbort(SectorEntityToken target, SpecialItemData drop) {
        if (sharedQuote == null) super.addSpecialItemDropOnlyUseInAcceptImplNotUndoneOnAbort(target, drop);
    }

    @Override
    public boolean callEvent(String rule, InteractionDialogAPI dialog, List<Misc.Token> params,
                             Map<String, MemoryAPI> scopes) {
        if (!worldCopy && sharedQuote != null && "sitmPostAccept".equals(rule)
                && "addContacts".equals(params.get(0).getString(scopes))) {
            var sector = Global.getSector();
            var channel = CoopCareerIntel.blueprintChannel(sector);
            var quote = SharedBlueprintLeads.Quote.read(CoopJson.parseObject(sharedQuote));
            float after = sector.getPlayerFleet().getCargo().getCredits().get();
            if (channel != null && Float.compare(after, beforePurchase - quote.price()) == 0) {
                channel.blueprintPurchased(quote, this);
            } else {
                // The stock post-accept rule did not leave its expected debit. Never advertise an unpaid lead.
                finish(this, false);
            }
        }
        return super.callEvent(rule, dialog, params, scopes);
    }

    @Override
    public void reportAboutToShowLootToPlayer(CargoAPI loot, InteractionDialogAPI dialog) {
        if (sharedQuote == null) super.reportAboutToShowLootToPlayer(loot, dialog);
    }

    @Override
    protected void notifyEnding() {
        suppressLocalPather = sharedQuote != null && (remoteBuyer || getCurrentStage() == Closed.REFUNDED);
        try {
            super.notifyEnding();
        } finally {
            suppressLocalPather = false;
        }
    }

    @Override
    public PersonAPI getPerson() {
        return suppressLocalPather ? null : super.getPerson();
    }

    static void finish(BlueprintIntel mission, boolean found) {
        if (mission.getCurrentStage() != Stage.GET_ITEM || mission.isEnding() || mission.isEnded()) return;
        if (!found) mission.setNoPenaltyFailureStage(Closed.REFUNDED);
        mission.setCurrentStage(found ? Stage.COMPLETED : Closed.REFUNDED, null, null);
    }

    boolean shared() {
        return sharedQuote != null;
    }

    static SharedBlueprintLeads.Quote capture(SectorAPI sector, BlueprintIntel mission, String id, boolean legacy) {
        if (LEGACY_ITEM == null || LEGACY_PRICE == null || LEGACY_SITE == null || LEGACY_SYSTEM == null) return null;
        var item = (SpecialItemData) LEGACY_ITEM.get(mission);
        var site = (SectorEntityToken) LEGACY_SITE.get(mission);
        var system = (StarSystemAPI) LEGACY_SYSTEM.get(mission);
        var person = mission.getPerson();
        if (item == null || site == null || system == null || person == null || person.getMarket() == null
                || person.getFaction() == null) return null;
        String key = siteKey(sector, site);
        if (key == null || site.getStarSystem() != system) return null;
        int scavengers = 0;
        boolean mercenary = false;
        for (var trigger : mission.getTriggers()) {
            if (competitionRange(trigger, system) == null) continue;
            for (var action : trigger.getActions()) {
                if (!(action instanceof CreateFleetAction create) || create.params == null) continue;
                if (Factions.SCAVENGERS.equals(create.params.factionId)) scavengers++;
                if (Factions.MERCENARY.equals(create.params.factionId)) mercenary = true;
            }
        }
        return new SharedBlueprintLeads.Quote(id, key, CoopWorldIdentityRegistry.locationKey(system),
                person.getMarket().getId(), person.getFaction().getId(), item.getId(), item.getData(),
                (int) LEGACY_PRICE.get(mission), mission.getRewardMultFraction(), mission.getQuality(),
                Objects.requireNonNullElse(person.getImportance(), PersonImportance.MEDIUM),
                scavengers, mercenary, legacy);
    }

    static SectorEntityToken legacySite(BlueprintIntel mission) {
        return LEGACY_SITE == null ? null : (SectorEntityToken) LEGACY_SITE.get(mission);
    }

    static boolean detachLegacy(SectorAPI sector, BlueprintIntel mission, SharedBlueprintLeads.Quote quote, boolean guest) {
        var site = legacySite(mission);
        if (site == null || !available(site)) return false;
        var extra = BaseSalvageSpecial.getExtraSalvage(site);
        if (extra == null || extra.cargo == null) return false;
        var item = new SpecialItemData(quote.type(), quote.item());
        if (extra.cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL, item) < 1) return false;
        extra.cargo.removeItems(CargoAPI.CargoItemType.SPECIAL, item, 1);
        sector.getListenerManager().removeListener(mission);
        if (guest) mission.getTriggers().clear();
        else bindCompetitors(mission, site.getStarSystem());
        if (mission instanceof NativeBlueprintLead adapter) {
            adapter.sharedQuote = json(quote.wire());
            adapter.remoteBuyer = guest;
        }
        return true;
    }

    static String siteKey(SectorAPI sector, SectorEntityToken site) {
        if (site == null || site.getStarSystem() == null || !site.hasTag(Tags.SALVAGEABLE) && !(site instanceof PlanetAPI))
            return null;
        if (site instanceof PlanetAPI planet && (planet.isStar() || planet.getMarket() == null
                || !Misc.hasRuins(planet.getMarket()))) return null;
        String key = CoopWorldIdentityRegistry.entityKey(site);
        return key != null && !key.isBlank() && key.length() <= 200
                && CoopWorldIdentityRegistry.resolveEntity(sector, key) == site ? key : null;
    }

    static boolean available(SectorEntityToken site) {
        if (site == null || !site.isAlive() || site.isExpired() || site.hasTag(Tags.FADING_OUT_AND_EXPIRING)) return false;
        if (site instanceof PlanetAPI planet) return planet.getMarket() != null
                && planet.getMarket().isPlanetConditionMarketOnly() && Misc.hasUnexploredRuins(planet.getMarket());
        return site.hasTag(Tags.SALVAGEABLE) && (!Entities.DEBRIS_FIELD_SHARED.equals(site.getCustomEntityType())
                || !site.getMemoryWithoutUpdate().getBoolean("$scavenged"));
    }

    static boolean stockPrice(SharedBlueprintLeads.Quote quote) {
        var settings = Global.getSettings();
        if (settings == null) return false;
        String item = quote.item();
        try {
            int value = switch (quote.type()) {
                case Items.FIGHTER_BP -> {
                    var spec = settings.getFighterWingSpec(item);
                    yield spec != null && spec.hasTag(Items.TAG_RARE_BP) && !spec.hasTag(Tags.NO_DROP)
                            ? (int) spec.getBaseValue() : 0;
                }
                case Items.WEAPON_BP -> {
                    var spec = settings.getWeaponSpec(item);
                    yield spec != null && spec.hasTag(Items.TAG_RARE_BP) && !spec.hasTag(Tags.NO_DROP)
                            ? (int) spec.getBaseValue() : 0;
                }
                case Items.SHIP_BP -> {
                    var spec = settings.getHullSpec(item);
                    yield spec != null && spec.hasTag(Items.TAG_RARE_BP) && !spec.hasTag(Tags.NO_DROP)
                            ? (int) spec.getBaseValue() : 0;
                }
                default -> 0;
            };
            return value > 0 && getRoundNumber(value * (1.5f + (1f - quote.discount()))) == quote.price();
        } catch (RuntimeException unknownSpec) {
            return false;
        }
    }

    static NativeBlueprintLead worldCopy(SectorAPI sector, SharedBlueprintLeads.Quote quote, SectorEntityToken target) {
        var mission = new NativeBlueprintLead();
        mission.worldCopy = true;
        mission.sharedQuote = json(quote.wire());
        mission.entity = target;
        mission.system = target.getStarSystem();
        mission.item = new SpecialItemData(quote.type(), quote.item());
        mission.price = quote.price();
        mission.setMissionId(ID);
        mission.setQuality(quote.quality());
        mission.setGenRandom(new Random(UUID.fromString(quote.id()).getMostSignificantBits()));
        mission.setStartingStage(Stage.GET_ITEM);
        mission.setSuccessStage(Stage.COMPLETED);
        mission.setNoRepChanges();
        mission.addTag(Tags.INTEL_EXPLORATION);
        // The canonical NPC encounter uses the buyer's original seller faction and market.
        var seller = Global.getFactory().createPerson();
        seller.setFaction(quote.faction());
        seller.setImportance(quote.importance());
        seller.setMarket(sector.getEconomy().getMarket(quote.market()));
        mission.setPersonOverride(seller);
        for (int i = 0; i < quote.scavengers(); i++) mission.addScavenger();
        if (quote.mercenary()) mission.addMercenary();
        bindCompetitors(mission, mission.system);
        return mission;
    }

    private void addScavenger() {
        beginWithinHyperspaceRangeTrigger(system, 3f, false, Stage.GET_ITEM);
        triggerCreateFleet(FleetSize.LARGE, FleetQuality.DEFAULT, Factions.SCAVENGERS, FleetTypes.SCAVENGER_MEDIUM, system);
        triggerAutoAdjustFleetStrengthMajor();
        triggerSetFleetFaction(Factions.INDEPENDENT);
        triggerMakeLowRepImpact();
        triggerSpawnFleetNear(system.getCenter(), null, "$sitm_ref");
        triggerFleetSetTravelActionText("exploring system");
        triggerFleetSetPatrolActionText("scanning local volume");
        triggerOrderFleetPatrol(system, true, Tags.SALVAGEABLE, Tags.PLANET);
        triggerFleetSetWarnAttack("SITMScavWarning", "SITMScavAttack", Stage.GET_ITEM);
        endTrigger();
    }

    private void addMercenary() {
        beginWithinHyperspaceRangeTrigger(system, 3f, false, Stage.GET_ITEM);
        triggerCreateFleet(FleetSize.VERY_LARGE, FleetQuality.VERY_HIGH, Factions.MERCENARY, FleetTypes.PATROL_LARGE, system);
        triggerSetFleetFaction(Factions.INDEPENDENT);
        triggerSetFleetOfficers(OfficerNum.MORE, OfficerQuality.HIGHER);
        triggerAutoAdjustFleetStrengthMajor();
        triggerMakeLowRepImpact();
        triggerFleetAllowLongPursuit();
        triggerSetFleetAlwaysPursue();
        triggerSpawnFleetNear(system.getCenter(), null, "$sitm_ref");
        triggerOrderFleetPatrol(system, true, Tags.JUMP_POINT);
        triggerFleetSetWarnAttack("SITMMercWarning", "SITMMercAttack", Stage.GET_ITEM);
        endTrigger();
    }

    private static void bindCompetitors(BlueprintIntel mission, StarSystemAPI system) {
        for (var trigger : mission.getTriggers()) {
            var stock = competitionRange(trigger, system);
            if (stock != null) trigger.setCondition(new RoomRange(stock));
        }
    }

    private static InHyperRangeOfEntityChecker competitionRange(MissionTrigger trigger, StarSystemAPI system) {
        // The StarSystemAPI overload stores the system center in the stock checker.
        if (trigger.getCondition() instanceof InHyperRangeOfEntityChecker range && range.entity == system.getCenter()
                && range.rangeLY == 3f && !range.requirePlayerInHyperspace && trigger.getStages().equals(Set.of(Stage.GET_ITEM))) {
            return range;
        }
        return null;
    }

    private static final class RoomRange implements ConditionChecker {
        private final InHyperRangeOfEntityChecker stock;

        RoomRange(InHyperRangeOfEntityChecker stock) {
            this.stock = stock;
        }

        @Override public boolean conditionsMet() {
            if (stock.conditionsMet()) return true;
            var channel = CoopCareerIntel.blueprintChannel(Global.getSector());
            return channel != null && channel.blueprintCompetitorInRange(stock.entity, stock.rangeLY);
        }
    }

    static boolean near(CampaignFleetAPI fleet, SectorEntityToken target) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null
                && NativeCareerMissions.near(fleet, target);
    }
}
