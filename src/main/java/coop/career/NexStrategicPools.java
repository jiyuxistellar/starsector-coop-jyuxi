package coop.career;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.combat.MutableStat;

import java.util.ArrayList;
import java.util.List;

import static coop.compat.CoopNexPublicAccess.invoke;

/** Native faction balances are visible to the relevant player as points. */
final class NexStrategicPools {
    private static final String PACKAGE = "exerelin.campaign.econ.";

    private record Pool(String type, String title, String persistentKey) {}

    private static final List<Pool> POOLS = List.of(
            new Pool("FleetPoolManager", "舰队资源池", "nex_fleetPoolManager"),
            new Pool("GroundPoolManager", "地面资源池", "nex_groundPoolManager"));

    static List<CareerBoard.Card> cards(SectorAPI sector, String owner, String factionId) {
        if (factionId == null || factionId.isBlank() || factionId.length() > 200) return List.of();
        FactionAPI faction = sector.getFaction(factionId);
        if (faction == null || faction.getMemoryWithoutUpdate() == null) return List.of();
        var cards = new ArrayList<CareerBoard.Card>();
        for (Pool pool : POOLS) {
            Object manager = sector.getPersistentData().get(pool.persistentKey());
            if (manager == null || !manager.getClass().getName().equals(PACKAGE + pool.type())) continue;
            try {
                var card = read(pool, manager, owner, faction);
                if (card != null) cards.add(card);
            } catch (ReflectiveOperationException | RuntimeException | LinkageError incompatible) {
                // An optional or stale native manager need not interrupt other career records.
            }
        }
        return List.copyOf(cards);
    }

    private static CareerBoard.Card read(Pool pool, Object manager, String owner, FactionAPI faction)
            throws ReflectiveOperationException {
        if (!Boolean.TRUE.equals(invoke(manager, "isEnabled"))
                || !(invoke(manager, "getPointsLastTickStat", faction) instanceof MutableStat tick)) return null;
        // Nex creates the balance in its economy tick. Avoid initializing a starting balance through its getter.
        String factionId = faction.getId();
        if (!(invoke(manager, "getCurrentPool", factionId) instanceof Number current)) return null;
        float gain = tick.getModifiedValue();
        float balance = current.floatValue();
        if (!Float.isFinite(gain) || !Float.isFinite(balance)) return null;
        String detail = "势力 " + factionId + " · 当前 " + balance + " 点 · 上次经济更新 " + gain + " 点";
        return CareerBoard.Card.of("nex.pool." + CareerBoard.hash(pool.type() + "|" + factionId), 11,
                pool.title(), detail, owner, factionId, "势力资源", pool.type(), List.of());
    }

    private NexStrategicPools() {}
}
