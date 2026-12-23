package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols.Stage;
import coop.colony.CoopColonyProvenance;
import coop.net.CoopJson;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;

import static coop.compat.CoopNexCommandLedger.json;

record FalseIdolsChoices(SectorAPI sector, BiPredicate<String, String> dock, CareerTransfers transfers) {
    static final String REF = "$bffi_ref";
    static final String PREFIX = "VISIT.FIELD.BFFI_";
    static final String DEPOSIT = "FALSE_IDOLS_DEPOSIT";
    static final String TRAIT = "FALSE_IDOLS_CHOICE";
    private static final VarHandle OLINADU = field("olinadu", MarketAPI.class);
    private static final VarHandle TARTESSUS = field("tartessus", MarketAPI.class);
    private static final VarHandle BORNANEW = field("bornanew", PersonAPI.class);
    private static final VarHandle MENES = field("menes_yaribay", PersonAPI.class);
    private static final VarHandle HORUS = field("horus_yaribay", PersonAPI.class);
    private static final VarHandle CEDRA = field("cedra_keepfaith", PersonAPI.class);
    private static final Set<String> TRAITS = Set.of("$bffi_boughtRelic", "$bffi_postMenesParty", "$bffi_gotShotOnTartessus",
            "$bffi_helpedBornanewAfterShotTartessus", "$bffi_caughtKeepfaithAfterShotTartessus", "$BFFImadeBornanewBackChurchFundingLie",
            "$bffi_betrayedMenesToHorus", "$bffi_carriedGloveOpenly", "$bffi_raidedForRelic");
    static final String ETHOS = "FALSE_IDOLS_ETHOS";
    private static final Set<String> ETHOS_FIELDS = Set.of("$ethosRuthless","$ethosMercy","$ethosCynical","$ethosIdealistic","$ethosOrder");

    private enum Path {
        BUY_COLONY("出示本人殖民地担保，支付 200,000 定金并让博恩纽鉴定圣物", 200000),
        BUY_LEAGUE("以本人的联盟身份提供信用担保，支付 225,000 定金", 225000),
        BUY_CHURCH("支付 250,000 定金，声称由教会提供资金并让博恩纽鉴定", 250000),
        STEAL_RELIC("借宴会分散注意力，由博恩纽换走原展品",0),
        HORUS_RELIC("在原宴会与霍鲁斯取得展品，收好后离开",0),
        HORUS_OPEN("在原宴会与霍鲁斯取得展品，公开携带离开",0),
        RAID_RELIC("在原庄园指挥本人的陆战队夺回展品",0),
        NO_MOVE("当廷出示证据，保持镇定，交由骑士控制凯普费思", 0),
        SHOVE("推开博恩纽，为他挡下射击", 0),
        HELP("拔出武器，优先救助博恩纽", 0),
        RESTRAIN("拔出武器，优先控制凯普费思", 0);
        final String label;
        final int deposit;
        Path(String label, int deposit) { this.label = label; this.deposit = deposit; }
        CareerBoard.Choice choice() { return new CareerBoard.Choice(PREFIX + name(), label); }
    }
    private record Purchase(String id, String owner, Path path, String market, String state) {
        Purchase at(String state) { return new Purchase(id, owner, path, market, state); }
        String wire() { return json(List.of(id, owner, path.name(), market, state)); }
        static Purchase read(String raw) {
            var f = (List<?>) CoopJson.parse(raw);
            return new Purchase((String) f.get(0), (String) f.get(1), Path.valueOf((String) f.get(2)), (String) f.get(3), (String) f.get(4));
        }
        CareerTransfers.Effect charge(boolean refund) {
            return new CareerTransfers.Effect("false-idols." + id + (refund ? ".refund" : ".deposit"), owner,
                    DEPOSIT, path.name(), market, refund ? path.deposit : -path.deposit);
        }
        CareerTransfers.Effect raid() {
            return new CareerTransfers.Effect("academy.raid." + id,owner,AcademyContactRaid.KIND,AcademyContactRaid.OLINADU_RELIC.name(),market,1);
        }
    }

