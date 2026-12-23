package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.contacts.ContactIntel;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.util.CoopLog;
import exerelin.campaign.intel.missions.remnant.RemnantBrawl;
import exerelin.campaign.intel.missions.remnant.RemnantQuestUtils;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Keeps the two native war outcomes and the original AI fleet callbacks. Personal outcomes follow the assignee. */
public final class CoopRemnantBrawl extends RemnantBrawl {
    private String resolution;
    private PersonAPI resolvedMidnight;
    private LocationAPI battleLocation;

    boolean original(SectorAPI sector) {
        return NexMissionWork.REMNANT_BRAWL.equals(getMissionId()) && getPerson()!=null
                && RemnantQuestUtils.PERSON_DISSONANT.equals(getPerson().getId())
                && sector.getMemoryWithoutUpdate().get("$nex_remBrawl_ref")==this;
    }

    String acceptFor(SectorAPI sector,String actor,BaseMissionHub hub) {
        if (!original(sector) || getCurrentStage()!=null || getHub()!=hub || isMissionCreationAborted()
                || !hub.getOfferedMissions().contains(this) || hub.getOfferedMissions().stream()
                .filter(offer->NexMissionWork.REMNANT_BRAWL.equals(offer.getMissionId())).count()!=1)
            return "异响的原生侦察委托已变化";
        if (NativeCareerMissions.registerOwnedMission(sector.getPersistentData(),this,actor)==null)
            return "这份委托已归另一位执行人";
        NexMissionTravel.bind(this,actor);
        try {
            hub.accept(null,null,NexMissionWork.REMNANT_BRAWL);
        } catch (RuntimeException | LinkageError late) {
            CoopLog.warn(getClass(),"Read back the native Remnant Brawl acceptance",late);
        }
        return getCurrentStage()==Stage.GO_TO_ORIGIN_SYSTEM && sector.getIntelManager().hasIntel(this)
                ? "已接取一决雌雄，请前往原霸主舰队出发的星系" : "原生侦察委托的接取结果待核对";
    }

    void advanceAssigned(SectorAPI sector,String owner) {
        finish();
        if (owner==null || !CoopCareerIntel.remoteAssignment(sector,owner) || !original(sector)
                || getCurrentStage()==null || isEnding() || isEnded() || getResult()!=null) return;
        var traveller=CoopGuestMirrorHandle.current(owner);
        if (traveller!=null && traveller.isAlive() && !traveller.isInHyperspaceTransition()) {
            if (!knowStagingArea && stagingPoint!=null && stagingPoint.isDiscoverable()
                    && stagingPoint.getContainingLocation()==traveller.getContainingLocation()
                    && traveller.getLocation()!=null && stagingPoint.getLocation()!=null
                    && Misc.getDistance(traveller,stagingPoint)<traveller.getMaxSensorRangeToDetect(stagingPoint)) {
                stagingPoint.setDiscoverable(false);
                checkStagingAreaFound();
            }
            if (!checkedExtraDefenders2 && station!=null && station.isAlive() && station.getContainingLocation()!=null
                    && traveller.getContainingLocation()==station.getContainingLocation()) spawnExtraDefenders2();
        }
        if (getCurrentStage()!=Stage.BATTLE && getCurrentStage()!=Stage.BATTLE_DEFECTED) return;
        var saved=sector.getPersistentData();
        if (station!=null && !station.isAlive() && returnedFor(saved,owner,station.getId())) {
            hegemonyVictory();
            return;
        }
        for (var fleet:List.copyOf(attackFleets)) {
            if (fleet.getBattle()==null && returnedFor(saved,owner,fleet.getId())) checkAttackFleetDefeated(fleet);
        }
    }

    private static boolean returnedFor(Map<String,Object> data,String owner,String target) {
        return CoopEncounterRounds.settledDefeats(data,target).stream()
                .anyMatch(fact->participated(data,owner,target,fact.round(),fact.authority()))
                || CoopEncounterRounds.casualtiesForTarget(data,target).stream().anyMatch(fact->fact.returnSettled()
                && participated(data,owner,target,fact.round(),fact.authority()));
    }

    private static boolean participated(Map<String,Object> data,String owner,String target,String roundId,String authority) {
        var round=CoopEncounterRounds.get(data,roundId);
        return round!=null && authority.equals(round.authority()) && round.players().contains(owner) && round.targets().contains(target);
    }

    @Override public void remnantVictory(){resolve(true);}
    @Override public void hegemonyVictory(){resolve(false);}

