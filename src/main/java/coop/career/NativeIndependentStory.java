package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADetectHyperspaceOddity;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import coop.net.CoopJson;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.*;
import java.util.function.BiPredicate;
import static coop.compat.CoopNexCommandLedger.json;

/** Original field targets and one final decision per campaign quest. */
record NativeIndependentStory(SectorAPI sector, BiPredicate<String,String> docked) {
    static final String IDOLS_AWARD = "FALSE_IDOLS_ENDING";
    static final String ODDITY_ETHOS = "HYPERSPACE_ODDITY_ETHOS";
    static final String ODDITY_PROMISE = "HYPERSPACE_ODDITY_PROMISE";
    private static final String OATH = "$gaDHO_promisedElekNotToRevealPatron";
    private static final Set<String> ETHOS = Set.of("$ethosKnowledge", "$ethosGenerous", "$ethosLiar", "$ethosMercenary");
    private static final String PREFIX = "VISIT.FIELD.";
    private static final String ODDITY_ARRAY_PREPAID="$coopGaDhoArrayPaid";
    private static final VarHandle ELEK = field(GADetectHyperspaceOddity.class,"elek",PersonAPI.class);
    private static final VarHandle HULL = field(GADetectHyperspaceOddity.class,"oneslaught",SectorEntityToken.class);
    private static final VarHandle HESPERUS = field(BornanewFilesFalseIdols.class,"hesperus",MarketAPI.class);

    private enum Choice {
        USURPER_DEBRIS("读取特工残骸的数据"),
        ODDITY_HULL("调查异常信号指向的原生舰体"),
        ODDITY_START_BASIC("不先议价，领取原生数据提取设备"),
        ODDITY_START_20("接受 20,000 信用点的初始报价并领取设备"),
        ODDITY_START_50("议价到 50,000 信用点并领取设备"),
        ODDITY_START_100("谈妥 100,000 信用点及危险津贴并领取设备"),
        ODDITY_START_200("点明赞助方，谈妥 200,000 信用点及危险津贴并领取设备"),
        ODDITY_START_REFUSE("拒为速子科技工作，谈到 200,000 信用点后领取设备"),
        ODDITY_START_DECLINE("暂时拒绝委托，稍后可重新答复"),
        ODDITY_START_RECONSIDER("重新考虑后接受委托，保留原先商定的条件"),
        ODDITY_START_DECLINE_AGAIN("再次拒绝，结束委托"),
        ODDITY_COORDINATES("向艾莱克核对坐标后前往深渊"),
        ODDITY_ARRAY_50("向艾莱克提交阵列资料，领取 50,000 信用点"),
        ODDITY_ARRAY_75("向艾莱克提交阵列资料，议价后领取 75,000 信用点"),
        ODDITY_ARRAY_DECLINE("放弃阵列资料报酬"),
        ODDITY_ARRAY_LIE("假称对阵列资料报酬不感兴趣"),
        ODDITY_ARRAY_BREAK("坚持 100,000 信用点，谈崩后独自前往深渊"),
        ODDITY_PROMISE_TRUTH("承诺为艾莱克的赞助方保密，然后前往深渊"),
        ODDITY_PROMISE_LIE("假意承诺为艾莱克的赞助方保密，然后前往深渊"),
        ODDITY_PAYOUT("向艾莱克提交调查并领取报酬"),
        ODDITY_HAZARD("汇报并要求发放原版危险津贴"),
        ODDITY_DECLINE_PAY("提交调查并当面放弃报酬"),
        ODDITY_ABYSS_100("以独自探索成果议价，领取 100,000 信用点"),
        ODDITY_REPORT("向艾莱克提交调查结果"),
        IDOLS_RETURN("向赫斯珀洛斯交还展品及调查结果"),
        IDOLS_EARLY("报告线索提前中断，交还展品并让博恩纽返回骑士团"),
        IDOLS_PRISONER("把凯普费思交给骑士团，并销毁伪造圣物"),
        IDOLS_BODY("向骑士团移交博恩纽遗体及伪造圣物"),
        IDOLS_BODY_AND_PRISONER("向骑士团移交遗体、凯普费思及伪造圣物");
        final String label;
        Choice(String label) { this.label = label; }
        CareerBoard.Choice card() { return new CareerBoard.Choice(PREFIX + name(), label); }
    }

