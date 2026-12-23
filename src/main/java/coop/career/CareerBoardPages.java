package coop.career;

import coop.career.CareerBoard.Card;
import coop.compat.CoopNexCommandLedger;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Paginated career Intel for one channel. A host publishes a view per owner. A guest assembles one view per lease. */
final class CareerBoardPages {
    private static final int PAGE_SIZE = 10;

    private CareerBoardPages() {}

    private static String digest(List<Card> cards) {
        return CareerBoard.hash(CoopNexCommandLedger.json(cards.stream().map(Card::wire).toList()));
    }

    private record Snapshot(String version, List<Card> cards) {
        static Snapshot capture(List<Card> cards) {
            var frozen = List.copyOf(cards);
            return new Snapshot(digest(frozen), frozen);
        }

        Map<String, Object> page(int start) {
            if (start > cards.size() || start % PAGE_SIZE != 0) return null;
            int end = start + Math.min(PAGE_SIZE, cards.size() - start);
            return Map.of("view", version, "cursor", start, "total", cards.size(),
                    "rows", cards.subList(start, end).stream().map(Card::wire).toList());
        }
    }

    static final class Publisher {
        private final Map<String, Snapshot> snapshots = new HashMap<>();

        Map<String, Object> reply(String owner, Map<String, Object> request, Supplier<List<Card>> capture) {
            int start = Math.toIntExact(CoopNexCommandLedger.number(request, "cursor"));
            String requested = (String) request.get("view");
            var snapshot = snapshots.get(owner);
            if (start == 0 || snapshot == null || !snapshot.version().equals(requested)) {
                snapshot = Snapshot.capture(capture.get());
                if (start == 0 && snapshot.version().equals(requested)) return null;
                snapshots.put(owner, snapshot);
                start = 0;
            }
            return snapshot.page(start);
        }

        void forget(String owner) { snapshots.remove(owner); }
        void clear() { snapshots.clear(); }
    }

    enum Status { IGNORED, MORE, BAD_DIGEST, COMPLETE }

    record Update(Status status, List<Card> cards) {
        private static final Update IGNORED = new Update(Status.IGNORED, List.of());
        private static final Update MORE = new Update(Status.MORE, List.of());
        private static final Update BAD_DIGEST = new Update(Status.BAD_DIGEST, List.of());
    }

    static final class Receiver {
        private String completeVersion = "";
        private String incomingVersion = "";
        private int incomingTotal;
        private final List<Card> incoming = new ArrayList<>();

        boolean hasCompleteVersion() { return !completeVersion.isEmpty(); }

        Map<String, Object> nextRequest() {
            return Map.of("view", incoming.isEmpty() ? completeVersion : incomingVersion, "cursor", incoming.size());
        }

        void invalidate() {
            completeVersion = "";
            clearIncoming();
        }

        private void clearIncoming() {
            incoming.clear();
            incomingVersion = "";
            incomingTotal = 0;
        }

        Update accept(Map<String, Object> page) {
            String version = CareerBoard.word((String) page.get("view"), 100);
            int start = Math.toIntExact(CoopNexCommandLedger.number(page, "cursor"));
            int total = Math.toIntExact(CoopNexCommandLedger.number(page, "total"));
            var rows = (List<?>) page.get("rows");
            if (start < 0 || start > total || rows.size() != Math.min(PAGE_SIZE, total - start) || start % PAGE_SIZE != 0)
                return Update.IGNORED;
            if (start != 0 && (start != incoming.size() || total != incomingTotal || !version.equals(incomingVersion))) return Update.IGNORED;

            // A malformed replacement page must not erase the previous partial view before it has been parsed.
            var cards = rows.stream().map(raw -> Card.parse(CoopNexCommandLedger.map(raw))).toList();
            if (start == 0) {
                clearIncoming();
                incomingVersion = version;
                incomingTotal = total;
            }
            incoming.addAll(cards);
            if (incoming.size() < total) return Update.MORE;
            if (!version.equals(digest(incoming))) {
                clearIncoming();
                return Update.BAD_DIGEST;
            }
            var complete = new Update(Status.COMPLETE, List.copyOf(incoming));
            completeVersion = version;
            clearIncoming();
            return complete;
        }
    }
}
