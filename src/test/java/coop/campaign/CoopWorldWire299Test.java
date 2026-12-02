package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.PlanetAPI;
import coop.colony.CoopColonyManagement;
import coop.colony.CoopColonyRecovery;
import coop.colony.CoopColonySync;
import coop.colony.CoopRaidOutcomeSync;
import coop.net.CoopMessages;
import coop.seed.CoopWorldIdentity;
import coop.testing.ApiProxies;
import coop.testing.GraphWorld299;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

/**
 * EXTERNAL DRAFT ONLY, not executed by its author. Ten finite codec/index contract leaves using
 * audited S2 native-save primitives. The helper's generated markets are API scaffolding, not a
 * native save/defeat/asset-restoration replay. Recovery's authority/commit behavior belongs to the
 * existing Recovery suite; these tests exercise its real message factory and nested wire DTOs.
 * INTERACTION is deliberately omitted: production's holder-key path bypasses this codec.
 */
class CoopWorldWire299Test {
    private static final String SESSION="wire299-session", ACTOR="wire299-actor";
    private static final String WORLD_KEY="worldKey-kept-verbatim", NONCE="nonce|299\\retry";
    private static com.fs.starfarer.api.SettingsAPI priorSettings;
    private static com.fs.starfarer.api.campaign.SectorAPI priorSector;
    private static GraphWorld299.World host, guest;
    private static CoopWorldIdentity.Index hi, gi;
    private static CoopWorldWire299.Index h, g;
    private static PlanetAPI hp, gp;

    @BeforeAll static void loadRealPrimitiveWorlds() throws Exception {
        priorSector=Global.getSector();priorSettings=Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
        host=new GraphWorld299.World(GraphWorld299.fixture("S2-H-current"));
        guest=new GraphWorld299.World(GraphWorld299.fixture("S2-G-current"));
        hi=CoopWorldIdentity.capture(host.sector);gi=CoopWorldIdentity.capture(guest.sector);
        h=adapt(hi);g=adapt(gi);
        gp=guest.bodies.stream().filter(p->p.getStarSystem().getId().equals("dagon")
                && p.getTypeId().equals("water")).findFirst().orElseThrow();
        hp=(PlanetAPI)hi.entity(gi.entityKey(gp));
        assertNotEquals(gp.getId(),hp.getId(),"Supplied Dagon native IDs really drift");
        assertEquals(937,guest.bodies.size());assertEquals(937,host.bodies.size());
    }

    @AfterAll static void clearGlobals() {Global.setSector(priorSector);Global.setSettings(priorSettings);}

    @Test void all743RealNativeDifferencesAnd194StableBodiesRoundTripByPhysicalAddress() {
        assertEquals(gi.bodyKeys(),hi.bodyKeys());
        int changed=0,stable=0;
        for(var nativeGuest:guest.bodies) {
            String wireId=gi.entityKey(nativeGuest);
            var nativeHost=hi.entity(wireId);
            if(nativeGuest.getId().equals(nativeHost.getId()))stable++;else changed++;
            var original=stamp(CoopMessages.worldDelta(SESSION,71,1700000000123L,
                    nativeGuest.getId(),"SURVEY",false,"{\"survey\":\"FULL\"}",ACTOR));
            var wire=CoopWorldWire299.outbound(original,g);
            assertEquals(wireId,CoopMessages.payload(wire).requiredString("entityId"));
            var localHost=CoopWorldWire299.inbound(wire,h);
            assertEquals(nativeHost.getId(),CoopMessages.payload(localHost).requiredString("entityId"));
            assertSame(nativeHost,host.sector.getEntityById(nativeHost.getId()));
            assertEquals(Objects.requireNonNull(nativeGuest.getTypeId()),((PlanetAPI)nativeHost).getTypeId());
            assertMessageEquals(original,returnToGuest(localHost));
            assertBusinessEquals(original,localHost,"entityId");
        }
        assertEquals(743,changed);assertEquals(194,stable);
    }

