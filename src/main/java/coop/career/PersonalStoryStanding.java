package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import coop.campaign.CoopPersonalReputation;
import coop.net.CoopJson;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

final class PersonalStoryStanding {
    static final String KIND="STORY_ACTOR_STANDING";
    static void queue(CareerTransfers transfers,String operation,String actor,PersonAPI person,String faction,float delta,RepLevel limit,int index) {
        String payload = payload(person,faction,delta,limit);
        if (payload != null) transfers.queue(new CareerTransfers.Effect(operation + ".storyrep." + index,actor,KIND,"",payload,1));
    }

    static String payload(PersonAPI person,String faction,float delta,RepLevel limit){
        var contact=person==null?null:NativeKantaParley.Contact.capture(person);
        if(faction==null || faction.isBlank() || faction.length()>100 || person!=null && contact==null)return null;
        return json(Map.of("who",contact==null?List.of():contact.wire(),"faction",faction,"delta",Float.toHexString(delta),"limit",limit==null?"":limit.name()));
    }
    static boolean valid(String id,String item,String raw,int qty){
        if(qty!=1 || !item.isEmpty() || !id.matches("[a-f0-9-]{36}\\.(?:storyrep\\.[0-3]|diplomacyrep)"))return false;
        try{
            var r=CoopJson.parseObject(raw);var who=(List<?>)r.get("who");
            if(!who.isEmpty())NativeKantaParley.Contact.read(who);
            if(!"".equals(r.get("limit")))RepLevel.valueOf((String)r.get("limit"));
            float delta=Float.parseFloat((String)r.get("delta"));
            return Float.isFinite(delta) && Math.abs(delta)<=1 && r.get("faction") instanceof String s && !s.isBlank() && s.length()<=100;
        }catch(RuntimeException invalid){return false;}
    }
    static String apply(CareerTransfers.Effect e,String hash){
        var sector=Global.getSector();if(sector==null)return "WAIT";
        var r=CoopJson.parseObject(e.payload());float delta=Float.parseFloat((String)r.get("delta"));
        RepLevel limit="".equals(r.get("limit"))?null:RepLevel.valueOf((String)r.get("limit"));
        String f=(String)r.get("faction");
        if(sector.getFaction(f)==null)return "WAIT";
        var who=(List<?>)r.get("who");
        if(who.isEmpty())return CoopPersonalReputation.applyFaction(sector,e.player(),e.id(),hash,f,delta,limit);
        var descriptor=NativeKantaParley.Contact.read(who);
        var person=resolvePerson(sector,e.player(),descriptor);
        if (person==null) return "WAIT";
        if(person.getFaction()==null || !descriptor.faction().equals(person.getFaction().getId()))return "REVIEW";
        return CoopPersonalReputation.applyPerson(sector,e.player(),e.id(),hash,person,delta,limit);
    }
    @SuppressWarnings("unchecked")
    static PersonAPI resolvePerson(SectorAPI sector,String actor,NativeKantaParley.Contact descriptor) {
        if (sector.getImportantPeople()==null || sector.getEconomy()==null) return null;
        var person=sector.getImportantPeople().getPerson(descriptor.id());
        if(person==null) {
            for(var market:sector.getEconomy().getMarketsCopy())for(var p:market.getPeopleCopy())
                if(descriptor.id().equals(p.getId())){person=p;break;}
        }
        if(person==null){
            if (Global.getFactory()==null) return null;
            var people=(Map<String,PersonAPI>)sector.getPersistentData().computeIfAbsent("coop.personalStoryContacts.v1",k->new LinkedHashMap<>());
            person=people.computeIfAbsent(CareerBoard.hash(json(List.of(actor,descriptor.id()))),k->descriptor.mirror());
        }
        return person;
    }
}
