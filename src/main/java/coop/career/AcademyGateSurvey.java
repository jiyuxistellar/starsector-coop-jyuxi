package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.GateCMD;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopPersonalReputation;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** The opening six scans share progression. Each vigil donation is paid by the attending fleet. */
public final class AcademyGateSurvey {
    static final String CARD = "academyGateSurvey.";
    static final String KIND = "ACADEMY_GATE_VIGIL";
    static final String DONATE = "DONATE.";
    static final String SCAVENGER_CARD = CARD + "scavenger.";
    static final String SCAVENGER_LEAVE = "gaATG_scavScanDialog11";
    static final String SCAVENGER_CACHE = "gaATG_scavScanDialog22";
    private static final String MISSION = "$gaATG_ref";
    private static final String VIGIL = "$GAATGluddicScanGate";
    private static final String RETURN_VIGIL = "$GAATGluddicPostScan";
    private static final String VIGIL_FLEET = "$gaATG_luddicScanFleet";
    private static final String SCAVENGER_FLEET = "$gaATG_scavScanFleet";
    private static final String SIX = "$gaATG_scannedSixGates";
    private static final String JAMMER = "$GAATGscanJammer";
    private static final String ALARM = "$GAATGscanAlarm";
    private static final String DESTROY_JAMMER = "gaATG_scanJammerDestroy2";
    private static final String RECOVER_JAMMER = "gaATG_scanJammerRecover3";
    private static final String ACKNOWLEDGE_ALARM = "coopGateSurveyAlarm";
    private static final int SUPPLIES = 50;
    private static final VarHandle VIGIL_GATE_REF = field("encounterGateLuddic", SectorEntityToken.class);
    private static final VarHandle VIGIL_FLEET_REF = field("encounterLuddicFleet", CampaignFleetAPI.class);

    private record Donation(String actor, String tx, String gate) {
        CareerTransfers.Effect effect() { return new CareerTransfers.Effect(tx + ".gatevigil", actor, KIND, gate, "", 1); }
        String encode() { return json(List.of(actor, tx, gate)); }
        static Donation read(String text) {
            var values = (List<?>) CoopJson.parse(text);
            return new Donation((String) values.get(0), (String) values.get(1), (String) values.get(2));
        }
    }

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String, String> donations;
    private final AcademyGateMarketScan purchases;
    private final AcademyGateParleys parleys;
    private final AcademyGateBlockadeCombat combat;

    AcademyGateSurvey(SectorAPI sector, CareerTransfers transfers) {
        this.sector = sector;
        this.transfers = transfers;
        donations = CareerBoard.table(sector.getPersistentData(), "academyGateVigil");
        purchases = new AcademyGateMarketScan(sector, transfers);
        parleys = new AcademyGateParleys(sector, transfers);
        combat = new AcademyGateBlockadeCombat(sector, transfers);
    }

    static VarHandle field(String name, Class<?> type) {
        try { return MethodHandles.privateLookupIn(GAAtTheGates.class, MethodHandles.lookup()).findVarHandle(GAAtTheGates.class, name, type); }
        catch (ReflectiveOperationException unavailable) { return null; }
    }

    private static GAAtTheGates mission(SectorAPI sector) {
        var memory = sector.getMemoryWithoutUpdate();
        return memory != null && memory.get(MISSION) instanceof GAAtTheGates gates ? gates : null;
    }

    private boolean scanning(GAAtTheGates mission) {
        if (mission == null || mission.isEnded() || mission.isEnding() || !sector.getMemoryWithoutUpdate().getBoolean(GateEntityPlugin.CAN_SCAN_GATES)) return false;
        if (!(mission.getCurrentStage() instanceof GAAtTheGates.Stage stage)) return false;
        return stage.ordinal() >= GAAtTheGates.Stage.TALK_TO_YARIBAY.ordinal()
                && stage.ordinal() <= GAAtTheGates.Stage.DO_SCANS.ordinal();
    }

