package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.AdminData;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.events.OfficerManagerEvent;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.EveryFrameScript;
import coop.util.CoopLog;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/** Hireable-person pool capture, reconstruction, claim diff and native application with session-owned baselines. */
final class CoopMarketPeople {
    interface Baselines {
        boolean hasHireBaseline(String marketId);
        Map<String, CoopMarketSync.ItemKind> hireBaseline(String marketId);
        void putHireBaseline(String marketId, Map<String, CoopMarketSync.ItemKind> baseline);
        void forgetHireBaseline(String marketId);
    }
    private final Baselines baselines;
    private final CoopMarketReplay replay;
    private final Class<?> logSource;
    CoopMarketPeople(Baselines baselines, CoopMarketReplay replay, Class<?> logSource) {
        this.baselines = baselines; this.replay = replay; this.logSource = logSource;
    }
    private static final String OME_HIREABLE = "$ome_hireable";
    private static final String OME_IS_ADMIN = "$ome_isAdmin";
    private static final String OME_ADMIN_TIER = "$ome_adminTier";

    /**
     * The people at a market that are actually for hire.
     *
     * <p>The engine's own {@code available} / {@code availableAdmins} lists are protected, so the pool
     * is enumerated the way vanilla's dialog does: comm-directory PERSON entries carrying the
     * {@code $ome_hireable} memory flag.
     */
    List<PersonAPI> hireablePeople(MarketAPI market) {
        List<PersonAPI> out = new ArrayList<>();
        if (market == null) {
            return out;
        }
        try {
            CommDirectoryAPI directory = market.getCommDirectory();
            if (directory == null || directory.getEntriesCopy() == null) {
                return out;
            }
            for (CommDirectoryEntryAPI entry : directory.getEntriesCopy()) {
                if (entry == null || entry.getType() != CommDirectoryEntryAPI.EntryType.PERSON) {
                    continue;
                }
                if (!(entry.getEntryData() instanceof PersonAPI person)) {
                    continue;
                }
                MemoryAPI memory = person.getMemoryWithoutUpdate();
                if (memory != null && memory.is(OME_HIREABLE, true)) {
                    out.add(person);
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to enumerate hireable people at market "
                    + market.getId(), ex);
        }
        return out;
    }

    /** A guest dock runs the same lazy recruitment check as a local dock on the host. */
    void refreshForDock(MarketAPI market) {
        OfficerManagerEvent manager = officerManager();
        if (manager == null) return;
        replay.begin();
        try {
            // The native manager owns eligibility, chances and the saved per-market cooldown.
            manager.reportPlayerOpenedMarket(market);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to refresh hireable people for dock at " + market.getId(), ex);
        } finally {
            replay.end();
        }
    }

    /** Host: one StockItem per hireable person at the market. */
    List<CoopMarketSync.StockItem> captureHireablePool(MarketAPI market) {
        List<CoopMarketSync.StockItem> items = new ArrayList<>();
        OfficerManagerEvent manager = officerManager();
        if (manager == null) {
            // The core sector-gen script always installs one, so this means something removed it. Say
            // so: the snapshot that follows claims "no hireables anywhere" and the guest will strip its
            // own pool to match it.
            CoopLog.warn(logSource, "No OfficerManagerEvent on the host sector;"
                    + " every market snapshot will report an empty hireable pool");
            return items;
        }
        for (PersonAPI person : hireablePeople(market)) {
            CoopPersonDetail detail = capturePersonDetail(manager, person);
            if (detail != null) {
                items.add(new CoopMarketSync.StockItem(detail.stockKind(), detail.personId(),
                        1, 0f, detail.encode()));
            }
        }
        return items;
    }

    CoopPersonDetail capturePersonDetail(OfficerManagerEvent manager, PersonAPI person) {
        try {
            String personId = person.getId();
            if (personId == null || personId.isBlank()) {
                return null;
            }
            // hiringBonus/salary come from the engine's AvailableOfficer, never from the
            // $ome_hiringBonus / $ome_salary memory keys: those are pre-formatted display strings
            // (Misc.getWithDGS) and parsing them back would be separator-dependent.
            OfficerManagerEvent.AvailableOfficer entry = manager.getOfficer(personId);
            CoopPersonDetail.Role role;
            if (entry != null) {
                role = Misc.isMercenary(person) ? CoopPersonDetail.Role.MERC : CoopPersonDetail.Role.OFFICER;
            } else {
                entry = manager.getAdmin(personId);
                if (entry == null) {
                    CoopLog.debug(logSource, "Hireable person " + personId
                            + " has no OfficerManagerEvent entry; not replicated");
                    return null;
                }
                role = CoopPersonDetail.Role.ADMIN;
            }
            MemoryAPI memory = person.getMemoryWithoutUpdate();
            int adminTier = 0;
            if (role == CoopPersonDetail.Role.ADMIN && memory != null && memory.contains(OME_ADMIN_TIER)) {
                adminTier = memory.getInt(OME_ADMIN_TIER);
            }
            // Native expiry uses the reported lifetime (see DEFAULT_LIFETIME_DAYS).
            return describePerson(person, role, entry.hiringBonus, entry.salary, adminTier, entry.timeRemaining);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to capture hireable person detail", ex);
            return null;
        }
    }

    static CoopPersonDetail describePerson(PersonAPI person, CoopPersonDetail.Role role,
                                           int hiringBonus, int salary, int adminTier, float timeRemaining) {
        FullName name = person.getName();
        MutableCharacterStatsAPI stats = person.getStats();
        return new CoopPersonDetail(person.getId(), name == null ? "" : name.getFirst(),
                name == null ? "" : name.getLast(),
                person.getGender() == null ? FullName.Gender.ANY.name() : person.getGender().name(),
                person.getPortraitSprite(),
                person.getPersonalityAPI() == null ? "" : person.getPersonalityAPI().getId(),
                person.getRankId(), person.getPostId(), person.getFaction() == null ? "" : person.getFaction().getId(),
                stats == null ? 0 : stats.getLevel(), stats == null ? 0L : stats.getXP(),
                role, hiringBonus, salary, adminTier, timeRemaining, capturePersonSkills(person));
    }

    static Map<String, Float> capturePersonSkills(PersonAPI person) {
        Map<String, Float> skills = new LinkedHashMap<>();
        if (person.getStats() != null && person.getStats().getSkillsCopy() != null) {
            for (MutableCharacterStatsAPI.SkillLevelAPI skill : person.getStats().getSkillsCopy()) {
                if (skill != null && skill.getSkill() != null && skill.getSkill().getId() != null) {
                    skills.put(skill.getSkill().getId(), skill.getLevel());
                }
            }
        }
        return skills;
    }

    /**
     * Guest: replace the market's hireable pool with the host's.
     *
     * <p>Strip-then-add through {@code OfficerManagerEvent} rather than the comm directory directly:
     * {@code addAvailable} is what sets {@code $ome_eventRef} to <em>this client's own</em> manager
     * script, and the hiring dialog reads that reference to complete the hire. Hand-placing a person
     * into the comm directory produces a captain who can be talked to and never hired.
     */
    void applyHireablePool(MarketAPI market, List<CoopMarketSync.StockItem> items) {
        if (market == null) {
            return;
        }
        OfficerManagerEvent manager = officerManager();
        if (manager == null) {
            CoopLog.warn(logSource,
                    "No OfficerManagerEvent on this sector; hireable pool not replicated");
            return;
        }
        Map<String, CoopMarketSync.ItemKind> applied = new LinkedHashMap<>();
        try {
            for (PersonAPI person : hireablePeople(market)) {
                OfficerManagerEvent.AvailableOfficer entry = availablePerson(manager, person::getId);
                if (entry != null) {
                    manager.removeAvailable(entry);
                }
            }
            for (CoopMarketSync.StockItem item : items) {
                if (CoopPersonDetail.roleOf(item.kind()) == null || item.detail().isEmpty()) {
                    continue;
                }
                CoopPersonDetail detail = CoopPersonDetail.decode(item.detail());
                PersonAPI person = buildPerson(detail);
                if (person == null) {
                    continue;
                }
                OfficerManagerEvent.AvailableOfficer entry = new OfficerManagerEvent.AvailableOfficer(
                        person, market.getId(), detail.hiringBonus(), detail.salary());
                // Without this the field stays at its 0f default and the local manager's own prune
                // tick deletes the person 1-3 campaign days later — comm-directory entry, hireable
                // flag and all. See CoopPersonDetail.DEFAULT_LIFETIME_DAYS.
                entry.timeRemaining = detail.timeRemainingDays() > 0f
                        ? detail.timeRemainingDays()
                        : CoopPersonDetail.DEFAULT_LIFETIME_DAYS;
                if (detail.role() == CoopPersonDetail.Role.ADMIN) {
                    manager.addAvailableAdmin(entry);
                } else {
                    manager.addAvailable(entry);
                }
                if (detail.role() == CoopPersonDetail.Role.OFFICER) {
                    CoopMarketOfficerCheckout.recordQuote(person, market.getId(), detail.hiringBonus());
                }
                applied.put(detail.personId(), item.kind());
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to apply hireable pool for market "
                    + market.getId(), ex);
        }
        baselines.putHireBaseline(market.getId(), applied);
        CoopLog.info(logSource, "Coop applied hireable pool market=" + market.getId()
                + " people=" + applied.size());
    }

    PersonAPI buildPerson(CoopPersonDetail detail) {
        try {
            PersonAPI person = createPerson(detail);
            if (detail.role() == CoopPersonDetail.Role.MERC) {
                Misc.setMercenary(person, true);
            }
            if (detail.role() == CoopPersonDetail.Role.ADMIN && person.getMemoryWithoutUpdate() != null) {
                person.getMemoryWithoutUpdate().set(OME_IS_ADMIN, true);
                person.getMemoryWithoutUpdate().set(OME_ADMIN_TIER, detail.adminTier());
            }
            return person;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to rebuild hireable person "
                    + detail.personId(), ex);
            return null;
        }
    }

