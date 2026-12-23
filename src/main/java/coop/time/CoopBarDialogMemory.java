package coop.time;

import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.BarEventDialogPlugin;
import com.fs.starfarer.api.impl.campaign.missions.BlueprintIntel;
import com.fs.starfarer.api.impl.campaign.missions.CheapCommodityMission;
import com.fs.starfarer.api.impl.campaign.missions.CustomProductionContract;
import com.fs.starfarer.api.impl.campaign.missions.ExtractionMission;
import com.fs.starfarer.api.impl.campaign.missions.HandMeDownFreighter;
import com.fs.starfarer.api.impl.campaign.missions.HijackingMission;
import com.fs.starfarer.api.impl.campaign.missions.MercsOnTheRun;
import com.fs.starfarer.api.impl.campaign.missions.ProcurementMission;
import com.fs.starfarer.api.impl.campaign.missions.SecurityCodes;
import com.fs.starfarer.api.impl.campaign.missions.SmugglingMission;
import com.fs.starfarer.api.impl.campaign.missions.SurplusShipHull;
import com.fs.starfarer.api.impl.campaign.missions.academy.GABuyArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GACelestialObject;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.academy.GARansomResearcher;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.cb.MilitaryCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.UnderworldCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionHub;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.fleet.FleetMemberAPI;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;

/** Owns native mission offer and market-menu timers across bar and contact dialog scopes. */
final class CoopBarDialogMemory {
    private static final List<String> MARKET_MENU = List.of("$menuState", "$tradeMode", "$lastTradeMode");
    private static final List<String> CONTRACT_FLAGS = List.of("$cpc_trade", "$cpc_military",
            "$cpc_armsDealer", "$cpc_barEvent");
    private static final List<String> CONTRACT_TEXT = List.of("$cpc_maxCapacity", "$cpc_costPercent", "$cpc_days");
    private static final List<String> CONTRACT_FIELDS = List.of("$cpc_trade", "$cpc_military",
            "$cpc_armsDealer", "$cpc_barEvent", "$cpc_maxCapacity", "$cpc_costPercent", "$cpc_days");
    private static final List<String> FREIGHTER_FIELDS = List.of("$hmdf_price", "$hmdf_member", "$hmdf_ref2");
    private static final List<String> SURPLUS_FIELDS = List.of("$sShip_price", "$sShip_member", "$sShip_ref2");
    private static final Set<String> BOUNTY_DIFFICULTIES = Set.of("LOW", "NORMAL", "HIGH");
    private static final Map<String, Set<String>> ACADEMY_VARIATIONS = Map.of(
            "$gaData_variation", Set.of("BASIC", "REMNANTS", "PULSAR", "DECIV"),
            "$gaCO_variation", Set.of("BASIC", "PULSAR", "BLACK_HOLE"),
            "$gaVIP_variation", Set.of("BASIC", "KANTA"),
            "$gaBA_variation", Set.of("PIRATE", "PATHER"),
            "$gaRR_variation", Set.of("PIRATE", "CHURCH"));
    private static final List<String> SMUGGLING_CARGO = List.of("$smug_commodityId", "$smug_commodityName", "$smug_quantity");

