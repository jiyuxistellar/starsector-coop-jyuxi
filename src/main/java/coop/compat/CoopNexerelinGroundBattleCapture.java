package coop.compat;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Getter-only host scanner for Nexerelin 0.12.2c GroundBattleIntel. */
public final class CoopNexerelinGroundBattleCapture {
    public static final String AUDITED_NEX_VERSION = "0.12.2c";
    public static final long TERMINAL_RETENTION_MILLIS = 120_000L;
    private static final int MAX_INTEL_SCAN = 4096;
    private static final int MAX_TERMINAL_CACHE = 32;
    private static final String GROUND_BATTLE_CLASS = "exerelin.campaign.intel.groundbattle.GroundBattleIntel";

    private final IdentityHashMap<Object, String> eventIds = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Long> terminalFirstSeen = new IdentityHashMap<>();
    private final LinkedHashMap<String, TerminalRecord> retainedTerminal = new LinkedHashMap<>();
    private long nextEventId;
    private long lastCaptureMillis = -1L;

    private record TerminalRecord(CoopNexerelinGroundBattleSnapshot.Battle battle, long firstSeenMillis) { }

    public synchronized CoopNexerelinGroundBattleSnapshot capture(SectorAPI sector, long authorityTick,
                                                                   long nowMillis, ClassLoader requestedLoader) {
        if (sector == null) throw new IllegalArgumentException("sector is unavailable");
        if (authorityTick < 0) throw new IllegalArgumentException("authority tick must be non-negative");
        if (nowMillis < 0) throw new IllegalArgumentException("capture time must be non-negative");
        ClassLoader loader = resolveLoader(requestedLoader);
        Class<?> groundBattleClass = loadRequired(GROUND_BATTLE_CLASS, loader);
        if (!readSurfaceReady(groundBattleClass, loader)) {
            throw new IllegalStateException("audited Nexerelin GroundBattleIntel getter surface is incomplete");
        }
        IntelManagerAPI manager = sector.getIntelManager();
        if (manager == null) throw new IllegalStateException("sector IntelManager is unavailable");
        List<IntelInfoPlugin> allIntel = manager.getIntel();
        if (allIntel == null) throw new IllegalStateException("IntelManager returned a null list");
        if (allIntel.size() > MAX_INTEL_SCAN) throw new IllegalStateException("IntelManager scan exceeds safety cap");

        if (lastCaptureMillis >= 0 && nowMillis < lastCaptureMillis) {
            retainedTerminal.clear();
            terminalFirstSeen.clear();
        }
        lastCaptureMillis = nowMillis;
        Set<Object> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        List<CoopNexerelinGroundBattleSnapshot.Battle> visible = new ArrayList<>();
        for (IntelInfoPlugin intel : allIntel) {
            if (intel == null || !isGroundBattleIntelClass(intel.getClass(), groundBattleClass)) continue;
            seen.add(intel);
            String eventId = eventIds.computeIfAbsent(intel, ignored -> CoopNexStableIds.id(sector, intel, "NEXGB", this::nextEventId));
            CoopNexerelinGroundBattleSnapshot.Battle battle = readBattle(intel, eventId);
            if (battle.status() == CoopNexerelinGroundBattleSnapshot.Status.ENDED) {
                long firstSeen = terminalFirstSeen.computeIfAbsent(intel, ignored -> nowMillis);
                if (nowMillis >= firstSeen && nowMillis - firstSeen <= TERMINAL_RETENTION_MILLIS) {
                    retainedTerminal.put(eventId, new TerminalRecord(battle, firstSeen));
                    trimTerminalCache();
                } else {
                    retainedTerminal.remove(eventId);
                }
            } else {
                terminalFirstSeen.remove(intel);
                retainedTerminal.remove(eventId);
                visible.add(battle);
            }
        }

        // Keep only DTOs after an ended Intel leaves the manager: never hold old Nex campaign object refs.
        eventIds.keySet().removeIf(intel -> !seen.contains(intel));
        CoopNexStableIds.prune(sector, "NEXGB", seen);
        terminalFirstSeen.keySet().removeIf(intel -> !seen.contains(intel));
        retainedTerminal.entrySet().removeIf(entry -> nowMillis < entry.getValue().firstSeenMillis()
                || nowMillis - entry.getValue().firstSeenMillis() > TERMINAL_RETENTION_MILLIS);

        visible.sort(Comparator.comparing(CoopNexerelinGroundBattleSnapshot.Battle::eventId));
        if (visible.size() > CoopNexerelinGroundBattleSnapshot.MAX_BATTLES) {
            throw new IllegalStateException("active ground battle count exceeds snapshot cap");
        }
        List<CoopNexerelinGroundBattleSnapshot.Battle> result = new ArrayList<>(visible);
        if (result.size() < CoopNexerelinGroundBattleSnapshot.MAX_BATTLES) {
            retainedTerminal.values().stream()
                    .sorted(Comparator.comparingLong(TerminalRecord::firstSeenMillis).reversed())
                    .map(TerminalRecord::battle)
                    .filter(battle -> result.stream().noneMatch(current -> current.eventId().equals(battle.eventId())))
                    .limit(CoopNexerelinGroundBattleSnapshot.MAX_BATTLES - result.size())
                    .forEach(result::add);
        }
        return new CoopNexerelinGroundBattleSnapshot(authorityTick, result);
    }

