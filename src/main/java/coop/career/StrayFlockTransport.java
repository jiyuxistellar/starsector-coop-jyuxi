package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LostOutpostCrewReturnLuddicFind;
import coop.campaign.CoopStoryChainGate;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;

import static coop.compat.CoopNexCommandLedger.json;
import static com.fs.starfarer.api.impl.campaign.missions.luddic.LostOutpostCrewReturnLuddicFind.*;

/** The 198 survivors can leave their original transport only once. Their reporting contract is separate. */
public final class StrayFlockTransport {
    static final String PREFIX="strayFlockTransport.";
    static final String CREW="STRAY_FLOCK_PERSONAL_CREW";
    static final String ETHOS="STRAY_FLOCK_PERSONAL_ETHOS";
    private static final String SECULAR="FLOCK_BOARD_SECULAR", CHURCH="FLOCK_BOARD_CHURCH", PATH="FLOCK_BOARD_PATH";
    static final String OFFLOAD="FLOCK_OFFLOAD";
    static final String SHELTER="FLOCK_SHELTER_ABOARD";
    static final String DISCLOSE="FLOCK_DISCLOSE";
    private static final String LOST="FLOCK_REPORT_LOSSES";
    private static final String OFFER="FLOCK_OFFER.", ACCEPT="FLOCK_ACCEPT_CREW", CANCEL="FLOCK_WITHDRAW_CREW";
    private static final int PASSENGERS=198;
    private static final String REF="$locrlf_ref";
    private static final VarHandle SETTLEMENT=settlementField();
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Function<String,CampaignFleetAPI> fleets;
    private final BiPredicate<String,String> dock;
    private final Map<String,String> rows, owners, handoffs;

    private enum Phase { BOARDING, ABOARD, OFFLOADING, SHELTERING, SHELTER_REFUND, CHECKING_LOSS, REFUNDING, DONE, LOST, REVIEW }
    private enum Route {
        SECULAR(StrayFlockTransport.SECULAR,Factions.LUDDIC_CHURCH,"将 198 名幸存者接上本舰，送往教会",.10f,.01f,"$ethosHumanitarian"),
        CHURCH(StrayFlockTransport.CHURCH,Factions.LUDDIC_CHURCH,"以教会信仰担保，接上 198 名幸存者",.20f,.02f,"$ethosMercy"),
        PATH(StrayFlockTransport.PATH,Factions.LUDDIC_PATH,"劝幸存者加入左径并接上本舰",.05f,.03f,"");
        final String id, faction, text, ethos;
        final float survivorRep, portRep;
        Route(String id,String faction,String text,float survivorRep,float portRep,String ethos) {
            this.id=id;this.faction=faction;this.text=text;this.survivorRep=survivorRep;this.portRep=portRep;this.ethos=ethos;
        }
        static Route selected(String option) {
            for (var route:values()) if (route.id.equals(option)) return route;
            return null;
        }
    }
    private record Record(String actor,Route route,String site,String op,Phase phase,String port,String rep) {
        Record with(Phase state) { return new Record(actor,route,site,op,state,port,rep); }
        Record carriedBy(String receiver) { return new Record(receiver,route,site,op,Phase.ABOARD,"",""); }
        String wire(){return json(List.of(actor,route.name(),site,op,phase.name(),port,rep));}
        static Record read(String raw) {
            var r=(List<?>)CoopJson.parse(raw);
            return new Record((String)r.get(0),Route.valueOf((String)r.get(1)),(String)r.get(2),(String)r.get(3),
                    Phase.valueOf((String)r.get(4)),(String)r.get(5),(String)r.get(6));
        }
        CareerTransfers.Effect effect(String verb,String witness,int amount) {
            return new CareerTransfers.Effect(op+".flockcrew."+verb,actor,CREW,route.name(),witness,amount);
        }
    }

