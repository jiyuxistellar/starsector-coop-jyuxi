package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import coop.net.CoopMessages;
import java.util.*;
import static coop.testing.ApiProxies.proxy;

/** Bridges the existing market-controller fixture and an actual B16 journal fixture. */
public final class DebrisCheckoutPort {
    private final CoopCommodityCheckoutTest.Room room;
    private CoopCommodityCheckoutTest.End a, h;
    private final com.fs.starfarer.api.FactoryAPI factory = Global.getFactory();
    public DebrisCheckoutPort(String shop) {
        room = new CoopCommodityCheckoutTest.Room(shop);
        Global.setFactory(factory);
        a = room.first;
        h = room.host;
    }
    public DebrisCheckoutPort() { this(Submarkets.SUBMARKET_OPEN); }
    public static DebrisCheckoutPort forSecondGuest() {
        var port=new DebrisCheckoutPort();
        port.a=port.room.second;
        return port;
    }
    public SectorAPI hostSector(Map<String,Object> data) {
        return proxy(SectorAPI.class,(m,args) -> switch (m) {
            case "getPersistentData" -> data;
            case "getEconomy" -> h.world.sector.getEconomy();
            default -> null;
        });
    }
    public Map<String,Float> stock() { return h.world.shelf.amounts; }
    public void restart() { a=a.reload(); h=h.reload(); }
    public void trade(SectorAPI sector,Map<String,Float> bought,Map<String,Float> sold,float cash) {
        notify(a.rep,sector,bought,sold,cash);
    }
    public void notify(CoopCampaignReplicator controller,SectorAPI sector,Map<String,Float> bought,Map<String,Float> sold,float cash) {
        Global.setSector(sector);
        var cargo = sector.getPlayerFleet().getCargo();
        bought.forEach(cargo::addCommodity);
        sold.forEach(cargo::removeCommodity);
        cargo.getCredits().add(cash);
        var sale = new PlayerMarketTransaction(a.world.market,a.world.shop,null);
        sale.setBought(items(bought));
        sale.setSold(items(sold));
        sale.setCreditValue(cash);
        controller.onPlayerMarketTransaction(sale);
    }
    private static CargoAPI items(Map<String,Float> values) {
        var stacks=values.entrySet().stream().map(row -> proxy(CargoStackAPI.class,(m,args) -> switch (m) {
            case "getType" -> CargoAPI.CargoItemType.RESOURCES;
            case "isCommodityStack" -> true;
            case "getCommodityId" -> row.getKey();
            case "getSize" -> row.getValue();
            default -> null;
        })).toList();
        return proxy(CargoAPI.class,(m,args) -> "getStacksCopy".equals(m) ? stacks : null);
    }
    public List<CoopMessages.Message> poll(SectorAPI sector) {
        Global.setSector(sector);
        a.rep.tickMarketSyncGate();
        return a.net.take().stream().map(ColonyRecoveryFixtures298.Wire::message).toList();
    }
    public List<CoopMessages.Message> deliver(Map<String,Object> host,CoopMessages.Message msg) {
        Global.setSector(hostSector(host));
        h.rep.handle(msg);
        return h.net.take().stream().filter(w -> a.session.localPlayerId().equals(w.to())).map(ColonyRecoveryFixtures298.Wire::message).toList();
    }
    public void finish(SectorAPI sector,CoopMessages.Message msg) {
        Global.setSector(sector);
        a.rep.handle(msg);
    }
}
