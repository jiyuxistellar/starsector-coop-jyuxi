package coop.net;

import com.fs.starfarer.api.Global;
import coop.session.CoopPlayerInfo;
import coop.session.CoopSessionState;
import coop.testing.ApiProxies;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CoopNetPumpBrowserStatusTest {
    @BeforeEach void settings() { Global.setSettings(ApiProxies.whiteSettings()); }
    @AfterEach void cleanup() { Global.setSector(null); coop.ui.CoopSessionIntelFeed.uninstall(); }
    private static void seedPeer(CoopSessionState session,String id) {
        session.hostAcceptHandshakeForPeer(id);
        session.recordHostSeedLockOfferForPeer(id,42L,"MN-42","fingerprint");
        assertTrue(session.confirmPeerSeedLock(id));
    }
    @Test void hostCountRequiresAcceptedHandshakeSeedLockAndLiveChannel() {
        var service=new RecordingNetService(CoopConnectionRole.HOST,3);
        var session=new CoopSessionState(); session.startHost("Host");
        session.hostAcceptGuest(new CoopPlayerInfo("ready","Ready"),3);
        session.hostAcceptGuest(new CoopPlayerInfo("unverified","Unverified"),3);
        session.hostAcceptGuest(new CoopPlayerInfo("offline","Offline"),3);
        seedPeer(session,"ready"); seedPeer(session,"offline");
        service.connectedPeerIds.add("ready"); service.connectedPeerIds.add("unverified");
        var pump=new CoopNetPump(service,session,()->1000L);
        var status=pump.captureBrowserStatus(System.nanoTime());
        assertEquals("HOST",status.role()); assertEquals(2,status.players());
        session.peerRegistry().markReconnecting("ready");
        assertEquals(1,pump.captureBrowserStatus(System.nanoTime()).players());
    }
    @Test void hostStatusUsesExistingHandshakeAndLobbyReleaseGate() {
        var service=new RecordingNetService(CoopConnectionRole.HOST);
        var session=new CoopSessionState(); session.startHost("Host");
        var pump=new CoopNetPump(service,session,()->1000L);
        assertEquals("WAITING",pump.captureBrowserStatus(System.nanoTime()).connectionStatus());
        session.hostAcceptGuest(new CoopPlayerInfo("guest","Guest"));
        assertEquals("HANDSHAKING",pump.captureBrowserStatus(System.nanoTime()).connectionStatus());
        seedPeer(session,"guest");
        assertEquals("LOBBY",pump.captureBrowserStatus(System.nanoTime()).connectionStatus());
        session.releaseLobby();
        assertEquals("ACTIVE",pump.captureBrowserStatus(System.nanoTime()).connectionStatus());
    }
    @Test void guestConnectionCannotInventTotalPlayerCount() {
        var service=new RecordingNetService(CoopConnectionRole.GUEST);
        var session=new CoopSessionState(); session.startGuest("Guest");
        var pump=new CoopNetPump(service,session,()->1000L);
        assertEquals("CONNECTING",pump.captureBrowserStatus(System.nanoTime()).connectionStatus());
        session.guestAcceptLobby("lobby",new CoopPlayerInfo("host","Host"));
        session.guestAcceptHandshake("session","lease");
        session.recordSeedLock(42L,"MN-42","fingerprint");
        assertEquals(-1,pump.captureBrowserStatus(System.nanoTime()).players());
        session.releaseLobby();
        var playing=pump.captureBrowserStatus(System.nanoTime());
        assertEquals("ACTIVE",playing.connectionStatus()); assertEquals(-1,playing.players());
    }
    @Test void noSessionAndRejectedConnectionAreNotActive() {
        var none=new CoopNetPump(new RecordingNetService(CoopConnectionRole.NONE),new CoopSessionState(),()->1000L);
        assertEquals("NONE",none.captureBrowserStatus(System.nanoTime()).connectionStatus());
        assertEquals(-1,none.captureBrowserStatus(System.nanoTime()).players());
        var session=new CoopSessionState(); session.startGuest("Guest"); session.guestRejectLobby("password",true);
        var rejected=new CoopNetPump(new RecordingNetService(CoopConnectionRole.GUEST),session,()->1000L);
        assertEquals("REJECTED",rejected.captureBrowserStatus(System.nanoTime()).connectionStatus());
        assertEquals(-1,rejected.captureBrowserStatus(System.nanoTime()).players());
    }
}