    private enum Offer {
        CONTRACT("cpc", CustomProductionContract.class, CONTRACT_FIELDS),
        COMMODITY("cheapCom", CheapCommodityMission.class, List.of("$cheapCom_variation", "$cheapCom_totalPrice",
                "$cheapCom_commodityId", "$cheapCom_quantity", "$cheapCom_ref2", "$cheapCom_barEvent")),
        // The difficulty rules choose bar versus contact before showBountyDetail refreshes these flags.
        MILITARY_BOUNTY("mcb", MilitaryCustomBounty.class, List.of("$mcb_barEvent")),
        UNDERWORLD_BOUNTY("ucb", UnderworldCustomBounty.class, List.of("$ucb_barEvent")),
        NEX_SHIP("nex_bShip", "nex_bShip_start", "exerelin.campaign.intel.missions.BuyShip",
                List.of("$nex_bShip_barEvent", "$nex_bShip_price", "$nex_bShip_member", "$nex_bShip_ref2")),
        SECURITY_CODES("seco", SecurityCodes.class, List.of("$seco_price")),
        BLUEPRINT_INTEL("sitm", BlueprintIntel.class, List.of("$sitm_price")),
        MERCENARIES("motr", "motr_textBar1", MercsOnTheRun.class::isInstance,
                List.of("$motr_price", "$motr_numberOfMarines")),
        EXTRACTION("extr", ExtractionMission.class, List.of("$extr_variation")),
        PROCUREMENT("proCom", ProcurementMission.class, List.of("$proCom_barEvent", "$proCom_variation",
                "$proCom_underworld", "$proCom_commodityName", "$proCom_quantity", "$proCom_pricePerUnit",
                "$proCom_totalPrice", "$proCom_dist", "$proCom_marketName", "$proCom_marketOnOrAt",
                "$proCom_personPost", "$proCom_PersonPost", "$proCom_personName", "$proCom_manOrWoman")),
        FREIGHTER("hmdf", HandMeDownFreighter.class, FREIGHTER_FIELDS),
        SURPLUS("sShip", SurplusShipHull.class, SURPLUS_FIELDS),
        SMUGGLING("smug", SmugglingMission.class, List.of("$smug_commodityId", "$smug_commodityName",
                "$smug_quantity", "$smug_reward", "$smug_marketName", "$smug_dist")),
        HIJACK("hijack", HijackingMission.class, List.of("$hijack_price", "$hijack_member", "$hijack_marines",
                "$hijack_barEvent")),
        NEX_REMNANT_BOUNTY("nex_remcb", null, "exerelin.campaign.intel.missions.remnant.RemnantCustomBounty",
                List.of("$nex_remcb_difficulty")),
        NEX_REMNANT_CONTRACT("nex_cpcRem", null, "exerelin.campaign.intel.missions.remnant.RemnantCustomProductionContract",
                CONTRACT_FIELDS),
        NEX_REMNANT_SHIP("nex_sShipRem", null, "exerelin.campaign.intel.missions.remnant.RemnantSurplusShipHull",
                SURPLUS_FIELDS),
        NEX_AI_CORE("nex_sellAICore", null, "exerelin.campaign.intel.missions.remnant.SellAICore",
                List.of("$nex_sellAICore_price", "$nex_sellAICore_ref2")),
        ACADEMY_DATA("gaData", null, GADataFromRuins.class::isInstance, List.of("$gaData_variation")),
        ACADEMY_DERELICT("gaDA", null, GADerelictArtifact.class::isInstance, List.of("$gaDA_notRemnants")),
        ACADEMY_CELESTIAL("gaCO", null, GACelestialObject.class::isInstance,
                List.of("$gaCO_variation", "$gaCO_holoarts", "$gaCO_slipUp")),
        ACADEMY_VIP("gaVIP", null, GADeliverVIP.class::isInstance, List.of("$gaVIP_variation")),
        ACADEMY_ARTIFACT_PURCHASE("gaBA", null, GABuyArtifact.class::isInstance, List.of("$gaBA_variation")),
        ACADEMY_RESEARCHER("gaRR", null, GARansomResearcher.class::isInstance, List.of("$gaRR_variation"));

        final String id;
        final String option;
        final java.util.function.Predicate<HubMission> matchesType;
        final List<String> keys;
        final List<String> contactKeys;
        private static final Map<String, Offer> BY_ID = new LinkedHashMap<>();

        static {
            for (var offer : values()) BY_ID.put(offer.id, offer);
        }

        Offer(String id, Class<? extends HubMission> type, List<String> keys) {
            this(id, id + "_startBar", type::isInstance, keys);
        }

        Offer(String id, String option, String optionalType, List<String> keys) {
            this(id, option, mission -> hasType(mission, optionalType), keys);
        }

        Offer(String id, String option, java.util.function.Predicate<HubMission> matchesType, List<String> keys) {
            this.id = id;
            this.option = option;
            this.matchesType = matchesType;
            this.keys = keys;
            this.contactKeys = switch (id) {
                case "mcb", "ucb" -> List.of("$" + id + "_difficulty");
                default -> keys;
            };
        }

        private static boolean hasType(HubMission mission, String type) {
            if (mission == null) return false;
            for (Class<?> candidate = mission.getClass(); candidate != null; candidate = candidate.getSuperclass()) {
                if (candidate.getName().equals(type)) return true;
            }
            return false;
        }

        private static boolean quotedPrice(Object value) {
            return value instanceof Number || value instanceof String price && !price.isBlank();
        }

        boolean maintainsActiveFields() {
            return switch (this) {
                case CONTRACT, SMUGGLING, PROCUREMENT, NEX_SHIP, SECURITY_CODES, BLUEPRINT_INTEL, MERCENARIES -> true;
                default -> false;
            };
        }

