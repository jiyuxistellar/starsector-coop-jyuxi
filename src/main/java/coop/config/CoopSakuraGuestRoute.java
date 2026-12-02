package coop.config;

/** Process-local presentation hint for exactly the endpoint selected by the guest launcher. */
public final class CoopSakuraGuestRoute {
    public static final String ENV = "COOP_SAKURA_GUEST_ENDPOINT";
    private CoopSakuraGuestRoute() {}
    public static String endpoint(String host, int port) {
        return port + "@" + host;
    }
}
