package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.compat.CoopNexerelinCompat;
import coop.config.CoopNexVersions;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static coop.compat.CoopNexCommandLedger.json;

/** Captures published results after the original Nex alliance vote, including failed motions. */
final class NexAllianceVoteReceipts {
    private static final String PREFIX = "nex-alliance-receipt.";
    private static final String VOTE_CLASS = "exerelin.campaign.intel.AllianceVoteIntel";
    private static final String REFERENCES = "coop.career.nexAllianceVoteRefs.v1";
    private static final int LIMIT = 512;

    private enum Result {
        WAR("原生宣战议案已通过"), PEACE("原生议和议案已通过"), FAIL("原生议案未通过");
        final String label;
        Result(String label) { this.label = label; }
    }

    private record Receipt(String id, String alliance, String name, List<String> members, Result result, long visibleAt) {
        Receipt visible(long time) { return new Receipt(id, alliance, name, members, result, time); }
        String encode() {
            return json(Map.of("id", id, "alliance", alliance, "name", name, "members", members,
                    "result", result.name(), "visibleAt", visibleAt));
        }
        static Receipt decode(String raw) {
            var data = CoopJson.parseObject(raw);
            return new Receipt((String) data.get("id"), (String) data.get("alliance"), (String) data.get("name"),
                    ((List<?>) data.get("members")).stream().map(String.class::cast).toList(),
                    Result.valueOf((String) data.get("result")), ((Number) data.get("visibleAt")).longValue());
        }
    }

    private final SectorAPI sector;
    private final String host;
    private final BooleanSupplier active;
    private final Map<String, String> saved;
    private final Map<String, IntelInfoPlugin> references;
    private Object listener;
    private boolean unavailable;

    @SuppressWarnings("unchecked")
    NexAllianceVoteReceipts(SectorAPI sector, String host, BooleanSupplier active) {
        this.sector = sector;
        this.host = host;
        this.active = active;
        saved = CareerBoard.table(sector.getPersistentData(), "nexAllianceVoteResults");
        references = (Map<String, IntelInfoPlugin>) sector.getPersistentData().computeIfAbsent(REFERENCES,
                key -> new LinkedHashMap<String, IntelInfoPlugin>());
    }

    void attach() {
        if (listener != null || unavailable || !supported() || sector.getListenerManager() == null) return;
        try {
            Class<?> adapter = Class.forName("coop.career.NexAllianceVoteListener", false, getClass().getClassLoader());
            var factory = MethodHandles.lookup().findStatic(adapter, "create",
                    MethodType.methodType(Object.class, NexAllianceVoteReceipts.class));
            Object created = (Object) factory.invokeExact(this);
            sector.getListenerManager().addListener(created, true);
            listener = created;
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable ex) {
            unavailable = true;
            CoopLog.warn(getClass(), "Native Nex alliance vote receipts are unavailable", ex);
        }
    }

    void release() {
        if (listener == null) return;
        var manager = sector.getListenerManager();
        if (manager != null) manager.removeListener(listener);
        listener = null;
    }

    /** Called by the actual reportAllianceVote event after Nex has committed the tally. */
    void observe(String alliance, String label, Set<String> members, IntelInfoPlugin vote) {
        try {
            if (!supported() || !VOTE_CLASS.equals(vote.getClass().getName()) || vote.isEnded()
                    || alliance == null || alliance.isBlank() || members.isEmpty() || members.size() > 128
                    || references.values().stream().anyMatch(source -> source == vote)) return;
            var factions = members.stream().filter(id -> id != null && !id.isBlank() && sector.getFaction(id) != null)
                    .sorted().toList();
            Result result = nativeResult(vote);
            if (result == null || factions.size() != members.size() || !roomForReceipt()) return;
            var id = UUID.randomUUID().toString();
            var name = label == null ? "" : label.replace('\0', ' ');
            if (name.length() > 150) name = name.substring(0, 150);
            if (name.isBlank()) return;
            saved.put(id, new Receipt(id, alliance, name, factions, result, -1L).encode());
            references.put(id, vote);
            publish(id, vote);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Could not read a completed native Nex alliance vote", ex);
        }
    }

    void advance() {
        attach();
        if (!supported()) {
            release();
            return;
        }
        for (String id : List.copyOf(references.keySet())) {
            var vote = references.get(id);
            if (vote == null || vote.isEnded()) {
                var raw = saved.get(id);
                if (raw != null && Receipt.decode(raw).visibleAt() < 0L) saved.remove(id);
                references.remove(id);
            } else {
                publish(id, vote);
            }
        }
    }

    private void publish(String id, IntelInfoPlugin vote) {
        var raw = saved.get(id);
        if (raw == null || vote.getPlayerVisibleTimestamp() == null || vote.isHidden() || sector.getIntelManager() == null
                || sector.getIntelManager().getIntel(vote.getClass()).stream().noneMatch(item -> item == vote)) return;
        var receipt = Receipt.decode(raw);
        if (receipt.visibleAt() < 0L) saved.put(id, receipt.visible(vote.getPlayerVisibleTimestamp()).encode());
    }

    List<CareerBoard.Card> cards(String player) {
        if (!supported()) return List.of();
        String commission = PersonalCommissions.forPlayer(sector, player);
        String faction = commission.isEmpty() ? Factions.PLAYER : commission;
        return saved.values().stream().map(Receipt::decode).filter(receipt -> receipt.visibleAt() >= 0L)
                .filter(receipt -> host.equals(player) || receipt.members().contains(faction))
                .sorted(Comparator.comparingLong(Receipt::visibleAt).reversed().thenComparing(Receipt::id)).limit(32)
                .map(receipt -> CareerBoard.Card.of(PREFIX + receipt.id(), 9, receipt.name() + " · 原生联盟表决",
                        "原生议事结果", "", "", receipt.result().label, receipt.alliance(), List.of())).toList();
    }

    private static Result nativeResult(IntelInfoPlugin vote) {
        var settings = Global.getSettings();
        String war = settings.getSpriteName("intel", "war");
        String peace = settings.getSpriteName("intel", "peace");
        String fail = settings.getSpriteName("intel", "allianceVote");
        if (war == null || peace == null || fail == null || war.isBlank() || peace.isBlank() || fail.isBlank()
                || war.equals(peace) || war.equals(fail) || peace.equals(fail)) return null;
        String actual = vote.getIcon();
        if (war.equals(actual)) return Result.WAR;
        if (peace.equals(actual)) return Result.PEACE;
        return fail.equals(actual) ? Result.FAIL : null;
    }

    private boolean roomForReceipt() {
        if (saved.size() < LIMIT) return true;
        var oldest = saved.values().stream().map(Receipt::decode)
                .filter(receipt -> receipt.visibleAt() >= 0L && !references.containsKey(receipt.id()))
                .min(Comparator.comparingLong(Receipt::visibleAt).thenComparing(Receipt::id)).orElse(null);
        if (oldest == null) return false;
        saved.remove(oldest.id());
        return true;
    }

    private boolean supported() {
        if (!active.getAsBoolean() || Global.getSector() != sector || Global.getSettings() == null) return false;
        var version = CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        String release = CoopNexVersions.identity(version.nexerelin().version());
        return version.enabled() && version.dependenciesPresent()
                && ("0.12.2c".equals(release) || "0.12.2d".equals(release));
    }
}
