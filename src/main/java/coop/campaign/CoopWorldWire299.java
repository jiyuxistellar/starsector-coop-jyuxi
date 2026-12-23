package coop.campaign;

import coop.colony.CoopColonyManagement;
import coop.colony.CoopColonySync;
import coop.colony.CoopExpeditionWarning;
import coop.colony.CoopRaidOutcomeSync;
import coop.fleet.CoopFleetSnapshot;
import coop.fleet.CoopNpcFleetMotion;
import coop.fleet.CoopNpcFleetSetSnapshot;
import coop.fleet.CoopNpcFleetSnapshot;
import coop.fleet.CoopPlayerFleetRelayCodec;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.net.CoopOutboundDiscardListener;
import coop.net.CoopReliableTextParts;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * Typed world-address boundary for the loaded campaign.
 *
 * Colony/body/market DTOs, ledgers and persisted colony records stay local-native. Location
 * tokens may stay canonical on receive: the root integration validates them and resolves directly
 * to LocationAPI objects, because duplicate native system IDs cannot represent the object identity.
 * Transform exactly once at receive/send boundaries. This class never renames an engine entity.
 *
 * The Index adapter must pass explicit core IDs/runtime coop IDs through, resolve reserved stable
 * addresses strictly, and return null (or throw) for an unknown/ambiguous stable address. Do not
 * identity-fallback an unresolved reserved address to sector.getEntityById.
 *
 * Important: a native system ID may name multiple LocationAPI objects. The string-only adapter
 * cannot repair that loss of information. The capture/resolver object-level changes in the
 * accompanying integration notes remain necessary; this utility does not claim to solve them.
 */
public final class CoopWorldWire299 {
    private static final String MARKET_INTERACTION_PREFIX = "coop:market:";

    private CoopWorldWire299() { }

    /** Implement with the current per-sector CoopWorldIdentity, composed with hidden-market alias. */
    public interface Index {
        // Root integration special case: toLocalLocation may validate and KEEP a canonical
        // location token; only native object resolvers can preserve duplicate-system identity.
        String toWireEntity(String local);
        String toLocalEntity(String wire);
        String toWireMarket(String local);
        String toLocalMarket(String wire);
        String toWireLocation(String local);
        String toLocalLocation(String wire);
    }

    /** Functions are intentionally typed, not a recursive field-name replacement policy. */
    public record Ids(UnaryOperator<String> entity, UnaryOperator<String> market,
                      UnaryOperator<String> location) {
        public Ids {
            Objects.requireNonNull(entity, "entity");
            Objects.requireNonNull(market, "market");
            Objects.requireNonNull(location, "location");
        }
        public static Ids outbound(Index index) {
            Objects.requireNonNull(index, "index");
            return new Ids(index::toWireEntity, index::toWireMarket, index::toWireLocation);
        }
        public static Ids inbound(Index index) {
            Objects.requireNonNull(index, "index");
            return new Ids(index::toLocalEntity, index::toLocalMarket, index::toLocalLocation);
        }
    }

    /** No raw ID in the exception: callers may safely log the kind and defer the operation. */
    public static final class UnresolvedAddress extends IllegalArgumentException {
        public UnresolvedAddress(String kind) { super("Unresolved or ambiguous world " + kind + " address"); }
    }

    public static CoopMessages.Message outbound(CoopMessages.Message local, Index index) {
        if (!supports(local.type())) return local;
        return message(local, Ids.outbound(index));
    }

    public static CoopMessages.Message inbound(CoopMessages.Message wire, Index index) {
        if (!supports(wire.type())) return wire;
        return message(wire, Ids.inbound(index));
    }

