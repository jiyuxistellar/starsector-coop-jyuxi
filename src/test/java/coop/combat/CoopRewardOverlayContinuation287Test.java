package coop.combat;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.*;
import coop.net.*;
import coop.rewards.CoopSharedRewardService;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import static coop.combat.CoopCombatEngineReplicaTest.api;
import static coop.combat.CoopDelegatedBattleCoordinatorTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Finite real service/wrapper/continuation composition; no graphical game or stress workload. */
class CoopRewardOverlayContinuation287Test {
    record SavedOption(Object data,boolean enabled) {}
    static final class Menu implements InteractionDialogPlugin {
        final Object context;final Page page;final Map<Object,Integer> calls=new HashMap<>();
        Menu(Page page,Object context){this.page=page;this.context=context;}
        public void optionSelected(String text,Object data){
            calls.merge(data,1,Integer::sum);
            if(data==OptionId.CONTINUE_LOOT){page.choices.clear();page.choices.put(OptionId.CONTINUE_LEAVE,true);}
            if(data==OptionId.CONTINUE_LEAVE)page.dismissed++;
            if(data==OptionId.REINIT_CONTINUE){page.choices.clear();page.choices.put(OptionId.LEAVE,true);page.choices.put("nex-native",true);}
        }
        int calls(Object data){return calls.getOrDefault(data,0);}
        public void init(InteractionDialogAPI dialog){}public void advance(float amount){}
        public void optionMousedOver(String text,Object data){}public void backFromEngagement(EngagementResultAPI result){}
        public Object getContext(){return context;}public Map<String,MemoryAPI> getMemoryMap(){return Map.of();}
    }
    static final class Page {
        final Map<Object,Boolean> choices=new LinkedHashMap<>();
        final AtomicReference<InteractionDialogPlugin> plugin=new AtomicReference<>();int dismissed;
        final TextPanelAPI text=api(TextPanelAPI.class,(m,a)->null);
        final OptionPanelAPI panel=api(OptionPanelAPI.class,(m,a)->switch(m){
            case "hasOption"->choices.containsKey(a[0]);
            case "getSavedOptionList"->choices.entrySet().stream().map(e->new SavedOption(e.getKey(),e.getValue())).toList();
            case "clearOptions"->{choices.clear();yield null;}
            case "addOption"->{choices.put(a[1],true);yield null;}
            case "setEnabled"->{choices.put(a[0],(boolean)a[1]);yield null;}
            case "restoreSavedOptions"->{for(Object row:(List<?>)a[0]){var saved=(SavedOption)row;choices.put(saved.data(),saved.enabled());}yield null;}
            default->null;
        });
        final InteractionDialogAPI dialog=api(InteractionDialogAPI.class,(m,a)->switch(m){
            case "getPlugin"->plugin.get();case "setPlugin"->{plugin.set((InteractionDialogPlugin)a[0]);yield null;}
            case "getOptionPanel"->panel;case "getTextPanel"->text;case "dismiss"->{dismissed++;yield null;}default->null;
        });
        Object token(String key){return choices.keySet().stream().filter(o->key.equals(o.toString())).findFirst().orElseThrow();}
        boolean hasRewardTokens(){return choices.keySet().stream().anyMatch(CoopRewardUiGuard.ProtectedRewardOption.class::isInstance);}
    }
    static final class Scene implements AutoCloseable {
        final SettingsAPI oldSettings=Global.getSettings();final Rig room;
        final CoopSharedRewardService rewards;
        final Page host=new Page();final CoopEncounterContinuation continuation;
        final List<End> players;final Menu nativeMenu;final CoopFleetInteractionDialogWrapper wrapper;
        final AtomicReference<InteractionDialogAPI> current=new AtomicReference<>(host.dialog);
        final CampaignUIAPI campaign=api(CampaignUIAPI.class,(m,a)->switch(m){case "getCurrentInteractionDialog"->current.get();case "isShowingDialog"->current.get()!=null;default->null;});
        final SectorAPI sector;
        int cargoCallback;String pool;
        Scene(int count,boolean remoteInitiator){
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            room=new Rig(count);
            players=List.of(room.h,room.a,room.b);
            rewards=new CoopSharedRewardService(room.h.net,room.h.session);
            continuation=new CoopEncounterContinuation(room.h.net,room.h.session);
            sector=api(SectorAPI.class,(m,a)->m.equals("getPersistentData")?room.saved:m.equals("getCampaignUI")?campaign:null);
            var battle=api(BattleAPI.class,(m,a)->null);
            var context=api(FleetEncounterContextPlugin.class,(m,a)->m.equals("getBattle")?battle:null);
            nativeMenu=new Menu(host,context);
            wrapper=new CoopFleetInteractionDialogWrapper(nativeMenu,new CoopFleetInteractionDialogWrapper.EngageOptionListener(){
                public boolean onEngage(InteractionDialogAPI d,String text,Object option,String type){return false;}
                public boolean blockPostBattleOption(InteractionDialogAPI d,Object option){return continuation.blocks(d);}
            });
            wrapper.attachExisting(host.dialog);host.plugin.set(wrapper);host.choices.put(OptionId.CONTINUE_LOOT,true);Global.setSector(sector);
            if(remoteInitiator){assertTrue(continuation.offerCopy(host.dialog,room.a.id()));assertEquals(false,host.choices.get("coop.awaitInitiator"));}
            var stacks=new ArrayList<CargoStackAPI>();stacks.add(api(CargoStackAPI.class,(m,a)->switch(m){case "getSize"->20f;case "getType"->CargoAPI.CargoItemType.RESOURCES;case "getData","getDisplayName"->"supplies";default->null;}));
            var credits=new MutableValue(0);
            var cargo=api(CargoAPI.class,(m,a)->switch(m){case "getStacksCopy"->new ArrayList<>(stacks);case "getCredits"->credits;case "clear"->{stacks.clear();yield null;}default->null;});
            var ids=new LinkedHashSet<String>();players.forEach(e->ids.add(e.id()));
            rewards.captureCargo(cargo,()->cargoCallback++,ids);assertTrue(stacks.isEmpty());
            @SuppressWarnings("unchecked") var pools=(Map<String,String>)room.saved.get("coop.sharedRewardPools.v1");pool=pools.keySet().iterator().next();
        }
        void guestsFinished()throws Exception{for(var guest:players.subList(1,players.size())){
            var body=new org.json.JSONObject(Map.of("action","CLAIM","id",pool,"items",List.of()));
            rewards.handle(new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,room.h.session.sessionId(),1,1,new org.json.JSONObject().put("body",body.toString()).toString(),guest.id()));
        }}
        InteractionDialogPlugin open(){rewards.tick();assertNotSame(wrapper,host.plugin.get());assertTrue(host.hasRewardTokens());return host.plugin.get();}
        void assertWaiting(){assertSame(wrapper,host.plugin.get());assertEquals(Map.of("coop.awaitInitiator",false),host.choices,"closed reward buttons must be replaced by the held native waiting menu");assertFalse(host.hasRewardTokens());assertTrue(continuation.blocks(host.dialog));assertEquals(0,nativeMenu.calls(OptionId.REINIT_CONTINUE),"held decision still blocks native repaint");}
        public void close(){room.close();Global.setSettings(oldSettings);}
    }
    @TestFactory Stream<DynamicTest> closingRewardsRestoresHeldDecisionBeforeAndAfterOtherPlayersClaim(){
        record Case(int count,boolean finished,String close){}
        return Stream.of(new Case(3,false,"later"),new Case(3,true,"submit"),new Case(3,false,"submit"),new Case(3,true,"abandon")).map(c->DynamicTest.dynamicTest(c.toString(),()->{
            try(var s=new Scene(c.count(),true)){
                if(c.finished())s.guestsFinished();
                var pool=s.open();Object oldToken=s.host.token(c.close());pool.optionSelected(c.close(),oldToken);
                if(s.host.plugin.get()==pool)pool.optionSelected("暂时关闭",s.host.token("later"));
                s.assertWaiting();
                s.wrapper.optionSelected("主机不能代选",OptionId.CONTINUE_LOOT);assertEquals(0,s.nativeMenu.calls(OptionId.CONTINUE_LOOT));
                s.wrapper.optionSelected("迟到的奖励按钮",oldToken);pool.optionSelected("迟到的关闭",oldToken);pool.advance(1);s.assertWaiting();
                selectOnGuestAndDeliver(s,OptionId.CONTINUE_LOOT);assertEquals(1,s.nativeMenu.calls(OptionId.CONTINUE_LOOT));assertFalse(s.continuation.blocks(s.host.dialog));
                assertTrue(s.continuation.offerCopy(s.host.dialog,s.room.a.id()));selectOnGuestAndDeliver(s,OptionId.CONTINUE_LEAVE);
                assertEquals(1,s.nativeMenu.calls(OptionId.CONTINUE_LEAVE));assertEquals(1,s.host.dismissed);assertEquals(1,s.cargoCallback,"native cargo capture is never replayed by UI restoration");
            }
        }));
    }
    static void selectOnGuestAndDeliver(Scene s,OptionId choice){
        var offer=s.room.h.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&CoopMessages.payload(m).requiredString("action").equals("OFFER")).reduce((a,b)->b).orElseThrow();
        var guest=new CoopEncounterContinuation(s.room.a.net,s.room.a.session);guest.handle(offer);var page=new Page();
        var campaign=api(CampaignUIAPI.class,(m,a)->switch(m){case "showInteractionDialog"->{page.plugin.set((InteractionDialogPlugin)a[0]);page.plugin.get().init(page.dialog);yield true;}case "getCurrentInteractionDialog"->page.plugin.get()==null?null:page.dialog;default->null;});
        guest.tick(api(SectorAPI.class,(m,a)->m.equals("getCampaignUI")?campaign:null));assertNotNull(page.plugin.get());
        int before=s.nativeMenu.calls(choice);page.plugin.get().optionSelected("发起者选择",choice);
        var select=s.room.a.net.wire.stream().map(Wire::m).filter(m->m.type()==CoopMessages.Type.ENCOUNTER_CONTINUATION&&CoopMessages.payload(m).requiredString("action").equals("SELECT")).reduce((a,b)->b).orElseThrow();
        var foreign=new CoopMessages.Message(select.type(),select.sessionId(),select.seq(),select.sentAtMillis(),select.payloadJson(),s.room.b.id());
        s.continuation.handle(foreign);assertEquals(before,s.nativeMenu.calls(choice),"another player cannot use the initiator token");
        s.continuation.handle(select);assertEquals(before+1,s.nativeMenu.calls(choice));s.continuation.handle(select);assertEquals(before+1,s.nativeMenu.calls(choice),"duplicate SELECT is sealed");
    }
    @Test void localNativeAndNexMenuStillRepaintsAndAcceptsItsOwnChoices(){try(var s=new Scene(3,false)){
        var pool=s.open();Object oldToken=s.host.token("later");pool.optionSelected("稍后",oldToken);
        assertSame(s.wrapper,s.host.plugin.get());assertEquals(1,s.nativeMenu.calls(OptionId.REINIT_CONTINUE));assertFalse(s.host.hasRewardTokens());
        assertTrue(s.host.choices.containsKey(OptionId.LEAVE));assertTrue(s.host.choices.containsKey("nex-native"));
        s.wrapper.optionSelected("离开",OptionId.LEAVE);s.wrapper.optionSelected("原生Nex选项","nex-native");
        assertEquals(1,s.nativeMenu.calls(OptionId.LEAVE));assertEquals(1,s.nativeMenu.calls("nex-native"));
        s.wrapper.optionSelected("迟到按钮",oldToken);pool.optionSelected("迟到关闭",oldToken);assertEquals(1,s.nativeMenu.calls(OptionId.REINIT_CONTINUE));assertEquals(1,s.cargoCallback);
    }}
    @Test void cn08WaitingLootMayResumeButAnUnownedWaitCannotBeCovered(){
        try(var s=new Scene(3,true)){
            var pool=s.open();
            for(int frame=0;frame<4;frame++)s.continuation.tick(s.sector);
            assertSame(pool,s.host.plugin.get());
            assertEquals(0,s.nativeMenu.calls(OptionId.CONTINUE_LOOT));
            pool.optionSelected("以后",s.host.token("later"));s.assertWaiting();
            selectOnGuestAndDeliver(s,OptionId.CONTINUE_LOOT);
            assertEquals(1,s.nativeMenu.calls(OptionId.CONTINUE_LOOT));
        }
        try(var s=new Scene(3,true)){
            s.continuation.clear();
            s.host.choices.clear();s.host.choices.put("coop.awaitInitiator",false);
            s.rewards.tick();
            assertSame(s.wrapper,s.host.plugin.get());assertFalse(s.host.hasRewardTokens());
        }
        try(var s=new Scene(3,true)){
            s.host.choices.put(OptionId.PURSUE,true);
            s.rewards.tick();
            assertSame(s.wrapper,s.host.plugin.get());assertFalse(s.host.hasRewardTokens());
        }
    }
    @Test void displacedOverlayCannotRestoreItsSavedMenuOverANewPluginOrDialog(){
        for(boolean differentDialog:List.of(false,true))try(var s=new Scene(3,true)){
            var pool=s.open();Object later=s.host.token("later");var replacement=new Page();var owner=new Menu(replacement,null);replacement.plugin.set(owner);replacement.choices.put("new-page",true);
            if(differentDialog)s.current.set(replacement.dialog);else{s.host.plugin.set(owner);s.host.choices.clear();s.host.choices.put("new-page",true);}
            pool.optionSelected("晚到的关闭",later);pool.advance(1);
            if(differentDialog){assertSame(replacement.dialog,s.current.get());assertEquals(Map.of("new-page",true),replacement.choices);}
            else{assertSame(owner,s.host.plugin.get());assertEquals(Map.of("new-page",true),s.host.choices);}
            assertEquals(0,s.nativeMenu.calls(OptionId.REINIT_CONTINUE));assertEquals(1,s.cargoCallback);
        }
    }
}
