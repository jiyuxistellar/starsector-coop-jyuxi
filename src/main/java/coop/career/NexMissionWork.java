package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import coop.util.CoopLog;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.LongSupplier;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** The base game can load this entry point without any Nex classes. */
interface NexMissionWork {
    String PREFIX = "nexMission.";
    String MARKET_INVASION = PREFIX + "marketInvasion.";
    String LEGACY_LANDING_CARGO = "legacyLandingCargo";
    default void observeLegacyLandingCargo(String actor, Object inventory) { }
    String GROUND_TUTORIAL = PREFIX + "groundTutorial";
    String GROUND_TUTORIAL_GUIDE = PREFIX + "groundTutorialGuide";
    String GROUND_TUTORIAL_PORT = "ilm";
    String TUTORIAL_MARINES = "nexTutorialMarines";
    String STATION_ABANDON = "stationAbandon";
    String LOST_SCIENTIST = "nex_remLostSci";
    String REMNANT_FRAGMENTS = "nex_remFragments";
    String REMNANT_BRAWL = "nex_remBrawl";
    String REMNANT_SALVATION = "nex_remSalvation";
    Set<String> IDS = Set.of("nex_buildStation","nex_supReb","nex_conquest","nex_gbTut","nex_omegaWep","nex_sellAICore","nex_dcom","tabo",
            NativeDeadDrops.REMNANT_ID,LOST_SCIENTIST,REMNANT_FRAGMENTS,REMNANT_BRAWL,REMNANT_SALVATION);
    Map<String,String> CONTACT_ACCEPT_OPTIONS = Map.of(
            "nex_remFragments_accept",REMNANT_FRAGMENTS,
            "nex_remBrawl_accept",REMNANT_BRAWL,
            "nex_remSalvation_accept",REMNANT_SALVATION);
    Map<String,String> ENDING_OPTIONS = Map.ofEntries(
            Map.entry("nex_remM1_buyCores4","nex_remM1"),
            Map.entry("nex_remM1_returnDissonantAccept","nex_remM1"),
            Map.entry("nex_remM1_returnDissonantEnd","nex_remM1"),
            Map.entry("nex_remM1_returnDissonantRefuse","nex_remM1"),
            Map.entry("nex_remM1_betray2","nex_remM1"),
            Map.entry("coopNexCaptiveRaid","nex_remM1"),
            Map.entry("nex_remFragments_return_explanation3","nex_remFragments"),
            Map.entry("nex_remLostSci_returnTowering3NoPaper","nex_remLostSci"),
            Map.entry("nex_remLostSci_returnTowering3NoPaperLie","nex_remLostSci"),
            Map.entry("nex_remLostSci_returnTowering4Submit","nex_remLostSci"),
            Map.entry("nex_remLostSci_returnMidnight3HavePaper","nex_remLostSci"),
            Map.entry("nex_remLostSci_returnMidnight3NoPaper","nex_remLostSci"),
            Map.entry("nex_remLostSci_returnMidnight3NoPaperLie","nex_remLostSci"),
            Map.entry("nex_remSalvation_base14",REMNANT_SALVATION),
            Map.entry("nex_remSalvation_askForArroyoCommsID",REMNANT_SALVATION),
            Map.entry("nex_remSalvation_arroyo15",REMNANT_SALVATION),
            Map.entry("nex_remSalvation_battle1After6",REMNANT_SALVATION),
            Map.entry("nex_remSalvation_return6NoHelp",REMNANT_SALVATION),
            Map.entry("nex_remSalvation_knightPreBattle",REMNANT_SALVATION),
            Map.entry("nex_remSalvation_epilogue2","nex_remSalvation"));
    List<CareerBoard.Card> cards(String actor);
    String execute(String actor, CareerBoard.Card card, String option);
    boolean managed(Object mission);
    List<String> assignedEndings();
    Map<String,Object> governmentState(String actor,Map<String,Object> msg);
    Map<String,Object> stabilityState(String actor,Map<String,Object> msg);
    Map<String,Object> fragmentsState(String actor,Object deployment);
    Map<String,Object> decivState(String actor);
    void advance();
    void release();
    void contact(String actor, Map<String,Object> message);
    void raid(String actor, coop.colony.CoopRaidOutcomeSync.Outcome result);

