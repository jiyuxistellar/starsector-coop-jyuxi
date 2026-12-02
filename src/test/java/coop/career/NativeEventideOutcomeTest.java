package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.missions.SwordOfEventide;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddStoryPoints;
import com.fs.starfarer.api.util.Misc.Token;
import com.fs.starfarer.api.util.Misc.TokenType;
import coop.career.fixtures.CareerEngineFixture;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.awt.Color;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.*;

class NativeEventideOutcomeTest {
    private FactoryAPI factory;
    private SettingsAPI settings;
    private SectorAPI sector;
    private Fixture f;

    @BeforeEach void bind() {
        factory=Global.getFactory();settings=Global.getSettings();sector=Global.getSector();
        Global.setFactory(CareerEngineFixture.factory());
        Global.setSettings(proxy(SettingsAPI.class,(m,a)->m.equals("getColor")?Color.WHITE:null));
        f=new Fixture();
        Global.setSector(f.sector);
        f.mission=new Mission();
        var role=new SwordOfEventide.ImportanceData();
        role.market=f.market;role.memory=f.marketMemory;role.flag=NativeEventideInvitation.INVITATION;
        f.mission.getData(SwordOfEventide.Stage.GO_TO_EVENTIDE).important.add(role);
        f.marketMemory.set(NativeEventideInvitation.INVITATION,true);
        f.global.set(NativeEventideInvitation.REF,f.mission);
        f.save.put(NativeCareerMissions.REFERENCES,new LinkedHashMap<>(Map.of("scene",f.mission)));
    }

    @AfterEach void restore() {
        Global.setSector(sector);Global.setFactory(factory);Global.setSettings(settings);
    }

    @Test void nativeVictoryAndItsOneStoryPointAreRecordedAcrossStockConversationClosure() {
        f.nativeDuelResult(true);
        var receipt=f.receipts();
        assertTrue(receipt.prepare("scene",f.mission,"host",f.dialog,f.option));
        assertEquals(8,f.points);
        f.stockFinal(true);
        receipt.onStockMarketReturn(f.dialog);
        assertEquals("原生决斗胜利，原生剧情点已到账 +1",receipt.note("scene"));
        assertEquals(9,f.points);
        var restored=f.receipts();
        restored.reconcile("scene",f.mission);
        restored.onStockMarketReturn(f.dialog);
        assertEquals(receipt.note("scene"),restored.note("scene"));
        assertEquals(9,f.points);
    }

    @Test void actualNativeLossAndItsStockPointAreTiedToTheSameLocalOwner() {
        f.nativeDuelResult(false);
        var receipt=f.receipts();
        for(var other:List.of("A","B","C"))assertFalse(receipt.prepare("scene",f.mission,other,f.dialog,f.option));
        f.player.set("$soe_wonDuel",true);
        assertFalse(receipt.prepare("scene",f.mission,"host",f.dialog,f.option));
        f.player.unset("$soe_wonDuel");
        assertFalse(receipt.prepare("scene",f.mission,"host",f.dialog,"soe_fightWinPrevail"));
        assertTrue(receipt.prepare("scene",f.mission,"host",f.dialog,f.option));
        f.stockFinal(true);
        receipt.onStockMarketReturn(f.dialog);
        assertEquals("原生决斗落败，原生剧情点已到账 +1",receipt.note("scene"));
        assertEquals(9,f.points);
    }

    @Test void fullReloadConfirmsResultButNeverInfersTheRewardFromAnUnrelatedLaterBalance() {
        f.nativeDuelResult(true);
        var first=f.receipts();
        assertTrue(first.prepare("scene",f.mission,"host",f.dialog,f.option));
        f.stockFinal(false);
        f.points++; // another source later produced the same balance as the original award
        var restored=f.receipts();
        restored.onStockMarketReturn(f.dialog);
        restored.reconcile("scene",f.mission);
        assertEquals("原生决斗胜利，剧情点待核对",restored.note("scene"));
        assertEquals(9,f.points);
    }

    @Test void nativeStageWithoutTypedSuccessCannotConsumeThePendingReceipt() {
        f.nativeDuelResult(true);
        var first=f.receipts();
        assertTrue(first.prepare("scene",f.mission,"host",f.dialog,f.option));
        f.points++;
        first.onStockMarketReturn(f.dialog);
        assertTrue(first.pending("scene"));
        var replacement=new Mission();
        replacement.setCurrentStage(SwordOfEventide.Stage.COMPLETED,null,null);
        first.reconcile("scene",replacement);
        assertTrue(first.pending("scene"));
    }