    public synchronized void reset() {
        eventIds.clear();
        terminalFirstSeen.clear();
        retainedTerminal.clear();
        nextEventId = 0L;
        lastCaptureMillis = -1L;
    }

    static boolean isGroundBattleIntelClass(Class<?> intelClass, Class<?> groundBattleClass) {
        return intelClass != null && groundBattleClass != null && groundBattleClass.isAssignableFrom(intelClass);
    }

    static boolean readSurfaceReady(Class<?> groundBattleClass, ClassLoader loader) {
        if (groundBattleClass == null) return false;
        Class<?> sideClass = loadOptional("exerelin.campaign.intel.groundbattle.GroundBattleSide", loader);
        Class<?> unitClass = loadOptional("exerelin.campaign.intel.groundbattle.GroundUnit", loader);
        return hasPublicMethod(groundBattleClass, "getMarket")
                && hasPublicMethod(groundBattleClass, "getOutcome")
                && hasPublicMethod(groundBattleClass, "getTurnNum")
                && hasPublicMethod(groundBattleClass, "getSide", boolean.class)
                && hasPublicMethod(groundBattleClass, "isResolving")
                && hasPublicMethod(groundBattleClass, "isEnded")
                && hasPublicMethod(groundBattleClass, "isEnding")
                && hasPublicMethod(sideClass, "getFaction")
                && hasPublicMethod(sideClass, "getUnits")
                && hasPublicMethod(sideClass, "getStrength")
                && hasPublicMethod(unitClass, "isDeployed");
    }

