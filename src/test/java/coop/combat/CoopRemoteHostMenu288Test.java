package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.*;
import coop.net.*;
import coop.rewards.CoopSharedRewardService;
import coop.time.CoopSharedPauseCoordinator;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real factory/wrapper/Bridge callbacks; finite UI ownership and native execution checks. */
class CoopRemoteHostMenu288Test {
    record Saved(Object value,boolean enabled) {}
    static class Page {
        final Map<Object,Boolean> choices=new LinkedHashMap<>();
        final AtomicReference<InteractionDialogPlugin> plugin=new AtomicReference<>();
        final AtomicReference<SectorEntityToken> target=new AtomicReference<>();
        AtomicReference<InteractionDialogAPI> current;
        boolean lookupConfirmation;int dismissed;
        final TextPanelAPI text=api(TextPanelAPI.class,(m,a)->null);
        final OptionPanelAPI panel=api(OptionPanelAPI.class,(m,a)->switch(m){
            case "hasOption"->choices.containsKey(a[0]);case "hasOptions"->!choices.isEmpty();
            case "optionHasConfirmDelegate"->lookupConfirmation&&choices.containsKey(a[0]);
            case "getSavedOptionList"->choices.entrySet().stream().map(e->new Saved(e.getKey(),e.getValue())).toList();
            case "clearOptions"->{choices.clear();yield null;}case "addOption"->{choices.put(a[1],true);yield null;}
            case "setEnabled"->{choices.put(a[0],(boolean)a[1]);yield null;}
            case "restoreSavedOptions"->{for(var row:(List<?>)a[0]){var saved=(Saved)row;choices.put(saved.value(),saved.enabled());}yield null;}
            default->null;
        });
        final InteractionDialogAPI dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){
            case "getPlugin"->plugin.get();case "setPlugin"->{plugin.set((InteractionDialogPlugin)a[0]);yield null;}
            case "getInteractionTarget"->target.get();case "setInteractionTarget"->{target.set((SectorEntityToken)a[0]);yield null;}
            case "getOptionPanel"->panel;case "getTextPanel"->text;
            case "dismiss"->{dismissed++;current.set(null);yield null;}default->null;
        });
        Page(AtomicReference<InteractionDialogAPI> current){this.current=current;}
        void show(Object... options){choices.clear();for(var option:options)choices.put(option,true);}
        Object token(String key){return choices.keySet().stream().filter(o->key.equals(o.toString())).findFirst().orElseThrow();}
        void waiting(){assertEquals(Map.of("coop.awaitInitiator",false),choices);}
    }
    static class Menu implements InteractionDialogPlugin {
        final Page page;final Object context;final Map<Object,Integer> calls=new HashMap<>();
        List<Object> initial=List.of(OptionId.ENGAGE,OptionId.DISENGAGE);
        Object next;Runnable terminal;int advances,returns,nativeReads;
        Menu(Page page,Object context){this.page=page;this.context=context;}
        public void init(InteractionDialogAPI dialog){page.show(initial.toArray());}
        public void advance(float amount){advances++;assertFalse(page.panel.hasOption("coop.awaitInitiator"),"native advance must read its real panel");nativeReads++;if(next!=null){page.show(next);next=null;}}
        public void optionSelected(String text,Object option){calls.merge(option,1,Integer::sum);assertTrue(page.panel.hasOption(option)||option==OptionId.REINIT_CONTINUE);if(option==OptionId.CONTINUE_LOOT)page.show(OptionId.CONTINUE_LEAVE);if(option==OptionId.REINIT_CONTINUE)page.show(OptionId.LEAVE,"nex-native");if(option==OptionId.CONTINUE_LEAVE){if(terminal!=null)terminal.run();else page.dialog.dismiss();}}
        public void backFromEngagement(EngagementResultAPI result){returns++;page.show(OptionId.CONTINUE_LOOT);}
        public void optionMousedOver(String text,Object option){}public Object getContext(){return context;}public Map<String,MemoryAPI> getMemoryMap(){return Map.of();}
        int calls(Object option){return calls.getOrDefault(option,0);}
    }
    static class Scene implements AutoCloseable {
        final SettingsAPI previous=Global.getSettings();final FactoryAPI previousFactory=Global.getFactory();
        final Rig room=new Rig();final CoopBattleBridge bridge;
        final AtomicReference<InteractionDialogAPI> current=new AtomicReference<>();
        final Page page=new Page(current);final List<End> players;
        final BattleAPI battle=api(BattleAPI.class,(m,a)->switch(m){case "isPlayerInvolved"->true;case "getPlayerSide","getNonPlayerSide","getPlayerSideSnapshot","getNonPlayerSideSnapshot"->List.of();default->null;});
        final Menu nativeMenu=new Menu(page,api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null));
        final CampaignUIAPI ui=api(CampaignUIAPI.class,(m,a)->switch(m){case "getCurrentInteractionDialog"->current.get();case "isShowingDialog"->current.get()!=null;default->null;});
        final SectorAPI sector=api(SectorAPI.class,(m,a)->switch(m){case "getCampaignUI"->ui;case "getPersistentData"->room.saved;default->null;});
        final CoopFleetInteractionDialogWrapper wrapper;
        Scene(int count,boolean remote) throws Exception {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            Global.setFactory(api(FactoryAPI.class,(m,a)->m.equals("createCargo")?api(CargoAPI.class,(n,b)->null):null));
            players=List.of(room.h,room.a,room.b,room.c).subList(0,count);if(count==3)room.h.session.removePeer(room.c.id());
            room.h.session.recordSeedLock(123,"seed","fp");bridge=new CoopBattleBridge(room.h.net,room.h.session,room.now::get,new CoopSharedPauseCoordinator());
            Global.setSector(sector);current.set(page.dialog);
            wrapper=CoopFleetInteractionCampaignPlugin.wrap(bridge,nativeMenu);page.plugin.set(wrapper);
            remember(remote?room.a.id():room.h.id());
        }
        void remember(String owner) throws Exception {
            var method=CoopBattleBridge.class.getDeclaredMethod("rememberEncounterDialog",InteractionDialogAPI.class,String.class,Set.class);method.setAccessible(true);
            method.invoke(bridge,page.dialog,owner,new LinkedHashSet<>(players.stream().map(End::id).toList()));
        }
        CoopEncounterContinuation continuation() throws Exception {return (CoopEncounterContinuation)get(bridge,"continuation");}
        CoopMessages.Message offer(){var offer=room.h.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&"OFFER".equals(CoopMessages.payload(m).requiredString("action"))).reduce((a,b)->b).orElse(null);assertNotNull(offer,"remote initiator receives a real OFFER before choosing");return offer;}
        long offers(){return room.h.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&"OFFER".equals(CoopMessages.payload(m).requiredString("action"))).count();}
        CoopMessages.Message select(OptionId choice){return select(choice,false);}
        CoopMessages.Message select(OptionId choice,boolean replay){
            var guest=new CoopEncounterContinuation(room.a.net,room.a.session);guest.handle(offer());
            var guestCurrent=new AtomicReference<InteractionDialogAPI>();var guestPage=new Page(guestCurrent);
            var guestUi=api(CampaignUIAPI.class,(m,a)->switch(m){case "showInteractionDialog"->{guestPage.plugin.set((InteractionDialogPlugin)a[0]);guestCurrent.set(guestPage.dialog);guestPage.plugin.get().init(guestPage.dialog);yield true;}case "getCurrentInteractionDialog"->guestCurrent.get();default->null;});
            guest.tick(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?guestUi:null));
            if (replay) assertNull(guestPage.plugin.get(),"saved choice must retry without a second prompt");
            else {assertNotNull(guestPage.plugin.get());guestPage.plugin.get().optionSelected("发起者决定",choice);}
            return room.a.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&"SELECT".equals(CoopMessages.payload(m).requiredString("action"))).reduce((a,b)->b).orElseThrow();
        }
        void returned() throws Exception {returned("");}
        void returned(String outcome) throws Exception {
            String id=CoopBattleIdentity.createId(room.h.session.sessionId(),room.h.id(),99);
            var replicas=new LinkedHashSet<String>();players.stream().skip(1).forEach(e->replicas.add(e.id()));
            var transition=CoopCombatPause280Test.activate(bridge,room.h.session,room.h.id(),replicas,id);
            transition.apply(CoopBattleTransition.Action.RETURN_BEGIN,room.h.id(),outcome,2);
            for(var e:players.subList(1,players.size()))transition.apply(CoopBattleTransition.Action.RETURN_READY,e.id(),"",2);
            transition.apply(CoopBattleTransition.Action.RETURN_COMMIT,room.h.id(),"",2);
            set(bridge,"localBattleId",id);set(bridge,"sharedEncounterInitiator",room.a.id());
            @SuppressWarnings("unchecked") var battles=(Deque<BattleAPI>)get(bridge,"sharedCampaignBattles");battles.add(battle);
        }
        CoopSharedRewardService rewards() {return new CoopSharedRewardService(room.h.net,room.h.session);}
        void cargo(CoopSharedRewardService rewards,int[] captured){
            var stacks=new ArrayList<CargoStackAPI>();stacks.add(api(CargoStackAPI.class,(m,a)->switch(m){case "getSize"->20f;case "getType"->CargoAPI.CargoItemType.RESOURCES;case "getData","getDisplayName"->"supplies";default->null;}));
            var credits=new MutableValue(0);var cargo=api(CargoAPI.class,(m,a)->switch(m){case "getStacksCopy"->new ArrayList<>(stacks);case "getCredits"->credits;case "clear"->{stacks.clear();yield null;}default->null;});
            rewards.captureCargo(cargo,()->captured[0]++,new LinkedHashSet<>(players.stream().map(End::id).toList()));assertTrue(stacks.isEmpty());
        }
        public void close(){bridge.close();room.close();Global.setSettings(previous);Global.setFactory(previousFactory);}
    }

    @TestFactory Collection<DynamicTest> remoteThreeAndFourPlayerNativeCallbacksStayCovered() {
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(3,4))tests.add(DynamicTest.dynamicTest(count+" players",()->{try(var s=new Scene(count,true)){
            s.wrapper.init(s.page.dialog);s.page.waiting();assertEquals(0,s.offers(),"initial transitional menu must not invent a choice");
            for(Object next:List.of(OptionId.LEAVE,OptionId.CONTINUE_LOOT)){
                s.nativeMenu.next=next;s.wrapper.advance(.1f);s.page.waiting();
                s.wrapper.optionSelected("主机旧按钮",next);assertEquals(0,s.nativeMenu.calls(next));
            }
            assertEquals(2,s.nativeMenu.nativeReads);assertTrue(s.offers()>0);
            s.wrapper.backFromEngagement(null);s.page.waiting();assertEquals(1,s.nativeMenu.returns);
        }}));return tests;
    }
    @Test void guestSelectExecutesNativeOnceAndCannotExposeNextNativePage() throws Exception {try(var s=new Scene(4,true)){
        s.nativeMenu.initial=List.of(OptionId.CONTINUE_LOOT);s.wrapper.init(s.page.dialog);s.page.waiting();
        var select=s.select(OptionId.CONTINUE_LOOT);var forged=new CoopMessages.Message(select.type(),select.sessionId(),select.seq(),select.sentAtMillis(),select.payloadJson(),s.room.b.id());
        s.bridge.handle(forged);assertEquals(0,s.nativeMenu.calls(OptionId.CONTINUE_LOOT));
        s.bridge.handle(select);s.page.waiting();assertEquals(1,s.nativeMenu.calls(OptionId.CONTINUE_LOOT));
        s.bridge.handle(select);s.page.waiting();assertEquals(1,s.nativeMenu.calls(OptionId.CONTINUE_LOOT));
        s.wrapper.advance(.1f);s.page.waiting();s.bridge.handle(s.select(OptionId.CONTINUE_LEAVE));assertEquals(1,s.page.dismissed);
    }}
    @TestFactory Collection<DynamicTest> rewardOverlayKeepsGuestSelectPendingUntilItReleasesTheExactDialog(){
        var tests=new ArrayList<DynamicTest>();for(int count:List.of(3,4))tests.add(DynamicTest.dynamicTest(count+" reward players",()->{try(var s=new Scene(count,true)){
            s.nativeMenu.initial=List.of(OptionId.CONTINUE_LOOT);s.wrapper.init(s.page.dialog);var select=s.select(OptionId.CONTINUE_LOOT);
            var rewards=s.rewards();int[] captures={0};s.cargo(rewards,captures);rewards.tick();var overlay=s.page.plugin.get();assertTrue(overlay instanceof CoopRewardUiGuard.ProtectedRewardDialog);
            Object submit=s.page.token("submit");overlay.optionSelected("主机自己的共享池选择",submit);assertTrue(s.page.plugin.get() instanceof CoopRewardUiGuard.ProtectedRewardDialog);
            s.bridge.handle(select);assertEquals(0,s.nativeMenu.calls(OptionId.CONTINUE_LOOT));assertSame(overlay,s.page.plugin.get());
            Object old=s.page.token("later");overlay.optionSelected("稍后",old);s.page.waiting();assertEquals(0,s.nativeMenu.calls(OptionId.REINIT_CONTINUE));
            s.bridge.handle(select);s.page.waiting();assertEquals(1,s.nativeMenu.calls(OptionId.CONTINUE_LOOT));assertEquals(1,captures[0]);
            overlay.optionSelected("旧关闭",old);overlay.advance(1);s.page.waiting();assertEquals(1,captures[0]);
        }}));return tests;
    }
    @Test void reconnectAndOwnerDepartureNeverGrantHostTheNativeDecision() throws Exception {try(var s=new Scene(3,true)){
        s.nativeMenu.initial=List.of(OptionId.CONTINUE_LOOT);s.wrapper.init(s.page.dialog);var old=s.select(OptionId.CONTINUE_LOOT);
        s.room.h.session.peerRegistry().markReconnecting(s.room.a.id());s.continuation().tick(s.sector);s.page.waiting();
        s.room.h.session.hostAcceptGuest(new coop.session.CoopPlayerInfo(s.room.a.id(),"G"),3);
        var sid=s.room.h.session.hostAcceptHandshakeForPeer(s.room.a.id());
        s.room.a.session.guestAcceptHandshake(sid,s.room.h.session.peerRegistry().find(s.room.a.id()).orElseThrow().peerSessionId());
        s.room.a.session.recordSeedLock(123,"seed","fp");s.room.h.session.peerRegistry().recordSeedLock(s.room.a.id(),123,"seed","fp");s.continuation().tick(s.sector);
        s.bridge.handle(old);assertEquals(0,s.nativeMenu.calls(OptionId.CONTINUE_LOOT));s.page.waiting();
        s.bridge.handle(s.select(OptionId.CONTINUE_LOOT,true));assertEquals(1,s.nativeMenu.calls(OptionId.CONTINUE_LOOT));s.page.waiting();
        s.wrapper.advance(.1f);s.room.h.session.removePeer(s.room.a.id());s.continuation().tick(s.sector);s.page.waiting();
        s.wrapper.optionSelected("主机不能接管",OptionId.CONTINUE_LEAVE);assertEquals(0,s.nativeMenu.calls(OptionId.CONTINUE_LEAVE));
    }}
    @Test void dismissedAndDisplacedCallbacksCannotRepaintOrOfferOverANewOwner() throws Exception {try(var s=new Scene(4,true)){
        s.wrapper.init(s.page.dialog);s.page.waiting();long before=s.offers();s.current.set(null);s.nativeMenu.next=OptionId.CONTINUE_LOOT;
        s.wrapper.advance(1);s.wrapper.backFromEngagement(null);s.wrapper.optionSelected("旧选项",OptionId.LEAVE);assertEquals(before,s.offers());assertEquals(0,s.nativeMenu.advances);assertEquals(0,s.nativeMenu.returns);
        var replacement=new Page(s.current);replacement.show("new-page");replacement.plugin.set(new Menu(replacement,null));s.current.set(replacement.dialog);
        s.wrapper.advance(1);s.bridge.refreshEncounterContinuation(s.page.dialog);assertEquals(Map.of("new-page",true),replacement.choices);assertEquals(before,s.offers());
        s.page.plugin.set(replacement.plugin.get());s.page.show("foreign-plugin");s.continuation().clear();assertEquals(Map.of("foreign-plugin",true),s.page.choices);
    }}
    @Test void sessionEndRestoresOnlyItsOwnNativeSnapshot() throws Exception {try(var s=new Scene(3,true)){
        s.wrapper.init(s.page.dialog);s.page.waiting();s.continuation().clear();assertTrue(s.page.choices.containsKey(OptionId.ENGAGE));assertFalse(s.page.choices.containsKey("coop.awaitInitiator"));
    }}
    @Test void exactRawDelegateIsReclaimedBeforeAdvanceOrHostClickButForeignSameClassIsUntouched() throws Exception {try(var s=new Scene(3,true)){
        s.nativeMenu.initial=List.of(OptionId.CONTINUE_LOOT);s.wrapper.init(s.page.dialog);s.page.waiting();
        s.page.plugin.set(s.nativeMenu);s.page.show(OptionId.CONTINUE_LOOT);s.wrapper.advance(.1f);
        assertSame(s.wrapper,s.page.plugin.get());s.page.waiting();assertEquals(1,s.nativeMenu.advances);
        s.page.plugin.set(s.nativeMenu);s.page.show(OptionId.LEAVE);s.wrapper.optionSelected("主机迟到的原生按钮",OptionId.LEAVE);
        assertSame(s.wrapper,s.page.plugin.get());s.page.waiting();assertEquals(0,s.nativeMenu.calls(OptionId.LEAVE));
        var foreign=new Menu(s.page,s.nativeMenu.context);s.page.plugin.set(foreign);s.page.show("foreign-page");
        s.wrapper.advance(.1f);s.wrapper.optionSelected("旧按钮",OptionId.LEAVE);
        assertSame(foreign,s.page.plugin.get());assertEquals(Map.of("foreign-page",true),s.page.choices);assertEquals(0,foreign.advances);assertEquals(1,s.nativeMenu.advances);
    }}
    @Test void localHostAndDelegatedAuthorityKeepTheirNativeMenus() throws Exception {
        try(var s=new Scene(3,false)){s.wrapper.init(s.page.dialog);assertTrue(s.page.choices.containsKey(OptionId.ENGAGE));s.nativeMenu.next=OptionId.CONTINUE_LOOT;s.wrapper.advance(.1f);assertTrue(s.page.choices.containsKey(OptionId.CONTINUE_LOOT));}
        var previous=Global.getSettings();try(var p=new CoopCombatPause280Test.DelegatedParty(2)){
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());var current=new AtomicReference<InteractionDialogAPI>();var page=new Page(current);current.set(page.dialog);
            var menu=new Menu(page,api(FleetEncounterContextPlugin.class,(m,a)->null));var wrapper=CoopFleetInteractionCampaignPlugin.wrap(p.bridges.get(p.room.a),menu);page.plugin.set(wrapper);
            var ui=api(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?current.get():null);Global.setSector(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?ui:m.equals("getPersistentData")?p.room.saved:null));
            wrapper.init(page.dialog);assertTrue(page.choices.containsKey(OptionId.ENGAGE));
        }finally{Global.setSettings(previous);}
    }
    @Test void stationOuterRulesCannotProcessHostStaleReturnOrLeave() throws Exception {try(var s=new Scene(3,true)){
        var calls=new ArrayList<Object>();var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String text,Object data){calls.add(data);s.page.show("marketLeave","marketOpenCoreUI");}public void advance(float amount){assertFalse(s.page.panel.hasOption("coop.awaitInitiator"));}};
        s.page.target.set(api(SectorEntityToken.class,(m,a)->m.equals("getMarket")?api(com.fs.starfarer.api.campaign.econ.MarketAPI.class,(n,b)->null):null));
        var station=new CoopStationMarketDialog(raw,s.bridge,s.page.dialog);s.page.plugin.set(station);s.page.show("mktGoBack","mktEngage");s.bridge.refreshEncounterContinuation(s.page.dialog);s.page.waiting();
        station.optionSelected("旧返回","mktGoBack");station.optionSelected("旧离开","marketLeave");assertTrue(calls.isEmpty());assertEquals(0,s.page.dismissed);
        station.beforeRewards();station.resumeAfterRewards();assertEquals(List.of("marketConsiderHostile"),calls);s.page.waiting();station.advance(.1f);s.page.waiting();
    }}
    @Test void stationInitializationMayPrecedeUiRegistrationButLaterNullCallbacksAreDisposed() throws Exception {try(var s=new Scene(3,true)){
        int[] initialized={0};var raw=new RuleBasedInteractionDialogPluginImpl(){public void init(InteractionDialogAPI dialog){initialized[0]++;s.page.show("mktGoBack","mktEngage");}public void advance(float amount){fail("dismissed station cannot advance its native delegate");}};
        var station=new CoopStationMarketDialog(raw,s.bridge,s.page.dialog);s.page.plugin.set(station);s.current.set(null);station.init(s.page.dialog);
        assertEquals(1,initialized[0]);s.page.waiting();station.advance(.1f);assertEquals(1,initialized[0]);
    }}
    @Test void successfulGuestTerminalChoiceReleasesOnlyTheReturnedStationMainMarket() throws Exception {try(var s=new Scene(4,true)){
        var calls=new ArrayList<Object>();var raw=new RuleBasedInteractionDialogPluginImpl(){public void optionSelected(String text,Object data){calls.add(data);}public void advance(float amount){}};
        var market=api(SectorEntityToken.class,(m,a)->m.equals("getMarket")?api(com.fs.starfarer.api.campaign.econ.MarketAPI.class,(n,b)->null):null);
        var station=new CoopStationMarketDialog(raw,s.bridge,s.page.dialog);station.markBattleReturn();
        s.nativeMenu.initial=List.of(OptionId.CONTINUE_LEAVE);s.nativeMenu.terminal=()->{s.page.target.set(market);s.page.plugin.set(station);s.page.show("marketLeave","marketOpenCoreUI");};
        s.wrapper.init(s.page.dialog);s.page.waiting();s.bridge.handle(s.select(OptionId.CONTINUE_LEAVE));
        assertEquals(Set.of("marketLeave","marketOpenCoreUI"),s.page.choices.keySet());station.advance(.1f);s.bridge.refreshEncounterContinuation(s.page.dialog);assertTrue(s.page.choices.containsKey("marketOpenCoreUI"));
        station.optionSelected("正常市场","marketOpenCoreUI");assertEquals(List.of("marketOpenCoreUI"),calls);
    }}
    @Test void confirmedStockLeaveOnlyReturnOffersGuestExplicitNativeLeaveDespiteLookupQuirk() throws Exception {try(var s=new Scene(4,true)){
        var credits=new MutableValue(0);var cargo=api(CargoAPI.class,(m,a)->switch(m){case "getCredits"->credits;case "getStacksCopy"->List.of();default->null;});
        Global.setFactory(api(FactoryAPI.class,(m,a)->switch(m){case "createCargo"->cargo;case "createCrewComposition"->api(com.fs.starfarer.api.fleet.CrewCompositionAPI.class,(n,b)->null);default->null;}));
        Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){case "getString"->"native leave";case "getColor"->java.awt.Color.WHITE;default->null;}));
        var data=api(FleetDataAPI.class,(m,a)->m.equals("getMembersListCopy")?List.of():null);
        var faction=api(FactionAPI.class,(m,a)->Set.of("getEntityNamePrefix","getDisplayName").contains(m)?"Test faction":null);
        var name=new com.fs.starfarer.api.characters.FullName("Test","Captain",com.fs.starfarer.api.characters.FullName.Gender.ANY);
        var commander=api(com.fs.starfarer.api.characters.PersonAPI.class,(m,a)->m.equals("getName")?name:null);
        var player=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getFleetData"->data;case "getCargo"->cargo;case "getFaction"->faction;case "getCommander"->commander;case "getName"->"Player fleet";default->null;});
        var enemy=api(CampaignFleetAPI.class,(m,a)->switch(m){case "getFleetData"->data;case "getCargo"->cargo;case "getFaction"->faction;case "getCommander"->commander;case "getName"->"Enemy fleet";default->null;});
        Global.setSector(api(SectorAPI.class,(m,a)->switch(m){case "getPlayerFleet"->player;case "getCampaignUI"->s.ui;case "getPersistentData"->s.room.saved;default->null;}));
        int[] effects={0},reputation={0};var context=new FleetEncounterContext(){
            public boolean adjustPlayerReputation(InteractionDialogAPI dialog,String text,boolean allies,boolean enemies){reputation[0]++;return false;}
            public boolean isBattleOver(){return true;}public boolean hasWinnerAndLoser(){return true;}
            public void setTextPanelForXPGain(TextPanelAPI text){}public void applyAfterBattleEffectsIfThereWasABattle(){effects[0]++;}
        };context.setBattle(s.battle);
        var config=new FleetInteractionDialogPluginImpl.FIDConfig();config.printXPToDialog=false;config.dismissOnLeave=true;
        var nativeMenu=new FleetInteractionDialogPluginImpl(config);set(nativeMenu,"context",context);set(nativeMenu,"dialog",s.page.dialog);set(nativeMenu,"options",s.page.panel);set(nativeMenu,"textPanel",s.page.text);set(nativeMenu,"playerFleet",player);set(nativeMenu,"otherFleet",enemy);set(nativeMenu,"creditsLooted","0");set(nativeMenu,"cleanedUp",true);
        var wrapper=CoopFleetInteractionCampaignPlugin.wrap(s.bridge,nativeMenu);s.page.plugin.set(wrapper);s.page.lookupConfirmation=true;s.page.show(OptionId.LEAVE);
        wrapper.attachExisting(s.page.dialog);s.bridge.refreshEncounterContinuation(s.page.dialog);s.page.waiting();assertEquals(0,s.offers(),"identical prebattle LEAVE is not a terminal decision");
        s.returned();s.bridge.refreshEncounterContinuation(s.page.dialog);s.page.waiting();var offer=s.offer();
        assertEquals(List.of("CONTINUE_LEAVE"),CoopCombatEngineReplica.unpack(CoopMessages.payload(offer).requiredString("choices")));
        var select=s.select(OptionId.CONTINUE_LEAVE);s.bridge.handle(select);assertEquals(1,reputation[0],"mapped choice must execute actual LEAVE, not CONTINUE_LEAVE");assertEquals(1,effects[0]);assertEquals(1,s.page.dismissed);s.bridge.handle(select);assertEquals(1,effects[0]);assertEquals(1,reputation[0]);
    }}
}
