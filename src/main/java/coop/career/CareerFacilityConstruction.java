package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Objectives;
import coop.campaign.CoopWorldEntitySpawn;
import coop.campaign.CoopObjectiveCondition;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import coop.util.CoopLog;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;

/** The host assigns each stable location once before the builder's cargo is charged. */
final class CareerFacilityConstruction {
    static final String PREFIX = "facility-build.", MATERIALS = "FACILITY_MATERIALS", STATE = "FACILITY_CONSTRUCTIONS";
    private static final String ORIGINAL = "$originalStableLocation";
    private static final String BUILD_ORDER = "$coopFacilityBuildOrder";
    // RC8's native Objectives.getResources/getQuantities for a stable location.
    private static final List<String> ITEMS = List.of(Commodities.HEAVY_MACHINERY, Commodities.METALS, Commodities.RARE_METALS);
    private static final List<Integer> COSTS = List.of(15,30,5);
    private static final Map<String,String> TYPES = Map.of(Entities.COMM_RELAY_MAKESHIFT,"通讯中继",
            Entities.NAV_BUOY_MAKESHIFT,"导航浮标", Entities.SENSOR_ARRAY_MAKESHIFT,"传感器阵列");
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Function<String,CampaignFleetAPI> fleets;
    private final Map<String,String> orders;

    CareerFacilityConstruction(SectorAPI sector, CareerTransfers transfers, Function<String,CampaignFleetAPI> fleets) {
        this.sector = sector;
        this.transfers = transfers;
        this.fleets = fleets;
        orders = CareerBoard.table(sector.getPersistentData(),"facilityConstruction");
    }

    static String key(SectorEntityToken site) {
        if (site == null) return null;
        var memory = site.getMemoryWithoutUpdate();
        var coop = memory == null ? null : memory.getString(CoopWorldEntitySpawn.COOP_ENTITY_TAG);
        if (coop != null && !coop.isBlank()) return coop;
        return site.hasTag(Tags.STABLE_LOCATION) ? CareerWormholeAnchors.siteAddress(Global.getSector(),site)
                : CoopWorldIdentityRegistry.entityKey(site);
    }

    static SectorEntityToken find(SectorAPI sector, LocationAPI location, String key) {
        var exact = CareerWormholeAnchors.resolveSite(sector,key);
        if (exact != null && exact.getContainingLocation() == location && location.getAllEntities().contains(exact)) return exact;
        return location.getCustomEntities().stream().filter(site -> key.equals(key(site))).findFirst().orElse(null);
    }

    private static boolean open(SectorEntityToken site) {
        return site != null && site.isAlive() && !site.isExpired() && site.hasTag(Tags.STABLE_LOCATION)
                && !site.hasTag(Tags.NON_CLICKABLE) && !site.hasTag(Tags.FADING_OUT_AND_EXPIRING);
    }

