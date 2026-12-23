package coop.campaign;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SectorEntityToken.VisibilityLevel;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetLogisticsAPI;
import com.fs.starfarer.api.impl.campaign.abilities.DistressCallAbility;
import com.fs.starfarer.api.impl.campaign.abilities.DistressCallAbility.DistressCallOutcome;
import com.fs.starfarer.api.impl.campaign.abilities.DistressCallAbility.DistressResponseData;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.DistressResponse;
import com.fs.starfarer.api.loading.AbilitySpecAPI;
import com.fs.starfarer.api.util.DelayedActionScript;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import com.fs.starfarer.campaign.rules.Memory;
import coop.fleet.CoopGuestMirrorHandle;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopMessages;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopDistressAidNativeTest {
    private static final String OFFER = "$distressResponse";
    private final SectorAPI previousSector = Global.getSector();
    private final SettingsAPI previousSettings = Global.getSettings();

    @BeforeEach void initializeSettings() {
        Global.setSettings(coop.testing.ApiProxies.whiteSettings());
    }

    @AfterEach void reset() {
        CoopGuestMirrorHandle.clear();
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
    }

    @Test void nativeDelayedRoutesKeepTheTwoCallersAndNoAnswerAddsNothing() throws Exception {
        var alpha = new Region();
        var beta = new Region();
        var a = new Hold();
        var b = new Hold();
        var aFleet = a.playerFleet(alpha.system);
        var bFleet = b.playerFleet(beta.system);
        var room = new World(new HashMap<>(), aFleet);
        CoopGuestMirrorHandle.publish("A", aFleet);
        CoopGuestMirrorHandle.publish("B", bFleet);
        assertEquals(CoopAbilityEffectApplier.ActivationResult.ACTIVATED,
                CoopGuestDistressCall.activate(room.sector, aFleet, "A"));
        assertEquals(CoopAbilityEffectApplier.ActivationResult.ACTIVATED,
                CoopGuestDistressCall.activate(room.sector, bFleet, "B"));
        var callers = room.scripts.stream().filter(CoopGuestDistressCall.class::isInstance)
                .map(CoopGuestDistressCall.class::cast).toList();
        assertEquals(2, callers.size());
        callers.forEach(caller -> caller.advance(1f));
        var initialScripts = room.scripts.stream().filter(DelayedActionScript.class::isInstance).toList();
        assertEquals(2, initialScripts.size());
        initialScripts.forEach(script -> script.advance(5f));
        var routes = RouteManager.getInstance().getRoutesForSource("dca_" + Abilities.DISTRESS_CALL);
        assertEquals(2, routes.size());
        assertRoute(routes.get(0), callers.get(0), alpha, DistressCallOutcome.HELP);
        assertRoute(routes.get(1), callers.get(1), beta, DistressCallOutcome.HELP);

        // Select the other stock roll outcomes without relying on random sampling.
        var respond = DistressCallAbility.class.getDeclaredMethod("addResponseScript", float.class, DistressCallOutcome.class);
        respond.setAccessible(true);
        respond.invoke(callers.get(0), 1f, DistressCallOutcome.NOTHING);
        respond.invoke(callers.get(1), 1f, DistressCallOutcome.PIRATES);
        assertEquals(5, room.scripts.size());
        room.scripts.get(4).advance(2f);
        assertTrue(routes.size() >= 3 && routes.size() <= 5);
        for (var route : routes.subList(2, routes.size())) {
            assertRoute(route, callers.get(1), beta, DistressCallOutcome.PIRATES);
        }
    }

    @Test void nativeAidAndQuotedPaymentBelongToCallerAndCannotRepeatAfterColdRead() {
        var alpha = new Region();
        var beta = new Region();
        var a = new Hold();
        var b = new Hold();
        var room = new World(new HashMap<>(), a.playerFleet(alpha.system));
        var host = new Responder(null, alpha.system);
        host.values.set(OFFER, true);
        CoopDistressAid.bind(host.fleet, "A");
        assertFalse(host.values.getBoolean(OFFER));
        var table = CoopMessages.decodePayload(CoopMessages.npcFleetSet("room", 1, 1, 1, "",
                Map.of("ra", CoopDistressAid.caller(host.fleet), "rb", "B")));
        assertEquals(Map.of("ra", "A", "rb", "B"), table.get("distressAid"));

        var ra = new Responder("ra", alpha.system);
        var rb = new Responder("rb", beta.system);
        CoopDistressAid.mirror(ra.fleet, "ra", "A", "B");
        assertFalse(ra.values.getBoolean(OFFER));
        CoopDistressAid.mirror(ra.fleet, "wrong", "A", "A");
        assertFalse(ra.values.getBoolean(OFFER));
        CoopDistressAid.mirror(ra.fleet, "ra", "A", "A");
        CoopDistressAid.mirror(rb.fleet, "rb", "B", "A");
        assertTrue(ra.values.getBoolean(OFFER));
        assertFalse(rb.values.getBoolean(OFFER));
        assertTrue(ra.command("playerNeedsHelp"));
        ra.command("init");
        assertEquals(20_000f, ra.contact.getFloat("$distressPayment"));
        CoopDistressAid.observeOption(ra.fleet, () -> ra.command("acceptHelp"));
        assertFalse(ra.values.getBoolean(OFFER));
        assertEquals(10f, a.fuel);
        assertEquals(5f, a.supplies);
        assertEquals(2f, b.fuel);
        assertEquals(2f, b.supplies);
        ra.command("pay");
        assertEquals(30_000f, a.wallet.get());
        assertEquals(50_000f, b.wallet.get());
        assertEquals(List.of("independent", "officer"), room.reputationRecipients);

        var copy = new HashMap<String, Object>();
        room.saved.forEach((key, value) -> copy.put(key, new LinkedHashSet<>((java.util.Set<?>) value)));
        new World(copy, a.playerFleet(alpha.system));
        var rebuilt = new Responder("ra", alpha.system);
        CoopDistressAid.mirror(rebuilt.fleet, "ra", "A", "A");
        assertFalse(rebuilt.values.getBoolean(OFFER));
        assertEquals(10f, a.fuel);
        assertEquals(30_000f, a.wallet.get());
    }

    @Test void nativeScamPenaltyAndDepartureAffectOnlyTheOtherCaller() {
        var beta = new Region();
        var a = new Hold();
        var b = new Hold();
        var room = new World(new HashMap<>(), b.playerFleet(beta.system));
        var rb = new Responder("rb", beta.system);
        var ra = new Responder("ra", beta.system);
        CoopDistressAid.mirror(ra.fleet, "ra", "A", "B");
        CoopDistressAid.mirror(rb.fleet, "rb", "B", "B");
        var dropped = new Hold();
        dropped.fuel = 12f;
        beta.entities.add(proxy(SectorEntityToken.class, (method, args) -> switch (method) {
            case "getCargo" -> dropped.cargo;
            case "getCustomEntityType" -> Entities.CARGO_PODS;
            case "getVisibilityLevelTo" -> VisibilityLevel.COMPOSITION_DETAILS;
            default -> null;
        }));
        assertTrue(rb.command("isCargoPodsScam"));
        CoopDistressAid.observeOption(rb.fleet, () -> rb.command("cargoPodsScam"));
        assertEquals(List.of("independent", "officer"), room.reputationRecipients);
        assertEquals(2f, b.fuel);
        assertEquals(2f, b.supplies);
        assertEquals(50_000f, b.wallet.get());
        assertTrue(rb.values.getBoolean(Misc.FLEET_RETURNING_TO_DESPAWN));
        CoopDistressAid.mirror(rb.fleet, "rb", "B", "B");
        assertFalse(rb.values.getBoolean(OFFER));
        CoopDistressAid.mirror(ra.fleet, "ra", "A", "A");
        assertTrue(ra.values.getBoolean(OFFER));
        CoopDistressAid.mirror(ra.fleet, "ra", null, "A");
        assertFalse(ra.values.getBoolean(OFFER));
        assertEquals(50_000f, a.wallet.get());
    }

    private static void assertRoute(RouteManager.RouteData route, CoopGuestDistressCall caller,
                                    Region region, DistressCallOutcome outcome) {
        var data = (DistressResponseData) route.getCustom();
        assertSame(caller, route.getSpawner());
        assertSame(region.system, data.inner.getStarSystem());
        assertSame(region.outer, data.outer);
        assertEquals(outcome, data.outcome);
    }

    private static final class World {
        final Map<String, Object> saved;
        final List<EveryFrameScript> scripts = new ArrayList<>();
        final List<String> reputationRecipients = new ArrayList<>();
        final SectorAPI sector;

        World(Map<String, Object> saved, CampaignFleetAPI player) {
            this.saved = saved;
            var sectorMemory = memory(new HashMap<>());
            var clock = proxy(CampaignClockAPI.class, (method, args) ->
                    method.equals("convertToDays") ? args[0] : null);
            var destination = proxy(SectorEntityToken.class, (method, args) -> null);
            var hyperspace = proxy(LocationAPI.class, (method, args) ->
                    method.equals("createToken") ? destination : null);
            sector = proxy(SectorAPI.class, (method, args) -> switch (method) {
                case "getPlayerFleet" -> player;
                case "getClock" -> clock;
                case "getHyperspace" -> hyperspace;
                case "getPersistentData" -> saved;
                case "getMemoryWithoutUpdate" -> sectorMemory;
                case "addScript" -> { scripts.add((EveryFrameScript) args[0]); yield null; }
                case "adjustPlayerReputation" -> {
                    reputationRecipients.add(args[1] instanceof String faction ? faction : "officer");
                    yield null;
                }
                default -> null;
            });
            var spec = proxy(AbilitySpecAPI.class, (method, args) ->
                    method.equals("getDurationDays") ? 0.25f : null);
            var commodity = proxy(CommoditySpecAPI.class, (method, args) -> switch (method) {
                case "getBasePrice" -> 25f;
                case "getLowerCaseName" -> "cargo";
                default -> null;
            });
            Global.setSettings(proxy(SettingsAPI.class, (method, args) -> switch (method) {
                case "getAbilitySpec" -> spec;
                case "getCommoditySpec" -> commodity;
                case "getColor" -> Color.WHITE;
                default -> null;
            }));
            Global.setSector(sector);
        }
    }

    private static final class Region {
        final List<SectorEntityToken> entities = new ArrayList<>();
        final JumpPointAPI outer = proxy(JumpPointAPI.class, (method, args) -> null);
        final List<SectorEntityToken> gates = new ArrayList<>();
        final StarSystemAPI system;

        Region() {
            var center = proxy(SectorEntityToken.class, (method, args) -> new Vector2f());
            system = proxy(StarSystemAPI.class, (method, args) -> switch (method) {
                case "getCenter" -> center;
                case "getJumpPoints" -> gates;
                case "getAllEntities" -> entities;
                default -> null;
            });
            gates.add(proxy(JumpPointAPI.class, (method, args) -> switch (method) {
                case "getContainingLocation", "getStarSystem" -> system;
                case "getLocation" -> new Vector2f(100f, 0f);
                case "getDestinations" -> List.of(new JumpPointAPI.JumpDestination(outer, "outer"));
                default -> null;
            }));
        }
    }

    private static final class Hold {
        float fuel = 2f;
        float supplies = 2f;
        final MutableValue wallet = new MutableValue(50_000f);
        final CargoAPI cargo = proxy(CargoAPI.class, (method, args) -> switch (method) {
            case "getFuel" -> fuel;
            case "getSupplies" -> supplies;
            case "getCredits" -> wallet;
            case "getMaxFuel", "getMaxCapacity" -> 100f;
            case "addFuel" -> { fuel += ((Number) args[0]).floatValue(); yield null; }
            case "addSupplies" -> { supplies += ((Number) args[0]).floatValue(); yield null; }
            default -> null;
        });

        CampaignFleetAPI playerFleet(StarSystemAPI system) {
            var logistics = proxy(FleetLogisticsAPI.class, (method, args) -> null);
            var roster = proxy(FleetDataAPI.class, (method, args) ->
                    method.equals("getMembersListCopy") ? List.of() : null);
            return proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "isAlive" -> true;
                case "getLocationInHyperspace" -> new Vector2f();
                case "getContainingLocation" -> system;
                case "getLogistics" -> logistics;
                case "getFleetData" -> roster;
                case "getCargo" -> cargo;
                case "getAbilities" -> Map.of();
                default -> null;
            });
        }
    }

    private static final class Responder {
        final MemoryAPI values = memory(new HashMap<>());
        final MemoryAPI contact = new Memory();
        final CampaignFleetAPI fleet;
        final InteractionDialogAPI dialog;

        Responder(String id, StarSystemAPI system) {
            if (id != null) values.set(CoopMirrorTags.NPC_MIRROR_TAG, id);
            var hold = new Hold();
            var faction = proxy(FactionAPI.class, (method, args) -> method.equals("getId") ? "independent" : null);
            var officer = proxy(PersonAPI.class, (method, args) -> switch (method) {
                case "getMemoryWithoutUpdate" -> contact;
                case "getFaction" -> faction;
                default -> null;
            });
            fleet = proxy(CampaignFleetAPI.class, (method, args) -> switch (method) {
                case "getCargo" -> hold.cargo;
                case "getMemoryWithoutUpdate" -> values;
                case "getFaction" -> faction;
                case "getActivePerson" -> officer;
                case "getContainingLocation" -> system;
                default -> null;
            });
            var text = proxy(TextPanelAPI.class, (method, args) -> null);
            dialog = proxy(InteractionDialogAPI.class, (method, args) -> switch (method) {
                case "getInteractionTarget" -> fleet;
                case "getTextPanel" -> text;
                default -> null;
            });
        }

        boolean command(String option) {
            return new DistressResponse().execute("native-distress", dialog,
                    List.of(new Misc.Token(option, Misc.TokenType.LITERAL)), Map.of("entity", values));
        }
    }
}
