package coop.career;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.procgen.*;
import com.fs.starfarer.api.impl.campaign.procgen.themes.SalvageEntityGeneratorOld;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageEntity;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.save.*;
import java.nio.file.*;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.stream.Stream;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;
import static coop.career.DebrisHostJournalTest.with;
import static coop.compat.CoopNexCommandLedger.json;

/** Numeric RC8 save parameters. No game deserialization, no real player and no synthetic approval. */
class DebrisHistoricTerrainTest {
    private static final Path DATA=Path.of("src/test/resources/coop/b16rc8");
    @TestFactory Stream<DynamicTest> archivedFields() throws Exception {
        var fields=Files.readAllLines(DATA.resolve("fields.tsv"));
        assertEquals(111,fields.size());
        return fields.stream().skip(1).map(line -> {
            var row=line.split("\t");
            return DynamicTest.dynamicTest(row[0]+" "+row[1],()->run(row));
        });
    }

    static EconomyAPI prices() throws Exception {
        var weights=new ArrayList<DropGroupRow>();
        var prices=new HashMap<String,Float>();
        for (String line : Files.readAllLines(DATA.resolve("prices.tsv")).subList(1,6)) {
            var r=line.split("\t");
            if (!r[1].equals("0")) weights.add(new DropGroupRow(r[0],"basic",Float.parseFloat(r[1])));
            prices.put(r[0],Float.parseFloat(r[2]));
        }
        Global.setSettings(with(SettingsAPI.class,Global.getSettings(),Map.of("getAllSpecs",weights)));
        return proxy(EconomyAPI.class,(m,a)->{
            if (!m.equals("getCommoditySpec")) return null;
            String id=(String)a[0];
            return proxy(CommoditySpecAPI.class,(key,args)->switch (key) {
                case "getBasePrice" -> Objects.requireNonNull(prices.get(id));
                case "getLowerCaseName","getId" -> id;
                default -> null;
            });
        });
    }
    private static void run(String[] r) throws Exception {
        run(r,UnaryOperator.identity(),UnaryOperator.identity());
    }
    static Map<String,Float> run(String[] r,UnaryOperator<CampaignFleetAPI> host,
                                 UnaryOperator<CampaignFleetAPI> applicant) throws Exception {
        var fixture=new DebrisHandoffTest();
        fixture.open();
        var f=fixture.f;
        try {
            DebrisFieldTerrainPlugin field=f.world.fields.get(0);
            field.getParams().density=Float.parseFloat(r[3]);
            field.getParams().baseDensity=Float.parseFloat(r[4]);
            field.getParams().baseSalvageXP=Long.parseLong(r[5]);
            var flags=field.getEntity().getMemoryWithoutUpdate();
            flags.set(MemFlags.SALVAGE_SEED,Long.parseLong(r[2]));
            if (r[6].equals("1")) flags.set(MemFlags.SALVAGE_SPECIAL_DATA,"unsupported");
            if (r[7].equals("1")) fixture.addStock();
            if (r[8].equals("1")) field.setScavenged(true);
            var data=new SalvageEntityGenDataSpec.DropData();
            data.group="basic"; data.value=Integer.parseInt(r[9]);
            f.world.terrainValue.add(data);
            var cursor=SharedDebrisSalvage.cursor(field,false);
            var actor=applicant.apply(f.a.actor);
            var archive=f.archived("A").encodeBody();
            if (!r[1].equals("ORDINARY")) {
                assertThrows(IllegalStateException.class,()->f.journal.registerRemote(f.ticket,actor,field));
                assertTrue(CareerBoard.table(f.host,"debrisOperations").isEmpty());
                assertTrue(f.proofs().isEmpty());
                assertEquals(archive,f.archived("A").encodeBody());
                assertEquals(cursor,SharedDebrisSalvage.cursor(field,false));
                System.out.println("B16 FIELD "+r[0]+" "+r[1]+" excluded");
                return Map.of();
            }
            var economy=prices();
            Global.setSector(with(SectorAPI.class,Global.getSector(),Map.of("getEconomy",economy,
                    "getPlayerFleet",host.apply(Global.getSector().getPlayerFleet()))));
            f.journal.registerRemote(f.ticket,actor,field);
            var offer=DebrisNativeResume.offer(f.host,"A","campaign","seed");
            assertEquals(f.ticket.binding(),offer.get("ticket"));
            var original=Global.getSector();
            Global.setSector(f.a.sector);
            CoopDebrisCargo.holdOffered(f.a.sector,"A","campaign","seed",f.ticket.binding(),
                    (String)offer.get("revision"),(String)offer.get("before"),(String)offer.get("challenge"));
            var receipt=CoopJson.parseObject((String)f.a.sector.getPersistentData()
                    .get("coop.guestSnapshots.debrisHold.v1")).get("hash");
            Global.setSector(original);
            assertTrue(f.journal.confirmOffer(f.ticket,(String)receipt,()->true));
            assertTrue(f.journal.beginRegistered(f.ticket,actor,()->true));
            var proof=CoopJson.parseObject(f.proofs().get(f.ticket.id()));
            assertEquals(cursor,SharedDebrisSalvage.cursor(field,false));
            assertEquals(archive,f.archived("A").encodeBody());
            assertEquals(1000f,f.a.hold.resources());
            var expected=stock(f,field,economy,applicant);
            Global.setSector(original);
            assertEquals(expected.batch(),proof.get("batch"));
            assertEquals(expected.cursor(),proof.get("end"));
            assertEquals(new CoopDebrisArchive.Materials(500,500).minus(CoopDebrisArchive.Materials.read(proof.get("debit"))),
                    expected.materials());
            assertEquals(1000f,f.a.hold.resources());
            assertEquals(cursor,SharedDebrisSalvage.cursor(field,false));
            assertEquals(DebrisHostJournal.Step.DEBIT,f.journal.advance(f.ticket));
            assertEquals(expected.materials(),CoopDebrisArchive.materials(f.archived("A")));
            assertTrue(CoopGuestFleetImage.portableSalvage(f.archived("A")).isEmpty());
            fixture.reload();
            assertEquals(DebrisHostJournal.Step.DEBIT,f.journal.inspect(f.ticket));
            f.finish(f.ticket);
            assertEquals(expected.cursor(),SharedDebrisSalvage.cursor(f.world.field,false).wire());
            assertTrue(f.journal.syncGuest(f.ticket,f.a.sector,"A"));
            assertEquals(expected.materials(),NativeDebrisRoll.held(f.a.actor));
            assertFalse(f.journal.syncGuest(f.ticket,f.a.sector,"A"));
            var expectedGoods=new TreeMap<>(expected.loot());
            expectedGoods.merge("ore",20f,Float::sum);
            expectedGoods.merge(Commodities.CREW,expected.materials().crew(),Float::sum);
            expectedGoods.merge(Commodities.HEAVY_MACHINERY,expected.materials().machinery(),Float::sum);
            assertEquals(expectedGoods,fixture.receive(f.a,1000,expected.loot().size()));
            fixture.reload();
            var blank=f.new Guest("A",false);
            blank.restore(f.archived("A"));
            assertEquals(expectedGoods,blank.hold.goods);
            assertTrue(blank.cards().isEmpty());
            assertEquals(expected.cursor(),SharedDebrisSalvage.cursor(f.world.field,false).wire());
            System.out.println("B16 FIELD "+r[0]+" "+r[1]+" "+json(Map.of("id",f.ticket.id(),"debit",proof.get("debit"),
                    "before",cursor.wire(),"after",proof.get("end"),"batch",expected.batch(),"goods",DebrisHandoffTest.stringify(expectedGoods))));
            return expectedGoods;
        } finally { fixture.close(); }
    }

