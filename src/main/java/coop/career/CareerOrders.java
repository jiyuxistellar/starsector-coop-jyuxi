package coop.career;

import coop.career.CareerOrderPayments.Pledge;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import java.util.*;

/** Immutable production allocations and independently recoverable payment and delivery legs. */
final class CareerOrders {
    private static final String FUNDING = "认购中";
    private static final String REFUNDING = "退款中";
    private static final String REFUNDED = "已退款";
    private static final String PAYMENT_REVIEW = "须核对扣款";
    private static final String BUILDING = "生产中";
    private static final String READY = "待领取";
    private static final String DELIVERING = "交付中";
    private static final String DONE = "已交付";
    private static final String DELIVERY_REVIEW = "须核对交付";

    static final class PendingPurchase extends RuntimeException {}
    static final class UncertainPurchase extends RuntimeException {
        UncertainPurchase(Throwable cause){super("native contact acceptance requires readback",cause);}
    }
    private static final String PURCHASE_REVIEW="须核对原单舰体";
    record Manifest(String member, String ship) {}

    record Order(String id, String market, String type, String item, String name, int units, int price,
                 String creator, Map<String, Integer> allocations, Set<String> claims, String state,
                 long created, long started, List<Pledge> pledges, String member, String ship) {
        Order {
            allocations = Collections.unmodifiableMap(new TreeMap<>(allocations));
            claims = Collections.unmodifiableSet(new TreeSet<>(claims));
            pledges = List.copyOf(pledges);
            if (allocations.isEmpty() || allocations.size() > 8
                    || allocations.values().stream().anyMatch(amount -> amount <= 0 || amount > 100)
                    || allocations.values().stream().mapToInt(Integer::intValue).sum() != units
                    || !allocations.keySet().containsAll(claims)) {
                throw new IllegalArgumentException("order allocation");
            }
            allocations.keySet().forEach(player -> CareerBoard.word(player, 160));
        }

        Order state(String value, long startTime, String memberId, String shipData) {
            return new Order(id, market, type, item, name, units, price, creator, allocations, claims, value,
                    created, startTime, pledges, memberId, shipData);
        }

        Order withPledges(List<Pledge> value) {
            return new Order(id, market, type, item, name, units, price, creator, allocations, claims, state,
                    created, started, value, member, ship);
        }

        Order withClaim(String player) {
            var next = new TreeSet<>(claims);
            next.add(player);
            return new Order(id, market, type, item, name, units, price, creator, allocations, next, DELIVERING,
                    created, started, pledges, member, ship);
        }

        Map<String, Object> wire() {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", id);
            row.put("market", market);
            row.put("type", type);
            row.put("item", item);
            row.put("name", name);
            row.put("units", units);
            row.put("price", price);
            row.put("creator", creator);
            row.put("allocations", allocations);
            row.put("claims", List.copyOf(claims));
            row.put("state", state);
            row.put("created", created);
            row.put("started", started);
            row.put("pledges", pledges.stream().map(Pledge::wire).toList());
            row.put("member", member);
            row.put("ship", ship);
            return row;
        }

        static Order parse(String raw) {
            var row = CoopJson.parseObject(raw);
            var pledges = ((List<?>) row.get("pledges")).stream().map(Pledge::read).toList();
            int units = Math.toIntExact((Long) row.get("units"));
            String state = (String) row.get("state");
            String creator;
            Map<String, Integer> allocations = new TreeMap<>();
            Set<String> claims = new TreeSet<>();
            if (row.containsKey("allocations")) {
                creator = (String) row.get("creator");
                CoopNexCommandLedger.map(row.get("allocations")).forEach(
                        (player, amount) -> allocations.put(player, Math.toIntExact(((Number) amount).longValue())));
                for (Object claim : (List<?>) row.get("claims")) {
                    claims.add((String) claim);
                }
            } else {
                creator = (String) row.get("recipient");
                allocations.put(creator, units);
                if (Set.of(DELIVERING, DONE, DELIVERY_REVIEW).contains(state)) claims.add(creator);
            }
            return new Order((String) row.get("id"), (String) row.get("market"), (String) row.get("type"),
                    (String) row.get("item"), (String) row.get("name"), units, Math.toIntExact((Long) row.get("price")),
                    creator, allocations, claims, state, (Long) row.get("created"), (Long) row.get("started"),
                    pledges, (String) row.get("member"), (String) row.get("ship"));
        }

        boolean canFund() {
            return FUNDING.equals(state);
        }

        boolean canClaim(String player) {
            return (READY.equals(state) || DELIVERING.equals(state) || DELIVERY_REVIEW.equals(state))
                    && allocations.containsKey(player) && !claims.contains(player);
        }
    }