    static boolean goodGate(SectorAPI sector, SectorEntityToken gate) {
        return gate != null && gate.isAlive() && gate.getId() != null && gate.getId().length() <= 160 && sector.getEntityById(gate.getId()) == gate
                && gate.getCustomPlugin() instanceof GateEntityPlugin && gate.getMemoryWithoutUpdate() != null;
    }

    static boolean safeFleet(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isInHyperspaceTransition() && fleet.getBattle() == null;
    }

    private static CampaignFleetAPI vigil(GAAtTheGates mission, SectorEntityToken gate) {
        if (mission == null || VIGIL_GATE_REF == null || VIGIL_FLEET_REF == null || VIGIL_GATE_REF.get(mission) != gate) return null;
        var fleet = (CampaignFleetAPI) VIGIL_FLEET_REF.get(mission);
        return safeFleet(fleet) && fleet.getContainingLocation() == gate.getContainingLocation() && fleet.getMemoryWithoutUpdate() != null
                && fleet.getMemoryWithoutUpdate().getBoolean(VIGIL_FLEET) ? fleet : null;
    }

    private static boolean blockedByEncounterFleet(SectorEntityToken gate) {
        var memory = gate.getMemoryWithoutUpdate();
        return memory.getBoolean("$GAATGhegemonyScanFleet") || memory.getBoolean("$GAATGttScanGate")
                || memory.getBoolean("$GAATGpirateScanGate");
    }

    static boolean interferenceChoice(String action) {
        return DESTROY_JAMMER.equals(action) || RECOVER_JAMMER.equals(action) || ACKNOWLEDGE_ALARM.equals(action);
    }

    private static CareerBoard.Card interferenceCard(String actor, SectorEntityToken gate) {
        var memory = gate.getMemoryWithoutUpdate();
        if (memory.getBoolean(JAMMER)) return CareerBoard.Card.of(CARD + gate.getId(), 1, "学院星门扫描",
                "星门中央的微卫星正在干扰扫描。", actor, gate.getId(), "干扰器尚未解除", JAMMER,
                List.of(new CareerBoard.Choice(DESTROY_JAMMER, "击毁微卫星"),
                        new CareerBoard.Choice(RECOVER_JAMMER, "派遣回收小组")));
        if (memory.getBoolean(ALARM)) return CareerBoard.Card.of(CARD + gate.getId(), 1, "学院星门扫描",
                "星门上的微卫星发出短促的超波脉冲，随后自毁。", actor, gate.getId(), "扫描警报", ALARM,
                List.of(new CareerBoard.Choice(ACKNOWLEDGE_ALARM, "查看脉冲记录")));
        return null;
    }

    List<CareerBoard.Card> cards(String actor, CampaignFleetAPI fleet) {
        var mission = mission(sector);
        if (mission == null || !safeFleet(fleet) || !(fleet.getContainingLocation() instanceof StarSystemAPI system)) return List.of();
        var sites = system.getCustomEntitiesWithTag(Tags.GATE);
        if (sites == null) return List.of();
        boolean underway = scanning(mission);
        var result = new java.util.ArrayList<CareerBoard.Card>();
        for (var gate : sites) {
            if (!goodGate(sector, gate)) continue;
            var prompt = GateEntityPlugin.isScanned(gate) ? parleys.transmissionCard(actor, fleet, gate)
                    : underway ? card(actor, fleet, mission, gate) : null;
            if (prompt != null) result.add(prompt);
            var fight = combat.ready(actor, fleet, mission, gate);
            if (fight != null) result.add(fight);
        }
        if (!mission.isEnded() && !mission.isEnding() && system.getFleets() != null) {
            for (var nearby : system.getFleets()) {
                if (!scavenger(mission, fleet, nearby)) continue;
                result.add(CareerBoard.Card.of(SCAVENGER_CARD + nearby.getId(), 1, "星门附近的拾荒舰队",
                        "拾荒队正观察星门周围的动静。", actor, nearby.getId(), "可以交谈", nearby.getId(),
                        List.of(new CareerBoard.Choice(SCAVENGER_LEAVE, "请拾荒队让开"),
                                new CareerBoard.Choice(SCAVENGER_CACHE, "用仓库的说法支开拾荒队"))));
            }
        }
        return result;
    }

