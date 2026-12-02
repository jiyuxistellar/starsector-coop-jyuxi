package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.FleetAssignmentDataAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.util.Misc;
import coop.testing.ApiProxies;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class NativeDiktatVictoryTest {
    private static JSONObject rule(String script) throws Exception {
        return new JSONObject().put("id", NativeDiktatVictory.TRIGGER).put("trigger", NativeDiktatVictory.TRIGGER)
                .put("conditions", "").put("script", script).put("options","");
    }

    @Test void onlyTheLoadedUnconditionalStockWithdrawalCommandsCanBeReplayed() throws Exception {
        var nativeRule = rule("MakeOtherFleetImportant gaPZ false\r\nMakeOtherFleetGoAway true");
        assertTrue(NativeDiktatVictory.stockRule(new JSONArray().put(nativeRule)));
        assertFalse(NativeDiktatVictory.stockRule(new JSONArray().put(nativeRule).put(nativeRule)));
        assertFalse(NativeDiktatVictory.stockRule(new JSONArray().put(rule("MakeOtherFleetGoAway false"))));
        assertFalse(NativeDiktatVictory.stockRule(new JSONArray().put(nativeRule.put("conditions","$custom"))));
    }

    private static NativeDiktatEncounter.Orders journal(Map<String,Object> save, String token) {
        var offer = new NativeDiktatHandoverLedger.Offer(token,"owner","lions","captain","zig",
                NativeDiktatHandoverLedger.Choice.DIRECT);
        return new NativeDiktatEncounter.Orders(save,NativeDiktatHandoverLedger.Escrow.capture(offer,"proof"));
    }

    @Test void nativeWithdrawalWinsOverAnEarlierPursuitOfferAcrossReloadAndClosesOnlyThatEncounter() {
        var save = new HashMap<String,Object>();
        var log = journal(save,"token");
        var first = log.request("enc","round","guest-a");
        var foreign = new NativeDiktatEncounter.Order(1,"enc","round","guest-b",false);
        assertFalse(log.recordMenu(first,NativeDiktatVictory.Menu.WITHDRAW));
        assertTrue(log.armVictory(first));
        assertFalse(log.permitsPursuit(first));
        assertFalse(log.recordMenu(foreign,NativeDiktatVictory.Menu.PURSUE));
        assertTrue(log.recordMenu(first,NativeDiktatVictory.Menu.PURSUE));
        assertTrue(log.permitsPursuit(first));
        assertTrue(log.recordMenu(first,NativeDiktatVictory.Menu.WITHDRAW));
        var reload = journal(new HashMap<>(save),"token");
        assertFalse(reload.recordMenu(first,NativeDiktatVictory.Menu.PURSUE));
        assertFalse(reload.permitsPursuit(first));
        assertFalse(reload.acknowledgeWithdrawal(foreign));
        assertTrue(reload.acknowledgeWithdrawal(first));
        assertTrue(reload.ownerWithdrew(first));
        assertTrue(reload.recordMenu(first,NativeDiktatVictory.Menu.WITHDRAW));
        assertTrue(reload.withdrawn("enc"));
        assertFalse(reload.withdrawn("new-encounter"));
        assertNull(journal(save,"other-transfer").withdrawal());
    }

    private final Map<String,Object> data = new HashMap<>();
    private final com.fs.starfarer.api.campaign.rules.MemoryAPI memory = ApiProxies.memory(data);
    private final Set<Object> choices = new HashSet<>();
    private final SectorEntityToken source = ApiProxies.proxy(SectorEntityToken.class,(name,args)->null);
    private final FleetAssignmentDataAPI assignment = ApiProxies.proxy(FleetAssignmentDataAPI.class,
            (name,args) -> name.equals("getTarget") ? source : null);
    private final CampaignFleetAPI fleet = ApiProxies.proxy(CampaignFleetAPI.class,(name,args)->switch (name) {
        case "getMemoryWithoutUpdate" -> memory;
        case "getCurrentAssignment" -> assignment;
        default -> null;
    });
    private final OptionPanelAPI panel = ApiProxies.proxy(OptionPanelAPI.class,(name,args) ->
            name.equals("hasOption") ? choices.contains(args[0]) : null);
    private final InteractionDialogAPI dialog = ApiProxies.proxy(InteractionDialogAPI.class,(name,args)->switch (name) {
        case "getInteractionTarget" -> fleet;
        case "getOptionPanel" -> panel;
        default -> null;
    });

    @Test void alreadyReturningIsNotAWithdrawalUntilThisNativeRuleRanInThisDialog() {
        Misc.addDefeatTrigger(fleet,NativeDiktatVictory.TRIGGER);
        memory.set(Misc.FLEET_RETURNING_TO_DESPAWN,true);
        assertNull(NativeDiktatVictory.observe(fleet,source,dialog));
        choices.add(OptionId.PURSUE);
        assertEquals(NativeDiktatVictory.Menu.PURSUE,NativeDiktatVictory.observe(fleet,source,dialog));
        choices.clear();
        choices.add(OptionId.CONTINUE_FROM_VICTORY_TRIGGERS);
        assertNull(NativeDiktatVictory.observe(fleet,source,dialog));
        Misc.removeDefeatTrigger(fleet,NativeDiktatVictory.TRIGGER);
        assertNull(NativeDiktatVictory.observe(fleet,null,dialog));
        assertEquals(NativeDiktatVictory.Menu.WITHDRAW,NativeDiktatVictory.observe(fleet,source,dialog));
        choices.clear();
        assertNull(NativeDiktatVictory.observe(fleet,source,dialog));
    }

    @Test void replayAfterSavingBetweenReturnAndTriggerRemovalConsumesOnlyTheOriginalTrigger() {
        var original = new NativeDiktatEncounter.Order(1,"enc","round","guest-a",false);
        var foreign = new NativeDiktatEncounter.Order(1,"enc","round","guest-b",false);
        NativeDiktatVictory.observedWithdrawal(fleet,original);
        Misc.addDefeatTrigger(fleet,NativeDiktatVictory.TRIGGER);
        assertFalse(NativeDiktatVictory.apply(fleet,null,foreign,true));
        Misc.addDefeatTrigger(fleet,"AnotherMission");
        assertFalse(NativeDiktatVictory.apply(fleet,null,original,true));
        assertTrue(Misc.getDefeatTriggers(fleet,false).containsAll(List.of("AnotherMission", NativeDiktatVictory.TRIGGER)));
        Misc.removeDefeatTrigger(fleet,"AnotherMission");
        assertTrue(NativeDiktatVictory.apply(fleet,null,original,true));
        assertEquals(0,NativeDiktatVictory.triggerState(fleet));
        assertTrue(NativeDiktatVictory.apply(fleet,null,original,true));
    }

    @Test void aDifferentFleetRoundOrThirdPartyDefeatScriptCannotInheritThePursuit() {
        Misc.addDefeatTrigger(fleet,NativeDiktatVictory.TRIGGER);
        NativeDiktatVictory.markScene(fleet,"lions","round");
        assertTrue(NativeDiktatVictory.pursuitContext(fleet,"lions","round",false));
        assertFalse(NativeDiktatVictory.pursuitContext(fleet,"lions","round",true));
        NativeDiktatVictory.markPursuit(fleet,"lions","round");
        assertTrue(NativeDiktatVictory.pursuitContext(fleet,"lions","round",true));
        assertFalse(NativeDiktatVictory.pursuitContext(fleet,"copy","round",true));
        assertFalse(NativeDiktatVictory.pursuitContext(fleet,"lions","old",true));
        Misc.addDefeatTrigger(fleet,"AnotherMission");
        assertFalse(NativeDiktatVictory.pursuitContext(fleet,"lions","round",true));
        Misc.removeDefeatTrigger(fleet,"AnotherMission");
        memory.set(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN,"custom");
        assertFalse(NativeDiktatVictory.pursuitContext(fleet,"lions","round",true));
        memory.unset(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN);
        var order = new NativeDiktatEncounter.Order(1,"enc","round","guest-a",false);
        NativeDiktatVictory.observedWithdrawal(fleet,order);
        Misc.removeDefeatTrigger(fleet,NativeDiktatVictory.TRIGGER);
        assertFalse(NativeDiktatVictory.pursuitContext(fleet,"lions","round",true));
    }
}