    interface Yard {
        Manifest produce(Order order);
        boolean ready(long start);
        default boolean failed(Order order){return false;}
        default boolean ready(Order order){return ready(order.started());}
    }

    record Payment(int pledged, int locked, int refundable, int refunded) {}

    private static final Set<String> PROCESSING=Set.of(FUNDING,PURCHASE_REVIEW,REFUNDING,PAYMENT_REVIEW,BUILDING,DELIVERING,DELIVERY_REVIEW);
    private final Map<String, String> rows;
    private final Set<String> processing=new LinkedHashSet<>();
    private final CareerTransfers transfers;
    private final CareerOrderPayments payments;

    CareerOrders(Map<String, Object> data, CareerTransfers transfers) {
        rows = CareerBoard.table(data, "orders");
        rows.forEach((id,raw)->{if (PROCESSING.contains(Order.parse(raw).state)) processing.add(id);});
        this.transfers = transfers;
        payments = new CareerOrderPayments(transfers);
    }

    List<Order> orders() {
        return rows.values().stream().map(Order::parse).toList();
    }

    Order get(String id) {
        String raw = rows.get(id);
        return raw == null ? null : Order.parse(raw);
    }

    private void save(Order order) {
        rows.put(order.id, CoopNexCommandLedger.json(order.wire()));
        if (PROCESSING.contains(order.state)) processing.add(order.id);
        else processing.remove(order.id);
    }

    Order open(String market, String type, String item, String name, int units, int price, String recipient, long now) {
        return open(market, type, item, name, units, price, recipient, Map.of(recipient, units), now);
    }

    Order open(String market, String type, String item, String name, int units, int price, String creator,
               Map<String, Integer> allocations, long now) {
        CareerBoard.word(creator, 160);
        if (!Set.of("SHIP", "WEAPON", "FIGHTER",ContactProduction.BATCH).contains(type) || price < 1 || price > 100_000_000
                || units < 1 || units > 100 || (("SHIP".equals(type) || ContactProduction.BATCH.equals(type)) && units != 1)) {
            throw new IllegalArgumentException("order bounds");
        }
        var order = new Order(UUID.randomUUID().toString(), market, type, item, name, units, price, creator,
                allocations, Set.of(), FUNDING, now, 0, List.of(), "", "");
        save(order);
        return order;
    }

    int reserved(Order order) {
        return CareerOrderPayments.total(order.pledges);
    }

    Payment payment(Order order, String player) {
        if (!CareerOrderPayments.bound(order.id,order.price,order.pledges)) return new Payment(0,0,0,0);
        boolean refundable = Set.of(FUNDING, REFUNDING, PAYMENT_REVIEW).contains(order.state);
        return payments.read(order.pledges, player, refundable);
    }

    boolean pledge(Order order, String payer, int amount) {
        if (!order.equals(get(order.id)) || !order.canFund() || payer==null || payer.isBlank() || amount < 1
                || !CareerOrderPayments.bound(order.id,order.price,order.pledges)
                || amount > order.price - reserved(order) || order.pledges.size() >= 32) return false;
        String id = order.id + "." + order.pledges.size();
        var next = new ArrayList<>(order.pledges);
        next.add(new Pledge(payer, amount, id));
        save(order.withPledges(next));
        return true;
    }

    void cancel(Order order, String player) {
        if (order.equals(get(order.id)) && order.canFund() && order.creator.equals(player)) {
            save(order.state(REFUNDING, 0, "", ""));
        }
    }

    void advance(long now, Yard yard) {
        for (String id : List.copyOf(processing)) {
            var order=get(id);
            if (order==null) continue;
            if (!id.equals(order.id)) continue;
            if (!CareerOrderPayments.bound(id,order.price,order.pledges)) {
                if (!PAYMENT_REVIEW.equals(order.state)) save(order.state(PAYMENT_REVIEW,order.started,order.member,order.ship));
                continue;
            }
            switch (order.state) {
                case FUNDING, PURCHASE_REVIEW -> takePayments(order, now, yard);
                case REFUNDING, PAYMENT_REVIEW -> refund(order);
                case BUILDING -> {
                    if(yard.failed(order))save(order.state("原生生产失败",order.started,"",""));
                    else if (yard.ready(order)) save(order.state(READY, order.started, order.member, order.ship));
                }
                case DELIVERING, DELIVERY_REVIEW -> settleDeliveries(order);
                default -> { }
            }
        }
    }