    private static boolean scavenger(GAAtTheGates mission, CampaignFleetAPI pilot, CampaignFleetAPI fleet) {
        if (!safeFleet(fleet) || fleet.getId() == null || fleet.getMemoryWithoutUpdate() == null || fleet.getFaction() == null
                || !Factions.INDEPENDENT.equals(fleet.getFaction().getId()) || !NativeCareerMissions.near(pilot, fleet)) return false;
        var memory = fleet.getMemoryWithoutUpdate();
        return memory.getBoolean(SCAVENGER_FLEET) && memory.get(MISSION) == mission
                && !memory.getBoolean(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS);
    }

    private CareerBoard.Card card(String actor, CampaignFleetAPI fleet, GAAtTheGates mission, SectorEntityToken gate) {
        if (blockedByEncounterFleet(gate)) {
            var parley = parleys.card(actor, fleet, mission, gate);
            var nativePrompt = parley == null ? purchases.card(actor, fleet, mission, gate) : parley;
            return combat.append(nativePrompt, mission, gate, fleet);
        }
        if (NativeCareerMissions.near(fleet, gate)) {
            var interference = interferenceCard(actor, gate);
            if (interference != null) return interference;
        }
        var vigil = gate.getMemoryWithoutUpdate().getBoolean(VIGIL) ? vigil(mission, gate) : null;
        if (!NativeCareerMissions.near(fleet, gate) && (vigil == null || !NativeCareerMissions.near(fleet, vigil))) return null;
        String encoded = donations.get(gate.getId());
        List<CareerBoard.Choice> choices = List.of();
        String status;
        if (encoded != null) {
            var order = Donation.read(encoded);
            status = "守夜捐赠待结算";
            if (actor.equals(order.actor()) && "REVIEW".equals(transfers.status(order.effect().id())))
                choices = List.of(new CareerBoard.Choice("RECHECK", "复核本人守夜捐赠"));
        } else if (vigil != null) {
            status = "卢德舰队正在守夜";
            if (vigil.getId() != null && NativeCareerMissions.near(fleet, vigil))
                choices = List.of(new CareerBoard.Choice(DONATE + vigil.getId(), "请卢德信徒到本人旗舰继续守夜，提供 50 补给"));
        } else if (gate.getMemoryWithoutUpdate().getBoolean(VIGIL)) {
            status = "等待核对卢德守夜舰队";
        } else {
            status = "可扫描";
            if (NativeCareerMissions.near(fleet, gate)) choices = List.of(new CareerBoard.Choice("SCAN", "用星门扫描器扫描这里的星门"));
        }
        return CareerBoard.Card.of(CARD + gate.getId(), 1, "学院星门扫描", status, actor, gate.getId(), status,
                encoded == null ? status : encoded, choices);
    }

