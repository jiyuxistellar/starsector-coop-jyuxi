package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.combat.*;
import coop.net.*;
import coop.rewards.CoopSharedRewardService;
import coop.session.*;
import coop.testing.RecordingNetService;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.compat.CoopD11AMLateRewardTest.api;
import static coop.compat.CoopGuestSoloNative293Test.get;
import static coop.compat.CoopGuestSoloNative293Test.set;
import static coop.compat.CoopFleetInteractionDialogWrapper.DeferredEngageState.*;
import static coop.net.CoopMessages.Type.*;
import static org.junit.jupiter.api.Assertions.*;

/** Scripted RC8 APIs, distinct H/A stores, campaign bridge and the production native reward wrapper. */
class CoopFreeSoloNativeTest {
    @BeforeAll static void initialize() throws Exception {CoopD11BDRecoveryTest.initialize();}
    private static final String FLAG="coop.soloFreeV1";
    private String previous;
    @BeforeEach void turnOn(){previous=System.setProperty(FLAG,"true");}
    @AfterEach void restore(){if(previous==null)System.clearProperty(FLAG);else System.setProperty(FLAG,previous);}

    static CoopMessages.Message edge(CoopBattleBridge bridge,RecordingNetService net,String owner,boolean start,String outcome,CombatEngineAPI engine) throws Exception {
        if(start){
            var method=CoopBattleBridge.class.getDeclaredMethod("beginLocalBattle",CombatEngineAPI.class,
                    CoopMessages.BattleKind.class,String.class,List.class);
            method.setAccessible(true);
            method.invoke(bridge,engine,CoopMessages.BattleKind.PLAYER,"Enemy",List.of("b290"));
        }else{
            var witness=CoopBattleBridge.class.getDeclaredMethod("recordSoloShip",CombatEngineAPI.class);
            witness.setAccessible(true);witness.invoke(bridge,engine);
            var method=CoopBattleBridge.class.getDeclaredMethod("endLocalBattle",String.class);
            method.setAccessible(true);method.invoke(bridge,outcome);
        }
        return net.lastOfType(start?BATTLE_BEGIN:BATTLE_END).withSenderId(owner);
    }
    static CoopMessages.Message response(RecordingNetService net,String host,String action) {
        var m=net.lastOfType(BATTLE_INVITE_DECLINE).withSenderId(host);
        assertEquals(action,CoopMessages.payload(m).requiredString("action"));
        return m;
    }
    static class InterruptedStore extends LinkedHashMap<String,Object> {
        String cut="";
        @Override public Object put(String key,Object value) {
            if(CoopFreeSoloLedger.KEY.equals(key) && !cut.isEmpty()) {
                if(cut.endsWith("Drop"))return get(key);
                if(cut.endsWith("After"))super.put(key,value);
                throw new IllegalStateException("interrupted solo terminal index");
            }
            return super.put(key,value);
        }
    }
    @SuppressWarnings("unchecked")
    private static void interruptedTerminal(CoopBattleBridge host,InterruptedStore hd,CoopBattleResult result,
                                            String mode,AtomicLong now,long seq,RecordingNetService hn,
                                            CoopSessionState h)throws Exception{
        var before=hd.get(CoopFreeSoloLedger.KEY);
        hd.cut=mode;
        host.reconciledBounty(result);
        now.addAndGet(60_001);
        if(!mode.endsWith("After")){
            assertSame(before,hd.get(CoopFreeSoloLedger.KEY));
            assertTrue(host.holdsBattleEncounterTargetId("b290"));
            assertEquals("SOLO",host.saveHold("",""),"unfiled applied result cannot become a cold unresolved choice");
            assertThrows(IllegalStateException.class,()->host.verifyHostedSave(hd,now.get()));
            assertFalse(host.canApplyEncounterTargets(result,"",true,seq+1),"do not reapply an accepted world result");
        }
        hd.cut="";
        if(!mode.endsWith("After")){
            var other=new LinkedHashMap<>(hd);
            assertThrows(IllegalStateException.class,()->host.verifyHostedSave(other,now.get()));
            assertSame(before,other.get(CoopFreeSoloLedger.KEY));
        }
        host.verifyHostedSave(hd,now.get());
        assertFalse(host.holdsBattleEncounterTargetId("b290"),"verified terminal index must finish without another BATTLE_RESULT");
        assertEquals("",host.saveHold("",""));
        assertFalse(CoopFreeSoloLedger.verifyArchive(hd));
        assertFalse(host.canApplyEncounterTargets(result,"",true,seq+2));
        var finished=hd.get(CoopFreeSoloLedger.KEY);
        assertNotEquals(before,finished);
        host.verifyHostedSave(hd,now.get());
        assertEquals(finished,hd.get(CoopFreeSoloLedger.KEY));
        for(int pass=0;pass<2;pass++) {
            var bytes=new java.io.ByteArrayOutputStream();
            try(var output=new java.io.ObjectOutputStream(bytes)){
                output.writeObject(new LinkedHashMap<>(hd));
            }
            try(var input=new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()))){
                hd.clear();hd.putAll((Map<String,Object>)input.readObject());
            }
            assertEquals(finished,hd.get(CoopFreeSoloLedger.KEY));
            try(var cold=new CoopBattleBridge(hn,h,now::get,new CoopSharedPauseCoordinator())){
                assertFalse(cold.holdsBattleEncounterTargetId("b290"));
                assertFalse(cold.canApplyEncounterTargets(result,"",true,seq+3+pass));
                assertFalse(cold.isAnyCoopBattleActive());
                assertEquals("",cold.saveHold("",""));
            }
        }
        System.out.println("N04 final index retry="+mode+" cold=2 duplicate=false held=false");
    }

    @ParameterizedTest @ValueSource(strings={"normal","lateWIN","lost","disconnect","menu","version","oldH","oldA","deadline","spoof","noMember","renew","parentLate","lateRelease","childChanged","duplicateGrant","conflict","earlyStatus","wrongTerminal","timeoutChoice","cold","noMenuOffer","newPanel","newConfirm","defaults","books","parentReturn","lateBegin","parentDrop","parentAfter","childDrop","childAfter"})
    void originalBridgeChoiceAndSecondReturn(String mode) throws Exception {
        try(var world=new CoopD11BDRecoveryTest.World()) {
            var h=new CoopSessionState();h.startHost("H");
            var guests=new ArrayList<CoopSessionState>();
            for(String name:List.of("A","B")){
                var guest=new CoopSessionState();guest.startGuest(name);guests.add(guest);
                h.hostAcceptGuest(new CoopPlayerInfo(guest.localPlayerId(),name),3);
                var sid=h.hostAcceptHandshakeForPeer(guest.localPlayerId());
                guest.guestAcceptLobby(h.provisionalLobbyId(),new CoopPlayerInfo(h.localPlayerId(),"H"));
                guest.guestAcceptHandshake(sid,h.peerRegistry().peerSessionId(guest.localPlayerId()));
                guest.recordSeedLock(123,"seed","world");
                h.recordHostSeedLockOfferForPeer(guest.localPlayerId(),123,"seed","world");
                assertTrue(h.confirmPeerSeedLock(guest.localPlayerId()));
            }
            h.recordSeedLock(123,"seed","world");
            var a=guests.get(0);
            String A=a.localPlayerId(),B=guests.get(1).localPlayerId(),H=h.localPlayerId();
            var book=Set.of("books","timeoutChoice").contains(mode)?new coop.career.CoopFreeRecoveryFixture.Books(A,B):null;
            var hn=new RecordingNetService(CoopConnectionRole.HOST,2);
            var an=new RecordingNetService(CoopConnectionRole.GUEST,2);
            hn.connectedPeerIds.addAll(List.of(A,B));an.connectedPeerIds.add(H);
            var hd=mode.endsWith("Drop")||mode.endsWith("After")?new InterruptedStore():new LinkedHashMap<String,Object>();
            hd.put("coop.campaignId","campaign");hd.put("coop.seedString","seed");
            var now=new AtomicLong(1_000);
            var faction=api(FactionAPI.class,(m,x)->m.equals("getId")?"pirates":null);
            var ship=world.ship("member-A",false,false);
            var original=world.ship("enemy-member",false,false);
            var variant=api(ShipVariantAPI.class,(m,x)->m.equals("getHullVariantId")?"wolf_Hull":null);
            var changed=new AtomicBoolean();
            var enemy=api(FleetMemberAPI.class,(m,x)->switch(m){
                case "getId" -> changed.get()?"wrong-member":original.getId();
                case "getVariant" -> variant;
                case "getHullSpec" -> original.getHullSpec();
                case "getStatus" -> original.getStatus();
                case "getRepairTracker" -> original.getRepairTracker();
                default -> null;
            });
            var enemyData=api(FleetDataAPI.class,(m,x)->switch(m){
                case "getNumMembers" -> 1;
                case "getMembersListCopy" -> List.of(enemy);
                default -> null;
            });
            CampaignFleetAPI[] target={null},player={null};
            var loc=api(LocationAPI.class,(m,x)->switch(m){
                case "getFleets" -> List.of(target[0]);
                case "getId","getName" -> "corvus";
                default -> null;
            });
            var memory=coop.testing.ApiProxies.memory(new HashMap<>(Map.of("$coopNpcFleetId","b290")));
            target[0]=api(CampaignFleetAPI.class,(m,x)->switch(m){
                case "getId" -> "b290";
                case "getMemoryWithoutUpdate" -> memory;
                case "isAlive" -> true;
                case "getFleetData" -> enemyData;
                case "getFaction" -> faction;
                case "getContainingLocation" -> loc;
                default -> null;
            });
            var listeners=coop.testing.ApiProxies.listenerManager(new ArrayList<>());
            var hs=api(SectorAPI.class,(m,x)->switch(m){
                case "getAllLocations" -> List.of(loc);
                case "getPersistentData" -> hd;
                case "getListenerManager" -> listeners;
                default -> null;
            });
            var activeFleetData=api(FleetDataAPI.class,(m,x)->switch(m){
                case "getMembersListCopy" -> List.of(ship);
                case "getNumMembers" -> 1;
                default -> null;
            });
            var battle=api(BattleAPI.class,(m,x)->switch(m) {
                case "getNonPlayerSide","getNonPlayerSideSnapshot" -> List.of(target[0]);
                case "getPlayerSide","getPlayerSideSnapshot" -> List.of(player[0]);
                case "isPlayerInvolved","isInvolved" -> true;
                case "getSourceFleet","getPlayerCombined" -> player[0];
                case "getNonPlayerCombined" -> target[0];
                default -> null;
            });
            world.context.setBattle(battle);
            player[0]=api(CampaignFleetAPI.class,(m,x)->switch(m){
                case "getBattle" -> battle;
                case "getFleetData" -> activeFleetData;
                case "getCargo" -> book==null?world.cargo:book.cargo();
                case "isPlayerFleet" -> true;
                case "getContainingLocation" -> loc;
                default -> null;
            });
            var option=new AtomicBoolean(true);
            var proceed=new AtomicBoolean();
            var confirm=new AtomicBoolean();
            var panel=api(OptionPanelAPI.class,(m,x)->m.equals("optionHasConfirmDelegate")?Boolean.valueOf(confirm.get()):m.equals("hasOption")
                    && (x[0]==OptionId.PURSUE&&option.get() || x[0]==OptionId.CONTINUE_INTO_BATTLE&&proceed.get())?true:null);
            var panelRef=new AtomicReference<>(panel);
            var nativeMenu=new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl(
                    new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.FIDConfig());
            set(nativeMenu,"context",world.context);
            set(nativeMenu,"playerFleet",player[0]);set(nativeMenu,"otherFleet",target[0]);
            var wrappedEntry=new AtomicReference<CoopFleetInteractionDialogWrapper>();
            var picker=new AtomicReference<FleetMemberPickerListener>();
            var exits=new AtomicInteger();
            var loot=new AtomicReference<CoreInteractionListener>();
            var visual=api(VisualPanelAPI.class,(m,x)->{
                if(m.equals("showLoot"))loot.set((CoreInteractionListener)x[x.length-1]);return null;
            });
            var dialog=api(InteractionDialogAPI.class,(m,x)->switch(m){
                case "getPlugin" -> wrappedEntry.get();
                case "getVisualPanel" -> visual;
                case "getInteractionTarget" -> target[0];
                case "getOptionPanel" -> panelRef.get();
                case "showFleetMemberRecoveryDialog" -> {picker.set((FleetMemberPickerListener)x[x.length-1]);yield null;}
                case "dismiss" -> {exits.incrementAndGet();yield null;}
                default -> null;
            });
            var ui=api(CampaignUIAPI.class,(m,x)->m.equals("getCurrentInteractionDialog")?dialog:null);
            var as=api(SectorAPI.class,(m,x)->switch(m){
                case "getPersistentData" -> world.saved;
                case "getPlayerFleet" -> player[0];
                case "getPlayerStats" -> book==null?null:book.stats();
                case "getCampaignUI" -> ui;
                default -> null;
            });
            var tactical=api(ShipAPI.class,(m,x)->m.equals("getFleetMember")?ship:m.equals("getFleetMemberId")?ship.getId():null);
            var engine=api(CombatEngineAPI.class,(m,x)->m.equals("getShips")&&!mode.equals("noMember")?List.of(tactical):List.of());
            try(var host=new CoopBattleBridge(hn,h,now::get,new CoopSharedPauseCoordinator());
                var guest=new CoopBattleBridge(an,a,now::get,new CoopSharedPauseCoordinator())) {
                var wrapper=CoopFleetInteractionCampaignPlugin.wrap(guest,nativeMenu);
                wrappedEntry.set(wrapper);wrapper.attachExisting(dialog);
                Global.setSector(hs);
                var hr=new CoopSharedRewardService(hn,h);set(host,"rewards",hr);
                String permit=hr.authorizeBattle("b290",A,Set.of(A));
                Global.setSector(as);
                var ar=new CoopSharedRewardService(an,a);set(guest,"rewards",ar);
                for(var m:hn.sent)ar.handle(m.withSenderId(H));
                assertTrue(ar.ownsRewardPermit(permit));
                set(guest,"permittedGuestSoloFleetId","b290");set(guest,"permittedGuestSoloPermit",permit);
                set(guest,"permittedGuestSoloUntil",Long.MAX_VALUE);
                if(mode.equals("defaults"))System.clearProperty(FLAG);else System.setProperty(FLAG,Boolean.toString(!mode.equals("oldA")));
                var start=edge(guest,an,A,true,null,engine);
                String parent=CoopMessages.payload(start).requiredString("battleId");
                if(mode.equals("defaults"))System.clearProperty(FLAG);else System.setProperty(FLAG,Boolean.toString(!mode.equals("oldH")));
                Global.setSector(hs);host.handle(start);
                boolean mixed=mode.startsWith("old");
                Global.setSector(as);if(!mode.equals("defaults"))System.setProperty(FLAG,"true");
                if(!mixed)guest.handle(response(hn,H,"OFFER"));
                else assertFalse(hn.sent.stream().anyMatch(m->m.payloadJson().contains("OFFER")));
                var win=edge(guest,an,A,false,"WIN",engine);
                if(!mode.equals("lateWIN")){Global.setSector(hs);host.handle(win);}
                Global.setSector(as);an.sent.clear();
                if(book!=null)CoopNativeRewardHooks.run(world.menu,dialog,ar,Set.of(A),OptionId.REINIT_CONTINUE,permit,
                        ()->book.nativeVictory(1));
                boolean canSelect=!mixed&&!mode.equals("noMember");
                wrapper.optionSelected("Pursue",OptionId.PURSUE);
                assertEquals(canSelect,wrapper.hasDeferredEngage());
                var calls=new AtomicInteger();
                if(canSelect) {
                    assertTrue(guest.shouldDeferNativeEngage(dialog));
                    var select=an.lastOfType(BATTLE_INVITE_REQUEST).withSenderId(A);
                    assertEquals(parent,CoopMessages.payload(select).requiredString("parent"));
                    assertFalse(CoopMessages.payload(select).raw().containsKey("fleetId"));
                    Global.setSector(hs);
                    host.handle(CoopMessages.battleInvite(h.sessionId(),800,now.get(),false,"b290",800).withSenderId(B));
                    assertTrue(hn.strictRoutes.get(B).stream().anyMatch(m->m.type()==BATTLE_INVITE_DECLINE));
                    assertTrue(host.holdsBattleEncounterTargetId("b290"));
                    if(mode.equals("version"))changed.set(true);
                    if(mode.equals("deadline"))now.addAndGet(60_000);
                    if(mode.equals("spoof")){
                        int before=hn.sent.size();host.handle(new CoopMessages.Message(select.type(),select.sessionId(),select.seq(),select.sentAtMillis(),select.payloadJson(),B));assertEquals(before,hn.sent.size());
                    }
                    if(mode.equals("noMenuOffer")) {
                        host.handle(select);response(hn,H,"DENIED");
                        assertFalse(host.isAnyCoopBattleActive());return;
                    }
                    an.sent.stream().filter(m->m.type()==BATTLE_INVITE_REQUEST && "OFFER".equals(CoopMessages.payload(m).raw().get("action")))
                            .forEach(m->host.handle(m.withSenderId(A)));
                    host.handle(select);
                    if(mode.equals("lateWIN")){
                        var wait=response(hn,H,"WAIT_WIN");
                        Global.setSector(as);guest.handle(wait);
                        assertEquals(WAITING,guest.nativeEngageGateState(dialog));
                        Global.setSector(hs);host.handle(win);
                        Global.setSector(as);now.addAndGet(1600);
                        assertEquals(WAITING,guest.nativeEngageGateState(dialog));
                        Global.setSector(hs);host.handle(an.lastOfType(BATTLE_INVITE_REQUEST).withSenderId(A));
                        var none=response(hn,H,"MISSING");
                        Global.setSector(as);guest.handle(none);
                        var retry=an.lastOfType(BATTLE_INVITE_REQUEST).withSenderId(A);
                        assertEquals(CoopMessages.payload(select).raw(),CoopMessages.payload(retry).raw());
                        Global.setSector(hs);host.handle(retry);
                    }
                    boolean refused=mode.equals("version")||mode.equals("deadline");
                    var reply=response(hn,H,refused?mode.equals("version")?"DENIED":"EXPIRED":"SELECTED");
                    if(!refused){
                        assertEquals("SOLO",host.saveHold("",""));host.handle(select);
                        assertEquals(CoopMessages.payload(reply).raw(),CoopMessages.payload(response(hn,H,"SELECTED")).raw());
                    }
                    if(Set.of("parentReturn","parentDrop","parentAfter").contains(mode)){
                        var terminal=new CoopBattleResult(parent,A,"WIN",1,List.of("b290"),List.of());
                        assertFalse(host.canApplyEncounterTargets(terminal,"",true,select.seq()));
                        assertFalse(host.canApplyEncounterTargets(terminal,"",false,select.seq()+1));
                        assertTrue(host.canApplyEncounterTargets(terminal,"",true,select.seq()+1));
                        if(!mode.equals("parentReturn")){
                            interruptedTerminal(host,(InterruptedStore)hd,terminal,mode,now,select.seq()+1,hn,h);
                            return;
                        }
                        host.reconciledBounty(terminal);host.reconciledBounty(terminal);
                        assertFalse(host.holdsBattleEncounterTargetId("b290"));
                        assertFalse(host.canApplyEncounterTargets(terminal,"",true,select.seq()+2));
                        assertEquals("",host.saveHold("",""));
                        return;
                    }
                    if(mode.equals("timeoutChoice")||mode.equals("cold")){
                        var late=new CoopBattleResult(parent,A,"WIN",1,List.of("b290"),List.of());
                        if(mode.equals("timeoutChoice")){
                            now.addAndGet(60_001);host.handle(select);response(hn,H,"EXPIRED");
                            assertTrue(host.holdsBattleEncounterTargetId("b290"),"SELECT lost the hold at expiry");
                            assertFalse(host.canApplyEncounterTargets(late),"unproven late parent");
                            assertEquals("",host.saveHold("",""));
                        }
                        if(book!=null){
                            assertEquals("",guest.saveHold("",""));
                            var order=hd.remove(CoopFreeSoloLedger.KEY);
                            assertEquals("SOLO",host.saveHold("",""));
                            assertThrows(IllegalStateException.class,()->host.verifyHostedSave(hd,now.get()));
                            hd.put(CoopFreeSoloLedger.KEY,order);
                            book.verify(h,host,hd,now.get(),true);
                            return;
                        }
                        byte[] serialized;
                        try(var sink=new java.io.ByteArrayOutputStream();var out=new java.io.ObjectOutputStream(sink)){
                            out.writeObject(hd);out.flush();serialized=sink.toByteArray();
                        }
                        for(int i=0;i<2;i++){
                            try(var in=new java.io.ObjectInputStream(new java.io.ByteArrayInputStream(serialized))) {
                                hd.clear();hd.putAll((Map<String,Object>)in.readObject());
                            }
                            try(var cold=new CoopBattleBridge(hn,h,now::get,new CoopSharedPauseCoordinator())){
                                assertTrue(cold.holdsBattleEncounterTargetId("b290"),"lost choice on cold load "+i);
                                assertFalse(cold.holdsBattleEncounterTargetId("unrelated"));
                                assertFalse(cold.canApplyEncounterTargets(late));
                                assertFalse(cold.isAnyCoopBattleActive());
                                var child=CoopMessages.payload(select).requiredString("child");
                                cold.handle(CoopMessages.battleStatus(h.sessionId(),7001,now.get(),child,1,1,"").withSenderId(A));
                                assertFalse(cold.isAnyCoopBattleActive(),"cold STATUS revived child");
                                cold.handle(start);assertFalse(cold.isAnyCoopBattleActive(),"cold BEGIN revived parent");
                                assertTrue(cold.holdsBattleEncounterTargetId("b290"));
                                assertFalse(hd.containsKey("coop.career.guestForceReceipts.v1"));
                            }
                        }
                        return;
                    }
                    if(mode.equals("parentLate")){
                        var stale=new CoopBattleResult(parent,A,"WIN",1,List.of("b290"),List.of());
                        assertFalse(host.canApplyEncounterTargets(stale),"accepted premature parent while child reserved");
                    }
                    if(mode.equals("conflict")){
                        var fields=new LinkedHashMap<>(CoopMessages.payload(select).raw());
                        fields.put("operation",UUID.randomUUID().toString());
                        host.handle(new CoopMessages.Message(select.type(),select.sessionId(),select.seq()+1,select.sentAtMillis(),
                                CoopNexCommandLedger.json(fields),A));
                        response(hn,H,"CONFLICT");
                    }
                    if(mode.equals("renew")){
                        var previous=a.peerSessionId();
                        h.peerRegistry().markReconnecting(A);h.hostAcceptGuest(new CoopPlayerInfo(A,"A"),3);
                        h.hostAcceptHandshakeForPeer(A);h.peerRegistry().recordSeedLock(A,123,"seed","world");
                        var lease=h.peerRegistry().peerSessionId(A);
                        a.guestAcceptHandshake(h.sessionId(),lease);a.recordSeedLock(123,"seed","world");
                        assertNotEquals(previous,lease);
                        int sent=hn.sent.size();host.handle(select);assertEquals(sent,hn.sent.size(),"stale socket");
                        Global.setSector(as);guest.handle(reply);
                    }
                    Global.setSector(as);
                    if(mode.equals("lost")||mode.equals("disconnect")||mode.equals("renew")){
                        an.connected=!mode.equals("disconnect");
                        now.addAndGet(1600);
                        assertEquals(WAITING,guest.nativeEngageGateState(dialog));
                        an.connected=true;
                        assertEquals(WAITING,guest.nativeEngageGateState(dialog));
                        var query=an.lastOfType(BATTLE_INVITE_REQUEST).withSenderId(A);
                        assertEquals("QUERY",CoopMessages.payload(query).requiredString("action"));
                        Global.setSector(hs);host.handle(query);reply=response(hn,H,"SELECTED");Global.setSector(as);
                    }
                    guest.handle(reply);guest.handle(reply);
                    if(mode.equals("menu"))option.set(false);
                    if(mode.equals("newPanel"))panelRef.set(api(OptionPanelAPI.class,(m,x)->m.equals("hasOption")?true:null));
                    if(mode.equals("newConfirm"))confirm.set(true);
                    boolean allowed=!refused && option.get() && !mode.equals("newPanel") && !mode.equals("newConfirm");
                    assertEquals(allowed?READY:CANCELLED,guest.nativeEngageGateState(dialog));
                    assertEquals(allowed,guest.dispatchPursuit(dialog,calls::incrementAndGet));
                    assertFalse(guest.dispatchPursuit(dialog,calls::incrementAndGet));
                    if(allowed) {
                        assertEquals(1,calls.get());
                        assertFalse(guest.prepareNativeStation(dialog),"cannot skip the native CONTINUE menu");
                        proceed.set(true);
                        assertTrue(guest.prepareNativeStation(dialog));
                        assertFalse(guest.prepareNativeStation(dialog),"one native CONTINUE");
                        if(mode.equals("normal")){
                            int oldMessages=an.sent.size();
                            var begin=CoopBattleBridge.class.getDeclaredMethod("beginLocalBattle",CombatEngineAPI.class,
                                    CoopMessages.BattleKind.class,String.class,List.class);
                            begin.setAccessible(true);begin.invoke(guest,null,CoopMessages.BattleKind.PLAYER,"Enemy",List.of("b290"));
                            assertEquals(oldMessages,an.sent.size(),"missing engine cannot submit child");
                        }
                        var next=edge(guest,an,A,true,null,engine);
                        String child=CoopMessages.payload(next).requiredString("battleId");
                        assertEquals(CoopMessages.payload(select).requiredString("child"),child);
                        assertNotEquals(parent,child);
                        Global.setSector(hs);
                        if(mode.equals("lateBegin")){
                            now.addAndGet(60_000);host.handle(next);
                            assertFalse(host.isAnyCoopBattleActive());assertTrue(host.holdsBattleEncounterTargetId("b290"));
                            assertTrue(CoopFreeSoloLedger.verifyArchive(hd));return;
                        }
                        if(mode.equals("earlyStatus")){
                            host.handle(CoopMessages.battleStatus(h.sessionId(),7001,now.get(),child,1,1,"").withSenderId(A));
                            assertFalse(host.isAnyCoopBattleActive(),"a status cannot authorize the reserved name");
                        }
                        if(mode.equals("childChanged")){
                            changed.set(true);
                            host.handle(next);
                            assertFalse(host.isAnyCoopBattleActive());
                            assertEquals("SOLO",host.saveHold("",""));
                            changed.set(false);
                        }
                        if(mode.equals("duplicateGrant")){
                            var fields=new LinkedHashMap<>(CoopMessages.payload(next).raw());
                            fields.remove("soloFreeEntry");
                            host.handle(new CoopMessages.Message(next.type(),next.sessionId(),next.seq(),next.sentAtMillis(),
                                    CoopNexCommandLedger.json(fields),A));
                            assertFalse(host.isAnyCoopBattleActive());
                        }
                        host.handle(next);host.handle(next);
                        if(book!=null)assertThrows(IllegalStateException.class,()->CoopFreeSoloLedger.verifyArchive(hd));
                        if(mode.equals("lateRelease")){
                            now.addAndGet(59_900);
                            var signal=CoopMessages.battleStatus(h.sessionId(),7000,now.get(),child,1,59900,"");
                            host.handle(signal.withSenderId(A));
                            now.addAndGet(200);
                            assertTrue(host.holdsBattleEncounterTargetId("b290"),"lost child hold after parent deadline");
                        }
                        assertTrue(host.isAnyCoopBattleActive());
                        Global.setSector(as);var again=edge(guest,an,A,false,"WIN",engine);
                        if(book!=null)CoopNativeRewardHooks.run(world.menu,dialog,ar,Set.of(A),OptionId.REINIT_CONTINUE,permit,
                                ()->book.nativeVictory(2));
                        Global.setSector(hs);host.handle(again);
                        assertFalse(host.isAnyCoopBattleActive());
                        if(mode.equals("renew")){
                            int sent=hn.sent.size();host.handle(select);assertEquals(sent,hn.sent.size());
                            host.handle(an.lastOfType(BATTLE_INVITE_REQUEST).withSenderId(A));
                        }else host.handle(select);
                        response(hn,H,"ENTERED");
                        if(mode.equals("wrongTerminal")){
                            assertFalse(host.canApplyEncounterTargets(new CoopBattleResult(child,B,"WIN",1,List.of("b290"),List.of())));
                            assertFalse(host.canApplyEncounterTargets(new CoopBattleResult(parent,A,"WIN",1,List.of("b290"),List.of())));
                            assertFalse(host.canApplyEncounterTargets(new CoopBattleResult(child,A,"LOSS",1,List.of("b290"),List.of())));
                            assertFalse(host.canApplyEncounterTargets(new CoopBattleResult(child,A,"WIN",1,List.of("other"),List.of())));
                        }
                        var actual=new CoopBattleResult(child,A,"WIN",1,List.of("b290"),List.of());
                        assertTrue(host.canApplyEncounterTargets(actual));
                        if(mode.equals("childDrop")||mode.equals("childAfter")){
                            interruptedTerminal(host,(InterruptedStore)hd,actual,mode,now,next.seq(),hn,h);
                            return;
                        }
                        host.reconciledBounty(actual);host.reconciledBounty(actual);
                        assertFalse(host.canApplyEncounterTargets(actual));
                        assertFalse(host.holdsBattleEncounterTargetId("b290"));
                        Global.setSector(as);
                    } else assertEquals(0,calls.get());
                } else assertTrue(an.sent.stream().noneMatch(m->m.type()==BATTLE_INVITE_REQUEST));
                assertEquals(Set.of(A),guest.rewardPlayers(dialog));
                assertEquals(0,exits.get());
                var wrapped=CoopNativeRewardHooks.bind(world.menu,dialog);
                var hull=coop.career.CoopFreeRecoveryFixture.hull();
                CoopNativeRewardHooks.run(world.menu,dialog,ar,Set.of(A),OptionId.RECOVERY_SELECT,permit,
                        ()->wrapped.showFleetMemberRecoveryDialog("Recover",new ArrayList<>(List.of(hull)),
                            new FleetMemberPickerListener(){
                                public void pickedFleetMembers(List<FleetMemberAPI> ships){
                                    assertEquals(permit,ar.currentCapturePermit());world.owned.addAll(ships);
                                    if(book!=null)book.recover(ships);
                                }
                                public void cancelledFleetMemberPicking(){fail("native choice dropped");}
                            }));
                assertNotNull(picker.get());picker.get().pickedFleetMembers(List.of(hull));
                if(mode.equals("normal")||book!=null){
                    picker.get().pickedFleetMembers(List.of(hull));picker.get().cancelledFleetMemberPicking();
                }
                if(book!=null){
                    CoopNativeRewardHooks.run(world.menu,dialog,ar,Set.of(A),OptionId.CONTINUE_LOOT,permit,
                            ()->wrapped.getVisualPanel().showLoot("Loot",world.cargo,true,
                                ()->{assertEquals(permit,ar.currentCapturePermit());book.nativeLoot();}));
                    assertNotNull(loot.get());loot.get().coreUIDismissed();loot.get().coreUIDismissed();
                }
                assertEquals(List.of(hull),world.owned,"late picker callback credited the recovered hull twice");assertEquals(0,world.pools());
                CoopNativeRewardHooks.run(world.menu,dialog,ar,Set.of(A),OptionId.LEAVE,permit,wrapped::dismiss);
                assertEquals(1,exits.get());
                coop.career.CoopFreeRecoveryFixture.verifyTwoReads(a.sessionId(),A,B,world.owned);
                if(book!=null){
                    var reports=an.sent.stream().filter(m->m.payloadJson().contains("XP_REPORT")).toList();
                    assertEquals(2,reports.size());
                    Global.setSector(hs);
                    for(int i:new int[]{1,0,1})hr.handle(reports.get(i).withSenderId(A));
                    var states=hn.strictRoutes.get(A).stream().filter(m->m.payloadJson().contains("XP_STATE")).toList();
                    assertFalse(states.isEmpty());
                    assertTrue(hn.strictRoutes.get(B).stream().noneMatch(m->m.payloadJson().contains("XP_STATE")));
                    Global.setSector(as);
                    for(var state:states){ar.handle(state.withSenderId(H));ar.handle(state.withSenderId(H));}
                    var acks=an.sent.stream().filter(m->m.payloadJson().contains("XP_ACK")).toList();
                    assertFalse(acks.isEmpty());
                    Global.setSector(hs);for(var ack:acks)hr.handle(ack.withSenderId(A));
                    var xp=new org.json.JSONObject((String)((Map<?,?>)hd.get("coop.sharedBattleXp.v1")).get(H+":permit:"+permit));
                    assertEquals("378",xp.getString("amount"));assertEquals("378",xp.getJSONObject("acks").getString(A));
                    assertEquals(1,xp.getJSONArray("players").length());assertEquals(A,xp.getJSONArray("players").getString(0));
                    assertEquals("",guest.saveHold("",""));assertEquals("",host.saveHold("",""));
                    book.verify(h,host,hd,now.get(),false);
                    Global.setSector(as);
                }
                assertFalse(hd.containsKey("coop.career.guestForceReceipts.v1"));
                System.out.println("N04 bridge mode="+mode+" owner=A initial="+parent+" childCalls="+calls.get()
                        +" nativeRecovered="+world.owned.size()+" sharedPools="+world.pools()+" exits="+exits.get());
            }
        }
    }
}
