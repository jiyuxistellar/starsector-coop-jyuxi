package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel.MissionState;
import com.fs.starfarer.api.impl.campaign.intel.FactionCommissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.GensHannanMachinations;
import com.fs.starfarer.api.impl.campaign.intel.PerseanLeagueMembership;
import com.fs.starfarer.api.impl.campaign.intel.events.HegemonyHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.PerseanLeagueHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.rulecmd.HA_CMD;
import com.fs.starfarer.api.util.Misc;
import coop.compat.CoopNexCommandLedger;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Native League institutions act once in the shared world. A donated forge belongs to its payer. */
final class LeagueMembershipOrders {
    static final String FORGE_DEBIT = "LEAGUE_FORGE_DEBIT";
    private final SectorAPI sector;
    private final CareerTransfers transfers;

    private enum Terms {
        STANDARD("接受联盟标准条款", 0, false, false),
        VICTORIES("以两项战绩争取免除联盟会费", 2, false, false),
        HANNAN("以一项战绩和汉南家族费用争取免除联盟会费", 1, true, false),
        FORGE("以一项战绩和一台完好纳米锻炉争取免除联盟会费", 1, false, true),
        BOTH("以汉南家族费用和一台完好纳米锻炉争取免除联盟会费", 0, true, true);

        final String label;
        final int victories;
        final boolean hannan, forge;

        Terms(String label, int victories, boolean hannan, boolean forge) {
            this.label = label;
            this.victories = victories;
            this.hannan = hannan;
            this.forge = forge;
        }

        boolean available(int wins, boolean trusted, boolean vacant) {
            return wins >= victories && (!hannan || trusted) && (!forge || vacant);
        }
    }

    LeagueMembershipOrders(SectorAPI sector, CareerTransfers transfers) { this.sector = sector; this.transfers = transfers; }

    boolean valid(String action) {
        if (sector.getPlayerMemoryWithoutUpdate() == null || sector.getEconomy() == null) return false;
        return switch (action) {
            case "LEAGUE" -> PerseanLeagueMembership.get() == null && HA_CMD.canPlayerJoinTheLeague();
            case "LEAVE_LEAGUE" -> PerseanLeagueMembership.get() != null && PerseanLeagueMembership.isLeagueMember();
            case "STOP_HANNAN" -> PerseanLeagueMembership.get() != null && PerseanLeagueMembership.isPayingHouseHannan();
            case "RESUME_HANNAN" -> GensHannanMachinations.get() != null && GensHannanMachinations.canRemakeDealWithHouseHannan()
                    && sector.getPlayerMemoryWithoutUpdate().getInt("$untrustworthy") <= 2;
            default -> false;
        };
    }

    private int victories() {
        return (sector.getPlayerMemoryWithoutUpdate().getBoolean("$defeatedLeagueSDF") ? 1 : 0)
                + (PerseanLeagueMembership.isDefeatedBlockadeOrPunEx() ? 1 : 0);
    }

    private boolean trusted() { return sector.getPlayerMemoryWithoutUpdate().getInt("$untrustworthy") <= 2; }

    List<CareerBoard.Choice> choices() {
        return choices(victories(), trusted(), forgeIndustry() != null);
    }

    static List<CareerBoard.Choice> choices(int victories, boolean trusted, boolean vacant) {
        return Arrays.stream(Terms.values()).filter(terms -> terms.available(victories, trusted, vacant))
                .map(terms -> new CareerBoard.Choice(terms.name(), terms.label)).toList();
    }

    PersonAPI issuer(MarketAPI market, String id) {
        if (!People.REYNARD_HANNAN.equals(id) || market != PerseanLeagueHostileActivityFactor.getKazeron(false)) return null;
        var issuer = People.getPerson(People.REYNARD_HANNAN);
        if (issuer == null || issuer.getMarket() != market) return null;
        var entry = market.getCommDirectory().getEntryForPerson(issuer);
        return entry != null && !entry.isHidden() && entry.getEntryData() == issuer ? issuer : null;
    }

    private Industry forgeIndustry() {
        var market = PerseanLeagueHostileActivityFactor.getKazeron(false);
        if (market == null || market.getIndustries().stream().anyMatch(LeagueMembershipOrders::hasForge)) return null;
        var item = new SpecialItemData(Items.PRISTINE_NANOFORGE, null);
        return market.getIndustries().stream().filter(industry -> industry.wantsToUseSpecialItem(item)).findFirst().orElse(null);
    }