    @Test void dagonLiveStateAndResultPreserveRecoveryMetadataAndMatchNestedMarketTarget() {
        for(String action:List.of("LIVE","STATE","RESULT")) {
            var snapshot=new CoopColonyRecovery.Snapshot(event(gp),management(market(gp)));
            var original=stamp(CoopColonyRecovery.message(CoopMessages.Type.COLONY_FOUNDED,
                    SESSION,92,1700000000222L,action,WORLD_KEY,17,16,NONCE,snapshot,
                    action.equals("RESULT")?"STALE_REVISION":""));
            // Business strings can contain ID-looking text; only typed addresses may change.
            original=extra(original,"opaqueExtra",gp.getId()+"|~cb3:opaque-not-an-address");
            var wire=CoopWorldWire299.outbound(original,g);
            var wp=CoopMessages.payload(wire);
            var we=CoopColonySync.decode(wp.requiredString("colony"));
            var wm=CoopColonyManagement.decode(wp.requiredString("mgmt"));
            assertEquals(gi.entityKey(gp),we.planetId());
            assertEquals(gi.marketKey(gp.getMarket()),we.marketId());
            assertEquals(we.marketId(),wm.marketId());
            var local=CoopWorldWire299.inbound(wire,h);
            var p=CoopMessages.payload(local);
            var e=CoopColonySync.decode(p.requiredString("colony"));
            var m=CoopColonyManagement.decode(p.requiredString("mgmt"));
            assertEquals(withIds(event(gp),hp.getId(),market(hp)),e);
            assertEquals(withMarket(management(market(gp)),market(hp)),m);
            assertSame(hp,hi.entity(we.planetId()));
            assertSame(hp,hi.market(we.marketId()).getPrimaryEntity());
            assertEquals(e.marketId(),m.marketId());
            assertEquals(action,p.requiredString("colonyRecovery"));
            assertEquals(WORLD_KEY,p.requiredString("worldKey"));
            assertEquals(NONCE,p.requiredString("nonce"));
            assertEquals(17,p.optionalLong("revision",-1));
            assertEquals(16,p.optionalLong("baseRevision",-1));
            assertBusinessEquals(original,local,"colony","mgmt");
            assertMessageEquals(original,returnToGuest(local));
        }
    }

    @Test void abandonmentKeepsExplicitEmptyManagementAndOriginalRecoveryFields() {
        var e=CoopColonySync.Event.abandoned("event:abandon",ACTOR,gp.getId(),market(gp));
        var original=stamp(CoopColonyRecovery.message(CoopMessages.Type.COLONY_ABANDONED,
                SESSION,93,1700000000223L,"STATE",WORLD_KEY,18,17,NONCE,
                new CoopColonyRecovery.Snapshot(e,null),""));
        var local=toHost(original);
        assertEquals("",CoopMessages.payload(local).requiredString("mgmt"));
        assertEquals(withIds(e,hp.getId(),market(hp)),CoopColonySync.decode(
                CoopMessages.payload(local).requiredString("colony")));
        assertBusinessEquals(original,local,"colony");
        assertMessageEquals(original,returnToGuest(local));
    }

    @Test void standaloneManagementPreservesIndustryItemsQueueOrderAndActor() {
        var original=stamp(CoopMessages.colonyMgmt(SESSION,94,1700000000224L,
                management(market(gp)).encode()));
        var local=toHost(original);
        var state=CoopColonyManagement.decode(CoopMessages.payload(local).requiredString("mgmt"));
        assertEquals(withMarket(management(market(gp)),market(hp)),state);
        assertMessageEquals(original,returnToGuest(local));
    }

    @Test void marketOpenSnapshotAndTransactionKeepStockDetailAndPrismHistoryOpaque() {
        String opaque="ID "+gp.getId()+" / market "+market(gp)+" / \\ | \n \"quoted\"";
        var examples=List.of(
                CoopMessages.marketOpen(SESSION,101,1700000000301L,market(gp),"storage",ACTOR),
                CoopMessages.withMarketPrismHistory(CoopMessages.marketSnapshot(SESSION,102,
                        1700000000302L,market(gp),"storage",3,opaque),opaque),
                CoopMessages.marketTxn(SESSION,103,1700000000303L,market(gp),"open_market",
                        "SHIP","test_ship",2,12345.5f,ACTOR,opaque));
        for(var example:examples) {
            var original=stamp(example);var local=toHost(original);
            assertEquals(market(hp),CoopMessages.payload(local).requiredString("marketId"));
            assertBusinessEquals(original,local,"marketId");
            assertMessageEquals(original,returnToGuest(local));
        }
    }