    public static boolean supports(CoopMessages.Type type) {
        return switch (type) {
            case COLONY_FOUNDED, COLONY_ABANDONED, COLONY_MGMT,
                    MARKET_OPEN, MARKET_SNAPSHOT, MARKET_TXN, WORLD_DELTA, ORBIT_SNAPSHOT,
                    NPC_FLEET_SET, BASE_SET, RAID_RESULT, EXPEDITION_WARNING,
                    MISSION_POOL_SNAPSHOT, INTERACTION_CLAIM, INTERACTION_ACCEPT,
                    INTERACTION_REJECT, INTERACTION_RELEASE -> true;
            default -> false;
        };
    }

    /**
     * Decode the known message and its known nested DTO only. Copy every other payload member and
     * preserve envelope sender/sequence/time/session. Recovery metadata and Prism extras survive.
     * Datagram-only FLEET_SNAPSHOT/NPC_FLEET_MOTION/PLAYER_FLEET_RELAY are handled with typed helpers
     * below, not interpreted as invented JSON shapes. STATE_DATAGRAM remains a transport envelope.
     */
    public static CoopMessages.Message message(CoopMessages.Message source, Ids ids) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(ids, "ids");
        if (!supports(source.type())) return source;
        var decoded = CoopMessages.payload(source);
        var fields = new LinkedHashMap<String, Object>(decoded.raw());
        switch (source.type()) {
            case COLONY_FOUNDED, COLONY_ABANDONED -> {
                // Every Recovery action uses these same nested fields: LIVE/STATE/RESULT/LEGACY.
                // Preserve an absent/empty mgmt field exactly (abandonment and legacy factory form).
                var event = CoopColonySync.decode(decoded.requiredString("colony"));
                String mgmtText = decoded.optionalString("mgmt", "");
                CoopColonyManagement.State mgmt = mgmtText.isBlank() ? null
                        : CoopColonyManagement.decode(mgmtText);
                requireColonyPair(event, mgmt);
                var mappedEvent = colony(event, ids);
                var mappedMgmt = mgmt == null ? null : management(mgmt, ids);
                requireColonyPair(mappedEvent, mappedMgmt);
                fields.put("colony", mappedEvent.encode());
                if (mappedMgmt != null) fields.put("mgmt", mappedMgmt.encode());
            }
            case COLONY_MGMT -> {
                String progress = decoded.optionalString("buildProgress", "");
                if (!decoded.optionalString("rejectedEdit", "").isEmpty()) {
                    fields.put("market", map(ids.market(), decoded.requiredString("market"), "market"));
                } else if (progress.isEmpty()) {
                    var state = CoopColonyManagement.decode(decoded.requiredString("mgmt"));
                    fields.put("mgmt", management(state, ids).encode());
                    String baseline = decoded.optionalString("baseline", "");
                    if (!baseline.isEmpty()) {
                        var before = CoopColonyManagement.decode(baseline);
                        if (!before.marketId().equals(state.marketId())) throw new IllegalArgumentException("mismatched colony edit market");
                        fields.put("baseline", management(before, ids).encode());
                        fields.put("planet", map(ids.entity(), decoded.requiredString("planet"), "entity"));
                    }
                } else {
                    fields.put("market", map(ids.market(), decoded.requiredString("market"), "market"));
                    int end = progress.indexOf('\n');
                    if (end < 0) throw new IllegalArgumentException("missing construction timer rows");
                    var header = CoopDelimited.split(progress.substring(0, end));
                    if (header.size() != 2) throw new IllegalArgumentException("invalid construction timer scope");
                    fields.put("buildProgress", CoopDelimited.field(map(ids.entity(), header.get(0), "entity")) + '|'
                            + CoopDelimited.field(header.get(1)) + progress.substring(end));
                }
            }
            case MARKET_OPEN, MARKET_SNAPSHOT, MARKET_TXN ->
                    fields.put("marketId", map(ids.market(), decoded.requiredString("marketId"), "market"));
            case WORLD_DELTA -> {
                var kind = CoopWorldDelta.Kind.valueOf(decoded.requiredString("kind"));
                String entity = decoded.requiredString("entityId");
                fields.put("entityId", switch (kind) {
                    case DECIV, STORAGE_UNLOCK, MARKET_GOVERNMENT -> map(ids.market(), entity, "market");
                    // The SPAWN id is already an explicit runtime coopEntityId, not a native body.
                    case SPAWN, COMMISSION -> entity;
                    default -> map(ids.entity(), entity, "entity");
                });
                if (kind == CoopWorldDelta.Kind.SPAWN) {
                    var spawn = CoopWorldEntitySpawn.decode(decoded.requiredString("newStateJson"));
                    fields.put("newStateJson", spawn(spawn, ids).encode());
                }
                if (kind == CoopWorldDelta.Kind.MARKET_GOVERNMENT) {
                    var government = CoopMarketGovernment.State.decode(decoded.requiredString("newStateJson"));
                    fields.put("newStateJson",government.map(id -> map(ids.entity(),id,"entity"),
                            id -> map(ids.market(),id,"market")).encode());
                }
            }
            case ORBIT_SNAPSHOT -> {
                fields.put("locationId", map(ids.location(), decoded.requiredString("locationId"), "location"));
                var entries = new ArrayList<CoopOrbitSync.OrbitEntry>();
                for (var orbit : CoopOrbitSync.decode(decoded.requiredString("orbits"))) {
                    entries.add(orbit(orbit, ids));
                }
                fields.put("orbits", CoopOrbitSync.encode(entries));
            }
            case NPC_FLEET_SET -> fields.put("set", npcSet(
                    CoopNpcFleetSetSnapshot.decode(decoded.requiredString("set")), ids).encode());
            case BASE_SET -> {
                var result = new ArrayList<CoopBaseRecord>();
                for (var base : CoopBaseRecord.decodeSet(decoded.requiredString("bases"))) {
                    // marketId is HOST PROVENANCE used to learn the existing hidden-base alias.
                    // Translating it into the guest's local ID here would destroy that pairing.
                    result.add(new CoopBaseRecord(base.kind(),
                            map(ids.location(), base.systemId(), "location"), base.factionId(),
                            base.attr(), base.marketId()));
                }
                fields.put("bases", CoopBaseRecord.encodeSet(result));
            }
            case RAID_RESULT -> fields.put("outcome", raid(
                    CoopRaidOutcomeSync.decode(decoded.requiredString("outcome")), ids).encode());
            case EXPEDITION_WARNING -> {
                var result = new ArrayList<CoopExpeditionWarning>();
                for (var warning : CoopExpeditionWarning.decodeSet(decoded.requiredString("warnings"))) {
                    result.add(new CoopExpeditionWarning(warning.kind(), warning.factionId(),
                            map(ids.market(), warning.targetMarketId(), "market"), warning.targetName(),
                            warning.etaDays(), warning.status(), warning.goal()));
                }
                fields.put("warnings", CoopExpeditionWarning.encodeSet(result));
            }
            case MISSION_POOL_SNAPSHOT -> {
                // A separate, audited host-bounty codec shares this enum; never interpret it as pool.
                if (fields.containsKey("hostBounties")) return source;
                if (fields.containsKey("marketId")) fields.put("marketId",
                        map(ids.market(), decoded.requiredString("marketId"), "market"));
                var result = new ArrayList<CoopMissionBoardSync.Entry>();
                for (var entry : CoopMissionBoardSync.decodePool(decoded.requiredString("pool"))) {
                    result.add(new CoopMissionBoardSync.Entry(
                            map(ids.market(), entry.marketId(), "market"), entry.sourceType(), entry.missionId(),
                            entry.title(), entry.giverId(), entry.rewardSummary(), entry.acceptedByPlayerId(),
                            entry.expiresAtDay(), entry.contentSeed(), entry.eventKind()));
                }
                fields.put("pool", CoopMissionBoardSync.encodePool(result));
            }
            case INTERACTION_CLAIM, INTERACTION_ACCEPT, INTERACTION_REJECT, INTERACTION_RELEASE ->
                    fields.put("entityId", interaction(decoded.requiredString("entityId"), ids));
            default -> { return source; }
        }
        if (fields.equals(decoded.raw())) return source;
        return new CoopMessages.Message(source.type(), source.sessionId(), source.seq(),
                source.sentAtMillis(), json(fields), source.senderId());
    }

    private static void requireColonyPair(CoopColonySync.Event event, CoopColonyManagement.State mgmt) {
        if (mgmt != null && !Objects.equals(event.marketId(), mgmt.marketId())) {
            throw new IllegalArgumentException("Colony event/management market identities differ");
        }
    }

    public static CoopColonySync.Event colony(CoopColonySync.Event e, Ids ids) {
        return new CoopColonySync.Event(e.eventId(), e.kind(),
                map(ids.entity(), e.planetId(), "entity"), map(ids.market(), e.marketId(), "market"),
                e.actingPlayerId(), e.name(), e.factionId(), e.size(), e.freePort(), e.surveyLevel(),
                e.storageUnlocked(), e.conditions(), e.industries(), e.submarkets(), e.queue());
    }

    public static CoopColonyManagement.State management(CoopColonyManagement.State m, Ids ids) {
        return new CoopColonyManagement.State(m.reportId(), map(ids.market(), m.marketId(), "market"),
                m.actingPlayerId(), m.freePort(), m.immigrationClosed(), m.immigrationIncentives(),
                m.useStockpilesForShortages(), m.industries(), m.queue());
    }

    public static CoopRaidOutcomeSync.Outcome raid(CoopRaidOutcomeSync.Outcome r, Ids ids) {
        return new CoopRaidOutcomeSync.Outcome(r.outcomeId(), r.kind(),
                map(ids.market(), r.marketId(), "market"), r.actingPlayerId(), r.marketSize(),
                r.unrestPenalty(), r.unrestReason(), r.pollutionAdded(), r.solarArrayRemoved(),
                r.decivilized(), r.industries(), r.deficits(), r.protectionOrder());
    }

    public static CoopWorldEntitySpawn spawn(CoopWorldEntitySpawn s, Ids ids) {
        var o = s.orbit();
        var mappedOrbit = new CoopWorldEntitySpawn.Orbit(map(ids.entity(), o.focusId(), "entity"),
                o.angle(), o.radius(), o.period());
        return new CoopWorldEntitySpawn(s.coopEntityId(), s.entityType(),
                map(ids.location(), s.locationId(), "location"), s.x(), s.y(), s.velocityX(), s.velocityY(),
                s.contents(), s.factionId(), map(ids.entity(), s.consumedEntityId(), "entity"), mappedOrbit);
    }

    public static CoopOrbitSync.OrbitEntry orbit(CoopOrbitSync.OrbitEntry o, Ids ids) {
        return new CoopOrbitSync.OrbitEntry(map(ids.entity(), o.entityId(), "entity"),
                map(ids.entity(), o.focusId(), "entity"), o.radius(), o.period(), o.angle());
    }

    /** Public for capture/apply integration; roster identity and all sensor/member/effect state stay. */
    public static CoopFleetSnapshot fleet(CoopFleetSnapshot f, Ids ids) {
        return new CoopFleetSnapshot(f.playerId(), f.username(), map(ids.location(), f.locationId(), "location"),
                f.x(), f.y(), f.velocityX(), f.velocityY(), f.factionId(), f.transponderOn(), f.sensors(),
                f.fleetHash(), f.members(), f.allyAllowed(), f.commanderSkills(), f.commanderLevel());
    }

    public static CoopFleetSnapshot.Tick tick(CoopFleetSnapshot.Tick t, Ids ids) {
        return new CoopFleetSnapshot.Tick(map(ids.location(), t.locationId(), "location"), t.x(), t.y(),
                t.velocityX(), t.velocityY(), t.transponderOn(), t.sensors(), t.fleetHash16(),
                t.members(), t.allyAllowed());
    }

    public static CoopNpcFleetSnapshot npc(CoopNpcFleetSnapshot f, Ids ids) {
        return new CoopNpcFleetSnapshot(f.coopFleetId(), f.factionId(), f.name(),
                map(ids.location(), f.locationId(), "location"), f.x(), f.y(), f.velocityX(), f.velocityY(),
                f.transponderOn(), f.sensors(), f.aiAssignmentSummary(), f.fleetHash(), f.members(), f.ziggurat(),
                f.remnantSalvageSeed(), f.nativeLoot());
    }

    public static CoopNpcFleetSetSnapshot npcSet(CoopNpcFleetSetSnapshot set, Ids ids) {
        var fleets = new ArrayList<CoopNpcFleetSnapshot>(set.fleets().size());
        for (var fleet : set.fleets()) fleets.add(npc(fleet, ids));
        // Location contributes to this hash, so recompute for the target address space. Never mutate
        // the sender's local hash cache or reuse a wire hash as its local structural trigger.
        return fleets.equals(set.fleets()) ? set : CoopNpcFleetSetSnapshot.create(fleets);
    }

    public static CoopNpcFleetMotion motion(CoopNpcFleetMotion m, Ids ids) {
        return new CoopNpcFleetMotion(m.coopFleetId(), map(ids.location(), m.locationId(), "location"),
                m.x(), m.y(), m.velocityX(), m.velocityY(), m.sensors());
    }

    /**
     * Apply outbound BEFORE motion chunk sizing/full+delta encoding; inbound AFTER decodeDatagram.
     * Never decode a D section without its colocated full baseline; never inflate it to full after
     * MTU sizing. Preserve section stamps, source identity, watermarks and original relay wire body.
     */
    public static List<CoopNpcFleetMotion> motions(List<CoopNpcFleetMotion> values, Ids ids) {
        var result = new ArrayList<CoopNpcFleetMotion>(values.size());
        for (var value : values) result.add(motion(value, ids));
        return List.copyOf(result);
    }

    /** Use only at decoded Tick boundaries; the caller owns datagram envelopes and MTU handling. */
    public static String fleetTickBody(String encodedTick, Ids ids) {
        return tick(CoopFleetSnapshot.Tick.decode(encodedTick), ids).encode();
    }

    public static String relayedFleetTickBody(String encodedRelay, Ids ids) {
        var relay = CoopPlayerFleetRelayCodec.decode(encodedRelay);
        return CoopPlayerFleetRelayCodec.encode(relay.playerId(), fleetTickBody(relay.encodedTick(), ids));
    }

    /**
     * Both the local holder/reject/claim-wait keys and every interaction wire message must use one
     * transformation space. The root integration keeps them canonical from MarketTradePolicy, so
     * it deliberately bypasses this codec for INTERACTION_* instead of decoding holder keys native. Named virtual constants and fleet IDs must be identity in Index.
     * A hidden-base station primary is not a physical body: normalize it to the market wrapper at
     * capture (and the reverse at local lookup), or extend the entity adapter by the verified alias.
     */
    public static String interaction(String key, Ids ids) {
        if (key != null && key.startsWith(MARKET_INTERACTION_PREFIX)) {
            return MARKET_INTERACTION_PREFIX + map(ids.market(),
                    key.substring(MARKET_INTERACTION_PREFIX.length()), "market");
        }
        return map(ids.entity(), key, "entity");
    }

    /**
     * Optional composition-root wrapper, including Recovery's direct targeted calls. Obtain Index
     * lazily so a read/load cannot leave a captured stale sector index. This changes TCP typed
     * messages only. Datagram DTOs need the explicit hooks above; do not transform STATE_DATAGRAM.
     * A failed address transform throws before delegate.send: no partial packet is sent.
     */
    public static CoopMessageTransport outboundTransport(CoopMessageTransport delegate,
                                                         Supplier<? extends Index> currentIndex) {
        Objects.requireNonNull(delegate, "delegate");
        Objects.requireNonNull(currentIndex, "currentIndex");
        return new CoopMessageTransport() {
            private CoopMessages.Message wire(CoopMessages.Message local) {
                var index = currentIndex.get();
                return index != null && supports(local.type()) ? outbound(local, index) : local;
            }
            private boolean sendMapped(CoopMessages.Message local, Predicate<CoopMessages.Message> send) {
                var mapped = wire(local);
                if (local.type() != CoopMessages.Type.MARKET_TXN) return send.test(mapped);
                boolean[] sent = {true};
                boolean supported = CoopReliableTextParts.send(mapped,delegate::nextSeq,part -> {
                    if (!send.test(part)) sent[0] = false;
                });
                return supported && sent[0];
            }
            @Override public CoopConnectionRole role() { return delegate.role(); }
            @Override public boolean isConnected() { return delegate.isConnected(); }
            @Override public boolean isPeerConnected(String id) { return delegate.isPeerConnected(id); }
            @Override public int peerCapacity() { return delegate.peerCapacity(); }
            @Override public long nextSeq() { return delegate.nextSeq(); }
            @Override public void send(CoopMessages.Message local) {
                if (!sendMapped(local, message -> { delegate.send(message); return true; }))
                    throw new IllegalArgumentException("world message exceeds transport capacity");
            }
            @Override public void sendTo(String id, CoopMessages.Message local) {
                if (!sendMapped(local, message -> { delegate.sendTo(id,message); return true; }))
                    throw new IllegalArgumentException("world message exceeds transport capacity");
            }
            @Override public boolean sendToPeerIfConnected(String id, CoopMessages.Message local) {
                return sendMapped(local,message -> delegate.sendToPeerIfConnected(id,message));
            }
            @Override public boolean sendDatagramToPeerIfConnected(String id, String wirePayload) {
                return delegate.sendDatagramToPeerIfConnected(id, wirePayload);
            }
            @Override public void setOutboundDiscardListener(CoopOutboundDiscardListener listener) {
                // Listener lifecycle belongs to the composition root. Preserve transport's exact
                // queued-message (wire) contract; do not resolve engine objects while its lock is held.
                delegate.setOutboundDiscardListener(listener);
            }
        };
    }

    private static String map(UnaryOperator<String> converter, String value, String kind) {
        if (value == null || value.isEmpty()) return value;
        String mapped = converter.apply(value);
        if (mapped == null || mapped.isEmpty()) throw new UnresolvedAddress(kind);
        return mapped;
    }

    /** Serializer for the strict CoopJson grammar. It serializes extras, never transforms them. */
    private static String json(Map<String, Object> fields) {
        var out = new StringBuilder();
        appendJson(out, fields);
        return out.toString();
    }

    private static void appendJson(StringBuilder out, Object value) {
        if (value == null) out.append("null");
        else if (value instanceof String s) out.append('"').append(CoopJson.escape(s)).append('"');
        else if (value instanceof Long n) out.append(n.longValue());
        else if (value instanceof List<?> list) {
            out.append('[');
            boolean first = true;
            for (Object item : list) {
                if (!first) out.append(',');
                first = false;
                appendJson(out, item);
            }
            out.append(']');
        } else if (value instanceof Map<?, ?> map) {
            out.append('{');
            boolean first = true;
            for (var entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key)) {
                    throw new IllegalArgumentException("Non-string JSON member");
                }
                if (!first) out.append(',');
                first = false;
                out.append('"').append(CoopJson.escape(key)).append("\":");
                appendJson(out, entry.getValue());
            }
            out.append('}');
        } else throw new IllegalArgumentException("Value outside strict CoopJson grammar");
    }
}
