package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.net.CoopMessages;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.call;
import static org.junit.jupiter.api.Assertions.*;

/** Real invitation dispatch. Campaign UI, fleet objects, clock and socket queues are local doubles. */
class CoopHostReservationTest {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    @BeforeEach void setup(){settings.setup();}
    @AfterEach void reset(){settings.reset();}
    static class World implements AutoCloseable {
        final Rig r=new Rig(3);
        final CoopFreshPursuitInvitation297Test.Host h;
        final CoopBattleBridge bridge;
        final List<FleetMemberAPI> members=new ArrayList<>();
        final List<CampaignFleetAPI> fleets=new ArrayList<>();
        World() throws Exception {
            r.h.session.recordSeedLock(123,"seed","fp");
            h=new CoopFreshPursuitInvitation297Test.Host(r,3);
            bridge=h.bridge;
            var where=api(LocationAPI.class,(m,a)->switch(m){
                case "getFleets" -> fleets;
                case "getName","getId" -> "Corvus";
                default -> null;
            });
            Global.setSector(api(SectorAPI.class,(m,a)->switch(m) {
                case "getPersistentData" -> r.saved;
                case "getAllLocations" -> List.of(where);
                case "getCurrentLocation" -> where;
                case "getPlayerFleet" -> h.player;
                default -> null;
            }));
            members.add(api(FleetMemberAPI.class,(m,a)->m.equals("getId")?"ship-1":null));
            var fd=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?new ArrayList<>(members):null);
            for (String id:List.of("npc","other")) {
                fleets.add(api(CampaignFleetAPI.class,(m,a)->switch(m){
                    case "getId","getName" -> id;
                    case "getFleetData" -> fd;
                    case "getContainingLocation" -> where;
                    case "isAlive" -> true;
                    default -> null;
                }));
            }
            assertTrue(bridge.inboundRequiresProvenSocket(CoopMessages.Type.BATTLE_INVITE_REQUEST));
            assertTrue(bridge.inboundRequiresProvenSocket(CoopMessages.Type.BATTLE_INVITE_DECLINE));
        }
        void send(End peer,String fleet,long n,boolean cancel){
            bridge.handle(CoopMessages.battleInvite(r.h.session.sessionId(),n,r.now.get(),cancel,fleet,n)
                    .withSenderId(peer.id()));
        }
        Object key() throws Exception{return get(bridge,"queuedRequest");}
        boolean valid(Object request)throws Exception{
            return (boolean)call(bridge,"currentRequest",new Class<?>[]{request.getClass()},request);
        }
        void tick()throws Exception{
            call(bridge,"driveHostJoinConsent",new Class<?>[]{SectorAPI.class},Global.getSector());
        }
        boolean blocked(CampaignFleetAPI fleet){
            var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getInteractionTarget")?fleet:null);
            return bridge.shouldBlockStaleGuestEngage(dialog,OptionId.ENGAGE);
        }
        public void close(){h.close();r.close();}
    }
    @TestFactory List<DynamicTest> sameNumberDifferentSource() {
        List<DynamicTest> tests=new ArrayList<>();
        for (boolean reverse:List.of(false,true)) for (boolean same:List.of(false,true))
            tests.add(DynamicTest.dynamicTest("reverse="+reverse+" sameTarget="+same,()->{
                try(var w=new World()){
                    End a=reverse?w.r.b:w.r.a, b=reverse?w.r.a:w.r.b;
                    w.send(a,"npc",1,false);
                    var key=w.key();assertNotNull(key);assertTrue(w.valid(key));
                    assertTrue(w.blocked(w.fleets.get(0)));
                    assertFalse(w.blocked(w.fleets.get(1)));
                    String target=same?"npc":"other";
                    w.send(b,target,1,false);
                    assertSame(key,w.key());
                    w.send(b,target,1,true);assertSame(key,w.key());
                    w.send(a,"npc",1,true);assertNull(w.key());
                    w.send(a,"npc",1,false);assertNull(w.key(),"old invite cannot reopen");
                    w.send(b,target,2,false);Object second=w.key();assertNotNull(second);
                    w.send(a,"npc",1,true);assertSame(second,w.key());assertTrue(w.valid(second));
                    assertFalse(w.valid(key));
                    System.out.println("CROSS_INVITE reverse="+reverse+" same="+same+" staleCancelIgnored=true");
                }
            }));
        return tests;
    }
    @Test void identicalTargetAndRequestNumberCannotBindThePreviousConsent()throws Exception{
        try(var w=new World()){
            w.send(w.r.a,"npc",5,false);
            Object old=w.key();
            w.send(w.r.a,"npc",5,true);
            w.send(w.r.b,"npc",5,false);
            assertFalse(w.valid(old));assertTrue(w.valid(w.key()));
            w.send(w.r.a,"npc",5,true);
            assertEquals(w.r.b.id(),get(w.bridge,"requestedHostInvitePlayerId"));
            assertTrue(w.valid(w.key()));
        }
    }
    @Test void leaseChangeBeforeConsentDoesNotDelegateOnBehalfOfOldSeat()throws Exception{
        try(var w=new World()){
            w.send(w.r.a,"npc",1,false);Object old=w.key();
            CoopMultiplayerLifecycle285Test.renew(w.r,w.r.a);
            assertFalse(w.valid(old));w.tick();assertNull(w.key());
            w.send(w.r.a,"npc",1,false);assertNotSame(old,w.key());assertTrue(w.valid(w.key()));
            assertFalse(w.valid(old));assertTrue(w.r.h.net.wire.isEmpty());
        }
    }
    @Test void replacementOrMemberChangeRetiresOriginalBeforeApproval()throws Exception{
        for(boolean replace:List.of(false,true))try(var w=new World()){
            w.send(w.r.a,"npc",1,false);var key=w.key();assertTrue(w.valid(key));
            if(replace) w.fleets.remove(0);
            else w.members.set(0,api(FleetMemberAPI.class,(m,a)->m.equals("getId")?"ship-2":null));
            assertFalse(w.valid(key));w.tick();assertNull(w.key());
            assertEquals(1,w.r.h.net.wire.size());
            assertEquals(0,CoopMessages.payload(w.r.h.net.wire.get(0).m()).optionalLong("allowSolo",0));
        }
    }
    @Test void exactDeadlineAndReplayCannotReleaseSoloPermissions()throws Exception{
        try(var w=new World()){
            w.send(w.r.a,"npc",1,false);var key=w.key();
            w.r.now.addAndGet(CoopBattleBridge.PENDING_ACTION_TIMEOUT_MILLIS-1);
            assertTrue(w.valid(key));w.r.now.incrementAndGet();assertFalse(w.valid(key));
            w.tick();assertNull(w.key());w.send(w.r.a,"npc",1,false);assertNull(w.key());
            assertEquals(1,w.r.h.net.wire.size());
        }
    }
    @Test void committedDelegatedCrewCannotAcquireSecondEncounter()throws Exception{
        try(var w=new World()){
            set(w.bridge,"delegated",w.r.h.co);
            String first=w.r.invite("npc");
            w.r.active(first);
            assertEquals("ACTIVE",((Map<?,?>)w.r.saved.get("coop.delegatedBattleJournal.v1")).get(first+":phase"));
            for(End peer:List.of(w.r.a,w.r.b)) {
                assertTrue(w.r.h.co.engaged(peer.id()));
                w.send(peer,"other",7,false);assertNull(w.key());
            }
        }
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={false,true})
    void overlappingDelegatedFleetsOnlyFirstMayCommit(boolean reverse)throws Exception{
        try (var w=new World()) {
            var r=w.r;
            End owner=reverse?r.b:r.a, support=reverse?r.a:r.b;
            set(w.bridge,"delegated",r.h.co);
            assertTrue(r.h.co.offer("npc",owner.id(),21,"enemy","Corvus"));
            assertFalse(r.h.co.offer("other",support.id(),22,"enemy","Corvus"));
            r.deliver(r.h,owner);r.deliver(r.h,support);
            support.co.decide(r.invited(support),true);r.deliver(support,r.h);
            r.deliver(r.h,owner);r.deliver(r.h,support);
            var battle=owner.binding.battleId();
            var journal=(Map<?,?>)r.saved.get("coop.delegatedBattleJournal.v1");
            assertEquals("OFFERED",journal.get(battle+":phase"));
            r.action(battle,support,CoopMessages.BattleTransitionAction.ACCEPT);
            r.action(battle,owner,CoopMessages.BattleTransitionAction.START);
            r.action(battle,support,CoopMessages.BattleTransitionAction.SCENE_READY);
            w.send(support,"other",22,true);
            r.action(battle,owner,CoopMessages.BattleTransitionAction.COMMIT);
            assertEquals("ACTIVE",journal.get(battle+":phase"));
            w.send(owner,"npc",21,true);
            w.send(support,"other",22,false);
            assertTrue(r.h.co.engaged(owner.id()) && r.h.co.engaged(support.id()));
            assertEquals("ACTIVE",journal.get(battle+":phase"));
            assertEquals(1,journal.keySet().stream().filter(k->k.toString().endsWith(":phase")).count());
            System.out.println("CROSS_COMMIT first="+(reverse?"B":"A")+" staleCancel=true active=1");
        }
    }
    @Test void rotatedOriginCannotCancelOrContinueOldDelegation()throws Exception{
        try (var w=new World()) {
            var r=w.r;
            assertTrue(r.h.co.offer("npc",r.a.id(),21,"enemy","Corvus"));
            r.deliver(r.h,r.a);r.deliver(r.h,r.b);
            var battle=r.invited(r.b);
            CoopMultiplayerLifecycle285Test.renew(r,r.a);
            assertFalse(r.h.co.cancelInvitationRequest(r.a.id(),"npc",21));
            r.b.co.decide(battle,true);r.deliver(r.b,r.h);
            assertFalse(r.h.co.engaged(r.a.id()));
            var journal=(Map<?,?>)r.saved.get("coop.delegatedBattleJournal.v1");
            assertNotNull(journal.get(battle+":fault"));
            assertNull(journal.get(battle+":config"));
        }
    }
}
