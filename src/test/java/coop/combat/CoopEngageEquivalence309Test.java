package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.*;
import coop.session.*;
import coop.testing.TestSessions;
import coop.time.CoopSharedPauseCoordinator;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.stream.Stream;
import org.json.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.get;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.set;
import static org.junit.jupiter.api.Assertions.*;

/** Same test classes and deterministic input run against actual 108/candidate JARs in isolated JVMs.
 * Ordered queries, clock/sequence effects and whole wire messages remain ordered in each observation.
 * No candidate-only entry helper or record is referenced by this test.
 */
class CoopEngageEquivalence309Test {
    private static String json(Object value) throws Exception {
        if(value instanceof JSONObject object) {
            var keys=new ArrayList<String>();var iterator=object.keys();
            while(iterator.hasNext())keys.add(String.valueOf(iterator.next()));
            Collections.sort(keys);var parts=new ArrayList<String>();
            for(String key:keys)parts.add(JSONObject.quote(key)+":"+json(object.get(key)));
            return "{"+String.join(",",parts)+"}";
        }
        if(value instanceof JSONArray array) {
            var parts=new ArrayList<String>();for(int i=0;i<array.length();i++)parts.add(json(array.get(i)));
            return "["+String.join(",",parts)+"]";
        }
        if(value==null||value==JSONObject.NULL)return "null";
        return value instanceof String?JSONObject.quote((String)value):String.valueOf(value);
    }
    private static String message(CoopMessages.Message message) {
        try {
            return message.type()+"|"+message.sessionId()+"|"+message.seq()+"|"+message.sentAtMillis()
                    +"|"+message.senderId()+"|"+json(new JSONObject(message.payloadJson()));
        } catch(Exception error) { throw new AssertionError(error); }
    }
    private static Object nullable(Object value) { return value==null?JSONObject.NULL:value; }
    private static JSONArray setValue(Collection<?> value) {
        // Business sets have no wire ordering. Native/wire traces themselves are never sorted.
        return new JSONArray(new TreeSet<>(value.stream().map(String::valueOf).toList()));
    }
    private static void fixedLeases(CoopSessionState session) throws Exception {
        Field field=session.peerRegistry().getClass().getDeclaredField("peers");field.setAccessible(true);
        for(var entry:((Map<?,?>)field.get(session.peerRegistry())).entrySet()) {
            Field lease=entry.getValue().getClass().getDeclaredField("peerSessionId");lease.setAccessible(true);
            lease.set(entry.getValue(),"lease-"+entry.getKey());
        }
    }

    private static final class TraceNet extends coop.testing.RecordingNetService {
        final List<String> effects;
        Runnable poll=()->{};
        long allocated;
        TraceNet(CoopConnectionRole role,int guests,List<String> effects) { super(role,guests);this.effects=effects; }
        @Override public boolean isConnected() {
            effects.add("connected");poll.run();return connected;
        }
        @Override public boolean isPeerConnected(String player) {
            boolean ready=super.isPeerConnected(player);effects.add("peer:"+player+":"+ready);return ready;
        }
        @Override public long nextSeq() { allocated=super.nextSeq();effects.add("sequence:"+allocated);return allocated; }
        @Override public void send(CoopMessages.Message message) {
            effects.add("send:"+message(message));super.send(message);
        }
        @Override public boolean sendToPeerIfConnected(String player,CoopMessages.Message message) {
            effects.add("route:"+player);return super.sendToPeerIfConnected(player,message);
        }
        @Override public void flushOutbound() { effects.add("flush");super.flushOutbound(); }
    }

    private static final class Rig implements AutoCloseable {
        final List<String> effects=new ArrayList<>();
        final IdentityHashMap<Object,String> names=new IdentityHashMap<>();
        final Map<String,Object> saved=new LinkedHashMap<>();
        final CoopSessionState session;
        final TraceNet net;
        final CoopBattleBridge bridge;
        final List<String> peers=new ArrayList<>();
        final List<CampaignFleetAPI> enemySide=new ArrayList<>();
        final SectorAPI oldSector=Global.getSector();
        final CombatEngineAPI oldEngine=Global.getCombatEngine();
        final CampaignFleetAPI player;
        final Target target;
        final BattleAPI battle;
        final InteractionDialogAPI dialog;
        final SectorAPI sector;
        final LocationAPI location;
        final Object menu;
        boolean hostile=true;
        int clocks;
        String result="not invoked";

