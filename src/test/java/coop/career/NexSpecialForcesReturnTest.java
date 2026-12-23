package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignEventListener.FleetDespawnReason;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.campaign.CoopShipDetail;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.net.CoopMessages;
import coop.net.CoopReliableTextParts;
import coop.save.CoopGuestFleetImage;
import coop.save.CoopGuestSnapshotStore;
import exerelin.campaign.intel.specialforces.PlayerSpecialForcesIntel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static coop.career.NexSpecialForcesCompositionTest.*;
import static coop.career.NexSpecialForcesNavigationTest.*;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexSpecialForcesReturnTest {
    @Test void destroyedTaskForceRebuildsThenReturnsSplitOriginalAssetsAtMostOnceAfterRejoin() throws Exception {
        try (var world=new NexFleetDispatchFixture()) {
            var port=world.port("return-port",Factions.PLAYER,true);
            setupNatives(port);
            var a=launch(world,port,"A");
            var b=launch(world,port,"B");
            var groups=new LinkedHashMap<String,NexOwnedSpecialForces>();
            groups.put(a.group(),a);
            groups.put(b.group(),b);
            world.save.put("coop.nex.personalSpecialForces.v1",groups);
            var aOwner=new Inventory(port.getPrimaryEntity());
            var bOwner=new Inventory(port.getPrimaryEntity());
            aOwner.wallet.set(10_000_000);
            aOwner.commodities.put(Commodities.SUPPLIES,1_250_000f);
            var privateSave=new LinkedHashMap<String,Object>();
            var privateSector=proxy(SectorAPI.class,(key,args) -> switch (key) {
                case "getPersistentData" -> privateSave;
                case "getPlayerFleet" -> aOwner.fleet;
                default -> null;
            });
            CoopGuestMirrorHandle.publish("A",aOwner.fleet);
            CoopGuestMirrorHandle.publish("B",bOwner.fleet);
            publishProfile("A",aOwner.wallet.get());
            publishProfile("B",bOwner.wallet.get());
            try {
                var lost=a.getFlagship();
                var original=a.originalId(lost);
                var assigned=lost.getCaptain();
                byte[] memoryBytes=new byte[320_000];
                new Random(34).nextBytes(memoryBytes);
                for (int i=0;i<memoryBytes.length;i+=4000) {
                    String part=Base64.getEncoder().encodeToString(java.util.Arrays.copyOfRange(memoryBytes,i,i+4000));
                    assigned.getMemoryWithoutUpdate().set("$contract"+i,part);
                }
                var retired=a.getRoute();
                a.reportFleetDespawned(FleetDespawnReason.DESTROYED_BY_BATTLE,null);
                retired.expire();
                a.inventory().getFleetData().removeFleetMember(lost);
                assertTrue(a.lost(lost));
                assertNull(a.liveFleet());
                int price=PlayerSpecialForcesIntel.getReviveCost(lost);
                assertTrue(price>0);
                var board=controller(world);
                assertEquals("已登记本人特遣队操作",board.execute("A",card(board,"A",a.group(),"REVIVE_ALL"),"REVIVE_ALL"));
                board.advance();
                var debit=world.book.pending("A").get(0);
                assertEquals(-price,debit.quantity());
                var local=new CareerTransfers(privateSave,"A");
                assertEquals("APPLIED",local.apply("A",debit,aOwner.fleet));
                world.book.acknowledge("A",debit.id(),"APPLIED");
                board.advance();
                assertNotSame(retired,a.getRoute());
                assertSame(a,a.getRoute().getSpawner());
                assertSame(assigned,a.getFlagship().getCaptain());
                assertEquals(original,a.originalId(a.getFlagship()));
                assertFalse(a.lost(lost));
                var spare=ship("spare-frigate","ISS Spare",false,null);
                assertTrue(a.addAsset(new CoopGuestFleetImage.FleetAsset(spare,null)));
                var spareOfficer=person("Reserve","gamma_core",world.factions.get(Factions.PLAYER));
                spareOfficer.setId("reserve-officer");
                assertTrue(a.addAsset(new CoopGuestFleetImage.FleetAsset(null,officer(spareOfficer))));
                var disband=card(board,"A",a.group(),"DISBAND");
                assertEquals("仅本人可以操作",board.execute("B",disband,"DISBAND"));
                assertEquals("已登记本人特遣队操作",board.execute("A",disband,"DISBAND"));
                CoopGuestMirrorHandle.clearIfSame("A",aOwner.fleet);
                world.reload();
                board=controller(world);
                board.advance();
                assertEquals(2,a.heldShips().size());
                assertTrue(world.book.pending("A").isEmpty());
                CoopGuestMirrorHandle.publish("A",aOwner.fleet);
                assertEquals("舰队、停靠或资产情况已变化",board.execute("A",disband,"DISBAND"));
                board.advance();
                board.advance();
                var receipts=List.copyOf(world.book.pending("A"));
                assertEquals(3,receipts.size());
                assertTrue(world.book.pending("B").isEmpty());
                assertTrue(a.heldShips().isEmpty());
                assertTrue(a.isEnding() || a.isEnded());
                assertEquals(1,b.heldShips().size());
                var large=receipts.stream().filter(e -> e.payload().startsWith("Z1:")).findFirst().orElseThrow();
                var largeReturn=throughNewConnection(large);
                var oldSettings=Global.getSettings();
                var oldFactory=Global.getFactory();
                var faction=world.factions.get(Factions.PLAYER);
                try {
                    Global.setSector(privateSector);
                    Global.setSettings(proxy(SettingsAPI.class,(key,args) -> "doesVariantExist".equals(key)
                            && List.of("stationside_refit","frigate_refit").contains(args[0])));
                    Global.setFactory(proxy(FactoryAPI.class,(key,args) -> switch (key) {
                        case "createFleetMember" -> ship("detached","", "stationside_refit".equals(args[1]),null);
                        case "createPerson" -> person("detached",null,faction);
                        case "createOfficerData" -> officer((PersonAPI)args[0]);
                        default -> null;
                    }));
                    for (var receipt:receipts) {
                        var message=receipt==large ? largeReturn : receipt;
                        assertEquals("REFUSED",local.apply("B",message,aOwner.fleet));
                        assertEquals("APPLIED",new CareerTransfers(privateSave,"A").apply("A",message,aOwner.fleet));
                        assertEquals("APPLIED",new CareerTransfers(privateSave,"A").apply("A",message,aOwner.fleet));
                    }
                } finally {
                    Global.setFactory(oldFactory);
                    Global.setSettings(oldSettings);
                    Global.setSector(world.sector);
                }
                var originalShip=NexPersonalFleetCustody.member(aOwner.fleet,original);
                var returned=NexPersonalFleetCustody.memberOfficer(aOwner.fleet,assigned.getId());
                assertNotNull(originalShip);
                assertEquals("A original",originalShip.getShipName());
                assertSame(returned.getPerson(),originalShip.getCaptain());
                assertEquals("beta_core",returned.getPerson().getAICoreId());
                assertEquals(assigned.getMemoryWithoutUpdate().get("$contract316000"),returned.getPerson().getMemoryWithoutUpdate().get("$contract316000"));
                var variant=CoopShipDetail.decode((String)CoopGuestFleetImage.fleetAssetFields(large.payload()).get("ship"));
                assertEquals(variant.modules().get("SIDE").hullFraction(),originalShip.getStatus().getHullFraction(1));
                assertEquals(2,aOwner.ships.size());
                assertEquals(2,aOwner.officers.size());
                assertEquals(1_250_000f,aOwner.fleet.getCargo().getCommodityQuantity(Commodities.SUPPLIES));
                assertEquals(10_000_000-price,aOwner.wallet.get());
                assertEquals(100_000,bOwner.wallet.get());
                for (var receipt:receipts) world.book.acknowledge("A",receipt.id(),"APPLIED");
                controller(world).advance();
                assertTrue(world.book.pending("A").isEmpty());
                assertEquals(1,b.heldShips().size());
            } finally { CoopGuestSnapshotStore.clear(); }
        }
    }

    @Test void aPartiallyInstalledReturnUsesItsSavedDetachedObjectsWhenTheFactoryIsTemporarilyUnavailable() {
        try (var world=new NexFleetDispatchFixture()) {
            var port=world.port("escrow-port",Factions.PLAYER,true);
            var local=new Inventory(port.getPrimaryEntity());
            var save=new LinkedHashMap<String,Object>();
            var faction=world.factions.get(Factions.PLAYER);
            var captain=person("A",null,faction);
            var original=ship("recoverable","ISS Recovery",false,captain);
            var manifest=CoopGuestFleetImage.captureFleetAsset(original,officer(captain));
            var receipt=NexPersonalFleetCustody.request("A",UUID.randomUUID().toString(),"return",manifest);
            Global.setSector(proxy(SectorAPI.class,(key,args) -> switch (key) {
                case "getPersistentData" -> save;
                case "getPlayerFleet" -> local.fleet;
                default -> null;
            }));
            Global.setSettings(proxy(SettingsAPI.class,(key,args) -> "doesVariantExist".equals(key)));
            var construct=new AtomicBoolean(true);
            Global.setFactory(proxy(FactoryAPI.class,(key,args) -> switch (key) {
                case "createFleetMember" -> {
                    if (!construct.get()) throw new IllegalStateException("ship construction is temporarily unavailable");
                    yield ship("detached","",false,null);
                }
                case "createPerson" -> person("detached",null,faction);
                case "createOfficerData" -> officer((PersonAPI)args[0]);
                default -> null;
            }));
            local.interruptAfterOfficer=true;
            assertThrows(IllegalStateException.class,() -> new CareerTransfers(save,"A").apply("A",receipt,local.fleet));
            var firstOfficer=local.officers.get(0);
            assertTrue(local.ships.isEmpty());
            construct.set(false);
            assertEquals("APPLIED",new CareerTransfers(save,"A").apply("A",receipt,local.fleet));
            assertEquals("APPLIED",new CareerTransfers(save,"A").apply("A",receipt,local.fleet));
            assertEquals(List.of(firstOfficer),local.officers);
            assertEquals("recoverable",local.ships.get(0).getId());
            assertSame(firstOfficer.getPerson(),local.ships.get(0).getCaptain());
        } catch (Exception unexpected) { throw new AssertionError(unexpected); }
    }

    private static CareerTransfers.Effect throughNewConnection(CareerTransfers.Effect effect) {
        var packets=new ArrayList<CoopMessages.Message>();
        var message=new CoopMessages.Message(CoopMessages.Type.CAREER,"session",7,1,json(effect.wire()),"H");
        var sequence=new AtomicLong(7);
        assertTrue(CoopReliableTextParts.send(message,sequence::incrementAndGet,packets::add));
        assertTrue(packets.size()>1);
        var reader=new CoopReliableTextParts();
        assertNull(reader.accept("first-lease",packets.get(0),1));
        assertNull(reader.accept("new-lease",packets.get(1),2));
        CoopMessages.Message complete=null;
        for (var packet:packets) complete=reader.accept("new-lease",packet,3);
        assertEquals(message.payloadJson(),complete.payloadJson());
        return CareerTransfers.Effect.parse(CoopJson.parseObject(complete.payloadJson()));
    }
}
