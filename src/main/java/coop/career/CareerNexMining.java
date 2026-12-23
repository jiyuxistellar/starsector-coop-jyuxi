package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import java.util.Map;

interface CareerNexMining {
    void observeLocal(String actor,boolean guest);
    void release();
    boolean manual(InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,boolean perform);
    void writeGuest(Map<String,Object> data);
    Map<String,Object> authority(String actor,Map<String,Object> request);
    void apply(Map<String,Object> updates);
    static CareerNexMining load(SectorAPI sector,String scope){
        if (!NexInvasionReceipts.enabled(sector)) return null;
        return OptionalMining.create(sector,scope);
    }
    final class OptionalMining {
        private OptionalMining() {}
        static CareerNexMining create(SectorAPI sector,String scope) {
            return new NexMiningDepletion(sector,scope);
        }
    }
}
