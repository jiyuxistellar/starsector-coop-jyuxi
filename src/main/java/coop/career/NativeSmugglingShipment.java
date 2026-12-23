package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.missions.SmugglingMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.campaign.CoopStoryChainGate;
import coop.net.CoopJson;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

import static coop.compat.CoopNexCommandLedger.json;

/** A stock smuggling contract keeps one active carrier and at most one deposited shipment. */
public final class NativeSmugglingShipment {
    static final String DEBIT = "NATIVE_SMUGGLING_DELIVERY";
    static final String ADOPT = "SMUGGLING_REGISTER";
    static final String DEPOSIT = "SMUGGLING_DEPOSIT";
    static final String RECEIVE = "SMUGGLING_RECEIVE";
    static final String REPLACE = "SMUGGLING_REPLACE";
    static final String DELIVER = "SMUGGLING_DELIVER";
    private static final String REF = "$smug_ref";
    private static final String TARGET = "$smug_target";
    private static final String COMPLETED = "$smug_completed";
    private static final VarHandle MARKET = field(SmugglingMission.class,"market",MarketAPI.class);
    private static final VarHandle GOODS = field(SmugglingMission.class,"com",CommodityOnMarketAPI.class);
    private static final VarHandle QUANTITY = field(SmugglingMission.class,"quantity",int.class);
    private static final VarHandle CONNECTIONS = field(BaseHubMission.class,"connections",List.class);

    private enum Phase { HELD, DEPOSITING, SEALED, ISSUING, DELIVERING, DELIVERED_CARGO, REFUNDING, CLOSED, REVIEW }

    private record Quote(String market, String item, int count, int credits, int xp, String reputation) {
        List<?> wire() { return List.of(market,item,count,credits,xp,reputation); }
        static Quote read(List<?> row) {
            return new Quote((String)row.get(0),(String)row.get(1),number(row.get(2)),number(row.get(3)),
                    number(row.get(4)),(String)row.get(5));
        }
        private static int number(Object value) { return Math.toIntExact(((Number)value).longValue()); }
    }

    private record Shipment(Quote quote, String actor, Phase phase, String operation, long absent) {
        String wire() { return json(List.of(quote.wire(),actor,phase.name(),operation,absent)); }
        static Shipment read(String raw) {
            var row=(List<?>)CoopJson.parse(raw);
            return new Shipment(Quote.read((List<?>)row.get(0)),(String)row.get(1),Phase.valueOf((String)row.get(2)),
                    (String)row.get(3),((Number)row.get(4)).longValue());
        }
        Shipment with(String owner, Phase state, String action) { return new Shipment(quote,owner,state,action,0); }
        Shipment with(Phase state) { return with(actor,state,operation); }
        Shipment absence(long since) { return new Shipment(quote,actor,phase,operation,since); }
        CareerTransfers.Effect move(String verb, boolean credit) {
            return new CareerTransfers.Effect(operation+"."+verb,actor,"COMMODITY",quote.item(),"",credit?quote.count():-quote.count());
        }
        CareerTransfers.Effect delivery() {
            return new CareerTransfers.Effect(operation+".land",actor,DEBIT,quote.item(),quote.market(),-quote.count());
        }
    }

    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String,String> rows, owners;
    private final Function<String,CampaignFleetAPI> fleets;
    private final BiPredicate<String,String> sneakDock;
    private final Predicate<String> connected;
    private final LongSupplier now, grace;

    NativeSmugglingShipment(SectorAPI sector,String host,CareerTransfers transfers,Map<String,String> owners,
                            Function<String,CampaignFleetAPI> fleets,BiPredicate<String,String> sneakDock,
                            Predicate<String> connected,LongSupplier now,LongSupplier grace) {
        this.sector=sector; this.host=host; this.transfers=transfers; this.owners=owners; this.fleets=fleets;
        this.sneakDock=sneakDock; this.connected=connected; this.now=now; this.grace=grace;
        rows=table(sector);
    }