    private record Handoff(String token,String sender,String receiver,String phase) {
        static Handoff read(String raw) {
            if(raw==null)return null;
            var row=(List<?>)CoopJson.parse(raw);
            return new Handoff((String)row.get(0),(String)row.get(1),(String)row.get(2),(String)row.get(3));
        }
        String wire(){return json(List.of(token,sender,receiver,phase));}
        Handoff at(String next){return new Handoff(token,sender,receiver,next);}
        CareerTransfers.Effect effect(Route route,String verb) {
            boolean incoming="handoffIn".equals(verb), outgoing="handoffOut".equals(verb);
            return new CareerTransfers.Effect(token+".flockcrew."+verb,incoming?receiver:sender,CREW,route.name(),
                    incoming?sender:outgoing?receiver:"",outgoing?-PASSENGERS:PASSENGERS);
        }
    }

    StrayFlockTransport(SectorAPI sector,String host,CareerTransfers transfers,Function<String,CampaignFleetAPI> fleets,
                        BiPredicate<String,String> dock,Map<String,String> owners) {
        this.sector=sector;this.host=host;this.transfers=transfers;this.fleets=fleets;this.dock=dock;this.owners=owners;
        rows=table(sector);
        handoffs=CareerBoard.table(sector.getPersistentData(),"strayFlockCarrierHandoffs");
    }
    private static Map<String,String> table(SectorAPI sector){return CareerBoard.table(sector.getPersistentData(),"strayFlockTransport");}
    private static VarHandle settlementField() {
        try {return MethodHandles.privateLookupIn(LostOutpostCrewReturnLuddicFind.class,MethodHandles.lookup())
                .findVarHandle(LostOutpostCrewReturnLuddicFind.class,"target",SectorEntityToken.class);}
        catch (ReflectiveOperationException unavailable) {return null;}
    }
    private Record get(String id) {String raw=rows.get(id);return raw==null?null:Record.read(raw);}
    private void put(String id,Record row){rows.put(id,row.wire());}
    private static boolean journey(Record row){return row!=null && row.phase()!=Phase.DONE && row.phase()!=Phase.LOST;}
    boolean pending(String id) { return journey(get(id)); }
    private static boolean stage(LostOutpostCrewReturnLuddicFind mission) {
        return !mission.isEnding() && !mission.isEnded() && mission.getResult()==null
                && (mission.getCurrentStage()==Stage.SEARCH || mission.getCurrentStage()==Stage.RETURN);
    }
    static PlanetAPI settlement(SectorAPI sector,LostOutpostCrewReturnLuddicFind mission) {
        if (SETTLEMENT==null || !stage(mission)) return null;
        var world=sector.getMemoryWithoutUpdate();
        var site=worldSettlement(sector);
        return world!=null && world.get(REF)==mission && site!=null && SETTLEMENT.get(mission)==site
                && site.getMemoryWithoutUpdate().getBoolean(LOCR_LUDDIC)?site:null;
    }
    static PlanetAPI worldSettlement(SectorAPI sector) {
        var world=sector.getMemoryWithoutUpdate();
        if (world==null || !(world.get(LOCR_LUDDIC_PLANET_KEY) instanceof PlanetAPI planet)
                || !planet.isAlive() || planet.getMemoryWithoutUpdate()==null) return null;
        return planet;
    }
    static String spentSite(SectorAPI sector) {
        var planet=worldSettlement(sector);
        return planet==null || planet.getMemoryWithoutUpdate().getBoolean(LOCR_LUDDIC)
                ? "" : java.util.Objects.toString(CoopWorldIdentityRegistry.entityKey(planet),"");
    }
    static void mirrorSpentSite(SectorAPI sector,String site) {
        var planet=worldSettlement(sector);
        if (planet==null || site.isBlank() || CoopWorldIdentityRegistry.resolveEntity(sector,site)!=planet) return;
        planet.getMemoryWithoutUpdate().unset(LOCR_LUDDIC);
    }
    private CampaignFleetAPI ready(String actor) {
        var fleet=fleets.apply(actor);
        return fleet!=null && fleet.isAlive() && !fleet.isDespawning() && !fleet.isStationMode()
                && !fleet.isInHyperspaceTransition() && fleet.getBattle()==null?fleet:null;
    }
    List<CareerBoard.Choice> boarding(String id,Object intel,String actor) {
        if (host.equals(actor) || !actor.equals(owners.get(id)) || rows.containsKey(id) || !(intel instanceof LostOutpostCrewReturnLuddicFind quest))
            return List.of();
        var token=settlement(sector,quest);
        if (token==null || token.getMarket()!=null && token.getMarket().isPlayerOwned()
                || !NativeCareerMissions.near(ready(actor),token)) return List.of();
        String site=CoopWorldIdentityRegistry.entityKey(token);
        if (site==null || site.isBlank() || site.length()>180 || CoopWorldIdentityRegistry.resolveEntity(sector,site)!=token) return List.of();
        return java.util.Arrays.stream(Route.values()).map(route -> new CareerBoard.Choice(route.id,route.text)).toList();
    }
    NativeMissionChoice.NativeReply chooseBoarding(String id,Object intel,String actor,String choice) {
        var route=Route.selected(choice);
        if (route==null) return null;
        if (boarding(id,intel,actor).stream().noneMatch(option -> choice.equals(option.id())))
            return new NativeMissionChoice.NativeReply("原幸存者、任务执行人或行星已变化");
        var token=settlement(sector,(LostOutpostCrewReturnLuddicFind)intel);
        var people=sector.getImportantPeople();
        var contact=people==null?null:people.getPerson("locr_luddic_contact");
        String rep=contact==null || contact.getFaction()==null?"":PersonalStoryStanding.payload(contact,contact.getFaction().getId(),
                route.survivorRep,RepLevel.FRIENDLY);
        put(id,new Record(actor,route,CoopWorldIdentityRegistry.entityKey(token),UUID.randomUUID().toString(),Phase.BOARDING,"",rep==null?"":rep));
        advance(id,(LostOutpostCrewReturnLuddicFind)intel);
        return new NativeMissionChoice.NativeReply("已提交登舰，等待本人舰队的铺位及幸存者回执");
    }

