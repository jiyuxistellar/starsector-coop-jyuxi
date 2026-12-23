package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.JumpPointAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.impl.campaign.JumpPointInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.MiscCMD;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Objectives;
import com.fs.starfarer.api.impl.campaign.shared.WormholeManager;
import com.fs.starfarer.api.util.Misc;
import coop.campaign.CoopWorldEntitySpawn;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Authority owns each deployed terminus. The actual acting fleet supplies the anchor and fuel. */
final class CareerWormholeAnchors {
    static final String PREFIX = "wormhole-anchor.";
    static final String KIND = "WORMHOLE_ANCHOR_ORDER";
    static final String STATE = "WORMHOLE_ANCHOR_STATE";
    static final String CARGO_PAGE = "WORMHOLE_ANCHOR_CARGO";
    static final String DEPLOY_OPTION = "SL_select";
    static final String MANAGED = "$coopWormholeAnchorOrder";
    static final String RESTORED_ORIGIN = "$coopWormholeStableLocationRestored";
    private static final String PROOF = "wormholeAnchorVisit";
    private static final int CARGO_PAGE_SIZE = 64;
    private static final int STATE_PAGE = 64;

    private record Visit(String site,List<Anchor> anchors,boolean calibrated,String deployed,long seen) { }
    private record Inventory(String revision, String site, boolean calibrated, int total, List<Anchor> items) { }
    private record Anchor(String raw,String id,String name) {
        static Anchor read(Object value) {
            if (!(value instanceof String raw) || raw.length() > 320 || raw.isBlank()) return null;
            try {
                var data = new WormholeManager.WormholeItemData(raw);
                if (!data.id.matches("[a-zA-Z0-9_-]{1,72}") || !data.category.matches("[a-zA-Z0-9_-]{1,72}")
                        || data.name.isBlank() || data.name.length() > 120) return null;
                return new Anchor(raw,data.id,data.name);
            } catch (RuntimeException malformed) { return null; }
        }
        SpecialItemData item() { return new SpecialItemData(Items.WORMHOLE_ANCHOR,raw); }
    }
    private record Order(String id,String owner,String site,Anchor anchor,boolean calibrated,int fuel,long revision,String stage) {
        Order at(String next) { return new Order(id,owner,site,anchor,calibrated,fuel,revision,next); }
        Order at(String next,long version) { return new Order(id,owner,site,anchor,calibrated,fuel,version,next); }
        String saved() { return json(List.of(id,owner,site,anchor.raw(),calibrated ? 1 : 0,fuel,revision,stage)); }
        static Order read(String saved) {
            var f = (List<?>) CoopJson.parse(saved);
            return new Order((String)f.get(0),(String)f.get(1),(String)f.get(2),Anchor.read(f.get(3)),((Number)f.get(4)).intValue() == 1,
                    ((Number)f.get(5)).intValue(),((Number)f.get(6)).longValue(),(String)f.get(7));
        }
        String point() { return "coop_wormhole_"+id; }
        CareerTransfers.Effect effect(String phase) {
            return new CareerTransfers.Effect("wormhole."+id+"."+phase,owner,KIND,site,
                    json(List.of(anchor.raw(),calibrated ? 1 : 0,"return".equals(phase) ? 0 : fuel)),"debit".equals(phase) ? -1 : 1);
        }
    }

    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String,String> orders;
    private final Map<String,String> versions;
    private final Map<String,SectorEntityToken> origins;
    private final Map<String,Visit> visits = new HashMap<>();
    private final Map<String,Inventory> inventory = new HashMap<>();