    static VarHandle field(Class<?> owner, String name, Class<?> type) {
        try { return MethodHandles.privateLookupIn(owner, MethodHandles.lookup()).findVarHandle(owner, name, type); }
        catch (ReflectiveOperationException unavailable) { return null; }
    }

    private static <T> T read(VarHandle field, Object target, Class<T> type) {
        return field == null ? null : type.cast(field.get(target));
    }

    private boolean atMarket(String actor, CampaignFleetAPI fleet, MarketAPI market) {
        return market != null && market.isInEconomy() && sector.getEconomy() != null
                && sector.getEconomy().getMarket(market.getId()) == market && docked.test(actor,market.getId())
                && NativeCareerMissions.near(fleet,market.getPrimaryEntity());
    }

    private boolean atElek(String actor, CampaignFleetAPI fleet, GADetectHyperspaceOddity quest) {
        var person = read(ELEK,quest,PersonAPI.class);
        return person != null && sector.getImportantPeople() != null && sector.getImportantPeople().getPerson(person.getId()) == person
                && atMarket(actor,fleet,person.getMarket()) && person.getMarket().getPeopleCopy().contains(person);
    }

    List<CareerBoard.Choice> choices(BaseHubMission mission, String actor, CampaignFleetAPI fleet) {
        return available(mission,actor,fleet).stream().map(Choice::card).toList();
    }

