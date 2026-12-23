package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.seed.CoopWorldIdentityRegistry;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Map;

final class FalseIdolsVisits {
    static final String COURSE="FALSE_IDOLS_COURSE", MET="FALSE_IDOLS_MET_ENGINEER";
    private static final VarHandle DESTINATION=destination();
    private static VarHandle destination() {
        try {return MethodHandles.privateLookupIn(BornanewFilesFalseIdols.class,MethodHandles.lookup())
                .findVarHandle(BornanewFilesFalseIdols.class,"chalcedon",MarketAPI.class);}
        catch(ReflectiveOperationException ex){throw new ExceptionInInitializerError(ex);}
    }
    private static String destinationKey(SectorAPI sector,BaseHubMission mission) {
        var m=(MarketAPI)DESTINATION.get(mission);
        if(m==null || !m.isInEconomy() || m.getPlanetEntity()==null || sector.getEconomy().getMarket(m.getId())!=m)return null;
        var planet=m.getPlanetEntity();String key=CoopWorldIdentityRegistry.entityKey(planet);
        return key!=null && !key.isBlank() && key.length()<=160 && CoopWorldIdentityRegistry.resolveEntity(sector,key)==planet?key:null;
    }
    static boolean available(SectorAPI s,BaseHubMission mission,BaseHubMission.ImportanceData mark,String stage) {
        if (s.getImportantPeople()==null) return false;
        if ("TALK_TO_ENGINEER".equals(stage)) return mark.market!=null && "asher".equals(mark.market.getId())
                && pond(s)!=null && NativeCareerMissions.savedIdentity(s,mission)!=null;
        var person=mark.person;
        if(person==null || s.getImportantPeople().getPerson(person.getId())!=person)return false;
        return switch(stage) {
            case "TALK_TO_HORUS" -> "horus_yaribay".equals(person.getId());
            case "TALK_TO_ULMUS_POND" -> "ulmus_pond".equals(person.getId()) && pond(s)==person && destinationKey(s,mission)!=null
                    && NativeCareerMissions.savedIdentity(s,mission)!=null;
            default -> false;
        };
    }
    private static PersonAPI pond(SectorAPI s) {
        var p=s.getImportantPeople().getPerson("ulmus_pond");
        if(p==null || p.getMarket()==null || !p.getMarket().isInEconomy() || p.getMarket().getCommDirectory()==null ||
            p.getMarket().getCommDirectory().getEntryForPerson(p.getId())==null)return null;
        return p;
    }
    static boolean act(SectorAPI s,BaseHubMission mission,String actor,String stage) {
        var mem=s.getMemoryWithoutUpdate();
        if("TALK_TO_HORUS".equals(stage)) {
            mem.unset("$bffi_goTalkToHorus");
            mem.set("$bffi_horusToParty",true);
            return true;
        }
        var person=pond(s);
        if(person==null)return false;
        boolean leaving="TALK_TO_ULMUS_POND".equals(stage);
        if(leaving) {
            String key=destinationKey(s,mission),id=NativeCareerMissions.savedIdentity(s,mission);
            if(key==null || id==null)return false;
            CareerTransfers.queue(s.getPersistentData(),new CareerTransfers.Effect(CareerBoard.hash(id)+".pond.course",actor,COURSE,"",key,1));
        } else {
            var id=NativeCareerMissions.savedIdentity(s,mission);
            if(id==null)return false;
            CareerTransfers.queue(s.getPersistentData(),new CareerTransfers.Effect(CareerBoard.hash(id)+".asher.met",actor,MET,"","",1));
        }
        person.getMarket().getCommDirectory().getEntryForPerson(person.getId()).setHidden(leaving);
        mem.unset(leaving?"$bffi_talkToUlmusPond":"$bffi_talkToEngineer");
        return true;
    }
    static String met(CampaignFleetAPI fleet) {
        var s=Global.getSector();
        if(s==null || fleet==null || s.getPlayerFleet()!=fleet || s.getPlayerMemoryWithoutUpdate()==null)return "WAIT";
        s.getPlayerMemoryWithoutUpdate().set("$metTanaica",true);
        return s.getPlayerMemoryWithoutUpdate().getBoolean("$metTanaica")?"APPLIED":"WAIT";
    }
    static boolean valid(String id,String item,String payload,int n) {
        return id.matches("[a-f0-9-]{36}\\.pond\\.course") && item.isEmpty() && !payload.isBlank() && payload.length()<=160 && n==1;
    }
    static String course(CareerTransfers.Effect e,String hash,CampaignFleetAPI fleet,Map<String,String> receipts) {
        if(receipts.containsKey(e.id()))return hash.equals(receipts.get(e.id()))?"APPLIED":"REVIEW";
        var s=Global.getSector();if(s==null || fleet==null || fleet!=s.getPlayerFleet() || fleet.getBattle()!=null)return "WAIT";
        var dest=CoopWorldIdentityRegistry.resolveEntity(s,e.payload());
        if(dest==null || !dest.isAlive() || dest.getMarket()==null || !"chalcedon".equals(dest.getMarket().getId())
                || dest.getMarket().getPlanetEntity()!=dest)return "WAIT";
        s.layInCourseFor(dest);
        receipts.put(e.id(),hash);
        return "APPLIED";
    }
}
