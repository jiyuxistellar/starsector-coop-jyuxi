package coop.compat;

import com.fs.starfarer.api.campaign.SubmarketPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import coop.net.CoopJson;
import java.util.*;

/** Nex-specific side effects alongside the existing canonical cargo replication. */
public final class CoopNexMarketCompat {
    public static final String PRISM_ID="exerelin_prismMarket";
    public static final String HISTORY_FIELD="nexPrismPurchases";
    private CoopNexMarketCompat() {}
    private static boolean named(Object object,String name) {
        if(object==null)return false;
        for(Class<?> c=object.getClass();c!=null;c=c.getSuperclass())if(c.getName().equals(name))return true;
        return false;
    }
    public static SubmarketPlugin prism(MarketAPI market) {
        if(market==null||!market.hasSubmarket(PRISM_ID))return null;
        var sub=market.getSubmarket(PRISM_ID);var plugin=sub==null?null:sub.getPlugin();
        return named(plugin,"exerelin.campaign.submarkets.PrismMarket")?plugin:null;
    }
    public static boolean freeStorage(MarketAPI market) {
        try {
            if(market==null||!market.hasSubmarket(Submarkets.SUBMARKET_STORAGE))return false;
            var sub=market.getSubmarket(Submarkets.SUBMARKET_STORAGE);
            var plugin=sub==null?null:sub.getPlugin();
            return named(plugin,"exerelin.campaign.submarkets.Nex_StoragePlugin")
                    && Boolean.TRUE.equals(CoopNexPublicAccess.invoke(plugin,"isFree"));
        } catch(ReflectiveOperationException | RuntimeException | LinkageError ex) { return false; }
    }
    static List<String> validateHistory(Object value) {
        if(!(value instanceof Collection<?> values)||values.size()>4096)throw new IllegalArgumentException("Prism history cap");
        var result=new TreeSet<String>();
        for(Object entry:values) {
            if(!(entry instanceof String id)||id.isBlank()||id.length()>256||id.chars().anyMatch(Character::isISOControl))
                throw new IllegalArgumentException("invalid Prism purchase id");
            result.add(id);
        }
        return List.copyOf(result);
    }
    public static String captureHistory(MarketAPI market) {
        var plugin=prism(market);if(plugin==null)throw new IllegalStateException("Prism plugin mismatch");
        try { return encodeHistoryFrom(plugin); }
        catch(ReflectiveOperationException ex) { throw new IllegalStateException("Prism history unavailable",ex); }
    }
    static String encodeHistoryFrom(Object plugin) throws ReflectiveOperationException {
        return CoopNexCommandLedger.json(validateHistory(CoopNexPublicAccess.invoke(plugin,"getAlreadyBoughtShips")));
    }
    static void replaceHistoryOn(Object plugin, Collection<String> history) throws ReflectiveOperationException {
        CoopNexPublicAccess.invoke(plugin,"setAlreadyBoughtShips",validateHistory(history));
    }
    public static List<String> decodeHistory(String encoded) {
        if(encoded==null||encoded.length()>1_100_000)throw new IllegalArgumentException("Prism history size");
        return validateHistory(CoopJson.parse(encoded));
    }
    public static void applyHistory(MarketAPI market,List<String> history) {
        var plugin=prism(market);if(plugin==null)throw new IllegalStateException("Prism plugin mismatch");
        var validated=validateHistory(history);
        try { replaceHistoryOn(plugin,validated); }
        catch(ReflectiveOperationException ex) { throw new IllegalStateException("Prism history apply failed",ex); }
    }
    public static void recordPurchase(MarketAPI market,String hullOrWingId) {
        var plugin=prism(market);if(plugin==null)throw new IllegalStateException("Prism plugin mismatch");
        validateHistory(List.of(hullOrWingId));
        try { CoopNexPublicAccess.invoke(plugin,"addAlreadyBoughtShip",hullOrWingId); }
        catch(ReflectiveOperationException ex) { throw new IllegalStateException("Prism purchase apply failed",ex); }
    }
}