    @Test void surveyRuinsAndMarketDeltasMapOnlyTypedTargetsAndKeepBusinessStateJson() {
        for(String kind:List.of("SURVEY","RUINS_EXPLORED","GATE_ACTIVATED","DECIV","STORAGE_UNLOCK")) {
            boolean marketKind=kind.equals("DECIV")||kind.equals("STORAGE_UNLOCK");
            String state="{\"value\":3,\"rawBusinessId\":\""+gp.getId()+"\"}";
            var original=stamp(CoopMessages.worldDelta(SESSION,104,1700000000304L,
                    marketKind?market(gp):gp.getId(),kind,true,state,ACTOR));
            var local=toHost(original);
            assertEquals(marketKind?market(hp):hp.getId(),
                    CoopMessages.payload(local).requiredString("entityId"));
            assertBusinessEquals(original,local,"entityId");
            assertEquals(state,CoopMessages.payload(local).requiredString("newStateJson"));
            assertMessageEquals(original,returnToGuest(local));
        }
    }

    @Test void allFourRaidOutcomeKindsKeepEffectsItemsDisruptionAndDeficits() {
        for(var kind:CoopRaidOutcomeSync.Kind.values()) {
            var outcome=new CoopRaidOutcomeSync.Outcome("raid:299",kind,market(gp),ACTOR,
                    5,3,"reason | with\\escape\nand newline",kind.isBombardment(),true,false,
                    List.of(new CoopRaidOutcomeSync.IndustryState("heavyindustry",42.5f,
                            "alpha_core","corrupted_nanoforge","opaque:"+gp.getId())),
                    List.of(new CoopRaidOutcomeSync.CommodityDeficit("supplies",12)));
            var original=stamp(CoopMessages.raidResult(SESSION,105,1700000000305L,outcome.encode()));
            var local=toHost(original);
            var applied=CoopRaidOutcomeSync.decode(CoopMessages.payload(local).requiredString("outcome"));
            assertEquals(new CoopRaidOutcomeSync.Outcome(outcome.outcomeId(),kind,market(hp),
                    outcome.actingPlayerId(),outcome.marketSize(),outcome.unrestPenalty(),
                    outcome.unrestReason(),outcome.pollutionAdded(),outcome.solarArrayRemoved(),
                    outcome.decivilized(),outcome.industries(),outcome.deficits()),applied);
            assertMessageEquals(original,returnToGuest(local));
        }
    }

    @Test void coreHiddenBaseAndExplicitRuntimeNamespacesRemainUntouched() {
        assertEquals(host.coreMarket.getId(),guest.coreMarket.getId());
        for(String marketId:List.of(host.coreMarket.getId(),"hidden-base-host-market")) {
            var original=stamp(CoopMessages.marketSnapshot(SESSION,106,1700000000306L,
                    marketId,"open_market",1,"opaque stock"));
            assertSame(original,CoopWorldWire299.outbound(original,g));
            assertSame(original,CoopWorldWire299.inbound(original,h));
        }
        var runtime=stamp(CoopMessages.worldDelta(SESSION,107,1700000000307L,
                "coop:runtime:salvage:299","SALVAGE",true,"{\"consumed\":true}",ACTOR));
        assertSame(runtime,CoopWorldWire299.outbound(runtime,g));
        assertSame(runtime,CoopWorldWire299.inbound(runtime,h));
    }