    List<CareerBoard.Card> cards(String actor) {
        var cards=new ArrayList<CareerBoard.Card>();
        for (var entry:rows.entrySet()) {
            var row=Record.read(entry.getValue());
            var handoff=Handoff.read(handoffs.get(entry.getKey()));
            if(handoff!=null) {
                if(!actor.equals(handoff.sender()) && !actor.equals(handoff.receiver()))continue;
                var options=new ArrayList<CareerBoard.Choice>();
                if("OFFER".equals(handoff.phase())) {
                    if(actor.equals(handoff.receiver()) && together(handoff.sender(),handoff.receiver()))
                        options.add(new CareerBoard.Choice(ACCEPT,"同意在此接收 198 名幸存者"));
                    options.add(new CareerBoard.Choice(CANCEL,actor.equals(handoff.receiver())?"拒绝接收":"撤回移交"));
                }
                cards.add(CareerBoard.Card.of(PREFIX+entry.getKey(),4,"迷途羔羊 · 移交幸存者","目的地 "+row.route().faction,
                        actor,"","等待本人移交回执",handoff.wire(),options));
                continue;
            }
            if (!actor.equals(row.actor()) || !journey(row)) continue;
            var receiver=receivingPort(row);
            var refuge = row.phase() == Phase.ABOARD ? ownedRefuge(row) : null;
            var options=new ArrayList<CareerBoard.Choice>();
            if (row.phase()==Phase.ABOARD && receiver!=null) options.add(new CareerBoard.Choice(OFFLOAD,"将幸存者交给当前原生接收港"));
            if (refuge != null) options.add(new CareerBoard.Choice(SHELTER, "在本人殖民地安置 198 名幸存者"));
            var disclosure=disclosure(entry.getKey(),row);
            if (disclosure!=null) options.add(new CareerBoard.Choice(DISCLOSE,"如实告诉原委托人，幸存者仍在本人舰队"));
            if (row.phase()==Phase.ABOARD && ready(actor)!=null) options.add(new CareerBoard.Choice(LOST,"请求核对在途中失散的幸存者"));
            if(row.phase()==Phase.ABOARD) for(var player:receivers(actor)) {
                var fleet=ready(player);
                options.add(new CareerBoard.Choice(OFFER+CareerBoard.hash(player),"请求移交给 "+java.util.Objects.toString(fleet.getName(),player)));
            }
            cards.add(CareerBoard.Card.of(PREFIX+entry.getKey(),4,"迷途羔羊 · 幸存者运输",
                    "目的地 "+row.route().faction,actor,receiver!=null?receiver.getId():refuge!=null?refuge.getId():disclosure==null?"":disclosure.market(),
                    row.phase()==Phase.ABOARD?"幸存者在本人舰队":"核对幸存者回执",row.wire(),options));
        }
        return cards;
    }
    String choose(String actor,CareerBoard.Card card,String option) {
        if (cards(actor).stream().noneMatch(actual -> actual.equals(card) && actual.choices().stream().anyMatch(c -> option.equals(c.id()))))
            return "当前执行人、幸存者或接收港已变化";
        String id=card.id().substring(PREFIX.length());
        var row=get(id);
        if (DISCLOSE.equals(option)) {
            var disclosure=disclosure(id,row);
            if (disclosure==null) return "原委托人、回报或幸存者归属已变化";
            transfers.queue(new CareerTransfers.Effect(disclosure.receipt(id),actor,PersonalStoryStanding.KIND,"",
                    row.route()==Route.PATH?disclosure.path():disclosure.church(),1));
            return "已向原委托人披露本人的运输安排";
        }
        if(option.startsWith(OFFER)) {
            String receiver=receivers(actor).stream().filter(player->option.equals(OFFER+CareerBoard.hash(player))).findFirst().orElse(null);
            if(receiver==null || row.phase()!=Phase.ABOARD)return "移交对象已离开";
            handoffs.put(id,new Handoff(UUID.randomUUID().toString(),actor,receiver,"OFFER").wire());
            return "已邀请附近玩家接收幸存者";
        }
        if(ACCEPT.equals(option) || CANCEL.equals(option)) {
            var handoff=Handoff.read(handoffs.get(id));
            if(handoff==null || !"OFFER".equals(handoff.phase()))return "幸存者移交已经变化";
            if(CANCEL.equals(option)){handoffs.remove(id);return "已取消幸存者移交";}
            if(!actor.equals(handoff.receiver()) || !together(handoff.sender(),actor))return "两支舰队尚未会合";
            handoffs.put(id,handoff.at("DEBIT").wire());
            return "已确认移交，等待双方舰队回执";
        }
        if (SHELTER.equals(option)) {
            var refuge = ownedRefuge(row);
            if (refuge == null) return "本人殖民地或停靠状态已变化";
            put(id, new Record(actor, row.route(), row.site(), UUID.randomUUID().toString(), Phase.SHELTERING, refuge.getId(), ""));
            advance(id, null);
            return "已登记殖民地安置，等待本人舰队回执";
        }
        var port=OFFLOAD.equals(option)?receivingPort(row):null;
        if (OFFLOAD.equals(option) && port==null) return "原接收港已变化";
        String rep="";
        if (port!=null && row.route()==Route.PATH && port.getAdmin()!=null) {
            var person=port.getAdmin();
            if (person.getFaction()!=null && port.getFactionId().equals(person.getFaction().getId()))
                rep=PersonalStoryStanding.payload(person,port.getFactionId(),.04f,RepLevel.FRIENDLY);
        }
        var next=new Record(actor,row.route(),row.site(),UUID.randomUUID().toString(),
                port==null?Phase.CHECKING_LOSS:Phase.OFFLOADING,port==null?"":port.getId(),rep==null?"":rep);
        put(id,next);
        advance(id,null);
        return "已登记幸存者处置，等待该玩家的舰队回执";
    }

