package coop.seed;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import coop.handshake.CoopChecksum;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;

/** One immutable physical-world capture. Native generated IDs are reference labels only; they are
 * never part of a body's physical identity and no engine entity is renamed. The assembly owner
 * caches a capture for one loaded Sector and discards it at load/runtime teardown. */
public final class CoopWorldIdentity {
    public static final String SYSTEM_PREFIX="~cs3:", BODY_PREFIX="~cb3:", MARKET_PREFIX="~cm3:";
    private CoopWorldIdentity() {}
    public static boolean reserved(String value) { return value!=null && value.startsWith("~c"); }
    public static Index capture(SectorAPI sector) { return new Builder(Objects.requireNonNull(sector,"sector")).build(); }

    public static final class Index {
        private final SectorAPI sector;
        private final CoopSectorFingerprint.Snapshot snapshot;
        private final Map<LocationAPI,String> locationKeys;
        private final Map<SectorEntityToken,String> entityKeys;
        private final Map<String,LocationAPI> locations;
        private final Map<String,SectorEntityToken> entities;
        private final Map<String,PlanetAPI> marketBodies;
        private final Map<String,String> nativeLocations, nativeEntities, nativeMarkets;
        private final Set<String> ambiguousLocations, ambiguousEntities, ambiguousMarkets;
        private Index(Builder b,String canonical,int count) {
            sector=b.sector; snapshot=new CoopSectorFingerprint.Snapshot(CoopChecksum.sha256Text(canonical),canonical,count);
            locationKeys=Collections.unmodifiableMap(new IdentityHashMap<>(b.locationKeys));
            entityKeys=Collections.unmodifiableMap(new IdentityHashMap<>(b.entityKeys));
            locations=Map.copyOf(b.locations); entities=Map.copyOf(b.entities); marketBodies=Map.copyOf(b.marketBodies);
            nativeLocations=Map.copyOf(b.nativeLocations); nativeEntities=Map.copyOf(b.nativeEntities); nativeMarkets=Map.copyOf(b.nativeMarkets);
            ambiguousLocations=Set.copyOf(b.ambiguousLocations);ambiguousEntities=Set.copyOf(b.ambiguousEntities);ambiguousMarkets=Set.copyOf(b.ambiguousMarkets);
        }
        public boolean belongsTo(SectorAPI value) { return sector==value; }
        public boolean available() { return snapshot.isAvailable(); }
        public CoopSectorFingerprint.Snapshot snapshot() { return snapshot; }
        public String canonical() { return snapshot.canonical(); }
        public String fingerprint() { return snapshot.fingerprint(); }
        public int bodyCount() { return marketBodies.size(); }
        public int systemCount() { return locations.size(); }
        /** Object overload is required for duplicate native system IDs. Unindexed dynamic locations retain their native namespace. */
        public String locationKey(LocationAPI location) {
            if(location==null)return "";String key=locationKeys.get(location);if(key!=null)return key;
            if(temporary(location))throw new IllegalArgumentException("Temporary location has no verified address");
            String id=checkedNative(location.getId());if(nativeLocations.containsKey(id)||ambiguousLocations.contains(id))throw new IllegalArgumentException("Unindexed object shadows indexed system ID");return id;
        }
        public String entityKey(SectorEntityToken entity) {
            if(entity==null)return "";String key=entityKeys.get(entity);if(key!=null)return key;
            if(temporary(entity.getContainingLocation()))throw new IllegalArgumentException("Temporary entity has no verified address");
            String id=checkedNative(entity.getId());if(nativeEntities.containsKey(id)||ambiguousEntities.contains(id))throw new IllegalArgumentException("Unindexed object shadows indexed body ID");return id;
        }
        /** Only actual generated planet-condition markets have this namespace. Core market and hidden-base IDs retain their established protocols. */
        public String marketKey(MarketAPI market) {
            if(market==null)return "";
            var primary=market.getPrimaryEntity();var key=entityKeys.get(primary);
            if(key==null&&primary!=null&&temporary(primary.getContainingLocation()))
                throw new IllegalArgumentException("Temporary market has no verified address");
            return key!=null && primary instanceof PlanetAPI && Objects.equals(market.getId(),"market_"+primary.getId())
                    ? MARKET_PREFIX+key.substring(BODY_PREFIX.length()) : checkedNative(market.getId());
        }
        /** Stable addresses resolve directly to objects; callers must not raw-ID/fuzzy-fallback if this fails. */
        public LocationAPI location(String key) { return require(locations,key,SYSTEM_PREFIX); }
        public SectorEntityToken entity(String key) { return require(entities,key,BODY_PREFIX); }
        public MarketAPI market(String key) {
            var body=require(marketBodies,key,MARKET_PREFIX);var market=body.getMarket();
            if(market==null)return null;
            if(!Objects.equals(market.getId(),"market_"+body.getId())||market.getPrimaryEntity()!=body)
                throw new IllegalArgumentException("Generated market no longer belongs to indexed body");
            return market;
        }
        public String toWireLocation(String local) { return wire(local,nativeLocations,ambiguousLocations,locations,SYSTEM_PREFIX); }
        public String toWireEntity(String local) { return wire(local,nativeEntities,ambiguousEntities,entities,BODY_PREFIX); }
        public String toWireMarket(String local) { return wire(local,nativeMarkets,ambiguousMarkets,marketBodies,MARKET_PREFIX); }
        /** Stable location strings deliberately survive ingress: duplicate native system IDs cannot name an object. */
        public String toLocalLocation(String wire) {
            rejectRawIndexed(wire,nativeLocations,ambiguousLocations);
            if(reserved(wire))require(locations,wire,SYSTEM_PREFIX);
            return wire;
        }
        public String toLocalEntity(String wire) { rejectRawIndexed(wire,nativeEntities,ambiguousEntities);return local(wire,entities,BODY_PREFIX,SectorEntityToken::getId); }
        public String toLocalMarket(String wire) { rejectRawIndexed(wire,nativeMarkets,ambiguousMarkets);return local(wire,marketBodies,MARKET_PREFIX,p->"market_"+p.getId()); }
        public Set<String> bodyKeys() { return Collections.unmodifiableSet(marketBodies.keySet().stream().map(k->BODY_PREFIX+k.substring(MARKET_PREFIX.length())).collect(java.util.stream.Collectors.toSet())); }
        private static <T>T require(Map<String,T> values,String key,String prefix) {
            if(key==null||!key.startsWith(prefix))throw new IllegalArgumentException("Wrong world-address namespace");
            T value=values.get(key);if(value==null)throw new IllegalArgumentException("Unknown world address");return value;
        }
        private static <T>String wire(String id,Map<String,String> nativeKeys,Set<String> ambiguous,Map<String,T> values,String prefix) {
            if(id==null||id.isBlank())return id;
            if(reserved(id)){require(values,id,prefix);return id;}
            if(ambiguous.contains(id))throw new IllegalArgumentException("Ambiguous native world ID; use actual object");
            return nativeKeys.getOrDefault(id,id);
        }
        private static void rejectRawIndexed(String id,Map<String,String> nativeKeys,Set<String> ambiguous) {
            if(id!=null&&!reserved(id)&&(nativeKeys.containsKey(id)||ambiguous.contains(id)))
                throw new IllegalArgumentException("Raw indexed world ID is not a network address");
        }
        private static <T>String local(String id,Map<String,T> values,String prefix,java.util.function.Function<T,String> getId) {
            if(!reserved(id))return id;
            return getId.apply(require(values,id,prefix));
        }
    }

