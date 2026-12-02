package coop.campaign;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import coop.net.*;
import coop.session.*;
import exerelin.campaign.AllianceManager;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;

class CoopNexDParity129Test {
    private static <T> T api(Class<T> type, BiFunction<String,Object[],Object> values) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (p,m,a) -> {
            Object result = values.apply(m.getName(), a);
            if (result != null) return result;
            if (m.getReturnType() == boolean.class) return false;
            if (m.getReturnType() == int.class) return 0;
            if (m.getReturnType() == long.class) return 0L;
            if (m.getReturnType() == float.class) return 0f;
            return null;
        }));
    }

    @Test void realDHostScannersPublishAllFourDomainsUnderBothSupportedSpellings() throws Exception {
        var oldSettings = Global.getSettings();
        var oldSector = Global.getSector();
        String[] version = {"0.12.2d"};
        try {
            var manager = api(ModManagerAPI.class, (name,args) -> switch (name) {
                case "isModEnabled" -> true;
                case "getModSpec" -> api(ModSpecAPI.class, (key,unused) -> key.equals("getVersion")
                        ? switch ((String)args[0]) { case "nexerelin" -> version[0]; case "MagicLib" -> "1.5.6"; default -> "3.0.0"; } : null);
                default -> null;
            });
            var names = java.nio.file.Files.readString(java.nio.file.Path.of(
                    "offline-mods/Nexerelin/data/config/exerelin/allianceNames.json"));
            var allianceNames = new org.json.JSONObject(names.replaceAll("(?m)^\\s*#.*$", ""));
            Global.setSettings(api(SettingsAPI.class,(name,args) -> switch(name) {
                case "getModManager" -> manager;
                case "getMergedJSONForMod" -> "data/config/exerelin/allianceNames.json".equals(args[0]) ? allianceNames : null;
                case "getScriptClassLoader" -> getClass().getClassLoader();
                default -> null;
            }));
            var persistent = new HashMap<String,Object>();
            var intel = api(IntelManagerAPI.class, (key,unused) -> key.equals("getIntel") ? List.of() : null);
            Global.setSector(api(SectorAPI.class, (name,args) -> switch(name) {
                case "getPersistentData" -> persistent;
                case "getAllFactions" -> List.of();
                case "getIntelManager" -> intel;
                default -> null;
            }));
            persistent.put("exerelin_allianceManager",new AllianceManager());
            var session = new CoopSessionState();
            session.startHost("Host");
            session.hostAcceptGuest(new CoopPlayerInfo("guest","Guest"));
            session.hostAcceptHandshake();
            session.recordSeedLock(175L,"test-seed","test-fingerprint");
            var sent = EnumSet.noneOf(CoopMessages.Type.class);
            var wire = api(CoopMessageTransport.class,(name,args) -> switch(name) {
                case "role" -> CoopConnectionRole.HOST;
                case "isConnected" -> true;
                case "nextSeq" -> 1L;
                case "send" -> sent.add(((CoopMessages.Message)args[0]).type());
                default -> null;
            });
            var all = EnumSet.of(CoopMessages.Type.NEX_DIPLOMACY_SNAPSHOT,CoopMessages.Type.NEX_OPERATION_INTEL_SNAPSHOT,
                    CoopMessages.Type.NEX_GROUND_BATTLE_SNAPSHOT,CoopMessages.Type.NEX_COVERT_ACTION_SNAPSHOT);
            for (String spelling : List.of("0.12.2d","0.12.2D","0.12.2e")) {
                version[0] = spelling;
                sent.clear();
                var mirrors = new CoopCampaignNexMirrors(wire,session,()->10001L,()->false);
                mirrors.tickNexerelinDiplomacySync();
                mirrors.tickNexerelinOperationIntelSync();
                mirrors.tickNexerelinGroundBattleSync();
                mirrors.tickNexerelinCovertActionSync();
                assertEquals(spelling.endsWith("e") ? Set.of() : all, sent, spelling);
            }
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
        }
    }
}