    static PersonAPI createPerson(CoopPersonDetail detail) {
        PersonAPI person = Global.getFactory().createPerson();
        person.setId(detail.personId());
        populatePerson(person, detail);
        return person;
    }

    static void populatePerson(PersonAPI person, CoopPersonDetail detail) {
        person.setName(new FullName(detail.first(), detail.last(), genderOf(detail.gender())));
        setPersonText(detail.factionId(), person::setFaction);
        setPersonText(detail.portraitSprite(), person::setPortraitSprite);
        setPersonText(detail.rankId(), person::setRankId);
        setPersonText(detail.postId(), person::setPostId);
        setPersonText(detail.personalityId(), person::setPersonality);
        applyPersonStats(person.getStats(), detail);
    }

    private static void setPersonText(String value, Consumer<String> setter) {
        if (!value.isEmpty()) setter.accept(value);
    }

    private static void applyPersonStats(MutableCharacterStatsAPI stats, CoopPersonDetail detail) {
        if (stats != null) {
            // Vanilla's own build order (OfficerManagerEvent.createAdmin): batch the skill writes
            // behind skipRefresh, then refresh once. Refreshing per skill is both slow and,
            // mid-build, wrong.
            stats.setSkipRefresh(true);
            stats.setLevel(detail.level());
            stats.setXP(detail.xp());
            for (Map.Entry<String, Float> skill : detail.skills().entrySet()) {
                stats.setSkillLevel(skill.getKey(), skill.getValue());
            }
            stats.setSkipRefresh(false);
            stats.refreshCharacterStatsEffects();
        }
    }

