package coop.fleet;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import coop.net.*;
import coop.session.*;
import java.lang.reflect.Method;
import java.util.*;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static coop.fleet.CoopPlayerObservers305Test.api;
import static org.junit.jupiter.api.Assertions.*;

/** Finite business output checks: real sender/codec, interface-only world, no renderer or sockets. */
class CoopNpcMotionObservers305Test {
    @AfterEach void clear() { CoopGuestMirrorHandle.clear(); }

    @TestFactory Collection<DynamicTest> everyPlayerSystemReceivesNpcMotion() {
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4)) tests.add(DynamicTest.dynamicTest(count+"p actual motion output",()->{
            CoopGuestMirrorHandle.clear();
            var world=new World(count);
            var session=new CoopSessionState(); session.startHost("H");
            for(int i=1;i<count;i++) {
                session.hostAcceptGuest(new CoopPlayerInfo("P"+i,"P"+i),3);
                session.hostAcceptHandshakeForPeer("P"+i);
                CoopGuestMirrorHandle.publish("P"+i,world.players.get(i));
            }
            var sent=new ArrayList<String>();
            var transport=api(CoopMessageTransport.class,(m,a)->null);
            var replicator=new CoopNpcFleetReplicator(transport,session,()->1000L,new CoopStreamClock(),sent::add);
            Method send=CoopNpcFleetReplicator.class.getDeclaredMethod("sendMotion",SectorAPI.class,long.class);
            send.setAccessible(true); send.invoke(replicator,world.sector,1000L);
            var ids=new LinkedHashSet<String>();
            for(String raw:sent) for(var section:CoopMessages.parseDatagram(raw).sections())
                for(var motion:CoopNpcFleetMotion.decodeSection(section.body(),null)) ids.add(motion.coopFleetId());
            var expected=new LinkedHashSet<String>();
            for(int i=0;i<count;i++) expected.add("npc-"+i);
            assertEquals(expected,ids,"NPC output must include B/C systems and exclude player mirrors");
        }));
        return tests;
    }

    static final class World {
        final List<LocationAPI> locations=new ArrayList<>();
        final List<CampaignFleetAPI> players=new ArrayList<>();
        final List<CampaignFleetAPI> npcs=new ArrayList<>();
        final SectorAPI sector;
        World(int count) {
            for(int i=0;i<count;i++) {
                int index=i;
                var loc=api(LocationAPI.class,(m,a)->switch(m){
                    case "getId"->"system-"+index;
                    case "getFleets"->new ArrayList<>(List.of(players.get(index),npcs.get(index)));
                    default->null;
                });
                locations.add(loc); players.add(fleet("P"+i,loc,true)); npcs.add(fleet("npc-"+i,loc,false));
            }
            sector=api(SectorAPI.class,(m,a)->switch(m){
                case "getPlayerFleet"->players.get(0);
                case "getCurrentLocation"->locations.get(0);
                case "getAllLocations"->new ArrayList<>(locations);
                default->null;
            });
        }
        static CampaignFleetAPI fleet(String id,LocationAPI loc,boolean player) {
            var memory=api(MemoryAPI.class,(m,a)->switch(m){
                case "contains","getBoolean"->player&&CoopMirrorTags.PLAYER_MIRROR_TAG.equals(a[0]);
                default->null;
            });
            return api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getId","getName"->id;
                case "getContainingLocation"->loc;
                case "getLocation","getVelocity"->new Vector2f();
                case "getMemoryWithoutUpdate"->memory;
                case "isAlive"->true;
                default->null;
            });
        }
    }
}
