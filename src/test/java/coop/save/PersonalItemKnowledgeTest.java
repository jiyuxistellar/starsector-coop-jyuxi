package coop.save;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.impl.items.ShroudedSubstratePlugin;
import com.fs.starfarer.api.campaign.impl.items.WormholeScannerPlugin;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class PersonalItemKnowledgeTest {
    @Test
    void itemPermissionsAreRecordedAndRestoredInTheUsersOwnCampaign() {
        var blank = Map.of("dwellerWeaponManufacture", "false", "wormholeScanner", "false");
        var archives = List.of(sector(true, true), sector(true, false), sector(false, true), sector(false, false));
        for (int seat = 0; seat < 4; seat++) {
            var active = sector(false, false);
            var snapshot = CoopGuestCareerKnowledge.captureItemKnowledge(archives.get(seat));
            var stored = coop.net.CoopJson.parseObject(coop.compat.CoopNexCommandLedger.json(snapshot));
            CoopGuestCareerKnowledge.applyItemKnowledge(active, stored, false);
            assertEquals(snapshot, CoopGuestCareerKnowledge.captureItemKnowledge(active));
            CoopGuestCareerKnowledge.applyItemKnowledge(active, blank, false);
            assertEquals(snapshot, CoopGuestCareerKnowledge.captureItemKnowledge(active));
            CoopGuestCareerKnowledge.applyItemKnowledge(active, blank, true);
            assertEquals(blank, CoopGuestCareerKnowledge.captureItemKnowledge(active));
            assertEquals(snapshot, CoopGuestCareerKnowledge.captureItemKnowledge(archives.get(seat)));
        }
    }

    static SectorAPI sector(boolean weapons, boolean scanner) {
        var player = memory(new HashMap<>(Map.of(ShroudedSubstratePlugin.PLAYER_CAN_MAKE_WEAPONS, weapons)));
        var global = memory(new HashMap<>(Map.of(WormholeScannerPlugin.PLAYER_CAN_USE_WORMHOLES, scanner)));
        return proxy(SectorAPI.class, (name, args) -> switch (name) {
            case "getPlayerMemoryWithoutUpdate" -> player;
            case "getMemoryWithoutUpdate" -> global;
            default -> null;
        });
    }
}