        Rig(CoopConnectionRole role,int guestCount,String kind) throws Exception {
            Global.setSector(null);Global.setCombatEngine(null);
            session=role==CoopConnectionRole.HOST?TestSessions.activeHostSession()
                    :role==CoopConnectionRole.GUEST?TestSessions.activeGuestSession():new CoopSessionState(()->"unused");
            if(role==CoopConnectionRole.HOST) {
                peers.add(session.remotePlayerId());
                for(int n=2;n<=guestCount;n++) {
                    String peer="engage-peer-"+n;peers.add(peer);
                    session.hostAcceptGuest(new CoopPlayerInfo(peer,"Guest "+n),3);
                    session.hostAcceptHandshakeForPeer(peer);
                    session.recordHostSeedLockOfferForPeer(peer,TestSessions.SEED,"seed-a","fingerprint-a");
                    assertTrue(session.confirmPeerSeedLock(peer));
                }
                assertEquals(guestCount,session.peerRegistry().size());
                assertTrue(session.peerRegistry().snapshot().stream().allMatch(p->p.handshakeValidated()&&p.seedLocked()));
            }
            fixedLeases(session);
            net=new TraceNet(role,Math.max(1,guestCount),effects);
            if(role==CoopConnectionRole.HOST)net.connectedPeerIds.addAll(peers);
            else if(role==CoopConnectionRole.GUEST)net.connectedPeerIds.add(session.remotePlayerId());
            bridge=new CoopBattleBridge(net,session,()->{clocks++;effects.add("clock:1000");return 1000L;},new CoopSharedPauseCoordinator());
            location=named("location",LocationAPI.class,(method,args)->switch(method) {
                case "getId"->"corvus";case "getName","getNameWithLowercaseType"->"Corvus";default->null;
            });
            battle=named("battle",BattleAPI.class,(method,args)->switch(method) {
                case "getNonPlayerSide"->enemySide;case "isInvolved"->true;default->null;
            });
            player=named("player",CampaignFleetAPI.class,(method,args)->switch(method) {
                case "getId"->"player";case "getBattle"->battle;case "getContainingLocation"->location;
                case "isHostileTo"->hostile;default->null;
            });
            target=new Target("npc",kind.equals("market"));
            boolean proven=Set.of("known","survivors","reconnect","solo","data-failure").contains(kind);
            Object context=kind.equals("market")?null:proven
                    ?new CoopFreshPursuitInvitation297Test.ReturnedContext(battle)
                    :named("context",FleetEncounterContextPlugin.class,(method,args)->method.equals("getBattle")?battle:null);
            menu=new CoopD11BFContinuationTest.Menu(context);names.put(menu,"menu");
            SectorEntityToken nonFleet=named("non-fleet",SectorEntityToken.class,(method,args)->null);
            var nativeOptions=api(OptionPanelAPI.class,(method,args)->method.equals("hasOption")?args[0]==OptionId.PURSUE:null);
            dialog=named("dialog",InteractionDialogAPI.class,(method,args)->switch(method) {
                case "getOptionPanel"->nativeOptions;
                case "getPlugin"->menu;case "getInteractionTarget"->kind.equals("non-fleet")?nonFleet:target.fleet;
                default->null;
            });
            var ui=named("campaign-ui",CampaignUIAPI.class,(method,args)->method.equals("getCurrentInteractionDialog")?dialog:null);
            sector=named("sector",SectorAPI.class,(method,args)->switch(method) {
                case "getPlayerFleet"->player;case "getCampaignUI"->ui;case "getPersistentData"->saved;default->null;
            });
            Global.setSector(sector);
            set(bridge,"initialInitiatorTarget","stale-target");
            set(bridge,"requestedHostFleetId","requested-fleet");set(bridge,"requestedHostInvitePlayerId","requester");
            set(bridge,"requestedHostInviteSeq",44L);set(bridge,"requestedHostInviteAt",55L);set(bridge,"hostInvitePromptVisible",true);
            ((CoopBattleEntryState<?,?>)get(bridge,"battleEntryState")).requireInitialStart("old-start-owner");
            if(kind.equals("market"))target.nativeBattle=null;
            if(kind.equals("neutral"))hostile=false;
            if(kind.equals("blank"))target.id="";
            if(kind.equals("support")) {
                hostile=false;set(bridge,"pendingEncounterInitiator",peers.get(0));
                set(bridge,"acceptedHostEntryDialog",dialog);set(bridge,"acceptedHostEntryOwner",peers.get(0));
                set(bridge,"acceptedHostEntryTarget","npc");
            }
            if(proven) {
                var prior=transition(true);
                var getter=CoopBattleBridge.class.getDeclaredMethod("continuation");getter.setAccessible(true);
                set(getter.invoke(bridge),"dispatchVersion","handoff|token|"+session.peerRegistry().peerSessionId(peers.get(0)));
                set(bridge,"sharedEncounterInitiator",peers.get(0));
                ((Map<BattleAPI,String>)get(bridge,"encounterInitiators")).put(battle,peers.get(0));
                ((Map<BattleAPI,Set<String>>)get(bridge,"rewardParticipants")).put(battle,
                        kind.equals("solo")?Set.of(session.localPlayerId()):new LinkedHashSet<>(List.of(session.localPlayerId(),peers.get(0))));
                if(kind.equals("reconnect")) {
                    session.peerRegistry().markReconnecting(peers.get(0));
                    boolean[] renewed={false};
                    net.poll=()-> {
                        if(renewed[0])return;
                        renewed[0]=true;effects.add("renew:"+peers.get(0));
                        session.peerRegistry().markHandshakeValidated(peers.get(0),session.sessionId());
                        try {
                            fixedLeases(session);
                            Field field=session.peerRegistry().getClass().getDeclaredField("peers");field.setAccessible(true);
                            Object peer=((Map<?,?>)field.get(session.peerRegistry())).get(peers.get(0));
                            Field lease=peer.getClass().getDeclaredField("peerSessionId");lease.setAccessible(true);
                            lease.set(peer,"renewed-lease-"+peers.get(0));
                        } catch(Exception failure) { throw new AssertionError(failure); }
                    };
                }
                assertEquals(CoopBattleTransition.Phase.CLOSED,prior.phase());
            }
            if(kind.equals("survivors")||kind.equals("data-failure")) {
                enemySide.add(null);
                var absent=new Target("no-data",false);absent.missingData=true;enemySide.add(absent.fleet);
                var empty=new Target("empty-defender",false);empty.members=0;enemySide.add(empty.fleet);
                var station=new Target("station-defender",true);enemySide.add(station.fleet);
                var survivor=new Target("survivor",false);enemySide.add(survivor.fleet);
                if(kind.equals("data-failure"))survivor.throwSecondData=true;
            }
            if(kind.equals("held")||kind.equals("active"))transition(false);
            effects.clear();clocks=0;
        }

