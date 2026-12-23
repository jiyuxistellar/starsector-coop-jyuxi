package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.PlayerMarketTransaction;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SubmarketPlugin.TransferAction;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import coop.compat.CoopNexMarketCompat;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.session.CoopSessionState;
import coop.save.CoopDebrisMarket;
import coop.save.CoopDebrisCargo;
import coop.net.CoopReliableTextParts;
import static coop.compat.CoopNexCommandLedger.map;
import coop.util.CoopLog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.LongSupplier;

import static coop.compat.CoopNexCommandLedger.json;

/** Settles a confirmed native checkout against the authoritative cargo and ship roster. */
final class CoopCommodityCheckout {
    private static final String HELD_KIND = "B16_COMMODITY_CHECKOUT";
    private static final String KIND = "COMMODITY_CHECKOUT";
    private static final String LOCAL = "coop.marketCommodityCheckouts.local.v1";
    private static final String HOST = "coop.marketCommodityCheckouts.host.v1";
    private static final int MAX_LINES = 64;
    private static final float MAX_AMOUNT = 100_000_000f;
    private static final int MAX_DETAIL_CHARS = 4 * 1024 * 1024;

    enum State { SUBMIT, ACCEPT, REFUND, REVIEW, UPDATE, RECONCILE }
    enum Change { APPLIED, REFUSED, REVIEW }

    private record Goods(float credits, Map<String, Float> quantities, List<CoopMarketCheckoutShips.Line> ships) {
        Goods {
            int count = quantities.size() + ships.size();
            if (!bounded(credits) || count == 0 || count > MAX_LINES)
                throw new IllegalArgumentException("commodity checkout size");
            for (var line : quantities.entrySet()) {
                if (!line.getKey().matches("(?:(?:FIGHTER_CHIP|WEAPONS):)?[\\w.-]{1,160}")
                        || !bounded(line.getValue()) || line.getValue() == 0f)
                    throw new IllegalArgumentException("commodity checkout line");
            }
            quantities = Map.copyOf(quantities);
            ships = List.copyOf(ships);
        }

        boolean allowedFor(String shop) {
            if (!isPrism(shop)) return quantities.keySet().stream().allMatch(id -> stockKind(id) == CoopMarketSync.ItemKind.COMMODITY);
            return quantities.entrySet().stream().allMatch(row -> stockKind(row.getKey()) != CoopMarketSync.ItemKind.COMMODITY
                    && row.getValue() > 0 && row.getValue() == row.getValue().intValue())
                    && ships.stream().allMatch(CoopMarketCheckoutShips.Line::buying) && credits <= 0f;
        }

        String encode(State state) {
            var entries = new TreeMap<String,String>();
            quantities.forEach((id,amount) -> entries.put(id,Float.toHexString(amount)));
            var data = new LinkedHashMap<String,Object>(Map.of(
                    "state",state.name(),"credits",Float.toHexString(credits),"goods",entries));
            if (!ships.isEmpty()) data.put("ships", ships.stream().map(CoopMarketCheckoutShips.Line::encode).toList());
            return json(data);
        }

        static Goods decode(Map<String,Object> payload) {
            var map = coop.compat.CoopNexCommandLedger.map(payload.get("goods"));
            if (map.size() > MAX_LINES) throw new IllegalArgumentException("commodity checkout lines");
            if (!(payload.getOrDefault("ships", List.of()) instanceof List<?> hulls)
                    || hulls.size() + map.size() > MAX_LINES) throw new IllegalArgumentException("ship checkout lines");
            var goods = new TreeMap<String,Float>();
            map.forEach((id,value) -> goods.put(id,Float.valueOf((String)value)));
            return new Goods(Float.parseFloat((String)payload.get("credits")),goods,
                    hulls.stream().map(CoopMarketCheckoutShips.Line::decode).toList());
        }
    }

    private record Pending(String authority, String market, String shop, Goods goods, State state) {
        String encode() {
            return json(Map.of("host",authority,"market",market,"shop",shop,
                    "body",goods.encode(state)));
        }

        static Pending decode(String raw) {
            var row = CoopJson.parseObject(raw);
            var body = CoopJson.parseObject((String)row.get("body"));
            return new Pending((String)row.get("host"),(String)row.get("market"),(String)row.get("shop"),
                    Goods.decode(body),State.valueOf((String)body.get("state")));
        }
    }