    private static boolean near(CampaignFleetAPI fleet, SectorEntityToken site) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null
                && !fleet.isInHyperspaceTransition() && NativeCareerMissions.near(fleet,site);
    }

    List<CareerBoard.Card> cards(String owner) {
        var fleet = fleets.apply(owner);
        var location = fleet == null ? null : fleet.getContainingLocation();
        if (location == null) return List.of();
        var result = new ArrayList<CareerBoard.Card>();
        for (var site : location.getEntitiesWithTag(Tags.STABLE_LOCATION)) {
            if (!open(site) || !near(fleet,site)) continue;
            String id = key(site);
            if (id == null || id.isBlank() || id.length() > 198 || orders.containsKey(id)
                    || CareerWormholeAnchors.orderedStableLocation(sector,site)) continue;
            var choices = TYPES.entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(type -> new CareerBoard.Choice(type.getKey(),"建造临时" + type.getValue())).toList();
            result.add(CareerBoard.Card.of(PREFIX + CareerBoard.hash(id),5,"原稳定点设施",
                    "由建造者交付原版材料",owner,id,"可建造",id,choices));
        }
        return result;
    }

    String execute(String owner, CareerBoard.Card card, String choice) {
        if (!TYPES.containsKey(choice) || !owner.equals(card.owner()) || !cards(owner).contains(card))
            return "原稳定点已变化，或其他玩家先提交了建造";
        var location = fleets.apply(owner).getContainingLocation();
        String address = CoopWorldIdentityRegistry.locationKey(location);
        orders.put(card.target(),json(Map.of("phase","PAY","owner",owner,"order",UUID.randomUUID().toString(),
                "type",choice,"location",address)));
        advance();
        return "已登记设施建造，由本人交付原版材料";
    }

    void advance() {
        for (var entry : List.copyOf(orders.entrySet())) {
            String siteId = entry.getKey();
            var row = CoopJson.parseObject(entry.getValue());
            String phase = (String)row.get("phase");
            if ("BUILT".equals(phase) || "REVIEW".equals(phase)) continue;
            String owner = (String)row.get("owner"), type = (String)row.get("type"), order = (String)row.get("order");
            var location = CoopWorldIdentityRegistry.resolveLocation(sector,(String)row.get("location"));
            if (location == null) continue;
            var site = find(sector,location,siteId);
            if ("PAY".equals(phase)) {
                var debit = effect(order, owner, type, siteId, -1);
                if (!transfers.isQueued(debit.id()) && (!open(site) || !near(fleets.apply(owner),site))) { orders.remove(siteId); continue; }
                transfers.queue(debit);
                if ("REFUSED".equals(transfers.status(debit.id()))) { orders.remove(siteId); continue; }
                if (!"APPLIED".equals(transfers.status(debit.id()))) continue;
                phase = open(site) ? "BUILD" : "REFUND";
                setPhase(siteId,row,phase);
            }
            if ("BUILD".equals(phase)) {
                var built = builtAt(location,order,type);
                if (built == null && open(site)) {
                    try {
                        site.getMemoryWithoutUpdate().set(BUILD_ORDER,order);
                        new Objectives(site).build(type, Factions.PLAYER);
                    } catch (RuntimeException | LinkageError interrupted) {
                        CoopLog.warn(CareerFacilityConstruction.class,"Native facility construction requires readback",interrupted);
                    }
                    built = builtAt(location,order,type);
                }
                if (built == null) {
                    setPhase(siteId,row,"REVIEW");
                } else {
                    String coopId = PREFIX + order;
                    built.getMemoryWithoutUpdate().set(CoopWorldEntitySpawn.COOP_ENTITY_TAG,coopId);
                    row.put("built",built.getId());
                    setPhase(siteId,row,"BUILT");
                }
            }
            if ("REFUND".equals(phase)) {
                var refund = effect(order, owner, type, siteId, 1);
                transfers.queue(refund);
                if ("APPLIED".equals(transfers.status(refund.id()))) orders.remove(siteId);
            }
        }
    }

    private void setPhase(String site, Map<String,Object> row, String phase) {
        row.put("phase",phase);
        orders.put(site,json(row));
    }

    private static SectorEntityToken builtAt(LocationAPI location, String order, String type) {
        return location.getCustomEntities().stream().filter(entity -> type.equals(entity.getCustomEntityType())
                        && entity.getMemoryWithoutUpdate().get(ORIGINAL) instanceof SectorEntityToken original
                        && order.equals(original.getMemoryWithoutUpdate().getString(BUILD_ORDER))).findFirst().orElse(null);
    }

    static boolean reserved(SectorAPI sector, SectorEntityToken site) {
        String id = key(site);
        return id != null && sector.getPersistentData().get("coop.career.facilityConstruction.v1") instanceof Map<?,?> rows
                && rows.containsKey(id);
    }

    record Snapshot(String spawn, String condition) { }

    List<Snapshot> snapshot(CampaignFleetAPI guest) {
        var location = guest == null ? null : guest.getContainingLocation();
        if (location == null) return List.of();
        var site = CoopWorldIdentityRegistry.locationKey(location);
        var result = new ArrayList<Snapshot>();
        for (var entry : orders.entrySet()) {
            var row = CoopJson.parseObject(entry.getValue());
            if (!site.equals(row.get("location")) || !"BUILT".equals(row.get("phase"))) continue;
            var built = location.getEntityById((String)row.get("built"));
            if (built == null || !built.isAlive() || built.isExpired() || built.getFaction() == null) continue;
            var focus = built.getOrbitFocus();
            var orbit = focus == null ? CoopWorldEntitySpawn.Orbit.NONE : new CoopWorldEntitySpawn.Orbit(
                    CoopWorldIdentityRegistry.entityKey(focus),built.getCircularOrbitAngle(),built.getCircularOrbitRadius(),built.getCircularOrbitPeriod());
            var spawn = new CoopWorldEntitySpawn(key(built),built.getCustomEntityType(),site,built.getLocation().x,built.getLocation().y,
                    0,0,Map.of(),built.getFaction().getId(),entry.getKey(),orbit);
            result.add(new Snapshot(spawn.encode(),CoopObjectiveCondition.capture(built,sector.getClock()).encode()));
        }
        return result;
    }

    static void applySnapshot(SectorAPI sector, CoopWorldEntitySpawn spawn, CoopObjectiveCondition condition) {
        if (!TYPES.containsKey(spawn.entityType()) || !spawn.coopEntityId().startsWith(PREFIX) || spawn.consumedEntityId().isBlank()
                || spawn.factionId().isBlank() || !spawn.contents().isEmpty()) return;
        var location = CoopWorldIdentityRegistry.resolveLocation(sector,spawn.locationId());
        if (location == null || find(sector,location,spawn.coopEntityId()) != null) return;
        if (SharedFacilitySalvage.retired(sector,spawn.coopEntityId())) return;
        var origin = find(sector,location,spawn.consumedEntityId());
        if (origin != null && !origin.hasTag(Tags.STABLE_LOCATION)) return;
        var built = location.addCustomEntity(spawn.coopEntityId(),null,spawn.entityType(),spawn.factionId());
        if (built == null) return;
        SharedFacilitySalvage.markBuiltOver(sector,spawn.consumedEntityId());
        built.getMemoryWithoutUpdate().set(CoopWorldEntitySpawn.COOP_ENTITY_TAG,spawn.coopEntityId());
        built.setLocation(spawn.x(),spawn.y());
        var orbit = spawn.orbit();
        var focus = orbit.isPresent() ? find(sector,location,orbit.focusId()) : null;
        if (focus != null) built.setCircularOrbit(focus,orbit.angle(),orbit.radius(),orbit.period());
        if (origin != null) {
            built.getMemoryWithoutUpdate().set(ORIGINAL,origin);
            location.removeEntity(origin);
            new Objectives(built).updateOrbitingEntities(location,origin,built);
        }
        condition.apply(built,sector.getClock());
    }

    private static CareerTransfers.Effect effect(String order,String owner,String type,String site,int quantity) {
        return new CareerTransfers.Effect(PREFIX + order + (quantity < 0 ? ".debit" : ".refund"),
                owner,MATERIALS,type,site,quantity);
    }

    static boolean valid(String id,String type,String site,int quantity) {
        return TYPES.containsKey(type) && !site.isBlank() && site.length() <= 198 && Math.abs(quantity) == 1
                && id.matches("facility-build\\.[a-f0-9-]{36}\\." + (quantity < 0 ? "debit" : "refund"));
    }

    static String move(Map<String,Object> book, CareerTransfers.Effect effect, CampaignFleetAPI fleet, String prior) {
        var sector = Global.getSector();
        if (sector == null || sector.getPlayerFleet() != fleet || fleet.getContainingLocation() == null) return "WAIT";
        if (prior == null && effect.quantity() < 0) {
            var site = find(sector,fleet.getContainingLocation(),effect.payload());
            if (!open(site) || !near(fleet,site)) return "REFUSED";
        }
        var cargo = fleet.getCargo();
        var quantities = new LinkedHashMap<String,Object>();
        var originals = prior == null ? Map.<String,Object>of() : CoopJson.parseObject(prior);
        for (int i = 0; i < ITEMS.size(); i++) {
            String item = ITEMS.get(i);
            float now = CareerAssetCheckpoint.readBack(() -> cargo.getCommodityQuantity(item));
            if (!Float.isFinite(now)) return "WAIT";
            float before = prior == null ? now : Float.parseFloat((String)originals.get(item));
            int delta = COSTS.get(i) * effect.quantity();
            if (!CareerAssetCheckpoint.validCargoDelta(before,delta)) return "REFUSED";
            if (now != before && now != before + delta) return "REVIEW";
            quantities.put(item,Float.toHexString(before));
        }
        if (prior == null) CareerAssetCheckpoint.record(book,effect,"RETRY",quantities);
        try {
            for (int i = 0; i < ITEMS.size(); i++) {
                String item = ITEMS.get(i);
                float before = Float.parseFloat((String)quantities.get(item));
                float now = cargo.getCommodityQuantity(item);
                int change = effect.quantity() * COSTS.get(i);
                float after = before + change;
                if (now == after) continue;
                if (now != before) return "REVIEW";
                if (change < 0) cargo.removeCommodity(item,COSTS.get(i)); else cargo.addCommodity(item,COSTS.get(i));
                if (cargo.getCommodityQuantity(item) != after) return "REVIEW";
            }
        } catch (RuntimeException | LinkageError interrupted) {
            CoopLog.warn(CareerFacilityConstruction.class,"Native facility materials require readback",interrupted);
            return "WAIT";
        }
        return CareerAssetCheckpoint.record(book,effect,"APPLIED",quantities);
    }
}
