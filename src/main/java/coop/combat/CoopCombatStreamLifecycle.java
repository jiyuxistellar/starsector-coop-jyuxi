package coop.combat;

import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/** Scope-aware ownership of stream resources. Concrete protocol/engine classes stay in assembly. */
final class CoopCombatStreamLifecycle<S, W extends AutoCloseable, A extends AutoCloseable,
        C extends AutoCloseable, R> implements AutoCloseable {
    record AuthorityScope(String session, String battle, String authority) { }
    record ReplicaScope(String session, String battle, String authority, String lease) {
        String recoveryScope() { return session + "|" + battle; }
    }
    private final Function<S, AuthorityScope> senderScope;
    private final Function<C, ReplicaScope> clientScope;
    private S entityStreamSender;
    private W encodeWorker;
    private A syncServer;
    private C syncClient;
    private R entityStreamReceiver;
    // These markers and encoded diagnostics intentionally survive an ordinary battle reset.
    private String previousReplicaSyncScope = "";
    private long syncInboundOverflows;
    private String encoderStatistics = "";
    private int lastEncodedChunks, lastEncodedBytes;
    private long lastEncodedMicros;
    private boolean retired, disposed;

    CoopCombatStreamLifecycle(Function<S, AuthorityScope> senderScope, Function<C, ReplicaScope> clientScope) {
        this.senderScope = Objects.requireNonNull(senderScope);
        this.clientScope = Objects.requireNonNull(clientScope);
    }

    boolean ensureAuthority(AuthorityScope scope, Supplier<S> newSender, Function<S, W> newEncoder,
                            Function<S, A> newServer) {
        if (retired) return false;
        if (encodeWorker != null && entityStreamSender != null && scope.equals(senderScope.apply(entityStreamSender))) {
            return true;
        }
        closeEncoder();
        // Install each acquired resource immediately, so partial construction remains owned for cleanup.
        entityStreamSender = newSender.get();
        encodeWorker = newEncoder.apply(entityStreamSender);
        syncServer = newServer.apply(entityStreamSender);
        return true;
    }

    C ensureReplica(ReplicaScope scope, Runnable beforeCreate, Supplier<C> create, Consumer<C> renewed) {
        if (retired) return null;
        if (syncClient != null && scope.equals(clientScope.apply(syncClient))) return syncClient;
        boolean repeated = previousReplicaSyncScope.equals(scope.recoveryScope());
        previousReplicaSyncScope = scope.recoveryScope();
        if (syncClient != null) release(syncClient);
        beforeCreate.run();
        syncClient = create.get();
        if (repeated) renewed.accept(syncClient);
        return syncClient;
    }

    void closeEncoder() {
        A server = syncServer; syncServer = null;
        W worker = encodeWorker; encodeWorker = null;
        try { if (server != null) release(server); }
        finally { if (worker != null) release(worker); }
    }

    /** The outer coordinator marks retirement before any close callback can run. */
    void retire() { retired = true; }

    C detachClient() {
        C client = syncClient;
        syncClient = null;
        return client;
    }

    void reset() {
        closeEncoder();
        if (syncClient != null) release(syncClient);
        syncClient = null;
        entityStreamSender = null;
        entityStreamReceiver = null;
    }

    boolean observeInboundOverflows(long count) {
        if (count == syncInboundOverflows) return false;
        syncInboundOverflows = count;
        return true;
    }

    void encoded(String statistics, int chunks, int bytes, long micros) {
        encoderStatistics = statistics;
        lastEncodedChunks = chunks;
        lastEncodedBytes = bytes;
        lastEncodedMicros = micros;
    }

    S sender() { return entityStreamSender; }
    W encoder() { return encodeWorker; }
    A server() { return syncServer; }
    C client() { return syncClient; }
    R receiver() { return entityStreamReceiver; }
    String encoderStatistics() { return encoderStatistics; }
    int encodedChunks() { return lastEncodedChunks; }
    int encodedBytes() { return lastEncodedBytes; }
    long encodedMicros() { return lastEncodedMicros; }

    @Override public void close() {
        if (disposed) return;
        disposed = true; retire();
        try { closeEncoder(); }
        finally {
            C client = detachClient();
            try { if (client != null) release(client); }
            finally { entityStreamSender = null; entityStreamReceiver = null; }
        }
    }

    private static void release(AutoCloseable resource) {
        try { resource.close(); }
        catch (RuntimeException | Error ex) { throw ex; }
        catch (Exception ex) { throw new IllegalStateException("stream resource close failed", ex); }
    }
}
