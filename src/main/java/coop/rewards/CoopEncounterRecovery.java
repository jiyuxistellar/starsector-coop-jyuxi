package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.ShipAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.combat.*;
import coop.net.CoopConnectionRole;
import coop.net.CoopNetStartupConfig;
import coop.session.CoopSessionState;
import java.util.*;

/** Authority evidence belongs to one service, world, accepted encounter and full-session epoch.
 * Socket loss does not transfer ownership. No roster clone or pre-battle equipment is retained. */
final class CoopEncounterRecovery {
    static final class Round {
        final String id,permit;final Set<String> players;
        // FleetEncounterContext accumulates casualties across rounds. A ship becomes salvage
        // in its first loss round only. Retreats are deliberately never registered here.
        final Map<String,Long> enemies=new LinkedHashMap<>();
        boolean nativeReturned;
        CoopNativeCrProof crProof;
        CoopCrTrace trace;
        long weight() {return enemies.values().stream().mapToLong(Long::longValue).sum();}
        final Set<String> unused=new LinkedHashSet<>();
        Set<String> eligible() {
            if (unused.isEmpty()) return players;
            var current=new LinkedHashSet<>(players);
            current.removeAll(unused);
            return Set.copyOf(current);
        }
        final Map<String,Participant> participants=new LinkedHashMap<>();
        // Only campaign members actually returned by RC8. Do not match a
        // reconstructed namesake, or assign a parent hull to a solo child.
        java.lang.ref.WeakReference<EngagementResultForFleetAPI> returnSource;
        Set<FleetMemberAPI> returnedHulls;
        void observeReturn(Collection<FleetMemberAPI> deployed, Collection<FleetMemberAPI> retreated) {
            if (returnedHulls != null) return;
            var confirmed = Collections.newSetFromMap(new IdentityHashMap<FleetMemberAPI, Boolean>());
            if (deployed != null) confirmed.addAll(deployed);
            if (retreated != null) confirmed.addAll(retreated);
            returnedHulls = confirmed;
        }
        List<CoopAllyBattleOutcome> outcomes;
        Round(String id,String permit,Set<String> players){this.id=id;this.permit=Objects.toString(permit,"");this.players=Set.copyOf(players);}
    }
    static final class Binding {
        final SectorAPI sector; final CampaignFleetAPI fleet;
        final long epoch; final String local,authority,sessionId; final boolean host;
        final Set<String> players; final Map<String,String> names;
        final Map<String,Round> rounds=new LinkedHashMap<>();
        Round current;
        // The engine may credit a whole encounter at dismissal, or issue a
        // positive delta before pursuit. Do not allocate that pursuit's new
        // delta across an opening which has already been paid. Multiple deltas
        // up to the same final round retain the same weighted roster.
        private int xpStart, xpEnd;
        List<Round> experienceRounds() {
            var order = new ArrayList<>(rounds.values());
            if (order.get(order.size()-1) != current) throw new IllegalStateException("stale native XP round");
            if (xpEnd < order.size()) {
                xpStart = xpEnd;
                xpEnd = order.size();
            }
            return order.subList(xpStart, xpEnd);
        }
        // Native friendly casualties can be repeated cumulatively on return.
        // This index supplies provenance only. It grants no ownership or payment.
        final Map<String,Round> friendlyOrigins = new LinkedHashMap<>();
        void rememberFriendly(String member) {
            if (member == null || member.isBlank() || friendlyOrigins.containsKey(member)) return;
            friendlyOrigins.put(member, current);
        }
        Round localOrigin(String member) {
            if (source(member) != null) throw new IllegalStateException("conflicting native recovery sides");
            Round origin = friendlyOrigins.get(member);
            if (origin != null) return origin;
            if (rounds.size() == 1) return current;
            throw new IllegalStateException("local recovery has no confirmed loss round");
        }
        Round source(String member) {
            for (Round round:rounds.values()) if(round.enemies.containsKey(member)) return round;
            return null;
        }
        void casualty(String member,long weight) {
            if (member==null || member.isBlank() || weight<0) throw new IllegalArgumentException("invalid casualty");
            Round prior=source(member);
            if(prior==null) current.enemies.put(member,weight);
            else if(prior.enemies.get(member)==0 && weight>0) prior.enemies.put(member,weight);
        }
        Binding(CoopSessionState s,Set<String> players){
            sector=Objects.requireNonNull(Global.getSector());fleet=Objects.requireNonNull(sector.getPlayerFleet());
            epoch=s.lifecycleEpoch();local=s.localPlayerId();host=s.role()==CoopConnectionRole.HOST;
            authority=host?local:s.remotePlayerId();sessionId=s.sessionId();this.players=Set.copyOf(players);
            if(local==null||authority==null||sessionId==null||!players.contains(local)||players.isEmpty()||players.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS)throw new IllegalArgumentException("unbound recovery identity");
            var n=new LinkedHashMap<String,String>();n.put(local,Objects.toString(s.localName(),local));
            for(var p:s.peerRegistry().snapshot())n.put(p.playerId(),p.name());names=Map.copyOf(n);
        }
        boolean valid(CoopSessionState s){return s.lifecycleEpoch()==epoch&&sector==Global.getSector()&&fleet==sector.getPlayerFleet()
                &&Objects.equals(local,s.localPlayerId())&&s.role()==(host?CoopConnectionRole.HOST:CoopConnectionRole.GUEST)
                &&(host||s.remotePlayerId()==null||authority.equals(s.remotePlayerId()));}
    }
    static final class Participant {
        final String owner,memberId; final FleetMemberAPI member; final Round round;
        ShipAPI ship; boolean ambiguous,loss;
        Participant(String owner,String id,FleetMemberAPI member,ShipAPI ship,Round round){this.owner=owner;memberId=id;this.member=member;this.ship=ship;this.round=round;}
        String ledger(){return "shared:"+round.id+":"+owner;}
    }
    private final CoopSessionState session;
    // Values deliberately do not retain their weak BattleAPI keys. Native dialog owns encounter life.
    private final Map<BattleAPI,Binding> bindings=new WeakHashMap<>();
    private final Set<BattleAPI> retired=Collections.newSetFromMap(new WeakHashMap<>());
    private boolean closed;
    CoopEncounterRecovery(CoopSessionState session){this.session=session;}
    private static BattleAPI original(BattleAPI b){return coop.compat.CoopEncounterBattleIdentity.original(b);}
    boolean known(BattleAPI battle){battle=original(battle);return closed||bindings.containsKey(battle)||retired.contains(battle);}
    Binding get(BattleAPI battle){var b=bindings.get(original(battle));return !closed&&b!=null&&b.valid(session)?b:null;}
    Binding bind(BattleAPI battle,String id,Set<String> players,String permit){return bind(battle,id,players,permit,false);}
    Binding bind(BattleAPI battle,String id,Set<String> players,String permit,boolean inherited){
        battle=original(battle);if(closed||battle==null||id==null||id.isBlank()||id.length()>1024||retired.contains(battle))throw new IllegalArgumentException("expired recovery encounter");
        var b=bindings.get(battle);
        if(b!=null&&(!b.valid(session)||!b.current.players.equals(players)&&(!inherited||b.current.outcomes==null||!b.current.players.containsAll(players)||!players.contains(b.local))))throw new IllegalStateException("changed recovery encounter");
        if(b==null){for(var it=bindings.entrySet().iterator();it.hasNext();){var e=it.next();if(!e.getValue().valid(session)){retired.add(e.getKey());it.remove();}}
            if(bindings.size()>=64)throw new IllegalStateException("recovery encounter capacity");b=new Binding(session,players);bindings.put(battle,b);}
        var round=b.rounds.get(id);if(round!=null&&(!round.permit.equals(Objects.toString(permit,""))||!round.players.equals(players)))throw new IllegalArgumentException("changed recovery round");
        boolean fresh=round==null;
        if(round==null){if(b.rounds.size()>=64)throw new IllegalStateException("recovery round capacity");round=new Round(id,permit,players);b.rounds.put(id,round);}b.current=round;
        CoopCrObservation.bound(session,battle,b,fresh);
        if(coop.presence.Flight.on()) coop.presence.Flight.log("BATTLE","ROUND_BIND","CHANGE","INFO",fresh?"FIRST":"EXISTING","",id,b.local,"","battle",coop.presence.Flight.ref(battle),"binding",coop.presence.Flight.ref(b));
        return b;
    }
    /** Called only on first journal observation/object replacement, never for each unchanged frame. */
    void observe(BattleAPI battle,String roundId,String key,ShipAPI ship){
        var b=get(battle);if(b==null||!b.current.id.equals(roundId)||b.current.outcomes!=null||ship==null||ship.isFighter()||ship.isDrone()||ship.isShuttlePod()||ship.isStationModule()||ship.getParentStation()!=null){
            if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","ROSTER_FILTER","CHECK","SKIP",b==null?"UNBOUND":"ROUND_OR_HULL",key,roundId,"","","body",coop.presence.Flight.ref(ship));return;
        }
        var id=CoopBattleEntityId.fromWireKey(key);String source=id.localEntityId();
        if(!b.current.players.contains(id.playerId())||b.local.equals(id.playerId()))return;
        if(source.startsWith("fleet-member:"))source=source.substring("fleet-member:".length());if(source.isBlank())return;
        var member=ship.getFleetMember();if(member==null||member.isFighterWing()||member.isStation())return;
        var prior=b.current.participants.get(key);
        if(prior!=null){if(prior.member!=member)prior.ambiguous=true;else prior.ship=ship;
           coop.presence.Flight.log("BATTLE","ROSTER_EXISTING","READ",prior.ambiguous?"HOLD":"SKIP",prior.ambiguous?"IDENTITY_CONFLICT":"DEDUP",key,roundId,id.playerId(),source);return;}
        int count=0;for(var round:b.rounds.values())for(var p:round.participants.values()){
            count++;if(Objects.equals(p.member.getId(),member.getId())&&(p.member!=member||!p.owner.equals(id.playerId())||!p.memberId.equals(source)))throw new IllegalStateException("ambiguous recovery member identity");}
        if(count>=256)throw new IllegalStateException("recovery participant capacity");
        b.current.participants.put(key,new Participant(id.playerId(),source,member,ship,b.current));
        if(b.current.trace!=null) CoopCrTrace.registered(battle,b.current.participants.get(key),key);
        // An expiry classification is provisional until the original round is sealed.
        b.current.unused.remove(id.playerId());
        if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","ROSTER_ADD","WRITE","OK","RECOVERY_ONLY",key,roundId,id.playerId(),source,"body",coop.presence.Flight.ref(ship),"member",coop.presence.Flight.ref(member),"size",b.current.participants.size());
    }
    // Side-effect free comparison at RC8's native callback. An id match alone is
    // insufficient: an ally may have been recreated between tactical and campaign play.
    List<String> readiness(com.fs.starfarer.api.combat.EngagementResultAPI result) {
        if(result==null || result.getBattle()==null)return List.of();
        var b=get(result.getBattle());
        if(b==null || b.current==null || b.current.participants.isEmpty())return List.of();
        var allies=result.didPlayerWin()?result.getWinnerResult():result.getLoserResult();
        if(allies==null)return List.of();
        var deployed=allies.getDeployed();
        var retreated=allies.getRetreated();
        var rows=new ArrayList<String>();
        for(var p:b.current.participants.values()){
            if(p.ambiguous || p.round!=b.current)continue;
            var repair=p.member.getRepairTracker();
            var sealed=b.current.outcomes==null?Optional.<Float>empty():b.current.outcomes.stream()
                    .filter(x->x.ownerPlayerId().equals(p.owner)).flatMap(x->x.survivors().stream())
                    .filter(x->x.memberId().equals(p.memberId)).map(CoopAllyBattleOutcome.Survivor::cr).findFirst();
            var source=result.getBattle().getSourceFleet(p.member);
            var crew=p.member.getCrewComposition();
            var cargo=source==null?null:source.getCargo();
            var destroyed=allies.getDestroyed();
            var disabled=allies.getDisabled();
            rows.add("round="+p.round.id+" owner="+p.owner+" member="+p.memberId
                    +" deployed="+(deployed==null?"?":deployed.stream().anyMatch(m->m==p.member))
                    +" retreated="+(retreated==null?"?":retreated.stream().anyMatch(m->m==p.member))
                    +" nativeCR="+(repair==null?"?":repair.getCR())+" sealedCR="+sealed.map(String::valueOf).orElse("?")
                    +" rawCR="+(repair==null?"?":repair.getBaseCR())+" deployCost="+p.member.getDeployCost()
                    +" destroyed="+(destroyed==null?"?":destroyed.stream().anyMatch(m->m==p.member))
                    +" disabled="+(disabled==null?"?":disabled.stream().anyMatch(m->m==p.member))
                    +" source="+(source==null?"?":source==b.fleet?"local":"other")
                    +" memberCrew="+(crew==null?"?":crew.getCrew())+" sourceCrew="+(cargo==null?"?":cargo.getCrew()));
        }
        return rows;
    }
    List<CoopAllyBattleOutcome> finish(Binding b){
        var round=b.current;if(round.outcomes!=null)return round.outcomes;
        var dead=new LinkedHashMap<String,List<String>>();var live=new LinkedHashMap<String,List<CoopAllyBattleOutcome.Survivor>>();
        for(String owner:round.players)if(!owner.equals(b.local)){dead.put(owner,new ArrayList<>());live.put(owner,new ArrayList<>());}
        // Validate all evidence before freezing any outcome; native recovery may change ShipAPI afterwards.
        for(var p:round.participants.values()){
            if(p.ambiguous)throw new IllegalStateException("ambiguous recovery participant");
            boolean hulk=p.ship.isHulk();float hp=hulk?0:p.ship.getHitpoints();
            boolean loss=hulk||Float.isFinite(hp)&&hp<=0;
            float max=loss?1:p.ship.getMaxHitpoints(),cr=loss?0:p.ship.getCurrentCR();
            if(!loss&&(!Float.isFinite(hp)||!Float.isFinite(max)||max<=0||!Float.isFinite(cr)))throw new IllegalStateException("unreadable participant outcome");
            dead.computeIfAbsent(p.owner,k->new ArrayList<>());live.computeIfAbsent(p.owner,k->new ArrayList<>());
            if(coop.presence.Flight.on()) coop.presence.Flight.log("BATTLE","RETURN_HULL","READ","INFO",loss?"LOSS":"SURVIVED","",round.id,p.owner,p.memberId,
                "body",coop.presence.Flight.ref(p.ship),"destroyed",loss,"hp",hulk?null:hp,"cap",loss?null:max,"tacticalCr",loss?null:cr);
            if(loss)dead.get(p.owner).add(p.memberId);else live.get(p.owner).add(new CoopAllyBattleOutcome.Survivor(p.memberId,hp/max,cr));
        }
        var outcomes=new ArrayList<CoopAllyBattleOutcome>();for(String owner:dead.keySet())outcomes.add(new CoopAllyBattleOutcome(owner,dead.get(owner),live.get(owner)));
        for(var p:round.participants.values()){p.loss=dead.get(p.owner).contains(p.memberId);p.ship=null;}
        round.outcomes=List.copyOf(outcomes);return round.outcomes;
    }
    List<Participant> losses(Binding b){if(b==null||!b.valid(session))return List.of();var out=new ArrayList<Participant>();for(var round:b.rounds.values())if(round.outcomes!=null)for(var p:round.participants.values())if(p.loss&&!p.ambiguous)out.add(p);return out;}
    boolean released(BattleAPI battle){return !closed && retired.contains(original(battle));}
    void release(BattleAPI battle){battle=original(battle);CoopCrObservation.release(session,battle);var removed=bindings.remove(battle);if(removed!=null){
            retired.add(battle);
            if(coop.presence.Flight.on())coop.presence.Flight.log("BATTLE","ROUND_RELEASE","WRITE","INFO","RETIRED","",removed.current==null?"":removed.current.id,removed.local,"","binding",coop.presence.Flight.ref(removed),"battle",coop.presence.Flight.ref(battle));
        }}
    void close(){closed=true;bindings.clear();retired.clear();}
}