    private static VarHandle field(Class<?> type,String name,Class<?> fieldType) {
        try { return MethodHandles.privateLookupIn(type,MethodHandles.lookup()).findVarHandle(type,name,fieldType); }
        catch (ReflectiveOperationException unavailable) { return null; }
    }
    private static Map<String,String> table(SectorAPI sector) { return CareerBoard.table(sector.getPersistentData(),"smugglingShipments"); }
    private Shipment row(String id) { String raw=rows.get(id); return raw==null?null:Shipment.read(raw); }
    private void put(String id,Shipment shipment) { rows.put(id,shipment.wire()); }
    static boolean exact(Object mission) { return mission != null && mission.getClass()==SmugglingMission.class; }
    boolean locked(String id) { return rows.containsKey(id); }
    boolean active(String id) {
        var row=row(id);
        return row!=null && row.phase()!=Phase.CLOSED && row.phase()!=Phase.REVIEW;
    }
    private static MarketAPI market(SmugglingMission mission) {
        return MARKET==null?null:(MarketAPI)MARKET.get(mission);
    }
    static String destination(SmugglingMission mission) {
        var port=market(mission);
        return port==null?"":port.getId();
    }
    private static boolean stocked(SmugglingMission mission,MarketAPI port) {
        return port!=null && port.getMemoryWithoutUpdate().get(REF)==mission && port.getMemoryWithoutUpdate().getBoolean(TARGET);
    }
    private boolean current(MarketAPI port) {
        return port!=null && port.isInEconomy() && !port.isHidden() && port.getPrimaryEntity()!=null
                && sector.getEconomy()!=null && sector.getEconomy().getMarket(port.getId())==port;
    }
    private boolean live(SmugglingMission mission) {
        var port=market(mission);
        return mission.getCurrentStage()==SmugglingMission.Stage.SMUGGLE && !mission.isEnding() && !mission.isEnded()
                && mission.getResult()==null && NativePassengerContracts.beforeDeadline(mission) && current(port) && stocked(mission,port);
    }
    private Quote quote(SmugglingMission mission) {
        if (GOODS==null || QUANTITY==null || !live(mission) || !"smug".equals(mission.getMissionId())
                || !(GOODS.get(mission) instanceof CommodityOnMarketAPI goods) || goods.getMarket()!=market(mission)) return null;
        int count=(int)QUANTITY.get(mission), credits=mission.getCreditsReward(), xp=mission.getXPReward();
        String rep=CoopGuestMilitaryBountyStanding.nativeTerms(mission);
        if (!validDebit(goods.getId(),market(mission).getId(),-count) || rep==null || credits<1 || credits>100000000 || xp<0) return null;
        return new Quote(market(mission).getId(),goods.getId(),count,credits,xp,rep);
    }
    private boolean canRegister(String id,SmugglingMission mission,String actor) {
        return host.equals(actor) && host.equals(owners.getOrDefault(id,host)) && CONNECTIONS!=null
                && id.equals(NativeCareerMissions.savedIdentity(sector,mission)) && quote(mission)!=null && fleet(actor)!=null;
    }
    private boolean register(String id,SmugglingMission mission, String actor) {
        if (locked(id) || !canRegister(id,mission,actor)) return false;
        var quote=quote(mission);
        var links=(List<?>)CONNECTIONS.get(mission);
        var matches=links.stream().filter(BaseHubMission.StageConnection.class::isInstance)
                .map(BaseHubMission.StageConnection.class::cast).filter(link -> link.to==SmugglingMission.Stage.COMPLETED
                        && link.checker instanceof BaseHubMission.MemoryBooleanChecker checker && COMPLETED.equals(checker.flag)).toList();
        if (matches.size()!=1) return false;
        var link=matches.get(0);
        link.checker=new CargoArrived(id,link.checker);
        put(id,new Shipment(quote,actor,Phase.HELD,"",0));
        owners.put(id,actor);
        mission.setCreditReward(0); mission.setXPReward(0);
        mission.setRepPersonChangesNone(); mission.setRepFactionChangesNone();
        mission.setDoNotAutoAddPotentialContactsOnSuccess();
        return true;
    }

    private record CargoArrived(String id,BaseHubMission.ConditionChecker stock) implements BaseHubMission.ConditionChecker {
        @Override public boolean conditionsMet() {
            var sector=Global.getSector();
            String raw=sector==null?null:table(sector).get(id);
            return raw!=null && Shipment.read(raw).phase()==Phase.DELIVERED_CARGO && stock.conditionsMet();
        }
    }
    private CampaignFleetAPI fleet(String actor) {
        var fleet=fleets.apply(actor);
        return fleet!=null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle()==null
                && !fleet.isInHyperspaceTransition()?fleet:null;
    }
    private boolean lands(String actor,MarketAPI port) {
        var fleet=fleet(actor);
        return fleet!=null && !fleet.isTransponderOn() && NativeCareerMissions.near(fleet,port.getPrimaryEntity())
                && sneakDock.test(actor,port.getId());
    }

