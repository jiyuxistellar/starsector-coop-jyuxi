package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.intel.SystemBountyManager;
import com.fs.starfarer.api.impl.campaign.tutorial.TutorialMissionIntel;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopPersonalReputation;
import coop.seed.CoopSeedSync;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/** The personal Jangala courier stage remains available after Galatia reopens or the fleet is restored. */
public final class CoopGalatiaReport {
    private static final String SAVE="coop.career.galatiaReport.v1";
    private static final String BOUNTY="galatiaReportBounties";
    private static final String MESSAGE="galatiaReport";
    private static final String MARKET="jangala";
    private static final String PENDING="PENDING";
    private static final String DONE="DONE";

    private record Report(String actor,String contact,String stage) {
        Report at(String next) {return new Report(actor,contact,next);}
        Map<String,String> wire() {return Map.of("actor",actor,"contact",contact,"stage",stage);}
        static Report read(Object data) {
            if (!(data instanceof Map<?,?> row) || !row.keySet().equals(java.util.Set.of("actor","contact","stage"))
                    || !(row.get("actor") instanceof String actor) || actor.isBlank() || actor.length()>160
                    || !(row.get("contact") instanceof String contact) || contact.isBlank() || contact.length()>160
                    || !(row.get("stage") instanceof String stage) || !List.of(PENDING,DONE).contains(stage)) return null;
            return new Report(actor,contact,stage);
        }
    }

    private static Report local(SectorAPI sector) {
        var report=Report.read(sector.getPersistentData().get(SAVE));
        return report!=null && report.actor().equals(CoopSeedSync.currentLocalPlayerId())?report:null;
    }

    private static MarketAPI originalMarket(SectorAPI sector) {
        var system=sector.getStarSystem("Corvus");
        var world=system==null?null:system.getEntityById(MARKET);
        var market=world==null?null:world.getMarket();
        return market!=null && MARKET.equals(market.getId()) && Factions.HEGEMONY.equals(market.getFactionId())
                && market.isInEconomy() && market.getCommDirectory()!=null && sector.getEconomy()!=null
                && sector.getEconomy().getMarket(MARKET)==market ? market:null;
    }

    private static boolean official(MarketAPI market,PersonAPI person) {
        return person!=null && person.getFaction()==market.getFaction() && person.getMemoryWithoutUpdate()!=null
                && person.getId()!=null && !person.getId().isBlank() && Ranks.POST_STATION_COMMANDER.equals(person.getPostId())
                && market.getCommDirectory().getEntryForPerson(person)!=null;
    }

    private static TutorialMissionIntel nativeReport(SectorAPI sector,PersonAPI commander) {
        var world=sector.getMemoryWithoutUpdate();
        if (world==null || !"DELIVER_REPORT".equals(world.getString(TutorialMissionIntel.TUT_STAGE))
                || !commander.getMemoryWithoutUpdate().getBoolean("$tut_jangalaContact") || sector.getIntelManager()==null
                || !(commander.getMemoryWithoutUpdate().get("$tut_eventRef") instanceof TutorialMissionIntel mission)
                || mission.getClass()!=TutorialMissionIntel.class || !sector.getIntelManager().hasIntel(mission)
                || mission.isEnding() || mission.isEnded()) return null;
        return mission;
    }

    public static Map<String,String> capture(SectorAPI sector) {
        if (sector==null || Global.getSector()!=sector) return Map.of();
        var existing=local(sector);
        if (existing!=null) {
            var player=sector.getPlayerMemoryWithoutUpdate();
            return player!=null && player.getBoolean("$finishedTutorial")?existing.at(DONE).wire():existing.wire();
        }
        String actor=CoopSeedSync.currentLocalPlayerId();
        var market=originalMarket(sector);
        if (actor.isBlank() || market==null) return Map.of();
        for (var entry:market.getCommDirectory().getEntriesCopy()) {
            if (entry.getEntryData() instanceof PersonAPI person && official(market,person) && nativeReport(sector,person)!=null)
                return new Report(actor,person.getId(),PENDING).wire();
        }
        return Map.of();
    }

    public static void restore(SectorAPI sector,Object raw,String owner,boolean undo) {
        if (raw==null || raw instanceof Map<?,?> empty && empty.isEmpty()) {
            if (undo) sector.getPersistentData().remove(SAVE);
            return;
        }
        var restored=Report.read(raw);
        String localOwner=CoopSeedSync.currentLocalPlayerId();
        if (restored==null || !restored.actor().equals(owner) || !localOwner.isBlank() && !localOwner.equals(owner))
            throw new IllegalArgumentException("加拉提亚报告归档与本席位不符");
        var current=local(sector);
        if (undo || current==null || DONE.equals(restored.stage()) && !DONE.equals(current.stage()))
            sector.getPersistentData().put(SAVE,restored.wire());
    }

    public static boolean rule(InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,boolean complete) {
        return rule(dialog,scopes,complete,market->SystemBountyManager.getInstance().addOrResetBounty(market));
    }

