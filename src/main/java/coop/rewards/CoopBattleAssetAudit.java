package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.career.CoopEncounterRounds;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopMessages;
import coop.rewards.CoopEncounterRecovery.Binding;
import coop.rewards.CoopEncounterRecovery.Participant;
import coop.rewards.CoopRewardJson.ObjectValue;
import coop.session.CoopSessionState;
import coop.util.CoopLog;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;

/**
 * Opt-in observations, never settlement evidence. Member and ledger tokens can be compared
 * across seats. Fleet and member object references only make sense in this JVM. Crew totals
 * belong to a fleet, not to every row showing that fleet. A later option may include rescue
 * and other native effects, so the balance difference alone is not a rescue receipt.
 */
public final class CoopBattleAssetAudit {
    private CoopBattleAssetAudit() {}
    private static final long START=System.nanoTime();
    private static long sequence;
    private static final Map<String,String> recent=new LinkedHashMap<>();

    private static void observe(String stage,Runnable read) {
        if(!Boolean.getBoolean("coop.cutAudit"))return;
        try { read.run(); }
        catch(RuntimeException|LinkageError ex) {
            // Only observer reads are inside this boundary. Report a gap, never an invented zero.
            emit("stage="+stage+" unavailable="+ex.getClass().getSimpleName(),"");
        }
    }

    private static synchronized void emit(String key,String data) {
        if(data.equals(recent.put(key,data)))return;
        if(recent.size()>2048)recent.remove(recent.keySet().iterator().next());
        CoopLog.info(CoopBattleAssetAudit.class,"Coop asset pair seq="+(++sequence)
                +" dtUs="+((System.nanoTime()-START)/1000)+" "+key+" "+data);
    }

