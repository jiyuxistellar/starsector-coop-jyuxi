package coop.career;

import com.fs.starfarer.api.SettingsAPI;
import coop.net.CoopJson;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static coop.compat.CoopNexCommandLedger.json;

/** Host ownership decisions survive loading an older campaign save. Game objects stay in the save. */
final class NativeDiktatCommitJournal {
    private static final int MAX_BYTES = 850_000;
    private static final int MAX_ROWS = 128;

    interface Store {
        String read(String file) throws IOException;
        void write(String file, String body) throws IOException;
    }

    private record Snapshot(long version, Map<String, String> entries) { }

    private final Store store;
    private final String name;
    private Snapshot last;

    static NativeDiktatCommitJournal nativeStore(SettingsAPI settings, String campaign, String authority) {
        return new NativeDiktatCommitJournal(new Store() {
            @Override public String read(String file) throws IOException {
                if (settings == null) throw new IOException("Game storage unavailable");
                return settings.fileExistsInCommon(file) ? settings.readTextFileFromCommon(file) : null;
            }

            @Override public void write(String file, String body) throws IOException {
                if (settings == null) throw new IOException("Game storage unavailable");
                settings.writeTextFileToCommon(file, body);
            }
        }, campaign, authority);
    }

    NativeDiktatCommitJournal(Store store, String campaign, String authority) {
        this.store = Objects.requireNonNull(store);
        name = "coop_diktat_custody_" + CareerBoard.hash(json(List.of(CareerBoard.word(campaign, 200),
                CareerBoard.word(authority, 160))));
    }

    Map<String, String> entries() throws IOException {
        if (last == null) {
            var even = read(0);
            var odd = read(1);
            if (Math.max(even.version(), odd.version()) > 1 && Math.abs(even.version() - odd.version()) != 1)
                throw new IOException("Nonconsecutive custody journal generations");
            last = even.version() >= odd.version() ? even : odd;
        }
        return last.entries();
    }

    void record(NativeDiktatHandoverLedger.Entry decision) throws IOException {
        var next = new LinkedHashMap<>(entries());
        var token = decision.offer().token();
        var existing = next.get(token);
        if (existing != null) {
            var prior = NativeDiktatHandoverLedger.Entry.read(existing);
            if (prior.equals(decision)) return;
            if (!prior.offer().equals(decision.offer()) || !follows(prior, decision))
                throw new IOException("Custody journal cannot reverse a decision");
        }
        next.put(token, json(decision.wire()));
        if (next.size() > MAX_ROWS) throw new IOException("Custody journal is full");
        long version = Math.addExact(last.version(), 1L);
        String body = json(next);
        String disk = json(Map.of("version", version, "body", body, "digest", digest(version, body)));
        if (coop.net.CoopMessages.utf8Length(disk) > MAX_BYTES) throw new IOException("Custody journal exceeds game storage limit");
        int slot = (int) (version & 1L);
        // Do not publish the transition until the engine's common-file writer reads back the exact result.
        try {
            store.write(file(slot), disk);
            Snapshot reread = read(slot);
            if (reread.version() != version || !reread.entries().equals(next))
                throw new IOException("Custody journal write could not be verified");
            last = reread;
        } catch (IOException | RuntimeException error) {
            last = null;
            throw error;
        }
    }

    private Snapshot read(int slot) throws IOException {
        var raw = store.read(file(slot));
        if (raw == null) return new Snapshot(0, Map.of());
        try {
            if (coop.net.CoopMessages.utf8Length(raw) > MAX_BYTES) throw new IllegalArgumentException("size");
            var envelope = CoopJson.parseObject(raw);
            long version = (Long) envelope.get("version");
            String body = (String) envelope.get("body");
            if (version <= 0 || (version & 1L) != slot || !digest(version, body).equals(envelope.get("digest")))
                throw new IllegalArgumentException("generation or checksum");
            var rows = new LinkedHashMap<String, String>();
            for (var entry : CoopJson.parseObject(body).entrySet()) {
                String saved = (String) entry.getValue();
                if (!entry.getKey().equals(NativeDiktatHandoverLedger.Entry.read(saved).offer().token()))
                    throw new IllegalArgumentException("decision key");
                rows.put(entry.getKey(), saved);
            }
            if (rows.size() > MAX_ROWS) throw new IllegalArgumentException("record count");
            return new Snapshot(version, java.util.Collections.unmodifiableMap(rows));
        } catch (RuntimeException invalid) {
            throw new IOException("Invalid custody journal " + file(slot), invalid);
        }
    }

    private String file(int slot) { return name + '_' + slot + ".json"; }

    private static String digest(long version, String body) {
        return NativeDiktatHandoverLedger.sha256(json(List.of(version, body)));
    }

    private static boolean follows(NativeDiktatHandoverLedger.Entry prior, NativeDiktatHandoverLedger.Entry next) {
        if (next.escrow() != null && prior.escrow() != null && !prior.escrow().equals(next.escrow())) return false;
        if (prior.ownerRoute() != null && next.stage() != NativeDiktatHandoverLedger.Stage.CANCELLED
                && !prior.ownerRoute().equals(next.ownerRoute())) return false;
        return switch (prior.stage()) {
            case OFFERED -> next.stage() == NativeDiktatHandoverLedger.Stage.AWAITING_CAPTAIN
                    || next.stage() == NativeDiktatHandoverLedger.Stage.APPROVED
                    || next.stage() == NativeDiktatHandoverLedger.Stage.CANCELLED;
            case AWAITING_CAPTAIN -> next.stage() == NativeDiktatHandoverLedger.Stage.APPROVED
                    || next.stage() == NativeDiktatHandoverLedger.Stage.CANCELLED;
            case APPROVED -> next.stage() == NativeDiktatHandoverLedger.Stage.ESCROWED
                    || next.stage() == NativeDiktatHandoverLedger.Stage.CANCELLED;
            case ESCROWED -> next.stage() == NativeDiktatHandoverLedger.Stage.COMMITTING
                    || next.stage() == NativeDiktatHandoverLedger.Stage.OWNER_AUTHORIZED
                    || next.stage() == NativeDiktatHandoverLedger.Stage.CANCELLED;
            case COMMITTING -> next.stage() == NativeDiktatHandoverLedger.Stage.COMMITTED;
            case OWNER_AUTHORIZED -> next.stage() == NativeDiktatHandoverLedger.Stage.OWNER_ATTACHED;
            case OWNER_ATTACHED -> next.stage() == NativeDiktatHandoverLedger.Stage.OWNER_TERMINAL;
            case OWNER_TERMINAL -> next.stage() == NativeDiktatHandoverLedger.Stage.COMMITTED
                    && prior.ownerTerminal().equals(next.ownerTerminal());
            case COMMITTED, CANCELLED -> false;
        };
    }
}
