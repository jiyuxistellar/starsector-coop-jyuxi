package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.CrewCompositionAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import coop.career.CoopRecoveryOnly;
import coop.career.CoopEncounterRounds;
import coop.net.CoopMessages;
import coop.rewards.CoopSharedRewardService;
import coop.rewards.CoopSharedRewardServiceTest;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.List;
import java.util.Set;

import static coop.combat.CoopCombatEngineReplicaTest.api;
import static org.junit.jupiter.api.Assertions.*;

class CoopEncounterTargetHoldsTest {
    private final CoopD11CSStationInitialTest settings = new CoopD11CSStationInitialTest();

    @BeforeEach
    void installNativeSettings() { settings.setup(); }

    @AfterEach
    void restoreNativeSettings() { settings.reset(); }

    @Test void crossAliasCollisionCannotStealAnExistingRootOrReleaseItsOtherWings() {
        var hold=new CoopEncounterTargetHolds();var sector=sector(new HashMap<>());
        var winner=new Fleet("winner-engine");var other=new Fleet("other-engine");var fresh=new Fleet("free");
        assertTrue(hold.hold(sector,"A","winner",winner.api));
        assertTrue(hold.hold(sector,"B","other",other.api));
        for (String id:List.of("winner","winner-engine","foreign")) {
            var fleet=new Fleet(id.equals("foreign")?"winner":"different");
            var set=new java.util.LinkedHashMap<String,com.fs.starfarer.api.campaign.CampaignFleetAPI>();
            set.put("other",other.api);set.put("extra",fresh.api);set.put(id,fleet.api);
            assertFalse(hold.holdSupportingFleets(sector,"B",set));
            assertTrue(hold.heldByAnother("B","winner-engine"));assertFalse(hold.blocked("extra"));
            assertTrue(hold.blocked("other"));assertEquals(0,fresh.shields);
        }
        hold.release("B");assertTrue(hold.blocked("winner"));assertEquals(Boolean.TRUE,winner.ai);
        assertFalse(hold.hold(sector,"B","winner-engine",new Fleet("else").api));
        winner.despawning=true;assertFalse(hold.hold(sector,"A","winner",winner.api));
        hold.release("A");assertFalse(hold.blocked("winner"));
    }

    @Test
    void nativeFreezeIsOwnedByEncounterAcrossRoundsAndUnlocksOtherCampaignActivity() {
        var holds = new CoopEncounterTargetHolds();
        var sector = sector(new HashMap<>());
        var target = new Fleet("npc-raw");
        var unrelated = new Fleet("second");
        assertTrue(holds.hold(sector, "encounter-a", "admitted", target.api));
        assertTrue(holds.hold(sector, "encounter-a", "admitted", target.api));
        assertFalse(holds.hold(sector, "encounter-b", "admitted", target.api));
        assertFalse(holds.hold(sector, "encounter-b", "alias", target.api));
        assertTrue(holds.hold(sector, "encounter-b", "unrelated", unrelated.api));
        assertEquals(Boolean.TRUE, target.ai);
        assertEquals(Boolean.TRUE, target.noDespawn);
        assertTrue(holds.heldByAnother("encounter-b", "npc-raw"));
        assertFalse(holds.heldByAnother("encounter-a", "npc-raw"));
        holds.refresh(1000);
        assertEquals(2, target.shields);
        holds.release("encounter-a");
        assertFalse(holds.blocked("admitted"));
        assertTrue(holds.blocked("unrelated"));
        assertNull(target.ai);
        assertEquals(Boolean.FALSE, target.noDespawn);
        assertTrue(holds.hold(sector, "encounter-c", "admitted", target.api));
    }

    @Test
    void reloadingRestoresOnlyTheExistingFleetAndDoesNotReviveADeadOne() {
        var holds = new CoopEncounterTargetHolds();
        var saved = new LinkedHashMap<String, Object>();
        var source = sector(saved);
        var surviving = new Fleet("live");
        var dead = new Fleet("dead");
        assertTrue(holds.hold(source, "old", "live", surviving.api));
        assertTrue(holds.hold(source, "old", "dead", dead.api));
        dead.alive = false;
        int writes = dead.writes;

        CoopEncounterTargetHolds.clearSavedHolds(sector(saved));
        assertNull(surviving.ai);
        assertEquals(Boolean.FALSE, surviving.noDespawn);
        assertFalse(dead.alive);
        assertEquals(writes, dead.writes);
        assertTrue(saved.isEmpty());
    }