    String choose(String actor, CampaignFleetAPI fleet, CareerBoard.Card submitted, String action) {
        var card = cards(actor, fleet).stream().filter(submitted::equals).findFirst().orElse(null);
        if (card == null || card.choices().stream().noneMatch(option -> action.equals(option.id()))) return "星门、原舰队或扫描状态已变化";
        if (card.id().startsWith(SCAVENGER_CARD)) {
            if (!(sector.getEntityById(card.target()) instanceof CampaignFleetAPI scavengers)
                    || !scavenger(mission(sector), fleet, scavengers)) return "原拾荒舰队或位置已变化";
            scavengers.getMemoryWithoutUpdate().set(MemFlags.MEMORY_KEY_IGNORE_PLAYER_COMMS, true);
            Misc.giveStandardReturnToSourceAssignments(scavengers, true);
            return "原拾荒舰队已离开星门附近";
        }
        if (AcademyGateBlockadeCombat.handles(action)) {
            String prefix = card.id().startsWith(AcademyGateMarketScan.CARD) ? AcademyGateMarketScan.CARD : AcademyGateParleys.CARD;
            return combat.choose(actor, mission(sector), sector.getEntityById(card.id().substring(prefix.length())), fleet, action);
        }
        if (card.id().startsWith(AcademyGateMarketScan.CARD)) return purchases.choose(actor, fleet, mission(sector), card, action);
        if (card.id().startsWith(AcademyGateParleys.CARD)) return parleys.choose(actor, fleet, mission(sector), card, action);
        String gateId = card.target();
        if ("RECHECK".equals(action)) return transfers.recheck(Donation.read(donations.get(gateId)).effect()) ? "已提交本人回执复核" : "回执已变化";
        if (action.startsWith(DONATE)) {
            var order = new Donation(actor, UUID.randomUUID().toString(), gateId);
            donations.put(gateId, order.encode());
            transfers.queue(order.effect());
            return "核对本人的补给及守夜条件";
        }
        var gate = sector.getEntityById(gateId);
        if (interferenceChoice(action)) {
            var memory = gate.getMemoryWithoutUpdate();
            memory.unset(ACKNOWLEDGE_ALARM.equals(action) ? ALARM : JAMMER);
            return switch (action) {
                case DESTROY_JAMMER -> "微卫星已击毁。扫描器已锁定星门。";
                case RECOVER_JAMMER -> "微卫星自毁，回收小组收集了残片。扫描器已锁定星门。";
                default -> "脉冲记录已查看。可以扫描星门。";
            };
        }
        gate.getMemoryWithoutUpdate().set(GateEntityPlugin.GATE_SCANNED, true);
        GateEntityPlugin.addGateScanned();
        GateCMD.notifyScanned(gate);
        afterSharedScan(sector, gate);
        int total = sector.getMemoryWithoutUpdate().getInt(GateEntityPlugin.NUM_GATES_SCANNED);
        return "扫描完成。学院已登记 " + Math.min(6, total) + "／6 扇星门";
    }

    void advance() {
        var mission = mission(sector);
        purchases.advance(mission, scanning(mission));
        parleys.advance(mission, scanning(mission));
        combat.advance(mission);
        if (mission == null) return;
        for (String gateId : List.copyOf(donations.keySet())) {
            var order = Donation.read(donations.get(gateId));
            var effect = order.effect();
            transfers.queue(effect);
            String status = transfers.status(effect.id());
            if ("REFUSED".equals(status)) donations.remove(gateId);
            if (!"APPLIED".equals(status)) continue;
            var gate = sector.getEntityById(gateId);
            if (!goodGate(sector, gate)) continue;
            var memory = gate.getMemoryWithoutUpdate();
            if (memory.getBoolean(VIGIL) && (vigil(mission, gate) == null
                    || !NativeIndependentStory.call(mission, "luddicGateFleetMoveAway"))) continue;
            if (GateEntityPlugin.isScanned(gate)) afterSharedScan(sector, gate);
            donations.remove(gateId);
        }
        if (!scanning(mission)) return;
        for (var fleet : CoopGuestMirrorHandle.allCurrent().values()) {
            if (!safeFleet(fleet) || !(fleet.getContainingLocation() instanceof StarSystemAPI system)
                    || sector.getStarSystem(system.getId()) != system || system.getMemoryWithoutUpdate() == null
                    || system.getMemoryWithoutUpdate().getBoolean(GAAtTheGates.CHECKED_FOR_ENCOUNTER)) continue;
            var sites = system.getCustomEntitiesWithTag(Tags.GATE);
            if (sites != null && sites.stream().anyMatch(gate -> goodGate(sector, gate) && !GateEntityPlugin.isScanned(gate)))
                mission.reportCurrentLocationChanged(null, system);
        }
        checkSix(sector, mission);
    }

    /** Completes the world consequences also when a stock dialog shared the scan as a world delta. */
    public static void afterSharedScan(SectorAPI sector, SectorEntityToken gate) {
        var mission = mission(sector);
        if (mission == null) return;
        var memory = gate.getMemoryWithoutUpdate();
        if (memory.getBoolean(RETURN_VIGIL) && vigil(mission, gate) != null
                && NativeIndependentStory.call(mission, "luddicGateFleetMoveBack")) memory.unset(RETURN_VIGIL);
        checkSix(sector, mission);
    }

