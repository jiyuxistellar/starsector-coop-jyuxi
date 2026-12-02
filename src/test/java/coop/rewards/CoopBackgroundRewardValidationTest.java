package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import coop.net.CoopMessages;
import coop.rewards.CoopRewardJson.ObjectValue;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopSharedRewardServiceTest.api;

/** Real reward protocol/journals; an opaque already-open shopping UI is never driven or replaced.
 * The four-endpoint fixture exercises host + one/two/three eligible guests, not a native market render.
 */
class CoopBackgroundRewardValidationTest {
    private static final class ShoppingDialog {
        final Party party;
        final AtomicInteger displays = new AtomicInteger(), replacements = new AtomicInteger(), dismissals = new AtomicInteger();
        final InteractionDialogPlugin plugin = api(InteractionDialogPlugin.class, (name,args) -> null);
        final InteractionDialogAPI dialog = api(InteractionDialogAPI.class, (name,args) -> switch(name) {
            case "getPlugin" -> plugin;
            case "setPlugin" -> { replacements.incrementAndGet(); throw new AssertionError("background rewards replaced the host dialog"); }
            case "dismiss" -> { dismissals.incrementAndGet(); throw new AssertionError("background rewards dismissed the host dialog"); }
            default -> null;
        });
        final CampaignUIAPI ui = api(CampaignUIAPI.class, (name,args) -> switch(name) {
            case "getCurrentInteractionDialog" -> dialog;
            case "isShowingDialog" -> true;
            case "getCurrentCoreTab" -> CoreUITabId.CARGO;
            case "showInteractionDialog" -> { displays.incrementAndGet(); throw new AssertionError("background rewards stole the host UI"); }
            default -> null;
        });
        ShoppingDialog(Party party) { this.party = party; }
        void use() {
            Global.setSector(api(SectorAPI.class, (name,args) -> switch(name) {
                case "getPersistentData" -> party.host.world.saved;
                case "getPlayerFleet" -> party.host.world.fleet;
                case "getPlayerStats" -> party.host.world.characterStats;
                case "getCampaignUI" -> ui;
                default -> null;
            }));
        }
        void intact() {
            assertEquals(0, displays.get()); assertEquals(0, replacements.get()); assertEquals(0, dismissals.get());
            assertSame(dialog, ui.getCurrentInteractionDialog()); assertSame(plugin, dialog.getPlugin());
        }
    }