    private static boolean hasForge(Industry industry) {
        return industry.getSpecialItem() != null && Items.PRISTINE_NANOFORGE.equals(industry.getSpecialItem().getId());
    }

    String flags() {
        int flags = (PerseanLeagueMembership.isLeagueMember() ? 1 : 0) | (PerseanLeagueMembership.isGoodDeal() ? 2 : 0)
                | (PerseanLeagueMembership.isPayingHouseHannan() ? 4 : 0) | (PerseanLeagueMembership.isLeftLeagueWhenGoodDeal() ? 8 : 0)
                | (GensHannanMachinations.isMachinationsInEffect() ? 16 : 0) | (GensHannanMachinations.isAgreedToPayHouseHannanAgain() ? 32 : 0);
        return flags + "/" + PerseanLeagueMembership.getNumTimesLeftLeague();
    }

    static void mirror(SectorAPI sector, String raw) {
        if (!raw.matches("[0-9]{1,2}/[0-9]{1,4}") || sector.getPlayerMemoryWithoutUpdate() == null) return;
        var parts = raw.split("/");
        int flags = Integer.parseInt(parts[0]), exits = Integer.parseInt(parts[1]);
        if (flags > 63 || exits > 1000) return;
        var memory = sector.getPlayerMemoryWithoutUpdate();
        memory.set(PerseanLeagueMembership.IS_LEAGUE_MEMBER, (flags & 1) != 0);
        memory.set(PerseanLeagueMembership.PL_MEMBERSHIP_GOOD_DEAL, (flags & 2) != 0);
        memory.set(PerseanLeagueMembership.PAYING_HOUSE_HANNAN, (flags & 4) != 0);
        memory.set(PerseanLeagueMembership.LEFT_LEAGUE_WHEN_GOOD_DEAL, (flags & 8) != 0);
        sector.getMemoryWithoutUpdate().set(GensHannanMachinations.MACHINATIONS_IN_EFFECT, (flags & 16) != 0);
        memory.set(GensHannanMachinations.AGREED_TO_PAY_HOUSE_HANNAN_AGAIN, (flags & 32) != 0);
        memory.set(PerseanLeagueMembership.NUM_TIMES_LEFT_LEAGUE, exits);
    }

    static boolean forgeDebit(String id, String item, String data, int amount) {
        return id.matches("league\\.[a-f0-9-]{36}\\.forge") && Items.PRISTINE_NANOFORGE.equals(item)
                && data.isEmpty() && amount == -1;
    }

    void commit(String action, Map<String,Object> row, Map<String,String> journal) {
        if (!valid(action) || !atIssuer(row)) { store(row, journal, "STALE"); return; }
        if ("LEAGUE".equals(action)) {
            var terms = Terms.valueOf((String)row.get("terms"));
            var industry = terms.forge ? forgeIndustry() : null;
            if (!terms.available(victories(), trusted(), industry != null)) { store(row, journal, "STALE"); return; }
            if (industry != null) {
                row.put("industry", industry.getId());
                store(row, journal, "PAY");
                advance(action, row, journal);
                return;
            }
        }
        store(row, journal, "APPLYING");
        enact(action, row, journal, null);
    }

    void advance(String action, Map<String,Object> row, Map<String,String> journal) {
        var status = (String)row.get("status");
        if ("APPLYING".equals(status)) {
            store(row, journal, confirmed(action, row) ? "DONE" : "REVIEW");
            return;
        }
        if (!"PAY".equals(status) && !"REFUND".equals(status)) return;
        String id = "league." + row.get("nonce") + ".forge", actor = (String) row.get("actor");
        var industry = forgeIndustry();
        var terms = Terms.valueOf((String)row.get("terms"));
        boolean eligible = "PAY".equals(status) && industry != null && industry.getId().equals(row.get("industry"))
                && valid(action) && atIssuer(row) && terms.available(victories(), trusted(), true);
        if (eligible) transfers.queue(new CareerTransfers.Effect(id, actor, FORGE_DEBIT, Items.PRISTINE_NANOFORGE, "", -1));
        if (!eligible && !transfers.isQueued(id)) { store(row, journal, "STALE"); return; }
        if (!eligible) store(row, journal, "REFUND");
        String paid = transfers.status(id);
        if ("REFUSED".equals(paid)) { store(row, journal, "STALE"); return; }
        if ("REVIEW".equals(paid)) { store(row, journal, "REVIEW"); return; }
        if (!"APPLIED".equals(paid)) return;
        if (!eligible) {
            String refund = id + ".refund";
            transfers.queue(new CareerTransfers.Effect(refund, actor, "SPECIAL", Items.PRISTINE_NANOFORGE, "", 1));
            if ("APPLIED".equals(transfers.status(refund))) store(row, journal, "REFUNDED");
            else if (List.of("REVIEW", "REFUSED").contains(transfers.status(refund))) store(row, journal, "REVIEW");
            return;
        }
        store(row, journal, "APPLYING");
        enact(action, row, journal, industry);
    }

