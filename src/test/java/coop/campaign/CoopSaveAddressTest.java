package coop.campaign;

import coop.seed.CoopWorldIdentity;
import coop.testing.GraphWorld299;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopSaveAddressTest {
    @Test void differentNativeIdsForSamePlanetAndRealOwnershipChange() throws Exception {
        var input=GraphWorld299.minimal();
        input.getJSONArray("systems").getJSONObject(0).getJSONArray("planets").getJSONObject(1).put("id","other-world-local-id");
        var left=new GraphWorld299.World();
        var right=new GraphWorld299.World(input);
        var h=CoopWorldIdentity.capture(left.sector);
        var g=CoopWorldIdentity.capture(right.sector);
        assertEquals(h.fingerprint(),g.fingerprint());
        assertNotEquals(CoopAppliedWorld.events(left.sector),CoopAppliedWorld.events(right.sector));
        assertEquals(CoopAppliedWorld.events(left.sector,h),CoopAppliedWorld.events(right.sector,g));
        right.faction="pirates";
        assertNotEquals(CoopAppliedWorld.events(left.sector,h),CoopAppliedWorld.events(right.sector,g));
    }
    @Test void objectiveAcceptsNativeSignedClockButNotInvalidEffects() {
        long timestamp=new com.fs.starfarer.campaign.CampaignClock().getTimestamp();
        assertTrue(timestamp<0);
        var state=new CoopObjectiveCondition(4,timestamp,0,0,1.5f);
        assertEquals(state,CoopObjectiveCondition.decode(state.encode()));
        assertThrows(IllegalArgumentException.class,()->CoopObjectiveCondition.decode("4|-1|0|0|NaN"));
        assertThrows(IllegalArgumentException.class,()->CoopObjectiveCondition.decode("16|-1|0|0|2"));
    }

    @Test void indexedRoomIncludesBothNativeGateFlags() throws Exception {
        var graph=new GraphWorld299.World();
        var bits=new java.util.HashMap<String,Object>();
        var mem=coop.testing.ApiProxies.memory(bits);
        var f=coop.testing.ApiProxies.proxy(com.fs.starfarer.api.campaign.FactionAPI.class,(m,a)->"getId".equals(m)?"player":null);
        var s=(com.fs.starfarer.api.campaign.SectorAPI)java.lang.reflect.Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class[]{com.fs.starfarer.api.campaign.SectorAPI.class},(o,m,a)->switch(m.getName()){
                    case "getAllFactions" -> java.util.List.of(f);
                    case "getPlayerFaction" -> f;
                    case "getMemoryWithoutUpdate" -> mem;
                    default -> m.invoke(graph.sector,a);
                });
        var ix=CoopWorldIdentity.capture(s);
        var gs=new java.util.HashSet<Object>();var ws=new java.util.HashSet<Object>();
        for(int mask=0;mask<4;mask++) {
            mem.set(com.fs.starfarer.api.impl.campaign.GateEntityPlugin.GATES_ACTIVE,(mask&1)!=0);
            mem.set(com.fs.starfarer.api.impl.campaign.GateEntityPlugin.CAN_SCAN_GATES,(mask&2)!=0);
            var view=coop.net.CoopJson.parseObject(CoopAppliedWorld.capture(s,()->"stable",ix));
            assertNotNull(view.get("events.gates"));
            assertTrue(gs.add(view.get("events.gates")));assertTrue(ws.add(view.get("events")));
            assertEquals(view,coop.net.CoopJson.parseObject(CoopAppliedWorld.capture(s,()->"stable",ix)));
        }
        assertThrows(IllegalArgumentException.class,()->coop.compat.CoopNexCommandLedger.json(Boolean.FALSE));
    }
}
