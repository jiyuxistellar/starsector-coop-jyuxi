package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.intel.PersonBountyIntel;
import coop.career.CoopEncounterRounds;
import coop.combat.CoopBattleResult;
import coop.combat.CoopRoundDefeatProof;
import coop.net.*;
import coop.session.CoopSessionState;
import coop.rewards.CoopRewardJson.*;
import java.util.*;
import java.util.function.BiConsumer;

/** Full per-player bounty payments, separate from contested cargo escrow. Campaign-thread only. */
final class CoopSharedBountyRewards {
    static final String JOURNAL="coop.sharedBountyJournal.v1",RECEIPTS="coop.sharedBountyReceipts.v1";
    private final CoopMessageTransport service;private final CoopSessionState session;private final BiConsumer<String,ObjectValue> send;
    private final Runnable assetsChanged;
    private long nextScan,nextSend;
    CoopSharedBountyRewards(CoopMessageTransport service,CoopSessionState session,BiConsumer<String,ObjectValue> send){this(service,session,send,()->{});}
    CoopSharedBountyRewards(CoopMessageTransport service,CoopSessionState session,BiConsumer<String,ObjectValue> send,Runnable assetsChanged){this.service=service;this.session=session;this.send=send;this.assetsChanged=assetsChanged;}
    private boolean host(){return service.role()==CoopConnectionRole.HOST;}
    @SuppressWarnings("unchecked") private Map<String,String> store(String key){var data=Global.getSector().getPersistentData();Object old=data.get(key);if(old instanceof Map<?,?>)return (Map<String,String>)old;var map=new LinkedHashMap<String,String>();data.put(key,map);return map;}
    private List<PersonBountyIntel> all(){var s=Global.getSector();if(s==null||s.getIntelManager()==null)return List.of();var list=s.getIntelManager().getIntel(PersonBountyIntel.class);var result=new ArrayList<PersonBountyIntel>();if(list!=null)for(Object o:list)if(o instanceof PersonBountyIntel b)result.add(b);return result;}
    private String key(PersonBountyIntel bounty){var person=bounty.getPerson();if(person!=null&&person.getId()!=null&&!person.getId().isBlank())return "person:"+person.getId();var f=bounty.getFleet();return f==null||f.getId()==null?"":"fleet:"+f.getId();}
    private ObjectValue row(String key){var raw=store(JOURNAL).get(key);return raw==null?null:new ObjectValue(raw);}
    private void save(String key,ObjectValue value){store(JOURNAL).put(key,value.toString());}
    private ObjectValue watch(String key,PersonBountyIntel bounty){
        var existing=row(key);
        if(existing!=null)return existing;
        if(store(JOURNAL).size()>=2048)throw new IllegalStateException("bounty journal full");
        var fleet=bounty.getFleet();
        var created=new ObjectValue().put("id",UUID.randomUUID().toString())
                .put("authority",session.localPlayerId()).put("title",Objects.toString(bounty.getName(),"联合赏金"))
                .put("amount",Math.max(0,(int)bounty.getBountyCredits()))
                .put("target",fleet==null?"":Objects.toString(fleet.getId(),""))
                .put("state",bounty.getResult()==null?"WATCHING":"HISTORICAL");
        save(key,created);
        return created;
    }
    void tick(){
        if(!host()||Global.getSector()==null||!service.isConnected())return;long now=System.currentTimeMillis();
        if(now>=nextScan){nextScan=now+1000;for(var bounty:all()){
            String key=key(bounty);if(key.isEmpty())continue;var old=watch(key,bounty);var result=bounty.getResult();
            if(old.getString("state").equals("WATCHING")&&bounty.getFleet()!=null&&bounty.getFleet().getId()!=null&&!bounty.getFleet().getId().isBlank()&&(!old.has("target")||old.getString("target").isEmpty())){old.put("target",bounty.getFleet().getId());save(key,old);}
            if(old.getString("state").equals("WATCHING")&&result!=null){
                if(result.type==PersonBountyIntel.BountyResultType.END_PLAYER_BOUNTY&&result.payment>0)complete(key,old,result.payment,true,old.has("roundPlayers")?CoopRewardCampaignLedger.strings(old.getJSONArray("roundPlayers")):Set.of(session.localPlayerId()));
                else if(result.type==PersonBountyIntel.BountyResultType.END_TIME){old.put("state","EXPIRED");save(key,old);}
            }
        }}
        if(now<nextSend)return;
        payDelegatedDefeats();
        nextSend=now+5000;
        for(String raw:store(JOURNAL).values()){var p=new ObjectValue(raw);if(!p.getString("state").equals("PAYING"))continue;
            var players=p.getJSONArray("players");var ack=p.getJSONObject("acks");
            for(int i=0;i<players.length();i++){String player=players.getString(i);if(ack.has(player))continue;
                if(player.equals(session.localPlayerId())){if(apply(p,player))ack.put(player,"APPLIED");}
                else send.accept(player,grant(p,player));
            }
            if(allAcknowledged(p))p.put("state","PAID");
            save(p.getString("key"),p);
        }
    }
    private boolean allAcknowledged(ObjectValue p){var players=p.getJSONArray("players");var a=p.getJSONObject("acks");for(int i=0;i<players.length();i++)if(!a.has(players.getString(i)))return false;return true;}
    private ObjectValue grant(ObjectValue p,String player){return new ObjectValue().put("action","BOUNTY_GRANT").put("id",p.getString("id")).put("authority",p.getString("authority")).put("player",player).put("title",p.getString("title")).put("amount",p.getInt("amount"));}
    void observeNativeVictory(com.fs.starfarer.api.campaign.BattleAPI battle, Set<String> players){
        if(!host()||battle==null||players.isEmpty()||players.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS)return;
        var enemies=battle.getNonPlayerSideSnapshot();
        if(enemies==null||enemies.isEmpty())return;
        for(var bounty:all()){
            if(bounty.getFleet()==null||!enemies.contains(bounty.getFleet()))continue;
            String key=key(bounty);if(key.isEmpty())continue;
            var old=row(key);if(old==null||!"WATCHING".equals(old.getString("state")))continue;
            old.put("roundPlayers",new ArrayValue(players));
            var clock=Global.getSector().getClock();
            if(clock!=null)old.put("tacticalTime",Long.toString(clock.getTimestamp()));
            save(key,old);
        }
    }
    void observeNativeVictory(BattleAPI battle,EngagementResultAPI result,Set<String> players){
        if(!host()||Global.getSector()==null||players.isEmpty()||players.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS)return;
        var clock=Global.getSector().getClock();
        if(clock==null)return;
        for(var bounty:all()){
            var fleet=bounty.getFleet();
            if(fleet==null||bounty.getResult()!=null)continue;
            var flag=fleet.getFlagship();
            if(flag==null||flag.getCaptain()!=bounty.getPerson()||!CoopRoundDefeatProof.shipLost(battle,result,fleet,flag))continue;
            String key=key(bounty);
            if(key.isEmpty())continue;
            var old=watch(key,bounty);
            if(!"WATCHING".equals(old.getString("state"))||old.has("roundPlayers"))continue;
            old.put("roundPlayers",new ArrayValue(players));
            old.put("tacticalTime",Long.toString(clock.getTimestamp()));
            save(key,old);
        }
    }

