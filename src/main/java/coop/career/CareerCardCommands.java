package coop.career;

import coop.career.CareerBoard.Card;
import java.util.List;
import java.util.function.Predicate;

/** One ordered set of handlers for a bound host board; the first matching card owns the reply. */
record CareerCardCommands(List<Route> routes, Handler fallback) {
    CareerCardCommands { routes = List.copyOf(routes); }

    @FunctionalInterface
    interface Handler { String run(String owner, Card card, String choice); }

    record Route(Predicate<String> matches, Handler handler) {
        Route(String prefix, Handler handler) { this(id -> id.startsWith(prefix), handler); }
    }

    String run(String owner, Card card, String choice) {
        for (Route route : routes) {
            if (route.matches.test(card.id())) return route.handler.run(owner, card, choice);
        }
        return fallback.run(owner, card, choice);
    }
}
