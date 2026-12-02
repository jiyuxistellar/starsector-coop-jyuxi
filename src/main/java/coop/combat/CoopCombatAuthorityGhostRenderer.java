package coop.combat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.combat.BaseCombatLayeredRenderingPlugin;
import com.fs.starfarer.api.combat.CombatEngineLayers;
import com.fs.starfarer.api.combat.CombatEntityAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.loading.ProjectileSpecAPI;
import com.fs.starfarer.api.loading.MissileSpecAPI;
import com.fs.starfarer.api.combat.ViewportAPI;
import com.fs.starfarer.api.graphics.SpriteAPI;
import org.lwjgl.util.vector.Vector2f;
import org.lwjgl.opengl.GL11;
import coop.util.CoopLog;

import java.awt.Color;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Presentation-only view of host-resolved combat entities on the guest. Ships, fighters, drones,
 * missiles and resolvable projectile sprites are rendered as translucent ghosts; fresh damage events
 * add a short tint to their target. These visuals never enter the local collision grid, apply damage,
 * or influence the local battle result.
 */
public final class CoopCombatAuthorityGhostRenderer extends BaseCombatLayeredRenderingPlugin {
    private final boolean renderShips;
    private final String localPlayerId;
    private final CoopCombatInterpolationBuffer interpolation;
    private final AtomicBoolean expired = new AtomicBoolean(false);
    private static final long HIT_FLASH_DURATION_MILLIS = 220L;
    private static final long AUTHORITY_FRAME_INTERVAL_MILLIS = 100L;
    private static final int MAX_ACTIVE_HIT_FLASHES = 128;
    private static final int MAX_REMEMBERED_HIT_EVENTS = 4096;
    private static final Color GHOST_COLOR = new Color(138, 224, 255);
    private static final Color HIT_FLASH_COLOR = new Color(255, 104, 72);

    private final Map<String, SpriteAPI> spritesByEntityKey = new LinkedHashMap<>();
    private final Map<String, Float> radiusByEntityId = new LinkedHashMap<>();
    private final Map<String, String> ownerByEntityId = new LinkedHashMap<>();
    private final Map<String, Long> hitFlashUntilByEntityId = new LinkedHashMap<>();
    private final Set<String> seenHitEventIds = new LinkedHashSet<>();
    private final Deque<String> seenHitEventOrder = new ArrayDeque<>();
    private long lastRenderFailureLogAt;
    private java.util.List<CoopCombatAuthorityFrame.BeamState> beams=java.util.List.of();
    private long beamReceivedAt;

    public CoopCombatAuthorityGhostRenderer(String sessionId, String battleId, String authorityPlayerId,
                                             String localPlayerId) {
        this(sessionId,battleId,authorityPlayerId,localPlayerId,true);
    }
    public CoopCombatAuthorityGhostRenderer(String sessionId,String battleId,String authorityPlayerId,
            String localPlayerId,boolean renderShips) {
        super(CombatEngineLayers.ABOVE_SHIPS_LAYER);
        this.renderShips=renderShips;
        this.localPlayerId = localPlayerId == null ? "" : localPlayerId;
        this.interpolation = new CoopCombatInterpolationBuffer(sessionId, battleId, authorityPlayerId);
    }

    /** Called only after the authority-frame replica accepted its sender, battle and tick. */
    public synchronized boolean offer(CoopCombatAuthorityFrame authorityFrame, String senderId, long receivedAtMillis) {
        return offer(authorityFrame, senderId, receivedAtMillis, java.util.List.of());
    }

    /**
     * Offers validated state plus newly-deduplicated hit events. Hit events only tint the guest's
     * render-only ghost for a short flash; this adapter never applies damage or campaign effects.
     */
    public synchronized boolean offer(CoopCombatAuthorityFrame authorityFrame, String senderId,
                                       long receivedAtMillis,
                                       java.util.List<CoopCombatAuthorityFrame.HitEvent> newHitEvents) {
        if (expired.get() || authorityFrame == null) return false;
        try {
            java.util.List<CoopSharedCombatFrame.EntityState> entities = new java.util.ArrayList<>(authorityFrame.entities().size());
            Map<String, String> newOwners = new LinkedHashMap<>();
            Map<String, Float> newRadii = new LinkedHashMap<>();
            for (CoopCombatAuthorityFrame.EntityState entity : authorityFrame.entities()) {
                entities.add(toSharedEntity(entity));
                newOwners.put(entity.entityId(), entity.ownerPlayerId());
                float radius = visualRadiusForEntity(entity.kind(), entity.specId());
                if (radius > 0f) newRadii.put(entity.entityId(), radius);
            }
            CoopSharedCombatFrame frame = new CoopSharedCombatFrame(authorityFrame.sessionId(),
                    authorityFrame.battleId(), authorityFrame.authorityPlayerId(), authorityFrame.authorityTick(),
                    authorityFrame.simulationMillis(), entities);
            if (!interpolation.offer(frame, senderId, receivedAtMillis)) return false;
            beams=authorityFrame.beams();beamReceivedAt=receivedAtMillis;
            ownerByEntityId.clear(); ownerByEntityId.putAll(newOwners);
            radiusByEntityId.clear(); radiusByEntityId.putAll(newRadii);
            rememberHitEvents(newHitEvents, newOwners, receivedAtMillis, authorityFrame.authorityTick());
            return true;
        } catch (RuntimeException | LinkageError ex) {
            logRenderFailure("Coop authoritative frame rejected by presentation layer", ex);
            return false;
        }
    }


