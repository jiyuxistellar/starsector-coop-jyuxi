package coop.fleet;

import java.nio.BufferOverflowException;
import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** The actual condition of one identified hull, with no Java object serialization. */
public record CoopHullCondition(String memberId, String hullId, String baseHullId, float crew,
                                float marines, Readiness readiness, DamageRandom damageRandom, List<Section> sections) {
    public static final int MAX_WIRE_LENGTH = 22_400;
    static final int MAX_SECTIONS = 32;
    static final int MAX_DIMENSION = 128;
    static final int MAX_CELLS = 4_000;
    private static final int MAX_AMMO = 192;
    private static final int MAX_EVENTS = 64;
    private static final int WIRE_VERSION = 1;
    private static final int MAX_WIRE_BYTES = MAX_WIRE_LENGTH * 3 / 4;

    public CoopHullCondition {
        identifier(memberId);
        identifier(hullId);
        identifier(baseHullId);
        nonnegative(crew);
        nonnegative(marines);
        Objects.requireNonNull(readiness, "readiness");
        require(sections.size() > 0 && sections.size() <= MAX_SECTIONS, "section count");
        sections = List.copyOf(sections);
        var slots = new LinkedHashSet<String>();
        int cells = 0;
        for (int index = 0; index < sections.size(); index++) {
            Section section = sections.get(index);
            require((index == 0) == (section.expectedSlot == null) && slots.add(section.expectedSlot), "section order");
            if (section.armor != null) cells += section.armor.size();
        }
        require(cells <= MAX_CELLS, "armor cell count");
    }

    /** Null armor and null flags are meaningful native states. Armor is in width-first order. */
    public record Section(String expectedSlot, String moduleHullId, String nativeSlot, float hullFraction, float hullDamage,
                          float armorDamage, Boolean detached, Boolean permanentlyDetached, Boolean inactive,
                          int width, int height, List<Float> armor, Map<String, Integer> ammo) {
        public Section {
            if (expectedSlot != null) {
                identifier(expectedSlot);
                identifier(moduleHullId);
            } else {
                require(moduleHullId == null, "main hull module identity");
            }
            require(nativeSlot == null || nativeSlot.equals(expectedSlot), "native module slot");
            fraction(hullFraction);
            finite(hullDamage);
            finite(armorDamage);
            cellCount(width, height);
            if (armor != null) {
                require(width >= 4 && height >= 4 && armor.size() == width * height, "armor grid shape");
                armor = List.copyOf(armor);
                armor.forEach(CoopHullCondition::fraction);
            }
            if (ammo != null) {
                require(ammo.size() <= MAX_AMMO, "ammo count");
                ammo = Collections.unmodifiableMap(new LinkedHashMap<>(ammo));
                ammo.forEach((slot, amount) -> {
                    identifier(slot);
                    require(amount >= 0, "ammo quantity");
                });
            }
        }
    }

    /** A null event list is preserved separately from an initialized empty list. */
    public record Readiness(float baseCR, float priorMothballCR, Float overrideCR, float recoveryRate,
                            float decreaseRate, boolean suspended, boolean mothballed, boolean crashMothballed,
                            boolean losingCR, List<CrEvent> supplyLoss, List<CrEvent> recent) {
        public Readiness {
            finite(baseCR);
            finite(priorMothballCR);
            if (overrideCR != null) finite(overrideCR);
            finite(recoveryRate);
            finite(decreaseRate);
            supplyLoss = copyEvents(supplyLoss);
            recent = copyEvents(recent);
        }
    }

    public record CrEvent(float amount, float elapsed, String text, String id) {
        public CrEvent {
            finite(amount);
            nonnegative(elapsed);
            require(text == null || text.length() <= 1_000, "CR event text length");
            require(id == null || id.length() <= 180, "CR event identifier length");
        }
    }

    /** State of the tracked stock-compatible salvage generator for a live, newly recovered ship. */
    public record DamageRandom(long seed, Double cachedGaussian) {
        public DamageRandom {
            require(seed >= 0 && seed < (1L << 48), "damage random state");
            require(cachedGaussian == null || Double.isFinite(cachedGaussian), "damage random Gaussian");
        }
    }

    public String encode() {
        var out = ByteBuffer.allocate(MAX_WIRE_BYTES);
        try {
            out.put((byte) WIRE_VERSION);
            writeString(out, memberId);
            writeString(out, hullId);
            writeString(out, baseHullId);
            out.putFloat(crew).putFloat(marines);
            writeReadiness(out, readiness);
            writeRandom(out, damageRandom);
            out.put((byte) sections.size());
            for (Section section : sections) writeSection(out, section);
        } catch (BufferOverflowException e) {
            throw new IllegalArgumentException("hull condition wire length", e);
        }
        return Base64.getUrlEncoder().withoutPadding().encodeToString(Arrays.copyOf(out.array(), out.position()));
    }

    public static Optional<CoopHullCondition> decode(String wire) {
        if (wire == null || wire.isEmpty() || wire.length() > MAX_WIRE_LENGTH) return Optional.empty();
        try {
            var in = ByteBuffer.wrap(Base64.getUrlDecoder().decode(wire));
            require(in.get() == WIRE_VERSION, "hull condition version");
            String memberId = readString(in);
            String hullId = readString(in);
            String baseHullId = readString(in);
            float crew = in.getFloat();
            float marines = in.getFloat();
            Readiness readiness = readReadiness(in);
            DamageRandom random = readRandom(in);
            int count = in.get();
            require(count > 0 && count <= MAX_SECTIONS, "section count");
            var sections = new ArrayList<Section>(count);
            for (int index = 0; index < count; index++) sections.add(readSection(in));
            require(!in.hasRemaining(), "trailing hull condition bytes");
            var condition = new CoopHullCondition(memberId, hullId, baseHullId, crew, marines, readiness, random, sections);
            return condition.encode().equals(wire) ? Optional.of(condition) : Optional.empty();
        } catch (BufferUnderflowException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    private static void writeReadiness(ByteBuffer out, Readiness state) {
        out.putFloat(state.baseCR);
        out.putFloat(state.priorMothballCR);
        putBoolean(out, state.overrideCR != null);
        if (state.overrideCR != null) out.putFloat(state.overrideCR);
        out.putFloat(state.recoveryRate);
        out.putFloat(state.decreaseRate);
        putBoolean(out, state.suspended);
        putBoolean(out, state.mothballed);
        putBoolean(out, state.crashMothballed);
        putBoolean(out, state.losingCR);
        writeEvents(out, state.supplyLoss);
        writeEvents(out, state.recent);
    }

    private static Readiness readReadiness(ByteBuffer in) {
        return new Readiness(in.getFloat(), in.getFloat(), getBoolean(in) ? in.getFloat() : null,
                in.getFloat(), in.getFloat(), getBoolean(in), getBoolean(in), getBoolean(in),
                getBoolean(in), readEvents(in), readEvents(in));
    }

    private static void writeRandom(ByteBuffer out, DamageRandom state) {
        putBoolean(out, state != null);
        if (state == null) return;
        out.putLong(state.seed);
        putBoolean(out, state.cachedGaussian != null);
        if (state.cachedGaussian != null) out.putDouble(state.cachedGaussian);
    }

    private static DamageRandom readRandom(ByteBuffer in) {
        if (!getBoolean(in)) return null;
        return new DamageRandom(in.getLong(), getBoolean(in) ? in.getDouble() : null);
    }

    private static void writeSection(ByteBuffer out, Section section) {
        writeText(out, section.expectedSlot);
        writeText(out, section.moduleHullId);
        writeText(out, section.nativeSlot);
        out.putFloat(section.hullFraction);
        out.putFloat(section.hullDamage);
        out.putFloat(section.armorDamage);
        writeFlag(out, section.detached);
        writeFlag(out, section.permanentlyDetached);
        writeFlag(out, section.inactive);
        out.putShort((short) section.width);
        out.putShort((short) section.height);
        putBoolean(out, section.armor != null);
        if (section.armor != null) for (float cell : section.armor) out.putFloat(cell);
        out.putShort((short) (section.ammo == null ? -1 : section.ammo.size()));
        if (section.ammo != null) {
            for (var shot : section.ammo.entrySet()) {
                writeString(out, shot.getKey());
                out.putInt(shot.getValue());
            }
        }
    }

    private static Section readSection(ByteBuffer in) {
        String expected = readText(in);
        String moduleHull = readText(in);
        String slot = readText(in);
        float hull = in.getFloat();
        float hullDamage = in.getFloat();
        float armorDamage = in.getFloat();
        Boolean detached = readFlag(in);
        Boolean permanent = readFlag(in);
        Boolean inactive = readFlag(in);
        int width = Short.toUnsignedInt(in.getShort());
        int height = Short.toUnsignedInt(in.getShort());
        int count = cellCount(width, height);
        List<Float> armor = null;
        if (getBoolean(in)) {
            require(count <= in.remaining() / Float.BYTES, "truncated armor cells");
            armor = new ArrayList<>(count);
            for (int index = 0; index < count; index++) armor.add(in.getFloat());
        }
        int ammoCount = in.getShort();
        require(ammoCount >= -1 && ammoCount <= MAX_AMMO, "ammo count");
        Map<String, Integer> ammo = null;
        if (ammoCount >= 0) {
            ammo = new LinkedHashMap<>();
            for (int index = 0; index < ammoCount; index++) {
                require(ammo.put(readString(in), in.getInt()) == null, "duplicate ammo slot");
            }
        }
        return new Section(expected, moduleHull, slot, hull, hullDamage, armorDamage, detached, permanent, inactive,
                width, height, armor, ammo);
    }

    private static List<CrEvent> copyEvents(List<CrEvent> list) {
        if (list == null) return null;
        require(list.size() <= MAX_EVENTS, "CR event count");
        return List.copyOf(list);
    }

    private static void writeEvents(ByteBuffer out, List<CrEvent> events) {
        out.put((byte) (events == null ? -1 : events.size()));
        if (events == null) return;
        for (CrEvent event : events) {
            out.putFloat(event.amount);
            out.putFloat(event.elapsed);
            writeText(out, event.text);
            writeText(out, event.id);
        }
    }

    private static List<CrEvent> readEvents(ByteBuffer in) {
        int count = in.get();
        require(count >= -1 && count <= MAX_EVENTS, "CR event count");
        if (count == -1) return null;
        var events = new ArrayList<CrEvent>(count);
        for (int index = 0; index < count; index++) {
            events.add(new CrEvent(in.getFloat(), in.getFloat(), readText(in), readText(in)));
        }
        return events;
    }

    private static void writeText(ByteBuffer out, String value) {
        putBoolean(out, value != null);
        if (value != null) writeString(out, value);
    }

    private static String readText(ByteBuffer in) {
        return getBoolean(in) ? readString(in) : null;
    }

    private static void writeString(ByteBuffer out, String value) {
        out.putShort((short) value.length());
        for (int index = 0; index < value.length(); index++) out.putChar(value.charAt(index));
    }

    private static String readString(ByteBuffer in) {
        int count = Short.toUnsignedInt(in.getShort());
        require(count <= 1_000 && count <= in.remaining() / Character.BYTES, "hull condition string length");
        var text = new StringBuilder(count);
        for (int index = 0; index < count; index++) text.append(in.getChar());
        return text.toString();
    }

    private static void putBoolean(ByteBuffer out, boolean value) {
        out.put((byte) (value ? 1 : 0));
    }

    private static boolean getBoolean(ByteBuffer in) {
        int value = in.get();
        require(value == 0 || value == 1, "hull condition boolean");
        return value == 1;
    }

    private static void writeFlag(ByteBuffer out, Boolean flag) {
        out.put((byte) (flag == null ? -1 : flag ? 1 : 0));
    }

    private static Boolean readFlag(ByteBuffer in) {
        return switch (in.get()) {
            case -1 -> null;
            case 0 -> Boolean.FALSE;
            case 1 -> Boolean.TRUE;
            default -> throw new IllegalArgumentException("hull condition flag");
        };
    }

    static int cellCount(int width, int height) {
        require(width >= 0 && height >= 0 && width <= MAX_DIMENSION && height <= MAX_DIMENSION
                && width * height <= MAX_CELLS, "armor dimensions");
        return width * height;
    }

    private static void identifier(String id) {
        require(id != null && !id.isBlank() && id.length() <= 180 && id.chars().noneMatch(Character::isISOControl),
                "hull condition identifier");
    }

    private static void fraction(float value) {
        require(value >= 0 && value <= 1, "hull condition fraction");
    }

    private static void nonnegative(float value) {
        finite(value);
        require(value >= 0, "negative hull condition amount");
    }

    private static void finite(float value) {
        require(Float.isFinite(value), "nonfinite hull condition amount");
    }

    private static void require(boolean condition, String problem) {
        if (!condition) throw new IllegalArgumentException(problem);
    }
}
