package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.MutableValue;
import coop.net.*;
import coop.rewards.CoopSharedRewardService;
import java.util.*;
import org.json.JSONObject;
import org.junit.jupiter.api.*;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static coop.combat.CoopInvitationLifecycle293Test.*;
import static org.junit.jupiter.api.Assertions.*;

/** Twenty ordered invitation successes: 2/6/12 directions in actual trimmed 2/3/4-seat rooms.
 * Real source request/OFFER, actual Join callbacks, production coordination, native-ready public
 * model boundaries, real return/settlement permission and cargo CLAIM/STATE/APPLIED composition.
 * Native scene creation, original fleets/cargo and engine readiness are API inputs; no renderer,
 * native combat integration or whole random rules engine is constructed. G->H explicitly starts
 * its host admission at the accepted-support boundary, not an asserted original host Join UI.
 */
class CoopOrderedPairFlow297Test {
    final CoopD11CSStationInitialTest settings=new CoopD11CSStationInitialTest();
    @BeforeEach void setup(){settings.setup();}
    @AfterEach void restore(){settings.reset();}

    // Read the actual fixture inventory, including split item keys. A write
    // callback alone cannot prove a native transfer.
    static ArrayList<CargoStackAPI> resourceStacks(Map<String,Float> stock){
        var out=new ArrayList<CargoStackAPI>();
        stock.forEach((key,amount)->out.add(api(CargoStackAPI.class,(method,args)->switch(method){
            case "getType" -> CargoAPI.CargoItemType.RESOURCES;
            case "getSize" -> amount;
            case "getData","getDisplayName" -> key;
            default -> null;
        })));
        return out;
    }
    static final class Assets {
        boolean hiddenStock;
        final End end;final Map<String,Object> saved;final Map<String,Float> cargo=new LinkedHashMap<>();
        final SectorAPI sector;final MutableValue credits=new MutableValue(0);
        CoopSharedRewardService rewards;InteractionDialogAPI current;CoopBattleJoinDialog prompt;
        CoopDelegatedBattleCoordinator.Binding binding;final List<CoopMessages.Message> controls=new ArrayList<>();
        Assets(End end,Map<String,Object> saved){
            this.end=end;this.saved=saved;
            var stock=api(CargoAPI.class,(m,a)->switch(m){
                case "getCredits"->credits;case "getStacksCopy"->hiddenStock?new ArrayList<>():resourceStacks(cargo);
                case "addItems"->{assertEquals(CargoAPI.CargoItemType.RESOURCES,a[0]);cargo.merge((String)a[1],((Number)a[2]).floatValue(),Float::sum);yield null;}default->null;
            });
            var fd=api(FleetDataAPI.class,(m,a)->switch(m){case "getMembersListCopy"->List.of();case "getSnapshot"->new ArrayList<>();default->null;});
            var player=api(CampaignFleetAPI.class,(m,a)->m.equals("getCargo")?stock:m.equals("getFleetData")?fd:null);
            var ui=api(CampaignUIAPI.class,(m,a)->switch(m){
                case "isShowingDialog"->current!=null;case "getCurrentInteractionDialog"->current;
                case "showInteractionDialog"->{
                    var shown=assertInstanceOf(InteractionDialogPlugin.class,a[0]);
                    if(shown instanceof CoopBattleJoinDialog join)prompt=join;
                    else assertInstanceOf(coop.compat.CoopRewardUiGuard.ProtectedRewardDialog.class,shown);
                    var panel=api(OptionPanelAPI.class,(n,b)->null);var text=api(TextPanelAPI.class,(n,b)->null);
                    current=api(InteractionDialogAPI.class,(n,b)->switch(n){case "getPlugin"->shown;case "getOptionPanel"->panel;case "getTextPanel"->text;case "dismiss"->{current=null;yield null;}default->null;});
                    shown.init(current);yield true;
                }default->null;
            });
            var site=CoopFreshPursuitInvitation297Test.Host.independentTarget();
            sector=api(SectorAPI.class,(m,a)->switch(m){case "getAllLocations"->List.of(site);case "getPersistentData"->saved;case "getPlayerFleet"->player;case "getCampaignUI"->ui;default->null;});
            rewards=new CoopSharedRewardService(end.net,end.session);
        }
        void use(){Global.setSector(sector);}
        void installCoordinator(Rig room){
            // Real coordinator with native activation/control API boundaries; authorization and
            // settlement remain on the production host Bridge's real reward service.
            end.co=new CoopDelegatedBattleCoordinator(end.net,end.session,room.now::get,new CoopDelegatedBattleCoordinator.Hooks(){
                public boolean busy(){return false;}
                public String authorize(String target,String producer,Set<String> players,String battle){throw new AssertionError("a guest cannot authorize a room");}
                public void solo(String target,String player,long request){throw new AssertionError("this is a two-player accepted battle");}
                public void activate(CoopDelegatedBattleCoordinator.Binding next){binding=next;}
                public void control(CoopMessages.Message message){controls.add(message);}
                public void settled(String permit){}
                public void fault(String reason){throw new AssertionError(reason);}
            });
        }
    }

