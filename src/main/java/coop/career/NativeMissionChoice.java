package coop.career;

import coop.career.CareerBoard.Card;

/** A recognized native action can carry a null result; null from the handler means continue routing. */
@FunctionalInterface
interface NativeMissionChoice {
    record NativeReply(String text) {}
    NativeReply execute(String player, Card card, String choice);
}