    private List<Choice> available(BaseHubMission mission, String actor, CampaignFleetAPI fleet) {
        var memory = sector.getMemoryWithoutUpdate();
        if (mission == null || memory == null || fleet == null || !fleet.isAlive() || fleet.isDespawning()
                || fleet.getBattle() != null || mission.isEnded() || mission.isEnding() || mission.getResult() != null
                || mission.getMissionId() == null || memory.get("$"+mission.getMissionId()+"_ref") != mission) return List.of();
        String id = NativeCareerMissions.savedIdentity(sector,mission);
        if (id == null || settlements().containsKey(id)) return List.of();
        if (mission instanceof TheUsurpers quest && mission.getCurrentStage() == TheUsurpers.Stage.EMERGENCY_INTERCEPT) {
            var debris = UsurpersFieldReport.debris(quest);
            if (debris != null && debris.isAlive() && debris.getMemoryWithoutUpdate().getBoolean("$sdtuAgentDebris")
                    && NativeCareerMissions.near(fleet,debris)) return List.of(Choice.USURPER_DEBRIS);
        }
        if (mission instanceof GADetectHyperspaceOddity quest) {
            if (mission.getCurrentStage() == GADetectHyperspaceOddity.Stage.INVESTIGATE_SHIP) {
                var hull = read(HULL,quest,SectorEntityToken.class);
                if (hull != null && hull.isAlive() && hull.getMemoryWithoutUpdate().contains("$onslaughtMkI")
                        && NativeCareerMissions.near(fleet,hull)) return List.of(Choice.ODDITY_HULL);
            } else if (atElek(actor,fleet,quest)) {
                if (mission.getCurrentStage() == GADetectHyperspaceOddity.Stage.VISIT_ELEK && !memory.getBoolean("$gaDHO_foundArrayFirst")) {
                    if (memory.getBoolean("$gaDHO_rejectedOffer"))
                        return List.of(Choice.ODDITY_START_RECONSIDER,Choice.ODDITY_START_DECLINE_AGAIN);
                    if (agreedReward(memory)>0) return List.of(Choice.ODDITY_START_RECONSIDER,Choice.ODDITY_START_DECLINE);
                    return List.of(Choice.ODDITY_START_BASIC, Choice.ODDITY_START_20, Choice.ODDITY_START_50, Choice.ODDITY_START_100,
                            Choice.ODDITY_START_200, Choice.ODDITY_START_REFUSE,Choice.ODDITY_START_DECLINE);
                }
                if (mission.getCurrentStage() == GADetectHyperspaceOddity.Stage.ARRAY_THEN_ELEK) {
                    List<Choice> farewell = List.of(Choice.ODDITY_COORDINATES, Choice.ODDITY_PROMISE_TRUTH, Choice.ODDITY_PROMISE_LIE);
                    if (moneyDecided(memory)) return farewell;
                    var choices = new ArrayList<>(List.of(Choice.ODDITY_ARRAY_50, Choice.ODDITY_ARRAY_75,
                            Choice.ODDITY_ARRAY_DECLINE, Choice.ODDITY_ARRAY_LIE, Choice.ODDITY_ARRAY_BREAK));
                    choices.addAll(farewell);
                    return choices;
                }
                if (mission.getCurrentStage() == GADetectHyperspaceOddity.Stage.RETURN_TO_ELEK) {
                    if (memory.getBoolean("$gaDHO_gotRewardAgain") || memory.getBoolean("$gaDHO_turnedDownPayment"))
                        return List.of(Choice.ODDITY_REPORT);
                    if (memory.getBoolean("$gaDHO_gotReward")) return List.of(Choice.ODDITY_REPORT, Choice.ODDITY_HAZARD);
                    var choices = new ArrayList<>(List.of(Choice.ODDITY_PAYOUT, Choice.ODDITY_HAZARD, Choice.ODDITY_DECLINE_PAY));
                    if (agreedReward(memory)==0) choices.add(Choice.ODDITY_REPORT);
                    if (arrayFirstToAbyss(memory)) choices.add(Choice.ODDITY_ABYSS_100);
                    return choices;
                }
            }
        }
        if (mission instanceof BornanewFilesFalseIdols quest) {
            var stage = quest.getCurrentStage();
            if ((stage == BornanewFilesFalseIdols.Stage.RETURN_TO_HESPERUS_EARLY || stage == BornanewFilesFalseIdols.Stage.GO_TO_HESPERUS
                    || stage == BornanewFilesFalseIdols.Stage.DELIVER_KEEPFAITH)
                    && atMarket(actor,fleet,read(HESPERUS,quest,MarketAPI.class))) {
                var oak = sector.getImportantPeople() == null ? null : sector.getImportantPeople().getPerson("oak");
                if (oak != null && oak.getMarket() == read(HESPERUS,quest,MarketAPI.class) && oak.getMarket().getPeopleCopy().contains(oak)) {
                    if (memory.getBoolean("$bffi_returnBornanewBody")) {
                        boolean hasPrisoner = !memory.getBoolean("$bffi_returnBodyWithoutPrisoner") && !memory.getBoolean("$bffi_keepfaithEscapedTartessus");
                        return List.of(hasPrisoner ? Choice.IDOLS_BODY_AND_PRISONER : Choice.IDOLS_BODY);
                    }
                    if (stage == BornanewFilesFalseIdols.Stage.DELIVER_KEEPFAITH) return List.of(Choice.IDOLS_PRISONER);
                    return List.of(stage == BornanewFilesFalseIdols.Stage.RETURN_TO_HESPERUS_EARLY ? Choice.IDOLS_EARLY : Choice.IDOLS_RETURN);
                }
            }
        }
        return List.of();
    }

