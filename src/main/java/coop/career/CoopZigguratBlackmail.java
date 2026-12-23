package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProjectZiggurat.Stage;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.Misc.Token;
import coop.net.CoopJson;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

import static coop.compat.CoopNexCommandLedger.json;

/** The stock pirate negotiation offered in the displayed Ziggurat conversation. */
public final class CoopZigguratBlackmail extends BaseCommandPlugin {
    static final String CHOICE = "ZIGGURAT_NEGOTIATE_BLACKMAIL";
    static final String KIND = "ZIGGURAT_BLACKMAIL_STORY";
    private static final String OPTION = "gaPZSellFakes3";
    private static final String NATIVE_FREE = "gaPZSellFakes2";
    private static final String REF = "$gaPZ_ref";
    private static final String SOLD = "$gaPZ_soldBlackmail";
    private static final String ACTIVE = "$gaPZ_inProgress";
    private static final String PRICE = "$gaPZ_paymentForCommFakesHigh";
    private static final VarHandle STOCK_LOW_QUOTE = quoteField("paymentForCommFakes");
    private static final VarHandle STOCK_HIGH_QUOTE = quoteField("paymentForCommFakesHigh");

    record Offer(String market, String contact, int price) {
        String choice() { return CHOICE + ":" + CareerBoard.hash(json(List.of(market, contact, price))); }

        private boolean storyPayment() { return price >= 40_000; }

        CareerBoard.Choice option() {
            String label = price == 0 ? "免费传输伪造档案"
                    : storyPayment() ? "坚持索取 " + price + " 信用点（消耗 1 剧情点，100% 奖励经验）"
                    : "以舰队实力施压，收取 " + price + " 信用点";
            return new CareerBoard.Choice(choice(), label);
        }
    }

    private enum Phase { FEE, COMMIT, REVIEW }

    private record Sale(String id, String payer, Offer offer, Phase phase) {
        Sale with(Phase phase) { return new Sale(id, payer, offer, phase); }
        CareerTransfers.Effect fee() { return new CareerTransfers.Effect(id + ".fee", payer, KIND, OPTION, "", -1); }
        CareerTransfers.Effect payment() {
            return new CareerTransfers.Effect(id + ".payment", payer, "CREDITS", "", "", offer.price());
        }
        String encode() { return json(Map.of("id", id, "payer", payer, "market", offer.market(), "contact", offer.contact(),
                "price", offer.price(), "phase", phase.name())); }
    }

