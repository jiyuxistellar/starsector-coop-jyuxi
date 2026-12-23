package coop.rewards;

import com.fs.starfarer.api.Global;
import coop.rewards.CoopD11AHRewardAuthorityTest.End;
import coop.rewards.CoopD11AHRewardAuthorityTest.Party;

import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;

/** Drives the native result reader and the real mission grant handlers through four offline seats. */
public final class NativeMissionRewardFixture implements AutoCloseable {
    private record Packet(End from, String to, CoopRewardJson.ObjectValue body) { }

    private final Party party;
    private final Map<String, End> seats = new LinkedHashMap<>();
    private final Map<End, CoopSharedMissionRewards> controllers = new LinkedHashMap<>();
    private final ArrayDeque<Packet> wire = new ArrayDeque<>();
    private final Consumer<String> use;
    private long time;

    public NativeMissionRewardFixture(Consumer<String> use) {
        var previous = Global.getSector();
        this.use = use;
        party = new Party();
        Global.setSector(previous);
        seats.put("H", party.host);
        seats.put("A", party.a);
        seats.put("B", party.b);
        seats.put("C", party.c);
        seats.forEach((seat, end) -> {
            if (end != party.host) party.host.session.peerRegistry().recordSeedLock(end.id(), 123, "seed", "fp");
            reconnect(seat);
        });
    }

    public void reconnect(String seat) {
        End end = seats.get(seat);
        controllers.put(end, new CoopSharedMissionRewards(end.net, end.session,
                (to, body) -> wire.add(new Packet(end, to, new CoopRewardJson.ObjectValue(body.toString()))), () -> { }));
    }

    public void tick() {
        time += 5000;
        try {
            seats.forEach((seat, end) -> {
                use.accept(seat);
                controllers.get(end).tick(time);
            });
            int count = 0;
            while (!wire.isEmpty()) {
                if (++count > 200) throw new AssertionError("Mission reward traffic did not settle");
                var packet = wire.remove();
                var destination = packet.from() == party.host
                        ? seats.entrySet().stream().filter(entry -> entry.getValue().id().equals(packet.to())).findFirst().orElseThrow()
                        : Map.entry("H", party.host);
                use.accept(destination.getKey());
                controllers.get(destination.getValue()).handle(packet.body().getString("action"), packet.body(), packet.from().id());
            }
        } finally {
            use.accept("H");
        }
    }

    @Override public void close() { party.close(); }
}
