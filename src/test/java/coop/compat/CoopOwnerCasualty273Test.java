package coop.compat;

import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.Status;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.rewards.CoopSharedRewardService;
import java.util.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Own casualties must reach owner choice even when native recovery lottery has no candidate. */
class CoopOwnerCasualty273Test {
    @BeforeAll static void init() throws Exception { CoopD11BDRecoveryTest.initialize(); }
    static void nativeCandidates(CoopD11BDRecoveryTest.Menu menu,List<com.fs.starfarer.api.fleet.FleetMemberAPI> ships) throws Exception {
        for(String name:List.of("recoverableShips","storyRecoverableShips")){
            var field=com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.class.getDeclaredField(name);field.setAccessible(true);
            if(field.get(menu)==null)field.set(menu,new ArrayList<>());
        }
        assertTrue(coop.presence.CoopRecoveryAccess.addEnemyCandidates(menu,ships));
    }

    @TestFactory java.util.stream.Stream<DynamicTest> ownerCasualtyOutsideNativeLotteryIsSelectableOnce() {
        return java.util.stream.Stream.of(Status.DISABLED, Status.DESTROYED).map(status ->
            DynamicTest.dynamicTest("owner casualty " + status, () -> {
                try (var w = new CoopD11BDRecoveryTest.World()) {
                    var own = w.ship("owner-loss", false, false);
                    w.rewards.setRecoveryOwner(member -> member == own
                            ? new CoopSharedRewardService.RecoveryOwner(w.session.localPlayerId(), "owner-loss") : null);
                    w.side.addOwn(own, status);
                    // World marks native candidate checking complete but the candidate lists are empty.
                    CoopFullShipRecovery.remember(w.menu);
                    assertTrue(CoopFullShipRecovery.capture(w.menu, w.rewards, w.players(), OptionId.CONTINUE_LOOT),
                            "verified friendly casualty cannot depend on native salvage lottery");
                    assertEquals(1, w.pools());
                    assertTrue(w.owned.isEmpty(), "escrow is an offer, not an implicit accepted recovery");
                    String pool = w.saved.get("coop.sharedRewardPools.v1").toString();
                    assertTrue(pool.contains("\"fixedOwner\":\"" + w.session.localPlayerId() + "\""));
                    assertTrue(pool.contains("owner-loss"));
                    CoopFullShipRecovery.capture(w.menu, w.rewards, w.players(), OptionId.CONTINUE_LOOT);
                    assertEquals(1, w.pools(), "repeated settlement cannot mint a second loss");
                }
            }));
    }

    @Test void pursuitKeepsPriorVerifiedOwnerLossButDoesNotOfferUnknownOwnerOrLiveSurvivor() {
        try (var w = new CoopD11BDRecoveryTest.World()) {
            var lost = w.ship("prior-round-loss", false, false);
            var survivor = w.ship("live-original", false, false);
            var unknown = w.ship("unowned-npc", false, false);
            w.rewards.setRecoveryOwner(member -> member == lost || member == survivor
                    ? new CoopSharedRewardService.RecoveryOwner(w.session.localPlayerId(), member.getId()) : null);
            w.side.addOwn(lost, Status.DESTROYED);
            w.side.addOwn(unknown, Status.DISABLED);
            CoopFullShipRecovery.remember(w.menu);
            w.side.getOwnCasualties().clear(); // native side data belongs to the next pursuit round
            w.side.addOwn(survivor, Status.NORMAL);
            w.owned.add(survivor);
            assertTrue(CoopFullShipRecovery.capture(w.menu, w.rewards, w.players(), OptionId.CONTINUE_LOOT));
            String body = w.saved.get("coop.sharedRewardPools.v1").toString();
            assertTrue(body.contains("prior-round-loss"));
            assertFalse(body.contains("unowned-npc"));
            assertFalse(body.contains("live-original"));
            assertEquals(List.of(survivor), w.owned);
        }
    }

