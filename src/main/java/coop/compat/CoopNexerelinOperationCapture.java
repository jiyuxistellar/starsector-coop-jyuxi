package coop.compat;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.FactionAPI;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Audited, getter-only host scanner for Nexerelin 0.12.2c InvasionIntel, NexRaidIntel, and other
 * OffensiveFleetIntel subclasses.
 * Event IDs use sector-persisted identity references when a persistent store is available.
 */
public final class CoopNexerelinOperationCapture {
    public static final String AUDITED_NEX_VERSION = "0.12.2c";
    public static final long TERMINAL_RETENTION_MILLIS = 120_000L;
    private static final int MAX_INTEL_SCAN = 4096;
    private static final int MAX_TERMINAL_CACHE = 64;
    private static final String OFFENSIVE_FLEET_CLASS = "exerelin.campaign.intel.fleets.OffensiveFleetIntel";
    private static final String INVASION_CLASS = "exerelin.campaign.intel.invasion.InvasionIntel";
    private static final String RAID_CLASS = "exerelin.campaign.intel.raid.NexRaidIntel";

    private final IdentityHashMap<Object, String> eventIds = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Long> terminalFirstSeen = new IdentityHashMap<>();
    private final LinkedHashMap<String, TerminalRecord> retainedTerminal = new LinkedHashMap<>();
    private long nextEventId;
    private long lastCaptureMillis = -1L;

    private record TerminalRecord(CoopNexerelinOperationSnapshot.Operation operation, long firstSeenMillis) { }

    public synchronized CoopNexerelinOperationSnapshot capture(SectorAPI sector, long authorityTick,
                                                                long nowMillis, ClassLoader requestedLoader) {
        if (sector == null) throw new IllegalArgumentException("sector is unavailable");
        if (authorityTick < 0) throw new IllegalArgumentException("authority tick must be non-negative");
        if (nowMillis < 0) throw new IllegalArgumentException("capture time must be non-negative");
        ClassLoader loader = resolveLoader(requestedLoader);
        Class<?> offensiveFleetClass = loadRequired(OFFENSIVE_FLEET_CLASS, loader);
        Class<?> invasionClass = loadRequired(INVASION_CLASS, loader);
        Class<?> raidClass = loadRequired(RAID_CLASS, loader);
        IntelManagerAPI manager = sector.getIntelManager();
        if (manager == null) throw new IllegalStateException("sector IntelManager is unavailable");
        List<IntelInfoPlugin> allIntel = manager.getIntel();
        if (allIntel == null) throw new IllegalStateException("IntelManager returned a null list");
        if (allIntel.size() > MAX_INTEL_SCAN) throw new IllegalStateException("IntelManager scan exceeds safety cap");

        if (lastCaptureMillis >= 0 && nowMillis < lastCaptureMillis) {
            // Don't keep terminal records alive across a wall-clock correction.
            retainedTerminal.clear();
            terminalFirstSeen.clear();
        }
        lastCaptureMillis = nowMillis;

        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<CoopNexerelinOperationSnapshot.Operation> active = new ArrayList<>();
        for (IntelInfoPlugin intel : allIntel) {
            if (intel == null) continue;
            CoopNexerelinOperationSnapshot.Kind kind = classifyKind(
                    intel.getClass(), invasionClass, raidClass, offensiveFleetClass);
            if (kind == null) continue;
            seen.add(intel);
            String eventId = eventIds.computeIfAbsent(intel, ignored -> CoopNexStableIds.id(sector, intel, "NEXOP", this::nextEventId));
            CoopNexerelinOperationSnapshot.Operation operation = readOperation(intel, kind, eventId);
            if (operation.status() == CoopNexerelinOperationSnapshot.Status.ENDED) {
                long firstSeen = terminalFirstSeen.computeIfAbsent(intel, ignored -> nowMillis);
                if (nowMillis >= firstSeen && nowMillis - firstSeen <= TERMINAL_RETENTION_MILLIS) {
                    retainedTerminal.put(eventId, new TerminalRecord(operation, firstSeen));
                    trimTerminalCache();
                } else {
                    retainedTerminal.remove(eventId);
                }
            } else {
                terminalFirstSeen.remove(intel);
                retainedTerminal.remove(eventId);
                active.add(operation);
            }
        }

        // Drop object references when Intel is removed, while keeping its terminal DTO for a short
        // retry window so a dropped latest-wins snapshot can be repaired by later polls.
        eventIds.keySet().removeIf(intel -> !seen.contains(intel));
        CoopNexStableIds.prune(sector, "NEXOP", seen);
        terminalFirstSeen.keySet().removeIf(intel -> !seen.contains(intel));
        retainedTerminal.entrySet().removeIf(entry -> nowMillis < entry.getValue().firstSeenMillis()
                || nowMillis - entry.getValue().firstSeenMillis() > TERMINAL_RETENTION_MILLIS);

        active.sort(Comparator.comparing(CoopNexerelinOperationSnapshot.Operation::eventId));
        if (active.size() > CoopNexerelinOperationSnapshot.MAX_OPERATIONS) {
            throw new IllegalStateException("active Nexerelin operation count exceeds snapshot cap");
        }
        List<CoopNexerelinOperationSnapshot.Operation> result = new ArrayList<>(active);
        if (result.size() < CoopNexerelinOperationSnapshot.MAX_OPERATIONS) {
            retainedTerminal.values().stream()
                    .sorted(Comparator.comparingLong(TerminalRecord::firstSeenMillis).reversed())
                    .map(TerminalRecord::operation)
                    .filter(operation -> result.stream().noneMatch(current -> current.eventId().equals(operation.eventId())))
                    .limit(CoopNexerelinOperationSnapshot.MAX_OPERATIONS - result.size())
                    .forEach(result::add);
        }
        if (result.size() > CoopNexerelinOperationSnapshot.MAX_OPERATIONS) {
            throw new IllegalStateException("operation snapshot exceeds record cap");
        }
        return new CoopNexerelinOperationSnapshot(authorityTick, result);
    }

