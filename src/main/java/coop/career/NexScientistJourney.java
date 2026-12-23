package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.ai.ModularFleetAIAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import exerelin.campaign.intel.missions.remnant.RemnantLostScientist;
import exerelin.campaign.intel.missions.remnant.RemnantQuestUtils;
import org.lwjgl.util.vector.Vector2f;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

import static coop.compat.CoopNexCommandLedger.json;
import static exerelin.campaign.intel.missions.remnant.RemnantLostScientist.Stage.*;

final class NexScientistJourney {
    static final String PREFIX = NexMissionWork.PREFIX + "scientist.";
    static final String REF = "$nex_remLostSci_ref";
    static final String PAPER_TABLE = "lostScientistPaper";
    static final String ETHOS = "SCIENTIST_PAPER_ETHOS";
    private static final String ACADEMY_FLAG = "$nex_remLostSci_academy_imp";
    private static final String PLANET_FLAG = "$nex_remLostSci_planet_imp";
    private static final MethodHandle STOCK_TOWERING = toweringSetup();

    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String,String> dock;
    private final Predicate<String> connected;
    private final LongSupplier clock, grace;
    private final BiPredicate<RemnantLostScientist,Boolean> finishVisit;
    private final Map<String,IntelInfoPlugin> missions;
    private final Map<String,String> owners, papers, permits;

    NexScientistJourney(SectorAPI sector, String host, CareerTransfers transfers, BiPredicate<String,String> dock,
                        Predicate<String> connected, LongSupplier clock, LongSupplier grace,
                        Map<String,IntelInfoPlugin> missions, Map<String,String> owners) {
        this(sector,host,transfers,dock,connected,clock,grace,missions,owners,
                NexScientistJourney::finishStockVisit);
    }

    NexScientistJourney(SectorAPI sector,String host,CareerTransfers transfers,BiPredicate<String,String> dock,
                        Predicate<String> connected,LongSupplier clock,LongSupplier grace,
                        Map<String,IntelInfoPlugin> missions,Map<String,String> owners,
                        BiPredicate<RemnantLostScientist,Boolean> finishVisit) {
        this.sector = sector;
        this.host = host;
        this.transfers = transfers;
        this.dock = dock;
        this.connected = connected;
        this.clock = clock;
        this.grace = grace;
        this.finishVisit = finishVisit;
        this.missions = missions;
        this.owners = owners;
        papers = CareerBoard.table(sector.getPersistentData(),PAPER_TABLE);
        permits = CareerBoard.table(sector.getPersistentData(),"scientistPiratePermits");
    }

    static boolean original(Object item) {
        return item instanceof RemnantLostScientist mission && item.getClass() == RemnantLostScientist.class
                && NexMissionWork.LOST_SCIENTIST.equals(mission.getMissionId())
                && mission.getPerson() != null && RemnantQuestUtils.PERSON_DISSONANT.equals(mission.getPerson().getId());
    }

    String accept(String actor, RemnantLostScientist mission, BaseMissionHub hub) {
        if (!live(mission) || mission.getCurrentStage() != null || mission.getHub() != hub
                || hub.getOfferedMissions().stream().filter(m -> NexMissionWork.LOST_SCIENTIST.equals(m.getMissionId())).count() != 1)
            return "异响的原生报价已变化";
        if (NativeCareerMissions.registerOwnedMission(sector.getPersistentData(),mission,actor) == null)
            return "这份委托已归另一位执行人";
        hub.accept(null,null,NexMissionWork.LOST_SCIENTIST);
        if (mission.getCurrentStage() != GO_TO_ACADEMY || !sector.getIntelManager().hasIntel(mission))
            return "文员困局的接取结果待核对";
        NexMissionTravel.bind(mission,actor);
        return "已接取文员困局，请前往原银河学院";
    }

    private boolean live(RemnantLostScientist mission) {
        return original(mission) && mission.getResult() == null && !mission.isEnding() && !mission.isEnded()
                && sector.getMemoryWithoutUpdate().get(REF) == mission;
    }

    private CampaignFleetAPI traveller(String actor) {
        var fleet = host.equals(actor) ? sector.getPlayerFleet() : CoopGuestMirrorHandle.current(actor);
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null
                && !fleet.isInHyperspaceTransition() ? fleet : null;
    }