    private static FullName.Gender genderOf(String name) {
        try {
            return FullName.Gender.valueOf(name);
        } catch (IllegalArgumentException ex) {
            return FullName.Gender.ANY;
        }
    }

    /**
     * Guest: confirm missing candidates against the player's roster before claiming a hire.
     * Vanilla also removes expired candidates and the host can relay hires made by someone else.
     *
     * <p>The native dialog charges the client before this roster diff runs.
     */
    void reportHiresOnClose(MarketAPI market, BiConsumer<CoopMarketSync.ItemKind, PersonAPI> report) {
        String marketId = market.getId();
        Map<String, CoopMarketSync.ItemKind> applied = baselines.hireBaseline(marketId);
        if (applied == null || applied.isEmpty()) {
            return;
        }
        Set<String> stillHireable = new HashSet<>();
        for (PersonAPI person : hireablePeople(market)) {
            stillHireable.add(person.getId());
        }
        CoopMarketSync.HireDiff diff = CoopMarketSync.diffHires(applied, stillHireable);
        SectorAPI sector = Global.getSector();
        if (diff.hired().isEmpty() || sector == null) return;

        var fleet = sector.getPlayerFleet();
        var fleetData = fleet == null ? null : fleet.getFleetData();
        var character = sector.getCharacterData();
        var officers = fleetData == null ? Map.<String, PersonAPI>of() : peopleById(fleetData.getOfficersCopy(), OfficerDataAPI::getPerson);
        var admins = character == null ? Map.<String, PersonAPI>of() : peopleById(character.getAdmins(), AdminData::getPerson);
        for (Map.Entry<String, CoopMarketSync.ItemKind> entry : diff.hired().entrySet()) {
            var roster = entry.getValue() == CoopMarketSync.ItemKind.ADMIN ? admins : officers;
            var person = roster.get(entry.getKey());
            if (person == null) continue;
            // Stamped open_market because that is the snapshot the hireable pool rides; the host
            // routes hire kinds to the officer manager before the submarket ever matters
            // (hostApplyMarketTxn -> applyHireToEngine), so the id is provenance, not a target.
            report.accept(entry.getValue(), person);
            CoopLog.info(logSource, "Coop hire claim " + entry.getValue()
                    + ":" + entry.getKey() + " market=" + marketId);
        }
        baselines.putHireBaseline(marketId, diff.remaining());
    }

