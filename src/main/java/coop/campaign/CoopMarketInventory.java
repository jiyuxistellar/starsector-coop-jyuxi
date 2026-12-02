package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.SubmarketPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberType;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.submarkets.BaseSubmarketPlugin;
import coop.session.CoopSessionState;
import coop.util.CoopLog;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import coop.campaign.CoopStoredShipDetails.ShipFieldDiff;

/** Native shared-market inventories. Snapshot, delta and storage paths share exact cargo and hull rules. */
final class CoopMarketInventory {
    private final CoopSessionState session;
    private final CoopMarketIds marketIds;
    private final CoopMarketReplay replay;
    private final java.util.function.BooleanSupplier guest;
    private final CoopStoredShipDetails hulls;
    private final Class<?> logSource;

    CoopMarketInventory(CoopSessionState session, CoopMarketIds marketIds,
            CoopMarketReplay replay, java.util.function.BooleanSupplier guest,
            CoopStoredShipDetails hulls, Class<?> logSource) {
        this.session = session; this.marketIds = marketIds; this.replay = replay;
        this.guest = guest; this.hulls = hulls; this.logSource = logSource;
    }

    /**
     * Phase 32: the submarkets the host owns and replicates, in snapshot order.
     *
     * <p>Everything the market path reads or writes must name one of these — see
     * {@link #submarketCargo(MarketAPI, String)} for why the list is an allowlist rather than a
     * denylist, and why {@code local_resources} is not on it.
     */
    static final List<String> SHARED_SUBMARKETS = List.of(
            Submarkets.SUBMARKET_OPEN,
            Submarkets.SUBMARKET_BLACK,
            Submarkets.GENERIC_MILITARY,
            Submarkets.SUBMARKET_STORAGE,
            coop.compat.CoopNexMarketCompat.PRISM_ID);

    /** Identifying (kind, id) for a fungible cargo stack; null for kinds we don't sync. */
    record StackRef(CoopMarketSync.ItemKind kind, String id) {
    }

    /**
     * Re-stamps a freshly captured detail with its origin-namespaced wire id ({@link CoopMemberIds}).
     *
     * <p>The one place a hull's name crosses from "this engine's object graph" to "the wire", and it
     * is deliberately not folded into {@code captureShipDetail}: that method is static and shared
     * with the module recursion, which has no member id and no session to namespace one with.
     * Idempotent, so re-capturing a member this engine rebuilt from a snapshot does not stack a
     * second prefix on it.
     */
    CoopShipDetail stampWireMemberId(CoopShipDetail detail) {
        if (detail == null) {
            return null;
        }
        String wireId = CoopMemberIds.wireId(session.localPlayerId(), detail.memberId());
        return wireId.equals(detail.memberId()) ? detail : detail.withMemberId(wireId);
    }

    /**
     * Guest: bring one submarket's stock into line with the host's canonical set.
     *
     * <p><b>Shops are replaced; the locker is reconciled (Phase 32).</b> For {@code open_market},
     * {@code black_market} and {@code generic_military} this is a full strip-and-rebuild, because
     * weapon/fighter/ship <em>types</em> are rolled independently per engine and merging quantities
     * would leave the guest's own roll unioned with the host's.
     *
     * <p>{@code storage} cannot be treated that way, and the old code that did was an amplifier
     * sitting under every other defect in this codec. The locker is not a shelf that rerolls in 30
     * days: the hull the partner parked exists nowhere else. A wholesale
     * {@code clearMothballedShips} meant that the depositor's own real fleet member was destroyed on
     * the next dock and replaced by a rebuild of a rebuild of its own blob -- so every fidelity gap
     * in {@link CoopShipDetail} applied twice, permanently, to a ship the player never sold; and
     * anything the host's capture happened to omit (one throw in one accessor) was deleted from the
     * guest's engine with no log and no way back.
     *
     * <p>So for storage: a local hull the snapshot still lists <em>and</em> whose own capture encodes
     * to the same blob is left strictly alone (same object, same identity, no rebuild); one the
     * snapshot lists differently is replaced; one the snapshot does not list is removed (the partner
     * withdrew it); one the snapshot lists and this engine does not have is built. Cargo stacks stay
     * set-semantics on both paths, because a stack of supplies is fungible and a stack of supplies
     * is all it is.
     *
     * @return {@code true} only when the write actually ran against a real cargo.
     */
    boolean applySnapshotToEngine(String marketId, String submarketId,
                                          List<CoopMarketSync.StockItem> items) {
        MarketAPI market = findMarket(marketId);
        CargoAPI cargo = submarketCargo(market, submarketId);
        if (cargo == null) {
            // First dock at a market this client has never opened: BaseSubmarketPlugin builds the
            // submarket cargo lazily in getCargo(), so getCargoNullOk() is still null at snapshot
            // time (the dock dialog reports the open before anything stocks it). Bailing out here
            // wrote nothing at all and left the guest's own, unseeded roll to materialize under the
            // trade screen a moment later -- with the gate already released and "applied" logged.
            //
            // Stock it the way the host does before its own capture. That both materializes the
            // cargo and spends the plugin's restock windows (sinceLastCargoUpdate and sinceSWUpdate
            // are zeroed), so the engine's own updateCargoPrePlayerInteraction cannot roll fresh
            // weapons/fighters/ships on top of the host set once the trade UI opens. Plain
            // getCargo() would create the cargo but leave those windows open, i.e. re-introduce the
            // guest's own roll by a slower route.
            //
            // Storage never reaches here: submarketCargo materializes the locker with getCargo(),
            // because a locker has no roll to spend and a deposit must not be dropped.
            ensureSubmarketStocked(market, submarketId);
            cargo = submarketCargo(market, submarketId);
        }
        if (cargo == null) {
            CoopLog.warn(logSource, "Coop MARKET_SNAPSHOT not applied to engine:"
                    + " no cargo for market=" + marketId + " submarket=" + submarketId);
            return false;
        }
        boolean isStorage = Submarkets.SUBMARKET_STORAGE.equals(submarketId);
        replay.begin();
        try {
            Map<String, Integer> commodityTargets = snapshotCommodityTargets(items);
            removeSnapshotStacks(cargo, commodityTargets.keySet());
            // Shops replace rolled hulls; storage preserves unchanged members by identity.
            if (isStorage) reconcileStoredHulls(cargo, items, marketId);
            else clearMothballedShips(cargo);
            applySnapshotCommodities(cargo, commodityTargets);
            applySnapshotItems(cargo, submarketId, items, isStorage);
            spendRestockWindow(market, submarketId);
            return true;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to apply market snapshot to engine", ex);
            return false;
        } finally {
            replay.end();
        }
    }