    private Map<String,Object> paper(String id) {
        var raw = papers.get(id);
        return raw == null ? null : CoopJson.parseObject(raw);
    }

    private void save(String id, Map<String,Object> paper) {
        papers.put(id,json(paper));
    }

    List<CareerBoard.Card> cards(String actor) {
        var fleet = traveller(actor);
        if (fleet == null) return List.of();
        var cards = new ArrayList<CareerBoard.Card>();
        for (var entry : missions.entrySet()) {
            if (!(entry.getValue() instanceof RemnantLostScientist mission) || !live(mission)) continue;
            String id = entry.getKey(), assigned = owners.getOrDefault(id,host);
            var receipt = paper(id);
            var choices = new ArrayList<CareerBoard.Choice>();
            SectorEntityToken site = null;
            var stage = mission.getCurrentStage();
            if (!actor.equals(assigned)) {
                if (stage == RETURN && receipt != null && assigned.equals(receipt.get("actor")) && canTake(receipt)) {
                    choices.add(new CareerBoard.Choice("TAKE","接过原报告与交付权"));
                }
            } else if (stage == GO_TO_ACADEMY && !host.equals(actor)) {
                site = mission.getAcademy();
                if (at(fleet,site,ACADEMY_FLAG)) {
                    boolean heard = site.getMemoryWithoutUpdate().getBoolean(RemnantLostScientist.MEMORY_KEY_TALK_TO_SPACER);
                    choices.add(new CareerBoard.Choice(heard ? "SPACER" : "ASK",heard ? "向原太空水手确认落脚行星" : "在银河学院打听刘院士的下落"));
                }
            } else if (stage == GO_TO_PLANET && !host.equals(actor)) {
                site = mission.getPlanet();
                var port = piratePort(mission);
                if (port != null && atPirates(actor,fleet,port) && !permits.containsKey(permitKey(id,actor)))
                    choices.add(new CareerBoard.Choice("PAY","付原港通行费 " + mission.getBribe()));
                if (at(fleet,site,PLANET_FLAG) && !guarded(mission,id,actor,fleet)) {
                    if (receipt == null) {
                        choices.add(new CareerBoard.Choice("KEEP","收好原研究报告"));
                        choices.add(new CareerBoard.Choice("DESTROY","销毁原研究报告"));
                    } else if (actor.equals(receipt.get("actor"))) {
                        choices.add(new CareerBoard.Choice("INVESTIGATE","离开刘院士并调查附近舰队"));
                        choices.add(new CareerBoard.Choice("LEAVE","离开刘院士并直接回复异响"));
                    }
                }
            } else if (stage == RETURN && receipt != null && actor.equals(receipt.get("actor"))) {
                boolean offered = "1".equals(receipt.get("offered"));
                choices.add(new CareerBoard.Choice(offered ? "CANCEL" : "OFFER",offered ? "收回报告转交" : "开放队友接手此报告"));
            }
            if (!choices.isEmpty()) cards.add(CareerBoard.Card.of(PREFIX + id,11,"文员困局",
                    "按原地点推进调查并转交报告。",assigned,site == null ? "" : site.getId(),
                    java.util.Objects.toString(stage),receipt == null ? id : json(receipt),choices));
        }
        return cards;
    }

    private static boolean at(CampaignFleetAPI actor, SectorEntityToken site, String flag) {
        return site != null && site.isAlive() && NativeCareerMissions.near(actor,site)
                && site.getMemoryWithoutUpdate().getBoolean(flag);
    }

    private MarketAPI piratePort(RemnantLostScientist mission) {
        var base = mission.getPirateBase();
        if (base == null || base.getEntity() == null || !base.getEntity().isAlive()) return null;
        var port = base.getMarket();
        return NexMissionSite.current(port,sector) && Factions.PIRATES.equals(port.getFactionId()) ? port : null;
    }

    private boolean atPirates(String actor, CampaignFleetAPI fleet, MarketAPI port) {
        return port.getMemoryWithoutUpdate().getBoolean("$nex_remLostSci_pirateBase")
                && dock.test(actor,port.getId()) && NativeCareerMissions.near(fleet,port.getPrimaryEntity());
    }