        private CoopBattleTransition transition(boolean closed) throws Exception {
            String prior=CoopBattleIdentity.createId(session.sessionId(),session.localPlayerId(),77);
            var transition=new CoopBattleTransition(session.sessionId(),"st1."+prior,prior,session.localPlayerId(),new LinkedHashSet<>(peers),1);
            transition.apply(CoopBattleTransition.Action.OFFER,session.localPlayerId(),"",1);
            for(String peer:peers)transition.apply(CoopBattleTransition.Action.ACCEPT,peer,"",1);
            transition.apply(CoopBattleTransition.Action.START,session.localPlayerId(),"",1);
            for(String peer:peers)transition.apply(CoopBattleTransition.Action.SCENE_READY,peer,"",1);
            transition.apply(CoopBattleTransition.Action.COMMIT,session.localPlayerId(),"",1);
            if(closed) {
                transition.apply(CoopBattleTransition.Action.RETURN_BEGIN,session.localPlayerId(),"WIN",1);
                for(String peer:peers)transition.apply(CoopBattleTransition.Action.RETURN_READY,peer,"",1);
                transition.apply(CoopBattleTransition.Action.RETURN_COMMIT,session.localPlayerId(),"",1);
            }
            set(bridge,"sharedBattleTransition",transition);return transition;
        }

        private <T> T named(String name,Class<T> type,java.util.function.BiFunction<String,Object[],Object> answers) {
            T value=api(type,(method,args)-> {
                effects.add("native:"+name+"."+method+arguments(args));
                return answers.apply(method,args);
            });names.put(value,name);return value;
        }
        private String arguments(Object[] args) {
            if(args==null||args.length==0)return "";
            var values=new ArrayList<String>();for(Object arg:args)values.add(reference(arg));
            return "("+String.join(",",values)+")";
        }
        private String reference(Object value) {
            if(value==null)return "null";
            if(value instanceof String||value instanceof Number||value instanceof Boolean||value instanceof Enum<?>)return String.valueOf(value);
            String name=names.get(value);if(name!=null)return name;
            if(value==saved)return "saved";
            return value.getClass().getSimpleName();
        }
        private final class Target {
            String id;boolean station,missingData,throwSecondData;int members=1,dataReads;
            BattleAPI nativeBattle;
            final CampaignFleetAPI fleet;
            Target(String id,boolean station) {
                this.id=id;this.station=station;nativeBattle=battle;
                var market=named("market-"+id,MarketAPI.class,(method,args)->method.equals("getId")?"jangala":null);
                var memory=named("memory-"+id,MemoryAPI.class,(method,args)->method.equals("get")&&this.station?market:null);
                var data=named("data-"+id,FleetDataAPI.class,(method,args)->method.equals("getNumMembers")?members:null);
                fleet=named(id,CampaignFleetAPI.class,(method,args)->switch(method) {
                    case "getId"->this.id;case "getName"->"Enemy "+this.id;
                    case "getBattle"->nativeBattle;case "getMemoryWithoutUpdate"->memory;
                    case "isStationMode"->this.station;case "isHostileTo"->hostile;
                    case "getFleetData"->{dataReads++;if(throwSecondData&&dataReads==2)throw new IllegalStateException("fleet data unavailable");yield missingData?null:data;}
                    default->null;
                });
            }
        }