    static CoopSharedCombatFrame.EntityState toSharedEntity(CoopCombatAuthorityFrame.EntityState entity) {
        if (entity == null) throw new IllegalArgumentException("entity must not be null");
        return new CoopSharedCombatFrame.EntityState(entity.entityId(), entity.kind(), entity.side(),
                entity.specId(), entity.displayName(), entity.x(), entity.y(), entity.velocityX(),
                entity.velocityY(), entity.facing(), entity.angularVelocity(), entity.hullFraction(),
                entity.fluxLevel(), entity.shieldPresent(), entity.shieldActive(), entity.shieldType(),
                entity.shieldFacing(), entity.shieldRadius(), entity.shieldArc(), entity.alive());
    }

    private void rememberHitEvents(java.util.List<CoopCombatAuthorityFrame.HitEvent> events,
                                   Map<String, String> frameEntityOwners, long receivedAtMillis,
                                   long latestAuthorityTickForEventWindow) {
        if (events == null || events.isEmpty()) return;
        purgeExpiredHitFlashes(receivedAtMillis);
        for (CoopCombatAuthorityFrame.HitEvent event : events) {
            if (event == null || event.eventId() == null || event.eventId().isBlank()
                    || !seenHitEventIds.add(event.eventId())) continue;
            seenHitEventOrder.addLast(event.eventId());
            while (seenHitEventOrder.size() > MAX_REMEMBERED_HIT_EVENTS) {
                seenHitEventIds.remove(seenHitEventOrder.removeFirst());
            }
            String targetId = event.targetEntityId();
            // The authority repeats a recent-event window to survive dropped snapshots. Account for
            // event age so an old recovered hit is not presented as though it just happened.
            long ageTicks = Math.max(0L, latestAuthorityTickForEventWindow - event.authorityTick());
            long estimatedAgeMillis = ageTicks > Long.MAX_VALUE / AUTHORITY_FRAME_INTERVAL_MILLIS
                    ? Long.MAX_VALUE : ageTicks * AUTHORITY_FRAME_INTERVAL_MILLIS;
            long remainingMillis = HIT_FLASH_DURATION_MILLIS - estimatedAgeMillis;
            // Only flash an entity actually present in the accepted frame. Damage feedback is a
            // presentation cue and must not invent entities or resurrect a removed target.
            if (remainingMillis <= 0L || targetId == null || targetId.isBlank()
                    || !frameEntityOwners.containsKey(targetId)) continue;
            long eventExpiresAt = receivedAtMillis > Long.MAX_VALUE - remainingMillis
                    ? Long.MAX_VALUE : receivedAtMillis + remainingMillis;
            hitFlashUntilByEntityId.remove(targetId);
            hitFlashUntilByEntityId.put(targetId, eventExpiresAt);
            while (hitFlashUntilByEntityId.size() > MAX_ACTIVE_HIT_FLASHES) {
                String oldest = hitFlashUntilByEntityId.keySet().iterator().next();
                hitFlashUntilByEntityId.remove(oldest);
            }
        }
    }

    private void purgeExpiredHitFlashes(long nowMillis) {
        hitFlashUntilByEntityId.entrySet().removeIf(entry -> entry.getValue() <= nowMillis);
    }

    private synchronized boolean isHitFlashActive(String entityId, long nowMillis) {
        purgeExpiredHitFlashes(nowMillis);
        Long expiresAt = hitFlashUntilByEntityId.get(entityId);
        return expiresAt != null && expiresAt > nowMillis;
    }

    synchronized int activeHitFlashCount(long nowMillis) {
        purgeExpiredHitFlashes(nowMillis);
        return hitFlashUntilByEntityId.size();
    }

