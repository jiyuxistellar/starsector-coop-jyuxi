package coop.career;

import coop.net.CoopJson;
import coop.util.CoopLog;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Host decision record for custody of each unique hull passing to an original Diktat patrol. */
final class NativeDiktatHandoverLedger {
    enum Choice { DIRECT, COMMISSIONED, AFTER_RESIGNATION }
    enum Stage { OFFERED, AWAITING_CAPTAIN, APPROVED, ESCROWED, COMMITTING, OWNER_AUTHORIZED, OWNER_ATTACHED, OWNER_TERMINAL, COMMITTED, CANCELLED }

    record OwnerTerminal(String reason, String destination) {
        OwnerTerminal {
            CareerBoard.word(reason, 60);
            CareerBoard.bounded(destination, 200);
            if (reason.equals("REACHED_DESTINATION") != !destination.isEmpty()
                    || !List.of("REACHED_DESTINATION", "DESTROYED_BY_BATTLE", "PLAYER_FAR_AWAY").contains(reason))
                throw new IllegalArgumentException("unsupported recipient patrol ending");
        }
    }

    record Offer(String token, String owner, String patrol, String commander, String member, Choice choice,
                 String revision, String contract) {
        Offer(String token, String owner, String patrol, String commander, String member, Choice choice) {
            this(token, owner, patrol, commander, member, choice, "", "");
        }

        Offer {
            CareerBoard.word(token, 100);
            CareerBoard.word(owner, 160);
            CareerBoard.word(patrol, 150);
            CareerBoard.word(commander, 160);
            CareerBoard.word(member, 160);
            java.util.Objects.requireNonNull(choice);
            CareerBoard.bounded(revision, 1_100);
            CareerBoard.bounded(contract, 160);
        }

        Map<String, Object> wire() {
            return Map.of("token", token, "owner", owner, "patrol", patrol, "commander", commander,
                    "member", member, "choice", choice.name(), "revision", revision, "contract", contract);
        }

        static Offer read(Map<String, Object> body) {
            return new Offer((String) body.get("token"), (String) body.get("owner"),
                    (String) body.get("patrol"), (String) body.get("commander"), (String) body.get("member"),
                    Choice.valueOf((String) body.get("choice")), (String) body.getOrDefault("revision", ""),
                    (String) body.getOrDefault("contract", ""));
        }
    }

    record Escrow(Offer offer, String condition, String digest) {
        Escrow {
            CareerBoard.word(condition, 48_000);
            if (!digest(condition).equals(digest)) throw new IllegalArgumentException("handover condition digest");
        }

        static Escrow capture(Offer offer, String condition) {
            return new Escrow(offer, condition, digest(condition));
        }

        Map<String, Object> wire() {
            var result = new LinkedHashMap<>(offer.wire());
            result.put("condition", condition);
            result.put("conditionDigest", digest);
            return result;
        }

        static Escrow read(Map<String, Object> body) {
            return new Escrow(Offer.read(body), (String) body.get("condition"), (String) body.get("conditionDigest"));
        }

        private static String digest(String condition) {
            if (coop.net.CoopMessages.utf8Length(condition) > 48_000)
                throw new IllegalArgumentException("handover condition size");
            return sha256(condition);
        }
    }

    record Entry(Offer offer, Stage stage, Escrow escrow, NativeDiktatRecipientRoute ownerRoute, OwnerTerminal ownerTerminal) {
        Entry(Offer offer, Stage stage, Escrow escrow) { this(offer, stage, escrow, null, null); }

        Entry {
            if ((stage == Stage.OFFERED || stage == Stage.AWAITING_CAPTAIN) && escrow != null
                    || stage != Stage.OFFERED && stage != Stage.AWAITING_CAPTAIN && stage != Stage.CANCELLED && escrow == null
                    || escrow != null && !offer.equals(escrow.offer())) {
                throw new IllegalArgumentException("inconsistent handover decision");
            }
            if (stage == Stage.OWNER_TERMINAL && ownerTerminal == null
                    || ownerTerminal != null && stage != Stage.OWNER_TERMINAL && stage != Stage.COMMITTED)
                throw new IllegalArgumentException("inconsistent patrol terminal proof");
            boolean requiresRoute = stage == Stage.OWNER_AUTHORIZED || stage == Stage.OWNER_ATTACHED || ownerTerminal != null;
            boolean allowsRoute = requiresRoute || stage == Stage.APPROVED || stage == Stage.ESCROWED;
            if (requiresRoute && ownerRoute == null || ownerRoute != null && (!allowsRoute || !offer.commander().equals(ownerRoute.commander().id()))
                    || ownerTerminal != null && !ownerRoute.accepts(ownerTerminal))
                throw new IllegalArgumentException("inconsistent original patrol route");
        }

        Map<String, Object> wire() {
            var result = escrow == null ? new LinkedHashMap<>(offer.wire()) : escrow.wire();
            result.put("stage", stage.name());
            if (ownerRoute != null) result.put("ownerRoute", ownerRoute.wire());
            if (ownerTerminal != null) {
                result.put("ownerTerminal", ownerTerminal.reason());
                result.put("ownerDestination", ownerTerminal.destination());
            }
            return result;
        }