    private record Amount(float before, float after) { }

    private record PrismHistory(MarketAPI market, List<String> before, List<String> after) {
        void set(List<String> history) { CoopNexMarketCompat.applyHistory(market, history); }
    }

    private final CoopMessageTransport service;
    private final CoopSessionState session;
    private final LongSupplier clock;
    private final CoopCampaignMarketRuntime.CampaignPort campaign;
    private final CoopCampaignMarketSession<?> marketSession;
    private final CoopMarketInventory inventory;
    private final CoopStoredShipDetails hulls;
    private long nextRetry, nextHeldRetry;

    CoopCommodityCheckout(CoopMessageTransport service, CoopSessionState session, LongSupplier clock,
                          CoopCampaignMarketRuntime.CampaignPort campaign, CoopCampaignMarketSession<?> marketSession,
                          CoopMarketInventory inventory, CoopStoredShipDetails hulls) {
        this.service = service;
        this.session = session;
        this.clock = clock;
        this.campaign = campaign;
        this.marketSession = marketSession;
        this.inventory = inventory;
        this.hulls = hulls;
    }

    boolean capture(PlayerMarketTransaction transaction, String shop) {
        var sector = Global.getSector();
        if (service.role() != CoopConnectionRole.GUEST || !eligibleShop(shop) || sector == null
                || sector.getPersistentData() == null || sector.getPlayerFleet() == null
                || sector.getPlayerFleet().getCargo() == null) return false;
        String authority = session.remotePlayerId();
        if (authority == null || authority.isBlank()) return false;
        var quantities = new LinkedHashMap<String,Float>();
        if (!collect(transaction.getBought(),quantities,1,shop) || !collect(transaction.getSold(),quantities,-1,shop)) return false;
        quantities.values().removeIf(q -> q == 0f);
        Goods goods;
        try {
            var ships = CoopMarketCheckoutShips.capture(transaction,hulls);
            if (quantities.isEmpty() && ships.isEmpty()) return false;
            goods = new Goods(transaction.getCreditValue(),quantities,ships);
            if (!goods.allowedFor(shop) || goods.encode(State.SUBMIT).length() > MAX_DETAIL_CHARS) return false;
        }
        catch (IllegalArgumentException unavailable) { return false; }
        String id = UUID.randomUUID().toString();
        var pending = new Pending(authority,marketSession.ids().toWire(transaction.getMarket().getId()),shop,goods,State.SUBMIT);
        String order = pending.encode();
        table(sector,LOCAL).put(id,order);
        if (CoopDebrisCargo.localHold(sector.getPersistentData())) {
            try {
                if (ordinary(shop,goods)) CoopDebrisMarket.witness(sector,session.localPlayerId(),session.seedString(),id,order);
            } catch (RuntimeException | LinkageError unavailable) {
                CoopLog.warn(getClass(),"Kept native checkout for evidence review",unavailable);
            }
            return true;
        }
        try {
            submit(id,pending);
        } catch (RuntimeException failure) {
            CoopLog.warn(CoopCommodityCheckout.class,"Could not send commodity checkout; saved for retry",failure);
        }
        return true;
    }

    private boolean collect(CargoAPI cargo, Map<String,Float> quantities, int sign, String shop) {
        if (cargo == null) return true;
        var stocks = cargo.getStacksCopy();
        if (stocks == null) return false;
        for (var stack : stocks) {
            if (stack == null || !bounded(stack.getSize()) || !(stack.getSize() > 0f)) return false;
            var ref = inventory.classify(stack);
            if (ref == null) return false;
            String id;
            if (isPrism(shop) && sign == 1 && ref.kind() == CoopMarketSync.ItemKind.FIGHTER) id = "FIGHTER_CHIP:" + ref.id();
            else if (isPrism(shop) && sign == 1 && ref.kind() == CoopMarketSync.ItemKind.WEAPON) id = "WEAPONS:" + ref.id();
            else if (!isPrism(shop) && ref.kind() == CoopMarketSync.ItemKind.COMMODITY) id = ref.id();
            else return false;
            quantities.merge(id,sign * stack.getSize(),Float::sum);
        }
        return true;
    }

