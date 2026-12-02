package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.PersonImportance;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.campaign.Relationship;
import com.fs.starfarer.campaign.fleet.FleetMember;
import com.fs.starfarer.campaign.rules.Memory;
import com.fs.starfarer.rpg.Person;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/** Reads the native captain field that follows a detached hull through stock AddShipToOtherFleet. */
public final class CoopNativeHullCaptain {
    public static final int MAX_WIRE_LENGTH = 6_000;

    public enum Kind { DEFAULT, STOCK_PROFILE, SOURCE_OFFICER, SOURCE_PLAYER }

    /** The caller resolves aliases in the authenticated source player's character or officer roster. */
    public record Alias(Kind kind, String personId) {
        public Alias {
            require(kind == Kind.SOURCE_OFFICER || kind == Kind.SOURCE_PLAYER, "captain alias kind");
            id(personId);
        }
    }

    public record Snapshot(String memberId, Kind kind, String personId, Profile profile) {
        public Snapshot {
            id(memberId);
            Objects.requireNonNull(kind, "captain kind");
            if (kind == Kind.DEFAULT) require(personId.isEmpty(), "default captain id");
            else id(personId);
            require((kind == Kind.STOCK_PROFILE) == (profile != null), "captain profile mode");
            if (profile != null) require(personId.equals(profile.person.personId()), "captain profile id");
        }

        public String encode() {
            String raw = line("1", memberId, kind.name(), personId, profile == null ? "" : profile.encode());
            require(raw.length() <= MAX_WIRE_LENGTH, "captain wire length");
            return raw;
        }

        public static Optional<Snapshot> decode(String raw) {
            if (raw == null || raw.isEmpty() || raw.length() > MAX_WIRE_LENGTH) return Optional.empty();
            try {
                var fields = fields(raw, 5);
                require(fields.get(0).equals("1"), "captain wire version");
                var snapshot = new Snapshot(fields.get(1), Kind.valueOf(fields.get(2)), fields.get(3),
                        fields.get(4).isEmpty() ? null : Profile.decode(fields.get(4)));
                return raw.equals(snapshot.encode()) ? Optional.of(snapshot) : Optional.empty();
            } catch (IllegalArgumentException e) {
                return Optional.empty();
            }
        }
    }

    /** The ship's pilot state for another process. Source ownership is still proved by the alias. */
    public record BattleProfile(Kind kind, CoopPersonDetail person, boolean advanced) {
        public BattleProfile {
            require(kind == Kind.SOURCE_PLAYER || kind == Kind.SOURCE_OFFICER, "battle captain source");
            require(person.role() == CoopPersonDetail.Role.OFFICER && person.hiringBonus() == 0 && person.salary() == 0
                    && person.adminTier() == 0 && person.timeRemainingDays() == 0f && person.xp() == 0, "battle captain stats");
            id(person.personId());
            text(person.first(), 300);
            text(person.last(), 300);
            id(person.portraitSprite());
            id(person.personalityId());
            id(person.factionId());
            id(person.rankId());
            id(person.postId());
            FullName.Gender.valueOf(person.gender());
            require(person.level() >= 0 && person.skills().size() <= 160, "battle captain skill count");
            person.skills().forEach(CoopNativeHullCaptain::level);
        }

        public String encode() {
            var raw = line("1", kind.name(), person.encode(), Boolean.toString(advanced));
            require(raw.length() <= MAX_WIRE_LENGTH, "battle captain wire length");
            return raw;
        }

        public static BattleProfile decode(String raw) {
            require(raw != null && raw.length() <= MAX_WIRE_LENGTH, "battle captain wire length");
            var data = fields(raw, 4);
            require(data.get(0).equals("1"), "battle captain wire version");
            var result = new BattleProfile(Kind.valueOf(data.get(1)), CoopPersonDetail.decode(data.get(2)), bool(data.get(3)));
            require(raw.equals(result.encode()), "noncanonical battle captain");
            return result;
        }