    private static final class Continue extends RuntimeException {}
    // Run the stock two commands against a separate hold. The no-accident UI handoff is the only
    // intercepted operation. The second command produces its own manifest and writes the real cursor.
    private record Stock(String batch,String cursor,CoopDebrisArchive.Materials materials,Map<String,Float> loot) {}
    private static Stock stock(DebrisHostJournalTest f,DebrisFieldTerrainPlugin registered,EconomyAPI economy,
                               UnaryOperator<CampaignFleetAPI> applicant) throws Exception {
        var world=new SharedDebrisSalvageTest.World(2);
        var field=world.fields.get(0);
        SharedDebrisSalvage.applyCursor(field,SharedDebrisSalvage.cursor(registered,false),false);
        field.getParams().baseDensity=registered.getParams().baseDensity;
        world.terrainValue.addAll(registered.getEntity().getDropValue());
        var hold=new SharedDebrisSalvageTest.Hold();
        hold.goods.putAll(f.a.hold.goods);
        var sector=SharedDebrisSalvageTest.nativeSector(new HashMap<>(),world.location,hold);
        Global.setSector(with(SectorAPI.class,sector,Map.of("getEconomy",economy,
                "getPlayerFleet",applicant.apply(sector.getPlayerFleet()))));
        var spec=SalvageEntityGeneratorOld.getSalvageSpec(Entities.DEBRIS_FIELD_SHARED);
        spec.getDropRandom().clear();
        spec.getDropValue().clear();
        spec.getDropValue().addAll(field.getEntity().getDropValue());
        var mem=field.getEntity().getMemoryWithoutUpdate();
        mem.set(MemFlags.SALVAGE_DEBRIS_FIELD,field);
        var flags=(MemoryAPI)Proxy.newProxyInstance(MemoryAPI.class.getClassLoader(),new Class<?>[]{MemoryAPI.class},
                (o,m,a)->{
                    if (m.getName().equals("set") && "$option".equals(a[0]) && "salPerform".equals(a[1]))
                        throw new Continue();
                    return m.invoke(mem,a);
                });
        var target=proxy(SectorEntityToken.class,(m,a)->switch(m){
            case "getMemoryWithoutUpdate" -> flags;
            case "getCustomEntityType" -> Entities.DEBRIS_FIELD_SHARED;
            case "getDropRandom","getDropValue" -> List.of();
            default -> null;
        });
        var loot=new ArrayList<String>();
        var received=new TreeMap<String,Float>();
        var visual=proxy(VisualPanelAPI.class,(m,a)->{
            if (m.equals("showLoot")) {
                for (var stack:((CargoAPI)a[1]).getStacksCopy())
                    received.merge(stack.getCommodityId(),stack.getSize(),Float::sum);
                var effects=SalvageAssets.manifest((CargoAPI)a[1],"wreck-loot:"+f.ticket.id()+":","A");
                loot.add(json(Map.of("site",f.ticket.site(),"assets",effects.stream().map(CareerTransfers.Effect::wire).toList())));
            }
            return null;
        });
        var dialog=proxy(InteractionDialogAPI.class,(m,a)->switch(m) {
            case "getInteractionTarget" -> target;
            case "getOptionPanel" -> proxy(OptionPanelAPI.class,(name,args)->null);
            case "getTextPanel" -> proxy(TextPanelAPI.class,(name,args)->null);
            case "getVisualPanel" -> visual;
            default -> null;
        });
        var scopes=Map.of(MemKeys.ENTITY,flags);
        var sound=Global.getSoundPlayer();
        try {
            Global.setSoundPlayer(proxy(SoundPlayerAPI.class,(m,a)->null));
            try { assertTrue(new SalvageEntity().execute("stock",dialog,Misc.tokenize("checkAccidents"),scopes)); }
            catch (Continue noAccident) { assertEquals(1000f,hold.resources()); }
            assertTrue(new SalvageEntity().execute("stock",dialog,Misc.tokenize("performSalvage"),scopes));
        } finally { Global.setSoundPlayer(sound); }
        assertEquals(1000f,f.a.hold.resources());
        assertTrue(loot.size()<=1);
        return new Stock(loot.isEmpty()?json(Map.of("site",f.ticket.site(),"assets",List.of())):loot.get(0),
                SharedDebrisSalvage.cursor(field,false).wire(),NativeDebrisRoll.held(sector.getPlayerFleet()),received);
    }
}