    public synchronized void reset() {
        eventIds.clear();
        terminalFirstSeen.clear();
        retainedTerminal.clear();
        nextEventId = 0L;
        lastCaptureMillis = -1L;
    }

    private String nextEventId() {
        nextEventId = Math.incrementExact(nextEventId);
        return "NEXOP-" + String.format(java.util.Locale.ROOT, "%016X", nextEventId);
    }

    private void trimTerminalCache() {
        while (retainedTerminal.size() > MAX_TERMINAL_CACHE) {
            String oldest = retainedTerminal.entrySet().stream()
                    .min(Comparator.comparingLong(entry -> entry.getValue().firstSeenMillis()))
                    .map(Map.Entry::getKey).orElse(null);
            if (oldest == null) break;
            retainedTerminal.remove(oldest);
        }
    }

    private static CoopNexerelinOperationSnapshot.Operation readOperation(
            IntelInfoPlugin intel, CoopNexerelinOperationSnapshot.Kind kind, String eventId) {
        try {
            Object typeValue = invoke(intel, "getType");
            Object nameValue = invoke(intel, "getName");
            Object factionValue = invoke(intel, "getFaction");
            Object targetFactionValue = invoke(intel, "getTargetFaction");
            Object sourceMarketValue = invoke(intel, "getMarketFrom");
            Object targetMarketValue = invoke(intel, "getTarget");
            Object outcomeValue = invoke(intel, "getOutcome");
            Object endedValue = invoke(intel, "isEnded");
            Object endingValue = invoke(intel, "isEnding");
            Object currentStageValue = invoke(intel, "getCurrentStage");
            Object etaValue = invoke(intel, "getETA");
            Object raidStrengthValue = invoke(intel, "getRaidFP");

            String type = requiredString(typeValue, "getType");
            String name = nameValue instanceof String string && !string.isBlank() ? string : type;
            String factionId = factionId(factionValue);
            String targetFactionId = factionId(targetFactionValue);
            MarketFields source = marketFields(sourceMarketValue);
            MarketFields target = marketFields(targetMarketValue);
            String outcome = outcomeValue == null ? "" : outcomeName(outcomeValue);
            CoopNexerelinOperationSnapshot.Status status;
            if (Boolean.TRUE.equals(endedValue)) status = CoopNexerelinOperationSnapshot.Status.ENDED;
            else if (Boolean.TRUE.equals(endingValue)) status = CoopNexerelinOperationSnapshot.Status.ENDING;
            else status = CoopNexerelinOperationSnapshot.Status.ACTIVE;
            int stage = numberAsInt(currentStageValue, "getCurrentStage");
            Float eta = nonNegativeFinite(etaValue, "getETA");
            Float raidStrength = nonNegativeFinite(raidStrengthValue, "getRaidFP");
            return new CoopNexerelinOperationSnapshot.Operation(eventId, kind, type, name, factionId,
                    targetFactionId, source.id(), source.name(), target.id(), target.name(), status,
                    outcome, stage, eta, raidStrength);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            throw new IllegalStateException("Could not read audited Nexerelin operation Intel getters", ex);
        }
    }