        public boolean describes(Snapshot alias) {
            return alias != null && alias.kind == kind && alias.personId.equals(person.personId());
        }
    }

    public record Profile(CoopPersonDetail person, String aiCore, PersonImportance importance, float contactWeight,
                          boolean advanced, int points, long bonusXp, long deferredXp, int storyPoints,
                          List<String> tags, Map<String, Float> aptitudes, List<MemoryEntry> memory) {
        public Profile {
            require(person.role() == CoopPersonDetail.Role.OFFICER && person.hiringBonus() == 0 && person.salary() == 0
                    && person.adminTier() == 0 && person.timeRemainingDays() == 0f, "captain stock profile kind");
            id(person.personId());
            text(person.first(), 300);
            text(person.last(), 300);
            id(person.portraitSprite());
            id(person.personalityId());
            id(person.rankId());
            id(person.postId());
            id(person.factionId());
            FullName.Gender.valueOf(person.gender());
            require(person.level() >= 0 && person.xp() >= 0 && person.skills().size() <= 160, "captain profile stats");
            person.skills().forEach(CoopNativeHullCaptain::level);
            if (!aiCore.isEmpty()) id(aiCore);
            Objects.requireNonNull(importance, "captain importance");
            require(Float.isFinite(contactWeight), "captain contact weight");
            require(tags.size() <= 48 && aptitudes.size() <= 32 && memory.size() <= 32, "captain profile field count");
            tags = tags.stream().peek(CoopNativeHullCaptain::id).distinct().sorted().toList();
            aptitudes.forEach(CoopNativeHullCaptain::level);
            aptitudes = Map.copyOf(aptitudes);
            memory = List.copyOf(memory);
            require(memory.stream().map(MemoryEntry::key).distinct().count() == memory.size(), "duplicate captain memory key");
        }

        private String encode() {
            String levels = CoopShipDetail.joinMap(new java.util.TreeMap<>(formatLevels(aptitudes)));
            return line(person.encode(), aiCore, importance.name(), Float.toString(contactWeight), Boolean.toString(advanced),
                    Integer.toString(points), Long.toString(bonusXp), Long.toString(deferredXp), Integer.toString(storyPoints),
                    String.join("\n", tags), levels, String.join("\n", memory.stream().map(MemoryEntry::encode).toList()));
        }

        private static Profile decode(String raw) {
            var fields = fields(raw, 12);
            var levels = new LinkedHashMap<String, Float>();
            CoopShipDetail.splitMap(fields.get(10)).forEach((key, value) -> levels.put(key, Float.parseFloat(value)));
            var flags = rows(fields.get(11)).stream().map(MemoryEntry::decode).toList();
            return new Profile(CoopPersonDetail.decode(fields.get(0)), fields.get(1), PersonImportance.valueOf(fields.get(2)),
                    Float.parseFloat(fields.get(3)), bool(fields.get(4)), Integer.parseInt(fields.get(5)),
                    Long.parseLong(fields.get(6)), Long.parseLong(fields.get(7)), Integer.parseInt(fields.get(8)),
                    rows(fields.get(9)), levels, flags);
        }
    }

    /** Preserves primitive officer memory and its remaining lifespan. Reference-valued memory requires an alias. */
    public record MemoryEntry(String key, String type, String encodedValue, float expiry) {
        public MemoryEntry {
            id(key);
            text(encodedValue, 400);
            require(Float.isFinite(expiry) && (expiry == -1f || expiry >= 0f), "captain memory expiry");
            memoryValue(type, encodedValue);
        }

        private static MemoryEntry capture(Memory memory, String key) {
            require(memory.getRequired(key).isEmpty(), "captain memory has event dependencies");
            Object value = memory.get(key);
            require(value instanceof String || value instanceof Boolean || value instanceof Integer
                    || value instanceof Long || value instanceof Float || value instanceof Double, "captain memory has a reference");
            return new MemoryEntry(key, value.getClass().getSimpleName(), value.toString(), memory.getExpire(key));
        }

