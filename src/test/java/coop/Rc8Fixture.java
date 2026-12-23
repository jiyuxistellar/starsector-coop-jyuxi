package coop;

/** Native names taken from the two RC8 distributions. Test setup only. */
public final class Rc8Fixture {
    private Rc8Fixture() {}
    private static final boolean WINDOWS = Rc8Fixture.class.getClassLoader()
            .getResource("com/fs/starfarer/campaign/rules/oOOO.class") != null;
    public static String name(String win, String linux) { return WINDOWS ? win : linux; }
    public static final String EXPRESSION = name("com.fs.starfarer.campaign.rules.oOOO","com.fs.starfarer.campaign.rules.A");
    public static String field(String win) {
        if (WINDOWS) return win;
        return switch (win) {
            case "ø00000" -> "float";
            case "Õ00000" -> "class";
            case "Ò00000" -> "new";
            case "void.String$if" -> "ØÒØO00";
            case "ÓOÓO00" -> "Object.String$null";
            default -> win;
        };
    }
}
