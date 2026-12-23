package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.PersonalityAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI.ShipTypeHints;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.util.MutableValue;
import coop.campaign.CoopShipDetail;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import coop.save.CoopGuestFleetImage;
import exerelin.campaign.intel.specialforces.SpecialForcesManager;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexSpecialForcesCompositionTest {
    private static final String SHIP="shared-member-id";
    private static final String OFFICER="shared-officer-id";

    @Test void twoOriginalSpecialForcesRoutesKeepTheirOwnModularHullOfficerAndFlagshipAcrossControllerReload() throws Exception {
        try (var world=new NexFleetDispatchFixture()) {
            var home=world.port("special-forces-port",Factions.PLAYER,true);
            var aLocal=new Inventory(home.getPrimaryEntity());
            var bLocal=new Inventory(home.getPrimaryEntity());
            var a=stock(aLocal,"A","beta_core",true,world.factions.get(Factions.PLAYER));
            var b=stock(bLocal,"B","gamma_core",false,world.factions.get(Factions.PLAYER));
            String aProof=hold("A",aLocal,world.sector);
            assertEquals(List.of(b.ship(),bLocal.flagship),bLocal.ships);
            assertSame(b.officer().getPerson(),b.ship().getCaptain());
            String bProof=hold("B",bLocal,world.sector);
            assertNotEquals(aProof,bProof);
            assertEquals(new NexPersonalFleetCustody.Selection(SHIP,OFFICER),NexPersonalFleetCustody.identities(aProof));
            assertEquals(new NexPersonalFleetCustody.Selection(SHIP,OFFICER),NexPersonalFleetCustody.identities(bProof));

            Global.setFactory(proxy(FactoryAPI.class,(key,args) -> "createEmptyFleet".equals(key)
                    ? new Inventory(home.getPrimaryEntity()).fleet : null));
            new SpecialForcesManager().init();
            var first=new NexOwnedSpecialForces(home,"A",UUID.randomUUID().toString());
            var second=new NexOwnedSpecialForces(home,"B",UUID.randomUUID().toString());
            var authorizedA=asset("A","beta_core",true,world.factions.get(Factions.PLAYER));
            var authorizedB=asset("B","gamma_core",false,world.factions.get(Factions.PLAYER));
            assertTrue(first.launch(authorizedA));
            assertTrue(second.launch(authorizedB));
            assertSame(first,first.getRoute().getSpawner());
            assertSame(second,second.getRoute().getSpawner());
            assertNotEquals(first.getFlagship().getId(),second.getFlagship().getId());
            assertEquals(SHIP,first.originalId(first.getFlagship()));
            assertEquals(SHIP,second.originalId(second.getFlagship()));
            assertTrue(first.manifest(first.getFlagship(),authorizedA.officer()).contains("beta_core"));
            assertEquals(aProof,first.manifest(first.getFlagship(),authorizedA.officer()));
            assertEquals(bProof,second.manifest(second.getFlagship(),authorizedB.officer()));
            assertSame(authorizedA.officer().getPerson(),first.getCommander());
            assertSame(authorizedA.officer().getPerson(),first.getFlagship().getCaptain());
            assertSame(authorizedB.officer().getPerson(),second.getCommander());
            assertFalse(first.selectFlagship(second.getFlagship()));
            assertFalse(first.selectCommander(authorizedB.officer()));

            var spare=ship("spare","A reserve",false,null);
            assertTrue(first.addAsset(new CoopGuestFleetImage.FleetAsset(spare,null)));
            assertTrue(first.selectFlagship(spare));
            assertSame(spare,first.inventory().getFlagship());
            assertSame(authorizedB.ship(),second.inventory().getFlagship());
            assertSame(authorizedA.ship(),first.owned(SHIP));

            world.save.put("coop.nex.personalSpecialForces.v1",new HashMap<>(Map.of(first.group(),first,second.group(),second)));
            CoopGuestMirrorHandle.publish("A",aLocal.fleet);
            CoopGuestMirrorHandle.publish("B",bLocal.fleet);
            var restored=new NexPersonalSpecialForces(world.sector,"H",new CareerTransfers(world.save,"H"),(actor,market) -> true);
            var firstCard=restored.cards("A").stream().filter(c -> first.group().equals(c.target())).findFirst().orElseThrow();
            assertTrue(restored.cards("B").stream().anyMatch(c -> second.group().equals(c.target())));
            assertTrue(restored.cards("B").stream().noneMatch(c -> first.group().equals(c.target())));
            assertTrue(restored.cards("H").isEmpty());
            boolean independent=first.independent();
            assertEquals("仅本人可以操作",restored.execute("B",firstCard,"INDEPENDENT"));
            assertEquals(independent,first.independent());
            var refit=CoopGuestFleetImage.fleetAssetFields(first.manifest(first.owned(SHIP),authorizedA.officer()));
            assertTrue(CoopShipDetail.decode((String)refit.get("ship")).modules().containsKey("SIDE"));
            assertEquals("beta_core",CoopNexCommandLedger.map(refit.get("profile")).get("core"));
        }
    }

    private static CoopGuestFleetImage.FleetAsset stock(Inventory local,String name,String core,boolean modular,FactionAPI faction) {
        var asset=asset(name,core,modular,faction);
        local.flagship=ship("retained",name+" personal flagship",false,null);
        local.ships.add(asset.ship());
        local.ships.add(local.flagship);
        local.officers.add(asset.officer());
        return asset;
    }

    private static String hold(String actor,Inventory local,SectorAPI authority) {
        var saved=new HashMap<String,Object>();
        var sector=proxy(SectorAPI.class,(key,args) -> switch (key) {
            case "getPersistentData" -> saved;
            case "getPlayerFleet" -> local.fleet;
            default -> null;
        });
        try {
            Global.setSector(sector);
            var wrapped=new CareerTransfers(saved,actor);
            var take=NexPersonalFleetCustody.request(actor,UUID.randomUUID().toString(),"hold",
                    new NexPersonalFleetCustody.Selection(SHIP,OFFICER).wire());
            assertEquals("APPLIED",wrapped.apply(actor,take,local.fleet));
            var reloaded=new CareerTransfers(saved,actor);
            assertEquals("APPLIED",reloaded.apply(actor,take,local.fleet));
            assertEquals(List.of(local.flagship),local.ships);
            assertTrue(local.officers.isEmpty());
            return (String)NexPersonalFleetCustody.proofs(sector,actor).get(0).get("asset");
        } finally { Global.setSector(authority); }
    }

    static CoopGuestFleetImage.FleetAsset asset(String name,String core,boolean modular,FactionAPI faction) {
        var person=person(name,core,faction);
        return new CoopGuestFleetImage.FleetAsset(ship(SHIP,name+" original",modular,person),officer(person));
    }

    static PersonAPI person(String title,String coreId,FactionAPI faction) {
        var marks=memory(new HashMap<>());
        var id=new AtomicReference<>(OFFICER);
        var name=new AtomicReference<>(new FullName(title,"Captain",FullName.Gender.ANY));
        var core=new AtomicReference<>(coreId);
        var personality=proxy(PersonalityAPI.class,(key,args) -> "getId".equals(key) ? "steady" : null);
        var stats=proxy(MutableCharacterStatsAPI.class,(key,args) -> "getSkillsCopy".equals(key) ? List.of() : null);
        return proxy(PersonAPI.class,(key,args) -> switch (key) {
            case "getId" -> id.get();
            case "setId" -> { id.set((String)args[0]);yield null; }
            case "getName" -> name.get();
            case "setName" -> { name.set((FullName)args[0]);yield null; }
            case "getNameString" -> name.get().getFirst()+" "+name.get().getLast();
            case "getGender" -> name.get().getGender();
            case "getStats" -> stats;
            case "getPersonalityAPI" -> personality;
            case "getFaction" -> faction;
            case "getTags" -> Set.of();
            case "getMemoryWithoutUpdate" -> marks;
            case "getAICoreId" -> core.get();
            case "setAICoreId" -> { core.set((String)args[0]);yield null; }
            default -> null;
        });
    }

    static OfficerDataAPI officer(PersonAPI person) {
        var picks=new ArrayList<String>();
        return proxy(OfficerDataAPI.class,(key,args) -> switch (key) {
            case "getPerson" -> person;
            case "getSkillPicks" -> picks;
            default -> null;
        });
    }

    static FleetMemberAPI ship(String original,String name,boolean modular,PersonAPI assigned) {
        var id=new AtomicReference<>(original);
        var shipName=new AtomicReference<>(name);
        var captain=new AtomicReference<>(assigned);
        var spec=new AtomicReference<>(variant(modular ? "stationside" : "frigate",modular ? variant("side_module",null) : null));
        var hull=new float[]{.85f,.63f};
        var status=proxy(FleetMemberStatusAPI.class,(key,args) -> switch (key) {
            case "getHullFraction" -> hull[args==null || args.length==0 ? 0 : (int)args[0]];
            case "setHullFraction" -> { hull[args.length==1 ? 0 : (int)args[0]]=(float)args[args.length-1]; yield null; }
            case "repairFully" -> { hull[0]=hull[1]=1;yield null; }
            case "getNumStatuses" -> modular ? 2 : 1;
            default -> null;
        });
        var cr=new MutableValue(.65f);
        var repair=proxy(RepairTrackerAPI.class,(key,args) -> switch (key) {
            case "getBaseCR", "getCR" -> cr.get();
            case "getMaxCR" -> .75f;
            case "getRecoveryRate", "getRepairRate" -> .05f;
            case "setCR" -> { cr.set((float)args[0]); yield null; }
            default -> null;
        });
        return proxy(FleetMemberAPI.class,(key,args) -> switch (key) {
            case "getId" -> id.get();
            case "setId" -> { id.set((String)args[0]);yield null; }
            case "getShipName" -> shipName.get();
            case "setShipName" -> { shipName.set((String)args[0]);yield null; }
            case "getVariant" -> spec.get();
            case "setVariant" -> { spec.set((ShipVariantAPI)args[0]);yield null; }
            case "getHullSpec" -> spec.get().getHullSpec();
            case "getHullId" -> spec.get().getHullSpec().getHullId();
            case "getCaptain" -> captain.get();
            case "setCaptain" -> { captain.set((PersonAPI)args[0]);yield null; }
            case "getStatus" -> status;
            case "getRepairTracker" -> repair;
            case "getDeployCost" -> .15f;
            case "getBaseBuyValue" -> 10_000f;
            case "getDeploymentCostSupplies" -> 8f;
            default -> null;
        });
    }

    private static ShipVariantAPI variant(String id,ShipVariantAPI module) {
        var hull=proxy(ShipHullSpecAPI.class,(key,args) -> switch (key) {
            case "getHullId" -> id;
            case "getHullName" -> "Offline "+id;
            case "getHints" -> EnumSet.of(ShipTypeHints.CIVILIAN);
            case "getHullSize" -> HullSize.FRIGATE;
            default -> null;
        });
        var stationModule=new AtomicReference<>(module);
        var tags=new HashSet<>(Set.of("original-refit"));
        var sMods=new LinkedHashSet<String>();
        var sBuiltIns=new LinkedHashSet<String>();
        return proxy(ShipVariantAPI.class,(key,args) -> switch (key) {
            case "getHullVariantId" -> id+"_refit";
            case "getHullSpec" -> hull;
            case "getSource" -> VariantSource.REFIT;
            case "getTags" -> tags;
            case "addTag" -> { tags.add((String)args[0]);yield null; }
            case "getModuleSlots" -> stationModule.get()==null ? List.of() : List.of("SIDE");
            case "getModuleVariant" -> stationModule.get();
            case "setModuleVariant" -> { stationModule.set((ShipVariantAPI)args[1]);yield null; }
            case "getSMods" -> sMods;
            case "getSModdedBuiltIns" -> sBuiltIns;
            case "clone" -> variant(id,stationModule.get());
            default -> null;
        });
    }

    static final class Inventory {
        final List<FleetMemberAPI> ships=new ArrayList<>();
        final List<OfficerDataAPI> officers=new ArrayList<>();
        final CampaignFleetAPI fleet;
        final MutableValue wallet=new MutableValue(100_000);
        final Map<String,Float> commodities=new HashMap<>();
        final Map<String,Integer> weapons=new HashMap<>();
        final Map<String,Integer> fighters=new HashMap<>();
        boolean interruptAfterOfficer;
        FleetMemberAPI flagship;
        PersonAPI commander;
        LocationAPI location;
        Vector2f position;

        Inventory(SectorEntityToken site) {
            location=site.getContainingLocation();
            position=new Vector2f(site.getLocation());
            var roster=proxy(FleetDataAPI.class,(key,args) -> switch (key) {
                case "getMembersListCopy" -> List.copyOf(ships);
                case "getNumMembers" -> ships.size();
                case "addFleetMember" -> {
                    if (args[0] instanceof FleetMemberAPI vessel) { ships.add(vessel);yield null; }
                    var vessel=Global.getFactory().createFleetMember(com.fs.starfarer.api.fleet.FleetMemberType.SHIP,(String)args[0]);
                    ships.add(vessel);
                    yield vessel;
                }
                case "removeFleetMember" -> { ships.remove(args[0]);yield null; }
                case "setFlagship" -> { flagship=(FleetMemberAPI)args[0];yield null; }
                case "getFlagship" -> flagship;
                case "getOfficersCopy" -> List.copyOf(officers);
                case "addOfficer" -> {
                    officers.add((OfficerDataAPI)args[0]);
                    if (interruptAfterOfficer) {
                        interruptAfterOfficer=false;
                        throw new IllegalStateException("offline checkpoint after the native officer write");
                    }
                    yield null;
                }
                case "removeOfficer" -> { officers.removeIf(officer -> officer.getPerson()==args[0]);yield null; }
                default -> null;
            });
            var marks=memory(new HashMap<>());
            var cargo=proxy(CargoAPI.class,(key,args) -> switch (key) {
                case "getCredits" -> wallet;
                case "getCommodityQuantity" -> commodities.getOrDefault(args[0],0f);
                case "getNumWeapons" -> weapons.getOrDefault(args[0],0);
                case "getNumFighters" -> fighters.getOrDefault(args[0],0);
                case "addWeapons" -> { weapons.merge((String)args[0],(int)args[1],Integer::sum); yield null; }
                case "addFighters" -> { fighters.merge((String)args[0],(int)args[1],Integer::sum); yield null; }
                default -> null;
            });
            fleet=proxy(CampaignFleetAPI.class,(key,args) -> switch (key) {
                case "getFleetData" -> roster;
                case "getCargo" -> cargo;
                case "getFlagship" -> flagship;
                case "getFleetPoints" -> 20*ships.size();
                case "getMemoryWithoutUpdate" -> marks;
                case "getContainingLocation" -> location;
                case "setContainingLocation" -> { location=(LocationAPI)args[0]; yield null; }
                case "getLocation", "getLocationInHyperspace" -> position;
                case "setLocation" -> { position.set((float)args[0],(float)args[1]); yield null; }
                case "getStarSystem" -> location instanceof StarSystemAPI system ? system : null;
                case "isAlive" -> true;
                case "getCommander" -> commander;
                case "setCommander" -> { commander=(PersonAPI)args[0];yield null; }
                default -> null;
            });
        }
    }
}
