package coop.seed;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import coop.campaign.CoopWorldWire299;

/** Campaign-thread assembly cache, owned by one loaded Sector. Never serialized into a save.
 * Seed recomputation installs a fresh capture; game load/new game invalidates it. Queries do
 * not scan or hash the sector. An old Sector cannot obtain the current game's index. */
public final class CoopWorldIdentityRegistry {
    private static SectorAPI owner;
    private static Object ownerData;
    private static CoopWorldIdentity.Index index;
    private CoopWorldIdentityRegistry() {}
    public static void install(SectorAPI sector, CoopWorldIdentity.Index captured) {
        if(sector==null||captured==null||!captured.belongsTo(sector))throw new IllegalArgumentException("World index owner differs");
        owner=sector;ownerData=sector.getPersistentData();index=captured;
    }
    public static CoopWorldIdentity.Index currentOrNull(SectorAPI sector) {
        return sector!=null&&owner==sector&&ownerData==sector.getPersistentData()?index:null;
    }
    public static void invalidate() {owner=null;ownerData=null;index=null;}
    public static void invalidate(SectorAPI expected) {if(owner==expected)invalidate();}
    public static String locationKey(LocationAPI location) {
        var current=currentOrNull(Global.getSector());
        return current==null?(location==null||location.getId()==null?"":location.getId()):current.locationKey(location);
    }
    public static String entityKey(SectorEntityToken entity) {
        var current=currentOrNull(Global.getSector());
        return current==null?(entity==null?null:entity.getId()):current.entityKey(entity);
    }
    /** Reserved locations always resolve directly to the exact indexed local object. */
    public static LocationAPI resolveLocation(SectorAPI sector,String address) {
        if(!CoopWorldIdentity.reserved(address))return coop.fleet.CoopLocations.byId(sector,address);
        var current=currentOrNull(sector);if(current==null)return null;
        try{return current.location(address);}catch(IllegalArgumentException unavailable){return null;}
    }
    public static SectorEntityToken resolveEntity(SectorAPI sector,String address) {
        if(sector==null||address==null)return null;
        if(!CoopWorldIdentity.reserved(address))return sector.getEntityById(address);
        var current=currentOrNull(sector);if(current==null)return null;
        try{return current.entity(address);}catch(IllegalArgumentException unavailable){return null;}
    }
    /** No index means no loaded/accepted multiplayer world yet. Isolated native API callers retain
     * their original namespace; the real lobby must obtain a valid fingerprint before gameplay. */
    public static CoopWorldWire299.Index wireIndexOrNull() {
        var current=currentOrNull(Global.getSector());if(current==null)return null;
        return new CoopWorldWire299.Index() {
            public String toWireEntity(String id){return current.toWireEntity(id);}
            public String toLocalEntity(String id){return current.toLocalEntity(id);}
            public String toWireMarket(String id){return current.toWireMarket(id);}
            public String toLocalMarket(String id){return current.toLocalMarket(id);}
            public String toWireLocation(String id){return current.toWireLocation(id);}
            public String toLocalLocation(String id){return current.toLocalLocation(id);}
        };
    }
}
