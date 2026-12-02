package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.misc.LuddicShrineIntel;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicPilgrimsPath;
import coop.compat.CoopNativeOptionConfirmation;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Map;
import java.util.Set;

import static coop.compat.CoopNexCommandLedger.json;

/** Audited stock shrine first visits, with native shared visit tracking and personal XP. */
final class NativePilgrimVisits {
    static final String REF = "$lpp_ref";
    private static final String ALL = "$lpp_visitedAllShrines";
    private static final String PREFIX = "VISIT_LUDDIC_SHRINE:";
    private static final String HESPERUS_STEALTH = "$lpp_snuckIntoHesperusShrine";
    private static final String HESPERUS_ATTEMPT = "$lpp_didHesperusFirstShrineAttempt";
    private static final String HESPERUS_WAIT = "$lpp_hesperusWait";

    enum Shrine {
        BEHOLDER("beholder_station", "$lpp_visitedShrineBeholderStation", "参访观测者空间站圣地", false,
                Set.of("lpp_beholderShrineVisit")),
        JANGALA("jangala", "$lpp_visitedShrineJangala", "参访占戈拉圣地", true,
                Set.of("lpp_jangalaVisitShrine2")),
        VOLTURN("volturn", "$lpp_visitedShrineVolturn", "完成沃尔图恩圣地参访", true,
                Set.of("lpp_volturnShrineFirstLeave1")),
        KILLA("killa", "$lpp_visitedShrineKilla", "完成基拉圣地参访", false,
                Set.of("lpp_killaShrineFirstLeaveStart")),
        GILEAD("gilead", "$lpp_visitedShrineGilead", "参访基列圣地", true,
                Set.of("lpp_gileadShrineVisit3")),
        HESPERUS("hesperus", "$lpp_visitedShrineHesperus", "完成赫斯珀勒斯获准参访", true,
                Set.of("lpp_hesperusShrineWrapUp"));

        final String site;
        final String flag;
        final String label;
        final boolean market;
        final Set<String> nativeOptions;
        Shrine(String site, String flag, String label, boolean market, Set<String> nativeOptions) {
            this.site = site;
            this.flag = flag;
            this.label = label;
            this.market = market;
            this.nativeOptions = nativeOptions;
        }
        String choice() { return this == BEHOLDER ? "VISIT_BEHOLDER_SHRINE" : PREFIX + site; }
    }

    static Shrine forChoice(String choice) {
        if (NativeGileadBook.OFFER_CHOICE.equals(choice)) return Shrine.GILEAD;
        for (var shrine : Shrine.values()) if (shrine.choice().equals(choice)) return shrine;
        return null;
    }

    static boolean isNativeInput(String option) {
        if (option == null) return false;
        for (var shrine : Shrine.values()) if (shrine.nativeOptions.contains(option)) return true;
        return option.equals("lpp_jangalaOutsideMaskOff1") || option.equals("lpp_jangalaOutsideMaskOn2")
                || option.equals("lpp_gileadShrineCottonBook") || option.equals("lpp_hesperusSneakStart")
                || option.equals("lpp_hesperusShrineSneakBribe");
    }

    private record Visit(String actor, Shrine shrine, int previous, int xp, String bookAction, String reply, boolean bribed) {
        String encode() {
            return json(Map.of("actor", actor, "shrine", shrine.name(), "previous", previous, "xp", xp,
                    "book", bookAction, "reply", reply, "bribed", bribed ? 1 : 0));
        }
        static Visit decode(String raw) {
            var data = CoopJson.parseObject(raw);
            return new Visit((String) data.get("actor"), Shrine.valueOf((String) data.getOrDefault("shrine", "BEHOLDER")),
                    ((Number) data.get("previous")).intValue(), ((Number) data.get("xp")).intValue(),
                    (String) data.getOrDefault("book", NativeGileadBook.CONTINUE),
                    (String) data.getOrDefault("reply", ""), ((Number) data.getOrDefault("bribed", 0)).intValue() == 1);
        }
    }

    record RewardFields(VarHandle visits, VarHandle base, VarHandle increase, VarHandle gilead) {
        static RewardFields resolve() {
            try {
                var lookup = MethodHandles.privateLookupIn(LuddicPilgrimsPath.class, MethodHandles.lookup());
                return new RewardFields(lookup.findVarHandle(LuddicPilgrimsPath.class, "num_rewards_given", int.class),
                        lookup.findVarHandle(LuddicPilgrimsPath.class, "xpRewardBase", int.class),
                        lookup.findVarHandle(LuddicPilgrimsPath.class, "xpRewardIncrease", int.class),
                        lookup.findVarHandle(LuddicPilgrimsPath.class, "gilead", MarketAPI.class));
            } catch (ReflectiveOperationException | RuntimeException ex) {
                CoopLog.warn(NativePilgrimVisits.class, "Native pilgrimage reward data is unavailable", ex);
                return null;
            }
        }

