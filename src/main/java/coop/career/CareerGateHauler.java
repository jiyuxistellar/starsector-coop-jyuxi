package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.impl.campaign.entities.GateHaulerEntityPlugin;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.intel.misc.GateHaulerIntel;
import com.fs.starfarer.api.impl.campaign.intel.misc.GateHaulerIntel.GateHaulerAction;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.GateHaulerCMD;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** One native transport and one gate are advanced on the host. An activation debits its actual operator. */
public final class CareerGateHauler {
    static final String PREFIX = "gate-hauler.";
    static final String SNAPSHOT = "GATE_HAULER_STATE";
    private static final String EXPLORED = "$explored", ACTIVATED = "$activated", ACTIVATING = "$activating";
    private static final String ACTIVATION_ORDER = "$coopHaulerActivationOrder";
    private static final String DEPLOYED = "$deployedGateHaulerHere";
    private static final Set<String> VISIBLE_STATES = Set.of("IDLE", "OUTBOUND", "INBOUND", "DEPLOYING");
    private static final int PAGE_SIZE = 18;
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String, GateHaulerIntel> history;
    private final Map<String, String> activation, deployments;
    private final Map<String, Integer> pages = new HashMap<>();

    @SuppressWarnings("unchecked")
    CareerGateHauler(SectorAPI sector, String host, CareerTransfers transfers) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        var data = sector.getPersistentData();
        history = (Map<String, GateHaulerIntel>) data.computeIfAbsent("coop.career.gateHaulerIntel.v1", key -> new HashMap<>());
        activation = CareerBoard.table(data, "gateHaulerActivation");
        deployments = CareerBoard.table(data, "gateHaulerDeployment");
    }

    public static boolean nativeHauler(SectorEntityToken ship) {
        return ship != null && Entities.DERELICT_GATEHAULER.equals(ship.getCustomEntityType())
                && ship.getCustomPlugin() instanceof GateHaulerEntityPlugin && ship.getMemoryWithoutUpdate() != null
                && ship.getMemoryWithoutUpdate().getBoolean("$gateHauler");
    }

    static boolean activationAsset(CareerTransfers.Effect effect) {
        if (!"COMMODITY".equals(effect.kind()) || !Commodities.RARE_METALS.equals(effect.item())
                || !effect.payload().isEmpty() || effect.id().length() <= 36) return false;
        String suffix = effect.id().substring(36);
        if (!(".hauler.charge".equals(suffix) && effect.quantity() == -GateHaulerCMD.ACTIVATION_COST)
                && !(".hauler.refund".equals(suffix) && effect.quantity() == GateHaulerCMD.ACTIVATION_COST)) return false;
        String order = effect.id().substring(0, 36);
        try {
            return UUID.fromString(order).toString().equals(order);
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    private SectorEntityToken nearby(String owner) {
        CampaignFleetAPI player = host.equals(owner) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(owner);
        if (player == null || !player.isAlive() || player.isDespawning() || player.getBattle() != null
                || player.isInHyperspaceTransition() || player.getContainingLocation() == null) return null;
        var local = player.getContainingLocation().getCustomEntities().stream()
                .filter(CareerGateHauler::nativeHauler).filter(ship -> !ship.hasTag(Tags.NON_CLICKABLE) && ship.isAlive()
                        && !ship.isExpired() && NativeCareerMissions.near(player, ship)).toList();
        return local.size() == 1 ? local.get(0) : null;
    }

    private GateHaulerIntel intel(SectorEntityToken ship) {
        return history.computeIfAbsent(ship.getId(), key -> GateHaulerIntel.get(ship));
    }

    private static boolean idle(GateHaulerIntel intel) {
        return intel != null && !intel.isEnding() && !intel.isEnded() && intel.getAction() == null
                && !intel.getPlugin().isInTransit() && !intel.getPlugin().isActivating();
    }

    static boolean selectable(StarSystemAPI system, SectorEntityToken ship) {
        return system != null && system != ship.getContainingLocation() && !system.isDeepSpace()
                && (!system.hasTag(Tags.THEME_HIDDEN) || "Limbo".equals(system.getBaseName()))
                && system.getHyperspaceAnchor() != null && Misc.getStarSystemForAnchor(system.getHyperspaceAnchor()) == system;
    }

    private List<StarSystemAPI> destinations(SectorEntityToken ship) {
        return sector.getStarSystems().stream().filter(system -> selectable(system, ship))
                .sorted(Comparator.comparing(StarSystemAPI::getId)).toList();
    }

    private static SectorEntityToken stable(SectorEntityToken ship) {
        var system = ship.getStarSystem();
        if (system == null || system.getMemoryWithoutUpdate().getBoolean(DEPLOYED)) return null;
        return system.getEntitiesWithTag(Tags.STABLE_LOCATION).stream()
                .filter(site -> site.isAlive() && !site.isExpired() && site.getId() != null && site.getLocation() != null)
                .min(Comparator.comparingDouble(site -> Misc.getDistance(ship, site))).orElse(null);
    }

    List<CareerBoard.Card> cards(String owner) {
        var ship = nearby(owner);
        if (ship == null || ship.getId() == null || ship.getId().isBlank() || ship.getId().length() > 150) return List.of();
        var memory = ship.getMemoryWithoutUpdate();
        var nativeIntel = intel(ship);
        var choices = new ArrayList<CareerBoard.Choice>();
        String detail = "";
        String state;
        if (activation.containsKey(ship.getId())) {
            state = "等待原生启动";
        } else if (!memory.getBoolean(EXPLORED) || nativeIntel == null && !memory.getBoolean(ACTIVATED)) {
            state = "可检查";
            choices.add(new CareerBoard.Choice("SURVEY", "评估原版运输船"));
        } else if (!memory.getBoolean(ACTIVATED) && idle(nativeIntel)) {
            state = "可激活";
            var commodity = Global.getSettings().getCommoditySpec(Commodities.RARE_METALS);
            String label = commodity == null ? "稀有金属" : commodity.getName();
            choices.add(new CareerBoard.Choice("ACTIVATE", "由本人支付 " + GateHaulerCMD.ACTIVATION_COST + " 单位" + label));
        } else if (!idle(nativeIntel) || deployments.containsKey(ship.getId())) {
            state = "运输船任务进行中";
        } else {
            state = "可下达航行命令";
            var place = stable(ship);
            if (place != null) choices.add(new CareerBoard.Choice("DEPLOY." + CareerBoard.hash(place.getId()),
                    "在最近的稳定点部署星门"));
            var destinations = destinations(ship);
            int page = Math.min(pages.getOrDefault(owner, 0), Math.max(0, (destinations.size() - 1) / PAGE_SIZE));
            for (var system : destinations.subList(page * PAGE_SIZE, Math.min(destinations.size(), (page + 1) * PAGE_SIZE))) {
                String name = system.getNameWithNoType();
                if (name == null || name.isBlank()) name = system.getId();
                if (name.length() > 150) name = name.substring(0, 150);
                choices.add(new CareerBoard.Choice("SAIL." + CareerBoard.hash(system.getId()),
                        "前往 " + name + " · " + nativeIntel.computeTransitDays(system) + " 天"));
            }
            if (page > 0) choices.add(new CareerBoard.Choice("PREV", "上一页航点"));
            if ((page + 1) * PAGE_SIZE < destinations.size()) choices.add(new CareerBoard.Choice("NEXT", "下一页航点"));
            detail = "航点第 " + (page + 1) + " 页";
        }
        return List.of(CareerBoard.Card.of(PREFIX + CareerBoard.hash(ship.getId()), 5, "原版星门运输船",
                detail, owner, ship.getId(), state, Objects.toString(ship.getContainingLocation().getId(), ""), choices));
    }

    String execute(String owner, CareerBoard.Card card, String action) {
        if (!owner.equals(card.owner()) || cards(owner).stream().noneMatch(card::equals)
                || card.choices().stream().noneMatch(option -> option.id().equals(action))) return "原运输船的状态或航点已变化";
        var ship = nearby(owner);
        if (ship == null) return "本人舰队已离开原运输船";
        var memory = ship.getMemoryWithoutUpdate();
        var nativeIntel = intel(ship);
        switch (action) {
            case "SURVEY" -> {
                if (nativeIntel == null) {
                    nativeIntel = new GateHaulerIntel(ship);
                    sector.getIntelManager().addIntel(nativeIntel, false, null);
                    history.put(ship.getId(), nativeIntel);
                }
                memory.set(EXPLORED, true);
                return "已完成原版运输船评估";
            }
            case "ACTIVATE" -> {
                String id = UUID.randomUUID().toString();
                activation.put(ship.getId(), json(Map.of("id", id, "owner", owner, "cost", GateHaulerCMD.ACTIVATION_COST)));
                return "已登记本人的激活物资，等待扣货回执";
            }
            case "PREV", "NEXT" -> {
                int page = Math.min(pages.getOrDefault(owner, 0), Math.max(0, (destinations(ship).size() - 1) / PAGE_SIZE));
                pages.put(owner, page + ("PREV".equals(action) ? -1 : 1));
                return "已切换航点列表";
            }
            default -> { }
        }
        if (action.startsWith("SAIL.")) for (var system : destinations(ship)) {
            if (!action.equals("SAIL." + CareerBoard.hash(system.getId()))) continue;
            nativeIntel.initiateDeparture(system);
            return "原运输船已按新航点启航";
        }
        var place = stable(ship);
        if (place == null || !action.equals("DEPLOY." + CareerBoard.hash(place.getId()))) return "原稳定位置已变化";
        var system = place.getStarSystem();
        var ids = gates(system).stream().map(SectorEntityToken::getId).toList();
        deployments.put(ship.getId(), json(Map.of("system", system.getId(), "stable", place.getId(), "before", ids)));
        nativeIntel.initiateDeployment(place);
        return "已确认在原版稳定点部署，等待运输船完成作业";
    }

    void advance() {
        for (var entry : List.copyOf(activation.entrySet())) {
            var nativeIntel = history.get(entry.getKey());
            var ship = nativeIntel == null ? null : nativeIntel.getGateHauler();
            var row = CoopJson.parseObject(entry.getValue());
            int cost = ((Number) row.get("cost")).intValue();
            String id = (String) row.get("id"), owner = (String) row.get("owner");
            var charge = new CareerTransfers.Effect(id + ".hauler.charge", owner, "COMMODITY", Commodities.RARE_METALS, "", -cost);
            boolean possible = nativeHauler(ship) && ship.isAlive() && idle(nativeIntel)
                    && !ship.getMemoryWithoutUpdate().getBoolean(ACTIVATED);
            if (!possible && !transfers.isQueued(charge.id())) { activation.remove(entry.getKey()); continue; }
            transfers.queue(charge);
            String status = transfers.status(charge.id());
            if ("REFUSED".equals(status)) activation.remove(entry.getKey());
            if (!"APPLIED".equals(status)) continue;
            if (possible) {
                ship.getMemoryWithoutUpdate().set(ACTIVATION_ORDER, id);
                ship.getMemoryWithoutUpdate().set(ACTIVATED, true);
                ship.getMemoryWithoutUpdate().set(ACTIVATING, true, 1f);
                nativeIntel.activate();
            } else if (!nativeHauler(ship) || !id.equals(ship.getMemoryWithoutUpdate().get(ACTIVATION_ORDER))) {
                transfers.queue(new CareerTransfers.Effect(id + ".hauler.refund", owner, "COMMODITY", Commodities.RARE_METALS, "", cost));
            }
            activation.remove(entry.getKey());
        }
        deployments.replaceAll((id, raw) -> {
            var deployment = CoopJson.parseObject(raw);
            if (deployment.containsKey("gate")) return raw;
            var system = sector.getStarSystem((String) deployment.get("system"));
            if (system == null || !system.getMemoryWithoutUpdate().getBoolean(DEPLOYED)) return raw;
            var before = (List<?>) deployment.get("before");
            var newGates = gates(system).stream().filter(gate -> !before.contains(gate.getId())).toList();
            if (newGates.size() != 1) return raw;
            var gate = newGates.get(0);
            deployment.put("gate", gate.getId());
            deployment.put("x", Float.toString(gate.getLocation().x));
            deployment.put("y", Float.toString(gate.getLocation().y));
            return json(deployment);
        });
    }

    private static List<SectorEntityToken> gates(StarSystemAPI system) {
        return system.getAllEntities().stream().filter(gate -> Entities.INACTIVE_GATE.equals(gate.getCustomEntityType())
                && gate.isAlive() && gate.getId() != null).toList();
    }

    Map<String, Object> snapshot() {
        var rows = new ArrayList<Map<String, Object>>();
        for (var entry : deployments.entrySet()) {
            var row = CoopJson.parseObject(entry.getValue());
            if (row.get("gate") instanceof String) {
                row.put("hauler", entry.getKey());
                rows.add(row);
            }
        }
        var ships = new ArrayList<Map<String, Object>>();
        for (var intel : history.values()) {
            var ship = intel.getGateHauler();
            if (!nativeHauler(ship) || intel.isEnded() || intel.isEnding()) continue;
            var action = intel.getAction();
            if (action == GateHaulerAction.DEEP_SPACE_TRANSIT) {
                ships.add(Map.of("id", ship.getId(), "location", "", "state", action.name()));
                continue;
            }
            var system = ship.getStarSystem();
            if (system == null || !ship.isAlive() || ship.isExpired()) continue;
            var memory = ship.getMemoryWithoutUpdate();
            ships.add(Map.of("id", ship.getId(), "location", system.getId(), "x", Float.toString(ship.getLocation().x),
                    "y", Float.toString(ship.getLocation().y), "facing", Float.toString(ship.getFacing()),
                    "state", action == null ? "IDLE" : action.name(), "activated", memory.getBoolean(ACTIVATED) ? 1 : 0,
                    "warmup", Math.max(0, Math.min(100, Math.round(memory.getExpire(ACTIVATING) * 100f)))));
        }
        return rows.isEmpty() && ships.isEmpty() ? Map.of() : Map.of("gates", rows, "transports", ships);
    }

    static void apply(SectorAPI sector, Map<String, Object> body) {
        if (body.get("transports") instanceof List<?> ships && ships.size() <= 8) {
            for (var item : ships) if (item instanceof Map<?, ?> row) {
                try { installTransport(sector, row); } catch (IllegalArgumentException | ClassCastException invalid) { /* Invalid address. */ }
            }
        }
        if (!(body.get("gates") instanceof List<?> rows) || rows.size() > 8) return;
        for (var item : rows) {
            if (!(item instanceof Map<?, ?> row)) continue;
            try { installGate(sector, row); } catch (IllegalArgumentException | ClassCastException invalid) { /* Invalid saved address. */ }
        }
    }

    private static void installTransport(SectorAPI sector, Map<?, ?> row) {
        String id = CareerBoard.word((String) row.get("id"), 160);
        if (CareerBoard.table(sector.getPersistentData(), "gateHaulerReplicaDeployments").containsKey(id)) return;
        String location = CareerBoard.bounded((String) row.get("location"), 200);
        String state = CareerBoard.word((String) row.get("state"), 32);
        var ship = sector.getEntityById(id);
        if (ship != null && !nativeHauler(ship)) return;
        if (location.isEmpty()) {
            if (ship != null && GateHaulerAction.DEEP_SPACE_TRANSIT.name().equals(state))
                removeTransport(sector, ship);
            return;
        }
        var system = sector.getStarSystem(location);
        if (system == null) return;
        float x = coordinate(row, "x"), y = coordinate(row, "y"), facing = coordinate(row, "facing");
        if (!VISIBLE_STATES.contains(state) || !(row.get("activated") instanceof Number activated)
                || activated.longValue() < 0 || activated.longValue() > 1
                || !(row.get("warmup") instanceof Number warmup) || warmup.longValue() < 0 || warmup.longValue() > 100) return;
        if (ship == null) {
            ship = system.addCustomEntity(id, null, Entities.DERELICT_GATEHAULER, Factions.NEUTRAL);
            if (ship == null) return;
            ship.getMemoryWithoutUpdate().set("$gateHauler", true);
        } else {
            stopLocalScript(sector, ship);
            if (ship.getContainingLocation() != system) {
                if (ship.getContainingLocation() != null) ship.getContainingLocation().removeEntity(ship);
                system.addEntity(ship);
            }
        }
        ship.setOrbit(null);
        ship.setLocation(x, y);
        ship.setFacing(facing);
        var memory = ship.getMemoryWithoutUpdate();
        memory.set(EXPLORED, true);
        memory.set(ACTIVATED, activated.longValue() == 1);
        if (warmup.longValue() == 0) memory.unset(ACTIVATING); else memory.set(ACTIVATING, true, warmup.longValue() / 100f);
        memory.set("$inTransit", "OUTBOUND".equals(state) || "INBOUND".equals(state));
        memory.set("$deploying", "DEPLOYING".equals(state));
        if ("IDLE".equals(state)) ship.removeTag(Tags.NON_CLICKABLE); else ship.addTag(Tags.NON_CLICKABLE);
    }

    private static float coordinate(Map<?, ?> row, String key) {
        if (!(row.get(key) instanceof String raw)) throw new IllegalArgumentException("hauler coordinate");
        float value = Float.parseFloat(raw);
        if (!Float.isFinite(value) || Math.abs(value) > 1e8) throw new IllegalArgumentException("hauler coordinate");
        return value;
    }

    private static void stopLocalScript(SectorAPI sector, SectorEntityToken ship) {
        var intel = GateHaulerIntel.get(ship);
        if (intel != null && !intel.isEnding() && !intel.isEnded()) {
            intel.endImmediately();
            sector.removeScript(intel);
        }
    }

    private static void removeTransport(SectorAPI sector, SectorEntityToken ship) {
        stopLocalScript(sector, ship);
        if (ship.getContainingLocation() != null) ship.getContainingLocation().removeEntity(ship);
    }

    private static void installGate(SectorAPI sector, Map<?, ?> row) {
        String id = CareerBoard.word((String) row.get("gate"), 200);
        String transport = CareerBoard.word((String) row.get("hauler"), 160);
        var system = sector.getStarSystem(CareerBoard.word((String) row.get("system"), 200));
        if (system == null || system.getMemoryWithoutUpdate() == null) return;
        String stableId = CareerBoard.word((String) row.get("stable"), 200);
        var formerSite = system.getEntityById(stableId);
        var gate = sector.getEntityById(id);
        if (gate == null) {
            if (system.getMemoryWithoutUpdate().getBoolean(DEPLOYED)) return;
            float x = coordinate(row, "x"), y = coordinate(row, "y");
            if (formerSite == null || !formerSite.hasTag(Tags.STABLE_LOCATION) || formerSite.getStarSystem() != system) return;
            gate = system.addCustomEntity(id, null, Entities.INACTIVE_GATE, Factions.NEUTRAL);
            if (gate == null) return;
            if (formerSite.getOrbit() != null) gate.setOrbit(formerSite.getOrbit().makeCopy());
            else gate.setLocation(x, y);
        }
        if (gate.getStarSystem() != system || !Entities.INACTIVE_GATE.equals(gate.getCustomEntityType())) return;
        system.getMemoryWithoutUpdate().set(DEPLOYED, true);
        CareerBoard.table(sector.getPersistentData(), "gateHaulerReplicaDeployments").put(transport, id);
        if (formerSite != null && formerSite.hasTag(Tags.STABLE_LOCATION)) system.removeEntity(formerSite);
        var hauler = sector.getEntityById(transport);
        if (nativeHauler(hauler)) removeTransport(sector, hauler);
    }
}
