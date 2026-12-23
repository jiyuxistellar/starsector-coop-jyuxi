package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

/** Offline fixture only. Counts the native callback, never included in the package. */
public final class SignalFixture {
    public static Map<String,Object> request(DebrisFieldTerrainPlugin f){return DebrisTransmitter.request(f);}
    public static String key(Map<String,Object> q){return DebrisTransmitter.key(q);}
    public static Map<String,String> rows(SectorAPI s){return CareerBoard.table(s.getPersistentData(),DebrisTransmitter.TABLE);}
    public static String record(SectorAPI s,Map<String,Object> q,boolean trigger,String seat,AtomicInteger n){
        return DebrisTransmitter.dispatch(rows(s),key(q),q,seat,trigger,n::incrementAndGet);
    }
    public static void apply(SectorAPI s,String record){DebrisTransmitter.apply(s,record);}
}