    private static VarHandle field(String name, Class<?> type) {
        try { return MethodHandles.privateLookupIn(BornanewFilesFalseIdols.class, MethodHandles.lookup()).findVarHandle(BornanewFilesFalseIdols.class, name, type); }
        catch (ReflectiveOperationException unavailable) { return null; }
    }
    static boolean stock(String option) {
        return option != null && (option.startsWith("bffi_mpBuyerHub3Dep") || option.startsWith("bffi_arrestShotBorn")
                || option.startsWith("bffi_arrestShove") || option.startsWith("bffi_arrestNoMove") || "bffi_mpCallRaid".equals(option)
                || "bffi_mpBuyerCallRaid".equals(option) || "bffi_apHorus19".equals(option) || "bffi_partyOutro3".equals(option));
    }
    private Map<String, String> payments() { return CareerBoard.table(sector.getPersistentData(), "falseIdolsPurchases"); }
    boolean pending(String id) { return payments().containsKey(id); }
    static boolean rewardReserved(SectorAPI sector,String id) {
        return CareerBoard.table(sector.getPersistentData(),"falseIdolsSettlementCosts").containsKey(id)
                || sector.getMemoryWithoutUpdate().getBoolean("$bffi_raidedOlinaduForGlove");
    }

    private void reserveEndingPayment(BornanewFilesFalseIdols mission,String reason) {
        String id = NativeCareerMissions.savedIdentity(sector,mission);
        if (id != null) CareerBoard.table(sector.getPersistentData(),"falseIdolsSettlementCosts").put(id,reason);
    }

