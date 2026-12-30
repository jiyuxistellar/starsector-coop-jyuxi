package coop.combat;

/** Owns the pending native offer and the local confirmation for one battle entry. */
final class CoopBattleEntryState<D, O> implements AutoCloseable {
    private record InitialStart(String owner) {}
    record HeldPursuit<D, O>(D dialog, O option, Object nativeBattle) {}
    record Offer<D>(String battle, String target, D dialog, long renewedAt) {
        long window(CoopBattleTransition transition) {
            return transition != null && battle.equals(transition.battleId())
                    && transition.phase() == CoopBattleTransition.Phase.OFFERED
                    ? CoopBattleTransition.DEFAULT_JOIN_TIMEOUT_MILLIS
                    : CoopBattleTransition.DEFAULT_START_TIMEOUT_MILLIS;
        }
    }
    private record NativeAdmission<D>(D dialog, CoopBattleTransition transition, long generation) {}

    private InitialStart initialStart;
    private HeldPursuit<D, O> pursuit;
    private Offer<D> offer = new Offer<>("", "", null, 0L);
    private NativeAdmission<D> admission;
    private boolean closed;

    Offer<D> offer() { return offer; }

    void stageOffer(String battle, String target, D dialog, long now) {
        if (!closed) offer = new Offer<>(battle, target, dialog, now);
    }

    void bindOfferDialog(D dialog) {
        if (!offer.battle().isEmpty()) stageOffer(offer.battle(), offer.target(), dialog, offer.renewedAt());
    }

    void renewOffer(CoopBattleTransition transition, long now) {
        if (transition != null && offer.battle().equals(transition.battleId()))
            stageOffer(offer.battle(), offer.target(), offer.dialog(), now);
    }

    void clearOffer() {
        offer = new Offer<>("", "", null, 0L);
    }

    void requireInitialStart(String owner) {
        if (!closed) initialStart = new InitialStart(owner);
    }

    boolean initialStartRequired() { return initialStart != null; }
    String initialStartOwner() { return initialStart == null ? "" : initialStart.owner(); }
    void releaseInitialStart() { initialStart = null; }

    void holdPursuit(D dialog, O option, Object nativeBattle) {
        if (!closed) pursuit = new HeldPursuit<>(dialog, option, nativeBattle);
    }

    boolean holdsPursuit(D dialog) {
        return heldPursuit(dialog) != null;
    }

    HeldPursuit<D, O> heldPursuit(D dialog) {
        return dialog != null && pursuit != null && pursuit.dialog() == dialog ? pursuit : null;
    }

    /** Consume before native dispatch, which can synchronously reenter the bridge. */
    HeldPursuit<D, O> takePursuit(D dialog) {
        if (!holdsPursuit(dialog)) return null;
        var held = pursuit;
        pursuit = null;
        return held;
    }

    boolean approvedNativeDialog(D dialog, CoopBattleTransition transition, long generation) {
        return admission != null && admission.dialog() == dialog && admission.transition() == transition
                && admission.generation() == generation;
    }

    void approveNativeDialog(D dialog, CoopBattleTransition transition, long generation) {
        if (!closed && dialog != null && transition != null)
            admission = new NativeAdmission<>(dialog, transition, generation);
    }

    /** Cancellation evidence only. It cannot authorize dispatch on a new connection. */
    D originalAdmissionForAbort(CoopBattleTransition transition) {
        return admission != null && admission.transition() == transition
                && transition.phase() == CoopBattleTransition.Phase.ABORTED ? admission.dialog() : null;
    }

    void clearNativeApproval() {
        admission = null;
    }

    static boolean explicitInvitationDecline(String reason) {
        return switch (reason) {
            case "participant declined battle invitation",
                    "participant trading at market; automatic decline" -> true;
            default -> false;
        };
    }

    /** A session reset is reusable; none of these records owns a native resource. */
    void clear() {
        initialStart = null;
        pursuit = null;
        clearOffer();
        clearNativeApproval();
    }

    @Override public void close() {
        closed = true;
        clear();
    }
}