    List<CareerBoard.Choice> choices(String id,Object intel,String actor) {
        if (!exact(intel) || !live((SmugglingMission)intel)) return List.of();
        var mission=(SmugglingMission)intel;
        var row=row(id);
        if (row==null) return canRegister(id,mission,actor)
                ? List.of(new CareerBoard.Choice(ADOPT,"登记原走私货物及收货港")) : List.of();
        if (fleet(actor)==null) return List.of();
        if (row.phase()==Phase.SEALED) return List.of(new CareerBoard.Choice(RECEIVE,"领取已实际托管的原走私货物"));
        if (row.phase()!=Phase.HELD) return List.of();
        if (!actor.equals(row.actor())) return !host.equals(row.actor()) && !connected.test(row.actor())
                && ResearchCustody.graceElapsed(row.absent(),now.getAsLong(),grace.getAsLong())
                ? List.of(new CareerBoard.Choice(REPLACE,"原护送者已超期离线，使用本人同类货物接续")) : List.of();
        var choices=new ArrayList<CareerBoard.Choice>();
        choices.add(new CareerBoard.Choice(DEPOSIT,"从本人舰队交出约定数量的走私货，托管给队友"));
        if (lands(actor,market(mission))) choices.add(new CareerBoard.Choice(DELIVER,"潜入原收货港并交出本人货物"));
        return choices;
    }

    NativeMissionChoice.NativeReply choose(String id,Object intel,String actor,String choice) {
        if (!List.of(ADOPT,DEPOSIT,RECEIVE,REPLACE,DELIVER).contains(choice)) return null;
        if (choices(id,intel,actor).stream().noneMatch(option -> option.id().equals(choice)))
            return new NativeMissionChoice.NativeReply("原货物、期限、停靠方式或当前护送人已变化");
        var mission=(SmugglingMission)intel;
        if (ADOPT.equals(choice)) return new NativeMissionChoice.NativeReply(register(id,mission,actor)
                ? "已登记原走私委托，可交接实际货物" : "未能核对原走私委托");
        var row=row(id);
        var phase=switch (choice) {
            case DEPOSIT -> Phase.DEPOSITING;
            case RECEIVE -> Phase.ISSUING;
            case DELIVER -> Phase.DELIVERING;
            default -> Phase.HELD;
        };
        var next=row.with(actor,phase,"smuggling."+UUID.randomUUID());
        put(id,next);
        if (phase==Phase.HELD) owners.put(id,actor);
        advance(id,mission);
        return new NativeMissionChoice.NativeReply("已登记走私委托操作，等待货物或交付回执");
    }

    boolean reviewable(String id, String actor) {
        var row = row(id);
        return row != null && row.phase() == Phase.REVIEW && row.actor().equals(actor);
    }

    void recheck(String id, SmugglingMission mission) {
        var row = row(id);
        var refund = row.move("refund", true);
        var issue = row.move("issue", true);
        var delivery = row.delivery();
        var deposit = row.move("deposit", false);
        if (transfers.isQueued(refund.id())) {
            transfers.recheck(refund);
            put(id,row.with(Phase.REFUNDING));
        } else if (transfers.isQueued(issue.id())) {
            transfers.recheck(issue);
            put(id,row.with(Phase.ISSUING));
        } else if (transfers.isQueued(delivery.id())) {
            transfers.recheck(delivery);
            put(id,row.with(Phase.DELIVERING));
        } else if (transfers.isQueued(deposit.id())) {
            transfers.recheck(deposit);
            put(id,row.with(Phase.DEPOSITING));
        } else if (mission.getCurrentStage() == SmugglingMission.Stage.FAILED) {
            finishFailure(id,mission,row);
        }
        advance(id,mission);
    }

    void advance(String id,Object intel) {
        if (!exact(intel)) return;
        var mission=(SmugglingMission)intel;
        var row=row(id);
        if (row==null || row.phase()==Phase.CLOSED || row.phase()==Phase.REVIEW) return;
        boolean active=live(mission);
        switch (row.phase()) {
            case HELD -> {
                if (!active) finishFailure(id,mission,row);
                else observeCarrier(id, mission, row);
            }
            case DEPOSITING -> await(id,row,row.move("deposit",false),active,Phase.SEALED,Phase.HELD);
            case SEALED -> {
                if (!active) put(id,row.with(Phase.REFUNDING));
            }
            case ISSUING -> {
                // Preserve a proven deposit even if the original order expires while the cargo is in transit.
                await(id,row,row.move("issue",true),true,Phase.HELD,Phase.REVIEW);
                var result=row(id);
                if (result.phase()==Phase.HELD) {
                    owners.put(id,result.actor());
                    if (active) observeCarrier(id, mission, result);
                }
            }
            case DELIVERING -> {
                await(id,row,row.delivery(),active,active?Phase.DELIVERED_CARGO:Phase.REFUNDING,Phase.HELD);
            }
            case DELIVERED_CARGO -> complete(id,mission,row);
            case REFUNDING -> await(id,row,row.move("refund",true),true,Phase.HELD,Phase.REVIEW);
            default -> { }
        }
    }