    private boolean current(BornanewFilesFalseIdols mission) {
        return sector.getMemoryWithoutUpdate().get(REF) == mission && !mission.isEnding() && !mission.isEnded();
    }
    private MarketAPI originalPort(BornanewFilesFalseIdols mission, VarHandle field, String faction) {
        var market = field == null ? null : (MarketAPI) field.get(mission);
        return market != null && sector.getEconomy() != null && market.isInEconomy() && market.getPrimaryEntity() != null
                && sector.getEconomy().getMarket(market.getId()) == market && faction.equals(market.getFactionId()) ? market : null;
    }
    private boolean originalPerson(BornanewFilesFalseIdols mission, VarHandle field, MarketAPI market) {
        if (field == null || sector.getImportantPeople() == null || !(field.get(mission) instanceof PersonAPI person)) return false;
        return sector.getImportantPeople().getPerson(person.getId()) == person && person.getMarket() == market
                && market.getPeopleCopy().contains(person);
    }
    private boolean landed(String actor, CampaignFleetAPI fleet, MarketAPI market) {
        return market != null && dock.test(actor, market.getId()) && NativeCareerMissions.near(fleet, market.getPrimaryEntity());
    }
    private boolean buyerCanProceed(BornanewFilesFalseIdols mission, Path path, String actor, MarketAPI market) {
        var memory = sector.getMemoryWithoutUpdate();
        if (path.deposit <= 0 || mission.getCurrentStage() != Stage.ATTEND_A_PARTY || market == null
                || !memory.getBoolean("$bffi_intendToBeBuyer") || !memory.getBoolean("$bffi_gotPartyInvite")
                || !originalPerson(mission, MENES, market) || BORNANEW == null || BORNANEW.get(mission) == null) return false;
        if (path == Path.BUY_CHURCH) return true;
        if (path == Path.BUY_LEAGUE) return Factions.PERSEAN.equals(PersonalCommissions.forPlayer(sector, actor));
        return sector.getEconomy().getMarketsCopy().stream().anyMatch(colony -> colony.isPlayerOwned()
                && actor.equals(CoopColonyProvenance.owner(colony)));
    }
    private List<Path> plans(BornanewFilesFalseIdols mission, String actor, CampaignFleetAPI fleet) {
        if (!current(mission) || fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null
                || fleet.isInHyperspaceTransition()) return List.of();
        if (mission.getCurrentStage() == Stage.ARREST_THE_CURATE) {
            var market = originalPort(mission, TARTESSUS, Factions.LUDDIC_CHURCH);
            if (landed(actor, fleet, market) && originalPerson(mission, CEDRA, market) && BORNANEW != null && BORNANEW.get(mission) != null)
                return List.of(Path.NO_MOVE, Path.SHOVE, Path.HELP, Path.RESTRAIN);
        }
        if (mission.getCurrentStage() == Stage.ATTEND_A_PARTY) {
            var market = originalPort(mission, OLINADU, Factions.PERSEAN);
            var memory = sector.getMemoryWithoutUpdate();
            if (!landed(actor, fleet, market) || !memory.getBoolean("$bffi_gotPartyInvite") || !originalPerson(mission,MENES,market))
                return List.of();
            var choices = new ArrayList<Path>();
            for (var path : List.of(Path.BUY_COLONY, Path.BUY_LEAGUE, Path.BUY_CHURCH))
                if (buyerCanProceed(mission, path, actor, market)) choices.add(path);
            if (memory.getBoolean("$bffi_intendToSteal")) choices.add(Path.STEAL_RELIC);
            if (memory.getBoolean("$bffi_intendToTalkHorus") && memory.getBoolean("$bffi_horusToParty")
                    && HORUS != null && HORUS.get(mission) instanceof PersonAPI horus && sector.getImportantPeople().getPerson(horus.getId()) == horus)
                choices.addAll(List.of(Path.HORUS_RELIC,Path.HORUS_OPEN));
            if (memory.getBoolean("$bffi_intendToRaid")
                    && AcademyContactRaid.OLINADU_RELIC.validTarget(sector,market.getPrimaryEntity()) && !CoopAcademyRuinsMission.adjacentThreat(fleet))
                choices.add(Path.RAID_RELIC);
            return choices;
        }
        return List.of();
    }
    List<CareerBoard.Choice> choices(BornanewFilesFalseIdols mission, String actor, CampaignFleetAPI fleet) {
        var id = NativeCareerMissions.savedIdentity(sector, mission);
        return id == null || pending(id) ? List.of() : plans(mission, actor, fleet).stream().map(Path::choice).toList();
    }
    boolean choose(BornanewFilesFalseIdols mission, String actor, CampaignFleetAPI fleet, String action) {
        var id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id == null || pending(id)) return false;
        var path = plans(mission, actor, fleet).stream().filter(candidate -> candidate.choice().id().equals(action)).findFirst().orElse(null);
        if (path == null) return false;
        if (path.deposit > 0) {
            var row = new Purchase(UUID.randomUUID().toString(), actor, path, "olinadu", "PAY");
            payments().put(id, row.wire());
            transfers.queue(row.charge(false));
            return true;
        }
        if (path == Path.RAID_RELIC) {
            var site = originalPort(mission,OLINADU,Factions.PERSEAN).getPrimaryEntity();
            var row = new Purchase(UUID.randomUUID().toString(),actor,path,site.getId(),"RAID");
            payments().put(id,row.wire());
            transfers.queue(row.raid());
            return true;
        }
        if (path == Path.STEAL_RELIC || path == Path.HORUS_RELIC || path == Path.HORUS_OPEN)
            return partyResult(mission,actor,path,UUID.randomUUID().toString());
        return arrest(mission, actor, path);
    }

    private boolean partyResult(BornanewFilesFalseIdols mission,String actor,Path plan,String tx) {
        var memory = sector.getMemoryWithoutUpdate();
        memory.unset("$bffi_gotPartyInvite");
        memory.unset("$bffi_intendToSteal");
        memory.unset("$bffi_intendToTalkHorus");
        memory.unset("$bffi_intendToRaid");
        memory.unset("$bffi_intendToBeBuyer");
        memory.set("$bffi_talkToEngineer",true);
        mission.checkStageChangesAndTriggers(null,null);
        if (mission.getCurrentStage() != Stage.TALK_TO_ENGINEER) return false;
        mark(tx,actor,"$bffi_postMenesParty",0);
        switch (plan) {
            case STEAL_RELIC -> memory.set("$bffi_stoleRelic",true);
            case HORUS_RELIC, HORUS_OPEN -> {
                mark(tx,actor,"$bffi_betrayedMenesToHorus",1);
                if (plan == Path.HORUS_OPEN) mark(tx,actor,"$bffi_carriedGloveOpenly",2);
                standing(tx,actor,(PersonAPI)HORUS.get(mission),Factions.PERSEAN,.10f,RepLevel.COOPERATIVE,0);
                standing(tx,actor,(PersonAPI)MENES.get(mission),Factions.PERSEAN,-.30f,RepLevel.VENGEFUL,1);
            }
            case RAID_RELIC -> {
                memory.set("$bffi_raidedOlinaduForGlove",true);
                reserveEndingPayment(mission,"olinaduRaid");
                mark(tx,actor,"$bffi_raidedForRelic",1);
                var port = originalPort(mission,OLINADU,Factions.PERSEAN);
                if (port != null) {
                    var watch = port.getMemoryWithoutUpdate();
                    watch.set(MemFlags.MARKET_EXTRA_SUSPICION,watch.getFloat(MemFlags.MARKET_EXTRA_SUSPICION)+2f,30f);
                }
            }
            default -> { }
        }
        return true;
    }

    record Disposition(boolean wounded, boolean dead, boolean arrested) {}
    static Disposition result(String option, boolean sedgeWound) {
        var path = Path.valueOf(option);
        return switch (path) {
            case NO_MOVE, SHOVE -> new Disposition(false, false, true);
            case HELP -> new Disposition(true, sedgeWound, false);
            case RESTRAIN -> new Disposition(true, sedgeWound, !sedgeWound);
            default -> throw new IllegalArgumentException("Not an arrest choice");
        };
    }
    private boolean arrest(BornanewFilesFalseIdols mission, String actor, Path path) {
        var memory = sector.getMemoryWithoutUpdate();
        var disposition = result(path.name(), memory.getBoolean("$bornanewWasShotBySedge"));
        String tx = UUID.randomUUID().toString();
        if (disposition.wounded()) {
            memory.set("$bornanewShotOnTartessus", true);
            memory.set("$bornanewShotDuringBFFI", true);
        }
        memory.unset("$bffi_arrestTheCurate");
        memory.unset("$bffi_learnedAboutKeepfaith");
        if (disposition.dead()) {
            memory.set("$bffi_returnBornanewBody", true);
            memory.set("$bffi_returnBodyWithoutPrisoner", true);
        } else if (disposition.arrested()) memory.set("$bffi_arrestedKeepfaith", true);
        else {
            memory.set("$bffi_keepfaithEscaped", true);
            memory.set("$bffi_keepfaithEscapedTartessus", true);
        }
        mission.checkStageChangesAndTriggers(null, null);
        if (mission.getCurrentStage() != (disposition.arrested() ? Stage.DELIVER_KEEPFAITH : Stage.GO_TO_HESPERUS)) return false;
        if (path == Path.SHOVE) {
            memory.set("$bornanewBadBoy", memory.getInt("$bornanewBadBoy") - 1);
            standing(tx, actor, mission, .05f, RepLevel.FRIENDLY);
            mark(tx, actor, "$bffi_gotShotOnTartessus", 0);
        } else if (path == Path.HELP) mark(tx, actor, "$bffi_helpedBornanewAfterShotTartessus", 0);
        else if (path == Path.RESTRAIN) mark(tx, actor, "$bffi_caughtKeepfaithAfterShotTartessus", 0);
        return true;
    }
    private void standing(String tx, String actor, BornanewFilesFalseIdols mission, float amount, RepLevel cap) {
        standing(tx,actor,(PersonAPI)BORNANEW.get(mission),Factions.LUDDIC_CHURCH,amount,cap,0);
    }
    static void standing(CareerTransfers transfers,String tx,String actor,PersonAPI person,String faction,float amount,RepLevel cap,int idx) {
        if (person != null) PersonalStoryStanding.queue(transfers,tx,actor,person,faction,amount,cap,idx);
    }
    private void standing(String tx,String actor,PersonAPI person,String faction,float amount,RepLevel cap,int idx) {
        standing(transfers,tx,actor,person,faction,amount,cap,idx);
    }
    private void mark(String tx, String actor, String flag, int index) {
        transfers.queue(new CareerTransfers.Effect("false-idols." + tx + ".flag." + index, actor, TRAIT, flag, "", 1));
    }
    boolean reviewable(String id, String actor) {
        String raw = payments().get(id);
        if (raw == null) return false;
        var row = Purchase.read(raw);
        return row.owner().equals(actor) && (List.of("REVIEW", "REFUND", "DELIVER").contains(row.state())
                || "REVIEW".equals(transfers.status((row.path() == Path.RAID_RELIC ? row.raid() : row.charge(false)).id())));
    }

    void recheck(String id, BornanewFilesFalseIdols mission, Map<String, String> owners) {
        var row = Purchase.read(payments().get(id));
        if (row.path() == Path.RAID_RELIC) {
            var memory = sector.getMemoryWithoutUpdate();
            if (memory.get(REF) == mission && mission.getCurrentStage() == Stage.TALK_TO_ENGINEER
                    && memory.getBoolean("$bffi_raidedOlinaduForGlove") && rewardReserved(sector, id)
                    && row.owner().equals(owners.get(id)) && "APPLIED".equals(transfers.status(row.raid().id()))) {
                mark(row.id(), row.owner(), "$bffi_postMenesParty", 0);
                mark(row.id(), row.owner(), "$bffi_raidedForRelic", 1);
                payments().remove(id);
                return;
            }
            transfers.recheck(row.raid());
            transfers.recheck(AcademyContactRaid.revocation(row.raid()));
            payments().put(id,row.at("RAID").wire());
            advanceRaid(id,mission,row.at("RAID"),owners.get(id));
            return;
        }
        transfers.recheck(row.charge("REFUND".equals(row.state())));
        advancePurchase(id, mission, row, owners.get(id));
    }

    void advance(Map<String, IntelInfoPlugin> missions, Map<String, String> owners) {
        for (var entry : List.copyOf(payments().entrySet())) {
            var row = Purchase.read(entry.getValue());
            var mission = missions.get(entry.getKey()) instanceof BornanewFilesFalseIdols original ? original : null;
            advancePurchase(entry.getKey(), mission, row, owners.get(entry.getKey()));
        }
    }

    private void advancePurchase(String id, BornanewFilesFalseIdols mission, Purchase row, String owner) {
        if (row.path() == Path.RAID_RELIC) {
            advanceRaid(id,mission,row,owner);
            return;
        }
        if ("REFUND".equals(row.state())) {
            var refund = row.charge(true);
            transfers.queue(refund);
            if ("APPLIED".equals(transfers.status(refund.id()))) payments().remove(id);
            return;
        }
        if ("REFUSED".equals(transfers.status(row.charge(false).id()))) { payments().remove(id); return; }
        if (!"APPLIED".equals(transfers.status(row.charge(false).id()))) return;
        var memory = sector.getMemoryWithoutUpdate();
        if (mission == null || !current(mission) || !row.owner().equals(owner)) {
            payments().put(id, row.at("REFUND").wire()); return;
        }
        if ("PAY".equals(row.state())) {
            if (!buyerCanProceed(mission, row.path(), row.owner(), originalPort(mission, OLINADU, Factions.PERSEAN))) {
                payments().put(id, row.at("REFUND").wire()); return;
            }
            payments().put(id, row.at("DELIVER").wire());
            memory.unset("$bffi_intendToBeBuyer");
            memory.unset("$bffi_gotPartyInvite");
            memory.set("$bffi_talkToEngineer", true);
        }
        mission.checkStageChangesAndTriggers(null, null);
        if (mission.getCurrentStage() != Stage.TALK_TO_ENGINEER) return;
        mark(row.id(), row.owner(), "$bffi_boughtRelic", 0);
        mark(row.id(), row.owner(), "$bffi_postMenesParty", 1);
        if (row.path() == Path.BUY_CHURCH) {
            reserveEndingPayment(mission,"churchBacking");
            memory.set("$bornanewBadBoy", memory.getInt("$bornanewBadBoy") + 1);
            mark(row.id(), row.owner(), "$BFFImadeBornanewBackChurchFundingLie", 2);
            standing(row.id(), row.owner(), mission, -.02f, RepLevel.SUSPICIOUS);
        }
        payments().remove(id);
    }

    private void advanceRaid(String id,BornanewFilesFalseIdols mission,Purchase row,String owner) {
        if ("REVIEW".equals(row.state())) return;
        var permit = row.raid();
        String state = transfers.status(permit.id());
        var port = mission == null ? null : originalPort(mission,OLINADU,Factions.PERSEAN);
        boolean valid = port != null && row.owner().equals(owner) && current(mission) && mission.getCurrentStage() == Stage.ATTEND_A_PARTY
                && row.market().equals(port.getPrimaryEntity().getId()) && sector.getMemoryWithoutUpdate().getBoolean("$bffi_gotPartyInvite");
        if (!valid) {
            var revoke = AcademyContactRaid.revocation(permit);
            if (!transfers.isQueued(permit.id()) || "REFUSED".equals(state) || "APPLIED".equals(transfers.status(revoke.id()))) payments().remove(id);
            else if ("APPLIED".equals(state)) payments().put(id,row.at("REVIEW").wire());
            else transfers.queue(revoke);
            return;
        }
        if ("REFUSED".equals(state)) { payments().remove(id); return; }
        if (!"APPLIED".equals(state)) return;
        if (partyResult(mission,row.owner(),row.path(),row.id())) payments().remove(id);
        else payments().put(id,row.at("REVIEW").wire());
    }

    static boolean validEthos(String id,String item,String payload,int amount) {
        return amount == 1 && payload.isEmpty() && ETHOS_FIELDS.contains(item) && id.matches("false-idols\\.[a-f0-9-]{36}\\.ethos\\.[01]");
    }

    static void ethos(CareerTransfers transfers,String tx,String actor,String flag,int index) {
        transfers.queue(new CareerTransfers.Effect("false-idols." + tx + ".ethos." + index,actor,ETHOS,flag,"",1));
    }
    static boolean validDeposit(String id, String item, String market, int amount) {
        if (!"olinadu".equals(market)) return false;
        try {
            var path = Path.valueOf(item);
            return path.deposit > 0 && (amount == -path.deposit && id.matches("false-idols\\.[a-f0-9-]{36}\\.deposit")
                    || amount == path.deposit && id.matches("false-idols\\.[a-f0-9-]{36}\\.refund"));
        } catch (RuntimeException invalid) { return false; }
    }
    static boolean validTrait(String id, String item, String payload, int amount) {
        return amount == 1 && payload.isEmpty() && TRAITS.contains(item) && id.matches("false-idols\\.[a-f0-9-]{36}\\.flag\\.[0-2]");
    }
    static String apply(CareerTransfers ledger, CareerTransfers.Effect effect, CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        if (TRAIT.equals(effect.kind())) {
            var memory = sector.getPlayerMemoryWithoutUpdate();
            if (memory == null) return "WAIT";
            if ("$BFFImadeBornanewBackChurchFundingLie".equals(effect.item()) && !memory.getBoolean(effect.item()))
                memory.set("$ethosLiar", memory.getInt("$ethosLiar") + 1);
            memory.set(effect.item(), true);
            return "APPLIED";
        }
        String cash = effect.id() + ".cash";
        if (effect.quantity() < 0 && !ledger.hasLocalReceipt(cash)) {
            var position = CoopAcademyVipDelivery.localDock(sector);
            if (position == null || !effect.payload().equals(position.market()) || fleet.getBattle() != null) return "REFUSED";
        }
        return ledger.apply(effect.player(), new CareerTransfers.Effect(cash, effect.player(), "CREDITS", "", "", effect.quantity()), fleet);
    }
}
