package coop.net;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.CoopNexCommandLedger;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.testing.ProxyDefaults.defaultValue;
import static org.junit.jupiter.api.Assertions.*;

class CoopCareerRouterStartupTest {
    @Test
    void newlyInstalledPumpsDispatchAuthenticatedCareerMessageExactlyOnce() throws Exception {
        var previous = Global.getSector();
        var settings = Global.getSettings();
        Global.setSettings(ApiProxies.whiteSettings());
        try (var room = new MissionTcpRoom312(4)) {
            var actor = room.ends.get(2);
            var other = room.ends.get(3);
            var wallet = new MutableValue(100);
            var otherWallet = new MutableValue(100);
            var worlds = Map.of(actor, world(wallet), other, world(otherWallet));
            var drain = CoopNetPump.class.getDeclaredMethod("drainInbound");
            drain.setAccessible(true);
            String lease = actor.session.sessionId() + "|" + actor.session.peerSessionId();
            String ticket=java.util.UUID.randomUUID().toString();
            for (String attempt : List.of("stale", "missing", "accepted", "retry", "conflict")) {
                var grant = CoopMessages.career(room.host.session.sessionId(), room.host.net.nextSeq(), room.now.get(),
                        CoopNexCommandLedger.json(Map.of("kind", "EFFECT", "lease", "stale".equals(attempt) ? "expired" : lease,
                                "assetAuthority", switch (attempt) {
                                    case "missing" -> "";
                                    case "conflict" -> java.util.UUID.randomUUID().toString();
                                    default -> ticket;
                                }, "id", "native-credit-test", "player", actor.id(), "asset", "CREDITS", "item", "", "payload", "", "qty", 25)));
                long prior = actor.net.received.stream().filter(message -> message.type() == CoopMessages.Type.CAREER).count();
                assertTrue(room.host.net.sendToPeerIfConnected(actor.id(), grant));
                for (int i = 0; i < 150; i++) {
                    room.io();
                    for (var end : room.ends) {
                        Global.setSector(worlds.get(end));
                        drain.invoke(end.pump);
                    }
                    room.io();
                    if (actor.net.received.stream().filter(message -> message.type() == CoopMessages.Type.CAREER).count() > prior) break;
                    Thread.sleep(2);
                }
                assertEquals(prior + 1, actor.net.received.stream().filter(message -> message.type() == CoopMessages.Type.CAREER).count());
                assertEquals(List.of("stale","missing").contains(attempt) ? 100f : 125f, wallet.get());
                assertEquals(100f, otherWallet.get());
                assertTrue(other.net.received.stream().noneMatch(message -> message.type() == CoopMessages.Type.CAREER));
            }
        } finally {
            Global.setSector(previous);
            Global.setSettings(settings);
        }
    }

    private static SectorAPI world(MutableValue amount) {
        var data = api(FleetDataAPI.class, Map.of());
        var cargo = api(CargoAPI.class, Map.of("getCredits", amount));
        var fleet = api(CampaignFleetAPI.class, Map.of("getCargo", cargo, "getFleetData", data));
        return api(SectorAPI.class, Map.of("getPersistentData", new HashMap<String,Object>(), "getPlayerFleet", fleet));
    }

    @SuppressWarnings("unchecked")
    private static <T> T api(Class<T> type, Map<String, Object> responses) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type }, (proxy, method, args) -> {
            if ("equals".equals(method.getName())) return proxy == args[0];
            if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
            return responses.getOrDefault(method.getName(), defaultValue(method.getReturnType()));
        });
    }
}
