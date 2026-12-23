package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.loading.WeaponGroupSpec;
import com.fs.starfarer.api.loading.WeaponGroupType;
import coop.debug.CoopOwnFleetProbe;
import coop.util.CoopLog;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** Ship-detail fidelity: native capture/rebuild plus the same immutable comparison rules. */
public final class CoopStoredShipDetails {
    private final Class<?> logSource;
    public CoopStoredShipDetails(Class<?> logSource) { this.logSource = logSource; }

    /** One field of {@link CoopShipDetail} that differs between a stored hull and its listing. */
    record ShipFieldDiff(String field, String localValue, String incomingValue) {
        ShipFieldDiff {
            Objects.requireNonNull(field, "field");
            Objects.requireNonNull(localValue, "localValue");
            Objects.requireNonNull(incomingValue, "incomingValue");
        }
    }

    /**
     * Field-by-field diff behind {@link #storedHullMatchesListing}, split out as a pure function so
     * it is unit-testable without an engine. Covers exactly the fields {@link CoopShipDetail#sameShip}
     * compares - see that method's javadoc for which collections are order-free - so a build that
     * changes what the matcher looks at must update both. {@code memberId} is excluded: the caller
     * always stamps {@code local} with the listing's id before comparing, so it can never differ.
     *
     * <p>Empty when the two are the same ship; one entry per field that disagrees, in record
     * declaration order, never just the first.
     */
    List<ShipFieldDiff> diffStoredHull(CoopShipDetail local, CoopShipDetail incoming) {
        List<ShipFieldDiff> diffs = new ArrayList<>();
        addIfDiffers(diffs, "shipName", local.shipName(), incoming.shipName());
        addIfDiffers(diffs, "baseVariantId", local.baseVariantId(), incoming.baseVariantId());
        addIfDiffers(diffs, "hullSpecId", local.hullSpecId(), incoming.hullSpecId());
        addIfDiffers(diffs, "baseCR", floatText(local.baseCR()), floatText(incoming.baseCR()));
        addIfDiffers(diffs, "vents", String.valueOf(local.vents()), String.valueOf(incoming.vents()));
        addIfDiffers(diffs, "caps", String.valueOf(local.caps()), String.valueOf(incoming.caps()));
        addIfSetDiffers(diffs, "permaMods", local.permaMods(), incoming.permaMods());
        addIfSetDiffers(diffs, "sMods", local.sMods(), incoming.sMods());
        addIfSetDiffers(diffs, "sModdedBuiltIns", local.sModdedBuiltIns(), incoming.sModdedBuiltIns());
        addIfSetDiffers(diffs, "refitMods", local.refitMods(), incoming.refitMods());
        addIfSetDiffers(diffs, "suppressedMods", local.suppressedMods(), incoming.suppressedMods());
        addIfMapDiffers(diffs, "weapons", local.weapons(), incoming.weapons());
        addIfMapDiffers(diffs, "wings", local.wings(), incoming.wings());
        addIfDiffers(diffs, "weaponGroups", local.weaponGroups().toString(),
                incoming.weaponGroups().toString());
        addIfDiffers(diffs, "hullFraction", floatText(local.hullFraction()),
                floatText(incoming.hullFraction()));
        addIfDiffers(diffs, "displayName", local.displayName(), incoming.displayName());
        addModulesDiffIfAny(diffs, local.modules(), incoming.modules());
        return List.copyOf(diffs);
    }

    void addIfDiffers(List<ShipFieldDiff> diffs, String field, String localValue,
                                      String incomingValue) {
        if (!Objects.equals(localValue, incomingValue)) {
            diffs.add(new ShipFieldDiff(field, localValue, incomingValue));
        }
    }

    /** permaMods/sMods/sModdedBuiltIns/refitMods/suppressedMods: sets read off order-free accessors. */
    void addIfSetDiffers(List<ShipFieldDiff> diffs, String field,
                                        List<String> local, List<String> incoming) {
        List<String> localSorted = new ArrayList<>(local);
        List<String> incomingSorted = new ArrayList<>(incoming);
        Collections.sort(localSorted);
        Collections.sort(incomingSorted);
        addIfDiffers(diffs, field, localSorted.toString(), incomingSorted.toString());
    }

    /** weapons/wings: {@link Map#equals} is already order-free, so no sort is needed to compare. */
    void addIfMapDiffers(List<ShipFieldDiff> diffs, String field,
                                        Map<String, String> local, Map<String, String> incoming) {
        if (!Objects.equals(local, incoming)) {
            diffs.add(new ShipFieldDiff(field, new TreeMap<>(local).toString(),
                    new TreeMap<>(incoming).toString()));
        }
    }

    void addModulesDiffIfAny(List<ShipFieldDiff> diffs,
                                             Map<String, CoopShipDetail> local,
                                             Map<String, CoopShipDetail> incoming) {
        if (modulesMatch(local, incoming)) {
            return;
        }
        boolean sameSlots = local.keySet().equals(incoming.keySet());
        String suffix = sameSlots ? " (same slot ids, different content)" : "";
        diffs.add(new ShipFieldDiff("modules", moduleKeysText(local) + suffix,
                moduleKeysText(incoming) + suffix));
    }

