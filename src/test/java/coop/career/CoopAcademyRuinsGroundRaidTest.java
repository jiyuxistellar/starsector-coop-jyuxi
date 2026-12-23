package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.SoundPlayerAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.GroundRaidTargetPickerDelegate;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.VisualPanelAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.GroundRaidObjectivesListener.RaidResultData;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.campaign.rules.RulesAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.fleet.MutableMarketStatsAPI;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins.Stage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AddRaidObjective.CustomRaidObjective;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.AddRaidObjective.CustomRaidObjectiveAdder;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MarketCMD;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.campaign.CoopStoryChainGate;
import coop.seed.CoopSeedSync;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static coop.career.CoopGuestGateTransitTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopAcademyRuinsGroundRaidTest {
    private SectorAPI priorSector;
    private FactoryAPI priorFactory;
    private SettingsAPI priorSettings;
    private SoundPlayerAPI priorSound;
    private World host, guest;
    private CoopAcademyRuinsMission mission;
    private ResearchCustody custody;
    private CareerTransfers transfers;

    @BeforeEach void campaignSave() throws Exception {
        priorSector = Global.getSector();
        priorFactory = Global.getFactory();
        priorSettings = Global.getSettings();
        priorSound = Global.getSoundPlayer();
        Global.setFactory(proxy(FactoryAPI.class, (name, args) -> switch (name) {
            case "createMemory" -> memory(new HashMap<>());
            case "createCargo" -> proxy(CargoAPI.class, (m, a) -> switch (m) {
                case "getCredits" -> new MutableValue();
                case "isEmpty" -> true;
                default -> null;
            });
            default -> null;
        }));
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getColor" -> Color.WHITE;
            case "getFloat" -> 100f;
            case "getCommoditySpec" -> proxy(CommoditySpecAPI.class, (m, a) -> "marines");
            default -> null;
        }));
        Global.setSoundPlayer(proxy(SoundPlayerAPI.class, (name, args) -> null));
        host = new World("H", false);
        guest = new World("A", true);
        Global.setSector(host.sector);
        mission = new CoopAcademyRuinsMission();
        mission.setMissionId("gaData");
        mission.setGlobalReference("$gaData_ref");
        set(BaseHubMission.class, "currentStage", Stage.GO_TO_RUINS);
        set(GADataFromRuins.class, "planet", host.site);
        set(GADataFromRuins.class, "target", "library");
        set(GADataFromRuins.class, "variation", GADataFromRuins.Variation.DECIV);
        mission.makeImportant(host.site, "$gaData_targetPlanet", Stage.GO_TO_RUINS);
        mission.connectWithGlobalFlag(Stage.GO_TO_RUINS, Stage.GET_IN_COMMS_RANGE, "$gaData_gotData");
        host.save.put(NativeCareerMissions.REFERENCES, Map.of("raid", mission));
        CareerBoard.table(host.save, "owners").put("raid", "A");
        custody = new ResearchCustody(host.save);
        custody.observe("raid", Stage.GO_TO_RUINS.name(), false, true, "A");
        transfers = new CareerTransfers(host.save, "room");
    }

    @AfterEach void unbind() {
        Global.setSector(priorSector);
        Global.setFactory(priorFactory);
        Global.setSettings(priorSettings);
        Global.setSoundPlayer(priorSound);
    }

    @Test void theActualNativeRaidAndItsRestoredObjectiveAwardDataOnceWithoutTouchingHostMarines() {
        assertFalse(approve("B"));
        assertTrue(approve("A"));
        var effect = transfers.pending("A").get(0);
        assertEquals("WAIT", transfers.apply("A", effect, host.actor));
        assertFalse(CoopAcademyRuinsDistraction.available(host.sector, mission, "raid", "A", host.mirror, custody.get("raid")));
        Global.setSector(guest.sector);
        var personal = new CareerTransfers(guest.save, "room");
        assertEquals("REFUSED", personal.apply("C", effect, guest.actor));
        assertEquals("WAIT", personal.apply("A", effect, guest.actor));
        assertTrue(guest.action("open"));
        assertFalse(CoopAcademyRuinsGroundRaid.rule("open", guest.dialog(guest.other), guest.memoryMap));
        assertTrue(guest.action("prepare"));
        var stockObjective = guest.stockObjective();
        var resolved = guest.temp();
        assertEquals(List.of(stockObjective), resolved.objectives);
        var actualAdder = stockObjective.adder;
        actualAdder.reportRaidObjectivesAchieved(guest.report(stockObjective), guest.dialog, guest.memoryMap);
        assertEquals("WAIT", personal.apply("A", effect, guest.actor), "an objective before native confirmation cannot publish data");
        assertTrue(guest.action("confirm"));
        assertEquals(5000L, guest.xp);
        assertEquals(guest.initialMarines - resolved.marinesLost, guest.marines);
        assertTrue(resolved.marinesLost > 0);
        assertEquals("WAIT", personal.apply("A", effect, guest.actor), "native accounting alone has not completed the objective");
        int consumed = guest.removedMarines;
        actualAdder.reportRaidObjectivesAchieved(guest.report(stockObjective), guest.dialog, guest.memoryMap);
        assertEquals("WAIT", personal.apply("A", effect, guest.actor), "a direct callback cannot replace stock continuation");

        var wrong = new CustomRaidObjective(new CustomRaidObjectiveAdder(null, guest.other, "gaData", "Invalid raid",
                "CoopDecivGroundRaidFinished", 5000, MarketCMD.RaidDangerLevel.LOW, true, null));
        actualAdder.reportRaidObjectivesAchieved(guest.report(wrong), guest.dialog, guest.memoryMap);
        assertEquals("WAIT", personal.apply("A", effect, guest.actor));
        actualAdder.advance(1f);
        assertFalse(guest.listeners.contains(actualAdder));
        guest.siteMemory.unset("$MarketCMD_temp");
        guest.dialog = guest.dialog(guest.site);
        assertTrue(guest.action("menu"));
        assertTrue(guest.listeners.contains(actualAdder), "on reopening the dialog the exact stock objective is restored");
        assertTrue(guest.action("continue"));
        assertEquals("APPLIED", new CareerTransfers(guest.save, "room").apply("A", effect, guest.actor));
        guest.action("confirm");
        guest.action("continue");
        assertEquals(5000L, guest.xp);
        assertEquals(consumed, guest.removedMarines);
        assertFalse(guest.global.getBoolean("$gaData_gotData"), "the guest's native private global is not the shared mission");

        Global.setSector(host.sector);
        transfers.acknowledge("B", effect.id(), "APPLIED");
        CoopAcademyRuinsGroundRaid.advance(host.sector, mission, "raid", custody, transfers);
        assertFalse(host.global.getBoolean("$gaData_gotData"));
        transfers.acknowledge("A", effect.id(), "APPLIED");
        var reopened = new ResearchCustody(host.save);
        for (int i = 0; i < 2; i++) CoopAcademyRuinsGroundRaid.advance(host.sector, mission, "raid", reopened, transfers);
        assertEquals(Stage.GET_IN_COMMS_RANGE, mission.getCurrentStage());
        assertEquals("A", reopened.get("raid").holder());
        assertTrue(host.global.getBoolean("$gaData_gotData"));
        assertEquals(host.initialMarines, host.marines);
        assertEquals(0L, host.xp);
    }

    @Test void abandoningAnUnusedNativePermitUnlocksTheOriginalMissionWithoutCosts() {
        assertTrue(approve("A"));
        var effect = transfers.pending("A").get(0);
        Global.setSector(guest.sector);
        var personal = new CareerTransfers(guest.save, "room");
        assertEquals("WAIT", personal.apply("A", effect, guest.actor));
        assertTrue(guest.action("cancel"));
        assertEquals("REFUSED", personal.apply("A", effect, guest.actor));
        assertFalse(guest.action("open"));
        Global.setSector(host.sector);
        transfers.acknowledge("A", effect.id(), "REFUSED");
        CoopAcademyRuinsGroundRaid.advance(host.sector, mission, "raid", custody, transfers);
        assertTrue(CoopAcademyRuinsDistraction.available(host.sector, mission, "raid", "A", host.mirror, custody.get("raid")));
        assertEquals(Stage.GO_TO_RUINS, mission.getCurrentStage());
        assertEquals(0L, guest.xp);
        assertEquals(guest.initialMarines, guest.marines);
    }

    private boolean approve(String actor) {
        return CoopAcademyRuinsGroundRaid.begin(host.sector, mission, "raid", actor, host.mirror, custody, transfers);
    }

    @Test void theRuinsDataSwapUsesTheOriginalRaidAndKeepsItsLossesWithTheRaider() {
        Global.setSector(guest.sector);
        String operation = "data-swap." + java.util.UUID.randomUUID();
        var permit = CoopAcademyRuinsGroundRaid.dataSwapPermit(operation, "A", "archive", guest.site.getId());
        var local = new CareerTransfers(guest.save, "A");
        assertEquals("REFUSED", local.apply("B", permit, guest.actor));
        assertEquals("WAIT", local.apply("A", permit, guest.actor));
        assertFalse(CoopAcademyRuinsGroundRaid.rule("open", guest.dialog(guest.other), guest.memoryMap));
        assertTrue(guest.action("prepare"));
        assertEquals(com.fs.starfarer.api.impl.campaign.missions.RuinsDataSwapMission.RAID_DIFFICULTY,
                guest.siteMemory.getFloat("$raidDifficulty"));
        var objective = guest.stockObjective();
        assertEquals("CoopRuinsDataSwapFinished", guest.siteMemory.getString("$raidRestrictToTrigger"));
        assertNotNull(objective);
        assertTrue(guest.action("confirm"));
        assertTrue(guest.removedMarines > 0);
        int casualties = guest.removedMarines;
        assertEquals(guest.initialMarines - casualties, guest.marines);
        assertEquals("WAIT", local.apply("A", permit, guest.actor));
        guest.siteMemory.unset("$MarketCMD_temp");
        assertTrue(guest.action("menu"));
        assertTrue(guest.action("continue"));
        assertEquals("APPLIED", new CareerTransfers(guest.save, "A").apply("A", permit, guest.actor));
        assertFalse(guest.action("continue"));
        assertEquals(casualties, guest.removedMarines);
        assertEquals(host.initialMarines, host.marines);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void theSecretOutpostSpendsActualMarinesOnlyWhenItsOwnObjectiveSucceeds(boolean retreat) {
        guest.outpost = true;
        Global.setSector(guest.sector);
        var permit = new CareerTransfers.Effect("outpost." + java.util.UUID.randomUUID() + ".raid", "A",
                CoopAcademyRuinsGroundRaid.OUTPOST, "rsom", guest.site.getId(), 1);
        var local = new CareerTransfers(guest.save, "A");
        assertEquals("REFUSED", local.apply("B", permit, guest.actor));
        assertEquals("WAIT", local.apply("A", permit, guest.actor));
        assertFalse(CoopAcademyRuinsGroundRaid.rule("open", guest.dialog(guest.other), guest.memoryMap));
        assertTrue(guest.action("prepare"));
        assertEquals(com.fs.starfarer.api.impl.campaign.missions.RaidSecretOutpostMission.RAID_DIFFICULTY,
                guest.siteMemory.getFloat("$raidDifficulty"));
        guest.stockObjective();
        assertEquals("CoopSecretOutpostRaidFinished", guest.siteMemory.getString("$raidRestrictToTrigger"));
        if (retreat) {
            guest.marines = 0;
            guest.action("confirm");
            assertEquals(0, guest.removedMarines);
            assertEquals(0L, guest.xp);
            assertFalse(guest.action("continue"));
            assertTrue(guest.action("cancel"));
            assertEquals("REFUSED", new CareerTransfers(guest.save, "A").apply("A", permit, guest.actor));
        } else {
            assertTrue(guest.action("confirm"));
            int casualties = guest.removedMarines;
            assertTrue(casualties > 0);
            assertEquals("WAIT", local.apply("A", permit, guest.actor));
            guest.siteMemory.unset("$MarketCMD_temp");
            assertTrue(guest.action("menu"));
            assertTrue(guest.action("continue"));
            assertEquals("APPLIED", new CareerTransfers(guest.save, "A").apply("A", permit, guest.actor));
            assertFalse(guest.action("continue"));
            assertEquals(guest.initialMarines - casualties, guest.marines);
        }
        assertEquals(host.initialMarines, host.marines);
    }

    @org.junit.jupiter.api.TestFactory java.util.stream.Stream<org.junit.jupiter.api.DynamicTest> contactRaidAtTheOriginalMarket() {
        return java.util.stream.Stream.of("A","B","C").flatMap(actor->java.util.Arrays.stream(AcademyContactRaid.values())
                .filter(raid -> List.of(AcademyContactRaid.ARTIFACT_PIRATE, AcademyContactRaid.ARTIFACT_PATHER,
                        AcademyContactRaid.RESCUE_PIRATE).contains(raid)).map(raid->
                org.junit.jupiter.api.DynamicTest.dynamicTest(raid.name()+" / "+actor,()->runContact(raid,actor))));
    }
    private void runContact(AcademyContactRaid raid,String actor) throws Exception {
        var authority=new World("H",false);
        var visitor=new World(actor,true);
        authority.commercial=true;visitor.commercial=true;
        Global.setSector(authority.sector);
        boolean artifact=raid.mission.equals("gaBA");
        BaseHubMission job=artifact ? new com.fs.starfarer.api.impl.campaign.missions.academy.GABuyArtifact()
                : new com.fs.starfarer.api.impl.campaign.missions.academy.GARansomResearcher();
        Enum<?>[] stages=artifact ? com.fs.starfarer.api.impl.campaign.missions.academy.GABuyArtifact.Stage.values()
                : com.fs.starfarer.api.impl.campaign.missions.academy.GARansomResearcher.Stage.values();
        var from=java.util.Arrays.stream(stages).filter(s->s.name().equals("GO_TO_MARKET")).findFirst().orElseThrow();
        var to=java.util.Arrays.stream(stages).filter(s->s.name().equals("RETURN_TO_ACADEMY")).findFirst().orElseThrow();
        job.setMissionId(raid.mission);
        authority.global.set("$"+raid.mission+"_ref",job);
        FourPlayerFieldReviewTest.field(job,"currentStage",from);
        FourPlayerFieldReviewTest.field(job,"doNotEndMission",true);
        NativeContactProductionLifecycleTest.field(job.getClass(),job,"costNormal",12000);
        NativeContactProductionLifecycleTest.field(job.getClass(),job,"variation",artifact ?
                com.fs.starfarer.api.impl.campaign.missions.academy.GABuyArtifact.Variation.valueOf(raid.variation) :
                com.fs.starfarer.api.impl.campaign.missions.academy.GARansomResearcher.Variation.valueOf(raid.variation));
        job.connectWithGlobalFlag(from,to,"$"+raid.mission+"_needToReturn");
        var person=proxy(com.fs.starfarer.api.characters.PersonAPI.class,(n,a)->n.equals("getMarket")?authority.site.getMarket():null);
        authority.people.add(person);
        var mark=new BaseHubMission.ImportanceData();mark.person=person;mark.flag="$"+raid.mission+"_contact"; mark.memory=authority.siteMemory;
        authority.siteMemory.set(mark.flag,true);job.getData(from).important.add(mark);
        var ledger=new CareerTransfers(authority.save,"H");
        var board=new NativeFieldContracts(authority.sector,"H",ledger,id->authority.mirror,(id,market)->actor.equals(id));
        for(String peer:List.of("H","A","B","C"))if(!peer.equals(actor))assertTrue(board.choices("work",job,actor,peer,null).isEmpty());
        var button=board.choices("work",job,actor,actor,null).stream().filter(c->c.id().contains(".RAID.")).findFirst().orElseThrow();
        board.execute("work",job,actor,actor,button.id(),null);
        var effect=ledger.pending(actor).get(0);
        assertTrue(board.pending("work"));assertEquals(from,job.getCurrentStage());
        Global.setSector(visitor.sector);
        var wallet=new CareerTransfers(visitor.save,"room");
        assertEquals("REFUSED",wallet.apply("spectator",effect,visitor.actor));
        assertEquals("WAIT",wallet.apply(actor,effect,visitor.actor));
        assertTrue(visitor.action("open"));assertTrue(visitor.action("prepare"));visitor.stockObjective();
        assertTrue(visitor.action("confirm"));assertEquals(2000L,visitor.xp);
        assertTrue(visitor.action("continue"));assertEquals("APPLIED",wallet.apply(actor,effect,visitor.actor));
        var marines=visitor.marines;
        assertEquals("APPLIED",new CareerTransfers(visitor.save,"room").apply(actor,effect,visitor.actor));
        assertEquals(marines,visitor.marines);
        Global.setSector(authority.sector);
        var missions=Map.<String,com.fs.starfarer.api.campaign.comm.IntelInfoPlugin>of("work",job);var owners=Map.of("work",actor);
        ledger.acknowledge("wrong",effect.id(),"APPLIED");board.reconcile(missions,owners,null);
        assertEquals(from,job.getCurrentStage());ledger.acknowledge(actor,effect.id(),"APPLIED");
        var resumed=new NativeFieldContracts(authority.sector,"H",new CareerTransfers(authority.save,"H"),id->authority.mirror,(id,m)->true);
        resumed.reconcile(missions,owners,null);resumed.reconcile(missions,owners,null);
        assertEquals(to,job.getCurrentStage());assertFalse(resumed.pending("work"));
        assertEquals(actor,new ResearchCustody(authority.save).get("work").holder());
        assertEquals(authority.initialMarines,authority.marines);assertEquals(0L,authority.xp);
    }
    @Test void noGroundOptionAtTheChurchRansom() {
        assertNull(AcademyContactRaid.forMission(new com.fs.starfarer.api.impl.campaign.missions.academy.GARansomResearcher(),"CHURCH"));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = AcademyContactRaid.class, names = {"KANTA_ZAL", "EPIPHANY_LOKE"})
    void originalGatesObjectivesUseTheActorsNativeRaidAndRestoreTheResult(AcademyContactRaid raid) {
        guest.commercial = true;
        guest.storyMarket = raid.variation;
        guest.marines = 8_000;
        Global.setSector(guest.sector);
        var permit = new CareerTransfers.Effect("academy.raid." + java.util.UUID.randomUUID(), "A", AcademyContactRaid.KIND,
                raid.name(), guest.site.getId(), 1);
        var personal = new CareerTransfers(guest.save, "room");
        assertEquals("REFUSED", personal.apply("B", permit, guest.actor));
        assertEquals("WAIT", personal.apply("A", permit, guest.actor));
        assertTrue(guest.action("open"));
        assertFalse(CoopAcademyRuinsGroundRaid.rule("open", guest.dialog(guest.other), guest.memoryMap));
        assertTrue(guest.action("prepare"));
        assertEquals(1000f, guest.siteMemory.getFloat("$raidDifficulty"));
        guest.stockObjective();
        assertTrue(guest.action("confirm"));
        assertEquals(5000L, guest.xp);
        assertEquals("WAIT", personal.apply("A", permit, guest.actor));
        int losses = guest.removedMarines;
        assertTrue(losses > 0);
        assertEquals(8_000 - losses, guest.marines);
        guest.listeners.clear();
        guest.siteMemory.unset("$MarketCMD_temp");
        guest.dialog = guest.dialog(guest.site);
        assertTrue(guest.action("menu"));
        assertTrue(guest.action("continue"));
        assertEquals("APPLIED", new CareerTransfers(guest.save, "room").apply("A", permit, guest.actor));
        assertFalse(guest.action("confirm"));
        assertFalse(guest.action("continue"));
        assertEquals(losses, guest.removedMarines);
        assertEquals(5000L, guest.xp);
        assertEquals(host.initialMarines, host.marines);
        assertEquals(0L, host.xp);
    }

    @org.junit.jupiter.api.TestFactory java.util.stream.Stream<org.junit.jupiter.api.DynamicTest> umbraExtractionBelongsToTheWinningRaid() {
        return java.util.stream.Stream.of("A", "B", "C").map(actor ->
                org.junit.jupiter.api.DynamicTest.dynamicTest("Umbra / " + actor, () -> runUmbra(actor)));
    }
    private void runUmbra(String actor) throws Exception {
        var authority = new World("H", false);
        var visitor = new World(actor, true);
        authority.commercial = visitor.commercial = authority.umbra = visitor.umbra = true;
        visitor.marines = 600;
        Global.setSector(authority.sector);
        var mission = new com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers();
        var from = com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers.Stage.EXTRACT_AGENT;
        var to = com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers.Stage.MEET_CADEN;
        mission.setMissionId("sdtu");
        FourPlayerFieldReviewTest.field(mission, "currentStage", from);
        FourPlayerFieldReviewTest.field(mission, "doNotEndMission", true);
        NativeContactProductionLifecycleTest.field(mission.getClass(), mission, "umbra", authority.site.getMarket());
        NativeContactProductionLifecycleTest.field(mission.getClass(), mission, "volturn", authority.site.getMarket());
        mission.connectWithGlobalFlag(from, to, "$sdtu_meetCaden");
        authority.global.set("$sdtu_ref", mission);
        var ids = Map.<String, com.fs.starfarer.api.campaign.comm.IntelInfoPlugin>of("work", mission);
        authority.save.put(NativeCareerMissions.REFERENCES, ids);
        var owners = Map.of("work", actor);
        var ledger = new CareerTransfers(authority.save, "H");
        var choices = new NativeStoryWaypoints(authority.sector, "H", p -> authority.mirror, (p, m) -> actor.equals(p), ledger);
        String raid = UsurpersIntervention.PREFIX + "RAID";
        assertTrue(choices.choices(mission, actor, actor, null).stream().anyMatch(c -> raid.equals(c.id())));
        for (var other : List.of("H", "A", "B", "C")) if (!actor.equals(other)) {
            assertTrue(choices.choices(mission, actor, other, null).isEmpty());
            choices.execute(mission, actor, other, raid, null);
        }
        assertTrue(ledger.pending(actor).isEmpty());
        choices.execute(mission, actor, actor, raid, null);
        var effect = ledger.pending(actor).get(0);
        Global.setSector(visitor.sector);
        var wallet = new CareerTransfers(visitor.save, "room");
        assertEquals("REFUSED", wallet.apply("spectator", effect, visitor.actor));
        assertEquals("WAIT", wallet.apply(actor, effect, visitor.actor));
        assertTrue(visitor.action("open"));
        assertTrue(visitor.action("prepare"));
        visitor.stockObjective();
        assertTrue(visitor.action("confirm"));
        assertEquals(3000, visitor.xp);
        assertTrue(visitor.action("continue"));
        assertEquals("APPLIED", wallet.apply(actor, effect, visitor.actor));
        Global.setSector(authority.sector);
        ledger.acknowledge("spectator", effect.id(), "APPLIED");
        choices.reconcile(ids, owners);
        assertEquals(from, mission.getCurrentStage());
        ledger.acknowledge(actor, effect.id(), "APPLIED");
        var resumed = new NativeStoryWaypoints(authority.sector, "H", p -> authority.mirror, (p, m) -> true, ledger);
        resumed.reconcile(ids, owners);
        resumed.reconcile(ids, owners);
        assertEquals(to, mission.getCurrentStage());
        assertTrue(authority.global.getBoolean("$sdtu_didUmbraRaid"));
        assertFalse(resumed.pending("work"));
        assertEquals(authority.initialMarines, authority.marines);
        assertEquals(0, authority.xp);
    }

    @Test void ImoinuUsesTheActingCaptainsOwnHistoryAndPreservesTheTwoPromises() throws Exception {
        for (String seat:List.of("A","B","C")) {
            var authority=new World("H",false);
            var visitor=new World(seat,true);
            authority.commercial=visitor.commercial=authority.umbra=visitor.umbra=true;
            authority.imoinu();
            visitor.imoinu();
            Global.setSector(authority.sector);
            var mission=new com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers();
            var from=com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers.Stage.EXTRACT_AGENT;
            var to=com.fs.starfarer.api.impl.campaign.missions.askonia.TheUsurpers.Stage.MEET_CADEN;
            mission.setMissionId("sdtu");
            FourPlayerFieldReviewTest.field(mission,"currentStage",from);
            FourPlayerFieldReviewTest.field(mission,"doNotEndMission",true);
            NativeContactProductionLifecycleTest.field(mission.getClass(),mission,"umbra",authority.site.getMarket());
            NativeContactProductionLifecycleTest.field(mission.getClass(),mission,"volturn",authority.site.getMarket());
            mission.connectWithGlobalFlag(from,to,"$sdtu_meetCaden");
            authority.global.set("$sdtu_ref",mission);
            authority.player.set("$helpedUmbraARC",true);
            var references=Map.<String,com.fs.starfarer.api.campaign.comm.IntelInfoPlugin>of("contact",mission);
            authority.save.put(NativeCareerMissions.REFERENCES,references);
            var owners=Map.of("contact",seat);
            var ledger=new CareerTransfers(authority.save,"H");
            var choices=new NativeStoryWaypoints(authority.sector,"H",p->authority.mirror,(p,m)->seat.equals(p),ledger);
            boolean honest=!"B".equals(seat);
            String action=UsurpersIntervention.PREFIX+(honest?"COOPERATE":"COOPERATE_LIE");
            assertTrue(choices.choices(mission,seat,seat,null).stream().anyMatch(choice->action.equals(choice.id())));
            for (String other:List.of("H","A","B","C")) if (!seat.equals(other))
                assertTrue(choices.choices(mission,seat,other,null).isEmpty());
            choices.execute(mission,seat,seat,action,null);
            var effect=ledger.pending(seat).get(0);
            Global.setSector(visitor.sector);
            var wallet=new CareerTransfers(visitor.save,"room");
            assertEquals("REFUSED",wallet.apply(seat,effect,visitor.actor));
            visitor.player.set("$helpedUmbraARC",true);
            visitor.player.set("$fcm_faction",Factions.DIKTAT);
            assertEquals("REFUSED",wallet.apply(seat,effect,visitor.actor));
            visitor.player.unset("$fcm_faction");
            assertEquals("REFUSED",wallet.apply("H",effect,visitor.actor));
            assertEquals("APPLIED",wallet.apply(seat,effect,visitor.actor));
            assertEquals("APPLIED",new CareerTransfers(visitor.save,"room").apply(seat,effect,visitor.actor));
            Global.setSector(authority.sector);
            ledger.acknowledge("H",effect.id(),"APPLIED");
            choices.reconcile(references,owners);
            assertEquals(from,mission.getCurrentStage());
            ledger.acknowledge(seat,effect.id(),"APPLIED");
            choices.reconcile(references,owners);
            choices.reconcile(references,owners);
            assertEquals(to,mission.getCurrentStage());
            assertEquals(honest,authority.global.getBoolean("$sdtu_umbraAgentCoop"));
            assertEquals(!honest,authority.global.getBoolean("$sdtu_umbraAgentCoopButLied"));
            assertFalse(authority.global.getBoolean("$sdtu_didUmbraRaid"));
            assertFalse(authority.global.getBoolean("$sdtu_oweARCfavor"));
            assertEquals(0,visitor.removedMarines);
            assertTrue(ledger.pending(seat).isEmpty());
        }
    }
    private void set(Class<?> owner, String name, Object value) throws Exception {
        Field field = owner.getDeclaredField(name);
        field.setAccessible(true);
        field.set(mission, value);
    }

    private static MemoryAPI memory(Map<String, Object> data) {
        return proxy(MemoryAPI.class, (name, args) -> switch (name) {
            case "set" -> { data.put((String) args[0], args[1]); yield null; }
            case "unset" -> { data.remove(args[0]); yield null; }
            case "contains" -> data.containsKey(args[0]);
            case "get", "getString" -> data.get(args[0]);
            case "getBoolean" -> Boolean.TRUE.equals(data.get(args[0]));
            case "getFloat" -> data.get(args[0]) instanceof Number value ? value.floatValue() : 0f;
            default -> null;
        });
    }

    private static final class World {
        final int initialMarines = 180;
        boolean commercial, umbra, outpost;
        String storyMarket;
        final List<com.fs.starfarer.api.characters.PersonAPI> people = new ArrayList<>();
        int marines = initialMarines, removedMarines;
        long xp;
        final Map<String, Object> save = new HashMap<>();
        final List<Object> listeners = new ArrayList<>();
        final MemoryAPI global = memory(new HashMap<>());
        final MemoryAPI player = memory(new HashMap<>());
        final MemoryAPI siteMemory = memory(new HashMap<>());
        PersonAPI conversation;
        final CommDirectoryAPI contacts=proxy(CommDirectoryAPI.class,(name,args)->"getEntryForPerson".equals(name)
                && people.contains(args[0])?proxy(CommDirectoryEntryAPI.class,(method,parameters)->
                "getEntryData".equals(method)?args[0]:null):null);
        final LocationAPI location = proxy(LocationAPI.class, (name, args) -> name.equals("getFleets") ? List.of() : null);
        final StarSystemAPI system = proxy(StarSystemAPI.class, (name, args) -> name.startsWith("getName") ? "System"
                : name.equals("getFleets") ? List.of() : null);
        final FactionAPI faction = proxy(FactionAPI.class, (name, args) -> switch (name) {
            case "isNeutralFaction" -> true;
            case "getMemoryWithoutUpdate" -> global;
            case "getId" -> Factions.NEUTRAL;
            case "getDisplayNameHasOrHave" -> "has";
            case "getDisplayNameIsOrAre" -> "is";
            default -> null;
        });
        final PlanetAPI site = planet("deciv-planet", siteMemory);
        final PlanetAPI other = planet("another-deciv", memory(new HashMap<>()));
        final CargoAPI cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
            case "getMarines" -> marines;
            case "removeMarines" -> { int count = (Integer) args[0]; marines -= count; removedMarines += count; yield null; }
            case "getCredits" -> new MutableValue();
            default -> null;
        });
        final DynamicStatsAPI dynamic = proxy(DynamicStatsAPI.class, (name, args) -> switch (name) {
            case "getMod" -> new StatBonus();
            case "getStat" -> new MutableStat(1f);
            default -> null;
        });
        final MutableFleetStatsAPI stats = proxy(MutableFleetStatsAPI.class, (name, args) -> name.equals("getDynamic") ? dynamic : null);
        final CampaignFleetAPI actor = fleet();
        final CampaignFleetAPI mirror = fleet();
        final MutableCharacterStatsAPI playerStats = proxy(MutableCharacterStatsAPI.class, (name, args) -> {
            if (name.equals("addXP")) xp += ((Number) args[0]).longValue();
            return null;
        });
        final ListenerManagerAPI manager = proxy(ListenerManagerAPI.class, (name, args) -> switch (name) {
            case "addListener" -> { listeners.add(args[0]); yield null; }
            case "removeListener" -> { listeners.remove(args[0]); yield null; }
            case "hasListener" -> listeners.contains(args[0]);
            case "getListeners" -> listeners.stream().filter(((Class<?>) args[0])::isInstance).toList();
            default -> null;
        });
        InteractionDialogAPI dialog = dialog(site);
        List<?> pickerObjectives;
        GroundRaidTargetPickerDelegate picker;
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class, (name, args) -> name.equals("getCurrentInteractionDialog") ? dialog : null);
        final RulesAPI rules = proxy(RulesAPI.class, (name, args) -> name.equals("getAllMatching") ? List.of() : null);
        final Map<String, MemoryAPI> memoryMap = Map.of(MemKeys.ENTITY, siteMemory, MemKeys.LOCAL, siteMemory);
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getMemoryWithoutUpdate", "getMemory" -> global;
            case "getPlayerMemoryWithoutUpdate" -> player;
            case "getPersistentData" -> save;
            case "getEntityById" -> "deciv-planet".equals(args[0]) ? site : other;
            case "getPlayerFleet" -> actor;
            case "getPlayerFaction" -> faction;
            case "getPlayerStats" -> playerStats;
            case "getCampaignUI" -> ui;
            case "getListenerManager" -> manager;
            case "getRules" -> rules;
            case "getClock" -> proxy(CampaignClockAPI.class, (m, a) -> m.equals("getTimestamp") ? 100L : null);
            case "getIntelManager" -> proxy(IntelManagerAPI.class, (m, a) -> null);
            case "getEconomy" -> proxy(com.fs.starfarer.api.campaign.econ.EconomyAPI.class,
                    (m, a) -> m.equals("getMarket") && site.getMarket().getId().equals(a[0]) ? site.getMarket() : null);
            default -> null;
        });

        World(String player, boolean guest) {
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, player);
            global.set(CoopStoryChainGate.GUEST_MEMORY_FLAG, guest);
            siteMemory.set("$raid_random", new Random(8));
        }

        void imoinu() {
            var pirate=proxy(FactionAPI.class,(name,args)->"getId".equals(name)?Factions.PIRATES:null);
            var memory=memory(new HashMap<>());
            conversation=proxy(PersonAPI.class,(name,args)->switch(name) {
                case "getId" -> "imoinu_kato";
                case "getPostId" -> "supplyOfficer";
                case "getFaction" -> pirate;
                case "getMemoryWithoutUpdate" -> memory;
                default -> null;
            });
            people.add(conversation);
            siteMemory.set("$tradeMode","OPEN");
        }

        PlanetAPI planet(String id, MemoryAPI memory) {
            var market = proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getMemoryWithoutUpdate", "getMemory" -> memory;
                case "getSize" -> 3;
                case "isInEconomy" -> commercial;
                case "getPeopleCopy" -> people;
                case "getCommDirectory" -> contacts;
                case "getHazardValue" -> 1f;
                case "getName" -> id;
                case "getId" -> {
                    if (!"deciv-planet".equals(id)) yield id;
                    if (storyMarket != null) yield storyMarket;
                    yield umbra ? "umbra" : id;
                }
                case "getFactionId" -> umbra ? Factions.PIRATES : Factions.NEUTRAL;
                case "getStarSystem" -> system;
                case "getPrimaryEntity" -> "deciv-planet".equals(id) ? site : other;
                case "getFaction" -> faction;
                case "getStats" -> proxy(MutableMarketStatsAPI.class, (method, values) -> method.equals("getDynamic") ? dynamic : null);
                case "getContainingLocation" -> location;
                default -> null;
            });
            return proxy(PlanetAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "isAlive" -> true;
                case "getMemoryWithoutUpdate", "getMemory" -> memory;
                case "hasCondition" -> !outpost && Conditions.DECIVILIZED.equals(args[0]);
                case "getFaction" -> faction;
                case "getMarket" -> market;
                case "getActivePerson" -> conversation;
                case "getContainingLocation" -> location;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getStarSystem" -> system;
                default -> null;
            });
        }

        CampaignFleetAPI fleet() {
            return proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "isAlive" -> true;
                case "getId" -> "player";
                case "getLocation", "getLocationInHyperspace" -> new Vector2f();
                case "getContainingLocation" -> location;
                case "getCargo" -> cargo;
                case "getFleetData" -> proxy(FleetDataAPI.class, (method, values) -> method.equals("getMembersListCopy") ? List.of() : null);
                case "getStats" -> stats;
                default -> null;
            });
        }

        InteractionDialogAPI dialog(PlanetAPI site) {
            var label = proxy(LabelAPI.class, (m, a) -> null);
            var tooltip = proxy(TooltipMakerAPI.class, (m, a) -> m.equals("addPara") ? label : null);
            var text = proxy(TextPanelAPI.class, (m, a) -> switch (m) {
                case "beginTooltip" -> tooltip;
                case "addPara" -> label;
                default -> null;
            });
            var options = proxy(OptionPanelAPI.class, (m, a) -> null);
            var visual = proxy(VisualPanelAPI.class, (m, a) -> null);
            var plugin=(InteractionDialogPlugin)Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{InteractionDialogPlugin.class,RuleBasedDialog.class},(self,method,args)->null);
            return proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getInteractionTarget" -> site;
                case "getPlugin" -> plugin;
                case "getTextPanel" -> text;
                case "getOptionPanel" -> options;
                case "getVisualPanel" -> visual;
                case "showGroundRaidTargetPicker" -> {
                    pickerObjectives = (List<?>) args[3];
                    picker = (GroundRaidTargetPickerDelegate) args[4];
                    yield null;
                }
                default -> null;
            });
        }

        boolean action(String mode) { return CoopAcademyRuinsGroundRaid.rule(mode, dialog, memoryMap); }

        MarketCMD.TempData temp() { return (MarketCMD.TempData) siteMemory.get("$MarketCMD_temp"); }

        CustomRaidObjective stockObjective() {
            assertTrue(new MarketCMD().execute(null, dialog, Misc.tokenize("raidValuable"), memoryMap));
            assertNotNull(picker);
            assertTrue(picker.isCustomOnlyMode());
            assertEquals(1, pickerObjectives.size());
            var selected = (CustomRaidObjective) pickerObjectives.get(0);
            selected.setMarinesAssigned(selected.getMarinesRequired());
            picker.pickedGroundRaidTargets(List.of(selected));
            return selected;
        }

        RaidResultData report(CustomRaidObjective objective) {
            var result = new RaidResultData();
            result.entity = site;
            result.market = site.getMarket();
            result.objectives = List.of(objective);
            result.type = MarketCMD.RaidType.VALUABLE;
            result.xpGained = 5000L;
            result.marinesLost = temp().marinesLost;
            return result;
        }
    }

    @org.junit.jupiter.api.TestFactory java.util.stream.Stream<org.junit.jupiter.api.DynamicTest> expiredPermitCannotSpendMarinesEvenIfMessagesArriveInReverse() {
        return java.util.stream.Stream.of("A","B","C").flatMap(actor->java.util.stream.Stream.of("withdrawFirst","afterPrepare").map(order->
                org.junit.jupiter.api.DynamicTest.dynamicTest(actor+" / "+order,()->{
            var g=new World(actor,true);g.commercial=true;Global.setSector(g.sector);
            var wallet=new CareerTransfers(g.save,"room");
            var original=new CareerTransfers.Effect("academy.raid."+java.util.UUID.randomUUID(),actor,AcademyContactRaid.KIND,
                    AcademyContactRaid.RESCUE_PIRATE.name(),g.site.getId(),1);
            var cancel=AcademyContactRaid.revocation(original);
            if(order.equals("afterPrepare")) {
                assertEquals("WAIT",wallet.apply(actor,original,g.actor));assertTrue(g.action("prepare"));
            }
            assertEquals("REFUSED",wallet.apply("other",cancel,g.actor));assertEquals("APPLIED",wallet.apply(actor,cancel,g.actor));
            assertEquals("REFUSED",new CareerTransfers(g.save,"room").apply(actor,original,g.actor));assertFalse(g.action("open"));
            assertFalse(g.action("confirm"));assertEquals(g.initialMarines,g.marines);assertEquals(0,g.xp);
            assertEquals("APPLIED",wallet.apply(actor,cancel,g.actor));
        })));
    }

}
