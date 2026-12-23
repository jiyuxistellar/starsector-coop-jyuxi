package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols.Stage;
import com.fs.starfarer.api.impl.campaign.rulecmd.HA_CMD;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleBridge;
import coop.combat.CoopStationFleetIdentity;
import coop.net.CoopJson;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

record FalseIdolsStation(SectorAPI sector, CareerTransfers transfers) {
    static final String PREFIX = "VISIT.FIELD.BFFI_STATION_";
    static final String STORY = "bffi_patherStationRuse";
    static final String FEE = "FALSE_IDOLS_STATION_FEE";
    private static final VarHandle BASE = stationField();
    private static final String DECISION = "$coopFalseIdolsStationReceipt";

    private enum Plan {
        RAID("派遣本人陆战队，夺取档案并摧毁纳米锻炉"),
        PEACE("以本人既有交情谈妥交出档案，使用 1 故事点"),
        BRIBE("承诺本人支付 50,000 信用点并使用 1 故事点"),
        THREAT("以本人舰队和威望取得站内通行，使用 1 故事点");
        final String label;
        Plan(String label) { this.label = label; }
        CareerBoard.Choice choice() { return new CareerBoard.Choice(PREFIX + name(), label); }
    }
    private record Order(String id, String owner, String target, Plan plan, String phase) {
        Order at(String phase) { return new Order(id, owner, target, plan, phase); }
        String wire() { return json(List.of(id, owner, target, plan.name(), phase)); }
        static Order read(String raw) {
            var a = (List<?>) CoopJson.parse(raw);
            return new Order((String) a.get(0), (String) a.get(1), (String) a.get(2), Plan.valueOf((String) a.get(3)), (String) a.get(4));
        }
        CareerTransfers.Effect permit() {
            return new CareerTransfers.Effect("academy.raid." + id, owner, AcademyContactRaid.KIND, AcademyContactRaid.FALSE_IDOLS_STATION.name(), target, 1);
        }
        CareerTransfers.Effect story() {
            return new CareerTransfers.Effect("idols-station." + id + ".story", owner, NativeStoryPointReceipt.KIND, STORY,
                    json(List.of(target, plan.name())), -1);
        }
        CareerTransfers.Effect charge(boolean refund) {
            return new CareerTransfers.Effect("idols-station." + id + (refund ? ".refund" : ".fee"), owner, FEE,
                    "", target, refund ? 50_000 : -50_000);
        }
    }

