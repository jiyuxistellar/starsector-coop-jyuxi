package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.net.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real invitation handlers and actual Join/Decline UI callbacks, with finite campaign API doubles. */
class CoopInvitationConsent294Test {
    final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();
    @BeforeEach void setup() { settings.setup(); }
    @AfterEach void reset() { settings.reset(); }

    static final class Screen implements AutoCloseable {
        final View nativeView;
        final CoopBattleBridge bridge;
        final AtomicReference<InteractionDialogAPI> open = new AtomicReference<>();
        final SectorAPI sector;
        final List<CoopBattleJoinDialog> prompts = new ArrayList<>();
        java.util.function.Function<SectorEntityToken,InteractionDialogAPI> nativePicker;
        Screen(End guest, Rig room, boolean nativeOpen) {
            nativeView = new View(guest, room); bridge = nativeView.bridge;
            if (nativeOpen) open.set(nativeView.dialog);
            var ui = api(CampaignUIAPI.class, (name, args) -> switch(name) {
                case "isShowingDialog" -> current() != null;
                case "getCurrentInteractionDialog" -> current();
                case "showInteractionDialog" -> {
                    if(args.length==1){
                        assertNotNull(nativePicker,"this test must explicitly provide native encounter picking");
                        open.set(nativePicker.apply((SectorEntityToken)args[0]));yield true;
                    }
                    var plugin = (InteractionDialogPlugin) args[0];
                    var panel = api(OptionPanelAPI.class, (m, a) -> null);
                    var text = api(TextPanelAPI.class, (m, a) -> null);
                    var dialog = new AtomicReference<InteractionDialogAPI>();
                    dialog.set(api(InteractionDialogAPI.class, (m, a) -> switch(m) {
                        case "getPlugin" -> plugin;
                        case "getOptionPanel" -> panel;
                        case "getTextPanel" -> text;
                        case "getInteractionTarget" -> args[1];
                        case "dismiss" -> { open.compareAndSet(dialog.get(), null); yield null; }
                        default -> null;
                    }));
                    open.set(dialog.get()); plugin.init(dialog.get());
                    if (plugin instanceof CoopBattleJoinDialog prompt) prompts.add(prompt);
                    yield true;
                }
                default -> null;
            });
            sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                    (p, m, a) -> m.getName().equals("getCampaignUI") ? ui : m.invoke(nativeView.sector, a));
        }
        InteractionDialogAPI current() {
            var dialog = open.get();
            return dialog == nativeView.dialog && !nativeView.showing.get() ? null : dialog;
        }
        void show() { Global.setSector(sector); }
        void drive() throws Exception { show(); call(bridge, "driveJoinConsent", new Class<?>[]{SectorAPI.class}, sector); }
        CoopBattleJoinDialog prompt() throws Exception {
            // A matching original encounter is dismissed programmatically before the separate consent page opens.
            drive(); drive();
            assertEquals(1, prompts.size(), "one explicit Join/Decline page must be shown");
            assertInstanceOf(CoopBattleJoinDialog.class, current().getPlugin());
            return prompts.get(0);
        }
        @Override public void close() { bridge.close(); }
    }

    static CoopMessages.Message offer(Rig room, End source, long number) throws Exception { return offer(room,source,number,"npc"); }
    static CoopMessages.Message offer(Rig room, End source, long number, String target) throws Exception {
        String battle = CoopBattleIdentity.createId(room.h.session.sessionId(), room.h.id(), number);
        var message = CoopMessages.battleTransition(room.h.session.sessionId(), number, room.now.get(),
                "st1." + battle, battle, CoopMessages.BattleTransitionAction.OFFER, "normal engage", "enemy", "Corvus", target);
        var body = new org.json.JSONObject(message.payloadJson()).put("encounterInitiator", source.id())
                .put("encounterInitiatorName", source == room.h ? "H" : "Guest source");
        return new CoopMessages.Message(message.type(), message.sessionId(), message.seq(), message.sentAtMillis(), body.toString(), room.h.id());
    }
    static long actions(End local, CoopMessages.BattleTransitionAction action) {
        return local.net.wire.stream().map(Wire::m).filter(m -> m.type() == CoopMessages.Type.BATTLE_TRANSITION
                && CoopMessages.parseBattleTransition(m).action() == action).count();
    }
    static void pending(Screen screen, Rig room, String target, boolean expired) throws Exception {
        set(screen.bridge, "requestedGuestFleetId", target);
        set(screen.bridge, "requestedGuestInviteSeq", 41L);
        set(screen.bridge, "requestedGuestInviteAt", expired ? -200_000L : room.now.get());
    }
    static void waiting(Screen screen, End guest) throws Exception {
        var model = (CoopBattleTransition) get(screen.bridge, "sharedBattleTransition");
        assertEquals(CoopBattleTransition.Phase.OFFERED, model.phase(), "invitation abort reason="+model.abortReason());
        assertEquals(model.transitionId(), get(screen.bridge, "consentTransitionId"));
        assertEquals("", get(screen.bridge, "consentGrantedTransitionId"));
        assertEquals(0, actions(guest, CoopMessages.BattleTransitionAction.ACCEPT));
        assertEquals(0, actions(guest, CoopMessages.BattleTransitionAction.START));
        assertEquals(0, screen.nativeView.menu.calls, "native encounter cannot start before Join");
    }

    @TestFactory Collection<DynamicTest> everyHostInvitationShowsTheExplicitDecisionDespiteOldTargetRequests() {
        var cases = new ArrayList<DynamicTest>();
        for (int count : List.of(2,3,4)) for (int seat=1; seat<count; seat++)
            for (String pending : List.of("none", "same", "other")) for (boolean join : List.of(false,true)) {
                int players=count, index=seat;
                cases.add(DynamicTest.dynamicTest(players+"p H→"+"HABC".charAt(index)+" pending="+pending+" join="+join,
                        () -> hostChoice(players,index,pending,join)));
            }
        return cases;
    }
    void hostChoice(int count, int seat, String oldRequest, boolean join) throws Exception {
        try (var room = new Rig()) {
            var players = trim(room,count); var guest=players.get(seat);
            try (var screen = new Screen(guest,room,oldRequest.equals("same"))) {
                screen.show();
                if (!oldRequest.equals("none")) pending(screen,room,oldRequest.equals("same")?"npc":"other-npc",false);
                var offered=offer(room,room.h,100); screen.bridge.handle(offered); waiting(screen,guest);
                var model=(CoopBattleTransition)get(screen.bridge,"sharedBattleTransition");
                var prompt=screen.prompt(); waiting(screen,guest);
                assertEquals("",get(screen.bridge,"requestedGuestFleetId"),"an old request cannot own a different initiator's new invitation");
                prompt.optionSelected("decision",join?CoopBattleJoinDialog.JOIN:CoopBattleJoinDialog.DECLINE);
                prompt.optionSelected("duplicate",CoopBattleJoinDialog.JOIN);
                assertEquals(join?1:0,actions(guest,CoopMessages.BattleTransitionAction.ACCEPT));
                assertEquals(join?0:1,actions(guest,CoopMessages.BattleTransitionAction.ABORT));
                assertEquals(join?CoopBattleTransition.Phase.ACCEPTED:CoopBattleTransition.Phase.ABORTED,model.phase());
                assertEquals(0,screen.nativeView.menu.calls);
            }
        }
    }

    @TestFactory Collection<DynamicTest> anotherGuestSourceNeverConsumesTheLocalGuestsOldAttackConsent() {
        var cases=new ArrayList<DynamicTest>();
        for (int count:List.of(3,4)) for(int source=1;source<count;source++) for(int seat=1;seat<count;seat++) if(source!=seat)
            for(boolean join:List.of(false,true)) {
                int players=count,origin=source,index=seat;
                cases.add(DynamicTest.dynamicTest(players+"p "+"HABC".charAt(origin)+"→"+"HABC".charAt(index)+" join="+join,()->{
                    try(var room=new Rig()) {
                        var ends=trim(room,players);var guest=ends.get(index);
                        try(var screen=new Screen(guest,room,true)) {
                            screen.show();pending(screen,room,"npc",false);screen.bridge.handle(offer(room,ends.get(origin),100));
                            waiting(screen,guest);var prompt=screen.prompt();waiting(screen,guest);
                            prompt.optionSelected("decision",join?CoopBattleJoinDialog.JOIN:CoopBattleJoinDialog.DECLINE);
                            assertEquals(join?1:0,actions(guest,CoopMessages.BattleTransitionAction.ACCEPT));
                            assertEquals(join?0:1,actions(guest,CoopMessages.BattleTransitionAction.ABORT));
                            assertEquals(0,screen.nativeView.menu.calls);
                        }
                    }
                }));
            }
        return cases;
    }

    @TestFactory Collection<DynamicTest> onlyTheCurrentSourceGuestsOwnUnexpiredRequestSkipsTheExtraInvitation() {
        var cases=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int seat=1;seat<count;seat++)for(boolean expired:List.of(false,true)) {
            int players=count,index=seat;
            cases.add(DynamicTest.dynamicTest(players+"p own source "+"HABC".charAt(index)+" expired="+expired,()->{
                try(var room=new Rig()) {
                    var ends=trim(room,players);var guest=ends.get(index);
                    try(var screen=new Screen(guest,room,false)) {
                        screen.show();pending(screen,room,"npc",expired);screen.bridge.handle(offer(room,guest,100));
                        var model=(CoopBattleTransition)get(screen.bridge,"sharedBattleTransition");
                        if(expired) {waiting(screen,guest);screen.prompt();assertEquals(0,actions(guest,CoopMessages.BattleTransitionAction.ACCEPT));}
                        else {
                            assertEquals(CoopBattleTransition.Phase.ACCEPTED,model.phase());
                            assertEquals(model.transitionId(),get(screen.bridge,"consentGrantedTransitionId"));
                            assertEquals(1,actions(guest,CoopMessages.BattleTransitionAction.ACCEPT));
                            assertEquals("",get(screen.bridge,"requestedGuestFleetId"));
                            screen.drive();assertTrue(screen.prompts.isEmpty(),"an explicitly initiating guest need not accept its own request twice");
                        }
                    }
                }
            }));
        }
        return cases;
    }

    @TestFactory Collection<DynamicTest> neitherEarlyAuthorityStartNorLegacyHandoffBypassesAnUnansweredInvitation() {
        var cases=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int seat=1;seat<count;seat++) {
            int players=count,index=seat;
            cases.add(DynamicTest.dynamicTest(players+"p unanswered "+"HABC".charAt(index),()->{
                try(var room=new Rig()) {
                    var ends=trim(room,players);var guest=ends.get(index);
                    try(var screen=new Screen(guest,room,false)) {
                        screen.show();screen.bridge.handle(offer(room,room.h,100));var prompt=screen.prompt();
                        var model=(CoopBattleTransition)get(screen.bridge,"sharedBattleTransition");
                        screen.bridge.handle(CoopMessages.battleTransition(room.h.session.sessionId(),101,room.now.get(),model.transitionId(),model.battleId(),
                                CoopMessages.BattleTransitionAction.START,"early start","enemy","Corvus","npc").withSenderId(room.h.id()));
                        screen.bridge.handle(CoopMessages.engageGuest(room.h.session.sessionId(),102,room.now.get(),"npc","enemy","pirates").withSenderId(room.h.id()));
                        call(screen.bridge,"drivePendingEngage",new Class<?>[]{SectorAPI.class,long.class},screen.sector,room.now.get());
                        waiting(screen,guest);assertSame(prompt,screen.current().getPlugin());
                        assertEquals(0,screen.nativeView.menu.calls);
                    }
                }
            }));
        }
        return cases;
    }

    @TestFactory Collection<DynamicTest> stationPendingAttackShowsConsentWhileOrdinaryShoppingStillDeclines() {
        var cases=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int seat=1;seat<count;seat++)for(boolean oldAttack:List.of(false,true)) {
            int players=count,index=seat;
            cases.add(DynamicTest.dynamicTest(players+"p station "+"HABC".charAt(index)+" pending attack="+oldAttack,()->{
                try(var room=new Rig()) {
                    var ends=trim(room,players);var guest=ends.get(index);
                    try(var screen=new Screen(guest,room,false)) {
                        var station=new CoopD11CEStationConsentTest.Station("guest-station-body");
                        var body=station.body.get();
                        var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of(api(com.fs.starfarer.api.fleet.FleetMemberAPI.class,(n,b)->null)):m.equals("getNumMembers")?1:null);
                        station.body.set((CampaignFleetAPI)Proxy.newProxyInstance(CampaignFleetAPI.class.getClassLoader(),new Class<?>[]{CampaignFleetAPI.class},
                                (p,m,a)->m.getName().equals("getFleetData")?data:m.invoke(body,a)));
                        var plugin=new AtomicReference<InteractionDialogPlugin>();
                        var nativeCalls=new ArrayList<Object>();
                        var options=new LinkedHashSet<Object>(List.of("mktEngage","mktGoBack"));
                        var panel=api(OptionPanelAPI.class,(m,a)->switch(m){
                            case "hasOption" -> options.contains(a[0]);
                            case "getSavedOptionList" -> new ArrayList<>(options);
                            case "clearOptions" -> { options.clear(); yield null; }
                            case "addOption" -> { options.add(a[1]); yield null; }
                            case "restoreSavedOptions" -> { options.addAll((List<?>)a[0]); yield null; }
                            default -> null;
                        });
                        var dialogRef=new AtomicReference<InteractionDialogAPI>();
                        var dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){
                            case "getPlugin" -> plugin.get();
                            case "setPlugin" -> { plugin.set((InteractionDialogPlugin)a[0]); yield null; }
                            case "getInteractionTarget" -> station.token;
                            case "getOptionPanel" -> panel;
                            case "dismiss" -> { screen.open.compareAndSet(dialogRef.get(),null); yield null; }
                            default -> null;
                        });dialogRef.set(dialog);
                        var raw=new com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl(){
                            @Override public void optionSelected(String text,Object option){nativeCalls.add(option);}
                            @Override public void advance(float amount){}
                        };
                        var wrapper=new coop.compat.CoopStationMarketDialog(raw,screen.bridge,dialog);
                        plugin.set(wrapper);screen.open.set(dialog);screen.show();
                        assertTrue(coop.time.CoopMarketTradePolicy.localDeclinesBattleInvitation());
                        if(oldAttack) {
                            wrapper.optionSelected("Attack station","mktEngage");
                            assertTrue(wrapper.continuationGate().hasDeferredEngage(),"only a real held native attack may bypass shopping refusal");
                            assertEquals("station-market:jangala",get(screen.bridge,"requestedGuestFleetId"));
                            assertTrue(nativeCalls.isEmpty());
                        }
                        screen.bridge.handle(offer(room,room.h,100,"station-market:jangala"));
                        var model=(CoopBattleTransition)get(screen.bridge,"sharedBattleTransition");
                        if(oldAttack) {
                            waiting(screen,guest);var prompt=screen.prompt();waiting(screen,guest);
                            assertEquals("",get(screen.bridge,"requestedGuestFleetId"));
                            prompt.optionSelected("Join",CoopBattleJoinDialog.JOIN);
                            assertEquals(1,actions(guest,CoopMessages.BattleTransitionAction.ACCEPT));
                            assertEquals(0,actions(guest,CoopMessages.BattleTransitionAction.ABORT));
                            assertTrue(nativeCalls.isEmpty());
                        }else {
                            assertEquals(CoopBattleTransition.Phase.ABORTED,model.phase());
                            assertEquals(0,actions(guest,CoopMessages.BattleTransitionAction.ACCEPT));
                            assertEquals(1,actions(guest,CoopMessages.BattleTransitionAction.ABORT));
                            assertTrue(screen.prompts.isEmpty());assertTrue(nativeCalls.isEmpty());
                        }
                    }
                }
            }));
        }
        return cases;
    }

    @TestFactory Collection<DynamicTest> overlappingAndDuplicateOffersCannotRewriteTheCurrentEncounterSource() {
        var cases=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int seat=1;seat<count;seat++)for(boolean duplicate:List.of(false,true)) {
            int players=count,index=seat;
            cases.add(DynamicTest.dynamicTest(players+"p "+"HABC".charAt(index)+" duplicate="+duplicate,()->{
                try(var room=new Rig()) {
                    var guest=trim(room,players).get(index);
                    try(var screen=new Screen(guest,room,false)) {
                        screen.show();var original=offer(room,room.h,100);screen.bridge.handle(original);
                        var model=(CoopBattleTransition)get(screen.bridge,"sharedBattleTransition");
                        var shadow=offer(room,guest,duplicate?100:200);screen.bridge.handle(shadow);
                        assertSame(model,get(screen.bridge,"sharedBattleTransition"));
                        assertEquals(room.h.id(),get(screen.bridge,"sharedEncounterInitiator"));
                        assertEquals("H",get(screen.bridge,"sharedEncounterInitiatorName"));
                        waiting(screen,guest);screen.prompt();waiting(screen,guest);
                    }
                }
            }));
        }
        return cases;
    }

    @Test void fallbackHostSceneOfferDoesNotReuseAPreviousGuestEncounterSource() throws Exception {
        try(var room=new Rig()) {
            trim(room,4);
            try(var view=new View(room.h,room)) {
                view.show();
                String old=CoopBattleIdentity.createId(room.h.session.sessionId(),room.h.id(),80);
                set(view.bridge,"sharedBattleTransition",CoopD11BQPursuitTest.round(room.h.session.sessionId(),old,room.h.id(),room.a.id(),true));
                set(view.bridge,"sharedEncounterInitiator",room.a.id());set(view.bridge,"sharedEncounterInitiatorName","Previous A");
                String next=CoopBattleIdentity.createId(room.h.session.sessionId(),room.h.id(),100);
                set(view.bridge,"localBattleId",next);
                ((List<String>)get(view.bridge,"localBattleNpcFleetIds")).add("npc");
                call(view.bridge,"offerSharedTransitionForLocalBattle",new Class<?>[0]);
                assertEquals(room.h.id(),get(view.bridge,"sharedEncounterInitiator"));
                var offer=room.h.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.BATTLE_TRANSITION
                        &&CoopMessages.parseBattleTransition(m).action()==CoopMessages.BattleTransitionAction.OFFER).findFirst().orElseThrow();
                assertEquals(room.h.id(),CoopMessages.payload(offer).requiredString("encounterInitiator"));
            }
        }
    }

    @TestFactory Collection<DynamicTest> lateCancellationOfAnOldGuestRequestCannotAbortTheHostsNewOffer() {
        var cases=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int seat=1;seat<count;seat++) {
            int players=count,index=seat;
            cases.add(DynamicTest.dynamicTest(players+"p old request from "+"HABC".charAt(index),()->{
                try(var room=new Rig()) {
                    var guest=trim(room,players).get(index);
                    try(var view=new View(room.h,room)) {
                        view.show();set(view.bridge,"requestedHostFleetId","npc");set(view.bridge,"requestedHostInvitePlayerId",guest.id());
                        set(view.bridge,"requestedHostInviteSeq",41L);set(view.bridge,"requestedHostInviteAt",room.now.get());
                        hostOffer(view,room.h);var model=(CoopBattleTransition)get(view.bridge,"sharedBattleTransition");
                        assertEquals(room.h.id(),get(view.bridge,"sharedEncounterInitiator"));
                        view.bridge.handle(CoopMessages.battleInvite(room.h.session.sessionId(),99,room.now.get(),true,"npc",41,false,"").withSenderId(guest.id()));
                        assertSame(model,get(view.bridge,"sharedBattleTransition"));assertEquals(CoopBattleTransition.Phase.OFFERED,model.phase());
                        assertEquals("",get(view.bridge,"requestedHostFleetId"));assertEquals(0,view.menu.calls);
                        assertTrue(view.showing.get(),"old request withdrawal cannot close the host's new native encounter");
                    }
                }
            }));
        }
        return cases;
    }

    @TestFactory Collection<DynamicTest> retiringAHeldNativeBattleAllowsTheNewAcceptedEncounterAndSuppressesTheOldResult() {
        return List.of(DynamicTest.dynamicTest("held attack",()->retiringNativeBattle(true)),
                DynamicTest.dynamicTest("native contact before any attack",()->retiringNativeBattle(false)));
    }
    void retiringNativeBattle(boolean oldAttack) throws Exception {
        try(var room=new Rig()) {
            var guest=trim(room,4).get(2);
            try(var screen=new Screen(guest,room,false)) {
                var playerBattle=new AtomicReference<BattleAPI>();var enemyBattle=new AtomicReference<BattleAPI>();
                var leaves=new java.util.concurrent.atomic.AtomicInteger();var finishes=new java.util.concurrent.atomic.AtomicInteger();
                var oldReturns=new java.util.concurrent.atomic.AtomicInteger();var opens=new java.util.concurrent.atomic.AtomicInteger();
                var oldBattle=api(BattleAPI.class,(m,a)->switch(m){
                    case "isInvolved" -> playerBattle.get()!=null;
                    case "leave" -> { assertEquals(false,a[1]);leaves.incrementAndGet();playerBattle.set(null);yield null; }
                    case "finish" -> { assertEquals(BattleAPI.BattleSide.NO_JOIN,a[0]);assertEquals(false,a[1]);finishes.incrementAndGet();enemyBattle.set(null);yield null; }
                    default -> null;
                });playerBattle.set(oldBattle);enemyBattle.set(oldBattle);
                var at=new org.lwjgl.util.vector.Vector2f(100,200);var targetAt=new org.lwjgl.util.vector.Vector2f(500,600);
                var fleets=new ArrayList<CampaignFleetAPI>();
                var location=api(LocationAPI.class,(m,a)->switch(m){case "getId"->"corvus";case "getName"->"Corvus";case "getFleets"->fleets;default->null;});
                var fleetData=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")||m.equals("getSnapshot")?List.of():null);
                var player=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getFleetData"->fleetData;case "getBattle"->playerBattle.get();case "getLocation"->at;case "getContainingLocation"->location;case "isHostileTo"->true;case "isPlayerFleet"->true;default->null;});
                var memory=coop.testing.ApiProxies.memory(new HashMap<>(Map.of("$coopNpcFleetId","npc")));
                var enemy=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getId"->"npc";case "getBattle"->enemyBattle.get();case "getLocation"->targetAt;case "getContainingLocation"->location;case "getMemoryWithoutUpdate"->memory;case "isHostileTo"->true;default->null;});fleets.add(enemy);
                var nativeContext=api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?oldBattle:null);
                var oldMenu=api(InteractionDialogPlugin.class,(m,a)->switch(m){case "getContext"->nativeContext;case "backFromEngagement"->{oldReturns.incrementAndGet();yield null;}default->null;});
                var plugin=new AtomicReference<InteractionDialogPlugin>();var dialogRef=new AtomicReference<InteractionDialogAPI>();
                var nativeOptions=new LinkedHashSet<Object>(List.of(com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE,
                        com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.LEAVE));
                var panel=api(OptionPanelAPI.class,(m,a)->switch(m){
                    case "hasOption" -> nativeOptions.contains(a[0]);
                    case "getSavedOptionList" -> new ArrayList<>(nativeOptions);
                    case "clearOptions" -> { nativeOptions.clear();yield null; }
                    case "addOption" -> { nativeOptions.add(a[1]);yield null; }
                    case "restoreSavedOptions" -> { nativeOptions.addAll((List<?>)a[0]);yield null; }
                    default -> null;
                });
                var oldDialog=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->plugin.get();case "setPlugin"->{plugin.set((InteractionDialogPlugin)a[0]);yield null;}case "getInteractionTarget"->enemy;case "getOptionPanel"->panel;case "dismiss"->{screen.open.compareAndSet(dialogRef.get(),null);yield null;}default->null;});dialogRef.set(oldDialog);
                var oldWrapper=coop.compat.CoopFleetInteractionCampaignPlugin.wrap(screen.bridge,oldMenu);plugin.set(oldWrapper);oldWrapper.attachExisting(oldDialog);screen.open.set(oldDialog);
                var sector=(SectorAPI)Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class<?>[]{SectorAPI.class},(p,m,a)->switch(m.getName()){
                    case "getPlayerFleet" -> player;
                    case "getAllLocations" -> List.of(location);
                    case "getCurrentLocation" -> location;
                    default -> m.invoke(screen.sector,a);
                });
                var originalSettings=Global.getSettings();
                Global.setSettings((com.fs.starfarer.api.SettingsAPI)Proxy.newProxyInstance(com.fs.starfarer.api.SettingsAPI.class.getClassLoader(),new Class<?>[]{com.fs.starfarer.api.SettingsAPI.class},
                        (p,m,a)->m.getName().equals("getCurrentState")?com.fs.starfarer.api.GameState.CAMPAIGN:m.invoke(originalSettings,a)));
                Global.setSector(sector);
                if(oldAttack){
                    oldWrapper.optionSelected("Attack",com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId.ENGAGE);
                    assertTrue(oldWrapper.hasDeferredEngage());assertEquals("npc",get(screen.bridge,"requestedGuestFleetId"));
                }else assertFalse(oldWrapper.hasDeferredEngage(),"raw native contact can create Battle membership before Engage");
                screen.bridge.handle(offer(room,room.h,100));waiting(screen,guest);
                call(screen.bridge,"driveJoinConsent",new Class<?>[]{SectorAPI.class},sector);
                call(screen.bridge,"driveJoinConsent",new Class<?>[]{SectorAPI.class},sector);
                assertEquals(1,leaves.get());assertEquals(1,finishes.get());assertNull(player.getBattle());assertNull(enemy.getBattle());
                assertTrue(screen.bridge.onSharedGuestSettlement(oldDialog,api(com.fs.starfarer.api.combat.EngagementResultAPI.class,(m,a)->null)));
                oldWrapper.backFromEngagement(api(com.fs.starfarer.api.combat.EngagementResultAPI.class,(m,a)->null));assertEquals(0,oldReturns.get());
                call(screen.bridge,"driveJoinConsent",new Class<?>[]{SectorAPI.class},sector);
                assertEquals(1,screen.prompts.size());screen.prompts.get(0).optionSelected("Join",CoopBattleJoinDialog.JOIN);
                assertNotNull(get(screen.bridge,"pendingEngage"));assertEquals(1,actions(guest,CoopMessages.BattleTransitionAction.ACCEPT));
                var newPage=new AtomicReference<InteractionDialogAPI>();
                screen.nativePicker=target->{
                    assertSame(enemy,target);assertNull(player.getBattle());assertNull(enemy.getBattle());opens.incrementAndGet();
                    var newContext=api(FleetEncounterContextPlugin.class,(m,a)->null);
                    var newMenu=new com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl(){
                        @Override public Object getContext(){return newContext;}
                        @Override public void optionSelected(String text,Object option){}
                        @Override public void advance(float amount){}
                    };
                    var activePlugin=new AtomicReference<InteractionDialogPlugin>(newMenu);
                    var next=api(InteractionDialogAPI.class,(m,a)->switch(m){case "getPlugin"->activePlugin.get();case "setPlugin"->{activePlugin.set((InteractionDialogPlugin)a[0]);yield null;}case "getInteractionTarget"->enemy;case "getOptionPanel"->panel;default->null;});
                    newPage.set(next);return next;
                };
                call(screen.bridge,"drivePendingEngage",new Class<?>[]{SectorAPI.class,long.class},sector,room.now.get());
                call(screen.bridge,"drivePendingEngage",new Class<?>[]{SectorAPI.class,long.class},sector,room.now.get());
                assertEquals(1,opens.get(),"accepted invitation must reach the native encounter picker after old membership is removed");
                assertSame(newPage.get(),screen.current());assertEquals("npc",get(screen.bridge,"engageDialogFleetId"));
                assertTrue(screen.bridge.onSharedGuestSettlement(oldDialog,api(com.fs.starfarer.api.combat.EngagementResultAPI.class,(m,a)->null)));
                assertSame(newPage.get(),screen.current(),"a late old result cannot consume the new encounter");
                assertEquals(0,oldReturns.get());assertNull(get(screen.bridge,"pendingResult"));
                assertFalse(room.saved.containsKey("coop.sharedRewardPools.v1"));
            }
        }
    }
}