        int visits(LuddicPilgrimsPath mission) { return (int) visits.get(mission); }
        int nextXP(LuddicPilgrimsPath mission) {
            int next = Math.addExact(visits(mission), 1);
            return Math.addExact((int) base.get(mission), Math.multiplyExact(next, (int) increase.get(mission)));
        }

        long finalXP(LuddicPilgrimsPath mission, int shrines) {
            int next = Math.addExact(visits(mission), 1);
            long xp = nextXP(mission);
            // The stock final visit includes the visits made before the mission was accepted.
            for (int i = next; i < shrines; i++) {
                xp += Math.addExact((int) base.get(mission), Math.multiplyExact(i, (int) increase.get(mission)));
            }
            return xp;
        }
    }

    private static final class NativeRewards {
        private static final RewardFields FIELDS = RewardFields.resolve();
    }

    static RewardFields rewards() { return NativeRewards.FIELDS; }

    private final SectorAPI sector;
    private final CareerEntitlements entitlements;
    private final CareerTransfers transfers;
    final NativeHesperusBribes bribes;
    private final Map<String, String> pending;
    private final Map<String, String> marketSelections;

    NativePilgrimVisits(SectorAPI sector, CareerEntitlements entitlements, CareerTransfers transfers) {
        this.sector = sector;
        this.entitlements = entitlements;
        this.transfers = transfers;
        bribes = new NativeHesperusBribes(sector, transfers);
        pending = CareerBoard.table(sector.getPersistentData(), "pilgrimageBeholder");
        marketSelections = CareerBoard.table(sector.getPersistentData(), "pilgrimageJangalaSelection");
    }

    boolean hasPendingVisit(String identity) { return pending.containsKey(identity); }

    boolean pending(String identity) { return hasPendingVisit(identity) || bribes.blocksTransfer(identity); }

    SectorEntityToken site(Shrine shrine) {
        if (!shrine.market) {
            var entity = sector.getEntityById(shrine.site);
            return entity != null && entity.isAlive() && entity.hasTag(Tags.LUDDIC_SHRINE) ? entity : null;
        }
        var economy = sector.getEconomy();
        var market = economy == null ? null : economy.getMarket(shrine.site);
        if (market == null || !market.isInEconomy()) return null;
        return market.getPlanetEntity() == null ? market.getPrimaryEntity() : market.getPlanetEntity();
    }

    private boolean eligible(String identity, LuddicPilgrimsPath mission, Shrine shrine) {
        var global = sector.getMemoryWithoutUpdate();
        return NativeRewards.FIELDS != null && global != null && global.get(REF) == mission
                && global.getBoolean("$lpp_inProgress") && !global.getBoolean(shrine.flag)
                && mission.getCurrentStage() == LuddicPilgrimsPath.Stage.VISIT_SHRINES
                && !mission.isEnding() && !mission.isEnded() && !pending.containsKey(identity);
    }

    private MarketAPI hesperus() {
        var economy = sector.getEconomy();
        return economy == null ? null : economy.getMarket(Shrine.HESPERUS.site);
    }

    private boolean hasApprovedHesperusAccess() {
        var global = sector.getMemoryWithoutUpdate();
        var market = hesperus();
        var memory = market == null ? null : market.getMemoryWithoutUpdate();
        return global != null && memory != null && market.isInEconomy() && memory.getBoolean("$allowedToVisitShrine")
                && !global.getBoolean(HESPERUS_WAIT) && !global.getBoolean("$lpp_didHesperusShrineBribe")
                && !global.getBoolean(HESPERUS_STEALTH) && !memory.getBoolean("$bribedIntoHesperus")
                && !memory.getBoolean("$snuckIntoHesperus");
    }

    private boolean visible(InteractionDialogAPI dialog, Shrine shrine) {
        if (dialog == null || dialog.getOptionPanel() == null) return false;
        var site = site(shrine);
        var target = dialog.getInteractionTarget();
        if (site == null || target == null) return false;
        if (target != site && (!shrine.market || site.getMarket() == null || target.getMarket() != site.getMarket()))
            return false;
        var options = dialog.getOptionPanel();
        return shrine.nativeOptions.stream().anyMatch(option -> options.hasOption(option)
                && CoopNativeOptionConfirmation.canRelay(options, option));
    }

    private static String selectionKey(String identity, Shrine shrine) {
        // Original saves store Jangala directly under the mission identity.
        return shrine == Shrine.JANGALA ? identity : shrine.site + "/" + identity;
    }

