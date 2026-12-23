package coop.career;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.DataForEncounterSide;
import com.fs.starfarer.api.campaign.FleetEncounterContextPlugin.Status;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.DwellerCMD;
import coop.testing.ApiProxies;
import org.json.JSONArray;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.atomic.AtomicReference;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NativeDwellerSpecimenLootTest {
    @Test void originalDwellerCasualtiesGenerateTheProperFourStockItemsWithoutReplayingFirstDrop() throws Exception {
        var previous = Global.getSector();
        var settings = Global.getSettings();
        var factory = Global.getFactory();
        try {
            var ranges = Map.of("substrate_shrouded_eye", List.of(.5f, 1f),
                    "substrate_shrouded_maelstrom", List.of(.5f, 1f), "substrate_shrouded_maw", List.of(3f, 6f));
            Global.setSettings(proxy(SettingsAPI.class,(method,args)->switch (method) {
                case "getColor" -> java.awt.Color.WHITE;
                case "getJSONArray" -> new JSONArray(ranges.getOrDefault(args[0],List.of()));
                default -> null;
            }));
            var enemy = campaignFleet();
            var player = campaignFleet();
            Global.setFactory(proxy(FactoryAPI.class,(method,args)->"createEmptyFleet".equals(method) ? enemy : null));
            var playerMemory = ApiProxies.memory(new HashMap<>());
            var faction = proxy(FactionAPI.class,(method,args)->switch (method) {
                case "getFleetTypeName" -> "Manifestation";
                case "pickShip" -> List.of();
                default -> null;
            });
            var campaignUi = proxy(CampaignUIAPI.class,(method,args)->null);
            Global.setSector(proxy(SectorAPI.class,(method,args)->switch (method) {
                case "getPlayerFleet" -> player;
                case "getPlayerMemoryWithoutUpdate" -> playerMemory;
                case "getCampaignUI" -> campaignUi;
                case "getFaction" -> faction;
                default -> null;
            }));
            var flags=ApiProxies.memory(new HashMap<>(Map.of(MemFlags.SALVAGE_SEED,54L)));
            var light=proxy(SectorEntityToken.class,(method,args)->"getMemoryWithoutUpdate".equals(method)?flags:null);
            var target = new AtomicReference<>(light);
            var plugin = new AtomicReference<FleetInteractionDialogPluginImpl>();
            var dialogue = proxy(InteractionDialogAPI.class,(method,args)->switch (method) {
                case "getInteractionTarget" -> target.get();
                case "setInteractionTarget" -> {target.set((SectorEntityToken)args[0]);yield null;}
                case "setPlugin" -> {plugin.set((FleetInteractionDialogPluginImpl)args[0]);throw new Prepared();}
                default -> null;
            });
            assertThrows(Prepared.class,() -> new NativeCommand().prepare(dialogue));
            var field = FleetInteractionDialogPluginImpl.class.getDeclaredField("config");
            field.setAccessible(true);
            var nativeConfig = (FleetInteractionDialogPluginImpl.FIDConfig) field.get(plugin.get());

            for (var drop : Map.of(DwellerCMD.SHROUDED_EYE,Items.SHROUDED_LENS,
                    DwellerCMD.SHROUDED_MAELSTROM,Items.SHROUDED_THUNDERHEAD,
                    DwellerCMD.SHROUDED_MAW,Items.SHROUDED_MANTLE).entrySet()) {
                var casualties = new DataForEncounterSide(enemy);
                casualties.addOwn(dweller(drop.getKey()),Status.DESTROYED);
                var encounter = new FleetEncounterContext() {
                    @Override public DataForEncounterSide getDataFor(CampaignFleetAPI fleet) { return casualties; }
                    @Override public float computePlayerContribFraction() { return 1f; }
                };
                var first = new HashMap<String,Float>();
                nativeConfig.delegate.postPlayerSalvageGeneration(dialogue,encounter,cargo(first));
                float substrate = first.getOrDefault(Items.SHROUDED_SUBSTRATE,0f);
                assertEquals(1f,first.get(drop.getValue()));
                assertEquals(2,first.size());
                assertTrue(substrate>=1f);
                if (DwellerCMD.SHROUDED_MAW.equals(drop.getKey())) assertTrue(substrate>=3f && substrate<=6f);
                var repeated = new HashMap<String,Float>();
                nativeConfig.delegate.postPlayerSalvageGeneration(dialogue,encounter,cargo(repeated));
                assertEquals(Map.of(Items.SHROUDED_SUBSTRATE,substrate),repeated);
            }
        } finally {
            Global.setSector(previous);
            Global.setSettings(settings);
            Global.setFactory(factory);
        }
    }

    private static FleetMemberAPI dweller(String id) {
        var hull = proxy(ShipHullSpecAPI.class,(method,args)->switch (method) {
            case "getHullId", "getRestoredToHullId" -> id;
            case "getHullSize" -> DwellerCMD.SHROUDED_MAW.equals(id) ? HullSize.CAPITAL_SHIP : HullSize.CRUISER;
            case "hasTag" -> Tags.DWELLER.equals(args[0]);
            default -> null;
        });
        return proxy(FleetMemberAPI.class,(method,args)->"getHullSpec".equals(method) ? hull : null);
    }

    private static CargoAPI cargo(Map<String,Float> items) {
        return proxy(CargoAPI.class,(method,args)->switch (method) {
            case "getQuantity" -> items.getOrDefault(((SpecialItemData)args[1]).getId(),0f);
            case "addItems" -> {items.merge(((SpecialItemData)args[1]).getId(),(Float)args[2],Float::sum);yield null;}
            default -> null;
        });
    }

    private static CampaignFleetAPI campaignFleet() {
        var data = proxy(FleetDataAPI.class,(method,args)->"getMembersListCopy".equals(method) ? List.of() : null);
        var memory = ApiProxies.memory(new HashMap<>());
        return proxy(CampaignFleetAPI.class,(method,args)->switch (method) {
            case "getFleetData" -> data;
            case "getMemoryWithoutUpdate" -> memory;
            default -> null;
        });
    }

    private static final class NativeCommand extends DwellerCMD {
        void prepare(InteractionDialogAPI dialog) {engageFleet(dialog,Map.of(),null,DwellerStrength.LOW,new Random(1));}
    }

    private static final class Prepared extends RuntimeException {}
}
