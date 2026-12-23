package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetAssignment;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.campaign.RuleBasedDialog;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.campaign.CharacterDataAPI;
import com.fs.starfarer.api.impl.campaign.GateEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.AFavorForKanta;
import com.fs.starfarer.api.impl.campaign.missions.DelayedFleetEncounter;
import com.fs.starfarer.api.impl.campaign.missions.hub.MissionTrigger;
import com.fs.starfarer.api.impl.campaign.rulecmd.KantaCMD;
import com.fs.starfarer.api.loading.IndustrySpecAPI;
import coop.colony.CoopRaidOutcomeSync;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.lang.reflect.Proxy;

import static coop.career.NativeKantaFavor.Choice.*;
import static coop.career.NativeKantaFavor.Phase.*;
import static coop.career.CoopGuestGateTransitTest.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeKantaFavorTest {
    private static final String A = "kanta-favor-a";
    private static final String B = "kanta-favor-b";
    private final FactoryAPI priorFactory = Global.getFactory();
    private final SectorAPI priorSector = Global.getSector();
    private final SettingsAPI priorSettings = Global.getSettings();
    private final float priorMinimum = KantaCMD.KantaFavorTrigger.MIN_ELAPSED;
    private final float priorChance = KantaCMD.KantaFavorTrigger.PROB_PER_MONTH;
    private Fixture host, guest;

    @BeforeEach void setUp() {
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getInt" -> 60;
            case "getFloat" -> 60f;
            default -> null;
        }));
        Global.setFactory(proxy(FactoryAPI.class, (name, args) -> name.equals("createMemory") ? memory() : null));
        KantaCMD.KantaFavorTrigger.MIN_ELAPSED = 720f;
        KantaCMD.KantaFavorTrigger.PROB_PER_MONTH = 1f;
        host = new Fixture();
        guest = new Fixture();
        Global.setSector(host.sector);
        CoopGuestMirrorHandle.publish(A, host.actors.get(A).fleet);
        CoopGuestMirrorHandle.publish(B, host.actors.get(B).fleet);
    }

    @AfterEach void tearDown() {
        CoopGuestMirrorHandle.clearIfSame(A, host.actors.get(A).fleet);
        CoopGuestMirrorHandle.clearIfSame(B, host.actors.get(B).fleet);
        Global.setSettings(priorSettings);
        Global.setFactory(priorFactory);
        Global.setSector(priorSector);
        KantaCMD.KantaFavorTrigger.MIN_ELAPSED = priorMinimum;
        KantaCMD.KantaFavorTrigger.PROB_PER_MONTH = priorChance;
    }

    @Test void ordinaryAudienceSchedulesOneCourierAndOwnerCompletesAfterReadback() {
        var original = new AFavorForKanta();
        host.global.set("$affk_ref", original);
        host.global.set("$affk_inProgress", true);
        host.global.set("$gaATG_gotKantaToken", true);
        var local = new NativeKantaFavor.Guest(guest.sector, A, "room");
        var request = local.pledge(guest.audience(), guest.scopes);
        assertNotNull(request);
        assertEquals(PLEDGE, request.choice());
        assertFalse(guest.playerMemory.getBoolean(KantaCMD.KANTA_PROTECTION));
        var authority = host.authority();
        var acknowledged = act(authority, A, request);
        assertEquals(acknowledged, act(authority, A, request));
        local.receive(acknowledged);
        var pledge = view(acknowledged);
        assertTrue(guest.playerMemory.getBoolean(KantaCMD.KANTA_PROTECTION));
        assertFalse(host.playerMemory.getBoolean(KantaCMD.KANTA_PROTECTION));
        assertFalse(host.playerMemory.getBoolean(KantaCMD.EVER_HAD_KANTA_PROTECTION));
        assertTrue(HamatsuKantaProtection.favorGranted(host.sector, A));
        assertFalse(HamatsuKantaProtection.favorGranted(host.sector, B));
        assertEquals(1, host.scripts.stream().filter(s -> s.getClass().getSimpleName().equals("Pledge")).count());

        host.scripts.stream().filter(s -> s.getClass().getSimpleName().equals("Pledge")).findFirst().orElseThrow().advance(719f);
        assertFalse(host.scripts.stream().anyMatch(KantaFavorCourier.class::isInstance));
        var courier = host.spawnCourier("courier-for-a");
        assertEquals(A, courier.flags.getString(KantaFavorCourier.OWNER));
        assertEquals(host.actors.get(A).fleet, courier.intercept);
        assertNotSame(host.player.fleet.getContainingLocation(), host.actors.get(A).fleet.getContainingLocation());
        var mirror = guest.new Fleet("guest-mirror", guest.home);
        mirror.flags.set(CoopMirrorTags.NPC_MIRROR_TAG, courier.id);
        guest.localFleets.add(mirror.fleet);
        local.receive(authority.snapshot(A));
        var dialog = guest.hail(mirror.fleet);
        var open = local.select(dialog, "open");
        assertNotNull(open);
        assertFalse(act(authority, B, open).containsKey("pledge"));
        var offered = act(authority, A, open);
        assertEquals(OFFERED, view(offered).phase());
        assertEquals("tactical-target", view(offered).market());
        local.receive(offered);
        assertTrue(guest.options.contains("coopKantaFavor.ACCEPT"));

        // Rebuild both controllers with the persisted offer before choosing the native job.
        var rejoined = new NativeKantaFavor.Guest(guest.sector, A, "room");
        rejoined.install();
        assertNull(rejoined.select(dialog, "open"));
        authority = host.authority();
        var accept = rejoined.select(dialog, "ACCEPT");
        assertNotNull(accept);
        var accepted = act(authority, A, accept);
        assertEquals(ACTIVE, view(accepted).phase());
        assertEquals(accepted, act(authority, A, accept));
        rejoined.receive(accepted);
        var mission = host.intel.stream().filter(GuestKantaFavorMission.class::isInstance)
                .map(GuestKantaFavorMission.class::cast).findFirst().orElseThrow();
        assertEquals(AFavorForKanta.Stage.BOMBARD, mission.getCurrentStage());
        var patrolTrigger = mission.getTriggers().get(0).getCondition();
        host.player.location = host.raidSystem;
        assertFalse(patrolTrigger.conditionsMet());
        host.actors.get(A).location = host.raidSystem;
        assertTrue(patrolTrigger.conditionsMet());
        assertSame(original, host.global.get("$affk_ref"));
        assertTrue(host.global.getBoolean("$gaATG_gotKantaToken"));
        mission.reportTacticalBombardmentFinished(null, host.target, null);
        assertFalse(host.targetMemory.getBoolean("$affk_bombardedColony"));

        var right = raid(A, "tactical-target", CoopRaidOutcomeSync.Kind.BOMBARD_TACTICAL);
        assertFalse(NativeKantaOutcome.reconcile(host.sector, B, right));
        assertFalse(NativeKantaOutcome.reconcile(host.sector, B, raid(B, "tactical-target", right.kind())));
        assertFalse(NativeKantaOutcome.reconcile(host.sector, A, raid(A, "kantas_den", right.kind())));
        assertFalse(NativeKantaOutcome.reconcile(host.sector, A,
                raid(A, "tactical-target", CoopRaidOutcomeSync.Kind.BOMBARD_SATURATION)));
        rejoined.recordRaid(right);
        assertEquals(right, new NativeKantaFavor.Guest(guest.sector, A, "room").pendingRaid());
        host.actors.get(A).location = host.distant;
        assertFalse(NativeKantaOutcome.reconcile(host.sector, A, right));
        host.actors.get(A).location = host.raidSystem;
        assertTrue(NativeKantaOutcome.reconcile(host.sector, A, right));
        assertTrue(NativeKantaOutcome.reconcile(host.sector, A, right));
        authority = host.authority();
        authority.advance();
        authority.advance();
        assertEquals(COMPLETED, view(authority.snapshot(A)).phase());
        assertEquals(2, host.transfers.pending(A).size());
        assertTrue(host.transfers.pending(B).isEmpty());
        rejoined.receive(authority.snapshot(A));
        assertNull(rejoined.pendingRaid());
        assertTrue(guest.playerMemory.getBoolean(KantaCMD.KANTA_PROTECTION));
        assertSame(original, host.global.get("$affk_ref"));
    }

    @Test void directDepartureCanBeRetriedAndOnlyRefusingCaptainLosesProtection() {
        var authority = host.authority();
        var pledge = view(act(authority, A, action(PLEDGE, "", "")));
        host.actors.get(B).location = host.home;
        act(authority, B, action(PLEDGE, "", ""));
        host.actors.get(B).location = host.distant;
        var courier = host.spawnCourier("first-courier");
        var leave = action(LEAVE, pledge.pledge(), courier.id);
        assertEquals(OFFERED, view(act(authority, A, action(OPEN, pledge.pledge(), courier.id))).phase());
        assertEquals(WAITING, view(act(authority, A, leave)).phase());
        assertEquals(WAITING, view(act(host.authority(), A, leave)).phase());
        assertTrue(HamatsuKantaProtection.favorGranted(host.sector, A));
        host.global.unset(DelayedFleetEncounter.TIMEOUT_KEY);
        var replacement = host.spawnCourier("second-courier");
        assertEquals(OFFERED, view(act(authority, A, action(OPEN, pledge.pledge(), replacement.id))).phase());
        var decline = action(DECLINE, pledge.pledge(), replacement.id);
        assertEquals(DECLINED, view(act(authority, A, decline)).phase());
        assertEquals(DECLINED, view(act(host.authority(), A, decline)).phase());
        assertEquals(WAITING, view(authority.snapshot(B)).phase());
        assertFalse(HamatsuKantaProtection.favorGranted(host.sector, A));
        assertTrue(HamatsuKantaProtection.favorGranted(host.sector, B));
        assertFalse(HamatsuKantaProtection.granted(host.sector, A));
        assertEquals(1, host.transfers.pending(A).size());
        assertTrue(host.transfers.pending(B).isEmpty());
    }

    @Test void onlyTheCourierOwnersConfirmedCrossSystemGateTripEndsTheirPendingEncounter() {
        var authority = host.authority();
        act(authority, A, action(PLEDGE, "", ""));
        var encounter = host.scheduleCourier();
        var origin = host.gate("origin-gate", host.home);
        var destination = host.gate("destination-gate", host.raidSystem);
        host.global.set(GateEntityPlugin.GATES_ACTIVE, true);
        host.global.set(GateEntityPlugin.PLAYER_CAN_USE_GATES, true);
        var receipts = new CoopGuestGateTransit(host.sector, () -> 0L, ignored -> {});
        var trip = new CoopGuestGateTransit.Trip(UUID.randomUUID().toString(), origin.getId(), destination.getId());
        var owner = host.actors.get(A);
        var observer = host.actors.get(B);
        observer.location = host.home;
        receipts.observe(B, "observer", observer.fleet, 100L);
        observer.location = host.raidSystem;
        receipts.observe(B, "observer", observer.fleet, 300L);
        assertTrue(receipts.confirm(B, "observer", trip, 400L));
        encounter.reportFleetTransitingGate(host.player.fleet, origin, destination);
        encounter.setCurrentStage(DelayedFleetEncounter.Stage.SPAWN_FLEET, null, null);
        encounter.checkStageChangesAndTriggers(null, null);
        assertEquals(DelayedFleetEncounter.Stage.SPAWN_FLEET, encounter.getCurrentStage());

        receipts.observe(A, "owner", owner.fleet, 500L);
        assertFalse(receipts.confirm(A, "owner", trip, 600L));
        owner.location = host.raidSystem;
        receipts.observe(A, "owner", owner.fleet, 700L);
        assertTrue(receipts.confirm(A, "owner", trip, 800L));
        assertTrue(receipts.confirm(A, "owner", trip, 900L));
        assertEquals(1, CoopGuestGateTransit.confirmed(host.sector, A, 1000L).size());
        encounter.checkStageChangesAndTriggers(null, null);
        assertEquals(DelayedFleetEncounter.Stage.ENDED, encounter.getCurrentStage());
    }

    private static NativeKantaFavor.Action action(NativeKantaFavor.Choice choice, String pledge, String courier) {
        return new NativeKantaFavor.Action(UUID.randomUUID().toString(), choice, pledge, courier);
    }

    private static Map<String, Object> act(NativeKantaFavor.Host host, String actor, NativeKantaFavor.Action action) {
        return host.act(actor, NativeKantaFavor.Action.read(CoopJson.parseObject(coop.compat.CoopNexCommandLedger.json(action.wire()))));
    }

    private static NativeKantaFavor.View view(Map<String, Object> row) { return NativeKantaFavor.View.read(row); }

    private static CoopRaidOutcomeSync.Outcome raid(String actor, String target, CoopRaidOutcomeSync.Kind kind) {
        return new CoopRaidOutcomeSync.Outcome(UUID.randomUUID().toString(), kind, target, actor, 5, 0, "", false,
                false, false, List.of(), List.of());
    }

    private static MemoryAPI memory() { return ApiProxies.memory(new HashMap<>()); }

    private static final class Fixture {
        final Map<String, Object> save = new HashMap<>();
        final Map<String, SectorEntityToken> gates = new HashMap<>();
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final List<Object> intel = new ArrayList<>();
        final List<CampaignFleetAPI> localFleets = new ArrayList<>();
        final List<String> options = new ArrayList<>();
        final MemoryAPI global = memory();
        final MemoryAPI playerMemory = memory();
        final MemoryAPI targetMemory = memory();
        final MemoryAPI denMemory = memory();
        final Map<String, MemoryAPI> scopes = new HashMap<>();
        final CareerTransfers transfers = new CareerTransfers(save, "kanta");
        final StarSystemAPI home = system("guest-system", 10000f);
        final StarSystemAPI distant = system("host-system", 50000f);
        final StarSystemAPI raidSystem = system("raid-system", 30000f);
        final Fleet player = new Fleet("off-system-host", distant);
        final Map<String, Fleet> actors = Map.of(A, new Fleet(A, home), B, new Fleet(B, distant));
        final FactionAPI pirates = faction(Factions.PIRATES);
        final FactionAPI hegemony = faction(Factions.HEGEMONY);
        final PersonAPI kanta = proxy(PersonAPI.class, (name, args) -> switch (name) {
            case "getId" -> People.KANTA;
            case "getName" -> new com.fs.starfarer.api.characters.FullName("Jorien", "Kanta",
                    com.fs.starfarer.api.characters.FullName.Gender.FEMALE);
            case "getGender" -> com.fs.starfarer.api.characters.FullName.Gender.FEMALE;
            case "getImportance" -> PersonImportance.VERY_HIGH;
            case "getFaction" -> pirates;
            case "getMarket" -> denMarket();
            default -> null;
        });
        final IndustrySpecAPI defenseSpec = proxy(IndustrySpecAPI.class, (name, args) ->
                name.equals("hasTag") && Industries.TAG_TACTICAL_BOMBARDMENT.equals(args[0]));
        final Industry defense = proxy(Industry.class, (name, args) -> name.equals("getSpec") ? defenseSpec : null);
        final SectorEntityToken station = port("kantas_den", true, denMemory);
        final SectorEntityToken targetPort = port("tactical-target", false, targetMemory);
        final MarketAPI den = market("kantas_den", pirates, denMemory, station, List.of());
        final MarketAPI target = market("tactical-target", hegemony, targetMemory, targetPort, List.of(defense));
        final EconomyAPI economy = proxy(EconomyAPI.class, (name, args) -> switch (name) {
            case "getMarkets", "getMarketsCopy" -> List.of(den, target);
            case "getMarket" -> "kantas_den".equals(args[0]) ? den : "tactical-target".equals(args[0]) ? target : null;
            default -> null;
        });
        final CharacterDataAPI character = proxy(CharacterDataAPI.class, (name, args) ->
                name.startsWith("getMemory") ? playerMemory : null);
        final CampaignClockAPI clock = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
            case "getTimestamp" -> 1000L;
            case "convertToDays" -> args[0];
            default -> null;
        });
        InteractionDialogAPI currentDialog;
        final SectorAPI sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPlayerFleet" -> player.fleet;
            case "getCharacterData" -> character;
            case "getPlayerMemoryWithoutUpdate" -> playerMemory;
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate" -> global;
            case "getClock" -> clock;
            case "getEconomy" -> economy;
            case "getHyperspace" -> distant;
            case "getStarSystems" -> List.of(home, distant);
            case "getEntityById" -> "kantas_den".equals(args[0]) ? station
                    : "tactical-target".equals(args[0]) ? targetPort : gates.get(args[0]);
            case "getFaction" -> Factions.PIRATES.equals(args[0]) ? pirates : hegemony;
            case "getImportantPeople" -> proxy(ImportantPeopleAPI.class, (method, values) ->
                    "getPerson".equals(method) && People.KANTA.equals(values[0]) ? kanta : null);
            case "getScripts" -> scripts;
            case "hasScript" -> scripts.stream().anyMatch(((Class<?>) args[0])::isInstance);
            case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
            case "removeScript" -> { scripts.remove(args[0]); yield null; }
            case "getListenerManager" -> proxy(ListenerManagerAPI.class, (method, values) ->
                    method.equals("getListeners") ? List.of() : null);
            case "getIntelManager" -> proxy(IntelManagerAPI.class, (method, values) -> {
                if ("addIntel".equals(method)) intel.add(values[0]);
                return "getIntel".equals(method) ? intel : null;
            });
            case "getCampaignUI" -> proxy(CampaignUIAPI.class, (method, values) -> "getCurrentInteractionDialog".equals(method) ? currentDialog : null);
            default -> null;
        });

        Fixture() {
            targetMemory.set(MemFlags.MARKET_MILITARY, true);
            denMemory.set("$tradeMode", "OPEN");
        }

        NativeKantaFavor.Host authority() {
            return new NativeKantaFavor.Host(sector, transfers, (actor, market) -> NativeKantaFavor.DEN.equals(market));
        }

        StarSystemAPI system(String id, float x) {
            return proxy(StarSystemAPI.class, (name, args) -> switch (name) {
                case "getId", "getName", "getNameWithLowercaseTypeShort" -> id;
                case "getLocation", "getLocationInHyperspace" -> new Vector2f(x, 0f);
                case "getPlanets", "getEntities" -> List.of();
                case "getFleets" -> localFleets;
                case "getEntityById" -> gates.get(args[0]);
                case "createToken" -> proxy(SectorEntityToken.class, (method, values) -> null);
                default -> null;
            });
        }

        FactionAPI faction(String id) {
            return proxy(FactionAPI.class, (name, args) -> switch (name) {
                case "getId", "getDisplayName" -> id;
                case "getApproximateMaxFPPerFleet" -> 200f;
                default -> null;
            });
        }

        SectorEntityToken port(String id, boolean atDen, MemoryAPI flags) {
            return proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "isAlive" -> true;
                case "getLocation" -> new Vector2f();
                case "getLocationInHyperspace" -> (atDen ? home : raidSystem).getLocation();
                case "getContainingLocation", "getStarSystem" -> atDen ? home : raidSystem;
                case "getActivePerson" -> atDen ? kanta : null;
                case "getMemoryWithoutUpdate" -> flags;
                case "getMarket" -> atDen ? denMarket() : targetMarket();
                default -> null;
            });
        }

        MarketAPI denMarket() { return den; }
        MarketAPI targetMarket() { return target; }

        SectorEntityToken gate(String id, StarSystemAPI location) {
            var flags = memory();
            flags.set(GateEntityPlugin.GATE_SCANNED, true);
            var plugin = new GateEntityPlugin();
            var token = proxy(SectorEntityToken.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getContainingLocation" -> location;
                case "getLocation" -> new Vector2f();
                case "getLocationInHyperspace" -> location.getLocation();
                case "getMemoryWithoutUpdate" -> flags;
                case "getCustomPlugin" -> plugin;
                default -> null;
            });
            gates.put(id, token);
            return token;
        }

        MarketAPI market(String id, FactionAPI faction, MemoryAPI flags, SectorEntityToken port, List<Industry> industries) {
            return proxy(MarketAPI.class, (name, args) -> switch (name) {
                case "getId", "getName" -> id;
                case "getNameWithFaction" -> id;
                case "getPrimaryEntity" -> port;
                case "getMemoryWithoutUpdate" -> flags;
                case "getFaction" -> faction;
                case "getFactionId" -> faction.getId();
                case "getStarSystem", "getContainingLocation" -> port.getContainingLocation();
                case "getLocation", "getLocationInHyperspace" -> port.getLocation();
                case "isInEconomy" -> true;
                case "getIndustries" -> industries;
                case "getSize" -> 5;
                default -> null;
            });
        }

        InteractionDialogAPI audience() {
            var local = memory();
            local.set("$kpNumGifts", 1);
            local.set("$option", NativeKantaFavor.PLEDGE_OPTION);
            scopes.put(MemKeys.LOCAL, local);
            scopes.put(MemKeys.PLAYER, playerMemory);
            options.add(NativeKantaFavor.PLEDGE_OPTION);
            return hail(station);
        }

        InteractionDialogAPI hail(SectorEntityToken target) {
            var plugin = (InteractionDialogPlugin) Proxy.newProxyInstance(RuleBasedDialog.class.getClassLoader(),
                    new Class<?>[]{RuleBasedDialog.class, InteractionDialogPlugin.class},
                    (object, method, args) -> "getMemoryMap".equals(method.getName()) ? scopes : null);
            var panel = proxy(OptionPanelAPI.class, (name, args) -> switch (name) {
                case "addOption" -> { options.add((String) args[1]); yield null; }
                case "hasOption" -> options.contains(args[0]);
                case "clearOptions" -> { options.clear(); yield null; }
                default -> null;
            });
            currentDialog = proxy(InteractionDialogAPI.class, (name, args) -> switch (name) {
                case "getPlugin" -> plugin;
                case "getOptionPanel" -> panel;
                case "getInteractionTarget" -> target;
                case "getTextPanel" -> proxy(TextPanelAPI.class, (method, values) -> null);
                default -> null;
            });
            return currentDialog;
        }

        KantaFavorCourier scheduleCourier() {
            scripts.stream().filter(s -> s.getClass().getSimpleName().equals("Pledge")).findFirst().orElseThrow().advance(720f);
            return scripts.stream().filter(KantaFavorCourier.class::isInstance).map(KantaFavorCourier.class::cast)
                    .reduce((older, newer) -> newer).orElseThrow();
        }

        Fleet spawnCourier(String id) {
            var encounter = scheduleCourier();
            var trigger = encounter.getTriggers().get(0);
            var checker = assertInstanceOf(DelayedFleetEncounter.CanSpawnFleetConditionChecker.class, trigger.getCondition());
            actors.get(A).point.set(10000f, 0f);
            checker.advance(7f);
            assertTrue(checker.conditionsMet());
            var courier = new Fleet(id, home);
            var context = new MissionTrigger.TriggerActionContext(encounter);
            context.fleet = courier.fleet;
            trigger.getActions().stream().filter(a -> a.getClass().getSimpleName().equals("PlaceCourier"))
                    .findFirst().orElseThrow().doAction(context);
            courier.point.set(0f, 0f);
            actors.get(A).point.set(0f, 0f);
            encounter.setCurrentStage(DelayedFleetEncounter.Stage.ENDED, null, null);
            return courier;
        }

        final class Fleet {
            final String id;
            StarSystemAPI location;
            final MemoryAPI flags = memory();
            final Vector2f point = new Vector2f();
            Object intercept;
            final CampaignFleetAPI fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> id();
                case "isAlive" -> true;
                case "getFaction" -> pirates;
                case "getFactionId" -> Factions.PIRATES;
                case "getContainingLocation", "getStarSystem" -> location;
                case "getLocation" -> point;
                case "getLocationInHyperspace" -> location.getLocation();
                case "getMemoryWithoutUpdate" -> flags;
                case "getAI" -> proxy(com.fs.starfarer.api.campaign.ai.CampaignFleetAIAPI.class, (method, values) -> null);
                case "addAssignmentAtStart" -> { if (args[0] == FleetAssignment.INTERCEPT) intercept = args[1]; yield null; }
                default -> null;
            });
            Fleet(String id, StarSystemAPI location) { this.id = id; this.location = location; }
            private String id() { return id; }
        }
    }
}