    NativeMissionChoice.NativeReply execute(BaseHubMission mission, String actor, CampaignFleetAPI fleet, String action) {
        if (!action.startsWith(PREFIX)) return null;
        var choice = available(mission,actor,fleet).stream().filter(c -> action.equals(c.card().id())).findFirst().orElse(null);
        if (choice == null) return new NativeMissionChoice.NativeReply("原任务阶段、地点或大地图舰队已变化");
        var memory = sector.getMemoryWithoutUpdate();
        boolean done = switch (choice) {
            case USURPER_DEBRIS -> UsurpersFieldReport.readDebris(sector,(TheUsurpers)mission,actor,fleet);
            case ODDITY_HULL -> memory.getBoolean("$gaDHO_playerMadeElekMad")
                    ? settle(mission, actor, "oddity", 0, 0, "")
                    : setStage(mission,"$gaDHO_foundOneslaught",GADetectHyperspaceOddity.Stage.RETURN_TO_ELEK);
            case ODDITY_START_BASIC, ODDITY_START_RECONSIDER -> setStage(mission, "$gaDHO_gotScanPackage", GADetectHyperspaceOddity.Stage.GO_TO_ARRAY);
            case ODDITY_START_20, ODDITY_START_50, ODDITY_START_100, ODDITY_START_200, ODDITY_START_REFUSE ->
                    initialTerms((GADetectHyperspaceOddity) mission, actor, choice);
            case ODDITY_START_DECLINE -> {
                memory.set("$gaDHO_rejectedOffer",true);
                yield true;
            }
            case ODDITY_START_DECLINE_AGAIN -> {
                String id=NativeCareerMissions.savedIdentity(sector,mission);
                boolean declined=setStage(mission,"$gaDHO_declinedTwice",GADetectHyperspaceOddity.Stage.FAILED);
                if (declined) standing(id,(GADetectHyperspaceOddity)mission,actor,"decline",-.02f,RepLevel.HOSTILE);
                yield declined;
            }
            case ODDITY_COORDINATES -> setStage(mission,"$gaDHO_gotCoordinates",GADetectHyperspaceOddity.Stage.GO_TO_LOCATION);
            case ODDITY_PROMISE_TRUTH, ODDITY_PROMISE_LIE -> promise(mission, actor, choice == Choice.ODDITY_PROMISE_LIE);
            case ODDITY_ARRAY_50, ODDITY_ARRAY_75, ODDITY_ARRAY_DECLINE, ODDITY_ARRAY_LIE, ODDITY_ARRAY_BREAK ->
                    arrayTerms((GADetectHyperspaceOddity) mission, actor, choice);
            case ODDITY_PAYOUT, ODDITY_REPORT, ODDITY_HAZARD, ODDITY_DECLINE_PAY, ODDITY_ABYSS_100 ->
                    settle(mission, actor, "oddity", finalCredits(memory, choice), 0, choice.name());
            case IDOLS_RETURN, IDOLS_EARLY, IDOLS_PRISONER -> settle(mission,actor,"idols",0,1,choice.name());
            case IDOLS_BODY, IDOLS_BODY_AND_PRISONER -> settle(mission,actor,"idols",0,2,choice.name());
        };
        return new NativeMissionChoice.NativeReply(done ? "已提交本人现场决定" : "原生任务未确认此操作，请查看任务情报");
    }

    private boolean setStage(BaseHubMission mission, String flag, Enum<?> next) {
        sector.getMemoryWithoutUpdate().set(flag,true);
        mission.checkStageChangesAndTriggers(null,null);
        return mission.getCurrentStage() == next;
    }

    private static boolean arrayFirstToAbyss(com.fs.starfarer.api.campaign.rules.MemoryAPI flags) {
        return flags.getBoolean("$gaDHO_foundArrayFirst") && flags.getBoolean("$gaDHO_arrayFirstThenAbyss");
    }

    private static boolean moneyDecided(com.fs.starfarer.api.campaign.rules.MemoryAPI flags) {
        return flags.getBoolean("$gaDHO_gotReward") || flags.getBoolean("$gaDHO_turnedDownPayment");
    }

    private static int agreedReward(com.fs.starfarer.api.campaign.rules.MemoryAPI flags) {
        for (int pay : List.of(200, 100, 50, 20)) if (flags.getBoolean("$gaDHO_playerAgreedTo" + pay + "k")) return pay * 1000;
        return 0;
    }

    private static int finalCredits(com.fs.starfarer.api.campaign.rules.MemoryAPI flags, Choice choice) {
        int basic = arrayFirstToAbyss(flags) || agreedReward(flags) == 0 ? 50_000 : agreedReward(flags);
        return switch (choice) {
            case ODDITY_HAZARD -> hazardCredits(basic,moneyDecided(flags),flags.getBoolean(ODDITY_ARRAY_PREPAID)
                    || flags.getBoolean("$gaDHO_foundArrayFirst") && flags.getBoolean("$gaDHO_arrayFirstThenElek"));
            case ODDITY_ABYSS_100 -> 100_000;
            case ODDITY_PAYOUT -> basic;
            default -> 0;
        };
    }