    static final class Flow implements AutoCloseable {
        final Rig room=new Rig();final CoopFreshPursuitInvitation297Test.Host host;
        final CoopFreshPursuitInvitation297Test.Stage stage;final List<End> all;
        final Map<End,Assets> assets=new IdentityHashMap<>();final List<CoopInvitationConsent294Test.Screen> screens=new ArrayList<>();
        final Map<End,List<CoopMessages.Message>> states=new IdentityHashMap<>();
        Flow(int count){
            host=new CoopFreshPursuitInvitation297Test.Host(room,count);all=host.all;stage=host.stage("npc");stage.page.show(OptionId.ENGAGE,OptionId.LEAVE);
            for(End end:all)assets.put(end,new Assets(end,end==room.h?room.saved:new LinkedHashMap<>()));
            setRewardService();
        }
        void setRewardService(){try{set(host.bridge,"rewards",assets.get(room.h).rewards);}catch(Exception ex){throw new AssertionError(ex);}}
        CoopInvitationConsent294Test.Screen sourceRequest(End source) throws Exception {
            var screen=new CoopInvitationConsent294Test.Screen(source,room,true);screens.add(screen);screen.show();
            screen.nativeView.wrapper.optionSelected("原发起者接敌",OptionId.ENGAGE);
            var requests=source.net.wire.stream().filter(w->w.m().type()==CoopMessages.Type.BATTLE_INVITE_REQUEST).toList();
            assertEquals(1,requests.size());var actual=requests.get(0).m();assertEquals(source.id(),actual.senderId());
            assertEquals("npc",CoopMessages.payload(actual).requiredString("fleetId"));
            if(delegatedOrigin)assets.get(room.h).use();else host.use();host.bridge.handle(actual);assertEquals(source.id(),get(host.bridge,"requestedHostInvitePlayerId"));
            return screen;
        }
        void routeHostCoordinatorTraffic() throws Exception {
            var rows=new ArrayList<>(room.h.net.wire);room.h.net.wire.clear();
            for(var wire:rows){
                var destinations=all.subList(1,all.size()).stream().filter(e->wire.to().equals(e.id())||wire.to().isEmpty()&&all.size()==2).toList();
                assertEquals(1,destinations.size(),"host implicit transport only has one destination in a two-player room");
                End end=destinations.get(0);var world=assets.get(end);world.use();
                if(wire.m().type()==CoopMessages.Type.DELEGATED_BATTLE)end.co.handle(wire.m());
                else if(wire.m().type()==CoopMessages.Type.REWARD_POOL)deliverState(world,wire.m());
            }
        }
        void deliverState(Assets world,CoopMessages.Message message) throws Exception {
            world.use();world.rewards.handle(message);
            if(new JSONObject(CoopMessages.payload(message).requiredString("body")).getString("action").equals("STATE")){
                states.computeIfAbsent(world.end,k->new ArrayList<>()).add(message);
                world.rewards.handle(message); // Every real unresolved/resolved STATE can be duplicated.
            }
        }
        void routeGuestTraffic() throws Exception {
            for(End end:all.subList(1,all.size())){
                var rows=new ArrayList<>(end.net.wire);end.net.wire.clear();
                for(var wire:rows){assets.get(room.h).use();
                    if(wire.m().type()==CoopMessages.Type.REWARD_POOL){
                        host.bridge.handle(wire.m());
                        if(new JSONObject(CoopMessages.payload(wire.m()).requiredString("body")).getString("action").equals("CLAIM")){
                            assets.get(room.h).use();host.bridge.handle(wire.m()); // Replay the same actual guest intent, never fabricate a claim.
                        }
                    }else if(wire.m().type()==CoopMessages.Type.DELEGATED_BATTLE)host.bridge.handle(wire.m());
                }
            }
        }
        void rewardsRoundTrip() throws Exception {for(int i=0;i<6;i++){routeGuestTraffic();routeHostCoordinatorTraffic();}}
        void hostAction(String battle,End actor,CoopMessages.BattleTransitionAction action){
            assets.get(room.h).use();room.action(battle,actor,action);
        }
        boolean hostRelay(CoopMessages.Message message){assets.get(room.h).use();return room.h.co.relayControl(message);}

