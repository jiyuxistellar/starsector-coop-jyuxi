package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.abilities.ScavengeAbility;
import com.fs.starfarer.api.impl.campaign.ids.*;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import com.fs.starfarer.api.loading.AbilitySpecAPI;
import coop.net.MissionTcpRoom312;
import coop.save.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.lwjgl.util.vector.Vector2f;

import static coop.career.DebrisHostJournalTest.with;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.career.DebrisTcpHarness.channel;
import static coop.testing.ApiProxies.*;
import static org.junit.jupiter.api.Assertions.*;

/** Invoke the unmodified RC8 ability button. The map, renderer, settings and dialog dispatch are test doubles. */
class DebrisAbilityTcpTest {
    final DebrisVisitTcpTest v=new DebrisVisitTcpTest();
    final DebrisFirstVisitTest x=v.x;
    final DebrisNativeTcpTest t=v.t;
    final DebrisHostJournalTest f=v.f;
    @BeforeEach void open() throws Exception { v.open(); }
    @AfterEach void close() throws Exception { v.close(); }
    static class Zone extends DebrisFieldTerrainPlugin {
        Zone(CampaignTerrainAPI ref) { entity=ref; params=new DebrisFieldParams(750f,.75f,30f,4f); }
        @Override public boolean containsEntity(SectorEntityToken actor) { return true; }
    }
    static final class Scene {
        String fieldId="debris";
        MemoryAPI shared;
        CustomCampaignEntityAPI pending;
        SectorEntityToken shown;
        LocationAPI location;
        CampaignTerrainAPI original;
        Zone zone;
        boolean removed;
        final Vector2f point=new Vector2f(23,29), cursor=new Vector2f();
        Scene(long seed) {
            var flags=memory(new HashMap<>(Map.of(MemFlags.SALVAGE_SEED,seed)));
            var faction=proxy(FactionAPI.class,(n,a)->"getId".equals(n)?"neutral":null);
            var drops=new ArrayList<>(List.of(DebrisNativeTcpTest.drop("fuel")));
            location=proxy(LocationAPI.class,(n,a)->switch(n) {
                case "getTerrainCopy" -> List.of(original);
                case "getId" -> "system";
                case "addCustomEntity" -> {
                    assertEquals(Entities.DEBRIS_FIELD_SHARED,a[2]);
                    pending=proxy(CustomCampaignEntityAPI.class,(action,args)->switch(action) {
                        case "setMemory" -> { shared=(MemoryAPI)args[0]; yield null; }
                        case "getMemory","getMemoryWithoutUpdate" -> shared;
                        case "getLocation" -> cursor;
                        case "getCustomEntityType" -> Entities.DEBRIS_FIELD_SHARED;
                        default -> null;
                    });
                    yield pending;
                }
                case "removeEntity" -> { assertSame(pending,a[0]); removed=true; yield null; }
                default -> null;
            });
            original=proxy(CampaignTerrainAPI.class,(n,a)->switch(n) {
                case "getContainingLocation" -> location;
                case "getLocation" -> point;
                case "getPlugin" -> zone;
                case "getId" -> fieldId;
                case "isAlive" -> true;
                case "getFaction" -> faction;
                case "getMemoryWithoutUpdate","getMemory" -> flags;
                case "getDropValue" -> List.of();
                case "getDropRandom" -> drops;
                default -> null;
            });
            zone=new Zone(original);
        }
    }
    Scene press(MissionTcpRoom312.End e,boolean depleted) throws Exception {
        var scene=new Scene(SharedDebrisSalvage.cursor(f.world.field,false).seed());
        if (depleted) scene.zone.setScavenged(true);
        var saved=t.worlds.get(e);
        var actor=with(CampaignFleetAPI.class,saved.getPlayerFleet(),Map.of("isPlayerFleet",true,
                "getContainingLocation",scene.location,"getAbilities",Map.of()));
        var ui=proxy(CampaignUIAPI.class,(n,a)->switch(n) {
            case "showInteractionDialog" -> {
                assertTrue(scene.removed);
                assertInstanceOf(RuleBasedInteractionDialogPluginImpl.class,a[0]);
                scene.shown=(SectorEntityToken)a[1];
                yield true;
            }
            case "getCurrentInteractionDialog" -> x.dialogs.get(e.id());
            default -> null;
        });
        var spec=proxy(AbilitySpecAPI.class,(n,a)->n.equals("getDurationDays")?.001f:null);
        Global.setSettings(with(SettingsAPI.class,Global.getSettings(),Map.of("getAbilitySpec",spec)));
        var sector=with(SectorAPI.class,saved,Map.of("getPlayerFleet",actor,"getCampaignUI",ui,
                "getAllLocations",List.of(scene.location)));
        t.worlds.put(e,sector);
        Global.setSector(sector);
        channel(e).accepted(null);
        var ability=new ScavengeAbility();
        ability.init("scavenge",actor);
        assertEquals(!depleted,ability.isUsable());
        ability.pressButton();
        if (!depleted) {
            assertNotNull(scene.shown);
            assertSame(scene.pending,scene.shown);
            assertSame(scene.zone,scene.shared.get(MemFlags.SALVAGE_DEBRIS_FIELD));
            assertEquals(scene.point,scene.cursor);
            x.nativeTargets.put(e.id(),scene.shown);
        }
        return scene;
    }
    @ParameterizedTest @ValueSource(ints={2,3})
    void standardButtonToDefaultRegistration(int seats) throws Exception {
        var a=x.connect(seats);
        var scene=press(a,false);
        assertEquals("OFFERED",x.request(a).get("state"));
        assertFalse(scene.zone.isScavenged());
        assertEquals(Set.of(x.visit("A").get("id")),CareerBoard.table(f.host,"debrisOperations").keySet());
        assertTrue(CoopDebrisFence.busy(f.host,"A"));
        assertTrue(f.proofs().isEmpty());
        assertEquals(1000f,f.a.hold.resources());
    }
    @ParameterizedTest @ValueSource(ints={2,3})
    void buttonToConfirmedHostRollAndIndependentGuestMap(int seats) throws Exception {
        var a=v.start(seats);
        var scene=press(a,false);
        var op=v.offer(a);
        v.confirm(a,"coopDebrisRetry");
        assertEquals(COMMITTED,f.journal.inspect(op),channel(a).notice()+x.lines.toString());
        v.receive(a,f.a,1);
        assertEquals(5f,f.a.hold.goods.get("metals"));
        assertFalse(f.a.hold.goods.containsKey("fuel"));
        assertFalse(scene.zone.isScavenged());
        t.sync(a,a.session.peerSessionId());
        t.waitFor(()->scene.zone.isScavenged());
        assertEquals(SharedDebrisSalvage.cursor(f.world.field,false),SharedDebrisSalvage.cursor(scene.zone,false));
        if (seats==3) {
            var b=t.room.ends.get(2);
            t.sync(b,b.session.peerSessionId());
            t.waitFor(()->x.setup.b.map.field.isScavenged());
            assertFalse(x.setup.b.map.fields.get(1).isScavenged());
            assertTrue(f.b.cards().isEmpty());
        }
        System.out.println("B16 BUTTON seats="+seats+" pressButton=true dialog=true productionChannel=true guestTable=fuel H=metals issued="+
                f.a.hold.goods+" cursor="+SharedDebrisSalvage.cursor(scene.zone,false).wire());
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({"2,19dc","3,19dc","2,19c3","3,19c3"})
    void d06RegisteredField(int seats,String id) throws Exception {
        var a=v.start(seats);
        boolean gate="19dc".equals(id);
        f.world.originalId=id;
        float density=gate?.5175509f:.5703561f;
        f.world.generated(gate?509.54767f:400f,density);
        var center=f.world.center;
        if(gate) center.set(-9565.953f,15811.299f); else center.set(24030.52f,-520.0359f);
        var pos=gate?new Vector2f(-10783.258f,14992.763f):new Vector2f(24034.541f,-255.9391f);
        var mirror=with(CampaignFleetAPI.class,x.setup.a.mirror,Map.of("getLocation",pos));
        coop.fleet.CoopGuestMirrorHandle.publish("A",mirror,x.setup.a.ids);
        assertFalse(f.world.field.containsEntity(mirror));
        if(gate){
            assertFalse(SharedDebrisSalvage.eligible(mirror,f.world.field));
            // Position after applying the separate 19db orbit test.
            center.set(-10762.526f,15022.405f);
        }
        assertTrue(SharedDebrisSalvage.eligible(mirror,f.world.field));
        f.ticket=f.newTicket("A",id);
        f.a.hold.goods.put("crew",316f);
        f.a.hold.goods.put("heavy_machinery",42f);
        f.world.field.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED,gate?-5792447049969895686L:2348433997089198645L);
        var scene=press(a,false);
        scene.fieldId=id;
        for(var field:List.of(f.world.field,scene.zone)){
            field.getParams().baseSalvageXP=0;
            field.getParams().defenderProb=0f;
            field.getParams().density=density;
            field.getParams().baseDensity=1f;
        }
        var basic=new com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData();
        basic.group="basic";basic.value=gate?7547:7000;
        f.world.terrainValue.clear();f.world.terrainValue.add(basic);
        f.world.terrainRandom.clear();
        var economy=DebrisHistoricTerrainTest.prices();
        t.worlds.put(t.room.host,with(SectorAPI.class,t.worlds.get(t.room.host),Map.of("getEconomy",economy)));
        var op=v.offer(a);
        assertEquals(id,op.field());
        assertEquals(BEFORE,f.journal.inspect(op));
        assertTrue(f.proofs().isEmpty());assertFalse(scene.zone.isScavenged());
        assertEquals(316f,f.a.hold.goods.get("crew"));assertEquals(42f,f.a.hold.goods.get("heavy_machinery"));
        v.confirm(a,"coopDebrisRetry");
        assertEquals(COMMITTED,f.journal.inspect(op),channel(a).notice()+x.lines.toString());
        assertEquals(0f,f.world.field.getExpander().getBrightness());
        var cards=WreckLootReceipts.cards(t.worlds.get(a),f.a.transfers,"A");
        assertFalse(cards.isEmpty());
        v.receive(a,f.a,cards.size());
        System.out.println("D06 terrain="+id+" basic="+basic.value+" expansion=0 preserved density="+density+" crew/machinery=316/42 COMMITTED seats="+seats+" claimed="+f.a.hold.goods);
    }
    @Test void depletedTerrainCannotOpenAnInteraction() throws Exception {
        var a=v.start(2);
        var s=press(a,true);
        assertNull(s.shown);
        assertNull(s.pending);
        assertTrue(CareerBoard.table(f.host,"debrisOperations").isEmpty());
    }