        boolean validValue(String key, Object value, HubMission mission) {
            return switch (this) {
                case CONTRACT, NEX_REMNANT_CONTRACT -> CONTRACT_FLAGS.contains(key) ? value instanceof Boolean
                        : CONTRACT_TEXT.contains(key) && value instanceof String;
                case COMMODITY -> switch (key) {
                    case "$cheapCom_variation" -> "LOCAL".equals(value) || "REMOTE".equals(value);
                    case "$cheapCom_commodityId" -> value instanceof String;
                    case "$cheapCom_ref2" -> value == mission;
                    case "$cheapCom_barEvent" -> value instanceof Boolean;
                    default -> value instanceof Number || value instanceof String;
                };
                case MILITARY_BOUNTY, UNDERWORLD_BOUNTY, NEX_REMNANT_BOUNTY ->
                        key.endsWith("_difficulty") ? value instanceof String choice
                                && BOUNTY_DIFFICULTIES.contains(choice) : Boolean.TRUE.equals(value);
                case NEX_SHIP -> switch (key) {
                    case "$nex_bShip_barEvent" -> Boolean.TRUE.equals(value);
                    case "$nex_bShip_price" -> quotedPrice(value);
                    case "$nex_bShip_member" -> value instanceof FleetMemberAPI;
                    case "$nex_bShip_ref2" -> value == mission;
                    default -> false;
                };
                case SECURITY_CODES, BLUEPRINT_INTEL -> quotedPrice(value);
                case MERCENARIES -> value instanceof Integer;
                case EXTRACTION -> "COLONY".equals(value) || "PIRATE_BASE".equals(value) || "LUDDIC_PATH_BASE".equals(value);
                case PROCUREMENT -> switch (key) {
                    case "$proCom_barEvent" -> value instanceof Boolean route
                            && mission instanceof BaseHubMission base && route == base.isBarEvent();
                    case "$proCom_underworld" -> value instanceof Boolean;
                    case "$proCom_variation" -> "LOCAL".equals(value) || "REMOTE".equals(value);
                    case "$proCom_dist" -> value instanceof Number;
                    default -> value instanceof String text && !text.isBlank();
                };
                case SMUGGLING -> "$smug_dist".equals(key) ? value instanceof Number
                        : value instanceof String text && !text.isBlank();
                case NEX_AI_CORE -> key.endsWith("_ref2") ? value == mission : quotedPrice(value);
                case ACADEMY_DATA, ACADEMY_DERELICT, ACADEMY_CELESTIAL, ACADEMY_VIP, ACADEMY_ARTIFACT_PURCHASE,
                        ACADEMY_RESEARCHER -> ACADEMY_VARIATIONS.containsKey(key)
                                ? value instanceof String route && ACADEMY_VARIATIONS.get(key).contains(route)
                                : value instanceof Boolean;
                case FREIGHTER, SURPLUS, HIJACK, NEX_REMNANT_SHIP -> {
                    if (key.endsWith("_member")) yield value instanceof FleetMemberAPI;
                    if (key.endsWith("_ref2")) yield value == mission;
                    if (key.endsWith("_barEvent")) yield value instanceof Boolean;
                    yield value instanceof String || value instanceof Number;
                }
            };
        }
    }

    private final Pins entityMenu = new Pins();
    private final Pins smugglingDelivery = new Pins();
    private final Map<Offer, Pins> offers = new EnumMap<>(Offer.class);
    private final Map<Offer, Pins> contactOffers = new EnumMap<>(Offer.class);
    private BaseMissionHub contactHub;

    static boolean isNativeBarPage(InteractionDialogAPI dialog) {
        if (dialog == null || !CoopMarketTradePolicy.isMarket(dialog.getInteractionTarget())) return false;
        var plugin = dialog.getPlugin();
        return plugin instanceof BarCMD || plugin instanceof BarEventDialogPlugin;
    }

    static void refreshListingFacts(CampaignUIAPI ui) {
        if (ui == null || ui.isShowingMenu() || ui.getCurrentCoreTab() != null) return;
        var dialog = ui.getCurrentInteractionDialog();
        if (dialog == null || !(dialog.getPlugin() instanceof BarCMD bar) || bar.getClass() != BarCMD.class) return;
        var panel = dialog.getOptionPanel();
        if (panel == null || !panel.hasOption("barLeave") || panel.getOptionDataBeingConfirmed() != null) return;
        var map = bar.getMemoryMap();
        // Native Leave switches plugins and runs ReturnFromBar with the existing rule map.
        if (map != null) CoopMarketTradePolicy.refreshBarMarketFacts(dialog.getInteractionTarget(),
                map.get(MemKeys.LOCAL), map.get(MemKeys.MARKET));
    }