    /** Identifies the native wanted officer's original ship when this exact round commits. */
    void sealDelegatedTarget(String battle,String authority,String target){
        var round=delegatedRound(battle,authority,target);
        if(round==null)return;
        for(var bounty:all()){
            String memberId=activeCommanderShip(bounty,target);
            if(memberId.isEmpty())continue;
            String key=key(bounty);
            if(key.isEmpty())continue;
            var contract=watch(key,bounty);
            if(!"WATCHING".equals(contract.getString("state"))||contract.has("tacticalRound"))continue;
            contract.put("commanderRound",battle).put("commanderMember",memberId);
            save(key,contract);
        }
    }

    /** The authenticated authority observed loss of these exact original NPC member IDs. */
    void recordDelegatedCasualties(String battle,String authority,String target,Set<String> members){
        var round=delegatedRound(battle,authority,target);
        if(round==null||Global.getSector().getClock()==null)return;
        var sector=Global.getSector();
        var proof=CoopEncounterRounds.confirmCasualties(sector.getPersistentData(),battle,authority,target,
                sector.getClock().getTimestamp(),members);
        if(proof==null)return;
        for(var bounty:all()){
            String memberId=activeCommanderShip(bounty,target);
            if(memberId.isEmpty()||!proof.memberIds().contains(memberId))continue;
            String key=key(bounty);
            var contract=key.isEmpty()?null:row(key);
            if(contract==null||!"WATCHING".equals(contract.getString("state"))||contract.has("tacticalRound")
                    ||!contract.has("commanderRound")||!battle.equals(contract.getString("commanderRound"))
                    ||!memberId.equals(contract.getString("commanderMember")))continue;
            sealTacticalOutcome(contract,round,target,proof.campaignTimestamp());
            contract.put("commanderProof","MEMBER");
            save(key,contract);
        }
    }

