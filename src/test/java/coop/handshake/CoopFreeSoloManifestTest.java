package coop.handshake;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.SettingsAPI;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;

class CoopFreeSoloManifestTest {
    @Test void defaultAndEachIndependentlyNegotiatedExtensionUseNormalCapture() {
        String n="coop.soloFreeV1",g="coop.crSettlementV1";
        var settings=Global.getSettings();
        String oldN=System.getProperty(n),oldG=System.getProperty(g);
        try {
            var manager=proxy(ModManagerAPI.class,(method,args)->"getEnabledModsCopy".equals(method)?List.of():null);
            Global.setSettings(proxy(SettingsAPI.class,(method,args)->switch(method){
                case "getGameVersion" -> "0.98a-RC8";
                case "getModManager" -> manager;
                default -> null;
            }));
            System.clearProperty(n);System.clearProperty(g);
            assertTrue(CoopHandshakeManifest.capture().coopBuildVersion().contains("+soloFreeV1"));
            var all=new ArrayList<CoopHandshakeManifest>();
            for(boolean free:List.of(true,false))for(boolean ledger:List.of(true,false)) {
                System.setProperty(n,Boolean.toString(free));System.setProperty(g,Boolean.toString(ledger));
                var m=CoopHandshakeManifest.capture();
                assertEquals(free,m.coopBuildVersion().contains("+soloFreeV1"));
                assertEquals(ledger,m.coopBuildVersion().contains("+cr-ledger-1"));
                assertTrue(CoopHandshakeDiff.compare(m,CoopHandshakeManifest.fromJson(m.toJson())).isEmpty());
                for(var prior:all)assertFalse(CoopHandshakeDiff.compare(m,prior).isEmpty());
                all.add(m);
                var oldSave=new LinkedHashMap<String,Object>();
                assertTrue(coop.net.CoopNetPump.verifySavedRoom(oldSave));assertTrue(oldSave.isEmpty());
            }
        }finally{
            if(oldN==null)System.clearProperty(n);else System.setProperty(n,oldN);
            if(oldG==null)System.clearProperty(g);else System.setProperty(g,oldG);
            Global.setSettings(settings);
        }
    }
}