    /** Sum first, in insertion order: duplicate commodity rows have set semantics after merging. */
    Map<String, Integer> snapshotCommodityTargets(List<CoopMarketSync.StockItem> items) {
        Map<String, Integer> targets = new LinkedHashMap<>();
        for (CoopMarketSync.StockItem item : items) {
            if (item.kind() == CoopMarketSync.ItemKind.COMMODITY)
                targets.merge(item.itemId(), item.quantity(), Integer::sum);
        }
        return targets;
    }

    /** Remove rolled stacks and commodities absent from the canonical set before rebuilding. */
    void removeSnapshotStacks(CargoAPI cargo, Set<String> commodityTargets) {
        for (CargoStackAPI stack : cargo.getStacksCopy()) {
            StackRef ref = classify(stack);
            if (ref == null) continue;
            // Preserve this read even for a retained commodity; a faulty stack aborts the batch.
            int size = Math.round(stack.getSize());
            if (ref.kind() != CoopMarketSync.ItemKind.COMMODITY || !commodityTargets.contains(ref.id()))
                CoopMarketCargoItems.remove(cargo, ref.kind(), ref.id(), size);
        }
    }

    void applySnapshotCommodities(CargoAPI cargo, Map<String, Integer> targets) {
        for (Map.Entry<String, Integer> target : targets.entrySet()) {
            try {
                setCommodityQuantity(cargo, target.getKey(), target.getValue());
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(logSource, "Failed to apply snapshot item "
                        + CoopMarketSync.ItemKind.COMMODITY + ":" + target.getKey(), ex);
            }
        }
    }

    void applySnapshotItems(CargoAPI cargo, String submarketId,
                                     List<CoopMarketSync.StockItem> items, boolean isStorage) {
        for (CoopMarketSync.StockItem item : items) {
            try {
                // Commodity totals were set above; storage hulls belong to the reconcile stage.
                if (item.kind() == CoopMarketSync.ItemKind.COMMODITY
                        || isStorage && item.kind() == CoopMarketSync.ItemKind.SHIP) continue;
                if (item.kind() == CoopMarketSync.ItemKind.SHIP)
                    addMothballedShipFromDetail(cargo, item.detail(), submarketId);
                else CoopMarketCargoItems.add(cargo, item.kind(), item.itemId(), item.quantity());
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(logSource, "Failed to apply snapshot item "
                        + item.kind() + ":" + item.itemId(), ex);
            }
        }
    }