    private List<String> receivers(String sender) {
        var candidates=new LinkedHashSet<>(CoopGuestMirrorHandle.allCurrent().keySet());
        candidates.add(host);
        return candidates.stream().filter(actor->!sender.equals(actor) && together(sender,actor)).toList();
    }

    private boolean together(String left,String right) {
        var first=ready(left);var second=ready(right);
        return first!=null && second!=null && first!=second && NativeCareerMissions.near(first,second);
    }

    private MarketAPI receivingPort(Record row) {
        if (sector.getEconomy()==null) return null;
        var fleet=ready(row.actor());
        if (fleet==null) return null;
        return sector.getEconomy().getMarketsCopy().stream().filter(market -> port(row.route(),market)
                && dock.test(row.actor(),market.getId()) && NativeCareerMissions.near(fleet,market.getPrimaryEntity())).findFirst().orElse(null);
    }

    private MarketAPI ownedRefuge(Record row) {
        var economy = sector.getEconomy();
        var fleet = ready(row.actor());
        if (economy == null || fleet == null || !StrayFlockRefuge.available(sector)) return null;
        return economy.getMarketsCopy().stream().filter(market -> StrayFlockRefuge.ownedColony(sector, market, row.actor(), host.equals(row.actor()))
                && dock.test(row.actor(), market.getId()) && NativeCareerMissions.near(fleet, market.getPrimaryEntity())).findFirst().orElse(null);
    }

