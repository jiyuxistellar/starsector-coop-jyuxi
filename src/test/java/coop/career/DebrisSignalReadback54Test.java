package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.TransmitterTrapSpecial.TransmitterTrapSpecialData;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.career.DebrisSpecialCursor53Test.*;
import static org.junit.jupiter.api.Assertions.*;

/** 07/08 field inputs. Controlled marker and receipt loss, not an observation of 07A. */
class DebrisSignalReadback54Test {
    private static final String FLAG="$coopTransmitter033";
    private static final String TABLE="coop.career.debrisTransmitters.v1";
    private static long armSite(SharedDebrisSalvageTest.World w,String site) {
        var t=(TransmitterTrapSpecialData)arm(w);
        if("1270".equals(site))return SEED;
        w.originalId="1271";
        t.params.combatPts=120;
        long seed=-8087617186189844654L;
        w.field.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED,seed);
        return seed;
    }

    @ParameterizedTest @ValueSource(strings={"1270","1271"})
    void missedReceiptAndUnmarkedAbsenceRemainDistinctAcrossRead(String site) {
        var sector=Global.getSector();
        var settings=Global.getSettings();
        try {
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            var h=new SharedDebrisSalvageTest.World();
            Global.setSector(h.sector);
            long seed=armSite(h,site);
            var request=DebrisTransmitter.request(h.field);
            String id=DebrisTransmitter.key(request);
            String armed=stamp(h);
            boolean active=DebrisTransmitter.triggered(seed,.5f);
            var calls=new AtomicInteger();
            var host=CareerBoard.table(h.sector.getPersistentData(),DebrisTransmitter.TABLE);
            String reply=DebrisTransmitter.dispatch(host,id,request,"A",active,calls::incrementAndGet);
            DebrisTransmitter.apply(h.sector,reply);
            String expected=stamp(h);
            assertNotEquals(armed,expected);
            var absent=new SharedDebrisSalvageTest.World();
            Global.setSector(absent.sector);
            armSite(absent,site);
            var blank=absent.field.getEntity().getMemoryWithoutUpdate();
            blank.unset(SPECIAL);
            assertThrows(IllegalStateException.class,()->DebrisTransmitter.apply(absent.sector,reply));
            assertFalse(blank.contains(FLAG));
            assertNotEquals(expected,stamp(absent));
            assertNotEquals(armed,stamp(absent));

            var a=new SharedDebrisSalvageTest.World();
            Global.setSector(a.sector);
            armSite(a,site);
            var memory=a.field.getEntity().getMemoryWithoutUpdate();
            var lost=new DebrisWriteFence54Test.Lost<String>("");
            a.sector.getPersistentData().put(TABLE,lost);
            assertThrows(IllegalStateException.class,()->DebrisTransmitter.apply(a.sector,reply));
            assertTrue(lost.lost);
            assertFalse(memory.contains(SPECIAL));
            assertEquals(id,memory.get(FLAG));
            assertThrows(DebrisTransmitter.MissingReceipt.class,()->stamp(a));
            var xml=DebrisVisitColdTest.codec().toXML(new LinkedHashMap<>(Map.of(
                    "marker",memory.get(FLAG),"rows",new LinkedHashMap<>(lost),"seed",memory.getLong(MemFlags.SALVAGE_SEED))));
            var decoded=(Map<?,?>)DebrisVisitColdTest.codec().fromXML(xml);
            var cold=new SharedDebrisSalvageTest.World();
            cold.originalId=site;
            Global.setSector(cold.sector);
            CoopWorldIdentityRegistry.invalidate();
            var mem=cold.field.getEntity().getMemoryWithoutUpdate();
            mem.set(MemFlags.SALVAGE_SEED,decoded.get("seed"));
            mem.set(FLAG,decoded.get("marker"));
            cold.sector.getPersistentData().put(TABLE,decoded.get("rows"));
            assertThrows(DebrisTransmitter.MissingReceipt.class,()->stamp(cold));
            for(int replay=0;replay<2;replay++){
                assertEquals(reply,DebrisTransmitter.dispatch(host,id,request,"B",active,calls::incrementAndGet));
                DebrisTransmitter.apply(cold.sector,reply);
                assertEquals(expected,stamp(cold));
                assertEquals(Map.of(id,reply),cold.sector.getPersistentData().get(TABLE));
                assertEquals(active?1:0,calls.get());
            }
            System.out.println("N13 controlled site="+site+" active="+active+" calls="+calls+" receipt restored; no unmarked adoption");
        } finally {
            Global.setSector(sector);
            Global.setSettings(settings);
            CoopWorldIdentityRegistry.invalidate();
        }
    }
}
