package coop.combat;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.econ.impl.OrbitalStation;
import com.fs.starfarer.api.util.Misc;
import coop.util.CoopLog;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;

/** Indexed campaign damage for one extant stock market station in a delegated native round. */
final class CoopStationAuthorityState {
    private static final int MAX_STATUSES = 128;
    private static final int MAX_WIRE = 96_000;
    private static final float ROUNDING = .00001f;

    record Module(String slot, String variant, float hull, boolean detached, boolean permanent) {
        Module {
            if (!slot.isEmpty()) identifier(slot);
            identifier(variant);
            unit(hull);
        }
    }

    record State(String target, String industry, String hull, float cr, List<Module> modules) {
        State {
            identifier(target);
            identifier(industry);
            identifier(hull);
            unit(cr);
            modules = List.copyOf(modules);
            if (!target.startsWith(CoopStationFleetIdentity.PREFIX) || modules.size() < 2
                    || modules.size() > MAX_STATUSES) throw new IllegalArgumentException("station roster");
            var slots = new HashSet<String>();
            for (int i = 0; i < modules.size(); i++) {
                var row = modules.get(i);
                if (!slots.add(row.slot()) || row.slot().isEmpty() != (i == 0))
                    throw new IllegalArgumentException("station slot identity");
            }
            var root = modules.get(0);
            if (root.detached() || root.permanent() || root.hull() <= 0)
                throw new IllegalArgumentException("station root must survive");
        }

        boolean sameLayout(State other) {
            if (!target.equals(other.target) || !industry.equals(other.industry)
                    || !hull.equals(other.hull) || modules.size() != other.modules.size()) return false;
            for (int i = 0; i < modules.size(); i++) {
                var a = modules.get(i);
                var b = other.modules.get(i);
                if (!a.slot().equals(b.slot()) || !a.variant().equals(b.variant())) return false;
            }
            return true;
        }

        boolean acceptsDamage(State after) {
            if (!sameLayout(after) || after.cr > cr + ROUNDING) return false;
            for (int i = 0; i < modules.size(); i++) {
                var before = modules.get(i);
                var returned = after.modules.get(i);
                // Native combat changes detached status. Permanent absence is industry configuration.
                if (returned.hull() > before.hull() + ROUNDING || before.detached() && !returned.detached()
                        || before.permanent() != returned.permanent()) return false;
            }
            return true;
        }

        String wire() {
            var fields = new ArrayList<>(List.of("1", target, industry, hull, Float.toString(cr)));
            for (var module : modules) {
                fields.add(module.slot());
                fields.add(module.variant());
                fields.add(Float.toString(module.hull()));
                fields.add(module.detached() ? "1" : "0");
                fields.add(module.permanent() ? "1" : "0");
            }
            return bounded(CoopCombatStringListCodec.pack(fields));
        }

        static State parse(String raw) {
            var fields = CoopCombatStringListCodec.unpack(bounded(raw));
            if (fields.size() < 15 || fields.size() > 5 + 5 * MAX_STATUSES
                    || fields.size() % 5 != 0 || !"1".equals(fields.get(0)))
                throw new IllegalArgumentException("station state version or size");
            var modules = new ArrayList<Module>();
            for (int i = 5; i < fields.size(); i += 5)
                modules.add(new Module(fields.get(i), fields.get(i + 1), Float.parseFloat(fields.get(i + 2)),
                        bit(fields.get(i + 3)), bit(fields.get(i + 4))));
            return new State(fields.get(1), fields.get(2), fields.get(3), Float.parseFloat(fields.get(4)), modules);
        }

