package coop.career;

import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import java.util.*;
import java.util.function.Function;

/** RC8 mission references are global. Boolean flags below are read from their original scope. */
final class NativeStorySchema {
    enum Scope { GLOBAL, PLAYER, ACADEMY_MARKET, EPIPHANY_MARKET, AZTLAN_RELAY }

    record BooleanFlag(Scope scope, String key) {}

    record Schema(int group, String name, String reference, List<BooleanFlag> flags, List<String> options) {
        boolean references(MemoryAPI global, Object mission) {
            return global != null && mission != null && global.get(reference) == mission;
        }

        String identity(Function<Scope, MemoryAPI> memory, Object mission) {
            StringJoiner result = new StringJoiner("|");
            var global = memory.apply(Scope.GLOBAL);
            String binding = global == null || !global.contains(reference)
                    ? "absent" : references(global, mission) ? lifetime(global, reference) : "other";
            result.add(reference + "=" + binding);
            for (var flag : flags) {
                var scope = memory.apply(flag.scope());
                String value = "absent";
                if (scope != null && scope.contains(flag.key())) {
                    value = scope.get(flag.key()) instanceof Boolean bool
                            ? bool + ":" + lifetime(scope, flag.key()) : "invalid";
                }
                result.add(flag.scope() + ":" + flag.key() + "=" + value);
            }
            return result.toString();
        }
    }

    private static String lifetime(MemoryAPI memory, String key) {
        float expiry = memory.getExpire(key);
        if (expiry < 0f) return "permanent";
        return expiry == 0f ? "frame" : "timed";
    }

    static String rememberIdentity(Map<String, String> saved, String id, String identity) {
        String fingerprint = CareerBoard.hash(identity);
        String prefix = fingerprint + ":";
        String previous = saved.getOrDefault(id, "");
        if (previous.startsWith(prefix)) return previous;
        String revision = prefix + CareerBoard.hash(previous + "|" + fingerprint);
        saved.put(id, revision);
        return revision;
    }