    @Test void unresolvedReservedWrongNamespaceAndIndexedRawPacketsRejectWithoutMutation() {
        var savedBefore=new LinkedHashMap<>(host.saved);
        String fingerprintBefore=hi.fingerprint();
        for(String bad:List.of("~cb3:unknown","~cm3:wrong-entity-namespace",hp.getId())) {
            var forged=stamp(CoopMessages.worldDelta(SESSION,108,1700000000308L,
                    bad,"SURVEY",false,"{\"survey\":\"FULL\"}",ACTOR));
            String payloadBefore=forged.payloadJson();
            assertThrows(IllegalArgumentException.class,()->CoopWorldWire299.inbound(forged,h));
            assertEquals(payloadBefore,forged.payloadJson());
        }
        var wire=CoopWorldWire299.outbound(stamp(CoopColonyRecovery.message(
                CoopMessages.Type.COLONY_FOUNDED,SESSION,109,1700000000309L,"LIVE",WORLD_KEY,
                0,16,NONCE,new CoopColonyRecovery.Snapshot(event(gp),management(market(gp))),"")),g);
        // A mismatched nested management target rejects the complete pair before any apply.
        var unknownMgmt=management("~cm3:unknown");
        var mismatched=replace(wire,"mgmt",unknownMgmt.encode());
        assertThrows(IllegalArgumentException.class,()->CoopWorldWire299.inbound(mismatched,h));
        assertEquals(savedBefore,host.saved);
        assertEquals(fingerprintBefore,hi.fingerprint());
        assertEquals(gp.getId(),guest.sector.getEntityById(gp.getId()).getId());
        // Known local indexed raw IDs are rejected. Unknown runtime IDs are a separate intentional
        // namespace; this test does not claim an arbitrary foreign raw string can be recognized.
    }

    @Test void duplicateNativeSystemIdsUseObjectCapturedStableLocationsThroughIngress() {
        var duplicates=guest.systems.stream().collect(Collectors.groupingBy(s->s.getId())).values()
                .stream().filter(s->s.size()>1).findFirst().orElseThrow();
        assertEquals(2,duplicates.size());
        String first=null;
        for(var system:duplicates) {
            String key=gi.locationKey(system);
            assertTrue(key.startsWith(CoopWorldIdentity.SYSTEM_PREFIX));
            if(first==null)first=key;else assertNotEquals(first,key);
            var original=stamp(CoopMessages.orbitSnapshot(SESSION,110,1700000000310L,key,""));
            var wire=CoopWorldWire299.outbound(original,g);
            var local=CoopWorldWire299.inbound(wire,h);
            assertEquals(key,CoopMessages.payload(local).requiredString("locationId"));
            var resolved=hi.location(key);
            assertEquals(system.getId(),resolved.getId());
            assertEquals(system.getHyperspaceAnchor().getLocation(),
                    ((com.fs.starfarer.api.campaign.StarSystemAPI)resolved).getHyperspaceAnchor().getLocation());
            assertMessageEquals(original,returnToGuest(local));
        }
        String ambiguous=duplicates.get(0).getId();
        var raw=stamp(CoopMessages.orbitSnapshot(SESSION,111,1700000000311L,ambiguous,""));
        assertThrows(IllegalArgumentException.class,()->CoopWorldWire299.outbound(raw,g));
        assertThrows(IllegalArgumentException.class,()->CoopWorldWire299.inbound(raw,h));
    }

