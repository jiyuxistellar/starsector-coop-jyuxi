package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.GateExplosionScript;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.GateCMD;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates;
import com.fs.starfarer.api.util.Misc;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Comparator;
import java.util.Map;
import java.util.function.BiPredicate;

import static com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates.Stage;

/** The diplomat, admiralty and token steps of the original Gates mission. */
record AcademyGateJourney(SectorAPI sector, CareerTransfers transfers, BiPredicate<String, String> docked) {
    static final String PREFIX = "ACADEMY_GATE.";
    static final String CREDENTIALS = "ACADEMY_YARIBAY_CREDENTIALS";
    private static final String REF = "$gaATG_ref";
    private static final String TEST = PREFIX + "TEST.";
    private static final String PROTOTYPE = "$gaATG_useJanusPrototype";
    private static final String EXPLODED = "$gateExploded";
    private static final String REMOTE_TEST = "$gaATG_didRemoteFirstJanusTest";
    private static final VarHandle EXPLOSION_TARGET = explosionTarget();

    private enum Visit {
        SCANNER(Stage.TALK_TO_COUREUSE, Stage.TALK_TO_YARIBAY, "$gaATG_goTalkToYaribay", "",
                "向库鲁兹领取星门扫描器"),
        YARIBAY(Stage.TALK_TO_YARIBAY, Stage.TALK_TO_HEGEMON, "$gaATG_goTalkToDaud", "$gaATG_goTalkToYaribay",
                "向霍鲁斯取得雅里贝家族外交凭据"),
        REQUEST_DAUD(Stage.TALK_TO_HEGEMON, Stage.MEET_DAUD, "$gaATG_goToDaudMeeting", "$gaATG_goTalkToDaud",
                "向达乌德提交凭据并约定会面"),
        MEET_DAUD(Stage.MEET_DAUD, Stage.DO_SCANS, "$gaATG_gotDaudDeal", "$gaATG_goToDaudMeeting",
                "在原海军船坞见达乌德，确认共同研究协议"),
        PROTOTYPE(Stage.RETURN_WITH_DEAL_AND_SCANS, Stage.FIRST_JANUS_EXPERIMENT, AcademyGateJourney.PROTOTYPE, "$gaATG_returnWithScans",
                "向拜尔德交回扫描，领取雅努斯原型"),
        REPORT_EXPERIMENT(Stage.FIRST_JANUS_RESULTS, Stage.COUREUSE_MISSION, "$gaATG_getMissionFromCoureuse", "$gaATG_firstJanusResults",
                "向拜尔德报告首次雅努斯实验结果"),
        KANTA_TOKEN(Stage.COUREUSE_MISSION, Stage.TALK_TO_KANTA, "$gaATG_gotKantaToken", "$gaATG_getMissionFromCoureuse",
                "向库鲁兹确认搜救任务，领取坎塔数字信物");

        final Stage current, next;
        final String flag, clear, label;

        Visit(Stage current, Stage next, String flag, String clear, String label) {
            this.current = current;
            this.next = next;
            this.flag = flag;
            this.clear = clear;
            this.label = label;
        }
    }

    private Visit available(GAAtTheGates mission, String actor, CampaignFleetAPI fleet) {
        if (mission == null || sector.getMemoryWithoutUpdate().get(REF) != mission || mission.isEnding() || mission.isEnded()
                || mission.getResult() != null || fleet == null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null) return null;
        for (Visit visit : Visit.values()) if (mission.getCurrentStage() == visit.current) {
            for (var marker : mission.getData(visit.current).important) {
                var person = marker.person;
                var market = person == null ? marker.market : person.getMarket();
                if (person != null && (sector.getImportantPeople() == null || sector.getImportantPeople().getPerson(person.getId()) != person
                        || market == null || !market.getPeopleCopy().contains(person))) continue;
                if (atPort(sector, docked, actor, fleet, market)) return visit;
            }
        }
        return null;
    }

    static boolean atPort(SectorAPI sector, BiPredicate<String, String> docked, String actor, CampaignFleetAPI fleet, MarketAPI market) {
        return market != null && market.isInEconomy() && sector.getEconomy() != null
                && sector.getEconomy().getMarket(market.getId()) == market && docked.test(actor, market.getId())
                && NativeCareerMissions.near(fleet, market.getPrimaryEntity());
    }

