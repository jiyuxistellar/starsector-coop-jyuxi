package coop.net;

import coop.fleet.CoopPlayerFleetRelayCodec;
import coop.util.CoopLog;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.DatagramChannel;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.Random;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * The coop transport: one TCP control channel per peer (reliable, JSON lines) plus one UDP datagram
 * channel (best-effort state stream), all non-blocking and all driven from the campaign thread —
 * Starsector kills mod-created networking threads without saying so, so everything here is a state
 * machine the pump advances, never a blocking read.
 *
 * <p><b>Peer table (Phase 20.5).</b> Per-peer state lives in {@link CoopPeerLink}; this class owns
 * the listening socket, the shared UDP channel, the session token, the local sender id, and the
 * counters. The table is sized by {@code coop.maxGuests}, which this four-player candidate supports up to 3 — the point of the
 * split is that {@link #send} is a <em>broadcast over a table</em> and {@link #sendTo} a unicast,
 * rather than both being "the peer". A guest's table is one slot holding the host.
 *
 * <p><b>UDP inbound filter (Phase 20.1/27 groundwork), in order.</b> Every stage exists because the
 * stage before it is insufficient on a real network:
 * <ol>
 *   <li><b>Envelope prefix parse.</b> {@link CoopMessages#parseDatagramHeader} reads token/sender/type
 *       and nothing more, so a crafted packet cannot make us do work proportional to its size.</li>
 *   <li><b>Peer identity and pinned source address.</b> The short sender token must map uniquely to
 *       the full player id learned over that peer's established TCP connection, and the source IP
 *       must match that link's pinned address. This is necessary when multiple guests share one
 *       public NAT address; source-IP-only lookup would misattribute packets to the first guest.</li>
 *   <li><b>Session token.</b> The datagram must carry this session's
 *       {@link CoopMessages#wireToken(String)}; with no expected token set (pre-handshake) everything
 *       is dropped. This is the bearer check that replaces "whatever spoke last is the peer".</li>
 * </ol>
 * Each rejection increments a counter and warns at most once per reason per service lifetime — a
 * hostile flood must be visible in {@link #datagramStats()} without being able to write the log.
 *
 * <p><b>Return-address validation (host).</b> A matching token proves the sender knows the session; it
 * does not prove the <em>source address</em> is the peer, because a plaintext token is sniffable
 * on-path and replayable from anywhere. So each link keeps a validated send target separate from
 * whatever address is currently talking. A token-valid datagram from a different source is accepted
 * <em>inbound</em> (the watermark defeats replay) but only becomes a candidate: the host sends it a
 * {@code PATH_PROBE} carrying a fresh random nonce and re-points the stream only when that exact
 * nonce comes back from that exact address — QUIC's {@code PATH_CHALLENGE} model (RFC 9000 §8.2).
 * Until then traffic keeps flowing to the previously validated address, so an off-path attacker
 * cannot redirect the state stream, and a genuine NAT rebind still recovers within a round trip. The
 * guest needs none of this: its target is the address the player configured.
 *
 * <p><b>Abuse handling on an Internet-open port (Phase 20.4).</b> Three bounded defences, all of them
 * counters first and log lines a distant second:
 * <ul>
 *   <li><b>Connection throttle.</b> More than {@link #MAX_CONNECTION_ATTEMPTS_PER_WINDOW} accepts from
 *       one address inside {@link #CONNECTION_ATTEMPT_WINDOW_MILLIS} puts that address in a
 *       {@link #CONNECTION_THROTTLE_COOLDOWN_MILLIS} cooldown, during which its connections are closed
 *       with no reject frame at all. The frame is the expensive half — writing it uses a
 *       <em>blocking</em> socket — so this is precisely the work a flood was buying.</li>
 *   <li><b>Garbage strikes.</b> A connection that has not yet completed a handshake gets
 *       {@link #PRE_SESSION_INVALID_FRAME_LIMIT} undecodable frames before it is dropped. After the
 *       handshake the tolerant decoder's old behaviour stands: a proven session is allowed to
 *       resynchronise.</li>
 *   <li><b>Ingest ceilings.</b> At most {@link #MAX_DATAGRAMS_PER_POLL} datagrams per poll, and at
 *       most {@link #MAX_FRAMES_PER_POLL} frames and {@link #MAX_INBOUND_BYTES_PER_FRAME} bytes per
 *       <em>campaign frame</em> (see {@link #beginFrame()}); the rest waits in the kernel buffer.
 *       Nothing is measured or dropped — the only goal is that a flood cannot starve the campaign
 *       frame.</li>
 * </ul>
 *
 * <p><b>Keepalive and ICMP.</b> When a send target exists and the stream has been quiet for
 * {@link #KEEPALIVE_IDLE_MILLIS}, a {@code UDP_PROBE} goes out — it holds the NAT binding open (the
 * literature records a 10 s timeout floor on at least one gateway) and, from the guest, is what lets a
 * host with a quiet stream learn and validate the guest's address at all. ICMP port-unreachable
 * surfaces on Windows as a plain {@code SocketException} for an unconnected channel (JDK-4676710), so
 * both it and {@code PortUnreachableException} are counted as transient link events and the channel
 * stays open; a peer rebooting must not kill the socket loop.
 */
public class CoopNetService implements CoopMessageTransport {
    /**
     * TCP frame sanity cap. This is corruption protection, not a transport limit — TCP is a stream,
     * so any frame size survives the wire; a frame this large only ever means a corrupted length or a
     * runaway encoder. Raised from 64 KB on 2026-08-20: NPC_FLEET_SET with the Phase 16 per-member
     * hullmod fields crossed 64 KB in a busy sector, and every set rebroadcast was silently discarded
     * by the receiver — the guest's mirror population froze. Must match on both installs (handshake
     * enforces same build). {@link #WARN_FRAME_BYTES} gives the early warning before this cliff.
     */
    static final int MAX_FRAME_BYTES = 1024 * 1024;
    /** Soft threshold: an outbound frame this big logs once per message type, so growth is loud. */
    private static final int WARN_FRAME_BYTES = 256 * 1024;
    /** UDP receive buffer — sized for the datagram path, not the TCP frame cap. */
    private static final int DATAGRAM_BUFFER_BYTES = 64 * 1024;
    private static final int READ_BUFFER_BYTES = 8 * 1024;
    /**
     * Hard cap on a composed UDP datagram, in UTF-8 bytes (Phase 20 M4). 1,200 B is the WAN payload
     * budget the whole payload diet is sized to: it clears the smallest MTU any consumer path
     * realistically presents, so a datagram is never IP-fragmented and a 1% link loss stays a 1%
     * datagram loss instead of the 3-4% that fragmenting into 3-4 packets would make it.
     *
     * <p>Nothing should ever reach this check: {@link CoopNetPump#sendStateDatagram} escalates an
     * over-budget datagram onto TCP before it is queued, and the producers pack to fit. It is the
     * backstop for a producer that grows a body without noticing, and the counter is how that shows
     * up as evidence rather than as a mirror that quietly stops moving.
     */
    public static final int MAX_DATAGRAM_BYTES = CoopMessageTransport.MAX_DATAGRAM_BYTES;
    private static final long CONNECT_RETRY_DELAY_MILLIS = 500L;
    /**
     * Ceiling on the backoff between resolver calls for a host name that will not resolve. The JDK
     * offers no non-blocking resolver and the sandbox forbids the thread that would hide one, so the
     * only lever is how often the campaign thread is allowed to pay for a lookup: once at
     * {@code connect()}, then 0.5 s, 1 s, 2 s … up to this. A resolver that comes back still recovers
     * without relaunching the game.
     */
    private static final long RESOLVE_RETRY_MAX_MILLIS = 30_000L;
    /**
     * Retry delay after the host answered {@code LOBBY_REJECT} (F4). A reject means the host looked at
     * this guest and said no — "lobby already has a guest", a seed or handshake mismatch — and none of
     * those clear inside 500 ms, so knocking ten times a second only costs the host connection slots
     * and feeds its proof throttle. A plain TCP drop with no reject keeps the 500 ms retry, which is
     * what the Phase 20.2 reconnect grace and the grace-expiry auto-rejoin depend on.
     */
    private static final long REJECTED_RETRY_DELAY_MILLIS = 5_000L;
    private static final String EXTRA_CONNECTION_REJECT_REASON = "Host already has an active connection";
    /**
     * A held connection that has delivered no inbound bytes for this long is presumed half-open, and a
     * new inbound connection replaces it rather than being rejected (Phase 20.2).
     *
     * <p>The failure this closes: after a NAT drop the host's socket is not closed, it is
     * <em>stranded</em> — the OS keeps retransmitting for one to two minutes before it reports the
     * peer gone. For that whole window the slot is occupied, so the guest's reconnect, which is
     * already knocking every 500 ms, gets "Host already has an active connection" and the grace window
     * expires waiting for a guest that was there the entire time. Ten seconds is past anything the 3 s
     * ping cadence produces on a live link and well inside the 60 s grace default.
     */
    static final long HALF_OPEN_REPLACE_MILLIS = 10_000L;
    /**
     * Idle gap before a {@code UDP_PROBE} goes out. 5 s, not the 10 s first specified: measured NAT UDP
     * timeouts are mostly ≥ 60 s, but a 34-gateway study found one device at 10 s, so 10 s sat on the
     * tail rather than under it.
     */
    static final long KEEPALIVE_IDLE_MILLIS = 5_000L;
    /** Challenge resend cadence while a candidate address keeps talking. */
    private static final long PATH_PROBE_RESEND_MILLIS = 1_000L;
    /** Give up on an unproven candidate after this long without a matching echo. */
    private static final long PATH_CANDIDATE_TIMEOUT_MILLIS = 5_000L;
    /** Rate limit for the transient-link warning; a router resetting can produce a burst of them. */
    private static final long ICMP_WARN_INTERVAL_MILLIS = 10_000L;
    /** {@code PATH_PROBE} body prefixes: challenge out, echo back. */
    private static final String PATH_CHALLENGE_PREFIX = "C:";
    private static final String PATH_ECHO_PREFIX = "R:";
    /** Nonce width in hex characters; 16 hex = 64 unpredictable bits, QUIC's PATH_CHALLENGE is 64. */
    private static final int PATH_NONCE_HEX_CHARS = 16;
    /**
     * Backlog at which newest-wins coalescing switches on (Phase 20.1 M2). Below it the queue is
     * byte-identical to what it always was — on localhost the socket drains every frame and nothing
     * is ever coalesced, so the LAN behaviour this project's whole test corpus was tuned against is
     * untouched. 32 queued messages is already several frames of arrears at the 1-5 Hz control rates.
     */
    static final int COALESCE_BACKLOG_MESSAGES = 32;
    /** Queue depth that gets a one-time warning. Nothing is dropped; this is a "look here" marker. */
    static final int QUEUE_DEPTH_WARN_MESSAGES = 1_024;
    /**
     * Queue depth past which superseded snapshots are actually discarded (red-team A4). Coalescing
     * alone bounds nothing: a peer that never reads still accumulates one queued message per
     * <em>event</em> forever, and "the peer is gone but the socket has not noticed" is a normal WAN
     * state, not an exotic one. 4096 messages is minutes of arrears at the control rates — far past
     * the point the link is useful, and far short of a heap problem.
     */
    static final int QUEUE_HARD_CAP_MESSAGES = 4_096;
    /**
     * Depth at which the link itself is dropped. Reaching it means the queue is all events — nothing
     * left that may be discarded silently — so the honest move is to admit the peer is gone and let
     * the ordinary disconnect edge (and the reconnect grace behind it) run.
     */
    static final int QUEUE_DROP_LINK_MESSAGES = 8_192;

    // ---- Phase 20.4 abuse limits -------------------------------------------------------------------

    /** Accepts from one address inside {@link #CONNECT_RETRY_DELAY_MILLIS}-paced retries stay under this. */
    static final int MAX_CONNECTION_ATTEMPTS_PER_WINDOW = 5;
    /** Sliding window the attempt count is measured over. */
    static final long CONNECTION_ATTEMPT_WINDOW_MILLIS = 10_000L;
    /** How long an address stays throttled once it crosses the limit. */
    static final long CONNECTION_THROTTLE_COOLDOWN_MILLIS = 30_000L;
    /** Undecodable frames a pre-handshake connection is allowed before it is dropped. */
    static final int PRE_SESSION_INVALID_FRAME_LIMIT = 20;
    /**
     * How long an accepted connection may hold the peer slot without a session existing (red-team
     * A1). The hole this closes: the garbage-strike rule only counts undecodable frames, and the
     * half-open replacement rule only fires on <em>silence</em>, so a stranger that sends a single
     * newline every few seconds refreshed the silence clock, took no strikes, and denied the slot to
     * the real guest for as long as it cared to keep going.
     *
     * <p>Measured from attach, never from the last byte: a deadline a peer can push back by sending
     * is not a deadline. Host role only — the guest has no slot worth denying, and a guest that
     * dropped its own link every 15 s while waiting for a host to finish its lobby round would spend
     * the session in a reconnect loop.
     *
     * <p>15 s against a lobby exchange that completes in well under a second, and against a
     * reconnect-grace resume whose request goes out on the resuming peer's first flush after attach.
     * The grace window is minutes; this is not the thing that ends it.
     */
    static final long HANDSHAKE_DEADLINE_MILLIS = 15_000L;
    /**
     * Failed password proofs from one source before its cooldown starts (red-team A3). A wrong guess
     * drops the connection, which frees the slot, which is why the connection-attempt throttle never
     * saw guessing as abuse: every guess looked like a first attempt.
     */
    static final int MAX_FAILED_PROOFS = 3;
    /** First cooldown after {@link #MAX_FAILED_PROOFS}; doubles per further failure. */
    static final long FAILED_PROOF_COOLDOWN_MILLIS = 30_000L;
    /** Ceiling on the doubling, so a fat-fingered password is not a ten-hour lockout. */
    static final long FAILED_PROOF_MAX_COOLDOWN_MILLIS = 600_000L;
    /**
     * How long an address that held a <em>proved</em> session stays exempt from both abuse gates
     * after its link goes away.
     *
     * <p>Why the exemption exists at all: A3 made the throttle decide the fate of every accepted
     * connection, and a guest whose link died is knocking every 500 ms against a host slot the OS
     * has not finished tearing down. Without this it throttles itself out after 2.5 s and spends
     * half its own reconnect grace in a cooldown earned by trying to come back — the transport
     * refusing the exact peer the grace window exists for.
     *
     * <p>Why 120 s: it has to outlast the {@link #HALF_OPEN_REPLACE_MILLIS} window the returning
     * guest is knocking through, with room for the reconnect grace around it, and it has to expire
     * well inside a session so a stranger cannot inherit a departed guest's address indefinitely.
     */
    static final long KNOWN_PEER_MEMORY_MILLIS = 120_000L;
    /**
     * Quiet period between "rejecting extra connection" log lines; see
     * {@link #shouldWarnExtraConnectionLocked}. 60 s is long enough that a 500 ms reconnect loop
     * against an occupied slot writes one line rather than 120, and short enough that a run which
     * spends minutes in that state still leaves a trail.
     */
    static final long EXTRA_CONNECTION_WARN_COOLDOWN_MILLIS = 60_000L;
    /** Inbound ceilings per poll, so a flood waits in the kernel buffer instead of in our frame. */
    static final int MAX_DATAGRAMS_PER_POLL = 256;
    static final int MAX_FRAMES_PER_POLL = 256;
    /**
     * Bytes this process will read off TCP sockets in one campaign frame (net-fix-3).
     *
     * <p>The frame ceiling above counts <em>frames</em>, and a stream with no newline in it produces
     * none: before this, a peer could hand the campaign thread an unbounded number of 8 KB reads per
     * frame and never trip a single counter. 512 KB is two orders of magnitude past what a busy
     * session actually moves per frame (the largest single message this build produces is a
     * ~256 KB NPC_FLEET_SET, and one of those is several frames of traffic), and what is left over
     * waits in the kernel buffer exactly as it does at the frame ceiling.
     */
    static final int MAX_INBOUND_BYTES_PER_FRAME = 512 * 1024;
    /**
     * Cap on remembered attempt records. A spray from rotating source addresses must not be able to
     * grow a map inside the campaign process; the oldest entry is evicted, which at worst forgives an
     * address that stopped knocking long enough for 256 others to knock.
     */
    private static final int MAX_ATTEMPT_RECORDS = 256;
    /**
     * Largest inbound datagram accepted (red-team A5/A15). {@link #MAX_DATAGRAM_BYTES} is the
     * outbound budget; this is the receiving half of it, with headroom. Anything above is either a
     * corrupted stream or a sender asking us to parse a payload it chose the size of, and the
     * previous guard — "the receive buffer filled up" on a 64 KB buffer — could not fire at all,
     * because the largest UDP payload that exists is 65,507 bytes.
     */
    static final int MAX_INBOUND_DATAGRAM_BYTES = 4 * 1024;
    /**
     * Reads one poll may spend draining a {@link CoopNetFault.Mode#DISCARD} outage. The normal path's
     * frame and byte budgets are deliberately untouched while discarding (they are inbound stats),
     * so the drain needs its own bound: 64 reads of {@link #READ_BUFFER_BYTES} is far more than a
     * session produces per frame and still a ceiling.
     */
    static final int MAX_DISCARD_READS_PER_POLL = 64;

    private final CoopReconnectInbox<Inbound> inbound;
    private coop.util.CoopNetworkDiagnostics networkDiagnostics;
    /** Proven host-peer drops, stamped before the link is detached; consumed by the campaign pump. */
    private final Queue<PeerDisconnectEvent> peerDisconnectEvents = new ConcurrentLinkedQueue<>();
    private static final int MAX_PENDING_PEER_DISCONNECT_EVENTS = 64;
    // High-frequency state datagrams (UDP). Kept separate from the reliable TCP control queues.
    // Netty is deliberately avoided here: Starsector's script sandbox blocks Netty's reflection
    // (see CoopNetServiceSandboxCompatibilityTest), so coop networking uses java.nio throughout.
    private final CoopFairDatagramQueue inboundDatagrams = new CoopFairDatagramQueue();
    // One warning per message type per service lifetime; guarded by lifecycleLock (flush path).
    private final java.util.Set<CoopMessages.Type> largeFrameWarned =
            java.util.EnumSet.noneOf(CoopMessages.Type.class);
    private final AtomicLong nextSeq = new AtomicLong();
    private final Object lifecycleLock = new Object();
    private final ByteBuffer readBuffer = ByteBuffer.allocate(READ_BUFFER_BYTES);
    private final ByteBuffer datagramBuffer = ByteBuffer.allocate(DATAGRAM_BUFFER_BYTES);
    /** Wall clock; injectable so keepalive and challenge timing are testable without sleeping. */
    private final LongSupplier clockMillis;
    private final SecureRandom nonceSource = new SecureRandom();
    /**
     * Loss sampling for {@link CoopNetFault}. Deliberately the cheap {@link Random}, not
     * {@link SecureRandom}: this decides which debug datagram to throw away, and nothing about it is
     * a secret.
     */
    private final Random faultRandom = new Random();

    /**
     * The peer table. Fixed length: slots are pre-created and reused rather than added and removed,
     * so a queue written while nothing is attached still has somewhere to live — which is exactly
     * what the pre-connection and post-drop windows rely on.
     */
    private final List<CoopPeerLink> peers;
    /**
     * Per-source connection-attempt bookkeeping; see {@link AttemptRecord}. Keyed by
     * {@link #throttleKey(InetAddress)} rather than by the address, because an IPv6 host is normally
     * handed a whole /64 and can therefore present a fresh "address" per attempt (red-team A13).
     */
    private final Map<String, AttemptRecord> attemptsByAddress = new LinkedHashMap<>();

    private CoopConnectionRole role = CoopConnectionRole.NONE;
    private ServerSocketChannel serverChannel;
    /**
     * Cached answer for {@link #isConnected()}. Derived from the peer table by
     * {@link #refreshConnectedLocked()}, which every path that can change it calls; volatile so the
     * fast path can read it without taking {@code lifecycleLock}.
     */
    private volatile boolean connected;
    private SocketChannel pendingConnectChannel;
    private DatagramChannel udpChannel;
    /** The active debug outage, or null. Guarded by {@link #lifecycleLock} like every other poll state. */
    private CoopNetFault netFault;
    private boolean noTokenWarned;
    private boolean tokenMismatchWarned;
    private boolean malformedDatagramWarned;
    private boolean oversizedInboundWarned;
    /** Session token every inbound datagram must carry; null before handshake and after teardown. */
    private String expectedSessionToken;
    // Clearing the UDP token during primary grace must not reopen TCP gameplay.
    private boolean awaitingResume;
    private String suspendedToken;

    void suspendForResume() {
        synchronized (lifecycleLock) {
            if (!awaitingResume) {
                suspendedToken=expectedSessionToken;
                expectedSessionToken=null;
                setExpectedSessionToken(null);
                awaitingResume=true;
            }
        }
    }
    // A physical slot can be reused before its previous occupant has renewed their lease.
    // Only proven disconnects earn a mailbox. Both maps are guarded by lifecycleLock.
    private final java.util.Map<CoopPeerLink,String> detachedOwners = new java.util.IdentityHashMap<>();
    private final java.util.Map<String,CoopPeerLink> resumeMail = new java.util.LinkedHashMap<>();
    private CoopOutboundDiscardListener mailListener;

    private void parkDeliveryLocked(CoopPeerLink slot) {
        String owner = detachedOwners.get(slot);
        if (owner == null || !owner.equals(slot.senderId())) return;
        var held = resumeMail.get(owner);
        if (held != null && !held.canInherit(slot)) throw new IllegalStateException("resume mailbox busy");
        detachedOwners.remove(slot);
        if (!grantsHeldForResumeLocked()) slot.discardOutboundGrants("attach");
        CoopPeerLink mail = resumeMail.computeIfAbsent(owner,
                ignored -> new CoopPeerLink(slot.slot(), MAX_FRAME_BYTES));
        mail.setOutboundDiscardListener(mailListener);
        mail.inheritResumeDelivery(slot);
    }

    void restoreResumeDelivery(long generation, String owner, String session) {
        synchronized (lifecycleLock) {
            if (resumeMail.isEmpty() || role != CoopConnectionRole.HOST
                    || !CoopMessages.wireToken(session).equals(awaitingResume?suspendedToken:expectedSessionToken)) return;
            CoopPeerLink candidate = peerByConnectionLocked(generation, owner);
            if (candidate == null || !candidate.channelLive() || candidate.peerAnnouncedLeave()) return;
            CoopPeerLink mail = resumeMail.get(owner);
            if (mail != null && !candidate.canInherit(mail)) return;
            resumeMail.remove(owner);
            if (mail != null) {
                candidate.inheritResumeDelivery(mail);
                enforceQueueCapLocked(candidate);
            }
        }
    }

    private void clearMailLocked() {
        for (var mail : resumeMail.values()) {
            mail.discardOutbound("session-end");
            mail.drainUnacked("session-end");
        }
        resumeMail.clear();
        detachedOwners.clear();
    }
    /** Full local player id stamped onto outbound TCP messages (Phase 20.5). */
    private String localSenderId;
    /** {@link CoopMessages#wireToken} of {@link #localSenderId}, for the datagram envelope. */
    private String localDatagramSenderId = "";
    private long lastIcmpWarnAtMillis;
    private long droppedNoToken;
    private long droppedTokenMismatch;
    private long droppedForeignSource;
    private long droppedMalformed;
    private long probesSent;
    private long probeEchoesReceived;
    private long pathValidations;
    private long keepalivesSent;
    private long keepalivesReceived;
    private long icmpTransients;
    private long oversizedDatagrams;
    /** Composed datagrams the pump rerouted onto TCP for exceeding {@link #MAX_DATAGRAM_BYTES}. */
    private long escalatedToTcp;
    private long connectionAttempts;
    private long connectionsThrottled;
    private long invalidFrames;
    private long connectionsDroppedForGarbage;
    private long droppedOversizedInbound;
    private long droppedBadEpoch;
    private long droppedBadChunk;
    private long handshakeDeadlineDrops;
    private long proofThrottled;
    private long queueOverflowDrops;
    /**
     * Monotonic count of channels ever attached to the peer table (red-team B2/C1 seam). The pump
     * reads it to notice a half-open replacement: close-then-attach inside one poll produces no
     * {@code isConnected()} edge at all, so without this the pump cannot tell "the same connection
     * all along" from "a different socket now holds the slot" — and answers the returning guest's
     * resume request as if nothing had happened. Never reset; a value that can repeat is not an edge
     * detector.
     */
    private long connectionGeneration;
    /**
     * The address of the last peer that was attached <em>while a session existed</em>, and when its
     * link went away. See {@link #KNOWN_PEER_MEMORY_MILLIS} and {@link #isKnownPeerLocked}.
     */
    private InetAddress lastKnownPeerAddress;
    private long lastKnownPeerAtMillis;
    /** Rate limit state for the extra-connection warning; see {@link #shouldWarnExtraConnectionLocked}. */
    private boolean extraConnectionWarned;
    private long lastExtraConnectionWarnAtMillis;
    private long extraConnectionsRejectedSinceWarn;
    /**
     * Snapshot types the queue cap discarded and whose producer must therefore be told to send them
     * again (net-fix-7); drained once a frame by {@link #drainOverflowDroppedSnapshotTypes()}.
     *
     * <p>An {@link java.util.EnumSet} rather than a count or a queue because the only question the
     * pump has to answer is "which producers owe a resend": two dropped {@code NPC_FLEET_SET}s need
     * exactly one forced resend, and the set collapses that for free while bounding the memory at the
     * number of message types no matter how long the pump goes without asking.
     */
    private final java.util.EnumSet<CoopMessages.Type> overflowDroppedSnapshotTypes =
            java.util.EnumSet.noneOf(CoopMessages.Type.class);
    private String connectHost;
    private int connectPort;
    /**
     * {@link #connectHost} resolved to an address, cached for the whole {@code connect()} call.
     * Resolution is a <em>blocking</em> OS call and this runs on the campaign thread, so it must not
     * happen once per 500 ms retry: a name whose resolver is down costs the game a frame-long stall
     * every retry, which is the one thing nothing here is allowed to do. Null means "not resolved
     * yet"; see {@link #resolveConnectAddressLocked}.
     */
    private InetSocketAddress resolvedConnectAddress;
    /** Earliest millis at which another resolver call may be made; see {@link #resolveBackoffMillis}. */
    private long nextResolveAttemptAtMillis;
    /** Current negative-cache backoff, doubling to {@link #RESOLVE_RETRY_MAX_MILLIS}. */
    private long resolveBackoffMillis;
    private boolean resolveFailureLogged;
    private long nextConnectAttemptAtMillis;
    private boolean connectFailureLogged;
    /** Delay the next guest retry is scheduled with; raised by {@link #noteLobbyRejected()}. */
    private long connectRetryDelayMillis = CONNECT_RETRY_DELAY_MILLIS;
    /** Set by {@link #stopReconnecting(String)}: the guest connect loop is over for this launch. */
    private boolean guestConnectStopped;
    /** Frames ingested so far in the current campaign frame; see {@link #MAX_FRAMES_PER_POLL}. */
    private int framesThisPoll;
    private final CoopPeerReadSchedule readSchedule = new CoopPeerReadSchedule();
    /**
     * Bytes read off TCP sockets so far in the current campaign frame; see
     * {@link #MAX_INBOUND_BYTES_PER_FRAME}.
     */
    private long inboundBytesThisFrame;
    /**
     * "May a message of this type be written to the peer right now?", or null for "anything may".
     * See {@link #setOutboundWriteGate}.
     */
    private volatile java.util.function.Predicate<CoopMessages.Type> outboundWriteGate;

    public CoopNetService() {
        this(CoopSessionClock::millis);
    }

    /** Test seam: a fake clock drives the keepalive and challenge timers without real waiting. */
    CoopNetService(LongSupplier clockMillis) {
        this(clockMillis, 1);
    }

    /** Explicit production capacity; the game entry point applies the supported startup policy. */
    public CoopNetService(int peerCapacity){this(CoopSessionClock::millis,Math.min(peerCapacity,CoopNetStartupConfig.MAX_GUESTS_V1));}

    /** Test seam: an explicit peer capacity. */
    CoopNetService(LongSupplier clockMillis, int peerCapacity) {
        this.clockMillis = clockMillis == null ? CoopSessionClock::millis : clockMillis;
        int capacity = Math.max(1, peerCapacity);
        List<CoopPeerLink> table = new ArrayList<>(capacity);
        for (int slot = 0; slot < capacity; slot++) {
            table.add(new CoopPeerLink(slot, MAX_FRAME_BYTES));
        }
        this.peers = List.copyOf(table);
        this.inbound = new CoopReconnectInbox<>(capacity*3); // resume, combat, terminal verdict per socket
    }

    /** How many peers this transport will hold at once; a V1 production maximum of three (see {@code coop.maxGuests}). */
    public int peerCapacity() {
        return peers.size();
    }

    /** Test seam: frames ingested so far in the current campaign frame. */
    int framesInLastPoll() {
        synchronized (lifecycleLock) {
            return framesThisPoll;
        }
    }

    /**
     * Test seam: one peer slot, so a test can plant the half-written frame a full kernel send buffer
     * produces without having to arrange a real one.
     */
    CoopPeerLink peerForTest(int slot) {
        synchronized (lifecycleLock) {
            return peers.get(slot);
        }
    }

    // TCP-only fixtures can use port zero without dropping a reservation
    // and racing the next listening socket in a parallel runner.
    int localTcpPortForTest() {
        synchronized (lifecycleLock) {
            return serverChannel==null ? -1 : serverChannel.socket().getLocalPort();
        }
    }

    /** Test seam: bytes read off TCP sockets so far in the current campaign frame. */
    long inboundBytesInLastFrame() {
        synchronized (lifecycleLock) {
            return inboundBytesThisFrame;
        }
    }

    /**
     * Opens a campaign frame: the inbound frame and byte budgets below are what one <em>frame</em>
     * may spend, not what one poll may (net-fix-3).
     *
     * <p>Why this is not folded into {@link #flushOutbound()}: the pump calls that from nine places
     * per frame - the pre/post drains, the battle bridge, the terminal-stop linger - so a reset
     * living there would hand a flooding peer nine budgets per frame instead of one. The budget was
     * already effectively per-batch before this, because {@link #pollInbound()} re-polls whenever the
     * queue runs dry and the pump's drain loops until it returns null.
     *
     * <p>Safe to call when nothing is connected, and safe never to call: a caller that never opens a
     * frame simply spends one budget for its whole life, which is the conservative direction.
     */
    public void beginFrame() {
        synchronized (lifecycleLock) {
            framesThisPoll = 0;
            inboundBytesThisFrame = 0L;
            readSchedule.beginFrame(peers.size());
        }
    }

    /**
     * Injection seam for the outbound half of the pump's reconnect-grace whitelist (net-fix-1).
     *
     * <p>The pump passes {@code type -> peerProvenForOutbound() || allowedDuringReconnectGrace(type)}.
     * While a grace window is open the socket in the peer slot may belong to anybody, and the
     * receiver drops everything but the resume vocabulary anyway - so writing ordinary semantic
     * traffic onto it does not deliver it, it <em>destroys</em> it. Refused messages stay queued in
     * order and go out once the resume completes; the resume request itself travels through this same
     * queue, which is why the gate is per message rather than per peer.
     *
     * <p>Not the only guard: {@link #allowedBeforeProof} is the transport's own copy of the rule, keyed
     * on the socket's {@link CoopPeerLink#proven()} flag rather than on the pump's grace state, and it
     * covers the one frame between a replacement attaching and the pump noticing.
     *
     * @param gate null restores "write everything", which is the state before a pump installs one
     */
    public void setOutboundWriteGate(java.util.function.Predicate<CoopMessages.Type> gate) {
        this.outboundWriteGate = gate;
    }

    /**
     * Whether queued credit grants are currently being held on purpose rather than stranded — i.e.
     * whether the pump's write gate is refusing {@code CREDITS_GRANT} right now, which it does for
     * exactly the length of a reconnect grace.
     *
     * <p>Read by {@link #attachChannelLocked}: a new socket arriving <em>into</em> a grace is the
     * reconnecting partner, and the grant queued behind it is about to be delivered to the player it
     * was meant for. A new socket arriving with no grace open is a different session, and the grant is
     * stale. The transport has no other way to tell those two apart, and getting it wrong either
     * cancels a good gift or pays a stranger. See {@code CoopPeerLink#dropStaleOutboundForNewSocket}.
     */
    boolean grantsHeldForResumeLocked() {
        java.util.function.Predicate<CoopMessages.Type> gate = outboundWriteGate;
        return gate != null && !gate.test(CoopMessages.Type.CREDITS_GRANT);
    }

    /**
     * Sets the full player id stamped onto outbound TCP messages that do not already carry one, and
     * derives the short sender id used in the datagram envelope. Called once per session start; a null
     * clears both (session teardown).
     */
    public void setLocalSenderId(String playerId) {
        synchronized (lifecycleLock) {
            applyLocalSenderIdLocked(playerId);
        }
    }

    private void applyLocalSenderIdLocked(String playerId) {
        localSenderId = playerId;
        localDatagramSenderId = playerId == null ? "" : CoopMessages.wireToken(playerId);
    }

    /**
     * Sets the session token every inbound datagram must carry, and that every outbound transport
     * datagram is stamped with. Null (pre-handshake, post-teardown) means "drop all datagrams": before
     * a session exists there is nothing legitimate to receive, and accepting anything then is exactly
     * the hole the token closes.
     *
     * <p>For compatibility, a guest connection (one host peer) and a host with a single provisioned
     * peer still mark their attached socket as proven here. On a multi-slot host, the token belongs to
     * the shared campaign but proof belongs to an individual TCP connection, so this method deliberately
     * does <em>not</em> prove every occupied slot. The host must call {@link #markPeerProven(String)}
     * only after accepting that specific peer's handshake or resume. Otherwise one guest's successful
     * handshake would let every other unverified socket bypass the handshake deadline and session-traffic
     * write gate.
     */
    public void setExpectedSessionToken(String token) {
        synchronized (lifecycleLock) {
            boolean changed = !java.util.Objects.equals(expectedSessionToken, token);
            if (awaitingResume ? token==null || !java.util.Objects.equals(suspendedToken,token) : changed)
                clearMailLocked();
            if (awaitingResume) suspendedToken=null;
            expectedSessionToken = token;
            awaitingResume=false;
            long now = clockMillis.getAsLong();
            boolean legacySinglePeerProof = role == CoopConnectionRole.GUEST || peers.size() == 1;
            for (CoopPeerLink peer : peers) {
                if (token != null && legacySinglePeerProof && peer.channelLive()) {
                    peer.markProven();
                }
                // A fresh token means a fresh session: an address validated for the previous one proves
                // nothing about this one, and the keepalive timer restarts from now rather than firing
                // immediately on the strength of a long-idle previous session.
                if (token != null) {
                    peer.noteDatagramSent(now);
                }
                // Red-team C8: that claim used to be a comment only. On the host the validated return
                // address is learned from the wire and must be re-earned through the path challenge
                // when the session changes; on the guest it is the configured host address, which no
                // session change invalidates and clearing which would silence the guest's own stream.
                if (changed && role == CoopConnectionRole.HOST) {
                    peer.setValidatedUdpAddress(null);
                }
                peer.forgetCandidate();
            }
        }
    }

    /**
     * Marks only the authenticated peer's current socket as proven after that peer's handshake or
     * reconnect-resume has been accepted. This is mandatory on multi-slot hosts, where the campaign
     * datagram token is shared but TCP proof is per connection.
     *
     * @param playerId full identity learned from the TCP connection being accepted
     * @return true only when a live, identity-bound peer slot was marked; false for unknown or detached
     *         identities so stale session rows cannot authenticate a replacement socket
     */
    public boolean markPeerProven(String playerId) {
        if (playerId == null || playerId.trim().isEmpty()) {
            return false;
        }
        synchronized (lifecycleLock) {
            CoopPeerLink peer = peerBySenderIdLocked(playerId.trim());
            if (peer == null || !peer.channelLive()) {
                return false;
            }
            peer.markProven();
            return true;
        }
    }

    /**
     * Channels attached over this service's life; see {@link #connectionGeneration}. A change between
     * two frames means the slot is held by a different socket than it was, whether or not the
     * transport ever reported a disconnect in between.
     */
    public long connectionGeneration() {
        synchronized (lifecycleLock) {
            return connectionGeneration;
        }
    }

    /** Authenticates only the socket which supplied a proof, never another same-ID connection. */
    public boolean markPeerProven(long generation, String playerId) {
        if (playerId == null || playerId.isBlank()) return false;
        synchronized (lifecycleLock) {
            CoopPeerLink peer = peerByConnectionLocked(generation, playerId);
            if (peer == null || peer.peerAnnouncedLeave()) return false;
            peer.markProven();
            return true;
        }
    }

    /** Proof is a property of this live socket, not of another slot with the same player ID. */
    public boolean isPeerConnectionProven(long generation, String playerId) {
        if (playerId == null || playerId.isBlank()) return false;
        synchronized (lifecycleLock) {
            CoopPeerLink peer = peerByConnectionLocked(generation, playerId);
            return peer != null && peer.proven() && !peer.peerAnnouncedLeave();
        }
    }

    /** Address of the exact proof-carrying socket; an unknown generation has no fallback. */
    public InetAddress pinnedPeerAddress(long generation, String senderId) {
        synchronized (lifecycleLock) {
            CoopPeerLink peer = peerByConnectionLocked(generation, senderId);
            return peer == null ? null : peer.pinnedPeerAddress();
        }
    }

    // Reserve delivery on the authenticated generation before mutating any lease.
    // The callback runs under the same lock as socket replacement and queue insertion.
    boolean admitResume(long generation,String id,String session,java.util.function.BooleanSupplier action) {
        synchronized (lifecycleLock) {
            if (role!=CoopConnectionRole.NONE) {
                var peer=peerByConnectionLocked(generation,id);
                if (peer==null || peer.peerAnnouncedLeave() || hasPendingSessionLeave(id,session)
                        || expectedSessionToken!=null && !CoopMessages.wireToken(session).equals(expectedSessionToken)
                        || awaitingResume && suspendedToken!=null && !CoopMessages.wireToken(session).equals(suspendedToken)
                        || outboundWriteGate!=null && !outboundWriteGate.test(CoopMessages.Type.SESSION_RESUME_ACCEPT))
                    return false;
                var mail=resumeMail.get(id);
                if (mail!=null && !peer.canInherit(mail)) return false;
                if (peer.pendingWrite()!=null || peer.rosterStream.sending()) return false;
            }
            return action.getAsBoolean();
        }
    }

    // Called inside admitResume after identity and lease validation. No gameplay
    // flush here: the new lease must be the first reply, before outstanding replay.
    boolean writeResumePermit(long generation, String id, CoopMessages.Message permit, Runnable adapter) {
        synchronized (lifecycleLock) {
            if (role==CoopConnectionRole.NONE) {
                adapter.run();
                return true;
            }
            var peer=peerByConnectionLocked(generation,id);
            if (peer==null || permit.type()!=CoopMessages.Type.SESSION_RESUME_ACCEPT
                    || peer.pendingWrite()!=null || peer.rosterStream.sending()
                    || outboundWriteGate!=null && !outboundWriteGate.test(permit.type())) return false;
            var stamped=permit.withSenderId(localSenderId);
            var bytes=encodeOutboundFrameLocked(peer,stamped);
            if (bytes==null) return false;
            peer.setPendingWrite(ByteBuffer.wrap(bytes),stamped);
            try {
                if (writePendingLocked(peer,peer.channel())) {
                    peer.clearPendingWrite();
                    return true;
                }
            } catch (Exception failed) {
                CoopLog.warn(CoopNetService.class,"Coop resume permit write interrupted",failed);
            }
            // Never complete the suffix on another connection. The original
            // registration and grace are still intact on this failure edge.
            closeLinkLocked(peer);
            return false;
        }
    }

    /** Return true only after the complete leave frame reached each live socket. */
    boolean flushLeave(CoopMessages.Message leave, boolean first) {
        synchronized (lifecycleLock) {
            var targets=new java.util.ArrayList<CoopPeerLink>();
            for (var peer:peers) if (peer.channelLive()) targets.add(peer);
            if (targets.isEmpty()) {
                if (first) send(leave);
                flushOutbound();
                return false;
            }
            var stamped=leave.withSenderId(localSenderId);
            for (var peer:targets) {
                if (!peer.proven() || !sameWireSession(stamped)) continue;
                if (!peer.wroteLeave(leave.seq()) && !stamped.equals(peer.pendingWriteMessage())
                        && !peer.outbound().contains(stamped)) queueLocked(peer,stamped);
            }
            flushOutbound();
            return targets.stream().allMatch(peer->peer.wroteLeave(leave.seq()));
        }
    }

    /** Replies to the exact inbound socket, even while an older socket still claims its ID. */
    public boolean sendToConnection(long generation, String senderId, CoopMessages.Message message) {
        if (message == null) return false;
        synchronized (lifecycleLock) {
            CoopPeerLink peer = peerByConnectionLocked(generation, senderId);
            if (peer == null) return false;
            return queueLocked(peer, message.withSenderId(localSenderId));
        }
    }

    private CoopPeerLink peerByConnectionLocked(long generation, String senderId) {
        if (generation <= 0L) return null;
        for (CoopPeerLink peer : peers) {
            if (peer.channelLive() && peer.attachGeneration() == generation
                    && java.util.Objects.equals(senderId, peer.senderId())) return peer;
        }
        return null;
    }

    /** Whether a resume landed in a spare seat while the old named seat still exists. */
    public boolean hasOtherPeerConnection(long generation, String senderId) {
        if (senderId == null || senderId.isBlank()) return false;
        synchronized (lifecycleLock) {
            if (peerByConnectionLocked(generation, senderId) == null) return false;
            for (CoopPeerLink peer : peers) {
                if (peer.attachGeneration() != generation && senderId.equals(peer.senderId())) return true;
            }
            return false;
        }
    }

    /**
     * Retires duplicate old sockets after the pump verified session, password and nonblank peer
     * lease. The candidate keeps its framer and deferred input. A leave remains terminal.
     */
    public boolean promoteResumeConnection(long generation, String senderId, String sessionId) {
        if (senderId == null || senderId.isBlank() || sessionId == null || sessionId.isBlank()) return false;
        synchronized (lifecycleLock) {
            CoopPeerLink candidate = peerByConnectionLocked(generation, senderId);
            if (role != CoopConnectionRole.HOST || candidate == null || candidate.peerAnnouncedLeave()
                    || hasPendingSessionLeave(senderId, sessionId)) return false;
            for (CoopPeerLink peer : peers) {
                if (peer != candidate && senderId.equals(peer.senderId()) && peer.peerAnnouncedLeave()) return false;
            }
            for (CoopPeerLink peer : peers) {
                if (peer == candidate || !senderId.equals(peer.senderId())) continue;
                if (!candidate.canInherit(peer) || peer.pendingWriteMessage()!=null
                        && candidate.outboundDepth()+peer.outboundDepth()>=QUEUE_DROP_LINK_MESSAGES) return false;
                closeLinkLocked(peer);
                detachedOwners.remove(peer);
                candidate.inheritResumeDelivery(peer);
                peer.reset();
            }
            enforceQueueCapLocked(candidate);
            refreshConnectedLocked();
            return candidate.channelLive();
        }
    }

    /** The named connection's provenance; adding another guest does not change it. */
    public long peerConnectionGeneration(String playerId) {
        synchronized (lifecycleLock) {
            CoopPeerLink peer = peerBySenderIdLocked(playerId);
            return peer == null ? 0L : peer.attachGeneration();
        }
    }

    /**
     * Records one failed password proof from {@code source} and, past {@link #MAX_FAILED_PROOFS},
     * puts that source into an exponential cooldown during which its connections are closed with no
     * reply at all (red-team A3).
     *
     * <p>Called by the pump from its password check, because only the pump knows a proof failed —
     * from the transport's side a wrong password is an ordinary message on an ordinary connection.
     * The cooldown lives here because this is where connections are accepted, and refusing the
     * <em>next</em> connection is the only thing that actually costs a guesser anything: the wrong
     * guess drops the socket, which frees the slot, so the connection-attempt throttle saw every
     * guess as a fresh first attempt.
     *
     * <p>Cooldown: 30 s at the third failure, doubling per failure after it, capped at 10 minutes.
     * A null source (address unreadable) is ignored rather than throttling everyone.
     *
     * @param source the peer address the failed proof arrived from; IPv6 is counted per /64
     */
    public void noteFailedProof(InetAddress source) {
        String key = throttleKey(source);
        if (key == null) {
            return;
        }
        synchronized (lifecycleLock) {
            long now = clockMillis.getAsLong();
            AttemptRecord record = recordForLocked(key);
            record.failedProofs++;
            if (record.failedProofs < MAX_FAILED_PROOFS) {
                return;
            }
            long cooldown = FAILED_PROOF_COOLDOWN_MILLIS;
            for (int doubling = MAX_FAILED_PROOFS; doubling < record.failedProofs
                    && cooldown < FAILED_PROOF_MAX_COOLDOWN_MILLIS; doubling++) {
                cooldown *= 2L;
            }
            cooldown = Math.min(cooldown, FAILED_PROOF_MAX_COOLDOWN_MILLIS);
            record.proofThrottledUntilMillis = now + cooldown;
            record.proofThrottleLogged = false;
            CoopLog.warn(CoopNetService.class, "Coop TCP refusing connections from "
                    + source.getHostAddress() + " for " + cooldown + " ms after "
                    + record.failedProofs + " failed lobby password proofs");
        }
    }

    /**
     * Whether {@code source} is inside the cooldown {@link #noteFailedProof} put it in. Exposed for
     * the pump and for tests; the accept path consults it itself.
     */
    public boolean isProofThrottled(InetAddress source) {
        String key = throttleKey(source);
        if (key == null) {
            return false;
        }
        synchronized (lifecycleLock) {
            AttemptRecord record = attemptsByAddress.get(key);
            return record != null && clockMillis.getAsLong() < record.proofThrottledUntilMillis;
        }
    }

    /**
     * The address the single v1 peer is pinned to, or null when nothing is attached. The
     * senderId-less form of {@link #pinnedPeerAddress(String)}, for the callers that only ever have
     * one peer to talk about — which with a capacity of 1 is all of them.
     */
    public InetAddress activePeerAddress() {
        synchronized (lifecycleLock) {
            for (CoopPeerLink peer : peers) {
                if (peer.occupied() && peer.pinnedPeerAddress() != null) {
                    return peer.pinnedPeerAddress();
                }
            }
            return null;
        }
    }

    /**
     * The TCP address pinned to the peer with this sender id, or — when the id names nobody, which is
     * every message that arrives before the peer has stamped one — the address of the single occupied
     * slot. Exists so a caller holding a message can name its sender to {@link #noteFailedProof}.
     */
    public InetAddress pinnedPeerAddress(String senderId) {
        synchronized (lifecycleLock) {
            CoopPeerLink named = peerBySenderIdLocked(senderId);
            if (named != null) {
                return named.pinnedPeerAddress();
            }
            for (CoopPeerLink peer : peers) {
                if (peer.occupied() && peer.pinnedPeerAddress() != null) {
                    return peer.pinnedPeerAddress();
                }
            }
            return null;
        }
    }

    /**
     * Records that one composed datagram went out over TCP instead of UDP because it exceeded
     * {@link #MAX_DATAGRAM_BYTES} (Phase 20 M4). The decision belongs to the pump — it owns the
     * transport router — but the counter belongs here beside the other datagram evidence, so
     * {@code LINK_STATUS} and the connection doctor report one set of numbers.
     */
    public void noteDatagramEscalatedToTcp() {
        synchronized (lifecycleLock) {
            escalatedToTcp++;
        }
    }

    /** Immutable snapshot of the UDP transport counters; see {@link CoopDatagramStats}. */
    public CoopDatagramStats datagramStats() {
        synchronized (lifecycleLock) {
            long lastInbound = 0L;
            String validated = "";
            for (CoopPeerLink peer : peers) {
                lastInbound = Math.max(lastInbound, peer.lastInboundDatagramAtMillis());
                if (validated.isEmpty() && peer.validatedUdpAddress() != null) {
                    validated = peer.validatedUdpAddress().toString();
                }
            }
            return new CoopDatagramStats(droppedNoToken, droppedTokenMismatch, droppedForeignSource,
                    droppedMalformed, probesSent, probeEchoesReceived, pathValidations, keepalivesSent,
                    keepalivesReceived, icmpTransients, oversizedDatagrams, escalatedToTcp,
                    connectionAttempts, connectionsThrottled, invalidFrames, connectionsDroppedForGarbage,
                    droppedOversizedInbound, droppedBadEpoch, droppedBadChunk, handshakeDeadlineDrops,
                    proofThrottled, queueOverflowDrops, lastInbound, validated);
        }
    }

    public void startHost(int port) {
        synchronized (lifecycleLock) {
            String senderId = localSenderId;
            shutdownLocked();
            // Restored across the teardown: shutdownLocked() clears the id because a finished session
            // has no local player, but starting a session is not finishing one, and the pump is free
            // to set the id on either side of this call. See connect() for the case that was broken.
            applyLocalSenderIdLocked(senderId);
            role = CoopConnectionRole.HOST;
            startNetworkDiagnostics();
            try {
                // Take ownership before any configuration or bind can fail.
                // shutdownLocked then closes even a partially started listener.
                serverChannel = ServerSocketChannel.open();
                ServerSocketChannel channel = serverChannel;
                channel.configureBlocking(false);
                channel.socket().setReuseAddress(true);
                channel.bind(new InetSocketAddress(port));
                openUdpLocked(new InetSocketAddress(port), null);
                CoopLog.info(CoopNetService.class, "Coop TCP host listening on port " + port
                        + " (peer capacity " + peers.size() + ")");
            } catch (Exception ex) {
                shutdownLocked();
                throw new IllegalStateException("Unable to start coop TCP host on port " + port, ex);
            }
        }
    }

    public void connect(String host, int port) {
        synchronized (lifecycleLock) {
            // Preserved across the teardown below. Both guest start paths set the id and then call
            // connect(), and shutdownLocked() used to null it — so every frame a guest sent went out
            // with senderId=null, no peer was ever learned by name, and every host unicast degraded
            // to the broadcast fallback. Invisible at capacity 1, wrong for the N-ready routing.
            String senderId = localSenderId;
            shutdownLocked();
            applyLocalSenderIdLocked(senderId);
            role = CoopConnectionRole.GUEST;
            startNetworkDiagnostics();
            connectHost = host;
            connectPort = port;
            nextConnectAttemptAtMillis = 0L;
            connectFailureLogged = false;
            // Guest binds an ephemeral UDP port and sends to the host's known address; the host
            // learns the guest's UDP address from the first datagram it receives. Null target while
            // the name has not resolved: flushDatagramsLocked drops rather than buffers, and the
            // resolution that succeeds later installs the target.
            openUdpLocked(new InetSocketAddress(0),
                    resolveConnectAddressLocked(System.currentTimeMillis()));
            pollNetworkLocked();
        }
    }

    record GuestTarget(String host, int port) {
        String display() {
            return host.contains(":") && !host.startsWith("[")
                    ? "[" + host + "]:" + port : host + ":" + port;
        }
    }

    GuestTarget guestTarget() {
        synchronized (lifecycleLock) {
            return role == CoopConnectionRole.GUEST && connectHost != null
                    ? new GuestTarget(connectHost, connectPort) : null;
        }
    }

    public boolean matchesSakuraGuestRoute(String launchedEndpoint) {
        synchronized (lifecycleLock) {
            return launchedEndpoint != null && role == CoopConnectionRole.GUEST && connectHost != null
                    && coop.config.CoopSakuraGuestRoute.endpoint(connectHost, connectPort).equals(launchedEndpoint);
        }
    }

    public CoopConnectionRole role() {
        synchronized (lifecycleLock) {
            return role;
        }
    }

    /**
     * Whether any peer's TCP channel is up. Reads a cached flag while connected — the pump and the
     * battle bridge ask this ~11 times a frame, and every one of those calls used to run a full
     * {@link #pollNetworkLocked()} (accept + read loop + datagram receive), which is where most of the
     * measured ~3000 socket syscalls/s came from (perf audit #10).
     *
     * <p>The flag is refreshed by {@link #refreshConnectedLocked()} from every path that can change the
     * answer: every poll, and every mutation of the peer table (attach, close, shutdown). A peer
     * that vanishes is only ever discovered inside a poll (a {@code read} of -1), and the pump polls at
     * the head of its frame via {@link #flushOutbound()} — immediately before {@code detectPeerDisconnect}
     * reads this — so a transition is still observed on the frame it happens.
     *
     * <p>While the flag is false this still polls, and deliberately: a connection can only be
     * <em>established</em> inside a poll (host accept, guest connect-retry), and callers spinning on
     * this to wait for a peer — including a guest reconnecting mid-battle, when the campaign pump is
     * not running to poll for it — must keep driving that.
     */
    public boolean isConnected() {
        if (connected) {
            return true;
        }
        synchronized (lifecycleLock) {
            pollNetworkLocked();
            return connected;
        }
    }

    long sentSequenceUpperBound() {return nextSeq.get();}

    public long nextSeq() {
        return nextSeq.incrementAndGet();
    }

    /**
     * Broadcasts a TCP message to every peer, stamping the local {@code senderId} when the message
     * does not already carry one. Stamping here rather than in the ~50 factories keeps the id out of
     * every call site and means one seam owns "who sent this"; an explicitly stamped message (a
     * relay, later) is left alone.
     *
     * <p>With the v1 capacity of 1 this is exactly what it always was: one queue, one socket.
     */
    /** Atomic admission for an event whose producer can retain it. No recipient
     * takes a copy unless every intended recipient can accept one. */
    public boolean tryBroadcastEvent(CoopMessages.Message message) {
        synchronized (lifecycleLock) {
            if (!isConnectionScopedControl(message.type()))
                for (var mail:resumeMail.values()) if (saturated(mail)) return false;
            for (var peer:peers) if (broadcastRecipientLocked(peer) && saturated(peer)) return false;
            send(message);
            return true;
        }
    }

    // Scoped to one call under lifecycleLock. Record admission before queue
    // diagnostics or a transport callback can interrupt the caller.
    private static final class BattleAdmission {
        final CoopMessages.Message message;
        final java.util.Set<String> remaining=new java.util.LinkedHashSet<>();
        String current;
        BattleAdmission(CoopMessages.Message message) { this.message=message; }
    }
    private BattleAdmission admission;

    public final java.util.Set<String> transferBattleResult(CoopMessages.Message message,
            java.util.Set<String> blocked, String required, boolean retry) {
        synchronized (lifecycleLock) {
            if (admission!=null) throw new IllegalStateException("Nested battle admission");
            // Non-socket transports own admission through their broadcast adapter.
            if (role==CoopConnectionRole.NONE && isConnected() && !retry)
                return offerBattleEvent(message,blocked);
            var plan=new BattleAdmission(message);
            if (!retry) {
                plan.remaining.addAll(resumeMail.keySet());
                for (var peer:peers) if (broadcastRecipientLocked(peer) && peer.senderId()!=null
                        && (peer.proven() || detachedOwners.containsKey(peer) || peers.size()==1))
                    plan.remaining.add(peer.senderId());
            }
            if (required!=null && !required.isBlank()) plan.remaining.add(required);
            if (plan.remaining.isEmpty())
                throw new IllegalStateException("No original battle result recipient");
            admission=plan;
            try {
                if (retry) admitBattleSeat(plan,required);
                else offerBattleEvent(message,blocked);
            } catch (RuntimeException | LinkageError interrupted) {
                CoopLog.warn(getClass(),"Battle result interrupted, retained seats="+plan.remaining.size(),interrupted);
            } finally {
                admission=null;
            }
            return plan.remaining;
        }
    }

    private void admitBattleSeat(BattleAdmission plan,String id) {
        plan.current=id;
        trySendToMember(id,plan.message); // only the enqueue site certifies admission
    }

    /** Deliver once per original member. Blocked recipients remain the caller's responsibility. */
    public java.util.Set<String> offerBattleEvent(CoopMessages.Message m, java.util.Set<String> blocked) {
        synchronized (lifecycleLock) {
            if (admission!=null && admission.message==m) {
                for (String id:List.copyOf(admission.remaining))
                    if (!blocked.contains(id)) admitBattleSeat(admission,id);
                return admission.remaining;
            }
            if (blocked.isEmpty() && tryBroadcastEvent(m)) return java.util.Set.of();
            var remaining=new java.util.LinkedHashSet<String>();
            var recipients=new java.util.LinkedHashSet<String>();
            if (!isConnectionScopedControl(m.type())) recipients.addAll(resumeMail.keySet());
            for (var peer:peers) if (broadcastRecipientLocked(peer) && peer.senderId()!=null
                    && (peer.proven() || detachedOwners.containsKey(peer) || peers.size()==1))
                recipients.add(peer.senderId());
            for (String id:recipients)
                if (blocked.contains(id) || !trySendToMember(id,m)) remaining.add(id);
            return remaining;
        }
    }

    /** Only for a return frame retained by its producer after backpressure.
     * The producer owns a retry if the original socket vanished. A drained
     * socket alone is never evidence of a peer's campaign commit. */
    public long retryReturn(String id, CoopMessages.Message original) {
        synchronized (lifecycleLock) {
            long generation=peerConnectionGeneration(id);
            if (generation<=0 || original.type()!=CoopMessages.Type.BATTLE_TRANSITION
                    || !isPeerConnectionProven(generation,id) || !sameWireSession(original)
                    || !sendToConnection(generation,id,original)) return 0;
            return generation;
        }
    }

    public enum ReturnWrite { QUEUED, DRAINED, DETACHED }
    public ReturnWrite returnWrite(String player, long generation, CoopMessages.Message original) {
        synchronized (lifecycleLock) {
            var target = peerByConnectionLocked(generation, player);
            if (target == null || !target.proven() || target.peerAnnouncedLeave()
                    || original.type()!=CoopMessages.Type.BATTLE_TRANSITION
                    || expectedSessionToken!=null && !sameWireSession(original)) return ReturnWrite.DETACHED;
            var stamped=original.withSenderId(localSenderId);
            return stamped.equals(target.pendingWriteMessage()) || target.outbound().contains(stamped)
                    ? ReturnWrite.QUEUED : ReturnWrite.DRAINED;
        }
    }

    public boolean trySendToMember(String id, CoopMessages.Message m) {
        synchronized (lifecycleLock) {
            var target=resumeMail.get(id);
            if (expectedSessionToken!=null && !sameWireSession(m)) return false;
            if (target==null) {
                target=latestProvenAttachmentLocked(id);
                if (target==null) {
                    var held=peerBySenderIdLocked(id);
                    if (held!=null && id.equals(detachedOwners.get(held))) target=held;
                }
            }
            if (target==null || isConnectionScopedControl(m.type()) && !target.proven()) return false;
            return queueLocked(target,m.withSenderId(localSenderId));
        }
    }

    public void send(CoopMessages.Message message) {
        if (message == null) {
            return;
        }
        synchronized (lifecycleLock) {
            CoopMessages.Message stamped = message.withSenderId(localSenderId);
            if (!isConnectionScopedControl(stamped.type())) {
                for (var mail : resumeMail.values()) offerOrReport(mail, stamped);
            }
            for (CoopPeerLink peer : peers) {
                if (broadcastRecipientLocked(peer)) {
                    offerOrReport(peer, stamped);
                }
            }
        }
    }

    private boolean broadcastRecipientLocked(CoopPeerLink peer) {
        if (role == CoopConnectionRole.GUEST) {
            return peer.slot() == 0;
        }
        // Keep known detached identities for reconnect replay, but never queue room traffic in
        // empty future seats. Those queues have no socket that could drain them.
        return role != CoopConnectionRole.HOST || peers.size() == 1
                || peer.occupied() || peer.senderId() != null;
    }

    /**
     * Unicasts a TCP message to the peer whose {@link CoopPeerLink#senderId()} matches, and falls
     * back to {@link #send} when it does not match anyone.
     *
     * <p>The fallback is the load-bearing half. A request/response pair is only addressable once the
     * requester has stamped a message we have seen — which is true for everything after the lobby
     * exchange, and false for the exchange itself. Rather than make every caller reason about that,
     * an unknown or null id means "everyone", which with capacity 1 is the same peer anyway.
     */
    public void sendTo(String senderId, CoopMessages.Message message) {
        if (message == null) {
            return;
        }
        synchronized (lifecycleLock) {
            CoopPeerLink target = peerBySenderIdLocked(senderId);
            if (!isConnectionScopedControl(message.type()) && resumeMail.containsKey(senderId)) {
                target = resumeMail.get(senderId);
            }
            if (target != null) {
                offerOrReport(target, message.withSenderId(localSenderId));
                return;
            }
        }
        // Routed through send() rather than repeating its body: send() is the one seam every
        // subclass and instrumentation hooks, and a fallback that bypassed it would make "unicast to
        // an unnamed peer" invisible to everything watching the broadcast path.
        send(message);
    }

    /**
     * Unicasts only to an already learned, live peer; unlike {@link #sendTo}, an unknown identity
     * never falls back to broadcast. Used by host-to-peer relay paths, where a fallback could leak
     * one player's private state or duplicate a message back to its origin.
     */
    public boolean isPeerConnected(String playerId) {
        synchronized(lifecycleLock){var peer=peerBySenderIdLocked(playerId);return peer!=null && peer.channelLive();}
    }

    public boolean sendToPeerIfConnected(String recipientPlayerId, CoopMessages.Message message) {
        if (recipientPlayerId == null || recipientPlayerId.isEmpty() || message == null) {
            return false;
        }
        synchronized (lifecycleLock) {
            CoopPeerLink target = peerBySenderIdLocked(recipientPlayerId);
            if (target == null || !target.channelLive()) {
                CoopCareerCutTrace.local("TX_NO_TARGET",message,target);
                return false;
            }
            var outgoing=message.withSenderId(localSenderId);
            boolean admitted=queueLocked(target,outgoing);
            CoopCareerCutTrace.wire(admitted?"TX_QUEUED":"TX_REFUSED",outgoing,target.attachGeneration(),target.slot(),recipientPlayerId);
            return admitted;
        }
    }

    private void offerOrReport(CoopPeerLink peer,CoopMessages.Message message) {
        if (!queueLocked(peer,message) && coalesceKey(message)==null) {
            if (peer.noteRefusal(message.type()))
                CoopLog.warn(CoopNetService.class,"Coop admission refused type="+message.type()+" slot="+peer.slot());
        }
    }

    private boolean sameWireSession(CoopMessages.Message m) {
        return m.sessionId()!=null && !m.sessionId().isBlank()
                && CoopMessages.wireToken(m.sessionId()).equals(expectedSessionToken);
    }

    private boolean saturated(CoopPeerLink peer) {
        // A partially written gameplay frame will return to the head on detach.
        int held = peer.pendingWriteMessage()!=null && !isConnectionScopedControl(peer.pendingWriteMessage().type()) ? 1 : 0;
        if (peer.rosterStream.sending()) held++;
        return expectedSessionToken!=null && peer.outboundDepth()+held>=QUEUE_DROP_LINK_MESSAGES;
    }

    // Use the existing single pending frame only. Never append a control to a
    // full gameplay queue, and never pass another partial frame or a closed gate.
    private boolean controlAtCapacity(CoopPeerLink peer, CoopMessages.Message m) {
        var type=m.type();
        if (!isResumeVerdict(type) && type!=CoopMessages.Type.PING && type!=CoopMessages.Type.PONG
                && type!=CoopMessages.Type.SESSION_LEAVE && type!=CoopMessages.Type.RELIABLE_ACK) return false;
        if (peer.pendingWrite()!=null || !peer.outbound().isEmpty()
                && isResumeVerdict(peer.outbound().get(0).type())) flushOutboundLocked(peer);
        if (!peer.channelLive() || peer.pendingWrite()!=null
                || outboundWriteGate!=null && !outboundWriteGate.test(type)
                || !peer.proven() && !allowedBeforeProof(type)
                || peer.rosterStream.sending() && type!=CoopMessages.Type.PING
                   && type!=CoopMessages.Type.PONG && !CoopReconnectInbox.isControl(type)) return false;
        if (!isResumeVerdict(type) && type!=CoopMessages.Type.PING && type!=CoopMessages.Type.PONG
                && !(peer.proven() && (type==CoopMessages.Type.RELIABLE_ACK || type==CoopMessages.Type.SESSION_LEAVE))) return false;
        if (m.sessionId()!=null && !sameWireSession(m)) return false;
        if ((type==CoopMessages.Type.SESSION_LEAVE || type==CoopMessages.Type.RELIABLE_ACK) && !sameWireSession(m)) return false;
        if (type==CoopMessages.Type.SESSION_LEAVE && (!java.util.Objects.equals(localSenderId,m.senderId())
                || peer.unackedCount()<CoopPeerLink.MAX_UNACKED_MESSAGES)) return false;
        byte[] frame=encodeOutboundFrameLocked(peer,m);
        if (frame==null) return false;
        peer.setPendingWrite(ByteBuffer.wrap(frame),m);
        return true;
    }

    private boolean queueLocked(CoopPeerLink peer, CoopMessages.Message stamped) {
        if (saturated(peer)) {
            if (coalesceKey(stamped)!=null && peer.replaceQueued(stamped,coalesceKey(stamped))) return true;
            return controlAtCapacity(peer,stamped);
        }
        peer.clearRefusals();
        if (!peer.backlogged(COALESCE_BACKLOG_MESSAGES)
                || !peer.replaceQueued(stamped, coalesceKey(stamped))) {
            if (isResumeVerdict(stamped.type())) {
                peer.enqueueAheadOfSessionTraffic(stamped);
            } else {
                peer.enqueue(stamped);
                if (admission!=null && stamped.type()==CoopMessages.Type.ALLY_BATTLE_RESULT
                        && stamped.seq()==admission.message.seq()
                        && stamped.payloadJson().equals(admission.message.payloadJson()))
                    admission.remaining.remove(admission.current);
            }
        }
        if (peer.outboundDepth() > QUEUE_DEPTH_WARN_MESSAGES && peer.shouldWarnQueueDepth()) {
            CoopLog.warn(CoopNetService.class, "Coop TCP outbound queue for peer slot " + peer.slot()
                    + " is " + peer.outboundDepth() + " messages deep (warn threshold "
                    + QUEUE_DEPTH_WARN_MESSAGES
                    + "); estimatedQueuedBytes="+peer.queuedEstimatedBytes()+" oldestQueuedMs="+peer.oldestQueuedAge(clockMillis.getAsLong())+" queuedTypes="+peer.queuedTypeCounts()+"; the peer's socket is not draining. Superseded snapshots coalesce and, past "
                    + QUEUE_HARD_CAP_MESSAGES + ", are dropped oldest-first.");
        }
        enforceQueueCapLocked(peer);
        return true;
    }

    /**
     * The queue's hard bound (red-team A4). Past {@link #QUEUE_HARD_CAP_MESSAGES} the oldest
     * superseded snapshot is discarded per message queued, which holds the depth flat while the
     * events behind it keep their order; past {@link #QUEUE_DROP_LINK_MESSAGES} — reachable only when
     * there is nothing left to discard, i.e. the whole queue is semantic events — the link is dropped
     * so the disconnect edge and the reconnect grace can do their job instead of the heap growing.
     */
    private void enforceQueueCapLocked(CoopPeerLink peer) {
        while (peer.outboundDepth() > QUEUE_HARD_CAP_MESSAGES) {
            CoopMessages.Message dropped = peer.dropOldestCoalescable();
            if (dropped == null) {
                break;
            }
            queueOverflowDrops++;
            // net-fix-7: the drop is only harmless if the snapshot is sent again, and two of these
            // producers suppress resends on an unchanged content hash - so unless the pump forces
            // them, a dropped NPC_FLEET_SET or MISSION_POOL_SNAPSHOT is gone until the roster changes
            // or the link reconnects. See CoopPeerLink#dropOldestCoalescable.
            overflowDroppedSnapshotTypes.add(dropped.type());
        }
        if (peer.outboundDepth() <= QUEUE_DROP_LINK_MESSAGES) {
            return;
        }
        CoopLog.warn(CoopNetService.class, "Coop TCP dropping peer slot " + peer.slot()
                + ": queuedTypes="+peer.queuedTypeCounts()+" estimatedQueuedBytes="+peer.queuedEstimatedBytes()+" oldestQueuedMs="+peer.oldestQueuedAge(clockMillis.getAsLong())+"; its outbound queue reached " + peer.outboundDepth() + " undroppable messages (cap "
                + QUEUE_DROP_LINK_MESSAGES + "). The socket has not drained for a long time; treating"
                + " the peer as gone so the reconnect path can run.");
        diagnosticEvent(peer, coop.util.CoopNetworkDiagnostics.Event.OUTBOUND_QUEUE_CAP, null);
        closeLinkLocked(peer);
        queueOverflowDrops += peer.discardOutbound("queue-cap");
    }

    /**
     * Installs the sink told about every queued message that is dropped before reaching a socket
     * (Phase 32 addition B). One listener per service — the credit transfer is the only subsystem
     * that has ever needed one, because it is the only one whose messages nobody re-sends.
     *
     * <p>See {@link CoopOutboundDiscardListener} for what "discarded" does and does not cover.
     */
    public void setOutboundDiscardListener(CoopOutboundDiscardListener listener) {
        synchronized (lifecycleLock) {
            mailListener = listener;
            for (var mail : resumeMail.values()) mail.setOutboundDiscardListener(listener);
            for (CoopPeerLink peer : peers) {
                peer.setOutboundDiscardListener(listener);
            }
        }
    }

    /**
     * Drops every queued {@code CREDITS_GRANT} on every peer, reporting each one to the discard
     * listener. Called by the pump when a session ends for good rather than into a reconnect hold:
     * past that edge the write gate reopens with no session behind it, and the grant would be written
     * onto whatever socket attaches next (credit red-team P1-1).
     *
     * <p>Only grants. The rest of the queue is snapshots and events whose producers reseed after a
     * reconnect, and widening this to "all campaign traffic" would delete state the resume path is
     * built to keep.
     *
     * @return how many grants were dropped
     */
    public int discardOutboundCreditsGrants() {
        synchronized (lifecycleLock) {
            int dropped = 0;
            for (CoopPeerLink peer : peers) {
                dropped += peer.discardOutboundGrants("session-end");
            }
            for (var mail : resumeMail.values()) dropped += mail.discardOutboundGrants("session-end");
            return dropped;
        }
    }

    // ---- 0.1.1 reliable delivery ------------------------------------------------------------------
    //
    // The queue is not the whole story: a reliable one-shot written in full into a socket that then
    // died was lost with no trace, because the resume handshake carried no acknowledgement
    // information. CoopPeerLink now keeps the written-but-unacknowledged ones; these three methods
    // are how the pump acknowledges, replays and finally writes them off. See
    // CoopMessages#isReliableOneShot.

    /** Applies a local receipt to the named delivery ledger, or to an unambiguous legacy link. */
    public void acknowledgeReliable(String senderId, java.util.Collection<Long> seqs) {
        if (seqs == null || seqs.isEmpty()) return;
        synchronized (lifecycleLock) {
            var target = reliableRecipientLocked(senderId);
            if (target != null) target.acknowledgeReliable(seqs);
        }
    }

    /** Receipts from the wire settle only the proven connection that produced them. */
    void acknowledgeReliableFrom(long generation, String senderId, java.util.Collection<Long> seqs) {
        if (senderId == null || seqs == null || seqs.isEmpty()) return;
        synchronized (lifecycleLock) {
            var target = latestProvenAttachmentLocked(senderId);
            if (target != null && target.attachGeneration() == generation) target.acknowledgeReliable(seqs);
        }
    }

    boolean sendReceiptOn(long generation,String id,CoopMessages.Message ack) {
        synchronized (lifecycleLock) {
            if (generation!=peerConnectionGeneration(id)) return false;
            return sendReliableAckTo(id,ack);
        }
    }

    /** A missing recipient keeps the sender's retry outstanding. Receipt traffic is never broadcast. */
    public boolean sendReliableAckTo(String recipient, CoopMessages.Message acknowledgement) {
        if (recipient == null || recipient.isBlank() || acknowledgement == null) return false;
        synchronized (lifecycleLock) {
            var target = latestProvenAttachmentLocked(recipient);
            if (target == null) return false;
            if (acknowledgement.type()!=CoopMessages.Type.RELIABLE_ACK
                    || expectedSessionToken != null && !sameWireSession(acknowledgement)) return false;
            return queueLocked(target, acknowledgement.withSenderId(localSenderId));
        }
    }

    /**
     * Replays everything that peer is still owed, at the head of its queue. Called on both sides of
     * an accepted resume; see {@link CoopPeerLink#requeueUnackedForResend()} for why "at the head"
     * means "behind the resume accept".
     *
     * @return how many of each type were requeued, for the caller's log line; empty when nothing was
     *         owed, which is the ordinary case
     */
    public java.util.Map<CoopMessages.Type, Integer> requeueUnackedReliable(String senderId) {
        synchronized (lifecycleLock) {
            var target = reliableRecipientLocked(senderId);
            return target == null ? java.util.Map.of() : countByType(target.requeueUnackedForResend());
        }
    }

    private CoopPeerLink reliableRecipientLocked(String senderId) {
        if (senderId == null || senderId.isBlank()) return peers.size() == 1 ? peers.get(0) : null;
        var proven = latestProvenAttachmentLocked(senderId);
        return proven == null ? peerBySenderIdLocked(senderId) : proven;
    }

    /**
     * Writes off every unacknowledged reliable message on every peer, because the session that could
     * have redelivered them is over. Credit grants are refunded through the discard listener; the
     * rest is counted so the pump can tell the player what did not make it.
     *
     * @return how many of each non-grant type were lost; empty when nothing was owed
     */
    public java.util.Map<CoopMessages.Type, Integer> drainUnackedReliable(String cause) {
        synchronized (lifecycleLock) {
            java.util.Map<CoopMessages.Type, Integer> counts = new java.util.LinkedHashMap<>();
            for (var mail : resumeMail.values()) mergeCounts(counts,mail.drainUnacked(cause));
            for (CoopPeerLink peer : peers) {
                mergeCounts(counts, peer.drainUnacked(cause));
            }
            return counts;
        }
    }

    /** Total reliable messages awaiting an acknowledgement across the table; tests and the bridge. */
    public int unackedReliableCount() {
        synchronized (lifecycleLock) {
            int total = 0;
            for (var mail : resumeMail.values()) total += mail.unackedCount();
            for (CoopPeerLink peer : peers) {
                total += peer.unackedCount();
            }
            return total;
        }
    }

    /** Renders a {@link #drainUnackedReliable} tally as {@code MARKET_TXN×2, CREDITS_GRANT×1}. */
    public static String describeTypeCounts(java.util.Map<CoopMessages.Type, Integer> counts) {
        StringBuilder text = new StringBuilder();
        for (java.util.Map.Entry<CoopMessages.Type, Integer> entry : counts.entrySet()) {
            if (text.length() > 0) {
                text.append(", ");
            }
            text.append(entry.getKey()).append('×').append(entry.getValue());
        }
        return text.toString();
    }

    /** Sum of a {@link #drainUnackedReliable} tally. */
    public static int totalOf(java.util.Map<CoopMessages.Type, Integer> counts) {
        int total = 0;
        for (int count : counts.values()) {
            total += count;
        }
        return total;
    }

    private static java.util.Map<CoopMessages.Type, Integer> countByType(
            java.util.List<CoopMessages.Message> messages) {
        java.util.Map<CoopMessages.Type, Integer> counts = new java.util.LinkedHashMap<>();
        mergeCounts(counts, messages);
        return counts;
    }

    private static void mergeCounts(java.util.Map<CoopMessages.Type, Integer> counts,
                                    java.util.List<CoopMessages.Message> messages) {
        for (CoopMessages.Message message : messages) {
            counts.merge(message.type(), 1, Integer::sum);
        }
    }

    /**
     * Takes the set of snapshot types the queue cap has discarded since the last call, and forgets
     * them (net-fix-7). Empty on almost every frame; the pump asks once per frame and forces a resend
     * for each producer that would otherwise suppress one on an unchanged hash.
     *
     * <p>Drain-and-clear rather than a listener because the drop happens with the lifecycle lock held,
     * deep inside a send, and calling back into pump code from there would run a producer's resend
     * path underneath the queue it is currently overflowing.
     *
     * @return a copy the caller owns; never null
     */
    public java.util.Set<CoopMessages.Type> drainOverflowDroppedSnapshotTypes() {
        synchronized (lifecycleLock) {
            if (overflowDroppedSnapshotTypes.isEmpty()) {
                return java.util.Collections.emptySet();
            }
            java.util.Set<CoopMessages.Type> drained =
                    java.util.EnumSet.copyOf(overflowDroppedSnapshotTypes);
            overflowDroppedSnapshotTypes.clear();
            return drained;
        }
    }

    private CoopPeerLink peerBySenderIdLocked(String senderId) {
        if (senderId == null || senderId.isEmpty()) {
            return null;
        }
        for (CoopPeerLink peer : peers) {
            if (senderId.equals(peer.senderId())) {
                return peer;
            }
        }
        return null;
    }

    /**
     * Deepest outbound TCP queue in the table. Read by the pump for {@code LINK_STATUS} and by tests;
     * it is the one honest measure of whether a peer's socket is keeping up, and the worst peer is
     * the one worth reporting.
     */
    public int outboundQueueDepth() {
        return queueDepth(false);
    }

    // A detached seat cannot drain and must not stall other players' campaign work.
    int writableQueueDepth() {
        return queueDepth(true);
    }

    private int queueDepth(boolean liveOnly) {
        synchronized (lifecycleLock) {
            int deepest = 0;
            for (CoopPeerLink peer : peers) {
                if (liveOnly && (!peer.channelLive() || !peer.proven())) continue;
                deepest = Math.max(deepest, peer.outboundDepth());
            }
            return deepest;
        }
    }

    /**
     * Whether every peer's outbound side is fully drained: nothing queued <em>and</em> no frame
     * half-written. {@link #outboundQueueDepth()} cannot answer this — {@code flushOutboundLocked}
     * polls a message off the queue before parking its remainder in {@code pendingWrite}, so a frame
     * the kernel only took part of reads as depth 0. A caller that is about to close the link (the
     * terminal-stop linger) has to wait for this, not for the depth, or it truncates the last frame
     * it went out of its way to send.
     */
    public boolean outboundIdle() {
        synchronized (lifecycleLock) {
            for (CoopPeerLink peer : peers) {
                if (peer.outboundDepth() > 0 || peer.pendingWrite() != null || peer.rosterStream.busy()) {
                    return false;
                }
            }
            return true;
        }
    }

    /**
     * Phase 29 M2 cadence input: whether any peer's outbound TCP queue has reached the depth at which
     * this transport starts coalescing ({@link #COALESCE_BACKLOG_MESSAGES}).
     *
     * <p>That threshold is the right one to reuse rather than invent a second number: it is already
     * defined as "this socket is not draining", it is where the transport itself changes behaviour,
     * and a state stream that keeps sending at full rate into a socket the OS is not emptying makes
     * the arrears worse rather than the game smoother. Derived from {@link #outboundQueueDepth()} so
     * a test's fake service only has to override the one method.
     */
    public record PeerPressure(int messages,long bytes,long oldestMillis,int datagrams,long datagramBytes,long oldestDatagramMillis){}
    public PeerPressure peerPressure(String playerId){synchronized(lifecycleLock){var peer=peerBySenderIdLocked(playerId);if(peer==null&&role==CoopConnectionRole.GUEST&&!peers.isEmpty())peer=peers.get(0);if(peer==null)return new PeerPressure(0,0,0,0,0,0);var q=peer.outboundDatagrams();return new PeerPressure(peer.outboundDepth(),peer.queuedEstimatedBytes(),peer.oldestQueuedAge(clockMillis.getAsLong()),q.size(),q.bytes,q.oldestNs()/1_000_000);}}
    public boolean outboundBacklogged(String playerId){return peerPressure(playerId).messages()>=COALESCE_BACKLOG_MESSAGES;}
    public boolean outboundBacklogged() {
        return outboundQueueDepth() >= COALESCE_BACKLOG_MESSAGES;
    }

    /**
     * Coalescing identity, or null for "never coalesce this".
     *
     * <p>The whitelist is only whole-state snapshots, where an older copy carries strictly less
     * information than the newer one that superseded it. Everything else — claims, deltas, results,
     * world deltas, lifecycle, handshakes — is a semantic event whose loss changes the outcome of the
     * game, and none of it is ever dropped no matter how deep the queue gets.
     *
     * <p>{@code STATE_DATAGRAM} keys on the <em>wrapped</em> datagram's type and sender, because one
     * TCP-fallback stream carries two independent streams ({@code FLEET_SNAPSHOT} and
     * {@code NPC_FLEET_MOTION}) from potentially several senders, and superseding across them would
     * silently censor one stream with another. An unparseable wrapper keys as null: something we
     * cannot identify is something we must not throw away.
     */
    static String coalesceKey(CoopMessages.Message message) {
        switch (message.type()) {
            case COMBAT_ENTITY_ACK -> {try{var p=CoopMessages.payload(message);return "COMBAT_ENTITY_ACK|"+p.requiredString("battleId")+'|'+p.requiredString("entityId");}catch(RuntimeException ex){return null;}}
            case COMBAT_ENTITY_REQUEST -> {try{var p=CoopMessages.payload(message);return "COMBAT_ENTITY_REQUEST|"+p.requiredString("battleId");}catch(RuntimeException ex){return null;}}
            case BATTLE_STATUS -> {try{return "BATTLE_STATUS|"+CoopMessages.payload(message).requiredString("battleId");}catch(RuntimeException ex){return null;}}
            case STATION_STATE -> {
                try{String market=new org.json.JSONObject(message.payloadJson()).getString("market");return market.isBlank()||market.length()>256?null:"STATION_STATE|"+market;}
                catch(org.json.JSONException|RuntimeException ex){return null;}
            }
            case HYPERSPACE_WEATHER, TIME_SNAPSHOT, NPC_FLEET_SET, PLAYER_REP_SNAPSHOT, NEX_DIPLOMACY_SNAPSHOT,
                 NEX_OPERATION_INTEL_SNAPSHOT, NEX_GROUND_BATTLE_SNAPSHOT, NEX_COVERT_ACTION_SNAPSHOT,
                 LINK_STATUS, COMBAT_VIDEO_FRAME -> {
                return message.type().name();
            }
            case MISSION_POOL_SNAPSHOT -> {
                // The native bar and the host's bounty listings have independent lifecycles.
                try {
                    if (CoopMessages.payload(message).raw().containsKey("hostBounties")) return "MISSION_POOL_SNAPSHOT|HOST_BOUNTIES";
                } catch (IllegalArgumentException invalid) { return null; }
                return message.type().name();
            }
            case STATE_DATAGRAM -> {
                try {
                    CoopMessages.DatagramHeader header =
                            CoopMessages.parseDatagramHeader(CoopMessages.parseStateDatagram(message));
                    // Red-team C2: the chunk belongs in the key. Without it, a backlogged TCP
                    // fallback superseded chunk 0..n-1 of a tick with chunk n and delivered a batch
                    // missing most of its fleets, which reads as fleets that simply stopped moving.
                    String streamSender = header.senderId();
                    if (header.type() == CoopMessages.Type.PLAYER_FLEET_RELAY) {
                        CoopMessages.Datagram datagram = CoopMessages.parseDatagram(
                                CoopMessages.parseStateDatagram(message));
                        if (datagram.sections().isEmpty()) {
                            return null;
                        }
                        streamSender = CoopPlayerFleetRelayCodec.decode(
                                datagram.sections().get(0).body()).playerId();
                    }
                    return "STATE_DATAGRAM|" + header.type().name() + '|' + streamSender
                            + '|' + header.chunk();
                } catch (RuntimeException ex) {
                    return null;
                }
            }
            default -> {
                return null;
            }
        }
    }

    /**
     * Whether a message's meaning is scoped to the TCP connection it was queued for rather than to the
     * peer slot: the lobby round and the verdicts that end it. Every new connection re-runs that round
     * from scratch — the pump gates all of these on {@code isConnected()} — so a copy left over from a
     * socket that died before flushing is never an answer to anything the new peer asked, and
     * {@link CoopPeerLink#attach} drops it.
     *
     * <p>{@code RELIABLE_ACK} joins them for the same reason from the other direction (0.1.1): an
     * acknowledgement queued for a socket that died tells the socket that replaces it nothing, and
     * dropping it costs exactly one redundant resend, which the receiver's dedup absorbs. It is the
     * one member of this set that is <em>not</em> lobby vocabulary, which is why
     * {@code CoopNetPump#survivesTheDropEdge} and {@code CoopNetPump#isControlPlane} answer
     * differently for it than for the other nine.
     */
    static boolean isConnectionScopedControl(CoopMessages.Type type) {
        return switch (type) {
            case LOBBY_HELLO, LOBBY_CHALLENGE, LOBBY_ACCEPT, LOBBY_REJECT,
                 HANDSHAKE_MANIFEST, HANDSHAKE_RESULT,
                 SESSION_RESUME_REQUEST, SESSION_RESUME_ACCEPT, SESSION_RESUME_REJECT,
                 RELIABLE_ACK,
                 // 0.1.1: a leave is about the socket it was written to. The player who queued one
                 // onto a link that then died has, by the time a replacement attaches, either
                 // stopped existing (in which case the partner saw a drop and needs no help) or
                 // come back - and delivering "I left" over the socket they came back on would end
                 // the session they just resumed.
                 SESSION_LEAVE, STATION_STATE, BATTLE_TRANSITION, BATTLE_ENTRY, REMOTE_CONTROL, ENCOUNTER_CONTINUATION, DELEGATED_BATTLE,
                 // Tactical pilot intent and snapshots are scoped to the active battle/socket; neither is replayed after reconnect.
                 COMBAT_INPUT, COMBAT_AUTHORITY_FRAME,
                 FLEET_COMMAND_REQUEST, FLEET_COMMAND_RESULT, BATTLE_INVITE_REQUEST, BATTLE_INVITE_DECLINE, COMBAT_ENTITY_ACK, COMBAT_ENTITY_REQUEST, COMBAT_SYNC, DEPLOYMENT_POOL, COMBAT_PAUSE, COMBAT_VIDEO_CONTROL, COMBAT_VIDEO_FRAME -> true;
            default -> false;
        };
    }

    /**
     * The three messages that decide whether the peer's reconnect grace window closes (S4-I,
     * 2026-09-14). They are queued ahead of held session traffic rather than at the tail — see
     * {@link CoopPeerLink#enqueueAheadOfSessionTraffic} for the failure that made this necessary.
     *
     * <p>A strict subset of {@link #isConnectionScopedControl}, and deliberately not the whole of it:
     * {@code SESSION_LEAVE} and the lobby round have no business overtaking queued campaign events.
     */
    static boolean isResumeVerdict(CoopMessages.Type type) {
        return type == CoopMessages.Type.SESSION_RESUME_REQUEST
                || type == CoopMessages.Type.SESSION_RESUME_ACCEPT
                || type == CoopMessages.Type.SESSION_RESUME_REJECT;
    }

    /**
     * What a socket that has not proved itself may be sent while a session token is set (net-fix-8):
     * the connection vocabulary above plus the keepalive pair. Everything else is session traffic
     * and waits in the queue for {@link CoopPeerLink#proven()}.
     *
     * <p>The pump's {@link #setOutboundWriteGate} covers the same ground from the far side of the
     * drop edge, and it is one frame late by construction: the half-open replacement attaches inside
     * the previous frame's inbound drain, and the next frame's head-of-frame flush runs before
     * {@code detectPeerDisconnect} opens the grace window. In that frame the pump's gate reads
     * "no grace, write everything" while the socket in the slot has authenticated nothing, and a
     * {@code WORLD_DELTA} written to it is not delivered - the receiver's own whitelist drops
     * session traffic from an unproven generation - it is destroyed. The transport knows the
     * socket is fresh the instant it attaches, so the rule lives here too.
     */
    static boolean allowedBeforeProof(CoopMessages.Type type) {
        return (type != CoopMessages.Type.BATTLE_ENTRY && type != CoopMessages.Type.REMOTE_CONTROL
                && isConnectionScopedControl(type))
                || type == CoopMessages.Type.PING
                || type == CoopMessages.Type.PONG;
    }

    /**
     * Polls the network, then writes everything queued. This is the frame's poll: the pump calls it at
     * the head and the tail of {@code advance()}, so everything that arrived before the frame started
     * is already queued by the time the drains below run.
     */
    public void flushOutbound() {
        long diagnosticStarted=coop.util.CoopPerformanceDiagnostics.start();
        try { synchronized (lifecycleLock) {
            pollNetworkLocked();
            for (CoopPeerLink peer : peers) {
                flushOutboundLocked(peer);
                maybeChallengeCandidateLocked(peer);
                maybeQueueKeepaliveLocked(peer);
                flushDatagramsLocked(peer);
                var q=peer.outboundDatagrams();
                if(peer.occupied()||q.peakBytes>0||peer.diagnosticUdpZero>0||peer.diagnosticUdpErrors>0)coop.util.CoopPerformanceDiagnostics.udp(peer.slot(),q.bytes,q.peakBytes,q.oldestNs(),peer.diagnosticUdpSent,peer.diagnosticUdpZero,peer.diagnosticUdpErrors);
                diagnosticQueue(peer);
                q.sampled();peer.diagnosticUdpSent=peer.diagnosticUdpZero=peer.diagnosticUdpErrors=0;
            }
        }} finally {coop.util.CoopPerformanceDiagnostics.elapsed(coop.util.CoopPerformanceDiagnostics.Stage.NET_FLUSH,diagnosticStarted);}
    }

    /**
     * Next queued TCP message, or null. Drains the queue first and only polls when it runs dry, rather
     * than polling on every call (perf audit #10): the drain loop that empties a 40-message backlog
     * used to cost 40 accept+read+recvfrom passes.
     *
     * <p>The delivered sequence is unchanged. The frame's poll already happened in
     * {@link #flushOutbound()}, so everything that arrived before the frame started is in the queue;
     * the dry poll at the end of the drain is what still lets a message that landed <em>during</em> the
     * frame be processed by it, exactly as before.
     */
    public CoopMessages.Message pollInbound() {
        Inbound entry = pollInboundEntry();
        return entry == null ? null : entry.message();
    }

    /**
     * One received TCP message plus the connection generation of the socket it was framed off
     * (net-fix-5). See {@link CoopPeerLink#attachGeneration()} for the failure the stamp prevents;
     * the short version is that "which socket said this" is not recoverable from the order messages
     * come out of the queue, because one poll can close a link and accept its replacement.
     */
    // These scalar receipts live only as long as accepted, unconsumed terminal messages. They are
    // not a new inbound-memory limit. Counts retain duplicate leaves until each original is consumed.
    private record LeaveMember(String sender, String session) {}
    private record LeaveReceipt(LeaveMember member, long generation) {}
    private final java.util.Map<LeaveReceipt, Integer> pendingSessionLeaveReceipts = new java.util.HashMap<>();
    private final java.util.Map<LeaveReceipt, Integer> unprovenSessionLeaveReceipts = new java.util.HashMap<>();
    private final java.util.Map<LeaveMember, Integer> pendingSessionLeaveMembers = new java.util.HashMap<>();

    private void retainProvenSessionLeave(CoopMessages.Message message, long generation) {
        LeaveMember member = new LeaveMember(message.senderId(), message.sessionId() == null ? "" : message.sessionId());
        pendingSessionLeaveReceipts.merge(new LeaveReceipt(member, generation), 1, Integer::sum);
        pendingSessionLeaveMembers.merge(member, 1, Integer::sum);
    }

    /** A previously proven member's terminal message must reach the pump before another proof for
     * that membership. The receipt survives socket replacement and transport-to-deferred transfer. */
    public boolean hasPendingSessionLeave(String sender, String session) {
        synchronized (lifecycleLock) {
            return pendingSessionLeaveMembers.containsKey(new LeaveMember(sender, session == null ? "" : session))
                    || pendingSessionLeaveMembers.containsKey(new LeaveMember(sender, ""));
        }
    }

    /** Proof belongs to this terminal message even if later replacement sockets also disconnect. */
    public boolean sessionLeaveWasProven(CoopMessages.Message message, long generation) {
        synchronized (lifecycleLock) {
            return pendingSessionLeaveReceipts.containsKey(new LeaveReceipt(
                    new LeaveMember(message.senderId(), message.sessionId() == null ? "" : message.sessionId()), generation));
        }
    }

    /** Transport-delivered leaves preserve the proof state of the socket when they were framed. */
    public boolean sessionLeaveWasUnproven(CoopMessages.Message message, long generation) {
        synchronized (lifecycleLock) {
            return unprovenSessionLeaveReceipts.containsKey(new LeaveReceipt(
                    new LeaveMember(message.senderId(), message.sessionId() == null ? "" : message.sessionId()), generation));
        }
    }

    /** Acknowledge the exact consumed message's provenance; another generation cannot clear it. */
    public void consumedSessionLeave(CoopMessages.Message message, long generation) {
        synchronized (lifecycleLock) {
            LeaveMember member = new LeaveMember(message.senderId(), message.sessionId() == null ? "" : message.sessionId());
            LeaveReceipt receipt = new LeaveReceipt(member, generation);
            Integer unproven = unprovenSessionLeaveReceipts.get(receipt);
            if (unproven != null) {
                if (unproven == 1) unprovenSessionLeaveReceipts.remove(receipt);
                else unprovenSessionLeaveReceipts.put(receipt, unproven - 1);
                return;
            }
            Integer count = pendingSessionLeaveReceipts.get(receipt);
            if (count == null) return;
            if (count == 1) pendingSessionLeaveReceipts.remove(receipt);
            else pendingSessionLeaveReceipts.put(receipt, count - 1);
            int total = pendingSessionLeaveMembers.get(member);
            if (total == 1) pendingSessionLeaveMembers.remove(member);
            else pendingSessionLeaveMembers.put(member, total - 1);
        }
    }

    /** Per-receipt connection proof; null is reserved for the original two-argument API. */
    public record Inbound(CoopMessages.Message message, long connectionGeneration, Boolean connectionProvenAtRead) {
        public Inbound(CoopMessages.Message message, long connectionGeneration) {
            this(message, connectionGeneration, null);
        }
        // Proof metadata follows this receipt but does not change its existing message identity.
        @Override public final boolean equals(Object value) {
            return value instanceof Inbound other && connectionGeneration == other.connectionGeneration
                    && java.util.Objects.equals(message, other.message);
        }
        @Override public final int hashCode() {
            return 31 * java.util.Objects.hashCode(message) + Long.hashCode(connectionGeneration);
        }
        @Override public final String toString() {
            return "Inbound[message=" + message + ", connectionGeneration=" + connectionGeneration + "]";
        }
    }

    /** A previously authenticated host-side peer link was closed by the transport. */
    public record PeerDisconnectEvent(String playerId, long attachGeneration, long disconnectedAtMillis) {
        public PeerDisconnectEvent {
            playerId = playerId == null ? "" : playerId.trim();
        }
    }

    /**
     * Drains bounded, per-peer drop edges. This is distinct from {@link #isConnected()}, which is an
     * aggregate compatibility API and cannot detect one peer leaving while another stays connected.
     */
    public List<PeerDisconnectEvent> drainPeerDisconnectEvents() {
        synchronized (lifecycleLock) {
            List<PeerDisconnectEvent> drained = new ArrayList<>();
            PeerDisconnectEvent event;
            while (drained.size() < MAX_PENDING_PEER_DISCONNECT_EVENTS
                    && (event = peerDisconnectEvents.poll()) != null) {
                drained.add(event);
            }
            return java.util.Collections.unmodifiableList(drained);
        }
    }

    /** A queued drop for an older attachment must not disconnect its authenticated replacement. */
    boolean hasLaterProvenAttachment(PeerDisconnectEvent event) {
        synchronized (lifecycleLock) {
            var latest = latestProvenAttachmentLocked(event.playerId());
            return latest != null && latest.attachGeneration() > event.attachGeneration();
        }
    }

    private CoopPeerLink latestProvenAttachmentLocked(String playerId) {
        CoopPeerLink latest = null;
        for (var peer : peers) {
            if (playerId.equals(peer.senderId()) && peer.channelLive() && peer.proven()
                    && !peer.peerAnnouncedLeave()
                    && (latest == null || peer.attachGeneration() > latest.attachGeneration())) latest = peer;
        }
        return latest;
    }

    /**
     * {@link #pollInbound()} with the provenance stamp attached. The primitive of the two: the bare
     * form delegates here, so a subclass that fakes the transport overrides <em>this</em> one.
     */
    public Inbound pollInboundEntry() {
        synchronized (lifecycleLock) {
            Inbound queued = inbound.poll();
            if (queued != null) {
                return queued;
            }
            pollNetworkLocked();
            return inbound.poll();
        }
    }

    /** Extract only connection-resume controls, without walking or discarding campaign traffic.
     * The caller charges each returned entry against its existing frame dispatch budget. */
    public Inbound pollReconnectControlInboundEntry() {
        synchronized (lifecycleLock) {
            // Extraction must not attach/replace sockets after the pump's drop-edge check.
            // Existing flush/poll calls advance IO with their unchanged shared frame budgets.
            return inbound.pollControl(slot -> slot < peers.size() && !peers.get(slot).peerAnnouncedLeave());
        }
    }

    // Keep one copy of every frame. Extraction uses the existing FIFO's per-peer buckets.
    // No socket attach, no extra IO and no campaign transaction processing on the combat thread.
    Inbound pollCombatEntry() {
        synchronized(lifecycleLock){
            int n=peers.size();
            return inbound.pollControl(slot -> slot>=n && slot<2*n);
        }
    }
    Inbound pollTerminalVerdict() {
        synchronized(lifecycleLock){
            return inbound.pollControl(slot -> slot>=2*peers.size());
        }
    }
    void returnCombatFront(Inbound entry){
        synchronized(lifecycleLock){
            for(var peer:peers)if(peer.attachGeneration()==entry.connectionGeneration()){
                int offset=CoopReconnectInbox.isControl(entry.message().type())?0:peers.size();
                inbound.addFirst(peer.slot()+offset,entry,true);
                return;
            }
            inbound.addFirst(0,entry,false); // stale lease, never priority dispatch
        }
    }
    void returnCampaignFront(Inbound entry){
        synchronized(lifecycleLock){
            int lane=CoopMessageRoutingPolicy.isTerminalRejectType(entry.message().type())?2*peers.size():-1;
            inbound.addFirst(Math.max(0,lane),entry,lane>=0);
        }
    }
    private void rotateInbox(int slot,long generation) {
        inbound.connection(slot,generation);
        inbound.connection(slot+peers.size(),generation);
        // Terminal verdicts already read from the old socket must survive until the drop-edge check.
    }

    /** True only for the exact live socket which framed this control, including its bound sender. */
    public boolean isCurrentInboundConnection(long generation, String sender) {
        synchronized (lifecycleLock) {
            if (sender == null || sender.isEmpty()) return false;
            for (CoopPeerLink peer : peers) {
                if (peer.channelLive() && !peer.peerAnnouncedLeave() && peer.attachGeneration() == generation
                        && sender.equals(peer.senderId())) return true;
            }
            return false;
        }
    }

    private void startNetworkDiagnostics() {
        if (!coop.util.CoopPerformanceDiagnostics.enabled()) { networkDiagnostics = null; return; }
        networkDiagnostics = new coop.util.CoopNetworkDiagnostics(role.name(), peers.size());
        coop.util.CoopPerformanceDiagnostics.network(networkDiagnostics);
    }
    private void diagnosticQueue(CoopPeerLink peer) {
        if (networkDiagnostics == null) return;
        networkDiagnostics.queue(peer.slot(), peer.attachGeneration(), peer.channelLive(), peer.proven(),
                inbound.size(), inbound.controlSize(peer.slot()), peer.outboundDepth(), peer.queuedEstimatedBytes());
    }
    private void diagnosticEvent(CoopPeerLink peer, coop.util.CoopNetworkDiagnostics.Event event, Throwable error) {
        if (networkDiagnostics == null) return;
        diagnosticQueue(peer);
        networkDiagnostics.event(peer.slot(), peer.attachGeneration(), event,
                coop.util.CoopNetworkDiagnostics.failure(error));
    }
    void diagnosticReconnect(String sender, coop.util.CoopNetworkDiagnostics.Event event) {
        synchronized (lifecycleLock) {
            CoopPeerLink peer = role == CoopConnectionRole.GUEST ? peers.get(0) : peerBySenderIdLocked(sender);
            if (peer != null) diagnosticEvent(peer, event, null);
        }
    }
    void diagnosticDeferred(long count) {
        synchronized (lifecycleLock) {
            if (networkDiagnostics != null) networkDiagnostics.deferred(count);
        }
    }

    /** Queues a best-effort UDP datagram for every peer (high-frequency state). */
    public void sendDatagram(String payload) {
        if (payload == null) {
            return;
        }
        synchronized (lifecycleLock) {
            for (CoopPeerLink peer : peers) {
                if (broadcastRecipientLocked(peer)) {
                    peer.enqueueDatagram(payload);
                }
            }
        }
    }

    /** Unicast form of {@link #sendDatagram}; an unknown sender id broadcasts, as for {@link #sendTo}. */
    public void sendDatagramTo(String senderId, String payload) {
        if (payload == null) {
            return;
        }
        synchronized (lifecycleLock) {
            CoopPeerLink target = peerBySenderIdLocked(senderId);
            if (target != null) {
                target.enqueueDatagram(payload);
                return;
            }
        }
        sendDatagram(payload);
    }

    /**
     * Queues a datagram to one named live peer without the broadcast fallback in
     * {@link #sendDatagramTo(String, String)}. A relay caller must never turn a stale peer id into a
     * broadcast to every other client.
     */
    public boolean sendDatagramToPeerIfConnected(String recipientPlayerId, String payload) {
        if (recipientPlayerId == null || recipientPlayerId.isEmpty() || payload == null) {
            return false;
        }
        synchronized (lifecycleLock) {
            CoopPeerLink target = peerBySenderIdLocked(recipientPlayerId);
            if (target == null || !target.channelLive()) {
                return false;
            }
            target.enqueueDatagram(payload);
            return true;
        }
    }

    /** Returns the next received UDP datagram payload, or null. Drains first, polls dry — see
     * {@link #pollInbound()} for why that preserves what a frame ingests. */
    public long inboundDatagramOverflows(){return inboundDatagrams.overflows();}
    public long inboundDatagramOldestMillis(){return inboundDatagrams.oldestMillis();}
    public String pollDatagram() {
        synchronized (lifecycleLock) {
            String queued = inboundDatagrams.poll();
            if (queued != null) {
                return queued;
            }
            pollNetworkLocked();
            return inboundDatagrams.poll();
        }
    }

    /**
     * Closes every active TCP channel on purpose, keeping the role, the listening socket and (on the
     * guest) the retry configuration. Phase 20.2's link-death verdict calls this so the ordinary
     * disconnect edge fires <em>now</em> instead of whenever the OS finishes retransmitting into a
     * black hole — the guest's 500 ms retry then starts immediately, and the host opens its grace
     * window while the world is still worth resuming.
     *
     * <p>Deliberately routed through the same close path a peer-initiated drop takes, so nothing
     * downstream can tell the two apart and no second teardown shape has to be maintained.
     *
     * @param reason logged; the verdict's numbers, so a log reader can tell a deliberate drop from a
     *               socket the peer closed
     * @return true when at least one channel was actually closed
     */
    public boolean dropActiveConnection(String reason) {
        synchronized (lifecycleLock) {
            boolean dropped = false;
            for (CoopPeerLink peer : peers) {
                if (!peer.occupied()) {
                    continue;
                }
                CoopLog.info(CoopNetService.class, "Coop TCP dropping the active connection as " + role
                        + ": " + (reason == null || reason.isEmpty() ? "no reason given" : reason));
                diagnosticEvent(peer, coop.util.CoopNetworkDiagnostics.Event.EXPLICIT_DROP, null);
                closeLinkLocked(peer);
                dropped = true;
            }
            return dropped;
        }
    }

    @Override
    public boolean hasPeerTcpActivitySince(String playerId, long cutoffMillis) {
        if (playerId == null || playerId.isEmpty()) return false;
        synchronized (lifecycleLock) {
            var peer = peerBySenderIdLocked(playerId);
            return peer != null && peer.channelLive() && peer.proven()
                    && peer.lastInboundFrameAtMillis() >= cutoffMillis;
        }
    }

    record PeerActivity(String playerId, long generation, long lastTcp, long lastUdp) {}

    List<PeerActivity> provenPeerActivity() {
        synchronized (lifecycleLock) {
            List<PeerActivity> activity = new ArrayList<>();
            for (CoopPeerLink peer : peers) {
                if (peer.channelLive() && peer.proven() && peer.senderId() != null) {
                    activity.add(new PeerActivity(peer.senderId(), peer.attachGeneration(),
                            peer.lastInboundFrameAtMillis(), Math.max(peer.attachedAtMillis(), peer.lastInboundDatagramAtMillis())));
                }
            }
            return activity;
        }
    }

    /** Keep the detached peer's reliable queue and let the ordinary per-player grace edge run. */
    boolean dropSilentPeer(PeerActivity observed, String reason) {
        synchronized (lifecycleLock) {
            var peer = peerByConnectionLocked(observed.generation(), observed.playerId());
            if (peer == null || !peer.channelLive() || !peer.proven()
                    || peer.lastInboundFrameAtMillis() != observed.lastTcp()) return false;
            CoopLog.info(CoopNetService.class, "Coop TCP dropping silent guest " + observed.playerId() + ": " + reason);
            diagnosticEvent(peer, coop.util.CoopNetworkDiagnostics.Event.EXPLICIT_DROP, null);
            closeLinkLocked(peer);
            return true;
        }
    }

    /**
     * Permanently removes one named peer connection after that player leaves the session.
     *
     * <p>Unlike {@link #dropActiveConnection(String)}, this method is strictly unicast and never
     * falls back to closing every connection. It also forgets the peer slot after closing it: a clean
     * {@code SESSION_LEAVE} is terminal for that membership, so its queued events, identity binding,
     * UDP path validation and reliable-delivery history must not be replayed to a different player
     * who later occupies the slot. Transient disconnects must continue using {@code closeLinkLocked}
     * through the ordinary supervision path so reconnect can retain the slot.
     *
     * @param playerId authenticated sender ID for the peer being removed
     * @param reason human-readable reason included in the log
     * @return true when the named peer had an active socket and was removed
     */
    public boolean removePeerConnection(String playerId, String reason) {
        if (playerId == null || playerId.trim().isEmpty()) {
            return false;
        }
        synchronized (lifecycleLock) {
            CoopPeerLink target = peerBySenderIdLocked(playerId.trim());
            var mail = resumeMail.remove(playerId.trim());
            if (mail != null) {
                mail.discardOutbound("peer-left");
                mail.drainUnacked("peer-left");
            }
            if (target == null) return mail != null;
            return removePeerConnectionLocked(target, reason);
        }
    }

    /** Rejects only this proof attempt; a stale generation cannot remove its replacement. */
    public boolean removePeerConnection(long generation, String playerId, String reason) {
        synchronized (lifecycleLock) {
            CoopPeerLink target = peerByConnectionLocked(generation, playerId);
            return target != null && removePeerConnectionLocked(target, reason);
        }
    }

    private boolean removePeerConnectionLocked(CoopPeerLink target, String reason) {
        String playerId = target.senderId();
        String detail = reason == null || reason.trim().isEmpty() ? "peer left" : reason.trim();
        CoopLog.info(CoopNetService.class, "Coop TCP removing peer " + playerId
                + " on slot " + target.slot() + ": " + detail);
        // The socket may already have reached EOF after its final SESSION_LEAVE frame was read.
        // In that case the transport slot is detached but still remembers senderId, and it still
        // has to be forgotten here. Avoid closeLinkLocked: that path deliberately preserves a
        // reconnect candidate's address, while a terminal leave is not entitled to reconnect grace.
        java.nio.channels.SocketChannel channel = target.channel();
        if (channel != null) {
            diagnosticEvent(target, coop.util.CoopNetworkDiagnostics.Event.PEER_LEFT, null);
            rotateInbox(target.slot(), 0L);
            target.detach();
            closeChannel(channel);
        }
        int queued = target.discardOutbound("peer-left");
        java.util.List<CoopMessages.Message> unacked = target.drainUnacked("peer-left");
        detachedOwners.remove(target);
        target.reset();
        refreshConnectedLocked();
        int unackedCount = unacked.size();
        if (queued > 0 || unackedCount > 0) {
            CoopLog.warn(CoopNetService.class, "Coop discarded " + queued + " queued and "
                    + unackedCount + " unacknowledged message(s) for departed peer " + playerId);
        }
        return true;
    }

    /**
     * The host rejected this guest's lobby round (F4). Backs the retry loop off to
     * {@link #REJECTED_RETRY_DELAY_MILLIS} for the next attempt.
     *
     * <p>Called from the reject handler, which can run either side of the close the host sends right
     * behind the reject — so this sets both the delay {@link #closeLinkLocked} will use and the
     * deadline itself, and the two orderings converge on the same 5 s. The delay drops back to 500 ms
     * as soon as a new connection attaches, so a later plain drop is not slowed by an older reject.
     */
    public void noteLobbyRejected() {
        synchronized (lifecycleLock) {
            if (role != CoopConnectionRole.GUEST) {
                return;
            }
            connectRetryDelayMillis = REJECTED_RETRY_DELAY_MILLIS;
            nextConnectAttemptAtMillis = System.currentTimeMillis() + REJECTED_RETRY_DELAY_MILLIS;
        }
    }

    /**
     * Ends the guest connect loop for good (F4): no further connection attempts, and any socket still
     * open is closed so the caller's disconnect edge runs normally.
     *
     * <p>For the failure that cannot be retried — a wrong {@code -Dcoop.password}, which is fixed by
     * relaunching, not by waiting. Before this, the guest reconnected every ~550 ms forever, each
     * connection dropped unanswered once the host's proof throttle engaged, with nothing on screen to
     * say why.
     *
     * <p>Deliberately not {@link #shutdown()}: the role survives, so the HUD keeps saying GUEST and
     * can explain itself. Only {@link #connect(String, int)} (via {@code shutdownLocked}) re-arms it.
     *
     * @param reason logged once
     */
    public void stopReconnecting(String reason) {
        synchronized (lifecycleLock) {
            if (role != CoopConnectionRole.GUEST || guestConnectStopped) {
                return;
            }
            guestConnectStopped = true;
            closeChannel(pendingConnectChannel);
            pendingConnectChannel = null;
            for (CoopPeerLink peer : peers) {
                if (peer.occupied()) {
                    closeLinkLocked(peer);
                }
            }
            CoopLog.warn(CoopNetService.class, "Coop TCP guest stopped reconnecting: "
                    + (reason == null || reason.isEmpty() ? "no reason given" : reason));
        }
    }

    /** Test seam: when the guest connect loop may next attempt, on the {@code currentTimeMillis} scale. */
    long nextConnectAttemptAtMillisForTest() {
        synchronized (lifecycleLock) {
            return nextConnectAttemptAtMillis;
        }
    }

    /** Whether {@link #stopReconnecting(String)} has ended this guest's connect loop. */
    public boolean reconnectStopped() {
        synchronized (lifecycleLock) {
            return guestConnectStopped;
        }
    }

    public void shutdown() {
        synchronized (lifecycleLock) {
            shutdownLocked();
        }
    }

    // ---- Debug net fault (bridge verb "netfault") ------------------------------------------------

    /**
     * What the bridge reports about the fault. {@code mode} is {@code ""} when there is no fault at
     * all, so a caller reading the status block never has to distinguish null from absent.
     *
     * <p>{@code active} and {@code armed} are exclusive and never both true. {@code active} means
     * traffic is being thrown away <em>right now</em>; {@code armed} means a fault exists with a
     * delay still to run and nothing has been dropped yet. A caller asking "is there a fault at all"
     * wants {@code active || armed} — the two are kept apart deliberately, because a script that
     * polled {@code active} to decide whether the link should be silent must not be told yes by a
     * fault that has not started.
     *
     * @param seconds         the outage duration as requested, which is what the feed and HUD lines
     *                        name; {@code remainingSeconds} counts it down once the fault is running
     * @param startsInSeconds whole seconds until an armed fault begins, rounded up; zero once it has
     */
    public record NetFaultStatus(boolean active, String mode, long remainingSeconds, long endsAtMillis,
                                 long discardedBytes, long droppedDatagrams, boolean armed,
                                 long startsInSeconds, int seconds) {
        public static final NetFaultStatus INACTIVE =
                new NetFaultStatus(false, "", 0L, 0L, 0L, 0L, false, 0L, 0);

        /** True when a fault exists in either state; the one question most callers actually have. */
        public boolean present() {
            return active || armed;
        }
    }

    /** The outcome of {@code netfault mode:"clear"}: whether it ended anything, and what. */
    public record NetFaultClear(boolean cleared, boolean wasArmed) {
        public static final NetFaultClear NOTHING = new NetFaultClear(false, false);
    }

    /**
     * Starts (or replaces) a deliberate inbound outage on this instance, immediately. See
     * {@link CoopNetFault} for what each mode does and why outbound is deliberately left alone.
     */
    public NetFaultStatus applyNetFault(CoopNetFault.Mode mode, int seconds, int lossPercent) {
        return applyNetFault(mode, seconds, lossPercent, 0);
    }

    /**
     * Starts (or replaces) a deliberate inbound outage on this instance.
     *
     * @param mode         {@link CoopNetFault.Mode#DISCARD} or {@link CoopNetFault.Mode#LOSS}
     * @param seconds      1..{@link CoopNetFault#MAX_SECONDS}
     * @param lossPercent  1..100, ignored for discard
     * @param delaySeconds 0..{@link CoopNetFault#MAX_DELAY_SECONDS}; above zero the fault is armed
     *                     rather than started, and the tester gets a countdown before it bites
     */
    public NetFaultStatus applyNetFault(CoopNetFault.Mode mode, int seconds, int lossPercent,
                                        int delaySeconds) {
        if (mode == null) {
            throw new IllegalArgumentException("netfault needs a mode");
        }
        synchronized (lifecycleLock) {
            long now = clockMillis.getAsLong();
            CoopNetFault fault = mode == CoopNetFault.Mode.DISCARD
                    ? CoopNetFault.discard(now, seconds, delaySeconds)
                    : CoopNetFault.loss(now, seconds, lossPercent, delaySeconds);
            // Built before the replacement is logged, so a refused duration leaves the running fault
            // exactly as it was rather than ending it and then throwing.
            CoopNetFault replaced = netFault;
            netFault = fault;
            // An armed fault latches its own started line for the flip; one started here would be a
            // lie for the length of the delay.
            String opening = fault.armedAt(now)
                    ? "Coop netfault " + fault.describeArmed(now)
                    : "Coop netfault " + fault.describe() + " started";
            if (!fault.armedAt(now)) {
                fault.announceStart(now);
            }
            if (replaced == null) {
                CoopLog.info(CoopNetService.class, opening);
            } else {
                CoopLog.info(CoopNetService.class, opening + ", replacing the "
                        + (replaced.armedAt(now) ? "armed " : "active ") + replaced.mode().wireName()
                        + " fault (" + replaced.describeCounters() + ")");
            }
            return statusOfLocked(fault, now);
        }
    }

    /**
     * Ends whatever fault is scheduled or running.
     *
     * @return {@code cleared} false when there was nothing to clear; {@code wasArmed} true when the
     *         fault was cancelled before it ever touched a byte
     */
    public NetFaultClear clearNetFault() {
        synchronized (lifecycleLock) {
            CoopNetFault fault = netFault;
            if (fault == null) {
                return NetFaultClear.NOTHING;
            }
            long now = clockMillis.getAsLong();
            boolean wasArmed = fault.armedAt(now);
            netFault = null;
            if (wasArmed) {
                CoopLog.info(CoopNetService.class, "Coop netfault cancelled while armed ("
                        + fault.mode().wireName() + ", " + fault.startsInSeconds(now)
                        + " s before it would have started)");
            } else {
                CoopLog.info(CoopNetService.class,
                        "Coop netfault ended (" + fault.describeCounters() + ")");
            }
            return new NetFaultClear(true, wasArmed);
        }
    }

    /**
     * The status block the {@code status} verb carries, so a fault someone forgot about can never be
     * mistaken for a real defect. Steps the fault's lifecycle on the way past, which is also what
     * makes the counters final rather than still moving.
     */
    public NetFaultStatus netFaultStatus() {
        synchronized (lifecycleLock) {
            long now = clockMillis.getAsLong();
            expireNetFaultLocked(now);
            CoopNetFault fault = netFault;
            return fault == null ? NetFaultStatus.INACTIVE : statusOfLocked(fault, now);
        }
    }

    private NetFaultStatus statusOfLocked(CoopNetFault fault, long now) {
        boolean armed = fault.armedAt(now);
        return new NetFaultStatus(!armed, fault.mode().wireName(), fault.remainingSeconds(now),
                fault.endsAtMillis(), fault.discardedBytes(), fault.droppedDatagrams(), armed,
                fault.startsInSeconds(now), fault.seconds());
    }

    /**
     * Steps a fault through its two edges: armed &rarr; active (logged once, latched by the fault
     * itself) and active &rarr; gone. Called from the head of every poll rather than only from the
     * status verb, so the outage really does start and heal by itself with nobody watching — that is
     * the whole reason it has a schedule instead of an on/off switch.
     */
    private void expireNetFaultLocked(long now) {
        CoopNetFault fault = netFault;
        if (fault == null) {
            return;
        }
        if (fault.announceStart(now)) {
            CoopLog.info(CoopNetService.class, "Coop netfault " + fault.describe() + " started");
        }
        if (fault.expiredAt(now)) {
            netFault = null;
            CoopLog.info(CoopNetService.class, "Coop netfault ended (" + fault.describeCounters() + ")");
        }
    }

    private void pollNetworkLocked() {
        // Deliberately no budget reset here: the frame and byte budgets are per campaign frame and
        // are reset by beginFrame(). Resetting per poll made them per drain batch, which is not a
        // bound at all - see beginFrame().
        expireNetFaultLocked(clockMillis.getAsLong());
        try {
            acceptHostConnectionLocked();
            if(worldSetupSockets!=null)worldSetupSockets.poll();
            progressGuestConnectionLocked();
        } catch (Exception ex) {
            CoopLog.warn(CoopNetService.class, "Coop TCP polling failed", ex);
            closeChannel(pendingConnectChannel);
            pendingConnectChannel = null;
        }
        for (int offset=0; offset<peers.size(); offset++) {
            CoopPeerLink peer=peers.get(readSchedule.slot(offset,peers.size()));
            readAvailableLocked(peer);
            enforceHandshakeDeadlineLocked(peer);
        }
        readDatagramsLocked();
        refreshConnectedLocked();
    }

    /**
     * Drops a host-side connection that has held the slot past {@link #HANDSHAKE_DEADLINE_MILLIS}
     * without proving itself (red-team A1). Measured from attach so the peer cannot push the deadline
     * back by sending.
     *
     * <p>The exemption is {@link CoopPeerLink#proven()}, per connection, not the service-wide
     * {@code expectedSessionToken}. The token stays set for the whole reconnect grace window, so
     * while one was open <em>any</em> socket that grabbed the slot was exempt from this deadline and
     * could hold the host's only lobby slot indefinitely without ever speaking — against a host whose
     * partner was, by definition, trying to reconnect into that slot.
     */
    private void enforceHandshakeDeadlineLocked(CoopPeerLink peer) {
        if (role != CoopConnectionRole.HOST || !peer.occupied() || peer.proven()) {
            return;
        }
        long now = clockMillis.getAsLong();
        if (now - peer.attachedAtMillis() < HANDSHAKE_DEADLINE_MILLIS) {
            return;
        }
        handshakeDeadlineDrops++;
        diagnosticEvent(peer, coop.util.CoopNetworkDiagnostics.Event.HANDSHAKE_DEADLINE, null);
        CoopLog.warn(CoopNetService.class, "Coop TCP dropping peer slot " + peer.slot()
                + ": it has held the slot for " + (now - peer.attachedAtMillis())
                + " ms without a session (deadline " + HANDSHAKE_DEADLINE_MILLIS + " ms)");
        closeLinkLocked(peer);
    }

    /** Recomputes the {@link #isConnected()} cache from the peer table. Cheap: one pass, two reads. */
    private void refreshConnectedLocked() {
        boolean any = false;
        for (CoopPeerLink peer : peers) {
            if (peer.channelLive()) {
                any = true;
                break;
            }
        }
        connected = any;
    }

    private void openUdpLocked(InetSocketAddress bindAddress, SocketAddress remoteAddress) {
        DatagramChannel channel=null;
        try {
            channel = DatagramChannel.open();
            channel.configureBlocking(false);
            channel.socket().setReuseAddress(true);
            // Deliberately not connect()ed: a connected DatagramChannel would make every ICMP
            // port-unreachable a hard error on the next operation, which is the failure mode
            // the ICMP-tolerance rule exists to avoid.
            channel.bind(bindAddress);
            udpChannel = channel;
            long now = clockMillis.getAsLong();
            for (CoopPeerLink peer : peers) {
                peer.setValidatedUdpAddress(role == CoopConnectionRole.GUEST && peer.slot() != 0
                        ? null : remoteAddress);
                peer.noteDatagramSent(now);
            }
            CoopLog.info(CoopNetService.class, "Coop UDP datagram channel bound to " + bindAddress);
        } catch (Exception ex) {
            closeChannel(channel);
            udpChannel = null;
            for (CoopPeerLink peer : peers) {
                peer.setValidatedUdpAddress(null);
            }
            CoopLog.warn(CoopNetService.class, "Coop UDP datagram channel unavailable; "
                    + "campaign state stream disabled (TCP control unaffected)", ex);
        }
    }

    private void readDatagramsLocked() {
        DatagramChannel channel = udpChannel;
        if (channel == null) {
            return;
        }
        CoopNetFault fault = netFault;
        long faultNow = fault == null ? 0L : clockMillis.getAsLong();
        int received = 0;
        while (received < MAX_DATAGRAMS_PER_POLL) {
            SocketAddress source;
            try {
                datagramBuffer.clear();
                source = channel.receive(datagramBuffer);
            } catch (Exception ex) {
                if (isTransientLinkException(ex)) {
                    // ICMP port-unreachable and friends. The channel is fine; the peer (or a router on
                    // the way) is momentarily not. Stop draining this poll and try again next frame.
                    noteTransientLinkEventLocked("receive", ex);
                } else {
                    CoopLog.warn(CoopNetService.class, "Coop UDP receive failed", ex);
                }
                return;
            }
            if (source == null) {
                return;
            }
            received++;
            // Before anything is read out of the buffer or learned from the source: a dropped
            // datagram must leave no trace in the peer's clocks, counters or address tables. The
            // receive loop stays bounded by the same MAX_DATAGRAMS_PER_POLL as always.
            if (fault != null && fault.shouldDropDatagram(faultNow, faultRandom)) {
                fault.noteDroppedDatagram();
                continue;
            }
            if (datagramBuffer.position() > MAX_INBOUND_DATAGRAM_BYTES) {
                // Red-team A5/A15: replaces a truncated-buffer check that could never fire (no UDP
                // payload reaches 64 KB). Everything this transport composes is under 1200 bytes, so
                // anything past the cap is work a sender chose the size of.
                droppedOversizedInbound++;
                if (!oversizedInboundWarned) {
                    oversizedInboundWarned = true;
                    CoopLog.warn(CoopNetService.class, "Coop UDP dropping oversized datagram from "
                            + source + " (" + datagramBuffer.position() + " bytes, cap "
                            + MAX_INBOUND_DATAGRAM_BYTES + "); further ones are counted, not logged");
                }
                continue;
            }
            datagramBuffer.flip();
            byte[] bytes = new byte[datagramBuffer.remaining()];
            datagramBuffer.get(bytes);
            acceptDatagramLocked(source, new String(bytes, StandardCharsets.UTF_8));
        }
    }

    /**
     * Runs the three-stage inbound filter (see the class Javadoc) and either queues the payload or
     * counts the rejection. Nothing learned from a packet — not the return address, not a candidate —
     * happens before all three stages pass.
     */
    private void acceptDatagramLocked(SocketAddress source, String payload) {
        // Parse the bounded envelope prefix before choosing a peer. On the Internet, several guests
        // can share one public NAT address, so source-IP-only lookup is ambiguous; the sender token
        // binds this datagram to the player identity learned over that peer's TCP connection. The
        // selected link still has to accept the source address, and the session-token check below is
        // still mandatory. Unknown/ambiguous sender tokens fail closed instead of being assigned to
        // whichever peer happens to be first in the table.
        CoopMessages.DatagramHeader header;
        try {
            header = CoopMessages.parseDatagramHeader(payload);
        } catch (RuntimeException ex) {
            droppedMalformed++;
            if (!malformedDatagramWarned) {
                malformedDatagramWarned = true;
                CoopLog.warn(CoopNetService.class,
                        "Coop UDP dropping datagram with an unreadable envelope from " + source, ex);
            }
            return;
        }

        CoopPeerLink peer = peerForSourceLocked(source, header.senderId());
        if (peer == null) {
            droppedForeignSource++;
            CoopPeerLink first = peers.get(0);
            if (first.shouldWarnForeignSource()) {
                CoopLog.warn(CoopNetService.class, "Coop UDP ignoring datagram from "
                        + source + " (no unique TCP peer matches sender token "
                        + header.senderId() + " and source address)");
            }
            return;
        }

        if (expectedSessionToken == null) {
            droppedNoToken++;
            if (!noTokenWarned) {
                noTokenWarned = true;
                CoopLog.warn(CoopNetService.class, "Coop UDP dropping datagram from " + source
                        + " before a session token exists (type " + header.type() + ")");
            }
            return;
        }
        if (!expectedSessionToken.equals(header.token())) {
            droppedTokenMismatch++;
            if (!tokenMismatchWarned) {
                tokenMismatchWarned = true;
                CoopLog.warn(CoopNetService.class, "Coop UDP dropping datagram from " + source
                        + " with a foreign session token (type " + header.type() + ")");
            }
            return;
        }
        // Red-team A5/A7: stamp sanity before anything is learned from the packet. The full parse
        // enforces the same bounds on every section; these two are the cheap first-section checks the
        // envelope prefix already paid for, and they are what keeps a single crafted stamp from
        // reaching the receiver's per-stream tables at all.
        if (header.chunk() < 0 || header.chunk() >= CoopMessages.MAX_DATAGRAM_CHUNKS) {
            droppedBadChunk++;
            return;
        }
        if (header.epoch() < 0L) {
            droppedBadEpoch++;
            return;
        }

        peer.noteInboundDatagram(clockMillis.getAsLong());
        switch (header.type()) {
            case UDP_PROBE -> keepalivesReceived++;
            case PATH_PROBE -> handlePathProbeLocked(peer, source, payload);
            // Transport-level types are handled here and never reach the pump; everything else is
            // gameplay state and goes to the drain exactly as before.
            default -> inboundDatagrams.add(payload);
        }
        noteValidatedSourceLocked(peer, source);
    }

    /**
     * Resolves a UDP datagram to the TCP-associated peer named by its wire sender token.
     *
     * <p>The previous source-only lookup was safe only while the peer table had one slot. With
     * multiple guests behind the same router, all their UDP packets have the same public IP; walking
     * the table then assigned every packet to the first peer with that IP. The token is the short
     * form of the player ID already learned from that slot's TCP messages, so it gives us an
     * unambiguous peer key while {@link CoopPeerLink#acceptsSource(SocketAddress)} still enforces the
     * address pin. A missing, unknown, or colliding token is deliberately dropped when more than one
     * peer slot exists: datagrams are state snapshots and losing one is safer than mutating the wrong
     * player's mirror. The single-slot compatibility path retains the established v1 behavior, since
     * older transport-level tests and pre-lobby traffic have no TCP-learned sender identity to match.
     */
    private CoopPeerLink peerForSourceLocked(SocketAddress source, String senderToken) {
        if (peers.size() == 1) {
            // Preserve the legacy one-peer compatibility path, where pre-lobby traffic may not yet
            // carry a TCP-learned sender token. Once multiple guest slots are provisioned, never use
            // this fallback: peers behind one NAT address would be ambiguous and could cross-apply
            // one guest's state to another.
            CoopPeerLink only = peers.get(0);
            return only.acceptsSource(source) ? only : null;
        }
        if (senderToken == null || senderToken.isEmpty()) {
            return null;
        }
        CoopPeerLink match = null;
        for (CoopPeerLink peer : peers) {
            String playerId = peer.senderId();
            if (playerId == null || playerId.isEmpty()
                    || !CoopMessages.wireToken(playerId).equals(senderToken)) {
                continue;
            }
            // A truncated-token collision must not silently choose one player.
            if (match != null) {
                return null;
            }
            match = peer;
        }
        return match != null && match.acceptsSource(source) ? match : null;
    }

    /** Narrow test seam for the multi-peer/NAT demultiplexer. */
    CoopPeerLink peerForDatagramForTest(SocketAddress source, String senderToken) {
        synchronized (lifecycleLock) {
            return peerForSourceLocked(source, senderToken);
        }
    }

    /**
     * Address bookkeeping for a token-valid datagram (host only). A source that is already the send
     * target needs nothing; anything else is unproven and becomes the challenge candidate, which is
     * what stops a replayed-token packet from a hostile source redirecting the stream.
     */
    private void noteValidatedSourceLocked(CoopPeerLink peer, SocketAddress source) {
        if (role != CoopConnectionRole.HOST || source == null) {
            return;
        }
        if (source.equals(peer.validatedUdpAddress()) || source.equals(peer.candidateUdpAddress())) {
            return;
        }
        peer.beginCandidate(source, newNonceLocked(), clockMillis.getAsLong());
    }

    /** Sends (or resends) the outstanding challenge, and forgets a candidate that never answers. */
    private void maybeChallengeCandidateLocked(CoopPeerLink peer) {
        if (peer.candidateUdpAddress() == null || udpChannel == null || expectedSessionToken == null) {
            return;
        }
        long now = clockMillis.getAsLong();
        if (now - peer.candidateFirstSeenAtMillis() >= PATH_CANDIDATE_TIMEOUT_MILLIS) {
            if (peer.shouldLogCandidateTimeout()) {
                CoopLog.info(CoopNetService.class, "Coop UDP candidate " + peer.candidateUdpAddress()
                        + " never echoed its path challenge; keeping "
                        + (peer.validatedUdpAddress() == null ? "<no target>" : peer.validatedUdpAddress()));
            }
            peer.forgetCandidate();
            return;
        }
        if (peer.candidateLastProbeAtMillis() != 0L
                && now - peer.candidateLastProbeAtMillis() < PATH_PROBE_RESEND_MILLIS) {
            return;
        }
        peer.noteCandidateProbed(now);
        probesSent++;
        sendDatagramToLocked(peer, peer.candidateUdpAddress(), CoopMessages.datagram(expectedSessionToken,
                localDatagramSenderId, CoopMessages.Type.PATH_PROBE, 0L, 0L,
                PATH_CHALLENGE_PREFIX + peer.candidateNonce()));
    }

    /**
     * Answers a challenge, or completes one. The echo is only believed from the address that was
     * challenged: a nonce that comes back from somewhere else proves an on-path observer, not a peer.
     */
    private void handlePathProbeLocked(CoopPeerLink peer, SocketAddress source, String payload) {
        String body = lastSectionBodyOrEmpty(payload);
        if (body.startsWith(PATH_CHALLENGE_PREFIX)) {
            // Answer immediately over the normal outbound path (guest: to its configured host; host:
            // to its validated target, or dropped when it has none).
            peer.enqueueDatagram(CoopMessages.datagram(expectedSessionToken, localDatagramSenderId,
                    CoopMessages.Type.PATH_PROBE, 0L, 0L,
                    PATH_ECHO_PREFIX + body.substring(PATH_CHALLENGE_PREFIX.length())));
            return;
        }
        if (!body.startsWith(PATH_ECHO_PREFIX)) {
            return;
        }
        probeEchoesReceived++;
        if (!peer.completeCandidate(source, body.substring(PATH_ECHO_PREFIX.length()))) {
            return;
        }
        pathValidations++;
        // Rare by construction (session start, NAT rebind, reconnect), so this logs every time: when a
        // WAN session goes quiet, "which address are we streaming to" is the first question.
        CoopLog.info(CoopNetService.class, "Coop UDP return address validated " + peer.validatedUdpAddress());
    }

    /** Body of the last section, or "" — transport datagrams carry exactly one section. */
    private static String lastSectionBodyOrEmpty(String payload) {
        try {
            java.util.List<CoopMessages.DatagramSection> sections =
                    CoopMessages.parseDatagram(payload).sections();
            return sections.isEmpty() ? "" : sections.get(sections.size() - 1).body();
        } catch (RuntimeException ex) {
            return "";
        }
    }

    private String newNonceLocked() {
        StringBuilder nonce = new StringBuilder(PATH_NONCE_HEX_CHARS);
        byte[] bytes = new byte[PATH_NONCE_HEX_CHARS / 2];
        nonceSource.nextBytes(bytes);
        for (byte b : bytes) {
            nonce.append(Character.forDigit((b >>> 4) & 0x0f, 16));
            nonce.append(Character.forDigit(b & 0x0f, 16));
        }
        return nonce.toString();
    }

    /** Queues a keepalive when the outbound stream has gone quiet; see {@link #KEEPALIVE_IDLE_MILLIS}. */
    private void maybeQueueKeepaliveLocked(CoopPeerLink peer) {
        if (udpChannel == null || peer.validatedUdpAddress() == null || expectedSessionToken == null) {
            return;
        }
        long now = clockMillis.getAsLong();
        if (now - peer.lastDatagramSentAtMillis() < KEEPALIVE_IDLE_MILLIS) {
            return;
        }
        keepalivesSent++;
        peer.enqueueDatagram(CoopMessages.datagram(expectedSessionToken, localDatagramSenderId,
                CoopMessages.Type.UDP_PROBE, 0L, 0L, ""));
    }

    /**
     * True for the socket errors an ICMP rejection produces. The JDK documents
     * {@code PortUnreachableException} for <em>connected</em> datagram sockets only and does not
     * guarantee it even there; on Windows the same condition surfaces as a plain
     * {@code SocketException} (JDK-4676710). Both are link weather, never a reason to close a channel.
     */
    static boolean isTransientLinkException(Throwable ex) {
        return ex instanceof java.net.PortUnreachableException || ex instanceof java.net.SocketException;
    }

    private void noteTransientLinkEventLocked(String operation, Exception ex) {
        icmpTransients++;
        long now = clockMillis.getAsLong();
        if (lastIcmpWarnAtMillis == 0L || now - lastIcmpWarnAtMillis >= ICMP_WARN_INTERVAL_MILLIS) {
            lastIcmpWarnAtMillis = now;
            CoopLog.warn(CoopNetService.class, "Coop UDP transient link error on " + operation
                    + " (" + icmpTransients + " so far); channel kept open", ex);
        }
    }

    private static InetAddress peerAddressOf(SocketChannel channel) {
        try {
            SocketAddress remote = channel.getRemoteAddress();
            return remote instanceof InetSocketAddress inet ? inet.getAddress() : null;
        } catch (Exception ex) {
            CoopLog.warn(CoopNetService.class, "Coop could not read TCP peer address for UDP pinning", ex);
            return null;
        }
    }

    private void flushDatagramsLocked(CoopPeerLink peer) {
        DatagramChannel channel = udpChannel;
        if (channel == null) {
            peer.outboundDatagrams().clear();
            return;
        }
        SocketAddress remote = peer.validatedUdpAddress();
        if (remote == null) {
            // No validated peer address yet (host before the challenge-echo completes). Drop; the next
            // 10 Hz snapshot supersedes anything queued, so there is no value in buffering stale state.
            peer.outboundDatagrams().clear();
            return;
        }

        String payload;
        int burst=0;
        while (burst++<64 && (payload = peer.outboundDatagrams().poll()) != null) {
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_DATAGRAM_BYTES) {
                oversizedDatagrams++;
                CoopLog.warn(CoopNetService.class,
                        "Coop UDP dropping oversized datagram (" + bytes.length + " bytes)");
                continue;
            }
            // Dev wiretap (dormant unless -Dcoop.debug.wiretap=true / $coopWiretap): hooked here
            // rather than at sendDatagram so the size histogram measures datagrams that actually
            // reach the socket, at the exact byte length the wire sees. Disabled, this is one static
            // boolean read.
            CoopWiretap.noteSend(payload, bytes.length);
            sendDatagramBytesLocked(peer, remote, bytes);
        }
    }

    /** Sends one datagram to an explicit address — the challenge path, which cannot use the queue. */
    private void sendDatagramToLocked(CoopPeerLink peer, SocketAddress remote, String payload) {
        if (udpChannel == null || remote == null) {
            return;
        }
        byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
        CoopWiretap.noteSend(payload, bytes.length);
        sendDatagramBytesLocked(peer, remote, bytes);
    }

    private void sendDatagramBytesLocked(CoopPeerLink peer, SocketAddress remote, byte[] bytes) {
        DatagramChannel channel = udpChannel;
        if (channel == null) {
            return;
        }
        try {
            int diagnosticWritten=channel.send(ByteBuffer.wrap(bytes), remote);
            if(diagnosticWritten==0)peer.diagnosticUdpZero++;else peer.diagnosticUdpSent++;
            peer.noteDatagramSent(clockMillis.getAsLong());
        } catch (Exception ex) {
            peer.diagnosticUdpErrors++;
            if (isTransientLinkException(ex)) {
                noteTransientLinkEventLocked("send", ex);
                return;
            }
            if (peer.shouldWarnDatagramSendFailure()) {
                CoopLog.warn(CoopNetService.class, "Coop UDP send failed; dropping datagram", ex);
            }
        }
    }

    // ---- TCP accept / connect ----------------------------------------------------------------------

    private coop.newgame.CoopWorldSetupExchange worldSetupExchange;
    private CoopWorldSetupSockets worldSetupSockets;
    public void setWorldSetupExchange(coop.newgame.CoopWorldSetupExchange exchange) {
        synchronized(lifecycleLock){
            if(worldSetupSockets!=null)worldSetupSockets.close();worldSetupSockets=null;
            worldSetupExchange=exchange;
        }
    }
    private void acceptPreparedGameConnection(SocketChannel channel,byte[] prefix) {
        try{
            handleAcceptedConnectionLocked(channel);
            for(var peer:peers)if(peer.channel()==channel){
                var buffer=ByteBuffer.wrap(prefix);
                consumeInboundBytesLocked(peer,buffer,frame->handleFrame(peer,frame),()->noteOversizedFrameLocked(peer));
                if(buffer.hasRemaining()) {
                    peer.deferInbound(buffer);
                }
                return;
            }
        }catch(Exception e){closeChannel(channel);}
    }
    private void acceptHostConnectionLocked() throws Exception {
        if (role != CoopConnectionRole.HOST || serverChannel == null) {
            return;
        }

        // One accept per poll, as it always was: the kernel's listen backlog is a better place for a
        // flood to wait than this method is, and the pump polls twice a frame.
        SocketChannel accepted = serverChannel.accept();
        if (accepted != null) {
            if(worldSetupExchange!=null){
                if(worldSetupSockets==null)worldSetupSockets=new CoopWorldSetupSockets(worldSetupExchange::respond,this::acceptPreparedGameConnection,clockMillis);
                worldSetupSockets.accept(accepted);
            }else handleAcceptedConnectionLocked(accepted);
        }
    }

    private void handleAcceptedConnectionLocked(SocketChannel accepted) throws Exception {
        connectionAttempts++;
        long now = clockMillis.getAsLong();
        InetAddress source = peerAddressOf(accepted);
        String key = throttleKey(source);
        // Red-team A3: the throttle verdict now gates the whole accept, not just the reject path. A
        // slot that happens to be free was a way around it, and slot availability is exactly what a
        // flood is trying to control; a source in its cooldown gets no frame and no slot.
        //
        // Both gates skip a known peer, and its attempts are not counted either: a returning guest
        // knocking through a half-open window must never be able to throttle itself out of its own
        // reconnect grace. See isKnownPeerLocked for why that is not a hole.
        if (!isKnownPeerLocked(source, now)) {
            if (isProofThrottledLocked(key, now)) {
                proofThrottled++;
                logProofThrottleOnceLocked(key, source, now);
                closeChannel(accepted);
                return;
            }
            if (noteConnectionAttemptLocked(key, now)) {
                connectionsThrottled++;
                logThrottleOnceLocked(key, source, now);
                closeChannel(accepted);
                return;
            }
        }

        CoopPeerLink free = freeSlotLocked();
        if (free == null) {
            CoopPeerLink stale = staleSlotLocked(now);
            if (stale != null) {
                // The held channel is presumed half-open (see HALF_OPEN_REPLACE_MILLIS): close it so
                // the new connection can attach, rather than making a reconnecting guest wait out the
                // OS retransmit timeout. A live peer cannot land here — it pings every 3 s.
                CoopLog.info(CoopNetService.class, "Coop TCP replacing a presumed half-open connection"
                        + " on peer slot " + stale.slot() + " (no inbound bytes for "
                        + (now - stale.lastInboundFrameAtMillis()) + " ms) with the newly accepted one");
                closeLinkLocked(stale);
                free = stale;
            }
        }

        if (free == null) {
            boolean logThisOne = shouldWarnExtraConnectionLocked(now);
            if (logThisOne) {
                CoopLog.warn(CoopNetService.class, "Coop TCP rejecting extra connection"
                        + (extraConnectionsRejectedSinceWarn == 0 ? ""
                        : " (" + extraConnectionsRejectedSinceWarn + " more since the previous line)")
                        + "; further ones are counted, not logged, for "
                        + EXTRA_CONNECTION_WARN_COOLDOWN_MILLIS + " ms");
                extraConnectionsRejectedSinceWarn = 0L;
            }
            rejectExtraConnectionLocked(accepted, logThisOne);
            return;
        }

        attachChannelLocked(free, accepted);
    }

    /**
     * Counts one accepted connection from a throttle key and reports whether that key is in its
     * cooldown.
     *
     * <p>The verdict now decides the connection's fate outright (red-team A3). It used to suppress
     * only the reject path, on the reasoning that a guest reconnecting every 500 ms through a
     * half-open window must not throttle itself out of its own grace period — but slot availability
     * is precisely what a flood is trying to control, so "there happened to be a free slot" was a way
     * around the limit, and password guessing sailed straight through it because every wrong guess
     * frees the slot it just took.
     *
     * <p>The reconnect cost is real and bounded: a guest knocking at 500 ms against an occupied slot
     * is refused after {@link #MAX_CONNECTION_ATTEMPTS_PER_WINDOW} attempts and waits out
     * {@link #CONNECTION_THROTTLE_COOLDOWN_MILLIS}, which is half of a default grace window rather
     * than all of it. Attempts made <em>during</em> a cooldown are deliberately not counted, so the
     * cooldown cannot be extended by continuing to knock.
     */
    private boolean noteConnectionAttemptLocked(String key, long now) {
        if (key == null) {
            return false;
        }
        AttemptRecord record = recordForLocked(key);
        if (now < record.throttledUntilMillis) {
            // Deliberately not counted. Counting knocks that are already being refused would let a
            // peer that keeps retrying — which is exactly what the guest's own 500 ms reconnect loop
            // does — arrive at the end of its cooldown already over the limit, and never get out.
            return true;
        }
        if (record.throttledUntilMillis != 0L) {
            record.throttledUntilMillis = 0L;
            record.windowStartMillis = now;
            record.attempts = 0;
        }
        if (now - record.windowStartMillis >= CONNECTION_ATTEMPT_WINDOW_MILLIS) {
            record.windowStartMillis = now;
            record.attempts = 0;
        }
        record.attempts++;
        if (record.attempts > MAX_CONNECTION_ATTEMPTS_PER_WINDOW) {
            record.throttledUntilMillis = now + CONNECTION_THROTTLE_COOLDOWN_MILLIS;
            record.throttleLogged = false;
            return true;
        }
        return false;
    }

    /** The record for one throttle key, creating it and evicting the eldest when the table is full. */
    private AttemptRecord recordForLocked(String key) {
        AttemptRecord record = attemptsByAddress.get(key);
        if (record != null) {
            return record;
        }
        record = new AttemptRecord();
        if (attemptsByAddress.size() >= MAX_ATTEMPT_RECORDS) {
            Iterator<Map.Entry<String, AttemptRecord>> oldest = attemptsByAddress.entrySet().iterator();
            if (oldest.hasNext()) {
                oldest.next();
                oldest.remove();
            }
        }
        attemptsByAddress.put(key, record);
        return record;
    }

    /**
     * Whether {@code source} is a peer this transport already knows: it holds a slot right now
     * <em>and has authenticated on it</em>, or an authenticated link of its was torn down within
     * {@link #KNOWN_PEER_MEMORY_MILLIS}. Such an address is exempt from both abuse gates, and its
     * attempts are not counted.
     *
     * <p><b>Why this does not undo A3.</b> The permission is granted by
     * {@link CoopPeerLink#proven()}, which is set only where a handshake or a resume was accepted for
     * the socket in question. It used to be granted by "the slot is occupied by this address" plus
     * "the service-wide session token is set", and neither is proof of anything: attachment happens
     * before authentication, so a stranger that connected once was already "known" and every further
     * connection from that IP skipped the connection throttle and the failed-password cooldown — the
     * two gates that make password guessing cost something. The token half was worse still, because
     * it stays set for the whole reconnect grace window, so an unproven replacement socket closed
     * during a window was remembered as a known peer for minutes afterwards.
     *
     * <p>A password guesser therefore never gets that far: its connection is dropped during the lobby
     * exchange, before any handshake, so it is never marked proven, never remembered, and the
     * cooldowns apply to it in full. Exactly one class of address is exempt, and it is the one whose
     * whole problem is that it is trying to come back.
     *
     * <p>Matched on the full address rather than the {@link #throttleKey} prefix: this is a
     * permission, and a permission granted to a /64 is a permission granted to everyone behind it.
     */
    private boolean isKnownPeerLocked(InetAddress source, long now) {
        if (source == null) {
            return false;
        }
        for (CoopPeerLink peer : peers) {
            if (peer.occupied() && peer.proven() && source.equals(peer.pinnedPeerAddress())) {
                return true;
            }
        }
        return lastKnownPeerAddress != null && source.equals(lastKnownPeerAddress)
                && now - lastKnownPeerAtMillis < KNOWN_PEER_MEMORY_MILLIS;
    }

    private boolean isProofThrottledLocked(String key, long now) {
        AttemptRecord record = key == null ? null : attemptsByAddress.get(key);
        return record != null && now < record.proofThrottledUntilMillis;
    }

    /**
     * Throttle identity for a source address (red-team A13). IPv4 is the address; IPv6 is the /64
     * prefix, because a residential IPv6 host is routinely delegated a /64 (often a /56 or /48) and
     * can therefore source every attempt from an address it has never used before — per-address
     * records would then be a table of one-shot entries and a rate limit that never fires.
     */
    static String throttleKey(InetAddress source) {
        if (source == null) {
            return null;
        }
        byte[] bytes = source.getAddress();
        if (bytes == null || bytes.length != 16) {
            return source.getHostAddress();
        }
        StringBuilder prefix = new StringBuilder(20);
        for (int i = 0; i < 8; i++) {
            prefix.append(Character.forDigit((bytes[i] >>> 4) & 0x0f, 16));
            prefix.append(Character.forDigit(bytes[i] & 0x0f, 16));
        }
        return prefix.append("::/64").toString();
    }

    /** One line per address per cooldown; a flood must not be able to write the log. */
    private void logThrottleOnceLocked(String key, InetAddress source, long now) {
        AttemptRecord record = key == null ? null : attemptsByAddress.get(key);
        if (record == null || record.throttleLogged) {
            return;
        }
        record.throttleLogged = true;
        CoopLog.warn(CoopNetService.class, "Coop TCP throttling connection attempts from "
                + (source == null ? key : source.getHostAddress()) + ": more than "
                + MAX_CONNECTION_ATTEMPTS_PER_WINDOW
                + " in " + CONNECTION_ATTEMPT_WINDOW_MILLIS + " ms. Further attempts are closed with"
                + " no reply for " + (record.throttledUntilMillis - now) + " ms.");
    }

    /** As above for the failed-password cooldown; one line per cooldown, not per refused connection. */
    private void logProofThrottleOnceLocked(String key, InetAddress source, long now) {
        AttemptRecord record = key == null ? null : attemptsByAddress.get(key);
        if (record == null || record.proofThrottleLogged) {
            return;
        }
        record.proofThrottleLogged = true;
        CoopLog.warn(CoopNetService.class, "Coop TCP closing connections from "
                + (source == null ? key : source.getHostAddress()) + " with no reply for "
                + (record.proofThrottledUntilMillis - now) + " ms after " + record.failedProofs
                + " failed lobby password proofs");
    }

    /** Per-source connection-attempt window plus its cooldowns; see {@link #noteConnectionAttemptLocked}. */
    private static final class AttemptRecord {
        private long windowStartMillis;
        private int attempts;
        private long throttledUntilMillis;
        private boolean throttleLogged;
        private int failedProofs;
        private long proofThrottledUntilMillis;
        private boolean proofThrottleLogged;
    }

    private CoopPeerLink freeSlotLocked() {
        for (CoopPeerLink peer : peers) {
            if (!peer.occupied()) {
                return peer;
            }
        }
        return null;
    }

    private CoopPeerLink staleSlotLocked(long now) {
        for (CoopPeerLink peer : peers) {
            if (peer.occupied() && now - peer.lastInboundFrameAtMillis() >= HALF_OPEN_REPLACE_MILLIS) {
                return peer;
            }
        }
        return null;
    }

    /**
     * Tells an extra connection why it is being closed, on a best-effort basis (red-team C5). One
     * non-blocking write, then close: this runs on the campaign thread, and the previous blocking
     * write-until-done loop handed any peer that opened a connection and never read from it — a
     * zero-window socket, deliberate or not — the ability to park the whole frame inside
     * {@code channel.write}. The reject is a courtesy; the guest's reconnect loop does not need it,
     * and a frame that stalls the game to deliver a courtesy is the wrong trade.
     */
    private void rejectExtraConnectionLocked(SocketChannel channel, boolean log) {
        try {
            boolean whole = writeLobbyRejectFrame(channel, EXTRA_CONNECTION_REJECT_REASON);
            if (log) {
                CoopLog.warn(CoopNetService.class, "Coop TCP rejected extra connection with lobby reject"
                        + (whole ? "" : " (partially written; closing anyway)"));
            }
        } catch (Exception ex) {
            if (log) {
                CoopLog.warn(CoopNetService.class,
                        "Coop TCP failed to reject extra connection cleanly", ex);
            }
        } finally {
            closeChannel(channel);
        }
    }

    /**
     * One "rejecting extra connection" pair of log lines per
     * {@link #EXTRA_CONNECTION_WARN_COOLDOWN_MILLIS} (net-fix-6).
     *
     * <p>The rejection path is reached before any authentication, by anyone who can open a TCP
     * connection to the listening port while the slot is taken, and it used to write two warn lines
     * per attempt with nothing bounding the rate. Worse, the one address guaranteed to keep hitting
     * it is the legitimate one: a known peer's NAT re-dialling into an occupied slot is exempt from
     * both throttles by design, so its retry loop wrote the log at whatever rate it retried. The
     * suppressed attempts are counted and reported on the next line that does go out, so the
     * evidence survives without the volume.
     */
    private boolean shouldWarnExtraConnectionLocked(long now) {
        if (extraConnectionWarned && now - lastExtraConnectionWarnAtMillis
                < EXTRA_CONNECTION_WARN_COOLDOWN_MILLIS) {
            extraConnectionsRejectedSinceWarn++;
            return false;
        }
        extraConnectionWarned = true;
        lastExtraConnectionWarnAtMillis = now;
        return true;
    }

    /**
     * Writes one lobby reject with a single non-blocking write, leaving the channel open for the
     * caller to close. Its own method so the C5 regression is provable structurally — "the channel is
     * non-blocking and the frame is attempted exactly once" — instead of by timing a poll, which on a
     * loaded machine measures the scheduler rather than this code.
     *
     * @return true when the whole frame reached the socket buffer
     */
    boolean writeLobbyRejectFrame(SocketChannel channel, String reason) throws Exception {
        channel.configureBlocking(false);
        channel.socket().setTcpNoDelay(true);
        // One write, never a loop: this runs on the campaign thread, and a peer that opened a
        // connection and never reads from it must not be able to park the frame inside write().
        CoopMessages.Message reject = CoopMessages.lobbyReject(
                nextSeq(),
                System.currentTimeMillis(),
                reason);
        ByteBuffer frame = ByteBuffer.wrap((CoopMessages.encode(reject) + "\n")
                .getBytes(StandardCharsets.UTF_8));
        channel.write(frame);
        return !frame.hasRemaining();
    }

    private void progressGuestConnectionLocked() throws Exception {
        if (role != CoopConnectionRole.GUEST || guestConnectStopped || connected
                || freeSlotLocked() == null) {
            return;
        }

        if (pendingConnectChannel != null) {
            try {
                if (pendingConnectChannel.finishConnect()) {
                    SocketChannel established = pendingConnectChannel;
                    pendingConnectChannel = null;
                    attachChannelLocked(freeSlotLocked(), established);
                    connectFailureLogged = false;
                    CoopLog.info(CoopNetService.class,
                            "Coop TCP guest connected to " + connectHost + ":" + connectPort);
                    return;
                }
            } catch (Exception ex) {
                closeChannel(pendingConnectChannel);
                pendingConnectChannel = null;
                scheduleConnectRetryLocked(ex);
            }
        }

        long now = System.currentTimeMillis();
        if (pendingConnectChannel != null || now < nextConnectAttemptAtMillis) {
            return;
        }

        beginConnectAttemptLocked(now);
    }

    private void beginConnectAttemptLocked(long now) {
        InetSocketAddress remote = resolveConnectAddressLocked(now);
        if (remote == null) {
            // Nothing to connect to yet. Deliberately no socket: SocketChannel.connect() with an
            // unresolved address throws UnresolvedAddressException from Net.checkAddress, before the
            // JDK's own close-on-failure path, so every retry used to leak an open channel.
            nextConnectAttemptAtMillis = Math.max(nextConnectAttemptAtMillis, nextResolveAttemptAtMillis);
            return;
        }
        SocketChannel channel = null;
        try {
            channel = SocketChannel.open();
            channel.configureBlocking(false);
            channel.socket().setTcpNoDelay(true);
            if (channel.connect(remote)) {
                SocketChannel established = channel;
                // Ownership moves to attachChannelLocked, which closes it itself if it throws.
                channel = null;
                attachChannelLocked(freeSlotLocked(), established);
                connectFailureLogged = false;
                CoopLog.info(CoopNetService.class,
                        "Coop TCP guest connected to " + connectHost + ":" + connectPort);
            } else {
                pendingConnectChannel = channel;
                channel = null;
            }
        } catch (Exception ex) {
            // A failed attempt owns its socket: without this the handle stays open for the life of
            // the process and the 500 ms loop opens another one every retry.
            closeChannel(channel);
            scheduleConnectRetryLocked(ex);
            nextConnectAttemptAtMillis = now + connectRetryDelayMillis;
        }
    }

    /**
     * The connect target, resolved at most once per {@code connect()} call and once per backoff
     * window while the name will not resolve.
     *
     * @return the resolved address, or null when the name has no address right now (the caller must
     *         make no connection attempt at all)
     */
    private InetSocketAddress resolveConnectAddressLocked(long now) {
        if (resolvedConnectAddress != null) {
            return resolvedConnectAddress;
        }
        if (connectHost == null || now < nextResolveAttemptAtMillis) {
            return null;
        }
        InetSocketAddress candidate = resolveConnectAddress(connectHost, connectPort);
        if (candidate == null || candidate.isUnresolved()) {
            resolveBackoffMillis = resolveBackoffMillis <= 0L
                    ? CONNECT_RETRY_DELAY_MILLIS
                    : Math.min(resolveBackoffMillis * 2L, RESOLVE_RETRY_MAX_MILLIS);
            nextResolveAttemptAtMillis = now + resolveBackoffMillis;
            if (!resolveFailureLogged) {
                resolveFailureLogged = true;
                CoopLog.warn(CoopNetService.class, "Coop TCP guest cannot resolve " + connectHost
                        + "; retrying with a backoff up to " + RESOLVE_RETRY_MAX_MILLIS + " ms");
            }
            return null;
        }
        resolvedConnectAddress = candidate;
        resolveBackoffMillis = 0L;
        nextResolveAttemptAtMillis = 0L;
        resolveFailureLogged = false;
        // A guest that started with the name unresolved has no datagram target; give it one now
        // rather than leaving the state stream mute for the rest of the session.
        if (role == CoopConnectionRole.GUEST && udpChannel != null) {
            for (CoopPeerLink peer : peers) {
                if (peer.slot() == 0 && peer.validatedUdpAddress() == null) {
                    peer.setValidatedUdpAddress(candidate);
                }
            }
        }
        return candidate;
    }

    /**
     * Test seam around the resolver. Overridden by the tests so "this name does not resolve" is a
     * decision rather than a real DNS round trip; production is one blocking lookup, which is why
     * {@link #resolveConnectAddressLocked} caches both answers.
     */
    InetSocketAddress resolveConnectAddress(String host, int port) {
        return new InetSocketAddress(host, port);
    }

    private void scheduleConnectRetryLocked(Exception ex) {
        nextConnectAttemptAtMillis = System.currentTimeMillis() + connectRetryDelayMillis;
        if (!connectFailureLogged) {
            CoopLog.warn(CoopNetService.class,
                    "Coop TCP guest failed to connect to " + connectHost + ":" + connectPort + "; will retry", ex);
            connectFailureLogged = true;
        }
    }

    private void attachChannelLocked(CoopPeerLink peer, SocketChannel channel) throws Exception {
        if (peer == null || role == CoopConnectionRole.NONE) {
            closeChannel(channel);
            return;
        }
        configurePeerChannel(channel);
        InetAddress pinned = peerAddressOf(channel);
        // Red-team B2/C1: the pump watches this for the drop edge isConnected() cannot show it.
        //
        // Bumped BEFORE the attach, not after (net-fix-5): the peer stamps this value onto every
        // message it frames, and the pump compares those stamps against what connectionGeneration()
        // reports. Incrementing afterwards would have made every stamp one behind the value the pump
        // sees for the same socket, which is a provenance check that never matches.
        connectionGeneration++;
        rotateInbox(peer.slot(), connectionGeneration);
        parkDeliveryLocked(peer);
        peer.attach(channel, pinned, clockMillis.getAsLong(), role == CoopConnectionRole.HOST,
                connectionGeneration, grantsHeldForResumeLocked());
        // A fresh connection earns the fast retry back: only the connection that was rejected is slow.
        connectRetryDelayMillis = CONNECT_RETRY_DELAY_MILLIS;
        refreshConnectedLocked();
        diagnosticEvent(peer, coop.util.CoopNetworkDiagnostics.Event.ATTACH, null);
        CoopLog.info(CoopNetService.class, "Coop TCP channel active as " + role
                + " on peer slot " + peer.slot()
                + (pinned == null ? "" : " (UDP pinned to " + pinned.getHostAddress() + ")"));
    }

    /**
     * Puts a freshly accepted or established channel into the mode every peer socket runs in, and
     * closes it if that fails.
     *
     * <p>The close is the point. Until {@link CoopPeerLink#attach} runs, this channel is referenced by
     * nothing: a peer that connects and immediately resets can make {@code setTcpNoDelay} throw, and
     * the only handler above is {@code pollNetworkLocked}'s, which closes {@code pendingConnectChannel}
     * — null in the HOST role, and already nulled on the guest's finishConnect path. Each occurrence
     * was a permanently open handle.
     */
    static void configurePeerChannel(SocketChannel channel) throws Exception {
        try {
            channel.configureBlocking(false);
            channel.socket().setTcpNoDelay(true);
        } catch (Exception ex) {
            closeChannel(channel);
            throw ex;
        }
    }

    private void readAvailableLocked(CoopPeerLink peer) {
        SocketChannel channel = peer.channel();
        if (!usableTcpChannel(channel)) {
            return;
        }

        CoopNetFault fault = netFault;
        if (fault != null && fault.shouldDiscardTcp(clockMillis.getAsLong())) {
            discardInboundLocked(peer, channel, fault);
            return;
        }

        // Hoisted out of the byte loop: these used to be two allocations per received byte.
        java.util.function.Consumer<String> frameSink = frame -> handleFrame(peer, frame);
        Runnable oversized = () -> noteOversizedFrameLocked(peer);

        try {
            // Bytes a previous poll could not frame within its ceiling come first, in stream order.
            if (!drainDeferredInboundLocked(peer, frameSink, oversized)) {
                return;
            }
            if (inboundReadBudgetSpent()) {
                return;
            }

            readBuffer.clear();
            int read = channel.read(readBuffer);
            if (read > 0) {
                inboundBytesThisFrame += read;
                peer.noteInboundBytes(clockMillis.getAsLong());
            }
            while (read > 0) {
                readBuffer.flip();
                if (!consumeInboundBytesLocked(peer, readBuffer, frameSink, oversized)) {
                    // Red-team A12: the ceiling is enforced per frame, not per 8 KB read, so a sender
                    // of one-byte frames cannot buy 8192 frames of work with a single buffer. What is
                    // left of the buffer is this peer's stream and is parked, never discarded.
                    peer.deferInbound(readBuffer);
                    return;
                }
                if (peer.channel() == null) {
                    // The link was closed by a handler mid-buffer (garbage strikes, queue cap).
                    return;
                }
                readBuffer.clear();
                if (inboundReadBudgetSpent()) {
                    // Unread bytes wait in the kernel, including streams with no newline.
                    return;
                }
                read = channel.read(readBuffer);
                if (read > 0) {
                    inboundBytesThisFrame += read;
                }
            }

            finishInboundReadLocked(peer, read);
        } catch (Exception ex) {
            handleInboundReadFailureLocked(peer, ex);
        }
    }


    private static boolean usableTcpChannel(SocketChannel channel) {
        return channel != null && channel.isOpen() && channel.isConnected();
    }

    private boolean inboundReadBudgetSpent() {
        return framesThisPoll >= MAX_FRAMES_PER_POLL
                || inboundBytesThisFrame >= MAX_INBOUND_BYTES_PER_FRAME;
    }

    private boolean drainDeferredInboundLocked(CoopPeerLink peer,
            java.util.function.Consumer<String> frameSink, Runnable oversized) {
        ByteBuffer deferred = peer.deferredInbound();
        if (deferred == null) return true;
        boolean drained = consumeInboundBytesLocked(peer, deferred, frameSink, oversized);
        peer.deferInbound(drained ? null : deferred);
        return drained && peer.channel() != null;
    }

    private void finishInboundReadLocked(CoopPeerLink peer, int read) {
        if (read >= 0) return;
        diagnosticEvent(peer, peer.peerAnnouncedLeave() ? coop.util.CoopNetworkDiagnostics.Event.PEER_LEFT
                : coop.util.CoopNetworkDiagnostics.Event.TCP_EOF, null);
        closeLinkLocked(peer);
    }

    private void handleInboundReadFailureLocked(CoopPeerLink peer, Exception ex) {
        // 0.1.2: a partner that quit cleanly writes SESSION_LEAVE and then lets its process close
        // the socket, which lands here as "Connection reset" in the same second. That reset is the
        // announced end of the link, not a fault, and the WARN with a stack trace it used to print
        // is what a player pastes into a bug report as "the crash". One info line, then the same
        // close as before. A socket that dies without a leave keeps the WARN and the exception:
        // there the stack trace is the only evidence of why the link went away.
        if (peer.peerAnnouncedLeave()) {
            String reason = ex.getMessage();
            CoopLog.info(CoopNetService.class, "Coop TCP link closed by the partner after it left ("
                    + (reason == null || reason.isEmpty() ? ex.getClass().getSimpleName() : reason)
                    + ") on peer slot " + peer.slot());
        } else {
            diagnosticEvent(peer, coop.util.CoopNetworkDiagnostics.Event.TCP_READ_FAILURE, ex);
            CoopLog.warn(CoopNetService.class, "Coop TCP polling failed", ex);
        }
        closeLinkLocked(peer);
    }

    /**
     * The {@link CoopNetFault.Mode#DISCARD} half of {@link #readAvailableLocked}: take the peer's
     * bytes off the socket and throw them away.
     *
     * <p>Draining rather than simply not reading is the point. Leaving the bytes in the kernel buffer
     * would fill the receive window and stall the <em>sender</em>, which is a different failure; the
     * one being reproduced is "the sender's stack considers it delivered and the receiver never
     * applied it", so the sender must see every write complete.
     *
     * <p>Nothing but the fault's byte counter moves: no {@link CoopPeerLink#noteInboundBytes} (that is
     * the silence clock the 15 s link-death rule reads), no frame or byte budget, no framer. Any
     * bytes a previous poll parked go the same way — replaying half a stream after the fault ends
     * would only produce garbage frames. EOF and exceptions behave exactly as the normal path does.
     */
    private void discardInboundLocked(CoopPeerLink peer, SocketChannel channel, CoopNetFault fault) {
        ByteBuffer deferred = peer.deferredInbound();
        if (deferred != null) {
            fault.noteDiscardedBytes(deferred.remaining());
            peer.deferInbound(null);
        }
        try {
            int read;
            int passes = 0;
            do {
                readBuffer.clear();
                read = channel.read(readBuffer);
                if (read > 0) {
                    fault.noteDiscardedBytes(read);
                }
                passes++;
            } while (read > 0 && passes < MAX_DISCARD_READS_PER_POLL);
            finishInboundReadLocked(peer, read);
        } catch (Exception ex) {
            CoopLog.warn(CoopNetService.class, "Coop TCP polling failed", ex);
            closeLinkLocked(peer);
        }
    }

    /**
     * Feeds {@code buffer} through the peer's framer, stopping at the per-poll frame ceiling.
     *
     * @return true when the buffer was drained; false when the ceiling stopped it with bytes left
     */
    private boolean consumeInboundBytesLocked(CoopPeerLink peer, ByteBuffer buffer,
                                              java.util.function.Consumer<String> frameSink,
                                              Runnable oversized) {
        while (buffer.hasRemaining()) {
            if (peer.channel() == null) {
                // Closed mid-buffer by a handler; the rest of this peer's stream is moot.
                buffer.position(buffer.limit());
                return true;
            }
            if (framesThisPoll >= MAX_FRAMES_PER_POLL) {
                return false;
            }
            peer.appendInboundByte(buffer.get(), frameSink, oversized);
        }
        return true;
    }

    private void handleFrame(CoopPeerLink peer, String frame) {
        // Red-team A1/A12: counted before anything else. An empty or whitespace-only line is a frame
        // the sender chose to send; leaving it free of both the poll ceiling and the strike count is
        // what let a stranger hold the slot indefinitely by trickling newlines, and let one read
        // buffer of newlines cost thousands of framer passes.
        framesThisPoll++;
        if (frame.isEmpty()) {
            noteBadFrameLocked(peer, "an empty frame", null);
            return;
        }
        CoopMessages.Message message;
        try {
            if (frame.startsWith(CoopTcpRosterStream.CREDIT)) {
                if (role == CoopConnectionRole.HOST && peer.proven())
                    peer.rosterStream.credit(frame, clockMillis.getAsLong());
                return;
            }
            if (frame.startsWith(CoopTcpRosterStream.PART)) {
                if (role != CoopConnectionRole.GUEST || !hasSenderId(peer.senderId()) || peer.peerAnnouncedLeave()) {
                    noteBadFrameLocked(peer, "a roster fragment outside its host connection", null);
                    return;
                }
                message = peer.rosterStream.accept(frame);
                if (message == null) return;
            } else if (CoopTcpSnapshotFrames.isPart(frame)) {
                peer.rosterStream.clearReceiver();
                // A resume/handshake verdict can be followed by snapshot bytes in the same poll.
                // Keep the existing dispatch proof and session gates on the reconstructed message.
                if ((!peer.proven() && role != CoopConnectionRole.GUEST) || !hasSenderId(peer.senderId())
                        || peer.peerAnnouncedLeave()) {
                    noteBadFrameLocked(peer, "a snapshot fragment outside its bound connection", null);
                    return;
                }
                message = peer.snapshotAssembly().accept(frame);
                if (message == null) return;
                if ((message.type() == CoopMessages.Type.GUEST_SNAPSHOT) != (role == CoopConnectionRole.HOST)) {
                    noteBadFrameLocked(peer, "a snapshot outside its permitted direction", null);
                    return;
                }
            } else {
                message = CoopMessages.decode(frame);
                if (CoopTcpSnapshotFrames.supports(message.type())) {
                    peer.snapshotAssembly().clear();
                    peer.rosterStream.clearReceiver();
                }
            }
        } catch (RuntimeException ex) {
            noteBadFrameLocked(peer, "an invalid frame", ex);
            return;
        }
        String claimedSenderId = message.senderId();
        String boundSenderId = peer.senderId();
        if (hasSenderId(boundSenderId) && hasSenderId(claimedSenderId)
                && !boundSenderId.equals(claimedSenderId)) {
            // A socket may not change its claimed identity after learning a peer.
            noteBadFrameLocked(peer, "a TCP message claiming a different sender identity", null);
            return;
        }
        if (!hasSenderId(boundSenderId)) {
            peer.learnSenderId(claimedSenderId);
            boundSenderId = peer.senderId();
        }
        if (hasSenderId(boundSenderId)) {
            // Missing stamps inherit this connection's identity, never another peer's.
            message = new CoopMessages.Message(message.type(), message.sessionId(), message.seq(),
                    message.sentAtMillis(), message.payloadJson(), boundSenderId);
        }
        if (role == CoopConnectionRole.HOST && (message.type() == CoopMessages.Type.LOBBY_HELLO
                || message.type() == CoopMessages.Type.SESSION_RESUME_REQUEST)) {
            try {
                if ("2".equals(CoopMessages.optionalPayloadString(message, "rosterFlow", ""))) peer.rosterStream.enable();
            } catch (RuntimeException invalid) {
                noteBadFrameLocked(peer, "invalid roster capability", invalid);
                return;
            }
        }
        if (message.type() == CoopMessages.Type.SESSION_LEAVE) {
            retainInboundSessionLeaveLocked(peer, message);
        }
        // Stamped with the generation of the channel it came off, never with "the current" one: by the
        // time the pump reads this the slot may hold a different socket entirely (net-fix-5).
        int priority=CoopReconnectInbox.isControl(message.type())?0:
                CoopMessageRoutingPolicy.isCombatInboundType(message.type())?1:
                CoopMessageRoutingPolicy.isTerminalRejectType(message.type())?2:-1;
        inbound.add(peer.slot()+Math.max(0,priority)*peers.size(), new Inbound(message, peer.attachGeneration(),
                peer.proven() && !peer.peerAnnouncedLeave()),priority>=0);
        CoopCareerCutTrace.wire("RX_QUEUED",message,peer.attachGeneration(),peer.slot(),peer.senderId());
    }

    private static boolean hasSenderId(String senderId) {
        return senderId != null && !senderId.isEmpty();
    }

    private void retainInboundSessionLeaveLocked(CoopPeerLink peer, CoopMessages.Message message) {
        // Remembered here rather than in the pump because the transport is what has to explain the
        // socket reset that follows a clean quit, and this is the only place it sees a frame's
        // type. See CoopPeerLink#peerAnnouncedLeave and the catch in readAvailableLocked.
        peer.notePeerAnnouncedLeave();
        // A socket that has only claimed a sender is not entitled to terminate that player's
        // held session. Freeze proof NOW, not when a later socket with that name becomes proven.
        if (peer.proven()) retainProvenSessionLeave(message, peer.attachGeneration());
        else unprovenSessionLeaveReceipts.merge(new LeaveReceipt(new LeaveMember(message.senderId(),
                message.sessionId() == null ? "" : message.sessionId()), peer.attachGeneration()), 1, Integer::sum);
    }

    /**
     * A frame that ran past {@link #MAX_FRAME_BYTES} without a terminator (net-fix-3).
     *
     * <p>Routed through {@link #noteBadFrameLocked} rather than logged and forgotten: it is exactly
     * as undecodable as a garbage frame, and a pre-session peer that never sends a newline was
     * otherwise free to keep the slot for as long as it liked, taking no strikes and writing one log
     * line per megabyte. A peer that has proved a session still gets the tolerant behaviour - strikes
     * are only acted on before the handshake completes.
     */
    private void noteOversizedFrameLocked(CoopPeerLink peer) {
        boolean first = peer.shouldWarnOversizedFrame();
        if (first) {
            CoopLog.warn(CoopNetService.class, "Coop TCP received an oversized frame on peer slot "
                    + peer.slot() + " (cap " + MAX_FRAME_BYTES
                    + " bytes; further ones on this connection are counted, not logged)");
        }
        noteBadFrameLocked(peer, "an oversized frame", null, !first);
    }

    /** One strike for a frame that carried nothing usable, and the pre-session drop rule behind it. */
    private void noteBadFrameLocked(CoopPeerLink peer, String what, RuntimeException ex) {
        noteBadFrameLocked(peer, what, ex, false);
    }

    private void noteBadFrameLocked(CoopPeerLink peer, String what, RuntimeException ex,
                                    boolean alreadyLogged) {
        invalidFrames++;
        int strikes = peer.noteInvalidFrame();
        // First strike only: a garbage flood must show up in the counters, not in the log.
        if (strikes == 1 && !alreadyLogged) {
            CoopLog.warn(CoopNetService.class, "Coop TCP received " + what + " on peer slot "
                    + peer.slot() + " (further ones are counted, not logged)", ex);
        }
        // A handshake-complete session is allowed to resynchronise; a stranger on an
        // Internet-open port is not. expectedSessionToken is set at the exact instant the
        // handshake is accepted, which makes it the honest "this peer has proved itself" test.
        if (expectedSessionToken == null && strikes >= PRE_SESSION_INVALID_FRAME_LIMIT) {
            connectionsDroppedForGarbage++;
            diagnosticEvent(peer, coop.util.CoopNetworkDiagnostics.Event.BAD_FRAMES, null);
            CoopLog.warn(CoopNetService.class, "Coop TCP dropping a pre-session connection after "
                    + strikes + " undecodable frames on peer slot " + peer.slot());
            closeLinkLocked(peer);
        }
    }

    private boolean writeReplayLocked(CoopPeerLink peer, SocketChannel channel,
            java.util.function.Predicate<CoopMessages.Type> gate) throws Exception {
        for (var m=peer.nextReplay();m!=null;m=peer.nextReplay()) {
            if ((awaitingResume || expectedSessionToken!=null) && !peer.proven() || peer.rosterStream.sending() || gate!=null && !gate.test(m.type())) break;
            byte[] frame=encodeOutboundFrameLocked(peer,m);
            if (frame==null) return false;
            // Still owned by unacked. A partial write must not requeue a second copy.
            peer.setPendingWrite(ByteBuffer.wrap(frame),null);
            peer.replayStarted();
            if (!writePendingLocked(peer,channel)) return false;
            peer.clearPendingWrite();
        }
        return true;
    }

    private void flushOutboundLocked(CoopPeerLink peer) {
        SocketChannel channel = peer.channel();
        if (!usableTcpChannel(channel)) {
            return;
        }

        java.util.function.Predicate<CoopMessages.Type> gate = outboundWriteGate;
        // net-fix-8: a session is live (token set) and the socket in this slot has not proved itself
        // - a fresh attach into a slot whose previous occupant had. See allowedBeforeProof.
        boolean holdSessionTraffic = (awaitingResume || expectedSessionToken != null) && !peer.proven();
        CoopMessages.Message inFlight = null;
        try {
            if (peer.pendingWrite()!=null && peer.pendingWrite().position()==0 && peer.pendingWriteMessage()!=null
                    && gate!=null && !gate.test(peer.pendingWriteMessage().type())) return;
            if (peer.pendingWrite() != null && !writePendingLocked(peer, channel)) {
                return;
            }
            peer.clearPendingWrite();
            long now = clockMillis.getAsLong();
            var stalled = peer.rosterStream.fallbackIfStalled(now);
            if (stalled != null) {
                peer.requeueAtHeadForResend(stalled);
                CoopLog.warn(CoopNetService.class, "Coop roster credits stalled, retrying the full snapshot on this socket");
            }

            // A cursor, not poll(): a message the gate refuses stays exactly where it is, in order,
            // and the scan continues past it. Only whitelisted traffic overtakes it, which is the
            // whole point of the gate (see setOutboundWriteGate).
            java.util.ListIterator<CoopMessages.Message> cursor = peer.outbound().listIterator();
            boolean awaitingReceipts = false;
            boolean replayBlocked = false;
            boolean verdictBlocked = false;
            while (cursor.hasNext()) {
                CoopMessages.Message message = cursor.next();
                if (isResumeVerdict(message.type()) && gate!=null && !gate.test(message.type())) {
                    verdictBlocked=true;
                    continue;
                }
                if (!isResumeVerdict(message.type()) && peer.nextReplay()!=null && !verdictBlocked && !replayBlocked) {
                    if (!writeReplayLocked(peer,channel,gate)) return;
                    replayBlocked=peer.nextReplay()!=null;
                }
                if ((replayBlocked || verdictBlocked) && !isResumeVerdict(message.type())
                        && message.type()!=CoopMessages.Type.PING && message.type()!=CoopMessages.Type.PONG
                        && message.type()!=CoopMessages.Type.RELIABLE_ACK) continue;
                // Once replay capacity is full, retain the next one-shot and its
                // successors. Connection liveness and ACKs must work both ways.
                if (CoopMessages.isReliableOneShot(message.type())
                        && peer.unackedCount() >= CoopPeerLink.MAX_UNACKED_MESSAGES) awaitingReceipts = true;
                if (awaitingReceipts && message.type() != CoopMessages.Type.RELIABLE_ACK
                        && message.type() != CoopMessages.Type.PING && message.type() != CoopMessages.Type.PONG
                        && !CoopReconnectInbox.isControl(message.type())
                        // The exit hook has one flush. Only a proven current membership may
                        // end ahead of blocked gameplay. Roster and write gates still apply.
                        && !(message.type() == CoopMessages.Type.SESSION_LEAVE
                             && peer.proven() && expectedSessionToken != null
                             && message.sessionId() != null && !message.sessionId().isBlank()
                             && java.util.Objects.equals(localSenderId, message.senderId())
                             && expectedSessionToken.equals(CoopMessages.wireToken(message.sessionId())))) continue;
                // Keep gameplay FIFO. Heartbeats and resume proofs must still reach their peer.
                if (peer.rosterStream.sending() && message.type() != CoopMessages.Type.PING
                        && message.type() != CoopMessages.Type.PONG && !CoopReconnectInbox.isControl(message.type())) continue;
                if (gate != null && !gate.test(message.type())) {
                    continue;
                }
                if (holdSessionTraffic && !allowedBeforeProof(message.type())) {
                    notePreProofHoldLocked(peer, message);
                    continue;
                }
                cursor.remove();
                inFlight = message;
                CoopCareerCutTrace.local("TX_DEQUEUE",message,peer);
                byte[] frame = encodeOutboundFrameLocked(peer, message);
                if (frame == null) {
                    CoopCareerCutTrace.local("TX_NO_DIRECT_FRAME",message,peer);
                    inFlight = null;
                    continue;
                }
                peer.setPendingWrite(ByteBuffer.wrap(frame), message);
                if (!writePendingLocked(peer, channel)) {
                    CoopCareerCutTrace.local("TX_PARKED",message,peer);
                    // Parked, not lost: CoopPeerLink.detach puts the message back at the head of the
                    // queue if the socket dies before the rest of the frame goes out.
                    return;
                }
                peer.clearPendingWrite();
                inFlight = null;
            }
            if (!verdictBlocked && !replayBlocked && !writeReplayLocked(peer,channel,gate)) return;
            boolean allowRoster = !verdictBlocked && !holdSessionTraffic && (gate == null || gate.test(CoopMessages.Type.NPC_FLEET_SET));
            for (ByteBuffer part; (part = peer.rosterStream.takeNext(allowRoster, now)) != null;) {
                peer.setPendingWrite(part, null);
                if (!writePendingLocked(peer, channel)) return;
                peer.clearPendingWrite();
            }
        } catch (Exception ex) {
            CoopCareerCutTrace.local("TX_INTERRUPTED",inFlight,peer);
            diagnosticEvent(peer, coop.util.CoopNetworkDiagnostics.Event.TCP_WRITE_FAILURE, ex);
            CoopLog.warn(CoopNetService.class, "Coop TCP failed to flush outbound messages", ex);
            // net-fix-1: the message was already off the queue when encode() or write() threw. If it
            // never reached pendingWrite, closeLinkLocked's detach has nothing to put back, so this
            // is the only copy of it left.
            if (inFlight != null && peer.pendingWriteMessage() == null) {
                peer.requeueAtHeadForResend(inFlight);
            }
            closeLinkLocked(peer);
        }
    }

    private void notePreProofHoldLocked(CoopPeerLink peer, CoopMessages.Message message) {
        if (peer.notePreProofHold()) {
            CoopLog.info(CoopNetService.class, "Coop TCP holding session traffic (first "
                    + message.type() + ") on peer slot " + peer.slot()
                    + " until the new connection proves itself");
        }
    }

    private byte[] encodeOutboundFrameLocked(CoopPeerLink peer, CoopMessages.Message message) {
        byte[] frame = (CoopMessages.encode(message) + "\n").getBytes(StandardCharsets.UTF_8);
        if (role == CoopConnectionRole.HOST && peer.proven()
                && peer.rosterStream.start(message, frame, clockMillis.getAsLong())) {
            if (largeFrameWarned.add(message.type())) {
                CoopLog.info(CoopNetService.class, "Coop TCP splitting large " + message.type()
                        + " snapshot (" + frame.length + " bytes) into bounded frames with receiver credits");
            }
            return null;
        }
        if (frame.length > MAX_FRAME_BYTES) {
            if (CoopTcpSnapshotFrames.supports(message.type())
                    && (message.type() == CoopMessages.Type.GUEST_SNAPSHOT
                        ? role == CoopConnectionRole.GUEST : role == CoopConnectionRole.HOST)
                    && frame.length <= CoopTcpSnapshotFrames.MAX_SNAPSHOT_BYTES) {
                if (largeFrameWarned.add(message.type())) {
                    CoopLog.info(CoopNetService.class, "Coop TCP splitting large " + message.type()
                            + " snapshot (" + frame.length + " bytes) into bounded frames");
                }
                // One pending logical message: queue coalescing and a reconnect resend operate on
                // the whole snapshot, even if the socket accepted only some of its physical frames.
                try {
                    return CoopTcpSnapshotFrames.split(message.seq(), frame);
                } catch (RuntimeException encodingFailure) {
                    // This snapshot has not reached the socket. Keep the peer connected so the
                    // next snapshot and any queued control frames can still be sent.
                    CoopLog.warn(CoopNetService.class, "Coop TCP dropping outbound " + message.type()
                            + " snapshot (" + frame.length + " bytes, seq " + message.seq()
                            + ") after local fragmentation failure", encodingFailure);
                    return null;
                }
            }
            // The receiver's inbound cap would discard it anyway; dropping here keeps the
            // failure on the sender's log where the message type is still known.
            CoopLog.warn(CoopNetService.class, "Coop TCP dropping oversized outbound "
                    + message.type() + " frame (" + frame.length + " bytes, cap "
                    + MAX_FRAME_BYTES + ")");
            return null;
        }
        if (frame.length > WARN_FRAME_BYTES && largeFrameWarned.add(message.type())) {
            CoopLog.warn(CoopNetService.class, "Coop TCP outbound " + message.type()
                    + " frame is " + frame.length + " bytes (soft threshold "
                    + WARN_FRAME_BYTES + ", hard cap " + MAX_FRAME_BYTES
                    + "); consider shrinking this message before it hits the cap");
        }
        return frame;
    }

    private boolean writePendingLocked(CoopPeerLink peer, SocketChannel channel) throws Exception {
        ByteBuffer pending = peer.pendingWrite();
        while (pending.hasRemaining()) {
            if (channel.write(pending) == 0) {
                return false;
            }
        }
        CoopCareerCutTrace.wire("TX_WRITTEN",peer.pendingWriteMessage(),peer.attachGeneration(),peer.slot(),peer.senderId());
        return true;
    }

    private void closeLinkLocked(CoopPeerLink peer) {
        SocketChannel channel = peer.channel();
        if (channel == null) {
            return;
        }
        // A multi-guest host cannot infer which participant dropped from the aggregate connected bit.
        // Stamp a peer-local edge before detach(), but do not award grace to an explicit SESSION_LEAVE
        // or to a socket that has not proved its own handshake.
        String disconnectedPeerId = peer.senderId();
        long disconnectedAt = clockMillis.getAsLong();
        if (role == CoopConnectionRole.HOST && peer.proven() && !peer.peerAnnouncedLeave()
                && disconnectedPeerId != null && !disconnectedPeerId.trim().isEmpty()) {
            if (peers.size() > 1 && expectedSessionToken != null) detachedOwners.put(peer, disconnectedPeerId);
            peerDisconnectEvents.add(new PeerDisconnectEvent(disconnectedPeerId,
                    peer.attachGeneration(), disconnectedAt));
            while (peerDisconnectEvents.size() > MAX_PENDING_PEER_DISCONNECT_EVENTS) {
                peerDisconnectEvents.poll();
            }
        }
        if (peer.proven() && peer.pinnedPeerAddress() != null) {
            // A link that had proved a session is a peer worth letting back in; see isKnownPeerLocked.
            // The slot itself stays pinned to this address until the next attach() re-pins it —
            // detach() forgets the channel, not the peer — so what this copy buys is a record that
            // outlives the slot being reused, which is what the reconnect grace reads.
            //
            // The test is the connection's own proof, not "a session token exists" (net-fix-6). The
            // token is still set for the entire reconnect grace window, so an unproven replacement
            // socket that grabbed the slot during a window and was then closed used to be written
            // here — buying a stranger's address KNOWN_PEER_MEMORY_MILLIS of exemption from both
            // abuse gates.
            lastKnownPeerAddress = peer.pinnedPeerAddress();
            lastKnownPeerAtMillis = clockMillis.getAsLong();
        }
        diagnosticEvent(peer, peer.peerAnnouncedLeave() ? coop.util.CoopNetworkDiagnostics.Event.PEER_LEFT
                : coop.util.CoopNetworkDiagnostics.Event.CHANNEL_CLOSED, null);
        rotateInbox(peer.slot(), 0L);
        peer.detach();
        closeChannel(channel);
        refreshConnectedLocked();
        CoopLog.info(CoopNetService.class, "Coop TCP channel inactive as " + role
                + " on peer slot " + peer.slot());
        if (role == CoopConnectionRole.GUEST) {
            nextConnectAttemptAtMillis = System.currentTimeMillis() + connectRetryDelayMillis;
        }
    }

    private void shutdownLocked() {
        if(worldSetupSockets!=null){worldSetupSockets.close();worldSetupSockets=null;}
        if (networkDiagnostics != null) {
            for (CoopPeerLink peer : peers) diagnosticQueue(peer);
        }
        closeChannel(serverChannel);
        for (CoopPeerLink peer : peers) {
            diagnosticEvent(peer, coop.util.CoopNetworkDiagnostics.Event.LOCAL_SHUTDOWN, null);
            closeChannel(peer.channel());
            diagnosticQueue(peer);
            peer.reset();
        }
        closeChannel(pendingConnectChannel);
        closeChannel(udpChannel);
        serverChannel = null;
        connected = false;
        pendingConnectChannel = null;
        udpChannel = null;
        clearMailLocked();
        expectedSessionToken = null;
        suspendedToken=null;
        awaitingResume=false;
        localSenderId = null;
        localDatagramSenderId = "";
        noTokenWarned = false;
        tokenMismatchWarned = false;
        malformedDatagramWarned = false;
        oversizedInboundWarned = false;
        inboundDatagrams.clear();
        // TCP queues too: a session restarted inside the same game process would otherwise replay
        // leftovers (a stale HANDSHAKE_RESULT, say) into the fresh connection.
        inbound.clear();
        pendingSessionLeaveReceipts.clear();
        unprovenSessionLeaveReceipts.clear();
        pendingSessionLeaveMembers.clear();
        peerDisconnectEvents.clear();
        attemptsByAddress.clear();
        overflowDroppedSnapshotTypes.clear();
        lastKnownPeerAddress = null;
        lastKnownPeerAtMillis = 0L;
        extraConnectionWarned = false;
        lastExtraConnectionWarnAtMillis = 0L;
        extraConnectionsRejectedSinceWarn = 0L;
        connectHost = null;
        connectPort = 0;
        resolvedConnectAddress = null;
        nextResolveAttemptAtMillis = 0L;
        resolveBackoffMillis = 0L;
        resolveFailureLogged = false;
        nextConnectAttemptAtMillis = 0L;
        connectFailureLogged = false;
        connectRetryDelayMillis = CONNECT_RETRY_DELAY_MILLIS;
        guestConnectStopped = false;
        framesThisPoll = 0;
        inboundBytesThisFrame = 0L;
        readSchedule.clear();
        role = CoopConnectionRole.NONE;
        if (networkDiagnostics != null) networkDiagnostics.close();
    }

    private static void closeChannel(java.nio.channels.Channel channel) {
        if (channel == null) {
            return;
        }
        try {
            channel.close();
        } catch (Exception ex) {
            CoopLog.warn(CoopNetService.class, "Coop TCP failed to close channel", ex);
        }
    }
}