    private static String permitKey(String id, String actor) {
        return id + "." + CareerBoard.hash(actor);
    }

    private boolean guarded(RemnantLostScientist mission, String id, String actor, CampaignFleetAPI fleet) {
        if (piratePort(mission) == null || "PAID".equals(permits.get(permitKey(id,actor)))) return false;
        for (var other : fleet.getContainingLocation().getFleets()) {
            if (other == fleet || other.getFaction() == null || !Factions.PIRATES.equals(other.getFaction().getId())
                    || other.getBattle() != null || other.isStationMode() || other.getFleetData() == null
                    || other.getFleetData().getMembersListCopy().isEmpty()
                    || fleet.getVisibilityLevelTo(other) == SectorEntityToken.VisibilityLevel.NONE
                    || Misc.getDistance(fleet,other) > 750f) continue;
            if (other.getAI() instanceof ModularFleetAIAPI ai && ai.getTacticalModule() != null
                    && (ai.getTacticalModule().isFleeing() || ai.getTacticalModule().isMaintainingContact()
                    || ai.getTacticalModule().isStandingDown())) continue;
            return true;
        }
        return false;
    }

    private boolean canTake(Map<String,Object> paper) {
        long lost = ((Number)paper.getOrDefault("lostAt",0)).longValue();
        return "1".equals(paper.get("offered")) || ResearchCustody.graceElapsed(lost,clock.getAsLong(),grace.getAsLong());
    }

    String execute(String actor, CareerBoard.Card card, String action) {
        if (!cards(actor).contains(card) || card.choices().stream().noneMatch(choice -> action.equals(choice.id())))
            return "论文归属或所在位置已变化";
        String id = card.id().substring(PREFIX.length());
        var mission = (RemnantLostScientist)missions.get(id);
        var receipt = paper(id);
        switch (action) {
            case "ASK" -> {
                var flags = mission.getAcademy().getMemoryWithoutUpdate();
                flags.set(RemnantLostScientist.MEMORY_KEY_ASKED_ABOUT_LIU,true);
                flags.set(RemnantLostScientist.MEMORY_KEY_TALK_TO_SPACER,true);
                return "已记录学院线索";
            }
            case "SPACER" -> {
                NexMissionTravel.bind(mission,actor);
                mission.setCurrentStage(GO_TO_PLANET,null,null);
                mission.getAcademy().getMemoryWithoutUpdate().unset(RemnantLostScientist.MEMORY_KEY_TALK_TO_SPACER);
                return "已确认刘院士所在的原行星";
            }
            case "PAY" -> {
                var port = piratePort(mission);
                if (port == null || !atPirates(actor,traveller(actor),port) || mission.getBribe() <= 0)
                    return "通行报价已变化";
                String tx = UUID.randomUUID().toString();
                var debit = new CareerTransfers.Effect(tx+".scientistToll",actor,"CREDITS","","",-mission.getBribe());
                permits.put(permitKey(id,actor),json(Map.of("mission",id,"market",port.getId(),"debit",debit.wire())));
                transfers.queue(debit);
                return "已登记本人的海盗通行费";
            }
            case "KEEP","DESTROY" -> {
                save(id,Map.of("actor",actor,"paper","KEEP".equals(action) ? "kept" : "destroyed"));
                if ("KEEP".equals(action)) for (String trait : List.of("$ethosKnowledge","$ethosHonorable"))
                    transfers.queue(new CareerTransfers.Effect(CareerBoard.hash(id)+".scientist."+trait.substring(1),actor,ETHOS,trait,"",1));
                return "已封存本人的论文决定";
            }
            case "INVESTIGATE","LEAVE" -> {
                if (leaveField(mission,traveller(actor),"INVESTIGATE".equals(action)))
                    return "已登记原舰队线索和返回阶段";
                return "原生舰队结果待核对";
            }
            case "OFFER","CANCEL" -> {
                receipt.put("offered","OFFER".equals(action) ? "1" : "0");
                save(id,receipt);
                return "已更新论文交接许可";
            }
            case "TAKE" -> {
                receipt.put("actor",actor);
                receipt.remove("offered");
                receipt.remove("lostAt");
                save(id,receipt);
                owners.put(id,actor);
                NexMissionTravel.bind(mission,actor);
                return "已接过同一份论文结果";
            }
            default -> throw new IllegalArgumentException("Unknown scientist action");
        }
    }

