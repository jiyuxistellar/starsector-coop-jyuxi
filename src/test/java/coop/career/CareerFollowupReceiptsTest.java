package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.util.MutableValue;
import coop.save.CoopGuestSnapshot;
import coop.save.CoopGuestSnapshotStore;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestFactory;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import java.util.zip.GZIPOutputStream;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class CareerFollowupReceiptsTest {
    private static final List<String> SEATS=List.of("H","A","B","C");

    @TestFactory Stream<DynamicTest> archiveRestoresOnlyTheOwnersUnclaimedFractionalAndSpecialStacks() {
        return SEATS.stream().flatMap(owner->SEATS.stream().map(reader->DynamicTest.dynamicTest(owner+" -> "+reader,()->{
            var first=new CargoFixture();
            Map<String,Object> original=new HashMap<>(), recovered=new HashMap<>();
            var before=sector(original,first.cargo);
            var attempt=new SharedWreckSalvage.Attempt("wreck","08afc828-2345-491f-b700-cec1a88134c2","salPerform");
            var drop=proxy(CargoAPI.class,(method,args)->switch(method) {
                case "getCredits" -> new MutableValue(17.5f);
                case "getStacksCopy" -> List.of(stack(CargoAPI.CargoItemType.RESOURCES,"supplies",5.25f),
                        stack(CargoAPI.CargoItemType.SPECIAL,new SpecialItemData("blueprint","rare_hull"),.5f));
                default -> null;
            });
            assertTrue(WreckLootReceipts.capture(before,owner,attempt,drop));
            var originalTransfers=new CareerTransfers(original,owner);
            var initial=WreckLootReceipts.cards(before,originalTransfers,owner);
            assertEquals(3,initial.size());
            assertEquals("打捞物资已入舱",WreckLootReceipts.claim(before,originalTransfers,owner,initial.get(0),"CLAIM"));
            var image=WreckLootReceipts.portable(before,owner);
            var second=new CargoFixture();
            second.credits.set(first.credits.get());
            var after=sector(recovered,second.cargo);
            if (!owner.equals(reader)) assertThrows(IllegalArgumentException.class,()->WreckLootReceipts.restore(after,reader,image));
            var restore=WreckLootReceipts.restore(after,owner,image);
            var transfers=new CareerTransfers(recovered,owner);
            assertTrue(WreckLootReceipts.cards(after,transfers,owner).isEmpty());
            restore.run();
            assertEquals(initial.subList(1,3),WreckLootReceipts.cards(after,transfers,owner));
            if (!owner.equals(reader)) assertTrue(WreckLootReceipts.cards(after,transfers,reader).isEmpty());
            for (var card:initial) WreckLootReceipts.claim(after,transfers,reader,card,"CLAIM");
            assertEquals(17.5f,second.credits.get());
            assertEquals(owner.equals(reader)?Map.of("supplies",5.25f,"blueprint:rare_hull",.5f):Map.of(),second.goods);
        })));
    }

    @Test void onlyAnExactArchivedSalvageAttemptCanCloseAnInterruptedAuthorityRow() throws Exception {
        var old=new HashMap<String,Object>();
        var authority=sector(old,null);
        try {
            CoopGuestSnapshotStore.clear();
            for (String actor:List.of("A","B","C")) {
                String key="wreck-"+actor;
                var claim=new SharedWreckSalvage.Attempt(key,UUID.randomUUID().toString(),"salPerform");
                assertEquals("GRANTED",SharedWreckSalvage.arbitrate(old,actor,claim,"CLAIM",true,10));
                assertEquals("AUTHORIZED",SharedWreckSalvage.arbitrate(old,actor,claim,"BEGIN",true,11));
                var other=new SharedWreckSalvage.Attempt(key,UUID.randomUUID().toString(),"salPerform");
                publish(actor,other);
                SharedWreckSalvage.reconcileAuthority(authority,"H",12);
                assertEquals("WRITING",state(old,key));
                publish(actor,claim);
                SharedWreckSalvage.reconcileAuthority(authority,"H",13);
                assertEquals("DONE",state(old,key));
            }
        } finally {
            CoopGuestSnapshotStore.clear();
        }
    }

    @Test void hyperspaceDiscoveryPagesIncludeAllReportsBeyondTheFirstNinetySix() {
        var discoveries=IntStream.range(0,193).mapToObj(i->"scan-"+i).toList();
        assertEquals(96,CareerTopography.page(discoveries,0).size());
        assertEquals(96,CareerTopography.page(discoveries,1).size());
        assertEquals(List.of("scan-192"),CareerTopography.page(discoveries,2));
        assertEquals(CareerTopography.page(discoveries,0),CareerTopography.page(discoveries,3));
    }

    private static String state(Map<String,Object> save,String key) {
        return (String)coop.net.CoopJson.parseObject(CareerBoard.table(save,"wreckOperations").get(key)).get("state");
    }

    private static void publish(String actor,SharedWreckSalvage.Attempt attempt) throws Exception {
        var nativeResult=new HashMap<>(attempt.wire());
        nativeResult.put("state","DONE");
        String body=json(Map.of("wreckSalvage",Map.of("wrecks",Map.of(attempt.localKey(),json(nativeResult)))));
        var compressed=new ByteArrayOutputStream();
        try (var stream=new GZIPOutputStream(compressed)) {stream.write(body.getBytes(StandardCharsets.UTF_8));}
        var snapshot=new CoopGuestSnapshot();
        snapshot.setPlayerId(actor);
        snapshot.setSessionId("room");
        snapshot.setCapturedAtMillis(100);
        snapshot.setFleetImage(Base64.getEncoder().encodeToString(compressed.toByteArray()));
        CoopGuestSnapshotStore.publish(actor,snapshot);
    }

    private static SectorAPI sector(Map<String,Object> save,CargoAPI cargo) {
        var data=proxy(FleetDataAPI.class,(method,args)->null);
        var fleet=proxy(CampaignFleetAPI.class,(method,args)->switch(method) {
            case "getCargo" -> cargo;
            case "getFleetData" -> data;
            default -> null;
        });
        return proxy(SectorAPI.class,(method,args)->switch(method) {
            case "getPersistentData" -> save;
            case "getPlayerFleet" -> fleet;
            default -> null;
        });
    }

    private static CargoStackAPI stack(CargoAPI.CargoItemType type,Object item,float count) {
        return proxy(CargoStackAPI.class,(method,args)->switch(method) {
            case "getType" -> type;
            case "getData","getSpecialDataIfSpecial" -> item;
            case "getSize" -> count;
            default -> null;
        });
    }

    private static final class CargoFixture {
        final MutableValue credits=new MutableValue();
        final Map<String,Float> goods=new HashMap<>();
        final CargoAPI cargo=proxy(CargoAPI.class,(method,args)->switch(method) {
            case "getCredits" -> credits;
            case "getCommodityQuantity" -> goods.getOrDefault((String)args[0],0f);
            case "getQuantity" -> goods.getOrDefault(key(args[1]),0f);
            case "addItems" -> {goods.merge(key(args[1]),((Number)args[2]).floatValue(),Float::sum);yield null;}
            default -> null;
        });
        private static String key(Object item) {
            return item instanceof SpecialItemData spec?spec.getId()+":"+spec.getData():(String)item;
        }
    }
}
