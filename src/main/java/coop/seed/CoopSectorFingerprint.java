package coop.seed;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import coop.handshake.CoopChecksum;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

public final class CoopSectorFingerprint {
    private CoopSectorFingerprint() {
    }

    public record Entry(String systemId, String marketId, int marketSize, String factionId,
                        int anchorX, int anchorY) {
        public Entry {
            systemId = normalize(systemId);
            marketId = normalize(marketId);
            factionId = normalize(factionId);
        }
    }

    /**
     * A fingerprint and the exact canonical text it was computed from. Use this rather than
     * independently enumerating the live sector twice when a mismatch needs to be diagnosed:
     * campaign entities can change between two separate reads.
     */
    public record Snapshot(String fingerprint, String canonical, int entryCount) {
        public Snapshot {
            fingerprint = fingerprint == null ? "" : fingerprint.trim();
            canonical = canonical == null ? "" : canonical;
            entryCount = Math.max(0, entryCount);
        }

        public boolean isAvailable() {
            return !fingerprint.isEmpty() && !canonical.isEmpty();
        }
    }

    /** System-only or test entry with no market: size 0 and empty faction. */
    public static Entry entry(String systemId, String marketId, float anchorX, float anchorY) {
        return entry(systemId, marketId, 0, null, anchorX, anchorY);
    }

    /**
     * Market-bearing entry in the legacy live-world diagnostic summary. Population, ownership and
     * market registration change during normal play and must not identify generated terrain.
     * Seed-lock callers use {@link #structureSnapshot(SectorAPI)} instead.
     */
    public static Entry entry(String systemId, String marketId, int marketSize, String factionId,
                              float anchorX, float anchorY) {
        return new Entry(systemId, marketId, marketSize, factionId, Math.round(anchorX), Math.round(anchorY));
    }

    public static String fingerprint(SectorAPI sector) {
        return snapshot(sector).fingerprint();
    }

    public static String canonical(SectorAPI sector) {
        return snapshot(sector).canonical();
    }

    /** Reads the sector entries once, then derives both values from that same immutable snapshot. */
    public static Snapshot snapshot(SectorAPI sector) {
        return snapshotFromEntries(entriesFromSector(sector));
    }

    /** Testable snapshot builder; the canonical text and digest cannot diverge within this result. */
    public static Snapshot snapshotFromEntries(List<Entry> entries) {
        Objects.requireNonNull(entries, "entries");
        String canonical = canonicalFromEntries(entries);
        return new Snapshot(CoopChecksum.sha256Text(canonical), canonical, entries.size());
    }

    public static String fingerprintFromEntries(List<Entry> entries) {
        return snapshotFromEntries(entries).fingerprint();
    }

    public static String canonicalFromEntries(List<Entry> entries) {
        Objects.requireNonNull(entries, "entries");
        List<Entry> sorted = new ArrayList<>(entries);
        sorted.sort(Comparator
                .comparing(Entry::systemId)
                .thenComparing(Entry::marketId)
                .thenComparingInt(Entry::marketSize)
                .thenComparing(Entry::factionId)
                .thenComparingInt(Entry::anchorX)
                .thenComparingInt(Entry::anchorY));

        StringBuilder canonical = new StringBuilder(sorted.size() * 56);
        for (Entry entry : sorted) {
            if (canonical.length() > 0) {
                canonical.append('\n');
            }
            canonical.append(entry.systemId())
                    .append('|')
                    .append(entry.marketId())
                    .append('|')
                    .append(entry.marketSize())
                    .append('|')
                    .append(entry.factionId())
                    .append('|')
                    .append(entry.anchorX())
                    .append('|')
                    .append(entry.anchorY());
        }
        return canonical.toString();
    }

    private record MarketRef(String id, int size, String faction) {
    }

    private static List<Entry> entriesFromSector(SectorAPI sector) {
        Objects.requireNonNull(sector, "sector");
        Map<String, List<MarketRef>> marketsBySystem = marketsBySystem(sector);
        List<Entry> entries = new ArrayList<>();
        for (StarSystemAPI system : sector.getStarSystems()) {
            if (!includeSystem(system)) {
                continue;
            }
            String systemId = normalize(system.getId());
            Vector2f anchor = anchorCoordinates(system);
            List<MarketRef> markets = marketsBySystem.get(systemId);
            if (markets == null || markets.isEmpty()) {
                entries.add(entry(systemId, null, anchor.x, anchor.y));
                continue;
            }
            for (MarketRef market : markets) {
                entries.add(entry(systemId, market.id(), market.size(), market.faction(), anchor.x, anchor.y));
            }
        }
        return entries;
    }

    /**
     * All star systems belong in the fingerprint. Deep-space special content (gate hauler,
     * derelict rocks, abyssal objects) is made deterministic via coop-forks.jar RNG forks rather
     * than excluded here, so it is fingerprinted and must match. Only dynamic host-authoritative
     * base markets are dropped - see {@link #includeMarket(MarketAPI)}.
     */
    static boolean includeSystem(StarSystemAPI system) {
        return system != null;
    }