    static int hazardCredits(int base,boolean alreadyPaid,boolean arrayPrepaid) {
        if (alreadyPaid && arrayPrepaid) return 25_000;
        return (alreadyPaid?0:base)+base/4;
    }

    private boolean initialTerms(GADetectHyperspaceOddity mission, String actor, Choice choice) {
        int pay = switch (choice) {
            case ODDITY_START_20 -> 20;
            case ODDITY_START_50 -> 50;
            case ODDITY_START_100 -> 100;
            default -> 200;
        };
        var memory = sector.getMemoryWithoutUpdate();
        if (!setStage(mission, "$gaDHO_gotScanPackage", GADetectHyperspaceOddity.Stage.GO_TO_ARRAY)) return false;
        memory.set("$gaDHO_playerAgreedTo" + pay + "k", true);
        if (pay >= 100) memory.set("$gaDHO_elekRevealedTriTachyonAsPatron", true);
        if (choice == Choice.ODDITY_START_REFUSE) memory.set("$gaDHO_elekRevealedZGRasPatron", true);
        if (pay == 20) ethos(NativeCareerMissions.savedIdentity(sector, mission), actor, "intro", "$ethosGenerous");
        return true;
    }

    private boolean arrayTerms(GADetectHyperspaceOddity mission, String actor, Choice choice) {
        var memory = sector.getMemoryWithoutUpdate();
        var id = NativeCareerMissions.savedIdentity(sector, mission);
        if (choice == Choice.ODDITY_ARRAY_BREAK && !setStage(mission, "$gaDHO_playerMadeElekMad", GADetectHyperspaceOddity.Stage.ABYSS_NO_ELEK)) return false;
        switch (choice) {
            case ODDITY_ARRAY_50, ODDITY_ARRAY_75 -> {
                int credits = choice == Choice.ODDITY_ARRAY_50 ? 50_000 : 75_000;
                CareerTransfers.queue(sector.getPersistentData(), new CareerTransfers.Effect(
                        CareerBoard.hash(id) + ".od.array.credits", actor, "CREDITS", "", "", credits));
                memory.set(ODDITY_ARRAY_PREPAID,true);
                memory.set("$gaDHO_gotReward", true);
                if (choice == Choice.ODDITY_ARRAY_75) standing(id, mission, actor, "array", -.01f, RepLevel.HOSTILE);
            }
            case ODDITY_ARRAY_DECLINE, ODDITY_ARRAY_LIE -> {
                memory.set("$gaDHO_gotReward", true);
                memory.set("$gaDHO_turnedDownPayment", true);
                ethos(id, actor, "array", choice == Choice.ODDITY_ARRAY_LIE ? "$ethosLiar" : "$ethosKnowledge");
                standing(id, mission, actor, "array", .03f, RepLevel.FRIENDLY);
            }
            case ODDITY_ARRAY_BREAK -> standing(id, mission, actor, "array", -.26f, RepLevel.HOSTILE);
            default -> { }
        }
        return true;
    }

    private boolean promise(BaseHubMission mission, String actor, boolean lied) {
        String id = NativeCareerMissions.savedIdentity(sector, mission);
        var effect = new CareerTransfers.Effect(CareerBoard.hash(id) + ".od.promise", actor,
                ODDITY_PROMISE, lied ? "lie" : "truth", "", 1);
        if (!new CareerTransfers(sector.getPersistentData(), actor).canQueue(effect)) return false;
        if (!setStage(mission, "$gaDHO_gotCoordinates", GADetectHyperspaceOddity.Stage.GO_TO_LOCATION)) return false;
        sector.getMemoryWithoutUpdate().set("$gaDHO_elekRevealedTriTachyonAsPatron", true);
        CareerTransfers.queue(sector.getPersistentData(), effect);
        if (lied) ethos(id, actor, "promise", "$ethosLiar");
        return true;
    }

    static boolean validPromise(String id, String item, String payload, int count) {
        return count == 1 && payload.isEmpty() && ("lie".equals(item) || "truth".equals(item))
                && id.matches("[a-f0-9-]{36}\\.od\\.promise");
    }

