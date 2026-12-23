package coop.career;

import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import coop.handshake.CoopChecksum;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/**
 * RC8 fills the singleton DEBRIS_FIELD_SHARED spec on the machine opening the dialog.
 * H may be in a different dialog. Read only H's pinned terrain, never this singleton's
 * last drop list, a client target, or a client-supplied seed. Unknown effects fail closed.
 */
final class DebrisNativeSource {
    private DebrisNativeSource() {}

    record Inspection(String signature,String reasons) {}
    static String signature(DebrisFieldTerrainPlugin field) {return inspect(field).signature();}
    static Inspection inspect(DebrisFieldTerrainPlugin field) {
        try {
            var p=field.getParams();
            var entity=field.getEntity();
            var mem=entity.getMemoryWithoutUpdate();
            var reasons=new ArrayList<String>();
            if(p.baseSalvageXP!=0)reasons.add("XP="+p.baseSalvageXP);
            if(p.defenderProb!=0)reasons.add("DEFENDER="+p.defenderProb);
            if(mem.contains(MemFlags.SALVAGE_SPEC_ID_OVERRIDE))reasons.add("SPEC_OVERRIDE");
            if(mem.contains(MemFlags.SALVAGE_SPECIAL_DATA))reasons.add("SPECIAL");
            if(mem.contains("$doNotDismissDialogAfterSalvage"))reasons.add("KEEP_DIALOG");
            if(!reasons.isEmpty())return new Inspection("",String.join(",",reasons));
            return new Inspection(CoopChecksum.sha256Text(json(List.of(
                    describe(entity.getDropValue()),describe(entity.getDropRandom())))),"");
        } catch (RuntimeException | LinkageError unavailable) {
            return new Inspection("","DROP_DATA_"+unavailable.getClass().getSimpleName());
        }
    }

    private static List<Object> describe(List<DropData> drops) {
        var result=new ArrayList<Object>();
        for (var data:drops) {
            var contents=new ArrayList<Object>();
            var picker=data.getCustom();
            if (picker!=null) for (int i=0;i<picker.getItems().size();i++) {
                var entry=picker.getItems().get(i);
                if (entry.isMultiValued() || !entry.isCommodity() && !entry.isNothing())
                    throw new IllegalArgumentException("unsupported custom drop");
                contents.add(List.of(entry.getCommodity(),Float.toHexString(picker.getWeight(i))));
            }
            result.add(List.of(Objects.toString(data.group,""),data.chances,data.maxChances,data.value,
                    Float.toHexString(data.valueMult),contents));
        }
        return result;
    }

    /** Expose the same read-only information as ScavengeAbility's temporary target. */
    static SectorEntityToken target(DebrisFieldTerrainPlugin field) {
        var entity=field.getEntity();
        var mem=entity.getMemoryWithoutUpdate();
        var value=List.copyOf(entity.getDropValue());
        var random=List.copyOf(entity.getDropRandom());
        var flags=new DebrisViews.MemoryAPI(){
            @Override public Object get(String id){return MemFlags.SALVAGE_DEBRIS_FIELD.equals(id)?field:mem.get(id);}
            @Override public boolean contains(String id){return MemFlags.SALVAGE_DEBRIS_FIELD.equals(id)||mem.contains(id);}
        };
        return new DebrisViews.SectorEntityToken(){
            @Override public String getCustomEntityType(){return Entities.DEBRIS_FIELD_SHARED;}
            @Override public MemoryAPI getMemoryWithoutUpdate(){return flags;}
            @Override public List<DropData> getDropValue(){return value;}
            @Override public List<DropData> getDropRandom(){return random;}
        };
    }
}
