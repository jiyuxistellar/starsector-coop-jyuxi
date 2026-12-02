package coop.fleet;

import com.fs.starfarer.api.campaign.*;
import coop.testing.ProxyDefaults;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.function.BiFunction;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

class CoopPlayerObservers305Test {
    @AfterEach void clear() { CoopGuestMirrorHandle.clear(); }

    @Test void captureUsesInjectedSourcesAndOnlyReadsLegacyForAnEmptyLiveSet() {
        var loc=location("local",false); var a=fleet("A",loc); var legacy=fleet("legacy",loc);
        var liveReads=new java.util.concurrent.atomic.AtomicInteger();
        var legacyReads=new java.util.concurrent.atomic.AtomicInteger();
        var keyReads=new java.util.concurrent.atomic.AtomicInteger();
        var live=new java.util.concurrent.atomic.AtomicReference<Map<String,CampaignFleetAPI>>(Map.of("A",a));
        var capture=new CoopPlayerObserverCapture(()->{liveReads.incrementAndGet();return live.get();},
                ()->{legacyReads.incrementAndGet();return legacy;},
                location->{keyReads.incrementAndGet();assertSame(loc,location);return "verified-address";});
        assertEquals(List.of(a),capture.capture(sector(null)).fleets());
        assertEquals(1,liveReads.get());assertEquals(0,legacyReads.get());assertEquals(1,keyReads.get());
        live.set(Map.of());var snapshot=capture.capture(sector(null));
        assertEquals(List.of(legacy),snapshot.fleets());assertEquals(Set.of("verified-address"),snapshot.locationIds());
        assertEquals(2,liveReads.get());assertEquals(1,legacyReads.get());assertEquals(2,keyReads.get());
    }

    @SuppressWarnings("unchecked") static <T> T api(Class<T> type, BiFunction<String,Object[],Object> answers) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, (self,m,args) -> {
            if (m.getName().equals("equals")) return self == args[0];
            if (m.getName().equals("hashCode")) return System.identityHashCode(self);
            Object value = answers.apply(m.getName(),args);
            return value == null ? ProxyDefaults.defaultValue(m.getReturnType()) : value;
        });
    }
    static LocationAPI location(String id, boolean hyperspace) {
        return api(LocationAPI.class,(m,a) -> switch(m) {
            case "getId" -> id; case "isHyperspace" -> hyperspace; default -> null;
        });
    }
    static CampaignFleetAPI fleet(String id, LocationAPI location) {
        return api(CampaignFleetAPI.class,(m,a) -> switch(m) {
            case "getId" -> id; case "getContainingLocation" -> location;
            case "isAlive" -> true; default -> null;
        });
    }
    static CoopPlayerObserverSnapshot capture(SectorAPI sector) {
        return new CoopPlayerObserverCapture(CoopGuestMirrorHandle::allCurrent,
                CoopGuestMirrorHandle::current, coop.seed.CoopWorldIdentityRegistry::locationKey).capture(sector);
    }
    static SectorAPI sector(CampaignFleetAPI host) {
        return api(SectorAPI.class,(m,a) -> m.equals("getPlayerFleet") ? host : null);
    }

    @TestFactory Collection<DynamicTest> everyRemoteSeatContributesItsOwnLocation() {
        var tests = new ArrayList<DynamicTest>();
        for (int count : List.of(2,3,4)) tests.add(DynamicTest.dynamicTest(count+" player observers",() -> {
            CoopGuestMirrorHandle.clear();
            var host = fleet("H",location("H-system",false));
            var expected = new ArrayList<CampaignFleetAPI>(); expected.add(host);
            for (int i=1; i<count; i++) {
                var remote = fleet("P"+i,location("system-"+i,false));
                expected.add(remote); CoopGuestMirrorHandle.publish("P"+i,remote);
            }
            var snapshot = capture(sector(host));
            assertEquals(expected,snapshot.fleets());
            assertEquals(expected.subList(1,count),snapshot.remoteFleets());
            assertEquals(count,snapshot.locations().size());
            assertEquals(count,snapshot.orbitLocations().size());
            assertEquals(count,snapshot.locationIds().size());
        }));
        return tests;
    }

    @Test void removingFirstRemoteDoesNotRemoveOtherPlayers() {
        var loc = location("same",false);
        var h=fleet("H",loc); var a=fleet("A",loc); var b=fleet("B",loc); var c=fleet("C",loc);
        CoopGuestMirrorHandle.publish("A",a); CoopGuestMirrorHandle.publish("B",b); CoopGuestMirrorHandle.publish("C",c);
        CoopGuestMirrorHandle.clearIfSame("A",a);
        assertEquals(List.of(h,b,c),capture(sector(h)).fleets());
    }

    @Test void legacyMirrorAndMissingHostRemainSupported() {
        var a=fleet("A",location("legacy",false)); CoopGuestMirrorHandle.publish(a);
        assertEquals(List.of(a),capture(sector(null)).fleets());
        CoopGuestMirrorHandle.clear();
        assertTrue(capture(sector(null)).fleets().isEmpty());
    }

    @Test void selectionDoesNotReadEngineObjectsAndContainersAreImmutable() {
        var h = api(CampaignFleetAPI.class,(m,a) -> { throw new AssertionError("engine read in pure selection: "+m); });
        var a = api(CampaignFleetAPI.class,(m,v) -> { throw new AssertionError("engine read in pure selection: "+m); });
        var hostLocation=location("host",false); var anotherHandle=location("host",false);
        var hyper=location("hyper",true);
        var entries=new ArrayList<CoopPlayerObserverSnapshot.Entry>();
        entries.add(new CoopPlayerObserverSnapshot.Entry("A",a,anotherHandle,"host",false));
        entries.add(new CoopPlayerObserverSnapshot.Entry("duplicate",h,hyper,"hyper",true));
        var snapshot=CoopPlayerObserverSnapshot.select(new CoopPlayerObserverSnapshot.Entry("H",h,hostLocation,"host",false),entries);
        entries.clear();
        assertEquals(List.of(h,a),snapshot.fleets());
        assertEquals(List.of(hostLocation),snapshot.locations());
        assertEquals(List.of(hostLocation),snapshot.orbitLocations());
        assertThrows(UnsupportedOperationException.class,()->snapshot.fleets().clear());
        assertThrows(UnsupportedOperationException.class,()->snapshot.locationIds().clear());
    }

    @Test void hyperspaceParticipatesInMotionButNotOrbitSnapshots() {
        var loc=location("hyperspace",true); var h=fleet("H",loc);
        var snapshot=capture(sector(h));
        assertEquals(List.of(loc),snapshot.locations());
        assertFalse(snapshot.locationIds().isEmpty());
        assertTrue(snapshot.orbitLocations().isEmpty());
    }

    @Test void unreadableOrbitEligibilityDoesNotDiscardNpcMotionLocation() {
        var loc=api(LocationAPI.class,(m,a) -> {
            if (m.equals("getId")) return "modded-system";
            if (m.equals("isHyperspace")) throw new IllegalStateException("optional orbit API unavailable");
            return null;
        });
        var snapshot=capture(sector(fleet("H",loc)));
        assertEquals(List.of(loc),snapshot.locations());
        assertFalse(snapshot.locationIds().isEmpty());
        assertTrue(snapshot.orbitLocations().isEmpty());
    }
}