        private String encode() { return line(key, type, encodedValue, Float.toString(expiry)); }

        private static MemoryEntry decode(String raw) {
            var fields = fields(raw, 4);
            return new MemoryEntry(fields.get(0), fields.get(1), fields.get(2), Float.parseFloat(fields.get(3)));
        }
    }

    private CoopNativeHullCaptain() {}

    /** Player and OfficerData aliases are compared by object identity, never by display names. */
    public static Snapshot capture(FleetMemberAPI api, FleetDataAPI owner, PersonAPI player) {
        FleetMember member = nativeMember(api);
        require(owner != null && member.getFleetData() == owner && player != null, "captain source ownership");
        var person = stored(member);
        if (person == null) return new Snapshot(member.getId(), Kind.DEFAULT, "", null);
        if (person == player || person.isPlayer()) {
            require(person == player, "captain belongs to another player");
            return new Snapshot(member.getId(), Kind.SOURCE_PLAYER, person.getId(), null);
        }
        var officer = owner.getOfficerData(person);
        long sameId = owner.getOfficersCopy().stream().filter(entry -> entry.getPerson() != null
                && Objects.equals(person.getId(), entry.getPerson().getId())).count();
        if (officer != null) {
            require(officer.getPerson() == person && sameId == 1 && person.getFleet() == owner.getFleet(), "ambiguous captain officer alias");
            return new Snapshot(member.getId(), Kind.SOURCE_OFFICER, person.getId(), null);
        }
        require(sameId == 0 && !Objects.equals(player.getId(), person.getId()), "captain id is a different source person");
        var result = new Snapshot(member.getId(), Kind.STOCK_PROFILE, person.getId(), profile(person));
        result.encode();
        return result;
    }

    public static boolean matchesSource(FleetMemberAPI candidate, FleetDataAPI owner, PersonAPI player, Snapshot expected) {
        try {
            return expected != null && capture(candidate, owner, player).encode().equals(expected.encode());
        } catch (IllegalArgumentException | IllegalStateException e) {
            return false;
        }
    }

