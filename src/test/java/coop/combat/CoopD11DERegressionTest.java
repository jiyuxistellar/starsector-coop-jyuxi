package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.net.CoopMessages;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopCombatAuthorityFrame.*;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** API/state-stream simulations, not Windows game acceptance. */
class CoopD11DERegressionTest {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    SectorAPI previous;
    @BeforeEach void setup(){previous=Global.getSector();settings.setup();}
    @AfterEach void reset(){settings.reset();Global.setSector(previous);}
    static class NativeMenu extends FleetInteractionDialogPluginImpl {
        final Object context; int calls;
        NativeMenu(BattleAPI battle){context=api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null);}
        @Override public Object getContext(){return context;}
        @Override public java.util.List<com.fs.starfarer.api.fleet.FleetMemberAPI> getPursuitCapablePlayerShips(){return List.of(api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(m,a)->null));}
        @Override public void optionSelected(String text,Object data){calls++;}
        @Override public void advance(float amount){}
    }
    @TestFactory Stream<DynamicTest> rawPostBattleMenuStillBelongsToEveryGuestInitiator(){
        return IntStream.range(0,6).mapToObj(i->DynamicTest.dynamicTest("station="+(i/3)+" initiator="+(i%3),()->{
            try(var r=new Rig()){
                r.h.session.recordSeedLock(123,"seed","fp");
                var owner=List.of(r.a,r.b,r.c).get(i%3);
                var bridge=CoopD11BQPursuitTest.fresh(r.h,r);
                var fd=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of():m.equals("getNumMembers")?1:null);
                var fleet=api(CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?fd:null);
                var battle=api(BattleAPI.class,(m,a)->switch(m){case "isPlayerInvolved"->true;case "getPlayerCombined","getNonPlayerCombined"->fleet;default->null;});
                Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getPlayerFleet")?fleet:null));
                var raw=new NativeMenu(battle);
                var plugin=new AtomicReference<InteractionDialogPlugin>(raw);
                var options=new LinkedHashSet<Object>(List.of(OptionId.PURSUE,OptionId.LET_THEM_GO));
                var panel=api(OptionPanelAPI.class,(m,a)->switch(m){
                    case "hasOption"->options.contains(a[0]);
                    case "getSavedOptionList"->new ArrayList<>(options);
                    case "clearOptions"->{options.clear();yield null;}
                    case "addOption"->{options.add(a[1]);yield null;}
                    case "restoreSavedOptions"->{options.addAll((List<?>)a[0]);yield null;}
                    default->null;
                });
                // Destroyed station/retargeted native dialog: no usable hostile fleet target.
                SectorEntityToken target=i/3==1?api(SectorEntityToken.class,(m,a)->null):null;
                var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){
                    case "getPlugin"->plugin.get();
                    case "setPlugin"->{plugin.set((InteractionDialogPlugin)a[0]);yield null;}
                    case "getOptionPanel"->panel;
                    case "getInteractionTarget"->target;
                    default->null;
                });
                ((Map<InteractionDialogAPI,String>)get(bridge,"encounterDialogInitiators")).put(dialog,owner.id());
                var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);
                var sector=api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:null);
                Global.setSector(sector);
                bridge.ensureGuestEncounterWrapped(sector);
                assertInstanceOf(CoopFleetInteractionDialogWrapper.class,plugin.get());
                assertEquals(Set.of("coop.awaitInitiator"),options);
                plugin.get().optionSelected("主机不能代选",OptionId.PURSUE);
                assertEquals(0,raw.calls);
                var offer=r.h.net.wire.stream().filter(w->w.to().equals(owner.id())&&w.m().type()==CoopMessages.Type.ENCOUNTER_CONTINUATION).map(Wire::m).findFirst().orElseThrow();
                String token=CoopMessages.payload(offer).requiredString("token");
                bridge.handle(CoopD11BFContinuationTest.choice(r,owner.id(),token,"PURSUE"));
                assertEquals(owner.id(),get(bridge,"pendingEncounterInitiator"));
                assertEquals(1,raw.calls);
            }
        }));
    }
    static CoopCombatAuthorityFrame eventFrame(long tick,List<HitEvent> hits,List<Removal> removals){
        return new CoopCombatAuthorityFrame("s","b","host",tick,tick*16,List.of(),List.of(),hits,List.of(),removals,List.of(),tick*16);
    }
    static byte[] hit(HitEvent h){var o=new CoopCombatAuthorityFrameBinary.Output(256);o.writeByte(CoopCombatEntityStream.HIT);o.record(h);return o.finish();}
    static byte[] removal(Removal r){var o=new CoopCombatAuthorityFrameBinary.Output(256);o.writeByte(CoopCombatEntityStream.REMOVAL);o.record(r);return o.finish();}
    @Test void denseFreshHitsDoNotCloneHistory(){
        var r=new CoopCombatEntityStream.Receiver("s","b","host");
        for(int tick=1;tick<=100;tick++){
            var events=new ArrayList<byte[]>();
            for(int n=0;n<64;n++)events.add(hit(new HitEvent("h"+tick+":"+n,tick,"source","target","shot",1,0,false,false)));
            r.acceptRaw(CoopCombatEntityStream.Sender.batch(eventFrame(tick,List.of(),List.of()),events),tick*16);
        }
        assertEquals(256,r.flush(1600).hitEvents().size());
        assertEquals(0,r.rollbackCopiedEntries,"new hits must not copy all prior hits");
    }
    @Test void repeatedRemovalDoesNotCloneOrResurrect(){
        var r=new CoopCombatEntityStream.Receiver("s","b","host");
        var item=new Removal(new CoopBattleEntityId("host","ship").wireKey(),1,true);
        r.acceptRaw(CoopCombatEntityStream.Sender.batch(eventFrame(1,List.of(),List.of()),List.of(removal(item))),16);
        long copied=r.rollbackCopiedEntries;
        for(int t=2;t<=100;t++)r.acceptRaw(CoopCombatEntityStream.Sender.batch(eventFrame(t,List.of(),List.of()),List.of(removal(item))),t*16);
        assertEquals(copied,r.rollbackCopiedEntries);
        assertEquals(List.of(item),r.flush(1600).removals());
    }
    @Test void semanticFailureAfterParsedHitCannotLeakEvent(){
        var r=new CoopCombatEntityStream.Receiver("s","b","host");
        var h=new HitEvent("must-not-commit",1,"source","target","shot",1,0,false,false);
        // Two incompatible profile IDs for the same entity cause a semantic apply failure.
        var entity=CoopCombatEngineReplicaTest.frame().entities().get(0);
        var f=new CoopCombatAuthorityFrame("s","b","host",1,16,List.of(entity),List.of(),List.of());
        var p=new CoopCombatEntityStream.Profile(1,CoopCombatEntityStream.definition(f,entity,null,List.of()));
        var other=new EntityState(new CoopBattleEntityId("host","other").wireKey(),"host",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.FRIENDLY,"wolf","",0,0,0,0,0,0,1,0,0,true);
        var p2=new CoopCombatEntityStream.Profile(1,CoopCombatEntityStream.definition(f,other,null,List.of()));
        var data=CoopCombatEntityStream.Sender.batch(f,List.of(hit(h),CoopCombatEntityStream.profileRecord(1,p),CoopCombatEntityStream.profileRecord(1,p2)));
        assertThrows(IllegalArgumentException.class,()->r.acceptRaw(data,16));
        r.acceptRaw(CoopCombatEntityStream.Sender.batch(eventFrame(2,List.of(),List.of()),List.of()),32);
        assertTrue(r.flush(32).hitEvents().isEmpty());
    }

    @Test void stationDefendersFromActualAuthorityCanInheritPursuit()throws Exception{
        try(var r=new Rig()){
            var bridge=CoopD11BQPursuitTest.fresh(r.a,r);
            String prior=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
            String next=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),2);
            set(bridge,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),prior,r.h.id(),r.a.id(),true));
            ((List<String>)get(bridge,"sharedTransitionNpcFleetIds")).add("station-market:hesperus");
            bridge.handle(CoopMessages.battleBegin(r.h.session.sessionId(),1,1,prior,r.h.id(),"Corvus","station and guards","station-market:hesperus,guard",CoopMessages.BattleKind.ENGAGE_GUEST).withSenderId(r.h.id()));
            assertTrue(((List<?>)get(bridge,"sharedTransitionNpcFleetIds")).contains("guard"));
            bridge.handle(CoopD11BQPursuitTest.offer(r,next,"pursuit:"+prior,"guard"));
            assertEquals(CoopBattleTransition.Phase.ACCEPTED,((CoopBattleTransition)get(bridge,"sharedBattleTransition")).phase());
            assertEquals("",get(bridge,"consentTransitionId"));
        }
    }

    @Test void destroyedStationPursuitStagesOnlyActualPriorParticipants()throws Exception{
        try(var r=new Rig()){
            r.h.session.recordSeedLock(123,"seed","fp");
            var bridge=CoopD11BQPursuitTest.fresh(r.h,r);
            String prior=CoopBattleIdentity.createId(r.h.session.sessionId(),r.h.id(),1);
            set(bridge,"sharedBattleTransition",CoopD11BQPursuitTest.round(r.h.session.sessionId(),prior,r.h.id(),r.a.id(),true));
            set(bridge,"sharedEncounterInitiator",r.a.id());
            var fd=api(FleetDataAPI.class,(m,a)->m.equals("getNumMembers")?1:null);
            var enemy=api(CampaignFleetAPI.class,(m,a)->m.equals("getId")?"guard":m.equals("getFleetData")?fd:null);
            var battle=api(BattleAPI.class,(m,a)->m.equals("getNonPlayerSide")?List.of(enemy):null);
            var context=api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null);
            var plugin=new CoopD11BFContinuationTest.Menu(context);
            var options=api(OptionPanelAPI.class,(m,a)->m.equals("hasOption")?a[0]==OptionId.PURSUE:null);
            var dialog=api(InteractionDialogAPI.class,(m,a)->m.equals("getOptionPanel")?options:m.equals("getPlugin")?plugin:null);
            assertFalse(bridge.onHostFleetEngageSelected(dialog,"追击",OptionId.PURSUE,"native"),"no native witness yet");
            ((Map<BattleAPI,String>)get(bridge,"encounterInitiators")).put(battle,r.a.id());
            set(bridge,"witnessedNativeReturnDialog",dialog);set(bridge,"witnessedNativeReturnScene",prior);
            var continuation=CoopBattleBridge.class.getDeclaredMethod("continuation");continuation.setAccessible(true);
            set(continuation.invoke(bridge),"dispatchVersion","handoff|token|"+r.h.session.peerRegistry().peerSessionId(r.a.id()));
            ((Map<InteractionDialogAPI,String>)get(bridge,"encounterDialogInitiators")).put(dialog,r.a.id());
            ((Map<InteractionDialogAPI,Set<String>>)get(bridge,"encounterDialogPlayers")).put(dialog,Set.of(r.h.id(),r.a.id(),r.b.id(),r.c.id()));
            // The remembered offer included B/C, but only A actually participated.
            assertTrue(bridge.onHostFleetEngageSelected(dialog,"追击",OptionId.PURSUE,"native"));
            var next=(CoopBattleTransition)get(bridge,"sharedBattleTransition");
            assertEquals(Set.of(r.a.id()),next.participantPlayerIds());
            assertEquals(r.a.id(),get(bridge,"sharedEncounterInitiator"));
            assertEquals(List.of("guard"),get(bridge,"sharedTransitionNpcFleetIds"));
            assertTrue(r.h.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_TRANSITION).allMatch(w->w.to().equals(r.a.id())));
        }
    }
}