    private static String token(String id) {
        if(id==null||id.isBlank())return "?";
        try {
            byte[] bytes=MessageDigest.getInstance("SHA-256").digest(id.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(bytes,0,12);
        } catch(NoSuchAlgorithmException ex) { throw new IllegalStateException(ex); }
    }

    private static String ref(Object o){return o==null?"?":Integer.toHexString(System.identityHashCode(o));}
    private static String crew(CampaignFleetAPI fleet){
        var cargo=fleet==null?null:fleet.getCargo();
        return cargo==null?"?":String.valueOf(cargo.getCrew());
    }

    private record Scope(String key, CampaignFleetAPI local) {
        static Scope read(CoopSessionState s,String stage,String round){
            var sector=Global.getSector();
            var local=sector==null?null:sector.getPlayerFleet();
            // get() on the journal alone can initialize its mutable table. Copy the top-level
            // map before reading to protect a missing or corrupt table. Never call RC8 getDataFor here.
            var saved=sector==null||round==null?null:sector.getPersistentData();
            var known=saved==null?null:CoopEncounterRounds.get(new HashMap<>(saved),round);
            String parent=known==null?"?":known.parent().isEmpty()?"root":token(known.parent());
            return new Scope("stage="+stage+" session="+token(s.sessionId())+" seat="+token(s.localPlayerId())
                    +" epoch="+s.lifecycleEpoch()+" round="+token(round)+" parent="+parent,local);
        }
        void ship(String owner,String member,String op,FleetMemberAPI hull,CampaignFleetAPI source,String event,String details){
            String kind=source==null?"unknown":local==source?"local":"other";
            if(kind.equals("other")){
                var memory=source.getMemoryWithoutUpdate();
                if(memory!=null&&memory.getBoolean(CoopMirrorTags.PLAYER_MIRROR_TAG))kind="mirror";
            }
            var repair=hull==null?null:hull.getRepairTracker();
            var people=hull==null?null:hull.getCrewComposition();
            var status=hull==null?null:hull.getStatus();
            emit(key+" owner="+token(owner)+" member="+token(member)+" op="+token(op)
                            +" engine="+token(hull==null?null:hull.getId())+" event="+event,
                    "ref="+ref(hull)+" source="+kind+" fleet="+ref(source)
                            +" fleetId="+token(source==null?null:source.getId())
                            +" player="+(source==null?"?":source.isPlayerFleet())
                            +" cr="+(repair==null?"?":repair.getCR())+" raw="+(repair==null?"?":repair.getBaseCR())
                            +" cost="+(hull==null?"?":hull.getDeployCost())+" hull="+(status==null?"?":status.getHullFraction())
                            +" crew="+(people==null?"?":people.getCrew())+" sourceCrew="+crew(source)
                            +" localCrew="+crew(local)+" "+details);
        }

        void ownerHull(String owner,String id,String op,String event,String details){
            var roster=members(local);
            FleetMemberAPI exact=null;
            int matches=0;
            if(roster!=null)for(var m:roster)if(m!=null&&id.equals(m.getId())){matches++;exact=m;}
            ship(owner,id,op,matches==1?exact:null,local,event,
                    "present="+(roster==null?"?":matches)+" "+details);
        }
    }

    private static List<FleetMemberAPI> members(CampaignFleetAPI fleet){
        var data=fleet==null?null:fleet.getFleetData();
        return data==null?null:data.getMembersListCopy();
    }

    /** An offer may already have a native encounter. Do not label that snapshot pre-merge. */
    public static void roster(CoopSessionState session,String round){
        CoopCrLedger.roster(session,round);
        String stage=round==null?"SESSION_ROSTER":"OFFER_ROSTER";
        coop.presence.Flight.log("CR","ROSTER_ROUTE","CHANGE","INFO",stage,"",round,"","");
        observe(stage,()->{
            var scope=Scope.read(session,stage,round);
            var rows=members(scope.local);
            String size="count="+(rows==null?"?":rows.size())+" battleRef="+ref(scope.local==null?null:scope.local.getBattle());
            emit(scope.key+" event=roster",size+" localCrew="+crew(scope.local));
            if(rows!=null)for(var m:rows)if(m!=null)
                scope.ship(session.localPlayerId(),m.getId(),null,m,scope.local,"roster",size);
        });
    }

    private static String sealed(Participant p){
        if(p==null||p.round.outcomes==null)return "?";
        for(var order:p.round.outcomes)if(order.ownerPlayerId().equals(p.owner)){
            if(order.destroyedMemberIds().contains(p.memberId))return "destroyed";
            for(var s:order.survivors())if(s.memberId().equals(p.memberId))return String.valueOf(s.cr());
        }
        return "?";
    }

    private static void participant(Scope scope,BattleAPI battle,Participant p,String event,String which) {
        if(p.ambiguous)return;
        scope.ship(p.owner,p.memberId,p.ledger(),p.member,battle.getSourceFleet(p.member),
                event,"class="+which+" sealed="+sealed(p));
    }

    static void tactical(CoopSessionState session,BattleAPI battle,Binding b) {
        observe("TACTICAL",()->{
            var scope=Scope.read(session,"TACTICAL",b.current.id);
            for(var p:b.current.participants.values())participant(scope,battle,p,"seal","observed");
        });
    }

    static void nativePass(CoopSessionState session,CoopEncounterRecovery recovery,EngagementResultAPI result,boolean after) {
        String stage=after?"NATIVE_AFTER":"NATIVE_BEFORE";
        observe(stage,()->{
            var battle=result==null?null:result.getBattle();
            var b=battle==null?null:recovery.get(battle);
            if(b==null)return;
            var scope=Scope.read(session,stage,b.current.id);
            var side=result.didPlayerWin()?result.getWinnerResult():result.getLoserResult();
            if(side==null){emit(scope.key,"unavailable=noSide");return;}
            var participants=new IdentityHashMap<FleetMemberAPI,Participant>();
            for(var p:b.current.participants.values())if(!p.ambiguous)participants.put(p.member,p);
            // RC8 can return a new object with the same id. Never join its numbers to the original.
            var groups=new LinkedHashMap<String,List<FleetMemberAPI>>();
            groups.put("Destroyed",side.getDestroyed());groups.put("Disabled",side.getDisabled());
            groups.put("Deployed",side.getDeployed());groups.put("Retreated",side.getRetreated());
            groups.put("Reserves",side.getReserves());
            var seen=Collections.newSetFromMap(new IdentityHashMap<FleetMemberAPI,Boolean>());
            var local=members(scope.local);
            for(var group:groups.entrySet())if(group.getValue()!=null)for(var m:group.getValue()){
                if(m==null||m.isFighterWing())continue;
                seen.add(m);
                var p=participants.get(m);
                if(p!=null)participant(scope,battle,p,"return",group.getKey());
                else{
                    var source=battle.getSourceFleet(m);
                    boolean own=source==scope.local&&local!=null&&local.stream().anyMatch(x->x==m);
                    scope.ship(own?b.local:null,own?m.getId():null,null,m,source,"return",
                            "class="+group.getKey()+" sealed=?");
                }
            }
            for(var p:participants.values())if(!seen.contains(p.member))participant(scope,battle,p,"return","notListed");
        });
    }

    static void option(CoopSessionState session,CoopEncounterRecovery recovery,BattleAPI battle,Object option,boolean after) {
        if(!(option instanceof OptionId id))return;
        String stage=after?"OPTION_AFTER":"OPTION_BEFORE";
        observe(stage,()->{
            Binding b=battle==null?null:recovery.get(battle);
            if(b==null||b.current.outcomes==null)return;
            var scope=Scope.read(session,stage,b.current.id);
            emit(scope.key+" option="+id.name()+" summary=yes","localCrew="+crew(scope.local));
            for(var p:b.current.participants.values())participant(scope,battle,p,id.name(),"observed");
        });
    }

    public static void delivery(CoopSessionState session,CoopMessages.AllyBattleResult result,boolean after) {
        String stage=after?"OWNER_AFTER":"OWNER_BEFORE";
        observe(stage,()->owner(stage,session,result));
    }

    static void acknowledged(CoopSessionState session,ObjectValue row){
        observe("OWNER_ACK",()->{
            var message=new CoopMessages.Message(CoopMessages.Type.ALLY_BATTLE_RESULT,session.sessionId(),0,0,
                    row.getString("payload"),session.remotePlayerId());
            owner("OWNER_ACK",session,CoopMessages.parseAllyBattleResult(message));
        });
    }

    private static void owner(String stage,CoopSessionState session,CoopMessages.AllyBattleResult result){
        String op=result.ledgerId(), owner=result.outcome().ownerPlayerId();
        if(!op.startsWith("shared:")||!op.endsWith(":"+owner)||!owner.equals(session.localPlayerId()))return;
        String round=op.substring("shared:".length(),op.length()-owner.length()-1);
        var scope=Scope.read(session,stage,round);
        for(var id:result.outcome().destroyedMemberIds())scope.ownerHull(owner,id,op,"loss","sealed=destroyed");
        for(var item:result.outcome().survivors())scope.ownerHull(owner,item.memberId(),op,"loss","sealed="+item.cr());
    }

    static void repair(CoopSessionState session,ObjectValue pool,ObjectValue row,String receipt,String phase) {
        String stage="REPAIR_"+phase;
        observe(stage,()->{
            String scope=pool.has("repairEncounter")?pool.getString("repairEncounter"):"";
            String round=row.has("recoveryOrigin")?row.getString("recoveryOrigin"):
                    scope.startsWith("round:")?scope.substring(6):null;
            String required=row.has("requiredLossLedger")?token(row.getString("requiredLossLedger")):"?";
            Scope.read(session,stage,round).ownerHull(session.localPlayerId(),row.getString("memberId"),receipt,
                    row.getString("kind"),"required="+required);
        });
    }
}