    public void expire() {
        expired.set(true);
        interpolation.clear();
        synchronized (this) {
            beams=java.util.List.of();beamReceivedAt=0;
            ownerByEntityId.clear();
            radiusByEntityId.clear();
            hitFlashUntilByEntityId.clear();
            seenHitEventIds.clear();
            seenHitEventOrder.clear();
            spritesByEntityKey.clear();
        }
    }

    @Override public void init(CombatEntityAPI entity) { super.init(entity); }
    @Override public boolean isExpired() { return expired.get(); }
    @Override public float getRenderRadius() { return 100_000_000f; }

    @Override
    public void render(CombatEngineLayers layer, ViewportAPI viewport) {
        if (expired.get() || viewport == null || layer != CombatEngineLayers.ABOVE_SHIPS_LAYER) return;
        CoopCombatInterpolationBuffer.RenderedFrame frame;
        try { frame = interpolation.sample(System.currentTimeMillis()); }
        catch (RuntimeException ex) { return; }
        if(renderShips)renderBeams(viewport);
        if (frame.entities().isEmpty()) return;

        for (CoopCombatInterpolationBuffer.RenderedEntity rendered : frame.entities().values()) {
            CoopSharedCombatFrame.EntityState state = rendered.state();
            if (state == null || !state.alive()) continue;
            if (!renderShips) continue; // Native presentation now owns all engine objects and effects.
            if (state.kind() != CoopSharedCombatFrame.EntityKind.SHIP
                    && state.kind() != CoopSharedCombatFrame.EntityKind.FIGHTER
                    && state.kind() != CoopSharedCombatFrame.EntityKind.DRONE
                    && state.kind() != CoopSharedCombatFrame.EntityKind.MISSILE
                    && state.kind() != CoopSharedCombatFrame.EntityKind.PROJECTILE) continue;
            String entityId = state.localEntityId();
            String owner;
            float radius;
            synchronized (this) {
                owner = ownerByEntityId.getOrDefault(entityId, "");
                radius = radiusByEntityId.getOrDefault(entityId, 0f);
            }
            // The guest's own ship already exists as a native entity, so avoid doubling its hull.
            // Still draw the authority's shield arc: local shield visuals can disagree with host state.
            boolean hitFlash = isHitFlashActive(entityId, System.currentTimeMillis());
            boolean skipGhostSprite = CoopCombatEntityReconciler.isShip(state.kind())
                    && !localPlayerId.isBlank() && localPlayerId.equals(owner) && !hitFlash;
            if (radius <= 0f) continue;
            Vector2f location = new Vector2f(state.x(), state.y());
            float visibleRadius = Math.max(radius, state.shieldRadius());
            if (!viewport.isNearViewport(location, visibleRadius + 50f)) continue;
            if (!skipGhostSprite) {
                SpriteAPI sprite = spriteForEntity(state.kind(), state.specId());
                if (sprite == null && (state.kind()==CoopSharedCombatFrame.EntityKind.PROJECTILE
                        || state.kind()==CoopSharedCombatFrame.EntityKind.MISSILE)) renderTransientMarker(state,radius,viewport);
                if (sprite != null) {
                    float oldWidth = sprite.getWidth();
                    float oldHeight = sprite.getHeight();
                    float oldAngle = sprite.getAngle();
                    float oldAlpha = sprite.getAlphaMult();
                    Color oldColor = sprite.getColor();
                    try {
                        float largest = Math.max(oldWidth, oldHeight);
                        if (largest > 0f) {
                            float scale = (radius * 2f) / largest;
                            sprite.setSize(oldWidth * scale, oldHeight * scale);
                        }
                        sprite.setAngle(state.facing());
                        sprite.setColor(hitFlash ? HIT_FLASH_COLOR : GHOST_COLOR);
                        float baseAlpha = hitFlash ? 0.82f : (state.kind() == CoopSharedCombatFrame.EntityKind.MISSILE
                                || state.kind() == CoopSharedCombatFrame.EntityKind.PROJECTILE ? 0.68f : 0.42f);
                        sprite.setAlphaMult(Math.max(0f, Math.min(1f,
                                viewport.getAlphaMult() * (rendered.stale() ? Math.min(0.18f, baseAlpha) : baseAlpha))));
                        sprite.renderAtCenter(state.x(), state.y());
                    } catch (RuntimeException | LinkageError ex) {
                        logRenderFailure("Coop authority ghost render failed hull=" + state.specId(), ex);
                    } finally {
                        try {
                            sprite.setSize(oldWidth, oldHeight);
                            sprite.setAngle(oldAngle);
                            sprite.setColor(oldColor);
                            sprite.setAlphaMult(oldAlpha);
                        } catch (RuntimeException | LinkageError ignored) { }
                    }
                }
            }
            renderShieldArc(state, rendered.stale());
        }
    }