        void invoke(String kind) {
            Object option=Set.of("fresh-pursuit","known","survivors","reconnect","solo","held","data-failure").contains(kind)?OptionId.PURSUE:OptionId.ENGAGE;
            if(kind.equals("market"))option="mktEngage";
            if(kind.equals("wrong-option"))option="leave-other";
            try { result=String.valueOf(bridge.onHostFleetEngageSelected(kind.equals("null-dialog")?null:dialog,"choice",option,"native")); }
            catch(RuntimeException|LinkageError failure) {
                result=failure.getClass().getName()+":"+failure.getMessage();
                if(failure.getCause()!=null)result+="|cause="+failure.getCause().getClass().getName()+":"+failure.getCause().getMessage();
            }
        }

        JSONObject observation() throws Exception {
            // Observation getters occur after copying the complete invoked-operation trace.
            var trace=new JSONArray(new ArrayList<>(effects));var out=new JSONObject();
            out.put("effects",trace);out.put("result",result);out.put("clocks",clocks);
            out.put("messages",new JSONArray(net.sent.stream().map(CoopEngageEquivalence309Test::message).toList()));
            out.put("flushed",new JSONArray(net.flushed.stream().map(CoopEngageEquivalence309Test::message).toList()));
            var routes=new JSONObject();for(var route:net.strictRoutes.entrySet())
                routes.put(route.getKey(),new JSONArray(route.getValue().stream().map(CoopEngageEquivalence309Test::message).toList()));
            out.put("routes",routes);
            out.put("seq",net.allocated);out.put("saved",new JSONObject(saved));
            var peerStates=new JSONArray();for(var peer:session.peerRegistry().snapshot()) {
                peerStates.put(new JSONObject().put("player",peer.playerId()).put("name",peer.name()).put("status",peer.status().name())
                        .put("handshake",peer.handshakeValidated()).put("session",nullable(peer.sessionId()))
                        .put("lease",nullable(peer.peerSessionId())).put("seed",nullable(peer.seedLong()))
                        .put("seedString",nullable(peer.seedString())).put("fingerprint",nullable(peer.sectorFingerprint()))
                        .put("seedConfirmed",peer.seedLockConfirmed()));
            }out.put("peers",peerStates);
            for(String name:List.of("initialInitiatorTarget","pendingEncounterInitiator","sharedEncounterInitiator","sharedEncounterInitiatorName",
                    "pursuitParent","pendingPreEngageBattleId","pendingPreEngageTargetId","pendingPreEngageAtMillis",
                    "sharedTransitionTimeoutReported","sharedTransitionEnemySummary","sharedTransitionLocationName",
                    "hostSoloDeclinedBattleId","requestedHostFleetId","requestedHostInvitePlayerId","requestedHostInviteSeq",
                    "requestedHostInviteAt","hostInvitePromptVisible","localBattleActive","localBattleSharesTransition"))out.put(name,nullable(get(bridge,name)));
            out.put("pendingDialogMatches",get(bridge,"pendingPreEngageDialog")==dialog);
            out.put("npcTargets",new JSONArray((List<?>)get(bridge,"sharedTransitionNpcFleetIds")));
            out.put("stationMarkets",new JSONArray((Collection<?>)get(bridge,"stationMarkets")));
            var state=(CoopBattleEntryState<InteractionDialogAPI,Object>)get(bridge,"battleEntryState");
            out.put("startRequired",state.initialStartRequired());out.put("startOwner",state.initialStartOwner());
            out.put("heldPursuit",state.holdsPursuit(dialog));
            var transition=(CoopBattleTransition)get(bridge,"sharedBattleTransition");
            if(transition==null)out.put("transition",JSONObject.NULL);
            else out.put("transition",new JSONObject().put("id",transition.transitionId()).put("battle",transition.battleId())
                    .put("authority",transition.authorityPlayerId()).put("phase",transition.phase().name())
                    .put("participants",setValue(transition.participantPlayerIds())).put("accepted",setValue(transition.acceptedParticipantPlayerIds()))
                    .put("committed",setValue(transition.committedParticipantPlayerIds())).put("abort",transition.abortReason()));
            Object solo=get(bridge,"hostSoloAdmission");
            if(solo==null)out.put("solo",JSONObject.NULL);
            else out.put("solo",new JSONObject().put("session",get(solo,"session")).put("logicalBattle",get(solo,"logicalBattle"))
                    .put("targets",setValue((Collection<?>)get(solo,"targets"))).put("sameDialog",get(solo,"dialog")==dialog)
                    .put("sameBattle",get(solo,"nativeBattle")==battle));
            for(String name:List.of("encounterInitiators","encounterDialogInitiators","encounterDialogPlayers","encounterRewardPlayers","rewardParticipants")) {
                var entries=new JSONObject();for(var entry:((Map<?,?>)get(bridge,name)).entrySet()) {
                    Object value=entry.getValue();entries.put(reference(entry.getKey()),value instanceof Collection<?> c?setValue(c):nullable(value));
                }out.put(name,entries);
            }
            return out;
        }
        @Override public void close() { bridge.close();Global.setSector(oldSector);Global.setCombatEngine(oldEngine); }
    }