    private StrayFlockReport.Disclosure disclosure(String id,Record row) {
        if (row.phase()!=Phase.ABOARD || sector.getEconomy()==null) return null;
        var offer=StrayFlockReport.disclosure(sector,id);
        if (offer==null || !row.actor().equals(offer.actor())
                || !"APPLIED".equals(transfers.status(CareerBoard.hash(id)+".flock"))
                || transfers.isQueued(offer.receipt(id)) || !dock.test(row.actor(),offer.market())) return null;
        var market=sector.getEconomy().getMarket(offer.market());
        return market!=null && market.isInEconomy() && NativeCareerMissions.near(ready(row.actor()),market.getPrimaryEntity())
                ? offer : null;
    }
    private static boolean port(Route route,MarketAPI market) {
        return market!=null && market.isInEconomy() && !market.isHidden() && market.getSize()>3
                && route.faction.equals(market.getFactionId()) && !market.getMemoryWithoutUpdate().getBoolean("$locrlf_market");
    }

    void advance(Map<String,IntelInfoPlugin> missions) {
        for (String id:List.copyOf(rows.keySet()))
            advance(id,missions.get(id) instanceof LostOutpostCrewReturnLuddicFind mission?mission:null);
    }
    private void advance(String id,LostOutpostCrewReturnLuddicFind mission) {
        var row=get(id);
        if (row==null) return;
        var handoff=Handoff.read(handoffs.get(id));
        if(handoff!=null){advanceHandoff(id,row,handoff);return;}
        switch (row.phase()) {
            case BOARDING -> {
                var token=mission==null?null:settlement(sector,mission);
                var grant=row.effect("board",row.site(),PASSENGERS);
                boolean exact=token!=null && row.site().equals(CoopWorldIdentityRegistry.entityKey(token))
                        && (token.getMarket()==null || !token.getMarket().isPlayerOwned()) && row.actor().equals(owners.get(id));
                if (exact) transfers.queue(grant);
                String result=transfers.status(grant.id());
                if ("REFUSED".equals(result) || !transfers.isQueued(grant.id())) rows.remove(id);
                else if ("REVIEW".equals(result)) put(id,row.with(Phase.REVIEW));
                else if ("APPLIED".equals(result)) {
                    if (!exact) { put(id,row.with(Phase.REFUNDING)); return; }
                    var world=sector.getMemoryWithoutUpdate();
                    token.getMemoryWithoutUpdate().set("$locrl_contacted",true);
                    world.set(LOCRL_LUDDIC_DISCOVERED,true);
                    world.set("$locrlf_foundHeretics",true);
                    mission.checkStageChangesAndTriggers(null,null);
                    token.getMemoryWithoutUpdate().unset(LOCR_LUDDIC);
                    if (!row.route().ethos.isEmpty()) transfers.queue(new CareerTransfers.Effect(row.op()+".flockcrew.ethos",
                            row.actor(),ETHOS,row.route().ethos,"",1));
                    if (!row.rep().isEmpty()) transfers.queue(new CareerTransfers.Effect(row.op()+".storyrep.0",row.actor(),
                            PersonalStoryStanding.KIND,"",row.rep(),1));
                    put(id,row.with(Phase.ABOARD));
                }
            }
            case ABOARD -> { }
            case OFFLOADING -> {
                var payment=row.effect("land",row.port(),-PASSENGERS);
                if (sector.getEconomy()!=null && port(row.route(),sector.getEconomy().getMarket(row.port()))) transfers.queue(payment);
                String result=transfers.status(payment.id());
                if ("REFUSED".equals(result) || !transfers.isQueued(payment.id())) put(id,row.with(Phase.ABOARD));
                else if ("REVIEW".equals(result)) put(id,row.with(Phase.REVIEW));
                else if ("APPLIED".equals(result)) {
                    transfers.queue(new CareerTransfers.Effect(row.op()+".flockcrew.xp",row.actor(),"XP","","",5000));
                    String rep=PersonalStoryStanding.payload(null,row.route().faction,row.route().portRep,RepLevel.FRIENDLY);
                    transfers.queue(new CareerTransfers.Effect(row.op()+".storyrep.1",row.actor(),PersonalStoryStanding.KIND,"",rep,1));
                    if (!row.rep().isEmpty()) transfers.queue(new CareerTransfers.Effect(row.op()+".storyrep.0",row.actor(),
                            PersonalStoryStanding.KIND,"",row.rep(),1));
                    put(id,row.with(Phase.DONE));
                }
            }
            case SHELTERING -> settleRefuge(id, row);
            case SHELTER_REFUND -> {
                var refund = row.effect("shelterRefund", "", PASSENGERS);
                transfers.queue(refund);
                if ("APPLIED".equals(transfers.status(refund.id()))) put(id, row.with(Phase.ABOARD));
                else if (List.of("REFUSED", "REVIEW").contains(transfers.status(refund.id()))) put(id, row.with(Phase.REVIEW));
            }
            case CHECKING_LOSS -> {
                var proof=row.effect("loss","",1);
                transfers.queue(proof);
                switch (transfers.status(proof.id())) {
                    case "APPLIED" -> put(id,row.with(Phase.LOST));
                    case "REFUSED" -> put(id,row.with(Phase.ABOARD));
                    default -> { }
                }
            }
            case REFUNDING -> {
                var debit=row.effect("undo","",-PASSENGERS);
                transfers.queue(debit);
                if ("APPLIED".equals(transfers.status(debit.id()))) rows.remove(id);
                else if (List.of("REFUSED","REVIEW").contains(transfers.status(debit.id()))) put(id,row.with(Phase.REVIEW));
            }
            default -> { }
        }
    }