    private static <T> Map<String, PersonAPI> peopleById(List<T> roster, Function<T, PersonAPI> getPerson) {
        if (roster == null) return Map.of();
        var ids = new LinkedHashMap<String, PersonAPI>();
        for (T entry : roster) {
            PersonAPI person = entry == null ? null : getPerson.apply(entry);
            if (person != null) ids.put(person.getId(), person);
        }
        return ids;
    }

    CoopMarketOfficerCheckout.State claimOfficer(String market, String id, int hiringBonus) {
        var manager = officerManager();
        if (manager == null) return CoopMarketOfficerCheckout.State.REFUND;
        var entry = manager.getOfficer(id);
        if (entry == null || !market.equals(entry.marketId) || hiringBonus != entry.hiringBonus
                || Misc.isMercenary(entry.person)) return CoopMarketOfficerCheckout.State.REFUND;
        replay.begin();
        try {
            manager.removeAvailable(entry);
            return manager.getOfficer(id) == null
                    ? CoopMarketOfficerCheckout.State.ACCEPT : CoopMarketOfficerCheckout.State.REVIEW;
        } catch (RuntimeException | LinkageError unavailable) {
            CoopLog.warn(logSource, "Could not settle the market's original officer " + id, unavailable);
            return CoopMarketOfficerCheckout.State.REVIEW;
        } finally {
            replay.end();
        }
    }

    /** Host: a guest hired someone; take them out of the canonical pool. */
    boolean applyHireToEngine(String marketId, String personId) {
        OfficerManagerEvent manager = officerManager();
        if (manager == null) {
            return false;
        }
        replay.begin();
        try {
            OfficerManagerEvent.AvailableOfficer entry = availablePerson(manager, () -> personId);
            if (entry == null) {
                CoopLog.warn(logSource, "Coop hire claim for unknown person "
                        + personId + " at market=" + marketId);
                return false;
            }
            manager.removeAvailable(entry);
            return true;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to apply hire claim " + personId, ex);
            return false;
        } finally {
            replay.end();
        }
    }

    /**
     * The sector's officer manager. It is placed by the core sector-gen script and lives in the
     * every-frame script list; there is no registry accessor for it.
     */
    OfficerManagerEvent officerManager() {
        try {
            SectorAPI sector = Global.getSector();
            if (sector == null || sector.getScripts() == null) {
                return null;
            }
            for (EveryFrameScript script : sector.getScripts()) {
                if (script instanceof OfficerManagerEvent manager) {
                    return manager;
                }
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to locate OfficerManagerEvent", ex);
        }
        return null;
    }
    private OfficerManagerEvent.AvailableOfficer availablePerson(OfficerManagerEvent manager,
            java.util.function.Supplier<String> personId) {
        var entry = manager.getOfficer(personId.get());
        return entry == null ? manager.getAdmin(personId.get()) : entry;
    }

}
