package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers.Stage;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopMirrorTags;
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

record UsurpersIntervention(SectorAPI sector, BiPredicate<String, String> dock, CareerTransfers transfers) {
    static final String PREFIX = "VISIT.FIELD.SDTU_";
    static final String REF = "$sdtu_ref";
    static final String MUTINY = "sdtu_patrolConvinceMutiny";
    static final String ESCAPE = "sdtu_patrolForAPrice";
    static final String TRICK = "sdtu_umbraTrickVIP";
    static final String IMOINU = "USURPERS_IMOINU_ASSENT";
    private static final VarHandle UMBRA = field("umbra", MarketAPI.class);
    private static final VarHandle SECOND = field("patrolSecond", PersonAPI.class);
    private static final String HANDLED = "$coopSdtuMercNegotiated";
    private static final String DISPOSITION = "$coopSdtuMercDisposition";
    private static final String RECORDED = "$coopSdtuFieldOperation";

    private enum Plan {
        RAID("部署陆战队，从乌姆布拉接出特工", ""),
        TRICK("用 1 故事点向乌姆布拉官员承诺人情，和平接出特工", UsurpersIntervention.TRICK),
        COOPERATE("与伊莫伊努通话，说明真相并承诺保护特工（需本人协助过抵抗组织）", ""),
        COOPERATE_LIE("与伊莫伊努通话，谎称保证特工安全（需本人协助过抵抗组织）", ""),
        MUTINY("出示通缉令，用 1 故事点说服巡逻舰交出舰长", UsurpersIntervention.MUTINY),
        ESCAPE("出示通缉令，用 1 故事点让舰长支付 10,000 信用点并离舰", UsurpersIntervention.ESCAPE),
        FORCE("坚持调查残骸，要求佣兵离开", ""),
        DEPART("表示离开，说服佣兵暂时解除敌对", ""),
        HEGEMONY("出示本人的霸主任命，问出幕后雇主并要求撤离", "");
        final String label, story;
        Plan(String label, String story) { this.label = label; this.story = story; }
        CareerBoard.Choice choice() { return new CareerBoard.Choice(PREFIX + name(), label); }
        boolean imoinu() {return this==COOPERATE || this==COOPERATE_LIE;}
        boolean extraction() {return this==RAID || this==TRICK || imoinu();}
    }

    private record Operation(String actor, Plan plan, String site, String token) {
        CareerTransfers.Effect effect() {
            if (plan.imoinu()) return new CareerTransfers.Effect("usurpers."+token+".imoinu",actor,IMOINU,plan.name(),site,1);
            return plan == Plan.RAID
                    ? new CareerTransfers.Effect("academy.raid." + token, actor, AcademyContactRaid.KIND,
                            AcademyContactRaid.UMBRA_AGENT.name(), site, 1)
                    : new CareerTransfers.Effect("usurpers." + token + ".story", actor, NativeStoryPointReceipt.KIND,
                            plan.story, site, -1);
        }
        String wire() { return json(List.of(actor, plan.name(), site, token)); }
        static Operation read(String raw) {
            var list = (List<?>) CoopJson.parse(raw);
            return new Operation((String) list.get(0), Plan.valueOf((String) list.get(1)), (String) list.get(2), (String) list.get(3));
        }
    }

    private static VarHandle field(String name, Class<?> type) {
        try { return MethodHandles.privateLookupIn(TheUsurpers.class, MethodHandles.lookup()).findVarHandle(TheUsurpers.class, name, type); }
        catch (ReflectiveOperationException unavailable) { return null; }
    }
    private Map<String, String> orders() { return CareerBoard.table(sector.getPersistentData(), "usurpersInterventions"); }
    boolean pending(String id) { return orders().containsKey(id); }
    static boolean stock(String option) {
        return option != null && (option.startsWith("sdtu_umbraTrickVIP") || option.startsWith("sdtu_umbraImoinuAgent")
                || option.startsWith("sdtu_patrolForAPrice") || option.startsWith("sdtu_patrolConvinceMutiny")
                || Set.of("sdtu_cadenAgentTransfer","sdtu_cadenAgentMacarioLieB","sdtu_cadenTooFar","sdtu_cadenTalkEnd",
                        "sdtu_mercUseForce", "sdtu_mercReact1onMyWay", "sdtu_mercHegReact1onMyWay",
                        "sdtu_mercGotDebrisHeg2", "sdtu_mercGotDebrisHeg2a").contains(option));
    }