    private void resolve(boolean defended){
        var sector=Global.getSector();String id=NativeCareerMissions.savedIdentity(sector,this);
        String owner=id==null?null:CareerBoard.table(sector.getPersistentData(),"owners").get(id);
        if(CoopCareerIntel.replicaSector(sector) && id!=null)return;
        if(resolution!=null){finish();return;}
        if(getResult()!=null || isEnding() || isEnded())return;
        if(owner==null || !CoopCareerIntel.remoteAssignment(sector,owner)){
            if(defended)super.remnantVictory();else super.hegemonyVictory();return;
        }
        boolean success=defended || betrayed;
        battleLocation=station==null?null:station.getContainingLocation();
        if(battleLocation==null && stationToken!=null)battleLocation=stationToken.getContainingLocation();
        PersonAPI midnight=getPerson();resolvedMidnight=midnight;PersonAPI issuer=success && !defended?admiral:midnight;
        var change=new ArrayList<String>();
        if(issuer==null || issuer.getFaction()==null)throw new IllegalStateException("Missing native battle contact");
        String faction=issuer.getFaction().getId();
        add(change,issuer,faction,success?getRepRewardSuccessPerson():-getRepPenaltyFailurePerson(),success?getRewardLimitPerson():getPenaltyLimitPerson());
        add(change,null,faction,success?getRepRewardSuccessFaction():-getRepPenaltyFailureFaction(),success?getRewardLimitFaction():getPenaltyLimitFaction());
        if(success && !defended){
            add(change,midnight,Factions.REMNANTS,-.30f,null);
            add(change,null,Factions.REMNANTS,-.15f,null);
            setPersonOverride(admiral);
        }
        resolution=json(Map.of("id",CareerBoard.hash(id),"owner",owner,"defended",defended?1:0,"success",success?1:0,"stage","STARTED",
                "credits",success?getCreditsReward():0,"xp",success?getXPReward():0,"rep",change,
                "importance",midnight.getImportance().next().name()));
        setCreditReward(0);setXPReward(0);setRepPersonChangesNone();setRepFactionChangesNone();setDoNotAutoAddPotentialContactsOnSuccess();
        finish();
    }
    private static void add(List<String> list,PersonAPI person,String faction,float value,RepLevel limit){
        if(value==0){list.add("");return;}
        String wire=PersonalStoryStanding.payload(person,faction,value,limit);
        if(wire==null)throw new IllegalStateException("Missing native contact identity");
        list.add(wire);
    }
    void finish(){
        if(resolution==null)return;
        var r=CoopJson.parseObject(resolution);
        if("DONE".equals(r.get("stage")))return;
        var sector=Global.getSector();
        boolean success=(Long)r.get("success")==1L,defended=(Long)r.get("defended")==1L;
        var stage=success?Stage.COMPLETED:Stage.FAILED;
        if(getCurrentStage()!=stage)setCurrentStage(stage,null,null);
        if(getResult()==null || getResult().success!=success)return;
        if(success){
            sector.getMemoryWithoutUpdate().set("$nex_remBrawl_missionCompleted",true);
            PersonAPI midnight=resolvedMidnight;
            if(midnight==null)return;
            var contact=ContactIntel.getContactIntel(midnight);
            if(defended)midnight.setImportance(PersonImportance.valueOf((String)r.get("importance")));
            else{
                if(station!=null && station.getContainingLocation()!=null)unsetDefendersNonHostile();
                else if(battleLocation!=null)for(var defender:battleLocation.getFleets()){
                    if(!Factions.REMNANTS.equals(defender.getFaction().getId()))continue;
                    var memory=defender.getMemoryWithoutUpdate();
                    com.fs.starfarer.api.util.Misc.setFlagWithReason(memory,com.fs.starfarer.api.impl.campaign.ids.MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE,"nex_remBrawl_def",false,0);
                    com.fs.starfarer.api.util.Misc.setFlagWithReason(memory,com.fs.starfarer.api.impl.campaign.ids.MemFlags.MEMORY_KEY_ALLOW_PLAYER_BATTLE_JOIN_TOFF,"nex_remBrawl_def",false,0);
                }
                if(midnight.getMarket()!=null)midnight.getMarket().getCommDirectory().removePerson(midnight);
                if(contact!=null && !contact.isEnded() && !contact.isEnding())contact.endAfterDelay();
            }
            if(contact!=null)contact.sendUpdateIfPlayerHasIntel(null,false,false);
        }
        String id=(String)r.get("id"),owner=(String)r.get("owner");
        var save=sector.getPersistentData();
        for(String kind:List.of("credits","xp")){
            int value=((Number)r.get(kind)).intValue();
            if(value>0)CareerTransfers.queue(save,new CareerTransfers.Effect(id+".brawl."+kind,owner,kind.toUpperCase(Locale.ROOT),"","",value));
        }
        var changes=(List<?>)r.get("rep");
        for(int i=0;i<changes.size();i++)if(changes.get(i) instanceof String body && !body.isEmpty())
            CareerTransfers.queue(save,new CareerTransfers.Effect(id+".storyrep."+i,owner,PersonalStoryStanding.KIND,"",body,1));
        if(success)NexActorMerits.queue(sector,owner,"nex_remnant2");
        r.put("stage","DONE");resolution=json(r);
    }
}