    private static void check(String kind,int guests,CoopConnectionRole role) throws Exception {
        var settings=new CoopD11CSStationInitialTest();settings.setup();
        try(var rig=new Rig(role,guests,kind)) {
            rig.invoke(kind);
            if(kind.equals("reconnect")){
                assertEquals(CoopBattleTransition.Phase.CLOSED,((CoopBattleTransition)get(rig.bridge,"sharedBattleTransition")).phase());
                assertNotNull(get(rig.bridge,"hostedTransfer"));
                rig.net.poll.run();
                rig.bridge.hostNativeEngageGateState(rig.dialog);
            }
            if(Set.of("ordinary","fresh-pursuit","known","survivors","reconnect","support","market","held").contains(kind))assertEquals("true",rig.result);
            else if(kind.equals("data-failure"))assertTrue(rig.result.startsWith(IllegalStateException.class.getName()+":"));
            else assertEquals("false",rig.result);
            if(kind.equals("held"))assertTrue(rig.net.sent.isEmpty());
            if(kind.equals("solo"))assertTrue(rig.net.sent.isEmpty());
            if(kind.equals("ordinary")||kind.equals("fresh-pursuit")||kind.equals("market"))assertEquals(guests,((CoopBattleTransition)get(rig.bridge,"sharedBattleTransition")).participantPlayerIds().size());
            if(kind.equals("known")||kind.equals("survivors")||kind.equals("reconnect"))assertEquals(Set.of(rig.peers.get(0)),((CoopBattleTransition)get(rig.bridge,"sharedBattleTransition")).participantPlayerIds());
            String canonical=json(rig.observation());
            System.out.println("COOP_EQUIVALENCE engage/"+kind+"-"+role+"-"+guests+" "+Base64.getEncoder().encodeToString(canonical.getBytes(StandardCharsets.UTF_8)));
        } finally { settings.reset(); }
    }

    @TestFactory Stream<DynamicTest> orderedOffersAndEntryEffectsMatchThePreviousJar() {
        var tests=new ArrayList<DynamicTest>();
        for(int guests=1;guests<=3;guests++)for(String kind:List.of("ordinary","fresh-pursuit","known","survivors","solo","support","market","neutral")) {
            int count=guests;tests.add(DynamicTest.dynamicTest(kind+" guests="+guests,()->check(kind,count,CoopConnectionRole.HOST)));
        }
        for(int guests=2;guests<=3;guests++) {int count=guests;tests.add(DynamicTest.dynamicTest("reconnect guests="+guests,()->check("reconnect",count,CoopConnectionRole.HOST)));}
        for(String kind:List.of("null-dialog","wrong-option","non-fleet","blank","held","active","data-failure"))
            tests.add(DynamicTest.dynamicTest(kind,()->check(kind,3,CoopConnectionRole.HOST)));
        tests.add(DynamicTest.dynamicTest("guest role",()->check("guest-role",1,CoopConnectionRole.GUEST)));
        tests.add(DynamicTest.dynamicTest("inactive role",()->check("none-role",1,CoopConnectionRole.NONE)));
        return tests.stream();
    }
}