        void standard(End source,End receiver) throws Exception {
            assertTrue(source==room.h||receiver==room.h);End guest=source==room.h?receiver:source;
            CoopInvitationConsent294Test.Screen origin=source==room.h?null:sourceRequest(source);
            host.use();
            if(source!=room.h){
                // Exact accepted-support API boundary already used by 292/293 native-entry
                // fixtures. The real original source request above is retained and checked.
                set(host.bridge,"requestedHostFleetId","");set(host.bridge,"hostInvitePromptVisible",false);
                set(host.bridge,"initialInitiatorTarget","npc");set(host.bridge,"pendingEncounterInitiator",source.id());
                set(host.bridge,"acceptedHostEntryDialog",stage.dialog);set(host.bridge,"acceptedHostEntryTarget","npc");
                set(host.bridge,"acceptedHostEntryOwner",source.id());set(host.bridge,"acceptedHostEntryDeadline",Long.MAX_VALUE);
                host.bridge.refreshEncounterContinuation(stage.dialog);
            }else stage.wrapper.optionSelected("主机发起交战",OptionId.ENGAGE);
            var model=host.model();assertNotNull(model);assertEquals(CoopBattleTransition.Phase.OFFERED,model.phase());
            assertTrue(stage.menu.selected.isEmpty());
            for(End end:all.subList(1,all.size())){
                var screen=end==source?origin:new CoopInvitationConsent294Test.Screen(end,room,false);
                if(screen!=origin)screens.add(screen);screen.show();screen.bridge.handle(host.offered(end));
                if(end==source){
                    assertEquals(1,CoopInvitationConsent294Test.actions(end,CoopMessages.BattleTransitionAction.ACCEPT),"source's actual unexpired request is its explicit Join");
                }else{
                    CoopInvitationConsent294Test.waiting(screen,end);var prompt=screen.prompt();
                    prompt.optionSelected("明确参战决定",end==guest?CoopBattleJoinDialog.JOIN:CoopBattleJoinDialog.DECLINE);
                    prompt.optionSelected("重复点击不得改变决定",CoopBattleJoinDialog.JOIN);
                }
                host.forward(end);
            }
            assertEquals(Set.of(guest.id()),model.participantPlayerIds());assertEquals(source.id(),get(host.bridge,"sharedEncounterInitiator"));
            if(source!=room.h){
                assertEquals(CoopBattleTransition.Phase.ACCEPTED,model.phase());
                var offer=CoopStationAcceptedEntry290Test.continuationOffer(room,source);
                String token=CoopMessages.payload(offer).requiredString("token");
                origin.show();origin.bridge.handle(offer);origin.nativeView.wrapper.advance(.016f);
                origin.nativeView.wrapper.optionSelected("原发起者继续进入战场","coop.initialEngage:"+token);
                var selection=source.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.ENCOUNTER_CONTINUATION
                        &&CoopMessages.payload(m).requiredString("action").equals("SELECT")).reduce((a,b)->b).orElseThrow();
                host.use();host.bridge.handle(selection);
            }
            assertEquals(CoopBattleTransition.Phase.STARTING,model.phase());host.use();stage.wrapper.advance(.016f);
            assertEquals(List.of(OptionId.ENGAGE),stage.menu.selected);
            // Native scene readiness is a public model/API input; no renderer/second engine is fabricated.
            assertTrue(model.apply(CoopBattleTransition.Action.SCENE_READY,guest.id(),"same accepted native scene",room.now.get()));
            assertTrue(model.apply(CoopBattleTransition.Action.COMMIT,room.h.id(),"actual H tactical authority",room.now.get()));
            assertEquals(CoopBattleTransition.Phase.ACTIVE,model.phase());assertEquals(room.h.id(),model.authorityPlayerId());
            var players=Set.of(room.h.id(),guest.id());
            set(host.bridge,"localBattleId",model.battleId());host.use();call(host.bridge,"rememberSharedCampaignBattle",new Class<?>[0]);
            var rewards=assets.get(room.h).rewards;
            // The native reward/asset API boundary uses one exact owner sector/fleet from
            // binding through return and capture. Never bind in Host's UI shell then capture
            // in this asset world: recovery bindings deliberately reject that identity switch.
            assets.get(room.h).use();
            rewards.bindRecoveryEncounter(stage.battle,model.battleId(),players,"",false);assertEquals(players,host.bridge.rewardPlayers(stage.dialog));
            assertTrue(model.apply(CoopBattleTransition.Action.RETURN_BEGIN,room.h.id(),"WIN",room.now.get()));
            assertTrue(model.apply(CoopBattleTransition.Action.RETURN_READY,guest.id(),"native return API boundary",room.now.get()));
            assertTrue(model.apply(CoopBattleTransition.Action.RETURN_COMMIT,room.h.id(),"returned",room.now.get()));
            rewards.finishRecoveryRound(stage.battle);stage.context.set(new CoopFreshPursuitInvitation297Test.ReturnedContext(stage.battle));
            host.bridge.onSharedGuestSettlement(stage.dialog,api(EngagementResultAPI.class,(m,a)->m.equals("didPlayerWin")?true:null));
            assertEquals(CoopBattleTransition.Phase.CLOSED,model.phase());assertEquals(players,host.bridge.rewardPlayers(stage.dialog));
            room.h.net.wire.clear();all.subList(1,all.size()).forEach(e->e.net.wire.clear());
            assets.get(room.h).use();rewards.inNativeEncounter(stage.battle,"",()->rewards.captureCargo(loot(),()->{},players));
            claimAndAssert(players,receiver);
        }

