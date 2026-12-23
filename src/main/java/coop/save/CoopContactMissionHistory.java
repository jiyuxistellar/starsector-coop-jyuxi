package coop.save;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMissionCreator;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.util.TimeoutTracker;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Rehydrates the native offer cycle for ordinary contacts from their personal archive. */
final class CoopContactMissionHistory {
    private static final int MAX_SPECS = 512;
    private static final Fields FIELDS = Fields.resolve();
    private record SavedCreator(BaseHubMissionCreator creator, long seed, int completed, int failed, boolean active) {
        HubMissionCreator apply() {
            creator.setWasAutoAdded(true);
            creator.setActive(active);
            creator.setSeed(seed);
            creator.setNumCompleted(completed);
            creator.setNumFailed(failed);
            return creator;
        }
    }

    private record Fields(VarHandle creators, VarHandle timeout, VarHandle recent, VarHandle seed,
                          VarHandle updated, VarHandle rotation, VarHandle days, VarHandle creatorSeed) {
        static Fields resolve() {
            try {
                var hub = MethodHandles.privateLookupIn(BaseMissionHub.class, MethodHandles.lookup());
                var creator = MethodHandles.privateLookupIn(BaseHubMissionCreator.class, MethodHandles.lookup());
                return new Fields(hub.findVarHandle(BaseMissionHub.class, "creators", List.class),
                        hub.findVarHandle(BaseMissionHub.class, "timeout", TimeoutTracker.class),
                        hub.findVarHandle(BaseMissionHub.class, "recentlyAcceptedTimeout", TimeoutTracker.class),
                        hub.findVarHandle(BaseMissionHub.class, "seed", long.class),
                        hub.findVarHandle(BaseMissionHub.class, "lastUpdated", long.class),
                        hub.findVarHandle(BaseMissionHub.class, "lastUpdatedSeeds", long.class),
                        hub.findVarHandle(BaseMissionHub.class, "daysSinceLastUpdate", float.class),
                        creator.findVarHandle(BaseHubMissionCreator.class, "seed", long.class));
            } catch (ReflectiveOperationException unsupported) {
                return null;
            }
        }
    }

    private CoopContactMissionHistory() { }

    static Map<String, Object> capture(PersonAPI person) {
        var hub = stockHub(person);
        if (hub == null) return Map.of();
        var creators = creators(hub);
        long lastUpdated = (long) FIELDS.updated().get(hub);
        var timeout = captureTimers(timers(FIELDS.timeout(), hub));
        var recent = captureTimers(timers(FIELDS.recent(), hub));
        if (lastUpdated == Long.MIN_VALUE && creators.isEmpty() && timeout.isEmpty() && recent.isEmpty()) return Map.of();
        var memory = person.getMemoryWithoutUpdate();
        return Map.of(
                "seed", (long) FIELDS.seed().get(hub),
                "updated", lastUpdated,
                "rotation", (long) FIELDS.rotation().get(hub),
                "days", Float.toString((float) FIELDS.days().get(hub)),
                "opened", BaseMissionHub.getLastOpenedTimestamp(person),
                "bonusMissions", memoryNumber(person, BaseMissionHub.NUM_BONUS_MISSIONS),
                "bonusQuality", memoryNumber(person, BaseMissionHub.MISSION_QUALITY_BONUS),
                "creators", creators.stream().map(creator -> List.of(creator.getSpecId(),
                        (long) FIELDS.creatorSeed().get(creator), creator.getNumCompleted(),
                        creator.getNumFailed(), Boolean.toString(creator.isActive()))).toList(),
                "timeout", timeout,
                "recent", recent);
    }

    static void restore(PersonAPI person, Object raw, boolean undo) {
        var hub = stockHub(person);
        if (hub == null || raw == null && !undo) return;
        if (raw == null) {
            replace(hub, person, List.of(), new TimeoutTracker<>(), new TimeoutTracker<>(),
                    0L, Long.MIN_VALUE, 0L, 0f, Long.MIN_VALUE, "", "");
            return;
        }
        if (!(raw instanceof Map<?, ?> row) || !(row.get("creators") instanceof List<?> saved)
                || saved.size() > MAX_SPECS) throw new IllegalArgumentException("联系人任务周期归档无效");
        long updated = integer(row.get("updated"));
        long liveUpdated = (long) FIELDS.updated().get(hub);
        if (!undo && liveUpdated != Long.MIN_VALUE && liveUpdated >= updated) return;
        long seed = integer(row.get("seed"));
        long rotation = integer(row.get("rotation"));
        float days = days(row.get("days"));
        long opened = integer(row.get("opened"));
        String bonusMissions = optionalDays(row.get("bonusMissions"));
        String bonusQuality = optionalDays(row.get("bonusQuality"));

        var current = new LinkedHashMap<String, BaseHubMissionCreator>();
        for (var creator : creators(hub)) current.put(creator.getSpecId(), (BaseHubMissionCreator) creator);
        var ordered = new LinkedHashMap<String, SavedCreator>();
        var ids = new HashSet<String>();
        for (Object entry : saved) {
            if (!(entry instanceof List<?> values) || values.size() != 5
                    || !("true".equals(values.get(4)) || "false".equals(values.get(4))))
                throw new IllegalArgumentException("联系人任务记录无效");
            String id = specId(values.get(0));
            if (!ids.add(id)) throw new IllegalArgumentException("重复联系人任务记录");
            long creatorSeed = integer(values.get(1));
            int completed = counter(values.get(2));
            int failed = counter(values.get(3));
            var creator = current.get(id);
            if (creator == null) {
                var spec = Global.getSettings().getMissionSpec(id);
                if (spec == null) continue;
                creator = new BaseHubMissionCreator(spec);
            }
            ordered.put(id, new SavedCreator(creator, creatorSeed, completed, failed, "true".equals(values.get(4))));
        }
        var timeout = readTimers(row.get("timeout"), ordered.keySet());
        var recent = readTimers(row.get("recent"), ordered.keySet());
        replace(hub, person, ordered.values().stream().map(SavedCreator::apply).toList(), timeout, recent,
                seed, updated, rotation, days, opened, bonusMissions, bonusQuality);
    }