    private void observeCarrier(String id, SmugglingMission mission, Shipment shipment) {
        // The destination patrol uses the original trigger and the fleet carrying this shipment.
        NexMissionTravel.bind(mission, shipment.actor());
        if (host.equals(shipment.actor()) || connected.test(shipment.actor())) {
            if (shipment.absent() != 0) put(id, shipment.absence(0));
        } else if (shipment.absent() == 0) {
            put(id, shipment.absence(Math.max(1, now.getAsLong())));
        }
    }

    private void await(String id,Shipment row,CareerTransfers.Effect effect,boolean mayQueue,Phase success,Phase refuse) {
        if (mayQueue) transfers.queue(effect);
        if (!transfers.isQueued(effect.id())) {
            put(id,row.with(refuse));
            return;
        }
        switch (transfers.status(effect.id())) {
            case "APPLIED" -> put(id,row.with(success));
            case "REFUSED" -> put(id,row.with(refuse));
            case "REVIEW" -> put(id,row.with(Phase.REVIEW));
            default -> { }
        }
    }

    private void complete(String id,SmugglingMission mission,Shipment row) {
        var port=market(mission);
        if (live(mission) && row.quote().market().equals(port.getId())) {
            port.getMemoryWithoutUpdate().set(COMPLETED,true,0);
            mission.checkStageChangesAndTriggers(null,null);
        }
        if (port!=null && mission.getCurrentStage()==SmugglingMission.Stage.COMPLETED
                && row.quote().market().equals(port.getId())) {
            transfers.queue(new CareerTransfers.Effect(row.operation()+".payout",row.actor(),"CREDITS","","",row.quote().credits()));
            if (row.quote().xp()>0) transfers.queue(new CareerTransfers.Effect(row.operation()+".xp",row.actor(),"XP","","",row.quote().xp()));
            standing(id,row,true);
            put(id,row.with(Phase.CLOSED));
        } else if (!live(mission)) put(id,row.with(Phase.REFUNDING));
    }
    private void finishFailure(String id,SmugglingMission mission,Shipment row) {
        if (mission.getCurrentStage()==SmugglingMission.Stage.FAILED) {
            standing(id,row,false);
            put(id,row.with(Phase.CLOSED));
        } else if (mission.isEnding() || mission.isEnded() || mission.getResult()!=null) put(id,row.with(Phase.REVIEW));
    }
    private void standing(String id,Shipment row,boolean success) {
        CoopGuestMilitaryBountyStanding.effects(id,row.actor(),row.quote().reputation(),success,transfers::queue);
    }

    static boolean validDebit(String item,String market,int quantity) {
        return standardId(item) && standardId(market) && quantity<=-10 && quantity>=-1000000;
    }
    private static boolean standardId(String id) { return id!=null && id.matches("[A-Za-z0-9_.-]{1,180}"); }
    static boolean localDebit(CareerTransfers.Effect effect,CampaignFleetAPI fleet) {
        var sector=Global.getSector();
        if (sector==null || sector.getPlayerFleet()!=fleet || fleet.getBattle()!=null || !fleet.isAlive()
                || fleet.isDespawning() || fleet.isInHyperspaceTransition() || fleet.isTransponderOn()) return false;
        var dock=CoopAcademyVipDelivery.localDock(sector);
        return dock!=null && effect.payload().equals(dock.market()) && "SNEAK".equals(dock.mode())
                && fleet.getCargo().getCommodityQuantity(effect.item()) >= -effect.quantity();
    }

    public static boolean blocksStock(SectorAPI sector,MarketAPI port) {
        if (sector==null || port==null || port.getMemoryWithoutUpdate()==null
                || !exact(port.getMemoryWithoutUpdate().get(REF))) return false;
        var mem=sector.getMemoryWithoutUpdate();
        if (mem!=null && mem.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
        String id=NativeCareerMissions.savedIdentity(sector,port.getMemoryWithoutUpdate().get(REF));
        return id!=null && table(sector).containsKey(id);
    }
}