    private void settleRefuge(String id, Record row) {
        var market = sector.getEconomy() == null ? null : sector.getEconomy().getMarket(row.port());
        var land = row.effect("shelter", row.port(), -PASSENGERS);
        boolean legacyHost = host.equals(row.actor());
        if (StrayFlockRefuge.ownedColony(sector, market, row.actor(), legacyHost)) transfers.queue(land);
        if (!transfers.isQueued(land.id())) { put(id, row.with(Phase.ABOARD)); return; }
        switch (transfers.status(land.id())) {
            case "REFUSED" -> put(id, row.with(Phase.ABOARD));
            case "REVIEW" -> put(id, row.with(Phase.REVIEW));
            case "APPLIED" -> put(id, row.with(StrayFlockRefuge.recordTransport(sector, row.site(), market, row.actor(), legacyHost, row.op())
                    ? Phase.DONE : Phase.SHELTER_REFUND));
            default -> { }
        }
    }

    private void advanceHandoff(String id,Record row,Handoff move) {
        if(row.actor().equals(move.receiver()) && "GRANT".equals(move.phase())
                && "APPLIED".equals(transfers.status(move.effect(row.route(),"handoffIn").id()))) handoffs.remove(id);
        if(row.phase()!=Phase.ABOARD || !row.actor().equals(move.sender()))return;
        switch(move.phase()) {
            case "OFFER" -> { if(!together(move.sender(),move.receiver()))handoffs.remove(id); }
            case "DEBIT" -> {
                var debit=move.effect(row.route(),"handoffOut");
                if(!together(move.sender(),move.receiver()) && !transfers.isQueued(debit.id())){handoffs.remove(id);return;}
                transfers.queue(debit);
                switch(transfers.status(debit.id())) {
                    case "REFUSED" -> handoffs.remove(id);
                    case "REVIEW" -> handoffs.put(id,move.at("REVIEW").wire());
                    case "APPLIED" -> handoffs.put(id,move.at(together(move.sender(),move.receiver())?"GRANT":"REFUND").wire());
                }
            }
            case "GRANT" -> {
                var grant=move.effect(row.route(),"handoffIn");
                if(!together(move.sender(),move.receiver()) && !transfers.isQueued(grant.id())) {
                    handoffs.put(id,move.at("REFUND").wire());return;
                }
                transfers.queue(grant);
                switch(transfers.status(grant.id())) {
                    case "REFUSED" -> handoffs.put(id,move.at("REFUND").wire());
                    case "REVIEW" -> handoffs.put(id,move.at("REVIEW").wire());
                    case "APPLIED" -> {
                        put(id,row.carriedBy(move.receiver()));
                        handoffs.remove(id);
                    }
                }
            }
            case "REFUND" -> {
                var refund=move.effect(row.route(),"handoffRefund");
                transfers.queue(refund);
                switch(transfers.status(refund.id())) {
                    case "APPLIED" -> handoffs.remove(id);
                    case "REFUSED", "REVIEW" -> handoffs.put(id,move.at("REVIEW").wire());
                }
            }
        }
    }