    static String applyPromise(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var current = com.fs.starfarer.api.Global.getSector();
        if (current == null || fleet == null || fleet != current.getPlayerFleet() || current.getCharacterData() == null
                || current.getCharacterData().getMemory() == null) return "WAIT";
        String previous = receipts.get(effect.id());
        if (previous != null) return hash.equals(previous) ? "APPLIED" : "REVIEW";
        var memory = current.getCharacterData().getMemory();
        memory.set(OATH, true);
        if ("lie".equals(effect.item())) memory.set(OATH + "Lied", true);
        receipts.put(effect.id(), hash);
        return "APPLIED";
    }

    private void ethos(String id, String actor, String step, String trait) {
        CareerTransfers.queue(sector.getPersistentData(), new CareerTransfers.Effect(
                CareerBoard.hash(id) + ".od." + step + "." + trait.substring(1), actor, ODDITY_ETHOS, trait, "", 1));
    }

    static boolean validOddityEthos(String id, String trait, String payload, int count) {
        return count == 1 && payload.isEmpty() && ETHOS.contains(trait)
                && id.matches("[a-f0-9-]{36}\\.od\\.(intro|array|return|promise)\\." + trait.substring(1));
    }

    private void standing(String id, GADetectHyperspaceOddity mission, String actor, String step, float delta, RepLevel limit) {
        var elek = read(ELEK, mission, PersonAPI.class);
        if (elek == null || elek.getFaction() == null) return;
        var payload = PersonalStoryStanding.payload(elek, elek.getFaction().getId(), delta, limit);
        if (payload != null) CareerTransfers.queue(sector.getPersistentData(), new CareerTransfers.Effect(
                CareerBoard.hash(id + ".od." + step) + ".storyrep.0", actor, PersonalStoryStanding.KIND, "", payload, 1));
    }

    private Map<String,String> settlements() {
        return CareerBoard.table(sector.getPersistentData(),"independentStoryClosures");
    }

    boolean pending(String id) {return settlements().containsKey(id);}

    private boolean settle(BaseHubMission mission, String actor, String kind, int credits, int story, String route) {
        String id = NativeCareerMissions.savedIdentity(sector,mission);
        if (id == null || settlements().putIfAbsent(id,json(Map.of("kind",kind,"actor",actor,"credits",credits,
                "story",story,"from",String.valueOf(mission.getCurrentStage()),"route",route))) != null)
            return false;
        return finish(id,mission,actor);
    }

    void reconcile(Map<String,IntelInfoPlugin> missions, Map<String,String> owners) {
        for (var id : List.copyOf(settlements().keySet()))
            if (missions.get(id) instanceof BaseHubMission m) finish(id,m,owners.get(id));
    }

