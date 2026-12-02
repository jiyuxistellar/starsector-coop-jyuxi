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
    }

    record Payment(int pledged, int locked, int refundable, int refunded) {}

    private final Map<String, String> rows;
    private final CareerTransfers transfers;
    private final CareerOrderPayments payments;

    CareerOrders(Map<String, Object> data, CareerTransfers transfers) {
        rows = CareerBoard.table(data, "orders");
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
    }

    Order open(String market, String type, String item, String name, int units, int price, String recipient, long now) {
        return open(market, type, item, name, units, price, recipient, Map.of(recipient, units), now);
    }

    Order open(String market, String type, String item, String name, int units, int price, String creator,
               Map<String, Integer> allocations, long now) {
        CareerBoard.word(creator, 160);
        if (!Set.of("SHIP", "WEAPON", "FIGHTER").contains(type) || price < 1 || price > 100_000_000
                || units < 1 || units > 100 || ("SHIP".equals(type) && units != 1) || rows.size() >= 8192) {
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
        boolean refundable = Set.of(FUNDING, REFUNDING, PAYMENT_REVIEW).contains(order.state);
        return payments.read(order.pledges, player, refundable);
    }

    boolean pledge(Order order, String payer, int amount) {
        if (!order.equals(get(order.id)) || !order.canFund() || amount < 1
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
        for (var order : orders()) {
            switch (order.state) {
                case FUNDING -> takePayments(order, now, yard);
                case REFUNDING, PAYMENT_REVIEW -> refund(order);
                case BUILDING -> {
                    if (yard.ready(order.started)) save(order.state(READY, order.started, order.member, order.ship));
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
        return order.claims.contains(player) ? transfers.status(deliveryId(order, player)) : "";
    }

    private void settleDeliveries(Order order) {
        boolean allDelivered = order.claims.size() == order.allocations.size();
        boolean review = false;
        for (String player : order.claims) {
            var effect = delivery(order, player);
            transfers.queue(effect);
            String status = transfers.status(effect.id());
            allDelivered &= "APPLIED".equals(status);
            review |= "REVIEW".equals(status) || "REFUSED".equals(status);
        }
        if (allDelivered) save(order.state(DONE, order.started, order.member, ""));
        else if (review && !DELIVERY_REVIEW.equals(order.state)) {
            save(order.state(DELIVERY_REVIEW, order.started, order.member, order.ship));
        }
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