    void tick() {
        if (service.role() != CoopConnectionRole.GUEST || !campaign.active() || !service.isConnected()) return;
        long now = clock.getAsLong();
        var sector = Global.getSector();
        if (sector == null || sector.getPersistentData() == null || !sector.getPersistentData().containsKey(LOCAL)) return;
        if (CoopDebrisCargo.localHold(sector.getPersistentData())) {
            if (now < nextHeldRetry) return;
            try {
                if (retryHeld(sector,now)) nextHeldRetry = now + 2500L;
            } catch (RuntimeException | LinkageError conflict) {
                nextHeldRetry = now + 2500L;
                CoopLog.warn(getClass(),"B16 payment needs the original order and cargo",conflict);
            }
            return;
        }
        if (now < nextRetry) return;
        nextRetry = now + 2500L;
        var pending = table(sector,LOCAL);
        for (var row : List.copyOf(pending.entrySet())) {
            var request = Pending.decode(row.getValue());
            if (!Objects.equals(request.authority(), session.remotePlayerId())) continue;
            if (request.state() == State.SUBMIT) submit(row.getKey(),request);
            else if (request.state() == State.REFUND) restoreGuest(sector,row.getKey(),request);
        }
    }

    private static boolean ordinary(String shop,Goods goods) {
        return (Submarkets.SUBMARKET_OPEN.equals(shop) || Submarkets.SUBMARKET_BLACK.equals(shop))
                && goods.ships().isEmpty() && goods.allowedFor(shop);
    }

    private boolean retryHeld(SectorAPI sector,long now) {
        var rows = table(sector,LOCAL);
        if (rows.size()!=1 || !session.handshakeValidated() || session.peerSessionId()==null) return false;
        var row = rows.entrySet().iterator().next();
        String id = row.getKey();
        var request = Pending.decode(row.getValue());
        if (!Objects.equals(request.authority(),session.remotePlayerId()) || request.state()!=State.SUBMIT
                || !ordinary(request.shop(),request.goods())) return false;
        var data = sector.getPersistentData();
        var decision = CoopDebrisMarket.decision(data);
        if (!decision.isEmpty()) {
            completeHeld(sector,id,request,State.valueOf((String)decision.get("state")),decision);
            return true;
        }
        String body = CoopDebrisMarket.upload(sector,session.localPlayerId(),session.remotePlayerId(),
                session.seedString(),session.sessionId(),session.peerSessionId(),session.localName(),now,id,row.getValue());
        if (body==null) return false;
        var packet = CoopMessages.marketTxn(session.sessionId(),service.nextSeq(),now,request.market(),request.shop(),
                HELD_KIND,id,1,0f,session.localPlayerId(),body);
        return CoopReliableTextParts.send(packet,service::nextSeq,service::send);
    }

    private void submit(String id, Pending request) {
        service.send(message(request.market(),request.shop(),id,session.localPlayerId(),request.goods().encode(State.SUBMIT)));
    }

