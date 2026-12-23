package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import coop.net.CoopJson;
import coop.rewards.CoopSharedRewardService;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static coop.compat.CoopNexCommandLedger.json;

/** Applies the two Macario reports to the original mission and keeps the traveller's rule awards recoverable. */
final class UsurpersFieldReport {
    static final String FINAL_HULL = "VISIT.sdtu.DELIVER_NEWS.EXECUTOR";
    static final String EXECUTOR_CLAIM = "USURPERS_EXECUTOR_CLAIM";
    static final String EXECUTOR_ETHOS = "USURPERS_EXECUTOR_ETHOS";
    private static final String EXECUTOR_VARIANT = "executor_Hull";
    private static final VarHandle XP=field("xpRewardHigh",int.class);
    private static final VarHandle PORT=field("sindria",MarketAPI.class);
    private static final VarHandle DEBRIS=field("debris",SectorEntityToken.class);
    private static final VarHandle VOLTURN=field("volturn",MarketAPI.class);
    private static final VarHandle MACARIO=field("macario",PersonAPI.class);
    private static VarHandle field(String name,Class<?> type){
        try{return MethodHandles.privateLookupIn(TheUsurpers.class,MethodHandles.lookup()).findVarHandle(TheUsurpers.class,name,type);}
        catch(ReflectiveOperationException changed){return null;}
    }
    static boolean available(TheUsurpers mission){
        if (mission.getCurrentStage() == TheUsurpers.Stage.MEET_RAM) return macarioContact(mission) != null;
        if(mission.getCurrentStage()==TheUsurpers.Stage.DELIVER_NEWS)return XP!=null && (int)XP.get(mission)>0;
        if(mission.getCurrentStage()!=TheUsurpers.Stage.AGAIN_WTH_MACARIO)return true;
        var port=PORT==null?null:(MarketAPI)PORT.get(mission);
        var system=port==null?null:port.getStarSystem();
        return DEBRIS!=null && system!=null && system.getJumpPoints()!=null && !system.getJumpPoints().isEmpty();
    }

    private static CommDirectoryEntryAPI macarioContact(TheUsurpers mission) {
        var person = MACARIO == null ? null : (PersonAPI) MACARIO.get(mission);
        var port = PORT == null ? null : (MarketAPI) PORT.get(mission);
        return person != null && People.MACARIO.equals(person.getId()) && port != null && person.getMarket() == port
                && port.isInEconomy() && Factions.DIKTAT.equals(port.getFactionId()) && port.getCommDirectory() != null
                ? port.getCommDirectory().getEntryForPerson(person) : null;
    }

    static boolean stockReportOption(String option) {
        return option != null && ("sdtu_ramPrepareHub".equals(option) || "sdtu_ramSafehouse0".equals(option)
                || "sdtu_macIntroForMe".equals(option) || "sdtu_safehouseWrap3".equals(option)
                || option.startsWith("sdtu_newsEnd") || option.startsWith("sdtu_returnNewsEnd"));
    }

    static SectorEntityToken debris(TheUsurpers mission) {
        return DEBRIS == null ? null : (SectorEntityToken) DEBRIS.get(mission);
    }

    /** Called only for the task's live owner after validating the original debris position. */
    static boolean readDebris(SectorAPI sector, TheUsurpers mission, String actor, CampaignFleetAPI traveller) {
        var site = debris(mission);
        var memory = sector.getMemoryWithoutUpdate();
        if (site == null || site.getMemoryWithoutUpdate() == null || memory.get("$sdtu_ref") != mission
                || mission.getCurrentStage() != TheUsurpers.Stage.EMERGENCY_INTERCEPT
                || !site.getMemoryWithoutUpdate().getBoolean("$sdtuAgentDebris")
                || !NativeCareerMissions.near(traveller, site)) return false;
        invoke(mission,"makeDerbisUnimportant");
        memory.set("$sdtu_deliverNews",true);
        mission.checkStageChangesAndTriggers(null,null);
        if (mission.getCurrentStage() != TheUsurpers.Stage.DELIVER_NEWS) return false;
        memory.unset("$sdtu_emergencyIntercept");
        var mercenary = UsurpersIntervention.mercenary(mission);
        if (!"hegemony".equals(PersonalCommissions.forPlayer(sector, actor)) && mercenary != null
                && !UsurpersIntervention.negotiatedPassage(mercenary, actor)) {
            invoke(mission,"makeMercHostile");
            CoopMissionPursuit.bind(mercenary, actor, 15f);
        }
        return true;
    }

