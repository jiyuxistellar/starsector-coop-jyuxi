package coop.career;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.compat.CoopNexCommandLedger;
import coop.compat.CoopNexPublicAccess;
import coop.compat.CoopNexerelinCompat;
import coop.config.CoopNexVersions;
import coop.net.CoopJson;

/** Read-only receipts from visible diplomatic events that have already changed native relations. */
final class NexDiplomacyOutcomes {
    static final String TYPE = "exerelin.campaign.intel.diplomacy.DiplomacyIntel";
    private static final String STRINGS = "exerelin.utilities.StringHelper";
    private static final String PREFIX = "nex-diplomacy-result.";
    private static final int HISTORY_LIMIT = 1024;
    private final SectorAPI sector;
    private final String host;
    private final Map<String, String> saved;

    NexDiplomacyOutcomes(SectorAPI sector, String host) {
        this.sector = sector;
        this.host = host;
        saved = CareerBoard.table(sector.getPersistentData(), "nexDiplomacyResults");
    }

    private record Result(String id, String first, String second, boolean war, long visibleAt) {
        String encode() {
            return CoopNexCommandLedger.json(Map.of("id", id, "first", first, "second", second,
                    "war", war ? 1 : 0, "visibleAt", visibleAt));
        }

        static Result parse(String raw) {
            var entry = CoopJson.parseObject(raw);
            return new Result((String) entry.get("id"), (String) entry.get("first"), (String) entry.get("second"),
                    ((Number) entry.get("war")).intValue() == 1, ((Number) entry.get("visibleAt")).longValue());
        }
    }

    void observe(String id, IntelInfoPlugin intel) throws ReflectiveOperationException {
        if (saved.containsKey(id) || saved.size() >= HISTORY_LIMIT || !TYPE.equals(intel.getClass().getName())
                || intel.getPlayerVisibleTimestamp() == null || !supported()) return;
        Object reputation = CoopNexPublicAccess.invoke(intel, "getReputation");
        if (reputation == null) return;
        boolean before = Boolean.TRUE.equals(CoopNexPublicAccess.field(reputation, "wasHostile"));
        boolean after = Boolean.TRUE.equals(CoopNexPublicAccess.field(reputation, "isHostile"));
        if (before == after) return;

        Class<?> strings = Class.forName(STRINGS, false, intel.getClass().getClassLoader());
        String category = (String) CoopNexPublicAccess.invoke(strings, "getString", "diplomacy", true);
        var standardTags = Set.of(category, Tags.INTEL_IMPORTANT, Tags.INTEL_NEW);
        var subjects = new TreeSet<>(intel.getIntelTags(null));
        // The native set cannot distinguish two uses of the same tag. Only consume unambiguous pairs.
        if (standardTags.stream().anyMatch(tag -> subjects.contains(tag) && sector.getFaction(tag) != null)) return;
        subjects.removeAll(standardTags);
        if (subjects.size() != 2 || subjects.stream().anyMatch(idTag -> sector.getFaction(idTag) == null)) return;
        var result = new Result(id, subjects.first(), subjects.last(), after, intel.getPlayerVisibleTimestamp());
        saved.put(id, result.encode());
    }

    List<CareerBoard.Card> cards(String player) {
        String faction = PersonalCommissions.forPlayer(sector, player);
        if (faction.isEmpty()) faction = Factions.PLAYER;
        String alignment = faction;
        return saved.values().stream().map(Result::parse)
                .filter(result -> host.equals(player) || alignment.equals(result.first) || alignment.equals(result.second))
                .sorted(Comparator.comparingLong(Result::visibleAt).reversed().thenComparing(Result::id)).limit(32)
                .map(result -> CareerBoard.Card.of(PREFIX + result.id, 9, result.war ? "原生宣战结果" : "原生议和结果",
                        result.first + " / " + result.second, "", "", result.war ? "已转为敌对" : "敌对已解除",
                        CareerBoard.hash(result.encode()), List.of())).toList();
    }

    private boolean supported() {
        if (Global.getSector() != sector || Global.getSettings() == null) return false;
        var runtime = CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        return runtime.enabled() && runtime.dependenciesPresent()
                && "0.12.2d".equals(CoopNexVersions.identity(runtime.nexerelin().version()));
    }
}