    private boolean atIssuer(Map<String,Object> row) {
        var market = sector.getEconomy().getMarket((String)row.get("market"));
        return market != null && market.isInEconomy() && market.getCommDirectory() != null && issuer(market,(String)row.get("person")) != null;
    }

    private void enact(String action, Map<String,Object> row, Map<String,String> journal, Industry forge) {
        switch (action) {
            case "LEAGUE" -> {
                var terms = Terms.valueOf((String)row.get("terms"));
                switchCommission();
                if (!Factions.PERSEAN.equals(Misc.getCommissionFactionId())) { store(row, journal,"REVIEW"); return; }
                if (forge != null) forge.setSpecialItem(new SpecialItemData(Items.PRISTINE_NANOFORGE,null));
                sector.getPlayerMemoryWithoutUpdate().set(PerseanLeagueMembership.PL_MEMBERSHIP_GOOD_DEAL, terms != Terms.STANDARD);
                PerseanLeagueMembership.setPayingHouseHannan(terms.hannan);
                new PerseanLeagueMembership(null);
                HA_CMD.avertOrEndPLBlockadeAsNecessary();
                HegemonyHostileActivityFactor.avertInspectionIfNotInProgress();
            }
            case "LEAVE_LEAGUE" -> {
                PerseanLeagueMembership.stopPayingHouseHannan(false,null);
                PerseanLeagueMembership.get().endMembership(PerseanLeagueMembership.AgreementEndingType.ENDED,null);
            }
            case "STOP_HANNAN" -> PerseanLeagueMembership.stopPayingHouseHannan(true,null);
            case "RESUME_HANNAN" -> {
                GensHannanMachinations.get().endMachinations(null);
                GensHannanMachinations.setAgreedToPayHouseHannanAgain(true);
                PerseanLeagueMembership.setPayingHouseHannan(true);
            }
            default -> throw new IllegalArgumentException("League agreement action");
        }
        store(row, journal, confirmed(action, row) ? "DONE" : "REVIEW");
    }

    private boolean confirmed(String action, Map<String,Object> row) {
        return switch (action) {
            case "LEAGUE" -> {
                var terms = Terms.valueOf((String)row.get("terms"));
                var market = PerseanLeagueHostileActivityFactor.getKazeron(false);
                var forge = terms.forge && market != null ? market.getIndustry((String)row.get("industry")) : null;
                yield PerseanLeagueMembership.get() != null && PerseanLeagueMembership.isLeagueMember()
                        && PerseanLeagueMembership.isPayingHouseHannan() == terms.hannan
                        && PerseanLeagueMembership.isGoodDeal() == (terms != Terms.STANDARD)
                        && (!terms.forge || forge != null && hasForge(forge));
            }
            case "LEAVE_LEAGUE" -> !PerseanLeagueMembership.isLeagueMember() && PerseanLeagueMembership.get() == null;
            case "STOP_HANNAN" -> !PerseanLeagueMembership.isPayingHouseHannan() && GensHannanMachinations.get() != null;
            case "RESUME_HANNAN" -> PerseanLeagueMembership.isPayingHouseHannan() && GensHannanMachinations.isAgreedToPayHouseHannanAgain();
            default -> false;
        };
    }

    private void switchCommission() {
        if (Factions.PERSEAN.equals(Misc.getCommissionFactionId())) return;
        var old = Misc.getCommissionIntel();
        if (old != null) {
            old.setMissionResult(old.createResignedCommissionResult(true,true,null));
            old.setMissionState(MissionState.ABANDONED);
            old.endMission(null);
        }
        var commission = new FactionCommissionIntel(sector.getFaction(Factions.PERSEAN));
        commission.missionAccepted();
        commission.makeRepChanges(null);
    }

    private static void store(Map<String,Object> row, Map<String,String> journal, String state) {
        if (state.equals(row.get("status"))) return;
        row.put("status",state);
        journal.put(Factions.PERSEAN, CoopNexCommandLedger.json(row));
    }
}