    private CoopEncounterRounds.Round delegatedRound(String battle,String authority,String target){
        var sector=Global.getSector();
        if(!host()||sector==null)return null;
        var round=CoopEncounterRounds.get(sector.getPersistentData(),battle);
        return round!=null&&round.authority().equals(authority)&&round.targets().contains(target)?round:null;
    }

    private static String activeCommanderShip(PersonBountyIntel bounty,String target){
        var fleet=bounty.getFleet();
        if(fleet==null||!target.equals(fleet.getId())||bounty.getResult()!=null||bounty.getPerson()==null)return "";
        float remaining=bounty.getTimeRemainingFraction();
        if(!Float.isFinite(remaining)||remaining<=0f)return "";
        var flagship=fleet.getFlagship();
        if(flagship==null||flagship.getCaptain()!=bounty.getPerson())return "";
        return Objects.toString(flagship.getId(),"");
    }

    private void sealTacticalOutcome(ObjectValue contract,CoopEncounterRounds.Round round,String target,long timestamp){
        contract.put("target",target).put("tacticalRound",round.id()).put("tacticalAuthority",round.authority())
                .put("tacticalTime",Long.toString(timestamp)).put("tacticalHost",session.localPlayerId())
                .put("tacticalPlayers",new ArrayValue(round.players()));
    }

    /** The room host validates the combat authority, lease, and reserved round target before this call. */
    void recordDelegatedDefeat(String battle,String authority,String target){
        var sector=Global.getSector();
        if(!host()||sector==null||sector.getClock()==null)return;
        var round=CoopEncounterRounds.get(sector.getPersistentData(),battle);
        if(round==null||!round.authority().equals(authority)||!round.targets().contains(target))return;
        var data=sector.getPersistentData();
        var proof=CoopEncounterRounds.confirmDefeat(data,battle,authority,target,sector.getClock().getTimestamp());
        if(proof==null)return;
        for(var bounty:all()){
            var fleet=bounty.getFleet();
            if(fleet==null||!target.equals(fleet.getId())||bounty.getResult()!=null)continue;
            float remaining=bounty.getTimeRemainingFraction();
            if(!Float.isFinite(remaining)||remaining<=0f)continue;
            String key=key(bounty);
            if(key.isEmpty())continue;
            var contract=watch(key,bounty);
            if(!"WATCHING".equals(contract.getString("state"))||contract.has("tacticalRound"))continue;
            sealTacticalOutcome(contract,round,target,proof.campaignTimestamp());
            save(key,contract);
        }
    }

