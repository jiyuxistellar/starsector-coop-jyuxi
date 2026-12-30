package coop.career;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GACelestialObject;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAOutpost;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATransverseJump;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMission;

/** The officer's own native offers retain their stock eligibility, generation and cooldown. */
final class AcademyResearchOffers {
    static final String REQUEST = "academy.research.request";
    static final String OFFER = "academy.research.offer.";
    static final String REFRESH = "RESEARCH_OFFERS";
    static final String ACCEPT = "ACCEPT_RESEARCH";

    private record Contact(PersonAPI officer, BaseMissionHub hub) {}
    private final SectorAPI sector;
    private final java.util.function.BiPredicate<String,String> owes;
    private final Map<HubMission, String> identities = new IdentityHashMap<>();

    AcademyResearchOffers(SectorAPI sector) {
        this(sector,(actor,type)->false);
    }
    AcademyResearchOffers(SectorAPI sector,java.util.function.BiPredicate<String,String> owes) {
        this.sector = sector;this.owes=owes;
    }

    List<CareerBoard.Card> cards(String player, CampaignFleetAPI actor) {
        var contact = contact(actor);
        if (contact == null) return List.of();
        var nativeOffers = nativeOffers(contact);
        var offered = available(nativeOffers).stream().filter(m->!owes.test(player,AcademyAdvances.family(m))).toList();
        identities.keySet().retainAll(nativeOffers);
        String market = contact.officer().getMarket().getId();
        if (offered.isEmpty() && canRefresh(contact)) {
            return List.of(CareerBoard.Card.of(REQUEST, 2, "塞贝斯蒂安的研究委托", "查询银河学院当前的原生研究委托",
                    player, market, "可查询", Long.toString(BaseMissionHub.getLastOpenedTimestamp(contact.officer())),
                    List.of(new CareerBoard.Choice(REFRESH, "询问当前委托"))));
        }
        return offered.stream().map(mission -> {
            String title = mission instanceof GATransverseJump ? "营救研究人员"
                    : mission instanceof GADeliverVIP ? "贵宾运输"
                    : mission instanceof GADerelictArtifact ? "废船物件回收"
                    : mission instanceof GACelestialObject ? "运行天体观测仪器"
                    : mission instanceof GAOutpost ? "运送科研队到前哨"
                    : mission instanceof GAProbePackage ? "回收探测器仪器包" : switch(AcademyAdvances.family(mission)) {
                        case "gaBA" -> "购买研究用技术物品"; case "gaRR" -> "赎回研究员"; default -> "取得遗迹数据"; };
            var key = OFFER + identities.computeIfAbsent(mission, unused -> UUID.randomUUID().toString());
            int reward = ((BaseHubMission) mission).getCreditsReward();
            int advance=NativeFieldContracts.advanceAmount(mission);
            return CareerBoard.Card.of(key, 2, title, "原生报酬 " + reward + " 信用点"+(advance>0?" · 本人预支 "+advance+" 信用点":""),
                    "", market, "可接取", mission.getMissionId(),
                    List.of(new CareerBoard.Choice(ACCEPT, "接取这份委托")));
        }).toList();
    }

    boolean refresh(CampaignFleetAPI actor) {
        var contact = contact(actor);
        if (contact == null || !canRefresh(contact)) return false;
        boolean restore = missingTransientListWithinWindow(contact);
        contact.hub().updateOfferedMissions(null, Map.of(MemKeys.LOCAL, Global.getFactory().createMemory()));
        if (contact.hub().getOfferedMissions()==null)
            throw new IllegalStateException("Academy hub did not initialize its native list");
        if (!restore) BaseMissionHub.setDaysSinceLastOpened(contact.officer());
        return true;
    }