    boolean atAcademy(String player, CampaignFleetAPI fleet) {
        var station = sector.getEntityById(AcademyMainStory.STATION);
        return station != null && fleet != null && fleet.isAlive() && fleet.getBattle() == null
                && atPort(sector, docked, player, fleet, station.getMarket());
    }

    List<CareerBoard.Choice> choices(GAAtTheGates mission, String actor, CampaignFleetAPI fleet) {
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id != null && diplomacyPending(id)) {
            var order = AcademyDaudAudience.read(AcademyDaudAudience.orders(sector).get(id));
            return actor.equals(order.actor()) && "REVIEW".equals(transfers.status(order.effect().id()))
                    ? List.of(new CareerBoard.Choice(AcademyDaudAudience.RECHECK, "复核本人的达乌德会面")) : List.of();
        }
        var gate = testGate(mission, fleet);
        if (gate != null) return List.of(new CareerBoard.Choice(TEST + CareerBoard.hash(gate.getId()), "在这座无人星门本人试验雅努斯原型"));
        var visit = available(mission, actor, fleet);
        if (visit == Visit.MEET_DAUD && id != null && "APPLIED".equals(transfers.status(credentialsEffect(id, actor).id()))
                && transfers.belongsTo(credentialsEffect(id, actor))) {
            return List.of(AcademyDaudAudience.Step.MEET_DAUD.choice(), AcademyDaudAudience.Step.MEET_DAUD_WITH_KEY.choice());
        }
        if (visit == Visit.MEET_DAUD) return List.of(AcademyDaudAudience.Step.MEET_DAUD.choice());
        return visit == null ? List.of() : List.of(new CareerBoard.Choice(PREFIX + visit.name(), visit.label));
    }

    boolean choose(String id, GAAtTheGates mission, String actor, CampaignFleetAPI fleet, String action) {
        if (AcademyDaudAudience.RECHECK.equals(action) && diplomacyPending(id)) {
            var order = AcademyDaudAudience.read(AcademyDaudAudience.orders(sector).get(id));
            return actor.equals(order.actor()) && transfers.recheck(order.effect());
        }
        if (diplomacyPending(id)) return false;
        if (action.startsWith(TEST)) {
            var gate = testGate(mission, fleet);
            if (gate == null || !action.equals(TEST + CareerBoard.hash(gate.getId()))
                    || prototypeOrders().putIfAbsent(id, gate.getId()) != null) return false;
            resumePrototype(id, mission);
            return mission.getCurrentStage() == Stage.FIRST_JANUS_RESULTS;
        }
        var visit = available(mission, actor, fleet);
        if (visit == null) return false;
        if (visit == Visit.MEET_DAUD && action.equals(PREFIX + AcademyDaudAudience.Step.MEET_DAUD_WITH_KEY.name())) {
            var credential = credentialsEffect(id, actor);
            return "APPLIED".equals(transfers.status(credential.id())) && transfers.belongsTo(credential)
                    && startDiplomacy(id, actor, AcademyDaudAudience.Step.MEET_DAUD_WITH_KEY);
        }
        if (!action.equals(PREFIX + visit.name())) return false;
        if (visit == Visit.REQUEST_DAUD || visit == Visit.MEET_DAUD)
            return startDiplomacy(id, actor, AcademyDaudAudience.Step.valueOf(visit.name()));
        var global = sector.getMemoryWithoutUpdate();
        var receipt = credentialsEffect(id, actor);
        if (visit == Visit.YARIBAY && !transfers.canQueue(receipt)) return false;
        if (visit == Visit.SCANNER) {
            if (!NativeIndependentStory.call(mission, "setGalatiaGateScanned")) return false;
            global.set("$canScanGates", true);
            global.set("$numGatesScanned", 0);
            var person = sector.getImportantPeople().getPerson("horus_yaribay");
            if (person != null && person.getMarket() != null && person.getMarket().getCommDirectory() != null) {
                var entry = person.getMarket().getCommDirectory().getEntryForPerson(person.getId());
                if (entry != null) entry.setHidden(false);
            }
        }
        if (!advanceVisit(mission, visit)) return false;
        if (visit == Visit.YARIBAY) transfers.queue(receipt);
        if (visit == Visit.PROTOTYPE) {
            global.unset("$gaATG_returnWithDeal");
            global.unset("$gaATG_nowGoScan");
        }
        return true;
    }

    private static CareerTransfers.Effect credentialsEffect(String id, String actor) {
        return new CareerTransfers.Effect(CareerBoard.hash(id) + ".yaribay", actor, CREDENTIALS, "", "", 1);
    }

    static boolean embassyOption(String option, SectorEntityToken site) {
        if (site == null || site.getMarket() == null || option == null) return false;
        var contact = site.getActivePerson();
        return switch (option) {
            case PREFIX + "SCANNER" -> contact != null && People.COUREUSE.equals(contact.getId());
            case PREFIX + "KANTA_TOKEN" -> contact != null && People.COUREUSE.equals(contact.getId());
            case PREFIX + "YARIBAY" -> contact != null && People.HORUS_YARIBAY.equals(contact.getId());
            case PREFIX + "REQUEST_DAUD" -> contact != null && People.DAUD.equals(contact.getId())
                    && AcademyDaudAudience.SHIPYARD.equals(site.getMarket().getId());
            case PREFIX + "MEET_DAUD", PREFIX + "MEET_DAUD_WITH_KEY" ->
                    AcademyDaudAudience.SHIPYARD.equals(site.getMarket().getId()) && (contact == null || People.DAUD.equals(contact.getId()));
            default -> false;
        };
    }

    boolean diplomacyPending(String id) {
        return AcademyDaudAudience.orders(sector).containsKey(id);
    }

    private boolean startDiplomacy(String id, String actor, AcademyDaudAudience.Step step) {
        var order = AcademyDaudAudience.begin(actor, step);
        AcademyDaudAudience.orders(sector).put(id, order.encode());
        transfers.queue(order.effect());
        return true;
    }

    void resumeDiplomacy(String id, GAAtTheGates mission, String actor) {
        var orders = AcademyDaudAudience.orders(sector);
        var encoded = orders.get(id);
        if (encoded == null || !actor.equals(AcademyDaudAudience.read(encoded).actor())) return;
        var order = AcademyDaudAudience.read(encoded);
        var effect = order.effect();
        transfers.queue(effect);
        String status = transfers.status(effect.id());
        if ("REFUSED".equals(status)) {
            orders.remove(id);
            return;
        }
        if (!"APPLIED".equals(status) || sector.getMemoryWithoutUpdate().get(REF) != mission) return;
        var visit = order.step() == AcademyDaudAudience.Step.REQUEST_DAUD ? Visit.REQUEST_DAUD : Visit.MEET_DAUD;
        if (mission.getCurrentStage() == visit.next || mission.getCurrentStage() == visit.current && advanceVisit(mission, visit))
            orders.remove(id);
    }

    private boolean advanceVisit(GAAtTheGates mission, Visit visit) {
        var global = sector.getMemoryWithoutUpdate();
        global.set(visit.flag, true);
        boolean hadPrior = !visit.clear.isEmpty() && global.getBoolean(visit.clear);
        if (!visit.clear.isEmpty()) global.unset(visit.clear);
        mission.checkStageChangesAndTriggers(null, null);
        if (mission.getCurrentStage() != visit.next) {
            global.unset(visit.flag);
            if (hadPrior) global.set(visit.clear, true);
            return false;
        }
        return true;
    }

    private static VarHandle explosionTarget() {
        try {
            return MethodHandles.privateLookupIn(GateExplosionScript.class, MethodHandles.lookup())
                    .findVarHandle(GateExplosionScript.class, "gate", SectorEntityToken.class);
        } catch (ReflectiveOperationException unavailable) {
            return null;
        }
    }

    private Map<String,String> prototypeOrders() { return CareerBoard.table(sector.getPersistentData(), "academyGatePrototype"); }

    private boolean originalTestStage(GAAtTheGates mission) {
        return mission != null && sector.getMemoryWithoutUpdate().get(REF) == mission
                && mission.getCurrentStage() == Stage.FIRST_JANUS_EXPERIMENT && !mission.isEnding() && !mission.isEnded();
    }

    private SectorEntityToken testGate(GAAtTheGates mission, CampaignFleetAPI fleet) {
        if (EXPLOSION_TARGET == null || !originalTestStage(mission) || !sector.getMemoryWithoutUpdate().getBoolean(PROTOTYPE)
                || fleet == null || fleet.getContainingLocation() == null || !fleet.isAlive() || fleet.getBattle() != null) return null;
        var gates = fleet.getContainingLocation().getCustomEntities();
        if (gates == null) return null;
        return gates.stream()
                .filter(gate -> gate != null && gate.getId() != null && sector.getEntityById(gate.getId()) == gate
                        && gate.getCustomPlugin() instanceof GateEntityPlugin && gate.isAlive() && gate.getMemoryWithoutUpdate() != null
                        && !gate.getMemoryWithoutUpdate().getBoolean(EXPLODED) && GateEntityPlugin.isScanned(gate)
                        && NativeCareerMissions.near(fleet, gate) && !GateCMD.isPopulated(gate))
                .min(Comparator.comparing(SectorEntityToken::getId)).orElse(null);
    }

    void resumePrototype(String id, GAAtTheGates mission) {
        var orders = prototypeOrders();
        String target = orders.get(id);
        if (target == null || !id.equals(NativeCareerMissions.savedIdentity(sector, mission))) return;
        if (mission.getCurrentStage() == Stage.FIRST_JANUS_RESULTS) {
            orders.remove(id, target);
            return;
        }
        if (EXPLOSION_TARGET == null || !originalTestStage(mission)) return;
        var gate = sector.getEntityById(target);
        if (gate == null || !(gate.getCustomPlugin() instanceof GateEntityPlugin)
                || gate.getContainingLocation() == null || gate.getMemoryWithoutUpdate() == null) return;
        var global = sector.getMemoryWithoutUpdate();
        var memory = gate.getMemoryWithoutUpdate();
        if (!memory.getBoolean(EXPLODED)) {
            if (!global.getBoolean(PROTOTYPE) || !GateEntityPlugin.isScanned(gate) || GateCMD.isPopulated(gate)) return;
            boolean scheduled = gate.getContainingLocation().getScripts().stream().anyMatch(script ->
                    script instanceof GateExplosionScript && EXPLOSION_TARGET.get(script) == gate);
            if (!scheduled) GateCMD.explode(gate);
            else if (!global.getBoolean(REMOTE_TEST)) {
                // RC8 records the remote test after scheduling. A save between the two must preserve Baird's response.
                var askonia = sector.getStarSystem("askonia");
                if (askonia != null && gate.getLocationInHyperspace() != null
                        && Misc.getDistance(gate.getLocationInHyperspace(), askonia.getLocation()) > 12_000f)
                    global.set(REMOTE_TEST, true);
            }
            memory.set(EXPLODED, true);
        }
        global.set("$gaATG_firstJanusResults", true);
        global.unset(PROTOTYPE);
        mission.checkStageChangesAndTriggers(null, null);
        if (mission.getCurrentStage() == Stage.FIRST_JANUS_RESULTS) orders.remove(id, target);
    }

    static boolean validCredentials(String id, String item, String payload, int count) {
        return count == 1 && item.isEmpty() && payload.isEmpty() && id.matches("[a-f0-9-]{36}\\.yaribay");
    }

    static String credentials(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var current = Global.getSector();
        if (current == null || fleet == null || fleet != current.getPlayerFleet() || current.getCharacterData() == null
                || current.getCharacterData().getMemory() == null) return "WAIT";
        var memory = current.getCharacterData().getMemory();
        String prior = receipts.get(effect.id());
        if (prior != null) return hash.equals(prior) ? "APPLIED" : "REVIEW";
        memory.set("$metHorusYaribay", true);
        memory.set("$gotYaribayCredentials", true);
        receipts.put(effect.id(), hash);
        return "APPLIED";
    }
}