    private static List<Wire> takeForHost(End from) {
        var rows = from.net.queue.stream().filter(w -> w.to().isEmpty()).toList();
        from.net.queue.removeAll(rows); return rows;
    }
    private static void deliverToShoppingHost(End from, Party party, ShoppingDialog shopping) {
        shopping.use(); for (var row : takeForHost(from)) party.host.rewards.handle(row.message());
    }
    private static String permit(Party party, ShoppingDialog shopping, Set<String> eligible, boolean ready) {
        shopping.use(); String ticket=party.host.rewards.authorizeSharedBattle("npc",party.a.id(),eligible,"shopping-battle");
        if (ready) party.host.rewards.commitBattleSettlement(ticket);
        for (End end : List.of(party.a,party.b,party.c)) party.deliver(party.host,end);
        return ticket;
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void detachedSettlementScreenUsesThePoolRosterAfterNativeCombatIsGone(boolean hostJoined) throws Exception {
        var previous = Global.getSettings();
        Global.setSettings(api(SettingsAPI.class, (name,args) -> name.equals("getCurrentState") ? GameState.CAMPAIGN : null));
        try (var party = new Party()) {
            var players = new LinkedHashSet<>(List.of(party.a.id(), party.b.id()));
            if (hostJoined) players.add(party.host.id());
            var shopping = new ShoppingDialog(party);
            String ticket = permit(party, shopping, players, true);
            party.cargo(ticket, players);
            deliverToShoppingHost(party.a, party, shopping);
            for (End guest : List.of(party.a, party.b)) {
                guest.session.recordSeedLock(123L, "seed-a", "fingerprint-a");
                party.deliver(party.host, guest);
                var ui = new CoopD11BUPassDialogTest.Ui(guest.world.sector);
                ui.use();
                guest.rewards.tick();
                assertNotNull(ui.shown);
                assertNull(ui.shown.getContext(), "the standalone pool has no native encounter");
                var pump = new coop.net.CoopNetPump(guest.net, guest.session, () -> 1000L);
                try {
                    var bridgeField = coop.net.CoopNetPump.class.getDeclaredField("battleBridge");
                    bridgeField.setAccessible(true);
                    var bridge = (coop.combat.CoopBattleBridge) bridgeField.get(pump);
                    var rewards = coop.combat.CoopBattleBridge.class.getDeclaredField("rewards");
                    rewards.setAccessible(true);
                    rewards.set(bridge, guest.rewards);
                    assertEquals(players, guest.rewards.displayedPoolPlayers(ui.dialog));
                    assertEquals(!hostJoined, bridge.continuesWorldForGuestEncounter(ui.dialog));
                    var sync = coop.net.CoopNetPump.class.getDeclaredMethod("syncGuestSharedPauseIntent");
                    sync.setAccessible(true);
                    sync.invoke(pump);
                    assertEquals(hostJoined, pump.pauseCoordinatorForBridge().guestScreenLevel());
                    ui.shown = api(InteractionDialogPlugin.class, (name,args) -> null);
                    assertTrue(guest.rewards.displayedPoolPlayers(ui.dialog).isEmpty());
                    sync.invoke(pump);
                    assertTrue(pump.pauseCoordinatorForBridge().guestScreenLevel(), "a different dialog still holds the clock");
                } finally {
                    pump.close();
                }
            }
        } finally {
            Global.setSettings(previous);
        }
    }

    @ParameterizedTest @ValueSource(ints={1,2,3})
    void oneToThreeGuestsSettleWithoutHostChoiceOrClosingItsShoppingUi(int guestCount) {
        var previous=Global.getSettings();
        Global.setSettings(api(SettingsAPI.class,(name,args)->name.equals("getCurrentState")?GameState.CAMPAIGN:null));
        try (var party=new Party()) {
            var shopping=new ShoppingDialog(party);
            var participants=List.of(party.a,party.b,party.c).subList(0,guestCount);
            var ids=new LinkedHashSet<String>(); for(var end:participants)ids.add(end.id());
            String ticket=permit(party,shopping,ids,true);
            party.cargo(ticket,ids); deliverToShoppingHost(party.a,party,shopping);
            ObjectValue state=party.pool();
            assertEquals(ids,CoopRewardCampaignLedger.strings(state.getJSONArray("players")));
            assertFalse(state.getJSONObject("claims").has(party.host.id()));
            for(var end:participants)party.deliver(party.host,end);
            if(guestCount>1) {
                for(var end:participants) { end.use(); end.rewards.submitChoice(state.getString("id"),Set.of("cargo-0")); }
                for(var end:participants)deliverToShoppingHost(end,party,shopping);
            }
            state=party.pool(); assertTrue(state.getBoolean("resolved"));
            assertFalse(state.getJSONObject("claims").has(party.host.id()));
            for(var end:participants)party.deliver(party.host,end);
            float delivered=0;
            for(var end:participants)delivered+=end.world.cargoItems.getOrDefault("supplies",0f);
            assertEquals(20f,delivered); assertTrue(party.host.world.cargoItems.isEmpty());
            if(guestCount<3)assertTrue(party.c.world.cargoItems.isEmpty());
            for(var end:participants) {
                end.use(); end.rewards.tick();
                var reports=takeForHost(end);
                shopping.use();
                for(var report:reports) { party.host.rewards.handle(report.message()); party.host.rewards.handle(report.message()); }
                party.deliver(party.host,end);
            }
            shopping.use(); party.host.rewards.tick(); shopping.intact();
            assertTrue(party.host.world.saved.containsKey(CoopRewardCampaignLedger.ASSETS));
            assertTrue(party.host.world.saved.containsKey(CoopRewardCampaignLedger.DELIVERIES));
            assertTrue(party.host.world.cargoItems.isEmpty());
            float afterReplay=0; for(var end:participants)afterReplay+=end.world.cargoItems.getOrDefault("supplies",0f);
            assertEquals(20f,afterReplay,"replayed asset reports/ACKs cannot grant the cargo again");
        } finally { Global.setSettings(previous); }
    }

    @Test void earlyOfferWaitsForSettlementButCanRetryWithoutClosingHostShopping() {
        var previous=Global.getSettings();
        Global.setSettings(api(SettingsAPI.class,(name,args)->name.equals("getCurrentState")?GameState.CAMPAIGN:null));
        try(var party=new Party()) {
            var shopping=new ShoppingDialog(party);var eligible=Set.of(party.a.id(),party.b.id());
            String ticket=permit(party,shopping,eligible,false);party.cargo(ticket,eligible);
            var offer=takeForHost(party.a).stream().map(Wire::message).filter(m->body(m).getString("action").equals("OFFER")).findFirst().orElseThrow();
            shopping.use(); assertThrows(IllegalStateException.class,()->party.host.rewards.handle(offer));
            assertFalse(party.host.world.saved.containsKey("coop.sharedRewardPools.v1")); shopping.intact();
            party.host.rewards.commitBattleSettlement(ticket);
            party.host.rewards.handle(offer); party.host.rewards.handle(offer);
            var state=party.pool();assertEquals(1,((Map<?,?>)party.host.world.saved.get("coop.sharedRewardPools.v1")).size());
            assertEquals(eligible,CoopRewardCampaignLedger.strings(state.getJSONArray("players")));
            assertFalse(state.getJSONObject("claims").has(party.host.id()));shopping.intact();
        } finally { Global.setSettings(previous); }
    }
}
