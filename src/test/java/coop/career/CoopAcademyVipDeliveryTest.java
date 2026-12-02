package coop.career;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.impl.campaign.missions.academy.GADeliverVIP;
import com.fs.starfarer.api.impl.campaign.rulecmd.CoopAcademyVipHeldElsewhere;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopStoryChainGate;
import coop.seed.CoopSeedSync;
import coop.testing.ApiProxies;
import coop.testing.ProxyDefaults;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import static org.junit.jupiter.api.Assertions.*;

class CoopAcademyVipDeliveryTest {
    @Test
    void onlyOpenOrSneakingDockIsAProofOfNativeDocking() {
        var fixture = new Fixture();
        assertNull(CoopAcademyVipDelivery.localDock(fixture.sector));
        fixture.targetMemory.set("$tradeMode", "NONE");
        assertNull(CoopAcademyVipDelivery.localDock(fixture.sector));
        fixture.targetMemory.set("$tradeMode", "OPEN");
        assertEquals(new CoopAcademyVipDelivery.Dock("market", "OPEN"),
                CoopAcademyVipDelivery.localDock(fixture.sector));
        fixture.targetMemory.set("$tradeMode", "SNEAK");
        assertEquals(new CoopAcademyVipDelivery.Dock("market", "SNEAK"),
                CoopAcademyVipDelivery.localDock(fixture.sector));
    }

