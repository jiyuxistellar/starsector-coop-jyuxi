package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignTerrainAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.fleet.MutableFleetStatsAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import com.fs.starfarer.api.impl.campaign.abilities.GenerateSlipsurgeAbility.SlipsurgeEffectScript;
import com.fs.starfarer.api.impl.campaign.abilities.ReversePolarityToggle;
import com.fs.starfarer.api.impl.campaign.ids.Terrain;
import com.fs.starfarer.api.impl.campaign.velfield.SlipstreamTerrainPlugin2;
import com.fs.starfarer.api.impl.campaign.velfield.SlipstreamTerrainPlugin2.SlipstreamParams2;
import com.fs.starfarer.api.util.DynamicStatsAPI;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerSlipsurgesTest {
    @Test void anOriginalGuestLaneAcceleratesEachSeatAndExpiresExactlyOnce() {
        var prior = Global.getSector();
        var settings = Global.getSettings();
        var sprite = proxy(SpriteAPI.class,(method,args)->method.equals("getWidth") || method.equals("getHeight") ? 64f : null);
        Global.setSettings(proxy(SettingsAPI.class,(method,args)->switch (method) {
            case "getColor" -> java.awt.Color.WHITE;
            case "getSprite" -> sprite;
            case "getBaseTravelSpeed", "getSpeedPerBurnLevel" -> 2f;
            case "getAngleInDegreesFast" -> {
                var from=(Vector2f)args[0];
                var to=(Vector2f)args[1];
                yield (float)Math.toDegrees(Math.atan2(to.y-from.y,to.x-from.x));
            }
            default -> null;
        }));
        try {
            var authority = new Space();
            Global.setSector(authority.sector);
            var host = new CareerSlipsurges(authority.sector,"H");
            var original = authority.naturalLane();
            original.despawn(.2f,.15f,new Random(19));
            var visitor = proxy(CampaignFleetAPI.class,(method,args)->switch (method) {
                case "getScripts" -> List.of(new SlipsurgeEffectScript(null,original));
                case "isAlive" -> true;
                case "getContainingLocation" -> authority.hyperspace;
                default -> null;
            });
            CoopGuestMirrorHandle.publish("A",visitor);
            var wire = host.snapshot(Map.of("surgeVersion",1));
            assertEquals(1,((List<?>)wire.get("lanes")).size());
            assertEquals("A",((List<?>)((List<?>)wire.get("lanes")).get(0)).get(1));
            Transit expected = authority.ride(original,false);
            Transit reverse = authority.ride(original,true);
            assertTrue(expected.velocity().x>0f);
            assertTrue(reverse.velocity().x<0f, () -> "forward=" + expected + " reverse=" + reverse);
            authority.terrain.clear();
            var expired = host.snapshot(Map.of("surgeVersion",2));
            assertEquals(List.of(),expired.get("lanes"));

            for (String observer:List.of("B","C")) {
                var replica = new Space();
                Global.setSector(replica.sector);
                var originalNatural = replica.naturalLane();
                var client = new CareerSlipsurges(replica.sector,observer);
                client.apply("lease",wire);
                client.apply("lease",wire);
                assertEquals(2,replica.terrain.size());
                var received = (SlipstreamTerrainPlugin2)replica.terrain.get(1).getPlugin();
                assertNotSame(original,received);
                assertEquals(original.getSegments().stream().map(part->part.loc).toList(),received.getSegments().stream().map(part->part.loc).toList());
                assertTransit(expected,replica.ride(received,false));
                assertTransit(reverse,replica.ride(received,true));
                client.apply("lease",expired);
                client.apply("lease",wire);
                assertEquals(List.of(originalNatural.getEntity()),replica.terrain);

                client.apply("restored-lease",wire);
                assertEquals(2,replica.terrain.size());
                assertTransit(expected,replica.ride((SlipstreamTerrainPlugin2)replica.terrain.get(1).getPlugin(),false));
            }
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSettings(settings);
            Global.setSector(prior);
        }
    }

    private record Transit(Vector2f velocity, int frames) {}

    private static void assertTransit(Transit expected,Transit actual) {
        assertEquals(expected.velocity().x,actual.velocity().x,.001f);
        assertEquals(expected.velocity().y,actual.velocity().y,.001f);
        assertEquals(expected.frames(),actual.frames());
    }

    private static final class Space {
        final List<CampaignTerrainAPI> terrain = new ArrayList<>();
        final LocationAPI hyperspace = proxy(LocationAPI.class,(method,args)->switch (method) {
            case "getId" -> "hyperspace";
            case "isHyperspace" -> true;
            case "getEntitiesWithTag" -> terrain.stream().filter(entity->entity.hasTag((String)args[0])).toList();
            case "getTerrainCopy" -> List.copyOf(terrain);
            case "addTerrain" -> terrain((String)args[0],(SlipstreamParams2)args[1]);
            case "removeEntity" -> {terrain.remove(args[0]);yield null;}
            default -> null;
        });
        final CampaignClockAPI clock = proxy(CampaignClockAPI.class,(method,args)->"getSecondsPerDay".equals(method)?1f:null);
        final SectorAPI sector = proxy(SectorAPI.class,(method,args)->switch (method) {
            case "getHyperspace" -> hyperspace;
            case "getClock" -> clock;
            default -> null;
        });

        private CampaignTerrainAPI terrain(String type, SlipstreamParams2 cfg) {
            var plugin = new SlipstreamTerrainPlugin2();
            var flags = ApiProxies.memory(new HashMap<>());
            var tags = new HashSet<String>();
            var position = new Vector2f();
            String id = "slipstream-"+(terrain.size()+1);
            var token = proxy(CampaignTerrainAPI.class,(method,args)->switch (method) {
                case "getPlugin" -> plugin;
                case "getId" -> id;
                case "getLocation" -> position;
                case "setLocation" -> {position.set((Float)args[0],(Float)args[1]);yield null;}
                case "getContainingLocation" -> hyperspace;
                case "getMemoryWithoutUpdate" -> flags;
                case "isAlive" -> true;
                case "hasTag" -> tags.contains(args[0]);
                case "addTag" -> {tags.add((String)args[0]);yield null;}
                case "removeTag" -> {tags.remove(args[0]);yield null;}
                default -> null;
            });
            plugin.init(type,token,cfg);
            terrain.add(token);
            return token;
        }

        SlipstreamTerrainPlugin2 naturalLane() {
            var cfg = new SlipstreamParams2();
            cfg.burnLevel=450;
            cfg.maxBurnLevelForTextureScroll=45;
            cfg.minSpeed=70f;
            cfg.maxSpeed=99f;
            cfg.accelerationMult=25f;
            cfg.lineLengthFractionOfSpeed=2f;
            cfg.widthForMaxSpeed=400f;
            cfg.widthForMaxSpeedMinMult=.34f;
            cfg.baseWidth=600f;
            cfg.slowDownInWiderSections=true;
            cfg.forceNoWindVisualEffectOnFleets=true;
            var lane = (SlipstreamTerrainPlugin2)terrain(Terrain.SLIPSTREAM,cfg).getPlugin();
            for (int x=0;x<=1600;x+=200)lane.addSegment(new Vector2f(x,0f),600f);
            lane.recomputeIfNeeded();
            lane.getSegments().forEach(segment -> {
                segment.bMult=1f;
                segment.fader.setBrightness(1f);
            });
            return lane;
        }

        Transit ride(SlipstreamTerrainPlugin2 lane,boolean reverse) {
            var flags = ApiProxies.memory(new HashMap<>(Map.of(ReversePolarityToggle.REVERSED_POLARITY,reverse,
                    ReversePolarityToggle.POLARITY_SPEED_MULT,ReversePolarityToggle.SLIPSTREAM_SPEED_MULT)));
            var data = proxy(FleetDataAPI.class,(method,args)->"getBurnLevel".equals(method) || "getMinBurnLevel".equals(method)?6f:null);
            var dynamic = proxy(DynamicStatsAPI.class,(method,args)->"getStat".equals(method)?new MutableStat(0f):null);
            var stats = proxy(MutableFleetStatsAPI.class,(method,args)->"getDynamic".equals(method)?dynamic:null);
            var velocity = new Vector2f();
            var place = new Vector2f(reverse ? 1_250f : 350f,0f);
            SectorEntityToken fleet = proxy(CampaignFleetAPI.class,(method,args)->switch (method) {
                case "getId" -> "traveler";
                case "getContainingLocation" -> hyperspace;
                case "getLocation" -> place;
                case "getMemoryWithoutUpdate" -> flags;
                case "getVelocity" -> velocity;
                case "setVelocity" -> {velocity.set((Float)args[0],(Float)args[1]);yield null;}
                case "getFleetData" -> data;
                case "getStats" -> stats;
                case "getTravelSpeed" -> 10f;
                default -> null;
            });
            assertNotNull(lane.getLengthAndWidthFractionWithinStream(place));
            assertEquals(reverse,com.fs.starfarer.api.util.Misc.isReversePolarity(fleet));
            assertEquals(.75f,flags.getFloat(ReversePolarityToggle.POLARITY_SPEED_MULT));
            float frameTime = .02f;
            lane.applyEffect(fleet,frameTime);
            var initial = new Vector2f(velocity);
            for (int frame=1;frame<=500;frame++) {
                place.translate(velocity.x*frameTime,velocity.y*frameTime);
                if (reverse ? place.x<=350f : place.x>=1_250f) return new Transit(initial,frame);
                lane.applyEffect(fleet,frameTime);
            }
            throw new AssertionError("original lane did not carry the fleet between the test points");
        }
    }
}
