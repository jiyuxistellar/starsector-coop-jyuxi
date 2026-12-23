package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LostOutpostCrewReturnLuddicFind;
import java.util.*;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import java.util.function.*;

/** Native actions whose rules can be completed at the authenticated traveller's own location. */
record NativeStoryWaypoints(SectorAPI sector, String host, Function<String,CampaignFleetAPI> fleet,
                            BiPredicate<String,String> docked, CareerTransfers transfers, FalseIdolsEngineer engineer) {
    NativeStoryWaypoints(SectorAPI sector,String host,Function<String,CampaignFleetAPI> fleet,
                         BiPredicate<String,String> docked,CareerTransfers transfers) {
        this(sector,host,fleet,docked,transfers,new FalseIdolsEngineer(sector,transfers));
    }
    static final String ETHOS="REMNANT_SCOUT_ETHOS";
    private static final String BRAWL="nex_remBrawl", BETRAY="VISIT.nex_remBrawl.SCOUT.BATTLE_DEFECTED";
    private static final String API="com.fs.starfarer.api.impl.campaign.missions.";
    private static final String ODDITY=API+"academy.GADetectHyperspaceOddity", ARTIFACT=API+"academy.GADerelictArtifact";
    private record Step(String cls,String mission,String from,String marker,String to,String flag,String label) {
        String id(){return "VISIT."+mission+"."+from+"."+to;}
    }
    private static final List<Step> STEPS=List.of(
        new Step(ODDITY,"gaDHO","VISIT_ELEK","$gaDHO_answerInvite","GO_TO_ARRAY","$gaDHO_gotScanPackage","向艾莱克领取原生数据提取设备"),
        new Step(ODDITY,"gaDHO","GO_TO_ARRAY","$gaDHO_object","GO_TO_LOCATION","$gaDHO_gotCoordinates","安装读取设备，取得无名岩坐标"),
        idols("TALK_TO_HORUS","$bffi_talkToHorusAboutMenesParty","ATTEND_A_PARTY","$bffi_gotPartyInvite","正式邀请霍鲁斯出席宴会"),
        idols("TALK_TO_ENGINEER","$bffi_talkToEngineer","TALK_TO_ULMUS_POND","$bffi_talkToUlmusPond","与工程师见面，让同行的博恩纽代为答复"),
        idols("TALK_TO_ULMUS_POND","$bffi_talkToUlmusPond","GO_TO_CHALCEDON","$bffi_followUlmusPond","到庞德原驻地追查去向，给本人设定查尔塞冬航线"),
        rock("GO_TO_LOCATION"),rock("ARRAY_THEN_ABYSS"),rock("ABYSS_NO_ELEK"),
        new Step(ARTIFACT,"gaDA","GO_TO_DERELCIT","$gaDA_entity","GET_IT_FROM_PIRATES","$gaDA_piratesTookIt","调查废船，追踪取走物件的海盗"),
        new Step(ARTIFACT,"gaDA","GO_TO_DERELCIT","$gaDA_entity","GET_IT_FROM_SCAVENGER","$gaDA_scavengerTookIt","调查废船，追踪先行的拾荒者"),
        new Step(API+"askonia.TheUsurpers","sdtu","MEET_RAM","$sdtu_meetRamOnVolturn","INTERCEPT_FLEET","$sdtu_interceptFleet","到原安全屋听取委托，领取报酬并追踪原巡逻舰"),
        new Step(API+"askonia.TheUsurpers","sdtu","AGAIN_WTH_MACARIO","$sdtu_didCadenMeeting","EMERGENCY_INTERCEPT","$sdtu_emergencyIntercept","向马卡里奥二次汇报，追踪原生残骸"),
        new Step(API+"askonia.TheUsurpers","sdtu","DELIVER_NEWS","$sdtu_deliverNews","COMPLETED","$sdtu_completed","向马卡里奥交付最终消息并领取报酬"),
        new Step(API+"askonia.TheUsurpers","sdtu","RETURN_TO_MACARIO","$sdtu_didHyderMeeting","EXTRACT_AGENT","$sdtu_extractAgent","向马卡里奥汇报，接下撤离特工的任务"),
        new Step(API+"luddic.LostOutpostCrewReturnLuddicFind","locrlf","RETURN","$locrlf_return","COMPLETED","$locrlf_completed","向原委托人如实报告，领取本人报酬"),
        new Step(API+"luddic.LostOutpostCrewReturnLuddicFind","locrlf","SEARCH","$locrlf_target","RETURN","$locrlf_foundHeretics","联系原行星上的幸存者，向教会报信"),
        new Step("exerelin.campaign.intel.missions.remnant.RemnantBrawl","nex_remBrawl","SCOUT","$nex_remBrawl_target","BATTLE","","向进攻舰队发送虚假侦察报告")
    );
    private static Step idols(String from,String mark,String to,String flag,String label) {
        return new Step(API+"luddic.BornanewFilesFalseIdols","bffi",from,mark,to,flag,label);
    }
    private static Step rock(String stage){
        return new Step(ODDITY,"gaDHO",stage,null,"INVESTIGATE_SHIP","$gaDHO_foundRock","在无名岩确认异常信号的来源");
    }
    private record Visit(Step step,BaseHubMission mission,SectorEntityToken site){}
    private Visit find(IntelInfoPlugin intel,String owner,String actor,InteractionDialogAPI dialog){
        if(!(intel instanceof BaseHubMission mission) || actor.equals(host) || !actor.equals(owner)
                || intel.isEnded() || intel.isEnding() || mission.getResult()!=null || !(mission.getCurrentStage() instanceof Enum<?> stage))return null;
        var traveller=fleet.apply(actor);
        if(traveller==null || !traveller.isAlive() || traveller.getBattle()!=null)return null;
        var global=sector.getMemoryWithoutUpdate();
        for(var step:STEPS){
            if(!(mission.getClass().getName().equals(step.cls) || BRAWL.equals(step.mission) && "coop.career.CoopRemnantBrawl".equals(mission.getClass().getName())) || !stage.name().equals(step.from)
                    || !step.mission.equals(mission.getMissionId()) || global.get("$"+step.mission+"_ref")!=mission
                    || !step.flag.isEmpty() && global.getBoolean(step.flag))continue;
            boolean engineerVisit="bffi".equals(step.mission) && "TALK_TO_ENGINEER".equals(step.from);
            boolean safehouse = mission instanceof TheUsurpers && stage == TheUsurpers.Stage.MEET_RAM;
            if (engineerVisit && engineer.pending(NativeCareerMissions.savedIdentity(sector,mission))) continue;
            if(mission instanceof GADerelictArtifact artifact){
                var variant=CoopAcademyArtifactPickup.nativeVariant(artifact);
                if(variant==null || !step.to.equals("GET_IT_FROM_"+(variant==GADerelictArtifact.Variation.PIRATES?"PIRATES":
                        variant==GADerelictArtifact.Variation.SCAVENGER?"SCAVENGER":"")))continue;
            }
            if (mission instanceof TheUsurpers usurpers && !UsurpersFieldReport.available(usurpers)) continue;
            if (step.from.equals("SEARCH") && mission instanceof LostOutpostCrewReturnLuddicFind flock) {
                var planet=StrayFlockTransport.settlement(sector,flock);
                if (planet!=null && (planet.getMarket()==null || !planet.getMarket().isPlayerOwned())
                        && NativeCareerMissions.near(traveller,planet)) return new Visit(step,mission,planet);
                continue;
            }
            var data=mission.getData(stage);
            if(data==null || data.important==null)continue;
            for(var mark:data.important){
                if(mark==null || !Objects.equals(step.marker,mark.flag))continue;
                SectorEntityToken site=mark.entity;
                if(step.marker!=null && (mark.memory==null || !mark.memory.getBoolean(step.marker)))continue;
                if(mark.person!=null){
                    var market=mark.person.getMarket();
                    if(market==null || !market.isInEconomy() || !market.getPeopleCopy().contains(mark.person)
                            || !docked.test(actor,market.getId()))continue;
                    site=market.getPrimaryEntity();
                }
                if(mark.market!=null){
                    var m=mark.market;
                    if(!m.isInEconomy() || sector.getEconomy()==null || sector.getEconomy().getMarket(m.getId())!=m || !docked.test(actor,m.getId()))continue;
                    site=m.getPrimaryEntity();
                }
                if(site==null || !site.isAlive() || !NativeCareerMissions.near(traveller,site))continue;
                if(step.marker==null && (!"nameless_rock".equals(site.getId()) || !site.getMemoryWithoutUpdate().getBoolean("$namelessRock")
                        || site.getMarket()==null || !site.getMarket().isPlanetConditionMarketOnly()))continue;
                if(step.mission.equals("nex_remBrawl") && site.getMemoryWithoutUpdate().get("$nex_remBrawl_ref")!=mission)continue;
                if(!engineerVisit && !safehouse && dialog!=null && dialog.getInteractionTarget()!=null && (dialog.getInteractionTarget()==site ||
                        mark.person!=null && dialog.getInteractionTarget().getMarket()==mark.person.getMarket()))continue;
                if ("bffi".equals(step.mission) && !FalseIdolsVisits.available(sector,mission,mark,step.from)) continue;
                return new Visit(step,mission,site);
            }
        }
        return null;
    }
    CareerBoard.Choice choice(IntelInfoPlugin intel,String owner,String actor,InteractionDialogAPI dialog){
        var visit=find(intel,owner,actor,dialog);
        return visit==null?null:new CareerBoard.Choice(visit.step.id(),visit.step.label);
    }
    List<CareerBoard.Choice> choices(IntelInfoPlugin intel,String owner,String actor,InteractionDialogAPI dialog){
        if (intel instanceof BaseHubMission m && actor.equals(owner) && !actor.equals(host)) {
            var independent = new NativeIndependentStory(sector,docked).choices(m,actor,fleet.apply(actor));
            if (m instanceof TheUsurpers usurpers) {
                var decisions = new UsurpersIntervention(sector, docked, transfers).choices(usurpers, actor, fleet.apply(actor));
                if (decisions.isEmpty()) decisions=new UsurpersCadenMeeting(sector,transfers).choices(usurpers,actor,fleet.apply(actor));
                if (decisions.isEmpty()) decisions = new UsurpersHyderMeeting(sector, transfers).choices(usurpers, fleet.apply(actor));
                if (!decisions.isEmpty()) {
                    var all = new ArrayList<>(independent);
                    all.addAll(decisions);
                    return all;
                }
            }
            if (m instanceof BornanewFilesFalseIdols idols) {
                var decisions = new FalseIdolsChoices(sector, docked, transfers).choices(idols, actor, fleet.apply(actor));
                if (!decisions.isEmpty()) return decisions;
                decisions = new FalseIdolsStation(sector, transfers).choices(idols, fleet.apply(actor));
                if (!decisions.isEmpty()) return decisions;
            }
            if (!independent.isEmpty()) return independent;
        }
        var first=choice(intel,owner,actor,dialog);
        if(first==null)return List.of();
        if (intel instanceof TheUsurpers mission && mission.getCurrentStage() == TheUsurpers.Stage.DELIVER_NEWS
                && UsurpersFieldReport.executorAvailable())
            return List.of(first, new CareerBoard.Choice(UsurpersFieldReport.FINAL_HULL, "向马卡里奥索取 Executor 级船体并结案"));
        if (intel instanceof BornanewFilesFalseIdols idols && "VISIT.bffi.TALK_TO_ENGINEER.TALK_TO_ULMUS_POND".equals(first.id())) {
            var results=new ArrayList<CareerBoard.Choice>();
            results.add(first);
            results.addAll(engineer.choices(idols,actor));
            return List.copyOf(results);
        }
        if(first.id().equals("VISIT.locrlf.RETURN.COMPLETED"))
            return List.of(first,new CareerBoard.Choice(StrayFlockReport.LIE,"向原委托人隐瞒真相，领取本人报酬"));
        return first.id().equals("VISIT.nex_remBrawl.SCOUT.BATTLE")?List.of(first,
                new CareerBoard.Choice(BETRAY,"发送真实坐标，背叛余晖联系人")):List.of(first);
    }
    private static Map<String,String> betrayals(SectorAPI s){return CareerBoard.table(s.getPersistentData(),"remnantScoutBetrayals");}
    boolean pending(String id){return new NativeIndependentStory(sector,docked).pending(id)
            || UsurpersFieldReport.pending(sector,id)
            || new UsurpersIntervention(sector, docked, transfers).pending(id)
            || new UsurpersCadenMeeting(sector,transfers).pending(id)
            || new UsurpersHyderMeeting(sector, transfers).pending(id)
            || new FalseIdolsChoices(sector, docked, transfers).pending(id) || new FalseIdolsStation(sector, transfers).pending(id)
            || engineer.pending(id);}
    void reconcile(Map<String,IntelInfoPlugin> references, Map<String,String> owners){
        new NativeIndependentStory(sector,docked).reconcile(references,owners);
        new UsurpersIntervention(sector, docked, transfers).advance(references, owners);
        new UsurpersCadenMeeting(sector,transfers).advance(references,owners);
        new UsurpersHyderMeeting(sector, transfers).advance(references, owners);
        new FalseIdolsChoices(sector, docked, transfers).advance(references, owners);
        new FalseIdolsStation(sector, transfers).advance(references, owners, host);
        engineer.advance(references,owners);
        var active = sector.getMemoryWithoutUpdate();
        if (active != null && active.get(FalseIdolsChoices.REF) instanceof BornanewFilesFalseIdols idols) {
            String id = NativeCareerMissions.savedIdentity(sector,idols);
            String owner = id == null ? null : owners.get(id);
            if (owner != null && !owner.equals(host) && references.get(id) == idols && !idols.isEnded() && !idols.isEnding())
                NexMissionTravel.bind(idols,owner);
        }
        if (active != null && active.get("$sdtu_ref") instanceof com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers usurpers) {
            var id = NativeCareerMissions.savedIdentity(sector,usurpers);
            String owner = id == null ? null : owners.get(id);
            if (owner != null && !owner.equals(host) && references.get(id) == usurpers) UsurpersFieldReport.onPatrolDefeat(sector,usurpers,owner);
        }
        UsurpersFieldReport.advance(sector,references);
        StrayFlockReport.advance(sector,references);
        for(var entry:List.copyOf(betrayals(sector).entrySet())){
            var raw=references.get(entry.getKey());
            if(!(raw instanceof BaseHubMission m) || !BRAWL.equals(m.getMissionId()) || !(m.getCurrentStage() instanceof Enum<?> stage))continue;
            if(stage.name().equals("BATTLE_DEFECTED") || sector.getMemoryWithoutUpdate().getBoolean("$nex_remBrawl_betrayedMidnight")){
                CareerTransfers.queue(sector.getPersistentData(),new CareerTransfers.Effect(CareerBoard.hash(entry.getKey())+".brawl.antiAI",entry.getValue(),ETHOS,"","",1));
                betrayals(sector).remove(entry.getKey());
            }else if(!stage.name().equals("SCOUT"))betrayals(sector).remove(entry.getKey());
        }
    }
    NativeMissionChoice.NativeReply execute(IntelInfoPlugin intel,String owner,String actor,String action,InteractionDialogAPI dialog){
        if(!action.startsWith("VISIT."))return null;
        if (action.startsWith(UsurpersHyderMeeting.PREFIX)) {
            boolean accepted = intel instanceof TheUsurpers mission && actor.equals(owner) && !host.equals(actor)
                    && new UsurpersHyderMeeting(sector, transfers).choose(mission, actor, fleet.apply(actor), action);
            return new NativeMissionChoice.NativeReply(accepted ? "已登记对海德尔的交代" : "原舰队、军官状态或执行人已变化");
        }
        if (action.startsWith(UsurpersCadenMeeting.PREFIX)) {
            boolean ok=intel instanceof TheUsurpers mission && actor.equals(owner) && !host.equals(actor)
                    && new UsurpersCadenMeeting(sector,transfers).choose(mission,actor,fleet.apply(actor),action);
            return new NativeMissionChoice.NativeReply(ok?"已提交本人对卡登的答复":"原狮卫队舰队、答复或任务执行人已变化");
        }
        if (action.startsWith(UsurpersIntervention.PREFIX)) {
            boolean confirmed = intel instanceof TheUsurpers mission && actor.equals(owner) && !actor.equals(host)
                    && new UsurpersIntervention(sector, docked, transfers).choose(mission, actor, fleet.apply(actor), action);
            return new NativeMissionChoice.NativeReply(confirmed ? "已登记本人对原目标的决定" : "任务归属、目标或条件已变化");
        }
        if (action.startsWith(FalseIdolsStation.PREFIX)) {
            boolean confirmed = intel instanceof BornanewFilesFalseIdols mission && actor.equals(owner) && !actor.equals(host)
                    && new FalseIdolsStation(sector, transfers).choose(mission, actor, fleet.apply(actor), action);
            return new NativeMissionChoice.NativeReply(confirmed ? "已登记本人对原空间站的行动" : "空间站、归属或现场状态已变化");
        }
        if (action.startsWith(FalseIdolsChoices.PREFIX)) {
            boolean confirmed = intel instanceof BornanewFilesFalseIdols mission && actor.equals(owner) && !actor.equals(host)
                    && new FalseIdolsChoices(sector, docked, transfers).choose(mission, actor, fleet.apply(actor), action);
            return new NativeMissionChoice.NativeReply(confirmed ? "已登记本人决定，待原生结果确认" : "任务阶段、港口或委托归属已变化");
        }
        if (action.startsWith("VISIT.FIELD.")) {
            if (!(intel instanceof BaseHubMission mission) || !actor.equals(owner) || actor.equals(host))
                return new NativeMissionChoice.NativeReply("本次调查属于原执行人");
            return new NativeIndependentStory(sector,docked).execute(mission,actor,fleet.apply(actor),action);
        }
        var visit=find(intel,owner,actor,dialog);
        if (action.startsWith(FalseIdolsEngineer.PREFIX)) {
            boolean accepted=visit!=null && visit.mission instanceof BornanewFilesFalseIdols mission
                    && "TALK_TO_ENGINEER".equals(visit.step.from) && engineer.choose(mission,actor,action);
            return new NativeMissionChoice.NativeReply(accepted?"已提交本人对原化验费的答复":"化验费、人物或原执行人已变化");
        }
        boolean executor = visit != null && visit.mission instanceof TheUsurpers && visit.step.from.equals("DELIVER_NEWS")
                && UsurpersFieldReport.FINAL_HULL.equals(action);
        if(visit==null || !visit.step.id().equals(action) && !executor && !(visit.step.mission.equals(BRAWL) && BETRAY.equals(action))
                && !("VISIT.locrlf.RETURN.COMPLETED".equals(visit.step.id()) && StrayFlockReport.LIE.equals(action)))return new NativeMissionChoice.NativeReply("任务执行人、阶段或现场已变化");
        var step=visit.step;
        var global=sector.getMemoryWithoutUpdate();
        if(visit.mission instanceof com.fs.starfarer.api.impl.campaign.missions.luddic.LostOutpostCrewReturnLuddicFind flock && step.from.equals("RETURN"))
            return new NativeMissionChoice.NativeReply(StrayFlockReport.submit(sector,flock,actor,StrayFlockReport.LIE.equals(action))
                    ? "已向原委托人回报，报酬按本人原先议价结算" : "正在核对本次教会委托");
        if("bffi".equals(step.mission)) {
            if (!FalseIdolsVisits.act(sector,visit.mission,actor,step.from)) return new NativeMissionChoice.NativeReply("人物或目的地已变化");
            global.set(step.flag,true);
            visit.mission.checkStageChangesAndTriggers(null,null);
            return new NativeMissionChoice.NativeReply(visit.mission.getCurrentStage() instanceof Enum<?> now && step.to.equals(now.name()) ?
                    "已在本人到场的地点推进调查" : "等待原生调查阶段确认");
        }
        if(step.mission.equals("nex_remBrawl")){
            // D's native action orders fleets, sets hostility, initializes the battle and removes the scout node.
            boolean trueReport=BETRAY.equals(action);
            String id=NativeCareerMissions.savedIdentity(sector,visit.mission);
            if(id==null)return new NativeMissionChoice.NativeReply("尚未绑定原生侦察任务");
            var pending=betrayals(sector);
            if(pending.containsKey(id))return new NativeMissionChoice.NativeReply("正在核对已发出的情报");
            if(trueReport)pending.put(id,actor);
            String operation=trueReport?"scoutTrue":"scoutFalse";
            if(!visit.mission.callEvent(trueReport?"nex_remBrawl_scoutSendTrue":"nex_remBrawl_scoutSendFalse",null,
                    List.of(new Token(operation,TokenType.LITERAL)),Map.of())){
                if(trueReport && visit.mission.getCurrentStage() instanceof Enum<?> state && state.name().equals("SCOUT"))pending.remove(id,actor);
                return new NativeMissionChoice.NativeReply("争霸未接受侦察报告");
            }
            if(trueReport){
                reconcile(Map.of(id,intel),Map.of(id,actor));
                return new NativeMissionChoice.NativeReply(pending.containsKey(id)?"侦察报告等待争霸确认":"已发送真实坐标，争霸已切换阵营");
            }
        }else if(visit.mission instanceof TheUsurpers usurpers
                && (step.from.equals("MEET_RAM") || step.from.equals("AGAIN_WTH_MACARIO") || step.from.equals("DELIVER_NEWS"))){
            return new NativeMissionChoice.NativeReply(UsurpersFieldReport.submit(sector,usurpers,actor,executor)?"已在本人现场完成原生汇报":"正在核对原生任务的汇报回执");
        }else {
            if(step.mission.equals("locrlf"))visit.site.getMemoryWithoutUpdate().set("$locrl_contacted",true);
            global.set(step.flag,true);
            visit.mission.checkStageChangesAndTriggers(null,null);
            if(step.mission.equals("sdtu") && visit.mission.getCurrentStage() instanceof Enum<?> at && at.name().equals(step.to))
                global.unset("$sdtu_reportToMacario1");
        }
        return new NativeMissionChoice.NativeReply(visit.mission.getCurrentStage() instanceof Enum<?> stage && stage.name().equals(step.to)
                ?"已在本人现场完成原生任务步骤":"已提交，等待原生任务确认");
    }
}
