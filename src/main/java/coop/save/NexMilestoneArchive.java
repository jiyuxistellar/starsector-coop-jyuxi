package coop.save;

import com.fs.starfarer.api.campaign.SectorAPI;
import exerelin.campaign.intel.MilestoneTracker;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Restores the native milestone page alongside the story-point balance in the same personal archive. */
final class NexMilestoneArchive {
    private static final String TESSERACT = "$nex_defeatedTesseract";

    private NexMilestoneArchive() {}

    private static final class Fields {
        static final VarHandle AWARDED = field("completedMilestones"), PROGRESS = field("milestoneProgress");

        private static VarHandle field(String name) {
            try {
                return MethodHandles.privateLookupIn(MilestoneTracker.class,MethodHandles.lookup())
                        .findVarHandle(MilestoneTracker.class,name,Map.class);
            } catch (ReflectiveOperationException missing) {
                throw new ExceptionInInitializerError(missing);
            }
        }
    }

    private static MilestoneTracker tracker(SectorAPI sector) {
        var memory=sector.getMemoryWithoutUpdate();
        return memory!=null && memory.get(MilestoneTracker.MEMORY_KEY) instanceof MilestoneTracker nativeTracker
                ? nativeTracker : null;
    }

    @SuppressWarnings("unchecked")
    static Map<String,Object> capture(SectorAPI sector) {
        var tracker=tracker(sector);
        if (tracker==null || sector.getCharacterData()==null || sector.getCharacterData().getMemoryWithoutUpdate()==null)
            return Map.of();
        var awarded=new TreeMap<String,Object>();
        ((Map<String,Integer[]>)Fields.AWARDED.get(tracker)).forEach((id,date)->awarded.put(id,List.of(date)));
        var progress=new TreeMap<String,Object>();
        ((Map<String,Float>)Fields.PROGRESS.get(tracker)).forEach((id,value)->progress.put(id,Float.toString(value)));
        return Map.of("awarded",awarded,"progress",progress,
                "tesseract",Boolean.toString(sector.getCharacterData().getMemoryWithoutUpdate().getBoolean(TESSERACT)));
    }

    static Map<String,Object> merge(Map<?,?> old,Map<?,?> current) {
        var awards=new java.util.LinkedHashMap<Object,Object>((Map<?,?>)old.get("awarded"));
        awards.putAll((Map<?,?>)current.get("awarded"));
        var progress=new java.util.LinkedHashMap<Object,Object>((Map<?,?>)old.get("progress"));
        ((Map<?,?>)current.get("progress")).forEach((id,value)->progress.merge(id,value,
                (a,b)->Float.parseFloat((String)a)>=Float.parseFloat((String)b)?a:b));
        return Map.of("awarded",awards,"progress",progress,
                "tesseract",Boolean.toString("true".equals(old.get("tesseract")) || "true".equals(current.get("tesseract"))));
    }

    static void restore(SectorAPI sector,Object archived) {
        var tracker=tracker(sector);
        if (tracker==null || sector.getCharacterData()==null || sector.getCharacterData().getMemoryWithoutUpdate()==null)
            throw new IllegalStateException("争霸 D 的个人里程碑尚未载入");
        if (!(archived instanceof Map<?,?> saved) || !(saved.get("awarded") instanceof Map<?,?> awarded)
                || !(saved.get("progress") instanceof Map<?,?> progress)
                || awarded.size()>512 || progress.size()>512
                || !("true".equals(saved.get("tesseract")) || "false".equals(saved.get("tesseract"))))
            throw new IllegalArgumentException("争霸 D 的个人里程碑归档无效");
        var dates=new HashMap<String,Integer[]>();
        awarded.forEach((key,value)->{
            String id=known(key);
            if (!(value instanceof List<?> date) || date.size()!=3)
                throw new IllegalArgumentException("里程碑日期无效");
            dates.put(id,new Integer[]{datePart(date.get(0),31),datePart(date.get(1),12),datePart(date.get(2),9_999_999)});
        });
        var counts=new HashMap<String,Float>();
        progress.forEach((key,value)->{
            String id=known(key);
            if (!(value instanceof String text) || text.length()>32) throw new IllegalArgumentException("里程碑进度无效");
            float count=Float.parseFloat(text);
            if (!Float.isFinite(count) || count<0) throw new IllegalArgumentException("里程碑进度无效");
            counts.put(id,count);
        });
        Fields.AWARDED.set(tracker,dates);
        Fields.PROGRESS.set(tracker,counts);
        var memory=sector.getCharacterData().getMemoryWithoutUpdate();
        if ("true".equals(saved.get("tesseract"))) memory.set(TESSERACT,true);
        else memory.unset(TESSERACT);
    }

    private static String known(Object key) {
        if (!(key instanceof String id) || !MilestoneTracker.defsById.containsKey(id))
            throw new IllegalArgumentException("未知的争霸 D 里程碑");
        return id;
    }

    private static int datePart(Object raw,int max) {
        if (!(raw instanceof Number part) || part.longValue()<1 || part.longValue()>max || part.doubleValue()!=part.longValue())
            throw new IllegalArgumentException("里程碑日期无效");
        return part.intValue();
    }
}