    public static boolean blocksReplicatedScan(SectorAPI sector, SectorEntityToken gate) {
        if (gate == null || gate.getMemoryWithoutUpdate() == null || mission(sector) == null) return false;
        var memory = gate.getMemoryWithoutUpdate();
        return blockedByEncounterFleet(gate) || memory.getBoolean(VIGIL) || memory.getBoolean(JAMMER) || memory.getBoolean(ALARM);
    }

    private static void checkSix(SectorAPI sector, GAAtTheGates mission) {
        var memory = sector.getMemoryWithoutUpdate();
        if (mission.getCurrentStage() instanceof GAAtTheGates.Stage stage && stage.ordinal() <= GAAtTheGates.Stage.DO_SCANS.ordinal()
                && memory.getInt(GateEntityPlugin.NUM_GATES_SCANNED) >= 6) {
            if (!memory.getBoolean(SIX)) memory.set(SIX, true);
            if (stage == GAAtTheGates.Stage.DO_SCANS) mission.checkStageChangesAndTriggers(null, null);
        }
    }

    static boolean valid(String id, String gate, String data, int quantity) {
        return quantity == 1 && data.isEmpty() && !gate.isBlank() && gate.length() <= 160 && id.matches("[a-f0-9-]{36}\\.gatevigil");
    }

    static String apply(CareerTransfers transfers, CareerTransfers.Effect effect, String hash,
                        CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || fleet != sector.getPlayerFleet() || fleet.getCargo() == null
                || sector.getCharacterData() == null || sector.getPlayerStats() == null) return "WAIT";
        String previous = receipts.get(effect.id());
        int points;
        if (previous == null) {
            var gate = sector.getEntityById(effect.item());
            if (!goodGate(sector, gate) || !safeFleet(fleet) || !NativeCareerMissions.near(fleet, gate)) return "REFUSED";
            var memory = sector.getCharacterData().getMemoryWithoutUpdate();
            if (memory == null) return "WAIT";
            int faithful = memory.getInt("$luddicAttitudeFaithful");
            boolean hasFaith = faithful > 3 && List.of("$luddicAttitudeCynical", "$luddicAttitudeAgnostic", "$luddicAttitudePather", "$luddicAttitudeAtheistic")
                    .stream().noneMatch(key -> memory.getInt(key) > faithful);
            points = Factions.LUDDIC_CHURCH.equals(Misc.getCommissionFactionId()) || hasFaith ? 0 : 1;
            if (fleet.getCargo().getSupplies() < SUPPLIES || sector.getPlayerStats().getStoryPoints() < points) return "REFUSED";
            receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLYING", "points", points)));
        } else {
            var row = CoopJson.parseObject(previous);
            if (!hash.equals(row.get("hash"))) return "REVIEW";
            if ("APPLIED".equals(row.get("state"))) return "APPLIED";
            points = ((Number) row.get("points")).intValue();
        }
        var supplies = new CareerTransfers.Effect(effect.id() + ".supplies", effect.player(), "COMMODITY", Commodities.SUPPLIES, "", -SUPPLIES);
        String result = transfers.apply(effect.player(), supplies, fleet);
        if (!"APPLIED".equals(result)) return result;
        if (points != 0) {
            var story = new CareerTransfers.Effect(effect.id() + ".story", effect.player(), "STORY", "", "卢德守夜交涉", -points);
            result = transfers.apply(effect.player(), story, fleet);
            if ("REFUSED".equals(result)) {
                var refund = new CareerTransfers.Effect(effect.id() + ".refund", effect.player(), "COMMODITY", Commodities.SUPPLIES, "", SUPPLIES);
                String refunded = transfers.apply(effect.player(), refund, fleet);
                return "APPLIED".equals(refunded) ? "REFUSED" : refunded;
            }
            if (!"APPLIED".equals(result)) return result;
        }
        result = CoopPersonalReputation.applyFaction(sector, effect.player(), effect.id(), hash, Factions.LUDDIC_CHURCH, .05f, RepLevel.COOPERATIVE);
        if (!"APPLIED".equals(result)) return result;
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLIED", "points", points)));
        return "APPLIED";
    }
}