    static boolean validCrew(String id,String route,String witness,int count) {
        try { Route.valueOf(route); } catch (IllegalArgumentException invalid) { return false; }
        if (!id.matches("[a-f0-9-]{36}\\.flockcrew\\.(board|land|shelter|shelterRefund|undo|loss|handoffOut|handoffIn|handoffRefund)")) return false;
        if (id.endsWith(".loss")) return count==1 && witness.isEmpty();
        if (id.endsWith(".undo")) return count==-PASSENGERS && witness.isEmpty();
        if (id.endsWith(".handoffRefund") || id.endsWith(".shelterRefund")) return count==PASSENGERS && witness.isEmpty();
        return !witness.isBlank() && witness.length()<=180 && count==(id.endsWith(".board")||id.endsWith(".handoffIn")?PASSENGERS:-PASSENGERS);
    }
    static boolean validEthos(String id,String trait,String payload,int count) {
        return count==1 && payload.isEmpty() && id.matches("[a-f0-9-]{36}\\.flockcrew\\.ethos")
                && (Route.SECULAR.ethos.equals(trait) || Route.CHURCH.ethos.equals(trait));
    }
    static String applyCrew(CareerTransfers book,CareerTransfers.Effect effect,CampaignFleetAPI fleet) {
        var sector=Global.getSector();
        if (sector==null || fleet==null || fleet!=sector.getPlayerFleet() || fleet.getCargo()==null || fleet.getBattle()!=null) return "WAIT";
        var cargo=fleet.getCargo();
        if (effect.id().endsWith(".loss")) return cargo.getCrew()<PASSENGERS?"APPLIED":"REFUSED";
        var route=Route.valueOf(effect.item());
        var delta=new CareerTransfers.Effect(effect.id()+".balance",effect.player(),"COMMODITY",Commodities.CREW,"",effect.quantity());
        if (!book.hasLocalReceipt(delta.id())) {
            if(effect.id().endsWith(".handoffIn") || effect.id().endsWith(".handoffOut")) {
                var other=CoopGuestMirrorHandle.current(effect.payload());
                if(other==null || other==fleet || other.getBattle()!=null || other.isDespawning() || other.isInHyperspaceTransition()
                        || !NativeCareerMissions.near(fleet,other))return "REFUSED";
                if(effect.quantity()>0 && cargo.getMaxPersonnel()-cargo.getTotalPersonnel()<PASSENGERS)return "REFUSED";
                if(effect.quantity()<0 && cargo.getCrew()<=PASSENGERS)return "REFUSED";
            } else if (effect.id().endsWith(".board")) {
                var sit=CoopWorldIdentityRegistry.resolveEntity(sector,effect.payload());
                var memory=sector.getPlayerMemoryWithoutUpdate();
                boolean eligible=route==Route.SECULAR || memory!=null && (route==Route.PATH?followsPath(memory)
                        :memory.getInt("$luddicAttitudeFaithful")>3 || Factions.LUDDIC_CHURCH.equals(
                        PersonalCommissions.forPlayer(sector,effect.player())) || Factions.LUDDIC_CHURCH.equals(memory.getString("$fcm_faction")));
                if (sit==null || sit!=worldSettlement(sector) || !sit.getMemoryWithoutUpdate().getBoolean(LOCR_LUDDIC)
                        || sit.getMarket()!=null && sit.getMarket().isPlayerOwned() || !NativeCareerMissions.near(fleet,sit) || !eligible
                        || cargo.getMaxPersonnel()-cargo.getTotalPersonnel()<PASSENGERS) return "REFUSED";
            } else if (effect.id().endsWith(".land") || effect.id().endsWith(".shelter")) {
                var dock=CoopAcademyVipDelivery.localDock(sector);
                if (dock==null || !effect.payload().equals(dock.market()) || sector.getEconomy()==null || cargo.getCrew()<=PASSENGERS) return "REFUSED";
                var market = sector.getEconomy().getMarket(dock.market());
                var memory = sector.getMemoryWithoutUpdate();
                boolean eligible = effect.id().endsWith(".shelter") ? StrayFlockRefuge.ownedColony(sector, market, effect.player(),
                        memory != null && !memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) : port(route, market);
                if (!eligible) return "REFUSED";
            }
        }
        return book.apply(effect.player(),delta,fleet);
    }
    private static boolean followsPath(com.fs.starfarer.api.campaign.rules.MemoryAPI memory) {
        int score=memory.getInt("$luddicAttitudePather");
        return score>3 && score>memory.getInt("$luddicAttitudeFaithful") && score>memory.getInt("$luddicAttitudeCynical")
                && score>memory.getInt("$luddicAttitudeAgnostic") && score>=memory.getInt("$luddicAttitudeAtheistic");
    }

    public static boolean guard(SectorAPI sector,SectorEntityToken target,String option) {
        if (sector==null || target==null || option==null || !List.of("locrl_offerTransport","locrl_offerTransportChurch","locrl_offerTransportPath",
                "locrlf_return1","locrlf_return1lie","locrlf_return2").contains(option)) return false;
        var memory=sector.getMemoryWithoutUpdate();
        if (memory==null || !(memory.get(REF) instanceof LostOutpostCrewReturnLuddicFind mission)) return false;
        if (memory.getBoolean(CoopStoryChainGate.GUEST_MEMORY_FLAG)) return true;
        String id=NativeCareerMissions.savedIdentity(sector,mission);
        String owner=id==null?null:CareerBoard.table(sector.getPersistentData(),"owners").get(id);
        String local=(String)sector.getPersistentData().get(coop.seed.CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID);
        return owner!=null && local!=null && !owner.equals(local);
    }
}
