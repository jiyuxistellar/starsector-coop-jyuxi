package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import java.util.List;
import java.util.Set;
import static coop.compat.CoopNexCommandLedger.json;

/** A MagicLib profile belongs to its local player. Campaign receipts can be replayed after reconnect. */
final class NexActorMerits {
    static final String KIND="NEX_PERSONAL_ACHIEVEMENT";
    private static final Set<String> ACTIVE=Set.of("nex_spaceland","nex_oneMansTrash","nex_remnant1","nex_remnant2","nex_remnant3");
    private static final ThreadLocal<Boolean> NATIVE_ENDING = new ThreadLocal<>();
    private NexActorMerits() {}
    static void queue(SectorAPI sector,String actor,String merit) {
        String id="nex.merit."+CareerBoard.hash(json(List.of(actor,merit)));
        CareerTransfers.queue(sector.getPersistentData(),new CareerTransfers.Effect(id,actor,KIND,merit,"",1));
    }
    static boolean valid(String id,String item,String payload,int quantity) {
        return quantity==1 && payload.isEmpty() && ACTIVE.contains(item) && id.matches("nex\\.merit\\.[a-f0-9-]{36}");
    }

    static String borrowedRemnantChapter(SectorAPI sector, String actor, String option) {
        if (Boolean.TRUE.equals(NATIVE_ENDING.get()) || actor == null || option == null) return null;
        String mission = NexMissionWork.ENDING_OPTIONS.get(option);
        if (mission == null) return null;
        String completion = switch (mission) {
            case NexMissionWork.REMNANT_FRAGMENTS -> "scientist";
            case NexMissionWork.LOST_SCIENTIST -> "fragments";
            default -> null;
        };
        if (completion == null) return null;
        String flag = "scientist".equals(completion) ? "$nex_remLostSci_missionCompleted" : "$nex_remFragments_missionCompleted";
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || !memory.getBoolean(flag)) return null;
        var data = sector.getPersistentData();
        if (!data.containsKey("coop.career.personalRemnantChapters.v1")) return null;
        var chapters = CareerBoard.table(data, "personalRemnantChapters");
        if (chapters.containsKey(CareerBoard.hash(actor) + "." + completion)) return null;
        return chapters.keySet().stream().anyMatch(key -> key.endsWith("." + completion)) ? flag : null;
    }

    static boolean withPersonalRemnantHistory(MemoryAPI memory, String borrowed, java.util.function.BooleanSupplier nativeEnding) {
        float expiry = memory.getExpire(borrowed);
        memory.unset(borrowed);
        NATIVE_ENDING.set(true);
        try {
            return nativeEnding.getAsBoolean();
        } finally {
            NATIVE_ENDING.remove();
            memory.set(borrowed, true, expiry);
        }
    }

    static String apply(CareerTransfers.Effect e) {
        if (!e.id().equals("nex.merit."+CareerBoard.hash(json(List.of(e.player(),e.item()))))) return "REFUSED";
        var mods=Global.getSettings().getModManager();
        if (!mods.isModEnabled("nexerelin") || !mods.isModEnabled("MagicLib")) return "WAIT";
        try {
            Class<?> type=Class.forName("org.magiclib.achievements.MagicAchievementManager");
            Object manager=type.getMethod("getInstance").invoke(null);
            Object achievement=type.getMethod("getAchievement",String.class).invoke(manager,e.item());
            if (achievement==null) return "WAIT";
            var check=achievement.getClass().getMethod("isComplete");
            if (!Boolean.TRUE.equals(check.invoke(achievement))) type.getMethod("completeAchievement",String.class).invoke(manager,e.item());
            return Boolean.TRUE.equals(check.invoke(achievement))?"APPLIED":"REVIEW";
        } catch (ReflectiveOperationException | LinkageError ex) {return "REVIEW";}
    }
}