        String fingerprint() {
            try {
                return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                        .digest(wire().getBytes(StandardCharsets.US_ASCII)));
            } catch (NoSuchAlgorithmException ex) {
                throw new IllegalStateException(ex);
            }
        }
    }

    record Receipt(String round, String lease, String baseline, State after) {
        Receipt {
            identifier(round);
            identifier(lease);
            if (!baseline.matches("[0-9a-f]{64}")) throw new IllegalArgumentException("station baseline digest");
        }

        String wire() {
            return bounded(CoopCombatStringListCodec.pack(List.of("1", round, lease, baseline, after.wire())));
        }

        static Receipt parse(String raw) {
            var fields = CoopCombatStringListCodec.unpack(bounded(raw));
            if (fields.size() != 5 || !"1".equals(fields.get(0)))
                throw new IllegalArgumentException("station receipt version");
            return new Receipt(fields.get(1), fields.get(2), fields.get(3), State.parse(fields.get(4)));
        }
    }

    record Anchor(MarketAPI market, OrbitalStation industry, CampaignFleetAPI fleet, FleetMemberAPI member,
                  State state) {
        boolean sameOriginal(Anchor other) {
            return other != null && market == other.market && industry == other.industry
                    && fleet == other.fleet && member == other.member;
        }

        boolean write(State desired) {
            if (!state.sameLayout(desired)) return false;
            if (state.equals(desired)) return true;
            try {
                paint(desired);
                if (desired.equals(read(state.target(), industry, member))) {
                    fleet.getFleetData().setSyncNeeded();
                    return true;
                }
            } catch (RuntimeException | LinkageError failure) {
                CoopLog.warn(CoopStationAuthorityState.class, "Coop could not set indexed station condition", failure);
            }
            try {
                paint(state);
            } catch (RuntimeException | LinkageError rollbackFailure) {
                CoopLog.warn(CoopStationAuthorityState.class, "Coop could not restore original station condition", rollbackFailure);
            }
            return false;
        }

        private void paint(State value) {
            member.getRepairTracker().setCR(value.cr());
            var status = member.getStatus();
            for (int i = 0; i < value.modules().size(); i++) {
                var module = value.modules().get(i);
                status.setHullFraction(i, module.hull());
                status.setDetached(i, module.detached());
                status.setPermaDetached(i, module.permanent());
            }
        }
    }

    private CoopStationAuthorityState() {}

    static Anchor read(SectorAPI sector, String target) {
        var fleet = CoopStationFleetIdentity.resolve(sector, target);
        if (fleet == null || fleet == sector.getPlayerFleet() || !fleet.isAlive() || fleet.isDespawning()
                || !target.equals(CoopStationFleetIdentity.id(fleet))) return null;
        var market = Misc.getStationMarket(fleet);
        var configured = Misc.getStationIndustry(market);
        if (configured == null || configured.getClass() != OrbitalStation.class) return null;
        var industry = (OrbitalStation) configured;
        var members = fleet.getFleetData().getMembersListCopy();
        if (members.size() != 1 || !members.get(0).isStation()) return null;
        var member = members.get(0);
        return new Anchor(market, industry, fleet, member, read(target, industry, member));
    }

    private static State read(String target, OrbitalStation industry, FleetMemberAPI member) {
        var status = member.getStatus();
        var variant = member.getVariant();
        var slots = variant.getModuleSlots();
        if (slots.isEmpty() || slots.size() + 1 != status.getNumStatuses() || slots.size() >= MAX_STATUSES)
            throw new IllegalArgumentException("station module roster changed");
        var modules = new ArrayList<Module>();
        modules.add(readModule(member, 0, "", variant.getHullVariantId()));
        for (int i = 0; i < slots.size(); i++) {
            String slot = slots.get(i);
            modules.add(readModule(member, i + 1, slot, variant.getModuleVariant(slot).getHullVariantId()));
        }
        return new State(target, industry.getId(), member.getHullId(), member.getRepairTracker().getCR(), modules);
    }

    private static Module readModule(FleetMemberAPI member, int index, String slot, String variant) {
        var status = member.getStatus();
        return new Module(slot, variant, status.getHullFraction(index), status.isDetached(index),
                status.isPermaDetached(index));
    }

    private static void unit(float value) {
        if (!Float.isFinite(value) || value < 0 || value > 1) throw new IllegalArgumentException("station condition");
    }

    private static void identifier(String value) {
        if (value == null || value.isBlank() || value.length() > 512)
            throw new IllegalArgumentException("station identity");
    }

    private static boolean bit(String value) {
        if ("1".equals(value)) return true;
        if ("0".equals(value)) return false;
        throw new IllegalArgumentException("station status flag");
    }

    private static String bounded(String value) {
        if (value == null || value.length() > MAX_WIRE) throw new IllegalArgumentException("station wire size");
        return value;
    }
}