    /** Specific Intel types win over their OffensiveFleetIntel base class. Package-private for API tests. */
    static CoopNexerelinOperationSnapshot.Kind classifyKind(Class<?> intelClass, Class<?> invasionClass,
                                                              Class<?> raidClass, Class<?> offensiveFleetClass) {
        if (intelClass == null) return null;
        if (invasionClass != null && invasionClass.isAssignableFrom(intelClass)) {
            return CoopNexerelinOperationSnapshot.Kind.INVASION;
        }
        if (raidClass != null && raidClass.isAssignableFrom(intelClass)) {
            return CoopNexerelinOperationSnapshot.Kind.RAID;
        }
        if (offensiveFleetClass != null && offensiveFleetClass.isAssignableFrom(intelClass)) {
            return CoopNexerelinOperationSnapshot.Kind.OFFENSIVE_FLEET;
        }
        return null;
    }

    private record MarketFields(String id, String name) { }

    private static MarketFields marketFields(Object value) throws ReflectiveOperationException {
        if (value == null) return new MarketFields("", "");
        Object id = invoke(value, "getId");
        Object name = invoke(value, "getName");
        return new MarketFields(optionalString(id, "market.getId"), optionalString(name, "market.getName"));
    }

    private static String factionId(Object value) throws ReflectiveOperationException {
        if (value == null) return "";
        return optionalString(invoke(value, "getId"), "faction.getId");
    }

    private static String outcomeName(Object value) {
        if (value instanceof Enum<?> enumValue) return enumValue.name();
        throw new IllegalStateException("Nexerelin getOutcome returned a non-enum value");
    }

    private static int numberAsInt(Object value, String method) {
        if (!(value instanceof Number number)) throw new IllegalStateException(method + " returned a non-number");
        int result = number.intValue();
        if (number.doubleValue() != result || result < -1) throw new IllegalStateException(method + " returned an invalid stage");
        return result;
    }

    private static Float nonNegativeFinite(Object value, String method) {
        if (value == null) return null;
        if (!(value instanceof Number number)) throw new IllegalStateException(method + " returned a non-number");
        float result = number.floatValue();
        // Nex/vanilla often use a negative ETA sentinel when it is not meaningful. Keep it unknown.
        if (Float.isFinite(result) && result >= 0f) return result;
        if (!Float.isFinite(result)) throw new IllegalStateException(method + " returned a non-finite number");
        return null;
    }

    private static String requiredString(Object value, String method) {
        if (!(value instanceof String text) || text.isBlank()) throw new IllegalStateException(method + " returned a blank value");
        return text;
    }

    private static String optionalString(Object value, String method) {
        if (value == null) return "";
        if (!(value instanceof String text)) throw new IllegalStateException(method + " returned a non-string");
        return text;
    }

    private static Object invoke(Object target, String methodName) throws ReflectiveOperationException {
        return CoopNexPublicAccess.invoke(target,methodName);
    }

    private static Class<?> loadRequired(String name, ClassLoader loader) {
        try {
            return Class.forName(name, false, loader);
        } catch (ClassNotFoundException | LinkageError | SecurityException ex) {
            throw new IllegalStateException("Audited Nexerelin class is unavailable: " + name, ex);
        }
    }

    private static ClassLoader resolveLoader(ClassLoader requested) {
        if (requested != null) return requested;
        ClassLoader context = coop.compat.CoopNexerelinCompat.scriptClassLoader();
        return context != null ? context : CoopNexerelinOperationCapture.class.getClassLoader();
    }
}