    static boolean rule(InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,boolean complete,Consumer<MarketAPI> award) {
        var sector=Global.getSector();
        if (sector==null || dialog==null || dialog.getInteractionTarget()==null || scopes==null) return false;
        var target=dialog.getInteractionTarget();
        var market=originalMarket(sector);
        var contact=target.getActivePerson();
        String actor=CoopSeedSync.currentLocalPlayerId();
        if (actor.isBlank() || market==null || target.getMarket()!=market || !official(market,contact)
                || scopes.get(MemKeys.LOCAL)!=contact.getMemoryWithoutUpdate()) return false;
        var mission=nativeReport(sector,contact);
        var existing=local(sector);
        var player=sector.getPlayerMemoryWithoutUpdate();
        if (existing!=null && DONE.equals(existing.stage()) || player!=null && player.getBoolean("$finishedTutorial")) {
            if (mission==null) return false;
            if (complete && nativeFinish(dialog,scopes,mission)) continuation(dialog);
            return true;
        }
        var report=mission!=null?new Report(actor,contact.getId(),PENDING):existing;
        if (report==null || mission==null && !sameOfficer(market,contact,report.contact())) return false;
        if (!complete) return true;
        sector.getPersistentData().put(SAVE,report.wire());
        String receipt=CareerBoard.hash(actor+"|"+RoomStoryUnlocks.campaign(sector.getPersistentData())+"|galatia-report");
        String faction=CoopPersonalReputation.applyFaction(sector,actor,receipt+".faction",receipt,Factions.HEGEMONY,.05f,RepLevel.COOPERATIVE);
        String person=CoopPersonalReputation.applyPerson(sector,actor,receipt+".person",receipt,contact,.10f,RepLevel.COOPERATIVE);
        if (!"APPLIED".equals(faction) || !"APPLIED".equals(person)) {
            dialog.getTextPanel().addPara("报告已保留，当前无法核对交付回执。");
            dialog.getOptionPanel().clearOptions();
            dialog.getOptionPanel().addOption("切断通讯", "cutCommLinkPolite");
            return false;
        }
        if (mission!=null && !nativeFinish(dialog,scopes,mission)) return false;
        sector.getPersistentData().put(SAVE,report.at(DONE).wire());
        if (mission==null && !CoopCareerIntel.replicaSector(sector)) award.accept(market);
        dialog.getTextPanel().addPara("空间站指挥官已收下加拉提亚的报告。");
        continuation(dialog);
        return true;
    }

    private static boolean nativeFinish(InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,TutorialMissionIntel mission) {
        return mission.callEvent(null,dialog,Misc.tokenize("reportDelivered"),scopes);
    }

    private static void continuation(InteractionDialogAPI dialog) {
        dialog.getOptionPanel().clearOptions();
        dialog.getOptionPanel().addOption("接下来该怎么做？","tutReport1");
    }

    static boolean sameOfficer(MarketAPI market,PersonAPI officer,String savedContact) {
        if (savedContact.equals(officer.getId())) return true;
        var persons=market.getCommDirectory().getEntriesCopy().stream().map(entry->entry.getEntryData())
                .filter(PersonAPI.class::isInstance).map(PersonAPI.class::cast).toList();
        // A rebuilt core system can give the original station-command post a new generated person ID.
        return persons.stream().noneMatch(p->savedContact.equals(p.getId()))
                && persons.stream().filter(p->official(market,p)).distinct().toList().equals(List.of(officer));
    }

    static void write(SectorAPI sector,Map<String,Object> message) {
        var report=local(sector);
        String campaign=RoomStoryUnlocks.campaign(sector.getPersistentData());
        if (report!=null && DONE.equals(report.stage()) && !campaign.isBlank())
            message.put(MESSAGE,Map.of("campaign",campaign,"report",report.wire()));
    }

    static void receive(SectorAPI sector,String actor,Map<String,Object> message) {
        receive(sector,actor,message,market->SystemBountyManager.getInstance().addOrResetBounty(market));
    }

    static void receive(SectorAPI sector,String actor,Map<String,Object> message,Consumer<MarketAPI> award) {
        String campaign=RoomStoryUnlocks.campaign(sector.getPersistentData());
        if (campaign.isBlank() || !(message.get(MESSAGE) instanceof Map<?,?> payload) || !campaign.equals(payload.get("campaign"))) return;
        var report=Report.read(payload.get("report"));
        if (report==null || !actor.equals(report.actor()) || !DONE.equals(report.stage())) return;
        var place=originalMarket(sector);
        if (place==null || place.getCommDirectory().getEntriesCopy().stream().noneMatch(entry->
                entry.getEntryData() instanceof PersonAPI p && official(place,p) && sameOfficer(place,p,report.contact()))) return;
        var receipt=CareerBoard.table(sector.getPersistentData(),BOUNTY);
        String key=CareerBoard.hash(campaign+"|"+actor);
        if (receipt.containsKey(key)) return;
        award.accept(place);
        receipt.put(key,report.contact());
    }

    private CoopGalatiaReport() {}
}