    static NexMissionWork load(SectorAPI sector, String host, CareerTransfers transfers,
                               BiPredicate<String,String> dock, Supplier<Map<String,String>> participants, NexGuestInvasions invasions,
                               Predicate<String> connected, LongSupplier now, LongSupplier grace) {
        if (!NexInvasionReceipts.enabled(sector)) return null;
        try {
            return new NexPrivateMissions(sector,host,transfers,dock,participants,invasions,connected,now,grace);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(NexMissionWork.class,"Nex personal contracts unavailable",ex);
            return null;
        }
    }

    static boolean contactAcceptOption(String option) {
        return "contact_accept".equals(option) || option!=null && CONTACT_ACCEPT_OPTIONS.containsKey(option);
    }

    static Object dialogMission(com.fs.starfarer.api.campaign.InteractionDialogAPI dialog,
                                Map<String,com.fs.starfarer.api.campaign.rules.MemoryAPI> scopes,String option) {
        if (dialog==null || scopes==null || option==null || dialog.getInteractionTarget()==null) return null;
        if(option.startsWith("nex_blueprintSwap") && NexInvasionReceipts.enabled(com.fs.starfarer.api.Global.getSector()) && NexPrismExchange.desk(option,dialog.getInteractionTarget()))
            return new NexPrismExchange.Counter(dialog.getInteractionTarget().getMarket());
        if (option.startsWith("nex_") && NexInvasionReceipts.enabled(com.fs.starfarer.api.Global.getSector())
                && NexColonyAdministration.stock(option,dialog.getInteractionTarget())) return new NexColonyAdministration.Confirmation(dialog.getInteractionTarget());
        if (NexStabilityPackages.CHOICE.equals(option) && NexInvasionReceipts.enabled(com.fs.starfarer.api.Global.getSector())
                && NexStabilityPackages.stock(option,dialog.getInteractionTarget()))return dialog.getInteractionTarget();
        if (("nex_supplyInsurgency".equals(option) || "nex_supplyCounterInsurgency".equals(option))
                && NexInvasionReceipts.enabled(com.fs.starfarer.api.Global.getSector())
                && NexRebellionSupply.stock(option,dialog.getInteractionTarget())) return dialog.getInteractionTarget();
        if (NexDecivView.stockChoice(dialog.getInteractionTarget(),option))return dialog.getInteractionTarget();
        var local=scopes.get(com.fs.starfarer.api.campaign.rules.MemKeys.LOCAL);
        if ("contact_acceptBar".equals(option)) return local!=null && NexInvasionReceipts.enabled(com.fs.starfarer.api.Global.getSector())
                ? NexBarContracts.local(dialog,local.getString("$missionId")) : null;
        var entity=dialog.getInteractionTarget().getMemoryWithoutUpdate();
        if("mpm_deliver".equals(option) && local!=null && local.get("$mpm_eventRef") instanceof com.fs.starfarer.api.impl.campaign.intel.ProcurementMissionIntel legacy)
            return legacy;
        if(Set.of("hijack_op1","hijack_op2","hijack_op3").contains(option)){
            var hull=CareerContactHulls.dialogOffer(dialog,"hijack");if(hull!=null)return hull;
        }
        Object value=null;
        if (contactAcceptOption(option) || "nex_omegaWep_view".equals(option)) {
            if (local==null || dialog.getInteractionTarget().getActivePerson()==null) return null;
            String id=local.getString("$missionId");
            if("contact_accept".equals(option)){var hull=CareerContactHulls.dialogOffer(dialog,id);if(hull!=null)return hull;}
            if (id==null || !IDS.contains(id) || "nex_omegaWep_view".equals(option) && !"nex_omegaWep".equals(id)) return null;
            String custom=CONTACT_ACCEPT_OPTIONS.get(option);
            if (custom!=null && !custom.equals(id)) return null;
            var hub=BaseMissionHub.get(dialog.getInteractionTarget().getActivePerson());
            if (hub instanceof BaseMissionHub h && h.getOfferedMissions()!=null)
                value=h.getOfferedMissions().stream().filter(m->id.equals(m.getMissionId())).findFirst().orElse(null);
        } else if ("nex_buildStation_builderFleetDeliver".equals(option) && entity!=null) value=entity.get("$nex_buildStation_ref");
        else if (option.startsWith("nex_buildStation_interceptHail_") && entity!=null) value=entity.get("$nex_buildStation_ref");
        else if ("nex_supReb_deliver".equals(option) && local!=null) value=local.get("$nex_supReb_ref");
        else if (Set.of("nex_gbTut_diamondConvo5Post","nex_gbTut_diamondPostConvoEnd","nex_gbTut_diamondPostConvoExit").contains(option)) {
            var global=scopes.get(com.fs.starfarer.api.campaign.rules.MemKeys.GLOBAL);
            if (global!=null) value=global.get("$nex_gbTut_ref");
        }
        if (ENDING_OPTIONS.containsKey(option)) {
            var global=scopes.get(com.fs.starfarer.api.campaign.rules.MemKeys.GLOBAL);
            String id=ENDING_OPTIONS.get(option);
            if (global==null || !(global.get("$"+id+"_ref") instanceof com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission mission)
                    || !id.equals(mission.getMissionId())) return null;
            return mission;
        }
        if (NexInvasionReceipts.enabled(com.fs.starfarer.api.Global.getSector()) && NexFragmentsField.stock(option)) {
            var global=scopes.get(com.fs.starfarer.api.campaign.rules.MemKeys.GLOBAL);
            return global==null?null:global.get(NexFragmentsField.REF);
        }
        return value instanceof com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission m
                && m.getMissionId()!=null && IDS.contains(m.getMissionId())
                && (!NativeDeadDrops.REMNANT_ID.equals(m.getMissionId()) || NativeDeadDrops.remnant(m))
                && (!LOST_SCIENTIST.equals(m.getMissionId()) || "exerelin.campaign.intel.missions.remnant.RemnantLostScientist".equals(m.getClass().getName()))
                && (!REMNANT_FRAGMENTS.equals(m.getMissionId()) || "exerelin.campaign.intel.missions.remnant.RemnantFragments".equals(m.getClass().getName()))
                && (!REMNANT_BRAWL.equals(m.getMissionId()) || "coop.career.CoopRemnantBrawl".equals(m.getClass().getName()))
                && (!REMNANT_SALVATION.equals(m.getMissionId()) || "exerelin.campaign.intel.missions.remnant.RemnantSalvation".equals(m.getClass().getName()))
                && (!"tabo".equals(m.getMissionId()) || "exerelin.campaign.intel.missions.Nex_TacticallyBombardColony".equals(m.getClass().getName())) ? m : null;
    }
    static boolean fragmentsSalvagePending(SectorAPI sector,String id) {
        return NexInvasionReceipts.enabled(sector) && NexFragmentsField.locked(sector,id);
    }