    boolean receive(CoopMessages.Message msg) {
        var payload = CoopMessages.payload(msg);
        String kind=payload.optionalString("kind","");
        boolean held=HELD_KIND.equals(kind);
        if (!held && !KIND.equals(kind)) return false;
        var sector = Global.getSector();
        if (!campaign.active() || !Objects.equals(msg.sessionId(),session.sessionId())
                || sector == null || sector.getPersistentData() == null) return true;
        try {
            String id = payload.requiredString("itemId"), shop = payload.requiredString("submarketId");
            if (!id.matches("[a-f0-9-]{36}") || !eligibleShop(shop)) return true;
            String actor = payload.requiredString("actingPlayerId");
            String market = marketSession.ids().toLocal(payload.requiredString("marketId"));
            String encoded = payload.requiredString("detail");
            if (encoded.length() > (held?CoopReliableTextParts.MAX_PAYLOAD_BYTES:MAX_DETAIL_CHARS)) return true;
            var body = CoopJson.parseObject(encoded);
            var state = State.valueOf((String)body.get("state"));
            if (held!=(state==State.RECONCILE)) return true;
            if (service.role()==CoopConnectionRole.HOST && state==State.RECONCILE
                    && actor.equals(msg.senderId()) && CoopMarketTransactionReceiver.authenticatedActor(session,actor)) {
                reconcile(sector,market,shop,id,actor,body);
            } else if (service.role() == CoopConnectionRole.HOST && state == State.SUBMIT
                    && actor.equals(msg.senderId()) && CoopMarketTransactionReceiver.authenticatedActor(session,actor)) {
                accept(sector,market,shop,id,actor,Goods.decode(body));
            } else if (service.role() == CoopConnectionRole.GUEST && Objects.equals(session.remotePlayerId(),msg.senderId())) {
                if (state == State.UPDATE && !session.localPlayerId().equals(actor)) {
                    if (marketSession.recordApplied(msg.senderId(),msg.seq())) {
                        var goods = Goods.decode(body);
                        if (goods.ships().isEmpty() && goods.allowedFor(shop)
                                && change(inventory.submarketCargo(market,shop),goods.quantities(),-1f,0f,null,null) == Change.APPLIED)
                            model(market,shop,goods);
                    }
                } else if (state == State.ACCEPT || state == State.REFUND || state == State.REVIEW) {
                    if (body.containsKey("binding")) {
                        if (session.localPlayerId().equals(actor) && service.isConnected()
                                && session.handshakeValidated() && session.peerSessionId()!=null
                                && session.peerSessionId().equals(body.get("lease"))
                                && CoopDebrisCargo.localHold(sector.getPersistentData())) {
                            String raw = table(sector,LOCAL).get(id);
                            if (raw==null) return true;
                            var request = Pending.decode(raw);
                            if (shop.equals(request.shop()) && market.equals(marketSession.ids().toLocal(request.market())))
                                completeHeld(sector,id,request,state,body);
                        }
                        return true;
                    }
                    String history = body.get("prismHistory") instanceof String saved ? saved : null;
                    finish(sector,market,shop,id,actor,state,history);
                }
            }
        } catch (RuntimeException | LinkageError invalid) {
            CoopLog.warn(CoopCommodityCheckout.class, "Could not reconcile a commodity checkout", invalid);
        }
        return true;
    }

    private void completeHeld(SectorAPI sector,String id,Pending request,State state,Map<String,Object> decision) {
        String actor = session.localPlayerId();
        String receipt = CoopHeldCheckout.receipt(decision,state,id,actor,request.encode());
        if (state==State.REVIEW) {
            CoopDebrisMarket.review(sector,actor,id,receipt);
            return;
        }
        if (state!=State.ACCEPT && state!=State.REFUND) return;
        CoopDebrisMarket.finish(sector,actor,session.remotePlayerId(),session.seedString(),id,receipt,decision,state==State.ACCEPT,
                () -> coop.career.CareerTradeReceipts.checkout(sector,actor,id,marketSession.ids().toLocal(request.market()),
                        request.shop(),request.goods().credits(),request.goods().quantities(),Map.of()));
        if (sector.getCampaignUI()!=null) sector.getCampaignUI().addMessage(state==State.ACCEPT
                ? "原市场订单已结算，打捞货单已恢复。" : "房主未成交，已按原单退回货物与信用点。打捞货单已恢复。");
    }

    private void answer(String market,String shop,String id,String actor,CoopHeldCheckout journal,String lease,State outcome) {
        service.sendToPeerIfConnected(actor,message(market,shop,id,actor,journal.answer(lease,outcome)));
    }

    private void reconcile(SectorAPI sector,String market,String shop,String id,String actor,Map<String,Object> body) {
        var peer = session.peerRegistry().find(actor).orElseThrow();
        String lease = peer.peerSessionId();
        if (peer.status()!=coop.session.CoopPeerSessionRegistry.Status.CONNECTED || !service.isPeerConnected(actor)
                || lease==null || !lease.equals(body.get("lease")) || !peer.seedString().equals(session.seedString())) return;
        String raw = (String)map(body.get("native")).get("order");
        if (raw.length()>MAX_DETAIL_CHARS) return;
        var request = Pending.decode(raw);
        var goods = request.goods();
        if (!session.localPlayerId().equals(request.authority()) || !market.equals(marketSession.ids().toLocal(request.market()))
                || !shop.equals(request.shop()) || !ordinary(shop,goods) || request.state()!=State.SUBMIT
                || !request.encode().equals(raw)) return;
        var data = sector.getPersistentData();
        var receipts = table(sector,HOST);
        var journal = new CoopHeldCheckout(receipts,actor,id,market,shop,body);
        if (!journal.current(data,peer.seedString())) return;
        State replay = journal.replay(data);
        if (replay!=null) {
            answer(market,shop,id,actor,journal,lease,replay);
            return;
        }
        var upload = CoopDebrisMarket.verify(data,actor,session.sessionId(),peer.seedString(),id,raw,body);
        var dock = inventory.findMarket(market);
        if (dock==null || !dock.isInEconomy()) return;
        var shelf = inventory.submarketCargo(dock,shop);
        if (shelf==null || !lease.equals(session.peerRegistry().peerSessionId(actor))) return;
        var outcome = journal.settle(data,shelf,goods.quantities(),upload,() -> settle(shelf,goods,actor,null));
        if (outcome==State.ACCEPT) {
            model(market,shop,goods);
            campaign.trade(actor,market,(long)goods.credits());
            publishStockChanges(sector,null,market,shop,id,actor,new Goods(0f,goods.quantities(),List.of()));
        }
        answer(market,shop,id,actor,journal,lease,outcome);
    }

