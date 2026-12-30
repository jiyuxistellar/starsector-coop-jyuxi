package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.util.MutableValue;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.handshake.CoopChecksum;
import coop.save.CoopGuestFleetImage;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotFactory;
import coop.save.CoopGuestSnapshotRecoveryExecutor;
import coop.save.CoopGuestSnapshotStore;
import coop.save.CoopGuestWalletImage;
import coop.save.CoopOfflineFleetArchive;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static coop.career.CampaignGapRepairTest.*;
import static coop.career.CareerAssetCheckpoint.exact;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CampaignArchiveLedgerRegressionTest {
    private static final List<String> SEATS=List.of("H","A","B","C");
    private final FactoryAPI factory=Global.getFactory();
    private final SettingsAPI settings=Global.getSettings();
    private final SectorAPI sector=Global.getSector();

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"same","older","fork","oneSide","lost","wallet","cache","time"})
    void obsCargoProofChecksSnapshotContentsAndTheSameBranchOnEverySaveRoute(String event) throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        CoopGuestSnapshotStore.clear();
        var home=new LinkedHashMap<String,Object>();
        var source=new CareerAssetCheckpointTest.Assets("A",900);
        source.fuel=153;
        var base=archive(source.sector,"A",1000);
        var stale=new CareerAssetCheckpointTest.Assets("A",0);
        assertEquals("",CoopGuestFleetImage.restore(stale.sector,base));
        source.fuel=41;
        var known=archive(source.sector,"A",1100);
        stale.fuel=41;
        var fork=archive(stale.sector,"A",1200);
        var peer=new CareerAssetCheckpointTest.Assets("B",100);
        peer.fuel=35;
        var other=archive(peer.sector,"B",1200);
        CoopGuestSnapshotStore.publish("A",known);
        assertTrue(CoopGuestSnapshotStore.writeInto(home));
        var fresh=archive(source.sector,"A",1300);
        assertTrue(CoopGuestSnapshotStore.admitsSave(home,fresh));
        assertEquals("cargoRevision",CoopGuestSnapshotStore.saveConflict(home,fork));
        assertEquals("cargoRevision",CoopGuestSnapshotStore.saveConflict(home,base));
        switch(event){
            case "older" -> fresh=base;
            case "fork","oneSide" -> fresh=fork;
            case "lost" -> fresh.setFleetImage("not-a-fleet");
            case "cache" -> fresh.setFleetImage(fork.getFleetImage());
            case "wallet" -> fresh.setCredits(901);
            case "time" -> fresh.setCapturedAtMillis(900);
        }
        boolean good=event.equals("same");
        assertEquals(good,CoopGuestSnapshotStore.admitsSave(home,fresh));
        CoopGuestSnapshotStore.publish("A",fresh);
        if(event.equals("oneSide"))CoopGuestSnapshotStore.publish("B",other);
        assertEquals(good||event.equals("oneSide"),CoopGuestSnapshotStore.writeInto(home));
        if(event.equals("oneSide"))assertSame(other,CoopGuestSnapshotStore.archived(home,"B",false));
        assertSame(good?fresh:known,CoopGuestSnapshotStore.archived(home,"A",false));
        assertSame(good?fresh:known,CoopGuestSnapshotStore.lastComplete(home,"A"));
        assertEquals(41f,stale.fuel);
        CoopGuestSnapshotStore.clear();
        for(int i=1;i<=2;i++){
            source.fuel-=1;
            var retry=CoopGuestSnapshot.decodeBody(archive(source.sector,"A",1500+i).encodeBody());
            assertTrue(CoopGuestSnapshotStore.admitsSave(home,retry));
            CoopGuestSnapshotStore.publish("A",retry);
            assertTrue(CoopGuestSnapshotStore.writeInto(home));
            assertSame(retry,CoopGuestSnapshotStore.lastComplete(home,"A"));
            assertFalse(CoopGuestSnapshotStore.admitsSave(home,fork));
        }
        assertEquals(39f,source.fuel);assertEquals(41f,stale.fuel);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"1,2,1,behind","13,25,22,fork","13,25,25,fork","13,13,13,same","13,13,22,ahead"})
    void obsG29AndV28LineageIsNotProvedByTheBalanceOrTheElapsedTime(int common,int h,int a,String relation) throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        var source=new CareerAssetCheckpointTest.Assets("A",900);
        CoopGuestSnapshot root=null;
        for(int i=1;i<=common;i++){
            source.fuel=200-i;root=archive(source.sector,"A",1000+i);
        }
        var resumed=new CareerAssetCheckpointTest.Assets("A",0);
        assertEquals("",CoopGuestFleetImage.restore(resumed.sector,root));
        var before=root;
        for(int i=common+1;i<=h;i++){
            source.fuel=200-i;before=archive(source.sector,"A",2000+i);
        }
        var guest=archive(resumed.sector,"A",3000);
        for(int i=common+1;i<=a;i++){
            resumed.fuel=200-i;guest=archive(resumed.sector,"A",3000+i);
        }
        var home=new LinkedHashMap<String,Object>();
        assertTrue(CoopGuestSnapshotStore.rememberComplete(home,before));
        for(int i=0;i<2;i++){
            guest=CoopGuestSnapshot.decodeBody(guest.encodeBody());
            assertEquals("hostDepth="+h+" guestDepth="+a+" common="+common+" relation="+relation,
                    CoopGuestFleetImage.cargoLineageForReview(before,guest));
            assertEquals(relation.equals("same")||relation.equals("ahead")?"":"cargoRevision",
                    CoopGuestSnapshotStore.saveConflict(home,guest));
        }
        assertSame(before,CoopGuestSnapshotStore.lastComplete(home,"A"));
        assertEquals("scopeMismatch",CoopGuestFleetImage.cargoLineageForReview(before,archive(
                new CareerAssetCheckpointTest.Assets("B",900).sector,"B",4000)));
    }

    @Test void f16FiveSameNamedRefitsRequireTheOriginalOwnerAndExactManifestAcrossTwoReloads() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        CoopGuestSnapshotStore.clear();
        var old=new CareerAssetCheckpointTest.Assets("A",35_517);
        report(old,"");
        old.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign");
        old.fuel=77;
        old.ships.clear();
        var mods=List.of("hardenedshieldemitter","heavyarmor","fluxdistributor","armoredweapons","reinforcedhull");
        var ids=List.of("f16-4","f16-0","f16-3","f16-1","f16-2");
        for (int i=0;i<ids.size();i++){
            var ship=CareerAssetCheckpointTest.flagship(ids.get(i));
            ship.setShipName("Courier");
            ship.getVariant().getSMods().add(mods.get(i));
            ship.getVariant().addTag("original-"+i);
            ship.getRepairTracker().setCR((30+5*i)/100f);
            old.ships.add(ship);
        }
        old.flagship=old.ships.get(3);
        var purchase=debit("f16-original","A");
        var missing=CoopGuestSnapshotFactory.capture(old.sector,"room","A","Guest","campaign","seed",900);
        assertEquals("APPLIED",old.transfers.apply("A",purchase,old.fleet));
        String proof=old.transfers.localReceipt(purchase);
        assertEquals("500",CoopJson.parseObject(proof).get("debited"));
        assertEquals(35_017f,old.wallet.get());
        var saved=CoopGuestSnapshotFactory.capture(old.sector,"room","A","Guest","campaign","seed",1_000);
        assertEquals(5,saved.getShips().size());
        assertFalse(saved.getFleetImage().isEmpty());
        for(int round=0;round<2;round++){
            var room=new CareerAssetCheckpointTest.Assets("H",42_001);
            var original=room.flagship;
            assertTrue(CoopGuestSnapshotStore.rememberComplete(room.save,CoopGuestSnapshot.decodeBody(saved.encodeBody())));
            var stale=CoopGuestSnapshot.decodeBody(missing.encodeBody());
            assertFalse(CoopGuestSnapshotStore.rememberComplete(room.save,stale),"earlier five-ship image lacks the original withdrawal");
            var fresh=new CareerAssetCheckpointTest.Assets("A",0);
            report(fresh,"");
            fresh.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign");
            var start=fresh.ships.get(0);
            start.setShipName("Courier");
            var wrong=CoopGuestSnapshot.decodeBody(saved.encodeBody());
            wrong.getShips().get(1).setFleetMemberId("foreign-same-name");
            assertThrows(IllegalArgumentException.class,()->CoopGuestFleetImage.restore(fresh.sector,wrong));
            assertEquals(List.of(start),fresh.ships);
            assertEquals(0f,fresh.wallet.get());
            var recovery=preview(room,fresh);
            var card=recovery.local("A","seed");
            assertNotNull(card);
            var option=applyOption(card);
            assertNull(recovery.local("B","seed"));
            assertNull(recovery.local("A","wrong-seed"));
            assertNull(recovery.select("B","seed",card,option,x->fail("foreign action")));
            assertEquals(List.of(start),fresh.ships);
            var outcome=recovery.select("A","seed",card,option,x->fail("local recovery"));
            assertTrue(outcome.contains("已完成"),outcome);
            assertEquals(35_017f,fresh.wallet.get());
            assertEquals(77f,fresh.fuel);
            var replay=new CareerTransfers(fresh.save,"local");
            assertEquals(proof,replay.localReceipt(purchase));
            assertEquals("APPLIED",replay.apply("A",purchase,fresh.fleet));
            assertEquals(35_017f,fresh.wallet.get(),"original debit cannot be taken twice");
            assertEquals(5,fresh.ships.size());
            assertEquals(ids.get(3),fresh.fleet.getFlagship().getId());
            for(int i=0;i<ids.size();i++){
                String id=ids.get(i);
                var ship=fresh.ships.stream().filter(s->id.equals(s.getId())).findFirst().orElseThrow();
                assertEquals("Courier",ship.getShipName());
                assertEquals(Set.of(mods.get(i)),ship.getVariant().getSMods());
                assertTrue(ship.getVariant().getTags().contains("original-"+i));
                assertEquals((30+5*i)/100f,ship.getRepairTracker().getBaseCR(),.0001f);
            }
            var before=List.copyOf(fresh.ships);
            var rebuilt=new CareerFleetRecovery(fresh.sector,"campaign","local",()->5_000L);
            assertTrue(rebuilt.local("A","seed").choices().stream().noneMatch(choice->choice.id().contains("APPLY")));
            rebuilt.select("A","seed",card,option,x->fail("replayed action"));
            assertEquals(before,fresh.ships);
            assertEquals(35_017f,fresh.wallet.get());
            assertEquals(42_001f,room.wallet.get());
            assertEquals(1,room.ships.size());
            assertSame(original,room.flagship);
            saved=CoopGuestSnapshotFactory.capture(fresh.sector,"resumed","A","Guest","campaign","seed",2_000+round);
        }
    }

    @Test void aFreshDeviceRestoresTheWholeRosterAndContinuesTheSamePlayersPendingCareer() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        String actor="A";
        var host=new CareerAssetCheckpointTest.Assets("H",40_000);
        var oldDevice=new CareerAssetCheckpointTest.Assets(actor,725_000);
        oldDevice.fuel=108f;
        oldDevice.buildArtifact("personal-archive-original");
        report(oldDevice,"PENDING");
        oldDevice.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign");
        var first=archiveOfficer(oldDevice,"Tala",3,125_000L);
        var second=archiveOfficer(oldDevice,"Dorian",5,280_000L);
        second.getStats().setSkillLevel("helmsmanship",2f);
        oldDevice.officers.get(1).makeSkillPicks(new java.util.Random(2));
        oldDevice.officers.get(1).getSkillPicks().add("target_analysis");
        for (int slot=0; slot<2; slot++) {
            var ship=CareerAssetCheckpointTest.flagship("a-original-"+slot);
            ship.setShipName(slot==0?"Courier":"Escort");
            ship.setCaptain(slot==0?first:second);
            ship.getRepairTracker().setCR(slot==0?.63f:.41f);
            ship.getVariant().addTag("a-personal-refit-"+slot);
            if (slot==1) {
                ship.getRepairTracker().setMothballed(true);
                ship.getRepairTracker().setCRPriorToMothballing(.58f);
            }
            oldDevice.ships.add(ship);
        }
        oldDevice.flagship=oldDevice.ships.get(1);
        var snapshot=CoopGuestSnapshotFactory.capture(oldDevice.sector,"room",actor,"Guest A","campaign","seed",1_000);
        assertEquals(3,snapshot.getShips().size());
        assertEquals(2,snapshot.getOfficers().size());
        assertFalse(snapshot.getFleetImage().isEmpty());
        var archiveCheck=CoopGuestSnapshotRecoveryExecutor.prepare(new LinkedHashMap<>(Map.of(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY,
                Map.of(actor,CoopGuestSnapshot.decodeBody(snapshot.encodeBody())))),new CoopGuestSnapshotRecoveryExecutor.Context(actor,"campaign","seed",5_000));
        assertTrue(archiveCheck.executable(),archiveCheck.detail());
        assertTrue(CoopGuestSnapshotStore.rememberComplete(host.save,snapshot));
        var priorRoom=new CareerEntitlements(host.save,host.transfers,null);
        priorRoom.reserveAsset("galatia-report-original","pending-reward","Jangala report","个人任务报酬",actor,
                "CREDITS","","",4_500,false);
        String pending=priorRoom.cards(actor).get(0).id();

        var fresh=new CareerAssetCheckpointTest.Assets(actor,0);
        report(fresh,"");
        fresh.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign");
        assertTrue(CoopGalatiaReport.capture(fresh.sector).isEmpty());
        var recovery=preview(host,fresh);
        var local=recovery.local(actor,"seed");
        assertNotNull(local);
        assertTrue(recovery.select(actor,"seed",local,applyOption(local),ignored->{}).contains("已完成"));
        assertEquals(725_000f,fresh.wallet.get());
        assertEquals(108f,fresh.fuel);
        assertEquals("personal-archive-original",fresh.artifact.getSpecialDataIfSpecial().getData());
        assertEquals(List.of("own-ship","a-original-0","a-original-1"),fresh.ships.stream().map(com.fs.starfarer.api.fleet.FleetMemberAPI::getId).toList());
        assertSame(fresh.ships.get(1),fresh.fleet.getFlagship());
        assertEquals("Courier",fresh.ships.get(1).getShipName());
        assertEquals("Escort",fresh.ships.get(2).getShipName());
        assertEquals(.63f,fresh.ships.get(1).getRepairTracker().getBaseCR());
        assertTrue(fresh.ships.get(2).getRepairTracker().isMothballed());
        assertEquals(.58f,fresh.ships.get(2).getRepairTracker().getCRPriorToMothballing());
        assertTrue(fresh.ships.get(2).getVariant().getTags().contains("a-personal-refit-1"));
        assertEquals(Set.of("tala","dorian"),fresh.officers.stream().map(officer->officer.getPerson().getId()).collect(java.util.stream.Collectors.toSet()));
        var recoveredOfficer=fresh.officers.stream().filter(officer->"dorian".equals(officer.getPerson().getId())).findFirst().orElseThrow();
        assertSame(recoveredOfficer.getPerson(),fresh.ships.get(2).getCaptain());
        assertEquals(280_000L,fresh.ships.get(2).getCaptain().getStats().getXP());
        assertEquals(2f,recoveredOfficer.getPerson().getStats().getSkillLevel("helmsmanship"));
        assertTrue(recoveredOfficer.isMadePicks());
        assertEquals(List.of("target_analysis"),recoveredOfficer.getSkillPicks());
        assertEquals("steady",fresh.ships.get(2).getCaptain().getPersonalityAPI().getId());
        assertEquals("PENDING",CoopGalatiaReport.capture(fresh.sector).get("stage"));
        assertTrue(recovery.local(actor,"seed").choices().stream().noneMatch(choice->choice.id().contains("APPLY")));

        var reloadedRoom=new CareerEntitlements(host.save,new CareerTransfers(host.save,"local"),null);
        var claim=reloadedRoom.cards(actor).stream().filter(card->pending.equals(card.id())).findFirst().orElseThrow();
        assertEquals("该物品无法领取",reloadedRoom.execute("B",claim,"CLAIM"));
        assertEquals("已确认领取，正在核对到账",reloadedRoom.execute(actor,claim,"CLAIM"));
        for (var effect:host.transfers.pending(actor)) {
            assertEquals("APPLIED",fresh.transfers.apply(actor,effect,fresh.fleet));
            assertEquals("APPLIED",fresh.transfers.apply(actor,effect,fresh.fleet));
            host.transfers.acknowledge(actor,effect.id(),"APPLIED");
        }
        reloadedRoom.advance();
        assertEquals(729_500f,fresh.wallet.get());
        assertEquals(40_000f,host.wallet.get());
        assertEquals("已处理",reloadedRoom.cards(actor).stream().filter(card->pending.equals(card.id())).findFirst().orElseThrow().state());
    }

    private static com.fs.starfarer.api.characters.PersonAPI archiveOfficer(CareerAssetCheckpointTest.Assets owner,
                                                                          String firstName,int level,long xp) {
        var person=CareerAssetCheckpointTest.archiveOfficer();
        person.setId(firstName.toLowerCase(java.util.Locale.ROOT));
        person.setName(new com.fs.starfarer.api.characters.FullName(firstName,"Reed",com.fs.starfarer.api.characters.FullName.Gender.FEMALE));
        person.setFaction("player");
        person.setPersonality("steady");
        person.getStats().setLevel(level);
        person.getStats().setXP(xp);
        owner.officers.add(CareerAssetCheckpointTest.archiveOfficerData(person));
        return person;
    }

    @AfterEach void restoreEngine() {
        Global.setFactory(factory);
        Global.setSettings(settings);
        Global.setSector(sector);
        CoopGuestSnapshotStore.clear();
    }

    @Test void c1NativeSpendAndLaterWalletSurviveAnOlderDeviceRecapture() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        var room=new LinkedHashMap<String,Object>();
        for (String player:SEATS) {
            var active=new CareerAssetCheckpointTest.Assets(player,100);
            var salary=new CareerTransfers.Effect("local.salary.1",player,"CREDITS","","",1200);
            assertEquals("APPLIED",active.transfers.apply(player,salary,active.fleet));
            var previous=archive(active.sector,player,1_000);
            active.wallet.add(-400);
            active.fuel=.5f;
            CoopGuestFleetImage.recordCargoChange(active.sector,player);
            var latest=archive(active.sector,player,2_000);
            assertTrue(CoopGuestSnapshotStore.rememberComplete(room,latest));
            var accurateWallet=partial(active,"session",2_100);
            assertTrue(CoopGuestSnapshotStore.rememberWallet(room,accurateWallet));
            var stale=new CareerAssetCheckpointTest.Assets(player,0);
            assertEquals("",CoopGuestFleetImage.restore(stale.sector,previous));
            assertFalse(CoopGuestSnapshotStore.rememberComplete(room,archive(stale.sector,player,2_900)));
            var staleWallet=partial(stale,"session",3_000);
            assertEquals(CoopGuestWalletImage.read(accurateWallet).book(),CoopGuestWalletImage.read(staleWallet).book());
            assertFalse(CoopGuestSnapshotStore.rememberWallet(room,staleWallet));
            CoopGuestSnapshotStore.clear();
            CoopGuestSnapshotStore.publish(player,staleWallet);
            assertTrue(CoopGuestSnapshotStore.writeInto(room));
            assertTrue(CoopGuestSnapshotStore.conflictsWithLatestAssets(room,CoopGuestSnapshotStore.archived(room,player,false)));
            assertFalse(CoopGuestSnapshotStore.conflictsWithLatestAssets(room,latest));
            var destination=new CareerAssetCheckpointTest.Assets(player,0);
            assertEquals("",CoopGuestFleetImage.restore(destination.sector,CoopGuestSnapshotStore.withLatestWallet(room,latest)));
            assertEquals(900f,destination.wallet.get());
            assertEquals(.5f,destination.fuel);
            destination.wallet.add(-50);
            assertTrue(CoopGuestFleetImage.restore(destination.sector,latest).contains("当前余额 850"));
            assertEquals(850f,destination.wallet.get());
            var newer=partial(destination,"session",4_000);
            assertTrue(CoopGuestSnapshotStore.rememberWallet(room,newer));
            var another=new CareerAssetCheckpointTest.Assets(player,0);
            assertEquals("",CoopGuestFleetImage.restore(another.sector,CoopGuestSnapshotStore.withLatestWallet(room,latest)));
            assertEquals(850f,another.wallet.get());
            assertEquals(.5f,another.fuel);
        }
    }

    @Test void c2FirstEmptyCaptureRestoresButAConflictingBranchKeepsItsReviewAction() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        for (String player:SEATS) {
            var house=new CareerAssetCheckpointTest.Assets("authority",0);
            var origin=new CareerAssetCheckpointTest.Assets(player,900);
            origin.fuel=12;
            var saved=archive(origin.sector,player,1_000);
            assertTrue(CoopGuestSnapshotStore.rememberComplete(house.save,saved));
            var fresh=new CareerAssetCheckpointTest.Assets(player,0);
            var initial=archive(fresh.sector,player,2_000);
            assertFalse(CoopGuestSnapshotStore.rememberComplete(house.save,initial));
            var recovered=preview(house,fresh);
            var open=recovered.local(player,"seed");
            String receipt=recovered.select(player,"seed",open,applyOption(open),ignored->{});
            assertTrue(receipt.contains("已完成"),receipt);
            assertEquals(12f,fresh.fuel);
            assertEquals(900f,fresh.wallet.get());
            assertFalse(recovered.local(player,"seed").choices().stream().anyMatch(choice->choice.id().contains("APPLY")));

            var changed=new CareerAssetCheckpointTest.Assets(player,25);
            changed.fuel=8;
            archive(changed.sector,player,2_100);
            changed.fuel=0;
            changed.wallet.set(0);
            archive(changed.sector,player,2_200);
            var liveFlagship=changed.fleet.getFlagship();
            var review=preview(house,changed);
            var conflict=review.local(player,"seed");
            String pending=review.select(player,"seed",conflict,applyOption(conflict),ignored->{});
            assertTrue(pending.contains("恢复未完成") && pending.contains("归档 12.0") && pending.contains("900.0"),pending);
            assertEquals(0f,changed.fuel);
            assertEquals(0f,changed.wallet.get());
            assertSame(liveFlagship,changed.fleet.getFlagship());
            var retained=review.local(player,"seed");
            assertEquals("待核对",retained.state());
            assertNotNull(applyOption(retained));
        }
    }

    @Test void c2EarlierFalseCompletionReopensForTheUnchangedEmptyDevice() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        for (String player:SEATS) {
            String host=player.equals("H")?"A":"H";
            var house=new CareerAssetCheckpointTest.Assets(host,0);
            house.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,host);
            house.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign");
            var origin=new CareerAssetCheckpointTest.Assets(player,900);
            origin.fuel=12;
            var snapshot=archive(origin.sector,player,1000);
            assertTrue(CoopGuestSnapshotStore.rememberComplete(house.save,snapshot));
            var blank=new CareerAssetCheckpointTest.Assets(player,0);
            var walletAndFleet=preview(house,blank);
            var offered=walletAndFleet.local(player,"seed");
            String emptyRoot="coop.recovery.cargoRevision."+CoopChecksum.sha256Text(player);
            blank.save.put(emptyRoot,Map.of("inventory",CoopChecksum.sha256Text("{}"),"path",List.of(UUID.randomUUID().toString())));
            @SuppressWarnings("unchecked") var inbox=(Map<String,Object>)blank.save.get("coop.fleetRecovery.inbox."+CareerBoard.hash("local"));
            inbox.put("applied",offered.target());
            inbox.put(CoopGuestSnapshotRecoveryExecutor.LEDGER_KEY,Map.of(offered.target(),5_000L));
            var repaired=walletAndFleet.local(player,"seed");
            assertTrue(walletAndFleet.select(player,"seed",repaired,applyOption(repaired),ignored->{}).contains("已完成"));
            assertEquals(12f,blank.fuel);
            assertEquals(900f,blank.wallet.get());

            var offline=new CareerAssetCheckpointTest.Assets(player,0);
            offline.save.put(emptyRoot,Map.of("inventory",CoopChecksum.sha256Text("{}"),"path",List.of(UUID.randomUUID().toString())));
            String fingerprint=CoopChecksum.sha256Text("offline world");
            var archive=CoopOfflineFleetArchive.read(CoopOfflineFleetArchive.export(house.save,player,false,"seed",fingerprint,5_000));
            var selected=archive.preview(offline.save,"seed",fingerprint,5_000);
            offline.save.put(CoopGuestSnapshotRecoveryExecutor.LEDGER_KEY,Map.of(selected.recoveryId(),5_000L));
            assertTrue(archive.preview(offline.sector,"seed",fingerprint,5_000).executable());
            var restored=archive.restoreWithReview(offline.save,"seed",fingerprint,5_000,selected.recoveryId(),
                    snap->CoopGuestFleetImage.restore(offline.sector,snap));
            assertEquals(CoopGuestSnapshotRecoveryExecutor.Status.APPLIED,restored.status());
            assertEquals(12f,offline.fuel);
            assertEquals(900f,offline.wallet.get());
        }
    }

    @Test void aReplayedArchivePreservesTheNewTradeAndOriginalInStorageAfterAnInterruptedRestore() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        String actor="A";
        var oldDevice=new CareerAssetCheckpointTest.Assets(actor,75_500);
        var oldGun=new CareerAssetCheckpointTest.Equipment(CargoAPI.CargoItemType.WEAPONS,"lightdualac");
        var newGun=new CareerAssetCheckpointTest.Equipment(CargoAPI.CargoItemType.WEAPONS,"heavyac");
        var fighter=new CareerAssetCheckpointTest.Equipment(CargoAPI.CargoItemType.FIGHTER_CHIP,"talon_wing");
        oldDevice.equipment.put(oldGun,3f);
        oldDevice.equipment.put(fighter,2f);
        oldDevice.buildArtifact("original-warehouse-item");
        oldDevice.fuel=80f;
        report(oldDevice,"PENDING");
        var archive=CoopGuestSnapshotFactory.capture(oldDevice.sector,"room",actor,"Guest","campaign","seed",1_000);
        assertFalse(archive.getFleetImage().isEmpty());
        var blank=new CareerAssetCheckpointTest.Assets(actor,0);
        report(blank,"");

        blank.writesBeforeInterrupt=1;
        assertThrows(IllegalStateException.class,()->CoopGuestFleetImage.restore(blank.sector,archive));
        assertTrue(blank.equipment.isEmpty());
        assertNull(blank.artifact);
        assertEquals(0f,blank.fuel);
        assertEquals(0f,blank.wallet.get());
        assertEquals("",CoopGuestFleetImage.restore(blank.sector,archive));
        assertEquals(Map.of(oldGun,3f,fighter,2f),blank.equipment);
        assertEquals("original-warehouse-item",blank.artifact.getSpecialDataIfSpecial().getData());

        var warehouse=new CareerAssetCheckpointTest.Assets("store",0);
        var original=blank.artifact;
        blank.cargo.removeStack(original);
        warehouse.cargo.addFromStack(original);
        blank.equipment.put(fighter,1f);
        blank.cargo.addItems(CargoAPI.CargoItemType.WEAPONS,newGun.id(),1);
        var price=new CareerTransfers.Effect("one-new-equipment-purchase",actor,"CREDITS","","",-2_000);
        assertEquals("APPLIED",blank.transfers.apply(actor,price,blank.fleet));
        blank.flagship.setShipName("New refit");
        CoopGuestFleetImage.recordCargoChange(blank.sector,actor);
        try {
            CareerAssetCheckpoint.beginMutation();
            assertThrows(IllegalStateException.class,()->CoopGuestSnapshotFactory.capture(blank.sector,"room",actor,"Guest","campaign","seed",2_000));
            assertThrows(IllegalStateException.class,()->CoopGuestFleetImage.restore(blank.sector,archive));
        } finally {CareerAssetCheckpoint.endMutation();}

        for (int repeat=0; repeat<2; repeat++) {
            var outcome=CoopGuestFleetImage.restore(blank.sector,archive);
            assertTrue(outcome.contains("货舱和原单待核"),outcome);
            assertTrue(outcome.contains("钱包记录待核"),outcome);
            assertEquals(Map.of(oldGun,3f,newGun,1f,fighter,1f),blank.equipment);
            assertNull(blank.artifact);
            assertEquals("original-warehouse-item",warehouse.artifact.getSpecialDataIfSpecial().getData());
            assertEquals("New refit",blank.flagship.getShipName());
            assertEquals("PENDING",CoopGalatiaReport.capture(blank.sector).get("stage"));
            assertEquals("APPLIED",new CareerTransfers(blank.save,"local").apply(actor,price,blank.fleet));
            assertEquals(73_500f,blank.wallet.get());
        }
    }

    @Test void c3EqualDebitsEachNeedTheirOwnVerifiedWithdrawal() {
        for (String player:SEATS) for (int fault:List.of(1,2)) for (boolean reverse:List.of(false,true)) {
            var owner=new CareerAssetCheckpointTest.Assets(player,1100);
            var first=debit("cheap.first",player);
            var second=debit("cheap.second",player);
            if (reverse) {var swap=first;first=second;second=swap;}
            owner.wallet.cut=fault;
            assertEquals("REVIEW",owner.transfers.apply(player,first,owner.fleet));
            assertEquals(1100f,owner.wallet.get());
            assertEquals("APPLIED",owner.transfers.apply(player,second,owner.fleet));
            assertEquals(600f,owner.wallet.get());
            var reloaded=new CareerTransfers(owner.save,"local");
            assertEquals("APPLIED",reloaded.apply(player,first,owner.fleet));
            assertEquals("APPLIED",reloaded.apply(player,first,owner.fleet));
            assertEquals(100f,owner.wallet.get());
            assertEquals(2,owner.wallet.completed);
            for (var order:List.of(first,second)) {
                var row=CoopJson.parseObject(reloaded.localReceipt(order));
                assertEquals("500",row.get("debited"));
                assertEquals(order.id(),((Map<?,?>)row.get("effect")).get("id"));
            }
        }
    }

    @Test void c4CashoutThatDidNotWriteCanRetryAfterTwoReadFailures() {
        for (String player:SEATS) {
            var save=new LinkedHashMap<String,Object>();
            var transfers=new CareerTransfers(save,"local");
            var wallet=new StoppedWallet();
            var fleet=walletFleet(wallet);
            assertEquals("APPLIED",transfers.apply(player,salvageCash(player,.25f),fleet));
            wallet.set(100);
            wallet.stop=true;
            CareerAssetCheckpoint.payCarry(save,player,fleet);
            assertEquals(2,wallet.failedReads);
            assertEquals(100f,wallet.get());
            assertEquals("CASH_OUT",CareerAssetCheckpoint.creditCard(save,player).choices().get(0).id());
            CareerAssetCheckpoint.payCarry(save,player,fleet);
            CareerAssetCheckpoint.payCarry(save,player,fleet);
            assertEquals(100.25f,wallet.get());
            assertNull(CareerAssetCheckpoint.creditCard(save,player));
            assertEquals("APPLIED",transfers.apply(player,salvageCash(player,5),fleet));
            assertEquals(105.25f,wallet.get());
        }
    }

    @Test void c5FuelReadFailureOnlyReservesTheActualOldOrderPortion() {
        for (String player:SEATS) for (int failures:List.of(1,3)) {
            var owner=new CareerAssetCheckpointTest.Assets(player,0);
            owner.fuel=100;
            assertEquals("打捞物资已入舱",owner.claim(owner.capture(0,.1f)));
            var firstDelta=exact(owner.fuel).subtract(exact(100));
            var first=CareerAssetCheckpoint.commodityCards(owner.save,player).get(0);
            owner.fuel=0;
            owner.failFuelReadsAfterWrite=failures;
            var result=CareerAssetCheckpoint.claimCommodity(owner.save,player,first,owner.fleet);
            assertEquals(failures==3,result.contains("待核"));
            assertEquals(0,firstDelta.add(exact(owner.fuel)).compareTo(exact(.1f)));
            owner.fuel=100;
            assertEquals("打捞物资已入舱",owner.claim(owner.capture(0,.1f)));
            var secondDelta=exact(owner.fuel).subtract(exact(100));
            var validated=CareerAssetCheckpoint.validate(owner.image(),player);
            if (failures==3) assertEquals(1,((Map<?,?>)((Map<?,?>)validated.get("stockHolds")).get("fuel")).size());
            owner.fuel=0;
            var second=CareerAssetCheckpoint.commodityCards(owner.save,player).get(0);
            assertEquals("TAKE_REMAINDER",second.choices().get(0).id());
            assertTrue(CareerAssetCheckpoint.claimCommodity(owner.save,player,second,owner.fleet).contains("已按本次实收"));
            assertEquals(0,secondDelta.add(exact(owner.fuel)).compareTo(exact(.1f)));
        }
    }

    @Test void c6ReportPhaseMergesDespiteAssetConflictInEverySeat() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        for (String player:SEATS) for (var stages:List.of(List.of("DONE",""),List.of("DONE","PENDING"),
                List.of("PENDING","DONE"),List.of("PENDING","PENDING"))) {
            var source=new CareerAssetCheckpointTest.Assets(player,0);
            report(source,stages.get(0));
            var saved=archive(source.sector,player,1_000);
            var live=new CareerAssetCheckpointTest.Assets(player,0);
            report(live,stages.get(1));
            assertEquals("打捞物资已入舱",live.claim(live.capture(0,.5f)));
            for (int repeat=0;repeat<2;repeat++) {
                assertTrue(CoopGuestFleetImage.restore(live.sector,saved).contains("货舱和原单待核"));
                assertEquals(stages.contains("DONE")?"DONE":"PENDING",CoopGalatiaReport.capture(live.sector).get("stage"));
                assertEquals(.5f,live.fuel);
                assertEquals(0f,live.wallet.get());
            }
        }
    }

    @Test void c7OrdinaryCommissionRewardSettlesExactlyAcrossNativeWalletSizes() {
        for (String player:SEATS) for (float before:List.of(100f,100.1f,10_000_000f,31_000_000f)) {
            var battle=new CoopCommissionBattleRewardsTest.Rig();
            battle.contract(player,"contract-"+player,"navy",1);
            var loss=battle.confirm(Set.of("enemy"));
            String roomHost=player.equals("H")?"A":"H";
            CoopCommissionBattleRewards.recordConfirmed(battle.save,loss,battle.enemy,Map.of("enemy",HullSize.FRIGATE),
                    Map.of("enemy",CoopCommissionBattleRewardsTest.source(player)),roomHost,
                    faction->"navy".equals(faction)?battle.hostile:battle.neutral,size->500f);
            CoopEncounterRounds.settleCasualtyReturn(battle.save,"round","H","target");
            var award=battle.hostTransfers.pending(player).get(0);
            var owner=new CareerAssetCheckpointTest.Assets(player,before==100.1f?100f:before);
            if (before==100.1f) assertEquals("APPLIED",owner.transfers.apply(player,salvageCash(player,.1f),owner.fleet));
            assertEquals(before,owner.wallet.get());
            String ticket=(String)battle.hostTransfers.transport(award).get("assetAuthority");
            assertEquals("APPLIED",owner.transfers.applyHosted(player,award,ticket,owner.fleet));
            float after=owner.wallet.get();
            assertTrue(after>before);
            var terms=CareerAssetCheckpoint.walletTerms(CoopJson.parseObject(owner.transfers.localReceipt(award)));
            assertEquals(0,CareerAssetCheckpoint.amount(terms.get("credited"))
                    .add(CareerAssetCheckpoint.amount(terms.get("remaining"))).compareTo(new BigDecimal(500)));
            assertEquals("APPLIED",owner.transfers.applyHosted(player,award,ticket,owner.fleet));
            assertEquals(after,owner.wallet.get());
            assertEquals(1,battle.hostTransfers.acceptCheckpoint(player,owner.image()));
        }
    }

    @Test void c8CurrentArtifactProofCancelsWithoutAnyCompleteFleetOnTheNewConnection() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        for (String player:SEATS) {
            String host=player.equals("H")?"A":"H";
            var home=new CareerAssetCheckpointTest.Assets(host,0);
            var local=new CareerAssetCheckpointTest.Assets(player,player.equals("C")?0:100);
            home.save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign");
            Global.setSector(home.sector);
            var ledger=new CareerTransfers(home.save,"campaign|"+host+"|"+host);
            var award=artifact(player);
            ledger.queue(award);
            String ticket=(String)ledger.transport(award).get("assetAuthority");
            assertEquals("APPLIED",local.transfers.applyHosted(player,award,ticket,local.fleet));
            assertEquals(1,ledger.acceptCheckpoint(player,local.image()));
            var reserved=new NativePlanetkillerUse(home.sector,ledger);
            var first=NativePlanetkillerUse.Branch.HEGEMONY;
            var next=NativePlanetkillerUse.Branch.TRI_TACHYON;
            assertTrue(reserved.reserve(player,award.id(),first,"first-market","first-agent"));
            assertTrue(CoopGuestSnapshotStore.rememberComplete(home.save,archive(local.sector,player,1000)));
            var session=new CoopSessionState();
            session.startHost("Host");
            session.adoptLocalPlayerId(host);
            for (String other:SEATS) if (!host.equals(other)) {
                session.hostAcceptGuest(new CoopPlayerInfo(other,"Guest "+other),3);
                session.hostAcceptHandshakeForPeer(other);
                session.recordHostSeedLockOfferForPeer(other,1,"seed","world");
                assertTrue(session.confirmPeerSeedLock(other));
            }
            session.releaseLobby();
            String room=session.sessionId();
            String lease=session.peerRegistry().peerSessionId(player);
            var replies=new ArrayList<Map<String,Object>>();
            var transport=proxy(CoopMessageTransport.class,(method,args)->switch(method) {
                case "role" -> CoopConnectionRole.HOST;
                case "isConnected","isPeerConnected" -> true;
                case "nextSeq" -> 1L;
                case "sendToPeerIfConnected" -> {
                    replies.add(CoopJson.parseObject(((CoopMessages.Message)args[1]).payloadJson()));
                    yield true;
                }
                default -> null;
            });
            var channel=new CareerChannel(transport,session,()->5_000L,()->true,()->home.sector);
            var partial=partial(local,room,2_000);
            assertFalse(partial.getArtifactProof().isEmpty());
            String proof=partial.getArtifactProof();
            partial.setArtifactProof("");
            channel.acceptGuestAssetCheckpoint(partial,lease);
            assertEquals(!player.equals("C"),CoopGuestSnapshotStore.lastWallet(home.save,player)!=null);
            var request=new NativePlanetkillerUse.Cancellation(award.id(),UUID.randomUUID().toString());
            cancel(channel,room,player,lease,request,"");
            assertEquals("PROOF_REQUIRED",reply(replies));
            String other=SEATS.stream().filter(id->!id.equals(player) && !id.equals(host)).findFirst().orElseThrow();
            cancel(channel,room,other,session.peerRegistry().peerSessionId(other),request,proof);
            assertEquals("BLOCKED",reply(replies));
            assertFalse(reserved.compatible(player,award.id(),next,"next-market","next-agent"));
            partial.setArtifactProof(proof);
            channel.acceptGuestAssetCheckpoint(partial,lease);
            cancel(channel,room,player,lease,request,null);
            assertEquals("CANCELED",reply(replies));
            assertTrue(reserved.reserve(player,award.id(),next,"next-market","next-agent"));
            assertTrue(local.transfers.turnInSelectedPlanetkiller(player,local.fleet,0,
                    new NativePlanetkillerUse.Offer(award.id(),"next-market","next-agent",next),()->{local.artifact=null;return true;},
                    ()->local.artifact==null));
            var completed=partial(local,room,3_000);
            channel.acceptGuestAssetCheckpoint(completed,lease);
            cancel(channel,room,player,lease,new NativePlanetkillerUse.Cancellation(award.id(),UUID.randomUUID().toString()),proof);
            assertEquals("BLOCKED",reply(replies));
            assertEquals(1000,CoopGuestSnapshotStore.lastComplete(home.save,player).getCapturedAtMillis());
        }
    }

    @Test void c9SameWarehouseRequiresTheOriginalStackIdentityAcrossDevices() throws Exception {
        CareerAssetCheckpointTest.installArchiveEngine();
        for (String player:SEATS) {
            var original=new CareerAssetCheckpointTest.Assets(player,0);
            var award=artifact(player);
            assertEquals("APPLIED",original.transfers.apply(player,award,original.fleet));
            var locker=new CareerAssetCheckpointTest.Assets("locker",0);
            var receipt=new CareerAssetCheckpointTest.Assets("receipt",0);
            receipt.buildArtifact();
            var storage=proxy(SubmarketAPI.class,(method,args)->switch(method) {
                case "getCargo" -> locker.cargo;
                case "getSpecId" -> Submarkets.SUBMARKET_STORAGE;
                default -> null;
            });
            var market=proxy(MarketAPI.class,(method,args)->switch(method) {
                case "getId" -> "original-colony";
                case "getSubmarket" -> storage;
                default -> null;
            });
            CareerTradeReceipts.observePlanetkillerStorage(original.sector,player,market);
            var deposit=new PlayerMarketTransaction(market,storage,null);
            deposit.setSold(receipt.cargo);
            original.artifact=null;
            locker.buildArtifact();
            var moved=CareerTradeReceipts.planetkillerStorage(original.sector,player,deposit);
            assertNotNull(moved);
            assertTrue(moved.deposited());
            var saved=archive(original.sector,player,1_000);
            var fresh=new CareerAssetCheckpointTest.Assets(player,0);
            assertEquals("",CoopGuestFleetImage.restore(fresh.sector,saved));
            assertEquals("original-colony",((Map<?,?>)fresh.image().get("planetkiller")).get("market"));
            assertEquals("原件待核",NativePlanetkillerOwnership.storageCard(fresh.sector,player).state());
            var offer = new NativePlanetkillerUse.Offer(award.id(), "original-colony", "contact", NativePlanetkillerUse.Branch.HEGEMONY);
            assertFalse(fresh.transfers.turnInSelectedPlanetkiller(player, fresh.fleet, 0, offer,
                    () -> fail("warehouse choice consumed an unverified item"), () -> false));

            var withdrawal=new PlayerMarketTransaction(market,storage,null);
            withdrawal.setBought(receipt.cargo);
            locker.buildArtifact();
            CareerTradeReceipts.observePlanetkillerStorage(fresh.sector,player,market);
            locker.artifact=null;
            fresh.buildArtifact();
            assertNull(CareerTradeReceipts.planetkillerStorage(fresh.sector,player,withdrawal));
            assertNull(fresh.transfers.readyRecoveredPlanetkiller(player,fresh.fleet));
            fresh.artifact=null;

            locker.buildArtifact(moved.mark());
            CareerTradeReceipts.observePlanetkillerStorage(fresh.sector,player,market);
            locker.artifact=null;
            receipt.buildArtifact(moved.mark());
            fresh.buildArtifact(moved.mark());
            var returned=CareerTradeReceipts.planetkillerStorage(fresh.sector,player,withdrawal);
            assertNotNull(returned);
            assertFalse(returned.deposited());
            assertEquals(moved.mark(),returned.mark());
            assertNull(fresh.artifact.getSpecialDataIfSpecial().getData());
            assertEquals(award.id(),fresh.transfers.readyRecoveredPlanetkiller(player,fresh.fleet));

            String otherSeat = "B".equals(player) ? "A" : "B";
            var other = new CareerAssetCheckpointTest.Assets(otherSeat, 0);
            other.buildArtifact();
            assertFalse(other.transfers.turnInSelectedPlanetkiller(otherSeat, other.fleet, 0, offer,
                    () -> fail("an unverified copy spent the other seat's original"), () -> false));
            assertFalse(fresh.transfers.turnInSelectedPlanetkiller(otherSeat, fresh.fleet, 0, offer,
                    () -> fail("another seat spent the recovered original"), () -> false));
            var afterReconnect = new CareerTransfers(fresh.save, "local");
            assertEquals(award.id(), afterReconnect.readyRecoveredPlanetkiller(player, fresh.fleet));
            assertNotNull(other.artifact);
            assertTrue(afterReconnect.turnInSelectedPlanetkiller(player,fresh.fleet,0,
                    offer, ()->{fresh.artifact=null;return true;},()->fresh.artifact==null));
            CoopGuestFleetImage.restore(fresh.sector,saved);
            assertEquals("COMPLETE",((Map<?,?>)fresh.image().get("planetkiller")).get("status"));
            assertNull(NativePlanetkillerOwnership.storageCard(fresh.sector,player));
        }
    }

    private static void cancel(CareerChannel channel,String room,String owner,String lease,NativePlanetkillerUse.Cancellation cancel,String proof) {
        var request=new LinkedHashMap<>(cancel.wire());
        request.put("kind","PK_CANCEL_REQUEST");
        request.put("lease",room+"|"+lease);
        if (proof!=null) request.put("artifactProof",proof);
        var message=CoopMessages.career(room,1,3_000,json(request)).withSenderId(owner);
        channel.handle(message,()->true);
    }

    private static String reply(List<Map<String,Object>> replies) {
        var latest=replies.get(replies.size()-1);
        assertEquals("PK_CANCEL_RESULT",latest.get("kind"));
        return (String)latest.get("result");
    }

    private static void report(CareerAssetCheckpointTest.Assets owner,String stage) {
        Global.setSector(owner.sector);
        owner.save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,owner.owner);
        if (!stage.isEmpty()) CoopGalatiaReport.restore(owner.sector,Map.of("actor",owner.owner,"contact","jangala-commander","stage",stage),owner.owner,false);
    }

    private static CareerTransfers.Effect debit(String id,String player) {
        return new CareerTransfers.Effect(id,player,"CREDITS","","",-500);
    }

    private static String applyOption(CareerBoard.Card card) {
        return card.choices().stream().map(CareerBoard.Choice::id).filter(id->id.contains("APPLY")).findFirst().orElseThrow();
    }

    private static CareerFleetRecovery preview(CareerAssetCheckpointTest.Assets house,CareerAssetCheckpointTest.Assets local) {
        var authority=new CareerFleetRecovery(house.sector,"campaign","room",()->5_000L);
        var recovery=new CareerFleetRecovery(local.sector,"campaign","local",()->5_000L);
        var card=authority.hostCards(local.owner,"seed").stream().filter(c->c.id().equals("fleetArchive:lastComplete")).findFirst().orElseThrow();
        var requests=new ArrayList<Map<String,Object>>();
        var chunks=new ArrayList<Map<String,Object>>();
        recovery.select(local.owner,"seed",card,"ARCHIVE_FETCH",requests::add);
        authority.serve(local.owner,"seed",requests.get(0),chunks::add);
        String received=recovery.accept(local.owner,"seed",chunks.get(0),requests::add);
        assertTrue(received!=null && received.contains("已收到"),received);
        return recovery;
    }

    private static CoopGuestSnapshot partial(CareerAssetCheckpointTest.Assets owner,String session,long time) {
        owner.unreadableOfficer=true;
        try {
            var snapshot=CoopGuestSnapshotFactory.capture(owner.sector,session,owner.owner,owner.owner,"campaign","seed",time);
            assertTrue(snapshot.getFleetImage().isEmpty());
            return CoopGuestSnapshot.decodeBody(snapshot.encodeBody());
        } finally {owner.unreadableOfficer=false;}
    }

    private static final class StoppedWallet extends MutableValue {
        boolean stop;
        int remainingFailures,failedReads;
        StoppedWallet(){super(10_000_000);}
        @Override public void set(float amount) {
            if (stop) {
                stop=false;
                remainingFailures=2;
                throw new IllegalStateException("before native write");
            }
            super.set(amount);
        }
        @Override public float get() {
            if (remainingFailures>0) {
                remainingFailures--;
                failedReads++;
                throw new IllegalStateException("native read temporarily unavailable");
            }
            return super.get();
        }
    }
}