    private String nextEventId() {
        nextEventId = Math.incrementExact(nextEventId);
        return "NEXGB-" + String.format(java.util.Locale.ROOT, "%016X", nextEventId);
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

    private static CoopNexerelinGroundBattleSnapshot.Battle readBattle(Object intel, String eventId) {
        try {
            Object marketValue = invoke(intel, "getMarket");
            String marketId = optionalString(invokeIfPresent(marketValue, "getId"), "market.getId");
            String marketName = optionalString(invokeIfPresent(marketValue, "getName"), "market.getName");
            SideFields attacker = sideFields(invoke(intel, "getSide", boolean.class, true));
            SideFields defender = sideFields(invoke(intel, "getSide", boolean.class, false));
            Object endedValue = invoke(intel, "isEnded");
            Object endingValue = invoke(intel, "isEnding");
            Object resolvingValue = invoke(intel, "isResolving");
            Object turnValue = invoke(intel, "getTurnNum");
            Object outcomeValue = invoke(intel, "getOutcome");
            CoopNexerelinGroundBattleSnapshot.Status status;
            if (Boolean.TRUE.equals(endedValue)) status = CoopNexerelinGroundBattleSnapshot.Status.ENDED;
            else if (Boolean.TRUE.equals(endingValue)) status = CoopNexerelinGroundBattleSnapshot.Status.ENDING;
            else status = CoopNexerelinGroundBattleSnapshot.Status.ACTIVE;
            if (!(resolvingValue instanceof Boolean resolving)) throw new IllegalStateException("isResolving returned non-boolean");
            int turn = exactNonNegativeInt(turnValue, "getTurnNum");
            String outcome = outcomeValue == null ? "" : outcomeName(outcomeValue);
            return new CoopNexerelinGroundBattleSnapshot.Battle(eventId, marketId, marketName,
                    attacker.factionId(), attacker.factionName(), defender.factionId(), defender.factionName(),
                    status, outcome, turn, resolving, attacker.unitCount(), attacker.deployedCount(),
                    defender.unitCount(), defender.deployedCount(), attacker.strength(), defender.strength());
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            throw new IllegalStateException("Could not read audited Nexerelin GroundBattleIntel getters", ex);
        }
    }

    private record SideFields(String factionId, String factionName, int unitCount, int deployedCount, Float strength) { }

    private static SideFields sideFields(Object side) throws ReflectiveOperationException {
        if (side == null) throw new IllegalStateException("getSide returned null");
        Object faction = invoke(side, "getFaction");
        String factionId = optionalString(invokeIfPresent(faction, "getId"), "faction.getId");
        String factionName = optionalString(invokeIfPresent(faction, "getDisplayName"), "faction.getDisplayName");
        Object unitsValue = invoke(side, "getUnits");
        if (!(unitsValue instanceof List<?> units)) throw new IllegalStateException("getUnits returned non-list");
        if (units.size() > 4096) throw new IllegalStateException("ground battle side unit count exceeds safety cap");
        int deployed = 0;
        for (Object unit : units) {
            if (unit == null) throw new IllegalStateException("getUnits contains null");
            Object deployedValue = invoke(unit, "isDeployed");
            if (!(deployedValue instanceof Boolean deployedFlag)) throw new IllegalStateException("isDeployed returned non-boolean");
            if (deployedFlag) deployed++;
        }
        Object strengthValue = invoke(side, "getStrength");
        if (!(strengthValue instanceof Number number)) throw new IllegalStateException("getStrength returned non-number");
        float strength = number.floatValue();
        if (!Float.isFinite(strength) || strength < 0f) throw new IllegalStateException("getStrength returned invalid value");
        return new SideFields(factionId, factionName, units.size(), deployed, strength);
    }

    private static Object invokeIfPresent(Object target, String methodName) throws ReflectiveOperationException {
        return target == null ? null : invoke(target, methodName);
    }

    private static String outcomeName(Object value) {
        if (value instanceof Enum<?> enumValue) return enumValue.name();
        throw new IllegalStateException("getOutcome returned non-enum");
    }

    private static int exactNonNegativeInt(Object value, String method) {
        if (!(value instanceof Number number)) throw new IllegalStateException(method + " returned non-number");
        int result = number.intValue();
        if (number.doubleValue() != result || result < 0) throw new IllegalStateException(method + " returned invalid value");
        return result;
    }

    private static String optionalString(Object value, String method) {
        if (value == null) return "";
        if (!(value instanceof String text)) throw new IllegalStateException(method + " returned non-string");
        return text;
    }

    private static Object invoke(Object target, String methodName) throws ReflectiveOperationException {
        return CoopNexPublicAccess.invoke(target,methodName);
    }

    private static Object invoke(Object target, String methodName, Class<?> parameter, Object argument) throws ReflectiveOperationException {
        return CoopNexPublicAccess.invoke(target,methodName,argument);
    }

    private static boolean hasPublicMethod(Class<?> type, String name, Class<?>... parameterTypes) {
        return CoopNexPublicAccess.has(type,false,name,parameterTypes);
    }

    private static Class<?> loadRequired(String name, ClassLoader loader) {
        Class<?> type = loadOptional(name, loader);
        if (type == null) throw new IllegalStateException("Audited Nexerelin class is unavailable: " + name);
        return type;
    }

    private static Class<?> loadOptional(String name, ClassLoader loader) {
        try { return Class.forName(name, false, loader); }
        catch (ClassNotFoundException | LinkageError | SecurityException ex) { return null; }
    }

    private static ClassLoader resolveLoader(ClassLoader requested) {
        if (requested != null) return requested;
        ClassLoader context = coop.compat.CoopNexerelinCompat.scriptClassLoader();
        return context != null ? context : CoopNexerelinGroundBattleCapture.class.getClassLoader();
    }
}
