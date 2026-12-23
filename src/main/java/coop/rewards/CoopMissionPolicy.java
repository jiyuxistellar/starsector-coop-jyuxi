package coop.rewards;

import java.util.Map;
import java.util.Set;

/** Explicit native reward-component policy. Narrative context alone does not prohibit scalar rewards. */
public final class CoopMissionPolicy {
    public enum Kind {
        BOUNTY("联合赏金已完成，获得奖励"),EXPLORATION("联合探查已完成，获得奖励"),
        CARGO("顺丰快递，使命必达"),PASSENGERS("顺风车？已到达？"),
        MILITARY("蹦蹦炸弹"),STORY_REWARD("联合任务已完成，获得奖励"),INFORMATION("联合情报已更新"),PRIVATE("");
        public final String message;Kind(String message){this.message=message;}
        public boolean sharedReward(){return this!=PRIVATE&&this!=INFORMATION;}
    }
    public enum Component { CREDITS, EXPERIENCE, PROGRESSION_ITEM, ABILITY_UNLOCK, STORY_PROGRESS }
    private static final String M="com.fs.starfarer.api.impl.campaign.missions.",I="com.fs.starfarer.api.impl.campaign.intel.";
    private static final String REMNANT_DEAD_DROP = "exerelin.campaign.intel.missions.remnant.RemnantDeadDropMission";
    private static final Map<String,Kind> POLICIES=Map.ofEntries(
        e(M+"academy.GATransverseJump",Kind.STORY_REWARD),e(M+"academy.GAReturnHamatsu",Kind.STORY_REWARD),
        e(M+"cb.MilitaryCustomBounty",Kind.BOUNTY),e(M+"cb.UnderworldCustomBounty",Kind.BOUNTY),
        e(I+"SurveyPlanetMissionIntel",Kind.EXPLORATION),e(I+"AnalyzeEntityMissionIntel",Kind.EXPLORATION),
        e(M+"academy.GABuyArtifact",Kind.EXPLORATION),e(M+"academy.GADataFromRuins",Kind.EXPLORATION),e(M+"academy.GADerelictArtifact",Kind.EXPLORATION),
        e("coop.career.CoopAcademyRuinsMission",Kind.EXPLORATION),
        e(M+"academy.GACelestialObject",Kind.EXPLORATION),e(M+"academy.GAProbePackage",Kind.EXPLORATION),e(M+"academy.GAOutpost",Kind.PASSENGERS),
        e(I+"bar.events.DeliveryMissionIntel",Kind.CARGO),e(I+"ProcurementMissionIntel",Kind.CARGO),e(M+"ProcurementMission",Kind.CARGO),e(M+"SmugglingMission",Kind.CARGO),e(M+"DeadDropMission",Kind.CARGO),
        e(REMNANT_DEAD_DROP, Kind.CARGO),
        e(M+"LuddicPilgrimTransport",Kind.PASSENGERS),e(M+"AngryVIPTransport",Kind.PASSENGERS),e(M+"MercsOnTheRun",Kind.PASSENGERS),
        e(M+"academy.GADeliverVIP",Kind.PASSENGERS),e(M+"academy.GARansomResearcher",Kind.PASSENGERS),e(M+"ExtractionMission",Kind.PASSENGERS),
        e(M+"SpySatDeployment",Kind.MILITARY),e(M+"JailbreakMission",Kind.PASSENGERS),
        e(M+"DisruptCompetitorMission",Kind.MILITARY),e(M+"DisruptHeavyIndustry",Kind.MILITARY),e(M+"DisruptSpaceport",Kind.MILITARY),
        e(M+"TacticallyBombardColony",Kind.MILITARY),e(M+"RaidSecretOutpostMission",Kind.MILITARY),
        e(M+"CommodityProductionMission",Kind.PRIVATE),e(M+"CustomProductionContract",Kind.PRIVATE),e(M+"HijackingMission",Kind.PRIVATE),e(M+"SecurityCodes",Kind.PRIVATE),
        e(M+"HandMeDownFreighter",Kind.PRIVATE),e(M+"SurplusShipHull",Kind.PRIVATE),e(M+"CheapCommodityMission",Kind.PRIVATE),
        e(M+"BlueprintIntel",Kind.INFORMATION),e(M+"RuinsDataSwapMission",Kind.INFORMATION));
    // Narrative classification is descriptive, not a blacklist. Only individually audited native
    // monetary completion paths enter POLICIES; progression objects and abilities stay native.
    private static final Set<String> STORY=Set.of(
        M+"academy.GATransverseJump",M+"academy.GATalkToSebestyen",M+"academy.GAIntro",M+"academy.GAIntro2",
        M+"academy.GATalkToBaird",M+"academy.GAKallichore",M+"academy.GAFindingCoureuse",M+"academy.GAProjectZiggurat",
        M+"academy.GAReturnHamatsu",M+"academy.GAAtTheGates",M+"academy.GADetectHyperspaceOddity",
        M+"SwordOfEventide",M+"ANewHope",M+"AFavorForKanta",M+"RecoverAPlanetkiller",M+"askonia.TheUsurpers",
        M+"luddic.LostOutpostCrewReturnLuddicFind",M+"luddic.LuddicPilgrimsPath",M+"luddic.LuddicKnightErrant",M+"luddic.BornanewFilesFalseIdols");
    private static final Set<String> PERSONAL_COMMANDS=Set.of(
        "com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AICores",
        "com.fs.starfarer.api.impl.campaign.rulecmd.Nex_AICores",
        "com.fs.starfarer.api.impl.campaign.rulecmd.CoopAICoreTurnIn");
    private static final Map<String,String> SPECS=Map.ofEntries(
        spec("academy.GATransverseJump","gaTJ"),spec("academy.GAReturnHamatsu","gaRH"),spec("academy.GABuyArtifact","gaBA"),spec("academy.GADataFromRuins","gaData"),spec("academy.GADerelictArtifact","gaDA"),spec("academy.GACelestialObject","gaCO"),
        Map.entry("coop.career.CoopAcademyRuinsMission","gaData"), spec("academy.GAProbePackage","gaProbe"),spec("academy.GADeliverVIP","gaVIP"),spec("academy.GAOutpost","gaOp"),spec("academy.GARansomResearcher","gaRR"),
        spec("cb.MilitaryCustomBounty","mcb"),spec("cb.UnderworldCustomBounty","ucb"),spec("ProcurementMission","proCom"),
        spec("SpySatDeployment","ssat"),spec("JailbreakMission","jabr"),spec("ExtractionMission","extr"),spec("DisruptCompetitorMission","dcom"),
        spec("DisruptHeavyIndustry","dhi"),spec("DisruptSpaceport","dsp"),spec("TacticallyBombardColony","tabo"),spec("SmugglingMission","smug"),
        spec("DeadDropMission","ddro"),spec("BlueprintIntel","sitm"),spec("RuinsDataSwapMission","rdsm"),spec("RaidSecretOutpostMission","rsom"),
        Map.entry(REMNANT_DEAD_DROP, "nex_ddroRem"),
        spec("luddic.LostOutpostCrewReturnLuddicFind","locrlf"));
    private static Map.Entry<String,String> spec(String name,String id){return Map.entry(M+name,id);}
    public static boolean isStoryTask(String name){return STORY.contains(name);}
    public static Set<String> storyTasks(){return STORY;}
    public static boolean isPersonalCommand(String name){return PERSONAL_COMMANDS.contains(name);}
    /** Known contact mission specs must match their audited native contract. Bar-only missions
     * without a person_missions.csv spec remain restricted to their exact allowlisted class. */
    public static boolean acceptsSpec(String name,String id){if(isPersonalCommand(name)||!POLICIES.containsKey(name))return false;String expected=SPECS.get(name);return expected==null||expected.equals(id);}
    private static Map.Entry<String,Kind> e(String name,Kind kind){return Map.entry(name,kind);}
    public static Kind forClass(String name){return POLICIES.get(name);}
    public static boolean sharesComponent(String name,Component component){Kind policy=forClass(name);return policy!=null&&policy.sharedReward()&&(component==Component.CREDITS||component==Component.EXPERIENCE);}
    /** Task grants must never carry serialized story cargo, abilities, skills or next-stage flags. */
    public static Set<String> forbiddenGrantFields(){return Set.of("items","cargo","cargoOnSuccess","progressionItems","abilities","ability","skills","storyFlags","nextMission","storyPoints","unlocks","ships");}
    public static Map<String,Kind> supported(){return POLICIES;}
    /** Legacy delivery's payment includes the sender's refundable deposit. Share the fee only. */
    public static int netDeliveryReward(int payment,int deposit){if(payment<0||deposit<0||deposit>payment)throw new IllegalArgumentException("delivery payment/deposit");return payment-deposit;}
    private CoopMissionPolicy(){}
}