        static Entry read(Map<String, Object> fields) {
            var stage = Stage.valueOf((String) fields.get("stage"));
            var escrow = fields.containsKey("condition") ? Escrow.read(fields) : null;
            OwnerTerminal terminal = fields.containsKey("ownerTerminal")
                    ? new OwnerTerminal((String) fields.get("ownerTerminal"), (String) fields.get("ownerDestination")) : null;
            NativeDiktatRecipientRoute route = fields.containsKey("ownerRoute")
                    ? NativeDiktatRecipientRoute.read((List<?>) fields.get("ownerRoute")) : null;
            return new Entry(Offer.read(fields), stage, escrow, route, terminal);
        }

        static Entry read(String saved) { return read(CoopJson.parseObject(saved)); }
    }

    private final Map<String, String> rows;
    private final NativeDiktatCommitJournal journal;
    private boolean loaded;
    private boolean usable = true;

    NativeDiktatHandoverLedger(Map<String, Object> save, String campaign) {
        this(save, campaign, null);
    }

    NativeDiktatHandoverLedger(Map<String, Object> save, String scope, NativeDiktatCommitJournal journal) {
        rows = CareerBoard.table(save, "diktatHandover." + CareerBoard.hash(CareerBoard.word(scope, 400)));
        this.journal = journal;
    }

    boolean offer(Offer offer) {
        if (!load()) return false;
        var prior = entry(offer.token());
        if (prior != null) return prior.offer().equals(offer) && prior.stage() != Stage.CANCELLED;
        if (rows.size() >= 128) return false;
        for (var saved : rows.values()) {
            var current = Entry.read(saved);
            if (current.stage() != Stage.CANCELLED && (current.offer().member().equals(offer.member())
                    || current.offer().patrol().equals(offer.patrol()))) return false;
        }
        return save(offer, Stage.OFFERED, null);
    }

    boolean approve(String player, Escrow escrow) {
        return approve(player, escrow, null);
    }

    boolean approve(String player, Escrow escrow, NativeDiktatRecipientRoute route) {
        var entry = entry(player, escrow.offer().token());
        if (entry == null || !entry.offer().equals(escrow.offer()) || entry.stage() == Stage.CANCELLED) return false;
        if (entry.stage() != Stage.OFFERED && entry.stage() != Stage.AWAITING_CAPTAIN) return escrow.equals(entry.escrow()) && java.util.Objects.equals(route, entry.ownerRoute());
        return save(new Entry(entry.offer(), Stage.APPROVED, escrow, route, null));
    }

    boolean escrow(String player, Escrow escrow) {
        var entry = entry(player, escrow.offer().token());
        if (entry == null || entry.stage() == Stage.CANCELLED || !escrow.equals(entry.escrow())) return false;
        if (entry.stage() != Stage.APPROVED) return true;
        return save(new Entry(entry.offer(), Stage.ESCROWED, escrow, entry.ownerRoute(), null));
    }

    boolean beginCommit(String player, Escrow escrow) {
        var entry = entry(player, escrow.offer().token());
        if (entry == null || !escrow.equals(entry.escrow())) return false;
        if (entry.stage() == Stage.COMMITTING) return true;
        if (entry.stage() != Stage.ESCROWED || entry.ownerRoute() != null) return false;
        return save(entry.offer(), Stage.COMMITTING, escrow);
    }

    Entry authorizeOwner(String player, Escrow escrow, NativeDiktatRecipientRoute route) {
        var entry = entry(player, escrow.offer().token());
        if (entry == null || !escrow.equals(entry.escrow()) || route == null || !route.equals(entry.ownerRoute())) return null;
        if (entry.stage() == Stage.ESCROWED
                && !save(new Entry(entry.offer(), Stage.OWNER_AUTHORIZED, escrow, route, null))) return null;
        entry = entry(player, escrow.offer().token());
        return entry != null && route.equals(entry.ownerRoute()) ? entry : null;
    }

    Entry ownerAttached(String player, Escrow escrow) {
        var entry = entry(player, escrow.offer().token());
        if (entry == null || !escrow.equals(entry.escrow())) return null;
        if (entry.stage() == Stage.OWNER_AUTHORIZED
                && !save(new Entry(entry.offer(), Stage.OWNER_ATTACHED, escrow, entry.ownerRoute(), null))) return null;
        entry = entry(player, escrow.offer().token());
        return entry != null && entry.ownerRoute() != null ? entry : null;
    }

    Entry ownerTerminal(String player, Escrow escrow, OwnerTerminal terminal) {
        var entry = entry(player, escrow.offer().token());
        if (entry == null || !escrow.equals(entry.escrow()) || entry.ownerRoute() == null || !entry.ownerRoute().accepts(terminal)) return null;
        if (entry.stage() == Stage.OWNER_ATTACHED
                && !save(new Entry(entry.offer(), Stage.OWNER_TERMINAL, escrow, entry.ownerRoute(), terminal))) return null;
        entry = entry(player, escrow.offer().token());
        return entry != null && terminal.equals(entry.ownerTerminal()) ? entry : null;
    }

