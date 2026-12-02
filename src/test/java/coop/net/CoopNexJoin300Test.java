package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import coop.config.CoopNexWorldgenData;
import coop.handshake.CoopHandshakeManifest;
import coop.seed.CoopSeedSync;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.NexWorldgen300;
import coop.testing.RecordingNetService;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** Two-to-four participant admission through production messages and pump dispatch. */
class CoopNexJoin300Test {
    SettingsAPI previous;
    @BeforeEach void before(){previous=Global.getSettings();Global.setSettings(coop.testing.ApiProxies.whiteSettings());}
    @AfterEach void after(){Global.setSettings(previous);coop.ui.CoopSessionIntelFeed.uninstall();}

    static CoopHandshakeManifest manifest(String profile,String file){
        return new CoopHandshakeManifest("0.98a-RC8","0.2.100","fixture",List.of(
                new CoopHandshakeManifest.ModEntry("nexerelin","Nexerelin","0.12.2d","0.98a-RC8","mods/Nexerelin",List.of(),
                        Map.of(CoopNexWorldgenData.MANIFEST_KEY,profile,"mod_info.json",file))));
    }

    @TestFactory Collection<DynamicTest> matchingHiddenLegacyAndConflictingProfilesRemainPeerScoped(){
        List<DynamicTest> cases=new ArrayList<>();
        for(int players:List.of(2,3,4)){
            for(String mode:List.of("same","hidden","legacy","quest","file")){
                cases.add(DynamicTest.dynamicTest(players+" players "+mode,()->admit(players,mode)));
            }
        }
        return cases;
    }
    void admit(int players,String mode) throws Exception {
        var ids=new AtomicLong();var state=new CoopSessionState(()->"host-"+ids.incrementAndGet());state.startHost("H");
        var net=new RecordingNetService(CoopConnectionRole.HOST,3);
        var host=NexWorldgen300.profile();
        try(var pump=new CoopNetPump(net,state,()->1000L,()->manifest(host.json(),"same"),()->false,
                ()->new CoopSeedSync.SeedData(300L,"MN-300","physical-world"),()->"physical-world")){
            for(int seat=1;seat<players;seat++){
                String id="guest-"+seat;state.hostAcceptGuest(new CoopPlayerInfo(id,id),3);net.connectedPeerIds.add(id);
            }
            List<String> accepted=new ArrayList<>();
            for(int seat=1;seat<players;seat++){
                String id="guest-"+seat;String payload=host.json(),file="same";
                boolean reject=seat==players-1&&(mode.equals("quest")||mode.equals("file"));
                if(mode.equals("hidden")){
                    var fields=NexWorldgen300.fields();fields.put("numSystems",20L+seat);fields.put("useFactionWeights",0L);
                    payload=new CoopNexWorldgenData(fields,host.quests(),true).json();
                }
                if(mode.equals("legacy"))payload=seat%2==0?CoopNexWorldgenData.LEGACY:new CoopNexWorldgenData(host.fields(),Map.of(),false).json();
                if(reject&&mode.equals("quest"))payload=new CoopNexWorldgenData(host.fields(),Map.of("galatia",Map.of("academy",1L,"gates",1L)),true).json();
                if(reject&&mode.equals("file"))file="different";
                net.remoteSenderId=id;
                net.inbound.add(CoopMessages.handshakeManifest(seat,1000L,manifest(payload,file),false).withSenderId(id));
                pump.advance(0f);
                var result=net.lastOfType(CoopMessages.Type.HANDSHAKE_RESULT);
                assertNotNull(result);assertEquals(!reject,Boolean.parseBoolean(CoopMessages.payload(result).requiredString("accepted")));
                if(reject){
                    assertTrue(CoopMessages.payload(result).requiredString("diff").contains(mode.equals("quest")?"剧情跳过选项":"mod_info.json"));
                }else accepted.add(id);
                for(String peer:accepted)assertTrue(state.peerRegistry().find(peer).orElseThrow().handshakeValidated());
            }
            assertEquals(players-1-((mode.equals("quest")||mode.equals("file"))?1:0),accepted.size());
        }
    }
}