    private boolean leaveField(RemnantLostScientist mission, CampaignFleetAPI actor, boolean investigating) {
        var system = mission.getPlanet().getStarSystem();
        var hostFleet = sector.getPlayerFleet();
        if (system == null || actor == null || hostFleet == null || system.getAllEntities() == null) return false;
        var previous = java.util.Collections.newSetFromMap(new IdentityHashMap<SectorEntityToken,Boolean>());
        previous.addAll(system.getAllEntities());
        var delta = Vector2f.sub(actor.getLocation(),hostFleet.getLocation(),null);
        if (!finishVisit.test(mission,investigating) || mission.getCurrentStage() != RETURN || mission.getToweringFleet() == null)
            return false;
        var positions = new IdentityHashMap<SectorEntityToken,Vector2f>();
        for (var entity : system.getAllEntities()) {
            if (previous.contains(entity)) continue;
            var focus = entity.getOrbitFocus();
            if (focus != null && !previous.contains(focus)) positions.put(focus,new Vector2f(focus.getLocation()));
            positions.put(entity,new Vector2f(entity.getLocation()));
        }
        positions.forEach((entity,from)->entity.setLocation(from.x + delta.x,from.y + delta.y));
        return true;
    }

    private static MethodHandle toweringSetup() {
        try {
            return MethodHandles.privateLookupIn(RemnantLostScientist.class,MethodHandles.lookup())
                    .findVirtual(RemnantLostScientist.class,"setupTowering",MethodType.methodType(void.class));
        } catch (ReflectiveOperationException missing) {
            throw new ExceptionInInitializerError(missing);
        }
    }

    private static boolean finishStockVisit(RemnantLostScientist mission, boolean investigating) {
        mission.setWantCheckOutFleet(investigating);
        try {
            STOCK_TOWERING.invokeExact(mission);
        } catch (RuntimeException | Error failure) {
            throw failure;
        } catch (Throwable failure) {
            throw new IllegalStateException("Could not start the native Towering encounter",failure);
        }
        mission.setCurrentStage(RETURN,null,null);
        return true;
    }

    static boolean validEthos(String id, String trait, String payload, int amount) {
        return amount == 1 && payload.isEmpty() && Set.of("$ethosKnowledge","$ethosHonorable").contains(trait)
                && id.matches("[a-f0-9-]{36}\\.scientist\\." + trait.substring(1));
    }

    void advance() {
        for (var entry : List.copyOf(papers.entrySet())) {
            if (!(missions.get(entry.getKey()) instanceof RemnantLostScientist mission) || !live(mission)
                    || mission.getCurrentStage() != RETURN) continue;
            var receipt = CoopJson.parseObject(entry.getValue());
            String actor = (String)receipt.get("actor");
            long lost = ((Number)receipt.getOrDefault("lostAt",0)).longValue();
            long next = host.equals(actor) || connected.test(actor) ? 0 : lost == 0 ? clock.getAsLong() : lost;
            if (next != lost) { receipt.put("lostAt",next); save(entry.getKey(),receipt); }
        }
        for (var entry : List.copyOf(permits.entrySet())) {
            if ("PAID".equals(entry.getValue())) continue;
            var row = CoopJson.parseObject(entry.getValue());
            var debit = CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(row.get("debit")));
            transfers.queue(debit);
            String status = transfers.status(debit.id());
            if ("REFUSED".equals(status)) { permits.remove(entry.getKey()); continue; }
            if (!"APPLIED".equals(status)) continue;
            String id = (String)row.get("mission");
            var port = missions.get(id) instanceof RemnantLostScientist original && live(original)
                    && original.getCurrentStage() == GO_TO_PLANET ? piratePort(original) : null;
            if (port != null && port.getId().equals(row.get("market")) && debit.player().equals(owners.get(id)))
                permits.put(entry.getKey(),"PAID");
            else {
                transfers.queue(new CareerTransfers.Effect(debit.id()+".refund",debit.player(),"CREDITS","","",-debit.quantity()));
                permits.remove(entry.getKey());
            }
        }
    }
}
