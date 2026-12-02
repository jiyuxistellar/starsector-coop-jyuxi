package coop.combat;

/** Stable wire values for shield presentation. These describe visuals only, never shield mechanics. */
public enum CoopShieldType {
    NONE, FRONT, OMNI, PHASE, UNKNOWN;

    public static CoopShieldType fromApiName(String value) {
        if (value == null || value.isBlank()) return UNKNOWN;
        try { return valueOf(value.trim().toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException ex) { return UNKNOWN; }
    }
}