    /** Draws a render-only shield outline from host-captured geometry; it never changes engine state. */
    private void renderShieldArc(CoopSharedCombatFrame.EntityState state, boolean stale) {
        if (state.kind() == CoopSharedCombatFrame.EntityKind.PROJECTILE
                || state.kind() == CoopSharedCombatFrame.EntityKind.MISSILE
                || !state.shieldPresent() || !state.shieldActive()
                || state.shieldRadius() <= 0f || state.shieldArc() <= 0f) return;
        Color color = state.shieldType() == CoopShieldType.PHASE ? new Color(180, 125, 255) : switch (state.side()) {
            case FRIENDLY -> new Color(75, 205, 255);
            case HOSTILE -> new Color(255, 126, 86);
            case NEUTRAL -> new Color(205, 205, 220);
        };
        float alpha = stale ? 0.24f : 0.78f;
        float halfArc = Math.min(360f, state.shieldArc()) * 0.5f;
        int segments = Math.max(8, Math.min(64, (int) Math.ceil(state.shieldArc() / 4f)));
        double start = Math.toRadians(state.shieldFacing() - halfArc);
        double step = Math.toRadians(state.shieldArc()) / segments;
        GL11.glPushAttrib(GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT | GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT);
        try {
            GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glEnable(GL11.GL_LINE_SMOOTH);
            GL11.glLineWidth(1.6f);
            GL11.glColor4f(color.getRed() / 255f, color.getGreen() / 255f,
                    color.getBlue() / 255f, alpha);
            GL11.glBegin(GL11.GL_LINE_STRIP);
            for (int i = 0; i <= segments; i++) {
                double angle = start + step * i;
                GL11.glVertex2d(state.x() + Math.cos(angle) * state.shieldRadius(),
                        state.y() + Math.sin(angle) * state.shieldRadius());
            }
            GL11.glEnd();
        } catch (RuntimeException | LinkageError ex) {
            logRenderFailure("Coop authority shield outline render failed", ex);
        } finally {
            GL11.glPopAttrib();
        }
    }