    private void accept(SectorAPI sector, String market, String shop, String id, String actor, Goods goods) {
        String key = actor + '/' + id;
        var receipts = table(sector,HOST);
        String signature = json(List.of(market,shop,goods.encode(State.SUBMIT)));
        var prior = receipts.get(key);
        if (prior != null) {
            var saved = CoopJson.parseObject(prior);
            if (signature.equals(saved.get("signature"))) result(market,shop,id,actor,State.valueOf((String)saved.get("state")));
            return;
        }
        if (coop.save.CoopDebrisFence.busy(sector.getPersistentData(),actor)) return;
        var dock = inventory.findMarket(market);
        var cargo = dock == null || !dock.isInEconomy() || !goods.allowedFor(shop) ? null : inventory.submarketCargo(dock,shop);
        var military = Submarkets.GENERIC_MILITARY.equals(shop) && cargo != null ? dock.getSubmarket(shop) : null;
        if (Submarkets.GENERIC_MILITARY.equals(shop) && !hasMilitaryPermission(sector, military, actor, goods)) {
            cargo = null;
        }
        State state = switch (settle(cargo,goods,actor,isPrism(shop) ? dock : null)) {
            case APPLIED -> State.ACCEPT;
            case REFUSED -> State.REFUND;
            case REVIEW -> State.REVIEW;
        };
        receipts.put(key,json(Map.of("signature",signature,"state",state.name())));
        result(market,shop,id,actor,state);
        if (state == State.ACCEPT) {
            model(market,shop,goods);
            for (var ship : goods.ships()) marketSession.sync().applyTransaction(shipDelta(market,shop,actor,ship));
            campaign.trade(actor,market,(long)goods.credits());
            publishStockChanges(sector,military,market,shop,id,actor,goods);
        }
    }

    private Change settle(CargoAPI cargo, Goods goods, String actor, MarketAPI prism) {
        if (cargo == null) return Change.REFUSED;
        CoopMarketCheckoutShips.Change ships = null;
        if (!goods.ships().isEmpty()) {
            try {
                ships = prepareShips(inventory.mothballedShips(cargo),goods,actor,false);
            } catch (RuntimeException | LinkageError unavailable) {
                CoopLog.info(CoopCommodityCheckout.class, "Native market hull could not be settled for " + actor
                        + " (" + unavailable.getMessage() + ")");
                return Change.REFUSED;
            }
        }
        PrismHistory history = null;
        if (prism != null) {
            try {
                var before = CoopNexMarketCompat.decodeHistory(CoopNexMarketCompat.captureHistory(prism));
                var after = new TreeSet<>(before);
                goods.quantities().keySet().stream().filter(id -> stockKind(id) == CoopMarketSync.ItemKind.FIGHTER)
                        .map(CoopCommodityCheckout::stockId).forEach(after::add);
                if (ships != null) for (var hull : ships.removed()) after.add(hull.getHullSpec().getBaseHullId());
                history = new PrismHistory(prism,before,List.copyOf(after));
            } catch (RuntimeException | LinkageError unavailable) {
                CoopLog.warn(CoopCommodityCheckout.class,"Could not read the original Prism purchase history",unavailable);
                return Change.REFUSED;
            }
        }
        return change(cargo,goods.quantities(),-1f,0f,ships,history);
    }