    private static final class SystemGraph {
        final StarSystemAPI system;
        final List<PlanetAPI> bodies;
        final Set<SectorEntityToken> bodySet=Collections.newSetFromMap(new IdentityHashMap<>());
        final Map<SectorEntityToken,String> signatures=new IdentityHashMap<>();
        final Map<SectorEntityToken,String> fixedPositions=new IdentityHashMap<>();
        final Map<PlanetAPI,String> coorbitalSlots=new IdentityHashMap<>();
        final Set<SectorEntityToken> active=Collections.newSetFromMap(new IdentityHashMap<>());
        SystemGraph(StarSystemAPI system) {
            this.system=Objects.requireNonNull(system,"system");bodies=List.copyOf(Objects.requireNonNull(system.getPlanets(),"planets"));
            for(var body:bodies)if(!bodySet.add(Objects.requireNonNull(body,"planet")))throw bad("Repeated planet object");
        }
        String signature(SectorEntityToken entity) {
            if(entity==null)throw bad("Missing focus");
            String cached=signatures.get(entity);if(cached!=null)return cached;
            if(active.size()>=64)throw bad("Focus graph exceeds supported depth");
            if(!active.add(entity))throw bad("Cyclic focus graph");
            if(entity.getContainingLocation()!=system)throw bad("Focus/body belongs to another system");
            String value;
            if(bodySet.contains(entity)) {
                var p=(PlanetAPI)entity;
                String orbit="N"+fixedPositions.getOrDefault(p,"");
                if(p.getOrbit()!=null)orbit="O|"+field(signature(Objects.requireNonNull(p.getOrbit().getFocus(),"focus")))+"|"+number(p.getCircularOrbitRadius())+"|"+number(p.getCircularOrbitPeriod());
                orbit += coorbitalSlots.getOrDefault(p,"");
                value="P|"+(p.isStar()?"S":"P")+"|"+field(text(p.getTypeId()))+"|"+number(p.getRadius())+"|"+orbit;
            } else {
                // Generated multi-star roots are LocationTokens at a fixed system origin. A ship,
                // asteroid, moving entity or unlisted Planet is not a verified fixed graph root.
                if(entity instanceof PlanetAPI || entity instanceof CampaignFleetAPI || entity.getOrbit()!=null || system.getCenter()!=entity)throw bad("Unsupported external focus");
                var point=entity.getLocation();if(point==null)throw bad("Missing external-focus position");
                if(point.x!=0f||point.y!=0f)throw bad("External focus is not the fixed system origin");
                value="X|"+number(point.x)+"|"+number(point.y);
            }
            active.remove(entity);signatures.put(entity,value);return value;
        }
        private static boolean sameOrbit(PlanetAPI a, PlanetAPI b) {
            return a.getOrbit().getFocus() == b.getOrbit().getFocus()
                    && a.getCircularOrbitRadius() == b.getCircularOrbitRadius()
                    && a.getCircularOrbitPeriod() == b.getCircularOrbitPeriod();
        }
        private static int trojanSide(PlanetAPI body, PlanetAPI primary) {
            double offset = Math.IEEEremainder((double)body.getCircularOrbitAngle() - primary.getCircularOrbitAngle(), 360.0);
            if (!Double.isFinite(offset) || Math.abs(Math.abs(offset)-60.0) > 10.0) return 0;
            return offset > 0.0 ? 1 : -1;
        }
        String block() {
            for(var p:bodies)signature(p);
            var counts=new HashMap<String,Integer>();
            for(var value:signatures.values())counts.merge(value,1,Integer::sum);
            // Native NEBULA generation removes orbits after placing its planets. Distinct
            // stationary copies may share type/radius but keep different fixed positions.
            // Only resolve actual ties, preserving all previously unambiguous v3 addresses.
            for(var p:bodies)if(system.getType()!=null&&"NEBULA".equals(system.getType().name())
                    &&!p.isStar()&&p.getOrbit()==null&&counts.get(signatures.get(p))>1){
                var point=p.getLocation();if(point==null)throw bad("Missing fixed body position");
                fixedPositions.put(p,"|F|"+number(point.x)+"|"+number(point.y));
            }
            // Generated Trojan twins can have the exact same size, type, focus, radius and period.
            // Distinguish the two sides of a uniquely identified primary on that orbit.
            for (var p : bodies) {
                String shape = signatures.get(p);
                if (counts.get(shape) != 2 || p.isStar() || p.getOrbit() == null || coorbitalSlots.containsKey(p)) continue;
                var twin = bodies.stream().filter(q -> q != p && shape.equals(signatures.get(q))).findFirst().orElse(null);
                if (twin == null || twin.getOrbit() == null || !sameOrbit(p,twin)) continue;
                var primaries = bodies.stream().filter(q -> !q.isStar() && q.getRadius() > p.getRadius()
                        && q.getOrbit() != null && sameOrbit(p,q) && counts.get(signatures.get(q)) == 1).toList();
                if (primaries.size() != 1) continue;
                var primary = primaries.get(0);
                int side = trojanSide(p,primary);
                if (side == 0 || side != -trojanSide(twin,primary)) continue;
                String reference = "|T|" + field(signatures.get(primary)) + "|";
                coorbitalSlots.put(p,reference + side);
                coorbitalSlots.put(twin,reference + -side);
            }
            if(!fixedPositions.isEmpty() || !coorbitalSlots.isEmpty())signatures.clear();
            var list=new ArrayList<String>();for(var p:bodies)list.add(signature(p));list.sort(String::compareTo);
            var unique = new HashMap<String, SectorEntityToken>();
            for (var entry : signatures.entrySet()) {
                var previous = unique.putIfAbsent(entry.getValue(), entry.getKey());
                if (previous != null) {
                    var error = bad("Ambiguous physical body/focus graph");
                    error.initCause(new IllegalStateException("system=" + system.getId() + " anchor=" + anchor(system)
                            + " first=" + previous.getId() + " second=" + entry.getKey().getId()));
                    throw error;
                }
            }
            var point=anchor(system);String type=system.getType()==null?"":system.getType().name();
            return "S|"+field(text(CoopAlphaSite.identityName(system, bodies, point)))+"|"+number(point.x)+"|"+number(point.y)+"|"+field(type)+"|"+list.size()
                    +(list.isEmpty()?"":"\n"+String.join("\n",list));
        }
    }
    private static final class Builder {
        final SectorAPI sector;
        final Map<LocationAPI,String> locationKeys=new IdentityHashMap<>();
        final Map<SectorEntityToken,String> entityKeys=new IdentityHashMap<>();
        final Map<String,LocationAPI> locations=new HashMap<>();
        final Map<String,SectorEntityToken> entities=new HashMap<>();
        final Map<String,PlanetAPI> marketBodies=new HashMap<>();
        final Map<String,String> nativeLocations=new HashMap<>(),nativeEntities=new HashMap<>(),nativeMarkets=new HashMap<>();
        final Set<String> ambiguousLocations=new HashSet<>(),ambiguousEntities=new HashSet<>(),ambiguousMarkets=new HashSet<>();
        Builder(SectorAPI sector) {this.sector=sector;}
        Index build() {
            var systems=Objects.requireNonNull(sector.getStarSystems(),"star systems");if(systems.isEmpty())throw bad("No generated systems");
            var blocks=new ArrayList<String>();int count=0;
            // Runtime abyssal pockets are generated and removed independently of the permanent
            // sector. Their local addressability must not determine global world admission.
            for(var system:systems)if(!temporary(system)) {
                var graph=new SystemGraph(system);String block=graph.block();
                var address=address(graph,SYSTEM_PREFIX+CoopChecksum.sha256Text(block));
                if(!canIndex(address))throw bad("Ambiguous physical system/entity graph");
                index(address);blocks.add(block);count+=1+graph.bodies.size();
            }
            if(blocks.isEmpty())throw bad("No permanent generated systems");
            var transientAddresses=new LinkedHashMap<String,List<SystemAddress>>();
            for(var system:systems)if(temporary(system)) {
                try {
                    var graph=new SystemGraph(system);String block=graph.block();
                    var address=address(graph,SYSTEM_PREFIX+CoopChecksum.sha256Text("coop-temporary-system-v1\n"+block));
                    transientAddresses.computeIfAbsent(address.key(),unused->new ArrayList<>()).add(address);
                }catch(IllegalStateException|IllegalArgumentException|NullPointerException invalidGraph) {
                    denyTemporaryAliases(system);
                }
            }
            for(var group:transientAddresses.values()) {
                if(group.size()==1&&canIndex(group.get(0)))index(group.get(0));
                else for(var address:group)denyTemporaryAliases(address.system());
            }
            blocks.sort(String::compareTo);return new Index(this,"coop-structure-v3\n"+String.join("\n",blocks),count);
        }
        private record EntityAddress(SectorEntityToken entity,String nativeId,String key,PlanetAPI marketBody) {}
        private record SystemAddress(StarSystemAPI system,String nativeId,String key,List<EntityAddress> entities) {}
        /** Preflight every native ID and stable key before mutating any shared index. */
        private SystemAddress address(SystemGraph graph,String key) {
            var addresses=new ArrayList<EntityAddress>();var keys=new HashSet<String>();
            for(var entry:graph.signatures.entrySet()) {
                var entity=entry.getKey();String nativeId=text(entity.getId());
                String entityKey=BODY_PREFIX+CoopChecksum.sha256Text(key+"\n"+entry.getValue());
                if(!keys.add(entityKey))throw bad("Ambiguous physical entity address");
                addresses.add(new EntityAddress(entity,nativeId,entityKey,
                        entity instanceof PlanetAPI p&&graph.bodySet.contains(entity)?p:null));
            }
            return new SystemAddress(graph.system,text(graph.system.getId()),key,List.copyOf(addresses));
        }
        private boolean canIndex(SystemAddress address) {
            return !locations.containsKey(address.key())
                    &&address.entities().stream().noneMatch(e->entities.containsKey(e.key()));
        }
        private void index(SystemAddress address) {
            locations.put(address.key(),address.system());locationKeys.put(address.system(),address.key());
            addNative(nativeLocations,ambiguousLocations,address.nativeId(),address.key());
            for(var e:address.entities()) {
                entities.put(e.key(),e.entity());entityKeys.put(e.entity(),e.key());
                addNative(nativeEntities,ambiguousEntities,e.nativeId(),e.key());
                if(e.marketBody()!=null) {
                    String marketKey=MARKET_PREFIX+e.key().substring(BODY_PREFIX.length());
                    marketBodies.put(marketKey,e.marketBody());
                    addNative(nativeMarkets,ambiguousMarkets,"market_"+e.nativeId(),marketKey);
                }
            }
        }
        private void denyTemporaryAliases(StarSystemAPI system) {
            denyAlias(nativeLocations,ambiguousLocations,system.getId());
            var bodies=system.getPlanets();
            if(bodies!=null)for(var body:bodies)denyEntityAliases(body);
            // A supported graph can also address its fixed external origin. Rejected graphs
            // must not let that center re-enter through an unqualified native entity ID.
            var center=system.getCenter();
            if(center!=null&&center.getContainingLocation()==system)denyEntityAliases(center);
        }
        private void denyEntityAliases(SectorEntityToken entity) {
            if(entity==null)return;
            String id=entity.getId();denyAlias(nativeEntities,ambiguousEntities,id);
            if(entity instanceof PlanetAPI&&id!=null&&!id.isBlank()&&!reserved(id))
                denyAlias(nativeMarkets,ambiguousMarkets,"market_"+id.trim());
        }
        private static void denyAlias(Map<String,String> aliases,Set<String> ambiguous,String nativeId) {
            if(nativeId==null||nativeId.isBlank()||reserved(nativeId))return;
            String id=nativeId.trim();aliases.remove(id);ambiguous.add(id);
        }
    }
    private static boolean temporary(LocationAPI location) {
        return location instanceof StarSystemAPI system&&system.hasTag(Tags.TEMPORARY_LOCATION);
    }

    private static void addNative(Map<String,String> map,Set<String> ambiguous,String id,String key) {
        if(ambiguous.contains(id))return;String previous=map.putIfAbsent(id,key);
        if(previous!=null&&!previous.equals(key)){map.remove(id);ambiguous.add(id);}
    }
    private static Vector2f anchor(StarSystemAPI system) {
        var a=system.getHyperspaceAnchor();var p=a==null?null:a.getLocationInHyperspace();if(p==null&&a!=null)p=a.getLocation();if(p==null)p=system.getLocation();
        if(p==null)throw bad("Missing system anchor");number(p.x);number(p.y);return p;
    }
    private static String checkedNative(String value) {if(reserved(value))throw new IllegalArgumentException("Native ID occupies reserved world namespace");return value==null?"":value;}
    private static String text(String value) {String v=checkedNative(value).trim();if(v.isEmpty())throw bad("Missing physical identifier/type");return v;}
    private static String field(String value) {return value.length()+":"+value;}
    private static String number(float value) {if(!Float.isFinite(value))throw bad("Nonfinite physical scalar");return Integer.toHexString(Float.floatToIntBits(value==0f?0f:value));}
    private static IllegalStateException bad(String reason) {return new IllegalStateException(reason);}
}
