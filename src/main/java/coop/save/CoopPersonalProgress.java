package coop.save;

import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.SkillSpecAPI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

/** Portable personal character sheet. Setter-based restoration never grants level-up rewards twice. */
final class CoopPersonalProgress {
    private CoopPersonalProgress() {}

    static Map<String,Object> capture(MutableCharacterStatsAPI stats) {
        Map<String,Object> skills = new TreeMap<>();
        for (var row : stats.getSkillsCopy()) {
            var spec = row.getSkill();
            if (spec == null || spec.isAptitudeEffect() || row.getLevel() <= 0) continue;
            skills.put(spec.getId(), Float.toString(row.getLevel()));
        }
        return Map.of("xp", Long.toString(stats.getXP()), "bonus", Long.toString(stats.getBonusXp()),
                "deferred", Long.toString(stats.getDeferredBonusXp()), "level", Integer.toString(stats.getLevel()),
                "points", Integer.toString(stats.getPoints()), "story", Integer.toString(stats.getStoryPoints()),
                "skills", skills);
    }

    private static long amount(Map<?,?> row, String key) {
        if (!(row.get(key) instanceof String text)) throw new IllegalArgumentException("角色数值缺失");
        long value = Long.parseLong(text);
        if (value < 0) throw new IllegalArgumentException("角色数值无效");
        return value;
    }

    static boolean started(Map<?,?> progress) {
        return amount(progress, "level") > 1 || amount(progress, "xp") > 0
                || progress.get("skills") instanceof Map<?,?> skills && !skills.isEmpty();
    }

    static Map<Object,Object> withoutRewinding(Map<?,?> archived,Map<?,?> current,Function<String,SkillSpecAPI> resolve) {
        long archivedXp=amount(archived,"xp"),currentXp=amount(current,"xp");
        long archivedLevel=amount(archived,"level"),currentLevel=amount(current,"level");
        boolean advances=archivedXp>=currentXp && archivedLevel>=currentLevel
                && (archivedXp>currentXp || archivedLevel>currentLevel);
        return keepWithPermanent(advances ? archived : current, advances ? current : archived, resolve);
    }

    static Map<Object,Object> keepWithPermanent(Map<?,?> chosen, Map<?,?> other, Function<String,SkillSpecAPI> resolve) {
        var merged=new LinkedHashMap<Object,Object>(chosen);
        var skills=new TreeMap<String,String>();
        ((Map<?,?>)merged.get("skills")).forEach((key,value)->skills.put((String)key,(String)value));
        ((Map<?,?>)other.get("skills")).forEach((key,value)->{
            String id=(String)key, level=(String)value;
            var spec=resolve.apply(id);
            if (spec!=null && spec.isPermanent())
                skills.merge(id,level,(left,right)->Float.parseFloat(left)>=Float.parseFloat(right)?left:right);
        });
        merged.put("skills",skills);
        return merged;
    }

    static void restore(MutableCharacterStatsAPI stats, Map<?,?> row, Function<String,SkillSpecAPI> resolve,
                        boolean rollback) {
        long xp = amount(row, "xp"), bonus = amount(row, "bonus"), deferred = amount(row, "deferred");
        int level = Math.toIntExact(amount(row, "level")), free = Math.toIntExact(amount(row, "points"));
        int story = Math.toIntExact(amount(row, "story"));
        if (level == 0 || !(row.get("skills") instanceof Map<?,?> saved) || saved.size() > 512)
            throw new IllegalArgumentException("角色等级或技能表无效");
        Map<String,Float> desired = new TreeMap<>();
        for (var entry : saved.entrySet()) {
            if (!(entry.getKey() instanceof String key) || key.isBlank() || key.length() > 200
                    || !(entry.getValue() instanceof String str)) throw new IllegalArgumentException("技能数据无效");
            SkillSpecAPI spec = resolve.apply(key);
            float value = Float.parseFloat(str);
            if (spec == null || !key.equals(spec.getId()) || spec.isAptitudeEffect() || !Float.isFinite(value)
                    || value <= 0) throw new IllegalArgumentException("未知技能或等级");
            desired.put(key, value);
        }
        for (var skill : stats.getSkillsCopy()) {
            var spec = skill.getSkill();
            if (spec == null || spec.isAptitudeEffect() || skill.getLevel() <= 0) continue;
            if (!rollback && spec.isPermanent()) desired.merge(spec.getId(), skill.getLevel(), Math::max);
            else desired.putIfAbsent(spec.getId(), 0f);
        }
        boolean paused = stats.isSkipRefresh();
        stats.setSkipRefresh(true);
        try {
            stats.setLevel(level);
            desired.forEach((id, value) -> { if (stats.getSkillLevel(id) != value) stats.setSkillLevel(id, value); });
            stats.setXP(xp);
            stats.setBonusXp(bonus);
            stats.setDeferredBonusXp(deferred);
            stats.setPoints(free);
            stats.setStoryPoints(story);
        } finally {
            stats.setSkipRefresh(paused);
            if (!paused) stats.refreshCharacterStatsEffects();
        }
        Map<Object,Object> expected = new LinkedHashMap<>(row);
        Map<String,Object> restoredSkills = new TreeMap<>();
        desired.forEach((id, value) -> { if (value > 0) restoredSkills.put(id, Float.toString(value)); });
        expected.put("skills", restoredSkills);
        if (!expected.equals(capture(stats))) throw new IllegalStateException("角色养成写入后不一致");
    }
}