    private static final class Fixture {
        final Map<String,Object> save=new HashMap<>();
        final MemoryAPI global=ApiProxies.memory(new HashMap<>()),player=ApiProxies.memory(new HashMap<>());
        final MemoryAPI marketMemory=ApiProxies.memory(new HashMap<>()),personMemory=ApiProxies.memory(new HashMap<>());
        final Map<String,MemoryAPI> memories=new HashMap<>(Map.of(MemKeys.LOCAL,personMemory,MemKeys.PLAYER,player));
        Mission mission;
        int points=8;
        String option;
        final MarketAPI market=proxy(MarketAPI.class,(m,a)->switch(m){case "isInEconomy" -> true;case "getMemoryWithoutUpdate" -> marketMemory;default -> null;});
        final SectorEntityToken target=proxy(SectorEntityToken.class,(m,a)->m.equals("getMarket")?market:null);
        final InteractionDialogPlugin plugin=(InteractionDialogPlugin)Proxy.newProxyInstance(InteractionDialogPlugin.class.getClassLoader(),
                new Class<?>[]{InteractionDialogPlugin.class,RuleBasedDialog.class},(self,method,args)->method.getName().equals("getMemoryMap")?memories:ProxyDefaults.defaultValue(method.getReturnType()));
        final OptionPanelAPI panel=proxy(OptionPanelAPI.class,(m,a)->m.equals("hasOption")?a[0].equals(option):null);
        final InteractionDialogAPI dialog=proxy(InteractionDialogAPI.class,(m,a)->switch(m){case "getInteractionTarget" -> target;case "getPlugin" -> plugin;case "getOptionPanel" -> panel;default -> null;});
        final CampaignUIAPI ui=proxy(CampaignUIAPI.class,(m,a)->m.equals("getCurrentInteractionDialog")?dialog:null);
        final EconomyAPI economy=proxy(EconomyAPI.class,(m,a)->m.equals("getMarket")&&"eventide".equals(a[0])?market:null);
        final CharacterDataAPI character=proxy(CharacterDataAPI.class,(m,a)->m.equals("getMemory")?player:null);
        final IntelManagerAPI intel=proxy(IntelManagerAPI.class,(m,a)->m.equals("getIntel")?List.of():null);
        final MutableCharacterStatsAPI stats=proxy(MutableCharacterStatsAPI.class,(m,a)->switch(m){
            case "getStoryPoints" -> points;
            case "addStoryPoints" -> {points+=(Integer)a[0];yield null;}
            default -> null;
        });
        final SectorAPI sector=proxy(SectorAPI.class,(m,a)->switch(m){
            case "getPersistentData" -> save;case "getMemoryWithoutUpdate" -> global;case "getEconomy" -> economy;
            case "getCampaignUI" -> ui;case "getIntelManager" -> intel;case "getPlayerStats" -> stats;case "getCharacterData" -> character;
            default -> null;
        });

        NativeEventideOutcome receipts(){return new NativeEventideOutcome(sector,"host");}
        void nativeDuelResult(boolean won){
            option=won?"soe_fightWinPrevail":"soe_fightLoseLeave";
            player.set(won?"$soe_wonDuel":"$soe_lostDuel",true);
            personMemory.set("$option",option);
            mission.callEvent(won?"soeFightWin":"soeFightLose",dialog,List.of(new Token("postDuel",TokenType.LITERAL)),memories);
        }
        void stockFinal(boolean award){
            memories.put(MemKeys.LOCAL,marketMemory);
            if(award)new AddStoryPoints().execute(option,dialog,List.of(new Token("1",TokenType.LITERAL)),memories);
            global.set(NativeEventideInvitation.COMPLETE,true);
            mission.callEvent(option,dialog,List.of(new Token("updateStage",TokenType.LITERAL)),memories);
        }
    }

    private static final class Mission extends SwordOfEventide {
        Mission(){
            currentStage=Stage.GO_TO_EVENTIDE;addSuccessStages(Stage.COMPLETED);
            setStageOnGlobalFlag(Stage.COMPLETED,NativeEventideInvitation.COMPLETE);
            setRepFactionChangesNone();setRepPersonChangesNone();
        }
    }

    private static <T> T proxy(Class<T> type,BiFunction<String,Object[],Object> handler){
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(self,method,args)->{
            Object result=handler.apply(method.getName(),args);
            return result!=null?result:ProxyDefaults.defaultValue(method.getReturnType());
        }));
    }
}