    void update(InteractionDialogAPI dialog, Map<String, MemoryAPI> map, BarCMD activeCommand) {
        SectorEntityToken target = dialog == null ? null : dialog.getInteractionTarget();
        var entity = map == null ? null : map.get(MemKeys.ENTITY);
        var local = map == null ? null : map.get(MemKeys.LOCAL);
        syncSmugglingDelivery(dialog, target, map, local);
        // With a person active, the target still owns the underlying dock menu.
        boolean barInteraction = activeCommand != null || isNativeBarPage(dialog);
        var activePerson = target == null ? null : target.getActivePerson();
        boolean speaking = activePerson != null && local != null && local == activePerson.getMemoryWithoutUpdate()
                && entity != null && entity != local && entity == target.getMemoryWithoutUpdate()
                && CoopMarketTradePolicy.isMarket(target) && CoopMarketTradePolicy.nativeMarketPlugin(dialog.getPlugin());
        var hub = speaking && !barInteraction && local.get(BaseMissionHub.KEY) instanceof MissionHub contact
                && contact.getPerson() == activePerson ? contact : null;
        if ((barInteraction || hub != null) && target != null && entity != null && entity != local
                && entity == target.getMemoryWithoutUpdate()) {
            entityMenu.reconcile(dialog, target, entity, target, MARKET_MENU, (key, value) -> value instanceof String);
        } else {
            entityMenu.clear();
        }
        syncContactOffers(dialog, target, local, activePerson, hub instanceof BaseMissionHub nativeHub ? nativeHub : null);
        var displayed = dialog != null && dialog.getPlugin() instanceof BarCMD bar ? bar : null;
        for (var offer : Offer.values()) {
            if (offer.option == null) continue;
            if (displayed == null && !offer.maintainsActiveFields()) {
                // Active purchase and routing fields continue through the existing LOCAL lease.
                clearOffer(offer);
                continue;
            }
            var bar = displayed == null ? activeCommand : displayed;
            if (bar == null || target == null || map == null || bar.getMemoryMap() != map) {
                clearOffer(offer);
                continue;
            }
            if (displayed != null) {
                var options = dialog.getOptionPanel();
                if (options == null || !options.hasOption(offer.option)) {
                    clearOffer(offer);
                    continue;
                }
            } else if (local == null || !offer.id.equals(local.getString("$missionId"))) {
                clearOffer(offer);
                continue;
            }
            var wrapper = bar.getWrapperFor(offer.option);
            var mission = wrapper == null ? null : wrapper.getMission();
            if (wrapper == null || !offer.id.equals(wrapper.getBarEventId())
                    || wrapper.getShownAt() != target.getMarket() || !offer.matchesType.test(mission)) {
                clearOffer(offer);
                continue;
            }
            var person = mission.getPerson();
            var personMemory = person == null ? null : person.getMemoryWithoutUpdate();
            if (personMemory == null || (displayed == null
                    && (person != target.getActivePerson() || personMemory != local))) {
                clearOffer(offer);
                continue;
            }
            offers.computeIfAbsent(offer, key -> new Pins()).reconcile(
                    dialog, target, personMemory, mission, offer.keys,
                    (key, value) -> offer.validValue(key, value, mission));
        }
    }

    private void syncContactOffers(InteractionDialogAPI dialog, SectorEntityToken target,
                                   MemoryAPI local, PersonAPI person, BaseMissionHub hub) {
        if (hub != contactHub) {
            clearContactOffers();
            contactHub = hub;
        }
        if (hub == null) return;

        var seen = EnumSet.noneOf(Offer.class);
        // RC8 restores the transient list lazily. Reconcile an empty view so old pins
        // expire normally, without opening the hub or rolling new missions.
        var offered = hub.getOfferedMissions();
        if (offered == null) offered = List.of();
        for (var mission : offered) {
            if (!(mission instanceof BaseHubMission base) || base.isBarEvent() || base.getPerson() != person) continue;
            var offer = Offer.BY_ID.get(base.getMissionId());
            if (offer == null || !offer.matchesType.test(base) || !seen.add(offer)) continue;
            contactOffers.computeIfAbsent(offer, ignored -> new Pins()).reconcile(dialog, target, local,
                    base, offer.contactKeys, (key, value) -> validContactInput(dialog, local, offer, base, key, value));
        }
        for (var it = contactOffers.entrySet().iterator(); it.hasNext();) {
            var entry = it.next();
            if (!seen.contains(entry.getKey())) {
                entry.getValue().clear();
                it.remove();
            }
        }
    }

