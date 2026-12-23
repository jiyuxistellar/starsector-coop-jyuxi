package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.PlanetaryShieldIntel;
import com.fs.starfarer.api.util.MutableValue;
import coop.compat.CoopNexCommandLedger;
import coop.save.CoopGuestSnapshotFactory;
import coop.save.CoopGuestSnapshotStore;
import coop.testing.ApiProxies;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import static com.fs.starfarer.api.impl.campaign.procgen.themes.MiscellaneousThemeGenerator.PLANETARY_SHIELD_PLANET;
import static com.fs.starfarer.api.impl.campaign.procgen.themes.MiscellaneousThemeGenerator.PLANETARY_SHIELD_PLANET_KEY;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeRedPlanetBlueprintTest {
    private final SectorAPI prior=Global.getSector();
    private final FactoryAPI factory=Global.getFactory();
    private final SettingsAPI settings=Global.getSettings();
    @BeforeEach void settings(){Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void restore(){Global.setSector(prior);Global.setFactory(factory);Global.setSettings(settings);}

    @TestFactory Stream<DynamicTest> onlyTheWinnerOpensTheNativeBlueprintLoot(){
        return FourPlayerCareerOrdersTest.ROOM.stream().map(owner->DynamicTest.dynamicTest(owner+" planetary shield",()->{
            var authority=new PlanetLoot();var winning=new PlanetLoot();
            var first=new SharedWreckSalvage.Attempt("red-planet",UUID.randomUUID().toString(),NativeRedPlanetBlueprint.PICK);
            authority.planetMemory.unset("$defenderFleetDefeated");
            assertFalse(SharedWreckSalvage.eligible(authority.sector,authority.fleet,first));
            authority.planetMemory.set("$defenderFleetDefeated",true);
            assertTrue(SharedWreckSalvage.eligible(authority.sector,authority.fleet,first));
            SharedWreckSalvage.Route route=(attempt,verb)->SharedWreckSalvage.arbitrate(authority.save,owner,attempt,verb,
                    SharedWreckSalvage.eligible(authority.sector,authority.fleet,attempt));
            winning.enter();
            assertTrue(SharedWreckSalvage.matches(winning.sector,winning.dialog,NativeRedPlanetBlueprint.PICK));
            SharedWreckSalvage.execute(winning.sector,owner,winning.dialog,winning.scopes,NativeRedPlanetBlueprint.PICK,route);
            assertEquals(List.of("industry_bp:planetaryshield:1"),winning.prizes);
            assertEquals(1,winning.lootPanels);assertTrue(NativeRedPlanetBlueprint.claimed(winning.sector,winning.planet));
            winning.onLootDismissed.coreUIDismissed();assertEquals(PlanetaryShieldIntel.FINISHED_XP,winning.experience);
            SharedWreckSalvage.execute(winning.sector,owner,winning.dialog,winning.scopes,NativeRedPlanetBlueprint.PICK,route);
            assertEquals(1,winning.lootPanels);
            for(String observer:FourPlayerCareerOrdersTest.ROOM) if(!observer.equals(owner)){
                var replica=new PlanetLoot();replica.enter();
                SharedWreckSalvage.execute(replica.sector,observer,replica.dialog,replica.scopes,NativeRedPlanetBlueprint.PICK,
                        (attempt,verb)->SharedWreckSalvage.arbitrate(authority.save,observer,attempt,verb,true));
                assertEquals(0,replica.lootPanels);assertTrue(replica.prizes.isEmpty());assertEquals(0,replica.experience);
                assertTrue(NativeRedPlanetBlueprint.claimed(replica.sector,replica.planet));
            }
        }));
    }

    @Test void anInterruptedReadbackReplaysTheOriginalReceiptOnlyOnce(){
        var world=new PlanetLoot();world.enter();
        var a=new SharedWreckSalvage.Attempt("red-planet",UUID.randomUUID().toString(),NativeRedPlanetBlueprint.PICK);
        var row=new LinkedHashMap<String,Object>(a.wire());row.put("state","APPLYING");
        SharedWreckSalvage.local(world.sector,"A").put(a.localKey(),CoopNexCommandLedger.json(row));
        var replayed=new ArrayList<SharedWreckSalvage.Attempt>();
        SharedWreckSalvage.Route route=(attempt,verb)->{assertEquals("DONE",verb);replayed.add(attempt);return "DONE";};
        SharedWreckSalvage.flush(world.sector,"A",route);assertTrue(replayed.isEmpty());
        NativeRedPlanetBlueprint.finishReplica(world.sector,a.key());
        SharedWreckSalvage.flush(world.sector,"A",route);SharedWreckSalvage.flush(world.sector,"A",route);
        assertEquals(List.of(a),replayed);assertTrue(world.prizes.isEmpty());
    }

    @Test void theNativeGeneratedShieldSurvivesLossOfTheCheckoutConfirmation() {
        var authority = new PlanetLoot();
        var winner = new PlanetLoot();
        winner.escrowSupported = true;
        winner.interruptAfterEscrow = true;
        winner.enter();
        var issued = new ArrayList<SharedWreckSalvage.Attempt>();
        SharedWreckSalvage.Route route = (attempt, verb) -> {
            if ("DONE".equals(verb)) { issued.add(attempt); return null; }
            return SharedWreckSalvage.arbitrate(authority.sector,"B",authority.fleet,attempt,verb,10);
        };
        SharedWreckSalvage.execute(winner.sector,"B",winner.dialog,winner.scopes,NativeRedPlanetBlueprint.PICK,route);
        assertEquals(0,winner.lootPanels);
        assertEquals(List.of("industry_bp:planetaryshield:1"),winner.prizes);
        assertEquals(1,issued.size());
        assertEquals(PlanetaryShieldIntel.FINISHED_XP,winner.experience);
        assertTrue(NativeRedPlanetBlueprint.claimed(winner.sector,winner.planet));
        var attempt = issued.get(0);
        var another = new SharedWreckSalvage.Attempt(attempt.key(),UUID.randomUUID().toString(),NativeRedPlanetBlueprint.PICK);
        assertEquals("DENIED",SharedWreckSalvage.arbitrate(authority.sector,"C",authority.fleet,another,"CLAIM",11));

        var portable = new LinkedHashMap<>(WreckLootReceipts.portable(winner.sector,"B"));
        portable.remove("wrecks"); // The original escrow payload reached the archive before the completion receipt.
        assertTrue(WreckLootReceipts.capturedPlanetaryShield(portable,attempt,"B"));
        assertFalse(WreckLootReceipts.capturedPlanetaryShield(portable,another,"B"));
        var priorFactory = Global.getFactory();
        try {
            CoopGuestSnapshotStore.clear();
            CareerAssetCheckpointTest.installArchiveEngine();
            var before = new CareerAssetCheckpointTest.Assets("B",0);
            WreckLootReceipts.restore(before.sector,"B",portable).run();
            var saved = CoopGuestSnapshotFactory.capture(before.sector,"room","B","Guest","campaign","seed",1_000);
            assertFalse(saved.getFleetImage().isEmpty());
            assertTrue(CoopGuestSnapshotStore.rememberComplete(authority.save,saved));
            SharedWreckSalvage.reconcileAuthority(authority.sector,"H",12);
            assertTrue(NativeRedPlanetBlueprint.claimed(authority.sector,authority.planet));
            assertEquals("TAKEN",SharedWreckSalvage.arbitrate(authority.sector,"C",authority.fleet,another,"CLAIM",13));

            var fresh = new PlanetLoot();
            WreckLootReceipts.restore(fresh.sector,"B",portable).run();
            var transfers = new CareerTransfers(fresh.save,"room");
            var card = WreckLootReceipts.cards(fresh.sector,transfers,"B").get(0);
            assertTrue(WreckLootReceipts.cards(fresh.sector,transfers,"C").isEmpty());
            assertEquals("打捞物资已入舱",WreckLootReceipts.claim(fresh.sector,transfers,"B",card,"CLAIM"));
            WreckLootReceipts.claim(fresh.sector,transfers,"B",card,"CLAIM");
            assertEquals(1f,fresh.shields);
        } finally {
            CoopGuestSnapshotStore.clear();
            Global.setFactory(priorFactory);
        }
    }

    private static final class PlanetLoot {
        final Map<String,Object> save=new HashMap<>();
        final MemoryAPI planetMemory=ApiProxies.memory(new HashMap<>()),worldMemory=ApiProxies.memory(new HashMap<>());
        final Map<String,MemoryAPI> scopes=Map.of(MemKeys.ENTITY,planetMemory);
        final LocationAPI location=proxy(LocationAPI.class,(n,a)->null);
        final List<String> prizes=new ArrayList<>();
        final List<CargoStackAPI> nativeStacks=new ArrayList<>();
        boolean escrowSupported;
        boolean interruptAfterEscrow;
        float shields;
        int lootPanels;
        long experience;
        CoreInteractionListener onLootDismissed;
        final PlanetSpecAPI spec=proxy(PlanetSpecAPI.class,(n,a)->null);
        final PlanetAPI planet=proxy(PlanetAPI.class,(n,a)->switch(n){
            case "getId"->"red-planet";case "isAlive"->true;case "getMemoryWithoutUpdate"->planetMemory;case "getContainingLocation"->location;
            case "getSpec"->spec;case "getLocation"->new Vector2f();case "getDropValue","getDropRandom"->List.of();default->null;
        });
        final CargoAPI cargo=proxy(CargoAPI.class,(n,a)->switch(n){
            case "isEmpty"->true;
            case "getCredits" -> escrowSupported ? new MutableValue(0f) : null;
            case "getStacksCopy" -> escrowSupported ? List.copyOf(nativeStacks) : null;
            case "addSpecial" -> {
                var item=(SpecialItemData)a[0];
                float quantity=((Number)a[1]).floatValue();
                prizes.add(item.getId()+":"+item.getData()+":"+(int)quantity);
                nativeStacks.add(shieldStack(item,quantity));
                yield null;
            }
            default->null;
        });
        final CargoAPI personalCargo=proxy(CargoAPI.class,(n,a)->switch(n){
            case "getCredits" -> new MutableValue(0f);
            case "getStacksCopy" -> shields <= 0 ? List.of() : List.of(shieldStack(new SpecialItemData("industry_bp","planetaryshield"),shields));
            case "getQuantity" -> shields;
            case "addItems" -> { shields += ((Number)a[2]).floatValue(); yield null; }
            default -> null;
        });
        final CampaignFleetAPI fleet=proxy(CampaignFleetAPI.class,(n,a)->switch(n){
            case "isAlive"->true;case "getCargo"->personalCargo;case "getLocation"->new Vector2f();case "getContainingLocation"->location;default->null;
            case "getFleetData" -> proxy(FleetDataAPI.class,(name,args)->null);
        });
        final SectorAPI sector=proxy(SectorAPI.class,(n,a)->switch(n){
            case "getPersistentData"->save;case "getMemoryWithoutUpdate"->worldMemory;case "getPlayerFleet"->fleet;
            case "getDifficulty"->"normal";case "getEntityById"->"red-planet".equals(a[0])?planet:null;
            case "getIntelManager"->proxy(IntelManagerAPI.class,(method,args)->method.equals("getIntel")?List.of():null);
            case "getPlayerPerson"->proxy(PersonAPI.class,(method,args)->method.equals("getStats")?
                    proxy(MutableCharacterStatsAPI.class,(op,values)->{if(op.equals("addXP"))experience+=((Number)values[0]).longValue();return null;}):null);
            default->null;
        });
        final InteractionDialogAPI dialog=proxy(InteractionDialogAPI.class,(n,a)->switch(n){
            case "getInteractionTarget"->planet;
            case "getOptionPanel"->proxy(OptionPanelAPI.class,(method,args)->{
                if ("clearOptions".equals(method) && interruptAfterEscrow) {
                    interruptAfterEscrow=false;
                    throw new IllegalStateException("offline interruption after stock blueprint escrow");
                }
                return null;
            });
            case "getTextPanel"->proxy(TextPanelAPI.class,(method,args)->null);
            case "getVisualPanel"->proxy(VisualPanelAPI.class,(method,args)->{
                if(method.equals("showLoot")){lootPanels++;onLootDismissed=(CoreInteractionListener)args[5];}return null;});
            default->null;
        });
        PlanetLoot(){worldMemory.set(PLANETARY_SHIELD_PLANET_KEY,planet);planetMemory.set(PLANETARY_SHIELD_PLANET,true);planetMemory.set("$defenderFleetDefeated",true);}
        void enter(){Global.setSector(sector);Global.setFactory(proxy(FactoryAPI.class,(n,a)->n.equals("createCargo")?cargo:null));Global.setSettings(ApiProxies.whiteSettings());}

        private static CargoStackAPI shieldStack(SpecialItemData item,float size) {
            return proxy(CargoStackAPI.class,(n,a)->switch(n){
                case "getType" -> CargoAPI.CargoItemType.SPECIAL;
                case "getData", "getSpecialDataIfSpecial" -> item;
                case "isSpecialStack" -> true;
                case "getSize" -> size;
                default -> null;
            });
        }
    }
}