    /**
     * Guest, immediately after a snapshot apply: spend that submarket plugin's own restock windows,
     * so vanilla does not run its update on top of the host's canonical numbers.
     *
     * <p><b>The drift this closes.</b> The host stocks, captures whole-number stack sizes and ships
     * them; the guest replaces its stacks with exactly those numbers. Then the guest opens the trade
     * tab, the core UI calls {@code updateCargoPrePlayerInteraction()} on the way in, and the
     * plugin's {@code sinceLastCargoUpdate} has been counting campaign days since this client last
     * touched this submarket — so {@code addAndRemoveStockpiledResources} runs for that whole
     * interval and nudges every stack that sits above its stockpile limit down by the decay step.
     * The guest showed 100 where the host showed 101, on every decaying commodity, after every dock
     * (proven off paired save files in the 0.1.1 smoke). Zeroing both windows makes that call a
     * no-op: the decay and the add are both proportional to the elapsed days, and vanilla's own
     * sub-one-unit guard refuses the rest.
     *
     * <p><b>Only the guest, and only after an apply.</b> The host is canonical and its plugin
     * already ran — in {@link #ensureSubmarketStocked}, before the capture — so nothing here touches
     * it; a host whose windows were zeroed would simply stop restocking. And the guest's windows are
     * spent only once its stock has actually been replaced by the host's, so a submarket that never
     * got a snapshot still rolls its own the way vanilla would.
     *
     * <p><b>Storage is included, deliberately.</b> {@code StoragePlugin} is a
     * {@code BaseSubmarketPlugin} whose {@code updateCargoPrePlayerInteraction} is empty — a locker
     * has nothing to restock — so zeroing its windows changes nothing either way. It is done anyway
     * rather than special-cased out, because "which of the four shared submarkets rolls stock" is
     * exactly the kind of per-submarket exception that goes stale, and a no-op is cheaper than a
     * branch that has to stay true.
     *
     * <p>Anything whose plugin is not a {@code BaseSubmarketPlugin} (a modded submarket, a null
     * plugin on a market this client has not materialized) is skipped silently: there are no windows
     * to spend and no vanilla update to pre-empt. The public setters are all this needs — no
     * reflection, which the mod classloader blocks anyway.
     */
    void spendRestockWindow(MarketAPI market, String specId) {
        if (market == null || !market.hasSubmarket(specId)) {
            return;
        }
        SubmarketAPI submarket = market.getSubmarket(specId);
        SubmarketPlugin plugin = submarket == null ? null : submarket.getPlugin();
        if (!(plugin instanceof BaseSubmarketPlugin base)) {
            return;
        }
        try {
            base.setSinceLastCargoUpdate(0f);
            base.setSinceSWUpdate(0f);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to spend the restock window for"
                    + " market=" + market.getId() + " submarket=" + specId
                    + "; the vanilla update may re-roll on top of the host's stock", ex);
        }
    }

    /**
     * Guest: bring the storage locker's hulls into line with the host's listing set without wiping
     * it (Phase 32; the amplifier behind the whole ship-detail red team).
     *
     * <p>Four cases, decided per local member and then per unmatched listing:
     * <ol>
     *   <li><b>Unchanged</b> — the snapshot lists this member ({@link CoopMemberIds#matchesLocal})
     *       and the member's own capture, re-stamped with the listing's wire id so the id itself is
     *       not a difference, encodes to the same blob. The object is left strictly alone. This is
     *       the depositor's own ship on every dock after the deposit, which is the case that used to
     *       be destroyed and rebuilt from its own lossy round trip.</li>
     *   <li><b>Changed</b> — listed, but the blob differs (the partner refitted it, repaired it,
     *       renamed it). Removed and rebuilt from the host's blob, because the host is canonical.</li>
     *   <li><b>Gone</b> — not listed at all: the partner withdrew it. Removed.</li>
     *   <li><b>New</b> — listed and absent here: built and added.</li>
     * </ol>
     *
     * <p>A local member whose own capture fails is treated as "changed" rather than kept: an object
     * this engine cannot describe is one it cannot compare, and the host's blob is the better copy.
     */
    void reconcileStoredHulls(CargoAPI cargo, List<CoopMarketSync.StockItem> items,
                                      String marketId) {
        List<CoopMarketSync.StockItem> listings = new ArrayList<>();
        for (CoopMarketSync.StockItem item : items) {
            if (item.kind() == CoopMarketSync.ItemKind.SHIP) {
                listings.add(item);
            }
        }
        FleetDataAPI ships = mothballedShips(cargo);
        if (ships == null) {
            CoopLog.warn(logSource, "Coop storage reconcile skipped: no mothballed"
                    + " roster at market=" + marketId + " and none could be initialised;"
                    + " " + listings.size() + " listed hull(s) not applied");
            return;
        }
        String localPlayerId = session.localPlayerId();
        Set<String> matchedListings = new HashSet<>();
        List<CoopMarketSync.StockItem> toBuild = new ArrayList<>();
        int kept = 0;
        int replaced = 0;
        int removed = 0;
        for (FleetMemberAPI member : ships.getMembersListCopy()) {
            CoopMarketSync.StockItem listing = unmatchedStoredListing(
                    listings, matchedListings, member, localPlayerId);
            if (listing == null) {
                ships.removeFleetMember(member);
                removed++;
                continue;
            }
            matchedListings.add(listing.itemId());
            if (storedHullMatchesListing(member, listing, marketId)) {
                kept++;
                continue;
            }
            ships.removeFleetMember(member);
            toBuild.add(listing);
            replaced++;
        }
        for (CoopMarketSync.StockItem listing : listings) {
            if (!matchedListings.contains(listing.itemId())) {
                toBuild.add(listing);
            }
        }
        for (CoopMarketSync.StockItem listing : toBuild) {
            try {
                addMothballedShipFromDetail(cargo, listing.detail(), Submarkets.SUBMARKET_STORAGE);
            } catch (RuntimeException | LinkageError ex) {
                CoopLog.warn(logSource, "Failed to apply stored hull "
                        + listing.itemId() + " at market=" + marketId, ex);
            }
        }
        CoopLog.info(logSource, "Coop storage reconciled market=" + marketId
                + " listed=" + listings.size() + " kept=" + kept + " replaced=" + replaced
                + " removed=" + removed + " added=" + (toBuild.size() - replaced));
    }

    CoopMarketSync.StockItem unmatchedStoredListing(
            List<CoopMarketSync.StockItem> listings, Set<String> matched,
            FleetMemberAPI member, String localPlayerId) {
        for (CoopMarketSync.StockItem candidate : listings) {
            if (!matched.contains(candidate.itemId())
                    && CoopMemberIds.matchesLocal(candidate.itemId(), memberIdOf(member), localPlayerId)) {
                return candidate;
            }
        }
        return null;
    }

    /** A member's id, or the empty string when it cannot be read. Total. */
    String memberIdOf(FleetMemberAPI member) {
        try {
            String id = member == null ? null : member.getId();
            return id == null ? "" : id;
        } catch (RuntimeException | LinkageError ex) {
            return "";
        }
    }

    /**
     * Is this local hull already exactly what the listing describes? Compares the member's own
     * capture against the incoming blob with the listing's wire id stamped on, so the origin
     * namespace is not read as a difference. False on any failure — an unreadable local object is
     * replaced by the host's copy rather than kept on a guess.
     *
     * <p><b>Compared as ships, not as strings.</b> This used to be
     * {@code local.withMemberId(id).encode().equals(blob)}, and that made the answer depend on the
     * order each engine happened to hand over the ship's weapon slots: the encoded weapon/wing maps
     * came out in a different order for the same loadout, so an untouched stored hull read as
     * "changed" and was destroyed and rebuilt on every single storage open ("kept=0 replaced=1" in
     * the 0.1.1 smoke), running the whole lossy round trip again each time. {@link
     * CoopShipDetail#sameShip} compares the two details with the order-free collections
     * canonicalized; see its javadoc for what stays ordered and why, including that an s-modded
     * built-in still reads unequal for exactly one cycle, as it did before.
     */
    boolean storedHullMatchesListing(FleetMemberAPI member, CoopMarketSync.StockItem listing,
                                             String marketId) {
        try {
            String blob = listing.detail();
            if (blob == null || blob.isEmpty()) {
                return false;
            }
            CoopShipDetail local = hulls.captureShipDetail(member);
            if (local == null) {
                return false;
            }
            CoopShipDetail localStamped = local.withMemberId(listing.itemId());
            // decode() throws on a malformed blob; the catch below turns that into "replace it",
            // which is the same answer the string compare gave for a blob it could not match.
            CoopShipDetail incoming = CoopShipDetail.decode(blob);
            if (localStamped.sameShip(incoming)) {
                return true;
            }
            // 2026-09-14: the 2026-09-14 smoke logged "kept=0 replaced=1" between opens that
            // logged "kept=1" for the same locker, with no way to tell which field of the stored
            // hull and the incoming listing disagreed. Name it.
            logStoredHullDiff(marketId, listing.itemId(), localStamped, incoming);
            return false;
        } catch (RuntimeException | LinkageError ex) {
            return false;
        }
    }

    void logStoredHullDiff(String marketId, String hullId, CoopShipDetail local,
                                          CoopShipDetail incoming) {
        List<ShipFieldDiff> diffs = hulls.diffStoredHull(local, incoming);
        StringBuilder text = new StringBuilder();
        for (ShipFieldDiff diff : diffs) {
            if (text.length() > 0) {
                text.append("; ");
            }
            text.append(diff.field()).append(" '").append(diff.localValue())
                    .append("' vs '").append(diff.incomingValue()).append('\'');
        }
        if (text.length() == 0) {
            // sameShip() said unequal but the field-by-field walk below found nothing: the two
            // disagree on a comparison this helper does not yet cover. Say so instead of printing
            // an empty "differs:" line that looks like a bug in the log line itself.
            text.append("(diffStoredHull found no differing field; sameShip() still says unequal -"
                    + " diffStoredHull is out of sync with CoopShipDetail.sameShip)");
        }
        CoopLog.info(logSource, "Coop storage hull replaced market=" + marketId
                + " hullId=" + hullId + " differs: " + text);
    }

    /** Set a commodity stack to a target quantity via add/remove. */
    void setCommodityQuantity(CargoAPI cargo, String commodityId, int target) {
        int delta = Math.round(target - cargo.getCommodityQuantity(commodityId));
        if (delta > 0) {
            CoopMarketCargoItems.add(cargo, CoopMarketSync.ItemKind.COMMODITY, commodityId, delta);
        } else if (delta < 0) {
            CoopMarketCargoItems.remove(cargo, CoopMarketSync.ItemKind.COMMODITY, commodityId, -delta);
        }
    }

    /**
     * Host/guest: change one canonical submarket's stock by a signed delta for any item kind.
     * Returns {@code true} only when the engine mutation actually ran, so callers do not claim
     * success on a no-op.
     *
     * <p>For the three shops this deliberately uses {@code getCargoNullOk()} and gives up when the
     * submarket cargo has not been materialized (the normal state for a market this client has never
     * docked at). Bare {@code getCargo()} is <em>not</em> the fix there: that accessor only creates
     * an empty cargo, so the delta would land on stock that was never generated.
     * {@link #ensureSubmarketStocked} is what materializes it properly, and it runs on the snapshot
     * path where it belongs. Making a guest purchase durable is a model problem regardless: shop
     * commodity stock is a stockpile the engine refills toward {@code getStockpileLimit} on every
     * interaction, so deltas do not survive. Tracked as Phase 12c gap 2e.
     *
     * <p>Storage is the exception and is materialized on demand (Phase 32): a locker holds exactly
     * what the players put in it, nothing regenerates, and dropping a deposit because this client
     * has never opened storage here would lose a ship for good.
     */
    boolean applyItemDeltaToEngine(String marketId, String submarketId,
                                           CoopMarketSync.ItemKind kind, String itemId,
                                           int qty, String detail) {
        CargoAPI cargo = submarketCargo(marketId, submarketId);
        if (cargo == null) {
            CoopLog.warn(logSource, "Coop MARKET_TXN not applied to engine: no"
                    + " materialized " + submarketId + " cargo for market=" + marketId
                    + " " + kind + ":" + itemId
                    + " qty=" + qty + " (this client has not docked there)");
            return false;
        }
        replay.begin();
        try {
            String prismPurchase = prismPurchaseBeforeDelta(cargo, marketId, submarketId, kind, itemId, qty);
            addItemToEngine(cargo, submarketId, kind, itemId, qty, detail);
            if (prismPurchase != null) coop.compat.CoopNexMarketCompat.recordPurchase(findMarket(marketId), prismPurchase);
            return true;
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to apply market delta to engine "
                    + kind + ":" + itemId + " submarket=" + submarketId, ex);
            return false;
        } finally {
            replay.end();
        }
    }

    /** Prism validation is before the cargo mutation; history finds the market afresh afterward. */
    String prismPurchaseBeforeDelta(CargoAPI cargo, String marketId, String submarketId,
                                             CoopMarketSync.ItemKind kind, String itemId, int qty) {
        if (!coop.compat.CoopNexMarketCompat.PRISM_ID.equals(submarketId) || qty <= 0) return null;
        if (coop.compat.CoopNexMarketCompat.prism(findMarket(marketId)) == null)
            throw new IllegalStateException("Prism transaction plugin mismatch");
        return switch (kind) {
            case SHIP -> prismShipPurchase(cargo, itemId, qty);
            case FIGHTER -> {
                if (cargo.getNumFighters(itemId) < qty)
                    throw new IllegalStateException("Prism wing purchase exceeds canonical stock");
                yield itemId;
            }
            default -> null;
        };
    }

    String prismShipPurchase(CargoAPI cargo, String itemId, int qty) {
        if (qty != 1) throw new IllegalArgumentException("Prism ship purchase quantity");
        var ships = mothballedShips(cargo);
        if (ships != null) for (var member : ships.getMembersListCopy()) {
            if (CoopMemberIds.matchesLocal(itemId, memberIdOf(member), session.localPlayerId())) {
                String purchase = member.getHullSpec().getBaseHullId();
                if (purchase != null) return purchase;
                break; // A matching but unreadable first listing must not fall through to mutation.
            }
        }
        throw new IllegalStateException("Prism purchase has no canonical ship");
    }

    void addItemToEngine(CargoAPI cargo, String submarketId, CoopMarketSync.ItemKind kind,
                                 String itemId, int qty, String detail) {
        if (kind == CoopMarketSync.ItemKind.SHIP) {
            if (qty > 0) removeMothballedShipById(cargo, itemId, submarketId);
            else addMothballedShipFromDetail(cargo, detail, submarketId);
            return;
        }
        CoopMarketCargoItems.transaction(cargo, kind, itemId, qty);
    }

    void addSpecial(CargoAPI cargo, String itemId, int quantity) {
        CoopMarketCargoItems.add(cargo, CoopMarketSync.ItemKind.SPECIAL, itemId, quantity);
    }

    /**
     * Rebuilds one listed hull from its {@link CoopShipDetail}, D-mods, refit, CR and all.
     *
     * <p>The variant is always {@code clone()}d before it is touched: {@code createFleetMember} can
     * hand back a shared stock variant, and mutating that would rewrite the hull for every ship in the
     * sector using it (vanilla does the same dance in {@code ShipRecoverySpecial}). Setting the source
     * to REFIT and clearing the original-variant link is what makes the copy a standalone,
     * independently-modifiable variant rather than a view onto the stock one — and it is also what
     * D-modding does, so a captured D-hull round-trips into the same shape it came from.
     *
     * <p><b>Storage never drops a deposit (Phase 32).</b> When the rebuild throws — a hull mod, hull
     * spec or variant this client cannot resolve — a shop listing is skipped, because the worst case
     * there is one hull missing from a shelf that rerolls in 30 days. A storage locker is the
     * opposite: the ship the partner parked exists nowhere else once their engine handed it over, so
     * a failed rebuild falls back to the base variant off {@link #createBaseMember} with a WARN
     * naming the member id. A pristine hull is a loss of D-mods and CR; a skipped one is a loss of
     * the ship.
     *
     * @param submarketId which inventory this listing is going into, which is what decides the
     *                    failure policy above. Passed down rather than re-derived: by the time the
     *                    cargo is in hand there is no way to ask it which submarket it belongs to.
     */
    void addMothballedShipFromDetail(CargoAPI cargo, String encodedDetail, String submarketId) {
        boolean isStorage = Submarkets.SUBMARKET_STORAGE.equals(submarketId);
        if (encodedDetail == null || encodedDetail.isEmpty()) {
            // Phase 32 (ship-detail P0-1): a SHIP line with no blob names a hull that exists on the
            // sender and cannot be built here. Silent before; on a locker it is a ship that just
            // failed to arrive, so it is named.
            CoopLog.warn(logSource, "Coop ship listing carries no detail blob;"
                    + " nothing to rebuild submarket=" + submarketId
                    + (isStorage ? " (a stored hull did not make the trip)" : ""));
            return;
        }
        CoopShipDetail detail;
        try {
            detail = CoopShipDetail.decode(encodedDetail);
        } catch (RuntimeException ex) {
            // Nothing to fall back to: without a decoded detail there is not even a member id or a
            // hull to name, so this is a loss on both paths and the WARN is all that can be done.
            CoopLog.warn(logSource, "Malformed ship detail blob; listing skipped"
                    + " submarket=" + submarketId, ex);
            return;
        }
        FleetDataAPI ships = mothballedShips(cargo);
        if (ships == null) {
            return;
        }
        // Phase 32 (P1-2/P1-3 backstop): never let one id name two hulls in one roster. A duplicate
        // delivery, or a snapshot that re-lists a hull the reconcile already kept, would otherwise
        // add a second member under the same id -- and a withdrawal removes the *first* match, so
        // the twin stays in the locker forever and is re-published on every snapshot.
        if (rosterHolds(ships, detail.memberId())) {
            CoopLog.warn(logSource, "Coop ship listing member=" + detail.memberId()
                    + " is already in the " + submarketId + " roster; the duplicate add is skipped");
            return;
        }
        try {
            FleetMemberAPI member = hulls.createBaseMember(detail);
            if (member == null) {
                return;
            }
            hulls.applyShipDetail(member, detail);
            ships.addFleetMember(member);
        } catch (RuntimeException | LinkageError ex) {
            // A variant, hull spec or hull mod this client cannot resolve (a mod mismatch): never
            // crash the whole snapshot apply over one listing.
            if (!isStorage) {
                CoopLog.warn(logSource, "Could not rebuild mothballed ship member="
                        + detail.memberId() + " variant=" + detail.baseVariantId()
                        + "; shop listing skipped", ex);
                return;
            }
            CoopLog.warn(logSource, "Could not rebuild stored ship member="
                    + detail.memberId() + " variant=" + detail.baseVariantId()
                    + " at full fidelity; storing its base variant instead so the deposit is not lost",
                    ex);
            hulls.addBaseVariantToStorage(ships, detail);
        }
    }

    /** Legacy variant-id path, still used by cargo pods (which key contents by variant id). */
    void addMothballedShipsByVariant(CargoAPI cargo, String variantId, int count) {
        FleetDataAPI ships = mothballedShips(cargo);
        if (ships == null || variantId == null) {
            return;
        }
        for (int i = 0; i < count; i++) {
            try {
                cargo.addMothballedShip(FleetMemberType.SHIP, variantId, null);
            } catch (RuntimeException | LinkageError ex) {
                // Variant not resolvable on this client (e.g. a custom autofit variant); skip it
                // rather than crash. Stock variants reconstruct cleanly; this is the documented gap.
                CoopLog.warn(logSource, "Could not add mothballed ship variant="
                        + variantId, ex);
                return;
            }
        }
    }

    /** True when this roster already holds a member the wire id names ({@link CoopMemberIds}). */
    boolean rosterHolds(FleetDataAPI ships, String wireMemberId) {
        if (ships == null || wireMemberId == null || wireMemberId.isEmpty()) return false;
        String localPlayerId = session.localPlayerId();
        return findStoredHull(ships, wireMemberId, localPlayerId) != null;
    }

    private FleetMemberAPI findStoredHull(FleetDataAPI ships, String wireMemberId, String localPlayerId) {
        if (ships == null) return null;
        for (FleetMemberAPI member : ships.getMembersListCopy()) {
            if (CoopMemberIds.matchesLocal(wireMemberId, memberIdOf(member), localPlayerId)) return member;
        }
        return null;
    }

    /**
     * Removes the listing this wire member id names. There is no {@code getMemberWithId}, so the
     * members list is scanned, and the match is {@link CoopMemberIds#matchesLocal} rather than
     * {@code equals}: the receiving engine's rebuilt member carries the wire id verbatim, but the
     * <em>originating</em> engine still holds the real ship under its own local id.
     *
     * <p>Phase 32 (P2-7): the roster is reached through {@link #mothballedShips(CargoAPI)} and a
     * null one falls through to the WARN below rather than returning silently. A withdrawal arriving
     * at a locker that has never held a ship on this engine is precisely the drift the WARN exists
     * to name, and it was the one case that produced no log at all.
     */
    void removeMothballedShipById(CargoAPI cargo, String memberId, String submarketId) {
        if (memberId == null) {
            return;
        }
        FleetDataAPI ships = mothballedShips(cargo);
        String localPlayerId = session.localPlayerId();
        FleetMemberAPI member = findStoredHull(ships, memberId, localPlayerId);
        if (member != null) {
            ships.removeFleetMember(member);
            return;
        }
        // A withdrawal that matches nothing (Phase 32): the two lockers have drifted, which the next
        // MARKET_OPEN corrects by replacing the guest's copy wholesale. Named loudly because on
        // storage it means the partner is holding a ship this engine believes it still has.
        CoopLog.warn(logSource,
                "Coop ship delta: no mothballed listing with member id=" + memberId
                        + " in submarket=" + submarketId + "; the next snapshot corrects it");
    }

    /**
     * The mothballed-ship roster, materializing it if the cargo has never held one.
     * {@code getMothballedShips()} returns null until {@code initMothballedShips} has run, and a
     * snapshot that lands on a fresh cargo would otherwise silently drop every ship listing.
     */
    FleetDataAPI mothballedShips(CargoAPI cargo) {
        FleetDataAPI ships = cargo.getMothballedShips();
        if (ships != null) {
            return ships;
        }
        try {
            cargo.initMothballedShips(Factions.NEUTRAL);
            return cargo.getMothballedShips();
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Could not init mothballed ship storage", ex);
            return null;
        }
    }

    /**
     * Empties a <em>shop</em>'s ship shelf before the host's roll is added back.
     *
     * <p><b>Never call this on {@code storage}.</b> A shop shelf rerolls in 30 days; a locker holds
     * the only copy of a hull that exists. See {@link #reconcileStoredHulls} for what storage does
     * instead, and {@link #applySnapshotToEngine} for why the difference is load-bearing.
     */
    void clearMothballedShips(CargoAPI cargo) {
        FleetDataAPI ships = cargo.getMothballedShips();
        if (ships == null) {
            return;
        }
        for (FleetMemberAPI member : ships.getMembersListCopy()) {
            ships.removeFleetMember(member);
        }
    }

    List<CoopMarketSync.StockItem> captureSubmarketStock(MarketAPI market, String specId) {
        List<CoopMarketSync.StockItem> items = new ArrayList<>();
        CargoAPI cargo = submarketCargo(market, specId);
        if (cargo == null) {
            return items;
        }
        for (CargoStackAPI stack : cargo.getStacksCopy()) {
            StackRef ref = classify(stack);
            if (ref == null) {
                continue;
            }
            int qty = Math.max(0, Math.round(stack.getSize()));
            if (qty > 0) {
                items.add(new CoopMarketSync.StockItem(ref.kind(), ref.id(), qty, 0f));
            }
        }
        FleetDataAPI ships = cargo.getMothballedShips();
        if (ships != null) {
            boolean isStorage = Submarkets.SUBMARKET_STORAGE.equals(specId);
            // One listing per member, keyed by the member id rather than the variant id: two hulls of
            // the same variant are not interchangeable once one of them has three D-mods and 40% CR,
            // and a per-variant count could not tell the guest which is which. The id on the wire is
            // origin-namespaced (see CoopMemberIds and the section banner above).
            for (FleetMemberAPI member : ships.getMembersListCopy()) {
                CoopShipDetail detail = stampWireMemberId(hulls.captureShipDetail(member));
                if (detail == null && isStorage) {
                    // Phase 32 (P2-9 / ship-detail P0-1): a locker listing is never dropped
                    // silently. captureShipDetail returns null on any throw anywhere in the capture
                    // -- a modded module variant, an accessor that raises -- and the failure is
                    // deterministic, so it recurs on every snapshot. Omitting the line publishes a
                    // locker that does not contain the partner's ship. A degraded line (identity,
                    // hull, CR, damage; no refit) at least keeps the hull in the shared locker and
                    // says out loud what was lost.
                    detail = degradedStoredHullDetail(member);
                }
                if (detail != null) {
                    items.add(new CoopMarketSync.StockItem(CoopMarketSync.ItemKind.SHIP,
                            detail.memberId(), 1, 0f, detail.encode()));
                }
            }
        }
        return items;
    }

    /**
     * The fallback storage listing for a hull whose full capture threw: member identity, ship name,
     * base variant / hull spec, base CR and hull fraction, and nothing else.
     *
     * <p>The rebuild on the far side then produces a pristine hull rather than the battered one --
     * a real loss of D-mods and refit -- but the ship is still in the locker, which is the property
     * a locker has to keep. Returns null (with a WARN) only when even this much cannot be read, and
     * that is the one case where the listing is dropped.
     */
    CoopShipDetail degradedStoredHullDetail(FleetMemberAPI member) {
        String memberId = memberIdOf(member);
        try {
            String wireId = CoopMemberIds.wireId(session.localPlayerId(), memberId);
            if (wireId.isEmpty()) {
                throw new IllegalStateException("mothballed member has no id");
            }
            String hullSpecId = "";
            String variantId = "";
            ShipVariantAPI variant = member.getVariant();
            if (variant != null) {
                variantId = orBlank(variant.getHullVariantId());
                hullSpecId = variant.getHullSpec() == null ? "" : orBlank(variant.getHullSpec().getHullId());
            }
            // baseVariantId is required text; a hull id is a usable stand-in because createBaseMember
            // falls through to the empty-variant-off-the-hull-spec branch when it names no variant.
            String baseVariantId = variantId.isBlank() ? hullSpecId : variantId;
            if (baseVariantId.isBlank()) {
                throw new IllegalStateException("neither a variant id nor a hull id is readable");
            }
            float baseCR = member.getRepairTracker() == null ? 0f : member.getRepairTracker().getBaseCR();
            float hullFraction = member.getStatus() == null ? 1f : member.getStatus().getHullFraction();
            CoopLog.warn(logSource, "Coop stored hull member=" + wireId
                    + " could not be captured in full; shipping a degraded listing (" + baseVariantId
                    + ", no refit/D-mods/weapons) so the locker still holds it");
            return new CoopShipDetail(wireId, orBlank(member.getShipName()), baseVariantId, hullSpecId,
                    baseCR, 0, 0, List.of(), List.of(), List.of(), List.of(), List.of(),
                    Map.of(), Map.of(), List.of(), hullFraction, "", Map.of());
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Coop stored hull member="
                    + (memberId.isEmpty() ? "?" : memberId) + " cannot be described at all;"
                    + " it stays on this engine and the partner will not see it", ex);
            return null;
        }
    }

    String orBlank(String value) {
        return value == null ? "" : value;
    }

    StackRef classify(CargoStackAPI stack) {
        if (stack == null) {
            return null;
        }
        // Specials are checked first: a special stack is not a commodity stack, but putting the check
        // last invites the same "unknown -> commodity" fallthrough that mangled jettisoned AI cores.
        if (stack.isSpecialStack() && stack.getSpecialDataIfSpecial() != null) {
            SpecialItemData data = stack.getSpecialDataIfSpecial();
            if (data.getId() == null || data.getId().isBlank()) {
                return null;
            }
            return new StackRef(CoopMarketSync.ItemKind.SPECIAL,
                    CoopMarketSync.specialItemId(data.getId(), data.getData()));
        }
        if (stack.isCommodityStack() && stack.getCommodityId() != null) {
            return new StackRef(CoopMarketSync.ItemKind.COMMODITY, stack.getCommodityId());
        }
        if (stack.isWeaponStack() && stack.getWeaponSpecIfWeapon() != null) {
            return new StackRef(CoopMarketSync.ItemKind.WEAPON, stack.getWeaponSpecIfWeapon().getWeaponId());
        }
        if (stack.isFighterWingStack() && stack.getFighterWingSpecIfWing() != null) {
            return new StackRef(CoopMarketSync.ItemKind.FIGHTER, stack.getFighterWingSpecIfWing().getId());
        }
        return null;
    }

    String shipVariantId(FleetMemberAPI member) {
        if (member == null || member.getVariant() == null) {
            return null;
        }
        return member.getVariant().getHullVariantId();
    }

    /**
     * Host: run the same stock generation a physical dock runs, before a submarket is snapshotted.
     *
     * <p>Vanilla only stocks a submarket when a player is about to interact with it: the core trade UI
     * calls {@link SubmarketPlugin#updateCargoPrePlayerInteraction()} on the way in, and that call is
     * what actually fills a shop with commodities, weapons, fighters and hulls (see
     * {@code OpenMarketPlugin} in api_src; vanilla's own {@code PK_CMD} stocks a market off-screen by
     * calling exactly this on {@code SUBMARKET_OPEN}). For a market the host has never docked at that
     * call has never run, so {@code getCargoNullOk()} is null and {@link #captureSubmarketStock}
     * would publish an empty shop as canonical — which is what the guest then rendered.
     *
     * <p>Re-roll frequency stays vanilla-equivalent because the plugin self-limits and we add no
     * guard of our own: commodity restock is proportional to {@code sinceLastCargoUpdate} (zeroed on
     * every call, and vanilla explicitly refuses the sub-one-unit add so repeated re-checking cannot
     * accelerate it), and the ship/weapon re-roll is gated by {@code okToUpdateShipsAndWeapons()},
     * i.e. once per 30 campaign days. A guest opening a market N times costs what a player docking N
     * times costs, no more.
     *
     * <p><b>Storage is deliberately not stocked</b> (Phase 32): {@code StoragePlugin}'s
     * {@code updateCargoPrePlayerInteraction} is empty and the locker is not a shop that rolls, so
     * there is nothing to spend. {@link #submarketCargo(MarketAPI, String)} materializes it with
     * {@code getCargo()} instead, which is all a locker ever needs.
     */
    void ensureSubmarketStocked(MarketAPI market, String specId) {
        if (market == null || Submarkets.SUBMARKET_STORAGE.equals(specId)
                || !isSharedSubmarket(specId) || !market.hasSubmarket(specId)) {
            return;
        }
        SubmarketAPI submarket = market.getSubmarket(specId);
        SubmarketPlugin plugin = submarket == null ? null : submarket.getPlugin();
        if (plugin == null) {
            return;
        }
        boolean neverStocked = submarket.getCargoNullOk() == null;
        replay.begin();
        try {
            plugin.updateCargoPrePlayerInteraction();
            CoopLog.info(logSource, "Coop pre-snapshot stock update market="
                    + market.getId() + " submarkets=[" + specId + "]"
                    + " neverStockedBefore=" + neverStocked
                    + " stacks=" + stackCount(submarket.getCargoNullOk()));
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(logSource, "Failed to update submarket stock before"
                    + " snapshot market=" + market.getId() + " submarket=" + specId, ex);
        } finally {
            replay.end();
        }
    }

    int stackCount(CargoAPI cargo) {
        List<CargoStackAPI> stacks = cargo == null ? null : cargo.getStacksCopy();
        return stacks == null ? 0 : stacks.size();
    }

    CargoAPI submarketCargo(String marketId, String specId) {
        return submarketCargo(findMarket(marketId), specId);
    }

    /**
     * The one accessor every market capture, pre-stock, snapshot apply and per-item delta in this
     * class goes through, and the allowlist that says which submarkets they may reach (Phase 32,
     * replacing the Phase 18 open-market-only fence).
     *
     * <p><b>Allowed</b> — {@link #SHARED_SUBMARKETS}: {@code open_market}, {@code black_market},
     * {@code generic_military} and {@code storage}. All four are the same submarket-cargo shape and
     * are host-canonical, but they are <em>four separate inventories</em>: a snapshot apply is a
     * full replacement, so the specId a snapshot names is the only thing standing between the
     * host's shop roll and the player's parked ships. That is the whole boundary this method exists
     * to hold. Storage is reached with {@code getCargo()} — materialize it, nothing rolls, and a
     * deposit must never be dropped for want of a lazily-built cargo — while the three shops keep
     * {@code getCargoNullOk()} plus their {@link #ensureSubmarketStocked} call, because for a shop
     * "not stocked yet" is a real state that must not be answered with an empty shelf.
     *
     * <p><b>Denied, loudly</b> — {@code local_resources}
     * ({@link Submarkets#LOCAL_RESOURCES}) is a derived view of the colony's own production rather
     * than a stocked shop, so replacing it would fight the economy every month; and anything else is
     * a submarket this build has never reasoned about. Both get a WARN and a null: silently reading
     * the open market instead is exactly how a storage move once landed on the host's shop shelf.
     *
     * <p>Guest-side transaction capture in
     * {@link #onPlayerMarketTransaction(PlayerMarketTransaction)} filters against the same
     * allowlist and stamps the spec id on the wire, so the host applies every {@code MARKET_TXN}
     * to the submarket it actually happened in.
     *
     * <p>{@code CoopCampaignReplicatorStorageFenceTest} pins the boundary in both directions: a
     * storage snapshot reaches storage and nothing else, an open-market snapshot never reaches
     * storage, and {@code local_resources} is never read or written at all.
     */
    CargoAPI submarketCargo(MarketAPI market, String specId) {
        if (!isSharedSubmarket(specId)) {
            CoopLog.warn(logSource, "Coop market sync refused submarket="
                    + specId + " market=" + (market == null ? "null" : market.getId())
                    + "; only " + SHARED_SUBMARKETS + " are host-canonical shared inventories");
            return null;
        }
        if (market == null || !market.hasSubmarket(specId)) {
            return null;
        }
        SubmarketAPI submarket = market.getSubmarket(specId);
        if (submarket == null) {
            return null;
        }
        // Storage: materialize. The locker rolls nothing, and a guest deposit that arrives before
        // this client ever opened storage here must still land somewhere.
        return Submarkets.SUBMARKET_STORAGE.equals(specId)
                ? submarket.getCargo() : submarket.getCargoNullOk();
    }

    /** True for the four submarkets Phase 32 shares; everything else is denied by the accessor. */
    boolean isSharedSubmarket(String specId) {
        return specId != null && SHARED_SUBMARKETS.contains(specId);
    }

    /**
     * The allowlisted submarkets present at this market that the host should snapshot, in a stable
     * order. Storage is included only when the coop unlock says the locker is open — an unlocked
     * storage submarket exists on every market in the sector, and snapshotting one nobody has paid
     * for would ship an empty locker the guest would then apply over its own.
     */
    List<String> snapshotTargets(MarketAPI market) {
        List<String> targets = new ArrayList<>(SHARED_SUBMARKETS.size());
        if (market == null) {
            return targets;
        }
        for (String specId : SHARED_SUBMARKETS) {
            if (!market.hasSubmarket(specId)) {
                continue;
            }
            if (coop.compat.CoopNexMarketCompat.PRISM_ID.equals(specId)
                    && coop.compat.CoopNexMarketCompat.prism(market) == null) continue;
            if (Submarkets.SUBMARKET_STORAGE.equals(specId)
                    && !CoopStorageUnlock.isUnlocked(Global.getSector(), market)) {
                continue;
            }
            targets.add(specId);
        }
        return targets;
    }

    /**
     * The economy lookup every market-id-keyed apply in this class goes through, and therefore the
     * one place an inbound id is resolved to a local market (Phase 32 addition A).
     *
     * <p>{@link CoopMarketIds#toLocal(String)} is the identity function for every market whose id
     * already agrees across the two engines -- which is all of them except a mirrored pirate or
     * Luddic-Path base, whose market the vanilla constructor mints with {@code Misc.genUID()} -- and
     * is always the identity on the host. It is also idempotent for an id that is already local, so
     * callers holding a local id (the colony path, the bridge) are unaffected.
     */
    MarketAPI findMarket(String marketId) {
        SectorAPI sector = Global.getSector();
        if (sector == null) {
            return null;
        }
        return CoopMarketLookup.find(sector,marketIds.toLocal(marketId));
    }
}