    private static boolean validContactInput(InteractionDialogAPI dialog, MemoryAPI local, Offer offer,
                                             HubMission mission, String key, Object value) {
        if (key.endsWith("_difficulty")) {
            var panel = dialog.getOptionPanel();
            if (panel == null || !offer.id.equals(local.getString("$missionId"))
                    || !(panel.hasOption(offer.id + "_showIntel") || panel.hasOption("contact_accept"))) return false;
        }
        return offer.validValue(key, value, mission);
    }

    private void clearContactOffers() {
        contactOffers.values().forEach(Pins::clear);
        contactOffers.clear();
        contactHub = null;
    }

    private void syncSmugglingDelivery(InteractionDialogAPI dialog, SectorEntityToken target,
                                       Map<String, MemoryAPI> map, MemoryAPI local) {
        if (target == null || map == null || local == null || target.getActivePerson() != null
                || local != target.getMemoryWithoutUpdate() || !CoopMarketTradePolicy.nativeMarketPlugin(dialog.getPlugin())) {
            smugglingDelivery.clear();
            return;
        }
        var market = target.getMarket();
        var marketMemory = map.get(MemKeys.MARKET);
        var options = dialog.getOptionPanel();
        if (options == null || !options.hasOption("smug_deliverContinue") || !"SNEAK".equals(local.getString("$tradeMode"))
                || market == null || marketMemory == null || marketMemory != market.getMemoryWithoutUpdate()
                || !marketMemory.getBoolean("$smug_target") || !(marketMemory.get("$smug_ref") instanceof SmugglingMission mission)
                || mission.getCurrentStage() != SmugglingMission.Stage.SMUGGLE) {
            smugglingDelivery.clear();
            return;
        }
        smugglingDelivery.reconcile(dialog, target, local, mission, SMUGGLING_CARGO,
                (key, value) -> value instanceof String text && !text.isBlank());
    }

    private void clearOffer(Offer offer) {
        var pins = offers.remove(offer);
        if (pins != null) pins.clear();
    }

    void clear() {
        entityMenu.clear();
        smugglingDelivery.clear();
        clearContactOffers();
        offers.values().forEach(Pins::clear);
        offers.clear();
    }

    private static final class Pins {
        private final Map<String, Object> values = new LinkedHashMap<>();
        private InteractionDialogAPI dialog;
        private SectorEntityToken target;
        private MemoryAPI memory;
        private Object owner;

        void reconcile(InteractionDialogAPI dialog, SectorEntityToken target, MemoryAPI memory,
                       Object owner, List<String> keys, BiPredicate<String, Object> valid) {
            if (this.dialog != dialog || this.target != target || this.memory != memory || this.owner != owner) {
                clear();
                this.dialog = dialog;
                this.target = target;
                this.memory = memory;
                this.owner = owner;
            }
            for (var key : keys) {
                var value = memory.get(key);
                var expiry = memory.getExpire(key);
                if (!memory.contains(key) || expiry > 0f || !sameValue(values.get(key), value)) {
                    values.remove(key);
                }
                if (values.containsKey(key) && !valid.test(key, value)) {
                    if (expiry < 0f) memory.expire(key, 0f);
                    values.remove(key);
                }
                if (expiry == 0f && memory.contains(key) && valid.test(key, value)) {
                    memory.expire(key, -1f);
                    values.put(key, value);
                }
            }
        }

        private static boolean sameValue(Object owned, Object current) {
            return owned instanceof HubMission || owned instanceof FleetMemberAPI
                    ? owned == current : Objects.equals(owned, current);
        }

        void clear() {
            try {
                if (memory == null) return;
                for (var entry : values.entrySet()) {
                    String key = entry.getKey();
                    if (memory.contains(key) && memory.getExpire(key) < 0f
                            && sameValue(entry.getValue(), memory.get(key))) memory.expire(key, 0f);
                }
            } finally {
                values.clear();
                dialog = null;
                target = null;
                memory = null;
                owner = null;
            }
        }
    }
}
