package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.missions.AngryVIPTransport;
import com.fs.starfarer.api.impl.campaign.missions.AngryVIPTransport.Stage;
import coop.fleet.CoopGuestMirrorHandle;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class NativeAngryVipTransportTest {
    enum Journey { SAME_CARRIER, HANDOFF, RECONNECT, OFFLINE_TAKEOVER, CLOSED_PORT, EXPIRED }

    @ParameterizedTest
    @EnumSource(Journey.class)
    void theOriginalBarVipPaysOnlyAtTheOriginalPortAndToTheCarrier(Journey journey) throws Exception {
        var originalSector = Global.getSector();
        var originalFactory = Global.getFactory();
        var originalSettings = Global.getSettings();
        try {
            var guest = new NativePilgrimTransportTest.World("A", "avipt");
            long seed = 17L;
            var quote = assertInstanceOf(AngryVIPTransport.class, guest.generateOffer(seed));
            int originalPayment = quote.getCreditsReward();
            assertTrue(originalPayment >= AngryVIPTransport.MIN_VALUE && originalPayment <= AngryVIPTransport.MAX_VALUE);
            var advertisement = new LinkedHashMap<String,Object>(Map.of("dockMarket", guest.sourceId()));
            CareerBarMarketOffers.advertise(guest.sector, advertisement);
            assertTrue(advertisement.containsKey("careerBarStock"));

            var room = new NativePilgrimTransportTest.World("H", "avipt");
            room.readyBar(seed);
            var intake = room.shop();
            intake.observe("A", advertisement);
            intake.observe("B", advertisement);
            var first = intake.cards("A").get(0);
            var copied = intake.cards("B").get(0);
            assertEquals("已接下运送不满的贵宾", intake.execute("A", first, first.choices().get(0).id()));
            assertFalse(intake.execute("B", copied, copied.choices().get(0).id()).startsWith("已接下"));
            assertTrue(room.barData.getEvents().isEmpty());
            var actual = assertInstanceOf(AngryVIPTransport.class, room.intel.get(0));
            var destination = destination(actual);
            assertEquals(destination(quote).getId(),destination.getId());
            assertNotSame(quote,actual);
            assertEquals(Stage.TRANSPORT,actual.getCurrentStage());
            String id = NativeCareerMissions.savedIdentity(room.sector, actual);
            assertEquals("A",room.owners.get(id));
            String carrier = "A";

            if (journey == Journey.HANDOFF) {
                room.passengers().choose(id,actual,"A","PORT_ESCROW");
                room.passengers().choose(id,actual,"B","PORT_RECEIVE");
                carrier = "B";
            } else if (journey == Journey.RECONNECT || journey == Journey.OFFLINE_TAKEOVER) {
                room.offline.add("A");
                room.passengers().resume(id,actual);
                room.now += 49;
                room.passengers().choose(id,actual,"B","PORT_RECEIVE");
                assertEquals("A",room.owners.get(id));
                if (journey == Journey.OFFLINE_TAKEOVER) {
                    room.now += 2;
                    room.passengers().choose(id,actual,"B","PORT_RECEIVE");
                    carrier = "B";
                } else {
                    room.offline.remove("A");
                    room.passengers().resume(id,actual);
                }
            }
            assertEquals(carrier,room.owners.get(id));
            var beforeLanding = room.passengers();
            beforeLanding.choose(id,actual,carrier,"PORT_DROPOFF");
            assertEquals(Stage.TRANSPORT,actual.getCurrentStage());
            room.positions.put(carrier,destination.getPrimaryEntity().getContainingLocation());
            room.docks.put(carrier,destination.getId());
            if (journey == Journey.CLOSED_PORT) {
                room.closedVipDestination = destination.getId();
                room.passengers().choose(id,actual,carrier,"PORT_DROPOFF");
                assertEquals(Stage.TRANSPORT,actual.getCurrentStage());
                assertTrue(room.transfers.pending(carrier).isEmpty());
                room.closedVipDestination = null;
            }
            if (journey == Journey.EXPIRED) FourPlayerFieldReviewTest.field(actual,"elapsed",AngryVIPTransport.MISSION_DAYS+1);

            String other = "A".equals(carrier) ? "B" : "A";
            room.passengers().choose(id,actual,other,"PORT_DROPOFF");
            room.passengers().choose(id,actual,carrier,"PORT_DROPOFF");
            room.passengers().choose(id,actual,carrier,"PORT_DROPOFF");
            assertTrue(room.transfers.pending(other).isEmpty());
            assertTrue(room.transfers.pending("H").isEmpty());
            assertTrue(room.transfers.pending("C").isEmpty());
            if (journey == Journey.EXPIRED) {
                assertEquals(Stage.TRANSPORT,actual.getCurrentStage());
                assertFalse(destination.getMemoryWithoutUpdate().getBoolean("$avipt_completed"));
                assertTrue(room.transfers.pending(carrier).isEmpty());
                return;
            }
            assertEquals(Stage.COMPLETED,actual.getCurrentStage());
            assertTrue(actual.getResult().success);
            var payouts = room.transfers.pending(carrier).stream().filter(effect -> "CREDITS".equals(effect.kind())).toList();
            assertEquals(1,payouts.size());
            assertEquals(originalPayment,payouts.get(0).quantity());
            var wallet = new CareerAssetCheckpointTest.Assets(carrier,1000);
            assertEquals("REFUSED",wallet.transfers.apply(other,payouts.get(0),wallet.fleet));
            assertEquals("APPLIED",wallet.transfers.apply(carrier,payouts.get(0),wallet.fleet));
            assertEquals("APPLIED",new CareerTransfers(wallet.save,"local").apply(carrier,payouts.get(0),wallet.fleet));
            assertEquals(1000f+originalPayment,wallet.wallet.get());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(originalSector);
            Global.setFactory(originalFactory);
            Global.setSettings(originalSettings);
        }
    }

    private static MarketAPI destination(AngryVIPTransport mission) throws Exception {
        var field = AngryVIPTransport.class.getDeclaredField("destination_market");
        field.setAccessible(true);
        return (MarketAPI)field.get(mission);
    }
}