    static boolean onPatrolDefeat(SectorAPI sector, TheUsurpers mission, String actor) {
        if (actor == null || mission.getCurrentStage() != TheUsurpers.Stage.INTERCEPT_FLEET) return false;
        var memory = sector.getMemoryWithoutUpdate();
        if (memory.get("$sdtu_ref") != mission || !(memory.get("$sdtu_traitorPatrol") instanceof CampaignFleetAPI patrol)
                || patrol.getId() == null || patrol.getMemoryWithoutUpdate().get("$sdtu_ref") != mission
                || VOLTURN == null || VOLTURN.get(mission) == null) return false;
        var save = sector.getPersistentData();
        for (var casualties : CoopEncounterRounds.casualtiesForTarget(save, patrol.getId())) {
            if (!casualties.returnSettled() || !CoopEncounterRounds.returnedVictorious(save, casualties.round())) continue;
            var round = CoopEncounterRounds.get(save, casualties.round());
            if (round == null || !actor.equals(round.initiator()) || !round.players().contains(actor)) continue;
            String id = NativeCareerMissions.savedIdentity(sector, mission);
            if (id == null) return false;
            var marker = CareerBoard.hash(id) + ".sdtu.gun";
            // The stock defeat conversation requires actual opposing casualties. Its personal award goes to the initiator.
            CareerTransfers.queue(save,new CareerTransfers.Effect(marker,actor,"WEAPON","gigacannon","",1));
            memory.set("$sdtu_foughtDiktatPatrol",true);
            memory.set("$sdtu_traitorPatrolSavedOfficer",true);
            patrol.getMemoryWithoutUpdate().unset("$sdtu_interceptFleet");
            com.fs.starfarer.api.util.Misc.makeUnimportant(patrol,"$sdtu_ref");
            memory.set("$sdtu_meetHyder",true);
            mission.checkStageChangesAndTriggers(null,null);
            if (mission.getCurrentStage() == TheUsurpers.Stage.MEET_HYDER) invoke(mission,"tryMakeHyderImportant");
            return mission.getCurrentStage() == TheUsurpers.Stage.MEET_HYDER;
        }
        return false;
    }

    static boolean invoke(TheUsurpers mission,String action) {
        return mission.callEvent("coop-usurpers-field",null,List.of(new Token(action,TokenType.LITERAL)),Map.of());
    }
    private static Map<String,String> reports(SectorAPI sector){
        return CareerBoard.table(sector.getPersistentData(),"usurpersFieldReports");
    }

    static boolean pending(SectorAPI sector, String id) { return reports(sector).containsKey(id); }
    static boolean executorAvailable() {
        var settings = Global.getSettings();
        return settings != null && Global.getFactory() != null && settings.getVariant(EXECUTOR_VARIANT) != null;
    }

