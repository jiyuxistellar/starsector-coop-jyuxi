package coop.steam;

import java.nio.file.*;
import java.util.*;

/** Sidecar contract checks, without starting Steam or using a game account. */
public final class SteamBridgeContractTest {
    private static int checks;
    private static void check(boolean value){checks++;if(!value)throw new AssertionError("contract check "+checks);}
    public static void main(String[] args) throws Exception {
        check(SteamBridgeMain.parse(new String[]{"--probe","--app-id","480","--ready-file","x"}).get("probe").equals("true"));
        for(String[] bad:List.of(new String[]{"--probe","--probe"},new String[]{"--ready-file"},new String[]{"--shell","command"})){
            try{SteamBridgeMain.parse(bad);throw new AssertionError("invalid CLI accepted");}catch(IllegalArgumentException expected){checks++;}
        }
        Path dir=Files.createTempDirectory("steam-contract"),ready=dir.resolve("ready.json");
        try{
            SteamBridgeMain.writeReady(ready,false,"",0,0,"line\nquote\"\\");
            String json=Files.readString(ready);check(json.contains("\"ready\":false")&&json.contains("line\\nquote\\\"\\\\"));
            try(var entries=Files.list(dir)){check(entries.count()==1);}
            int result=SteamBridgeMain.run(new String[]{"--role","bad","--ready-file",ready.toString()});
            check(result==2);check(Files.readString(ready).contains("\"ready\":false"));
            check(!SteamTunnel.validSteamId("0"));check(!SteamTunnel.validSteamId("18446744073709551616"));check(SteamTunnel.validSteamId("76561198000000001"));
        }finally{Files.deleteIfExists(ready);Files.deleteIfExists(dir);}
        System.out.println("SteamBridgeContractTest PASS checks="+checks+"; nativeSteamAccepted=false");
    }
}
