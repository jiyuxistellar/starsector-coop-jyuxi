package coop.rewards;

import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import coop.compat.CoopEncounterBattleIdentity;
import coop.fleet.CoopGuestMirrorHandle;
import java.lang.ref.WeakReference;
import java.util.Collection;
import java.util.function.Supplier;

/** Per observed round. Buffer only the current attempt until an input actually places a ship. */
final class CoopCrInputTrace {
    private static final int LIMIT=8;
    private int attempts;
    private boolean done;
    private String key, resolved, before;
    private WeakReference<FleetMemberAPI> member;
    private WeakReference<RepairTrackerAPI> tracker;
    private WeakReference<CampaignFleetAPI> mirror;

    boolean begin(boolean start) {
        if(done || attempts>LIMIT)return false;
        if(start){
            attempts++;
            key=resolved=before=null;
            member=null; tracker=null; mirror=null;
        }
        return attempts>0 && attempts<=LIMIT;
    }

    private static <T> T read(Supplier<T> getter){
        try { return getter.get(); }
        catch(RuntimeException | LinkageError unavailable){return null;}
    }
    private static String hits(Collection<?> entries,Object target){
        if(entries==null || target==null || entries.size()>512)return "?";
        int n=0;
        for(var entry:entries)if(entry==target)n++;
        return Integer.toString(n);
    }
    private static String value(Supplier<?> getter){
        var result=read(getter);
        return result==null?"?":result.toString();
    }
    private static String same(WeakReference<?> prior,Object actual){
        var first=prior==null?null:prior.get();
        return first==null || actual==null?"?":String.valueOf(first==actual);
    }

    void observe(boolean start,BattleAPI raw,String id,String owner,String original,FleetMemberAPI ship){
        if(ship==null || !start && (!id.equals(key) || member.get()!=ship))return;
        var battle=CoopEncounterBattleIdentity.original(raw);
        var fleet=CoopGuestMirrorHandle.publishedForObservation(owner);
        if(start){
            member=new WeakReference<>(ship);
            mirror=new WeakReference<>(fleet);
            key=id;
        }
        String source,tracking;
        try {
            var nativeFleet=battle.getSourceFleet(ship);
            source=(nativeFleet==null?"NULL":"PRESENT")+" sourceMirror="+relation(nativeFleet,fleet);
        } catch(RuntimeException | LinkageError unavailable){source="UNREADABLE sourceMirror=UNREADABLE";}
        RepairTrackerAPI current=null;
        try {current=ship.getRepairTracker();tracking=current==null?"NULL":"PRESENT";}
        catch(RuntimeException | LinkageError unavailable){tracking="UNREADABLE";}
        if(start)tracker=new WeakReference<>(current);
        String sample=" sameBattle=true source="+source+" tracker="+tracking
                +detail(battle,owner,original,ship,current,fleet);
        if(start)resolved=sample;
        else before=sample;
    }

    private static String relation(CampaignFleetAPI source,CampaignFleetAPI fleet){
        return source==null?"NULL":fleet==null?"?":source==fleet?"SAME":"OTHER";
    }
    private String detail(BattleAPI battle,String owner,String original,FleetMemberAPI ship,
                          RepairTrackerAPI current,CampaignFleetAPI fleet){
        var snapshots=read(battle::hasSnapshots);
        var data=fleet==null?null:read(fleet::getFleetData);
        var combined=read(battle::getPlayerCombined);
        boolean existing=Boolean.TRUE.equals(snapshots);
        return " firstMember="+same(member,ship)+" firstTracker="+same(tracker,current)
                +" firstMirror="+same(mirror,fleet)+" published="+(fleet!=null)
                +" mapped="+(fleet==null||ship==null?"?":value(()->CoopGuestMirrorHandle.confirmsSource(owner,fleet,ship.getId(),original)))
                +" mirrorBattle="+(fleet==null?"?":value(()->{
                    var other=fleet.getBattle();
                    return other==null?"NULL":CoopEncounterBattleIdentity.original(other)==battle?"SAME":"OTHER";
                }))
                +" playerSide="+value(()->hits(battle.getPlayerSide(),fleet))
                +" opposing="+value(()->hits(battle.getNonPlayerSide(),fleet))
                +" snapshots="+(snapshots==null?"?":snapshots)
                +" playerSnapshot="+(existing?value(()->hits(battle.getPlayerSideSnapshot(),fleet)):"?")
                +" opposingSnapshot="+(existing?value(()->hits(battle.getNonPlayerSideSnapshot(),fleet)):"?")
                +" roster="+(data==null?"?":value(()->hits(data.getMembersListCopy(),ship)))
                +" rosterSnapshot="+(data==null||!existing?"?":value(()->hits(data.getSnapshot(),ship)))
                +" combined="+(combined==null?"?":value(()->hits(combined.getFleetData().getMembersListCopy(),ship)))
                +" battleTable="+value(()->hits(battle.getMemberSourceMap().keySet(),ship));
    }

    String placed(CoopCrTrace trace,BattleAPI raw,String labels,String id,String owner,String original,
                  FleetMemberAPI selected,FleetMemberAPI actual,CampaignFleetAPI source,
                  RepairTrackerAPI current,String state){
        if(done)return "";
        done=true;
        try {
            var battle=CoopEncounterBattleIdentity.original(raw);
            boolean bound=CoopCrObservation.owns(trace,battle);
            boolean matched=bound && id.equals(key) && member.get()==selected;
            String prefix=labels+" attempt="+(attempts>LIMIT?"LIMIT":attempts);
            CoopCrTrace.log("stage=input-resolved"+prefix+(matched&&resolved!=null?resolved:" sample=UNKNOWN"));
            CoopCrTrace.log("stage=input-pre-spawn"+prefix+(matched&&before!=null?before:" sample=UNKNOWN"));
            if(!bound)return " sameBattle=false sample=UNKNOWN";
            var fleet=CoopGuestMirrorHandle.publishedForObservation(owner);
            return " sameBattle=true sourceMirror="+("PRESENT".equals(state)?relation(source,fleet):state)
                    +detail(battle,owner,original,actual,current,fleet);
        } catch(RuntimeException | LinkageError ignored){return " sample=UNKNOWN";}
    }
    void finish(){
        if(done)return;
        done=true;
        CoopCrTrace.log("stage=input status=UNKNOWN attempts="+(attempts>LIMIT?"LIMIT":attempts));
    }
}