    @Test
    void nativePassengerMustMatchTheDeadlineAndMarketAndReputationOnlyChangesOnce() {
        var previous = Global.getFactory();
        try {
            Global.setFactory(proxy(FactoryAPI.class, method ->
                    method.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
            var fixture = new Fixture();
            var vip = new Vip(fixture.sectorMemory, fixture.market, fixture.person);
            fixture.sectorMemory.set(CoopAcademyVipDelivery.REFERENCE, vip);
            vip.days = GADeliverVIP.MISSION_DAYS + 1f;
            assertFalse(CoopAcademyVipDelivery.deliver(fixture.sector, vip));
            vip.days = GADeliverVIP.MISSION_DAYS;
            fixture.marketMemory.unset("$gaVIP_target");
            assertFalse(CoopAcademyVipDelivery.deliver(fixture.sector, vip));
            fixture.marketMemory.set("$gaVIP_target", true);
            assertTrue(CoopAcademyVipDelivery.deliver(fixture.sector, vip));
            assertEquals(GADeliverVIP.Stage.COMPLETED, vip.getCurrentStage());
            assertEquals(List.of(fixture.person, "faction"), fixture.reputationRecipients);
            assertFalse(CoopAcademyVipDelivery.deliver(fixture.sector, vip));
            assertEquals(2, fixture.reputationRecipients.size());
        } finally {
            Global.setFactory(previous);
        }
    }

    @Test
    void nativeSurrenderRequiresCurrentMissionFleetAndTheUnescrowedLocalHolder() {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        try {
            var fixture = new Fixture();
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(proxy(FactoryAPI.class, method ->
                    method.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
            Global.setSector(fixture.sector);
            var vip = new Vip(fixture.sectorMemory, fixture.market, fixture.person);
            fixture.sectorMemory.set(CoopAcademyVipDelivery.REFERENCE, vip);
            var pirate = fleet("$gaVIP_pirate");
            var merc = fleet("$gaVIP_merc");
            vip.makeImportant(pirate, null, GADeliverVIP.Stage.DELIVER_VIP);
            vip.makeImportant(merc, null, GADeliverVIP.Stage.DELIVER_VIP);
            var pirateDialog = fixture.encounter(pirate);
            var mercDialog = fixture.encounter(merc);
            var staleFleetDialog = fixture.encounter(fleet("$gaVIP_pirate"));
            var command = new CoopAcademyVipHeldElsewhere();

            fixture.displayed = pirateDialog;
            assertFalse(guard(command, pirateDialog, "pirate"), "Untracked solo play retains the stock rule");
            assertTrue(guard(command, mercDialog, "merc"), "An old dialog cannot execute");
            fixture.displayed = staleFleetDialog;
            assertTrue(guard(command, staleFleetDialog, "pirate"), "A matching flag on another fleet does not prove ownership");

            fixture.saved.put(NativeCareerMissions.REFERENCES, Map.of("vip", vip));
            fixture.saved.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID, "host");
            var custody = new ResearchCustody(fixture.saved);
            custody.observe("vip", "DELIVER_VIP", true, true, "guest");
            fixture.displayed = pirateDialog;
            assertTrue(guard(command, pirateDialog, "pirate"), "The host cannot hand over a guest's passenger");
            var absent = custody.presence("vip", false, 1);
            assertTrue(custody.take("vip", absent.version(), "host", 20, 10));
            assertTrue(guard(command, pirateDialog, "pirate"), "Escrow permits destination delivery only");

            fixture.saved.put(ResearchCustody.KEY, new HashMap<String, String>());
            custody = new ResearchCustody(fixture.saved);
            custody.observe("vip", "DELIVER_VIP", true, true, "host");
            assertFalse(guard(command, pirateDialog, "pirate"));
            fixture.displayed = mercDialog;
            assertTrue(guard(command, mercDialog, "pirate"), "The native branches require distinct flags");
            assertFalse(guard(command, mercDialog, "merc"));
            fixture.sectorMemory.set(CoopStoryChainGate.GUEST_MEMORY_FLAG, true);
            assertTrue(guard(command, mercDialog, "merc"), "The guest's independent sector cannot settle the room's mission");
            fixture.sectorMemory.unset(CoopStoryChainGate.GUEST_MEMORY_FLAG);
            fixture.sectorMemory.set("$gaVIP_failed", true);
            assertTrue(guard(command, mercDialog, "merc"), "A committed native failure cannot replay");
            assertFalse(CoopAcademyVipDelivery.carrying(fixture.sector, vip));
        } finally {
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    @Test
    void guestPirateSurrenderUsesTheOriginalCarrierAndPaysOnlyThatCarrierAfterNativeFailure() {
        for (boolean paid : new boolean[]{false, true}) {
            var previous = Global.getSector();
            var previousFactory = Global.getFactory();
            var previousSettings = Global.getSettings();
            try {
                var f = new Fixture();
                Global.setSettings(ApiProxies.whiteSettings());
                Global.setFactory(proxy(FactoryAPI.class, method ->
                        method.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
                Global.setSector(f.sector);
                var vip = new Vip(f.sectorMemory, f.market, f.person);
                f.sectorMemory.set(CoopAcademyVipDelivery.REFERENCE, vip);
                f.saved.put(NativeCareerMissions.REFERENCES, Map.of("vip", vip));
                var custody = new ResearchCustody(f.saved);
                custody.observe("vip", "DELIVER_VIP", true, true, "A");
                var actor = f.nearbyFleet("A", ApiProxies.memory(new HashMap<>()), new Vector2f());
                var farActor = f.nearbyFleet("A-far", ApiProxies.memory(new HashMap<>()), new Vector2f(5000f,0));
                var pirateMemory = ApiProxies.memory(new HashMap<>(Map.of(
                        "$gaVIP_pirate", true, CoopAcademyVipAmbush.OWNER, "A")));
                var pirate = f.nearbyFleet("original", pirateMemory, new Vector2f(10f,0));
                f.nearbyFleet("different", pirateMemory, new Vector2f(40f,0));
                vip.makeImportant(pirate, null, GADeliverVIP.Stage.DELIVER_VIP);
                var transfers = new CareerTransfers(f.saved, "vip-test");

                assertNull(CoopAcademyVipSurrender.offer(f.sector, vip, "vip", "B", actor, custody.get("vip")));
                assertNull(CoopAcademyVipSurrender.offer(f.sector, vip, "vip", "A", farActor, custody.get("vip")));
                var first = CoopAcademyVipSurrender.offer(f.sector, vip, "vip", "A", actor, custody.get("vip"));
                assertSame(pirate, first.pirate());
                assertEquals(50_000, first.payment());
                custody.presence("vip", false, 1);
                custody.presence("vip", true, 2);
                assertEquals("海盗交接条件已变化", CoopAcademyVipSurrender.execute(f.sector, vip, "vip", "A",
                        first.choice(paid), actor, custody, transfers));
                assertFalse(f.sectorMemory.getBoolean("$gaVIP_failed"));
                var valid = CoopAcademyVipSurrender.offer(f.sector, vip, "vip", "A", actor, custody.get("vip"));

                var actions = new AcademyVipMissionActions(f.sector, "H", "A"::equals, player -> actor,
                        (player, market) -> false, custody, transfers);
                assertNull(actions.execute("A", "vip", "UNRELATED", vip));
                assertEquals("贵宾持有人或海盗舰队已变化", actions.execute("H", "vip", valid.choice(paid), vip).text());
                assertEquals("贵宾持有人或海盗舰队已变化", actions.execute("B", "vip", valid.choice(paid), vip).text());
                actions.execute("A", "vip", valid.choice(paid), vip);
                assertEquals(GADeliverVIP.Stage.FAILED, vip.getCurrentStage());
                assertEquals("FAILED", custody.get("vip").state());
                assertTrue(pirateMemory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN));
                assertTrue(pirateMemory.getBoolean(com.fs.starfarer.api.impl.campaign.ids.MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE));
                assertEquals(List.of(f.person, "faction"), f.reputationRecipients);
                assertEquals(1, f.departureCalls);
                assertTrue(transfers.pending("B").isEmpty());
                assertTrue(transfers.pending("H").isEmpty());
                assertEquals(paid ? 1 : 0, transfers.pending("A").size());
                if(paid) assertEquals(50_000, transfers.pending("A").get(0).quantity());

                var reloaded = new CareerTransfers(f.saved, "vip-test");
                CoopAcademyVipSurrender.advance(f.sector, "vip", reloaded);
                CoopAcademyVipSurrender.execute(f.sector, vip, "vip", "A", valid.choice(paid),
                        actor, custody, reloaded);
                assertEquals(paid ? 1 : 0, reloaded.pending("A").size());
                assertEquals(1, f.departureCalls);
                assertEquals(2, f.reputationRecipients.size());
            } finally {
                Global.setSector(previous);
                Global.setFactory(previousFactory);
                Global.setSettings(previousSettings);
            }
        }
    }

    @Test
    void mercenaryDecoySpendsOneGuestPointKeepsThePassengerAndPaysOnlyThatGuest() {
        var previous = Global.getSector();
        var previousFactory = Global.getFactory();
        var previousSettings = Global.getSettings();
        try {
            var f = new Fixture();
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(proxy(FactoryAPI.class, method ->
                    method.equals("createMemory") ? ApiProxies.memory(new HashMap<>()) : null));
            Global.setSector(f.sector);
            var vip = new Vip(f.sectorMemory, f.market, f.person);
            f.sectorMemory.set(CoopAcademyVipDelivery.REFERENCE, vip);
            f.saved.put(NativeCareerMissions.REFERENCES, Map.of("vip", vip));
            var custody = new ResearchCustody(f.saved);
            custody.observe("vip", "DELIVER_VIP", true, true, "A");
            var carrier = f.nearbyFleet("A", ApiProxies.memory(new HashMap<>()), new Vector2f());
            var escortMemory = ApiProxies.memory(new HashMap<>(Map.of("$gaVIP_merc", true, CoopAcademyVipAmbush.OWNER, "A")));
            var merc = f.nearbyFleet("merc", escortMemory, new Vector2f(10f, 0));
            vip.makeImportant(merc, null, GADeliverVIP.Stage.DELIVER_VIP);
            var transfers = new CareerTransfers(f.saved, "host");
            var offer = CoopAcademyVipMercDecoy.offer(f.sector, vip, "vip", "A", carrier, custody.get("vip"));
            assertEquals(25_000, offer.payment());
            assertFalse(CoopAcademyVipMercDecoy.begin(f.sector, vip, "vip", "C", offer.choice(),
                    carrier, custody, transfers));
            assertTrue(CoopAcademyVipMercDecoy.begin(f.sector, vip, "vip", "A", offer.choice(),
                    carrier, custody, transfers));
            var fee = transfers.pending("A").get(0);
            assertEquals(-1, fee.quantity());
            assertTrue(transfers.pending("C").isEmpty());
            assertFalse(custody.beginDelivery("vip", "A"));

            var points = new java.util.concurrent.atomic.AtomicInteger(3);
            var calls = new java.util.concurrent.atomic.AtomicInteger();
            var stats = (MutableCharacterStatsAPI) Proxy.newProxyInstance(MutableCharacterStatsAPI.class.getClassLoader(),
                    new Class<?>[]{MutableCharacterStatsAPI.class}, (self, method, args) -> switch(method.getName()) {
                        case "getStoryPoints" -> points.get();
                        case "getBonusXp" -> 5L;
                        case "getDeferredBonusXp" -> 2L;
                        case "isPlayerStats" -> true;
                        case "spendStoryPoints" -> {
                            assertEquals(0f, args[4]);
                            calls.incrementAndGet();
                            points.addAndGet(-(Integer) args[0]);
                            yield null;
                        }
                        default -> ProxyDefaults.defaultValue(method.getReturnType());
                    });
            var ownerSave = new HashMap<String, Object>();
            var owner = proxy(SectorAPI.class, method -> switch(method) {
                case "getPlayerFleet" -> carrier;
                case "getPlayerStats" -> stats;
                case "getPersistentData" -> ownerSave;
                default -> null;
            });
            var guest = new CareerTransfers(ownerSave, "host");
            assertEquals("WAIT", guest.apply("A", fee, carrier));
            assertEquals(0, calls.get());
            Global.setSector(owner);
            assertEquals("REFUSED", guest.apply("C", fee, carrier));
            assertEquals("APPLIED", guest.apply("A", fee, carrier));
            assertEquals("APPLIED", new CareerTransfers(ownerSave, "host").apply("A", fee, carrier));
            assertEquals(1, calls.get());
            assertEquals(2, points.get());

            Global.setSector(f.sector);
            transfers.acknowledge("C", fee.id(), "APPLIED");
            CoopAcademyVipMercDecoy.advance(f.sector, vip, "vip", custody, transfers);
            assertEquals(0, f.departureCalls);

            transfers.acknowledge("A", fee.id(), "APPLIED");
            CoopAcademyVipMercDecoy.advance(f.sector, vip, "vip", custody, transfers);
            var reloaded = new CareerTransfers(f.saved, "host");
            CoopAcademyVipMercDecoy.advance(f.sector, vip, "vip", custody, reloaded);
            assertEquals(1, f.departureCalls);
            assertTrue(escortMemory.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN));
            assertFalse(f.sectorMemory.getBoolean("$gaVIP_failed"));
            assertEquals(GADeliverVIP.Stage.DELIVER_VIP, vip.getCurrentStage());
            assertEquals("HELD", custody.get("vip").state());
            assertEquals("A", custody.get("vip").holder());
            assertTrue(custody.deliverable(custody.get("vip"), "A"));
            assertEquals(1, reloaded.pending("A").size());
            assertEquals(25_000, reloaded.pending("A").get(0).quantity());
            assertTrue(reloaded.pending("H").isEmpty());
            assertTrue(reloaded.pending("C").isEmpty());
        } finally {
            Global.setSector(previous);
            Global.setFactory(previousFactory);
            Global.setSettings(previousSettings);
        }
    }

    private static boolean guard(CoopAcademyVipHeldElsewhere command, InteractionDialogAPI dialog, String type) {
        return command.execute("surrender", dialog, Misc.tokenize(type), Map.of());
    }

    private static CampaignFleetAPI fleet(String flag) {
        var memory = ApiProxies.memory(new HashMap<>(Map.of(flag, true)));
        return proxy(CampaignFleetAPI.class, method -> switch (method) {
            case "getMemoryWithoutUpdate" -> memory;
            case "isAlive" -> true;
            default -> null;
        });
    }

    private static final class Fixture {
        final List<Object> reputationRecipients = new ArrayList<>();
        final List<CampaignFleetAPI> nearbyFleets = new ArrayList<>();
        int departureCalls;
        final LocationAPI encounterSpace = proxy(LocationAPI.class, method -> switch (method) {
            case "getFleets" -> nearbyFleets;
            case "createToken" -> proxy(SectorEntityToken.class, ignored -> null);
            default -> null;
        });
        CampaignFleetAPI nearbyFleet(String id, MemoryAPI memory, Vector2f position) {
            var fleet = proxy(CampaignFleetAPI.class, method -> switch (method) {
                case "getId" -> id;
                case "getContainingLocation" -> encounterSpace;
                case "getLocation" -> position;
                case "getMemoryWithoutUpdate" -> memory;
                case "isAlive" -> true;
                case "clearAssignments" -> { departureCalls++; yield null; }
                default -> null;
            });
            nearbyFleets.add(fleet);
            return fleet;
        }
        final Map<String, Object> saved = new HashMap<>();
        final MemoryAPI sectorMemory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI targetMemory = ApiProxies.memory(new HashMap<>());
        final MemoryAPI marketMemory = ApiProxies.memory(new HashMap<>(Map.of("$gaVIP_target", true)));
        final MarketAPI market = proxy(MarketAPI.class, method -> switch (method) {
            case "getId" -> "market";
            case "isInEconomy" -> true;
            case "getMemoryWithoutUpdate" -> marketMemory;
            default -> null;
        });
        final FactionAPI faction = proxy(FactionAPI.class, method -> method.equals("getId") ? "faction" : null);
        final PersonAPI person = proxy(PersonAPI.class, method -> method.equals("getFaction") ? faction : null);
        final SectorEntityToken target = proxy(SectorEntityToken.class, method -> switch (method) {
            case "getMarket" -> market;
            case "getMemoryWithoutUpdate" -> targetMemory;
            default -> null;
        });
        final InteractionDialogPlugin plugin = (InteractionDialogPlugin) Proxy.newProxyInstance(
                InteractionDialogPlugin.class.getClassLoader(),
                new Class<?>[]{InteractionDialogPlugin.class, RuleBasedDialog.class}, (self, method, args) -> null);
        final InteractionDialogAPI dialog = proxy(InteractionDialogAPI.class, method -> switch (method) {
            case "getPlugin" -> plugin;
            case "getInteractionTarget" -> target;
            default -> null;
        });
        InteractionDialogAPI displayed = dialog;
        final CampaignUIAPI ui = proxy(CampaignUIAPI.class,
                method -> method.equals("getCurrentInteractionDialog") ? displayed : null);
        final SectorAPI sector = SectorAPI.class.cast(Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),
                new Class<?>[]{SectorAPI.class}, (self, method, args) -> switch (method.getName()) {
                    case "getCampaignUI" -> ui;
                    case "getHyperspace" -> encounterSpace;
                    case "getMemoryWithoutUpdate" -> sectorMemory;
                    case "getPersistentData" -> saved;
                    case "adjustPlayerReputation" -> {
                        reputationRecipients.add(args[1]);
                        yield null;
                    }
                    default -> ProxyDefaults.defaultValue(method.getReturnType());
                }));
        InteractionDialogAPI encounter(CampaignFleetAPI fleet) {
            return proxy(InteractionDialogAPI.class, method -> method.equals("getInteractionTarget") ? fleet : null);
        }
    }

    private static final class Vip extends GADeliverVIP {
        final MemoryAPI global;
        float days;
        Vip(MemoryAPI global, MarketAPI market, PersonAPI person) {
            this.global = global;
            this.target = person;
            this.currentStage = Stage.DELIVER_VIP;
            var important = new ImportanceData();
            important.flag = "$gaVIP_target";
            important.market = market;
            getData(Stage.DELIVER_VIP).important.add(important);
        }
        @Override public float getElapsedInCurrentStage() { return days; }
        @Override public int getCreditsReward() { return 50_000; }
        @Override public void updateInteractionData(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            memory.get(MemKeys.LOCAL).set("$gaVIP_VIP", target);
            memory.get(MemKeys.LOCAL).set("$gaVIP_piratePayment", Misc.getWithDGS(50_000));
            memory.get(MemKeys.LOCAL).set("$gaVIP_mercPayment", Misc.getWithDGS(25_000));
        }
        @Override public void checkStageChangesAndTriggers(InteractionDialogAPI dialog, Map<String, MemoryAPI> memory) {
            if (global.getBoolean("$gaVIP_delivered")) currentStage = Stage.COMPLETED;
            if (global.getBoolean("$gaVIP_failed")) {
                currentStage = Stage.FAILED;
                result = new HubMissionResult();
                result.success = false;
                ending = true;
            }
        }
    }

    private static <T> T proxy(Class<T> type, Function<String, Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self, method, args) -> {
            Object value = values.apply(method.getName());
            return value == null ? ProxyDefaults.defaultValue(method.getReturnType()) : value;
        }));
    }
}
