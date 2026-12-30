package coop.seed;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.save.CoopOfflineFleetArchive;
import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class GuestCopy424Test {
    @Test void oldAliasDoesNotAuthorizeHostFleetEvenOnSecondRead() throws Exception {
        String host="3834bbe7-aefc-4ba9-8362-ec19f9a183c7",alias="31c5f5ab-bbbc-4abc-8888-aaaaaaaaaaaa";
        var settings=Global.getSettings();var sector=Global.getSector();
        Map<String,Object> data=new HashMap<>(Map.of(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,host,
                "ships",List.of("a34d","a34f","a351"),"credits",250000));
        var original=Map.copyOf(data);
        try {
            Global.setSettings(proxy(SettingsAPI.class,(m,a)->switch(m){
                case "fileExistsInCommon" -> true;
                case "readTextFileFromCommon" -> alias;
                case "writeTextFileToCommon" -> throw new AssertionError("old profile overwritten");
                default -> null;
            }));
            Global.setSector(proxy(SectorAPI.class,(m,a)->m.equals("getPersistentData")?data:null));
            for(int i=0;i<2;i++) {
                assertEquals(host,CoopGuestCopyIdentity.resolve(host));
                assertEquals(original,data);
            }
            data.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,alias);
            data.put(CoopOfflineFleetArchive.RECOVERY_HOST,host);
            assertEquals(alias,CoopGuestCopyIdentity.resolve(alias));
            assertEquals(host,CoopOfflineFleetArchive.recoveredHost(data,alias));
        } finally {Global.setSector(sector);Global.setSettings(settings);}
    }
}
