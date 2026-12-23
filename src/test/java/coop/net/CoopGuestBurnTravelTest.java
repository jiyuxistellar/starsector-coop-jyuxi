package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.BuffManagerAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.AbilityPlugin;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.combat.StatBonus;
import com.fs.starfarer.api.fleet.FleetLogisticsAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.impl.campaign.abilities.EmergencyBurnAbility;
import com.fs.starfarer.api.impl.campaign.abilities.SustainedBurnAbility;
import com.fs.starfarer.api.impl.campaign.ids.Abilities;
import com.fs.starfarer.api.impl.campaign.ids.Stats;
import com.fs.starfarer.api.loading.AbilitySpecAPI;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopAbilityArbiter;
import coop.campaign.CoopAbilityEffectApplier;
import coop.fleet.CoopFleetSnapshot;
import coop.fleet.CoopFleetSnapshotFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CoopGuestBurnTravelTest {
    private static final float BASE_BURN = 8f;
    private static final float SECONDS_PER_DAY = 10f;
    private SettingsAPI oldSettings;
    private SectorAPI oldSector;

    @BeforeEach void setup() {
        oldSettings = Global.getSettings();
        oldSector = Global.getSector();
        var sustained = spec(false);
        var emergency = spec(true);
        Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
            case "getAbilitySpec" -> Abilities.SUSTAINED_BURN.equals(args[0]) ? sustained : emergency;
            case "getSpeedPerBurnLevel" -> 20f;
            case "getBaseTravelSpeed" -> 0f;
            default -> null;
        }));
    }

    @AfterEach void restore() {
        Global.setSector(oldSector);
        Global.setSettings(oldSettings);
    }

    @Test void bothNativeBurnsChangeOnlyTheActivatingFleetAndTransmitItsOwnMotion() {
        var first = new Pilot("A", "Corvus");
        var second = new Pilot("B", "Magec");
        assertEquals(160f, first.speed());
        assertEquals(first.speed(), second.speed());
        first.press(first.sustained);
        second.press(second.sustained);
        assertEquals(0f, first.velocity.length());
        assertEquals(0f, second.velocity.length());
        first.advance(0.6f);
        second.advance(0.6f);
        first.travel(2f);
        second.travel(2f);
        assertEquals(320f, first.speed());
        assertEquals(320f, second.speed());
        assertEquals(640f, first.location.x);
        assertEquals(640f, second.location.x);
        assertEquals(50f, first.fuel);
        assertEquals(50f, second.fuel);
        assertEquals(.75f, first.cr);
        assertEquals(.75f, second.cr);
        assertEquals(100f, first.snapshot().sensors().detectedRangePercent());
        assertEquals(100f, second.snapshot().sensors().detectedRangePercent());

        // The native fleet-scene interruption stops only the intercepted fleet’s current travel mode.
        first.use();
        first.sustained.fleetJoinedBattle(proxy(BattleAPI.class, (name, args) -> null));
        first.advance(.6f);
        assertFalse(first.sustained.isActive());
        assertTrue(second.sustained.isActive());
        first.press(first.emergency);
        first.advance(2.6f);
        first.travel(1f);
        second.travel(1f);
        assertEquals(43f, first.fuel);
        assertEquals(1, first.fuelCharges);
        assertEquals(.725f, first.cr, .00001f);
        assertEquals(1, first.crCharges);
        assertEquals(4f, first.acceleration.getModifiedValue(), .0001f);
        assertEquals(.5f, first.snapshot().sensors().sensorRangeMult(), .0001f);
        assertEquals(50f, first.snapshot().sensors().detectedRangePercent(), .0001f);
        assertEquals(50f, second.fuel);
        assertEquals(.75f, second.cr);
        assertEquals(0, second.crCharges);
        assertEquals(.2f, second.acceleration.getModifiedValue(), .0001f);
        assertEquals(1f, second.snapshot().sensors().sensorRangeMult());
        assertEquals(100f, second.snapshot().sensors().detectedRangePercent());

        var a = first.snapshot();
        var b = second.snapshot();
        assertEquals("A", a.playerId());
        assertEquals("B", b.playerId());
        assertEquals("Corvus", a.locationId());
        assertEquals("Magec", b.locationId());
        assertEquals(960f, a.x());
        assertEquals(960f, b.x());
        assertEquals(320f, a.velocityX());
        assertEquals(320f, b.velocityX());
        for (var sample : List.of(a, b)) {
            var observed = CoopFleetSnapshot.Tick.decode(CoopFleetSnapshot.Tick.of(sample).encode());
            assertEquals(sample.locationId(), observed.locationId());
            assertEquals(sample.x(), observed.x());
            assertEquals(sample.velocityX(), observed.velocityX());
            assertEquals(sample.sensors(), observed.sensors());
        }

        // The duration ability interrupts sustained burn and charges only this fleet’s original cargo.
        second.press(second.emergency);
        second.advance(2.6f);
        assertTrue(second.emergency.isActiveOrInProgress());
        assertEquals(1f, second.emergency.getLevel());
        assertFalse(second.sustained.isActive());
        assertEquals(first.fuel, second.fuel);
        assertEquals(first.cr, second.cr, .00001f);
        first.advance(10f);
        assertFalse(first.emergency.isActiveOrInProgress());
        assertEquals(160f, first.speed());
        assertEquals(43f, first.fuel);
        assertEquals(1, first.fuelCharges);
        for (String id : List.of(Abilities.SUSTAINED_BURN, Abilities.EMERGENCY_BURN)) {
            assertTrue(CoopAbilityArbiter.isLocal(id));
            assertEquals(CoopAbilityEffectApplier.Decision.SKIP_UNHANDLED, CoopAbilityEffectApplier.decide(id, true));
        }
    }

    @Test void insufficientLocalFuelNeverStartsOrChargesTheEmergencyBurn() {
        var player = new Pilot("A", "Corvus");
        player.fuel = 6f;
        player.press(player.emergency);
        player.advance(3f);
        assertFalse(player.emergency.isActiveOrInProgress());
        assertEquals(6f, player.fuel);
        assertEquals(.75f, player.cr);
        assertEquals(0, player.fuelCharges);
        assertEquals(0, player.crCharges);
        assertEquals(160f, player.speed());
    }

    private static AbilitySpecAPI spec(boolean emergency) {
        return proxy(AbilitySpecAPI.class, (name, args) -> switch (name) {
            case "getActivationDays", "getDeactivationDays" -> emergency ? .25f : .05f;
            case "getDurationDays" -> emergency ? .7f : 0f;
            case "getDeactivationCooldown" -> emergency ? 1f : 0f;
            case "getTags" -> emergency ? Set.of("burn", "stealth", "sensors") : Set.of("burn", "stealth");
            case "isPositiveTag", "hasTag" -> "burn".equals(args[0]);
            case "isNegativeTag" -> "stealth".equals(args[0]) || emergency && "sensors".equals(args[0]);
            default -> null;
        });
    }

    private static final class Pilot {
        final String id;
        final StatBonus burn = new StatBonus(), detectability = new StatBonus(), sensors = new StatBonus();
        final MutableStat acceleration = new MutableStat(1f);
        final SustainedBurnAbility sustained = new SustainedBurnAbility();
        final EmergencyBurnAbility emergency = new EmergencyBurnAbility();
        final Vector2f location = new Vector2f(), velocity = new Vector2f(160f, 0);
        final SectorAPI sector;
        final CampaignFleetAPI fleet;
        float fuel = 50f, cr = .75f;
        int fuelCharges, crCharges;

        Pilot(String id, String system) {
            this.id = id;
            var fleetMemory = memory(new HashMap<>());
            var world = proxy(LocationAPI.class, (name, args) -> name.equals("getId") ? system : null);
            var clock = proxy(CampaignClockAPI.class, (name, args) -> switch (name) {
                case "getSecondsPerDay" -> SECONDS_PER_DAY;
                case "convertToDays" -> (Float) args[0] / SECONDS_PER_DAY;
                default -> null;
            });
            var cargo = proxy(CargoAPI.class, (name, args) -> switch (name) {
                case "getFuel" -> fuel;
                case "removeFuel" -> { fuel -= (Float) args[0]; fuelCharges++; yield null; }
                default -> null;
            });
            var logistics = proxy(FleetLogisticsAPI.class, (name, args) -> name.equals("getFuelCostPerLightYear") ? 7f : null);
            var dynamic = proxy(DynamicStatsAPI.class, (name, args) -> name.equals("getValue") && Stats.EMERGENCY_BURN_CR_MULT.equals(args[0]) ? 1f : null);
            var stats = proxy(MutableFleetStatsAPI.class, (name, args) -> switch (name) {
                case "getFleetwideMaxBurnMod" -> burn;
                case "getDetectedRangeMod" -> detectability;
                case "getSensorRangeMod" -> sensors;
                case "getAccelerationMult" -> acceleration;
                case "getDynamic" -> dynamic;
                default -> null;
            });
            var maintenance = proxy(RepairTrackerAPI.class, (name, args) -> switch (name) {
                case "getCR", "getBaseCR" -> cr;
                case "applyCREvent" -> { cr += (Float) args[0]; crCharges++; yield null; }
                default -> null;
            });
            var buffs = proxy(BuffManagerAPI.class, (name, args) -> null);
            var member = proxy(FleetMemberAPI.class, (name, args) -> switch (name) {
                case "getId", "getShipName" -> id + "-ship";
                case "getRepairTracker" -> maintenance;
                case "getBuffManager" -> buffs;
                case "getDeployCost" -> .10f;
                default -> null;
            });
            var data = proxy(FleetDataAPI.class, (name, args) -> name.equals("getMembersListCopy") ? List.of(member) : null);
            Map<String, AbilityPlugin> abilities = Map.of(Abilities.SUSTAINED_BURN, sustained, Abilities.EMERGENCY_BURN, emergency);
            fleet = proxy(CampaignFleetAPI.class, (name, args) -> switch (name) {
                case "getId" -> id;
                case "isAlive", "isPlayerFleet", "isTransponderOn" -> true;
                case "getMemory", "getMemoryWithoutUpdate" -> fleetMemory;
                case "getContainingLocation" -> world;
                case "getLocation" -> location;
                case "getVelocity" -> velocity;
                case "setVelocity" -> { velocity.set((Float) args[0], (Float) args[1]); yield null; }
                case "getLogistics" -> logistics;
                case "getCargo" -> cargo;
                case "getFleetData" -> data;
                case "getStats" -> stats;
                case "getAbilities" -> abilities;
                case "getAbility" -> abilities.get(args[0]);
                case "getDetectedRangeMod" -> detectability;
                case "getSensorProfile" -> 400f;
                case "getSensorStrength" -> 300f;
                case "getViews" -> List.of();
                default -> null;
            });
            sector = proxy(SectorAPI.class, (name, args) -> switch (name) {
                case "getPlayerFleet" -> fleet;
                case "getClock" -> clock;
                case "getCurrentLocation" -> world;
                default -> null;
            });
            use();
            sustained.init(Abilities.SUSTAINED_BURN, fleet);
            emergency.init(Abilities.EMERGENCY_BURN, fleet);
        }

        void use() { Global.setSector(sector); }
        void press(AbilityPlugin ability) { use(); ability.pressButton(); }
        void advance(float seconds) { use(); sustained.advance(seconds); emergency.advance(seconds); }
        float speed() { use(); return Misc.getSpeedForBurnLevel(burn.computeEffective(BASE_BURN)); }
        void travel(float seconds) {
            velocity.set(speed(), 0);
            location.x += velocity.x * seconds;
            advance(.01f);
        }
        CoopFleetSnapshot snapshot() {
            use();
            var captured = CoopFleetSnapshotFactory.captureLocalPlayer(sector, id, id);
            return CoopFleetSnapshot.decodeFull(captured.encodeFull());
        }
    }
}
