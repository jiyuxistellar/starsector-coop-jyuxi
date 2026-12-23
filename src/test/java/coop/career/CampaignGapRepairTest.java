package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.util.MutableValue;
import coop.save.CoopGuestFleetImage;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotFactory;
import coop.save.CoopGuestSnapshotStore;
import coop.save.CoopOfflineFleetArchive;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static coop.career.CareerAssetCheckpoint.exact;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CampaignGapRepairTest {
    private static final List<String> SEATS=List.of("H","A","B","C");
    private final FactoryAPI factory=Global.getFactory();
    private final SettingsAPI settings=Global.getSettings();

    @AfterEach void restoreEngine() {
        Global.setFactory(factory);
        Global.setSettings(settings);
        CoopGuestSnapshotStore.clear();
    }

    @Test void aCommissionKillOrderSurvivesAnotherIdenticalDepositInEverySeat() {
        for (String player:SEATS) for (int interrupt:List.of(1,2)) {
            var battle=new CoopCommissionBattleRewardsTest.Rig();
            battle.contract(player,"contract-"+player,"navy",1);
            var casualties=battle.confirm(Set.of("enemy"));
            String roomHost=player.equals("H")?"A":"H";
            CoopCommissionBattleRewards.recordConfirmed(battle.save,casualties,battle.enemy,Map.of("enemy",HullSize.FRIGATE),
                    Map.of("enemy",CoopCommissionBattleRewardsTest.source(player)),roomHost,
                    faction->"navy".equals(faction)?battle.hostile:battle.neutral,size->500f);
            CoopEncounterRounds.settleCasualtyReturn(battle.save,"round","H","target");
            var award=battle.hostTransfers.pending(player).get(0);
            assertTrue(award.id().startsWith("commission.kill."));
            assertEquals(500,award.quantity());
            var owner=new CareerAssetCheckpointTest.Assets(player,100);
            var ticket=(String)battle.hostTransfers.transport(award).get("assetAuthority");
            owner.wallet.cut=interrupt;
            assertEquals("REVIEW",owner.transfers.applyHosted(player,award,ticket,owner.fleet));
            assertEquals(100f,owner.wallet.get());
            battle.hostTransfers.acknowledge(player,award.id(),"REVIEW");
            assertEquals("APPLIED",owner.transfers.apply(player,new CareerTransfers.Effect("independent",player,"CREDITS","","",500),owner.fleet));
            assertTrue(battle.hostTransfers.recheck(award));
            var reopened=new CareerTransfers(owner.save,"local");
            assertEquals("APPLIED",reopened.applyHosted(player,award,ticket,owner.fleet));
            assertEquals(1,battle.hostTransfers.acceptCheckpoint(player,owner.image()));
            assertEquals(0,battle.hostTransfers.acceptCheckpoint(player,owner.image()));
            assertEquals("APPLIED",reopened.applyHosted(player,award,ticket,owner.fleet));
            assertEquals(1100f,owner.wallet.get());
            assertEquals(2,owner.wallet.completed);
        }
    }

    @Test void roomKeepsTheTransferredInventoryWhenAnOlderDeviceReconnects() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        for (String player:SEATS) for (String recipient:SEATS) {
            if (recipient.equals(player)) continue;
            var owner=new CareerAssetCheckpointTest.Assets(player,0);
            var receiver=new CareerAssetCheckpointTest.Assets(recipient,0);
            assertEquals("打捞物资已入舱",owner.claim(owner.capture(0,.5f)));
            var old=archive(owner.sector,player,1_000);
            owner.fuel=0;
            receiver.fuel=.5f;
            var latest=archive(owner.sector,player,2_000);
            var host=new LinkedHashMap<String,Object>();
            assertTrue(CoopGuestSnapshotStore.rememberComplete(host,latest));
            assertFalse(CoopGuestSnapshotStore.rememberComplete(host,old));
            var olderDevice=new CareerAssetCheckpointTest.Assets(player,0);
            CoopGuestFleetImage.restore(olderDevice.sector,old);
            assertEquals(.5f,olderDevice.fuel);
            var capturedLater=archive(olderDevice.sector,player,3_000);
            assertFalse(CoopGuestSnapshotStore.rememberComplete(host,capturedLater));
            assertSame(latest,CoopOfflineFleetArchive.exportable(host,player,false));
            var replacement=new CareerAssetCheckpointTest.Assets(player,0);
            CoopGuestFleetImage.restore(replacement.sector,latest);
            assertEquals(.5f,replacement.fuel+receiver.fuel);
            // A legitimate later pickup from the current save continues the known inventory history.
            owner.fuel=.25f;
            assertTrue(CoopGuestSnapshotStore.rememberComplete(host,archive(owner.sector,player,4_000)));
        }
    }

    @Test void originalArtifactCanReenterTheHoldFromItsProvenNativeLocker() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        for (String player:SEATS) {
            var owner=new CareerAssetCheckpointTest.Assets(player,0);
            var room=new LinkedHashMap<String,Object>();
            var award=artifact(player);
            assertEquals("APPLIED",owner.transfers.apply(player,award,owner.fleet));
            var original=owner.artifact;
            owner.artifact=null;
            assertTrue(CoopGuestSnapshotStore.rememberComplete(room,archive(owner.sector,player,1_000)));
            assertEquals("AWAY",((Map<?,?>)owner.image().get("planetkiller")).get("status"));
            owner.artifact=original;
            var salary=new CareerTransfers.Effect("contract.salary.1.1",player,"CREDITS","","",1200);
            assertEquals("APPLIED",owner.transfers.apply(player,salary,owner.fleet));
            assertTrue(CoopGuestSnapshotStore.rememberComplete(room,archive(owner.sector,player,2_000)));

            var locker=new CareerAssetCheckpointTest.Assets("locker",0);
            var line=new CareerAssetCheckpointTest.Assets("transfer",0);
            line.buildArtifact();
            var storage=proxy(SubmarketAPI.class,(method,args)->switch(method) {
                case "getCargo" -> locker.cargo;
                case "getSpecId" -> Submarkets.SUBMARKET_STORAGE;
                default -> null;
            });
            var market=proxy(MarketAPI.class,(method,args)->switch(method) {
                case "getId" -> "locker-market";
                case "getSubmarket" -> storage;
                default -> null;
            });
            CareerTradeReceipts.observePlanetkillerStorage(owner.sector,player,market);
            var deposit=new PlayerMarketTransaction(market,storage,null);
            deposit.setSold(line.cargo);
            owner.artifact=null;
            locker.buildArtifact();
            CareerTradeReceipts.planetkillerStorage(owner.sector,player,deposit);
            assertEquals("STORED",((Map<?,?>)owner.image().get("planetkiller")).get("status"));
            assertNull(owner.transfers.readyRecoveredPlanetkiller(player,owner.fleet));
            String mark=locker.artifact.getSpecialDataIfSpecial().getData();
            assertNotNull(mark);
            line.buildArtifact(mark);
            var withdrawal=new PlayerMarketTransaction(market,storage,null);
            withdrawal.setBought(line.cargo);
            locker.artifact=null;
            owner.buildArtifact(mark);
            CareerTradeReceipts.planetkillerStorage(owner.sector,player,withdrawal);
            assertNotSame(original,owner.artifact);
            assertEquals(award.id(),new CareerTransfers(owner.save,"local").readyRecoveredPlanetkiller(player,owner.fleet));
            for (String other:SEATS) if (!player.equals(other)) {
                var outsider=new CareerAssetCheckpointTest.Assets(other,0);
                outsider.buildArtifact();
                assertNull(outsider.transfers.readyRecoveredPlanetkiller(other,outsider.fleet));
            }
            owner.buildArtifact();
            assertNull(owner.transfers.readyRecoveredPlanetkiller(player,owner.fleet));
        }
    }

    @Test void unusedReservationCanBeChangedAfterReconnectButNativeCompletionKeepsItClosed() {
        for (String player:SEATS) {
            var owner=new CareerAssetCheckpointTest.Assets(player,0);
            var authority=new CareerAssetCheckpointTest.Assets("room",0);
            var award=artifact(player);
            authority.transfers.queue(award);
            authority.transfers.acknowledge(player,award.id(),"APPLIED");
            owner.transfers.apply(player,award,owner.fleet);
            var pather=new NativePatherPlanetkiller(authority.sector,authority.transfers,"room");
            var truce=new NativeExecutorTruce(authority.sector,authority.transfers,"room");
            var first=new NativePlanetkillerUse(authority.sector,authority.transfers);
            var heg=NativePlanetkillerUse.Branch.HEGEMONY;
            assertTrue(first.reserve(player,award.id(),heg,"old-market","old-agent"));
            var reopened=new NativePlanetkillerUse(authority.sector,authority.transfers);
            assertTrue(reopened.reserve(player,award.id(),heg,"old-market","old-agent"));
            var cancel=new NativePlanetkillerUse.Cancellation(award.id(),UUID.randomUUID().toString());
            String other=player.equals("A")?"B":"A";
            assertEquals("BLOCKED",reopened.cancelUnexecuted(other,cancel,owner.image(),pather,truce));
            assertEquals("WAIT",reopened.cancelUnexecuted(player,cancel,Map.of(),pather,truce));
            assertEquals("CANCELED",reopened.cancelUnexecuted(player,cancel,owner.image(),pather,truce));
            var next=NativePlanetkillerUse.Branch.TRI_TACHYON;
            assertTrue(reopened.reserve(player,award.id(),next,"new-market","new-agent"));
            assertEquals("CANCELED",reopened.cancelUnexecuted(player,cancel,owner.image(),pather,truce));
            assertFalse(reopened.reserve(player,award.id(),heg,"old-market","old-agent"));
            var handover=new NativePlanetkillerUse.Offer(award.id(),"new-market","new-agent",next);
            boolean[] nativeResult={false};
            assertTrue(owner.transfers.turnInSelectedPlanetkiller(player,owner.fleet,0,handover,()->{
                owner.artifact=null;nativeResult[0]=true;return true;
            },()->nativeResult[0]));
            reopened.readCompletion(player,owner.image());
            var repeat=new NativePlanetkillerUse.Cancellation(award.id(),UUID.randomUUID().toString());
            assertEquals("BLOCKED",reopened.cancelUnexecuted(player,repeat,owner.image(),pather,truce));
        }
    }

    @Test void cashoutReadFailureDoesNotBlockAnotherEarningOrAnotherSeat() {
        for (String player:SEATS) for (int missingReads:List.of(1,2,3)) {
            var save=new LinkedHashMap<String,Object>();
            var wallet=new InterruptedWallet(10_000_000);
            var fleet=walletFleet(wallet);
            var local=new CareerTransfers(save,"local");
            assertEquals("APPLIED",local.apply(player,salvageCash(player,.25f),fleet));
            wallet.set(100);
            wallet.failAfterWrite=missingReads;
            CareerAssetCheckpoint.payCarry(save,player,fleet);
            assertEquals(100.25f,wallet.get());
            var other=salvageCash(player,5);
            assertEquals("APPLIED",new CareerTransfers(save,"local").apply(player,other,fleet));
            assertEquals("APPLIED",local.apply(player,other,fleet));
            assertEquals(105.25f,wallet.get());
            if (missingReads==3) {
                var dispute=CareerAssetCheckpoint.creditReviews(save,player).get(0);
                assertTrue(dispute.choices().stream().anyMatch(choice->choice.id().equals("CONFIRM_CREDITED")));
                assertTrue(CareerAssetCheckpoint.recheckCash(save,player,dispute,fleet).contains("100.25"));
                assertTrue(CareerAssetCheckpoint.confirmCredited(save,player,dispute));
                assertFalse(CareerAssetCheckpoint.confirmCredited(save,player,dispute));
            }
            assertNull(CareerAssetCheckpoint.creditCard(save,player));
            assertEquals(105.25f,wallet.get());
            var teammate=new MutableValue(100);
            String recipient=player.equals("A")?"B":"A";
            assertEquals("APPLIED",local.apply(recipient,salvageCash(recipient,5),walletFleet(teammate)));
            assertEquals(105f,teammate.get());
        }
    }

    @Test void fractionalFuelConservesTheNativeAmountAcrossClaimSpendingAndReload() {
        for (String player:SEATS) for (float starting:List.of(100f,300f,1000f)) {
            var owner=new CareerAssetCheckpointTest.Assets(player,0);
            owner.fuel=starting;
            var card=owner.capture(0,.1f);
            assertEquals("打捞物资已入舱",owner.claim(card));
            owner.claim(card);
            assertEquals(1,owner.fuelWrites);
            var received=exact(owner.fuel).subtract(exact(starting));
            var archived=CareerAssetCheckpoint.validate(owner.image(),player);
            CareerAssetCheckpoint.prepareRestore(owner.sector,player,archived).run();
            owner.fuel=0;
            var pending=CareerAssetCheckpoint.commodityCards(owner.save,player);
            if (!pending.isEmpty()) CareerAssetCheckpoint.claimCommodity(owner.save,player,pending.get(0),owner.fleet);
            assertEquals(0,received.add(exact(owner.fuel)).compareTo(exact(.1f)));
            assertTrue(CareerAssetCheckpoint.commodityCards(owner.save,player).isEmpty());
            owner.claim(card);
            assertEquals(0,received.add(exact(owner.fuel)).compareTo(exact(.1f)));
        }
    }

    @Test void oddSalaryAtHighBalancePaysItsRemainderExactlyOnceAfterSpending() {
        for (String player:SEATS) {
            var owner=new CareerAssetCheckpointTest.Assets(player,16_777_216f);
            var salary=new CareerTransfers.Effect("contract.salary.1.3",player,"CREDITS","","",1201);
            assertEquals("APPLIED",owner.transfers.apply(player,salary,owner.fleet));
            assertEquals(16_778_416f,owner.wallet.get());
            assertEquals(1,CareerAssetCheckpoint.carry(owner.save,player).intValueExact());
            var reloaded=CareerAssetCheckpoint.validate(owner.image(),player);
            CareerAssetCheckpoint.prepareRestore(owner.sector,player,reloaded).run();
            owner.wallet.set(100);
            CareerAssetCheckpoint.payCarry(owner.save,player,owner.fleet);
            CareerAssetCheckpoint.payCarry(owner.save,player,owner.fleet);
            assertEquals("APPLIED",new CareerTransfers(owner.save,"local").apply(player,salary,owner.fleet));
            assertEquals(101f,owner.wallet.get());
            assertEquals(0,CareerAssetCheckpoint.carry(owner.save,player).signum());
        }
    }

    @Test void recoveringAnOlderArchivePreservesFuelAndTeachesItsIndependentBlueprints() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        var owner=new CareerAssetCheckpointTest.Assets("A",0);
        var pending=owner.capture(0,.5f);
        var old=archive(withBlueprints(owner,new HashSet<>(Set.of("wolf"))),"A",1_000);
        var clean=new CareerAssetCheckpointTest.Assets("A",0);
        var cleanBook=new HashSet<String>();
        CoopGuestFleetImage.restore(withBlueprints(clean,cleanBook),old);
        assertEquals(Set.of("wolf"),cleanBook);
        assertEquals("打捞物资已入舱",owner.claim(pending));
        var local=new HashSet<>(Set.of("hound"));
        CoopGuestFleetImage.restore(withBlueprints(owner,local),old);
        assertEquals(Set.of("hound","wolf"),local);
        assertEquals(.5f,owner.fuel);
    }

    @Test void recoverableWalletCanBeAcceptedAndRestoredWhileAnOfficerPreventsFullCapture() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        for (String player:SEATS) {
            var owner=new CareerAssetCheckpointTest.Assets(player,100);
            var canonical=new LinkedHashMap<String,Object>();
            var transfers=new CareerTransfers(canonical,"room");
            var older=archive(owner.sector,player,1_000);
            assertTrue(CoopGuestSnapshotStore.rememberComplete(canonical,older));
            var salary=new CareerTransfers.Effect("term.salary.0.1",player,"CREDITS","","",1200);
            transfers.queue(salary);
            String ticket=(String)transfers.transport(salary).get("assetAuthority");
            assertEquals("APPLIED",owner.transfers.applyHosted(player,salary,ticket,owner.fleet));
            owner.unreadableOfficer=true;
            var partial=CoopGuestSnapshotFactory.capture(owner.sector,"session",player,player,"campaign","seed",2_000);
            partial=CoopGuestSnapshot.decodeBody(partial.encodeBody());
            assertTrue(partial.getFleetImage().isEmpty());
            assertTrue(CoopGuestFleetImage.recoverable(partial));
            assertTrue(CoopGuestSnapshotStore.rememberWallet(canonical,partial));
            String other=player.equals("A")?"B":"A";
            assertEquals(0,transfers.acceptCheckpoint(other,CoopGuestFleetImage.assetCheckpoint(partial)));
            assertEquals(1,transfers.acceptCheckpoint(player,CoopGuestFleetImage.assetCheckpoint(partial)));
            assertEquals(0,transfers.acceptCheckpoint(player,CoopGuestFleetImage.assetCheckpoint(partial)));
            var onNewMachine=new CareerAssetCheckpointTest.Assets(player,0);
            CoopGuestFleetImage.restore(onNewMachine.sector,CoopGuestSnapshotStore.lastWallet(canonical,player));
            assertEquals(1300f,onNewMachine.wallet.get());
            onNewMachine.wallet.set(25);
            CoopGuestFleetImage.restore(onNewMachine.sector,CoopGuestSnapshotStore.lastWallet(canonical,player));
            assertEquals(25f,onNewMachine.wallet.get());
            var whole=new CareerAssetCheckpointTest.Assets(player,0);
            CoopGuestFleetImage.restore(whole.sector,CoopGuestSnapshotStore.withLatestWallet(canonical,older));
            assertEquals(1300f,whole.wallet.get());
            assertEquals("APPLIED",whole.transfers.applyHosted(player,salary,ticket,whole.fleet));
            assertEquals(1300f,whole.wallet.get());
        }
    }

    static CareerTransfers.Effect artifact(String owner) {
        return new CareerTransfers.Effect(CareerEntitlements.CARD_PREFIX+"unique",owner,"SPECIAL",Items.PLANETKILLER,"",1);
    }

    static CareerTransfers.Effect salvageCash(String owner,float amount) {
        var cargo=proxy(CargoAPI.class,(method,args)->switch(method) {
            case "getCredits" -> new MutableValue(amount);
            case "getStacksCopy" -> List.of();
            default -> null;
        });
        return SalvageAssets.manifest(cargo,"wreck-loot:"+UUID.randomUUID()+":",owner).get(0);
    }

    static CampaignFleetAPI walletFleet(MutableValue wallet) {
        var cargo=proxy(CargoAPI.class,(method,args)->"getCredits".equals(method)?wallet:null);
        return proxy(CampaignFleetAPI.class,(method,args)->"getCargo".equals(method)?cargo:null);
    }

    static CoopGuestSnapshot archive(SectorAPI sector,String player,long time) throws Exception {
        var snapshot=new CoopGuestSnapshot();
        snapshot.setPlayerId(player);
        snapshot.setSessionId("session");
        snapshot.setCampaignId("campaign");
        snapshot.setSeedString("seed");
        snapshot.setCapturedAtMillis(time);
        var fleet=sector.getPlayerFleet();
        snapshot.setCredits(fleet.getCargo().getCredits().get());
        snapshot.setShips(List.of(new CoopGuestSnapshot.Ship(fleet.getFlagship().getId(),"wolf","wolf_Hull",
                "Recovery frigate","",0,1,"","","")));
        snapshot.setCargo(fleet.getCargo().getStacksCopy().stream()
                .map(stack->new CoopGuestSnapshot.CargoStack(stack.getType().name(),stack.isCommodityStack()?stack.getCommodityId():"planetkiller",stack.getSize())).toList());
        var capture=CoopGuestFleetImage.class.getDeclaredMethod("tryCapture",SectorAPI.class,CampaignFleetAPI.class,CoopGuestSnapshot.class);
        capture.setAccessible(true);
        snapshot.setFleetImage((String)capture.invoke(null,sector,fleet,snapshot));
        assertFalse(snapshot.getFleetImage().isEmpty());
        return snapshot;
    }

    private static SectorAPI withBlueprints(CareerAssetCheckpointTest.Assets owner,Set<String> ships) {
        var faction=proxy(FactionAPI.class,(method,args)->switch(method) {
            case "getKnownShips" -> ships;
            case "addKnownShip" -> {ships.add((String)args[0]);yield null;}
            default -> method.startsWith("getKnown")?Set.of():null;
        });
        return proxy(SectorAPI.class,(method,args)->switch(method) {
            case "getPlayerFleet" -> owner.fleet;
            case "getPersistentData" -> owner.save;
            case "getPlayerFaction" -> faction;
            case "getCharacterData" -> owner.sector.getCharacterData();
            default -> null;
        });
    }

    private static final class InterruptedWallet extends MutableValue {
        int failAfterWrite,unreadable;
        InterruptedWallet(float amount) {super(amount);}
        @Override public void set(float amount) {
            super.set(amount);
            unreadable=failAfterWrite;
            failAfterWrite=0;
        }
        @Override public float get() {
            if (unreadable>0) {unreadable--;throw new IllegalStateException("read interrupted");}
            return super.get();
        }
    }
}