    private boolean hasMilitaryPermission(SectorAPI sector, SubmarketAPI shop, String actor, Goods goods) {
        try {
            var access = CoopMilitaryMarketAccess.forActor(sector, shop, actor);
            return access != null && goods.quantities().entrySet().stream().allMatch(line ->
                    access.permitsCommodity(line.getKey(), line.getValue() > 0f
                            ? TransferAction.PLAYER_BUY : TransferAction.PLAYER_SELL))
                    && goods.ships().stream().allMatch(ship -> access.permits(CoopMarketSync.ItemKind.SHIP,
                            ship.wireId(actor),ship.quantity(),ship.wireDetail(actor),session.localPlayerId(),inventory,hulls));
        } catch (RuntimeException | LinkageError unavailable) {
            CoopLog.warn(CoopCommodityCheckout.class, "Could not check the buyer's military market permission", unavailable);
            return false;
        }
    }

    private void publishStockChanges(SectorAPI sector, SubmarketAPI military, String market, String shop,
                                     String id, String actor, Goods goods) {
        var shared = military == null && !isPrism(shop) && !goods.quantities().isEmpty()
                ? message(market,shop,id,actor,new Goods(goods.credits(),goods.quantities(),List.of()).encode(State.UPDATE)) : null;
        for (var peer : session.peerRegistry().snapshot()) {
            String player = peer.playerId();
            if (actor.equals(player) || !CoopMarketTransactionReceiver.authenticatedActor(session,player)) continue;
            if (military == null) {
                if (shared != null) service.sendToPeerIfConnected(player,shared);
                if (isPrism(shop)) goods.quantities().forEach((line,qty) -> service.sendToPeerIfConnected(player,
                        CoopMessages.marketTxn(session.sessionId(),service.nextSeq(),clock.getAsLong(),
                                marketSession.ids().toWire(market),shop,stockKind(line).name(),stockId(line),
                                qty.intValue(),0f,actor,"")));
                publishShips(market,shop,actor,goods,player,null);
            } else {
                var access = CoopMilitaryMarketAccess.forActor(sector,military,player);
                if (access == null) continue;
                var visible = new LinkedHashMap<String,Float>();
                goods.quantities().forEach((item,amount) -> {
                    if (access.permitsCommodity(item,TransferAction.PLAYER_BUY)) visible.put(item,amount);
                });
                if (!visible.isEmpty()) {
                    var update = new Goods(0f,visible,List.of());
                    service.sendToPeerIfConnected(player,message(market,shop,id,actor,update.encode(State.UPDATE)));
                }
                publishShips(market,shop,actor,goods,player,access);
            }
        }
    }

    private void publishShips(String market, String shop, String actor, Goods goods,
                              String player, CoopMilitaryMarketAccess access) {
        for (var ship : goods.ships()) {
            var delta = shipDelta(market,shop,actor,ship);
            if (access != null && !ship.buying() && !access.permits(delta.kind(),delta.itemId(),1,"",
                    session.localPlayerId(),inventory,hulls)) continue;
            var message = CoopMessages.marketTxn(session.sessionId(),service.nextSeq(),clock.getAsLong(),
                    marketSession.ids().toWire(market),shop,delta.kind().name(),delta.itemId(),delta.qty(),0f,actor,delta.detail());
            service.sendToPeerIfConnected(player,message);
        }
    }

    private static CoopMarketSync.Transaction shipDelta(String market, String shop, String actor,
                                                         CoopMarketCheckoutShips.Line ship) {
        return new CoopMarketSync.Transaction(market,shop,CoopMarketSync.ItemKind.SHIP,
                ship.wireId(actor),ship.quantity(),0f,ship.wireDetail(actor));
    }

    private void result(String market, String shop, String id, String actor, State state) {
        var body = new LinkedHashMap<String,String>();
        body.put("state",state.name());
        if (isPrism(shop)) {
            try {
                var dock = inventory.findMarket(market);
                if (CoopNexMarketCompat.prism(dock) != null) body.put("prismHistory",CoopNexMarketCompat.captureHistory(dock));
            } catch (RuntimeException | LinkageError unavailable) {
                CoopLog.warn(CoopCommodityCheckout.class,"Could not echo the canonical Prism purchase history",unavailable);
            }
        }
        service.sendToPeerIfConnected(actor,message(market,shop,id,actor,json(body)));
    }

