package coop.fleet;

import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.fleet.RepairTrackerAPI.CREvent;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.campaign.fleet.FleetMemberStatus;
import com.fs.starfarer.campaign.fleet.FleetMemberStatus.ShipStatus;
import com.fs.starfarer.campaign.fleet.RepairTracker;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Maps the RC8 stock campaign hull state to a bounded condition. Variant and officer custody live elsewhere. */
public final class CoopNativeHullCondition {
    private CoopNativeHullCondition() {}

    public static CoopHullCondition capture(FleetMemberAPI api) {
        FleetMember member = nativeShip(api);
        Topology topology = topology(member);
        Fields fields = requiredFields();
        var sections = new ArrayList<CoopHullCondition.Section>(topology.status.getStatusLength());
        for (int index = 0; index < topology.status.getStatusLength(); index++) {
            Module module = topology.modules.get(index);
            sections.add(captureSection(fields, topology.status.getStatus(index), module));
        }
        var crew = member.getCrewComposition();
        var nativeRandom = topology.status.getRandom();
        require(nativeRandom == null || nativeRandom instanceof CoopHullDamageRandom,
                "native hull has an untracked damage random generator");
        var random = nativeRandom == null ? null : ((CoopHullDamageRandom) nativeRandom).snapshot();
        var result = new CoopHullCondition(member.getId(), member.getHullSpec().getHullId(),
                member.getHullSpec().getBaseHullId(), crew.getCrew(), crew.getMarines(),
                captureReadiness(fields, member.getRepairTracker()), random, sections);
        result.encode(); // Validate size before the transaction can release the original hull.
        return result;
    }

    /** Call only on an unpublished candidate with the identity and variant already assigned. Discard on any failure. */
    public static void install(FleetMemberAPI api, CoopHullCondition condition) {
        Objects.requireNonNull(condition, "condition").encode();
        FleetMember member = nativeShip(api);
        require(member.getFleetData() == null, "native condition receiver already belongs to a fleet");
        Topology topology = topology(member);
        require(condition.memberId().equals(member.getId())
                && condition.hullId().equals(member.getHullSpec().getHullId())
                && condition.baseHullId().equals(member.getHullSpec().getBaseHullId())
                && topology.modules.size() == condition.sections().size(), "native condition receiver identity");
        for (int index = 0; index < topology.modules.size(); index++) {
            var module = topology.modules.get(index);
            var section = condition.sections().get(index);
            require(Objects.equals(section.expectedSlot(), module.slot)
                    && Objects.equals(section.moduleHullId(), module.hullId), "native condition receiver module");
            Objects.requireNonNull(topology.status.getStatus(index), "native hull section");
        }
        Fields fields = requiredFields();
        var crew = member.getCrewComposition();
        var repair = member.getRepairTracker();
        crew.setCrew(condition.crew());
        crew.setMarines(condition.marines());
        topology.status.setRandom(condition.damageRandom() == null ? null : CoopHullDamageRandom.restore(condition.damageRandom()));
        installReadiness(fields, repair, condition.readiness());
        for (int index = 0; index < topology.modules.size(); index++) {
            installSection(fields, topology.status.getStatus(index), condition.sections().get(index));
        }
        member.setStatUpdateNeeded(true);
        if (!matches(api, condition)) throw new IllegalStateException("native hull condition failed readback");
    }

    public static boolean matches(FleetMemberAPI member, CoopHullCondition condition) {
        try {
            return condition != null && condition.encode().equals(capture(member).encode());
        } catch (IllegalArgumentException | IllegalStateException e) {
            return false;
        }
    }

    private static FleetMember nativeShip(FleetMemberAPI member) {
        require(member != null && member.getClass() == FleetMember.class && member.getType() == FleetMemberType.SHIP,
                "native condition requires a stock fleet ship");
        return (FleetMember) member;
    }

    private record Module(String slot, String hullId) {}

