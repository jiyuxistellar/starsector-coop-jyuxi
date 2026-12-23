package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GATalkToSebestyen;
import java.util.Map;

/** A personal contact view. No local mission, stage trigger, ability or reputation award. */
final class AcademyReception {
    private static final String KEY="academyReception";
    private static final String DONE="academyReceptionDone";
    private static MarketAPI station(SectorAPI sector) {
        var site=sector.getEntityById(AcademyMainStory.STATION);
        if(site==null || !site.isAlive() || !AcademyMainStory.STATION.equals(site.getId()))return null;
        var market=site.getMarket();
        if(market==null || !CoopKallichoreAction.ACADEMY_MARKET.equals(market.getId())
                || market.getPrimaryEntity()!=site || market.getCommDirectory()==null
                || sector.getImportantPeople()==null || market.getMemoryWithoutUpdate()==null)return null;
        for(String id:new String[]{People.BAIRD,People.SEBESTYEN}) {
            var person=sector.getImportantPeople().getPerson(id);
            if(person==null || person.getMarket()!=market || person.getMemoryWithoutUpdate()==null
                    || market.getCommDirectory().getEntryForPerson(id)==null)return null;
        }
        return market;
    }

    static void completed(SectorAPI sector,String actor,String id) {
        var save=sector.getPersistentData();
        if(actor.equals(CareerBoard.table(save,"owners").get(id)))
            CareerBoard.table(save,DONE).put(actor,id);
    }

    static void snapshot(SectorAPI sector,String actor,Map<String,Object> envelope) {
        if(actor==null || actor.isBlank() || sector.getMemoryWithoutUpdate()==null)return;
        var save=sector.getPersistentData();
        String campaign=RoomStoryUnlocks.campaign(save);
        if(campaign.isBlank())return;
        Object raw=sector.getMemoryWithoutUpdate().get("$gaTTS_ref");
        boolean finished=save.containsKey("coop.career."+DONE+".v1") && CareerBoard.table(save,DONE).containsKey(actor);
        if(!finished && (!(raw instanceof GATalkToSebestyen mission)
                || mission.getCurrentStage()!=GATalkToSebestyen.Stage.TALK_TO_SEBESTYEN
                || mission.isEnding() || mission.isEnded()))return;
        String id=finished?CareerBoard.table(save,DONE).get(actor):NativeCareerMissions.savedIdentity(sector,raw);
        if(id==null || id.isBlank() || !actor.equals(CareerBoard.table(save,"owners").get(id)))return;
        var market=station(sector);
        if(market==null || !market.getMemoryWithoutUpdate().getBoolean("$gaIntro_completed")
                || finished && !market.getMemoryWithoutUpdate().getBoolean("$gaTTS_completed"))return;
        var directory=market.getCommDirectory();
        if(directory.getEntryForPerson(People.BAIRD).isHidden() || directory.getEntryForPerson(People.SEBESTYEN).isHidden())return;
        envelope.put(KEY,Map.of("campaign",campaign,"actor",actor,"mission",id,"phase",finished?"DONE":"REPORT"));
    }

    static void apply(SectorAPI sector,String actor,Map<String,Object> envelope) {
        if(!(envelope.get(KEY) instanceof Map<?,?> view) || sector==null || sector!=Global.getSector()
                || actor==null || actor.isBlank() || !actor.equals(view.get("actor"))
                || !(view.get("mission") instanceof String id) || id.isBlank() || id.length()>160
                || !(view.get("campaign") instanceof String campaign) || campaign.isBlank()
                || !campaign.equals(RoomStoryUnlocks.campaign(sector.getPersistentData())))return;
        boolean finished="DONE".equals(view.get("phase"));
        if(!finished && !"REPORT".equals(view.get("phase")))return;
        var market=station(sector);
        if(market==null)return;
        var memory=market.getMemoryWithoutUpdate();
        String bound=memory.getString("$coopGaReception");
        if(bound!=null && !bound.isEmpty() && !id.equals(bound))return;
        var directory=market.getCommDirectory();
        boolean changed=false;
        memory.set("$coopGaReception",id);
        memory.set("$coopGaReceptionActive",true);
        for(String person:new String[]{People.BAIRD,People.SEBESTYEN}) {
            var entry=directory.getEntryForPerson(person);
            if(entry.isHidden()){entry.setHidden(false);changed=true;}
        }
        if(finished)sector.getImportantPeople().getPerson(People.SEBESTYEN).getMemoryWithoutUpdate().set("$metAlready",true);
        if(changed)coop.util.CoopLog.info(AcademyReception.class,"Coop Academy contacts owner="+actor+" mission="+id
                +" bairdHidden="+directory.getEntryForPerson(People.BAIRD).isHidden()
                +" sebestyenHidden="+directory.getEntryForPerson(People.SEBESTYEN).isHidden());
    }
}