    private void finish(SectorAPI sector, String market, String shop, String id, String actor, State state, String history) {
        if (!session.localPlayerId().equals(actor)) return;
        if (coop.save.CoopDebrisCargo.localHold(sector.getPersistentData())) return;
        var pending = table(sector,LOCAL);
        var raw = pending.get(id);
        if (raw == null) return;
        var request = Pending.decode(raw);
        if (!Objects.equals(request.authority(),session.remotePlayerId()) || !request.shop().equals(shop)
                || !marketSession.ids().toLocal(request.market()).equals(market)) return;
        if (isPrism(shop) && history != null) {
            try {
                var dock = inventory.findMarket(market);
                if (CoopNexMarketCompat.prism(dock) != null)
                    CoopNexMarketCompat.applyHistory(dock,CoopNexMarketCompat.decodeHistory(history));
            } catch (RuntimeException | LinkageError unavailable) {
                CoopLog.warn(CoopCommodityCheckout.class,"Could not apply the canonical Prism purchase history",unavailable);
            }
        }
        if (state == State.ACCEPT) {
            if (request.state() != State.SUBMIT) return;
            var ships = new LinkedHashMap<String,Integer>();
            request.goods().ships().forEach(ship -> ships.put(ship.id(),ship.quantity()));
            coop.career.CareerTradeReceipts.checkout(sector,actor,id,market,shop,request.goods().credits(),request.goods().quantities(),ships);
            pending.remove(id);
        } else {
            if (request.state() == State.REVIEW) return;
            var decision = new Pending(request.authority(),request.market(),request.shop(),request.goods(),state);
            pending.put(id,decision.encode());
            if (state == State.REFUND) restoreGuest(sector,id,decision);
            else if (sector.getCampaignUI() != null) sector.getCampaignUI().addMessage("本次市场交易需核对库存，交易记录已保留。");
        }
    }

    private void restoreGuest(SectorAPI sector, String id, Pending request) {
        var fleet = sector.getPlayerFleet();
        if (fleet == null) return;
        var goods = request.goods();
        CoopMarketCheckoutShips.Change ships = null;
        if (!goods.ships().isEmpty()) {
            if (Global.getCurrentState() == com.fs.starfarer.api.GameState.COMBAT) return;
            try {
                ships = prepareShips(fleet.getFleetData(),goods,session.localPlayerId(),true);
            } catch (RuntimeException | LinkageError unavailable) {
                CoopLog.warn(CoopCommodityCheckout.class, "Could not return the original market hulls", unavailable);
                return;
            }
        }
        if (coop.save.CoopDebrisCargo.localHold(sector.getPersistentData())) return;
        var pending = table(sector,LOCAL);
        var outcome = change(fleet.getCargo(),goods.quantities(),-1f,-goods.credits(),ships,null);
        if (outcome == Change.REVIEW)
            pending.put(id,new Pending(request.authority(),request.market(),request.shop(),request.goods(),State.REVIEW).encode());
        if (outcome != Change.APPLIED) return;
        pending.remove(id);
        coop.save.CoopGuestFleetImage.recordCargoChange(sector,session.localPlayerId());
        var ui = sector.getCampaignUI();
        if (ui != null) {
            if (!goods.ships().isEmpty()) ui.addMessage("舰船库存已变化，已退回本次舰船、货物与信用点。");
            else ui.addMessage(Submarkets.GENERIC_MILITARY.equals(request.shop())
                    ? "军市库存或交易权限已变化，已退回本次货物与信用点。"
                    : "该批商品库存已变化，已退回本次货物与信用点。");
        }
    }

    private CoopMarketCheckoutShips.Change prepareShips(FleetDataAPI roster, Goods goods, String actor, boolean refund) {
        return CoopMarketCheckoutShips.prepare(goods.ships(),roster,hulls,session.localPlayerId(),actor,refund);
    }

