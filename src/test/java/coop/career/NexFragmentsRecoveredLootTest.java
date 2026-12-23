package coop.career;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.ModManagerAPI;
import com.fs.starfarer.api.ModSpecAPI;
import com.fs.starfarer.api.SettingsAPI;
import coop.net.CoopJson;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexFragmentsRecoveredLootTest {
    @Test void missingManifestDoesNotDisableOtherPlayersNativeMissionCards() {
        var previousSector=Global.getSector();
        var previousSettings=Global.getSettings();
        try {
            var mods=proxy(ModManagerAPI.class,(name,args)->switch(name) {
                case "isModEnabled" -> true;
                case "getModSpec" -> proxy(ModSpecAPI.class,(method,unused)->"getVersion".equals(method)?switch((String)args[0]) {
                    case "nexerelin" -> "0.12.2d";
                    case "MagicLib" -> "1.5.6";
                    default -> "3.0.0";
                }:null);
                default -> null;
            });
            Global.setSettings(proxy(SettingsAPI.class,(name,args)->"getModManager".equals(name)?mods:null));
            var fixture=new CareerAssetCheckpointTest.Assets("H",0);
            Global.setSector(fixture.sector);
            var ledger=CareerBoard.table(fixture.save,"remnantFragmentsSalvage");
            String missing=json(Map.of("actor","A","phase","DONE"));
            ledger.put("missing",missing);
            ledger.put("damaged","{");
            for (String owner:List.of("B","C")) {
                String mission="good-"+owner;
                var stock=new CareerTransfers.Effect(mission+".fragments.loot.fuel",owner,"COMMODITY","fuel","",1);
                ledger.put(mission,json(Map.of("actor",owner,"phase","DELIVERY","cargo",List.of(stock.wire()))));
            }
            assertTrue(NexInvasionReceipts.enabled(fixture.sector));
            assertNotNull(NexMissionWork.load(fixture.sector,"H",fixture.transfers,(a,b)->true,
                    Map::of,null,a->true,()->1L,()->30_000L));
            var salvage=new NexFragmentsLoot(fixture.sector,fixture.transfers);
            assertTrue(salvage.cards("A").get(0).title().contains("待核"));
            assertEquals(missing,ledger.get("missing"));
            assertEquals("{",ledger.get("damaged"));
            assertEquals(1,salvage.cards("B").size());
            assertEquals(1,salvage.cards("C").size());
            assertTrue(salvage.cards("H").isEmpty());
            assertEquals(1,fixture.transfers.pending("B").size());
            assertEquals(1,fixture.transfers.pending("C").size());
        } finally {
            Global.setSector(previousSector);
            Global.setSettings(previousSettings);
        }
    }

    @Test void aReturnedOrLegacyCompletedSceneCanStillDeliverOnlyItsMissingStack() {
        for (String owner:List.of("H","A","B","C")) for (boolean legacy:List.of(false,true)) {
            var save=new HashMap<String,Object>();
            var sector=proxy(SectorAPI.class,(name,args)->"getPersistentData".equals(name)?save:null);
            var transfers=new CareerTransfers(save,"host");
            var first=new CareerTransfers.Effect("mission.fragments.loot.fuel",owner,"COMMODITY","fuel","",5);
            var second=new CareerTransfers.Effect("mission.fragments.loot.bonus",owner,"CREDITS","","",1);
            var batch=List.of(first,second);
            NexFragmentsLoot loot;
            var ledger=CareerBoard.table(save,"remnantFragmentsSalvage");
            if (legacy) {
                ledger.put("mission",json(Map.of("actor",owner,"phase","DONE","cargo",batch.stream().map(CareerTransfers.Effect::wire).toList())));
                for (var effect:batch) transfers.queue(effect);
                transfers.acknowledge(owner,first.id(),"APPLIED");
                transfers.acknowledge(owner,second.id(),"REFUSED");
                loot=new NexFragmentsLoot(sector,transfers);
            } else {
                loot=new NexFragmentsLoot(sector,transfers);
                loot.start("mission",owner,batch);
                assertTrue(loot.waitingForReturn("mission"));
                loot.returned("mission");
                transfers.acknowledge(owner,first.id(),"APPLIED");
                transfers.acknowledge(owner,second.id(),"REFUSED");
                loot=new NexFragmentsLoot(sector,transfers);
            }
            loot.advance();
            assertTrue(loot.exists("mission"));
            assertFalse(loot.waitingForReturn("mission"));
            assertEquals("DELIVERY",CoopJson.parseObject(ledger.get("mission")).get("phase"));
            assertTrue(transfers.pending(owner).isEmpty());
            var card=loot.cards(owner).get(0);
            assertTrue(card.detail().contains("仍缺 1"));
            for (String other:List.of("H","A","B","C")) if (!owner.equals(other)) {
                assertTrue(loot.cards(other).isEmpty());
                assertFalse(loot.recheck(other,card,"RECHECK").contains("提交"));
            }
            assertTrue(loot.recheck(owner,card,"RECHECK").contains("1 个"));
            assertEquals(List.of(second),transfers.pending(owner));
            assertEquals("APPLIED",transfers.status(first.id()));
            transfers.acknowledge(owner,second.id(),"APPLIED");
            loot.advance();
            assertEquals("SETTLED",CoopJson.parseObject(ledger.get("mission")).get("phase"));
            assertTrue(loot.cards(owner).isEmpty());
            assertTrue(new NexFragmentsLoot(sector,transfers).cards(owner).isEmpty());
            assertTrue(transfers.pending(owner).isEmpty());
        }
    }
}