    private record Topology(FleetMemberStatus status, List<Module> modules) {}

    private static Topology topology(FleetMember member) {
        FleetMemberStatus status = member.getStatus();
        var variant = member.getVariant();
        var slots = variant.getModuleSlots();
        require(slots.size() < CoopHullCondition.MAX_SECTIONS && status.getStatusLength() == slots.size() + 1,
                "native hull status topology");
        var modules = new ArrayList<Module>(status.getStatusLength());
        modules.add(new Module(null, null));
        for (String slot : slots) {
            var module = variant.getModuleVariant(slot);
            require(module != null, "native hull module variant missing");
            modules.add(new Module(slot, module.getHullSpec().getHullId()));
        }
        return new Topology(status, modules);
    }

    private static CoopHullCondition.Section captureSection(Fields fields, ShipStatus status, Module module) {
        int width = (int) fields.width.get(status);
        int height = (int) fields.height.get(status);
        var rows = (float[][]) fields.armor.get(status);
        return new CoopHullCondition.Section(module.slot, module.hullId, status.getModuleSlotId(),
                status.getHullFraction(), status.getHullDamageTaken(), status.getArmorDamageTaken(),
                (Boolean) fields.detached.get(status), (Boolean) fields.permanent.get(status),
                (Boolean) fields.inactive.get(status), width, height, flatten(rows, width, height),
                readAmmo(fields, status));
    }

    @SuppressWarnings("unchecked") // The checked RC8 field is declared Map<String, Integer>.
    private static Map<String, Integer> readAmmo(Fields fields, ShipStatus status) {
        return (Map<String, Integer>) fields.ammo.get(status);
    }

    private static List<Float> flatten(float[][] armor, int width, int height) {
        int count = CoopHullCondition.cellCount(width, height);
        if (armor == null) return null;
        require(armor.length == width, "native armor width mismatch");
        var cells = new ArrayList<Float>(count);
        for (float[] row : armor) {
            require(row != null && row.length == height, "native armor height mismatch");
            for (float cell : row) cells.add(cell);
        }
        return cells;
    }

    private static float[][] grid(CoopHullCondition.Section section) {
        if (section.armor() == null) return null;
        var rows = new float[section.width()][section.height()];
        for (int x = 0; x < rows.length; x++) {
            for (int y = 0; y < rows[x].length; y++) {
                rows[x][y] = section.armor().get(x * section.height() + y);
            }
        }
        return rows;
    }

    private static void installSection(Fields fields, ShipStatus status, CoopHullCondition.Section section) {
        fields.moduleSlot.set(status, section.nativeSlot());
        fields.hull.set(status, section.hullFraction());
        fields.hullDamage.set(status, section.hullDamage());
        fields.armorDamage.set(status, section.armorDamage());
        fields.detached.set(status, section.detached());
        fields.permanent.set(status, section.permanentlyDetached());
        fields.inactive.set(status, section.inactive());
        fields.width.set(status, section.width());
        fields.height.set(status, section.height());
        fields.armor.set(status, grid(section));
        fields.ammo.set(status, section.ammo() == null ? null : new LinkedHashMap<>(section.ammo()));
    }

    private static CoopHullCondition.Readiness captureReadiness(Fields fields, RepairTracker repair) {
        return new CoopHullCondition.Readiness(repair.getBaseCR(), repair.getCRPriorToMothballing(),
                repair.getCROverride(), repair.getRecoveryRate(), repair.getDecreaseRate(), repair.isSuspendRepairs(),
                repair.isMothballed(), repair.isCrashMothballed(), repair.isLosingCR(),
                captureEvents(fields.supplyLoss, repair), captureEvents(fields.recent, repair));
    }

    @SuppressWarnings("unchecked") // The two checked stock fields are declared List<CREvent>.
    private static List<CoopHullCondition.CrEvent> captureEvents(VarHandle field, RepairTracker repair) {
        var events = (List<CREvent>) field.get(repair);
        if (events == null) return null;
        return events.stream().map(event -> new CoopHullCondition.CrEvent(
                event.crAmount, event.elapsed, event.text, event.id)).toList();
    }