    private static Map<String, String> ledger(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "zigguratBlackmailSales");
    }

    private static Sale sale(SectorAPI sector, String id) {
        String saved = ledger(sector).get(id);
        if (saved == null) return null;
        var row = CoopJson.parseObject(saved);
        return new Sale((String) row.get("id"), (String) row.get("payer"),
                new Offer((String) row.get("market"), (String) row.get("contact"), ((Number) row.get("price")).intValue()),
                Phase.valueOf((String) row.get("phase")));
    }

    static boolean pending(SectorAPI sector, String id) { return sale(sector, id) != null; }

    static boolean isChoice(String choice) { return choice.startsWith(CHOICE + ":"); }

    private static boolean locked(SectorAPI sector, String id) {
        var sale = sale(sector, id);
        return sale != null && sale.phase() != Phase.REVIEW;
    }

    static boolean blocksFree(SectorAPI sector, Object intel, String option) {
        if (!(intel instanceof GAProjectZiggurat) || !NATIVE_FREE.equals(option)) return false;
        String identity = NativeCareerMissions.savedIdentity(sector, intel);
        return identity != null && locked(sector, identity);
    }

    static String note(SectorAPI sector, String id, String player) {
        Sale sale = sale(sector, id);
        if (sale == null || !sale.payer().equals(player)) return "";
        return sale.phase() == Phase.REVIEW ? "谈判与剧情点待核对" : "等待剧情点及原版交易回执";
    }

    static Offer available(SectorAPI sector, GAProjectZiggurat mission, String id, CampaignFleetAPI actor,
                           InteractionDialogAPI dialog) {
        if (!before(sector, mission) || ledger(sector).containsKey(id)
                || actor == null || !actor.isAlive() || dialog == null || sector.getCampaignUI() == null
                || sector.getCampaignUI().getCurrentInteractionDialog() != dialog
                || !(dialog.getPlugin() instanceof RuleBasedDialog rules)) return null;
        var options = dialog.getOptionPanel();
        if (options == null || options.getOptionDataBeingConfirmed() != null || !options.hasOption(NATIVE_FREE)
                || !options.hasOption(OPTION) || !options.optionHasConfirmDelegate(OPTION)) return null;
        var target = dialog.getInteractionTarget();
        var market = target == null ? null : target.getMarket();
        var person = target == null ? null : target.getActivePerson();
        if (market == null || !market.isInEconomy() || market.getPrimaryEntity() != target || market.getId() == null
                || sector.getEconomy() == null || sector.getEconomy().getMarket(market.getId()) != market
                || person == null || person.getId() == null || person.getMarket() != market || person.getFaction() == null
                || !Factions.PIRATES.equals(person.getFaction().getId()) || !eligiblePost(person.getPostId())
                || !NativeCareerMissions.near(actor, target)) return null;
        var directory = market.getCommDirectory();
        var entry = directory == null ? null : directory.getEntryForPerson(person);
        if (entry == null || entry.isHidden()) return null;
        var memory = rules.getMemoryMap();
        var local = memory == null ? null : memory.get(MemKeys.LOCAL);
        int credits = local == null ? 0 : originalPrice(local.get(PRICE));
        return credits > 0 ? new Offer(market.getId(), person.getId(), credits) : null;
    }

    static List<Offer> guestOffers(SectorAPI sector, GAProjectZiggurat mission, String id, String player,
                                   CampaignFleetAPI actor, BiPredicate<String, String> docked) {
        if (!before(sector, mission) || ledger(sector).containsKey(id) || actor == null || !actor.isAlive()
                || actor.isDespawning() || actor.getBattle() != null || sector.getEconomy() == null) return List.of();
        for (var market : sector.getEconomy().getMarketsCopy()) {
            if (!AcademyGateJourney.atPort(sector, docked, player, actor, market) || market.getCommDirectory() == null) continue;
            var person = market.getPeopleCopy().stream().filter(p -> p.getId() != null && p.getMarket() == market
                    && p.getFaction() != null && Factions.PIRATES.equals(p.getFaction().getId()) && eligiblePost(p.getPostId()))
                    .filter(p -> {
                        var entry = market.getCommDirectory().getEntryForPerson(p);
                        return entry != null && !entry.isHidden();
                    }).min(Comparator.comparing(PersonAPI::getId)).orElse(null);
            if (person == null) continue;
            var offers = new ArrayList<Offer>(3);
            offers.add(new Offer(market.getId(), person.getId(), 0));
            int low = nativeQuote(STOCK_LOW_QUOTE, mission, 10_000, 15_000);
            if (low > 0 && actor.getFleetPoints() >= 100) offers.add(new Offer(market.getId(), person.getId(), low));
            int high = nativeQuote(STOCK_HIGH_QUOTE, mission, 40_000, 60_000);
            if (high > 0) offers.add(new Offer(market.getId(), person.getId(), high));
            return offers;
        }
        return List.of();
    }

    private static VarHandle quoteField(String field) {
        try {
            return MethodHandles.privateLookupIn(GAProjectZiggurat.class, MethodHandles.lookup())
                    .findVarHandle(GAProjectZiggurat.class, field, int.class);
        } catch (ReflectiveOperationException unavailable) {
            return null;
        }
    }

    private static int nativeQuote(VarHandle field, GAProjectZiggurat mission, int min, int max) {
        int amount = field == null ? 0 : (int) field.get(mission);
        return amount >= min && amount <= max ? amount : 0;
    }

    private static boolean eligiblePost(String post) {
        return Ranks.POST_BASE_COMMANDER.equals(post) || Ranks.POST_PORTMASTER.equals(post) || Ranks.POST_ADMINISTRATOR.equals(post);
    }

    private static int originalPrice(Object rendered) {
        if (!(rendered instanceof String value) || value.length() > 12) return 0;
        int amount = 0;
        for (int i = 0; i < value.length(); i++) {
            int digit = Character.digit(value.charAt(i), 10);
            if (digit < 0) continue;
            amount = amount * 10 + digit;
            if (amount > 60_000) return 0;
        }
        return amount >= 40_000 && Misc.getWithDGS(amount).equals(value) ? amount : 0;
    }

    private static boolean before(SectorAPI sector, GAProjectZiggurat mission) {
        var memory = sector.getMemoryWithoutUpdate();
        return memory != null && memory.get(REF) == mission && memory.getBoolean(ACTIVE) && !memory.getBoolean(SOLD)
                && mission.getCurrentStage() == Stage.SELL_BLACKMAIL_MATERIAL && !mission.isEnding() && !mission.isEnded();
    }

    static boolean begin(SectorAPI sector, GAProjectZiggurat mission, String id, String player, String choice,
                         CampaignFleetAPI actor, InteractionDialogAPI dialog, CareerTransfers transfers) {
        Offer offer = available(sector, mission, id, actor, dialog);
        if (offer == null || !offer.choice().equals(choice)) return false;
        return start(sector, mission, id, player, offer, transfers);
    }

    static boolean beginGuest(SectorAPI sector, GAProjectZiggurat mission, String id, String player, String choice,
                              CampaignFleetAPI actor, BiPredicate<String, String> docked, CareerTransfers transfers) {
        return guestOffers(sector, mission, id, player, actor, docked).stream().filter(offer -> offer.choice().equals(choice))
                .findFirst().map(offer -> start(sector, mission, id, player, offer, transfers)).orElse(false);
    }

    private static boolean start(SectorAPI sector, GAProjectZiggurat mission, String id, String player, Offer offer,
                                 CareerTransfers transfers) {
        var sale = new Sale("ziggurat-blackmail." + UUID.randomUUID(), player, offer,
                offer.storyPayment() ? Phase.FEE : Phase.COMMIT);
        ledger(sector).put(id, sale.encode());
        updateNativeMenu(sector, false);
        if (offer.storyPayment()) transfers.queue(sale.fee());
        else advance(sector, mission, id, transfers);
        return true;
    }

    private static void updateNativeMenu(SectorAPI sector, boolean enabled) {
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        var options = dialog == null ? null : dialog.getOptionPanel();
        if (options == null || !options.hasOption(OPTION)) return;
        var stats = sector.getPlayerStats();
        options.setEnabled(OPTION, enabled && stats != null && stats.getStoryPoints() >= 1);
    }

    static void advance(SectorAPI sector, GAProjectZiggurat mission, String id, CareerTransfers transfers) {
        Sale sale = sale(sector, id);
        if (sale == null || sale.phase() == Phase.REVIEW) return;
        var journal = ledger(sector);
        if (sale.phase() == Phase.FEE) {
            switch (transfers.status(sale.fee().id())) {
                case "PENDING" -> { transfers.queue(sale.fee()); return; }
                case "REFUSED" -> { journal.remove(id); updateNativeMenu(sector, true); return; }
                case "APPLIED" -> {
                    if (!before(sector, mission)) { review(sector, journal, id, sale); return; }
                    sale = sale.with(Phase.COMMIT);
                    journal.put(id, sale.encode());
                }
                default -> { review(sector, journal, id, sale); return; }
            }
        }
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || memory.get(REF) != mission) return;
        if (mission.getCurrentStage() == Stage.SELL_BLACKMAIL_MATERIAL) {
            memory.set(SOLD, true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (memory.getBoolean(SOLD) && mission.getCurrentStage() instanceof Stage now
                && now.ordinal() >= Stage.SOLD_BLACKMAIL_MATERIAL.ordinal()) {
            if (sale.offer().price() > 0) transfers.queue(sale.payment());
            journal.remove(id);
        }
    }

    static boolean reviewable(SectorAPI sector, String id, String player) {
        var row = sale(sector, id);
        return row != null && row.payer().equals(player) && row.phase() == Phase.REVIEW;
    }

    static void recheck(SectorAPI sector, GAProjectZiggurat mission, String id, CareerTransfers transfers) {
        var row = sale(sector, id);
        var memory = sector.getMemoryWithoutUpdate();
        if (row == null || memory == null || memory.get(REF) != mission) return;
        if ("APPLIED".equals(transfers.status(row.fee().id()))) {
            // A free sale after an earlier ambiguous transaction is not proof of the paid quote.
            if (!before(sector, mission)) return;
            ledger(sector).put(id, row.with(Phase.COMMIT).encode());
        } else if (transfers.recheck(row.fee())) {
            ledger(sector).put(id, row.with(Phase.FEE).encode());
        }
        advance(sector, mission, id, transfers);
    }

    private static void review(SectorAPI sector, Map<String, String> journal, String id, Sale sale) {
        journal.put(id, sale.with(Phase.REVIEW).encode());
        updateNativeMenu(sector, true);
    }

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params, Map<String, MemoryAPI> memoryMap) {
        var sector = Global.getSector();
        var global = sector == null ? null : sector.getMemoryWithoutUpdate();
        if (global == null || !(global.get(REF) instanceof GAProjectZiggurat mission)) return false;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        return id != null && locked(sector, id);
    }

    static boolean valid(String option, String payload, int quantity) {
        return OPTION.equals(option) && payload.isEmpty() && quantity == -1;
    }

    static String spend(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        return spendStockStoryPoint(effect, hash, fleet, receipts, actor -> true, "贩售阿罗约伪造的勒索材料时谈妥报酬");
    }

    static String spendStockStoryPoint(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet,
                                       Map<String, String> receipts, Predicate<CampaignFleetAPI> contact, String log) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        var stats = sector.getPlayerStats();
        if (stats == null || !stats.isPlayerStats()) return "WAIT";
        String saved = receipts.get(effect.id());
        if (saved != null) {
            var row = CoopJson.parseObject(saved);
            if (!hash.equals(row.get("hash"))) return "REVIEW";
            if (!"APPLYING".equals(row.get("state"))) return (String) row.get("state");
            return expected(stats, row) ? receipt(receipts, effect.id(), hash, "APPLIED") : "REVIEW";
        }
        if (stats.getStoryPoints() < 1 || !contact.test(fleet)) return receipt(receipts, effect.id(), hash, "REFUSED");
        var settings = Global.getSettings();
        if (settings == null || settings.getLevelupPlugin() == null) return "WAIT";
        float fraction = settings.getBonusXP(effect.item());
        if (Float.compare(fraction, 1f) != 0) return receipt(receipts, effect.id(), hash, "REFUSED");
        var anticipated = expectedStorySpend(stats, settings, fraction);
        if (anticipated == null) return "REVIEW";
        var applying = new java.util.HashMap<>(anticipated);
        applying.put("hash", hash);
        applying.put("state", "APPLYING");
        receipts.put(effect.id(), json(applying));
        stats.spendStoryPoints(1, false, null, false, fraction, log);
        return expected(stats, anticipated) ? receipt(receipts, effect.id(), hash, "APPLIED") : "REVIEW";
    }

    static Map<String, Object> expectedStorySpend(MutableCharacterStatsAPI stats, SettingsAPI settings, float fraction) {
        // RC8 calculates the immediate and deferred portions separately using its native XP thresholds.
        float total = Math.round((float) stats.getTotalBonusAndDeferredXPForStoryPoint() * fraction);
        float immediate = stats.getLevel() >= settings.getLevelupPlugin().getMaxLevel() ? total
                : Math.round((float) stats.getBonusXPForSpendingStoryPointBeforeSpendingIt() * fraction);
        if (total <= 0f || immediate < 0f || immediate > total) return null;
        return Map.of("points", stats.getStoryPoints() - 1,
                "bonus", Math.addExact(stats.getBonusXp(), Math.round(immediate)),
                "deferred", (long) ((float) stats.getDeferredBonusXp() + Math.max(0f, total - immediate)));
    }

    static boolean expected(MutableCharacterStatsAPI stats, Map<?, ?> row) {
        return stats.getStoryPoints() == ((Number) row.get("points")).intValue()
                && stats.getBonusXp() == ((Number) row.get("bonus")).longValue()
                && stats.getDeferredBonusXp() == ((Number) row.get("deferred")).longValue();
    }

    private static String receipt(Map<String, String> receipts, String id, String hash, String state) {
        receipts.put(id, json(Map.of("hash", hash, "state", state)));
        return state;
    }
}