    private static VarHandle stationField() {
        try {
            return MethodHandles.privateLookupIn(BornanewFilesFalseIdols.class, MethodHandles.lookup())
                    .findVarHandle(BornanewFilesFalseIdols.class, "patherStation", LuddicPathBaseIntel.class);
        } catch (ReflectiveOperationException unavailable) { return null; }
    }
    private Map<String, String> orders() { return CareerBoard.table(sector.getPersistentData(), "falseIdolsStationOrders"); }
    private Map<String, String> fleets() { return CareerBoard.table(sector.getPersistentData(), "falseIdolsStationFleets"); }
    boolean pending(String id) { return orders().containsKey(id); }
    static boolean stock(String option) {
        return "bffi_stationRaidStart".equals(option) || "bffi_stationTalkRuseNice".equals(option)
                || "bffi_stationTalkRuseMean".equals(option);
    }
    private LuddicPathBaseIntel original(BornanewFilesFalseIdols mission) {
        return BASE == null ? null : (LuddicPathBaseIntel) BASE.get(mission);
    }
    private boolean investigating(BornanewFilesFalseIdols mission) {
        return sector.getMemoryWithoutUpdate().get(FalseIdolsChoices.REF) == mission && !mission.isEnding() && !mission.isEnded()
                && mission.getCurrentStage() == Stage.INVESTIGATE_PATHER_STATION;
    }
    private boolean usable(LuddicPathBaseIntel base) {
        return base != null && base.getEntity() != null && base.getEntity().getMemoryWithoutUpdate().getBoolean("$bffi_patherStationTarget")
                && AcademyContactRaid.FALSE_IDOLS_STATION.validTarget(sector, base.getEntity());
    }
    private boolean visitor(BornanewFilesFalseIdols mission, CampaignFleetAPI actor) {
        if (!investigating(mission) || actor == null || !actor.isAlive() || actor.isDespawning() || actor.isInHyperspaceTransition()
                || actor.getBattle() != null) return false;
        var base = original(mission);
        if (!usable(base) || !NativeCareerMissions.near(actor, base.getEntity())) return false;
        var bridge = CoopBattleBridge.active();
        return bridge == null || !bridge.holdsCampaignTargetId(CoopStationFleetIdentity.id(Misc.getStationFleet(base.getMarket())));
    }
    List<CareerBoard.Choice> choices(BornanewFilesFalseIdols mission, CampaignFleetAPI actor) {
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        return id == null || pending(id) || !visitor(mission, actor)
                ? List.of() : List.of(Plan.RAID.choice(), Plan.PEACE.choice(), Plan.BRIBE.choice(), Plan.THREAT.choice());
    }
    boolean choose(BornanewFilesFalseIdols mission, String actor, CampaignFleetAPI fleet, String action) {
        if (choices(mission, fleet).stream().noneMatch(c -> c.id().equals(action))) return false;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        var plan = Plan.valueOf(action.substring(PREFIX.length()));
        var target = original(mission).getMarket().getId();
        var row = new Order(UUID.randomUUID().toString(), actor, target, plan, "PAY");
        orders().put(id, row.wire());
        return true;
    }
    private static boolean applyStage(SectorAPI sector, BornanewFilesFalseIdols mission, boolean withArchive) {
        var memory = sector.getMemoryWithoutUpdate();
        memory.unset("$bffi_investigatePatherStation");
        if (withArchive) memory.set("$bffi_arrestTheCurate", true);
        else {
            memory.set("$bffi_destroyedStationEarly", true);
            memory.set("$bffi_keepfaithEscaped", true);
        }
        mission.checkStageChangesAndTriggers(null, null);
        if (mission.getCurrentStage() != (withArchive ? Stage.ARREST_THE_CURATE : Stage.RETURN_TO_HESPERUS_EARLY)) return false;
        NativeIndependentStory.call(mission, "cleanUpPatherBase");
        return true;
    }
    void advance(Map<String, IntelInfoPlugin> references, Map<String, String> owners, String host) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || !(memory.get(FalseIdolsChoices.REF) instanceof BornanewFilesFalseIdols mission)) return;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id == null || references.get(id) != mission || !owners.containsKey(id) || host.equals(owners.get(id))) return;
        var base = original(mission);
        if (investigating(mission) && usable(base)) {
            String station = CoopStationFleetIdentity.id(Misc.getStationFleet(base.getMarket()));
            if (!station.isBlank()) fleets().put(id, station);
        }
        var raw = orders().get(id);
        if (raw != null) advanceOrder(id, mission, base, Order.read(raw), owners.get(id));
        String station = fleets().get(id);
        if (!pending(id) && station != null && investigating(mission) && CoopEncounterRounds.settledDefeats(sector.getPersistentData(), station).stream()
                .anyMatch(defeat -> {
                    var round = CoopEncounterRounds.get(sector.getPersistentData(), defeat.round());
                    return round != null && owners.get(id).equals(round.initiator()) && round.players().contains(round.initiator());
                }) && applyStage(sector, mission, false)) fleets().remove(id);
    }
    private void advanceOrder(String id, BornanewFilesFalseIdols mission, LuddicPathBaseIntel base, Order row, String owner) {
        if (!row.owner().equals(owner)) return;
        var memory = sector.getMemoryWithoutUpdate();
        if ("COMMIT".equals(row.phase())) {
            if (!row.id().equals(memory.getString(DECISION))) return;
            if (mission.getCurrentStage() == Stage.ARREST_THE_CURATE || applyStage(sector, mission, true)) {
                orders().remove(id);
                fleets().remove(id);
                memory.unset(DECISION);
            }
            return;
        }
        var paid = row.plan() == Plan.RAID ? row.permit() : row.story();
        boolean present = investigating(mission) && usable(base) && row.target().equals(base.getMarket().getId());
        if (!present || "REFUND".equals(row.phase())) {
            boolean settled = true;
            if (transfers.isQueued(paid.id())) {
                var state = transfers.status(paid.id());
                var reverse = row.plan() == Plan.RAID ? AcademyContactRaid.revocation(paid)
                        : "APPLIED".equals(state) ? NativeStoryPointReceipt.refund(paid) : null;
                if (reverse != null) { transfers.queue(reverse); settled = "APPLIED".equals(transfers.status(reverse.id())); }
                else settled = "REFUSED".equals(state);
            }
            if (row.plan() == Plan.BRIBE && transfers.isQueued(row.charge(false).id())) {
                var state = transfers.status(row.charge(false).id());
                if ("APPLIED".equals(state)) {
                    var refund = row.charge(true);
                    transfers.queue(refund);
                    settled &= "APPLIED".equals(transfers.status(refund.id()));
                } else settled &= "REFUSED".equals(state);
            }
            if (settled) orders().remove(id);
            return;
        }
        if (row.plan() == Plan.BRIBE) {
            var charge = row.charge(false);
            transfers.queue(charge);
            if ("REFUSED".equals(transfers.status(charge.id()))) { orders().remove(id); return; }
            if (!"APPLIED".equals(transfers.status(charge.id()))) return;
        }
        transfers.queue(paid);
        if ("REFUSED".equals(transfers.status(paid.id()))) {
            orders().put(id, row.at("REFUND").wire()); return;
        }
        if (!"APPLIED".equals(transfers.status(paid.id()))) return;
        if (row.plan() == Plan.THREAT) memory.set("$bornanewBadBoy", memory.getInt("$bornanewBadBoy") + 1);
        if (row.plan() == Plan.RAID) memory.set("$bffi_raidedPatherStation", true);
        memory.set(DECISION, row.id());
        orders().put(id, row.at("COMMIT").wire());
        advanceOrder(id, mission, base, row.at("COMMIT"), owner);
    }

    static boolean validStory(String payload) {
        try {
            var a = (List<?>) CoopJson.parse(payload);
            return a.size() == 2 && a.get(0) instanceof String id && !id.isBlank() && id.length() <= 140
                    && List.of("BRIBE", "PEACE", "THREAT").contains(a.get(1));
        } catch (RuntimeException invalid) { return false; }
    }
    static boolean validFee(String id, String target, int amount) {
        return !target.isBlank() && target.length() <= 140
                && (amount == -50_000 && id.matches("idols-station\\.[a-f0-9-]{36}\\.fee")
                || amount == 50_000 && id.matches("idols-station\\.[a-f0-9-]{36}\\.refund"));
    }
    static boolean localStory(SectorAPI sector, CampaignFleetAPI fleet, String payload) {
        var a = (List<?>) CoopJson.parse(payload);
        return localEligible(sector, fleet, (String) a.get(0), Plan.valueOf((String) a.get(1)));
    }
    private static boolean localEligible(SectorAPI sector, CampaignFleetAPI fleet, String address, Plan plan) {
        var raid = AcademyContactRaid.FALSE_IDOLS_STATION;
        var site = raid.resolve(sector, address);
        var dialog = sector.getCampaignUI() == null ? null : sector.getCampaignUI().getCurrentInteractionDialog();
        if (dialog == null || dialog.getInteractionTarget() != site || !raid.validTarget(sector, site) || !NativeCareerMissions.near(fleet, site)) return false;
        var contact = site.getActivePerson();
        if (contact == null || contact.getMemoryWithoutUpdate() == null
                || !contact.getMemoryWithoutUpdate().getBoolean(LuddicPathBaseIntel.PATHER_BASE_COMMANDER)) return false;
        var memory = sector.getPlayerMemoryWithoutUpdate();
        if (memory == null) return false;
        if (plan == Plan.THREAT) {
            int reasons = memory.getBoolean("$killedSedge") ? 1 : 0;
            if (memory.getInt("$ethosRuthless") >= 3) reasons++;
            if (memory.getInt("$ethosMercenary") >= 2) reasons++;
            var faction = sector.getFaction(Factions.LUDDIC_PATH);
            if (faction != null && faction.getRelToPlayer().isAtBest(RepLevel.VENGEFUL)) reasons++;
            if (fleet.getFleetData().getMembersListCopy().stream().anyMatch(m -> !m.isCivilian() && m.getHullSpec().getHullSize()
                    == com.fs.starfarer.api.combat.ShipAPI.HullSize.CAPITAL_SHIP)) reasons++;
            return reasons >= 3;
        }
        int reasons = HA_CMD.playerPatherAgreementIsPermanent() ? 2 : 0;
        if (memory.getBoolean("$mostLuddicEthosFaithful") || memory.getBoolean("$mostLuddicEthosPather")) reasons++;
        if (memory.getInt("$ethosHumanitarian") >= 3) reasons++;
        return reasons + (plan == Plan.BRIBE ? 1 : 0) >= 3;
    }
    static String applyFee(CareerTransfers transfers, CareerTransfers.Effect effect, CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        String cash = effect.id() + ".cash";
        if (effect.quantity() < 0 && !transfers.hasLocalReceipt(cash) && !localEligible(sector, fleet, effect.payload(), Plan.BRIBE)) return "REFUSED";
        return transfers.apply(effect.player(), new CareerTransfers.Effect(cash, effect.player(), "CREDITS", "", "", effect.quantity()), fleet);
    }
}