    /**
     * Hidden markets are dynamically-placed pirate/Luddic-Path bases (created with
     * {@code setHidden(true)} and an engine {@code genUID} id, added/removed on a timer all
     * campaign long). They are inherently not reproducible from the seed - their ids differ per
     * client by construction and they are host-authoritative - so they are excluded from the
     * deterministic seed-lock fingerprint (and replicated separately for gameplay correctness).
     */
    static boolean includeMarket(MarketAPI market) {
        return market != null && !market.isHidden();
    }

    private static Map<String, List<MarketRef>> marketsBySystem(SectorAPI sector) {
        Map<String, List<MarketRef>> marketsBySystem = new HashMap<>();
        EconomyAPI economy = sector.getEconomy();
        if (economy == null) {
            return marketsBySystem;
        }

        for (MarketAPI market : economy.getMarketsCopy()) {
            if (!includeMarket(market)) {
                continue;
            }
            StarSystemAPI system = market.getStarSystem();
            if (system == null) {
                continue;
            }
            marketsBySystem
                    .computeIfAbsent(normalize(system.getId()), ignored -> new ArrayList<>())
                    .add(new MarketRef(normalize(market.getId()), market.getSize(), normalize(market.getFactionId())));
        }
        return marketsBySystem;
    }

    private static Vector2f anchorCoordinates(StarSystemAPI system) {
        SectorEntityToken anchor = system.getHyperspaceAnchor();
        if (anchor != null) {
            Vector2f location = anchor.getLocationInHyperspace();
            if (location != null) {
                return location;
            }
            location = anchor.getLocation();
            if (location != null) {
                return location;
            }
        }

        Vector2f location = system.getLocation();
        if (location != null) {
            return location;
        }
        return new Vector2f();
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }

    /** Seed-lock identity of physical generated structure, separate from the live market summary.
     * Market registration, colony population/faction and discovery/clock state are dynamic.
     * Systems remain separate blocks: vanilla has two legitimate systems named "deep space".
     * Their anchors and body lists, not a unique-id map, establish their physical scope.
     */
    public static Snapshot structureSnapshot(SectorAPI sector) {
        Objects.requireNonNull(sector, "sector");
        var systems=Objects.requireNonNull(sector.getStarSystems(),"star systems");
        if(systems.isEmpty())throw new IllegalStateException("No generated star systems available");
        var blocks=new ArrayList<String>();int entries=0;
        for(var system:systems){
            Objects.requireNonNull(system,"star system");
            String systemId=structureText(system.getId(),"system id");
            var anchor=structureAnchor(system);
            var planets=Objects.requireNonNull(system.getPlanets(),"system planets");
            var bodies=new ArrayList<String>();
            for(var planet:planets){
                Objects.requireNonNull(planet,"planet");
                String bodyId=structureText(planet.getId(),"planet id");
                String type=structureText(planet.getTypeId(),"planet type");
                var orbit=planet.getOrbit();
                String orbitFields="N";
                if(orbit!=null){
                    var focus=Objects.requireNonNull(orbit.getFocus(),"orbit focus");
                    orbitFields="O|"+structureField(structureText(focus.getId(),"focus id"))+"|"
                            +structureFloat(planet.getCircularOrbitRadius())+"|"+structureFloat(planet.getCircularOrbitPeriod());
                }
                bodies.add("P|"+structureField(bodyId)+"|"+structureField(type)+"|"
                        +structureFloat(planet.getRadius())+"|"+orbitFields);
            }
            bodies.sort(Comparator.naturalOrder());
            String kind=system.getType()==null?"":system.getType().name();
            String block="S|"+structureField(systemId)+"|"+Math.round(anchor.x)+"|"+Math.round(anchor.y)
                    +"|"+structureField(kind)+"|"+bodies.size();
            if(!bodies.isEmpty())block+="\n"+String.join("\n",bodies);
            blocks.add(block);entries+=1+bodies.size();
        }
        blocks.sort(Comparator.naturalOrder());
        String canonical="coop-structure-v2\n"+String.join("\n",blocks);
        return new Snapshot(CoopChecksum.sha256Text(canonical),canonical,entries);
    }
    private static String structureText(String value,String field){
        String checked=normalize(value);
        if(checked.isEmpty())throw new IllegalStateException("Missing "+field);
        return checked;
    }
    private static String structureField(String value){return value.length()+":"+value;}
    private static String structureFloat(float value){
        if(!Float.isFinite(value))throw new IllegalStateException("Nonfinite structure scalar");
        return Integer.toHexString(Float.floatToIntBits(value==0f?0f:value));
    }
    private static Vector2f structureAnchor(StarSystemAPI system){
        var anchor=system.getHyperspaceAnchor();
        Vector2f point=anchor==null?null:anchor.getLocationInHyperspace();
        if(point==null&&anchor!=null)point=anchor.getLocation();
        if(point==null)point=system.getLocation();
        if(point==null||!Float.isFinite(point.x)||!Float.isFinite(point.y))
            throw new IllegalStateException("Missing/nonfinite system anchor");
        return point;
    }
}