    static final Map<String, Schema> MISSIONS = Map.ofEntries(
        entry("academy.GAIntro", 1, "学院邀请", "$gaIntro_ref",
                flags(List.of(new BooleanFlag(Scope.PLAYER, "$metBaird"),
                        new BooleanFlag(Scope.ACADEMY_MARKET, "$gaIntro_completed")), "$interactedWithGABarEvent"),
                List.of()),
        entry("academy.GAIntro2", 1, "重访银河学院", "$gaIntro2_ref",
                globals("$gaIntro2_completed", "$gaIntro2_started"),
                List.of()),
        entry("academy.GATalkToSebestyen", 1, "与塞贝斯蒂安会面", "$gaTTS_ref",
                List.of(new BooleanFlag(Scope.ACADEMY_MARKET, "$gaTTS_completed")),
                List.of()),
        entry("academy.GATransverseJump", 1, "营救研究人员", "$gaTJ_ref",
                globals("$gaTJ_needToReturn", "$gaTJ_completed"), List.of()),
        entry("academy.GATalkToBaird", 1, "与拜尔德会面", "$gaTTB_ref",
                flags(List.of(new BooleanFlag(Scope.PLAYER, "$metBaird"),
                        new BooleanFlag(Scope.ACADEMY_MARKET, "$gaTTB_completed")),
                        "$bairdWantsToTalk", "$bairdWillTalk", "$asebSayBairdWantsToTalk"),
                List.of()),
        entry("academy.GAKallichore", 1, "卡利科里档案", "$gaKA_ref",
                flags(List.of(new BooleanFlag(Scope.AZTLAN_RELAY, "$gaKA_installHack")),
                        "$gaKA_completed", "$gaKA_getHackHardware", "$gaKA_installHack", "$gaKA_retrieveArchive", "$gaKA_returnToAcademy", "$gaKA_talkToGargoyle", "$gaKA_visitArroyo"),
                List.of("gaKA_arroyoLeave1", "gaKA_gargoyleCont8", "gaKA_gargoyleOrderShuttle", "gaKA_return10a", "gaKA_return13b")),
        entry("academy.GAFindingCoureuse", 1, "寻找库鲁兹", "$gaFC_ref",
                globals("$gaFC_completed", "$gaFC_confrontArchon", "$gaFC_pickedBranchFikenhild", "$gaFC_pickedBranchProbes", "$gaFC_returnToAcademy", "$gaFC_searchIsirah", "$gaFC_visitCoureuse"),
                List.of("bairdIntro_scylla2choiceA", "bairdIntro_scylla2choiceB", "gaFC_BairdSwitchToFikenhildFinal", "gaFC_BairdSwitchToProbesFinal", "gaFC_fikenhildSiyavongSortOf2", "gaFC_laicailleEnd2", "gaFC_return14b", "gaFC_return9a")),
        entry("academy.GAProjectZiggurat", 1, "泽古拉特计划", "$gaPZ_ref",
                globals("$gaPZ_completed", "$gaPZ_missionCompleted", "$gaPZ_scannedZiggurat", "$gaPZ_goToRelaySystem", "$gaPZ_goToWell", "$gaPZ_sellBlackmail", "$gaPZ_soldBlackmail", "$gaPZ_talkToCallisto"),
                List.of("gaPZSellFakes2", "gaPZ_adminAstraia7", "gaPZ_calHamatsu6", "gaPZ_investigateRelay3")),
        entry("academy.GAAtTheGates", 1, "星门之际", "$gaATG_ref",
                flags(List.of(new BooleanFlag(Scope.EPIPHANY_MARKET, "$gaATG_findingLoke")),
                        "$gaATG_completed", "$gaATG_missionCompleted", "$gaATG_findingLoke", "$gaATG_firstJanusResults", "$gaATG_foundLoke", "$gaATG_foundZal", "$gaATG_getMissionFromCoureuse", "$gaATG_goTalkToDaud", "$gaATG_goTalkToYaribay", "$gaATG_goToDaudMeeting", "$gaATG_gotDaudDeal", "$gaATG_gotKantaToken", "$gaATG_gotLokeViaRaid", "$gaATG_gotZalViaRaid", "$gaATG_scannedSixGates", "$gaATG_useJanusPrototype"),
                List.of("gaATG_daudMeeting14", "gaATG_daudMeetingSetupEnd", "gaATG_returnAfterJanusFail8", "gaATG_returnLokeEnd")),
        entry("academy.GADetectHyperspaceOddity", 1, "超空间异常", "$gaDHO_ref",
                globals("$gaDHO_arrayFirstThenAbyss", "$gaDHO_arrayFirstThenElek", "$gaDHO_completed", "$gaDHO_declinedTwice", "$gaDHO_foundOneslaught", "$gaDHO_foundRock", "$gaDHO_gotCoordinates", "$gaDHO_gotScanPackage", "$gaDHO_playerMadeElekMad", "$gaDHO_foundArrayFirst", "$gaDHO_didInvite", "$gaDHO_elekMentionedPatron", "$gaDHO_rejectedOffer"),
                List.of("aDHO_mk1explore8interrupt2", "gaDHO_arrayEnd", "gaDHO_justFoundArrayEndAbyss", "gaDHO_justFoundArrayEndElek", "gaDHO_namelessRock2", "gaDHO_visitElekAltEnd")),
        entry("academy.GADataFromRuins", 2, "取得遗迹数据", "$gaData_ref",
                globals("$gaData_gaveCoordsToPirates", "$gaData_gotData"),
                List.of()),
        entry("academy.GADerelictArtifact", 2, "废船取物", "$gaDA_ref",
                globals("$gaDA_gotWidget", "$gaDA_piratesTookIt", "$gaDA_returnedWidget", "$gaDA_scavengerTookIt"),
                List.of("gaDA_continuePirates", "gaDA_continueScav")),
        entry("academy.GADeliverVIP", 2, "贵宾运输", "$gaVIP_ref",
                globals("$gaVIP_delivered", "$gaVIP_failed"),
                List.of()),
        entry("academy.GAProbePackage", 2, "回收探测器仪器包", "$gaProbe_ref",
                globals("$gaProbe_canReturn", "$gaProbe_finished"), List.of()),
        Map.entry("com.fs.starfarer.api.impl.campaign.missions.ANewHope", new Schema(4, "Volturn 之旅", "$anh_ref",
                globals("$anh_completed", "$anh_deliveredBoth", "$anh_deliveredKid", "$anh_handedOverEveryone", "$anh_handedOverRobedMan", "$anh_chargeMore"),
                List.of())),
        Map.entry("com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers", new Schema(4, "篡位者们", "$sdtu_ref",
                globals("$sdtu_completed", "$sdtu_deliverNews", "$sdtu_didPatrolTraitorTransfer", "$sdtu_didUmbraRaid", "$sdtu_emergencyIntercept", "$sdtu_oweARCfavor", "$sdtu_setCadenOffAboutMacario", "$sdtu_toldMacarioKnowLuddic",
                        "$sdtu_umbraAgentCoop", "$sdtu_umbraAgentCoopButLied", "$sdtu_gaveDoubleAgentToSD",
                        "$sdtu_liedToCadenAboutAgentToMacarioAlready", "$sdtu_enragedCaden"),
                List.of("sdtu_umbraTrickVIPending1", "sdtu_cadenAgentMacarioSecondLie", "sdtu_postCadenLuddic"))),
        Map.entry("com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols", new Schema(4, "伪像", "$bffi_ref",
                globals("$bffi_completed", "$bffi_goMeetMenesYaribay", "$bffi_gotPartyInvite", "$bffi_horusToParty", "$bffi_talkToUlmusPond", "$bffi_goTalkToHorus", "$bffi_talkToEngineer", "$bffi_followUlmusPond", "$bffi_investigatePatherStation", "$bffi_destroyedStationEarly", "$bffi_intendToSteal", "$bffi_arrestedKeepfaith"),
                List.of("bffi_mmBornDoSteal", "bffi_talkHorusPartyEnd", "bffi_onBoardEndPLhostile3c", "bffi_onBoardEndPLhostile4"))),
        Map.entry("com.fs.starfarer.api.impl.campaign.missions.luddic.LostOutpostCrewReturnLuddicFind", new Schema(4, "迷途羔羊", "$locrlf_ref",
                globals("$locrlf_foundHeretics", "$locrlf_completed"),
                List.of("locrlf_sayLookingFor"))),
        Map.entry("exerelin.campaign.intel.missions.remnant.RemnantM1", new Schema(11, "被俘核心", "$nex_remM1_ref",
                globals("$nex_remM1_seenMission", "$nex_remM1_completed"),
                List.of("nex_remM1_betray1"))),
        Map.entry("exerelin.campaign.intel.missions.remnant.RemnantLostScientist", new Schema(11, "文员困局", "$nex_remLostSci_ref",
                globals(),
                List.of("nex_remLostSci_inquireSeb4", "nex_remLostSci_inquireSpacer2", "nex_remLostSci_findScientist9Keep", "nex_remLostSci_findScientist9Destroy"))),
        Map.entry("exerelin.campaign.intel.missions.remnant.RemnantFragments", new Schema(11, "破碎之物", "$nex_remFragments_ref",
                globals(),
                List.of("nex_remFragments_engineerConvoEvacuate", "nex_remFragments_engineerConvoEvacuateAlt"))),
        Map.entry("exerelin.campaign.intel.missions.remnant.RemnantBrawl", new Schema(11, "一决雌雄", "$nex_remBrawl_ref",
                globals(),
                List.of("nex_remBrawl_scoutSendFalse"))),
        Map.entry("exerelin.campaign.intel.missions.remnant.RemnantSalvation", new Schema(11, "伟大救赎", "$nex_remSalvation_ref",
                globals("$nex_remSalvation_toldKnightsAboutMidnight"),
                List.of("nex_remSalvation_base14", "nex_remSalvation_siyavongQuestionRaiders", "nex_remSalvation_siyavongQuestionLoot"))),
        entry("SwordOfEventide", 4, "事件湖之剑", "$soe_ref",
                globals("$soe_completed"),
                List.of()),
        entry("AFavorForKanta", 4, "坎塔的请求", "$affk_ref",
                List.of(),
                List.of()),
        entry("RecoverAPlanetkiller", 4, "找回行星杀手", "$pk_ref",
                globals("$pk_completed", "$pk_nexusDataGained", "$pk_missionCompleted", "$pk_recovered"),
                List.of()),
        entry("luddic.LuddicPilgrimsPath", 4, "卢德朝圣", "$lpp_ref",
                globals("$lpp_completed", "$lpp_visitedAllShrines", "$lpp_visitedShrineBeholderStation",
                        "$lpp_visitedShrineJangala"),
                List.of()),
        entry("luddic.LuddicKnightErrant", 4, "游侠骑士", "$lke_ref",
                globals("$lke_completed", "$lke_missionCompleted", "$lke_contactBornanew", "$lke_contactRecruiter",
                        "$lke_contactVirens", "$lke_foundBornanew", "$lke_foundBornanew2", "$lke_gotBornanewLead",
                        "$lke_gotVirensContactFreebie", "$lke_helpedFakeBornanewDeath"),
                NativeKnightOptions.OPTIONS));
    static Schema schema(String className) {
        if("coop.career.CoopRemnantBrawl".equals(className))className="exerelin.campaign.intel.missions.remnant.RemnantBrawl";
        if (CoopAcademyRuinsMission.class.getName().equals(className)) {
            className = "com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins";
        }
        return MISSIONS.get(className);
    }