        boolean delegatedOrigin;
        void delegated(End source,End receiver) throws Exception {
            assertTrue(source!=room.h&&receiver!=room.h);delegatedOrigin=true;sourceRequest(source);
            for(End end:all.subList(1,all.size()))assets.get(end).installCoordinator(room);
            // Real host Stay decision produces the actual delegated INVITE messages and real
            // reward permit through production Bridge hooks, never a fabricated OFFER.
            assets.get(room.h).use();call(host.bridge,"declineHostInvitation",new Class<?>[]{boolean.class},true);
            room.h.co=(CoopDelegatedBattleCoordinator)call(host.bridge,"delegation",new Class<?>[0]);
            routeHostCoordinatorTraffic();
            for(End end:all.subList(1,all.size()))if(end!=source){
                var world=assets.get(end);world.use();end.co.tick(world.sector);assertNotNull(world.prompt,"actual coordinator must show the explicit Join page");
                world.prompt.optionSelected("明确参战决定",end==receiver?CoopBattleJoinDialog.JOIN:CoopBattleJoinDialog.DECLINE);
                world.prompt.optionSelected("重复Join不能改变拒绝",CoopBattleJoinDialog.JOIN);
            }
            routeGuestTraffic();routeHostCoordinatorTraffic();
            var binding=assets.get(source).binding;assertNotNull(binding);var players=Set.of(source.id(),receiver.id());
            assertEquals(players,binding.players());assertEquals(source.id(),binding.authority());assertNotNull(assets.get(receiver).binding);
            assets.get(room.h).use();
            assertNull(assets.get(room.h).binding);assertFalse(assets.get(room.h).rewards.permitPlayers(binding.permit()).contains(room.h.id()));
            for(End end:all)if(!players.contains(end.id()))assertNull(assets.get(end).binding);
            String battle=binding.battleId();
            hostAction(battle,receiver,CoopMessages.BattleTransitionAction.ACCEPT);
            hostAction(battle,source,CoopMessages.BattleTransitionAction.START);
            hostAction(battle,receiver,CoopMessages.BattleTransitionAction.SCENE_READY);
            hostAction(battle,source,CoopMessages.BattleTransitionAction.COMMIT);
            assets.get(room.h).use();
            assertTrue(assets.get(room.h).rewards.battleParticipantsSealed(binding.permit()));
            assertTrue(hostRelay(CoopWorldEvidenceTest.witnessed(room,battle,source,CoopMessages.BattleTransitionAction.RETURN_BEGIN,"origin-01")));
            assertTrue(hostRelay(CoopMessages.allyBattleResult(room.h.session.sessionId(),1,room.now.get(),"shared:"+battle+":"+receiver.id(),
                    source.id(),new CoopAllyBattleOutcome(receiver.id(),List.of(),List.of(new CoopAllyBattleOutcome.Survivor("receiver-01",1f,.5f)))).withSenderId(source.id())));
            hostAction(battle,receiver,CoopMessages.BattleTransitionAction.RETURN_READY);
            assertTrue(hostRelay(CoopWorldEvidenceTest.witnessed(room,battle,source,CoopMessages.BattleTransitionAction.RETURN_COMMIT,"origin-01")));
            routeHostCoordinatorTraffic();
            var producer=assets.get(source);producer.use();assertTrue(producer.rewards.ownsRewardPermit(binding.permit()));
            assertEquals(players,producer.rewards.permitPlayers(binding.permit()));
            producer.rewards.inBattle(binding.permit(),()->producer.rewards.captureCargo(loot(),()->{},players));
            routeGuestTraffic();claimAndAssert(players,receiver);
        }