    boolean modulesMatch(Map<String, CoopShipDetail> local,
                                        Map<String, CoopShipDetail> incoming) {
        if (!local.keySet().equals(incoming.keySet())) {
            return false;
        }
        for (Map.Entry<String, CoopShipDetail> entry : local.entrySet()) {
            if (!entry.getValue().sameShip(incoming.get(entry.getKey()))) {
                return false;
            }
        }
        return true;
    }

    String moduleKeysText(Map<String, CoopShipDetail> modules) {
        List<String> keys = new ArrayList<>(modules.keySet());
        Collections.sort(keys);
        return keys.toString();
    }

    /** Same rounding as {@code CoopShipDetail}'s wire format, so a float diff means a real one. */
    String floatText(float value) {
        return String.format(Locale.ROOT, "%.4f", value);
    }

    /**
     * Storage fallback for a hull whose full-fidelity rebuild threw: the plain base member, with the
     * CR and hull damage from the detail if that much of it was readable. Refit, D-mods, weapon
     * groups, modules and name are gone — the player gets a base-loadout hull back instead of their
     * refitted one — but the ship is still there, at the CR and hull it went in with, which is the
     * property a locker has to keep.
     *
     * <p>Hull fraction rides this path as well as the full rebuild: it is one setter on the status
     * the factory already derived, and leaving it out returned a battered ship at full hull, which is
     * a silent gift rather than a documented loss. No stats update is run because there is nothing to
     * run one for — the base member comes out of {@code createFleetMember} with its variant already
     * installed and its statuses already counted, so unlike the full rebuild there is no
     * {@code setVariant} call whose ordering the hull write has to follow.
     *
     * <p>Static and package-private for the same reason {@link #applyShipDetail} is: it uses no
     * instance state, and the failure policy it implements is worth pinning in a unit test against a
     * stubbed factory rather than only through a whole snapshot apply.
     */
    void addBaseVariantToStorage(FleetDataAPI ships, CoopShipDetail detail) {
        try {
            FleetMemberAPI member = createBaseMember(detail);
            if (member == null) {
                CoopLog.warn(logSource, "Stored ship member=" + detail.memberId()
                        + " names neither a resolvable variant nor a resolvable hull on this client;"
                        + " the deposit is lost");
                return;
            }
            if (detail.memberId().isEmpty()) {
                // Same guard as applyShipDetail, and for a worse reason on this path: stamping an
                // empty id here makes the very next captureShipDetail drop the member as "no id",
                // which deletes the deposit from the other engine's locker outright.
                CoopLog.warn(logSource, "Stored ship variant="
                        + detail.baseVariantId() + " arrived with no member id; keeping the locally"
                        + " generated one, so a later per-member delta cannot address this listing");
            } else {
                member.setId(detail.memberId());
            }
            // S5-B guard: same contract as applyShipDetail's — a stored hull, never a live fleet.
            CoopOwnFleetProbe.noteWrite(member, "replicator.storeBaseVariant");
            if (member.getRepairTracker() != null) {
                member.getRepairTracker().setMothballed(true);
                member.getRepairTracker().setCR(detail.baseCR());
            }
            if (member.getStatus() != null) {
                member.getStatus().setHullFraction(detail.hullFraction());
            }
            ships.addFleetMember(member);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Could not store even the base variant of"
                    + " member=" + detail.memberId() + "; the deposit is lost", ex);
        }
    }

    /**
     * The fleet member a rebuilt listing starts from, or null when even the hull cannot be resolved.
     *
     * <p><b>Why the variant id is not enough on its own.</b> A variant id only names a spec while the
     * variant is a stock one. A ship the player refitted before selling it back carries a runtime
     * variant id that exists on that member and nowhere else, so
     * {@code createFleetMember(SHIP, thatId)} throws on the receiving client and the listing used to
     * be dropped outright — i.e. the seller's hull disappeared from the shared shelf at the next
     * snapshot, which is worse than the pristine-rebuild gap this codec was written to close. Vanilla
     * hits the same wall and answers it the same way ({@code impl/campaign/CoreScript.java:639-641}
     * falls back off {@code isStockVariant()}).
     *
     * <p>The empty variant off the hull spec is the backstop rather than {@code getOriginalVariant()}
     * because that one is documented "may or may not be set". Nothing is lost by starting from empty:
     * every field that makes the listing itself — hull spec, perma/s/refit/suppressed mods, weapons,
     * wings, vents, caps, CR — is re-applied on top by the caller regardless of what it starts from.
     */
    /** Builds and verifies a detached member before the player's fleet is touched. */
    public FleetMemberAPI rebuildForRecovery(CoopShipDetail detail, boolean mothballed, boolean crash, float priorCR) {
        FleetMemberAPI member = createBaseMember(detail);
        if (member == null) throw new IllegalStateException("Cannot rebuild " + detail.hullSpecId());
        applyShipDetail(member, detail, true);
        member.getRepairTracker().setMothballed(mothballed);
        member.getRepairTracker().setCrashMothballed(crash);
        member.getRepairTracker().setCRPriorToMothballing(priorCR);
        member.getRepairTracker().setCR(detail.baseCR());
        CoopShipDetail actual = captureShipDetail(member);
        if (!detail.memberId().equals(member.getId()) || actual == null || !detail.sameShip(actual)) {
            var fields = actual == null ? "unreadable" :
                    diffStoredHull(actual,detail).stream().map(ShipFieldDiff::field).toList().toString();
            CoopLog.warn(logSource, "Coop archive ship comparison failed member=" + detail.memberId() + " fields=" + fields);
            throw new IllegalStateException("Recovered refit differs: " + detail.memberId());
        }
        return member;
    }

    FleetMemberAPI createBaseMember(CoopShipDetail detail) {
        if (Global.getSettings().doesVariantExist(detail.baseVariantId())) {
            return Global.getFactory().createFleetMember(FleetMemberType.SHIP, detail.baseVariantId());
        }
        ShipHullSpecAPI hull = hullSpecOrNull(detail.hullSpecId());
        if (hull == null) {
            CoopLog.warn(logSource, "Coop ship listing member=" + detail.memberId()
                    + " names neither a known variant (" + detail.baseVariantId()
                    + ") nor a known hull (" + detail.hullSpecId() + "); skipped");
            return null;
        }
        CoopLog.info(logSource, "Coop ship listing member=" + detail.memberId()
                + " rebuilt from an empty " + hull.getHullId() + " variant (custom variant id "
                + detail.baseVariantId() + " is not a spec on this client)");
        return Global.getFactory().createFleetMember(FleetMemberType.SHIP,
                Global.getSettings().createEmptyVariant(detail.baseVariantId(), hull));
    }

    /**
     * The hull spec for {@code hullId}, or null when this client does not have it.
     *
     * <p>{@code SettingsAPI.getHullSpec} <em>throws</em> for an unknown id rather than returning
     * null, so every one of this file's "the hull did not resolve" branches — the one that names the
     * hull in a WARN, the D-hull swap that leaves the spec alone, the module fallback that keeps the
     * base variant's module — was unreachable: the throw escaped past them into the caller's blanket
     * catch, and the diagnostic that says which hull is missing never printed. Catching here is what
     * makes those branches the ones that actually run. An empty id is "no hull named", not a lookup.
     */
    ShipHullSpecAPI hullSpecOrNull(String hullId) {
        if (hullId == null || hullId.isEmpty()) {
            return null;
        }
        try {
            return Global.getSettings().getHullSpec(hullId);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.debug(logSource, "Coop ship listing names hull " + hullId
                    + ", which this client cannot resolve");
            return null;
        }
    }

    /**
     * The stock variant for {@code variantId}, or null when this client cannot resolve it. Same
     * argument as {@link #hullSpecOrNull}: {@code doesVariantExist} is asked first, but the lookup
     * itself is not documented to be total, and a modded spec loader that throws must degrade to the
     * next fallback rather than sink the listing.
     */
    ShipVariantAPI stockVariantOrNull(String variantId) {
        if (variantId == null || variantId.isEmpty()) {
            return null;
        }
        try {
            return Global.getSettings().doesVariantExist(variantId)
                    ? Global.getSettings().getVariant(variantId) : null;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.debug(logSource, "Coop ship listing names variant " + variantId
                    + ", which this client cannot resolve");
            return null;
        }
    }

    /**
     * Writes one decoded {@link CoopShipDetail} onto a freshly created member: the refit onto a
     * private copy of its variant, then the member-level state (id, name, mothballed CR, hull).
     *
     * <p>Split out of {@link #addMothballedShipFromDetail} so the rebuild can be unit-tested against
     * a proxied member without a game factory, and because Phase 32's module support needs the
     * variant half of it to recurse.
     *
     * <p>Order matters twice. The variant is installed before the hull fraction is written, because
     * {@code setVariant(v, false, true)} runs a stats update that re-derives the member's status (and
     * for a modular hull re-counts the per-module statuses); a hull fraction written first would be
     * thrown away. And the member id is written after the variant for the same reason the original
     * code did: nothing in the variant path needs it, and a listing that arrives without one is a
     * defect worth naming rather than a silent rename.
     */
    void applyShipDetail(FleetMemberAPI member, CoopShipDetail detail) {
        applyShipDetail(member, detail, false);
    }

    private void applyShipDetail(FleetMemberAPI member, CoopShipDetail detail, boolean exactRecovery) {
        if (member == null || detail == null || member.getVariant() == null) {
            return;
        }
        ShipVariantAPI variant = member.getVariant().clone();
        variant.setSource(VariantSource.REFIT);
        variant.setOriginalVariant(null);
        applyVariantDetail(variant, detail, exactRecovery);

        member.setVariant(variant, false, true);
        if (detail.memberId().isEmpty()) {
            // Only modules legitimately have no member id, and a module never reaches this method.
            CoopLog.warn(logSource, "Coop ship listing variant="
                    + detail.baseVariantId() + " arrived with no member id; keeping the locally"
                    + " generated one, so a later per-member delta cannot address this listing");
        } else {
            member.setId(detail.memberId());
        }
        if (!detail.shipName().isEmpty()) {
            member.setShipName(detail.shipName());
        }
        // S5-B guard: this writes CR, mothball state and hull onto a member that must always belong
        // to a submarket's mothballed roster, never to anyone's live fleet.
        CoopOwnFleetProbe.noteWrite(member, "replicator.applyShipDetail");
        if (member.getRepairTracker() != null) {
            member.getRepairTracker().setMothballed(true);
            member.getRepairTracker().setCR(detail.baseCR());
        }
        if (member.getStatus() != null) {
            // Phase 32: a locker has to hand a damaged ship back damaged. Base CR is the repair
            // tracker's; hull damage is the status's, and nothing else on the wire carries it.
            member.getStatus().setHullFraction(detail.hullFraction());
            applyModuleHullFractions(member, variant, detail);
        }
    }

    /**
     * Writes each module's hull damage back onto the member's indexed statuses.
     *
     * <p>The index-to-slot mapping is not documented on {@code FleetMemberStatusAPI}, but the engine's
     * own callers pin it down and all agree: status 0 is the ship's own hull and status {@code i > 0}
     * is {@code member.getVariant().getModuleSlots().get(i - 1)}
     * ({@code api_src/.../BattleAutoresolverPluginImpl.java:482-486}, which also throws when
     * {@code getNumStatuses() - 1} exceeds the module-slot count;
     * {@code api_src/.../econ/impl/OrbitalStation.java:499-503};
     * {@code api_src/.../FleetEncounterContext.java:1853}). So the mapping is determinable and a
     * stored station's battered modules can come back battered instead of pristine.
     *
     * <p>Runs after {@code setVariant(v, false, true)} because that is what re-counts the statuses
     * for the modules this rebuild just hung on. Only modules directly on the member have an index;
     * a module of a module does not, and stays at full hull (accepted limitation, and vanilla's
     * deepest modular hull is one level). A throw here is caught rather than propagated: losing the
     * per-module damage is a fidelity gap, while letting it escape would send the whole listing into
     * the storage fallback and lose the refit as well.
     */
    void applyModuleHullFractions(FleetMemberAPI member, ShipVariantAPI variant,
                                                 CoopShipDetail detail) {
        if (detail.modules().isEmpty()) {
            return;
        }
        try {
            List<String> slots = orEmptyList(variant.getModuleSlots());
            int statuses = member.getStatus().getNumStatuses();
            for (int i = 0; i < slots.size(); i++) {
                CoopShipDetail module = detail.modules().get(slots.get(i));
                if (module == null) {
                    continue;
                }
                if (i + 1 >= statuses) {
                    CoopLog.warn(logSource, "Coop ship listing member="
                            + detail.memberId() + " module slot=" + slots.get(i) + " has no status"
                            + " index (" + statuses + " status(es) for " + slots.size()
                            + " module slot(s)); its hull damage is lost");
                    continue;
                }
                member.getStatus().setHullFraction(i + 1, module.hullFraction());
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Could not restore module hull damage for"
                    + " listing member=" + detail.memberId(), ex);
        }
    }

    /**
     * The variant half of the rebuild, applied in place to a variant the caller already cloned and
     * marked REFIT. Recurses for module slots, which is why it takes a variant rather than a member:
     * a module is a {@code ShipVariantAPI} hanging off its parent, with no fleet member of its own.
     *
     * <p><b>The apply is total, not additive.</b> Everything the blob owns — hull mods in all four
     * flavours, weapons and fighter bays — is cleared off the base variant first. It has to be:
     * {@link #createBaseMember} hands back the <em>stock</em> variant whenever the captured variant
     * id is a real spec, and a stock variant arrives with its own hull mods and wings already fitted
     * ({@code drover_Strike} carries {@code missleracks} and two wings). That id survives a refit —
     * {@code DModManager.setDHull} swaps the hull spec and sets VariantSource.REFIT but leaves
     * {@code hullVariantId} alone — so the stock branch is reachable for a ship that is anything but
     * pristine, and an additive apply handed the owner back a hull mod they had stripped and a wing
     * they had sold.
     */
    void applyVariantDetail(ShipVariantAPI variant, CoopShipDetail detail) {
        applyVariantDetail(variant, detail, false);
    }

    private void applyVariantDetail(ShipVariantAPI variant, CoopShipDetail detail, boolean exactRecovery) {
        if (!detail.hullSpecId().isEmpty() && variant.getHullSpec() != null
                && !detail.hullSpecId().equals(variant.getHullSpec().getHullId())) {
            // The D-hull swap: DModManager.setDHull replaces the hull spec outright, so a listing
            // whose id says "hound" but whose spec says "hound_dhull" only survives if we do too.
            ShipHullSpecAPI swapped = hullSpecOrNull(detail.hullSpecId());
            if (swapped == null) {
                CoopLog.warn(logSource, "Coop ship listing member="
                        + detail.memberId() + " names hull spec " + detail.hullSpecId()
                        + ", which this client cannot resolve; keeping "
                        + variant.getHullSpec().getHullId());
            } else {
                variant.setHullSpecAPI(swapped);
            }
        }
        applyVariantRefit(variant, detail);
        if (!detail.displayName().isEmpty()) {
            // A player-renamed variant ("Elite", or whatever the owner typed in the refit screen).
            variant.setVariantDisplayName(detail.displayName());
        }
        if (exactRecovery) restoreArchivedGroups(variant, detail);
        else applyWeaponGroups(variant, detail);
        applyModules(variant, detail);
    }

    // RC8 keeps bindings for empty slots on salvaged ships. Preserve the recorded order,
    // even for a completely empty group. This runs on an unattached copy before sameShip().
    void restoreArchivedGroups(ShipVariantAPI variant, CoopShipDetail detail) {
        var hull = variant.getHullSpec();
        if (hull == null || !detail.hullSpecId().equals(hull.getHullId()))
            throw new IllegalStateException("Recovery hull mismatch: " + detail.memberId());
        var valid = new java.util.HashSet<String>();
        var nativeSlots = hull.getAllWeaponSlotsCopy();
        if (nativeSlots != null) for (var slot : nativeSlots)
            if (slot != null && slot.getId() != null && !slot.getId().isBlank()) valid.add(slot.getId());
        List<WeaponGroupSpec> exact = new ArrayList<>();
        for (var saved : detail.weaponGroups()) {
            var group = new WeaponGroupSpec(saved.alternating() ? WeaponGroupType.ALTERNATING : WeaponGroupType.LINKED);
            group.setAutofireOnByDefault(saved.autofire());
            for (String id : saved.slots()) {
                if (!valid.contains(id) && !slotHoldsAWeapon(variant, id))
                    throw new IllegalStateException("Unknown archived slot for " + detail.memberId());
                group.addSlot(id);
            }
            exact.add(group);
        }
        var live = variant.getWeaponGroups();
        if (live == null) {
            // The capture contract represents an absent list as zero groups.
            if (exact.isEmpty()) return;
            throw new IllegalStateException("Unavailable archived groups for " + detail.memberId());
        }
        live.clear();
        for (var group : exact) variant.addWeaponGroup(group);
    }

    void applyVariantRefit(ShipVariantAPI variant, CoopShipDetail detail) {
        clearVariantForRebuild(variant);
        for (String modId : detail.permaMods()) {
            variant.addPermaMod(modId, detail.sMods().contains(modId));
        }
        for (String modId : detail.suppressedMods()) {
            // After the perma-mods, not before: the two lists are disjoint in vanilla
            // (DModManager.removeDMod does removePermaMod + addSuppressedMod), but a third-party mod
            // can produce an overlap, and a mod the owner had suppressed must come back suppressed.
            // Resolving the overlap the other way handed back a live hull mod.
            variant.addSuppressedMod(modId);
        }
        for (String modId : detail.refitMods()) {
            variant.addMod(modId);
        }
        // RC8 stores enhanced built-ins separately from permanent refit mods. Both getters return live sets.
        variant.getSMods().clear();
        variant.getSMods().addAll(detail.sMods());
        variant.getSModdedBuiltIns().clear();
        variant.getSModdedBuiltIns().addAll(detail.sModdedBuiltIns());
        for (Map.Entry<String, String> weapon : detail.weapons().entrySet()) {
            variant.addWeapon(weapon.getKey(), weapon.getValue());
        }
        for (Map.Entry<String, String> wing : detail.wings().entrySet()) {
            variant.setWingId(Integer.parseInt(wing.getKey()), wing.getValue());
        }
        variant.setNumFluxVents(detail.vents());
        variant.setNumFluxCapacitors(detail.caps());
    }

    /**
     * Empties everything {@link #applyVariantDetail} is about to write, so the blob is the whole
     * answer rather than an overlay on whatever the base variant happened to carry.
     *
     * <p>All three mod clears are needed and none of them subsumes another:
     * {@code clearHullMods()} is documented not to touch built-ins <em>or</em> perma-mods
     * ({@code ShipVariantAPI.java:31-33}), so D-mods survive it, and suppressed mods are a third
     * list again. Built-in hull mods come off the hull spec rather than the variant, so nothing here
     * can strip them — which is what we want, since the blob does not carry them either.
     *
     * <p>Fighter bays are cleared with {@code setWingId(i, null)} across every bay index, which is
     * vanilla's own idiom and is safe on a built-in bay: {@code FleetEncounterContext.java:1841}
     * calls it in a loop with the comment "won't clear out built-in wings". The capture skips a
     * built-in bay for the same reason ({@code captureVariantDetail}), so the two sides agree on
     * which bays the blob owns.
     */
    void clearVariantForRebuild(ShipVariantAPI variant) {
        variant.clearHullMods();
        variant.clearPermaMods();
        variant.clearSuppressedMods();
        int bays = orEmptyList(variant.getWings()).size();
        for (int i = 0; i < bays; i++) {
            variant.setWingId(i, null);
        }
        for (String slotId : new ArrayList<>(orEmptyList(variant.getNonBuiltInWeaponSlots()))) {
            variant.clearSlot(slotId);
        }
    }

    /**
     * Restores the owner's firing groups, or leaves vanilla's autogenerated ones when the blob has
     * none (an older listing, or a hull whose owner never touched the groups).
     *
     * <p><b>A group index is part of the loadout.</b> Groups are what the player's 1-5 keys are bound
     * to, so a group that loses every slot is still added — empty — rather than skipped, because
     * skipping it shifts every later group down one and silently rebinds the owner's firing keys.
     * Vanilla drops such a group ({@code api_src/.../CoreAutofitPlugin.java:534}), but vanilla is
     * autofitting, where the player expects a new loadout; here they stored a ship and withdrew the
     * same ship. Each drop is WARNed with the group index so the divergence is visible in the log.
     *
     * <p>A slot survives when it holds a weapon <em>or</em> the hull spec lists it as a built-in one.
     * The built-in half matters because {@code getNonBuiltInWeaponSlots} never captures built-ins
     * ({@code ShipVariantAPI.java:45-49}) while vanilla's own variant data puts them in groups —
     * {@code onslaught_Standard} group 0 is the two built-in TPCs — so filtering on
     * {@code getWeaponId} alone dropped the entire TPC group off an Onslaught rebuilt from an empty
     * hull variant.
     *
     * <p>If every group came out empty the blob told us nothing usable (a wholesale mod mismatch), so
     * we fall back to autogeneration rather than ship a variant of nothing but empty groups.
     */
    void applyWeaponGroups(ShipVariantAPI variant, CoopShipDetail detail) {
        List<CoopShipDetail.WeaponGroup> groups = detail.weaponGroups();
        if (groups.isEmpty()) {
            variant.autoGenerateWeaponGroups();
            return;
        }
        List<WeaponGroupSpec> live = variant.getWeaponGroups();
        if (live == null) {
            CoopLog.warn(logSource, "Coop ship listing member=" + detail.memberId()
                    + " has weapon groups but the variant exposes none; autogenerating instead");
            variant.autoGenerateWeaponGroups();
            return;
        }
        int nonEmpty = 0;
        try {
            live.clear();
            for (int index = 0; index < groups.size(); index++) {
                CoopShipDetail.WeaponGroup group = groups.get(index);
                WeaponGroupSpec spec = new WeaponGroupSpec(group.alternating()
                        ? WeaponGroupType.ALTERNATING : WeaponGroupType.LINKED);
                spec.setAutofireOnByDefault(group.autofire());
                for (String slotId : group.slots()) {
                    if (slotHoldsAWeapon(variant, slotId)) {
                        spec.addSlot(slotId);
                    }
                }
                if (spec.getSlots().isEmpty()) {
                    CoopLog.warn(logSource, "Coop ship listing member="
                            + detail.memberId() + " weapon group " + index + " of " + groups.size()
                            + ": none of its " + group.slots().size() + " slot(s) hold a weapon on"
                            + " this client; adding it empty so the later groups keep their indices");
                } else {
                    nonEmpty++;
                }
                variant.addWeaponGroup(spec);
            }
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Could not apply weapon groups to listing member="
                    + detail.memberId() + "; autogenerating instead", ex);
            variant.autoGenerateWeaponGroups();
            return;
        }
        if (nonEmpty == 0) {
            CoopLog.warn(logSource, "Coop ship listing member=" + detail.memberId()
                    + " carried " + groups.size() + " weapon group(s) but none of their slots hold a"
                    + " weapon on this client; autogenerating instead");
            live.clear();
            variant.autoGenerateWeaponGroups();
        }
    }

    /**
     * Whether {@code slotId} is a slot the rebuilt variant can put in a firing group: one that holds
     * a fitted weapon, or one the hull spec fills itself ({@code ShipHullSpecAPI.java:224}).
     */
    boolean slotHoldsAWeapon(ShipVariantAPI variant, String slotId) {
        if (variant.getWeaponId(slotId) != null) {
            return true;
        }
        ShipHullSpecAPI hull = variant.getHullSpec();
        Map<String, String> builtIn = hull == null ? null : hull.getBuiltInWeapons();
        return builtIn != null && builtIn.containsKey(slotId);
    }

    /**
     * Rebuilds each module of a modular hull from its nested detail and hangs it back on the parent.
     *
     * <p>Phase 12c left this as an accepted gap and a shop could live with it; a shared storage
     * locker cannot, because a stored Prometheus Mk.II or a captured station came back with pristine
     * modules. Each module is a full {@link CoopShipDetail} in its own right, so the same
     * {@link #applyVariantDetail} runs on it — including its own modules, should a mod nest them.
     *
     * <p>A module that cannot be rebuilt is logged and left as whatever the base variant put in that
     * slot, which is the pre-Phase-32 behaviour for that one module rather than a lost ship.
     */
    void applyModules(ShipVariantAPI variant, CoopShipDetail detail) {
        if (detail.modules().isEmpty()) {
            return;
        }
        for (Map.Entry<String, CoopShipDetail> entry : detail.modules().entrySet()) {
            String slotId = entry.getKey();
            CoopShipDetail module = entry.getValue();
            try {
                ShipVariantAPI moduleVariant = baseModuleVariant(variant, slotId, module);
                if (moduleVariant == null) {
                    CoopLog.warn(logSource, "Coop ship listing member="
                            + detail.memberId() + " module slot=" + slotId + " names neither a known"
                            + " variant (" + module.baseVariantId() + ") nor a known hull ("
                            + module.hullSpecId() + "); left as the base variant's module");
                    continue;
                }
                moduleVariant.setSource(VariantSource.REFIT);
                moduleVariant.setOriginalVariant(null);
                applyVariantDetail(moduleVariant, module);
                variant.setModuleVariant(slotId, moduleVariant);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(logSource, "Could not rebuild module slot=" + slotId
                        + " of listing member=" + detail.memberId(), ex);
            }
        }
    }

    /**
     * A private, modifiable variant to build one module on, or null when nothing resolves.
     *
     * <p>Preference order is the same argument as {@link #createBaseMember}: the module the base
     * variant already put in that slot when it is the same variant (no lookup needed, and it is
     * already the right hull), then the stock variant by id, then that slot's existing module
     * whatever it is, then an empty variant off the hull spec. Always a {@code clone()} — vanilla's
     * own module refit does the same ({@code CoreAutofitPlugin.java:305-323}), because
     * {@code getModuleVariant} can hand back a shared stock variant and mutating it would rewrite
     * that module for every ship in the sector.
     */
    ShipVariantAPI baseModuleVariant(ShipVariantAPI parent, String slotId,
                                                    CoopShipDetail module) {
        ShipVariantAPI existing = parent.getModuleVariant(slotId);
        if (existing != null && module.baseVariantId().equals(existing.getHullVariantId())) {
            return existing.clone();
        }
        ShipVariantAPI stock = stockVariantOrNull(module.baseVariantId());
        if (stock != null) {
            return stock.clone();
        }
        if (existing != null) {
            return existing.clone();
        }
        ShipHullSpecAPI hull = hullSpecOrNull(module.hullSpecId());
        return hull == null ? null
                : Global.getSettings().createEmptyVariant(module.baseVariantId(), hull);
    }

    /**
     * Everything about one listed hull that its variant id does not carry: the D-mod hull swap, perma
     * mods (which is what D-mods are), s-mods, the refit, suppressed mods, weapons, wings, vents/caps
     * and base CR. See {@link CoopShipDetail} for why each of those is separately load-bearing.
     *
     * <p>Phase 32 adds the four things a shared storage locker needs and a shop did not: the owner's
     * weapon groups, the current hull fraction, a renamed variant's display name, and the module
     * variants of a modular hull (by recursion — the Phase 12c gap). Officers are not captured:
     * vanilla keeps the officer with the player when a ship is stored.
     */
    public CoopShipDetail captureShipDetail(FleetMemberAPI member) {
        if (member == null || member.getVariant() == null) {
            return null;
        }
        try {
            String memberId = member.getId();
            if (memberId == null || memberId.isBlank()) {
                CoopLog.warn(logSource,
                        "Coop ship listing skipped: mothballed member has no id");
                return null;
            }
            float baseCR = member.getRepairTracker() == null ? 0f : member.getRepairTracker().getBaseCR();
            // Status 0 is the ship's own hull; the module slots follow it in getModuleSlots() order,
            // which is what lets captureModules read each module's damage off the same status object
            // (see applyModuleHullFractions for the engine callers that pin that mapping down).
            float hullFraction = member.getStatus() == null ? 1f : member.getStatus().getHullFraction();
            return captureVariantDetail(member.getVariant(), memberId, member.getShipName(),
                    baseCR, hullFraction, 0, member.getStatus());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to capture ship detail for member "
                    + (member.getId() == null ? "?" : member.getId()), ex);
            return null;
        }
    }

    /**
     * The variant half of the capture, which a module re-enters with {@code depth + 1}.
     *
     * <p>A module is a variant with no fleet member behind it, so it carries no member id, no ship
     * name and no base CR of its own; those are the caller's to supply and are empty/zero for a
     * module. Its hull fraction does exist, on the parent member's indexed statuses, which is why
     * {@code status} rides down one level. Recursion stops at
     * {@link CoopShipDetail#MAX_MODULE_NESTING} so a mod that manages to make a module cycle costs a
     * warning rather than the whole snapshot.
     *
     * @param status the member's status when {@code variant} is the member's own variant, null for a
     *               module — only the top level has indexed statuses to read module damage from, so a
     *               module of a module is captured undamaged (accepted limitation; vanilla nests one
     *               level).
     */
    CoopShipDetail captureVariantDetail(ShipVariantAPI variant, String memberId,
                                                       String shipName, float baseCR,
                                                       float hullFraction, int depth,
                                                       FleetMemberStatusAPI status) {
        return captureVariantRefit(variant, memberId, shipName, baseCR, hullFraction,
                captureModules(variant, memberId, depth, status));
    }

    CoopShipDetail captureVariantRefit(ShipVariantAPI variant, String memberId, String shipName,
                                       float baseCR, float hullFraction, Map<String, CoopShipDetail> modules) {
        List<String> permaMods = new ArrayList<>(orEmpty(variant.getPermaMods()));
        List<String> sMods = new ArrayList<>(orEmpty(variant.getSMods()));
        List<String> refitMods = new ArrayList<>();
        for (String modId : orEmpty(variant.getNonBuiltInHullmods())) {
            if (!permaMods.contains(modId)) {
                refitMods.add(modId);
            }
        }
        Map<String, String> weapons = new LinkedHashMap<>();
        for (String slotId : orEmptyList(variant.getNonBuiltInWeaponSlots())) {
            String weaponId = variant.getWeaponId(slotId);
            if (weaponId != null) {
                weapons.put(slotId, weaponId);
            }
        }
        Map<String, String> wings = new LinkedHashMap<>();
        List<String> builtInWings = variant.getHullSpec() == null
                ? List.of() : orEmptyList(variant.getHullSpec().getBuiltInWings());
        List<String> allWings = orEmptyList(variant.getWings());
        for (int i = 0; i < allWings.size(); i++) {
            String wingId = allWings.get(i);
            if (wingId == null || wingId.isBlank()) {
                continue;
            }
            if (i < builtInWings.size() && wingId.equals(builtInWings.get(i))) {
                continue; // built-in bay: the hull spec puts it back on its own
            }
            wings.put(Integer.toString(i), wingId);
        }
        List<CoopShipDetail.WeaponGroup> weaponGroups = captureWeaponGroups(variant);
        return new CoopShipDetail(memberId,
                shipName,
                variant.getHullVariantId(),
                variant.getHullSpec() == null ? "" : variant.getHullSpec().getHullId(),
                baseCR,
                variant.getNumFluxVents(),
                variant.getNumFluxCapacitors(),
                permaMods,
                sMods,
                new ArrayList<>(orEmpty(variant.getSModdedBuiltIns())),
                refitMods,
                new ArrayList<>(orEmpty(variant.getSuppressedMods())),
                weapons,
                wings,
                weaponGroups,
                hullFraction,
                variant.getDisplayName() == null ? "" : variant.getDisplayName(),
                modules);
    }

    /**
     * The owner's firing groups. Vanilla autogenerates groups for a variant that has none, so a
     * listing that arrives without any is not wrong — but a player who split a Conquest's broadsides
     * into four alternating groups and then stored it would get them silently re-merged.
     */
    List<CoopShipDetail.WeaponGroup> captureWeaponGroups(ShipVariantAPI variant) {
        List<CoopShipDetail.WeaponGroup> groups = new ArrayList<>();
        List<WeaponGroupSpec> specs = variant.getWeaponGroups();
        if (specs == null) {
            return groups;
        }
        for (WeaponGroupSpec spec : specs) {
            if (spec == null) {
                continue;
            }
            // WeaponGroupType has exactly two constants, so a boolean is a total mapping and the
            // record stays free of game API types.
            groups.add(new CoopShipDetail.WeaponGroup(
                    new ArrayList<>(orEmptyList(spec.getSlots())),
                    spec.getType() == WeaponGroupType.ALTERNATING,
                    spec.isAutofireOnByDefault()));
        }
        return groups;
    }

    /**
     * Each module slot's variant as a nested detail; empty for the overwhelmingly common hull.
     *
     * <p>Each module's hull damage comes off {@code status.getHullFraction(slotIndex + 1)}: the
     * member's status list is the ship's own hull followed by the module slots in
     * {@code getModuleSlots()} order (see {@link #applyModuleHullFractions} for the engine callers
     * that establish it). The index is the slot's position in the full list, not a running counter,
     * so a blank slot id or a slot with no variant does not shift the ones after it. A module with no
     * status of its own — {@code status} is null below the top level, or the engine reports fewer
     * statuses than slots — is captured undamaged, which is the pre-Phase-32 behaviour.
     */
    Map<String, CoopShipDetail> captureModules(ShipVariantAPI variant, String memberId,
                                                              int depth, FleetMemberStatusAPI status) {
        Map<String, CoopShipDetail> modules = new LinkedHashMap<>();
        List<String> slots = orEmptyList(variant.getModuleSlots());
        if (slots.isEmpty()) {
            return modules;
        }
        if (depth >= CoopShipDetail.MAX_MODULE_NESTING) {
            CoopLog.warn(logSource, "Coop ship listing member=" + memberId
                    + " nests modules deeper than " + CoopShipDetail.MAX_MODULE_NESTING
                    + " levels; the rest are captured as their base variants");
            return modules;
        }
        int statuses = status == null ? 0 : status.getNumStatuses();
        for (int i = 0; i < slots.size(); i++) {
            String slotId = slots.get(i);
            if (slotId == null || slotId.isBlank()) {
                continue;
            }
            ShipVariantAPI moduleVariant = variant.getModuleVariant(slotId);
            if (moduleVariant == null) {
                continue;
            }
            float moduleHull = i + 1 < statuses ? status.getHullFraction(i + 1) : 1f;
            modules.put(slotId, captureVariantDetail(moduleVariant, "", "", 0f, moduleHull,
                    depth + 1, null));
        }
        return modules;
    }

    Collection<String> orEmpty(Collection<String> values) {
        return values == null ? List.of() : values;
    }

    List<String> orEmptyList(List<String> values) {
        return values == null ? List.of() : values;
    }
}