    CareerWormholeAnchors(SectorAPI sector,String host,CareerTransfers transfers) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        orders = CareerBoard.table(sector.getPersistentData(),"wormholeAnchorOrders");
        versions = CareerBoard.table(sector.getPersistentData(),"wormholeAnchorVersions");
        origins = origins(sector,false);
    }

    @SuppressWarnings("unchecked")
    private static Map<String,SectorEntityToken> origins(SectorAPI sector,boolean mirror) {
        return (Map<String,SectorEntityToken>) sector.getPersistentData().computeIfAbsent(
                mirror ? "coop.wormholes.guestOrigins" : "coop.wormholes.hostOrigins", key -> new HashMap<>());
    }

    private static InteractionDialogAPI dialog(SectorAPI sector) {
        var ui = sector.getCampaignUI();
        return ui == null ? null : ui.getCurrentInteractionDialog();
    }

    private static boolean stable(SectorEntityToken site) {
        return site != null && site.isAlive() && !site.isExpired() && site.hasTag(Tags.STABLE_LOCATION)
                && site.getContainingLocation() != null && site.getMemoryWithoutUpdate() != null;
    }

    static boolean nativeDeployment(InteractionDialogAPI dialog) {
        return dialog != null && stable(dialog.getInteractionTarget()) && dialog.getOptionPanel() != null
                && dialog.getOptionPanel().hasOption(DEPLOY_OPTION);
    }

    private static List<Anchor> cargoAnchors(CampaignFleetAPI fleet) {
        if (fleet == null || fleet.getCargo() == null) return List.of();
        return fleet.getCargo().getStacksCopy().stream().filter(stack -> stack.isSpecialStack() && stack.getSize() >= 1f)
                .map(stack -> stack.getSpecialDataIfSpecial()).filter(item -> item != null && Items.WORMHOLE_ANCHOR.equals(item.getId()))
                .map(item -> Anchor.read(item.getData())).filter(java.util.Objects::nonNull).distinct().sorted(java.util.Comparator.comparing(Anchor::raw)).toList();
    }

    private static Visit localVisit(SectorAPI sector) {
        var dialog = dialog(sector);
        if (dialog == null || dialog.getInteractionTarget() == null || sector.getPlayerMemoryWithoutUpdate() == null) return null;
        var target = dialog.getInteractionTarget();
        if (target instanceof JumpPointAPI && target.getMemoryWithoutUpdate() != null) {
            var deployed = target.getMemoryWithoutUpdate().getString(MANAGED);
            if (orderId(deployed)) return new Visit("",List.of(),false,deployed,System.nanoTime());
        }
        if (!nativeDeployment(dialog)) return null;
        var site = siteAddress(sector,target);
        if (!address(site)) return null;
        boolean calibrated = !WormholeManager.willWormholeBecomeUnstable(target);
        return new Visit(site,cargoAnchors(sector.getPlayerFleet()),calibrated,"",System.nanoTime());
    }

    static void write(SectorAPI sector, Map<String, Object> body, java.util.function.Consumer<Map<String, Object>> extraPage) {
        body.put("wormholeAnchorVersion",1);
        var visit = localVisit(sector);
        if (visit == null) return;
        var anchors = visit.anchors();
        if ("ACT".equals(body.get("kind")) && body.get("id") instanceof String id && id.startsWith(PREFIX + "place.")) {
            anchors = anchors.stream().filter(item -> id.equals(placementId(visit, item))).toList();
        }
        if (anchors.size() <= CARGO_PAGE_SIZE) {
            body.put(PROOF,List.of(visit.site(),anchors.stream().map(Anchor::raw).toList(),visit.calibrated() ? 1 : 0,visit.deployed()));
        } else if ("SYNC".equals(body.get("kind"))) {
            var items = anchors.stream().map(Anchor::raw).toList();
            String revision = inventoryRevision(visit.site(), visit.calibrated(), anchors);
            body.put("wormholeInventory", List.of(revision, visit.site(), visit.calibrated() ? 1 : 0, anchors.size()));
            for (int start = 0; start < items.size(); start += CARGO_PAGE_SIZE) {
                extraPage.accept(Map.of("inventory", revision, "start", start,
                        "anchors", items.subList(start, Math.min(start + CARGO_PAGE_SIZE, items.size()))));
            }
        }
    }

    void observe(String actor,Map<String,Object> body) {
        if (body.get("wormholeInventory") instanceof List<?> header && header.size() == 4) {
            announceInventory(actor, header);
            return;
        }
        inventory.remove(actor);
        visits.remove(actor);
        if (!(body.get(PROOF) instanceof List<?> row) || row.size() != 4 || !(row.get(0) instanceof String site)
                || !(row.get(1) instanceof List<?> raw) || raw.size() > CARGO_PAGE_SIZE || !(row.get(2) instanceof Number calibrated)
                || calibrated.longValue() < 0 || calibrated.longValue() > 1
                || !(row.get(3) instanceof String deployed) || !address(site) && !orderId(deployed)) return;
        var items = raw.stream().map(Anchor::read).filter(java.util.Objects::nonNull).distinct().toList();
        visits.put(actor,new Visit(site,items,calibrated.intValue() == 1,deployed,System.nanoTime()));
    }

    private static String inventoryRevision(String site, boolean calibrated, List<Anchor> anchors) {
        return CareerBoard.hash(json(List.of(site, calibrated ? 1 : 0, anchors.stream().map(Anchor::raw).toList())));
    }

    private void announceInventory(String actor, List<?> header) {
        if (!(header.get(0) instanceof String revision) || !orderId(revision)
                || !(header.get(1) instanceof String site) || !address(site)
                || !(header.get(2) instanceof Number mode) || mode.longValue() < 0 || mode.longValue() > 1
                || !(header.get(3) instanceof Number total) || total.longValue() <= CARGO_PAGE_SIZE
                || total.longValue() > Integer.MAX_VALUE) return;
        boolean calibrated = mode.intValue() == 1;
        var prior = inventory.get(actor);
        if (prior != null && prior.revision().equals(revision) && prior.site().equals(site)
                && prior.total() == total.intValue() && prior.calibrated() == calibrated) {
            if (prior.items().size() == prior.total()) {
                visits.put(actor, new Visit(site, List.copyOf(prior.items()), calibrated, "", System.nanoTime()));
            }
            return;
        }
        visits.remove(actor);
        inventory.put(actor, new Inventory(revision, site, calibrated, total.intValue(), new ArrayList<>()));
    }

    void observeInventoryPage(String actor, Map<String, Object> body) {
        var current = inventory.get(actor);
        if (current == null || !current.revision().equals(body.get("inventory"))
                || !(body.get("start") instanceof Number start) || start.longValue() != current.items().size()
                || !(body.get("anchors") instanceof List<?> rows) || rows.isEmpty()
                || rows.size() != Math.min(CARGO_PAGE_SIZE, current.total() - current.items().size())) return;
        var page = rows.stream().map(Anchor::read).toList();
        if (page.stream().anyMatch(java.util.Objects::isNull)) return;
        current.items().addAll(page);
        if (current.items().size() == current.total()) {
            if (current.revision().equals(inventoryRevision(current.site(), current.calibrated(), current.items()))) {
                visits.put(actor, new Visit(current.site(), List.copyOf(current.items()), current.calibrated(), "", System.nanoTime()));
            } else inventory.remove(actor);
        }
    }

    private static String placementId(Visit visit, Anchor anchor) {
        return PREFIX + "place." + CareerBoard.hash(anchor.raw() + visit.site());
    }

    private static boolean address(String target) { return target != null && !target.isBlank() && target.length() <= 160; }
    private static boolean orderId(String id) { return id != null && id.matches("[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}"); }
    private CampaignFleetAPI fleet(String actor) { return host.equals(actor) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(actor); }
    private Visit visiting(String actor) {
        var visit = host.equals(actor) ? localVisit(sector) : visits.get(actor);
        return visit != null && System.nanoTime() - visit.seen() <= 5_000_000_000L ? visit : null;
    }

    private static boolean onSite(CampaignFleetAPI actor,SectorEntityToken target) {
        return actor != null && actor.isAlive() && !actor.isDespawning() && !actor.isInHyperspaceTransition() && actor.getBattle() == null
                && NativeCareerMissions.near(actor,target);
    }

    private SectorEntityToken buildSite(String actor,String location) {
        var site = resolveSite(sector,location);
        return stable(site) && !CareerFacilityConstruction.reserved(sector,site) && onSite(fleet(actor),site) ? site : null;
    }

    static String siteAddress(SectorAPI sector,SectorEntityToken site) {
        if (CoopWorldIdentityRegistry.currentOrNull(sector) == null) return site.getId();
        var location = site.getContainingLocation();
        String system = CoopWorldIdentityRegistry.locationKey(location);
        if (system.isBlank() || system.indexOf('@') >= 0 || site.getLocation() == null) return null;
        var orbit = site.getOrbit();
        String shape;
        if (orbit == null) shape = json(List.of("fixed",Math.round(site.getLocation().x),Math.round(site.getLocation().y)));
        else {
            var focus = orbit.getFocus();
            if (focus == null) return null;
            String focusAddress = CoopWorldIdentityRegistry.entityKey(focus);
            if (focusAddress == null || focusAddress.isBlank() || focus.getLocation() == null) return null;
            shape = json(List.of("orbit",focusAddress,Math.round(Misc.getDistance(site,focus)),Math.round(orbit.getOrbitalPeriod()*100f)));
        }
        return "stable@"+system+"@"+CareerBoard.hash(shape);
    }

    static SectorEntityToken resolveSite(SectorAPI sector,String address) {
        if (!address(address)) return null;
        if (!address.startsWith("stable@")) return CoopWorldIdentityRegistry.resolveEntity(sector,address);
        var parts = address.split("@",-1);
        if (parts.length != 3 || parts[1].isBlank()) return null;
        var location = CoopWorldIdentityRegistry.resolveLocation(sector,parts[1]);
        if (location == null) return null;
        var matches = location.getEntitiesWithTag(Tags.STABLE_LOCATION).stream().filter(CareerWormholeAnchors::stable)
                .filter(site -> address.equals(siteAddress(sector,site))).limit(2).toList();
        return matches.size() == 1 ? matches.get(0) : null;
    }

    private static boolean closed(Order order) { return List.of("CLOSED","RETURN","REMOVED").contains(order.stage()); }
    private List<Order> all() { return orders.values().stream().map(Order::read).toList(); }

    static boolean orderedStableLocation(SectorAPI sector, SectorEntityToken site) {
        if (!(sector.getPersistentData().get("coop.career.wormholeAnchorOrders.v1") instanceof Map<?,?> rows)) return false;
        String id = siteAddress(sector,site);
        return rows.values().stream().map(row -> Order.read((String)row))
                .anyMatch(order -> id != null && id.equals(order.site()) && !closed(order) && !"REFUND".equals(order.stage()));
    }

    List<CareerBoard.Card> cards(String actor) {
        if (sector != Global.getSector() || sector.getMemoryWithoutUpdate() == null || sector.getPlayerMemoryWithoutUpdate() == null) return List.of();
        var visit = visiting(actor);
        if (visit == null) return List.of();
        if (orderId(visit.deployed())) {
            var raw = orders.get(visit.deployed());
            if (raw == null) return List.of();
            var order = Order.read(raw);
            var deployed = current(order);
            if (!actor.equals(order.owner()) || !"OPEN".equals(order.stage()) || deployed == null || !onSite(fleet(actor),deployed)) return List.of();
            return List.of(CareerBoard.Card.of(PREFIX+"recover."+order.id(),5,"回收虫洞锚「"+order.anchor().name()+"」","回收会关闭这条虫洞。",
                    actor,order.id(),"等待本人确认",order.saved(),List.of(new CareerBoard.Choice("recover","关闭虫洞并回收原锚"))));
        }
        var site = buildSite(actor,visit.site());
        int fuel = Objectives.WORMHOLE_FUEL;
        if (site == null || fuel <= 0 || fuel > 10000) return List.of();
        var active = all().stream().filter(order -> !closed(order)).toList();
        if (active.stream().anyMatch(order -> order.site().equals(visit.site()))) return List.of();
        return visit.anchors().stream().filter(anchor -> !WormholeManager.get().isDeployed(anchor.id())
                        && active.stream().noneMatch(order -> anchor.id().equals(order.anchor().id())))
                .map(anchor -> CareerBoard.Card.of(placementId(visit, anchor),5,
                        "部署虫洞锚「"+anchor.name()+"」","消耗本人的原锚和 "+fuel+" 燃料。",actor,visit.site(),"等待本人确认",
                        json(List.of(anchor.raw(),visit.calibrated() ? 1 : 0,fuel)),List.of(new CareerBoard.Choice("deploy","使用本人的虫洞锚"))))
                .toList();
    }

    String execute(String actor,CareerBoard.Card card,String choice) {
        if (!cards(actor).contains(card) || card.choices().stream().noneMatch(button -> choice.equals(button.id()))) return "虫洞锚、原地点或归属已变化";
        if ("recover".equals(choice)) {
            var order = Order.read(orders.get(card.target()));
            save(order.at("REMOVE"));
            return "已登记本人回收原锚";
        }
        var visit = visiting(actor);
        var anchor = visit.anchors().stream().filter(item -> card.id().equals(placementId(visit, item))).findFirst().orElseThrow();
        save(new Order(UUID.randomUUID().toString(),actor,visit.site(),anchor,visit.calibrated(),Objectives.WORMHOLE_FUEL,0,"PAY"));
        return "已登记原锚部署与个人燃料";
    }

    private void save(Order order) { orders.put(order.id(),order.saved()); }
    private long version() {
        long next = Long.parseLong(versions.getOrDefault("counter","0")) + 1;
        versions.put("counter",Long.toString(next));
        return next;
    }

    void advance() {
        if (sector != Global.getSector() || sector.getMemoryWithoutUpdate() == null || sector.getPlayerMemoryWithoutUpdate() == null) return;
        for (var order : all()) {
            switch (order.stage()) {
                case "PAY" -> pay(order);
                case "CREATE" -> save(current(order) == null ? order.at("REVIEW") : order.at("OPEN",version()));
                case "REFUND" -> settle(order,"refund","CLOSED");
                case "REMOVE" -> recover(order);
                case "REMOVING" -> {
                    if (current(order) == null && stable(origins.get(order.id()))) {
                        save(order.at("RETURN",version()));
                        origins.remove(order.id());
                    }
                    else save(order.at("REVIEW"));
                }
                case "RETURN" -> settle(order,"return","REMOVED");
            }
        }
    }

    private void pay(Order order) {
        var site = buildSite(order.owner(),order.site());
        var effect = order.effect("debit");
        boolean valid = site != null && !WormholeManager.get().isDeployed(order.anchor().id())
                && (!order.calibrated() || site.getMemoryWithoutUpdate().getBoolean(WormholeManager.LIMBO_STABLE_LOCATION));
        if (!valid && !transfers.isQueued(effect.id())) { save(order.at("CLOSED")); return; }
        transfers.queue(effect);
        switch (transfers.status(effect.id())) {
            case "REFUSED" -> save(order.at("CLOSED"));
            case "REVIEW" -> save(order.at("REVIEW"));
            case "APPLIED" -> {
                if (!valid) { save(order.at("REFUND")); return; }
                origins.put(order.id(),site);
                save(order.at("CREATE"));
                place(sector,site,order.anchor(),order.id(),order.calibrated());
                save(order.at("OPEN",version()));
            }
        }
    }

    private void settle(Order order,String phase,String next) {
        var effect = order.effect(phase);
        transfers.queue(effect);
        if ("APPLIED".equals(transfers.status(effect.id()))) save(order.at(next));
        if ("REVIEW".equals(transfers.status(effect.id()))) save(order.at("REVIEW"));
    }

    private JumpPointAPI current(Order order) {
        var data = WormholeManager.get().getDeployed(order.anchor().id());
        return data != null && order.point().equals(data.jumpPoint.getId()) && order.id().equals(data.jumpPoint.getMemoryWithoutUpdate().getString(MANAGED))
                && data.jumpPoint.getContainingLocation() != null ? data.jumpPoint : null;
    }

    private void recover(Order order) {
        var current = current(order);
        var origin = origins.get(order.id());
        var visit = visiting(order.owner());
        if (current == null || origin == null || visit == null || !order.id().equals(visit.deployed()) || !onSite(fleet(order.owner()),current)) {
            save(order.at("OPEN"));
            return;
        }
        save(order.at("REMOVING"));
        restoreSite(current,origin);
        save(order.at("RETURN",version()));
        origins.remove(order.id());
    }

    private static JumpPointAPI place(SectorAPI sector,SectorEntityToken site,Anchor anchor,String order,boolean calibrated) {
        var personal = sector.getPlayerMemoryWithoutUpdate();
        var flag = WormholeManager.GOT_WORMHOLE_CALIBRATION_DATA;
        Object before = personal.get(flag);
        float expiry = personal.getExpire(flag);
        JumpPointAPI point;
        try {
            personal.set(flag,calibrated);
            point = WormholeManager.get().addWormhole(anchor.item(),site,null);
        } finally {
            if (before == null) personal.unset(flag);
            else if (expiry > 0) personal.set(flag,before,expiry);
            else personal.set(flag,before);
        }
        var loc = point.getContainingLocation();
        loc.removeEntity(point);
        point.setId("coop_wormhole_"+order);
        point.getMemoryWithoutUpdate().set(MANAGED,order);
        loc.addEntity(point);
        return point;
    }

    private static void restoreSite(JumpPointAPI point,SectorEntityToken origin) {
        var location = point.getContainingLocation();
        var existing = new HashSet<>(location.getEntitiesWithTag(Tags.STABLE_LOCATION));
        WormholeManager.get().removeWormhole(point,null);
        for (var fresh : List.copyOf(location.getEntitiesWithTag(Tags.STABLE_LOCATION))) {
            if (!existing.contains(fresh)) location.removeEntity(fresh);
        }
        origin.getMemoryWithoutUpdate().set(RESTORED_ORIGIN,true);
        location.addEntity(origin);
    }

    static boolean detachedStableLocation(SectorAPI sector,String id) {
        if (sector == null || id == null) return false;
        for (var key : List.of("coop.wormholes.guestOrigins","coop.wormholes.hostOrigins")) {
            if (!(sector.getPersistentData().get(key) instanceof Map<?,?> sites)) continue;
            for (var saved : sites.values()) {
                if (!(saved instanceof SectorEntityToken site)) continue;
                var mem = site.getMemoryWithoutUpdate();
                if (id.equals(site.getId()) || mem != null && id.equals(mem.getString(CoopWorldEntitySpawn.COOP_ENTITY_TAG))) return true;
            }
        }
        return false;
    }

    List<Map<String,Object>> snapshots() {
        if (!(snapshot().get("anchors") instanceof List<?> rows)) return List.of();
        var pages = new ArrayList<Map<String,Object>>();
        for (int start = 0; start < rows.size(); start += STATE_PAGE)
            pages.add(Map.of("anchors",List.copyOf(rows.subList(start,Math.min(rows.size(),start+STATE_PAGE)))));
        return pages;
    }

    Map<String,Object> snapshot() {
        if (sector.getMemoryWithoutUpdate() == null) return Map.of();
        Map<String,Order> current = new LinkedHashMap<>();
        all().stream().filter(order -> order.revision() > 0).sorted(Comparator.comparingLong(Order::revision))
                .forEach(order -> current.put(order.anchor().id(),order));
        var rows = new ArrayList<List<?>>();
        for (var order : current.values()) {
            if (List.of("RETURN","REMOVED").contains(order.stage())) rows.add(List.of(order.id(),order.site(),order.anchor().raw(),order.revision(),-1));
            else {
                var point = current(order);
                if (point == null) continue;
                var mem = point.getMemoryWithoutUpdate();
                float days = mem.getBoolean(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY) ? mem.getExpire(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY) : 0;
                if (Float.isFinite(days) && days >= 0 && days <= 1000)
                    rows.add(List.of(order.id(),order.site(),order.anchor().raw(),order.revision(),Math.round(days * 100f)));
            }
        }
        return rows.isEmpty() ? Map.of() : Map.of("anchors",rows);
    }

    static void mirror(SectorAPI sector,Map<String,Object> body) {
        if (!(body.get("anchors") instanceof List<?> rows) || rows.size() > STATE_PAGE || sector.getMemoryWithoutUpdate() == null
                || sector.getPlayerMemoryWithoutUpdate() == null) return;
        var seen = CareerBoard.table(sector.getPersistentData(),"receivedWormholeAnchors");
        var origins = origins(sector,true);
        for (var item : rows) {
            if (!(item instanceof List<?> row) || row.size() != 5 || !(row.get(0) instanceof String order) || !orderId(order)
                    || !(row.get(1) instanceof String key) || !address(key) || !(row.get(3) instanceof Number ver) || ver.longValue() <= 0
                    || !(row.get(4) instanceof Number timer)) continue;
            var anchor = Anchor.read(row.get(2));
            long centidays = timer.longValue();
            if (anchor == null || centidays < -1 || centidays > 100_000) continue;
            if (ver.longValue() < Long.parseLong(seen.getOrDefault(anchor.id(),"0"))) continue;
            var data = WormholeManager.get().getDeployed(anchor.id());
            if (data != null && !order.equals(data.jumpPoint.getMemoryWithoutUpdate().getString(MANAGED))) {
                var old = data.jumpPoint.getMemoryWithoutUpdate().getString(MANAGED);
                var origin = origins.get(old);
                if (origin == null || viewed(sector,data.jumpPoint)) continue;
                restoreSite(data.jumpPoint,origin);
                origins.remove(old);
                data = null;
            }
            if (centidays == -1) {
                if (data != null) {
                    var origin = origins.get(order);
                    if (origin == null || viewed(sector,data.jumpPoint)) continue;
                    restoreSite(data.jumpPoint,origin);
                    origins.remove(order);
                }
                seen.put(anchor.id(),Long.toString(ver.longValue()));
                continue;
            }
            JumpPointAPI point;
            if (data != null) point = data.jumpPoint;
            else {
                var site = resolveSite(sector,key);
                if (!stable(site) || viewed(sector,site)) continue;
                origins.put(order,site);
                point = place(sector,site,anchor,order,false);
            }
            var mem = point.getMemoryWithoutUpdate();
            if (centidays == 0) mem.unset(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY);
            else mem.set(JumpPointInteractionDialogPluginImpl.UNSTABLE_KEY,true,centidays/100f);
            seen.put(anchor.id(),Long.toString(ver.longValue()));
            if (sector.getIntelManager() != null && onSite(sector.getPlayerFleet(),point)) MiscCMD.addWormholeIntelIfNeeded(point,null,true);
        }
    }

    private static boolean viewed(SectorAPI sector,SectorEntityToken entity) {
        var current = dialog(sector);
        return current != null && current.getInteractionTarget() == entity;
    }

    static boolean valid(String id,String site,String payload,int quantity) {
        var parts = id.split("\\.");
        if (parts.length != 3 || !"wormhole".equals(parts[0]) || !orderId(parts[1]) || !address(site)) return false;
        try {
            var row = (List<?>) CoopJson.parse(payload);
            if (row.size() != 3 || Anchor.read(row.get(0)) == null || !(row.get(1) instanceof Number calibrated)
                    || calibrated.longValue() < 0 || calibrated.longValue() > 1 || !(row.get(2) instanceof Number fuel)) return false;
            return switch (parts[2]) {
                case "debit" -> quantity == -1 && fuel.intValue() > 0 && fuel.intValue() <= 10000;
                case "refund" -> quantity == 1 && fuel.intValue() > 0 && fuel.intValue() <= 10000;
                case "return" -> quantity == 1 && fuel.intValue() == 0;
                default -> false;
            };
        } catch (RuntimeException malformed) { return false; }
    }

    static String move(Map<String,Object> book, CareerTransfers.Effect effect, CampaignFleetAPI fleet,
                       String raw, String legacy) {
        var sector = Global.getSector();
        if (sector == null || sector.getPlayerFleet() != fleet) return "WAIT";
        var row = (List<?>) CoopJson.parse(effect.payload());
        var item = Anchor.read(row.get(0)).item();
        int fuel = ((Number)row.get(2)).intValue();
        int quantity = effect.quantity(), fuelDelta = quantity * fuel;
        var cargo = fleet.getCargo();
        var type = CargoAPI.CargoItemType.SPECIAL;
        float liveItem = CareerAssetCheckpoint.readBack(() -> cargo.getQuantity(type,item));
        float liveFuel = CareerAssetCheckpoint.readBack(cargo::getFuel);
        if (!Float.isFinite(liveItem) || !Float.isFinite(liveFuel)) return "WAIT";
        if (legacy != null) {
            String hash = CareerAssetCheckpoint.effectHash(effect);
            if (legacy.equals(hash)) return CareerAssetCheckpoint.record(book,effect,"APPLIED",Map.of("legacy",1));
            try {
                if (CoopJson.parse(legacy) instanceof List<?> progress && progress.size() == 3 && hash.equals(progress.get(0))
                        && Float.floatToIntBits(liveItem) == ((Number)progress.get(1)).intValue()
                        && Float.floatToIntBits(liveFuel) == ((Number)progress.get(2)).intValue())
                    return CareerAssetCheckpoint.record(book,effect,"APPLIED",Map.of("legacy",1));
            } catch (RuntimeException malformed) { /* A saved receipt without matching original amounts needs review. */ }
            return "REVIEW";
        }
        if (raw == null && quantity < 0) {
            var visit = localVisit(sector);
            if (visit == null || !effect.item().equals(visit.site()) || ((Number)row.get(1)).intValue() != (visit.calibrated() ? 1 : 0))
                return "REFUSED";
        }
        var measurements = raw == null ? Map.<String,Object>of("anchor",Float.toHexString(liveItem),"fuel",Float.toHexString(liveFuel))
                : CoopJson.parseObject(raw);
        float beforeItem = Float.parseFloat((String)measurements.get("anchor"));
        float beforeFuel = Float.parseFloat((String)measurements.get("fuel"));
        if (!CareerAssetCheckpoint.validCargoDelta(beforeItem,quantity) || !CareerAssetCheckpoint.validCargoDelta(beforeFuel,fuelDelta))
            return "REFUSED";
        float afterItem = beforeItem + quantity, afterFuel = beforeFuel + fuelDelta;
        if (liveItem != beforeItem && liveItem != afterItem || liveFuel != beforeFuel && liveFuel != afterFuel) return "REVIEW";
        if (raw == null) CareerAssetCheckpoint.record(book,effect,"RETRY",measurements);
        try {
            if (liveItem != afterItem) {
                if (quantity < 0) cargo.removeItems(type,item,1); else cargo.addSpecial(item,1);
                if (cargo.getQuantity(type,item) != afterItem) return "REVIEW";
            }
            if (liveFuel != afterFuel) {
                if (fuelDelta < 0) cargo.removeCommodity(Commodities.FUEL,fuel); else cargo.addCommodity(Commodities.FUEL,fuel);
            }
        } catch (RuntimeException | LinkageError interrupted) {
            coop.util.CoopLog.warn(CareerWormholeAnchors.class,"Native wormhole anchor transfer requires readback",interrupted);
        }
        if (afterItem != CareerAssetCheckpoint.readBack(() -> cargo.getQuantity(type,item))
                || afterFuel != CareerAssetCheckpoint.readBack(cargo::getFuel)) return "WAIT";
        return CareerAssetCheckpoint.record(book,effect,"APPLIED",Map.of("anchor",Float.toHexString(beforeItem),"fuel",Float.toHexString(beforeFuel)));
    }
}
