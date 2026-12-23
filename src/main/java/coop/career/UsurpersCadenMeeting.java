package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.fleets.PersonalFleetHoracioCaden;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers;
import com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers.Stage;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.compat.CoopNexCommandLedger.json;

/** Resolves the original post-extraction audience with Caden's own armada. */
record UsurpersCadenMeeting(SectorAPI sector,CareerTransfers transfers) {
    static final String PREFIX="VISIT.FIELD.SDTU_CADEN_";
    static final String ETHOS="USURPERS_CADEN_ETHOS";
    private static final VarHandle CADEN=field("caden",PersonAPI.class);
    private static final VarHandle LOW=field("xpRewardLow",int.class), MEDIUM=field("xpRewardMedium",int.class),
            HIGH=field("xpRewardHigh",int.class);

    private enum Answer {
        HAND_OVER("把双面特工移交给卡登，完成问讯"),
        COVER("按与伊莫伊努的约定保护特工，向卡登谎称已交给马卡里奥"),
        PROVOKE("拒绝卡登的要求并与他决裂");
        final String label;
        Answer(String label) {this.label=label;}
        CareerBoard.Choice choice() {return new CareerBoard.Choice(PREFIX+name(),label);}
    }

    private record Receipt(String actor,Answer answer,String fleet,int xp,String standing) {
        static Receipt read(String wire) {
            var row=(List<?>)CoopJson.parse(wire);
            return new Receipt((String)row.get(0),Answer.valueOf((String)row.get(1)),(String)row.get(2),
                    ((Number)row.get(3)).intValue(),(String)row.get(4));
        }
        String save() {return json(List.of(actor,answer.name(),fleet,xp,standing));}
    }

    private static VarHandle field(String name,Class<?> type) {
        try {return MethodHandles.privateLookupIn(TheUsurpers.class,MethodHandles.lookup()).findVarHandle(TheUsurpers.class,name,type);}
        catch (ReflectiveOperationException unavailable) {return null;}
    }

    private Map<String,String> rows() {return CareerBoard.table(sector.getPersistentData(),"usurpersCaden");}
    boolean pending(String id) {return rows().containsKey(id);}

    private CampaignFleetAPI armada(TheUsurpers mission) {
        var caden=CADEN==null?null:(PersonAPI)CADEN.get(mission);
        if (caden==null || !"caden".equals(caden.getId()) || sector.getScripts()==null) return null;
        var fleets=sector.getScripts().stream().filter(PersonalFleetHoracioCaden.class::isInstance)
                .map(PersonalFleetHoracioCaden.class::cast).filter(script->!script.isDone()).map(PersonalFleetHoracioCaden::getFleet)
                .filter(fleet->fleet!=null && fleet.isAlive() && !fleet.isDespawning() && fleet.getCommander()==caden
                        && fleet.getFaction()!=null && Factions.DIKTAT.equals(fleet.getFaction().getId())).distinct().toList();
        return fleets.size()==1?fleets.get(0):null;
    }

    private boolean current(TheUsurpers mission) {
        return mission.getCurrentStage()==Stage.MEET_CADEN && !mission.isEnding() && !mission.isEnded()
                && sector.getMemoryWithoutUpdate().get(UsurpersIntervention.REF)==mission;
    }

    List<CareerBoard.Choice> choices(TheUsurpers mission,String actor,CampaignFleetAPI traveller) {
        String id=NativeCareerMissions.savedIdentity(sector,mission);
        if (id==null || pending(id) || !current(mission) || LOW==null || MEDIUM==null || HIGH==null) return List.of();
        var fleet=armada(mission);
        if (fleet==null || traveller==null || !traveller.isAlive() || traveller.isDespawning()
                || traveller.isInHyperspaceTransition() || traveller.getBattle()!=null || fleet.getBattle()!=null
                || !NativeCareerMissions.near(traveller,fleet) || fleet.isHostileTo(traveller)) return List.of();
        var assigned=fleet.getMemoryWithoutUpdate().get(CoopMissionPursuit.OWNER);
        boolean protectedAgent=sector.getMemoryWithoutUpdate().getBoolean("$sdtu_umbraAgentCoop");
        var reply=(protectedAgent?Answer.COVER:Answer.HAND_OVER).choice();
        return assigned==null || actor.equals(assigned)?List.of(reply,Answer.PROVOKE.choice()):List.of(reply);
    }