    private boolean current(TheUsurpers mission) {
        return sector.getMemoryWithoutUpdate().get(REF) == mission && !mission.isEnded() && !mission.isEnding();
    }
    private MarketAPI umbra(TheUsurpers mission) {
        var port = UMBRA == null ? null : (MarketAPI) UMBRA.get(mission);
        return port != null && AcademyContactRaid.UMBRA_AGENT.validTarget(sector, port.getPrimaryEntity()) ? port : null;
    }
    private CampaignFleetAPI patrol(TheUsurpers mission) {
        var stored = sector.getMemoryWithoutUpdate().get("$sdtu_traitorPatrol");
        return stored instanceof CampaignFleetAPI fleet && fleet.getMemoryWithoutUpdate().get(REF) == mission
                && fleet.getMemoryWithoutUpdate().getBoolean("$sdtu_interceptFleet") && fleet.getAI() != null
                && SECOND != null && SECOND.get(mission) != null ? fleet : null;
    }
    static CampaignFleetAPI mercenary(TheUsurpers mission) {
        var debris = UsurpersFieldReport.debris(mission);
        if (debris == null || debris.getContainingLocation() == null || !debris.getMemoryWithoutUpdate().getBoolean("$sdtuAgentDebris")) return null;
        var fleets = debris.getContainingLocation().getFleets();
        if (fleets == null) return null;
        var nearby = fleets.stream().filter(fleet -> fleet != null && fleet.isAlive()
                && !fleet.isDespawning() && fleet.getMemoryWithoutUpdate() != null && fleet.getMemoryWithoutUpdate().getBoolean("$sdtu_merc")
                && fleet.getFaction() != null && Factions.INDEPENDENT.equals(fleet.getFaction().getId())).toList();
        return nearby.size() == 1 ? nearby.get(0) : null;
    }
    static boolean negotiatedPassage(CampaignFleetAPI fleet, String actor) {
        var memory = fleet.getMemoryWithoutUpdate();
        return actor.equals(memory.getString(HANDLED)) && !Plan.DEPART.name().equals(memory.getString(DISPOSITION));
    }
    private static boolean ready(CampaignFleetAPI fleet) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isInHyperspaceTransition() && fleet.getBattle() == null;
    }
    private static boolean reachable(CampaignFleetAPI actor, CampaignFleetAPI target) {
        return ready(actor) && ready(target) && NativeCareerMissions.near(actor, target)
                && target.getVisibilityLevelTo(actor) != null
                && target.getVisibilityLevelTo(actor) != com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel.NONE;
    }
    private static boolean acceptsBluff(MarketAPI port) {
        return !port.getMemoryWithoutUpdate().getBoolean("$imoinuDidWarn") && port.getPeopleCopy().stream().anyMatch(person ->
                person.getFaction() != null && Factions.PIRATES.equals(person.getFaction().getId())
                && person.getPostId() != null
                && Set.of("administrator", "supplyOfficer", "portmaster", "baseCommander").contains(person.getPostId())
                && !"imoinu_kato".equals(person.getId()) && !person.getMemoryWithoutUpdate().getBoolean("$liedAboutSDTUagent")
                && port.getCommDirectory() != null && port.getCommDirectory().getEntryForPerson(person) != null
                && !port.getCommDirectory().getEntryForPerson(person).isHidden());
    }

    private static PersonAPI imoinu(MarketAPI port) {
        if (port==null || port.getCommDirectory()==null || port.getMemoryWithoutUpdate()==null) return null;
        var memory=port.getMemoryWithoutUpdate();
        if (memory.getBoolean("$imoinuDidWarn") && !memory.getBoolean("$imoinuWillWarn")) return null;
        for (var person:port.getPeopleCopy()) {
            if (person==null || !"imoinu_kato".equals(person.getId()) || !"supplyOfficer".equals(person.getPostId())
                    || person.getFaction()==null || !Factions.PIRATES.equals(person.getFaction().getId())
                    || person.getMemoryWithoutUpdate().getBoolean("$liedAboutSDTUagent")) continue;
            var entry=port.getCommDirectory().getEntryForPerson(person);
            if (entry!=null && !entry.isHidden() && entry.getEntryData()==person) return person;
        }
        return null;
    }

    private List<Plan> plans(TheUsurpers mission, String actor, CampaignFleetAPI fleet) {
        if (!current(mission) || !ready(fleet)) return List.of();
        var stage = mission.getCurrentStage();
        if (stage == Stage.INTERCEPT_FLEET && reachable(fleet, patrol(mission))) return List.of(Plan.MUTINY, Plan.ESCAPE);
        if (stage == Stage.EXTRACT_AGENT) {
            var port = umbra(mission);
            if (port != null && dock.test(actor, port.getId()) && NativeCareerMissions.near(fleet, port.getPrimaryEntity())) {
                var result=new ArrayList<>(List.of(Plan.RAID));
                if (acceptsBluff(port)) result.add(Plan.TRICK);
                if (imoinu(port)!=null && !Factions.DIKTAT.equals(PersonalCommissions.forPlayer(sector,actor))) {
                    result.add(Plan.COOPERATE);
                    result.add(Plan.COOPERATE_LIE);
                }
                return result;
            }
        } else if (stage == Stage.EMERGENCY_INTERCEPT || stage == Stage.DELIVER_NEWS) {
            var merc = mercenary(mission);
            if (!reachable(fleet, merc) || actor.equals(merc.getMemoryWithoutUpdate().getString(HANDLED))) return List.of();
            if (Factions.HEGEMONY.equals(PersonalCommissions.forPlayer(sector, actor))) return List.of(Plan.HEGEMONY);
            if (stage == Stage.EMERGENCY_INTERCEPT) {
                var result = new ArrayList<>(List.of(Plan.DEPART));
                var ai = merc.getAI();
                if (ai != null) {
                    var response = ai.pickEncounterOption(null, fleet, true);
                    if (response == CampaignFleetAIAPI.EncounterOption.DISENGAGE
                            || response == CampaignFleetAIAPI.EncounterOption.HOLD_VS_STRONGER) result.add(Plan.FORCE);
                }
                return result;
            }
        }
        return List.of();
    }

    List<CareerBoard.Choice> choices(TheUsurpers mission, String actor, CampaignFleetAPI fleet) {
        var id = NativeCareerMissions.savedIdentity(sector, mission);
        return id == null || pending(id) ? List.of() : plans(mission, actor, fleet).stream().map(Plan::choice).toList();
    }
    boolean choose(TheUsurpers mission, String actor, CampaignFleetAPI fleet, String action) {
        var id = NativeCareerMissions.savedIdentity(sector, mission);
        if (id == null || pending(id)) return false;
        var plan = plans(mission, actor, fleet).stream().filter(p -> p.choice().id().equals(action)).findFirst().orElse(null);
        if (plan == null) return false;
        if (plan == Plan.DEPART || plan == Plan.FORCE || plan == Plan.HEGEMONY) {
            var merc = mercenary(mission);
            if (plan == Plan.HEGEMONY) sector.getMemoryWithoutUpdate().set("$sdtuHintedRaoInvolvement", true);
            merc.getMemoryWithoutUpdate().set(HANDLED, actor);
            merc.getMemoryWithoutUpdate().set(DISPOSITION, plan.name());
            merc.getMemoryWithoutUpdate().set("$ignorePlayerCommRequests", true, 5);
            Misc.clearFlag(merc.getMemoryWithoutUpdate(), MemFlags.MEMORY_KEY_MAKE_HOSTILE);
            Misc.setFlagWithReason(merc.getMemoryWithoutUpdate(), MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE, "sdtu", true, -1);
            if (merc.getAI() instanceof ModularFleetAIAPI ai) ai.getTacticalModule().forceTargetReEval();
            if (plan != Plan.DEPART) {
                merc.removeScriptsOfClass(CoopMissionPursuit.class);
                Misc.giveStandardReturnToSourceAssignments(merc, true);
            }
            return true;
        }
        var target = plan.extraction() ? umbra(mission).getPrimaryEntity() : patrol(mission);
        if (target.getId() == null) return false;
        var operation = new Operation(actor, plan, target.getId(), UUID.randomUUID().toString());
        orders().put(id, operation.wire());
        transfers.queue(operation.effect());
        return true;
    }

    void advance(Map<String, IntelInfoPlugin> references, Map<String, String> owners) {
        for (var entry : List.copyOf(orders().entrySet())) {
            var row = Operation.read(entry.getValue());
            var effect = row.effect();
            var token = references.get(entry.getKey());
            var mission = token instanceof TheUsurpers original ? original : null;
            boolean extraction = row.plan().extraction();
            var port = mission != null && extraction ? umbra(mission) : null;
            var site = mission == null ? null : extraction ? port == null ? null : port.getPrimaryEntity() : patrol(mission);
            var memory = sector.getMemoryWithoutUpdate();
            boolean owned = mission != null && current(mission) && row.actor().equals(owners.get(entry.getKey()));
            if (owned && row.token().equals(memory.getString(RECORDED))) {
                finish(entry.getKey(), row, mission, extraction);
                continue;
            }
            boolean valid = owned
                    && mission.getCurrentStage() == (extraction ? Stage.EXTRACT_AGENT : Stage.INTERCEPT_FLEET)
                    && site != null && row.site().equals(site.getId())
                    && (!row.plan().imoinu() || imoinu(port)!=null);
            String payment = transfers.status(effect.id());
            if ("REFUSED".equals(payment)) { orders().remove(entry.getKey()); continue; }
            if (!valid) {
                if (row.plan().imoinu()) {orders().remove(entry.getKey());continue;}
                var reverse = row.plan() == Plan.RAID ? AcademyContactRaid.revocation(effect)
                        : "APPLIED".equals(payment) ? NativeStoryPointReceipt.refund(effect) : null;
                if (reverse != null) transfers.queue(reverse);
                if (reverse != null && "APPLIED".equals(transfers.status(reverse.id()))) orders().remove(entry.getKey());
                continue;
            }
            if (!"APPLIED".equals(payment)) continue;
            if (extraction) {
                if (row.plan() == Plan.RAID) memory.set("$sdtu_didUmbraRaid", true);
                else if (row.plan() == Plan.TRICK) {
                    memory.set("$toldARCplayerHatesSD", true);
                    memory.set("$sdtu_oweARCfavor", true);
                    memory.set("$sdtu_usedTrickToExtractAgent", true);
                } else {
                    boolean honest=row.plan()==Plan.COOPERATE;
                    memory.set("$sdtu_umbraAgentCoop",honest);
                    memory.set("$sdtu_umbraAgentCoopButLied",!honest);
                }
                memory.unset("$sdtu_extractAgent");
                memory.set("$sdtu_meetCaden", true);
            } else {
                var fleet = (CampaignFleetAPI) site;
                if (!ready(fleet)) continue;
                fleet.setCommander((PersonAPI) SECOND.get(mission));
                fleet.getAI().addAssignmentAtStart(FleetAssignment.STANDING_DOWN, fleet, .75f, null);
                fleet.getMemoryWithoutUpdate().unset("$sdtu_interceptFleet");
                Misc.makeUnimportant(fleet, REF);
                if (row.plan() == Plan.MUTINY) memory.set("$sdtu_gotPatrolCrewToMutiny", true);
                else {
                    memory.set("$sdtu_promisedToHelpPatrolLeader", true);
                    fleet.getMemoryWithoutUpdate().set("$ignorePlayerCommRequests", true);
                    Misc.setFlagWithReason(fleet.getMemoryWithoutUpdate(), MemFlags.MEMORY_KEY_MAKE_HOSTILE, "sdtu", true, -1);
                    Misc.setFlagWithReason(fleet.getMemoryWithoutUpdate(), MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE, "sdtu", true, -1);
                }
                memory.set("$sdtu_meetHyder", true);
            }
            memory.set(RECORDED, row.token());
            finish(entry.getKey(), row, mission, extraction);
        }
    }

    private void finish(String id, Operation row, TheUsurpers mission, boolean extraction) {
        mission.checkStageChangesAndTriggers(null, null);
        if (mission.getCurrentStage() != (extraction ? Stage.MEET_CADEN : Stage.MEET_HYDER)) return;
        if (row.plan() == Plan.ESCAPE)
            transfers.queue(new CareerTransfers.Effect("usurpers." + row.token() + ".credits", row.actor(), "CREDITS", "", "", 10000));
        UsurpersFieldReport.invoke(mission, extraction ? "tryMakeCadenImportant" : "tryMakeHyderImportant");
        orders().remove(id);
        sector.getMemoryWithoutUpdate().unset(RECORDED);
    }

    static boolean storyOption(String option) { return MUTINY.equals(option) || ESCAPE.equals(option) || TRICK.equals(option); }

    static boolean validImoinu(String id,String plan,String site,int amount) {
        return amount==1 && id.matches("usurpers\\.[a-f0-9-]{36}\\.imoinu")
                && Set.of(Plan.COOPERATE.name(),Plan.COOPERATE_LIE.name()).contains(plan) && !site.isBlank() && site.length()<=160;
    }

    static String assent(CareerTransfers.Effect effect,String hash,CampaignFleetAPI fleet,Map<String,String> receipts) {
        String prior=receipts.get(effect.id());
        if (prior!=null) return hash.equals(prior)?"APPLIED":"REVIEW";
        var sector=Global.getSector();
        if (sector==null || fleet!=sector.getPlayerFleet() || !ready(fleet)) return "WAIT";
        var dock=CoopAcademyVipDelivery.localDock(sector);
        if (dock==null || !"umbra".equals(dock.market()) || sector.getEconomy()==null) return "WAIT";
        var port=sector.getEconomy().getMarket(dock.market());
        var memory=sector.getPlayerMemoryWithoutUpdate();
        var contact=imoinu(port);
        var target=sector.getCampaignUI().getCurrentInteractionDialog().getInteractionTarget();
        if (contact==null || contact!=target.getActivePerson() || !AcademyContactRaid.UMBRA_AGENT.validTarget(sector,target)
                || !effect.payload().equals(target.getId()) || !NativeCareerMissions.near(fleet,target) || memory==null
                || !memory.getBoolean("$helpedUmbraARC") || Factions.DIKTAT.equals(memory.getString("$fcm_faction"))
                || Factions.DIKTAT.equals(PersonalCommissions.forPlayer(sector,effect.player()))) return "REFUSED";
        receipts.put(effect.id(),hash);
        return "APPLIED";
    }

    static boolean localSite(SectorAPI sector, CampaignFleetAPI actor, String option, String id) {
        if (TRICK.equals(option)) {
            var position = CoopAcademyVipDelivery.localDock(sector);
            var port = position == null ? null : sector.getEconomy().getMarket(position.market());
            return port != null && "umbra".equals(port.getId()) && port.getPrimaryEntity() != null
                    && id.equals(port.getPrimaryEntity().getId()) && acceptsBluff(port);
        }
        if (actor.getContainingLocation() == null) return false;
        return actor.getContainingLocation().getFleets().stream().anyMatch(c -> id.equals(
                c.getMemoryWithoutUpdate().getString(CoopMirrorTags.NPC_MIRROR_TAG)) && reachable(actor, c));
    }
}