        JSONObject pool() throws Exception {
            var rows=(Map<?,?>)room.saved.get("coop.sharedRewardPools.v1");assertNotNull(rows);assertEquals(1,rows.size());return new JSONObject(rows.values().iterator().next().toString());
        }
        void claimAndAssert(Set<String> players,End winner) throws Exception {
            rewardsRoundTrip();var initial=pool();String id=initial.getString("id");assertEquals(players,CoopRewardMembership295Test.ids(initial.getJSONArray("players")));
            assertFalse(initial.getBoolean("resolved"));
            for(End end:all){var world=assets.get(end);world.use();
                if(players.contains(end.id()))world.rewards.submitChoice(id,end==winner?Set.of("cargo-0"):Set.of());
                else {
                    assertTrue(world.cargo.isEmpty());
                    if(end!=room.h)assertFalse(world.saved.containsKey("coop.sharedRewardPools.v1"));
                    else {
                        // The campaign host brokers/persists a guest-only pool. That is not a
                        // host reward page, entitlement, award, inventory grant or receipt.
                        assertFalse(players.contains(end.id()));
                        assertFalse(((Map<?,?>)world.saved.getOrDefault("coop.sharedRewardReceipts.v1",Map.of())).containsKey(id+":cargo-0"));
                    }
                }
            }
            rewardsRoundTrip();var resolved=pool();assertTrue(resolved.getBoolean("resolved"));
            assertEquals(players,CoopRewardMembership295Test.ids(resolved.getJSONArray("players")));
            assertEquals(winner.id(),resolved.getJSONArray("awards").getJSONObject(0).getString("winner"));
            for(End end:all){var world=assets.get(end);world.use();
                assertEquals(end==winner?Map.of("supplies",5f):Map.of(),world.cargo);
                if(end==winner && world.hiddenStock)
                    assertEquals("APPLYING",((Map<?,?>)world.saved.get("coop.sharedRewardReceipts.v1")).get(id+":cargo-0"));
                else if(end==winner)assertEquals("APPLIED",((Map<?,?>)world.saved.get("coop.sharedRewardReceipts.v1")).get(id+":cargo-0"));
                for(var state:states.getOrDefault(end,List.of())){
                    if(new JSONObject(CoopMessages.payload(state).requiredString("body")).getJSONObject("pool").getBoolean("resolved"))world.rewards.handle(state);
                }
                new CoopSharedRewardService(end.net,end.session).tick();
                if(end==winner)assertEquals(world.hiddenStock?"APPLYING":"APPLIED",
                        ((Map<?,?>)world.saved.get("coop.sharedRewardReceipts.v1")).get(id+":cargo-0"));
                assertEquals(end==winner?Map.of("supplies",5f):Map.of(),world.cargo,"replay/recreated service cannot grant cargo twice");
            }
            assertEquals(5f,assets.values().stream().mapToDouble(a->a.cargo.getOrDefault("supplies",0f)).sum(),.0001);
        }
        @Override public void close(){for(var screen:screens){screen.show();screen.close();}host.use();host.close();room.close();}
    }
    static CargoAPI loot(){
        var rows=new ArrayList<CargoStackAPI>();rows.add(api(CargoStackAPI.class,(m,a)->switch(m){
            case "getSize"->5f;case "getType"->CargoAPI.CargoItemType.RESOURCES;case "getData","getDisplayName"->"supplies";default->null;
        }));var credits=new MutableValue(0);
        return api(CargoAPI.class,(m,a)->switch(m){case "getCredits"->credits;case "getStacksCopy"->new ArrayList<>(rows);case "clear"->{rows.clear();yield null;}default->null;});
    }
    @Test void invisibleStockAfterRealAddHoldsTheReceiptEvenOnReplay() throws Exception {
        try(var flow=new Flow(3)){
            var winner=flow.all.get(1);
            flow.assets.get(winner).hiddenStock=true;
            flow.standard(flow.all.get(0),winner);
        }
    }
    @TestFactory Collection<DynamicTest> everyOrderedPairReachesItsOwnCommittedReturnAndRewardReceipt(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int from=0;from<count;from++)for(int to=0;to<count;to++)if(from!=to){
            int size=count,origin=from,recipient=to;
            tests.add(DynamicTest.dynamicTest(size+"p "+"HABC".charAt(from)+"→"+"HABC".charAt(to)+" accepted to receipt",()->{
                try(var flow=new Flow(size)){
                    End source=flow.all.get(origin),receiver=flow.all.get(recipient);
                    if(origin==0||recipient==0)flow.standard(source,receiver);else flow.delegated(source,receiver);
                }
            }));
        }
        assertEquals(20,tests.size());return tests;
    }
}