    boolean choose(TheUsurpers mission,String actor,CampaignFleetAPI traveller,String action) {
        if (choices(mission,actor,traveller).stream().noneMatch(option->action.equals(option.id()))) return false;
        String id=NativeCareerMissions.savedIdentity(sector,mission);
        var answer=Answer.valueOf(action.substring(PREFIX.length()));
        var fleet=armada(mission);
        var caden=(PersonAPI)CADEN.get(mission);
        int xp=(int)(answer==Answer.PROVOKE?LOW:sector.getMemoryWithoutUpdate().getBoolean("$sdtu_knowMacarioWasLuddic")?HIGH:MEDIUM).get(mission);
        var rep=answer==Answer.HAND_OVER?"":PersonalStoryStanding.payload(caden,Factions.DIKTAT,
                answer==Answer.PROVOKE?-1f:-.05f,RepLevel.VENGEFUL);
        if (fleet==null || fleet.getId()==null || rep==null || xp<1 || xp>1_000_000) return false;
        rows().put(id,new Receipt(actor,answer,fleet.getId(),xp,rep).save());
        advance(Map.of(id,mission),Map.of(id,actor));
        return true;
    }

    void advance(Map<String,IntelInfoPlugin> missions,Map<String,String> owners) {
        for (var entry:List.copyOf(rows().entrySet())) {
            String id=entry.getKey();
            var receipt=Receipt.read(entry.getValue());
            if (!(missions.get(id) instanceof TheUsurpers mission) || !receipt.actor().equals(owners.get(id))) continue;
            if (current(mission)) {
                var fleet=armada(mission);
                if (fleet==null || !receipt.fleet().equals(fleet.getId()) || fleet.getBattle()!=null) continue;
                var world=sector.getMemoryWithoutUpdate();
                switch (receipt.answer()) {
                    case HAND_OVER -> world.set("$sdtu_gaveDoubleAgentToSD",true);
                    case COVER -> {
                        world.set("$sdtu_liedToCadenAboutAgentToMacarioAlready",true);
                        world.set("$sdtu_setCadenOffAboutMacario",true);
                    }
                    case PROVOKE -> {
                        if (!CoopMissionPursuit.bind(fleet,receipt.actor(),15f)) continue;
                        world.set("$sdtu_enragedCaden",true);
                        var memory=fleet.getMemoryWithoutUpdate();
                        memory.set("$ignorePlayerCommRequests",true);
                        Misc.setFlagWithReason(memory,MemFlags.MEMORY_KEY_MAKE_HOSTILE,"sdtuCaden",true,-1f);
                        Misc.setFlagWithReason(memory,MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE,"sdtuCaden",true,-1f);
                    }
                }
                Misc.makeUnimportant(fleet,"$sdtu_ref");
                world.unset("$sdtu_meetCaden");
                world.set("$sdtu_reportToMacario2",true);
                mission.checkStageChangesAndTriggers(null,null);
            }
            if (mission.getCurrentStage()!=Stage.AGAIN_WTH_MACARIO) continue;
            String key=CareerBoard.hash(id+".caden");
            transfers.queue(new CareerTransfers.Effect(key+".caden.xp",receipt.actor(),"XP","","",receipt.xp()));
            if (!receipt.standing().isEmpty()) transfers.queue(new CareerTransfers.Effect(key+".storyrep.0",
                    receipt.actor(),PersonalStoryStanding.KIND,"",receipt.standing(),1));
            if (receipt.answer()==Answer.PROVOKE) {
                transfers.queue(new CareerTransfers.Effect(key+".caden.trait.0",receipt.actor(),ETHOS,"$ethosCocky","",1));
                transfers.queue(new CareerTransfers.Effect(key+".caden.trait.1",receipt.actor(),ETHOS,"$ethosSarcastic","",1));
            }
            rows().remove(id);
        }
    }

    static boolean validEthos(String id,String item,String payload,int amount) {
        return amount==1 && payload.isEmpty() && Set.of("$ethosCocky","$ethosSarcastic").contains(item)
                && id.matches("[a-f0-9-]{36}\\.caden\\.trait\\.[01]");
    }
}