    void rememberMarketVisits(String identity, LuddicPilgrimsPath mission, String owner, InteractionDialogAPI dialog) {
        if (owner.isEmpty()) return;
        for (var shrine : Shrine.values()) {
            if (!shrine.market || !eligible(identity, mission, shrine) || !visible(dialog, shrine)
                    || shrine == Shrine.HESPERUS && !hasApprovedHesperusAccess()) continue;
            String key = selectionKey(identity, shrine);
            if (marketSelections.size() < 4096 || marketSelections.containsKey(key)) marketSelections.put(key, owner);
        }
    }

    boolean permits(String identity, LuddicPilgrimsPath mission, InteractionDialogAPI dialog, Shrine shrine, String actor) {
        if (!eligible(identity, mission, shrine) || shrine == Shrine.HESPERUS && !hasApprovedHesperusAccess()) return false;
        if (shrine.market) {
            // The market lock permits one dialog. The authorized guest docks after the host closes theirs.
            return actor.equals(marketSelections.get(selectionKey(identity, shrine))) && site(shrine) != null;
        }
        return visible(dialog, shrine);
    }

    boolean begin(String identity, LuddicPilgrimsPath mission, String actor, InteractionDialogAPI dialog,
                  Shrine shrine, boolean offerBook) {
        if (offerBook && shrine != Shrine.GILEAD) return false;
        if (!permits(identity, mission, dialog, shrine, actor)) return false;
        return submit(identity, mission, actor, shrine, offerBook, "", false);
    }

    boolean permitsHesperusStealth(String identity, LuddicPilgrimsPath mission, CampaignFleetAPI actor) {
        if (bribes.blocksTransfer(identity) || !eligible(identity, mission, Shrine.HESPERUS)
                || actor == null || !actor.isAlive() || actor.isTransponderOn())
            return false;
        var global = sector.getMemoryWithoutUpdate();
        var market = hesperus();
        var memory = market == null ? null : market.getMemoryWithoutUpdate();
        return memory != null && market.isInEconomy() && market.hasTag(Tags.LUDDIC_SHRINE)
                && global.getBoolean(HESPERUS_ATTEMPT) && !global.getBoolean(HESPERUS_STEALTH)
                && !global.getBoolean("$lpp_didHesperusShrineBribe") && !memory.getBoolean("$snuckIntoHesperus")
                && !memory.getBoolean("$bribedIntoHesperus");
    }

    boolean beginHesperusStealth(String identity, LuddicPilgrimsPath mission, String player,
                                CampaignFleetAPI actor, NativeHesperusReply reply) {
        return reply != null && permitsHesperusStealth(identity, mission, actor)
                && submit(identity, mission, player, Shrine.HESPERUS, false, reply.choice(), false);
    }

    boolean matchesHesperusBribe(String identity, LuddicPilgrimsPath mission) {
        if (!eligible(identity, mission, Shrine.HESPERUS)) return false;
        var global = sector.getMemoryWithoutUpdate();
        var market = hesperus();
        var memory = market == null ? null : market.getMemoryWithoutUpdate();
        return market != null && market.isInEconomy() && market.hasTag(Tags.LUDDIC_SHRINE) && memory != null
                && (global.getBoolean("$lpp_madeToWaitForHesperus") || global.getBoolean("$lpp_deniedHesperusShrineAccess"))
                && !global.getBoolean(HESPERUS_STEALTH) && !global.getBoolean(NativeHesperusBribes.MARKER)
                && !memory.getBoolean("$allowedToVisitShrine") && !memory.getBoolean("$bribedIntoHesperus")
                && !memory.getBoolean("$snuckIntoHesperus");
    }

    boolean permitsHesperusPaidVisit(String identity, LuddicPilgrimsPath mission, String player) {
        return eligible(identity, mission, Shrine.HESPERUS) && bribes.permitsVisit(identity, player) && site(Shrine.HESPERUS) != null;
    }

    boolean beginHesperusPaidVisit(String identity, LuddicPilgrimsPath mission, String player, NativeHesperusReply reply) {
        return reply != null && permitsHesperusPaidVisit(identity, mission, player)
                && submit(identity, mission, player, Shrine.HESPERUS, false, reply.choice(), true);
    }

    private boolean submit(String identity, LuddicPilgrimsPath mission, String player, Shrine shrine,
                           boolean offerBook, String reply, boolean bribed) {
        var fields = NativeRewards.FIELDS;
        int previous = fields.visits(mission);
        int xp = fields.nextXP(mission);
        if (previous < 0 || previous >= 6 || xp <= 0 || xp > 100_000_000 || pending.size() >= 4096) return false;
        pending.put(identity, new Visit(player, shrine, previous, xp,
                offerBook ? NativeGileadBook.OFFER : NativeGileadBook.CONTINUE, reply, bribed).encode());
        boolean completed = advance(identity, mission);
        return completed || !reply.isEmpty();
    }