    /** Return and battle loss journals completed. Award before any later pursuit can change active Intel. */
    void settleDelegatedDefeat(String battle,String authority,String target){
        if(!host()||Global.getSector()==null)return;
        var data=Global.getSector().getPersistentData();
        var proof=CoopEncounterRounds.settleDefeatReturn(data,battle,authority,target);
        var casualties=CoopEncounterRounds.settleCasualtyReturn(data,battle,authority,target);
        if(proof!=null||casualties!=null)payDelegatedDefeats();
    }

    private void payDelegatedDefeats(){
        var data=Global.getSector().getPersistentData();
        // A logged proof remains payable after native expiry removes the corresponding Intel.
        for(var entry:List.copyOf(store(JOURNAL).entrySet())){
            var contract=new ObjectValue(entry.getValue());
            String state=contract.getString("state");
            if(!state.equals("WATCHING")&&!state.equals("EXPIRED"))continue;
            if(!contract.has("tacticalRound")||!session.localPlayerId().equals(contract.getString("tacticalHost")))continue;
            if(contract.has("commanderProof")){
                var proof=CoopEncounterRounds.casualties(data,contract.getString("tacticalRound"),contract.getString("target"));
                if(proof==null||!proof.returnSettled()||!proof.authority().equals(contract.getString("tacticalAuthority"))
                        ||!proof.memberIds().contains(contract.getString("commanderMember")))continue;
            }else{
                var proof=CoopEncounterRounds.defeat(data,contract.getString("tacticalRound"),contract.getString("target"));
                if(proof==null||!proof.returnSettled()||!proof.authority().equals(contract.getString("tacticalAuthority")))continue;
            }
            int amount=contract.getInt("amount");
            var eligible=CoopRewardCampaignLedger.strings(contract.getJSONArray("tacticalPlayers"));
            if(amount>0&&!eligible.isEmpty())complete(entry.getKey(),contract,amount,false,eligible);
        }
    }

