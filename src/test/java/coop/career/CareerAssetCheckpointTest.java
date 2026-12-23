package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.MessageDisplayAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.SpecialItemSpecAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.impl.items.ShipBlueprintItemPlugin;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.PersonalityAPI;
import com.fs.starfarer.api.characters.SkillSpecAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.loading.FighterWingSpecAPI;
import com.fs.starfarer.api.loading.WeaponSpecAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.campaign.CoopStoredShipDetails;
import coop.save.CoopGuestFleetImage;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotFactory;
import coop.save.CoopGuestSnapshotStore;
import coop.save.CoopOfflineFleetArchive;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.GZIPOutputStream;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerAssetCheckpointTest {
    private static final List<String> SEATS=List.of("H","A","B","C");
    private final FactoryAPI originalFactory=Global.getFactory();
    private final SettingsAPI originalSettings=Global.getSettings();

    @AfterEach void restoreEngine() {
        Global.setFactory(originalFactory);
        Global.setSettings(originalSettings);
    }

    @Test void twoPlayersRecoverTheirOwnFleetOrderFlagshipAndOfficerPromotion() throws Exception {
        installArchiveEngine();
        var archived = new LinkedHashMap<String, CoopGuestSnapshot>();
        for (String owner : List.of("A", "B")) {
            var source = new Assets(owner, 4000);
            var officer = archiveOfficer();
            officer.setId("officer-" + owner);
            officer.setName(new FullName("Captain", owner, FullName.Gender.FEMALE));
            officer.setFaction("independent");
            officer.setPersonality("steady");
            officer.getStats().setLevel(4);
            officer.getStats().setXP("A".equals(owner) ? 35000L : 45000L);
            String skill = "A".equals(owner) ? "helmsmanship" : "target_analysis";
            officer.getStats().setSkillLevel(skill, 2);
            var record = archiveOfficerData(officer);
            record.makeSkillPicks(new java.util.Random(7));
            record.getSkillPicks().add(skill);
            source.officers.add(record);
            var escort = flagship("z-escort-" + owner);
            var restoredFlagship = flagship("a-flagship-" + owner);
            restoredFlagship.setCaptain(officer);
            restoredFlagship.getRepairTracker().setCR("A".equals(owner) ? .74f : .58f);
            restoredFlagship.getVariant().addTag("kept-refit-" + owner);
            source.ships.clear();
            source.ships.addAll(List.of(escort, restoredFlagship));
            source.flagship = restoredFlagship;
            archived.put(owner, CoopGuestSnapshot.decodeBody(
                    CoopGuestSnapshotFactory.capture(source.sector, "room", owner, owner, "campaign", "seed", 400).encodeBody()));
        }
        for (String owner : archived.keySet()) {
            var restored = new Assets(owner, 0);
            var snapshot = archived.get(owner);
            assertFalse(snapshot.getFleetImage().isEmpty());
            CoopGuestFleetImage.restore(restored.sector, snapshot);
            CoopGuestFleetImage.restore(restored.sector, snapshot);
            assertEquals(List.of("z-escort-" + owner, "a-flagship-" + owner),
                    restored.ships.stream().map(FleetMemberAPI::getId).toList());
            assertSame(restored.ships.get(1), restored.flagship);
            var captain = restored.flagship.getCaptain();
            assertEquals("officer-" + owner, captain.getId());
            assertEquals("A".equals(owner) ? 35000L : 45000L, captain.getStats().getXP());
            assertEquals("A".equals(owner) ? .74f : .58f, restored.flagship.getRepairTracker().getBaseCR());
            assertTrue(restored.flagship.getVariant().getTags().contains("kept-refit-" + owner));
            String skill = "A".equals(owner) ? "helmsmanship" : "target_analysis";
            assertEquals(1, restored.officers.size());
            assertEquals(List.of(skill), restored.officers.get(0).getSkillPicks());
            assertEquals(2f, captain.getStats().getSkillLevel(skill));
        }
    }

    @Test void skillsSpentPointsAndTheLearnedBlueprintSurviveAnOlderArchiveWithoutCrossingPlayers() throws Exception {
        var priorSector = Global.getSector();
        var priorSound = Global.getSoundPlayer();
        try {
            installArchiveEngine();
            Global.setSoundPlayer(proxy(SoundPlayerAPI.class, (method, args) -> null));
            var a = new Assets("A", 14_000);
            var b = new Assets("B", 14_000);
            a.playerStats = playerSheet(15, 330_000L, 3, "derelict_contingent");
            b.playerStats = playerSheet(15, 330_000L, 5, "derelict_contingent");
            var olderA = CoopGuestSnapshotFactory.capture(a.sector, "room", "A", "A", "campaign", "seed", 1000);
            assertFalse(olderA.getFleetImage().isEmpty());
            Global.setSector(a.sector);
            a.playerStats.setSkillLevel("derelict_contingent", 0);
            a.playerStats.setSkillLevel("hull_restoration", 1);
            var debit = new CareerTransfers.Effect("port.parley." + UUID.randomUUID() + ".story", "A", NativeStoryPointReceipt.KIND,
                    NativeStoryPointReceipt.JAIL, "port", -1);
            var receipts = new HashMap<String, String>();
            assertEquals("APPLIED", NativeStoryPointReceipt.apply(debit, "test-proof", a.fleet, receipts,
                    fleet -> true, "原生故事点选择"));
            var blueprint = new ShipBlueprintItemPlugin();
            a.campaignUI = proxy(CampaignUIAPI.class, (method, args) -> method.equals("getMessageDisplay")
                    ? proxy(MessageDisplayAPI.class, (name, unused) -> null) : null);
            blueprint.init(proxy(CargoStackAPI.class, (method, args) -> method.equals("getSpecialDataIfSpecial")
                    ? new SpecialItemData(Items.SHIP_BP, "wolf") : null));
            blueprint.performRightClickAction();
            assertTrue(a.knownShips.contains("wolf"));

            CoopGuestFleetImage.restore(a.sector, olderA);
            assertEquals(2, a.playerStats.getStoryPoints());
            assertEquals(1f, a.playerStats.getSkillLevel("hull_restoration"));
            assertEquals(0f, a.playerStats.getSkillLevel("derelict_contingent"));
            assertEquals(Set.of("wolf"), a.knownShips);
            assertEquals(5, b.playerStats.getStoryPoints());
            assertEquals(1f, b.playerStats.getSkillLevel("derelict_contingent"));
            assertTrue(b.knownShips.isEmpty());

            var archiveA = CoopGuestSnapshotFactory.capture(a.sector, "room", "A", "A", "campaign", "seed", 2100);
            var archiveB = CoopGuestSnapshotFactory.capture(b.sector, "room", "B", "B", "campaign", "seed", 2101);
            var restoredA = new Assets("A", 0);
            var restoredB = new Assets("B", 0);
            restoredA.playerStats = playerSheet(1, 0, 0, "");
            restoredB.playerStats = playerSheet(1, 0, 0, "");
            CoopGuestFleetImage.restore(restoredA.sector, CoopGuestSnapshot.decodeBody(archiveA.encodeBody()));
            CoopGuestFleetImage.restore(restoredB.sector, CoopGuestSnapshot.decodeBody(archiveB.encodeBody()));
            CoopGuestFleetImage.restore(restoredA.sector, olderA);
            assertEquals(2, restoredA.playerStats.getStoryPoints());
            assertEquals(1f, restoredA.playerStats.getSkillLevel("hull_restoration"));
            assertEquals(0f, restoredA.playerStats.getSkillLevel("derelict_contingent"));
            assertEquals(Set.of("wolf"), restoredA.knownShips);
            assertEquals(5, restoredB.playerStats.getStoryPoints());
            assertEquals(1f, restoredB.playerStats.getSkillLevel("derelict_contingent"));
            assertEquals(0f, restoredB.playerStats.getSkillLevel("hull_restoration"));
            assertTrue(restoredB.knownShips.isEmpty());
        } finally {
            Global.setSector(priorSector);
            Global.setSoundPlayer(priorSound);
        }
    }

    private static MutableCharacterStatsAPI playerSheet(int level, long xp, int story, String skill) {
        var stats = archiveOfficer().getStats();
        stats.setLevel(level);
        stats.setXP(xp);
        stats.setStoryPoints(story);
        if (!skill.isEmpty()) stats.setSkillLevel(skill, 1);
        return stats;
    }

    @Test void everySeatResumesItsOwnSalaryWhenAnotherOrderAddsTheSameAmount() {
        for (String actor:SEATS) for (boolean interruptedAfterWrite:List.of(false,true)) {
            var fixture=new Assets(actor,100);
            var host=new CareerTransfers(new HashMap<>(),"host");
            var salary=new CareerTransfers.Effect("contract.salary.0.1",actor,"CREDITS","","",1200);
            var gift=new CareerTransfers.Effect("different-award",actor,"CREDITS","","",1200);
            host.queue(salary);
            String ticket=(String)host.transport(salary).get("assetAuthority");
            fixture.wallet.cut=interruptedAfterWrite?2:1;
            assertEquals("REVIEW",fixture.transfers.applyHosted(actor,salary,ticket,fixture.fleet));
            assertEquals(100f,fixture.wallet.get());
            host.acknowledge(actor,salary.id(),"REVIEW");
            assertEquals("APPLIED",fixture.transfers.apply(actor,gift,fixture.fleet));
            assertEquals(1300f,fixture.wallet.get());
            assertTrue(host.recheck(salary));
            for (String other:SEATS) if (!actor.equals(other)) assertEquals("REVIEW",
                    fixture.transfers.applyHosted(other,salary,ticket,fixture.fleet));
            var reloaded=new CareerTransfers(fixture.save,"local");
            assertEquals("APPLIED",reloaded.applyHosted(actor,salary,ticket,fixture.fleet));
            assertEquals(2500f,fixture.wallet.get());
            assertEquals(2,fixture.wallet.completed);
            var proof=CareerAssetCheckpoint.validate(fixture.image(),actor);
            assertEquals(0,host.acceptCheckpoint("other",proof));
            assertEquals(1,host.acceptCheckpoint(actor,proof));
            assertEquals("APPLIED",host.status(salary.id()));
            assertEquals(0,host.acceptCheckpoint(actor,proof));
            assertEquals("APPLIED",reloaded.applyHosted(actor,salary,ticket,fixture.fleet));
            assertEquals(2500f,fixture.wallet.get());
            assertEquals(2,fixture.wallet.completed);
        }
    }

    @Test void neitherAnOldApplyingBalanceNorARewoundAuthorityCanClaimDelivery() {
        var f=new Assets("A",1300);
        var salary=new CareerTransfers.Effect("contract.salary.0.1","A","CREDITS","","",1200);
        CareerBoard.table(f.save,"receipts."+CareerBoard.hash("local")).put(salary.id(),
                json(Map.of("state","APPLYING","hash",CareerAssetCheckpoint.effectHash(salary),"after","1300.0")));
        assertEquals("REVIEW",f.transfers.apply("A",salary,f.fleet));
        assertEquals(1300f,f.wallet.get());
        var actual=new Assets("A",100);
        var first=new CareerTransfers(new HashMap<>(),"host");
        first.queue(salary);
        String original=(String)first.transport(salary).get("assetAuthority");
        assertEquals("APPLIED",actual.transfers.applyHosted("A",salary,original,actual.fleet));
        var rewind=new CareerTransfers(new HashMap<>(),"host");
        rewind.queue(salary);
        String replacement=(String)rewind.transport(salary).get("assetAuthority");
        assertNotEquals(original,replacement);
        assertEquals(0,rewind.acceptCheckpoint("A",actual.image()));
        assertEquals("REVIEW",actual.transfers.applyHosted("A",salary,replacement,actual.fleet));
        assertEquals(1300f,actual.wallet.get());
    }

    @Test void partialSalvageRetriesOnlyTheUnwrittenStackAndDoesNotRecreateConsumedGoods() {
        for (String owner:SEATS) {
            var f=new Assets(owner,0);
            var card=f.capture(0,.5f);
            f.deferFuel=true;
            assertTrue(f.claim(card).contains("待核对"));
            assertEquals(0f,f.fuel);
            f.deferFuel=false;
            var reopened=new CareerTransfers(f.save,"local");
            assertEquals("打捞物资已入舱",WreckLootReceipts.claim(f.sector,reopened,owner,card,"CLAIM"));
            assertEquals(.5f,f.fuel);
            assertEquals(2,f.fuelWrites);
            f.fuel=0;
            assertEquals("打捞物资已入舱",f.claim(card));
            assertEquals(0f,f.fuel);
            assertEquals(2,f.fuelWrites);
        }
    }

    @Test void outOfDateInventoryKeepsTheLiveClaimAndTheRecipientsTransfer() throws Exception {
        installArchiveEngine();
        for (String owner:SEATS) for (String recipient:SEATS) {
            if (owner.equals(recipient)) continue;
            var local=new Assets(owner,0);
            var receiver=new Assets(recipient,0);
            var offered=local.capture(0,.5f);
            var oldImage=local.image();
            var wreck=WreckLootReceipts.portable(local.sector,owner);
            var old=archive(owner,oldImage,wreck,Map.of());
            assertEquals("打捞物资已入舱",local.claim(offered));
            assertTrue(CoopGuestFleetImage.recoveryNote(local.sector,old).contains("保留现有货舱"));
            CoopGuestFleetImage.restore(local.sector,old);
            CoopGuestFleetImage.restore(local.sector,old);
            assertEquals(.5f,local.fuel);
            var paidImage=local.image();
            var paidWreck=WreckLootReceipts.portable(local.sector,owner);
            var paidHold=Map.of(json(List.of("RESOURCES","fuel","","")),Float.toString(.5f));
            var afterClaim=archive(owner,paidImage,paidWreck,paidHold);
            local.fuel=0;
            receiver.fuel=.5f;
            assertTrue(CoopGuestFleetImage.recoveryNote(local.sector,afterClaim).contains("保留现有货舱"));
            CoopGuestFleetImage.restore(local.sector,afterClaim);
            CoopGuestFleetImage.restore(local.sector,afterClaim);
            assertEquals(0f,local.fuel);
            assertEquals(.5f,receiver.fuel);
            assertEquals("打捞物资已入舱",local.claim(offered));
            assertEquals(.5f,local.fuel+receiver.fuel);
            var fresh=new Assets(owner,0);
            CoopGuestFleetImage.restore(fresh.sector,old);
            assertEquals("打捞物资已入舱",fresh.claim(offered));
            assertEquals(.5f,fresh.fuel);
            var replacement=new Assets(owner,0);
            replacement.fuel=.75f;
            replacement.interruptInventoryRestore=true;
            assertThrows(IllegalStateException.class,()->CoopGuestFleetImage.restore(replacement.sector,afterClaim));
            assertEquals(.75f,replacement.fuel);
            assertTrue(WreckLootReceipts.cards(replacement.sector,replacement.transfers,owner).isEmpty());
            CoopGuestFleetImage.restore(replacement.sector,afterClaim);
            CoopGuestFleetImage.restore(replacement.sector,afterClaim);
            assertEquals(.5f,replacement.fuel);
            assertTrue(WreckLootReceipts.cards(replacement.sector,replacement.transfers,owner).isEmpty());
        }
    }

    @Test void latestCompleteArchiveStaysAvailableAfterTransferAndUnrelatedGuestReports() throws Exception {
        var room=new Assets("H",0);
        var recovery=new CareerFleetRecovery(room.sector,"campaign","room",()->5_000L);
        for (String player:List.of("A","B","C")) {
            var source=new Assets(player,0);
            var card=source.capture(0,.5f);
            source.claim(card);
            var journal=source.image();
            var wreck=WreckLootReceipts.portable(source.sector,player);
            var before=archive(player,journal,wreck,Map.of(json(List.of("RESOURCES","fuel","","")),"0.5"));
            before.setCapturedAtMillis(1_000);
            assertTrue(CoopGuestSnapshotStore.rememberComplete(room.save,before));
            room.save.put(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY,Map.of(player,before));
            CoopGuestSnapshotStore.protect(room.save,player,before);
            var after=archive(player,journal,wreck,Map.of());
            after.setCapturedAtMillis(2_000);
            assertTrue(CoopGuestSnapshotStore.rememberComplete(room.save,after));
            var empty=new Assets(player,0);
            var stale=archive(player,empty.image(),Map.of(),Map.of());
            stale.setCapturedAtMillis(3_000);
            assertFalse(CoopGuestSnapshotStore.rememberComplete(room.save,stale));
            assertSame(after,CoopGuestSnapshotStore.lastComplete(room.save,player));
            assertSame(after,CoopOfflineFleetArchive.exportable(room.save,player,false));

            var requests=new ArrayList<Map<String,Object>>();
            var last=recovery.hostCards(player,"seed").stream()
                    .filter(row->row.id().equals("fleetArchive:lastComplete")).findFirst().orElseThrow();
            recovery.select(player,"seed",last,"ARCHIVE_FETCH",requests::add);
            assertEquals(1,requests.size());
            var parts=new ArrayList<Map<String,Object>>();
            recovery.serve(player,"seed",requests.get(0),parts::add);
            assertTrue(parts.get(0).containsKey("part"));
            assertTrue(recovery.accept(player,"seed",parts.get(0),requests::add).contains("已收到"));
            parts.clear();
            recovery.serve(player,"seed",Map.of("request",UUID.randomUUID().toString(),"offset",0,
                    "slot","fleetArchive:protected","stamp","1000"),parts::add);
            assertTrue(parts.get(0).containsKey("error"));
        }
    }

    @Test void everySmallCreditBelongsToItsOwnerAcrossClaimOrdersAndReload() {
        for (String owner:SEATS) for (List<Float> order:List.of(List.of(.75f,.25f),List.of(.25f,.75f),List.of(.25f,.25f,.25f,.25f))) {
            var f=new Assets(owner,10_000_000);
            var cards=new ArrayList<CareerBoard.Card>();
            for (int i=0;i<order.size();i++) {
                var card=f.capture(order.get(i),0);
                cards.add(card);
                f.claim(card);
                if (i+1<order.size()) assertEquals(10_000_000f,f.wallet.get());
                var current=CareerAssetCheckpoint.validate(f.image(),owner);
                CareerAssetCheckpoint.prepareRestore(f.sector,owner,current).run();
            }
            assertEquals(10_000_001f,f.wallet.get());
            assertEquals(0,CareerAssetCheckpoint.carry(f.save,owner).signum());
            for (var card:cards) f.claim(card);
            assertEquals(10_000_001f,f.wallet.get());
        }
        var small=new Assets("A",0);
        small.claim(small.capture(.0003f,0));
        assertEquals(.0003f,small.wallet.get());
        var large=new Assets("B",10_000_000);
        large.claim(large.capture(.75f,0));
        assertEquals(10_000_000f,large.wallet.get());
        assertEquals("0.75",CareerAssetCheckpoint.carry(large.save,"B").toPlainString());
        var notYetPaid=CareerAssetCheckpoint.validate(large.image(),"B");
        large.wallet.set(100);
        CareerAssetCheckpoint.payCarry(large.save,"B",large.fleet);
        assertEquals(100.75f,large.wallet.get());
        assertEquals(0,CareerAssetCheckpoint.carry(large.save,"B").signum());
        assertFalse(CareerAssetCheckpoint.hasLaterOrDifferent(notYetPaid,CareerAssetCheckpoint.validate(large.image(),"B")));
    }

    @Test void originalPlanetkillerRebindsToARebuiltStackAndCanOnlyBeDeliveredOnce() {
        for (String player:SEATS) {
            var f=new Assets(player,0);
            var award=new CareerTransfers.Effect(CareerEntitlements.CARD_PREFIX+"recovered",player,"SPECIAL",Items.PLANETKILLER,"",1);
            f.cutAfterArtifact=true;
            assertEquals("APPLIED",f.transfers.apply(player,award,f.fleet));
            assertEquals(award.id(),f.transfers.readyRecoveredPlanetkiller(player,f.fleet));
            var original=f.artifact;
            var restored=new Assets(player,0);
            restored.buildArtifact();
            assertNotSame(original,restored.artifact);
            assertNull(restored.transfers.readyRecoveredPlanetkiller(player,restored.fleet));
            var booked=CareerAssetCheckpoint.validate(f.image(),player);
            var other=SEATS.stream().filter(seat->!player.equals(seat)).findFirst().orElseThrow();
            assertThrows(IllegalArgumentException.class,()->CareerAssetCheckpoint.validate(booked,other));
            CareerAssetCheckpoint.prepareRestore(restored.sector,player,booked).run();
            assertEquals(award.id(),restored.transfers.readyRecoveredPlanetkiller(player,restored.fleet));
            var attempts=new AtomicInteger();
            var offer=new NativePlanetkillerUse.Offer(award.id(),"target","contact",NativePlanetkillerUse.Branch.HEGEMONY);
            assertTrue(restored.transfers.turnInSelectedPlanetkiller(player,restored.fleet,0,offer,()->{
                restored.artifact=null;
                attempts.incrementAndGet();
                return true;
            },()->attempts.get()==1));
            assertFalse(restored.transfers.turnInSelectedPlanetkiller(player,restored.fleet,0,offer,
                    ()->{attempts.incrementAndGet();return true;},()->true));
            assertEquals(1,attempts.get());
            assertNull(restored.transfers.readyRecoveredPlanetkiller(player,restored.fleet));
        }
    }

    @Test void roomReservesTheOriginalArtifactForOneBranchAndOneSeat() {
        var f=new Assets("H",0);
        var award=new CareerTransfers.Effect(CareerEntitlements.CARD_PREFIX+"recovered","A","SPECIAL",Items.PLANETKILLER,"",1);
        f.transfers.queue(award);
        f.transfers.acknowledge("A",award.id(),"APPLIED");
        var room=new NativePlanetkillerUse(f.sector,f.transfers);
        var executor=NativePlanetkillerUse.Branch.EXECUTOR;
        assertTrue(room.reserve("A",award.id(),executor,"market","post"));
        assertTrue(room.reserve("A",award.id(),executor,"market","post"));
        assertFalse(room.reserve("A",award.id(),NativePlanetkillerUse.Branch.PATHER,"base","commander"));
        assertFalse(room.reserve("B",award.id(),executor,"market","post"));
        assertFalse(room.reserve("A",award.id(),executor,"other-market","post"));
        room.completed("A",award.id(),executor,"market","post");
        assertFalse(room.reserve("A",award.id(),executor,"market","post"));
    }

    @Test void longCampaignOnlyConsultsThreePendingEffectsAfterIndexingHistory() {
        var save=new HashMap<String,Object>();
        var reads=new AtomicInteger();
        var history=new LinkedHashMap<String,String>() {
            @Override public Set<Map.Entry<String,String>> entrySet() {reads.incrementAndGet();return super.entrySet();}
        };
        var states=CareerBoard.table(save,"effectResults");
        save.put("coop.career.effects.v1",history);
        for (int i=0;i<10_000;i++) {
            var old=new CareerTransfers.Effect("older-"+i,"A","CREDITS","","",1);
            history.put(old.id(),json(old.wire()));
            states.put(old.id(),"APPLIED");
        }
        var transfers=new CareerTransfers(save,"host");
        var pending=new ArrayList<CareerTransfers.Effect>();
        for (int i=0;i<3;i++) {
            var effect=new CareerTransfers.Effect("next-"+i,"A","CREDITS","","",1);
            pending.add(effect);
            CareerTransfers.queue(save,effect);
        }
        reads.set(0);
        for (int scan=0;scan<10;scan++) assertEquals(pending,transfers.pending("A"));
        assertEquals(0,reads.get());
    }

    private static CoopGuestSnapshot archive(String owner,Map<String,Object> asset,Map<String,Object> wreck,
                                             Map<String,String> cargo) throws Exception {
        var detail=new CoopStoredShipDetails(CareerAssetCheckpointTest.class).captureShipDetail(flagship("archived-ship"));
        var ship=Map.<String,Object>of("refit",detail.encode(),"captain","","moth",0,"crash",0,"prior","0.0","tags",List.of());
        String contents=json(Map.of("assetCheckpoint",asset,"wreckSalvage",wreck,"credits","0.0","cargo",cargo,
                "ships",Map.of(detail.memberId(),ship),"flagship",detail.memberId(),"officers",Map.of(),"promotions",Map.of()));
        var bytes=new ByteArrayOutputStream();
        try(var zipped=new GZIPOutputStream(bytes)){zipped.write(contents.getBytes(StandardCharsets.UTF_8));}
        var snapshot=new CoopGuestSnapshot();
        snapshot.setPlayerId(owner);
        snapshot.setSessionId("session");
        snapshot.setCampaignId("campaign");
        snapshot.setSeedString("seed");
        snapshot.setShips(List.of(new CoopGuestSnapshot.Ship(detail.memberId(),detail.hullSpecId(),detail.baseVariantId(),
                "Recovery frigate","",0,1,"","","")));
        snapshot.setFleetImage(Base64.getEncoder().encodeToString(bytes.toByteArray()));
        return snapshot;
    }

    static void installArchiveEngine() {
        Global.setFactory(proxy(FactoryAPI.class,(method,args)->switch(method) {
            case "createCargo" -> new Assets("detached",0).cargo;
            case "createFleetMember" -> flagship("temporary-ship");
            case "createPerson" -> archiveOfficer();
            case "createOfficerData" -> archiveOfficerData((PersonAPI)args[0]);
            default -> null;
        }));
        Global.setSettings(proxy(SettingsAPI.class,(method,args)->switch(method) {
            case "doesVariantExist" -> true;
            case "getHullSpec" -> variant().getHullSpec();
            case "getCommoditySpec" -> proxy(CommoditySpecAPI.class,(name,unused)->null);
            case "getSpecialItemSpec" -> proxy(SpecialItemSpecAPI.class,(name,unused)->null);
            case "getSkillSpec" -> proxy(SkillSpecAPI.class,(name,unused)->"getId".equals(name)?args[0]:null);
            case "getWeaponSpec" -> proxy(WeaponSpecAPI.class,(name,unused)->"getWeaponId".equals(name)?args[0]:null);
            case "getFighterWingSpec" -> proxy(FighterWingSpecAPI.class,(name,unused)->"getId".equals(name)?args[0]:null);
            default -> null;
        }));
    }

    static FleetMemberAPI flagship(String id) {
        String[] identity={id};
        String[] name={"Recovery frigate"};
        PersonAPI[] captain={null};
        ShipVariantAPI[] refit={variant()};
        var condition=new HashMap<String,Object>();
        var repair=proxy(RepairTrackerAPI.class,(method,args)->switch(method) {
            case "setMothballed", "setCrashMothballed", "setCRPriorToMothballing", "setCR" -> {
                condition.put(method,args[0]);yield null;
            }
            case "getBaseCR" -> condition.get("setCR");
            case "isMothballed" -> condition.get("setMothballed");
            case "isCrashMothballed" -> condition.get("setCrashMothballed");
            case "getCRPriorToMothballing" -> condition.get("setCRPriorToMothballing");
            default -> null;
        });
        return proxy(FleetMemberAPI.class,(method,args)->switch(method) {
            case "getId" -> identity[0];
            case "setId" -> {identity[0]=(String)args[0];yield null;}
            case "getShipName" -> name[0];
            case "setShipName" -> {name[0]=(String)args[0];yield null;}
            case "getVariant" -> refit[0];
            case "getHullId" -> refit[0].getHullSpec().getHullId();
            case "setVariant" -> {refit[0]=(ShipVariantAPI)args[0];yield null;}
            case "getCaptain" -> captain[0];
            case "setCaptain" -> {captain[0]=(PersonAPI)args[0];yield null;}
            case "getRepairTracker" -> repair;
            default -> null;
        });
    }

    static PersonAPI archiveOfficer() {
        var person=new HashMap<String,Object>();
        var levels=new HashMap<String,Object>();
        var skills=new LinkedHashMap<String,Float>();
        var tags=new java.util.LinkedHashSet<String>();
        var flags=coop.testing.ApiProxies.memory(new HashMap<>());
        var stats=proxy(MutableCharacterStatsAPI.class,(method,args)->switch(method) {
            case "getSkillsCopy" -> skills.entrySet().stream().map(skill->proxy(MutableCharacterStatsAPI.SkillLevelAPI.class,
                    (name,input)->switch(name) {
                        case "getSkill" -> Global.getSettings().getSkillSpec(skill.getKey());
                        case "getLevel" -> skill.getValue();
                        default -> null;
                    })).toList();
            case "getSkillLevel" -> skills.getOrDefault((String)args[0],0f);
            case "setSkillLevel" -> {skills.put((String)args[0],((Number)args[1]).floatValue());yield null;}
            case "getXP", "getLevel", "getPoints", "getStoryPoints", "getBonusXp", "getDeferredBonusXp" ->
                    levels.get("set" + method.substring(3));
            case "setXP", "setLevel", "setPoints", "setStoryPoints", "setBonusXp", "setDeferredBonusXp" -> {
                levels.put(method,args[0]);yield null;
            }
            case "isPlayerStats" -> true;
            case "spendStoryPoints" -> {
                levels.put("setStoryPoints", (int) levels.getOrDefault("setStoryPoints", 0) - (int) args[0]);
                yield null;
            }
            default -> null;
        });
        return proxy(PersonAPI.class,(method,args)->switch(method) {
            case "getId" -> person.get("setId");
            case "getName" -> person.get("setName");
            case "getNameString" -> ((FullName)person.get("setName")).getFullName();
            case "getGender" -> ((FullName)person.get("setName")).getGender();
            case "getFaction" -> proxy(FactionAPI.class,(name,unused)->"getId".equals(name)?person.get("setFaction"):null);
            case "getPersonalityAPI" -> proxy(PersonalityAPI.class,(name,unused)->"getId".equals(name)?person.get("setPersonality"):null);
            case "getPortraitSprite" -> person.get("setPortraitSprite");
            case "getRankId" -> person.get("setRankId");
            case "getPostId" -> person.get("setPostId");
            case "getAICoreId" -> person.get("setAICoreId");
            case "getMemoryWithoutUpdate" -> flags;
            case "getStats" -> stats;
            case "getTags" -> tags;
            case "addTag" -> {tags.add((String)args[0]);yield null;}
            case "setId", "setName", "setFaction", "setPersonality", "setPortraitSprite", "setRankId", "setPostId", "setAICoreId" -> {
                person.put(method,args[0]);yield null;
            }
            default -> null;
        });
    }

    static OfficerDataAPI archiveOfficerData(PersonAPI person) {
        var picks=new ArrayList<String>();
        var made=new java.util.concurrent.atomic.AtomicBoolean();
        return proxy(OfficerDataAPI.class,(method,args)->switch(method) {
            case "getPerson" -> person;
            case "getSkillPicks" -> picks;
            case "isMadePicks" -> made.get();
            case "makeSkillPicks" -> {made.set(true);yield null;}
            default -> null;
        });
    }

    private static ShipVariantAPI variant() {
        var hull=proxy(ShipHullSpecAPI.class,(method,args)->"getHullId".equals(method)?"wolf":null);
        var sMods=new java.util.LinkedHashSet<String>();
        var builtIns=new java.util.LinkedHashSet<String>();
        var tags=new java.util.LinkedHashSet<String>();
        return proxy(ShipVariantAPI.class,(method,args)->switch(method) {
            case "getHullSpec" -> hull;
            case "getHullVariantId" -> "wolf_Hull";
            case "clone" -> {var copy=variant();tags.forEach(copy::addTag);yield copy;}
            case "getSMods" -> sMods;
            case "getSModdedBuiltIns" -> builtIns;
            case "getTags" -> tags;
            case "addTag" -> {tags.add((String)args[0]);yield null;}
            default -> null;
        });
    }

    static final class Wallet extends MutableValue {
        int cut,completed;
        Wallet(float credits){super(credits);}
        @Override public void add(float amount){
            int fault=cut;
            cut=0;
            if (fault==1) throw new IllegalStateException("before wallet mutation");
            super.add(amount);
            if (fault==2) throw new IllegalStateException("after wallet mutation");
            completed++;
        }
    }

    static final class Assets {
        final String owner;
        final Wallet wallet;
        final Map<String,Object> save=new LinkedHashMap<>();
        final CareerTransfers transfers=new CareerTransfers(save,"local");
        final CargoAPI cargo;
        final CampaignFleetAPI fleet;
        final SectorAPI sector;
        final List<FleetMemberAPI> ships=new ArrayList<>(List.of(flagship("own-ship")));
        final List<OfficerDataAPI> officers=new ArrayList<>();
        final Set<String> knownShips = new java.util.HashSet<>();
        FleetMemberAPI flagship=ships.get(0);
        MutableCharacterStatsAPI playerStats;
        CampaignUIAPI campaignUI;
        final Map<Equipment,Float> equipment=new LinkedHashMap<>();
        CargoStackAPI artifact;
        float fuel;
        int marines;
        int writesBeforeInterrupt=-1;
        int fuelWrites,fuelReadFailures,failFuelReadsAfterWrite;
        boolean deferFuel,cutAfterArtifact,interruptInventoryRestore,unreadableOfficer;

        Assets(String owner,float balance){
            this.owner=owner;
            wallet=new Wallet(balance);
            cargo=proxy(CargoAPI.class,(method,args)->switch(method) {
                case "getCredits" -> wallet;
                case "getMarines" -> marines;
                case "getCommodityQuantity" -> {
                    if (fuelReadFailures>0) {fuelReadFailures--;throw new IllegalStateException("fuel not readable");}
                    yield fuel;
                }
                case "getQuantity" -> args[0]==CargoAPI.CargoItemType.SPECIAL
                        ?(artifact!=null && (args[1]==null || args[1].equals(artifact.getSpecialDataIfSpecial()))?1f:0f):fuel;
                case "getNumWeapons" -> equipment.getOrDefault(new Equipment(CargoAPI.CargoItemType.WEAPONS,
                        (String) args[0]), 0f).intValue();
                case "getNumFighters" -> equipment.getOrDefault(new Equipment(CargoAPI.CargoItemType.FIGHTER_CHIP,
                        (String) args[0]), 0f).intValue();
                case "addWeapons", "addFighters" -> {
                    var type = method.equals("addWeapons") ? CargoAPI.CargoItemType.WEAPONS : CargoAPI.CargoItemType.FIGHTER_CHIP;
                    equipment.merge(new Equipment(type, (String) args[0]), ((Number) args[1]).floatValue(), Float::sum);
                    yield null;
                }
                case "getStacksCopy" -> {
                    var stacks=new ArrayList<CargoStackAPI>();
                    if (artifact!=null) stacks.add(artifact);
                    if (fuel>0) stacks.add(fuel(fuel));
                    equipment.forEach((item,amount)->stacks.add(item.stack(amount)));
                    yield stacks;
                }
                case "createCopy" -> {
                    var copy=new Assets(owner,wallet.get());
                    copy.fuel=fuel;
                    if (artifact!=null) copy.buildArtifact(artifact.getSpecialDataIfSpecial().getData());
                    copy.equipment.putAll(equipment);
                    yield copy.cargo;
                }
                case "removeStack" -> {
                    var stack=(CargoStackAPI)args[0];
                    if (stack==artifact) artifact=null;
                    else if (stack.isCommodityStack()) fuel-=stack.getSize();
                    else equipment.remove(Equipment.of(stack));
                    yield null;
                }
                case "addFromStack" -> {
                    if (interruptInventoryRestore) {
                        interruptInventoryRestore=false;
                        throw new IllegalStateException("before restoring original cargo");
                    }
                    if (writesBeforeInterrupt==0) {
                        writesBeforeInterrupt=-1;
                        throw new IllegalStateException("interrupted after one cargo write");
                    }
                    if (writesBeforeInterrupt>0) writesBeforeInterrupt--;
                    var stack=(CargoStackAPI)args[0];
                    if (stack.isSpecialStack()) buildArtifact(stack.getSpecialDataIfSpecial().getData());
                    else if (stack.isCommodityStack()) fuel+=stack.getSize();
                    else equipment.merge(Equipment.of(stack),stack.getSize(),Float::sum);
                    yield null;
                }
                case "addItems" -> {
                    if (args[0]==CargoAPI.CargoItemType.SPECIAL) buildArtifact(((SpecialItemData)args[1]).getData());
                    else if (args[0]==CargoAPI.CargoItemType.WEAPONS || args[0]==CargoAPI.CargoItemType.FIGHTER_CHIP)
                        equipment.merge(new Equipment((CargoAPI.CargoItemType)args[0],(String)args[1]),((Number)args[2]).floatValue(),Float::sum);
                    else {fuelWrites++;if(!deferFuel) fuel+=((Number)args[2]).floatValue();}
                    fuelReadFailures=failFuelReadsAfterWrite;
                    failFuelReadsAfterWrite=0;
                    yield null;
                }
                case "addCommodity" -> {
                    fuelWrites++;
                    if (!deferFuel) fuel+=((Number)args[1]).floatValue();
                    fuelReadFailures=failFuelReadsAfterWrite;
                    failFuelReadsAfterWrite=0;
                    yield null;
                }
                case "removeItems" -> {fuel-=((Number)args[2]).floatValue();yield true;}
                case "removeCommodity" -> {fuel-=((Number)args[1]).floatValue();yield null;}
                case "addSpecial" -> {buildArtifact();if(cutAfterArtifact) throw new IllegalStateException("after stock addition");yield null;}
                default -> null;
            });
            var members=proxy(FleetDataAPI.class,(method,args)->switch(method) {
                case "getMembersListCopy" -> List.copyOf(ships);
                case "getOfficersCopy" -> unreadableOfficer
                        ?List.of(proxy(OfficerDataAPI.class,(name,unused)->null)):List.copyOf(officers);
                case "addOfficer" -> {officers.add((OfficerDataAPI)args[0]);yield null;}
                case "removeOfficer" -> {officers.removeIf(data->data.getPerson()==args[0]);yield null;}
                case "addFleetMember" -> {ships.add((FleetMemberAPI)args[0]);yield null;}
                case "removeFleetMember" -> {ships.remove(args[0]);yield null;}
                case "setFlagship" -> {flagship=(FleetMemberAPI)args[0];yield null;}
                default -> null;
            });
            fleet=proxy(CampaignFleetAPI.class,(method,args)->switch(method){
                case "getCargo" -> cargo;
                case "getFleetData" -> members;
                case "getFlagship" -> flagship;
                case "isAlive" -> true;
                default -> null;
            });
            var faction = proxy(FactionAPI.class, (method, args) -> switch (method) {
                case "getKnownShips" -> knownShips;
                case "knowsShip" -> knownShips.contains(args[0]);
                case "addKnownShip" -> { knownShips.add((String) args[0]); yield null; }
                case "removeKnownShip" -> { knownShips.remove(args[0]); yield null; }
                default -> method.startsWith("getKnown") ? Set.of() : null;
            });
            sector=proxy(SectorAPI.class,(method,args)->switch(method){
                case "getPlayerFleet" -> fleet;
                case "getPersistentData" -> save;
                case "getPlayerFaction" -> faction;
                case "getPlayerStats" -> playerStats;
                case "getCampaignUI" -> campaignUI;
                case "getCharacterData" -> proxy(CharacterDataAPI.class,(name,unused)->"getHullMods".equals(name)?Set.of():null);
                default -> null;
            });
        }

        void buildArtifact(){buildArtifact(null);}

        void buildArtifact(String data){
            var stock=new SpecialItemData(Items.PLANETKILLER,data);
            artifact=proxy(CargoStackAPI.class,(method,args)->switch(method) {
                case "isSpecialStack" -> true;
                case "getData","getSpecialDataIfSpecial" -> stock;
                case "getCargo" -> cargo;
                case "getType" -> CargoAPI.CargoItemType.SPECIAL;
                case "getSize" -> 1f;
                default -> null;
            });
        }

        CareerBoard.Card capture(float credits,float quantity) {
            var drop=proxy(CargoAPI.class,(method,args)->switch(method){
                case "getCredits" -> new MutableValue(credits);
                case "getStacksCopy" -> quantity>0?List.of(fuel(quantity)):List.of();
                default -> null;
            });
            assertTrue(WreckLootReceipts.capture(sector,owner,new SharedWreckSalvage.Attempt("wreck",UUID.randomUUID().toString(),"salPerform"),drop));
            return WreckLootReceipts.cards(sector,transfers,owner).get(0);
        }

        String claim(CareerBoard.Card card){return WreckLootReceipts.claim(sector,transfers,owner,card,"CLAIM");}
        Map<String,Object> image(){return CareerAssetCheckpoint.portable(sector,owner);}

        private static CargoStackAPI fuel(float quantity) {
            return proxy(CargoStackAPI.class,(method,args)->switch(method) {
                case "getCommodityId","getData" -> "fuel";
                case "isCommodityStack" -> true;
                case "getType" -> CargoAPI.CargoItemType.RESOURCES;
                case "getSize" -> quantity;
                default -> null;
            });
        }
    }

    record Equipment(CargoAPI.CargoItemType type,String id) {
        static Equipment of(CargoStackAPI stack) {
            return new Equipment(stack.getType(),stack.isWeaponStack()?stack.getWeaponSpecIfWeapon().getWeaponId()
                    :stack.getFighterWingSpecIfWing().getId());
        }

        CargoStackAPI stack(float quantity) {
            return proxy(CargoStackAPI.class,(method,args)->switch(method) {
                case "getType" -> type;
                case "getSize" -> quantity;
                case "isWeaponStack" -> type==CargoAPI.CargoItemType.WEAPONS;
                case "isFighterWingStack" -> type==CargoAPI.CargoItemType.FIGHTER_CHIP;
                case "getWeaponSpecIfWeapon" -> Global.getSettings().getWeaponSpec(id);
                case "getFighterWingSpecIfWing" -> Global.getSettings().getFighterWingSpec(id);
                default -> null;
            });
        }
    }
}
