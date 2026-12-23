package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAKallichore.Stage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.StageData;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.util.Misc.Token;
import coop.campaign.CoopStoryChainGate;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.seed.CoopSeedSync;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** Actor-scoped native contact, equipment and installation nodes of the Kallichore Archive. */
public final class CoopKallichoreAction extends BaseCommandPlugin {
    static final String ARROYO = "KALLICHORE_CONTACT_ARROYO";
    static final String INSTALL = "KALLICHORE_INSTALL_RELAY";
    static final String MEMORY_EFFECT = "KALLICHORE_MEMORY";
    static final String CONTACT_EFFECT = "KALLICHORE_ARROYO_CONTACT";
    static final String REPUTATION_EFFECT = "KALLICHORE_RETURN_REP";
    static final String ACADEMY = "station_galatia_academy";
    static final String ACADEMY_MARKET = "ga_market";
    private static final String PASSENGER_ARRIVED = "$foundGargoyle";
    private static final String NATIVE_COMPLETE = "$gaKA_missionCompleted";
    private static final int ARCHIVE_PAYMENT = 100_000;
    private static final String REF = "$gaKA_ref";
    private static final String RELAY = "aztlan_relay";
    private static final String MARKET = "eochu_bres";

    enum NativeNode {
        CHALET("chalet", "探访阿罗约山间别墅，取得石像鬼的通讯方式", Stage.VISIT_ARROYO, Stage.TALK_TO_GARGOYLE,
                MARKET, People.ARROYO, "$gaKA_visitChalet", "$gaKA_talkToGargoyle", ""),
        GARGOYLE("speak", "联系石像鬼，确认委托与装置取货地", Stage.TALK_TO_GARGOYLE, Stage.GET_HACK_HARDWARE,
                "port_tse", People.GARGOYLE, "$gaKA_contact", "$gaKA_getHackHardware", "$metGargoyle"),
        HARDWARE("hardware", "从新马克西奥斯仓库领取入侵装置", Stage.GET_HACK_HARDWARE, Stage.INSTALL_HACK,
                "new_maxios", People.CLONE_LOKE, "$gaKA_getHack", "$gaKA_installHack", "$metCloneLoke"),
        ARCHIVE("archive", "接石像鬼上船并取回卡利科里档案", Stage.RETRIEVE_ARCHIVE, Stage.RETURN_TO_ACADEMY,
                "port_tse", People.GARGOYLE, "$gaKA_contactRetrieve", "$gaKA_returnToAcademy", ""),
        DELIVER("deliver", "向拜尔德交接卡利科里档案及石像鬼", Stage.RETURN_TO_ACADEMY, Stage.COMPLETED,
                ACADEMY, People.BAIRD, "$gaKA_returnHere", "$gaKA_completed", "");

        final String id;
        final String label;
        final Stage before;
        final Stage after;
        final String market;
        final String contact;
        final String marker;
        final String completionFlag;
        final String actorFlag;

        NativeNode(String id, String label, Stage before, Stage after, String market, String contact,
                   String marker, String completionFlag, String actorFlag) {
            this.id = id;
            this.label = label;
            this.before = before;
            this.after = after;
            this.market = market;
            this.contact = contact;
            this.marker = marker;
            this.completionFlag = completionFlag;
            this.actorFlag = actorFlag;
        }

        String choice() { return "KALLICHORE_" + name(); }

        String journalId(String missionId) { return missionId + ".kallichore." + id; }

        static NativeNode forChoice(String choice) {
            for (var node : values()) if (node.choice().equals(choice)) return node;
            return null;
        }
    }

