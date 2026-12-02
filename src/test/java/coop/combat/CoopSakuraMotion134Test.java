package coop.combat;

import coop.config.CoopSakuraGuestRoute;
import coop.net.CoopNetService;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopSakuraMotion134Test {
    @Test void windowRespondsOnlyToAnUnusualGapAndExpires() {
        var window = new CoopSakuraMotionWindow();
        for (long at : new long[]{1000,1038,1076,1114}) {
            window.observe(at);
            assertEquals(0, window.seconds(at));
        }
        window.observe(1315);
        assertEquals(.12f, window.seconds(1315), .0001);
        window.observe(1315);
        assertEquals(.06f, window.seconds(1440), .0001);
        assertEquals(0, window.seconds(1565));
        window.observe(1910);
        assertEquals(.12f, window.seconds(1910), .0001);
        window.observe(4000);
        assertEquals(0, window.seconds(4000));
        window.observe(4040);
        window.observe(4500);
        window.reset();
        assertEquals(0, window.seconds(4500));
    }

    @Test void routeRequiresTheCurrentGuestEndpoint() {
        var net = new CoopNetService();
        String route = CoopSakuraGuestRoute.endpoint("127.0.0.1", 28400);
        try {
            assertFalse(net.matchesSakuraGuestRoute(route));
            net.connect("127.0.0.1",28400);
            assertTrue(net.matchesSakuraGuestRoute(route));
            assertFalse(net.matchesSakuraGuestRoute(null));
            assertFalse(net.matchesSakuraGuestRoute(CoopSakuraGuestRoute.endpoint("localhost",28400)));
            net.connect("127.0.0.1",28401);
            assertFalse(net.matchesSakuraGuestRoute(route));
            net.startHost(0);
            assertFalse(net.matchesSakuraGuestRoute(route));
        } finally { net.shutdown(); }
    }

    private static float remote(boolean sakura, long gap) {
        var f = new CoopCombatEngineReplicaTest.Fixture();
        f.ships.add(f.ship);
        var replica = new CoopCombatEngineReplica(f.engine,"guest", ignored -> {}, null, sakura);
        try {
            replica.offer(CoopD11AERuntimeTest.frame(7,0),1000);
            replica.advance(1000);
            replica.offer(CoopD11AERuntimeTest.frame(8,0),1038);
            replica.advance(1038);
            long now = 1038 + gap;
            replica.offer(CoopD11AERuntimeTest.frame(9,40),now);
            replica.advance(now);
            float first = f.location.x;
            assertEquals(123f, f.writes.get("setHitpoints"));
            for (int i=1; i<=100; i++) replica.advance(now + i * 16);
            assertEquals(40, f.location.x,.05);
            return first;
        } finally { replica.cleanup(); }
    }

    @Test void smoothStreamIsIdenticalAndLateRemoteCorrectionIsGentler() {
        assertEquals(remote(false,38), remote(true,38), 0);
        float original = remote(false,201);
        float sakura = remote(true,201);
        assertTrue(sakura > 0 && sakura < original);
        float longOriginal = remote(false,595), longSakura = remote(true,595);
        assertTrue(longSakura > 0 && longSakura < longOriginal);
        System.out.printf(java.util.Locale.ROOT,"remote first correction (40-unit offset) 201ms %.3f -> %.3f; 595ms %.3f -> %.3f%n",
                original,sakura,longOriginal,longSakura);
    }

    @Test void selfShipKeepsItsNativeLeadButTeleportsImmediately() {
        var window = new CoopSakuraMotionWindow();
        window.observe(1000); window.observe(1038); window.observe(1239);
        float standard = local(0);
        float sakura = local(window.seconds(1239));
        assertTrue(standard < sakura);
        assertEquals(118, sakura, .001);
        System.out.printf(java.util.Locale.ROOT,"self backward correction after 201ms gap %.3f -> %.3f units%n",118-standard,118-sakura);
    }

    @Test void extraTurnAllowanceIsDirectional() {
        assertTrue(turn(-20,0) < 0);
        assertEquals(0, turn(-20,.12f));
        assertEquals(turn(20,0),turn(20,.12f));
    }

    private static float turn(float angle,float extra) {
        var f = new CoopCombatEngineReplicaTest.Fixture();
        float[] facing = {0};
        var ship = (com.fs.starfarer.api.combat.ShipAPI)java.lang.reflect.Proxy.newProxyInstance(
                f.ship.getClass().getClassLoader(),new Class[]{com.fs.starfarer.api.combat.ShipAPI.class},(o,m,a)->switch(m.getName()){
                    case "getAngularVelocity" -> 100f;
                    case "getFacing" -> facing[0];
                    case "setFacing" -> { facing[0]=(float)a[0]; yield null; }
                    default -> m.invoke(f.ship,a);
                });
        var motion=new CoopCombatLocalMotion();
        motion.resume(CoopD11AYBaselineTest.sample(1,0,0,1000),1000);
        motion.applyContinuous(ship,CoopD11AYBaselineTest.sample(2,0,0,1201),
                new CoopCombatVisualMotion.Pose(0,0,angle),1201,false,0,extra);
        return facing[0];
    }

    private static float local(float extra) {
        var r = new CoopD11AVRuntimeTest.Rig();
        var motion = new CoopCombatLocalMotion();
        var start = CoopD11AYBaselineTest.sample(1,0,400,1000);
        motion.applyContinuous(r.ship,start,CoopD11AYBaselineTest.pose(0),1000,false,100,0);
        r.f.location.x=118;
        var next = CoopD11AYBaselineTest.sample(2,20,400,1239);
        motion.applyContinuous(r.ship,next,CoopD11AYBaselineTest.pose(20),1239,false,100,extra);
        float result = r.f.location.x;
        assertEquals(400,r.f.velocity.x);
        var blink = CoopD11AYBaselineTest.sample(3,1200,400,1277);
        motion.applyContinuous(r.ship,blink,CoopD11AYBaselineTest.pose(1200),1277,true,100,extra);
        assertEquals(1200,r.f.location.x);
        return result;
    }
}