    private static List<BooleanFlag> globals(String... keys) {
        return Arrays.stream(keys).map(key -> new BooleanFlag(Scope.GLOBAL, key)).toList();
    }

    private static List<BooleanFlag> flags(List<BooleanFlag> scoped, String... globalKeys) {
        var flags = new ArrayList<>(scoped);
        flags.addAll(globals(globalKeys));
        return List.copyOf(flags);
    }

    private static Map.Entry<String, Schema> entry(String name,int group,String label,String ref,
                                                   List<BooleanFlag> flags,List<String> options) {
        return Map.entry("com.fs.starfarer.api.impl.campaign.missions."+name, new Schema(group,label,ref,flags,options));
    }
    static final Map<String, String> LABELS = defaultLabels();

    private static Map<String, String> defaultLabels() {
        var labels = new HashMap<>(Map.ofEntries(
            Map.entry("aDHO_mk1explore8interrupt2", "Continue"),
            Map.entry("bairdIntro_scylla2choiceA", "选择探索路线"),
            Map.entry("bairdIntro_scylla2choiceB", "选择外交路线"),
            Map.entry("gaATG_daudMeeting14", "Continue"),
            Map.entry("gaATG_daudMeetingSetupEnd", "Continue"),
            Map.entry("gaATG_returnAfterJanusFail8", "Continue"),
            Map.entry("gaATG_returnLokeEnd", "Continue"),
            Map.entry("gaDA_continuePirates", "Continue"),
            Map.entry("gaDA_continueScav", "Continue"),
            Map.entry("nex_remLostSci_findScientist9Keep", "保留研究论文"),
            Map.entry("nex_remLostSci_findScientist9Destroy", "销毁研究论文"),
            Map.entry("gaDHO_arrayEnd", "Continue"),
            Map.entry("gaDHO_justFoundArrayEndAbyss", "Why wait? Go straight to the coordinates in the Abyss"),
            Map.entry("gaDHO_justFoundArrayEndElek", "Talk to Academician Elek at the Galatia Academy first"),
            Map.entry("gaDHO_namelessRock2", "gaDHO_namelessRock2"),
            Map.entry("gaDHO_visitElekAltEnd", "Continue"),
            Map.entry("gaData_get", "取得遗迹数据"),
            Map.entry("gaFC_BairdSwitchToFikenhildFinal", "改为调查菲肯希尔德"),
            Map.entry("gaFC_BairdSwitchToProbesFinal", "改为调查探测器"),
            Map.entry("gaFC_fikenhildSiyavongSortOf2", "\"No, but it seems like what people like to hear.\""),
            Map.entry("gaFC_laicailleEnd2", "Continue"),
            Map.entry("gaFC_return14b", "Continue"),
            Map.entry("gaFC_return9a", "Continue"),
            Map.entry("gaKA_arroyoLeave1", "Continue"),
            Map.entry("gaKA_gargoyleCont8", "Continue"),
            Map.entry("gaKA_gargoyleOrderShuttle", "Order a shuttle to pick up Gargoyle"),
            Map.entry("gaKA_return10a", "Continue"),
            Map.entry("gaKA_return13b", "Continue"),
            Map.entry("gaPZSellFakes2", "\"Oh no. Anything but that. Transmitting now.\""),
            Map.entry("gaPZ_adminAstraia7", "Continue"),
            Map.entry("gaPZ_calHamatsu6", "Continue"),
            Map.entry("gaPZ_investigateRelay3", "Continue")));
        labels.put("sdtu_umbraTrickVIPending1", "答应欠抵抗组织一次人情");
        labels.put("sdtu_cadenAgentMacarioSecondLie", "继续向凯登隐瞒情况");
        labels.put("sdtu_postCadenLuddic", "向马卡里奥谈起卢德信仰");
        labels.put("bffi_mmBornDoSteal", "选择窃取圣物");
        labels.put("bffi_talkHorusPartyEnd", "与霍鲁斯确认宴会邀请");
        labels.put("bffi_onBoardEndPLhostile3c", "前往会见雅里贝");
        labels.put("bffi_onBoardEndPLhostile4", "前往会见雅里贝");
        labels.put("locrlf_sayLookingFor", "向遇到的舰队询问失踪人员");
        labels.put("nex_remM1_betray1", "询问交出核心的另一种选择");
        labels.put("nex_remLostSci_inquireSeb4", "向塞贝斯蒂安询问刘的下落");
        labels.put("nex_remLostSci_inquireSpacer2", "记录船员给出的行星线索");
        labels.put("nex_remFragments_engineerConvoEvacuate", "要求撤离人员");
        labels.put("nex_remFragments_engineerConvoEvacuateAlt", "确认撤离人员");
        labels.put("nex_remBrawl_scoutSendFalse", "向对方传送错误侦察报告");
        labels.put("nex_remSalvation_base14", "转入调查线索阶段");
        labels.put("nex_remSalvation_siyavongQuestionRaiders", "询问袭击者");
        labels.put("nex_remSalvation_siyavongQuestionLoot", "询问战利品");
        labels.putAll(NativeStoryOptionLabels.knightDefaults());
        return Map.copyOf(labels);
    }
    private NativeStorySchema() {}
}