    boolean advance(String identity, LuddicPilgrimsPath mission) {
        String saved = pending.get(identity);
        if (saved == null || NativeRewards.FIELDS == null) return false;
        var visit = Visit.decode(saved);
        var global = sector.getMemoryWithoutUpdate();
        var shrine = visit.shrine();
        var site = site(shrine);
        if (global == null || global.get(REF) != mission || site == null) return false;
        var fields = NativeRewards.FIELDS;
        int visits = fields.visits(mission);
        if (!global.getBoolean(shrine.flag)) {
            if (mission.getCurrentStage() != LuddicPilgrimsPath.Stage.VISIT_SHRINES
                    || shrine == Shrine.HESPERUS && visit.reply().isEmpty() && !hasApprovedHesperusAccess()
                    || visits != visit.previous() || fields.nextXP(mission) != visit.xp()) return false;
            if (visit.bribed()) {
                if (!bribes.permitsVisit(identity, visit.actor()) || !settleHesperusReply(identity, visit)) return false;
                global.unset(HESPERUS_WAIT);
            } else if (!visit.reply().isEmpty() && !settleHesperusStealth(identity, visit, global)) return false;
            LuddicShrineIntel.addShrineIntelIfNeeded(site, null, true);
            LuddicShrineIntel.setVisited(site, null);
            global.set(shrine.flag, true);
        }
        if (!LuddicShrineIntel.isVisited(site) || !global.getBoolean(shrine.flag)
                || !visit.reply().isEmpty() && (!global.getBoolean(visit.bribed() ? NativeHesperusBribes.MARKER : HESPERUS_STEALTH)
                || !"APPLIED".equals(transfers.status(hesperusReplyId(identity))))) return false;
        // A save can contain the native shrine and completion markers before the reward counter was advanced.
        if (visits == visit.previous() && mission.getCurrentStage() == LuddicPilgrimsPath.Stage.VISIT_SHRINES
                && fields.nextXP(mission) == visit.xp()) {
            fields.visits().set(mission, visit.previous() + 1);
        }
        if (fields.visits(mission) != visit.previous() + 1) return false;
        if (mission.getNumberOfShrinesVisited() >= 6) global.set(ALL, true);
        mission.checkStageChangesAndTriggers(null, null);
        if (global.getBoolean(ALL) && mission.getCurrentStage() != LuddicPilgrimsPath.Stage.RETURN_TO_GILEAD)
            return false;
        String award = (shrine == Shrine.BEHOLDER ? "beholder" : shrine.site) + "-visit-xp";
        String source = shrine == Shrine.BEHOLDER ? "卢德朝圣 · 观测者空间站" : "卢德朝圣 · " + shrine.label;
        if (shrine == Shrine.GILEAD) {
            transfers.queue(new CareerTransfers.Effect("gilead-book." + CareerBoard.hash(identity), visit.actor(),
                    NativeGileadBook.KIND, visit.bookAction(), "", 1));
        }
        entitlements.reserveAsset(identity, award, source,
                "领取圣地探访经验", visit.actor(), "XP", "", "", visit.xp(), false);
        if (visit.bribed()) bribes.finishedVisit(identity, visit.actor());
        pending.remove(identity);
        if (shrine.market) marketSelections.remove(selectionKey(identity, shrine));
        return true;
    }

    private static String hesperusReplyId(String identity) {
        return "hesperus-reply." + CareerBoard.hash(identity);
    }

    private boolean settleHesperusReply(String identity, Visit visit) {
        String id = hesperusReplyId(identity);
        transfers.queue(new CareerTransfers.Effect(id, visit.actor(), NativeHesperusReply.KIND, visit.reply(), "", 1));
        return "APPLIED".equals(transfers.status(id));
    }

    private boolean settleHesperusStealth(String identity, Visit visit,
                                         MemoryAPI global) {
        var market = hesperus();
        if (visit.shrine() != Shrine.HESPERUS || market == null || !market.isInEconomy()
                || !market.hasTag(Tags.LUDDIC_SHRINE) || !global.getBoolean(HESPERUS_ATTEMPT)
                || global.getBoolean("$lpp_didHesperusShrineBribe")) return false;
        if (!settleHesperusReply(identity, visit)) return false;
        // The market stealth flag belongs to the transient stock shuttle scene. The persistent
        // native path marker and wrap-up's removal of the waiting period survive the scene.
        if (!global.getBoolean(HESPERUS_STEALTH)) global.set(HESPERUS_STEALTH, true);
        if (!global.getBoolean(HESPERUS_STEALTH)) return false;
        global.unset(HESPERUS_WAIT);
        return true;
    }
}