    private Change change(CargoAPI cargo, Map<String,Float> quantities, float sign, float creditDelta,
                          CoopMarketCheckoutShips.Change ships, PrismHistory history) {
        if (cargo == null || creditDelta != 0f && cargo.getCredits() == null) return Change.REFUSED;
        var amounts = new LinkedHashMap<String,Amount>();
        for (var line : quantities.entrySet()) {
            float before = count(cargo,line.getKey());
            float after = before + line.getValue() * sign;
            if (!Float.isFinite(before) || !Float.isFinite(after) || after < 0f || close(before,after)) return Change.REFUSED;
            amounts.put(line.getKey(),new Amount(before,after));
        }
        var wallet = creditDelta == 0f ? null : cargo.getCredits();
        float beforeCredits = wallet == null ? 0f : wallet.get(), afterCredits = beforeCredits + creditDelta;
        if (!Float.isFinite(beforeCredits) || !Float.isFinite(afterCredits) || afterCredits < 0f
                || wallet != null && afterCredits == beforeCredits) return Change.REFUSED;
        campaign.begin();
        try {
            for (var row : amounts.entrySet()) {
                set(cargo,row.getKey(),row.getValue().after());
                if (!close(count(cargo,row.getKey()),row.getValue().after())) throw new IllegalStateException("native checkout quantity");
            }
            if (ships != null) ships.apply();
            if (wallet != null) {
                wallet.set(afterCredits);
                if (wallet.get() != afterCredits) throw new IllegalStateException("native checkout wallet write");
            }
            if (history != null) history.set(history.after());
            return Change.APPLIED;
        } catch (RuntimeException | LinkageError failure) {
            try {
                amounts.forEach((item,amount) -> set(cargo,item,amount.before()));
                if (wallet != null) wallet.set(beforeCredits);
                if (ships != null) ships.restore();
                if (history != null) history.set(history.before());
                if (amounts.entrySet().stream().allMatch(row -> close(count(cargo,row.getKey()),row.getValue().before()))
                        && (wallet == null || wallet.get() == beforeCredits)) return Change.REFUSED;
            } catch (RuntimeException | LinkageError restoreFailure) {
                failure.addSuppressed(restoreFailure);
            }
            CoopLog.warn(CoopCommodityCheckout.class,"Native market checkout requires stock reconciliation",failure);
            return Change.REVIEW;
        } finally { campaign.end(); }
    }

    private static void set(CargoAPI cargo, String id, float amount) {
        float delta = amount - count(cargo,id);
        var kind = stockKind(id);
        if (kind != CoopMarketSync.ItemKind.COMMODITY) {
            if (delta != 0f) CoopMarketCargoItems.transaction(cargo,kind,stockId(id),-(int)delta);
        } else if (delta > 0f) cargo.addCommodity(id,delta);
        else if (delta < 0f) cargo.removeCommodity(id,-delta);
    }

    private static float count(CargoAPI cargo, String id) {
        return switch (stockKind(id)) {
            case FIGHTER -> cargo.getNumFighters(stockId(id));
            case WEAPON -> cargo.getNumWeapons(stockId(id));
            default -> cargo.getCommodityQuantity(id);
        };
    }

    private static CoopMarketSync.ItemKind stockKind(String id) {
        if (id.startsWith("FIGHTER_CHIP:")) return CoopMarketSync.ItemKind.FIGHTER;
        if (id.startsWith("WEAPONS:")) return CoopMarketSync.ItemKind.WEAPON;
        return CoopMarketSync.ItemKind.COMMODITY;
    }

    private static String stockId(String id) { return id.substring(id.indexOf(':') + 1); }

    private void model(String market, String shop, Goods goods) {
        goods.quantities().forEach((item,amount) -> marketSession.sync().applyTransaction(new CoopMarketSync.Transaction(
                market,shop,stockKind(item),stockId(item),Math.round(amount),0f)));
    }

    private CoopMessages.Message message(String market, String shop, String id, String actor, String body) {
        return CoopMessages.marketTxn(session.sessionId(),service.nextSeq(),clock.getAsLong(),
                marketSession.ids().toWire(market),shop,KIND,id,1,0f,actor,body);
    }

    private static boolean eligibleShop(String shop) {
        return Submarkets.SUBMARKET_OPEN.equals(shop) || Submarkets.SUBMARKET_BLACK.equals(shop)
                || Submarkets.GENERIC_MILITARY.equals(shop) || isPrism(shop);
    }

    private static boolean isPrism(String shop) { return CoopNexMarketCompat.PRISM_ID.equals(shop); }

    private static boolean bounded(float value) { return Float.isFinite(value) && Math.abs(value) <= MAX_AMOUNT; }
    private static boolean close(float a, float b) { return Math.abs(a-b) <= .0001f; }

    @SuppressWarnings("unchecked") private static Map<String,String> table(SectorAPI sector, String key) {
        return (Map<String,String>)sector.getPersistentData().computeIfAbsent(key,ignored -> new LinkedHashMap<String,String>());
    }
}
