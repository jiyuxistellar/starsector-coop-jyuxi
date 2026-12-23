package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.net.CoopJson;
import coop.net.CoopMessages;
import coop.net.CoopNetPump;
import coop.net.MissionTcpRoom312;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.BooleanSupplier;

import static coop.testing.ProxyDefaults.defaultValue;
import static org.junit.jupiter.api.Assertions.*;

class CareerOrderTcpRoomTest {
    @Test
    void actualFourSeatCareerRequestsRefundTheOriginalPayersAfterAStaleQuote() throws Exception {
        var oldSettings = Global.getSettings();
        var oldSector = Global.getSector();
        Global.setSettings(ApiProxies.whiteSettings());
        try (var room = new MissionTcpRoom312(4)) {
            var host = room.host;
            var a = room.ends.get(1);
            var b = room.ends.get(2);
            var observer = room.ends.get(3);

            var worlds = new LinkedHashMap<MissionTcpRoom312.End, Seat>();
            for (var end : room.ends) worlds.put(end, new Seat(end));
            var settlements = worlds.get(host);
            var transfers = new CareerTransfers(settlements.save, "fixture-readback");
            var orders = new CareerOrders(settlements.save, transfers);
            var production = orders.open("yard", "SHIP", "wolf", "Wolf", 1,
                    1_000_000, host.id(), Map.of(b.id(), 1), 1);
            String cardId = "order." + production.id();

            for (var seat : worlds.values()) seat.tick();
            await(room, worlds, () -> worlds.values().stream().allMatch(seat -> seat.hasCard(cardId)));
            var oldB = worlds.get(b).card(cardId);
            worlds.get(a).request(worlds.get(a).card(cardId), "PAY/600000");
            await(room, worlds, () -> orders.reserved(orders.get(production.id())) == 600_000);

            worlds.get(b).request(oldB, "PAY/400000");
            await(room, worlds, () -> worlds.get(b).channel.notice().contains("请刷新"));
            assertEquals(600_000, orders.reserved(orders.get(production.id())));
            assertEquals(1_000_000f, worlds.get(a).credits.get());
            assertEquals(1_000_000f, worlds.get(b).credits.get());

            worlds.get(b).tick();
            await(room, worlds, () -> !worlds.get(b).card(cardId).revision().equals(oldB.revision()));
            worlds.get(b).request(worlds.get(b).card(cardId), "PAY/400000");
            await(room, worlds, () -> orders.reserved(orders.get(production.id())) == 1_000_000);

            settlements.tick();
            room.now.addAndGet(1_501);
            for (var seat : worlds.values()) if (seat != settlements) seat.tick();
            await(room, worlds, () -> {
                var row = orders.get(production.id());
                return orders.payment(row, a.id()).locked() == 600_000
                        && orders.payment(row, b.id()).locked() == 400_000;
            });

            assertEquals(400_000f, worlds.get(a).credits.get());
            assertEquals(600_000f, worlds.get(b).credits.get());
            assertEquals(1_000_000f, settlements.credits.get());
            assertEquals(1_000_000f, worlds.get(observer).credits.get());

            // Refresh the host's payment-dependent card without advancing fabrication after the payment acknowledgements.
            settlements.campaignClock = false;
            room.now.addAndGet(1_501);
            settlements.tick();
            settlements.campaignClock = true;
            settlements.request(settlements.card(cardId), "CANCEL");

            room.now.addAndGet(1_501);
            for (var seat : worlds.values()) if (seat != settlements) seat.tick();
            await(room, worlds, () -> {
                var row = orders.get(production.id());
                return orders.payment(row, a.id()).refunded() == 600_000
                        && orders.payment(row, b.id()).refunded() == 400_000;
            });
            settlements.tick();
            assertEquals("已退款", orders.get(production.id()).state());
            assertEquals(Map.of(b.id(), 1), orders.get(production.id()).allocations());

            for (var seat : worlds.values()) assertEquals(1_000_000f, seat.credits.get());
            assertEquals(2, creditEffects(a));
            assertEquals(2, creditEffects(b));
            assertEquals(0, creditEffects(observer));
        } finally {
            Global.setSector(oldSector);
            Global.setSettings(oldSettings);
        }
    }

    private static long creditEffects(MissionTcpRoom312.End end) {
        return end.net.received.stream().filter(message -> message.type() == CoopMessages.Type.CAREER)
                .map(message -> CoopJson.parseObject(message.payloadJson()))
                .filter(body -> "EFFECT".equals(body.get("kind")) && "CREDITS".equals(body.get("asset"))).count();
    }