    static boolean submit(SectorAPI sector,TheUsurpers mission,String actor,boolean requestHull) {
        var id=NativeCareerMissions.savedIdentity(sector,mission);
        if(id==null || !available(mission))return false;
        var reports=reports(sector);
        if (reports.containsKey(id)) return false;
        if (mission.getCurrentStage() == TheUsurpers.Stage.MEET_RAM) {
            if (requestHull) return false;
            reports.putIfAbsent(id, json(Map.of("actor", actor, "safehouse", 1)));
            advance(sector, Map.of(id, mission));
            return !reports.containsKey(id);
        }
        boolean last=mission.getCurrentStage()==TheUsurpers.Stage.DELIVER_NEWS;
        if(!last && mission.getCurrentStage()!=TheUsurpers.Stage.AGAIN_WTH_MACARIO)return false;
        if (requestHull && (!last || !executorAvailable())) return false;
        var receipt = new LinkedHashMap<String, Object>(Map.of("actor", actor, "last", last ? 1 : 0, "xp", last ? (int) XP.get(mission) : 0));
        if (last) receipt.put("payment", 150_000);
        if (requestHull) {
            var variant = Global.getSettings().getVariant(EXECUTOR_VARIANT).clone();
            var member = Global.getFactory().createFleetMember(FleetMemberType.SHIP, variant);
            if (member == null || member.getId() == null || member.getId().isBlank() || member.getHullSpec() == null
                    || !"executor".equals(member.getHullSpec().getHullId())) return false;
            receipt.put("hull", List.of(member.getId(), CoopSharedRewardService.encodeCareerShip(member)));
        }
        reports.put(id, json(receipt));
        advance(sector,Map.of(id,mission));
        return !reports.containsKey(id);
    }
    static void advance(SectorAPI sector,Map<String,IntelInfoPlugin> references){
        var reports=reports(sector);
        for(var id:List.copyOf(reports.keySet())){
            if(!(references.get(id) instanceof TheUsurpers mission))continue;
            var receipt=CoopJson.parseObject(reports.get(id));
            if (Long.valueOf(1).equals(receipt.get("safehouse"))) {
                if (finishSafehouse(sector, id, mission, (String) receipt.get("actor"))) reports.remove(id);
                continue;
            }
            boolean last=Long.valueOf(1).equals(receipt.get("last"));
            var global=sector.getMemoryWithoutUpdate();
            var from=last?TheUsurpers.Stage.DELIVER_NEWS:TheUsurpers.Stage.AGAIN_WTH_MACARIO;
            var to=last?TheUsurpers.Stage.COMPLETED:TheUsurpers.Stage.EMERGENCY_INTERCEPT;
            if(mission.getCurrentStage()==from && global.get("$sdtu_ref")==mission){
                global.set(last?"$sdtu_completed":"$sdtu_emergencyIntercept",true);
                mission.checkStageChangesAndTriggers(null,null);
            }
            if(mission.getCurrentStage()!=to)continue;
            if(last){
                if(mission.getResult()==null || !mission.getResult().success)continue;
                String actor=(String)receipt.get("actor"), key=CareerBoard.hash(id)+".sdtu.";
                CareerTransfers.queue(sector.getPersistentData(),new CareerTransfers.Effect(key+"xp",actor,"XP","","",((Number)receipt.get("xp")).intValue()));
                CareerTransfers.queue(sector.getPersistentData(),new CareerTransfers.Effect(key+"story",actor,"STORY","","",1));
                if (receipt.get("payment") instanceof Number payment && payment.intValue() == 150_000)
                    CareerTransfers.queue(sector.getPersistentData(), new CareerTransfers.Effect(key + "payment", actor, "CREDITS", "", "", 150_000));
                if (receipt.get("hull") instanceof List<?> hull && hull.size() == 2) {
                    String member = (String) hull.get(0);
                    CareerTransfers.queue(sector.getPersistentData(), new CareerTransfers.Effect(key + "executor", actor, "SHIP", member, (String) hull.get(1), 1));
                    CareerTransfers.queue(sector.getPersistentData(), new CareerTransfers.Effect(key + "executorFlag", actor, EXECUTOR_CLAIM, member, "", 1));
                    CareerTransfers.queue(sector.getPersistentData(), new CareerTransfers.Effect(key + "mercenary", actor, EXECUTOR_ETHOS, "$ethosMercenary", "", 1));
                }
            }else{
                global.unset("$sdtu_reportToMacario2");
                if(DEBRIS==null)continue;
                if(DEBRIS.get(mission)==null){
                    // Never run spawnDebris a second time after it has assigned its native debris reference.
                    if(!mission.callEvent("sdtuPostCadenEnd",null,List.of(new Token("spawnDebris",TokenType.LITERAL)),Map.of()))continue;
                }
                var field=(SectorEntityToken)DEBRIS.get(mission);
                if(field==null || !field.getMemoryWithoutUpdate().getBoolean("$sdtuAgentDebris"))continue;
            }
            reports.remove(id);
        }
    }

    private static boolean finishSafehouse(SectorAPI sector, String id, TheUsurpers mission, String actor) {
        var flags = sector.getMemoryWithoutUpdate();
        if (flags.get("$sdtu_ref") != mission) return false;
        var macario = macarioContact(mission);
        if (macario == null) return false;
        if (mission.getCurrentStage() == TheUsurpers.Stage.MEET_RAM) {
            macario.setHidden(false);
            flags.set("$sdtu_interceptFleet", true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        if (!(mission.getCurrentStage() instanceof TheUsurpers.Stage reached) || reached.ordinal() < TheUsurpers.Stage.INTERCEPT_FLEET.ordinal()
                || !(flags.get("$sdtu_traitorPatrol") instanceof CampaignFleetAPI patrol) || patrol.getMemoryWithoutUpdate() == null
                || patrol.getMemoryWithoutUpdate().get("$sdtu_ref") != mission) return false;
        String key = CareerBoard.hash(id) + ".sdtu.safehouse.";
        CareerTransfers.queue(sector.getPersistentData(), new CareerTransfers.Effect(key + "credits", actor, "CREDITS", "", "", 40_000));
        CareerTransfers.queue(sector.getPersistentData(), new CareerTransfers.Effect(key + "weapons", actor, "WEAPON", "kineticblaster", "", 3));
        return true;
    }

    static String rememberExecutor(CareerTransfers.Effect effect, CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet || sector.getPlayerMemoryWithoutUpdate() == null)
            return "WAIT";
        var memory = sector.getPlayerMemoryWithoutUpdate();
        if (memory.getBoolean("$sdtu_gotExecutorFromMacario")) return "APPLIED";
        if (fleet.getFleetData() == null || fleet.getFleetData().getMembersListCopy().stream().noneMatch(member ->
                effect.item().equals(member.getId()) && member.getHullSpec() != null && "executor".equals(member.getHullSpec().getHullId())))
            return "WAIT";
        memory.set("$sdtu_gotExecutorFromMacario", true);
        return memory.getBoolean("$sdtu_gotExecutorFromMacario") ? "APPLIED" : "WAIT";
    }
}