    private boolean finish(String id, BaseHubMission m, String owner) {
        var row = CoopJson.parseObject(settlements().get(id));
        if (!Objects.equals(owner,row.get("actor")) || !id.equals(NativeCareerMissions.savedIdentity(sector,m))) return false;
        boolean oddity = "oddity".equals(row.get("kind"));
        if (m.getResult() == null) {
            var memory = sector.getMemoryWithoutUpdate();
            if (memory == null || memory.get("$"+m.getMissionId()+"_ref") != m || m.isEnding() || m.isEnded()
                    || !String.valueOf(m.getCurrentStage()).equals(row.get("from"))) return false;
            m.setCreditReward(0);
            m.setXPReward(0);
            m.setRepPersonChangesNone();
            m.setRepFactionChangesNone();
            m.setDoNotAutoAddPotentialContactsOnSuccess();
            if (oddity && ((Number)row.get("credits")).intValue() > 0) memory.set("$gaDHO_gotReward",true);
            if (oddity && Choice.ODDITY_HAZARD.name().equals(row.get("route"))) memory.set("$gaDHO_gotRewardAgain", true);
            if (oddity && Choice.ODDITY_DECLINE_PAY.name().equals(row.get("route"))) memory.set("$gaDHO_turnedDownPayment", true);
            if (!oddity && ((Number)row.get("story")).intValue() == 1) call(m,"doCleanup");
            memory.set(oddity?"$gaDHO_completed":"$bffi_completed",true);
            m.checkStageChangesAndTriggers(null,null);
        }
        if (m.getResult() == null) return false;
        if (m.getResult().success && "COMPLETED".equals(String.valueOf(m.getCurrentStage()))) {
            String actor = (String)row.get("actor");
            var key = "story.site." + CareerBoard.hash(id);
            int credits = ((Number)row.get("credits")).intValue(), story = ((Number)row.get("story")).intValue();
            if ("idols".equals(row.get("kind"))) {
                String settlement = FalseIdolsChoices.rewardReserved(sector,id) ? "settlement" : "";
                CareerTransfers.queue(sector.getPersistentData(),new CareerTransfers.Effect(key+".idols",actor,IDOLS_AWARD,"",settlement,story));
            } else if (credits > 0) {
                CareerTransfers.queue(sector.getPersistentData(),new CareerTransfers.Effect(key+".credit",actor,"CREDITS","","",credits));
            }
            if (oddity && m instanceof GADetectHyperspaceOddity odd) {
                var route = (String) row.getOrDefault("route", "");
                if (Choice.ODDITY_DECLINE_PAY.name().equals(route)) {
                    ethos(id, actor, "return", "$ethosKnowledge");
                    ethos(id, actor, "return", "$ethosGenerous");
                    standing(id, odd, actor, "return", .05f, RepLevel.FRIENDLY);
                } else if (Choice.ODDITY_ABYSS_100.name().equals(route)) {
                    ethos(id, actor, "return", "$ethosMercenary");
                    standing(id, odd, actor, "return", -.05f, RepLevel.HOSTILE);
                } else if (Choice.ODDITY_REPORT.name().equals(route)) {
                    ethos(id, actor, "return", "$ethosGenerous");
                    standing(id, odd, actor, "return", .04f, RepLevel.FRIENDLY);
                } else if (Choice.ODDITY_HAZARD.name().equals(route)) {
                    standing(id, odd, actor, "return", -.01f, RepLevel.SUSPICIOUS);
                }
            }
        }
        settlements().remove(id);
        return m.getResult().success;
    }

    static boolean call(BaseHubMission m, String action) {
        return m.callEvent("coop-original-story-field",null,List.of(new Token(action,TokenType.LITERAL)),Map.of());
    }

    static boolean validIdolsAward(String id, String item, String payload, int points) {
        return id.matches("story\\.site\\.[a-f0-9-]{36}\\.idols") && item.isEmpty()
                && (payload.isEmpty() || "settlement".equals(payload)) && (points == 1 || points == 2);
    }

    static String awardIdols(CareerTransfers transfers, CareerTransfers.Effect award, String hash,
                             CampaignFleetAPI fleet, Map<String,String> receipts) {
        var sector = com.fs.starfarer.api.Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet || sector.getPlayerMemoryWithoutUpdate() == null) return "WAIT";
        var memory = sector.getPlayerMemoryWithoutUpdate();
        String raw = receipts.get(award.id());
        var row = raw == null ? null : CoopJson.parseObject(raw);
        if (row != null && !hash.equals(row.get("hash"))) return "REVIEW";
        if (row != null && "APPLIED".equals(row.get("state"))) return "APPLIED";
        if (row == null) {
            boolean pay = award.payload().isEmpty() && !memory.getBoolean("$BFFImadeBornanewBackChurchFundingLie")
                    && !memory.getBoolean("$bffi_raidedForRelic");
            row = new LinkedHashMap<>(Map.of("hash",hash,"state","PAYING","credits",pay ? 50000 : 0));
            receipts.put(award.id(),json(row));
        }
        var points = new CareerTransfers.Effect(award.id()+".points",award.player(),"STORY","","",award.quantity());
        var result = transfers.apply(award.player(),points,fleet);
        if (!"APPLIED".equals(result)) return result;
        int credits = ((Number)row.get("credits")).intValue();
        if (credits > 0) {
            var money = new CareerTransfers.Effect(award.id()+".credits",award.player(),"CREDITS","","",credits);
            result = transfers.apply(award.player(),money,fleet);
            if (!"APPLIED".equals(result)) return result;
        }
        memory.set("$metGideonOak",true);
        row.put("state","APPLIED");
        receipts.put(award.id(),json(row));
        return "APPLIED";
    }
}