    private static void await(MissionTcpRoom312 room, Map<MissionTcpRoom312.End, Seat> worlds,
                              BooleanSupplier done) throws Exception {
        var drain = CoopNetPump.class.getDeclaredMethod("drainInbound");
        drain.setAccessible(true);
        for (int i = 0; i < 150; i++) {
            room.io();
            for (var entry : worlds.entrySet()) {
                Global.setSector(entry.getValue().sector);
                drain.invoke(entry.getKey().pump);
            }
            room.io();
            // A control ACK is insufficient for a managed wallet. Send each changed wallet image
            // through the real codec and H's checkpoint gate, then replay the exact same image.
            var host = worlds.get(room.host);
            for (var entry : worlds.entrySet()) {
                var guest = entry.getKey();
                var seat = entry.getValue();
                if (guest==room.host || seat.credits.get()==seat.lastPublished) continue;
                Global.setSector(seat.sector);
                var snapshot=coop.save.CoopGuestSnapshotFactory.capture(seat.sector,guest.session.sessionId(),
                        guest.id(),guest.id(),"order-world",guest.session.seedString(),room.now.get());
                assertNotNull(coop.save.CoopGuestWalletImage.read(snapshot));
                var wire = coop.save.CoopGuestSnapshot.decodeBody(snapshot.encodeBody());
                Global.setSector(host.sector);
                host.channel.acceptGuestAssetCheckpoint(wire,"old-lease",false);
                assertFalse(done.getAsBoolean(),"stale wallet must not commit");
                for (int replay=0;replay<2;replay++) host.channel.acceptGuestAssetCheckpoint(wire,guest.session.peerSessionId(),true);
                seat.lastPublished=seat.credits.get();
            }
            if (done.getAsBoolean()) return;
            Thread.sleep(2);
        }
        assertTrue(done.getAsBoolean(), "Career TCP exchange did not reach its expected state");
    }

    private static final class Seat {
        final Map<String, Object> save = new HashMap<>();
        float lastPublished=1_000_000;
        final MutableValue credits = new MutableValue(1_000_000);
        final CampaignClockAPI clock = api(CampaignClockAPI.class, Map.of("getTimestamp", 1L));
        final CareerChannel channel;
        final SectorAPI sector;
        boolean campaignClock = true;

        Seat(MissionTcpRoom312.End end) throws Exception {
            var cargo = api(CargoAPI.class, Map.of("getCredits", credits));
            var data = api(FleetDataAPI.class, Map.of("getMembersListCopy", java.util.List.of()));
            var fleet = api(CampaignFleetAPI.class, Map.of("getCargo", cargo, "getFleetData", data));
            sector = (SectorAPI) Proxy.newProxyInstance(SectorAPI.class.getClassLoader(), new Class<?>[]{SectorAPI.class},
                    (proxy, method, args) -> switch (method.getName()) {
                        case "getPersistentData" -> save;
                        case "getScripts", "getAllLocations", "getStarSystems" -> java.util.List.of();
                        case "getIntelManager" -> api(com.fs.starfarer.api.campaign.comm.IntelManagerAPI.class, Map.of("getIntel", java.util.List.of()));
                        case "getMemoryWithoutUpdate","getPlayerMemoryWithoutUpdate" ->
                                api(com.fs.starfarer.api.campaign.rules.MemoryAPI.class, Map.of());
                        case "getPlayerFleet" -> fleet;
                        case "getClock" -> campaignClock ? clock : null;
                        default -> defaultValue(method.getReturnType());
                    });
            var field = CoopNetPump.class.getDeclaredField("careerChannel");
            field.setAccessible(true);
            channel = (CareerChannel) field.get(end.pump);
        }

        void tick() {
            Global.setSector(sector);
            channel.tick();
        }

        boolean hasCard(String id) {
            return channel.cards().stream().anyMatch(card -> card.id().equals(id));
        }

        CareerBoard.Card card(String id) {
            return channel.cards().stream().filter(card -> card.id().equals(id)).findFirst().orElseThrow();
        }

        void request(CareerBoard.Card card, String choice) {
            Global.setSector(sector);
            channel.request(card, card.choices().stream().filter(row -> row.id().equals(choice)).findFirst().orElseThrow());
        }

        private static <T> T api(Class<T> type, Map<String, Object> responses) {
            return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                    (proxy, method, args) -> responses.getOrDefault(method.getName(), defaultValue(method.getReturnType()))));
        }
    }
}