    @Test void casualtyStillInNativeSourceRosterCanBeEscrowedWithoutDuplicatingIt() {
        try(var w=new CoopD11BDRecoveryTest.World()){
            var own=w.ship("deferred-cleanup-loss",false,false);w.owned.add(own);
            w.rewards.setRecoveryOwner(member->member==own?new CoopSharedRewardService.RecoveryOwner(w.session.localPlayerId(),own.getId()):null);
            w.side.addOwn(own,Status.DESTROYED);
            assertTrue(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));
            assertEquals(1,w.pools());assertTrue(w.owned.isEmpty());
            CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT);
            assertEquals(1,w.pools());assertTrue(w.owned.isEmpty());
        }
    }

    @Test void staleLossNeverEscrowsADifferentLiveMemberWithSameIdentity() {
        try(var w=new CoopD11BDRecoveryTest.World()){
            var lost=w.ship("same-member-id",false,false);var live=w.ship("same-member-id",false,false);w.owned.add(live);
            w.rewards.setRecoveryOwner(member->member==lost?new CoopSharedRewardService.RecoveryOwner(w.session.localPlayerId(),lost.getId()):null);
            w.side.addOwn(lost,Status.DESTROYED);
            assertFalse(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));
            assertEquals(0,w.pools());assertEquals(List.of(live),w.owned);
        }
    }

    @Test void terminalContextCombinedFleetCannotReturnEscrowedFriendlyShipOnUncombine() {
        try(var w=new CoopD11BDRecoveryTest.World()){
            var own=w.ship("orphan-context-loss",false,false);
            var combinedMembers=new ArrayList<com.fs.starfarer.api.fleet.FleetMemberAPI>();combinedMembers.add(own);
            var combinedData=CoopD11AMLateRewardTest.api(com.fs.starfarer.api.campaign.FleetDataAPI.class,(m,a)->switch(m){
                case "getMembersListCopy"->new ArrayList<>(combinedMembers);
                case "addFleetMember"->{if(!combinedMembers.contains(a[0]))combinedMembers.add((com.fs.starfarer.api.fleet.FleetMemberAPI)a[0]);yield null;}
                case "removeFleetMember"->{combinedMembers.remove(a[0]);yield null;}default->null;});
            var combined=CoopD11AMLateRewardTest.api(com.fs.starfarer.api.campaign.CampaignFleetAPI.class,(m,a)->m.equals("getFleetData")?combinedData:null);
            var sourceMap=new HashMap<com.fs.starfarer.api.fleet.FleetMemberAPI,com.fs.starfarer.api.campaign.CampaignFleetAPI>();sourceMap.put(own,w.player);
            var battle=CoopD11AMLateRewardTest.api(com.fs.starfarer.api.campaign.BattleAPI.class,(m,a)->switch(m){case "getCombinedFor"->combined;case "getMemberSourceMap"->sourceMap;case "getSourceFleet"->w.player;default->null;});
            w.context.setBattle(battle);
            assertNull(w.player.getBattle(),"actual fleet already detached, native dialog retains context battle");
            w.rewards.setRecoveryOwner(member->member==own?new CoopSharedRewardService.RecoveryOwner(w.session.localPlayerId(),own.getId()):null);
            w.side.addOwn(own,Status.DESTROYED);
            assertTrue(CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT));
            assertTrue(w.owned.isEmpty());assertTrue(combinedMembers.isEmpty());assertEquals(1,w.pools());
            CoopFullShipRecovery.capture(w.menu,w.rewards,w.players(),OptionId.CONTINUE_LOOT);
            assertTrue(w.owned.isEmpty());assertTrue(combinedMembers.isEmpty());assertEquals(1,w.pools());
        }
    }

    @TestFactory java.util.stream.Stream<DynamicTest> soloParticipantOwnerLossUsesFormWhileNativeEnemyPickerContinues() {
        return java.util.stream.Stream.of(false,true).map(bound->DynamicTest.dynamicTest("solo bound="+bound,()->{
            try(var w=new CoopD11BDRecoveryTest.World()){
                var own=w.ship("solo-owner-loss",false,false);var enemy=w.ship("solo-enemy",false,false);
                w.rewards.setRecoveryOwner(member->member==own?new CoopSharedRewardService.RecoveryOwner(w.session.localPlayerId(),own.getId()):null);
                w.side.addOwn(own,Status.DESTROYED);w.side.addEnemy(enemy,Status.DESTROYED);
                nativeCandidates(w.menu,List.of(own,enemy));
                var real=CoopD11AMLateRewardTest.api(com.fs.starfarer.api.campaign.InteractionDialogAPI.class,(m,a)->null);
                if(bound)CoopNativeRewardHooks.bind(w.menu,real);
                int[] nativeCalls={0};
                CoopNativeRewardHooks.run(w.menu,real,w.rewards,Set.of(w.session.localPlayerId()),OptionId.RECOVERY_SELECT,"",()->{
                    nativeCalls[0]++;
                    assertEquals(List.of(enemy),coop.presence.CoopRecoveryAccess.initializedCandidates(w.menu));
                    assertEquals(Status.REPAIRED,w.side.getOwnCasualties().get(0).getStatus());
                });
                assertEquals(1,nativeCalls[0]);assertEquals(1,w.pools());assertTrue(w.owned.isEmpty());
                String body=w.saved.get("coop.sharedRewardPools.v1").toString();assertTrue(body.contains("solo-owner-loss"));assertFalse(body.contains("solo-enemy"));
                assertTrue(body.contains("\"resolved\":false"),"single-owner recovery must still await an explicit choice");
            }
        }));
    }

    @Test void eachParticipantLossRetainsItsOwnerAndCannotAlsoRemainInNativeRecoveryPicker() throws Exception {
        try (var w = new CoopD11BDRecoveryTest.World()) {
            var host = w.ship("host-loss", false, false);
            var guest = w.ship("guest-loss", false, false);
            w.rewards.setRecoveryOwner(member -> member == host
                    ? new CoopSharedRewardService.RecoveryOwner(w.session.localPlayerId(), "host-loss")
                    : member == guest ? new CoopSharedRewardService.RecoveryOwner("g", "guest-loss") : null);
            w.side.addOwn(host, Status.DESTROYED); w.side.addOwn(guest, Status.DISABLED);
            nativeCandidates(w.menu, List.of(host, guest));
            assertTrue(CoopFullShipRecovery.capture(w.menu, w.rewards, w.players(), OptionId.CONTINUE_LOOT));
            var map = (Map<?,?>)w.saved.get("coop.sharedRewardPools.v1");
            var pool = new org.json.JSONObject(map.values().iterator().next().toString());
            assertEquals(2, pool.getJSONArray("items").length());
            var owners = new HashMap<String,String>();
            for(int i=0;i<2;i++){var row=pool.getJSONArray("items").getJSONObject(i);owners.put(row.getString("memberId"),row.getString("fixedOwner"));}
            assertEquals(w.session.localPlayerId(), owners.get("host-loss"));
            assertEquals("g", owners.get("guest-loss"));
            assertTrue(coop.presence.CoopRecoveryAccess.initializedCandidates(w.menu).isEmpty());
            assertTrue(w.owned.isEmpty());
            assertTrue(w.side.getOwnCasualties().stream().allMatch(row->row.getStatus()==Status.REPAIRED),
                    "friendly equipment must not also enter native salvage after owner escrow");
        }
    }
}