    private synchronized SpriteAPI spriteForEntity(CoopSharedCombatFrame.EntityKind kind, String specId) {
        if (kind == null || specId == null || specId.isBlank()) return null;
        String key = kind.name() + "\u0000" + specId;
        if (spritesByEntityKey.containsKey(key)) return spritesByEntityKey.get(key);
        SpriteAPI sprite = null;
        try {
            if (kind == CoopSharedCombatFrame.EntityKind.PROJECTILE) {
                ProjectileSpecAPI spec = (ProjectileSpecAPI) Global.getSettings()
                        .getSpec(ProjectileSpecAPI.class, specId, false);
                String spriteName = spec == null ? null : spec.getBulletSpriteName();
                if (spriteName != null && !spriteName.isBlank()) {
                    sprite = Global.getSettings().getSprite(spriteName);
                }
            } else if (kind == CoopSharedCombatFrame.EntityKind.MISSILE) {
                MissileSpecAPI spec = (MissileSpecAPI) Global.getSettings()
                        .getSpec(MissileSpecAPI.class, specId, false);
                ShipHullSpecAPI hull = spec == null ? null : spec.getHullSpec();
                if (hull == null) hull = Global.getSettings().getHullSpec(specId);
                String spriteName = hull == null ? null : hull.getSpriteName();
                if (spriteName != null && !spriteName.isBlank()) {
                    sprite = Global.getSettings().getSprite(spriteName);
                }
            } else if (kind == CoopSharedCombatFrame.EntityKind.SHIP
                    || kind == CoopSharedCombatFrame.EntityKind.FIGHTER
                    || kind == CoopSharedCombatFrame.EntityKind.DRONE) {
                ShipHullSpecAPI spec = Global.getSettings().getHullSpec(specId);
                String spriteName = spec == null ? null : spec.getSpriteName();
                if (spriteName != null && !spriteName.isBlank()) {
                    sprite = Global.getSettings().getSprite(spriteName);
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            // Missing or mod-specific projectile visuals are presentation-only failures; skip them.
            sprite = null;
        }
        spritesByEntityKey.put(key, sprite);
        return sprite;
    }

    private float visualRadiusForEntity(CoopSharedCombatFrame.EntityKind kind, String specId) {
        if (kind == CoopSharedCombatFrame.EntityKind.MISSILE) return radiusForMissile(specId);
        if (kind == CoopSharedCombatFrame.EntityKind.SHIP
                || kind == CoopSharedCombatFrame.EntityKind.FIGHTER
                || kind == CoopSharedCombatFrame.EntityKind.DRONE) {
            return radiusForHull(specId);
        }
        if (kind == CoopSharedCombatFrame.EntityKind.PROJECTILE) {
            return radiusForProjectile(specId);
        }
        return 0f;
    }

    private float radiusForHull(String hullId) {
        try {
            ShipHullSpecAPI spec = Global.getSettings().getHullSpec(hullId);
            if (spec == null) return 0f;
            float radius = spec.getCollisionRadius();
            return Float.isFinite(radius) && radius > 0f ? Math.min(radius, 2_000f) : 0f;
        } catch (RuntimeException | LinkageError ex) { return 0f; }
    }

    private float radiusForMissile(String missileSpecId) {
        try {
            MissileSpecAPI spec = (MissileSpecAPI) Global.getSettings()
                    .getSpec(MissileSpecAPI.class, missileSpecId, false);
            ShipHullSpecAPI hull = spec == null ? null : spec.getHullSpec();
            if (hull == null) hull = Global.getSettings().getHullSpec(missileSpecId);
            if (hull == null) return 6f;
            float radius = hull.getCollisionRadius();
            return Float.isFinite(radius) && radius > 0f ? Math.min(radius, 2_000f) : 0f;
        } catch (RuntimeException | LinkageError ex) { return 6f; }
    }

    private float radiusForProjectile(String projectileSpecId) {
        try {
            ProjectileSpecAPI spec = (ProjectileSpecAPI) Global.getSettings()
                    .getSpec(ProjectileSpecAPI.class, projectileSpecId, false);
            if (spec == null) return 3f;
            float width = spec.getWidth();
            float length = spec.getLength();
            if (!Float.isFinite(width)) width = 0f;
            if (!Float.isFinite(length)) length = 0f;
            float radius = Math.max(width, length) * 0.5f;
            // Some projectile specs omit width/length while supplying a valid bullet sprite.
            // A tiny but visible fallback is preferable to magnifying a shot to ship size.
            if (radius <= 0f) radius = 3f;
            return Math.max(2f, Math.min(radius, 100f));
        } catch (RuntimeException | LinkageError ex) { return 3f; }
    }

    private synchronized void renderBeams(ViewportAPI viewport) {
        if(System.currentTimeMillis()-beamReceivedAt>250)return;
        for(var beam:beams) drawSegment(beam.fromX(),beam.fromY(),beam.toX(),beam.toY(),
            Math.max(1f,Math.min(8f,beam.width())),new Color(beam.rgba(),true),beam.brightness()*viewport.getAlphaMult());
    }
    private void renderTransientMarker(CoopSharedCombatFrame.EntityState s,float radius,ViewportAPI viewport) {
        double a=Math.toRadians(s.facing());float size=Math.max(3f,Math.min(18f,radius));
        drawSegment(s.x(),s.y(),s.x()-(float)Math.cos(a)*size,s.y()-(float)Math.sin(a)*size,
            s.kind()==CoopSharedCombatFrame.EntityKind.MISSILE?3f:2f,new Color(255,210,125),viewport.getAlphaMult());
    }
    private static void drawSegment(float x,float y,float endX,float endY,float width,Color color,float alpha) {
        GL11.glPushAttrib(GL11.GL_CURRENT_BIT|GL11.GL_LINE_BIT|GL11.GL_ENABLE_BIT|GL11.GL_COLOR_BUFFER_BIT);
        try {
            GL11.glDisable(GL11.GL_TEXTURE_2D);GL11.glEnable(GL11.GL_BLEND);
            GL11.glBlendFunc(GL11.GL_SRC_ALPHA,GL11.GL_ONE_MINUS_SRC_ALPHA);
            GL11.glLineWidth(width);GL11.glColor4f(color.getRed()/255f,color.getGreen()/255f,color.getBlue()/255f,
                Math.max(0f,Math.min(1f,alpha))*color.getAlpha()/255f);
            GL11.glBegin(GL11.GL_LINES);GL11.glVertex2f(x,y);GL11.glVertex2f(endX,endY);GL11.glEnd();
        } finally { GL11.glPopAttrib(); }
    }

    private void logRenderFailure(String message, Throwable ex) {
        long now = System.currentTimeMillis();
        if (now - lastRenderFailureLogAt >= 5_000L) {
            lastRenderFailureLogAt = now;
            CoopLog.warn(CoopCombatAuthorityGhostRenderer.class, message, ex);
        }
    }
}
