package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.events.nearby.DistressCallNormalAssignmentAI;
import com.fs.starfarer.api.impl.campaign.events.nearby.NearbyEventsEvent;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.misc.DistressCallIntel;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopMirrorTags;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import org.lwjgl.util.vector.Vector2f;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Keeps the native distress encounter on the original fleet, with each payment applied to its rescuer. */
public final class CoopNearbyDistress {
    static final String REQUEST = "NEARBY_DISTRESS_REQUEST";
    static final String REPLY = "NEARBY_DISTRESS_REPLY";
    private static final String ACTIVE = "$distress";
    private static final String EVENT = "$ne_eventRef";
    private static final String COERCIVE = "$distressTurnHostile";
    private static final String MIRROR = "$coop_nearby_distress";
    private static final String RESERVED = "$coop_nearby_distress_reservation";
    static final String SIGNALS = "NEARBY_DISTRESS_SIGNALS";
    private static final Set<String> OPTIONS = Set.of("dstrSell", "dstrGive", "dstrScared", "dstrAcceptCrew", "dstrDefiant");

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String, String> pending;

    CoopNearbyDistress(SectorAPI sector, CareerTransfers transfers) {
        this.sector = sector;
        this.transfers = transfers;
        pending = CareerBoard.table(sector.getPersistentData(), "nearbyDistress");
    }

    /** Returns the native quote for a real unresolved signal. */
    public static String snapshot(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        if (memory == null || !memory.getBoolean(ACTIVE) || !(memory.get(EVENT) instanceof NearbyEventsEvent)) return null;
        int fuel = fuelNeeded(fleet);
        int credits = fuel * (int) Global.getSettings().getFloat("distressCallFuelCost");
        int crew = (int) (fleet.getFleetData().getMinCrew() * .33f);
        return new Quote(fuel, credits, crew, memory.getBoolean(COERCIVE)).wire();
    }

    /** Installs the stock event callback on the exact mirror rather than running a second local spawner. */
    public static void project(CampaignFleetAPI fleet, String id, String state) {
        var memory = fleet == null ? null : fleet.getMemoryWithoutUpdate();
        if (memory == null || !id.equals(memory.getString(CoopMirrorTags.NPC_MIRROR_TAG))) return;
        var quote = Quote.read(state);
        if (quote != null) {
            memory.set(MIRROR, state);
            if (!(memory.get(EVENT) instanceof StockQuote)) memory.set(EVENT, new StockQuote());
            memory.set(ACTIVE, true);
            if (quote.coercive()) memory.set(COERCIVE, true);
            else memory.unset(COERCIVE);
        } else if (memory.contains(MIRROR)) {
            memory.unset(MIRROR);
            memory.unset(EVENT);
            memory.unset(ACTIVE);
            memory.unset(COERCIVE);
        }
    }

    private static final class StockQuote extends NearbyEventsEvent {
        @Override
        public boolean callEvent(String ruleId, InteractionDialogAPI dialog, List<Misc.Token> params,
                                 Map<String, MemoryAPI> scopes) {
            if (!"initDistress".equals(params.get(0).getString(scopes))) return false;
            var memory = dialog.getInteractionTarget().getMemoryWithoutUpdate();
            var quote = Quote.read(memory.getString(MIRROR));
            var cargo = Global.getSector().getPlayerFleet().getCargo();
            if (quote == null || cargo == null) return false;
            memory.set("$distressFuel", quote.fuel(), 0f);
            memory.set("$distressCredits", Misc.getWithDGS(quote.credits()), 0f);
            memory.set("$distressCrew", quote.crew(), 0f);
            memory.set("$distressCrewTakeOn", Math.min(quote.crew(), cargo.getFreeCrewSpace()), 0f);
            if (quote.coercive()) memory.set("$distressFuelHostileThreshold", quote.fuel(), 0f);
            return true;
        }
    }

    static boolean terminal(Object option) {
        return option instanceof String name && OPTIONS.contains(name);
    }

