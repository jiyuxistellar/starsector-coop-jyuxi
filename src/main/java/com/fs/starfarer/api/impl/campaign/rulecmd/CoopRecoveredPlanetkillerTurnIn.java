package com.fs.starfarer.api.impl.campaign.rulecmd;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.HullMods;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopStoryChainGate;
import coop.career.CoopCareerIntel;
import coop.compat.CoopNativeOptionConfirmation;
import coop.time.CoopMarketTradePolicy;
import coop.util.CoopLog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;

/** Runs the exact stock handover once for the recovered guest cargo stack. */
public final class CoopRecoveredPlanetkillerTurnIn extends BaseCommandPlugin {
    private enum Offer {
        HEGEMONY("pk_hegPay3", Factions.HEGEMONY, 500_000, "pk_hegPaySel3"),
        HEGEMONY_RESERVE("pk_hegFree3", Factions.HEGEMONY, 100_000, "pk_hegFreeSel3", "pk_hegFreeSelCommission3"),
        TRI_TACHYON("pk_ttPay", Factions.TRITACHYON, 500_000, "pk_ttPaySel"),
        ARROYO("pk_turnInArroyo3deal", Factions.TRITACHYON, 300_000, "pkTurnInArroyoSel"),
        ARROYO_LOW("pk_turnInArroyo3dealLow", Factions.TRITACHYON, 150_000, "pkTurnInArroyoSelLow"),
        DIKTAT("pk_diktatCredits2", Factions.DIKTAT, 500_000, "pk_diktatCreditsSel2"),
        DIKTAT_COMPLY("pk_diktatComply", Factions.DIKTAT, 10_000, "pk_diktatComplySel"),
        DIKTAT_GLADLY("pk_diktatComplyHappy", Factions.DIKTAT, 20_000, "pk_diktatComplyHappySel"),
        EXECUTOR(null, Factions.DIKTAT, 0, "PKDiktatExecutorReady"),
        PATHER("pk_givePKPather", Factions.LUDDIC_PATH, 0, "pk_givePKPatherSel"),
        KNIGHTS("pkHandIn_hesp6", Factions.KOL, 0, "pkHandInHesperus6");

        final String option;
        final String faction;
        final int payment;
        final Set<String> stockRules;

        Offer(String option, String faction, int payment, String... stockRules) {
            this.option = option;
            this.faction = faction;
            this.payment = payment;
            this.stockRules = Set.of(stockRules);
        }
    }

    private static final Set<String> DIKTAT_STORY_CONTACTS = Set.of(People.MACARIO, People.HYDER, People.CADEN);
    private static final String TRIGGER = "DialogOptionSelected";
    private static final String GREETING = "PickGreeting";
    private static final String COMPLETED = "$turnedInPlanetkiller";
    private static final String KNIGHTS_RECEIVED = "$turnedInPlanetkillerToKnights";
    private static final String DIKTAT_RECEIVED = "$gavePKtoDiktat";
    private static final String DIKTAT_PAID = "$soldPKtoDiktat";
    private static final String DIKTAT_EXECUTOR = "$soldPKtoDiktatForExecutor";
    private static final String PREPARING = "$preparingExecutor";
    private static final String DEMANDED = "$demandedExecutor";
    private static final String REMOVE_MODS = "$removeSpecialModifications";
    private static final ThreadLocal<InteractionDialogAPI> active = new ThreadLocal<>();