    @Test
    void confirmedRetreatRetainsTheSameStockFleetAfterReloadAndOnlyItsInitiatorCanReleaseIt() {
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
            var hooks=new HoldHooks(rig);
            String round=prepareSurvivor(rig,hooks);
            var restored=sector(rig.saved);
            long now=rig.now.get()+1;
            CoopEncounterTargetHolds.clearSavedHolds(restored,now);
            assertTrue(CoopEncounterTargetHolds.restored(restored,"npc",hooks.target.api));
            assertFalse(new CoopEncounterTargetHolds().hold(restored,"new-encounter","another-id",hooks.target.api));
            assertTrue(CoopEncounterTargetHolds.releases(restored,rig.h.session.sessionId(),rig.h.id(),rig.a.id(),now).isEmpty());
            assertTrue(CoopEncounterTargetHolds.releases(restored,"new-room",rig.h.id(),rig.b.id(),now).isEmpty());
            var options=CoopEncounterTargetHolds.releases(restored,"new-room",rig.h.id(),rig.a.id(),now);
            assertEquals(1,options.size());
            assertFalse(CoopEncounterTargetHolds.releaseRestored(restored,"new-room",rig.h.id(),rig.b.id(),options.get(0).id(),now));
            assertEquals(Boolean.TRUE,hooks.target.ai);
            assertTrue(CoopEncounterTargetHolds.releaseRestored(restored,"new-room",rig.h.id(),rig.a.id(),options.get(0).id(),now));
            assertNull(hooks.target.ai);
            assertEquals(Boolean.FALSE,hooks.target.noDespawn);
            assertFalse(CoopEncounterTargetHolds.restored(restored,"npc",hooks.target.api));
            assertFalse(CoopEncounterTargetHolds.releaseRestored(restored,"new-room",rig.h.id(),rig.a.id(),options.get(0).id(),now));
            assertNull(CoopEncounterRounds.defeat(rig.saved,round,"npc"));
        }
    }

    @Test
    void savedRetreatSurvivesNativePursuitRequestAndConfigurationUntilActualChildCommit() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            String parent = prepareSurvivor(rig, hooks);
            rig.a.co.localClosed();
            rig.b.co.localClosed();
            assertTrue(rig.a.co.requestPursuit());
            rig.deliver(rig.a, rig.h);
            assertTrue(recoveryAvailable(rig, hooks));

            rig.now.set(1002);
            rig.h.co.tick(null);
            rig.deliver(rig.h, rig.a);
            rig.deliver(rig.h, rig.b);
            String child = rig.a.binding.battleId();
            assertNotEquals(parent, child);
            assertTrue(recoveryAvailable(rig, hooks), "configuration alone cannot consume the saved fleet");
            rig.active(child);
            rig.a.co.localClosed();
            assertFalse(recoveryAvailable(rig, hooks), "the original hold cannot come back after child COMMIT");
        }
    }

    private static boolean recoveryAvailable(CoopDelegatedBattleCoordinatorTest.Rig rig, HoldHooks hooks) {
        var snapshot = new LinkedHashMap<>(rig.saved);
        var rows = (Map<?, ?>) snapshot.get("coop.encounterTargetHolds.v1");
        snapshot.put("coop.encounterTargetHolds.v1", new LinkedHashMap<>(rows));
        // Cold-opening the probe must not quarantine the *live* transfer via an aliased ledger.
        if (snapshot.get(CoopPursuitOrders.KEY) instanceof Map<?,?> orders)
            snapshot.put(CoopPursuitOrders.KEY,new LinkedHashMap<>(orders));
        var restored = sector(snapshot);
        long now = rig.now.get() + 1;
        CoopEncounterTargetHolds.clearSavedHolds(restored, now);
        // restored() also protects entered or unproven children. It is not a test for
        // replayability of the PARENT survivor. Inspect the parent's saved proof explicitly.
        var live = (List<?>) rows.get("npc");
        boolean hasProof = live != null && live.size() == 4;
        if (!hasProof) {
            assertTrue(CoopPursuitOrders.blocked(snapshot, "npc"), "unresolved child remains protected");
            assertTrue(CoopEncounterTargetHolds.restored(restored, "npc", hooks.target.api));
        }
        return hasProof && CoopEncounterTargetHolds.restored(restored, "npc", hooks.target.api);
    }

    @Test
    void wholeSavePursuitCanAdoptOnlyOriginalFleetAndReinviteOnlyOriginalSeats() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var original = new HoldHooks(rig);
            String parent = prepareSurvivor(rig, original);
            var restartedSector = sector(rig.saved);
            CoopEncounterTargetHolds.clearSavedHolds(restartedSector, rig.now.get());
            var options = CoopEncounterTargetHolds.pursuits(restartedSector,"new-room",rig.h.id(),rig.a.id(),rig.now.get());
            assertEquals(1,options.size());
            var option=options.get(0);
            assertEquals(parent,option.round());
            assertEquals(Set.of(rig.a.id(),rig.b.id()),option.players());
            assertTrue(CoopEncounterTargetHolds.pursuits(restartedSector,"new-room",rig.h.id(),rig.c.id(),rig.now.get()).isEmpty());
            var recoveredHolds=new CoopEncounterTargetHolds();
            assertFalse(recoveredHolds.adopt(restartedSector,"new-room",rig.h.id(),rig.a.id(),option,new Fleet("npc").api,rig.now.get()));

            var hooks=new CoopDelegatedBattleCoordinatorTest.End(){
                @Override public boolean holdRestoredTarget(CoopEncounterTargetHolds.PursuitOption requested,String owner){
                    return recoveredHolds.adopt(restartedSector,"new-room",rig.h.id(),owner,requested,original.target.api,rig.now.get());
                }
                @Override public void commitRestoredTarget(CoopEncounterTargetHolds.PursuitOption committed){
                    recoveredHolds.commitAdopted(committed.target(),committed.id());
                }
                @Override public void roundCommitted(CoopDelegatedBattleCoordinator.Binding binding,String previous,Set<String> players){
                    CoopEncounterRounds.seal(rig.saved,binding.battleId(),previous,binding.authority(),binding.authority(),players,
                            Set.of(binding.target()));
                }
            };
            rig.h.net.wire.clear();
            rig.h.co = new CoopDelegatedBattleCoordinator(rig.h.net,rig.h.session,rig.now::get,hooks);
            for(var guest:List.of(rig.a,rig.b,rig.c)){
                guest.binding=null;
                guest.net.wire.clear();
                guest.co=new CoopDelegatedBattleCoordinator(guest.net,guest.session,rig.now::get,guest);
            }
            assertFalse(rig.h.co.offerRestored(option,rig.c.id(),70,"Corvus"));
            assertTrue(rig.h.co.offerRestored(option,rig.a.id(),71,"Corvus"));
            assertEquals(Set.of(rig.a.id(),rig.b.id()),rig.h.net.wire.stream().map(w->w.to()).collect(java.util.stream.Collectors.toSet()));
            rig.deliver(rig.h,rig.a);rig.deliver(rig.h,rig.b);
            rig.b.co.decide(rig.invited(rig.b),true);
            rig.deliver(rig.b,rig.h);rig.deliver(rig.h,rig.a);rig.deliver(rig.h,rig.b);
            String child=rig.a.binding.battleId();
            assertNotEquals(parent,child);
            assertFalse(rig.a.co.inheritedScene());
            assertEquals(parent,rig.a.co.restoredParent());
            assertNull(rig.c.binding);
            assertTrue(CoopEncounterTargetHolds.restored(restartedSector,"npc",original.target.api));
            rig.active(child);
            assertFalse(CoopEncounterTargetHolds.restored(restartedSector,"npc",original.target.api));
            assertEquals(parent,CoopEncounterRounds.get(rig.saved,child).parent());
            assertEquals(option.encounter(),CoopEncounterRounds.get(rig.saved,child).encounter());
            assertTrue(recoveredHolds.blocked("npc"));
        }
    }

    @Test
    void restoredGraceDoesNotRenewAndAReplacementNativeObjectCannotInheritTheLock() {
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
            var hooks=new HoldHooks(rig);
            prepareSurvivor(rig,hooks);
            var restored=sector(rig.saved);
            long cutoff=rig.now.get()+5_000;
            CoopEncounterTargetHolds.clearSavedHolds(restored,cutoff-1);
            assertTrue(CoopEncounterTargetHolds.refreshRestored(restored,cutoff-1));
            assertFalse(CoopEncounterTargetHolds.refreshRestored(restored,cutoff));
            assertEquals(Boolean.FALSE,hooks.target.noDespawn);
        }
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
            var hooks=new HoldHooks(rig);
            prepareSurvivor(rig,hooks);
            var replacement=new Fleet("npc");
            hooks.target.registered=replacement.api;
            var restored=sector(rig.saved);
            CoopEncounterTargetHolds.clearSavedHolds(restored,rig.now.get()+1);
            assertFalse(CoopEncounterTargetHolds.restored(restored,"npc",replacement.api));
            assertEquals(0,replacement.writes);
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void expiredPursuitReleasesItsTargetWithoutCancellingTheLatePlayersShareOrOriginalHull(boolean coldLoad) throws Exception {
        var settingsBefore = Global.getSettings();
        var factoryBefore = Global.getFactory();
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            var hooks = new HoldHooks(rig);
            String battle = prepareSurvivor(rig, hooks);
            var roster = CoopEncounterRounds.get(rig.saved, battle).players();
            var host = new RewardWallet(rig.saved);
            var author = new RewardWallet(new LinkedHashMap<>());
            var other = new RewardWallet(new LinkedHashMap<>());
            var original = CoopSharedRewardServiceTest.ship();
            author.snapshot.add(original);
            Global.setSettings(api(com.fs.starfarer.api.SettingsAPI.class, (method, args) -> switch (method) {
                case "getCurrentState" -> com.fs.starfarer.api.GameState.CAMPAIGN;
                case "createEmptyVariant" -> original.getVariant().clone();
                default -> null;
            }));
            Global.setFactory(api(com.fs.starfarer.api.FactoryAPI.class, (method, args) ->
                    method.equals("createFleetMember") ? CoopSharedRewardServiceTest.ship() : null));
            Global.setSector(host.sector);
            var hostRewards = new CoopSharedRewardService(rig.h.net, rig.h.session);
            var authorRewards = new CoopSharedRewardService(rig.a.net, rig.a.session);
            var otherRewards = new CoopSharedRewardService(rig.b.net, rig.b.session);
            String permit = hostRewards.authorizeSharedBattle("npc", rig.a.id(), roster, battle);
            hostRewards.sealBattleParticipants(permit, roster);
            // Admission alone is not a deployment. Both pilots are effective in this positive fixture.
            hostRewards.freezeParticipation(permit, battle, Map.of(rig.a.id(), "original", rig.b.id(), "escort"));
            hostRewards.commitBattleSettlement(permit);
            assertEquals(roster, hostRewards.permitPlayers(permit));
            sendRewards(rig.h, rig.a, author.sector, authorRewards);
            sendRewards(rig.h, rig.b, other.sector, otherRewards);

            Global.setSector(author.sector);
            author.credits.set(120);
            author.xp = 120;
            authorRewards.captureBattleExperience("original-encounter", permit, roster, author.xp);
            authorRewards.inBattle(permit, () -> {
                authorRewards.captureGeneratedCredits(120, roster);
                authorRewards.captureShips(List.of(original), author.members::addAll, roster);
            });
            assertTrue(author.members.isEmpty());
            assertEquals(0f, author.credits.get());
            sendRewards(rig.a, rig.h, host.sector, hostRewards);
            rig.h.net.connected.remove(rig.a.id());
            rig.h.session.peerRegistry().markReconnecting(rig.a.id());
            rig.a.net.online = false;
            rig.h.net.wire.removeIf(packet -> packet.to().equals(rig.a.id()));
            sendRewards(rig.h, rig.b, other.sector, otherRewards);
            var creditPool = host.poolWith("credits");
            otherRewards.submitChoice(creditPool.getString("id"), Set.of());
            sendRewards(rig.b, rig.h, host.sector, hostRewards);
            assertEquals(120L, other.xp);
            assertEquals(0f, other.credits.get());
            assertTrue(other.members.isEmpty());

            long start = rig.now.get();
            var restored = sector(rig.saved);
            if (coldLoad) {
                CoopEncounterTargetHolds.clearSavedHolds(restored, start + 4_999);
                assertTrue(CoopEncounterTargetHolds.restored(restored, "npc", hooks.target.api));
                assertFalse(CoopEncounterTargetHolds.refreshRestored(restored, start + 5_000));
            } else {
                Global.setSector(hooks.sector);
                for (long elapsed = 0; elapsed < 5_000; elapsed += 1_000) {
                    rig.now.set(start + elapsed);
                    rig.h.co.tick(hooks.sector);
                }
                assertTrue(hooks.holds.blocked("npc"));
                rig.now.set(start + 5_000);
                rig.h.co.tick(hooks.sector);
            }
            assertEquals(Boolean.FALSE, hooks.target.noDespawn);
            assertNull(hooks.target.ai);
            assertTrue(hooks.target.api.isAlive());
            assertNull(CoopEncounterRounds.defeat(rig.saved, battle, "npc"));
            assertTrue(CoopEncounterTargetHolds.pursuits(restored, "reopened-room", rig.h.id(), rig.a.id(), start + 5_001).isEmpty());

            CoopMultiplayerLifecycle285Test.renew(rig, rig.a);
            rig.a.net.online = true;
            var reopenedHost = new CoopSharedRewardService(rig.h.net, rig.h.session);
            var reopenedAuthor = new CoopSharedRewardService(rig.a.net, rig.a.session);
            Global.setSector(author.sector);
            reopenedAuthor.tick();
            sendRewards(rig.a, rig.h, host.sector, reopenedHost);
            sendRewards(rig.h, rig.a, author.sector, reopenedAuthor);
            assertEquals(0f, author.credits.get());
            var ledger = host.poolWith("ship-" + original.getId());
            var item = ledger.getJSONArray("items").getJSONObject(0);
            assertEquals(rig.a.id(), item.getString("fixedOwner"));
            assertEquals(permit, ledger.getString("permit"));
            Global.setSector(author.sector);
            reopenedAuthor.submitChoice(creditPool.getString("id"), Set.of("credits"));
            reopenedAuthor.submitChoice(ledger.getString("id"), Set.of(item.getString("id")));
            sendRewards(rig.a, rig.h, host.sector, reopenedHost);
            var awards = sendRewards(rig.h, rig.a, author.sector, reopenedAuthor);
            for (var message : awards) reopenedAuthor.handle(message);
            assertEquals(List.of(original.getId()), author.members.stream().map(FleetMemberAPI::getId).toList());
            assertEquals(120f, author.credits.get());
            assertEquals(120L, author.xp);
            assertEquals(120L, other.xp);
            assertEquals(0f, other.credits.get());
            assertEquals(0f, host.credits.get());
            assertEquals(0L, host.xp);
            assertTrue(other.members.isEmpty());
        } finally {
            Global.setSettings(settingsBefore);
            Global.setFactory(factoryBefore);
        }
    }

    private static List<CoopMessages.Message> sendRewards(CoopDelegatedBattleCoordinatorTest.End from,
                                                          CoopDelegatedBattleCoordinatorTest.End to, SectorAPI sector,
                                                          CoopSharedRewardService rewards) {
        var packets = from.net.wire.stream().filter(packet -> packet.m().type() == CoopMessages.Type.REWARD_POOL
                && (packet.to().isEmpty() || packet.to().equals(to.id()))).toList();
        from.net.wire.removeAll(packets);
        Global.setSector(sector);
        var messages = packets.stream().map(CoopDelegatedBattleCoordinatorTest.Wire::m).toList();
        messages.forEach(rewards::handle);
        return messages;
    }

    private static final class RewardWallet {
        final Map<String, Object> state;
        final com.fs.starfarer.api.util.MutableValue credits = new com.fs.starfarer.api.util.MutableValue(0);
        final ArrayList<FleetMemberAPI> members = new ArrayList<>();
        final ArrayList<FleetMemberAPI> snapshot = new ArrayList<>();
        final SectorAPI sector;
        long xp;

        RewardWallet(Map<String, Object> state) {
            this.state = state;
            var cargo = api(CargoAPI.class, (name, args) -> switch (name) {
                case "getCredits" -> credits;
                case "getStacksCopy" -> List.of();
                default -> null;
            });
            var roster = api(FleetDataAPI.class, (name, args) -> switch (name) {
                case "getMembersListCopy", "getMembersListWithFightersCopy" -> new ArrayList<>(members);
                case "getSnapshot" -> new ArrayList<>(snapshot);
                case "addFleetMember" -> { members.add((FleetMemberAPI) args[0]); yield null; }
                case "removeFleetMember" -> { members.remove(args[0]); yield null; }
                default -> null;
            });
            var fleet = api(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getCargo" -> cargo;
                case "getFleetData" -> roster;
                case "isAlive" -> true;
                default -> null;
            });
            var stats = api(com.fs.starfarer.api.characters.MutableCharacterStatsAPI.class, (name, args) -> switch (name) {
                case "getXP" -> xp;
                case "getLevel" -> 1;
                case "isPlayerStats" -> true;
                case "addXP" -> { xp += ((Number) args[0]).longValue(); yield null; }
                default -> null;
            });
            sector = api(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> state;
                case "getPlayerFleet" -> fleet;
                case "getPlayerStats" -> stats;
                default -> null;
            });
        }

        org.json.JSONObject poolWith(String item) throws org.json.JSONException {
            var raw = state.get("coop.sharedRewardPools.v1");
            if (raw instanceof Map<?, ?> pools) {
                for (Object value : pools.values()) {
                    var pool = new org.json.JSONObject((String) value);
                    var items = pool.getJSONArray("items");
                    for (int i = 0; i < items.length(); i++)
                        if (item.equals(items.getJSONObject(i).getString("id"))) return pool;
                }
            }
            throw new AssertionError("No original reward pool for " + item);
        }
    }

    private static String prepareSurvivor(CoopDelegatedBattleCoordinatorTest.Rig rig,HoldHooks hooks){
        rig.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"test-campaign");
        rig.saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,rig.h.id());
        String battle=rig.invite();
        rig.active(battle);
        CoopEncounterRounds.seal(rig.saved,battle,"",rig.a.id(),rig.a.id(),Set.of(rig.a.id(),rig.b.id()),Set.of("npc"));
        rig.a.co.reportUnchangedSurvivor(battle,Set.of("survived-member"));
        rig.deliver(rig.a,rig.h);
        rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
        rig.loss(battle);
        rig.action(battle,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
        rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
        assertTrue(hooks.holds.blocked("npc"));
        return battle;
    }

    @Test
    void unchangedSingletonRejectsScriptConfigBothAtReceiptAndWhenReadingAnOlderSave(){
        for(boolean beforeReceipt:List.of(true,false)){
            try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
                var hooks=new HoldHooks(rig);
                hooks.target.scripted=beforeReceipt;
                prepareSurvivor(rig,hooks);
                var index=(Map<?,?>)rig.saved.get("coop.encounterTargetHolds.v1");
                var oldRow=(List<?>)index.get("npc");
                assertEquals(beforeReceipt?3:4,oldRow.size());
                hooks.target.scripted=true;
                var restored=sector(rig.saved);
                long now=rig.now.get()+1;
                CoopEncounterTargetHolds.clearSavedHolds(restored,now);
                assertTrue(CoopEncounterTargetHolds.pursuits(restored,"new-room",rig.h.id(),rig.a.id(),now).isEmpty());
                assertFalse(CoopEncounterTargetHolds.restored(restored,"npc",hooks.target.api));
                assertFalse(hooks.target.noDespawn);
            }
        }
    }

    @Test
    void lateSurvivorWitnessAfterTheOriginalGraceCannotStartAnotherClock(){
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
            var hooks=new HoldHooks(rig);
            rig.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"test-campaign");
            rig.saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,rig.h.id());
            String battle=rig.invite();
            CoopEncounterRounds.seal(rig.saved,battle,"",rig.a.id(),rig.a.id(),Set.of(rig.a.id(),rig.b.id()),Set.of("npc"));
            finishTacticalReturn(rig,battle);
            rig.h.net.connected.remove(rig.a.id());
            rig.now.set(1_001);
            rig.h.co.tick(null);
            rig.h.net.connected.add(rig.a.id());
            rig.now.set(6_001);
            rig.a.co.reportUnchangedSurvivor(battle,Set.of("survived-member"));
            rig.deliver(rig.a,rig.h);
            var restored=sector(rig.saved);
            CoopEncounterTargetHolds.clearSavedHolds(restored,rig.now.get()+1);
            assertFalse(CoopEncounterTargetHolds.restored(restored,"npc",hooks.target.api));
            assertEquals(Boolean.FALSE,hooks.target.noDespawn);
        }
    }

    @Test
    void aLaterDefeatReceiptDisqualifiesTheSavedSurvivor(){
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
            var hooks=new HoldHooks(rig);
            String battle=prepareSurvivor(rig,hooks);
            CoopEncounterRounds.confirmDefeat(rig.saved,battle,rig.a.id(),"npc",4);
            var restored=sector(rig.saved);
            CoopEncounterTargetHolds.clearSavedHolds(restored,rig.now.get()+1);
            assertTrue(CoopEncounterTargetHolds.releases(restored,"new-room",rig.h.id(),rig.a.id(),rig.now.get()+1).isEmpty());
            assertFalse(CoopEncounterTargetHolds.restored(restored,"npc",hooks.target.api));
        }
    }

    @Test
    void roomHoldsThroughReturnAndReleasesAfterCommittedCampaignResult() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            String battle = rig.invite();
            finishTacticalReturn(rig, battle);
            assertTrue(hooks.holds.blocked("npc"));
            var result = result(rig, battle);
            assertTrue(rig.h.co.campaignResultAllowed(result));
            rig.h.co.campaignResultApplied(battle);
            assertFalse(hooks.holds.blocked("npc"));
            assertFalse(rig.h.co.campaignResultAllowed(result));
        }
    }

    @Test
    void authorityDropRetainsTargetForGraceThenClosesItsLateResult() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            String battle = rig.invite();
            finishTacticalReturn(rig, battle);
            rig.h.net.connected.remove(rig.a.id());
            rig.now.set(1_001);
            rig.h.co.tick(null);
            assertTrue(hooks.holds.blocked("npc"));
            rig.now.set(2_002);
            rig.h.net.connected.add(rig.a.id());
            rig.h.co.tick(null);
            assertTrue(hooks.holds.blocked("npc"));
            rig.h.net.connected.remove(rig.a.id());
            rig.now.set(3_003);
            rig.h.co.tick(null);
            rig.now.set(9_004);
            rig.h.co.tick(null);
            assertFalse(hooks.holds.blocked("npc"));
            rig.h.net.connected.add(rig.a.id());
            assertFalse(rig.h.co.campaignResultAllowed(result(rig, battle)));
        }
    }

    @Test
    void exactNativePartialDamageRestoresSameFleetAndRequiresMatchingGuestSave() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            var original = hooks.target.members.get(0);
            hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
            String round = preparePartialRound(rig);
            var damage = partialDamage();
            rig.a.co.reportPartialSurvivor(round, damage);
            var message = rig.a.net.wire.get(0).m();
            rig.h.co.handle(message.withSenderId(rig.b.id()));
            rig.deliver(rig.a, rig.h);
            assertEquals(2, hooks.target.members.size());
            rig.a.co.reportTargetDefeat(round, "npc", false, damage.lost());
            rig.deliver(rig.a, rig.h);
            assertEquals(2, hooks.target.members.size(), "before the full owner return barrier");
            rig.action(round,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            rig.loss(round);
            rig.action(round,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
            rig.action(round,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
            assertEquals(List.of(original), hooks.target.members);
            assertEquals(0.401f, original.getRepairTracker().getCR());
            assertEquals(0.557f, original.getStatus().getHullFraction());
            assertNull(CoopEncounterRounds.defeat(rig.saved, round, "npc"));
            assertTrue(CoopEncounterRounds.casualties(rig.saved, round, "npc").returnSettled());
            rig.h.co.handle(message);
            assertEquals(List.of(original), hooks.target.members);

            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            var option = CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), now).get(0);
            assertEquals(Set.of(rig.a.id(), rig.b.id()), option.players());
            assertEquals(round, option.round());
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.c.id(), now).isEmpty());
            assertFalse(new CoopEncounterTargetHolds().adopt(loaded, "new", rig.h.id(), rig.a.id(),
                    option, new Fleet("npc").api, now));

            var stage = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), round);
            var guest = new HashMap<String, Object>();
            assertNull(CoopRecoveryOnly.restoredPursuit(guest, "new", rig.h.id(), rig.a.id(), option.id(), "npc"));
            var fingerprint = CoopPursuitDamage.fingerprint(damage.survivors());
            CoopRecoveryOnly.offerNativePursuit(guest, stage, "npc", fingerprint);
            CoopRecoveryOnly.selectNativePursuit(guest, stage, "npc");
            assertEquals(stage, CoopRecoveryOnly.restoredPursuit(guest, "new", rig.h.id(), rig.a.id(), option.id(), "npc"));
            assertEquals(fingerprint, CoopRecoveryOnly.pursuitDamage(guest, stage, "npc"));
            assertNotEquals(CoopEncounterTargetHolds.pursuitId(round, "npc"), option.id());

            hooks.target.scripted = true;
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), now).isEmpty());
            hooks.target.scripted = false;
            original.getStatus().setHullFraction(0.6f);
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), now).isEmpty());
        }
    }

    @Test
    void pursuitDamageFingerprintSurvivesNormalNpcSnapshotQuantization() {
        var source = new Fleet("original");
        source.members.get(0).getRepairTracker().setCR(0.4012f);
        source.members.get(0).getStatus().setHullFraction(0.5567f);
        var mirror = new Fleet("mirror");
        mirror.members.get(0).getRepairTracker().setCR(0.401f);
        mirror.members.get(0).getStatus().setHullFraction(0.557f);
        var original = CoopPursuitDamage.read(source.api, FleetMemberAPI::getId);
        var replicated = CoopPursuitDamage.read(mirror.api, FleetMemberAPI::getId);
        assertEquals(original, replicated);
        assertEquals(CoopPursuitDamage.fingerprint(original), CoopPursuitDamage.fingerprint(replicated));
    }

    @Test
    void mismatchedNativeLossOrUnprovenShipCannotMutateOriginalHeldRoster() {
        for (boolean wrongReceipt : List.of(true, false)) {
            try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
                var hooks = new HoldHooks(rig);
                hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
                if (!wrongReceipt) hooks.target.members.add(Fleet.member("unreported-ship", 0.7f, 1f));
                String round = preparePartialRound(rig);
                var original = List.copyOf(hooks.target.members);
                rig.a.co.reportTargetDefeat(round, "npc", false, Set.of(wrongReceipt ? "different" : "ship-destroyed"));
                rig.a.co.reportPartialSurvivor(round, partialDamage());
                rig.deliver(rig.a, rig.h);
                rig.action(round,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
                rig.loss(round);
                rig.action(round,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
                rig.action(round,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
                assertEquals(original, hooks.target.members);
                assertEquals(1f, original.get(0).getStatus().getHullFraction());
                var loaded = sector(rig.saved);
                CoopEncounterTargetHolds.clearSavedHolds(loaded, rig.now.get());
                assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), rig.now.get()).isEmpty());
            }
        }
    }

    private static CoopPursuitDamage partialDamage() {
        return new CoopPursuitDamage(Set.of("ship-destroyed"), Map.of("survived-member", new CoopPursuitDamage.Ship(401, 557)));
    }

    private static String preparePartialRound(CoopDelegatedBattleCoordinatorTest.Rig rig) {
        rig.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, "test-campaign");
        rig.saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, rig.h.id());
        String round = rig.invite();
        rig.active(round);
        CoopEncounterRounds.seal(rig.saved, round, "", rig.a.id(), rig.a.id(), Set.of(rig.a.id(),rig.b.id()), Set.of("npc"));
        return round;
    }

    @Test
    void restoredPairKeepsBothOriginalHoldsAndAppliesOnlyExactPrimaryLosses() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            var survivor = hooks.target.members.get(0);
            var wingMember = hooks.wing.members.get(0);
            String original = prepareDamagedPair(rig, hooks);
            assertEquals(List.of(survivor), hooks.target.members);
            assertEquals(List.of(wingMember), hooks.wing.members);
            assertEquals(0.401f, survivor.getRepairTracker().getCR());
            assertEquals(0.7f, wingMember.getRepairTracker().getCR());
            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            assertTrue(CoopEncounterTargetHolds.restored(loaded, "npc", hooks.target.api));
            assertTrue(CoopEncounterTargetHolds.restored(loaded, "wing", hooks.wing.api));
            var options = CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), now);
            assertEquals(1, options.size());
            var option = options.get(0);
            assertEquals(original, option.round());
            assertEquals("npc", option.target());
            assertEquals(Set.of(rig.a.id(), rig.b.id()), option.players());
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.c.id(), now).isEmpty());
            var restored = new CoopEncounterTargetHolds();
            assertSame(hooks.wing.api, restored.wingFor(loaded, option));
            assertTrue(restored.adopt(loaded, "new", rig.h.id(), rig.a.id(), option, hooks.target.api, now));
            assertTrue(restored.blocked("npc"));
            assertTrue(restored.blocked("wing"));
            restored.release(option.encounter(), now);
            assertTrue(CoopEncounterTargetHolds.restored(loaded, "npc", hooks.target.api));
            assertTrue(CoopEncounterTargetHolds.restored(loaded, "wing", hooks.wing.api));
            assertTrue(restored.adopt(loaded, "new", rig.h.id(), rig.a.id(), option, hooks.target.api, now));
            restored.commitAdopted(option.target(), option.id());
            assertFalse(CoopEncounterTargetHolds.restored(loaded, "npc", hooks.target.api));
            assertFalse(CoopEncounterTargetHolds.restored(loaded, "wing", hooks.wing.api));
            restored.release(option.encounter(), now);
            assertNull(hooks.target.ai);
            assertNull(hooks.wing.ai);

            var receipt = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), original);
            var guest = new HashMap<String, Object>();
            var state = pairWitness(hooks).wing();
            CoopRecoveryOnly.offerNativePursuit(guest, receipt, "npc", state.fingerprint(), state);
            CoopRecoveryOnly.selectNativePursuit(guest, receipt, "npc");
            assertEquals(receipt, CoopRecoveryOnly.restoredPursuit(guest, "new", rig.h.id(), rig.a.id(), option.id(), "npc"));
            assertEquals(state, CoopRecoveryOnly.pursuitWing(guest, receipt, "npc"));
        }
    }

    @Test
    void restoredPairRejectsNewAliasOfEitherEngineBeforeAtomicAdoption() {
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig()){
            var hooks=new HoldHooks(rig);
            prepareDamagedPair(rig,hooks);
            var loaded=sector(rig.saved);
            long now=rig.now.get()+1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded,now);
            var option=CoopEncounterTargetHolds.pursuits(loaded,"new",rig.h.id(),rig.a.id(),now).get(0);
            var rival=new CoopEncounterTargetHolds();
            var leader=new Fleet("other-root");
            assertTrue(rival.hold(loaded,"rival","other",leader.api));
            for(String raw:List.of("npc","wing")){
                var alias=new Fleet(raw);
                var extra=new Fleet("unrelated");
                var members=new LinkedHashMap<String,CampaignFleetAPI>();
                members.put("extra",extra.api);
                members.put("fresh-token",alias.api);
                assertFalse(rival.holdSupportingFleets(loaded,"rival",members),raw);
                assertFalse(rival.blocked("extra"));
                assertNull(extra.ai);
                assertNull(alias.ai);
                assertTrue(rival.blocked("other"));
                assertTrue(CoopEncounterTargetHolds.restored(loaded,raw,alias.api));
            }
            assertFalse(rival.adopt(loaded,"new",rig.h.id(),rig.b.id(),option,hooks.target.api,now));
            assertTrue(rival.adopt(loaded,"new",rig.h.id(),rig.a.id(),option,hooks.target.api,now));
            rival.release("rival",now);
            assertTrue(rival.blocked("npc"));
            assertTrue(rival.blocked("wing"));
            assertFalse(rival.adopt(loaded,"new",rig.h.id(),rig.a.id(),option,hooks.target.api,now));
            rival.commitAdopted(option.target(),option.id());
            rival.release(option.encounter(),now);
            assertFalse(rival.blocked("npc"));
            assertFalse(rival.blocked("wing"));
        }
    }

    @Test
    void changedSupportingFleetDisqualifiesBothRestoredHolds() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            prepareDamagedPair(rig, hooks);
            hooks.wing.members.get(0).getStatus().setHullFraction(0.9f);
            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), now).isEmpty());
            assertFalse(CoopEncounterTargetHolds.restored(loaded, "npc", hooks.target.api));
            assertFalse(CoopEncounterTargetHolds.restored(loaded, "wing", hooks.wing.api));
            assertNull(hooks.target.ai);
            assertNull(hooks.wing.ai);
        }
    }

    @Test
    void supportingLossNeedsItsOwnSettledJournalBeforeEitherOriginalRosterChanges() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            var original = hooks.target.members.get(0);
            var escort = hooks.wing.members.get(0);
            hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
            hooks.wing.members.add(Fleet.member("escort-destroyed", 0.6f, 1f));
            String battle = preparePartialRound(rig);
            rig.a.co.reportNativeWing(battle, "wing");
            rig.deliver(rig.a, rig.h);
            assertEquals(Set.of("npc", "wing"), CoopEncounterRounds.get(rig.saved, battle).targets());
            var primaryHit = partialDamage();
            var escortHit = new CoopPursuitDamage(Set.of("escort-destroyed"),
                    Map.of(escort.getId(), new CoopPursuitDamage.Ship(390, 569)));
            var wing = new CoopEncounterTargetHolds.PursuitWing("wing", CoopPursuitDamage.fingerprint(primaryHit.survivors()),
                    CoopPursuitDamage.fingerprint(escortHit.survivors()));
            var evidence = new CoopPursuitPair(wing, primaryHit.survivors().keySet(), primaryHit, escortHit);
            assertEquals(evidence, CoopPursuitPair.parse(evidence.wire()));
            rig.a.co.reportTargetDefeat(battle, "npc", false, primaryHit.lost());
            rig.a.co.reportPursuitPair(battle, evidence);
            rig.deliver(rig.a, rig.h);
            rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            rig.loss(battle);
            rig.action(battle,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
            rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
            assertEquals(2, hooks.target.members.size());
            assertEquals(2, hooks.wing.members.size());
            assertNull(CoopEncounterRounds.casualties(rig.saved, battle, "wing"));

            rig.a.co.reportWingCasualties(battle, "wing", escortHit.lost());
            rig.deliver(rig.a, rig.h);
            assertEquals(List.of(original), hooks.target.members);
            assertEquals(List.of(escort), hooks.wing.members);
            assertEquals(0.390f, escort.getRepairTracker().getCR());
            assertEquals(0.569f, escort.getStatus().getHullFraction());
            var support = CoopEncounterRounds.casualties(rig.saved, battle, "wing");
            assertTrue(support.returnSettled());
            assertEquals(Set.of("escort-destroyed"), support.memberIds());
            assertEquals(Set.of("ship-destroyed"), CoopEncounterRounds.casualties(rig.saved, battle, "npc").memberIds());
            writeLegacyPairRow(rig.saved);

            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            assertTrue(CoopEncounterTargetHolds.restored(loaded, "wing", hooks.wing.api));
            assertEquals(1, CoopEncounterTargetHolds.pursuits(loaded, "new", rig.h.id(), rig.a.id(), now).size());
        }
    }

    @Test
    void savedDamagedPairStillLoadsItsLegacySingleWingFormat() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            String round = prepareDamagedPair(rig, hooks);
            writeLegacyPairRow(rig.saved);
            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            var option = CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).get(0);
            var proof = pairWitness(hooks).wing();
            assertEquals(CoopEncounterTargetHolds.pursuitId(round, "npc", proof.fingerprint()), option.id());
            assertSame(hooks.wing.api, new CoopEncounterTargetHolds().wingFor(loaded, option));
        }
    }

    @SuppressWarnings("unchecked")
    private static void writeLegacyPairRow(Map<String, Object> data) {
        var index = (Map<String, List<Object>>)data.get("coop.encounterTargetHolds.v1");
        var row = index.get("npc");
        var raw = new LinkedHashMap<>(coop.net.CoopJson.parseObject((String)row.get(3)));
        var wings = (List<?>)raw.remove("wings");
        raw.put("wing", wings.get(0));
        var lost = (Map<String, List<?>>)raw.get("wingLosses");
        raw.put("wingLosses", lost.getOrDefault("wing", List.of()));
        row.set(3, coop.compat.CoopNexCommandLedger.json(raw));
    }

    @Test
    void sixOriginalOpponentsRestoreOnlyAfterIndependentSupportingLossesSettle() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            String fourthId = "第四支舰队".repeat(100);
            String fifthId = "第五支舰队".repeat(100);
            var fourth = new Fleet(fourthId);
            var fifth = new Fleet(fifthId);
            var hooks = new HoldHooks(rig, Map.of(fourthId, fourth, fifthId, fifth));
            var main = hooks.target.members.get(0);
            var first = hooks.wing.members.get(0);
            var second = hooks.reinforcement.members.get(0);
            var third = hooks.reserve.members.get(0);
            hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
            hooks.wing.members.add(Fleet.member("wing-loss", 0.6f, 1f));
            hooks.reinforcement.members.add(Fleet.member("reinforcement-loss", 0.6f, 1f));
            String battle = preparePartialRound(rig);
            var opponentIds = Set.of("wing", "reinforcement", "reserve", fourthId, fifthId);
            rig.a.co.reportNativeWings(battle, opponentIds);
            rig.deliver(rig.a, rig.h);
            assertEquals(Set.of("npc", "wing", "reinforcement", "reserve", fourthId, fifthId),
                    CoopEncounterRounds.get(rig.saved, battle).targets());
            var hit = partialDamage();
            var firstHit = new CoopPursuitDamage(Set.of("wing-loss"), Map.of(first.getId(), new CoopPursuitDamage.Ship(301, 641)));
            var secondHit = new CoopPursuitDamage(Set.of("reinforcement-loss"), Map.of(second.getId(), new CoopPursuitDamage.Ship(310, 520)));
            String primaryState = CoopPursuitDamage.fingerprint(hit.survivors());
            var wings = List.of(
                    new CoopEncounterTargetHolds.PursuitWing("reserve", primaryState,
                            CoopPursuitDamage.fingerprint(CoopPursuitDamage.read(hooks.reserve.api, FleetMemberAPI::getId))),
                    new CoopEncounterTargetHolds.PursuitWing(fourthId, primaryState,
                            CoopPursuitDamage.fingerprint(CoopPursuitDamage.read(fourth.api, FleetMemberAPI::getId))),
                    new CoopEncounterTargetHolds.PursuitWing(fifthId, primaryState,
                            CoopPursuitDamage.fingerprint(CoopPursuitDamage.read(fifth.api, FleetMemberAPI::getId))),
                    new CoopEncounterTargetHolds.PursuitWing("wing", primaryState, CoopPursuitDamage.fingerprint(firstHit.survivors())),
                    new CoopEncounterTargetHolds.PursuitWing("reinforcement", primaryState, CoopPursuitDamage.fingerprint(secondHit.survivors())));
            var group = new CoopPursuitPair(wings, hit.survivors().keySet(), hit, Map.of("wing", firstHit, "reinforcement", secondHit));
            assertEquals(group, CoopPursuitPair.parse(group.wire()));
            rig.a.co.reportTargetDefeat(battle, "npc", false, hit.lost());
            rig.a.co.reportWingCasualties(battle, "wing", firstHit.lost());
            rig.a.co.reportPursuitPair(battle, group);
            rig.deliver(rig.a, rig.h);
            rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            rig.loss(battle);
            rig.action(battle,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
            rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
            assertEquals(2, hooks.target.members.size());
            assertEquals(2, hooks.wing.members.size());
            assertEquals(2, hooks.reinforcement.members.size());
            rig.a.co.reportWingCasualties(battle, "reinforcement", secondHit.lost());
            rig.deliver(rig.a, rig.h);
            assertEquals(List.of(main), hooks.target.members);
            assertEquals(List.of(first), hooks.wing.members);
            assertEquals(List.of(second), hooks.reinforcement.members);
            assertEquals(List.of(third), hooks.reserve.members);
            assertEquals(0.301f, first.getRepairTracker().getCR());
            assertEquals(0.520f, second.getStatus().getHullFraction());

            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            var option = CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).get(0);
            assertEquals(CoopEncounterTargetHolds.pursuitId(battle, "npc", CoopEncounterTargetHolds.groupFingerprint(wings)), option.id());
            for (String id : opponentIds) assertTrue(CoopEncounterTargetHolds.restored(loaded, id, null));
            var receipt = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), battle);
            var guest = new HashMap<String, Object>();
            CoopRecoveryOnly.offerNativeGroup(guest, receipt, "npc", CoopEncounterTargetHolds.groupFingerprint(wings), wings);
            assertEquals(group.wings(), CoopRecoveryOnly.pursuitWings(guest, receipt, "npc"));
            assertEquals(receipt, CoopRecoveryOnly.restoredPursuit(guest, "next", rig.h.id(), rig.a.id(), option.id(), "npc"));
        }
    }

    @Test
    void liveNativeOppositionLocksHostileWingWithoutFreezingAnAlliedNpc() throws Exception {
        var previousSector = Global.getSector();
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            var round = preparePartialRound(rig);
            var bridge = CoopDelegatedBattleCoordinatorTest.bridge(rig.a, rig.now);
            CoopDelegatedBattleCoordinatorTest.set(bridge, "localBattleId", round);
            var npcIds = (List<String>)CoopDelegatedBattleCoordinatorTest.get(bridge, "localBattleNpcFleetIds");
            var primary = mirroredNativeFleet("npc", hooks.target);
            var wing = mirroredNativeFleet("wing", hooks.wing);
            var ally = mirroredNativeFleet("reserve", hooks.reserve);
            var enemies = new ArrayList<>(List.of(primary, wing, ally));
            var nativeBattle = new BattleAPI[1];
            var player = api(CampaignFleetAPI.class, (method, args) -> method.equals("getBattle") ? nativeBattle[0] : null);
            nativeBattle[0] = api(BattleAPI.class, (method, args) -> switch (method) {
                case "getPlayerSide" -> List.of(player, ally);
                case "getNonPlayerSide" -> enemies;
                default -> null;
            });
            Global.setSector(api(SectorAPI.class, (method, args) -> switch (method) {
                case "getPlayerFleet" -> player;
                case "getPersistentData" -> rig.saved;
                default -> null;
            }));
            var publish = CoopBattleBridge.class.getDeclaredMethod("publishOriginalNativeWing");
            publish.setAccessible(true);

            npcIds.addAll(List.of("npc", "wing", "reserve"));
            publish.invoke(bridge);
            rig.deliver(rig.a, rig.h);
            assertFalse(hooks.holds.blocked("wing"));
            assertFalse(hooks.holds.blocked("reserve"));

            enemies.remove(ally);
            npcIds.remove("reserve");
            publish.invoke(bridge);
            rig.deliver(rig.a, rig.h);
            assertTrue(hooks.holds.blocked("wing"));
            assertFalse(hooks.holds.blocked("reserve"));
            assertEquals(Set.of("npc", "wing"), CoopEncounterRounds.get(rig.saved, round).targets());
        } finally {
            Global.setSector(previousSector);
        }
    }

    private static CampaignFleetAPI mirroredNativeFleet(String id, Fleet fleet) {
        var memory = api(MemoryAPI.class, (method, args) -> switch (method) {
            case "contains" -> "$coopNpcFleetId".equals(args[0]);
            case "get" -> "$coopNpcFleetId".equals(args[0]) ? id : null;
            default -> null;
        });
        var data = api(FleetDataAPI.class, (method, args) -> switch (method) {
            case "getNumMembers" -> fleet.members.size();
            case "getMembersListCopy" -> List.copyOf(fleet.members);
            default -> null;
        });
        return api(CampaignFleetAPI.class, (method, args) -> switch (method) {
            case "getId" -> id;
            case "getMemoryWithoutUpdate" -> memory;
            case "getFleetData" -> data;
            default -> null;
        });
    }

    @Test
    void alliedNativeIdentityAndDamageMustStillMatchTheHostOriginalAfterReload() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
            var battle = preparePartialRound(rig);
            rig.a.co.reportNativeWing(battle, "wing");
            rig.deliver(rig.a, rig.h);
            var damage = partialDamage();
            var witness = pairWitness(hooks);
            var allies = Map.of("reserve",
                    CoopPursuitDamage.fingerprint(CoopPursuitDamage.read(hooks.reserve.api, FleetMemberAPI::getId)));
            var group = new CoopPursuitPair(witness.wings(), witness.primaryRoster(), damage, Map.of(), allies);
            assertEquals(group, CoopPursuitPair.parse(group.wire()));
            rig.a.co.reportTargetDefeat(battle, "npc", false, damage.lost());
            rig.a.co.reportPursuitPair(battle, group);
            rig.deliver(rig.a, rig.h);
            rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
            rig.loss(battle);
            rig.action(battle,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
            rig.action(battle,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);

            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            var option = CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).get(0);
            var fingerprint = CoopEncounterTargetHolds.groupFingerprint(group.wings(), allies);
            assertEquals(CoopEncounterTargetHolds.pursuitId(battle, "npc", fingerprint), option.id());
            assertFalse(hooks.holds.blocked("reserve"), "the original ally keeps advancing on the host");
            assertEquals(Set.of("npc", "wing"), CoopEncounterRounds.get(rig.saved, battle).targets());

            var stage = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), battle);
            var guest = new HashMap<String, Object>();
            CoopRecoveryOnly.offerNativeGroup(guest, stage, "npc", fingerprint, group.wings(), allies);
            CoopRecoveryOnly.selectNativePursuit(guest, stage, "npc");
            assertEquals(stage, CoopRecoveryOnly.restoredPursuit(guest, "next", rig.h.id(), rig.a.id(), option.id(), "npc"));
            assertEquals(allies, CoopRecoveryOnly.pursuitAllies(guest, stage, "npc"));
            assertTrue(CoopRecoveryOnly.pursuitAllies(guest, stage, "wing").isEmpty());

            hooks.reserve.members.get(0).getStatus().setHullFraction(0.80f);
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).isEmpty());
        }
    }

    @Test
    void aDamagedOriginalAllyCanResumeOnlyAfterItsSeparateOutcomeSettlesAndAllStateStillMatches() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            hooks.reserve.members.add(Fleet.member("lost-ally", 0.6f, 1f));
            var originalAlly = CoopNativeAllyLoss.read(hooks.reserve.api, FleetMemberAPI::getId);
            var survivingAlly = hooks.reserve.members.get(0);
            var after = new CoopNativeAllyLoss.Fleet(
                    Map.of(survivingAlly.getId(), new CoopNativeAllyLoss.Ship(0.43f, 0.75f, 5, 1)), 21, 2);
            var alliedOutcome = new CoopNativeAllyLoss.Outcome(after, Set.of("lost-ally"));
            String battle = preparePartialRound(rig);
            describeNativeOpponents(rig, battle, rig.a.id(), "npc");
            rig.a.co.reportNativeAlly(battle, "reserve", originalAlly.fingerprint());
            rig.deliver(rig.a, rig.h);
            var enemies = CoopPursuitDamage.read(hooks.target.api, FleetMemberAPI::getId);
            String primaryState = CoopPursuitDamage.fingerprint(enemies);
            var allies = Map.of("reserve", after.fingerprint());
            var proof = new CoopPursuitPair(List.of(), enemies.keySet(), null, Map.of(), allies, primaryState);
            rig.a.co.reportPursuitPair(battle, proof);
            rig.deliver(rig.a, rig.h);
            finishFixtureReturn(rig, battle);
            assertEquals(0, hooks.recoverablePairs, "a remote digest cannot authorize an allied state change");
            assertEquals(originalAlly, CoopNativeAllyLoss.read(hooks.reserve.api, FleetMemberAPI::getId));

            rig.a.co.reportNativeAllyOutcome(battle, "reserve", alliedOutcome);
            rig.deliver(rig.a, rig.h);
            assertEquals(after, CoopNativeAllyLoss.read(hooks.reserve.api, FleetMemberAPI::getId));
            assertEquals(List.of(survivingAlly), hooks.reserve.members);
            assertTrue(hooks.recoverablePairs > 0);
            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            var option = CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).get(0);
            var fingerprint = CoopEncounterTargetHolds.groupFingerprint(List.of(), allies, primaryState);
            assertEquals(CoopEncounterTargetHolds.pursuitId(battle, "npc", fingerprint), option.id());
            String nonce = "11111111-3333-4444-5555-666666666666";
            var query = new CoopNativeAllyPreparation.RestoredQuery(battle, option.id(), "npc", "reserve", nonce);
            assertEquals(after, CoopEncounterTargetHolds.restoredNativeAllyState(
                    loaded, "next", rig.h.id(), rig.a.id(), query, now));
            assertNull(CoopEncounterTargetHolds.restoredNativeAllyState(
                    loaded, "next", rig.h.id(), rig.b.id(), query, now));
            assertNull(CoopEncounterTargetHolds.restoredNativeAllyState(
                    loaded, rig.h.session.sessionId(), rig.h.id(), rig.a.id(), query, now));
            assertNull(CoopEncounterTargetHolds.restoredNativeAllyState(
                    loaded, "next", rig.h.id(), rig.a.id(),
                    new CoopNativeAllyPreparation.RestoredQuery(battle, nonce, "npc", "reserve", nonce), now));
            var guest = new HashMap<String, Object>();
            var receipt = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), battle);
            CoopRecoveryOnly.offerNativeGroup(guest, receipt, "npc", fingerprint, List.of(), allies, primaryState);
            assertEquals(receipt, CoopRecoveryOnly.restoredPursuit(guest, "next", rig.h.id(), rig.a.id(), option.id(), "npc"));
            assertEquals(allies, CoopRecoveryOnly.pursuitAllies(guest, receipt, "npc"));
            survivingAlly.getCrewComposition().setCrew(4);
            assertNull(CoopEncounterTargetHolds.restoredNativeAllyState(
                    loaded, "next", rig.h.id(), rig.a.id(), query, now));
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).isEmpty());
        }
    }

    @Test
    void aSingleOriginalOpponentCanRestoreWithItsUnchangedAllyAndExactEnemyLosses() {
        for (boolean partial : List.of(false, true)) {
            try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
                var hooks = new HoldHooks(rig);
                var survivor = hooks.target.members.get(0);
                var damage = partial ? partialDamage() : null;
                if (partial) hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
                String battle = preparePartialRound(rig);
                describeNativeOpponents(rig, battle, rig.c.id(), "npc,wing");
                describeNativeOpponents(rig, battle, rig.a.id(), "npc");
                var allies = Map.of("reserve", CoopPursuitDamage.fingerprint(
                        CoopPursuitDamage.read(hooks.reserve.api, FleetMemberAPI::getId)));
                var remaining = damage == null ? CoopPursuitDamage.read(hooks.target.api, FleetMemberAPI::getId) : damage.survivors();
                String state = CoopPursuitDamage.fingerprint(remaining);
                var witness = new CoopPursuitPair(List.of(), remaining.keySet(), damage, Map.of(), allies, state);
                assertEquals(witness, CoopPursuitPair.parse(witness.wire()));
                assertThrows(IllegalArgumentException.class,
                        () -> new CoopPursuitPair(List.of(), remaining.keySet(), damage, Map.of(), Map.of(), state));
                if (partial) rig.a.co.reportTargetDefeat(battle, "npc", false, damage.lost());
                rig.a.co.reportPursuitPair(battle, witness);
                rig.deliver(rig.a, rig.h);
                finishFixtureReturn(rig, battle);

                var loaded = sector(rig.saved);
                long now = rig.now.get() + 1;
                CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
                var option = CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).get(0);
                var combined = CoopEncounterTargetHolds.groupFingerprint(List.of(), allies, state);
                assertEquals(CoopEncounterTargetHolds.pursuitId(battle, "npc", combined), option.id());
                assertEquals(List.of(survivor), hooks.target.members);
                assertEquals(Set.of("npc"), CoopEncounterRounds.get(rig.saved, battle).targets());
                assertFalse(hooks.holds.blocked("reserve"));

                var guest = new HashMap<String, Object>();
                var receipt = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), battle);
                CoopRecoveryOnly.offerNativeGroup(guest, receipt, "npc", combined, List.of(), allies, state);
                CoopRecoveryOnly.selectNativePursuit(guest, receipt, "npc");
                assertEquals(receipt, CoopRecoveryOnly.restoredPursuit(guest, "next", rig.h.id(), rig.a.id(), option.id(), "npc"));
                assertEquals(state, CoopRecoveryOnly.pursuitPrimaryState(guest, receipt, "npc"));
                assertEquals(allies, CoopRecoveryOnly.pursuitAllies(guest, receipt, "npc"));
                hooks.reserve.members.get(0).getStatus().setHullFraction(0.75f);
                assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).isEmpty());
            }
        }
    }

    @Test
    void aSettledOriginalAllyCanBeAbsentButCannotRespawnOrMoveElsewhereBeforePursuit() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            var originalAlly = CoopNativeAllyLoss.read(hooks.reserve.api, FleetMemberAPI::getId);
            var after = new CoopNativeAllyLoss.Fleet(Map.of(), 2, 0);
            var total = new CoopNativeAllyLoss.Outcome(after, originalAlly.members().keySet());
            String battle = preparePartialRound(rig);
            describeNativeOpponents(rig, battle, rig.a.id(), "npc");
            rig.a.co.reportNativeAlly(battle, "reserve", originalAlly.fingerprint());
            rig.deliver(rig.a, rig.h);
            var enemies = CoopPursuitDamage.read(hooks.target.api, FleetMemberAPI::getId);
            String primaryState = CoopPursuitDamage.fingerprint(enemies);
            var allies = Map.of("reserve", CoopNativeAllyLoss.terminalFingerprint(after));
            var proof = new CoopPursuitPair(List.of(), enemies.keySet(), null, Map.of(), allies, primaryState);
            assertEquals(proof, CoopPursuitPair.parse(proof.wire()));
            rig.a.co.reportPursuitPair(battle, proof);
            rig.deliver(rig.a, rig.h);
            finishFixtureReturn(rig, battle);
            assertEquals(0, hooks.recoverablePairs, "an alleged absence cannot replace a native total loss");
            rig.a.co.reportNativeAllyOutcome(battle, "reserve", total);
            rig.deliver(rig.a, rig.h);
            assertTrue(hooks.reserve.despawning);
            assertTrue(hooks.reserve.members.isEmpty());

            long now = rig.now.get() + 1;
            var loaded = sector(rig.saved, List.of(hooks.target.location));
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            var option = CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).get(0);
            var fingerprint = CoopEncounterTargetHolds.groupFingerprint(List.of(), allies, primaryState);
            assertEquals(CoopEncounterTargetHolds.pursuitId(battle, "npc", fingerprint), option.id());
            var guest = new HashMap<String, Object>();
            var receipt = new CoopRecoveryOnly.Stage(rig.h.session.sessionId(), rig.h.id(), rig.a.id(), battle);
            CoopRecoveryOnly.offerNativeGroup(guest, receipt, "npc", fingerprint, List.of(), allies, primaryState);
            assertEquals(receipt, CoopRecoveryOnly.restoredPursuit(guest, "next", rig.h.id(), rig.a.id(), option.id(), "npc"));
            assertTrue(CoopNativeAllyLoss.survivingAllyStates(CoopRecoveryOnly.pursuitAllies(guest, receipt, "npc")).isEmpty());
            assertEquals(Set.of("reserve"), CoopNativeAllyLoss.terminalAllyIds(CoopRecoveryOnly.pursuitAllies(guest, receipt, "npc")));
            var terminalQuery = new CoopNativeAllyPreparation.RestoredQuery(battle, option.id(), "npc", "reserve", "1".repeat(36));
            assertNull(CoopEncounterTargetHolds.restoredNativeAllyState(
                    loaded, "next", rig.h.id(), rig.a.id(), terminalQuery, now));

            var replacement = new Fleet("reserve");
            var foreignLocation = api(LocationAPI.class, (method, args) -> method.equals("getFleets") ? List.of(replacement.api) : null);
            replacement.location = foreignLocation;
            var remarshalled = sector(rig.saved, List.of(hooks.target.location, foreignLocation));
            assertTrue(CoopEncounterTargetHolds.pursuits(remarshalled, "next", rig.h.id(), rig.a.id(), now).isEmpty());
            assertTrue(CoopEncounterTargetHolds.pursuits(sector(rig.saved), "next", rig.h.id(), rig.a.id(), now).isEmpty(),
                    "unreadable world never proves an original ally is gone");
        }
    }

    @Test
    void aReportedSecondOpponentCannotBeRemovedByASingletonPursuitReceipt() {
        try (var rig = new CoopDelegatedBattleCoordinatorTest.Rig()) {
            var hooks = new HoldHooks(rig);
            String battle = preparePartialRound(rig);
            describeNativeOpponents(rig, battle, rig.a.id(), "npc,wing");
            var allies = Map.of("reserve", CoopPursuitDamage.fingerprint(
                    CoopPursuitDamage.read(hooks.reserve.api, FleetMemberAPI::getId)));
            var remaining = CoopPursuitDamage.read(hooks.target.api, FleetMemberAPI::getId);
            var witness = new CoopPursuitPair(List.of(), remaining.keySet(), null, Map.of(), allies,
                    CoopPursuitDamage.fingerprint(remaining));
            rig.a.co.reportPursuitPair(battle, witness);
            rig.deliver(rig.a, rig.h);
            finishFixtureReturn(rig, battle);
            var loaded = sector(rig.saved);
            long now = rig.now.get() + 1;
            CoopEncounterTargetHolds.clearSavedHolds(loaded, now);
            assertTrue(CoopEncounterTargetHolds.pursuits(loaded, "next", rig.h.id(), rig.a.id(), now).isEmpty());
        }
    }

    private static void describeNativeOpponents(CoopDelegatedBattleCoordinatorTest.Rig rig, String battle,
                                                String reporter, String opponents) {
        var begin = CoopMessages.battleBegin(rig.h.session.sessionId(), rig.a.net.nextSeq(), rig.now.get(),
                battle, reporter, "location", "enemy", opponents, CoopMessages.BattleKind.PLAYER).withSenderId(reporter);
        rig.h.co.presence(begin);
    }

    private static void finishFixtureReturn(CoopDelegatedBattleCoordinatorTest.Rig rig, String battle) {
        rig.action(battle, rig.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
        rig.loss(battle);
        rig.action(battle, rig.b, CoopMessages.BattleTransitionAction.RETURN_READY);
        rig.action(battle, rig.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
    }

    private static String prepareDamagedPair(CoopDelegatedBattleCoordinatorTest.Rig rig, HoldHooks hooks) {
        hooks.target.members.add(Fleet.member("ship-destroyed", 0.6f, 1f));
        String round = preparePartialRound(rig);
        rig.a.co.reportNativeWing(round, "wing");
        var original = rig.a.net.wire.get(0).m();
        rig.h.co.handle(new CoopMessages.Message(original.type(), original.sessionId(), original.seq(),
                original.sentAtMillis(), original.payloadJson(), rig.c.id()));
        assertFalse(hooks.holds.blocked("wing"));
        rig.deliver(rig.a, rig.h);
        assertTrue(hooks.holds.blocked("wing"));
        rig.a.co.reportTargetDefeat(round, "npc", false, Set.of("ship-destroyed"));
        var pair = pairWitness(hooks);
        assertEquals(pair, CoopPursuitPair.parse(pair.wire()));
        rig.a.co.reportPursuitPair(round, pair);
        rig.deliver(rig.a, rig.h);
        assertEquals(2, hooks.target.members.size());
        rig.action(round,rig.a,CoopMessages.BattleTransitionAction.RETURN_BEGIN);
        rig.loss(round);
        rig.action(round,rig.b,CoopMessages.BattleTransitionAction.RETURN_READY);
        rig.action(round,rig.a,CoopMessages.BattleTransitionAction.RETURN_COMMIT);
        return round;
    }

    private static CoopPursuitPair pairWitness(HoldHooks hooks) {
        var damage = partialDamage();
        var wing = new CoopEncounterTargetHolds.PursuitWing("wing", CoopPursuitDamage.fingerprint(damage.survivors()),
                CoopPursuitDamage.fingerprint(CoopPursuitDamage.read(hooks.wing.api, FleetMemberAPI::getId)));
        return new CoopPursuitPair(wing, damage.survivors().keySet(), damage);
    }

    private static CoopMessages.Message result(CoopDelegatedBattleCoordinatorTest.Rig rig, String battle) {
        return CoopMessages.battleResult(rig.h.session.sessionId(), 1, 1, battle, rig.a.id(), "WIN", 4, "")
                .withSenderId(rig.a.id());
    }

    private static void finishTacticalReturn(CoopDelegatedBattleCoordinatorTest.Rig rig, String battle) {
        rig.active(battle);
        rig.action(battle, rig.a, CoopMessages.BattleTransitionAction.RETURN_BEGIN);
        rig.loss(battle);
        rig.action(battle, rig.b, CoopMessages.BattleTransitionAction.RETURN_READY);
        rig.action(battle, rig.a, CoopMessages.BattleTransitionAction.RETURN_COMMIT);
    }

    private static SectorAPI sector(Map<String, Object> save) {
        return sector(save, null);
    }

    private static SectorAPI sector(Map<String, Object> save, List<LocationAPI> locations) {
        return api(SectorAPI.class, (method, args) -> switch (method) {
            case "getPersistentData" -> save;
            case "getAllLocations" -> locations;
            default -> null;
        });
    }

    private static final class HoldHooks extends CoopDelegatedBattleCoordinatorTest.End {
        final CoopDelegatedBattleCoordinatorTest.Rig rig;
        final CoopEncounterTargetHolds holds = new CoopEncounterTargetHolds();
        final SectorAPI sector;
        final Fleet target = new Fleet("npc");
        final Fleet wing = new Fleet("wing");
        final Fleet reinforcement = new Fleet("reinforcement");
        final Fleet reserve = new Fleet("reserve");
        final Map<String, Fleet> fleets = new LinkedHashMap<>();
        CoopNativeAllyLoss.Fleet registeredAlly;
        final CoopNativeAllyLoss.TerminalDespawn terminalAlly = new CoopNativeAllyLoss.TerminalDespawn();
        int recoverablePairs;

        HoldHooks(CoopDelegatedBattleCoordinatorTest.Rig rig) {
            this(rig, Map.of());
        }

        HoldHooks(CoopDelegatedBattleCoordinatorTest.Rig rig, Map<String, Fleet> extra) {
            this.rig = rig;
            fleets.putAll(Map.of("npc", target, "wing", wing, "reinforcement", reinforcement, "reserve", reserve));
            fleets.putAll(extra);
            var sharedLocation = api(LocationAPI.class, (method, args) -> {
                if (method.equals("getFleets")) return fleets.values().stream().map(fleet -> fleet.registered).toList();
                var fleet = method.equals("getEntityById") ? fleets.get(args[0]) : null;
                return fleet == null ? null : fleet.registered;
            });
            sector = sector(rig.saved, List.of(sharedLocation));
            for (var fleet : fleets.values()) fleet.location = sharedLocation;
            rig.h.co = new CoopDelegatedBattleCoordinator(rig.h.net, rig.h.session, rig.now::get, this);
        }

        @Override public boolean validInitialTarget(String encounter,String id) {
            return holds.validInitial(sector,encounter,id,target.api);
        }
        @Override public boolean holdTarget(String encounter, String id) {
            return holds.hold(sector, encounter, id, target.api);
        }

        @Override public boolean holdPursuitWings(CoopDelegatedBattleCoordinator.Binding binding,
                                                 String encounter, Set<String> secondary) {
            var group = new LinkedHashMap<String, CampaignFleetAPI>();
            for (String id : secondary) {
                var fleet = fleets.get(id);
                if (fleet == null) return false;
                group.put(id, fleet.api);
            }
            return holds.holdSupportingFleets(sector, encounter, group);
        }

        @Override public boolean attachActivePursuitWings(CoopDelegatedBattleCoordinator.Binding binding, Set<String> secondary) {
            return CoopEncounterRounds.includePursuitWings(rig.saved, binding.battleId(), binding.authority(),
                    binding.target(), secondary);
        }

        @Override public boolean holdPursuitWing(CoopDelegatedBattleCoordinator.Binding binding,
                                                String encounter, String secondary) {
            return secondary.equals("wing") && holds.hold(sector, encounter, secondary, wing.api);
        }

        @Override public boolean attachActivePursuitWing(CoopDelegatedBattleCoordinator.Binding binding, String secondary) {
            return CoopEncounterRounds.includePursuitWing(rig.saved, binding.battleId(), binding.authority(),
                    binding.target(), secondary);
        }

        @Override public void roundPursuitWingCasualties(CoopDelegatedBattleCoordinator.Binding binding, String secondary,
                                                        Set<String> members) {
            CoopEncounterRounds.confirmCasualties(rig.saved, binding.battleId(), binding.authority(),
                    secondary, rig.now.get(), members);
        }

        @Override public void roundPursuitWingSettlement(CoopDelegatedBattleCoordinator.Binding binding, String secondary) {
            CoopEncounterRounds.settleCasualtyReturn(rig.saved, binding.battleId(), binding.authority(), secondary);
        }

        @Override public boolean recoverablePair(CoopDelegatedBattleCoordinator.Binding binding,
                                                 String encounter, CoopPursuitPair pair, long expires) {
            recoverablePairs++;
            return holds.rememberPair(encounter, binding.target(), binding.battleId(),
                    rig.h.session.sessionId(), rig.h.id(), binding.authority(), pair, rig.now.get(), expires);
        }

        @Override public boolean holdNativeAlly(CoopDelegatedBattleCoordinator.Binding binding, String id, String baseline) {
            if (!"reserve".equals(id)) return false;
            var original = CoopNativeAllyLoss.read(reserve.api, FleetMemberAPI::getId);
            if (!original.fingerprint().equals(baseline)) return false;
            registeredAlly = original;
            return true;
        }

        @Override public boolean applyNativeAlly(CoopDelegatedBattleCoordinator.Binding binding, String id,
                                                 CoopNativeAllyLoss.Outcome outcome) {
            if (!"reserve".equals(id) || registeredAlly == null) return false;
            return outcome.destroyed() ? terminalAlly.apply(reserve.api, registeredAlly, outcome)
                    : CoopNativeAllyLoss.reconcile(reserve.api, registeredAlly, outcome);
        }

        @Override public void releaseTargets(String encounter) { holds.release(encounter); }
        @Override public void abandonSavedSurvivor(String encounter) { holds.forgetSurvivor(encounter); }
        @Override public void recoverableSurvivor(CoopDelegatedBattleCoordinator.Binding binding,String encounter,Set<String> roster,long expires){
            holds.rememberSurvivor(encounter,binding.target(),binding.battleId(),rig.h.session.sessionId(),rig.h.id(),
                    binding.authority(),roster,rig.now.get(),expires);
        }
        @Override public void roundTargetCasualties(CoopDelegatedBattleCoordinator.Binding binding, Set<String> members) {
            CoopEncounterRounds.confirmCasualties(rig.saved, binding.battleId(), binding.authority(),
                    binding.target(), rig.now.get(), members);
        }
        @Override public void roundSettlementReady(CoopDelegatedBattleCoordinator.Binding binding) {
            CoopEncounterRounds.settleCasualtyReturn(rig.saved, binding.battleId(), binding.authority(), binding.target());
        }
        @Override public boolean recoverablePartialSurvivor(CoopDelegatedBattleCoordinator.Binding binding,
                                                          String encounter, CoopPursuitDamage damage, long expires) {
            return holds.rememberPartialSurvivor(encounter, binding.target(), binding.battleId(),
                    rig.h.session.sessionId(), rig.h.id(), binding.authority(), damage, rig.now.get(), expires);
        }
        @Override public long reconnectGraceMillis() { return 5_000; }
    }

    private static final class Fleet {
        Boolean ai;
        Boolean noDespawn = false;
        boolean alive = true;
        boolean despawning;
        boolean scripted;
        int shields;
        int writes;
        int crew = 30;
        int marines = 5;
        final CampaignFleetAPI api;
        CampaignFleetAPI registered;
        LocationAPI location;
        final List<FleetMemberAPI> members = new ArrayList<>(List.of(member("survived-member", 0.7f, 1f)));

        Fleet(String id) {
            location=api(LocationAPI.class,(method,args)->method.equals("getEntityById")&&id.equals(args[0])?registered:null);
            var roster=api(FleetDataAPI.class,(method,args)->switch (method) {
                case "getMembersListCopy" -> List.copyOf(members);
                case "removeFleetMember" -> { members.remove(args[0]); yield null; }
                default -> null;
            });
            var memory = api(MemoryAPI.class, (method, args) -> method.equals("contains") && scripted
                    && args[0].equals(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN));
            var cargo = api(CargoAPI.class, (method, args) -> switch (method) {
                case "getCrew" -> crew;
                case "getMarines" -> marines;
                case "removeItems" -> { crew -= ((Float)args[2]).intValue(); yield true; }
                case "removeMarines" -> { marines -= (Integer)args[0]; yield null; }
                default -> null;
            });
            api = api(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> memory;
                case "getId" -> id;
                case "getName" -> id;
                case "getContainingLocation" -> location;
                case "getFleetData" -> roster;
                case "getCargo" -> cargo;
                case "removeFleetMemberWithDestructionFlash" -> { members.remove(args[0]); yield null; }
                case "isAlive" -> alive;
                case "isDespawning" -> despawning;
                case "despawn" -> { despawning = true; yield null; }
                case "isDoNotAdvanceAI" -> ai;
                case "isNoAutoDespawn" -> noDespawn;
                case "setDoNotAdvanceAI" -> { ai = (Boolean) args[0]; writes++; yield null; }
                case "setNoAutoDespawn" -> { noDespawn = (Boolean) args[0]; writes++; yield null; }
                case "setNoEngaging" -> { shields++; yield null; }
                default -> null;
            });
            registered=api;
        }

        private static FleetMemberAPI member(String id, float initialCR, float initialHull) {
            var cr = new java.util.concurrent.atomic.AtomicReference<>(initialCR);
            var hull = new java.util.concurrent.atomic.AtomicReference<>(initialHull);
            var personnel = new float[]{10f, 2f};
            var tracker = api(RepairTrackerAPI.class, (method, args) -> switch (method) {
                case "getCR" -> cr.get();
                case "setCR" -> { cr.set((Float) args[0]); yield null; }
                default -> null;
            });
            var status = api(FleetMemberStatusAPI.class, (method, args) -> switch (method) {
                case "getHullFraction" -> hull.get();
                case "setHullFraction" -> { hull.set((Float) args[0]); yield null; }
                default -> null;
            });
            var crew = api(CrewCompositionAPI.class, (method, args) -> switch (method) {
                case "getCrew" -> personnel[0];
                case "setCrew" -> { personnel[0] = (Float)args[0]; yield null; }
                case "getMarines" -> personnel[1];
                case "setMarines" -> { personnel[1] = (Float)args[0]; yield null; }
                default -> null;
            });
            return api(FleetMemberAPI.class, (method, args) -> switch (method) {
                case "getId" -> id;
                case "getRepairTracker" -> tracker;
                case "getStatus" -> status;
                case "getCrewComposition" -> crew;
                default -> null;
            });
        }
    }

    @Test void boundFleetChangesBeforeCommitCannotAcquireTheRound() {
        try (var rig=new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            var hooks=new HoldHooks(rig);
            String id=rig.invite();
            assertTrue(hooks.holds.blocked("npc"));
            rig.action(id,rig.b,CoopMessages.BattleTransitionAction.ACCEPT);
            rig.action(id,rig.a,CoopMessages.BattleTransitionAction.START);
            rig.action(id,rig.b,CoopMessages.BattleTransitionAction.SCENE_READY);
            hooks.target.members.clear();
            rig.h.co.relayControl(CoopMessages.battleTransition(rig.h.session.sessionId(),2,1,"st1."+id,id,
                    CoopMessages.BattleTransitionAction.COMMIT,"","enemy","Corvus","npc").withSenderId(rig.a.id()));
            assertFalse(hooks.holds.blocked("npc"));
            assertFalse(rig.h.co.campaignResultAllowed(result(rig,id)));
            assertFalse(((Map<?,?>)rig.saved.get("coop.delegatedBattleJournal.v1")).containsValue("ACTIVE"));
        }
    }

    @Test void twoAuthoritiesRaceForOneFleetAndDelayedReleaseCannotUnfreezeTheWinner() {
        for(boolean reverse:List.of(false,true)) {
            var sector=sector(new LinkedHashMap<>());
            var h=new CoopEncounterTargetHolds();
            var fleet=new Fleet("engine-id");
            String first=reverse?"B":"A",other=reverse?"A":"B";
            assertTrue(h.hold(sector,first,"npc",fleet.api));
            assertFalse(h.hold(sector,other,"npc",fleet.api));
            assertFalse(h.hold(sector,other,"alias",fleet.api));
            assertFalse(h.hold(sector,other,"other",new Fleet("engine-id").api));
            assertFalse(h.validInitial(sector,first,"npc",new Fleet("engine-id").api));
            h.release(other);
            assertTrue(h.validInitial(sector,first,"npc",fleet.api));
            h.release(first);
            assertTrue(h.hold(sector,other,"npc",fleet.api));
            h.release(first);
            assertTrue(h.validInitial(sector,other,"npc",fleet.api));
            fleet.despawning=true;
            assertFalse(h.validInitial(sector,other,"npc",fleet.api));
        }
    }

    @Test void roomReceiptNeedsOutcomeAndOnlyOneWorldApplication() {
        try(var rig=new CoopDelegatedBattleCoordinatorTest.Rig(3)) {
            var hooks=new HoldHooks(rig);
            var id=rig.invite();
            var row=result(rig,id);
            assertFalse(rig.h.co.campaignResultAllowed(row));
            finishTacticalReturn(rig,id);
            assertTrue(rig.h.co.campaignResultAllowed(row));
            assertFalse(rig.h.co.campaignResultAllowed(CoopMessages.battleResult(row.sessionId(),1,1,id,rig.a.id(),"LOSS",4,"")
                    .withSenderId(rig.a.id())));
            rig.h.co.worldApplied(row);
            assertFalse(hooks.holds.blocked("npc"));
            assertFalse(rig.h.co.campaignResultAllowed(row));
            assertTrue(CoopDelegatedReceipt.confirmed(rig.saved,rig.a.id(),id,CoopDelegatedReceipt.signature(row)));
        }
    }
}
