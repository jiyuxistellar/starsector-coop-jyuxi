package coop.combat;

import coop.campaign.CoopDelimited;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Host-authoritative tactical state snapshot contract (Phase 34D8).
 *
 * <p>The frame represents what the authority's CombatEngine actually resolved; it is not a guest
 * proposal. It carries stable logical entity IDs, owner assignment, transforms, health/flux/shield,
 * weapon runtime status, transient projectile entities and event IDs for hit/damage feedback. A
 * receiving client may interpolate/render this state but must not independently re-apply damage or
 * campaign consequences from it. Schema v4 adds exact ship state and acknowledged removal records. Runtime capture and
 * guest-only engine application are implemented by the capture and engine replica adapters.
 */
public record CoopCombatAuthorityFrame(String sessionId, String battleId, String authorityPlayerId,
                                       long authorityTick, long simulationMillis,
                                       List<EntityState> entities, List<WeaponState> weapons,
                                       List<HitEvent> hitEvents, List<ShipState> shipStates, List<Removal> removals, List<BeamState> beams,long authorityMillis) {
    public static final int VERSION = 11;
    public static final int MAX_ENTITIES = 256;
    public static final int MAX_WEAPONS = 512;
    public static final int MAX_HIT_EVENTS = 256;
    public static final int MAX_BODY_CHARS = 256 * 1024;
    private static final String HEADER = "H";

    public CoopCombatAuthorityFrame(String sessionId,String battleId,String authorityPlayerId,long authorityTick,long simulationMillis,List<EntityState> entities,List<WeaponState> weapons,List<HitEvent> hitEvents,List<ShipState> shipStates,List<Removal> removals,List<BeamState> beams){
        this(sessionId,battleId,authorityPlayerId,authorityTick,simulationMillis,entities,weapons,hitEvents,shipStates,removals,beams,-1);
    }
    public CoopCombatAuthorityFrame withAuthorityMillis(long time){return new CoopCombatAuthorityFrame(sessionId,battleId,authorityPlayerId,authorityTick,simulationMillis,entities,weapons,hitEvents,shipStates,removals,beams,time);}
    public CoopCombatAuthorityFrame {
        if(authorityMillis< -1)throw new IllegalArgumentException("invalid authority clock");
        sessionId = requireText(sessionId, "sessionId");
        battleId = requireText(battleId, "battleId");
        authorityPlayerId = requireText(authorityPlayerId, "authorityPlayerId");
        if (authorityTick < 0 || simulationMillis < 0) {
            throw new IllegalArgumentException("authority tick and simulation time must be non-negative");
        }
        beams=immutable(beams);
        if (beams.size()>256) throw new IllegalArgumentException("too many beams");
        entities = immutable(entities);
        weapons = immutable(weapons);
        hitEvents = immutable(hitEvents);
        if (entities.size() > MAX_ENTITIES) throw new IllegalArgumentException("too many entities: " + entities.size());
        if (weapons.size() > MAX_WEAPONS) throw new IllegalArgumentException("too many weapons: " + weapons.size());
        if (hitEvents.size() > MAX_HIT_EVENTS) throw new IllegalArgumentException("too many hit events: " + hitEvents.size());
        Set<String> entityIds = new HashSet<>();
        for (EntityState entity : entities) {
            Objects.requireNonNull(entity, "entity");
            if (!entityIds.add(entity.entityId())) throw new IllegalArgumentException("duplicate entity id: " + entity.entityId());
        }
        Set<String> weaponKeys = new HashSet<>();
        for (WeaponState weapon : weapons) {
            Objects.requireNonNull(weapon, "weapon");
            if (!weaponKeys.add(weapon.shipEntityId() + '\u0000' + weapon.slotId())) {
                throw new IllegalArgumentException("duplicate weapon slot: " + weapon.shipEntityId() + "/" + weapon.slotId());
            }
            if (!entityIds.contains(weapon.shipEntityId())) {
                throw new IllegalArgumentException("weapon references missing ship entity: " + weapon.shipEntityId());
            }
        }
        shipStates = immutable(shipStates);
        removals = immutable(removals);
        if (shipStates.size() > MAX_ENTITIES || removals.size() > MAX_ENTITIES)
            throw new IllegalArgumentException("too many lifecycle records");
        Set<String> detailIds = new HashSet<>();
        for (ShipState detail : shipStates) {
            if (!entityIds.contains(detail.entityId()) || !detailIds.add(detail.entityId()))
                throw new IllegalArgumentException("orphan or duplicate ship details");
        }
        Set<String> removedIds = new HashSet<>();
        for (Removal removal : removals) {
            if (removal.tick() > authorityTick || !removedIds.add(removal.entityId()))
                throw new IllegalArgumentException("future or duplicate removal");
            for (EntityState entity : entities) if (entity.entityId().equals(removal.entityId()) && entity.alive())
                throw new IllegalArgumentException("live entity also removed");
        }
        Set<String> eventIds = new HashSet<>();
        for (HitEvent hit : hitEvents) {
            Objects.requireNonNull(hit, "hitEvent");
            if (hit.authorityTick() > authorityTick) throw new IllegalArgumentException("hit event is from a future authority tick");
            if (!eventIds.add(hit.eventId())) throw new IllegalArgumentException("duplicate hit event id: " + hit.eventId());
        }
    }

    public CoopCombatAuthorityFrame(String sessionId, String battleId, String authorityPlayerId,
            long authorityTick, long simulationMillis, List<EntityState> entities,
            List<WeaponState> weapons, List<HitEvent> hitEvents) {
        this(sessionId, battleId, authorityPlayerId, authorityTick, simulationMillis,
                entities, weapons, hitEvents, List.of(), List.of());
    }

    public CoopCombatAuthorityFrame(String sessionId,String battleId,String authorityPlayerId,
            long authorityTick,long simulationMillis,List<EntityState> entities,List<WeaponState> weapons,
            List<HitEvent> hitEvents,List<ShipState> shipStates,List<Removal> removals) {
        this(sessionId,battleId,authorityPlayerId,authorityTick,simulationMillis,entities,weapons,
            hitEvents,shipStates,removals,List.of());
    }
    /** Host-resolved beam segment; presentation only, never a second damage source. */
    public record BeamState(float fromX,float fromY,float toX,float toY,float width,int rgba,float brightness,String sourceEntityId,String slotId) {
        public BeamState(float fromX,float fromY,float toX,float toY,float width,int rgba,float brightness) {
            this(fromX,fromY,toX,toY,width,rgba,brightness,"","");
        }
        public BeamState {
            sourceEntityId=CoopDelimited.normalize(sourceEntityId);slotId=CoopDelimited.normalize(slotId);
            finite(fromX,"beam x");finite(fromY,"beam y");finite(toX,"beam end x");finite(toY,"beam end y");
            finite(width,"beam width");finite(brightness,"beam brightness");
            if(width<0 || width>1000 || brightness<0 || brightness>1) throw new IllegalArgumentException("invalid beam");
        }
    }

    public record Removal(String entityId, long tick, boolean destroyed) {
        public Removal { entityId = requireText(entityId, "removed entity");
            if (tick < 0) throw new IllegalArgumentException("negative removal tick"); }
    }

    /** Resolved render outputs only. Never run a remote ship-system script on the guest. */
    public record VisualState(String systemId,String systemState,float systemLevel,float phaseLevel,
            float extraAlpha,float extraAlpha2,int hullRgba,int engineRgba,
            float flameLength,float flameWidth,float flameGlow,boolean hulk,boolean venting) {
        public VisualState(String systemId,String systemState,float systemLevel,float phaseLevel,float extraAlpha,float extraAlpha2,int hullRgba,int engineRgba,float flameLength,float flameWidth,float flameGlow,boolean hulk){this(systemId,systemState,systemLevel,phaseLevel,extraAlpha,extraAlpha2,hullRgba,engineRgba,flameLength,flameWidth,flameGlow,hulk,false);}
        public static VisualState neutral(){return new VisualState("","IDLE",0,0,1,1,-1,-1,0,0,0,false);}
        public VisualState {
            systemId=CoopDelimited.normalize(systemId);systemState=CoopDelimited.normalize(systemState);
            if(systemId.length()>160||!Set.of("IDLE","IN","ACTIVE","OUT","COOLDOWN").contains(systemState))throw new IllegalArgumentException("invalid system visual identity");
            systemLevel=clampFraction(systemLevel,"system effect");phaseLevel=clampFraction(phaseLevel,"phase effect");
            extraAlpha=finite(extraAlpha,"extra alpha");extraAlpha2=finite(extraAlpha2,"extra alpha2");
            flameLength=finite(flameLength,"flame length");flameWidth=finite(flameWidth,"flame width");flameGlow=finite(flameGlow,"flame glow");
            if(extraAlpha<0||extraAlpha>1||extraAlpha2<0||extraAlpha2>1||Math.abs(flameLength)>10||Math.abs(flameWidth)>10||Math.abs(flameGlow)>10)throw new IllegalArgumentException("visual value outside bounds");
        }
    }

    /** Armor is IEEE-754 float cells in column-major order, Base64 encoded; no Java serialization. */
    public record ShipState(String entityId, String variantId, float hitpoints, float currentFlux,
            float hardFlux, float combatReadiness, int armorWidth, int armorHeight, String armor,
            int vents, int capacitors, String hullMods, String wings, boolean phased, float alpha, VisualState visual) {
        public ShipState(String entityId,String variantId,float hitpoints,float currentFlux,float hardFlux,
                float combatReadiness,int armorWidth,int armorHeight,String armor,int vents,int capacitors,
                String hullMods,String wings,boolean phased,float alpha) {
            this(entityId,variantId,hitpoints,currentFlux,hardFlux,combatReadiness,armorWidth,armorHeight,armor,
                vents,capacitors,hullMods,wings,phased,alpha,VisualState.neutral());
        }
        public ShipState(String entityId, String variantId, float hitpoints, float currentFlux,
                float hardFlux, float combatReadiness, int armorWidth, int armorHeight, String armor,
                int vents, int capacitors, String hullMods, String wings) {
            this(entityId,variantId,hitpoints,currentFlux,hardFlux,combatReadiness,armorWidth,armorHeight,armor,
                vents,capacitors,hullMods,wings,false,1f);
        }
        public ShipState {
            visual=Objects.requireNonNull(visual,"visual");
            entityId = requireText(entityId, "ship details entity");
            variantId = CoopDelimited.normalize(variantId);
            hullMods = CoopDelimited.normalize(hullMods); wings = CoopDelimited.normalize(wings);
            armor = CoopDelimited.normalize(armor);
            alpha = finite(alpha,"alpha");
            if (alpha<0f || alpha>1f) throw new IllegalArgumentException("alpha outside range");
            hitpoints = finite(hitpoints, "hitpoints"); currentFlux = finite(currentFlux, "currentFlux");
            hardFlux = finite(hardFlux, "hardFlux"); combatReadiness = clampFraction(combatReadiness, "CR");
            if (hitpoints < 0 || currentFlux < 0 || hardFlux < 0 || hardFlux > currentFlux
                    || armorWidth < 0 || armorHeight < 0 || armorWidth > 64 || armorHeight > 64
                    || armorWidth * armorHeight > 4096 || vents < 0 || capacitors < 0
                    || vents > 1000 || capacitors > 1000 || hullMods.length() > 8192 || wings.length() > 2048)
                throw new IllegalArgumentException("invalid real ship state");
            byte[] bytes = java.util.Base64.getDecoder().decode(armor);
            if (bytes.length != armorWidth * armorHeight * 4)
                throw new IllegalArgumentException("armor grid byte count mismatch");
            for (int i = 0; i < bytes.length; i += 4) {
                float cell = Float.intBitsToFloat((bytes[i]&255)<<24 | (bytes[i+1]&255)<<16
                        | (bytes[i+2]&255)<<8 | (bytes[i+3]&255));
                if (!Float.isFinite(cell) || cell < 0) throw new IllegalArgumentException("invalid armor cell");
            }
        }
    }

    public boolean belongsTo(String expectedSessionId, String expectedBattleId, String expectedAuthorityId) {
        return sessionId.equals(expectedSessionId) && battleId.equals(expectedBattleId)
                && authorityPlayerId.equals(expectedAuthorityId);
    }

    /** Strictly increasing tick within the same session, battle, and authority. */
    public boolean isNewerThan(CoopCombatAuthorityFrame previous) {
        return previous == null || (sessionId.equals(previous.sessionId)
                && battleId.equals(previous.battleId)
                && authorityPlayerId.equals(previous.authorityPlayerId)
                && authorityTick > previous.authorityTick);
    }

    public String encodeBody() {
        StringBuilder out = new StringBuilder(256 + entities.size() * 120);
        out.append(HEADER).append('|').append(VERSION)
                .append('|').append(CoopDelimited.field(sessionId))
                .append('|').append(CoopDelimited.field(battleId))
                .append('|').append(CoopDelimited.field(authorityPlayerId))
                .append('|').append(authorityTick)
                .append('|').append(simulationMillis)
                .append('|').append(entities.size())
                .append('|').append(weapons.size())
                .append('|').append(hitEvents.size())
                .append('|').append(shipStates.size()).append('|').append(removals.size()).append('|').append(beams.size()).append('|').append(authorityMillis);
        for (EntityState entity : entities) {
            out.append('\n').append("E|").append(CoopDelimited.field(entity.entityId()))
                    .append('|').append(CoopDelimited.field(entity.ownerPlayerId()))
                    .append('|').append(entity.kind().name()).append('|').append(entity.side().name())
                    .append('|').append(CoopDelimited.field(entity.specId()))
                    .append('|').append(CoopDelimited.field(entity.displayName()))
                    .append('|').append(entity.x()).append('|').append(entity.y())
                    .append('|').append(entity.velocityX()).append('|').append(entity.velocityY())
                    .append('|').append(entity.facing()).append('|').append(entity.angularVelocity())
                    .append('|').append(entity.hullFraction()).append('|').append(entity.fluxLevel())
                    .append('|').append(entity.shieldPresent() ? '1' : '0')
                    .append('|').append(entity.shieldActive() ? '1' : '0')
                    .append('|').append(entity.shieldType().name())
                    .append('|').append(entity.shieldFacing()).append('|').append(entity.shieldRadius())
                    .append('|').append(entity.shieldArc()).append('|').append(entity.alive() ? '1' : '0')
                    .append('|').append(CoopDelimited.field(entity.sourceEntityId()))
                    .append('|').append(CoopDelimited.field(entity.sourceSlotId()))
                    .append('|').append(CoopDelimited.field(entity.sourceWeaponId()))
                    .append('|').append(entity.propulsion()!=null?'1':'0')
                    .append('|').append(entity.propulsion()==null?0:entity.propulsion().commands())
                    .append('|').append(entity.propulsion()!=null&&entity.propulsion().flamedOut()?'1':'0')
                    .append('|').append(entity.propulsion()!=null&&entity.propulsion().fizzling()?'1':'0')
                    .append('|').append(entity.propulsion()==null?0:entity.propulsion().flightTime());
            MineVisual mine=entity.propulsion()==null?null:entity.propulsion().mine();
            out.append('|').append(mine!=null?'1':'0')
                    .append('|').append(mine!=null&&mine.primed()?'1':'0')
                    .append('|').append(mine==null?0:mine.untilExplosion())
                    .append('|').append(mine==null?0:mine.explosionRange())
                    .append('|').append(mine==null?0:mine.glowRadius())
                    .append('|').append(mine==null?0:mine.spriteAlpha())
                    .append('|').append(mine!=null&&mine.renderGlowAbove()?'1':'0');
        }
        for (WeaponState weapon : weapons) {
            out.append('\n').append("W|").append(CoopDelimited.field(weapon.shipEntityId()))
                    .append('|').append(CoopDelimited.field(weapon.slotId()))
                    .append('|').append(CoopDelimited.field(weapon.weaponId()))
                    .append('|').append(weapon.cooldownRemainingMillis())
                    .append('|').append(weapon.ammoRemaining())
                    .append('|').append(weapon.firing() ? '1' : '0')
                    .append('|').append(weapon.disabled() ? '1' : '0').append('|').append(weapon.angle());
        }
        for (HitEvent hit : hitEvents) {
            out.append('\n').append("D|").append(CoopDelimited.field(hit.eventId()))
                    .append('|').append(hit.authorityTick())
                    .append('|').append(CoopDelimited.field(hit.sourceEntityId()))
                    .append('|').append(CoopDelimited.field(hit.targetEntityId()))
                    .append('|').append(CoopDelimited.field(hit.projectileEntityId()))
                    .append('|').append(hit.damage()).append('|').append(hit.empDamage())
                    .append('|').append(hit.shieldHit() ? '1' : '0')
                    .append('|').append(hit.fatal() ? '1' : '0')
                    .append('|').append(hit.hasPosition()?'1':'0').append('|').append(hit.hitX()).append('|').append(hit.hitY());
        }
        for (ShipState ship : shipStates) {
            out.append("\nS|").append(CoopDelimited.field(ship.entityId()))
                .append('|').append(CoopDelimited.field(ship.variantId()))
                .append('|').append(ship.hitpoints()).append('|').append(ship.currentFlux())
                .append('|').append(ship.hardFlux()).append('|').append(ship.combatReadiness())
                .append('|').append(ship.armorWidth()).append('|').append(ship.armorHeight())
                .append('|').append(CoopDelimited.field(ship.armor())).append('|').append(ship.vents())
                .append('|').append(ship.capacitors()).append('|').append(CoopDelimited.field(ship.hullMods()))
                .append('|').append(CoopDelimited.field(ship.wings()))
                .append('|').append(ship.phased() ? '1' : '0').append('|').append(ship.alpha());
            VisualState v=ship.visual();
            out.append('|').append(CoopDelimited.field(v.systemId())).append('|').append(v.systemState())
                .append('|').append(v.systemLevel()).append('|').append(v.phaseLevel())
                .append('|').append(v.extraAlpha()).append('|').append(v.extraAlpha2())
                .append('|').append(v.hullRgba()).append('|').append(v.engineRgba())
                .append('|').append(v.flameLength()).append('|').append(v.flameWidth()).append('|').append(v.flameGlow())
                .append('|').append(v.hulk()?'1':'0').append('|').append(v.venting()?'1':'0');
        }
        for (BeamState beam:beams) out.append("\nB|").append(beam.fromX()).append('|').append(beam.fromY())
            .append('|').append(beam.toX()).append('|').append(beam.toY()).append('|').append(beam.width())
            .append('|').append(beam.rgba()).append('|').append(beam.brightness())
            .append('|').append(CoopDelimited.field(beam.sourceEntityId())).append('|').append(CoopDelimited.field(beam.slotId()));
        for (Removal removal : removals) out.append("\nR|").append(CoopDelimited.field(removal.entityId()))
                .append('|').append(removal.tick()).append('|').append(removal.destroyed() ? '1' : '0');
        String body = out.toString();
        if (body.length() > MAX_BODY_CHARS) throw new IllegalArgumentException("authoritative combat frame exceeds " + MAX_BODY_CHARS + " chars");
        return body;
    }

    public static CoopCombatAuthorityFrame decodeBody(String body) {
        Objects.requireNonNull(body, "body");
        if (body.length() > MAX_BODY_CHARS) throw new IllegalArgumentException("authoritative combat frame exceeds " + MAX_BODY_CHARS + " chars");
        String[] lines = body.split("\n", -1);
        List<String> header = CoopDelimited.split(lines[0]);
        if ((header.size() != 10 && header.size() != 12 && header.size()!=13 && header.size()!=14) || !HEADER.equals(header.get(0))) throw new IllegalArgumentException("invalid authoritative combat header");
        int version = parseInt(header.get(1), "version");
        if (version < 1 || version > VERSION) throw new IllegalArgumentException("unsupported authoritative combat frame version: " + version);
        int entityCount = parseCount(header.get(7), MAX_ENTITIES, "entityCount");
        int weaponCount = parseCount(header.get(8), MAX_WEAPONS, "weaponCount");
        int hitCount = parseCount(header.get(9), MAX_HIT_EVENTS, "hitCount");
        if (header.size() != (version>=10 ? 14 : version>=6 ? 13 : version>=4 ? 12 : 10)) throw new IllegalArgumentException("version/header mismatch");
        int shipCount = version >= 4 ? parseCount(header.get(10), MAX_ENTITIES, "shipStateCount") : 0;
        int removalCount = version >= 4 ? parseCount(header.get(11), MAX_ENTITIES, "removalCount") : 0;
        int beamCount=version>=6 ? parseCount(header.get(12),256,"beam count") : 0;
        List<BeamState> beams=new ArrayList<>();
        if (lines.length != 1 + entityCount + weaponCount + hitCount + shipCount + removalCount + beamCount) throw new IllegalArgumentException("authoritative combat record count mismatch");
        List<EntityState> entities = new ArrayList<>(entityCount);
        List<WeaponState> weapons = new ArrayList<>(weaponCount);
        List<ShipState> details = new ArrayList<>();
        List<Removal> removals = new ArrayList<>();
        List<HitEvent> hits = new ArrayList<>(hitCount);
        for (int i = 1; i < lines.length; i++) {
            List<String> row = CoopDelimited.split(lines[i]);
            switch (row.get(0)) {
                case "E" -> {
                    int expectedFields = version == 1 ? 17 : (version == 2 ? 20 : version>=11 ? 37 : version>=10 ? 30 : version>=7 ? 25 : 22);
                    if (row.size() != expectedFields) throw new IllegalArgumentException("invalid entity row at line " + i + " for version " + version);
                    CoopSharedCombatFrame.EntityKind kind = parseEnum(CoopSharedCombatFrame.EntityKind.class, row.get(3), "entity kind");
                    CoopSharedCombatFrame.Side side = parseEnum(CoopSharedCombatFrame.Side.class, row.get(4), "entity side");
                    float x = parseFloat(row.get(7), "x"), y = parseFloat(row.get(8), "y");
                    float vx = parseFloat(row.get(9), "velocityX"), vy = parseFloat(row.get(10), "velocityY");
                    float facing = parseFloat(row.get(11), "facing"), angular = parseFloat(row.get(12), "angularVelocity");
                    float hull = parseFloat(row.get(13), "hullFraction"), flux = parseFloat(row.get(14), "fluxLevel");
                    if (version == 1) {
                        float legacyOn = parseFloat(row.get(15), "shieldFraction");
                        entities.add(new EntityState(row.get(1), row.get(2), kind, side, row.get(5), row.get(6),
                                x, y, vx, vy, facing, angular, hull, flux, legacyOn,
                                facing, 0f, 0f, parseBoolean(row.get(16), "alive")));
                    } else if (version == 2) {
                        float legacyOn = parseFloat(row.get(15), "shieldFraction");
                        entities.add(new EntityState(row.get(1), row.get(2), kind, side, row.get(5), row.get(6),
                                x, y, vx, vy, facing, angular, hull, flux, legacyOn,
                                parseFloat(row.get(16), "shieldFacing"), parseFloat(row.get(17), "shieldRadius"),
                                parseFloat(row.get(18), "shieldArc"), parseBoolean(row.get(19), "alive")));
                    } else {
                        entities.add(new EntityState(row.get(1), row.get(2), kind, side, row.get(5), row.get(6),
                                x, y, vx, vy, facing, angular, hull, flux,
                                parseBoolean(row.get(15), "shieldPresent"), parseBoolean(row.get(16), "shieldActive"),
                                parseEnum(CoopShieldType.class, row.get(17), "shield type"),
                                parseFloat(row.get(18), "shieldFacing"), parseFloat(row.get(19), "shieldRadius"),
                                parseFloat(row.get(20), "shieldArc"), parseBoolean(row.get(21), "alive"),
                                version>=7?row.get(22):"",version>=7?row.get(23):"",version>=7?row.get(24):"",
                                parseMissileVisual(row,version)));
                    }
                }
                case "W" -> {
                    if (row.size() != (version>=6 ? 9 : 8)) throw new IllegalArgumentException("invalid weapon row at line " + i);
                    weapons.add(new WeaponState(row.get(1), row.get(2), row.get(3), parseLong(row.get(4), "cooldownRemainingMillis"),
                            parseInt(row.get(5), "ammoRemaining"), parseBoolean(row.get(6), "firing"), parseBoolean(row.get(7), "disabled"),version>=6 ? parseFloat(row.get(8),"weapon angle") : 0f));
                }
                case "D" -> {
                    if (row.size() != (version>=7?13:10)) throw new IllegalArgumentException("invalid damage row at line " + i);
                    hits.add(new HitEvent(row.get(1), parseLong(row.get(2), "hitTick"), row.get(3), row.get(4), row.get(5),
                            parseFloat(row.get(6), "damage"), parseFloat(row.get(7), "empDamage"),
                            parseBoolean(row.get(8), "shieldHit"), parseBoolean(row.get(9), "fatal"),
                            version>=7 && parseBoolean(row.get(10),"hit position"),
                            version>=7?parseFloat(row.get(11),"hit x"):0,version>=7?parseFloat(row.get(12),"hit y"):0));
                }
                case "S" -> {
                    if (version < 4 || row.size() != (version >=9 ? 29 : version >=8 ? 28 : version >= 5 ? 16 : 14)) throw new IllegalArgumentException("invalid ship state row");
                    details.add(new ShipState(row.get(1), row.get(2), parseFloat(row.get(3), "HP"),
                            parseFloat(row.get(4), "flux"), parseFloat(row.get(5), "hardFlux"),
                            parseFloat(row.get(6), "CR"), parseInt(row.get(7), "armorWidth"),
                            parseInt(row.get(8), "armorHeight"), row.get(9), parseInt(row.get(10), "vents"),
                            parseInt(row.get(11), "capacitors"), row.get(12), row.get(13),
                            version >= 5 && parseBoolean(row.get(14),"phased"),
                            version >= 5 ? parseFloat(row.get(15),"alpha") : 1f,
                            version>=8?new VisualState(row.get(16),row.get(17),parseFloat(row.get(18),"system level"),
                                parseFloat(row.get(19),"phase level"),parseFloat(row.get(20),"extra alpha"),parseFloat(row.get(21),"extra alpha2"),
                                parseInt(row.get(22),"hull color"),parseInt(row.get(23),"engine color"),parseFloat(row.get(24),"flame length"),
                                parseFloat(row.get(25),"flame width"),parseFloat(row.get(26),"flame glow"),parseBoolean(row.get(27),"hulk"),version>=9&&parseBoolean(row.get(28),"venting"))
                                :VisualState.neutral()));
                }
                case "B" -> {
                    if(version<6 || row.size()!=(version>=7?10:8))throw new IllegalArgumentException("invalid beam row");
                    beams.add(new BeamState(parseFloat(row.get(1),"beam x"),parseFloat(row.get(2),"beam y"),
                        parseFloat(row.get(3),"beam end x"),parseFloat(row.get(4),"beam end y"),
                        parseFloat(row.get(5),"beam width"),parseInt(row.get(6),"beam rgba"),parseFloat(row.get(7),"brightness"),version>=7?row.get(8):"",version>=7?row.get(9):""));
                }
                case "R" -> {
                    if (version < 4 || row.size() != 4) throw new IllegalArgumentException("invalid removal row");
                    removals.add(new Removal(row.get(1), parseLong(row.get(2), "removalTick"),
                            parseBoolean(row.get(3), "destroyed")));
                }
                default -> throw new IllegalArgumentException("unknown authoritative combat record at line " + i);
            }
        }
        if (beams.size()!=beamCount || details.size() != shipCount || removals.size() != removalCount || entities.size() != entityCount
                || weapons.size() != weaponCount || hits.size() != hitCount)
            throw new IllegalArgumentException("record type counts mismatch");
        return new CoopCombatAuthorityFrame(header.get(2), header.get(3), header.get(4),
                parseLong(header.get(5), "authorityTick"), parseLong(header.get(6), "simulationMillis"), entities, weapons, hits, details, removals, beams,version>=10?parseLong(header.get(13),"authority clock"):-1);
    }

    /** Exact authority propulsion flags, not inferred from missile speed. */
    public record MissileVisual(int commands,boolean flamedOut,boolean fizzling,float flightTime,MineVisual mine){
        public MissileVisual(int commands,boolean flamedOut,boolean fizzling,float flightTime){this(commands,flamedOut,fizzling,flightTime,null);}
        public MissileVisual{if(commands<0||commands>127||!Float.isFinite(flightTime)||flightTime<0||flightTime>86400)throw new IllegalArgumentException("invalid missile propulsion");}
    }

    /** Native mine presentation only; the guest never advances the fuse or applies its damage. */
    public record MineVisual(boolean primed,float untilExplosion,float explosionRange,float glowRadius,float spriteAlpha,boolean renderGlowAbove){
        public MineVisual{
            if(!Float.isFinite(untilExplosion)||untilExplosion<0||untilExplosion>86400
                    ||!Float.isFinite(explosionRange)||explosionRange<0||explosionRange>1_000_000
                    ||!Float.isFinite(glowRadius)||glowRadius<0||glowRadius>1_000_000
                    ||!Float.isFinite(spriteAlpha)||spriteAlpha<0||spriteAlpha>1)
                throw new IllegalArgumentException("invalid mine presentation");
        }
    }
    private static MissileVisual parseMissileVisual(List<String> row,int version){
        if(version<10)return null;
        boolean present=parseBoolean(row.get(25),"missile propulsion present");
        MineVisual mine=version>=11&&parseBoolean(row.get(30),"mine presentation present")
                ?new MineVisual(parseBoolean(row.get(31),"mine primed"),parseFloat(row.get(32),"mine fuse remaining"),
                    parseFloat(row.get(33),"mine explosion range"),parseFloat(row.get(34),"mine glow radius"),
                    parseFloat(row.get(35),"mine sprite alpha"),parseBoolean(row.get(36),"mine glow above")):null;
        if(!present&&mine!=null)throw new IllegalArgumentException("mine presentation requires missile propulsion");
        return present?new MissileVisual(parseInt(row.get(26),"missile commands"),parseBoolean(row.get(27),"missile flamed out"),
                parseBoolean(row.get(28),"missile fizzling"),parseFloat(row.get(29),"missile flight time"),mine):null;
    }

    public record EntityState(String entityId, String ownerPlayerId, CoopSharedCombatFrame.EntityKind kind,
                              CoopSharedCombatFrame.Side side, String specId, String displayName,
                              float x, float y, float velocityX, float velocityY, float facing,
                              float angularVelocity, float hullFraction, float fluxLevel,
                              boolean shieldPresent, boolean shieldActive, CoopShieldType shieldType,
                              float shieldFacing, float shieldRadius, float shieldArc, boolean alive,
                              String sourceEntityId, String sourceSlotId, String sourceWeaponId, MissileVisual propulsion) {
        public EntityState(String entityId,String ownerPlayerId,CoopSharedCombatFrame.EntityKind kind,
                CoopSharedCombatFrame.Side side,String specId,String displayName,float x,float y,float velocityX,
                float velocityY,float facing,float angularVelocity,float hullFraction,float fluxLevel,
                boolean shieldPresent,boolean shieldActive,CoopShieldType shieldType,float shieldFacing,
                float shieldRadius,float shieldArc,boolean alive,String sourceEntityId,String sourceSlotId,String sourceWeaponId) {
            this(entityId,ownerPlayerId,kind,side,specId,displayName,x,y,velocityX,velocityY,facing,angularVelocity,
                hullFraction,fluxLevel,shieldPresent,shieldActive,shieldType,shieldFacing,shieldRadius,shieldArc,alive,sourceEntityId,sourceSlotId,sourceWeaponId,null);
        }
        public EntityState withPropulsion(MissileVisual value){return new EntityState(entityId,ownerPlayerId,kind,side,specId,displayName,x,y,velocityX,velocityY,facing,angularVelocity,hullFraction,fluxLevel,shieldPresent,shieldActive,shieldType,shieldFacing,shieldRadius,shieldArc,alive,sourceEntityId,sourceSlotId,sourceWeaponId,value);}
        public EntityState {
            sourceEntityId=CoopDelimited.normalize(sourceEntityId); sourceSlotId=CoopDelimited.normalize(sourceSlotId);
            sourceWeaponId=CoopDelimited.normalize(sourceWeaponId);
            entityId = requireText(entityId, "entityId");
            ownerPlayerId = ownerPlayerId == null ? "" : ownerPlayerId.trim();
            kind = Objects.requireNonNull(kind, "kind");
            if(propulsion!=null&&kind!=CoopSharedCombatFrame.EntityKind.MISSILE)throw new IllegalArgumentException("propulsion requires missile");
            side = Objects.requireNonNull(side, "side");
            shieldType = Objects.requireNonNull(shieldType, "shieldType");
            specId = CoopDelimited.normalize(specId);
            displayName = CoopDelimited.normalize(displayName);
            x = finite(x, "x"); y = finite(y, "y"); velocityX = finite(velocityX, "velocityX"); velocityY = finite(velocityY, "velocityY");
            facing = normalizeAngle(finite(facing, "facing")); angularVelocity = finite(angularVelocity, "angularVelocity");
            hullFraction = clampFraction(hullFraction, "hullFraction");
            fluxLevel = clampFraction(fluxLevel, "fluxLevel");
            shieldFacing = normalizeAngle(finite(shieldFacing, "shieldFacing"));
            shieldRadius = finite(shieldRadius, "shieldRadius");
            if (shieldRadius < 0f || shieldRadius > 2_000f) throw new IllegalArgumentException("shieldRadius out of bounds");
            shieldArc = finite(shieldArc, "shieldArc");
            if (shieldArc < 0f || shieldArc > 360f) throw new IllegalArgumentException("shieldArc out of bounds");
            if (shieldActive && !shieldPresent) throw new IllegalArgumentException("active shield must be present");
            if (!shieldPresent && shieldType != CoopShieldType.NONE) throw new IllegalArgumentException("absent shield must use NONE type");
            if (shieldPresent && shieldType == CoopShieldType.NONE) throw new IllegalArgumentException("present shield must have a non-NONE type");
            if (!shieldPresent && (shieldRadius != 0f || shieldArc != 0f)) throw new IllegalArgumentException("absent shield must have zero geometry");
        }

        public EntityState(String entityId,String ownerPlayerId,CoopSharedCombatFrame.EntityKind kind,
                CoopSharedCombatFrame.Side side,String specId,String displayName,float x,float y,float velocityX,
                float velocityY,float facing,float angularVelocity,float hullFraction,float fluxLevel,
                boolean shieldPresent,boolean shieldActive,CoopShieldType shieldType,float shieldFacing,
                float shieldRadius,float shieldArc,boolean alive) {
            this(entityId,ownerPlayerId,kind,side,specId,displayName,x,y,velocityX,velocityY,facing,angularVelocity,
                hullFraction,fluxLevel,shieldPresent,shieldActive,shieldType,shieldFacing,shieldRadius,shieldArc,alive,"","","");
        }
        public EntityState withOrigin(String source,String slot,String weapon) {
            return new EntityState(entityId,ownerPlayerId,kind,side,specId,displayName,x,y,velocityX,velocityY,
                facing,angularVelocity,hullFraction,fluxLevel,shieldPresent,shieldActive,shieldType,
                shieldFacing,shieldRadius,shieldArc,alive,source,slot,weapon,propulsion);
        }

        /** Compatibility constructor for schema v1/v2 snapshots using the old 0/1 shieldOn field. */
        public EntityState(String entityId, String ownerPlayerId, CoopSharedCombatFrame.EntityKind kind,
                           CoopSharedCombatFrame.Side side, String specId, String displayName,
                           float x, float y, float velocityX, float velocityY, float facing,
                           float angularVelocity, float hullFraction, float fluxLevel,
                           float legacyShieldOn, float shieldFacing, float shieldRadius, float shieldArc, boolean alive) {
            this(entityId, ownerPlayerId, kind, side, specId, displayName, x, y, velocityX, velocityY,
                    facing, angularVelocity, hullFraction, fluxLevel,
                    legacyShieldPresent(legacyShieldOn, shieldRadius, shieldArc), legacyShieldOn(legacyShieldOn),
                    legacyShieldPresent(legacyShieldOn, shieldRadius, shieldArc) ? CoopShieldType.UNKNOWN : CoopShieldType.NONE,
                    shieldFacing, shieldRadius, shieldArc, alive);
        }

        /** Compatibility constructor for old call sites which captured only a 0/1 shieldOn value. */
        public EntityState(String entityId, String ownerPlayerId, CoopSharedCombatFrame.EntityKind kind,
                           CoopSharedCombatFrame.Side side, String specId, String displayName,
                           float x, float y, float velocityX, float velocityY, float facing,
                           float angularVelocity, float hullFraction, float fluxLevel,
                           float legacyShieldOn, boolean alive) {
            this(entityId, ownerPlayerId, kind, side, specId, displayName, x, y, velocityX, velocityY,
                    facing, angularVelocity, hullFraction, fluxLevel, legacyShieldOn, facing, 0f, 0f, alive);
        }

        /** @deprecated This legacy accessor is an on/off projection, not a shield-strength fraction. */
        @Deprecated
        public float shieldFraction() { return shieldActive ? 1f : 0f; }

        private static boolean legacyShieldOn(float value) {
            if (!Float.isFinite(value)) throw new IllegalArgumentException("legacy shieldOn must be finite");
            return value > 0f;
        }
        private static boolean legacyShieldPresent(float on, float radius, float arc) {
            if (!Float.isFinite(on) || !Float.isFinite(radius) || !Float.isFinite(arc))
                throw new IllegalArgumentException("legacy shield values must be finite");
            return on > 0f || radius > 0f || arc > 0f;
        }
    }

    public record WeaponState(String shipEntityId, String slotId, String weaponId,
                              long cooldownRemainingMillis, int ammoRemaining, boolean firing, boolean disabled, float angle) {
        public WeaponState(String shipEntityId,String slotId,String weaponId,long cooldownRemainingMillis,
                int ammoRemaining,boolean firing,boolean disabled) {
            this(shipEntityId,slotId,weaponId,cooldownRemainingMillis,ammoRemaining,firing,disabled,0f);
        }
        public WeaponState {
            finite(angle,"weapon angle");
            shipEntityId = requireText(shipEntityId, "shipEntityId"); slotId = requireText(slotId, "slotId");
            weaponId = requireText(weaponId, "weaponId");
            if (cooldownRemainingMillis < 0) throw new IllegalArgumentException("cooldown must be non-negative");
            if (ammoRemaining < -1) throw new IllegalArgumentException("ammoRemaining must be -1 (unknown/unlimited) or non-negative");
        }
    }

    public record HitEvent(String eventId, long authorityTick, String sourceEntityId, String targetEntityId,
                           String projectileEntityId, float damage, float empDamage, boolean shieldHit, boolean fatal,
                           boolean hasPosition,float hitX,float hitY) {
        public HitEvent(String eventId,long authorityTick,String sourceEntityId,String targetEntityId,
                String projectileEntityId,float damage,float empDamage,boolean shieldHit,boolean fatal) {
            this(eventId,authorityTick,sourceEntityId,targetEntityId,projectileEntityId,damage,empDamage,shieldHit,fatal,false,0,0);
        }
        public HitEvent {
            finite(hitX,"hit x");finite(hitY,"hit y");
            eventId = requireText(eventId, "eventId");
            if (authorityTick < 0) throw new IllegalArgumentException("hit event tick must be non-negative");
            sourceEntityId = sourceEntityId == null ? "" : sourceEntityId.trim();
            targetEntityId = requireText(targetEntityId, "targetEntityId");
            projectileEntityId = projectileEntityId == null ? "" : projectileEntityId.trim();
            damage = nonNegativeFinite(damage, "damage"); empDamage = nonNegativeFinite(empDamage, "empDamage");
        }
    }

    private static <T> List<T> immutable(List<T> input) {
        return input == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(input));
    }
    private static String requireText(String value, String name) {
        Objects.requireNonNull(value, name); String text = value.trim();
        if (text.isEmpty()) throw new IllegalArgumentException(name + " must not be blank"); return text;
    }
    private static float finite(float value, String name) {
        if (!Float.isFinite(value)) throw new IllegalArgumentException(name + " must be finite"); return value;
    }
    private static float nonNegativeFinite(float value, String name) {
        finite(value, name); if (value < 0) throw new IllegalArgumentException(name + " must be non-negative"); return value;
    }
    private static float clampFraction(float value, String name) { return Math.max(0f, Math.min(1f, finite(value, name))); }
    private static float normalizeAngle(float value) { float n = value % 360f; return n < 0f ? n + 360f : n; }
    private static int parseCount(String raw, int max, String name) { int value = parseInt(raw, name); if (value < 0 || value > max) throw new IllegalArgumentException("invalid " + name + ": " + value); return value; }
    private static int parseInt(String raw, String name) { try { return Integer.parseInt(raw.trim()); } catch (RuntimeException ex) { throw new IllegalArgumentException("invalid " + name, ex); } }
    private static long parseLong(String raw, String name) { try { return Long.parseLong(raw.trim()); } catch (RuntimeException ex) { throw new IllegalArgumentException("invalid " + name, ex); } }
    private static float parseFloat(String raw, String name) { try { return Float.parseFloat(raw.trim()); } catch (RuntimeException ex) { throw new IllegalArgumentException("invalid " + name, ex); } }
    private static boolean parseBoolean(String raw, String name) { if ("1".equals(raw)) return true; if ("0".equals(raw)) return false; throw new IllegalArgumentException("invalid " + name); }
    private static <E extends Enum<E>> E parseEnum(Class<E> type, String raw, String name) { try { return Enum.valueOf(type, raw.trim()); } catch (RuntimeException ex) { throw new IllegalArgumentException("invalid " + name, ex); } }
}
