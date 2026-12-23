package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.impl.campaign.missions.SecurityCodes;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopSecurityCodeSale;
import com.fs.starfarer.api.util.*;
import coop.career.fixtures.CareerEngineFixture;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;

class PersonalSecurityCodeTest {
    private final SectorAPI oldSector = Global.getSector();
    private final com.fs.starfarer.api.FactoryAPI oldFactory=Global.getFactory();
    private final SettingsAPI oldSettings = Global.getSettings();
    @AfterEach void restore() { Global.setSector(oldSector); Global.setSettings(oldSettings); Global.setFactory(oldFactory); }

    static final class Code extends SecurityCodes {
        int contacts, reputation, raids; float elapsed;
        Code(FactionAPI target) { faction=target; price=30000; days=40; currentStage=Stage.ACTIVE; }
        @Override public float getElapsedInCurrentStage() { return elapsed; }
        @Override public boolean callEvent(String rule, InteractionDialogAPI dialog, List<Misc.Token> params, Map<String,MemoryAPI> memory) {
            if ("repSuccess".equals(params.get(0).getString(memory))) reputation++; else contacts++;
            return true;
        }
        @Override protected void checkCodesUsed(MarketAPI market) { raids++; }
    }
    static Stream<Arguments> seats() {
        return Stream.of("H","A","B","C").flatMap(buyer -> Stream.of("H","A","B","C").map(actor -> Arguments.of(buyer,actor)));
    }
    @ParameterizedTest @MethodSource("seats")
    void nativeDiscountAndOneUseFollowTheBuyer(String buyer, String actor) {
        Global.setSettings(ApiProxies.whiteSettings());Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
        var saved = new HashMap<String,Object>(); var objects = new HashSet<Object>();
        var memory = ApiProxies.memory(new HashMap<>());
        var faction = proxy(FactionAPI.class,(n,a)->n.equals("getMemoryWithoutUpdate")?memory:null);
        var market = proxy(MarketAPI.class,(n,a)->n.equals("getFaction")?faction:null);
        var other = proxy(MarketAPI.class,(n,a)->null);
        var wallet = new MutableValue(50000);
        var cargo = proxy(CargoAPI.class,(n,a)->n.equals("getCredits")?wallet:null);
        var fleet = proxy(CampaignFleetAPI.class,(n,a)->n.equals("getCargo")?cargo:null);
        var listeners = listeners(objects);
        var sector = proxy(SectorAPI.class,(n,a)->switch(n){
            case "getPersistentData" -> saved; case "getPlayerFleet" -> fleet;
            case "getListenerManager" -> listeners; default -> null;
        });
        Global.setSector(sector);
        var nativeMission = new Code(faction);
        assertNull(PersonalSecurityCode.terms(nativeMission,buyer));
        memory.set("$seco_ref",nativeMission);
        objects.add(nativeMission);
        var permit=PersonalSecurityCode.terms(nativeMission,buyer);
        PersonalSecurityCode.capture(sector,permit,null,Map.of());
        PersonalSecurityCode.capture(sector,PersonalSecurityCode.terms(nativeMission,buyer),null,Map.of());
        assertEquals(20000,wallet.get()); assertEquals(1,nativeMission.contacts); assertEquals(1,nativeMission.reputation);
        assertFalse(objects.contains(nativeMission));
        // Reinstall the listener from campaign state after a listener-manager reset.
        objects.clear(); PersonalSecurityCode.refresh(sector,buyer,true); assertTrue(objects.contains(permit));
        saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,actor);
        permit.reportRaidToDisruptFinished(null,other,null,null);
        permit.reportTacticalBombardmentFinished(null,market,null);
        var stat = new MutableStat(100);
        permit.modifyMarineLossesStatPreRaid(market,List.of(),stat);
        assertEquals(buyer.equals(actor)?5f:100f,stat.getModifiedValue(),0.001f);
        permit.reportRaidForValuablesFinishedBeforeCargoShown(null,market,null,null);
        permit.reportRaidToDisruptFinished(null,market,null,null);
        assertEquals(buyer.equals(actor)?1:0,nativeMission.raids);
        nativeMission.elapsed=40;
        assertFalse(permit.usable(buyer,market));
    }

    private enum InvalidQuote { UNACCEPTED, REPLACED, EXPIRED }

    @ParameterizedTest @EnumSource(InvalidQuote.class)
    void staleContactRuleDoesNotFallThroughToTheNativeUnconditionalCharge(InvalidQuote invalid) throws Exception {
        var world = new Checkout();
        assertFalse(world.action("matches"));
        world.load("A");
        world.local.set("$missionId", "other-offer");
        assertFalse(world.action("matches"));
        world.local.set("$missionId", "seco");
        if (invalid != InvalidQuote.UNACCEPTED) world.mission.accept(world.dialog, world.scopes);
        switch (invalid) {
            case REPLACED -> world.factionMemory.unset("$seco_ref");
            case EXPIRED -> world.mission.getData(SecurityCodes.Stage.ACTIVE).elapsed = 40f;
            default -> { }
        }
        assertTrue(world.action("matches"));
        assertTrue(world.action("buy"));
        assertEquals(50_000f, world.wallets.get("A").get());
        assertTrue(world.objects.stream().noneMatch(PersonalSecurityCode.class::isInstance));
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void actualContactCodeStaysWithTheBuyerThroughTheNativeLimitOnReload(boolean reachesDeadline) throws Exception {
        verifyActualContactCode(reachesDeadline,"code-contact",null);
    }

    static void verifyActualContactCode(boolean reachesDeadline,String sellerId,String sellerFaction) throws Exception {
        var world = new Checkout(sellerId,sellerFaction);
        world.load("A");
        world.mission.accept(world.dialog, world.scopes);
        assertTrue(world.intel.contains(world.mission));
        assertTrue(world.objects.contains(world.mission));
        assertTrue(world.action("matches"));
        assertTrue(world.action("buy"));
        assertTrue(world.action("buy"));
        assertEquals(20_000f, world.wallets.get("A").get());
        assertEquals(2, world.adjusted.size());
        assertFalse(world.objects.contains(world.mission));
        var permit = world.permit();

        world.mission.getData(SecurityCodes.Stage.ACTIVE).elapsed = 39.75f;
        world.load("B");
        assertTrue(world.action("matches"));
        assertTrue(world.action("buy"));
        assertEquals(50_000f, world.wallets.get("B").get());
        assertEquals(100f, world.raidLosses());
        permit.reportRaidToDisruptFinished(world.dialog, world.market, null, null);
        assertFalse(world.mission.isEnding());

        if (reachesDeadline) world.mission.getData(SecurityCodes.Stage.ACTIVE).elapsed = 40f;
        world.load("A");
        if (reachesDeadline) {
            assertFalse(world.objects.contains(permit));
            assertEquals(100f, world.raidLosses());
            permit.reportRaidToDisruptFinished(world.dialog, world.market, null, null);
            assertFalse(world.mission.isEnding());
        } else {
            assertSame(permit, world.permit());
            assertEquals(5f, world.raidLosses(), 0.001f);
            permit.reportRaidToDisruptFinished(world.dialog, world.market, null, null);
            assertTrue(world.mission.isEnding());
            assertEquals(100f, world.raidLosses());
        }
        assertEquals(20_000f, world.wallets.get("A").get());
        assertEquals(50_000f, world.wallets.get("B").get());
        assertEquals(2, world.adjusted.size());
    }

    private static ListenerManagerAPI listeners(Set<Object> objects) {
        return proxy(ListenerManagerAPI.class, (name, args) -> switch (name) {
            case "addListener" -> { objects.add(args[0]); yield null; }
            case "removeListener" -> { objects.remove(args[0]); yield null; }
            case "hasListener" -> objects.contains(args[0]);
            case "getListeners" -> objects.stream().filter(((Class<?>) args[0])::isInstance).toList();
            default -> null;
        });
    }

    private static final class Checkout {
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final Set<Object> objects = new LinkedHashSet<>();
        final List<Object> adjusted = new ArrayList<>();
        final Map<String, Object> save = new HashMap<>();
        final Map<String, MutableValue> wallets = Map.of("A", new MutableValue(50_000), "B", new MutableValue(50_000));
        final MemoryAPI factionMemory = ApiProxies.memory(new HashMap<>());
        final FactionAPI faction = proxy(FactionAPI.class, (name, args) -> switch (name) {
            case "getMemoryWithoutUpdate" -> factionMemory;
            case "getId" -> "codes-faction";
            default -> null;
        });
        final MarketAPI market = proxy(MarketAPI.class, (name, args) -> name.equals("getFaction") ? faction : null);
        final MemoryAPI personMemory = ApiProxies.memory(new HashMap<>());
        final PersonAPI seller;
        final InteractionDialogAPI dialog;
        final MemoryAPI local = ApiProxies.memory(new HashMap<>());
        final Map<String, MemoryAPI> scopes = Map.of(MemKeys.LOCAL, local);
        final SecurityCodes mission;
        SectorAPI sector;

        Checkout() throws Exception { this("code-contact",null); }

        Checkout(String sellerId,String sellerFaction) throws Exception {
            var issuer = sellerFaction == null ? faction : proxy(FactionAPI.class,
                    (name,args) -> "getId".equals(name) ? sellerFaction : null);
            seller = proxy(PersonAPI.class, (name, args) -> switch (name) {
                case "getId" -> sellerId;
                case "getMarket" -> market;
                case "getFaction" -> issuer;
                case "getMemoryWithoutUpdate" -> personMemory;
                default -> null;
            });
            var target = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getMarket" -> market;
                case "getActivePerson" -> seller;
                default -> null;
            });
            dialog = proxy(InteractionDialogAPI.class, (name,args) -> "getInteractionTarget".equals(name) ? target : null);
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(CareerEngineFixture.factory());
            openSector("A");
            mission = new SecurityCodes();
            mission.setMissionId("seco");
            mission.setPersonOverride(seller);
            mission.setStartingStage(SecurityCodes.Stage.ACTIVE);
            mission.setSuccessStage(SecurityCodes.Stage.COMPLETED);
            mission.setTimeLimit(SecurityCodes.Stage.COMPLETED, 40, null);
            mission.setRepPersonChangesVeryLow();
            mission.setRepFactionChangesTiny();
            mission.setGenRandom(new Random(0));
            NativeContactProductionLifecycleTest.field(SecurityCodes.class, mission, "faction", faction);
            NativeContactProductionLifecycleTest.field(SecurityCodes.class, mission, "price", 30_000);
            NativeContactProductionLifecycleTest.field(SecurityCodes.class, mission, "days", 40);
            factionMemory.set("$seco_ref", mission);
            personMemory.set("$seco_ref", mission);
            local.set("$missionId", "seco");
            local.set("$seco_ref", mission);
        }

        void openSector(String player) {
            var basis = CareerEngineFixture.sector(save, intel);
            var cargo = proxy(CargoAPI.class, (name, args) -> name.equals("getCredits") ? wallets.get(player) : null);
            var fleet = proxy(CampaignFleetAPI.class, (name, args) -> name.equals("getCargo") ? cargo : null);
            var listeners = listeners(objects);
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> fleet;
                case "getListenerManager" -> listeners;
                case "getMemory", "getMemoryWithoutUpdate" -> basis.getMemoryWithoutUpdate();
                case "getIntelManager" -> basis.getIntelManager();
                case "getCampaignUI" -> basis.getCampaignUI();
                case "getScripts" -> scripts;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "removeScript" -> { scripts.remove(args[0]); yield null; }
                case "adjustPlayerReputation" -> { adjusted.add(args[1]); yield null; }
                default -> null;
            });
            Global.setSector(sector);
        }

        void load(String player) {
            objects.clear();
            openSector(player);
            save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, player);
            var session = new CoopSessionState();
            session.startGuest(player);
            session.adoptLocalPlayerId(player);
            session.guestAcceptLobby("lobby", new CoopPlayerInfo("host", "Host"));
            session.guestAcceptHandshake("session", "lease-" + player);
            session.recordSeedLock(1, "seed", "fingerprint");
            session.releaseLobby();
            var channel = new CareerChannel(new CareerChannelRecoveryEdgeTest.RecordingTransport(), session,
                    () -> 10_000L, () -> true, () -> sector);
            channel.tick();
            CoopCareerIntel.attach(sector, channel);
            assertEquals(player, CoopCareerIntel.activeLocalPlayer(sector));
        }

        boolean action(String action) {
            return new CoopSecurityCodeSale().execute("coopSecurityCodesPurchased", dialog, Misc.tokenize(action), scopes);
        }

        PersonalSecurityCode permit() {
            return objects.stream().filter(PersonalSecurityCode.class::isInstance).map(PersonalSecurityCode.class::cast)
                    .findFirst().orElseThrow();
        }

        float raidLosses() {
            var stat = new MutableStat(100);
            objects.stream().filter(PersonalSecurityCode.class::isInstance).map(PersonalSecurityCode.class::cast)
                    .forEach(code -> code.modifyMarineLossesStatPreRaid(market, List.of(), stat));
            return stat.getModifiedValue();
        }
    }
}
