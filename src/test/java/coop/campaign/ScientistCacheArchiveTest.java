package coop.campaign;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.VisualPanelAPI;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.ScientistAICoreBarEvent;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.ScientistAICoreIntel;
import com.fs.starfarer.api.impl.campaign.procgen.SalvageEntityGenDataSpec.DropData;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.util.Misc;
import coop.career.WreckLootReceipts;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class ScientistCacheArchiveTest {
    @Test void bothNativeChoicesKeepTheOriginalCacheCargoDespiteAnInterruptedDismissal() {
        var previous = Global.getSector();
        var settings = Global.getSettings();
        var factory = Global.getFactory();
        try {
            Global.setSettings(ApiProxies.whiteSettings());
            Global.setFactory(proxy(FactoryAPI.class, (name, args) -> "createCargo".equals(name) ? new Hold().cargo : null));
            for (boolean keep : List.of(false, true)) verifyCache(keep);
        } finally {
            Global.setFactory(factory);
            Global.setSettings(settings);
            Global.setSector(previous);
        }
    }

    private static void verifyCache(boolean keep) {
        var groups = new ArrayList<String>();
        var tags = new HashSet<String>();
        String owner = keep ? "B" : "C";
        var memory = ApiProxies.memory(new HashMap<>());
        long seed = 50;
        while (Misc.getRandom(seed, 100).nextFloat() > .5f) seed++;
        memory.set(MemFlags.SALVAGE_SEED, seed);
        var origin = proxy(StarSystemAPI.class, (name, args) -> "getId".equals(name) ? "original-cache-system" : null);
        var cache = proxy(SectorEntityToken.class, (name,args) -> switch (name) {
            case "getId" -> "scientist-stock-cache";
            case "getStarSystem", "getContainingLocation" -> origin;
            case "getMemoryWithoutUpdate" -> memory;
            case "addDropRandom" -> { groups.add(((DropData)args[0]).group); yield null; }
            case "addTag" -> { tags.add((String)args[0]); yield null; }
            case "hasTag" -> tags.contains(args[0]);
            default -> null;
        });
        var extra = new Hold();
        extra.cargo.addCommodity(Commodities.SUPPLIES, 2.75f);
        BaseSalvageSpecial.addExtraSalvage(cache, extra.cargo);
        var intel = new ScientistAICoreIntel(cache, new ScientistAICoreBarEvent());
        assertSame(cache, intel.getMapLocation(null));
        var panel = proxy(VisualPanelAPI.class, (name,args) -> {
            if ("showLoot".equals(name)) fail("Native loot must be in personal escrow before the dialog dismisses");
            return null;
        });
        var dismissals = new AtomicInteger();
        var dialog = proxy(InteractionDialogAPI.class, (name,args) -> switch (name) {
            case "getVisualPanel" -> panel;
            case "getInteractionTarget" -> cache;
            case "getOptionPanel" -> proxy(OptionPanelAPI.class, (key, ignored) -> null);
            case "dismiss" -> {
                dismissals.incrementAndGet();
                if (keep) throw new IllegalStateException("disconnect while the native reward view closes");
                yield null;
            }
            default -> null;
        });
        var save = new HashMap<String,Object>();
        var sector = sector(save);
        Global.setSector(sector);
        var scopes = Map.of(MemKeys.ENTITY, memory);
        assertTrue(CoopPersonalBarOffer.settleScientistCache(sector, dialog, scopes, intel, "scientist-room", owner, seed, keep));
        assertTrue(intel.isEnding());
        assertEquals(1, dismissals.get());
        assertTrue(tags.contains(Tags.FADING_OUT_AND_EXPIRING));
        assertEquals(List.of("blueprints", "rare_tech"), groups);
        assertNull(BaseSalvageSpecial.getExtraSalvage(memory));
        var archive = CoopJson.parseObject(CoopNexCommandLedger.json(WreckLootReceipts.portable(sector, owner)));
        assertTrue(WreckLootReceipts.portable(sector, "H").isEmpty());
        assertTrue(WreckLootReceipts.portable(sector, "A").isEmpty());
        var batches = (Map<?,?>)archive.get("batches");
        assertEquals(1, batches.size());
        var assets = (List<?>)CoopJson.parseObject((String)batches.values().iterator().next()).get("assets");
        assertEquals(keep ? 2 : 1, assets.size());
        assertTrue(assets.stream().anyMatch(item -> item instanceof Map<?,?> asset
                && owner.equals(asset.get("player")) && Commodities.SUPPLIES.equals(asset.get("item"))
                && "[\"COMMODITY\",\"0x1.6p1\",\"0\"]".equals(asset.get("payload"))));
        assertEquals(keep, assets.stream().anyMatch(item -> item instanceof Map<?,?> asset
                && owner.equals(asset.get("player")) && Commodities.ALPHA_CORE.equals(asset.get("item"))
                && ((Number)asset.get("qty")).intValue() == 1));

        var cold = sector(new HashMap<>());
        assertThrows(IllegalArgumentException.class, () -> WreckLootReceipts.restore(cold, "A", archive));
        WreckLootReceipts.restore(cold, owner, archive).run();
        Global.setSector(cold);
        var oldIntel = new ScientistAICoreIntel(cache, new ScientistAICoreBarEvent());
        assertFalse(CoopPersonalBarOffer.settleScientistCache(cold, dialog, scopes, oldIntel, "scientist-room", owner, seed, !keep));
        assertEquals(1, dismissals.get());
        assertEquals(archive, CoopJson.parseObject(CoopNexCommandLedger.json(WreckLootReceipts.portable(cold, owner))));
    }

    private static SectorAPI sector(Map<String,Object> save) {
        var ui = proxy(CampaignUIAPI.class, (name, args) -> null);
        var fleet = proxy(CampaignFleetAPI.class, (name, args) -> "getCargo".equals(name) ? new Hold().cargo : null);
        var listeners = proxy(ListenerManagerAPI.class, (name,args) -> "getListeners".equals(name) ? List.of() : null);
        return proxy(SectorAPI.class, (name,args) -> switch (name) {
            case "getPersistentData" -> save;
            case "getCampaignUI" -> ui;
            case "getPlayerFleet" -> fleet;
            case "getListenerManager" -> listeners;
            default -> null;
        });
    }

    private static final class Hold {
        final Map<String,Float> goods = new LinkedHashMap<>();
        final CargoAPI cargo = proxy(CargoAPI.class, (name,args) -> switch (name) {
            case "isEmpty" -> goods.isEmpty();
            case "addCommodity" -> { goods.merge((String)args[0], (Float)args[1], Float::sum); yield null; }
            case "addAll" -> {
                for (var stack : ((CargoAPI)args[0]).getStacksCopy()) goods.merge(stack.getCommodityId(), stack.getSize(), Float::sum);
                yield null;
            }
            case "getStacksCopy" -> goods.entrySet().stream().map(item -> proxy(CargoStackAPI.class, (key, ignored) -> switch (key) {
                case "getType" -> CargoAPI.CargoItemType.RESOURCES;
                case "getCommodityId", "getData" -> item.getKey();
                case "getSize" -> item.getValue();
                default -> null;
            })).toList();
            default -> null;
        });
    }
}
