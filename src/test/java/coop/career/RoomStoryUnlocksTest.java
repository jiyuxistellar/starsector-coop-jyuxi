package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAProbePackage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import coop.career.fixtures.CareerEngineFixture;
import coop.net.CoopMessages;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RoomStoryUnlocksTest {
    private final com.fs.starfarer.api.campaign.SectorAPI previousSector = Global.getSector();
    private final com.fs.starfarer.api.SettingsAPI previousSettings = Global.getSettings();
    private final com.fs.starfarer.api.FactoryAPI previousFactory = Global.getFactory();
    private static final String DRIVE = Abilities.TRANSVERSE_JUMP;

    @BeforeEach void prepare() { Global.setFactory(CareerEngineFixture.factory()); Global.setSettings(coop.testing.ApiProxies.whiteSettings()); }
    @AfterEach void restore() { Global.setSector(previousSector); Global.setFactory(previousFactory); Global.setSettings(previousSettings); }

    private static NativeAcademyDetectorTest.Room player(String campaign) {
        var r = new NativeAcademyDetectorTest.Room();
        r.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID, campaign);
        return r;
    }
    private static void receive(NativeAcademyDetectorTest.Room r, Object snapshot) {
        Global.setSector(r.sector);
        RoomStoryUnlocks.apply(r.sector, snapshot);
    }

    @Test void nativeCompletionGrantsFourSeparateCharactersIncludingRejoinAndRepeat() {
        var host = player("campaign");
        var a = player("campaign");
        var b = player("campaign");
        var c = player("campaign");
        host.abilities.add(DRIVE);
        Global.setSector(host.sector);
        RoomStoryUnlocks.observeHost(host.sector);
        assertTrue(RoomStoryUnlocks.earned(host.saved).isEmpty(), "owning an ability is not mission completion");
        host.global.set("$gaTJ_completed", true);
        RoomStoryUnlocks.observeHost(host.sector);
        var snapshot = RoomStoryUnlocks.earned(host.saved);
        assertEquals(List.of(DRIVE), snapshot);
        receive(host, snapshot);
        receive(a, snapshot);
        receive(b, snapshot);
        assertFalse(c.abilities.contains(DRIVE));
        var reloadedFacts = new HashMap<String,Object>(host.saved);
        receive(c, RoomStoryUnlocks.earned(reloadedFacts));
        for (var peer : List.of(a,b,c)) {
            receive(peer, snapshot);
            assertEquals(1, peer.grants);
            assertTrue(peer.abilities.contains(DRIVE));
            assertEquals(DRIVE, peer.bars.get(0).get(0).getAbilityId());
        }
        assertEquals(0,host.grants);
        c.abilities.remove(DRIVE);
        receive(c, snapshot);
        assertTrue(c.abilities.contains(DRIVE), "an older local checkpoint can catch up again");
    }

    @Test void aDifferentCampaignAndAnUnexpectedWireValueCannotTeachSkills() {
        var owner = player("first");
        RoomStoryUnlocks.record(owner.saved,DRIVE);
        owner.saved.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"second");
        assertTrue(RoomStoryUnlocks.earned(owner.saved).isEmpty());
        receive(owner,List.of("console_admin"));
        receive(owner,List.of(DRIVE,"console_admin"));
        receive(owner,List.of(3));
        assertEquals(0,owner.grants);
    }

    @Test void guestAcceptsOnlyReleasedCurrentSessionLeaseCampaignAndAuthority() {
        var guest = player("world");
        var session = new CoopSessionState();
        session.startGuest("Guest");
        session.adoptLocalPlayerId("A");
        session.guestAcceptLobby("lobby",new CoopPlayerInfo("host","Host"));
        session.guestAcceptHandshake("session", "lease");
        session.recordSeedLock(1,"seed","fp");
        var transport = new CareerChannelRecoveryEdgeTest.RecordingTransport();
        Global.setSector(guest.sector);
        var channel = new CareerChannel(transport,session,()->1000L,()->true,()->guest.sector);
        send(channel,"session","host","session|lease","world");
        assertEquals(0,guest.grants);
        session.releaseLobby();
        send(channel,"other","host","session|lease","world");
        send(channel,"session","B","session|lease","world");
        send(channel,"session","host","old-lease","world");
        send(channel,"session","host","session|lease","different-campaign");
        assertEquals(0,guest.grants);
        send(channel,"session","host","session|lease","world");
        send(channel,"session","host","session|lease","world");
        assertEquals(1,guest.grants);
    }

    @Test void detectorIsEarnedByEitherAcceptedOfferAndBecomesPermanentEvenForASensorsSpecialist() throws Exception {
        var stage = BaseHubMission.class.getDeclaredField("currentStage");
        stage.setAccessible(true);
        for (BaseHubMission mission : List.of(new GADerelictArtifact(), new GAProbePackage())) {
            boolean probe = mission instanceof GAProbePackage;
            var id = probe ? "gaProbe" : "gaDA";
            var host = player("detector");
            Global.setSector(host.sector);
            mission.setMissionId(id);
            host.global.set("$" + id + "_ref", mission);
            RoomStoryUnlocks.observeHost(host.sector);
            assertTrue(RoomStoryUnlocks.earned(host.saved).isEmpty(), "an unaccepted briefing is insufficient");
            stage.set(mission, probe ? GAProbePackage.Stage.GO_TO_PROBE : GADerelictArtifact.Stage.GO_TO_DERELCIT);
            RoomStoryUnlocks.observeHost(host.sector);
            var guest = player("detector");
            guest.sensors = true;
            receive(guest,RoomStoryUnlocks.earned(host.saved));
            guest.sensors = false;
            assertTrue(guest.abilities.contains(Abilities.GRAVITIC_SCAN));
            receive(guest,RoomStoryUnlocks.earned(host.saved));
            assertEquals(1,guest.grants);
        }
    }

    @Test void bothStockDriveDialoguesAndTheDetectorBriefingRunOnceWithoutStealingAnExtensionOption() {
        var rules=Map.of("gaTJ_haveTJ","gaTJPlanetContactHaveTJ", "gaTJ_investigateChip2","gaTJinvestigateChip2",
                "aseb_accept","asebGivePlayerNDetectorOnAccept");
        for (var entry : rules.entrySet()) {
            var world=player("story-dialog");
            Global.setSector(world.sector);
            var local=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.rules.MemoryAPI.class,
                    (name,args)->name.equals("getString") && "$option".equals(args[0]) ? entry.getKey() : null);
            var scopes=Map.of(com.fs.starfarer.api.campaign.rules.MemKeys.LOCAL,local);
            var plugin=new com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl() {
                @Override public Map<String,com.fs.starfarer.api.campaign.rules.MemoryAPI> getMemoryMap() { return scopes; }
            };
            var dialog=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.InteractionDialogAPI.class,
                    (name,args)->name.equals("getPlugin")?plugin:null);
            String[] chosen={entry.getValue()};
            int[] nativeRuns={0};
            String ability=entry.getKey().equals("aseb_accept")?Abilities.GRAVITIC_SCAN:DRIVE;
            var command=new RoomStoryAbilityRule();
            var match=com.fs.starfarer.api.util.Misc.tokenize("matches");
            var invoke=com.fs.starfarer.api.util.Misc.tokenize("observe");
            var original=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.rules.RuleAPI.class,(name,args)->switch(name) {
                case "getId" -> chosen[0];
                case "getScriptCopy","getOptions" -> List.of();
                case "runScript" -> {
                    nativeRuns[0]++;
                    new com.fs.starfarer.api.impl.campaign.rulecmd.AddAbility().execute(null,null,
                            com.fs.starfarer.api.util.Misc.tokenize(ability),scopes);
                    yield null;
                }
                default -> null;
            });
            world.rules=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.rules.RulesAPI.class,(name,args)->{
                if (!name.equals("getBestMatching")) return null;
                assertFalse(command.execute(null,dialog,match,scopes),"stock rule lookup must exclude the observer");
                return original;
            });
            world.global.set(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG,true);
            assertFalse(command.execute(null,dialog,match,scopes));
            world.global.unset(coop.campaign.CoopStoryChainGate.GUEST_MEMORY_FLAG);
            chosen[0]="other_mod";
            assertFalse(command.execute(null,dialog,invoke,scopes));
            assertEquals(0,nativeRuns[0]);
            chosen[0]=entry.getValue();
            assertTrue(command.execute(null,dialog,match,scopes));
            assertTrue(command.execute(null,dialog,invoke,scopes));
            assertEquals(1,nativeRuns[0]);
            assertEquals(List.of(ability),RoomStoryUnlocks.earned(world.saved));
        }
    }

    @Test void nexSkipSharesItsExtraDetectorOnlyForARecordedSkipAndEarnedDrive() {
        for (long enabled : List.of(0L,1L)) {
            var host=player("nex");
            var fields=new HashMap<String,Object>();
            for (String key : coop.config.CoopNexWorldgenData.FIELDS) fields.put(key,0L);
            fields.put("factions",Map.of());
            fields.put("startRelationsMode","DEFAULT");
            fields.put("homeworldPickMode","ANY");
            fields.put("startScenario","<unset>");
            var profile=new coop.config.CoopNexWorldgenData(fields,Map.of("galatiaAcademy",Map.of("transverseJump",enabled)),true);
            host.saved.put(coop.compat.CoopNexWorldgenProfile.PROFILE_KEY,profile.json());
            host.abilities.add(Abilities.GRAVITIC_SCAN);
            Global.setSector(host.sector);
            RoomStoryUnlocks.observeHost(host.sector);
            assertTrue(RoomStoryUnlocks.earned(host.saved).isEmpty());
            host.global.set("$gaTJ_completed",true);
            RoomStoryUnlocks.observeHost(host.sector);
            assertEquals(enabled==1L,RoomStoryUnlocks.earned(host.saved).contains(Abilities.GRAVITIC_SCAN));
        }
    }

    @Test void migratedPersonalGrantSharesKnowledgeWithoutOpeningAnUnrelatedUniqueAsset() {
        var h = player("migration");
        h.entitlements.reserveAsset("mission", NativeTransverseJump.AWARD, "学院", "横轴跳跃",
                "rescuer", NativeTransverseJump.KIND, DRIVE, "", 1, false);
        h.entitlements.advance();
        assertEquals(List.of(DRIVE), RoomStoryUnlocks.earned(h.saved));
        assertEquals(1, h.transfers.pending("rescuer").size());
        assertTrue(h.transfers.pending("b").isEmpty());
        var b=player("migration");
        receive(b,RoomStoryUnlocks.earned(h.saved));
        assertEquals(1,b.grants);
        assertTrue(h.entitlements.cards("b").isEmpty());
        assertTrue(h.entitlements.cards("rescuer").get(0).choices().isEmpty());
    }

    @Test void explorationRetainsHyperspaceAlternatesAndTheSelectedBarWithoutCreatingIntel() {
        var peer=player("explore");
        peer.bars.get(2).get(1).setAbilityId(Abilities.SCAVENGE);
        peer.bars.get(1).get(3).setAbilityId(Abilities.DISTRESS_CALL);
        peer.bar=4;
        var both=List.of(Abilities.REVERSE_POLARITY, Abilities.GENERATE_SLIPSURGE);
        receive(peer,both);
        receive(peer,both);
        assertEquals(2,peer.grants);
        assertEquals(4,peer.bar);
        assertEquals(Abilities.REVERSE_POLARITY,peer.bars.get(2).get(1).getInHyperAbilityId());
        assertEquals(Abilities.GENERATE_SLIPSURGE,peer.bars.get(1).get(3).getInHyperAbilityId());
        assertTrue(RoomStoryUnlocks.localFindings(peer.sector,"local").isEmpty());
    }

    @Test void acceptedAwardKeepsAllSevenUnlocksThroughIndependentLoads() {
        var peer = player("world");
        var unrelated = player("another-world");
        var abilityIds = java.util.Set.of(DRIVE, Abilities.GRAVITIC_SCAN, Abilities.REVERSE_POLARITY, Abilities.GENERATE_SLIPSURGE);
        var modIds = java.util.Set.of("shrouded_mantle", "shrouded_thunderhead", "shrouded_lens");
        var knowledge = new java.util.ArrayList<String>(abilityIds);
        knowledge.addAll(modIds);
        var remote = Map.<String, Object>of("campaign", "world", "knowledge", knowledge);
        Global.setSector(unrelated.sector);
        RoomStoryUnlocks.applyRemoteSnapshot(unrelated.sector, remote);
        assertTrue(RoomStoryUnlocks.earned(unrelated.saved).isEmpty());
        assertTrue(unrelated.abilities.isEmpty());

        peer.uiReady = false;
        Global.setSector(peer.sector);
        RoomStoryUnlocks.applyRemoteSnapshot(peer.sector, remote);
        assertEquals(java.util.Set.copyOf(knowledge), java.util.Set.copyOf(RoomStoryUnlocks.earned(peer.saved)));
        assertTrue(peer.abilities.isEmpty());
        assertEquals(modIds, peer.hullmods);

        var reloaded = player("world");
        var codec = new XStream(new DomDriver());
        @SuppressWarnings("unchecked") var savedAwards = (Map<String, Object>) codec.fromXML(codec.toXML(peer.saved));
        reloaded.saved.putAll(savedAwards);
        reloaded.bar = 3;
        reloaded.bars.get(1).get(1).setAbilityId(Abilities.SCAVENGE);
        reloaded.bars.get(1).get(1).setInHyperAbilityId("other-alternate");
        reloaded.bars.get(2).get(0).setAbilityId(Abilities.SCAVENGE);
        reloaded.bars.get(4).get(0).setAbilityId(Abilities.DISTRESS_CALL);
        Global.setSector(reloaded.sector);
        RoomStoryUnlocks.restoreEarned(reloaded.sector);
        RoomStoryUnlocks.restoreEarned(reloaded.sector);
        assertEquals(abilityIds, reloaded.abilities);
        assertEquals(modIds, reloaded.hullmods);
        assertEquals(4, reloaded.grants);
        assertEquals(3, reloaded.bar);
        assertEquals("other-alternate", reloaded.bars.get(1).get(1).getInHyperAbilityId());
        assertEquals(Abilities.REVERSE_POLARITY, reloaded.bars.get(2).get(0).getInHyperAbilityId());
        assertEquals(Abilities.GENERATE_SLIPSURGE, reloaded.bars.get(4).get(0).getInHyperAbilityId());
        RoomStoryUnlocks.applyRemoteSnapshot(reloaded.sector, remote);
        assertEquals(4, reloaded.grants);
        assertTrue(RoomStoryUnlocks.localFindings(reloaded.sector, "B").isEmpty());

        for (int i = 0; i < 2; i++) {
            var teammate = player("world");
            Global.setSector(teammate.sector);
            RoomStoryUnlocks.applyRemoteSnapshot(teammate.sector, remote);
            assertEquals(abilityIds, teammate.abilities);
            assertEquals(modIds, teammate.hullmods);
            assertEquals(java.util.Set.copyOf(knowledge), java.util.Set.copyOf(RoomStoryUnlocks.earned(teammate.saved)));
        }
    }

    @Test void peerResearchIsRestrictedToThisCampaignTheActualSenderAndStockLocalSources() {
        var host=player("w");
        var valid=List.of("shrouded_lens",Abilities.REVERSE_POLARITY);
        var msg=Map.<String,Object>of("researchCampaign","w","researcher","p","findings",valid);
        RoomStoryUnlocks.acceptFindings(host.saved,"wrong",msg);
        RoomStoryUnlocks.acceptFindings(host.saved,"p",Map.of("researchCampaign","other","researcher","p","findings",valid));
        RoomStoryUnlocks.acceptFindings(host.saved,"p",Map.of("researchCampaign","w","researcher","p","findings",List.of("shrouded_lens","gatekey")));
        RoomStoryUnlocks.acceptFindings(host.saved,"p",Map.of("researchCampaign","w","researcher","p","findings",List.of(Abilities.GRAVITIC_SCAN)));
        assertTrue(RoomStoryUnlocks.earned(host.saved).isEmpty());
        RoomStoryUnlocks.acceptFindings(host.saved,"p",msg);
        RoomStoryUnlocks.acceptFindings(host.saved,"p",msg);
        assertEquals(java.util.Set.copyOf(valid),java.util.Set.copyOf(RoomStoryUnlocks.earned(host.saved)));
    }

    private static void send(CareerChannel channel, String session, String sender, String lease, String campaign) {
        var body=Map.of("kind","STORY_UNLOCKS","lease",lease,"campaign",campaign,"knowledge",List.of(DRIVE));
        channel.handle(CoopMessages.career(session,1,1000,coop.compat.CoopNexCommandLedger.json(body)).withSenderId(sender));
    }
}
