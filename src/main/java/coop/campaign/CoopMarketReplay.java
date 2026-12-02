package coop.campaign;

/** A complete replay scope shared by native campaign adapters; no coordinator implementation dependency. */
interface CoopMarketReplay {
    boolean isReplaying();
    void begin();
    void end();
}