    private static Map<String, String> pending(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "kallichoreActions");
    }

    private static Map<String, String> legacyArchiveCustody(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "kallichoreArchiveCustody");
    }

    private static String archiveCarrier(SectorAPI sector, String id) {
        var record = new ResearchCustody(sector.getPersistentData()).get(id);
        if (record != null) return ResearchCustody.carries(record) ? record.executor() : "";
        return legacyArchiveCustody(sector).getOrDefault(id, "");
    }

    static boolean canTransfer(SectorAPI sector, GAKallichore mission, String id, ResearchCustody.Entry record) {
        var memory = sector.getMemoryWithoutUpdate();
        return record != null && ResearchCustody.carries(record) && !record.deliveryPending()
                && mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY && !mission.isEnding() && !mission.isEnded()
                && memory != null && memory.get(REF) == mission && memory.getBoolean(NativeNode.ARCHIVE.completionFlag)
                && !memory.getBoolean(PASSENGER_ARRIVED)
                && !pending(sector).containsKey(NativeNode.DELIVER.journalId(id))
                && !NativeKallichorePatrolChoice.pending(sector, id) && !CoopKallichorePatrol.encounterHeld(mission);
    }

    static boolean allowsPlayerFlag(String flag) {
        for (var node : NativeNode.values()) if (!node.actorFlag.isEmpty() && node.actorFlag.equals(flag)) return true;
        return false;
    }

    static boolean usesActorAction(String nativeOption) {
        return "gaKA_arroyoLeave1".equals(nativeOption) || "gaKA_gargoyleCont8".equals(nativeOption)
                || "gaKA_gargoyleOrderShuttle".equals(nativeOption) || "gaKA_return10a".equals(nativeOption)
                || "gaKA_return13b".equals(nativeOption);
    }

    static boolean validChaletContact(String contact) { return People.ARROYO.equals(contact); }

    static PersonAPI potentialChaletContact(SectorAPI sector) {
        var people = sector.getImportantPeople();
        var economy = sector.getEconomy();
        if (people == null || economy == null) return null;
        var contact = people.getPerson(People.ARROYO);
        var market = economy.getMarket(MARKET);
        if (contact == null || !validChaletContact(contact.getId()) || market == null || contact.getMarket() != market
                || contact.getFaction() == null || market.getMemoryWithoutUpdate() == null
                || contact.getRelToPlayer() == null) return null;
        return contact;
    }

    static boolean hasPending(SectorAPI sector, String missionId) {
        if (!archiveCarrier(sector, missionId).isEmpty()) return true;
        var pending = pending(sector);
        for (var node : NativeNode.values()) if (pending.containsKey(node.journalId(missionId))) return true;
        return false;
    }

    static boolean available(SectorAPI sector, GAKallichore mission, CampaignFleetAPI actor,
                             Predicate<String> docked, NativeNode node, String missionId, String player) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || memory.get(REF) != mission || actor == null || !actor.isAlive()
                || mission.isEnding() || mission.isEnded()
                || mission.getCurrentStage() != node.before) return false;
        String previous = pending(sector).get(node.journalId(missionId));
        if (previous != null && !previous.equals(player)) return false;
        if (node == NativeNode.DELIVER) return canDeliver(sector, mission, actor, docked, missionId, player, previous);
        var people = sector.getImportantPeople();
        var economy = sector.getEconomy();
        if (people == null || economy == null) return false;
        var contact = people.getPerson(node.contact);
        var market = economy.getMarket(node.market);
        if (contact == null || !node.contact.equals(contact.getId()) || market == null || contact.getMarket() != market
                || !NativeCareerMissions.near(actor, market.getPrimaryEntity()) || !docked.test(node.market)) return false;
        var data = mission.getData(node.before);
        if (data == null) return false;
        if (node != NativeNode.GARGOYLE && node != NativeNode.ARCHIVE) return markerPresent(data, market, node.marker);
        var comms = market.getCommDirectory();
        var entry = comms == null ? null : comms.getEntryForPerson(contact);
        var contactMemory = contact.getMemoryWithoutUpdate();
        return entry != null && !entry.isHidden() && contactMemory != null && contactMemory.getBoolean(node.marker)
                && data.important.stream().anyMatch(marker -> marker.person == contact && node.marker.equals(marker.flag))
                && (node != NativeNode.ARCHIVE || CoopGuestMirrorHandle.current(player) == actor
                    && CoopKallichorePatrol.plan(sector, mission, player) != null);
    }

    private static boolean markerPresent(StageData data, MarketAPI market, String flag) {
        var memory = market.getMemoryWithoutUpdate();
        return memory != null && memory.getBoolean(flag)
                && data.important.stream().anyMatch(marker -> marker.market == market && flag.equals(marker.flag));
    }

    private static boolean canDeliver(SectorAPI sector, GAKallichore mission, CampaignFleetAPI actor,
                                      Predicate<String> docked, String missionId, String player, String previous) {
        if (!player.equals(archiveCarrier(sector, missionId)) || CoopGuestMirrorHandle.current(player) != actor) return false;
        var station = sector.getEntityById(ACADEMY);
        var market = station == null ? null : station.getMarket();
        var contact = baird(sector);
        if (market == null || !ACADEMY_MARKET.equals(market.getId()) || contact == null || contact != mission.getPerson()
                || contact.getMarket() != market || market.getPrimaryEntity() != station
                || !NativeCareerMissions.near(actor, station) || !docked.test(market.getId())
                || !markerPresent(mission.getData(NativeNode.DELIVER.before), market, NativeNode.DELIVER.marker)) return false;
        var memory = sector.getMemoryWithoutUpdate();
        if (!memory.getBoolean(NativeNode.ARCHIVE.completionFlag) || memory.getBoolean(NATIVE_COMPLETE)
                || previous == null && memory.getBoolean(PASSENGER_ARRIVED)) return false;
        return mission.getCreditsReward() == 0 && mission.getXPReward() == 0
                && mission.getRewardLimitPerson() == RepLevel.COOPERATIVE && mission.getRewardLimitFaction() == RepLevel.COOPERATIVE
                && (previous != null || mission.getRepRewardSuccessPerson() == RepRewards.HIGH
                && mission.getRepRewardSuccessFaction() == RepRewards.MEDIUM);
    }

    private static PersonAPI baird(SectorAPI sector) {
        var people = sector.getImportantPeople();
        var person = people == null ? null : people.getPerson(People.BAIRD);
        if (person == null || !People.BAIRD.equals(person.getId()) || person.getFaction() == null
                || !Factions.INDEPENDENT.equals(person.getFaction().getId())) return null;
        return person;
    }

    static boolean executeNode(SectorAPI sector, GAKallichore mission, NativeNode node, String missionId, String player,
                               CampaignFleetAPI actor, Predicate<String> docked, CareerTransfers transfers) {
        if (!available(sector, mission, actor, docked, node, missionId, player)) return false;
        if (node == NativeNode.ARCHIVE) {
            var plan = CoopKallichorePatrol.plan(sector, mission, player);
            if (plan == null) return false;
            plan.bind(player);
        }
        pending(sector).putIfAbsent(node.journalId(missionId), player);
        var memory = sector.getMemoryWithoutUpdate();
        if (node == NativeNode.DELIVER) {
            // The stock completion calls the host-facing API. The same two native awards are sent to the carrier.
            mission.setRepRewardPerson(0f);
            mission.setRepRewardFaction(0f);
            memory.set(PASSENGER_ARRIVED, true);
        }
        memory.set(node.completionFlag, true);
        mission.checkStageChangesAndTriggers(null, null);
        advance(sector, mission, missionId, transfers);
        return mission.getCurrentStage() == node.after;
    }

    static void advance(SectorAPI sector, GAKallichore mission, String missionId, CareerTransfers transfers) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || !(mission.getCurrentStage() instanceof Stage stage)) return;
        boolean completed = stage == Stage.COMPLETED && mission.getResult() != null && mission.getResult().success
                && missionId.equals(NativeCareerMissions.savedIdentity(sector, mission));
        // The native success cleanup clears the reference and its transition flags before its final trigger.
        if (memory.get(REF) != mission && !completed) return;
        var pending = pending(sector);
        for (var node : NativeNode.values()) {
            String receipt = node.journalId(missionId);
            String owner = pending.get(receipt);
            if (owner == null || stage.ordinal() < node.after.ordinal()) continue;
            if (node == NativeNode.DELIVER ? !completed : !memory.getBoolean(node.completionFlag)) continue;
            if (settleNode(sector, missionId, node, receipt, owner, memory, transfers)) pending.remove(receipt);
        }
        if (stage == Stage.RETURN_TO_ACADEMY && memory.getBoolean(NativeNode.ARCHIVE.completionFlag)) {
            restoreArchiveCarrier(sector, mission, missionId);
        } else if (completed && !pending.containsKey(NativeNode.DELIVER.journalId(missionId))) {
            new ResearchCustody(sector.getPersistentData()).delivered(missionId);
            legacyArchiveCustody(sector).remove(missionId);
        }
    }

    private static void restoreArchiveCarrier(SectorAPI sector, GAKallichore mission, String missionId) {
        var custody = new ResearchCustody(sector.getPersistentData());
        if (custody.get(missionId) != null) return;
        String runner = legacyArchiveCustody(sector).get(missionId);
        if (runner == null) runner = CoopKallichorePatrol.boundRunner(mission);
        if (runner != null && !runner.isBlank()) {
            custody.confirmAcquisition(missionId, Stage.RETURN_TO_ACADEMY.name(), runner);
            legacyArchiveCustody(sector).remove(missionId);
            CareerBoard.table(sector.getPersistentData(), "owners").put(missionId, runner);
        }
    }

    private static boolean settleNode(SectorAPI sector, String missionId, NativeNode node, String receipt, String owner,
                                      com.fs.starfarer.api.campaign.rules.MemoryAPI memory, CareerTransfers transfers) {
        if (node == NativeNode.ARCHIVE) {
            String holder = archiveCarrier(sector, missionId);
            if (!holder.isEmpty() && !holder.equals(owner)) return false;
            var record = new ResearchCustody(sector.getPersistentData())
                    .confirmAcquisition(missionId, Stage.RETURN_TO_ACADEMY.name(), owner);
            if (!ResearchCustody.carries(record) || !owner.equals(record.executor())) return false;
            legacyArchiveCustody(sector).remove(missionId);
        } else if (node == NativeNode.DELIVER) {
            if (!memory.getBoolean(NATIVE_COMPLETE) || !memory.getBoolean(PASSENGER_ARRIVED)) return false;
            transfers.queue(new CareerTransfers.Effect(receipt + ".credits", owner, "CREDITS", "", "", ARCHIVE_PAYMENT));
            transfers.queue(new CareerTransfers.Effect(receipt + ".baird", owner, REPUTATION_EFFECT, People.BAIRD, "", 1));
            transfers.queue(new CareerTransfers.Effect(receipt + ".faction", owner, REPUTATION_EFFECT, Factions.INDEPENDENT, "", 1));
            new ResearchCustody(sector.getPersistentData()).delivered(missionId);
            legacyArchiveCustody(sector).remove(missionId, owner);
        } else if (node == NativeNode.CHALET) {
            transfers.queue(new CareerTransfers.Effect(receipt + ".contact", owner, CONTACT_EFFECT, node.contact, "", 1));
        } else if (!node.actorFlag.isEmpty()) {
            transfers.queue(new CareerTransfers.Effect(receipt + ".met", owner, MEMORY_EFFECT, node.actorFlag, "", 1));
        }
        if (node == NativeNode.HARDWARE) {
            transfers.queue(new CareerTransfers.Effect(receipt + ".story", owner, "STORY", "", "", 1));
        }
        return true;
    }

    static boolean canAct(SectorAPI sector, GAKallichore mission, CampaignFleetAPI actor,
                          Predicate<String> docked, String action) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || memory.get(REF) != mission || mission.isEnding() || mission.isEnded()) return false;
        Object stage = mission.getCurrentStage();
        if (ARROYO.equals(action) && stage == Stage.TALK_TO_ARROYO) {
            return arroyoContact(actor, mission) != null && docked.test(MARKET);
        }
        if (INSTALL.equals(action) && stage == Stage.INSTALL_HACK) {
            var relay = sector.getEntityById(RELAY);
            var data = mission.getData(stage);
            return relay != null && relay.isAlive() && relay.getMemoryWithoutUpdate() != null
                    && relay.getMemoryWithoutUpdate().getBoolean("$gaKA_installHack")
                    && data != null && data.important.stream().anyMatch(marker -> marker.entity == relay
                    && "$gaKA_installHack".equals(marker.flag))
                    && NativeCareerMissions.near(actor, relay) && !detected(actor);
        }
        return false;
    }

    private static PersonAPI arroyoContact(CampaignFleetAPI actor, GAKallichore mission) {
        var data = mission.getData(Stage.TALK_TO_ARROYO);
        if (data == null) return null;
        for (var marker : data.important) {
            var person = marker.person;
            if (!"$gaKA_contact".equals(marker.flag) || person == null || !People.ARROYO.equals(person.getId())
                    || person.getMemoryWithoutUpdate() == null
                    || !person.getMemoryWithoutUpdate().getBoolean("$gaKA_contact")) continue;
            var market = person.getMarket();
            if (market == null || !MARKET.equals(market.getId()) || market.getCommDirectory() == null) continue;
            var contact = market.getCommDirectory().getEntryForPerson(person);
            if (contact != null && !contact.isHidden() && NativeCareerMissions.near(actor, market.getPrimaryEntity()))
                return person;
        }
        return null;
    }

    static boolean detected(CampaignFleetAPI actor) {
        if (actor == null || actor.getContainingLocation() == null || actor.getLocation() == null) return true;
        for (var fleet : actor.getContainingLocation().getFleets()) {
            if (fleet == null || fleet == actor || !fleet.isAlive() || fleet.isStationMode() || fleet.getBattle() != null
                    || fleet.getFaction() == null || fleet.getFaction().isPlayerFaction() || fleet.getLocation() == null) continue;
            var memory = fleet.getMemoryWithoutUpdate();
            if (memory != null && memory.contains(CoopMirrorTags.PLAYER_MIRROR_TAG)) continue;
            float dx = fleet.getLocation().x - actor.getLocation().x;
            float dy = fleet.getLocation().y - actor.getLocation().y;
            if (dx * dx + dy * dy > 1_000_000f) continue;
            // Match RC8 IsSeenByAnyFleet. Nearby tracked contacts also prevent covert installation.
            if (actor.getVisibilityLevelTo(fleet) != VisibilityLevel.NONE || memory != null
                    && (memory.contains(MemFlags.MEMORY_KEY_SAW_PLAYER_WITH_TRANSPONDER_OFF)
                    || memory.contains(MemFlags.MEMORY_KEY_PURSUE_PLAYER))) return true;
        }
        return false;
    }

    static boolean act(SectorAPI sector, GAKallichore mission, CampaignFleetAPI actor,
                       Predicate<String> docked, String action) {
        if (!canAct(sector, mission, actor, docked, action)) return false;
        var memory = sector.getMemoryWithoutUpdate();
        if (ARROYO.equals(action)) {
            var person = arroyoContact(actor, mission);
            if (person == null) return false;
            person.getMemoryWithoutUpdate().set("$toldToVisitChalet", true);
            memory.set("$metArroyo", true);
            memory.set("$gaKA_visitArroyo", true);
        } else {
            memory.set("$gaKA_retrieveArchive", true);
        }
        mission.checkStageChangesAndTriggers(null, null);
        return mission.getCurrentStage() == (ARROYO.equals(action) ? Stage.VISIT_ARROYO : Stage.RETRIEVE_ARCHIVE);
    }

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Token> params,
                           Map<String, MemoryAPI> memoryMap) {
        var sector = Global.getSector();
        if (sector == null || sector.getMemoryWithoutUpdate() == null) return false;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
        if (!(memory.get(REF) instanceof GAKallichore mission)) return false;
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        if (ruleId != null && ruleId.startsWith("coopKallichoreDelivery")) {
            if (id == null) return false;
            if (pending(sector).containsKey(NativeNode.DELIVER.journalId(id))) return true;
            if (memory.getBoolean(PASSENGER_ARRIVED)) return false;
            return !archiveCarrier(sector, id).isEmpty() || mission.getCurrentStage() == Stage.RETURN_TO_ACADEMY
                    && CoopKallichorePatrol.boundRunner(mission) != null;
        }
        var data = sector.getPersistentData();
        if (id == null || !(data.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID) instanceof String local)
                || !(data.get(NativeCareerMissions.OWNERS) instanceof Map<?, ?> owners)) return false;
        return owners.get(id) instanceof String owner && !owner.equals(local);
    }
}