    /** Checks the exact local actor alias without invoking the stock flagship-aware captain getter. */
    public static boolean matchesOwnerAlias(FleetMemberAPI candidate, Snapshot expected, SectorAPI source) {
        try {
            var member = nativeMember(candidate);
            var original = ownerAlias(expected, source);
            return original != null && expected.memberId.equals(member.getId()) && stored(member) == original;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    public static BattleProfile captureBattleProfile(FleetMemberAPI ship, Snapshot alias, SectorAPI source) {
        require(matchesOwnerAlias(ship, alias, source), "battle captain does not belong to the owner");
        var captain = stored(nativeMember(ship));
        var profile = new BattleProfile(alias.kind, battleDetails(captain, alias.personId), captain.isAdvanced());
        profile.encode();
        return profile;
    }

    /** Builds a pilot on a detached battle candidate, outside both players' campaign rosters. */
    public static boolean installBattleCaptain(FleetMemberAPI candidate, Snapshot alias, BattleProfile profile) {
        var member = nativeMember(candidate);
        if (member.getFleetData() != null || !profile.describes(alias) || !alias.memberId.equals(member.getId())) return false;
        var pilot = new BattleCaptain(profile);
        if (!matchesBattleProfile(pilot, alias, profile)) return false;
        member.setCaptain(pilot, false);
        member.setStatUpdateNeeded(true);
        return stored(member) == pilot;
    }

    public static boolean matchesBattleCaptain(FleetMemberAPI candidate, Snapshot alias, BattleProfile profile) {
        var member = nativeMember(candidate);
        return profile.describes(alias) && alias.memberId.equals(member.getId()) && !member.isFlagship()
                && stored(member) instanceof BattleCaptain pilot && matchesBattleProfile(pilot, alias, profile);
    }

    private static boolean matchesBattleProfile(BattleCaptain pilot, Snapshot alias, BattleProfile profile) {
        return pilot.source.equals(alias.personId) && pilot.kind == alias.kind
                && pilot.getPersonalityAPI() != null && profile.person.personalityId().equals(pilot.getPersonalityAPI().getId())
                && pilot.getFleet() == null && pilot.getMarket() == null && pilot.getStats().getFleet() == null
                && !pilot.getStats().isPlayerStats() && pilot.isAdvanced() == profile.advanced
                && battleDetails(pilot, alias.personId).equals(profile.person);
    }

    private static CoopPersonDetail battleDetails(Person captain, String sourceId) {
        var name = captain.getName();
        return new CoopPersonDetail(sourceId, name.getFirst(), name.getLast(), name.getGender().name(),
                captain.getPortraitSprite(), (String) nativeFields().personality.get(captain), captain.getRankId(),
                captain.getPostId(), (String) nativeFields().faction.get(captain), captain.getStats().getLevel(), 0,
                CoopPersonDetail.Role.OFFICER, 0, 0, 0, 0f, CoopMarketPeople.capturePersonSkills(captain));
    }

    private static final class BattleCaptain extends Person {
        private final String source;
        private final Kind kind;

        BattleCaptain(BattleProfile profile) {
            super(profile.person.personalityId());
            source = profile.person.personId();
            kind = profile.kind;
            CoopMarketPeople.populatePerson(this, profile.person);
            setAdvanced(profile.advanced);
        }

        // RC8 saves the personality id and resolves its transient spec in Person's package-local
        // readResolve. XStream does not inherit that hook for a subclass in another package.
        private Object readResolve() {
            setPersonality((String) nativeFields().personality.get(this));
            return this;
        }

        // Cybernetic Augmentation reads this on a ship. The native CharacterStats object still
        // belongs only to this pilot, so player-only campaign effects cannot target this process's actor.
        @Override public boolean isPlayer() {
            return kind == Kind.SOURCE_PLAYER;
        }
    }

    /** RC8 FleetMember.writeReplace prunes this exact class of raw captain during native saves. */
    public static boolean ownerAliasWillBePruned(FleetMemberAPI candidate, Snapshot expected, SectorAPI source) {
        if (!matchesOwnerAlias(candidate, expected, source)) return false;
        var person = stored(nativeMember(candidate));
        var personality = person.getPersonalityAPI();
        return personality != null && "steady".equals(personality.getId()) && person.getName().getFirst().isEmpty()
                && person.getName().getLast().isEmpty() && person.getStats().getLevel() <= 1;
    }

    /** Rebinds a deliberately recorded native save omission on the owner's exact object. */
    public static boolean restorePrunedOwnerAlias(FleetMemberAPI candidate, Snapshot expected, SectorAPI source) {
        try {
            var member = nativeMember(candidate);
            var original = ownerAlias(expected, source);
            if (original == null || !expected.memberId.equals(member.getId())) return false;
            var raw = stored(member);
            if (raw == original) return true;
            var roster = member.getFleetData();
            if (roster == null || raw != null && !isAttachedDefault(raw, roster)) return false;
            member.setCaptain(original, false);
            member.setStatUpdateNeeded(true);
            return stored(member) == original;
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    /** Repairs the authenticated owner's own detached original before cancelled custody can return it. */
    public static boolean restoreOwner(FleetMemberAPI detached, Snapshot expected, SectorAPI ownerSector) {
        try {
            var member = nativeMember(detached);
            if (ownerSector == null || ownerSector != Global.getSector() || expected == null
                    || !expected.memberId.equals(member.getId()) || member.getFleetData() != null) return false;
            var fleet = ownerSector.getPlayerFleet();
            var player = ownerSector.getPlayerPerson();
            if (fleet == null || fleet.getFleetData() == null || fleet.getFleetData().getFleet() != fleet || player == null) return false;
            return switch (expected.kind) {
                case DEFAULT, STOCK_PROFILE -> {
                    if (!matches(member, expected, null)) install(member, expected, null);
                    yield matches(member, expected, null);
                }
                case SOURCE_PLAYER, SOURCE_OFFICER -> {
                    var original = ownerAlias(expected, ownerSector);
                    if (original == null) yield false;
                    if (stored(member) != original) {
                        member.setCaptain(original, false);
                        member.setStatUpdateNeeded(true);
                    }
                    yield stored(member) == original;
                }
            };
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    private static PersonAPI ownerAlias(Snapshot expected, SectorAPI source) {
        if (source == null || source != Global.getSector() || expected == null) return null;
        var fleet = source.getPlayerFleet();
        var player = source.getPlayerPerson();
        if (fleet == null || fleet.getFleetData() == null || fleet.getFleetData().getFleet() != fleet || player == null)
            return null;
        var original = switch (expected.kind) {
            case SOURCE_PLAYER -> player;
            case SOURCE_OFFICER -> rosterOfficer(fleet, player, expected.personId);
            default -> null;
        };
        return original != null && original.getClass() == Person.class && expected.personId.equals(original.getId())
                ? original : null;
    }

    private static PersonAPI rosterOfficer(CampaignFleetAPI fleet, PersonAPI player, String id) {
        FleetDataAPI data = fleet.getFleetData();
        PersonAPI original = null;
        for (var entry : data.getOfficersCopy()) {
            var person = entry.getPerson();
            if (person == null || !id.equals(person.getId())) continue;
            if (original != null || person == player || person.isPlayer() || person.getFleet() != fleet
                    || data.getOfficerData(person) != entry) return null;
            original = person;
        }
        return original;
    }

    /** Installs a profile on a detached candidate or resolves an authenticated actor-scoped reference. */
    public static void install(FleetMemberAPI candidate, Snapshot expected, Function<Alias, PersonAPI> resolveAlias) {
        FleetMember member = nativeMember(candidate);
        require(member.getFleetData() == null && expected.memberId.equals(member.getId()), "captain receiving hull identity");
        expected.encode();
        Person person = switch (expected.kind) {
            case DEFAULT -> null; // Native attach will construct a receiving-faction default.
            case STOCK_PROFILE -> rebuild(expected.profile);
            case SOURCE_OFFICER, SOURCE_PLAYER -> resolve(expected, resolveAlias);
        };
        member.setCaptain(person, false);
        member.setStatUpdateNeeded(true);
        if (stored(member) != person) throw new IllegalStateException("native captain failed readback");
    }

    /** Immediate receiver readback. The verifier never calls the flagship-aware, lazy native getCaptain(). */
    public static boolean matches(FleetMemberAPI candidate, Snapshot expected, Function<Alias, PersonAPI> resolveAlias) {
        try {
            var member = nativeMember(candidate);
            if (expected == null || !expected.memberId.equals(member.getId())) return false;
            var data = member.getFleetData();
            if (data != null && member.isFlagship()) return false;
            var current = stored(member);
            if (current != null && isLocalPlayer(current)) return false;
            return switch (expected.kind) {
                case DEFAULT -> data == null ? current == null : isAttachedDefault(current, data);
                case STOCK_PROFILE -> current != null && expected.profile.encode().equals(profile(current).encode());
                case SOURCE_OFFICER, SOURCE_PLAYER -> current != null && current == resolve(expected, resolveAlias);
            };
        } catch (RuntimeException | LinkageError e) {
            return false;
        }
    }

    private static Person resolve(Snapshot expected, Function<Alias, PersonAPI> resolveAlias) {
        require(resolveAlias != null, "captain requires authenticated source alias");
        PersonAPI person = resolveAlias.apply(new Alias(expected.kind, expected.personId));
        require(person != null && person.getClass() == Person.class && expected.personId.equals(person.getId())
                && !isLocalPlayer(person), "captain source alias unavailable");
        return (Person) person;
    }

    private static boolean isLocalPlayer(PersonAPI person) {
        var sector = Global.getSector();
        return person.isPlayer() || sector != null && person == sector.getPlayerPerson();
    }

    private static boolean isAttachedDefault(Person captain, FleetDataAPI recipient) {
        if (captain == null || !captain.isDefault() || recipient.getOfficerData(captain) != null) return false;
        var fleet = recipient.getFleet();
        String faction = fleet == null ? Factions.NEUTRAL : fleet.getFaction().getId();
        var state = profile(captain);
        var person = state.person;
        return person.personId().startsWith("p_") && person.first().isEmpty() && person.last().isEmpty()
                && FullName.Gender.ANY.name().equals(person.gender()) && "steady".equals(person.personalityId())
                && Ranks.SPACE_COMMANDER.equals(person.rankId()) && Ranks.POST_FLEET_COMMANDER.equals(person.postId())
                && faction.equals(person.factionId()) && person.level() == 1 && person.xp() == 0 && person.skills().isEmpty()
                && state.aiCore.isEmpty() && state.importance == PersonImportance.MEDIUM && state.contactWeight == 1f
                && !state.advanced && state.points == 0 && state.bonusXp == 0 && state.deferredXp == 0 && state.storyPoints == 0
                && state.tags.isEmpty() && state.aptitudes.isEmpty() && state.memory.isEmpty();
    }

    private static Profile profile(Person person) {
        var fields = nativeFields();
        require(person.getMarket() == null && person.getFleet() == null && person.getStats().getFleet() == null
                && fields.relationship.get(person) == null && fields.voiceOverride.get(person) == null
                && (int) fields.contactReasons.get(person) == 0 && !person.getStats().isSkipRefresh(), "captain has external campaign state");
        var name = person.getName();
        var stats = person.getStats();
        var detail = new CoopPersonDetail(person.getId(), name.getFirst(), name.getLast(), name.getGender().name(),
                person.getPortraitSprite(), (String) fields.personality.get(person), person.getRankId(), person.getPostId(),
                (String) fields.faction.get(person), stats.getLevel(), stats.getXP(), CoopPersonDetail.Role.OFFICER,
                0, 0, 0, 0f, CoopMarketPeople.capturePersonSkills(person));
        var aptitudes = new LinkedHashMap<String, Float>();
        for (String aptitude : Global.getSettings().getAptitudeIds()) {
            float level = stats.getAptitudeLevel(aptitude);
            if (level != 0f) aptitudes.put(aptitude, level);
        }
        var memory = (Memory) fields.memory.get(person);
        require(memory == null || memory.getKeys().size() <= 32, "captain memory count");
        var entries = memory == null ? List.<MemoryEntry>of() : memory.getKeys().stream().map(key -> MemoryEntry.capture(memory, key)).toList();
        return new Profile(detail, Objects.toString(person.getAICoreId(), ""), person.getImportance(), person.getContactWeight(),
                person.isAdvanced(), stats.getPoints(), stats.getBonusXp(), stats.getDeferredBonusXp(), stats.getStoryPoints(),
                new ArrayList<>(person.getTags()), aptitudes, entries);
    }

    private static Person rebuild(Profile state) {
        var api = CoopMarketPeople.createPerson(state.person);
        require(api.getClass() == Person.class, "unsupported captain factory");
        var person = (Person) api;
        if (!state.aiCore.isEmpty()) person.setAICoreId(state.aiCore);
        person.setImportance(state.importance);
        person.setContactWeight(state.contactWeight);
        person.setAdvanced(state.advanced);
        state.tags.forEach(person::addTag);
        var stats = person.getStats();
        stats.setPoints(state.points);
        stats.setBonusXp(state.bonusXp);
        stats.setDeferredBonusXp(state.deferredXp);
        stats.setStoryPoints(state.storyPoints);
        if (!state.aptitudes.isEmpty()) {
            stats.setSkipRefresh(true);
            state.aptitudes.forEach(stats::setAptitudeLevel);
            stats.setSkipRefresh(false);
            stats.refreshCharacterStatsEffects();
        }
        for (var entry : state.memory) person.getMemoryWithoutUpdate().set(entry.key, memoryValue(entry.type, entry.encodedValue), entry.expiry);
        if (!profile(person).encode().equals(state.encode())) throw new IllegalStateException("captain profile failed readback");
        return person;
    }

    private static FleetMember nativeMember(FleetMemberAPI member) {
        require(member != null && member.getClass() == FleetMember.class, "unsupported captain fleet member");
        return (FleetMember) member;
    }

    private static Person stored(FleetMember member) {
        return (Person) nativeFields().captain.get(member);
    }

    private static Fields nativeFields() {
        if (Fields.binding == null) throw new IllegalStateException("unsupported stock captain fields");
        return Fields.binding;
    }

    private record Fields(VarHandle captain, VarHandle personality, VarHandle faction, VarHandle memory,
                          VarHandle relationship, VarHandle voiceOverride, VarHandle contactReasons) {
        private static final Fields binding = bind();

        private static Fields bind() {
            try {
                var ship = MethodHandles.privateLookupIn(FleetMember.class, MethodHandles.lookup());
                var person = MethodHandles.privateLookupIn(Person.class, MethodHandles.lookup());
                return new Fields(ship.findVarHandle(FleetMember.class, "captain", Person.class),
                        person.findVarHandle(Person.class, "personalityId", String.class),
                        person.findVarHandle(Person.class, "factionId", String.class),
                        person.findVarHandle(Person.class, "memory", Memory.class),
                        person.findVarHandle(Person.class, "relToPlayer", Relationship.class),
                        person.findVarHandle(Person.class, "voiceOverride", Boolean.class),
                        person.findVarHandle(Person.class, "wantsToContactReasonsCount", int.class));
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                return null;
            }
        }
    }

    private static String line(String... parts) { return String.join("|", java.util.Arrays.stream(parts).map(CoopDelimited::field).toList()); }

    private static List<String> fields(String raw, int count) {
        var fields = CoopDelimited.split(raw);
        require(fields.size() == count, "captain wire field count");
        return fields;
    }

    private static List<String> rows(String raw) { return raw.isEmpty() ? List.of() : List.of(raw.split("\n", -1)); }

    private static Map<String, String> formatLevels(Map<String, Float> levels) {
        var parsed = new LinkedHashMap<String, String>();
        levels.forEach((key, level) -> parsed.put(key, Float.toString(level)));
        return parsed;
    }

    private static Object memoryValue(String type, String value) {
        return switch (type) {
            case "String" -> value;
            case "Boolean" -> bool(value);
            case "Integer" -> Integer.valueOf(value);
            case "Long" -> Long.valueOf(value);
            case "Float" -> {
                float parsed = Float.parseFloat(value);
                require(Float.isFinite(parsed), "captain memory numeric value");
                yield parsed;
            }
            case "Double" -> {
                double parsed = Double.parseDouble(value);
                require(Double.isFinite(parsed), "captain memory numeric value");
                yield parsed;
            }
            default -> throw new IllegalArgumentException("captain memory type");
        };
    }

    private static boolean bool(String text) {
        require(text.equals("true") || text.equals("false"), "captain boolean");
        return Boolean.parseBoolean(text);
    }

    private static void level(String id, Float level) {
        id(id);
        require(level != null && Float.isFinite(level) && level >= 0f, "captain skill level");
    }

    private static void id(String value) {
        text(value, 180);
        require(!value.isBlank() && value.chars().noneMatch(Character::isISOControl), "captain identifier");
    }

    private static void text(String value, int max) { require(value != null && value.length() <= max, "captain string length"); }

    private static void require(boolean condition, String reason) {
        if (!condition) throw new IllegalArgumentException(reason);
    }
}