    private void complete(String key,ObjectValue p,int amount,boolean nativeHostPaid,Set<String> players){
        if(amount<=0||amount>1_000_000_000||players.isEmpty()||players.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS)throw new IllegalArgumentException("bounty eligibility");
        var ack=new ObjectValue();if(nativeHostPaid&&players.contains(session.localPlayerId()))ack.put(session.localPlayerId(),"NATIVE");
        p.put("key",key).put("authority",session.localPlayerId()).put("amount",amount).put("players",new ArrayValue(players)).put("acks",ack).put("state","PAYING");save(key,p);nextSend=0;
        coop.util.CoopLog.info(getClass(),"Coop shared bounty confirmed id="+p.getString("id")+" perPlayer="+amount+" players="+players.size()+" nativeHostPaid="+nativeHostPaid);
    }
    /** Called only after authenticated campaign reconciliation, with the return/loss barrier closed. */
    void reconciled(CoopBattleResult result){
        reconciled(result, target -> Set.of(result.engagingPlayerId()));
    }
    void reconciled(CoopBattleResult result,java.util.function.Function<String,Set<String>> roster){
        if(!host()||!"WIN".equals(result.outcome()))return;
        for(var bounty:all()){
            String key=key(bounty);var p=key.isEmpty()?null:row(key);if(p==null||!p.getString("state").equals("WATCHING"))continue;
            String target=p.has("target")?p.getString("target"):"";
            // A full destroyed-fleet result is unambiguous; partial variant-multiset losses
            // cannot prove which officer died and must not fabricate a paid bounty.
            if(target.isEmpty()||!result.destroyedFleetIds().contains(target))continue;
            var nativeResult=bounty.getResult();
            if(nativeResult!=null&&nativeResult.type!=PersonBountyIntel.BountyResultType.END_OTHER&&nativeResult.type!=PersonBountyIntel.BountyResultType.END_PLAYER_BOUNTY)continue;
            boolean paid=nativeResult!=null&&nativeResult.type==PersonBountyIntel.BountyResultType.END_PLAYER_BOUNTY&&nativeResult.payment>0;
            int amount=paid?nativeResult.payment:p.getInt("amount");var eligible=roster.apply(target);if(amount>0&&!eligible.isEmpty())complete(key,p,amount,paid,eligible);
        }
    }
    private boolean apply(ObjectValue p,String player){
        int amount=p.getInt("amount");String id=p.getString("id"),authority=p.getString("authority");
        if(amount<=0||amount>1_000_000_000||id.isBlank()||id.length()>128||!session.localPlayerId().equals(player))throw new IllegalArgumentException("bounty grant scope");
        var journal=store(RECEIPTS);
        String key=authority+":"+player+":"+id;
        String previous=journal.get(key);
        ObjectValue receipt=previous==null?null:new ObjectValue(previous);
        if(receipt!=null){
            if(receipt.getInt("amount")!=amount)throw new IllegalArgumentException("changed bounty amount");
            if("APPLIED".equals(receipt.getString("state")))return true;
        }
        var fleet=Global.getSector().getPlayerFleet();
        if(fleet==null || fleet.getCargo()==null || fleet.getCargo().getCredits()==null)return false;
        var wallet=fleet.getCargo().getCredits();
        if(receipt==null){
            float before=wallet.get(),after=before+amount;
            if(!Float.isFinite(before)||!Float.isFinite(after)||after<=before)return false;
            receipt=new ObjectValue().put("amount",amount).put("state","APPLYING").put("after",Float.toHexString(after));
            journal.put(key,receipt.toString());
            try{wallet.add(amount);}
            catch(RuntimeException|LinkageError ex){coop.util.CoopLog.warn(getClass(),"Bounty credit interrupted, checking the recorded payment id="+id,ex);}
        }
        // Earlier formats have no expected balance. Never issue another payment against an ambiguous receipt.
        if(!"APPLYING".equals(receipt.getString("state")) || !receipt.has("after")
                || !Float.toHexString(wallet.get()).equals(receipt.getString("after")))return false;
        receipt.put("state","APPLIED");
        journal.put(key,receipt.toString());
        try{
            assetsChanged.run();
            var ui=Global.getSector().getCampaignUI();
            if(ui!=null)ui.addMessage("联合赏金到账："+amount+" 星币（每人独立获得）");
        }catch(RuntimeException|LinkageError ex){
            coop.util.CoopLog.warn(getClass(),"Bounty credited; notification unavailable id="+id,ex);
        }
        return true;
    }
    boolean handle(String action,ObjectValue body,String sender){
        if(!action.startsWith("BOUNTY_"))return false;
        if(!host()){
            if(Global.getSettings()!=null&&Global.getSettings().getCurrentState()==com.fs.starfarer.api.GameState.COMBAT)return true;
            if(!action.equals("BOUNTY_GRANT")||!session.remotePlayerId().equals(sender)||!sender.equals(body.getString("authority"))||!session.localPlayerId().equals(body.getString("player")))return true;
            if(apply(body,session.localPlayerId()))send.accept("",new ObjectValue().put("action","BOUNTY_ACK").put("id",body.getString("id")));
        }else if(action.equals("BOUNTY_ACK")){
            for(var e:new ArrayList<>(store(JOURNAL).entrySet())){var p=new ObjectValue(e.getValue());if(!p.getString("state").equals("PAYING")||!p.getString("id").equals(body.getString("id")))continue;
                var players=p.getJSONArray("players");boolean eligible=false;for(int i=0;i<players.length();i++)eligible|=sender.equals(players.getString(i));if(eligible){p.getJSONObject("acks").put(sender,"APPLIED");if(allAcknowledged(p))p.put("state","PAID");save(e.getKey(),p);}break;
            }
        }
        return true;
    }
}