    static boolean reserved(CampaignFleetAPI fleet) {
        return fleet.getMemoryWithoutUpdate().contains(RESERVED);
    }

    static boolean cargoTransfer(CareerTransfers.Effect effect) {
        return "COMMODITY".equals(effect.kind()) && effect.payload().isEmpty()
                && effect.id().matches("[a-f0-9-]{36}\\.distress\\.(?:cost|undo)")
                && (Commodities.FUEL.equals(effect.item()) || Commodities.CREW.equals(effect.item()));
    }

    static Map<String, Object> outgoing(InteractionDialogAPI dialog, CampaignFleetAPI player, String option) {
        if (!(dialog.getInteractionTarget() instanceof CampaignFleetAPI fleet)) return Map.of();
        var memory = fleet.getMemoryWithoutUpdate();
        String id = memory.getString(CoopMirrorTags.NPC_MIRROR_TAG);
        if (id == null || !memory.contains(MIRROR) || !memory.getBoolean(ACTIVE) || player.getCargo() == null) return Map.of();
        int fuel = (int) memory.getFloat("$distressFuel");
        int crew = "dstrAcceptCrew".equals(option) ? (int) memory.getFloat("$distressCrewTakeOn") : 0;
        if (fuel < 10 || crew < 0 || crew > player.getCargo().getFreeCrewSpace()
                || (debitFuel(option) && player.getCargo().getFuel() < fuel)) return Map.of();
        return Map.of("fleet", id, "option", option, "fuel", fuel, "crew", crew);
    }