    private static void replace(BaseMissionHub hub, PersonAPI person, List<HubMissionCreator> creators,
                                TimeoutTracker<String> timeout, TimeoutTracker<String> recent,
                                long seed, long updated, long rotation, float days, long opened,
                                String bonusMissions, String bonusQuality) {
        // A cold restore can start before the archived visit's campaign date. Keep the saved
        // mixture and don't send negative elapsed days into the native cooldowns.
        var clock = Global.getSector().getClock();
        if (clock != null) {
            long now = clock.getTimestamp();
            updated = Math.min(updated, now);
            opened = Math.min(opened, now);
        }
        FIELDS.creators().set(hub, new ArrayList<>(creators));
        FIELDS.timeout().set(hub, timeout);
        FIELDS.recent().set(hub, recent);
        FIELDS.seed().set(hub, seed);
        FIELDS.updated().set(hub, updated);
        FIELDS.rotation().set(hub, rotation);
        FIELDS.days().set(hub, days);
        var memory = person.getMemoryWithoutUpdate();
        if (opened == Long.MIN_VALUE) memory.unset(BaseMissionHub.LAST_OPENED);
        else memory.set(BaseMissionHub.LAST_OPENED, opened);
        writeNumber(person, BaseMissionHub.NUM_BONUS_MISSIONS, bonusMissions);
        writeNumber(person, BaseMissionHub.MISSION_QUALITY_BONUS, bonusQuality);
    }

    private static BaseMissionHub stockHub(PersonAPI person) {
        if (FIELDS == null || !(BaseMissionHub.get(person) instanceof BaseMissionHub hub)
                || hub.getClass() != BaseMissionHub.class) return null;
        return creators(hub).stream().allMatch(creator -> creator.getClass() == BaseHubMissionCreator.class
                && creator.wasAutoAdded()) ? hub : null;
    }

    @SuppressWarnings("unchecked")
    private static List<HubMissionCreator> creators(BaseMissionHub hub) {
        return (List<HubMissionCreator>) FIELDS.creators().get(hub);
    }

    @SuppressWarnings("unchecked")
    private static TimeoutTracker<String> timers(VarHandle handle, BaseMissionHub hub) {
        return (TimeoutTracker<String>) handle.get(hub);
    }

    private static Map<String, String> captureTimers(TimeoutTracker<String> tracker) {
        var result = new TreeMap<String, String>();
        for (String id : tracker.getItems()) result.put(id, Float.toString(tracker.getRemaining(id)));
        return result;
    }

    private static TimeoutTracker<String> readTimers(Object raw, Set<String> creators) {
        if (!(raw instanceof Map<?, ?> rows) || rows.size() > MAX_SPECS)
            throw new IllegalArgumentException("联系人任务冷却无效");
        var tracker = new TimeoutTracker<String>();
        rows.forEach((id, duration) -> {
            String key = specId(id);
            float remaining = days(duration);
            if (creators.contains(key)) tracker.set(key, remaining);
        });
        return tracker;
    }

    private static String specId(Object raw) {
        if (!(raw instanceof String id) || id.isBlank() || id.length() > 160)
            throw new IllegalArgumentException("联系人任务编号无效");
        return id;
    }

    private static long integer(Object raw) {
        if (raw instanceof Long || raw instanceof Integer) return ((Number) raw).longValue();
        throw new IllegalArgumentException("联系人任务周期数值无效");
    }

    private static int counter(Object raw) {
        long count = integer(raw);
        if (count < 0 || count > Integer.MAX_VALUE) throw new IllegalArgumentException("联系人任务完成次数无效");
        return (int) count;
    }

    private static float days(Object raw) {
        if (!(raw instanceof String value) || value.length() > 32)
            throw new IllegalArgumentException("联系人任务周期时长无效");
        float days = Float.parseFloat(value);
        if (!Float.isFinite(days) || days < 0f) throw new IllegalArgumentException("联系人任务周期时长无效");
        return days;
    }

    private static String optionalDays(Object raw) {
        return "".equals(raw) ? "" : Float.toString(days(raw));
    }

    private static String memoryNumber(PersonAPI person, String key) {
        var memory = person.getMemoryWithoutUpdate();
        return memory.contains(key) ? Float.toString(memory.getFloat(key)) : "";
    }

    private static void writeNumber(PersonAPI person, String key, String value) {
        var memory = person.getMemoryWithoutUpdate();
        if (value.isEmpty()) memory.unset(key);
        else memory.set(key, Float.parseFloat(value));
    }
}