    static void writeStationInterception(SectorAPI sector,List<CareerBoard.Card> cards,Map<String,Object> message) {
        if (NexInvasionReceipts.enabled(sector)) NexStationInterception.advertise(sector,cards,message);
    }

    static void writeContact(SectorAPI sector, Map<String,Object> message) {
        if (!NexInvasionReceipts.enabled(sector)) return;
        var ui=sector.getCampaignUI();
        var dialog = ui==null?null:ui.getCurrentInteractionDialog();
        NexBarContracts.advertise(dialog,message);
        NexGroundTutorialOffer.advertise(dialog,message);
        var site = dialog == null ? null : dialog.getInteractionTarget();
        var person = site == null ? null : site.getActivePerson();
        if (person == null || person.getId() == null || person.getMarket() != site.getMarket()
                || !(BaseMissionHub.get(person) instanceof BaseMissionHub hub) || hub.getPerson() != person
                || person.getMemoryWithoutUpdate().getBoolean(BaseMissionHub.CONTACT_SUSPENDED)
                || hub.getOfferedMissions() == null) return;
        var offers = hub.getOfferedMissions().stream().map(m -> m.getMissionId()).filter(id -> id!=null && IDS.contains(id)).distinct().toList();
        if (offers.isEmpty()) return;
        message.put("nexContact",person.getId());
        message.put("nexContactOffers",offers);
        if (offers.contains("nex_sellAICore")) {
            var original = person.getMemoryWithoutUpdate().get("$nex_sellAICore_ref");
            var sale = hub.getOfferedMissions().contains(original) ? NexCoreSale.read(original) : null;
            if (sale != null) message.put("nexCoreQuote", sale.fingerprint());
        }
        if (offers.contains("nex_omegaWep")) {
            var offer = person.getMemoryWithoutUpdate().get("$nex_omegaWep_ref");
            if (offer != null && hub.getOfferedMissions().contains(offer)) {
                try {
                    if ("exerelin.campaign.intel.missions.remnant.OmegaWeapons".equals(offer.getClass().getName())) {
                        var catalog = offer.getClass().getDeclaredField("weapons");
                        if (catalog.trySetAccessible() && catalog.get(offer) instanceof List<?> items && items.size() <= 3)
                            message.put("nexOmegaItems", List.copyOf(items));
                    }
                } catch (ReflectiveOperationException ignored) { /* An unreadable offer cannot be purchased. */ }
            }
        }
    }
}