    BaseHubMission accept(CareerBoard.Card card, CampaignFleetAPI actor, String player) {
        var contact = contact(actor);
        if (contact == null) return null;
        for (HubMission entry : available(nativeOffers(contact))) {
            String id = identities.get(entry);
            if (id == null || !card.id().equals(OFFER + id) || owes.test(player,AcademyAdvances.family(entry))) continue;
            if (entry instanceof GADeliverVIP vip && CoopKallichorePatrol.mirror(player) == actor) {
                CoopAcademyVipAmbush.prepare(vip, player);
            }
            if (entry instanceof GAProbePackage probe && CoopKallichorePatrol.mirror(player) == actor) {
                CoopAcademyProbePather.bind(probe, player);
            }
            if (entry instanceof CoopAcademyRuinsMission ruins) {
                ruins.bindPirateRange(CoopKallichorePatrol.mirror(player) == actor ? player : null);
            }
            // Native accept updates both timed and recently-accepted cooldown trackers.
            contact.hub().accept(null, Map.of(MemKeys.LOCAL, Global.getFactory().createMemory()), entry.getMissionId());
            var manager = sector.getIntelManager();
            if (!(entry instanceof BaseHubMission mission) || mission.getCurrentStage() == null
                    || nativeOffers(contact).contains(entry) || manager == null
                    || manager.getIntel().stream().noneMatch(intel -> intel == mission)) {
                throw new IllegalStateException("Native Academy research acceptance not confirmed");
            }
            identities.remove(entry);
            return mission;
        }
        return null;
    }

    private Contact contact(CampaignFleetAPI actor) {
        if (actor == null || sector.getImportantPeople() == null || sector.getCharacterData() == null) return null;
        var global = sector.getMemoryWithoutUpdate();
        if (global.getBoolean("$asebSayBairdWantsToTalk") || global.getBoolean("$gaATG_missionCompleted")
                || !sector.getCharacterData().getMemoryWithoutUpdate().getBoolean("$metBaird")) return null;
        var officer = sector.getImportantPeople().getPerson(People.SEBESTYEN);
        if (officer == null || officer.getMarket() == null
                || !NativeCareerMissions.near(actor, officer.getMarket().getPrimaryEntity())) return null;
        var ui = sector.getCampaignUI();
        var interaction = ui == null ? null : ui.getCurrentInteractionDialog();
        var target = interaction == null ? null : interaction.getInteractionTarget();
        if (target != null && (target == officer.getMarket().getPrimaryEntity() || target.getMarket() == officer.getMarket())) return null;
        var directory = officer.getMarket().getCommDirectory();
        var contact = directory == null ? null : directory.getEntryForPerson(officer);
        if (contact == null || contact.isHidden() || !(BaseMissionHub.get(officer) instanceof BaseMissionHub hub)) return null;
        return new Contact(officer, hub);
    }

    // RC8 serializes the opening time, seed and creator timeouts but not
    // BaseMissionHub.offered. A restored null list must be prepared by H once.
    // A real empty list remains subject to the original interval.
    private boolean missingTransientListWithinWindow(Contact contact) {
        if (contact.hub().getOfferedMissions()!=null) return false;
        float days=BaseMissionHub.getDaysSinceLastOpened(contact.officer());
        return days>=0f && days<BaseMissionHub.UPDATE_INTERVAL;
    }

    private boolean canRefresh(Contact contact) {
        if (!nativeOffers(contact).isEmpty()) return false;
        if (missingTransientListWithinWindow(contact)) return true;
        float elapsed = BaseMissionHub.getDaysSinceLastOpened(contact.officer());
        return elapsed < 0f || elapsed >= BaseMissionHub.UPDATE_INTERVAL;
    }

    private List<HubMission> nativeOffers(Contact contact) {
        // RC8 restores the hub with its transient offer list uninitialized until first opened.
        var offers = contact.hub().getOfferedMissions();
        return offers == null ? List.of() : offers;
    }

    private List<HubMission> available(List<HubMission> offers) {
        return offers.stream().filter(Objects::nonNull)
                .filter(mission -> (mission instanceof CoopAcademyRuinsMission || mission instanceof GADeliverVIP
                        || mission instanceof GATransverseJump || mission instanceof GACelestialObject || mission instanceof GAOutpost
                        || mission instanceof GADerelictArtifact artifact
                        && CoopAcademyArtifactPickup.nativeVariant(artifact)!=null
                        || NativeFieldContracts.advanceAmount(mission)>0
                        || mission instanceof GAProbePackage probe && CoopAcademyProbe.supported(probe))
                        && ((BaseHubMission) mission).getCurrentStage() == null)
                .filter(mission -> coop.rewards.CoopMissionPolicy.acceptsSpec(mission.getClass().getName(), mission.getMissionId()))
                .toList();
    }
}