    @ParameterizedTest @ValueSource(ints={0,1})
    void v03CargoSeparatorOnlyWhenEmpty(int qty) throws Exception {
        var a=v.start(2);
        var sector=t.worlds.get(a);
        var player=sector.getPlayerFleet();
        f.a.hold.goods.clear();
        f.a.hold.goods.put("crew",350f);f.a.hold.goods.put("heavy_machinery",45f);
        f.a.hold.goods.put("supplies",151f);f.a.hold.goods.put("fuel",138f);
        var stacks=new ArrayList<>(player.getCargo().getStacksCopy());
        stacks.add(proxy(CargoStackAPI.class,(n,args)->switch(n) {
            case "getType" -> CargoAPI.CargoItemType.NULL;
            case "isNull" -> true;
            case "getSize" -> (float)qty;
            default -> null;
        }));
        var cargo=with(CargoAPI.class,player.getCargo(),Map.of("getStacksCopy",stacks));
        var wrapped=with(CampaignFleetAPI.class,player,Map.of("getCargo",cargo));
        var view=with(SectorAPI.class,sector,Map.of("getPlayerFleet",wrapped));
        Global.setSector(view);
        var image=CoopGuestSnapshotFactory.capture(view,"session","A","A","campaign","seed",400);
        assertEquals(4,image.getCargo().size());
        assertEquals(qty!=0,image.getFleetImage().isEmpty());
        if(qty==0)assertEquals(new CoopDebrisArchive.Materials(350,45),CoopDebrisArchive.materials(image));
    }
    @Test void d06MbomboRealContainsWithMutexAndIndependentGuard() throws Exception {
        var loc=proxy(LocationAPI.class,(n,args)->null);
        var m=memory(new HashMap<>(Map.of(MemFlags.SALVAGE_SEED,2348433997089198645L)));
        var basic=new com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData();
        basic.group="basic";basic.value=7000;
        var ref=proxy(CampaignTerrainAPI.class,(n,args)->switch(n){
            case "getId" -> "19c3";
            case "isAlive" -> true;
            case "getLocation" -> new Vector2f(24030.52f,-520.0359f);
            case "getContainingLocation" -> loc;
            case "getMemoryWithoutUpdate","getMemory" -> m;
            case "getDropValue" -> List.of(basic);
            case "getDropRandom" -> List.of();
            default -> null;
        });
        var field=new DebrisFieldTerrainPlugin();
        var params=new DebrisFieldTerrainPlugin.DebrisFieldParams(400f,.5703561f,1e7f,0f);
        params.source=DebrisFieldTerrainPlugin.DebrisFieldSource.GEN;
        field.init("debris_field",ref,params);
        var actorMemory=memory(new HashMap<>());
        var pos=new Vector2f(24034.541f,-255.9391f);
        var mirror=proxy(CampaignFleetAPI.class,(n,args)->switch(n){
            case "getLocation" -> pos;
            case "getContainingLocation" -> loc;
            case "getMemoryWithoutUpdate" -> actorMemory;
            case "isAlive" -> true;
            default -> null;
        });
        assertFalse(field.containsEntity(mirror));
        assertThrows(IllegalArgumentException.class,()->DebrisFirstVisit.supported(mirror,field));
        coop.fleet.CoopGuestMirrorHandle.publish("A",mirror);
        params.source=DebrisFieldTerrainPlugin.DebrisFieldSource.BATTLE;
        assertThrows(IllegalArgumentException.class,()->DebrisFirstVisit.supported(mirror,field));
        params.source=DebrisFieldTerrainPlugin.DebrisFieldSource.GEN;
        DebrisFirstVisit.supported(mirror,field);
        assertTrue(SharedDebrisSalvage.eligible(mirror,field));
        assertEquals(0f,field.getExpander().getBrightness());
        pos.set(24030.52f,-397.0359f);
        DebrisFirstVisit.supported(mirror,field);
        pos.y=0;
        assertThrows(IllegalArgumentException.class,()->DebrisFirstVisit.supported(mirror,field));
        pos.y=-397.0359f;
        actorMemory.set("$terrain_mutex_key","other");
        assertTrue(field.isPreventedFromAffecting(mirror));
        assertThrows(IllegalArgumentException.class,()->DebrisFirstVisit.supported(mirror,field));
        actorMemory.unset("$terrain_mutex_key");
        field.getParams().baseSalvageXP=100;
        assertThrows(IllegalArgumentException.class,()->DebrisFirstVisit.supported(mirror,field));
        field.getParams().baseSalvageXP=0;
        m.unset(MemFlags.SALVAGE_SEED);
        assertThrows(IllegalArgumentException.class,()->DebrisFirstVisit.supported(mirror,field));
    }
    @ParameterizedTest @org.junit.jupiter.params.provider.CsvSource({
            "2,1fed,427.6162,0.10021377,-8854979301927800269,7138",
            "3,1fed,427.6162,0.10021377,-8854979301927800269,7138",
            "2,2438,238.58966,0.10010756,-4861357031604208517,6192",
            "3,2438,238.58966,0.10010756,-4861357031604208517,6192"})
    void currentNaturalSeed(int seats,String id,float width,float density,long seed,int value) throws Exception {
        var a=v.start(seats);
        f.world.originalId=id;
        f.world.generated(width,density);
        boolean original=id.equals("1fed");
        var center=f.world.center;
        if(original)center.set(-5304.0215f,8023.1743f);else center.set(2273.3276f,849.7717f);
        var mirror=with(CampaignFleetAPI.class,x.setup.a.mirror,Map.of("getLocation",new Vector2f(center)));
        coop.fleet.CoopGuestMirrorHandle.publish("A",mirror,x.setup.a.ids);
        assertTrue(SharedDebrisSalvage.eligible(mirror,f.world.field));
        float crew=original?350f:258f, machinery=original?25f:33f;
        f.ticket=f.newTicket("A",id);
        f.a.hold.goods.put("crew",crew);
        f.a.hold.goods.put("heavy_machinery",machinery);
        f.world.field.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED,seed);
        var scene=press(a,false);
        scene.fieldId=id;
        for(var field:List.of(f.world.field,scene.zone)){
            field.getParams().baseSalvageXP=0;
            field.getParams().defenderProb=0f;
            field.getParams().density=density;
            field.getParams().baseDensity=1f;
        }
        var basic=new com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData();
        basic.group="basic";basic.value=value;
        f.world.terrainValue.clear();f.world.terrainValue.add(basic);
        f.world.terrainRandom.clear();
        var economy=DebrisHistoricTerrainTest.prices();
        t.worlds.put(t.room.host,with(SectorAPI.class,t.worlds.get(t.room.host),Map.of("getEconomy",economy)));
        var op=v.offer(a);
        assertEquals(id,op.field());
        assertEquals(BEFORE,f.journal.inspect(op));
        assertTrue(f.proofs().isEmpty());assertFalse(scene.zone.isScavenged());
        assertEquals(crew,f.a.hold.goods.get("crew"));assertEquals(machinery,f.a.hold.goods.get("heavy_machinery"));
        v.confirm(a,"coopDebrisRetry");
        assertEquals(COMMITTED,f.journal.inspect(op),channel(a).notice()+x.lines.toString());
        var body=coop.net.CoopJson.parseObject(f.proofs().get(op.id()));
        var loss=coop.save.CoopDebrisArchive.Materials.read(body.get("debit"));
        assertTrue(loss.machinery()+loss.crew()>0);
        System.out.println("FIELD "+id+" participants="+seats+" loss="+loss+" op="+op.id());
        var cards=WreckLootReceipts.cards(t.worlds.get(a),f.a.transfers,"A");
        assertFalse(cards.isEmpty());
        v.receive(a,f.a,cards.size());
        System.out.println("natural terrain="+id+" basic="+basic.value+" density="+density+" crew/machinery="+crew+"/"+machinery+" COMMITTED seats="+seats+" claimed="+f.a.hold.goods);
    }

    @Test void spentBattleHasNoIndependentXpAndShipProof() {
        var zone=new Scene(-4074733391011138714L).zone;
        zone.getParams().baseSalvageXP=1567;
        zone.getParams().defenderProb=0;
        zone.getEntity().getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SPECIAL_DATA,"ship-recovery");
        var check=DebrisNativeSource.inspect(zone);
        assertEquals("",check.signature());
        assertTrue(check.reasons().contains("XP=1567"));
        assertTrue(check.reasons().contains("SPECIAL"));
        zone.getParams().baseSalvageXP=0;
        assertEquals("",DebrisNativeSource.signature(zone));
    }
}