    private static List<CREvent> stockEvents(List<CoopHullCondition.CrEvent> events) {
        if (events == null) return null;
        var result = new ArrayList<CREvent>(events.size());
        for (var event : events) {
            var stock = new CREvent(event.amount(), event.text());
            stock.elapsed = event.elapsed();
            stock.id = event.id();
            result.add(stock);
        }
        return result;
    }

    private static void installReadiness(Fields fields, RepairTracker repair, CoopHullCondition.Readiness state) {
        repair.setCR(state.baseCR());
        repair.setCRPriorToMothballing(state.priorMothballCR());
        repair.setCROverride(state.overrideCR());
        repair.setSuspendRepairs(state.suspended());
        repair.setCrashMothballed(state.crashMothballed());
        fields.mothballed.set(repair, state.mothballed());
        fields.losing.set(repair, state.losingCR());
        fields.recoveryRate.set(repair, state.recoveryRate());
        fields.decreaseRate.set(repair, state.decreaseRate());
        fields.supplyLoss.set(repair, stockEvents(state.supplyLoss()));
        fields.recent.set(repair, stockEvents(state.recent()));
    }

    private static Fields requiredFields() {
        if (Rc8.fields == null) throw new IllegalStateException("unsupported stock hull condition fields");
        return Rc8.fields;
    }

    private static final class Rc8 {
        private static final Fields fields = Fields.discover();
    }

    private record Fields(VarHandle moduleSlot, VarHandle hull, VarHandle hullDamage, VarHandle armorDamage,
                          VarHandle detached, VarHandle permanent, VarHandle inactive, VarHandle width,
                          VarHandle height, VarHandle armor, VarHandle ammo, VarHandle mothballed,
                          VarHandle losing, VarHandle recoveryRate, VarHandle decreaseRate, VarHandle supplyLoss,
                          VarHandle recent) {
        static Fields discover() {
            try {
                var status = MethodHandles.privateLookupIn(ShipStatus.class, MethodHandles.lookup());
                var repair = MethodHandles.privateLookupIn(RepairTracker.class, MethodHandles.lookup());
                return new Fields(status.findVarHandle(ShipStatus.class, "moduleSlotId", String.class),
                        status.findVarHandle(ShipStatus.class, "hullFraction", float.class),
                        status.findVarHandle(ShipStatus.class, "hullDamageTaken", float.class),
                        status.findVarHandle(ShipStatus.class, "armorDamageTaken", float.class),
                        status.findVarHandle(ShipStatus.class, "detached", Boolean.class),
                        status.findVarHandle(ShipStatus.class, "permaDetached", Boolean.class),
                        status.findVarHandle(ShipStatus.class, "inactive", Boolean.class),
                        status.findVarHandle(ShipStatus.class, "gridWidth", int.class),
                        status.findVarHandle(ShipStatus.class, "gridHeight", int.class),
                        status.findVarHandle(ShipStatus.class, "armorCellFractions", float[][].class),
                        status.findVarHandle(ShipStatus.class, "ammoState", Map.class),
                        repair.findVarHandle(RepairTracker.class, "mothballed", boolean.class),
                        repair.findVarHandle(RepairTracker.class, "losingCR", boolean.class),
                        repair.findVarHandle(RepairTracker.class, "recoveryRate", float.class),
                        repair.findVarHandle(RepairTracker.class, "decreaseRate", float.class),
                        repair.findVarHandle(RepairTracker.class, "noSuppliesCRLoss", List.class),
                        repair.findVarHandle(RepairTracker.class, "recentEvents", List.class));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
                return null;
            }
        }
    }

    private static void require(boolean condition, String problem) {
        if (!condition) throw new IllegalArgumentException(problem);
    }
}
