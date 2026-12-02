package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin;
import coop.net.CoopMessageTransport;
import coop.session.CoopSessionState;
import java.util.*;
import org.junit.jupiter.api.Test;
import static coop.testing.ApiProxies.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopMarketRestock305Test {
    @Test void repeatedPinsAndSaveKeepEachPlayersDebtAndRepayExactlyOnce() {
        var d=new CoopMarketRestockDeferral();var plugins=new ArrayList<BaseSubmarketPlugin>();
        for(int i=0;i<4;i++) {
            var p=new BaseSubmarketPlugin();p.setSinceLastCargoUpdate(i+1);plugins.add(p);
            assertFalse(d.pinHeld("M"+i));d.hold("M"+i,List.of(p));
            p.setSinceLastCargoUpdate(2);assertTrue(d.pinHeld("M"+i));
        }
        d.beforeSave();
        for(int i=0;i<4;i++) {
            assertEquals(i+3,plugins.get(i).getSinceLastCargoUpdate());
            assertTrue(d.pinHeld("M"+i));
            assertEquals(i+3,plugins.get(i).getSinceLastCargoUpdate(),"save pause cannot pin or add time");
        }
        d.afterSave();assertEquals(Set.of("M1","M2","M3"),d.releaseExcept(Set.of("M0")));
        assertTrue(d.isHeld("M0"));
        d.releaseExcept(Set.of());assertTrue(d.releaseExcept(Set.of()).isEmpty());
        for(int i=0;i<4;i++) assertEquals(i+3,plugins.get(i).getSinceLastCargoUpdate());
    }

    @Test void coordinatorPinsExistingLeaseWithoutAnyMarketLookup() throws Exception {
        SectorAPI old=Global.getSector();
        try {
            var session=new CoopSessionState();session.startHost("H");
            var port=(CoopMessageTransport)java.lang.reflect.Proxy.newProxyInstance(
                    CoopMessageTransport.class.getClassLoader(),new Class[]{CoopMessageTransport.class},
                    (p,m,a)->coop.testing.ProxyDefaults.defaultValue(m.getReturnType()));
            var r=new CoopCampaignReplicator(port,session,()->1000L);
            var d=((CoopCampaignMarketSession<?>)coop.testing.OwnedState.get(r,"marketSession")).restock();
            var p=new BaseSubmarketPlugin();p.setSinceLastCargoUpdate(3);d.hold("held",List.of(p));
            p.setSinceLastCargoUpdate(2);
            Global.setSector((SectorAPI)java.lang.reflect.Proxy.newProxyInstance(SectorAPI.class.getClassLoader(),new Class[]{SectorAPI.class},
                    (self,m,a)->{throw new AssertionError("held-market frame must not read world: "+m.getName());}));
            r.syncTradingMarkets(Set.of("held"));assertEquals(0,p.getSinceLastCargoUpdate());
            d.releaseExcept(Set.of());assertEquals(5,p.getSinceLastCargoUpdate());
        } finally { Global.setSector(old); }
    }
}