    String request(String player, CampaignFleetAPI actor, Map<String, Object> command) {
        String id = CareerBoard.word((String) command.get("fleet"), 180);
        String option = (String) command.get("option");
        if (!terminal(option) || actor == null || actor.getBattle() != null || pending.containsKey(id)) return "这艘船的求救已在处理";
        var location = actor.getContainingLocation();
        var fleet = location == null ? null : find(location.getFleets(), id);
        if (fleet == null || !NativeCareerMissions.near(actor, fleet)) return "该求救已经结束或船只已离开";
        var quote = Quote.read(snapshot(fleet));
        if (quote == null) return "该求救已经结束或船只已离开";
        var memory = fleet.getMemoryWithoutUpdate();
        boolean coercive = quote.coercive();
        if (("dstrScared".equals(option) || "dstrDefiant".equals(option)) && !coercive
                || "dstrAcceptCrew".equals(option) && coercive) return "该求救没有这项选择";
        int fuel = quote.fuel();
        if (!(command.get("crew") instanceof Number offeredCrew) || offeredCrew.doubleValue() != offeredCrew.intValue())
            return "求救报价已变化，请重新打开通讯";
        int crew = offeredCrew.intValue();
        int fullCrew = quote.crew();
        if (!(command.get("fuel") instanceof Number offered) || offered.doubleValue() != fuel
                || crew < 0 || crew > fullCrew
                || ("dstrAcceptCrew".equals(option) ? crew == 0 || memory.getBoolean(tookCrew(player)) : crew != 0))
            return "求救报价已变化，请重新打开通讯";
        if ("dstrDefiant".equals(option)) {
            Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_HOSTILE, "distress", true, 1000f);
            Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_MAKE_AGGRESSIVE, "distress", true, 1000f);
            Misc.setFlagWithReason(memory, MemFlags.MEMORY_KEY_LOW_REP_IMPACT, "distress", true, 1000f);
            DistressCallNormalAssignmentAI.undistress(fleet);
            return "已拒绝威胁，原舰队转为敌对";
        }
        var order = new Order(UUID.randomUUID().toString(), player, CoopWorldIdentityRegistry.locationKey(location),
                option, fuel, quote.credits(), crew, fullCrew);
        pending.put(id, order.encode());
        memory.set(RESERVED, order.id());
        transfers.queue(order.cost());
        return "正在处理本人的救援交付";
    }

    void advance() {
        for (String fleetId : List.copyOf(pending.keySet())) {
            var order = Order.read(pending.get(fleetId));
            String payment = transfers.status(order.cost().id());
            if (!"APPLIED".equals(payment) && !"REFUSED".equals(payment)) continue;
            var location = CoopWorldIdentityRegistry.resolveLocation(sector, order.location());
            var fleet = location == null ? null : find(location.getFleets(), fleetId);
            var memory = fleet == null ? null : fleet.getMemoryWithoutUpdate();
            boolean present = memory != null && order.id().equals(memory.getString(RESERVED)) && snapshot(fleet) != null;
            if ("APPLIED".equals(payment)) {
                if (!present) {
                    transfers.queue(order.refund());
                } else {
                    finish(order, fleet);
                }
            }
            if (memory != null && order.id().equals(memory.getString(RESERVED))) memory.unset(RESERVED);
            pending.remove(fleetId);
        }
    }

    private void finish(Order order, CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        boolean tookCrew = memory.getBoolean(tookCrew(order.player()));
        var person = fleet.getActivePerson();
        String faction = fleet.getFaction().getId();
        if (order.crew() != 0) {
            float standing = Math.max(1, Math.min(5, order.crew() / 20)) * .01f;
            standing(order, person, faction, standing, null);
            memory.set(tookCrew(order.player()), true, 7f);
            if (order.crew() < order.fullCrew()) return;
            DistressCallNormalAssignmentAI.scuttleShips(fleet, order.crew());
        } else if ("dstrSell".equals(order.option())) {
            if (order.credits() > 0)
                transfers.queue(new CareerTransfers.Effect(order.id() + ".paid", order.player(), "CREDITS", "", "", order.credits()));
            if (tookCrew) standing(order, person, faction, -.01f, RepLevel.INHOSPITABLE);
        } else if ("dstrGive".equals(order.option()) && !tookCrew) {
            standing(order, person, faction, Math.min(10, order.credits() / 1000) * .01f, null);
        }
        DistressCallNormalAssignmentAI.undistress(fleet);
    }

    private void standing(Order order, PersonAPI person, String faction,
                          float value, RepLevel limit) {
        if (value == 0) return;
        PersonalStoryStanding.queue(transfers, order.id(), order.player(), null, faction, value, limit, 0);
        if (person != null) PersonalStoryStanding.queue(transfers, order.id(), order.player(), person, faction, value * 2f, limit, 1);
    }

    private static String tookCrew(String player) {
        return "$coop_distress_took_crew_" + CareerBoard.hash(player);
    }

    private static boolean debitFuel(String option) {
        return !"dstrAcceptCrew".equals(option) && !"dstrDefiant".equals(option);
    }

    private static int fuelNeeded(CampaignFleetAPI fleet) {
        var origin = Misc.getSourceMarket(fleet);
        var destination = origin == null ? new Vector2f() : origin.getLocationInHyperspace();
        float distance = Misc.getDistanceLY(fleet.getLocationInHyperspace(), destination);
        int fuel = (int) (distance * Math.max(1f, fleet.getLogistics().getFuelCostPerLightYear()));
        return Math.max(10, (int) Math.ceil((fuel / 2) / 10f) * 10);
    }

    private static CampaignFleetAPI find(List<CampaignFleetAPI> fleets, String id) {
        CampaignFleetAPI result = null;
        for (var fleet : fleets) {
            if (!id.equals(fleet.getId()) || !fleet.isAlive() || fleet.isDespawning()) continue;
            if (result != null) return null;
            result = fleet;
        }
        return result;
    }

    static Map<String, Object> signals(SectorAPI sector, CampaignFleetAPI observer) {
        var manager = sector.getIntelManager();
        if (manager == null || observer == null) return Map.of();
        var active = new LinkedHashMap<String, Object>();
        float range = Global.getSettings().getFloat("distressCallEventRangeLY");
        var entries = manager.getIntel(DistressCallIntel.class);
        if (entries == null) return Map.of();
        for (var plugin : entries) {
            if (!(plugin instanceof DistressCallIntel signal) || signal.isEnded() || signal.isHidden()
                    || signal.getPlayerVisibleTimestamp() == null) continue;
            var token = signal.getMapLocation(null);
            var system = token == null ? null : token.getStarSystem();
            if (system == null || !withinRange(observer, system, range)) continue;
            active.put(CoopWorldIdentityRegistry.locationKey(system), signal.getPlayerVisibleTimestamp());
        }
        return active.isEmpty() ? Map.of() : Map.of(SIGNALS, active);
    }

    static void applySignals(SectorAPI sector, Map<String, Object> body) {
        if (!(body.get(SIGNALS) instanceof Map<?, ?> signals) || signals.size() > 64) return;
        var manager = sector.getIntelManager();
        if (manager == null) return;
        var delivered = CareerBoard.table(sector.getPersistentData(), "heardDistressSignals");
        for (var entry : signals.entrySet()) {
            if (!(entry.getKey() instanceof String id) || !(entry.getValue() instanceof Number stamp)
                    || !(CoopWorldIdentityRegistry.resolveLocation(sector, id) instanceof StarSystemAPI system)) continue;
            var prior = delivered.get(id);
            if (prior != null && Long.parseLong(prior) >= stamp.longValue()) continue;
            manager.addIntel(new DistressCallIntel(system));
            delivered.put(id, Long.toString(stamp.longValue()));
        }
    }

    private static boolean withinRange(CampaignFleetAPI observer, StarSystemAPI system, float range) {
        return observer.getContainingLocation() == system
                || Misc.getDistanceLY(observer.getLocationInHyperspace(), system.getLocation()) <= range;
    }

    private record Quote(int fuel, int credits, int crew, boolean coercive) {
        String wire() { return fuel + "/" + credits + "/" + crew + "/" + (coercive ? 1 : 0); }

        static Quote read(String state) {
            if (state == null || state.length() > 40 || !state.matches("[0-9]+/[0-9]+/[0-9]+/[01]")) return null;
            var parts = state.split("/");
            try {
                int fuel = Integer.parseInt(parts[0]);
                int credits = Integer.parseInt(parts[1]);
                int crew = Integer.parseInt(parts[2]);
                return fuel >= 10 && fuel <= 100_000_000 && credits <= 100_000_000 && crew <= 100_000_000
                        ? new Quote(fuel, credits, crew, "1".equals(parts[3])) : null;
            } catch (NumberFormatException invalid) {
                return null;
            }
        }
    }

    private record Order(String id, String player, String location, String option, int fuel,
                         int credits, int crew, int fullCrew) {
        String encode() {
            return json(Map.of("id", id, "player", player, "location", location, "option", option,
                    "fuel", fuel, "credits", credits, "crew", crew, "fullCrew", fullCrew));
        }

        static Order read(String raw) {
            var fields = CoopJson.parseObject(raw);
            return new Order((String) fields.get("id"), (String) fields.get("player"),
                    (String) fields.get("location"), (String) fields.get("option"), number(fields, "fuel"),
                    number(fields, "credits"), number(fields, "crew"), number(fields, "fullCrew"));
        }

        private static int number(Map<String, Object> fields, String key) {
            return Math.toIntExact(((Number) fields.get(key)).longValue());
        }

        CareerTransfers.Effect cost() {
            return new CareerTransfers.Effect(id + ".distress.cost", player, "COMMODITY",
                    crew == 0 ? Commodities.FUEL : Commodities.CREW, "", crew == 0 ? -fuel : crew);
        }

        CareerTransfers.Effect refund() {
            var debit = cost();
            return new CareerTransfers.Effect(id + ".distress.undo", player, debit.kind(), debit.item(), "", -debit.quantity());
        }
    }
}