    boolean committed(String player, Escrow escrow) {
        var entry = entry(player, escrow.offer().token());
        if (entry == null || !escrow.equals(entry.escrow())) return false;
        if (entry.stage() == Stage.COMMITTED) return true;
        if (entry.stage() != Stage.COMMITTING && entry.stage() != Stage.OWNER_TERMINAL) return false;
        return save(new Entry(entry.offer(), Stage.COMMITTED, escrow, entry.ownerRoute(), entry.ownerTerminal()));
    }

    boolean cancel(String player, String token) {
        var entry = entry(player, token);
        if (entry == null) return false;
        if (entry.stage() == Stage.CANCELLED) return true;
        // A half-applied engine handover must be recovered by readback before returning the original.
        if (entry.stage() != Stage.OFFERED && entry.stage() != Stage.AWAITING_CAPTAIN && entry.stage() != Stage.APPROVED && entry.stage() != Stage.ESCROWED) return false;
        return save(entry.offer(), Stage.CANCELLED, null);
    }

    Entry entry(String player, String token) {
        var entry = entry(token);
        return entry != null && entry.offer().owner().equals(player) ? entry : null;
    }

    List<Entry> decisions(String owner) {
        if (!load()) return List.of();
        return rows.values().stream().map(Entry::read).filter(row -> row.offer().owner().equals(owner)).toList();
    }

    boolean awaitCaptain(String player, Offer offer) {
        var current = entry(player, offer.token());
        return current != null && current.offer().equals(offer) && (current.stage() == Stage.AWAITING_CAPTAIN
                || current.stage() == Stage.OFFERED && save(offer, Stage.AWAITING_CAPTAIN, null));
    }

    List<Entry> awaitingCaptains() {
        if (!load()) return List.of();
        return rows.values().stream().map(Entry::read).filter(row -> row.stage() == Stage.AWAITING_CAPTAIN).toList();
    }

    List<Entry> activeOwnerGrants() {
        if (!load()) return List.of();
        return rows.values().stream().map(Entry::read)
                .filter(row -> row.stage() == Stage.OWNER_AUTHORIZED || row.stage() == Stage.OWNER_ATTACHED).toList();
    }

    boolean holds(String patrol) {
        load();
        return holdsSavedTarget(rows, patrol);
    }

    static boolean holdsSavedTarget(Map<?, ?> rows, String patrol) {
        for (Object saved : rows.values()) {
            if (!(saved instanceof String raw)) continue;
            var row = CoopJson.parseObject(raw);
            if (!patrol.equals(row.get("patrol"))) continue;
            var stage = row.get("stage");
            if (!Stage.AWAITING_CAPTAIN.name().equals(stage) && !Stage.COMMITTED.name().equals(stage)
                    && !Stage.CANCELLED.name().equals(stage)) return true;
        }
        return false;
    }

    private Entry entry(String token) {
        if (!load()) return null;
        var raw = rows.get(token);
        return raw == null ? null : Entry.read(raw);
    }

    private boolean load() {
        if (loaded || journal == null) return usable;
        loaded = true;
        try {
            var durable = journal.entries();
            for (var saved : List.copyOf(rows.entrySet())) {
                if (!durable.containsKey(saved.getKey())) journal.record(Entry.read(saved.getValue()));
            }
            for (var record : journal.entries().entrySet()) {
                var decision = Entry.read(record.getValue());
                String local = rows.get(record.getKey());
                // A newer durable commitment authorizes restoration but cannot assert that the older native fleet already owns it.
                if (decision.stage() == Stage.COMMITTED && (local == null || !decision.equals(Entry.read(local)))) {
                    decision = decision.ownerTerminal() == null
                            ? new Entry(decision.offer(), Stage.COMMITTING, decision.escrow())
                            : new Entry(decision.offer(), Stage.OWNER_TERMINAL, decision.escrow(), decision.ownerRoute(), decision.ownerTerminal());
                }
                rows.put(record.getKey(), json(decision.wire()));
            }
        } catch (IOException | RuntimeException | LinkageError failure) {
            unavailable(failure);
        }
        return usable;
    }

    private boolean save(Offer offer, Stage stage, Escrow escrow) {
        return save(new Entry(offer, stage, escrow));
    }

    private boolean save(Entry decision) {
        if (!load()) return false;
        try {
            if (journal != null) journal.record(decision);
            rows.put(decision.offer().token(), json(decision.wire()));
            return true;
        } catch (IOException | RuntimeException | LinkageError failure) {
            unavailable(failure);
            return false;
        }
    }

    private void unavailable(Throwable failure) {
        usable = false;
        CoopLog.warn(getClass(), "Diktat custody journal unavailable; ownership decisions disabled.", failure);
    }

    static String sha256(String raw) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }
}