    private static CoopWorldWire299.Index adapt(CoopWorldIdentity.Index index) {
        return new CoopWorldWire299.Index() {
            public String toWireEntity(String id){return index.toWireEntity(id);}
            public String toLocalEntity(String id){return index.toLocalEntity(id);}
            public String toWireMarket(String id){return index.toWireMarket(id);}
            public String toLocalMarket(String id){return index.toLocalMarket(id);}
            public String toWireLocation(String id){return index.toWireLocation(id);}
            public String toLocalLocation(String id){return index.toLocalLocation(id);}
        };
    }
    private static String market(PlanetAPI planet){return planet.getMarket().getId();}
    private static CoopMessages.Message stamp(CoopMessages.Message m){return m.withSenderId(ACTOR);}
    private static CoopMessages.Message toHost(CoopMessages.Message m){return CoopWorldWire299.inbound(CoopWorldWire299.outbound(m,g),h);}
    private static CoopMessages.Message returnToGuest(CoopMessages.Message m){return CoopWorldWire299.inbound(CoopWorldWire299.outbound(m,h),g);}
    private static void assertMessageEquals(CoopMessages.Message expected,CoopMessages.Message actual) {
        assertEquals(expected.type(),actual.type());assertEquals(expected.sessionId(),actual.sessionId());
        assertEquals(expected.seq(),actual.seq());assertEquals(expected.sentAtMillis(),actual.sentAtMillis());
        assertEquals(expected.senderId(),actual.senderId());
        assertEquals(CoopMessages.payload(expected).raw(),CoopMessages.payload(actual).raw());
    }
    private static void assertBusinessEquals(CoopMessages.Message expected,CoopMessages.Message actual,String... addressFields) {
        var a=new LinkedHashMap<>(CoopMessages.payload(expected).raw());
        var b=new LinkedHashMap<>(CoopMessages.payload(actual).raw());
        for(String field:addressFields){a.remove(field);b.remove(field);}
        assertEquals(a,b);assertEquals(expected.type(),actual.type());
        assertEquals(expected.sessionId(),actual.sessionId());assertEquals(expected.seq(),actual.seq());
        assertEquals(expected.sentAtMillis(),actual.sentAtMillis());assertEquals(expected.senderId(),actual.senderId());
    }
    private static CoopMessages.Message extra(CoopMessages.Message source,String key,String value) {
        return new CoopMessages.Message(source.type(),source.sessionId(),source.seq(),source.sentAtMillis(),
                source.payloadJson().substring(0,source.payloadJson().length()-1)+",\""+key+"\":\""
                        +coop.net.CoopJson.escape(value)+"\"}",source.senderId());
    }
    private static CoopMessages.Message replace(CoopMessages.Message source,String key,String value) {
        var values=new LinkedHashMap<>(CoopMessages.payload(source).raw());values.put(key,value);
        var out=new StringBuilder("{");boolean first=true;
        for(var e:values.entrySet()) {
            if(!first)out.append(',');first=false;
            out.append('"').append(coop.net.CoopJson.escape(e.getKey())).append("\":");
            Object v=e.getValue();
            if(v instanceof Number||v instanceof Boolean)out.append(v);
            else out.append('"').append(coop.net.CoopJson.escape(Objects.toString(v,""))).append('"');
        }
        out.append('}');return new CoopMessages.Message(source.type(),source.sessionId(),source.seq(),
                source.sentAtMillis(),out.toString(),source.senderId());
    }
    private static CoopColonySync.Event event(PlanetAPI planet) {
        return new CoopColonySync.Event("event:299",CoopColonySync.Kind.FOUNDED,planet.getId(),
                market(planet),ACTOR,"name|keeps-native:"+gp.getId(),"player",3,true,"FULL",true,
                List.of(new CoopColonySync.ConditionState("farmland_rich",true),
                        new CoopColonySync.ConditionState("ore_sparse",false)),
                List.of("population","spaceport"),List.of("storage","open_market"),queue());
    }
    private static List<CoopColonyManagement.QueueItem> queue() {
        return List.of(new CoopColonyManagement.QueueItem("spaceport",75000),
                new CoopColonyManagement.QueueItem("grounddefenses",150000));
    }
    private static CoopColonyManagement.State management(String market) {
        return new CoopColonyManagement.State("management:299",market,ACTOR,true,false,true,false,
                List.of(new CoopColonyManagement.IndustryState("heavyindustry","alpha_core",true,
                        CoopColonyManagement.BuildState.NONE,"","corrupted_nanoforge","keep:"+gp.getId())),queue());
    }
    private static CoopColonySync.Event withIds(CoopColonySync.Event e,String body,String market) {
        return new CoopColonySync.Event(e.eventId(),e.kind(),body,market,e.actingPlayerId(),e.name(),
                e.factionId(),e.size(),e.freePort(),e.surveyLevel(),e.storageUnlocked(),e.conditions(),
                e.industries(),e.submarkets(),e.queue());
    }
    private static CoopColonyManagement.State withMarket(CoopColonyManagement.State s,String market) {
        return new CoopColonyManagement.State(s.reportId(),market,s.actingPlayerId(),s.freePort(),
                s.immigrationClosed(),s.immigrationIncentives(),s.useStockpilesForShortages(),s.industries(),s.queue());
    }
}