    private void takePayments(Order order, long now, Yard yard) {
        switch (payments.debit(order.pledges, order.price)) {
            case REFUND -> save(order.state(REFUNDING, 0, "", ""));
            case PAID -> {
                // Native production first materializes an isolated manifest.
                try {
                    var manifest = yard.produce(order);
                    save(order.state(BUILDING, now, manifest.member, manifest.ship));
                } catch (PendingPurchase pending) {
                    return;
                } catch (UncertainPurchase incomplete) {
                    if(!PURCHASE_REVIEW.equals(order.state))save(order.state(PURCHASE_REVIEW,now,"",""));
                } catch (RuntimeException | LinkageError failure) {
                    save(order.state(REFUNDING, 0, "", ""));
                }
            }
            case WAITING -> { }
        }
    }

    private void refund(Order order) {
        String outcome = switch (payments.refund(order.pledges)) {
            case WAITING -> order.state;
            case REVIEW -> PAYMENT_REVIEW;
            case DONE -> REFUNDED;
        };
        if (!outcome.equals(order.state)) save(order.state(outcome, 0, "", ""));
    }

    void collect(Order order, String player) {
        if (order.equals(get(order.id)) && order.canClaim(player)) save(order.withClaim(player));
    }

    String receipt(Order order, String player) {
        if (!order.allocations.containsKey(player)) return "";
        if (DONE.equals(order.state)) return "APPLIED";
        if(!order.claims.contains(player))return "";
        if(ContactProduction.BATCH.equals(order.type))return batchStatus(order,player,false);
        return transfers.status(deliveryId(order, player));
    }

    private void settleDeliveries(Order order) {
        boolean allDelivered = order.claims.size() == order.allocations.size();
        boolean review = false;
        for (String player : order.claims) {
            String status;
            if(ContactProduction.BATCH.equals(order.type))status=batchStatus(order,player,true);
            else{
                var effect = delivery(order, player);
                transfers.queue(effect);
                status = transfers.status(effect.id());
            }
            allDelivered &= "APPLIED".equals(status);
            review |= "REVIEW".equals(status) || "REFUSED".equals(status);
        }
        if (allDelivered) save(order.state(DONE, order.started, order.member, ""));
        else if (review && !DELIVERY_REVIEW.equals(order.state)) {
            save(order.state(DELIVERY_REVIEW, order.started, order.member, order.ship));
        }
    }

    private String batchStatus(Order order,String player,boolean send) {
        try {
            var rows=(List<?>)CoopJson.parseObject(order.ship).get("lines");
            if(rows==null || rows.isEmpty())return "REVIEW";
            var lines=new ArrayList<CareerTransfers.Effect>();
            for(Object raw:rows){
                var e=CareerTransfers.Effect.parse(CoopNexCommandLedger.map(raw));
                if(!player.equals(e.player()) || !(e.id().equals(order.id+".line."+lines.size()) || e.kind().equals(ContactProduction.STORAGE)
                        && e.id().equals(order.id+".storage") && lines.size()==rows.size()-1))return "REVIEW";
                lines.add(e);
            }
            boolean done=true,review=false;
            for(var e:lines){
                if(send)transfers.queue(e);
                String state=transfers.status(e.id());done &= "APPLIED".equals(state);
                review |= "REVIEW".equals(state) || "REFUSED".equals(state);
            }
            return done?"APPLIED":review?"REVIEW":"PENDING";
        }catch(RuntimeException invalid){return "REVIEW";}
    }

    private static String deliveryId(Order order, String player) {
        // Single-recipient archives may already have queued this exact effect.
        return order.id + ".delivery" + (order.allocations.size() == 1 ? "" : "." + CareerBoard.hash(player));
    }

    private static CareerTransfers.Effect delivery(Order order, String player) {
        return new CareerTransfers.Effect(deliveryId(order, player), player, order.type,
                order.type.equals("SHIP") ? order.member : order.item, order.ship, order.allocations.get(player));
    }
}
