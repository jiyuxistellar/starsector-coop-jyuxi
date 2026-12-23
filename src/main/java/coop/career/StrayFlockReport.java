package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LostOutpostCrewReturnLuddicFind;
import coop.net.CoopJson;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;
import static com.fs.starfarer.api.impl.campaign.missions.luddic.LostOutpostCrewReturnLuddicFind.Stage;

/** RC8's two return rules pay the reporting captain according to that character's negotiated rate. */
final class StrayFlockReport {
    static final String KIND="STRAY_FLOCK_REPORT", LIE="VISIT.locrlf.RETURN.COMPLETED.LIE";
    private static final String HIGH="$locrlf_negotiatedHigherRate", LIED="$locrlf_liedAboutFateOfHeretics";
    private static final VarHandle NORMAL=rate("rewardAmount"), HIGHER=rate("rewardAmountHigher");
    private static VarHandle rate(String name) {
        try {return MethodHandles.privateLookupIn(LostOutpostCrewReturnLuddicFind.class,MethodHandles.lookup())
                .findVarHandle(LostOutpostCrewReturnLuddicFind.class,name,int.class);}
        catch(ReflectiveOperationException err){throw new ExceptionInInitializerError(err);}
    }
    private static Map<String,String> rows(SectorAPI sector){return CareerBoard.table(sector.getPersistentData(),"strayFlockReturn");}
    private static Map<String,String> disclosures(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(),"strayFlockDisclosures");
    }
    record Disclosure(String actor,String market,String church,String path) {
        static Disclosure read(String raw) {
            if (raw==null) return null;
            var row=(List<?>)CoopJson.parse(raw);
            return new Disclosure((String)row.get(0),(String)row.get(1),(String)row.get(2),(String)row.get(3));
        }
        String save() {return json(List.of(actor,market,church,path));}
        String receipt(String id) {return CareerBoard.hash(id)+".storyrep.3";}
    }
    static Disclosure disclosure(SectorAPI sector,String id) {return Disclosure.read(disclosures(sector).get(id));}

    static Disclosure originalResponse(PersonAPI person,String actor,String market) {
        if (person==null || person.getFaction()==null || person.getImportance()==null) return null;
        boolean high=person.getImportance().ordinal()>=PersonImportance.HIGH.ordinal();
        String faction=person.getFaction().getId();
        var church=PersonalStoryStanding.payload(person,faction,high?-.03f:-.02f,RepLevel.INHOSPITABLE);
        var path=PersonalStoryStanding.payload(person,faction,high?-.03f:-.04f,RepLevel.INHOSPITABLE);
        return church==null || path==null ? null : new Disclosure(actor,market,church,path);
    }
    static boolean pending(SectorAPI sector,String id){return rows(sector).containsKey(id);}
    static boolean valid(String id,String option,String wire,int count) {
        if(count!=1 || !id.matches("[a-f0-9-]{36}\\.flock") || !Set.of("REPORT","LIE").contains(option))return false;
        try {
            var terms=CoopJson.parseObject(wire);
            return terms.size()==2 && amount(terms,"ordinary")>0 && amount(terms,"higher")>=amount(terms,"ordinary");
        }catch(RuntimeException invalid){return false;}
    }
    private static int amount(Map<String,Object> r,String key) {
        long n=(Long)r.get(key);
        if(n<1 || n>1_000_000)throw new IllegalArgumentException("教会报酬超出范围");
        return (int)n;
    }
    static boolean submit(SectorAPI sector,LostOutpostCrewReturnLuddicFind mission,String actor,boolean lie) {
        var id=NativeCareerMissions.savedIdentity(sector,mission);
        var person=mission.getPerson();
        if(id==null || person==null || person.getMarket()==null || pending(sector,id) || mission.getCurrentStage()!=Stage.RETURN
                || sector.getMemoryWithoutUpdate().get("$locrlf_ref")!=mission || !person.getMarket().getMemoryWithoutUpdate().getBoolean("$locrlf_market"))return false;
        var terms=json(Map.of("ordinary",(int)NORMAL.get(mission),"higher",(int)HIGHER.get(mission)));
        var standing=CoopGuestMilitaryBountyStanding.nativeTerms(mission);
        String token=CareerBoard.hash(id)+".flock",option=lie?"LIE":"REPORT";
        if(standing==null || !valid(token,option,terms,1) || mission.getCreditsReward()!=0 || mission.getXPReward()!=0)return false;
        String market=person.getMarket().getId();
        var details=new LinkedHashMap<>(Map.of("actor",actor,"terms",terms,"option",option,"standing",standing,"market",market));
        var prospect=lie?null:originalResponse(person,actor,market);
        if (prospect!=null) details.put("disclosure",prospect.save());
        rows(sector).put(id,json(details));
        advance(sector,Map.of(id,mission));
        return true;
    }
    static void advance(SectorAPI sector,Map<String,IntelInfoPlugin> missions) {
        var journal=rows(sector);
        if(journal.isEmpty())return;
        for(var id:List.copyOf(journal.keySet())){
            if(!(missions.get(id) instanceof LostOutpostCrewReturnLuddicFind mission))continue;
            var r=CoopJson.parseObject(journal.get(id));
            var world=sector.getMemoryWithoutUpdate();
            var market=mission.getPerson()==null?null:mission.getPerson().getMarket();
            if(mission.getCurrentStage()==Stage.RETURN && world.get("$locrlf_ref")==mission && market!=null && market.getId().equals(r.get("market"))){
                mission.setRepPersonChangesNone();mission.setRepFactionChangesNone();mission.setDoNotAutoAddPotentialContactsOnSuccess();
                world.set("$locrlf_completed",true);
                market.getMemoryWithoutUpdate().unset("$locrlf_market");
                mission.checkStageChangesAndTriggers(null,null);
            }
            if(mission.getResult()==null)continue;
            if(mission.getResult().success && mission.getCurrentStage()==Stage.COMPLETED){
                String actor=(String)r.get("actor"),key=CareerBoard.hash(id);
                CareerTransfers.queue(sector.getPersistentData(),new CareerTransfers.Effect(key+".flock",actor,KIND,(String)r.get("option"),(String)r.get("terms"),1));
                CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),key,actor,(String)r.get("standing"),true);
                if ("REPORT".equals(r.get("option")) && r.get("disclosure") instanceof String details)
                    disclosures(sector).putIfAbsent(id,details);
            }
            journal.remove(id);
        }
    }
    static String pay(CareerTransfers book,CareerTransfers.Effect e,String hash,CampaignFleetAPI fleet,Map<String,String> receipts) {
        var sector=Global.getSector();
        if(sector==null || fleet==null || sector.getPlayerFleet()!=fleet || fleet.getCargo()==null || sector.getPlayerMemoryWithoutUpdate()==null)return "WAIT";
        var memory=sector.getPlayerMemoryWithoutUpdate();
        String previous=receipts.get(e.id());
        Map<String,Object> r;
        if(previous==null){
            boolean higher=memory.getBoolean(HIGH);
            int credits=amount(CoopJson.parseObject(e.payload()),higher?"higher":"ordinary");
            int liar=memory.getInt("$ethosLiar");
            if(liar==Integer.MAX_VALUE && e.item().equals("LIE"))return "REVIEW";
            r=new LinkedHashMap<>(Map.of("hash",hash,"state","PAY","credits",credits,"higher",Boolean.toString(higher),"liar",liar));
            receipts.put(e.id(),json(r));
        }else{
            r=CoopJson.parseObject(previous);
            if(!hash.equals(r.get("hash")))return "REVIEW";
            if("APPLIED".equals(r.get("state")))return "APPLIED";
        }
        for(var effect:List.of(new CareerTransfers.Effect(e.id()+".credits",e.player(),"CREDITS","","",((Number)r.get("credits")).intValue()),
                new CareerTransfers.Effect(e.id()+".xp",e.player(),"XP","","",2400))){
            String paid=book.apply(e.player(),effect,fleet);
            if(!"APPLIED".equals(paid))return paid;
        }
        if(e.item().equals("LIE")){
            int before=((Number)r.get("liar")).intValue(), current=memory.getInt("$ethosLiar");
            if(current==before)memory.set("$ethosLiar",before+1);
            else if(current!=before+1)return "REVIEW";
            memory.set(LIED,true);
        }
        if("true".equals(r.get("higher"))) memory.unset(HIGH);
        r.put("state","APPLIED");receipts.put(e.id(),json(r));return "APPLIED";
    }
}