    @Override public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Misc.Token> params,
                                     Map<String, MemoryAPI> scopes) {
        if (ruleId == null || params.isEmpty() || dialog == null) return false;
        Offer offer = switch (ruleId) {
            case "coopGuestHegemonyPlanetkillerPaid" -> Offer.HEGEMONY;
            case "coopGuestHegemonyPlanetkillerReserve" -> Offer.HEGEMONY_RESERVE;
            case "coopGuestTriTachyonPlanetkillerPaid" -> Offer.TRI_TACHYON;
            case "coopGuestArroyoPlanetkiller" -> Offer.ARROYO;
            case "coopGuestArroyoPlanetkillerLow" -> Offer.ARROYO_LOW;
            case "coopGuestDiktatPlanetkillerPaid" -> Offer.DIKTAT;
            case "coopGuestDiktatPlanetkillerComply" -> Offer.DIKTAT_COMPLY;
            case "coopGuestDiktatPlanetkillerGladly" -> Offer.DIKTAT_GLADLY;
            case "coopGuestDiktatPlanetkillerExecutorReady" -> Offer.EXECUTOR;
            case "coopGuestPatherPlanetkiller" -> Offer.PATHER;
            case "coopGuestKnightsPlanetkiller" -> Offer.KNIGHTS;
            default -> null;
        };
        if (offer == null) return false;
        String action = params.get(0).getString(scopes);
        if ("enter".equals(action)) return active.get() != dialog;
        if (!"execute".equals(action) || active.get() != null) return false;
        var sector = Global.getSector();
        try {
            if (valid(sector, dialog, scopes, offer) && runStock(sector, ruleId, dialog, scopes, offer)) return true;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Could not verify the original planetkiller handover", ex);
        }
        dialog.getTextPanel().addPara(offer == Offer.PATHER
                ? "永久协议需要房主核对原件和会谈地点。收到确认后再次选择交付。"
                : "等待房主核对原件和本次交易。收到确认后再次选择交付。");
        return false;
    }

    private static boolean valid(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, Offer offer) {
        if (sector == null || dialog == null || scopes == null || sector.getMemoryWithoutUpdate() == null
                || !sector.getMemoryWithoutUpdate().getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)
                || sector.getCampaignUI() == null || sector.getCampaignUI().getCurrentInteractionDialog() != dialog
                || !CoopMarketTradePolicy.nativeMarketPlugin(dialog.getPlugin()) || dialog.getPlugin().getMemoryMap() != scopes
                || dialog.getOptionPanel() == null) return false;
        if (offer.option != null && (!dialog.getOptionPanel().hasOption(offer.option)
                || !CoopNativeOptionConfirmation.canRelay(dialog.getOptionPanel(), offer.option))) return false;
        var target = dialog.getInteractionTarget();
        if (!CoopMarketTradePolicy.isMarket(target)) return false;
        var market = target.getMarket();
        var person = target.getActivePerson();
        var player = sector.getPlayerMemoryWithoutUpdate();
        var local = scopes.get(MemKeys.LOCAL);
        if (player == null || player != scopes.get(MemKeys.PLAYER) || player.getBoolean(COMPLETED)
                || scopes.get(MemKeys.ENTITY) != target.getMemoryWithoutUpdate()
                || sector.getEconomy() == null || !market.isInEconomy() || market.getId() == null
                || market != sector.getEconomy().getMarket(market.getId()) || market.getPrimaryEntity() != target
                || person == null || local == null || local != person.getMemoryWithoutUpdate()
                || (offer.option != null && !offer.option.equals(local.getString("$option")))
                || (offer != Offer.PATHER && person.getMarket() != market) || person.getFaction() == null
                || !offer.faction.equals(person.getFaction().getId()) || person.getId() == null
                || !validContact(sector, offer, market.getId(), person, player)) return false;
        var global = sector.getMemoryWithoutUpdate();
        if (Factions.DIKTAT.equals(offer.faction) && (scopes.get(MemKeys.GLOBAL) != global
                || global.getBoolean(PREPARING) || local.getBoolean(DEMANDED) != (offer == Offer.EXECUTOR)
                || global.getBoolean(DIKTAT_PAID) || global.getBoolean(DIKTAT_RECEIVED)
                || global.getBoolean(DIKTAT_EXECUTOR))) return false;
        if (offer == Offer.EXECUTOR) {
            String remove = local.getString(REMOVE_MODS);
            if (!"true".equals(remove) && !"false".equals(remove)) return false;
        }
        var comms = market.getCommDirectory();
        var entry = comms == null ? null : comms.getEntryForPerson(person);
        return entry != null && !entry.isHidden() && entry.getEntryData() == person;
    }

    private static boolean validContact(SectorAPI sector, Offer offer, String market, PersonAPI person, MemoryAPI player) {
        // The host-checked contact adapter distinguishes an exact hidden base commander from ordinary officers.
        if (offer == Offer.PATHER) return true;
        if (offer == Offer.KNIGHTS) {
            return "hesperus".equals(market) && Ranks.POST_EXCUBITOR_ORBIS.equals(person.getPostId())
                    && exactPerson(sector, person, People.OAK) && player.getBoolean("$metGideonOak")
                    && !player.getBoolean(KNIGHTS_RECEIVED);
        }
        if (offer == Offer.ARROYO || offer == Offer.ARROYO_LOW) return exactPerson(sector, person, People.ARROYO);
        if (offer == Offer.TRI_TACHYON && People.ARROYO.equals(person.getId())) return false;
        if (Factions.DIKTAT.equals(offer.faction) && DIKTAT_STORY_CONTACTS.contains(person.getId())) return false;
        String post = person.getPostId();
        return Ranks.POST_BASE_COMMANDER.equals(post) || Ranks.POST_STATION_COMMANDER.equals(post)
                || Ranks.POST_OUTPOST_COMMANDER.equals(post);
    }

    private static boolean exactPerson(SectorAPI sector, PersonAPI person, String id) {
        var people = sector.getImportantPeople();
        return id.equals(person.getId()) && people != null && people.getPerson(id) == person;
    }

    private static boolean runStock(SectorAPI sector, String ruleId, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes,
                                    Offer offer) {
        active.set(dialog);
        try {
            String trigger = offer == Offer.EXECUTOR ? GREETING : TRIGGER;
            var nativeRule = sector.getRules().getBestMatching(ruleId, trigger, dialog, scopes);
            if (nativeRule == null || !offer.stockRules.contains(nativeRule.getId())) return false;
            var player = scopes.get(MemKeys.PLAYER);
            var global = scopes.get(MemKeys.GLOBAL);
            var stats = offer == Offer.KNIGHTS ? sector.getPlayerStats() : null;
            if (offer == Offer.KNIGHTS && (stats == null || stats.getStoryPoints() < 0
                    || stats.getStoryPoints() > Integer.MAX_VALUE - 3)) return false;
            int expectedPoints = stats == null ? 0 : stats.getStoryPoints() + 3;
            var fleet = sector.getPlayerFleet();
            var fleetData = offer == Offer.EXECUTOR && fleet != null ? fleet.getFleetData() : null;
            var roster = offer == Offer.EXECUTOR ? roster(fleetData) : null;
            if (offer == Offer.EXECUTOR && roster == null) return false;
            boolean removeMods = offer == Offer.EXECUTOR && "true".equals(scopes.get(MemKeys.LOCAL).getString(REMOVE_MODS));
            BooleanSupplier execute = () -> FireBest.fire(ruleId, dialog, scopes, trigger);
            BooleanSupplier completed = () -> player.getBoolean(COMPLETED) && switch (offer) {
                        case KNIGHTS -> player.getBoolean(KNIGHTS_RECEIVED) && stats.getStoryPoints() == expectedPoints;
                        case DIKTAT, DIKTAT_COMPLY, DIKTAT_GLADLY -> global.getBoolean(DIKTAT_RECEIVED)
                                && global.getBoolean(DIKTAT_PAID) == (offer == Offer.DIKTAT);
                        case EXECUTOR -> global.getBoolean(DIKTAT_RECEIVED) && global.getBoolean(DIKTAT_EXECUTOR)
                                && !global.getBoolean(DIKTAT_PAID) && !global.contains(PREPARING)
                                && receivedExecutor(fleetData, roster, removeMods);
                        case PATHER -> player.getBoolean(HA_CMD.PATHER_AGREEMENT) && player.getBoolean(HA_CMD.PATHER_AGREEMENT_PERMANENT);
                        default -> true;
                    };
            if (offer == Offer.PATHER) {
                var target = dialog.getInteractionTarget();
                return CoopCareerIntel.turnInRecoveredPlanetkillerPather(sector, target, target.getActivePerson(),
                        execute, completed);
            }
            var target=dialog.getInteractionTarget();
            return CoopCareerIntel.turnInRecoveredPlanetkiller(sector,target,target.getActivePerson(),
                    offer.name(),offer.payment,execute,completed);
        } finally {
            active.remove();
        }
    }

    private static Map<String, FleetMemberAPI> roster(FleetDataAPI data) {
        var members = data == null ? null : data.getMembersListCopy();
        if (members == null) return null;
        Map<String, FleetMemberAPI> roster = new LinkedHashMap<>();
        for (var member : members) {
            if (member == null || member.getId() == null || member.getId().isBlank()
                    || roster.putIfAbsent(member.getId(), member) != null) return null;
        }
        return roster;
    }

    private static boolean receivedExecutor(FleetDataAPI data, Map<String, FleetMemberAPI> before, boolean removeMods) {
        var after = roster(data);
        if (after == null || after.size() != before.size() + 1) return false;
        for (var prior : before.entrySet()) {
            if (after.remove(prior.getKey()) != prior.getValue()) return false;
        }
        var acquired = after.values().iterator().next();
        var hull = acquired.getHullSpec();
        var variant = acquired.getVariant();
        return hull != null && "executor".equals(hull.getHullId()) && variant != null
                && "executor_Hull".equals(variant.getHullVariantId()) && variant.getSuppressedMods() != null
                && variant.getSuppressedMods().contains(HullMods.ANDRADA_MODS) == removeMods;
    }
}
