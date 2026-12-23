package coop.career;

import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.impl.campaign.missions.CustomProductionContract;

/** Install adapters only when the configured mission still uses the reviewed native implementation. */
public final class CareerMissionAdapters {
    private CareerMissionAdapters() {}
    public static void register(SettingsAPI settings) {
        if (settings==null) return;
        var contacts=settings.getAllMissionSpecs();
        if (contacts!=null) for(var spec:contacts) {
            String replacement=replacement(spec.getMissionId(),spec.getPluginClass());
            if(replacement!=null)spec.setPluginClass(replacement);
        }
        var bars=settings.getAllBarEventSpecs();
        if (bars!=null) for(var spec:bars) {
            String id=spec.getId();
            if (!"cpc".equals(id) && !"nex_cpcRem".equals(id)) continue;
            String replacement=replacement(id,spec.getPluginClass());
            if(replacement!=null)spec.setPluginClass(replacement);
        }
    }
    static String replacement(String id,String original) {
        if ("nex_remBrawl".equals(id) && "exerelin.campaign.intel.missions.remnant.RemnantBrawl".equals(original))return "coop.career.CoopRemnantBrawl";
        if ("cpc".equals(id) && CustomProductionContract.class.getName().equals(original))return CoopProductionContract.class.getName();
        if ("nex_cpcRem".equals(id) && ContactProduction.NEX.equals(original))return "coop.career.CoopRemnantProductionContract";
        return null;
    }
}
