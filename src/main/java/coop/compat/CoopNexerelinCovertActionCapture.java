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

/** Getter-only host scanner for the audited Nexerelin 0.12.2c CovertActionIntel public surface. */
public final class CoopNexerelinCovertActionCapture {
    public static final String AUDITED_NEX_VERSION = "0.12.2c";
    public static final long TERMINAL_RETENTION_MILLIS = 120_000L;
    private static final int MAX_INTEL_SCAN = 4096;
    private static final int MAX_TERMINAL_CACHE = 32;
    private static final String COVERT_ACTION_CLASS = "exerelin.campaign.intel.agents.CovertActionIntel";

    private final IdentityHashMap<Object, String> eventIds = new IdentityHashMap<>();
    private final IdentityHashMap<Object, Long> terminalFirstSeen = new IdentityHashMap<>();
    private final LinkedHashMap<String, TerminalRecord> retainedTerminal = new LinkedHashMap<>();
    private long nextEventId;
    private long lastCaptureMillis = -1L;

    private record TerminalRecord(CoopNexerelinCovertActionSnapshot.Action action, long firstSeenMillis) { }
    private record FactionFields(String id, String name) { }
    private record MarketFields(String id, String name) { }

    public synchronized CoopNexerelinCovertActionSnapshot capture(SectorAPI sector, long authorityTick,
                                                                  long nowMillis, ClassLoader requestedLoader) {
        if (sector == null) throw new IllegalArgumentException("sector is unavailable");
        if (authorityTick < 0) throw new IllegalArgumentException("authority tick must be non-negative");
        if (nowMillis < 0) throw new IllegalArgumentException("capture time must be non-negative");
        ClassLoader loader = resolveLoader(requestedLoader);
        Class<?> covertActionClass = loadRequired(COVERT_ACTION_CLASS, loader);
        if (!readSurfaceReady(covertActionClass, loader)) {
            throw new IllegalStateException("audited Nexerelin CovertActionIntel getter surface is incomplete");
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
        List<CoopNexerelinCovertActionSnapshot.Action> active = new ArrayList<>();
        for (IntelInfoPlugin intel : allIntel) {
            if (intel == null || !isCovertActionClass(intel.getClass(), covertActionClass)) continue;
            seen.add(intel);
            String eventId = eventIds.computeIfAbsent(intel, ignored -> CoopNexStableIds.id(sector, intel, "NEXCA", this::nextEventId));
            CoopNexerelinCovertActionSnapshot.Action action = readAction(intel, eventId);
            if (action.lifecycle() == CoopNexerelinCovertActionSnapshot.Lifecycle.ENDED) {
                long firstSeen = terminalFirstSeen.computeIfAbsent(intel, ignored -> nowMillis);
                if (nowMillis >= firstSeen && nowMillis - firstSeen <= TERMINAL_RETENTION_MILLIS) {
                    retainedTerminal.put(eventId, new TerminalRecord(action, firstSeen));
                    trimTerminalCache();
                } else {
                    retainedTerminal.remove(eventId);
                }
            } else {
                terminalFirstSeen.remove(intel);
                retainedTerminal.remove(eventId);
                active.add(action);
            }
        }
        eventIds.keySet().removeIf(intel -> !seen.contains(intel));
        CoopNexStableIds.prune(sector, "NEXCA", seen);
        terminalFirstSeen.keySet().removeIf(intel -> !seen.contains(intel));
        retainedTerminal.entrySet().removeIf(entry -> nowMillis < entry.getValue().firstSeenMillis()
                || nowMillis - entry.getValue().firstSeenMillis() > TERMINAL_RETENTION_MILLIS);

        active.sort(Comparator.comparing(CoopNexerelinCovertActionSnapshot.Action::eventId));
        if (active.size() > CoopNexerelinCovertActionSnapshot.MAX_ACTIONS) {
            throw new IllegalStateException("active Nexerelin covert-action count exceeds snapshot cap");
        }
        List<CoopNexerelinCovertActionSnapshot.Action> result = new ArrayList<>(active);
        if (result.size() < CoopNexerelinCovertActionSnapshot.MAX_ACTIONS) {
            retainedTerminal.values().stream()
                    .sorted(Comparator.comparingLong(TerminalRecord::firstSeenMillis).reversed())
                    .map(TerminalRecord::action)
                    .filter(action -> result.stream().noneMatch(current -> current.eventId().equals(action.eventId())))
                    .limit(CoopNexerelinCovertActionSnapshot.MAX_ACTIONS - result.size())
                    .forEach(result::add);
        }
        return new CoopNexerelinCovertActionSnapshot(authorityTick, result);
    }

    public synchronized void reset() {
        eventIds.clear(); terminalFirstSeen.clear(); retainedTerminal.clear(); nextEventId = 0L; lastCaptureMillis = -1L;
    }

    static boolean isCovertActionClass(Class<?> candidate, Class<?> covertActionClass) {
        return candidate != null && covertActionClass != null && covertActionClass.isAssignableFrom(candidate);
    }

    static boolean readSurfaceReady(Class<?> actionClass, ClassLoader loader) {
        if (actionClass == null) return false;
        Class<?> baseIntel = loadOptional("com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin", loader);
        return hasPublicMethod(actionClass, "getDefId")
                && hasPublicMethod(actionClass, "getActionName", boolean.class)
                && hasPublicMethod(actionClass, "getName")
                && hasPublicMethod(actionClass, "getLevel")
                && hasPublicMethod(actionClass, "getCost")
                && hasPublicMethod(actionClass, "getTimeNeeded")
                && hasPublicMethod(actionClass, "getStrategicActionStatus")
                && hasPublicMethod(actionClass, "getStrategicActionDaysRemaining")
                && hasPublicMethod(actionClass, "getResult")
                && hasPublicMethod(actionClass, "getMarket")
                && hasPublicMethod(actionClass, "getAgentFaction")
                && hasPublicMethod(actionClass, "getTargetFaction")
                && hasPublicMethod(actionClass, "getThirdFaction")
                && hasPublicMethod(actionClass, "isPlayerInvolved")
                && hasPublicMethod(baseIntel, "isEnded")
                && hasPublicMethod(baseIntel, "isEnding");
    }

    private String nextEventId() {
        nextEventId = Math.incrementExact(nextEventId);
        return "NEXCOV-" + String.format(java.util.Locale.ROOT, "%016X", nextEventId);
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

    private static CoopNexerelinCovertActionSnapshot.Action readAction(Object intel, String eventId) {
        try {
            String definitionId = requiredString(invoke(intel, "getDefId"), "getDefId");
            String actionName = optionalString(invoke(intel, "getActionName", boolean.class, false), "getActionName");
            String displayName = optionalString(invoke(intel, "getName"), "getName");
            if (displayName.isBlank()) displayName = actionName.isBlank() ? definitionId : actionName;
            MarketFields market = marketFields(invokeIfPresent(intel, "getMarket"));
            FactionFields agentFaction = factionFields(invokeIfPresent(intel, "getAgentFaction"));
            FactionFields targetFaction = factionFields(invokeIfPresent(intel, "getTargetFaction"));
            FactionFields thirdFaction = factionFields(invokeIfPresent(intel, "getThirdFaction"));
            Object statusValue = invoke(intel, "getStrategicActionStatus");
            String actionStatus = statusValue == null ? "" : enumName(statusValue, "getStrategicActionStatus");
            Object resultValue = invoke(intel, "getResult");
            String result = resultValue == null ? "" : enumName(resultValue, "getResult");
            Object endedValue = invoke(intel, "isEnded");
            Object endingValue = invoke(intel, "isEnding");
            Object playerInvolvedValue = invoke(intel, "isPlayerInvolved");
            if (!(endedValue instanceof Boolean ended) || !(endingValue instanceof Boolean ending)
                    || !(playerInvolvedValue instanceof Boolean playerInvolved)) {
                throw new IllegalStateException("CovertActionIntel boolean getter returned invalid type");
            }
            Object levelValue = invoke(intel, "getLevel");
            Object costValue = invoke(intel, "getCost");
            Object durationValue = invoke(intel, "getTimeNeeded");
            Object remainingValue = invoke(intel, "getStrategicActionDaysRemaining");
            int level = exactInt(levelValue, "getLevel", 0, 100);
            int cost = exactInt(costValue, "getCost", 0, 100_000_000);
            float duration = exactFloat(durationValue, "getTimeNeeded", 0f, 1_000_000f);
            float remaining = exactFloat(remainingValue, "getStrategicActionDaysRemaining", -1_000_000f, 1_000_000f);
            CoopNexerelinCovertActionSnapshot.Lifecycle lifecycle = ended
                    ? CoopNexerelinCovertActionSnapshot.Lifecycle.ENDED
                    : ending ? CoopNexerelinCovertActionSnapshot.Lifecycle.ENDING
                    : CoopNexerelinCovertActionSnapshot.Lifecycle.ACTIVE;
            return new CoopNexerelinCovertActionSnapshot.Action(eventId, definitionId, actionName, displayName,
                    market.id(), market.name(), agentFaction.id(), agentFaction.name(),
                    targetFaction.id(), targetFaction.name(), thirdFaction.id(), thirdFaction.name(),
                    lifecycle, actionStatus, result, level, cost, duration, remaining, playerInvolved);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ex) {
            throw new IllegalStateException("Could not read audited Nexerelin CovertActionIntel getters", ex);
        }
    }

    private static MarketFields marketFields(Object market) throws ReflectiveOperationException {
        if (market == null) return new MarketFields("", "");
        String id = optionalString(invoke(market, "getId"), "market.getId");
        String name = optionalString(invoke(market, "getName"), "market.getName");
        return new MarketFields(id, name);
    }

    private static FactionFields factionFields(Object faction) throws ReflectiveOperationException {
        if (faction == null) return new FactionFields("", "");
        String id = optionalString(invoke(faction, "getId"), "faction.getId");
        String name = optionalString(invoke(faction, "getDisplayName"), "faction.getDisplayName");
        return new FactionFields(id, name);
    }

    private static Object invokeIfPresent(Object target, String name) throws ReflectiveOperationException {
        return target == null ? null : invoke(target, name);
    }

    private static String enumName(Object value, String method) {
        if (!(value instanceof Enum<?> enumValue)) throw new IllegalStateException(method + " returned non-enum");
        return enumValue.name();
    }

    private static String requiredString(Object value, String method) {
        String result = optionalString(value, method);
        if (result.isBlank()) throw new IllegalStateException(method + " returned a blank identifier");
        return result;
    }

    private static String optionalString(Object value, String method) {
        if (value == null) return "";
        if (!(value instanceof String text)) throw new IllegalStateException(method + " returned non-string");
        return text;
    }

    private static int exactInt(Object value, String method, int min, int max) {
        if (!(value instanceof Number number)) throw new IllegalStateException(method + " returned non-number");
        int result = number.intValue();
        if (number.doubleValue() != result || result < min || result > max) {
            throw new IllegalStateException(method + " returned value outside safe bounds");
        }
        return result;
    }

    private static float exactFloat(Object value, String method, float min, float max) {
        if (!(value instanceof Number number)) throw new IllegalStateException(method + " returned non-number");
        float result = number.floatValue();
        if (!Float.isFinite(result) || result < min || result > max) {
            throw new IllegalStateException(method + " returned value outside safe bounds");
        }
        return result;
    }

    private static Object invoke(Object target, String name) throws ReflectiveOperationException {
        return CoopNexPublicAccess.invoke(target,name);
    }

    private static Object invoke(Object target, String name, Class<?> parameter, Object argument) throws ReflectiveOperationException {
        return CoopNexPublicAccess.invoke(target,name,argument);
    }



    private static boolean hasPublicMethod(Class<?> type, String name, Class<?>... parameterTypes) {
        return CoopNexPublicAccess.has(type,false,name,parameterTypes);
    }

    private static ClassLoader resolveLoader(ClassLoader requested) {
        if (requested != null) return requested;
        ClassLoader context = coop.compat.CoopNexerelinCompat.scriptClassLoader();
        return context != null ? context : CoopNexerelinCovertActionCapture.class.getClassLoader();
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
}
