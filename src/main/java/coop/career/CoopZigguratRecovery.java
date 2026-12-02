package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.CampaignEventListener.FleetDespawnReason;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Stats;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAPZPostEncounters;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial;
import com.fs.starfarer.api.util.Misc;
import coop.fleet.CoopHullDamageRandom;
import coop.net.CoopJson;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/** Native recovery and the pending Intel use the same identity for the stock hull. */
final class CoopZigguratRecovery extends ShipRecoverySpecial {
    static final String KIND = "ZIGGURAT";
    static final String OWNER_MEMBER = "$coopZigguratRecoveryMember";
    private static final String CLEANUP = "$coopZigguratRecoveryComplete";
    private static final String TITLE = "TTS Xenorphica";
    private static final String VARIANT = "ziggurat_Hull";
    private static final String NATIVE_RECOVERY = "native-recovery";
    private static final String DELIVERIES = "zigguratLocalDeliveries";

    static String memberId(String target) {
        return "coop_zig_" + CareerBoard.hash(target);
    }

    static void pin(SectorEntityToken wreck, String target) {
        var data = (ShipRecoverySpecialData) Misc.getSalvageSpecial(wreck);
        String id = memberId(target);
        data.ships.get(0).fleetMemberId = id;
        wreck.getMemoryWithoutUpdate().set(OWNER_MEMBER, id);
        wreck.getMemoryWithoutUpdate().set(MemFlags.SALVAGE_SEED, seed(target));
    }

    static String proof(String target, String item) {
        return memberId(target).equals(item) ? target : "";
    }

    static boolean owns(CampaignFleetAPI fleet, String id) {
        return fleet != null && fleet.getFleetData() != null && matchingShips(fleet.getFleetData(), fleet, id) == 1;
    }

    private static int matchingShips(FleetDataAPI roster, CampaignFleetAPI fleet, String id) {
        int count = 0;
        for (FleetMemberAPI member : roster.getMembersListCopy()) {
            String source = fleet == null ? member.getId() : coop.fleet.CoopGuestMirrorHandle.sourceMemberId(fleet, member.getId());
            if (!id.equals(source)) {
                if (id.equals(member.getId())) return 2;
                continue;
            }
            if (member.getHullSpec() == null || !CoopZigguratVictory.HULL.equals(member.getHullSpec().getBaseHullId()))
                return 2; // Conflicting identity: never mint or acknowledge a second ship.
            if (++count == 2) return count;
        }
        return count;
    }

    static boolean delivered(SectorAPI sector, String member) {
        return CareerBoard.table(sector.getPersistentData(), DELIVERIES).containsKey(member);
    }

    private static int localCopies(SectorAPI sector, CampaignFleetAPI fleet, String member) {
        int count = matchingShips(fleet.getFleetData(), fleet, member);
        if (sector.getEconomy() == null) return count;
        for (var market : sector.getEconomy().getMarketsCopy()) {
            var storage = market.getSubmarket(Submarkets.SUBMARKET_STORAGE);
            var cargo = storage == null ? null : storage.getCargoNullOk();
            var stored = cargo == null ? null : cargo.getMothballedShips();
            if (stored != null) count += matchingShips(stored, null, member);
            if (count > 1) break;
        }
        return count;
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet,
                        Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || fleet != sector.getPlayerFleet() || fleet.getFleetData() == null)
            return "WAIT";
        var deliveries = CareerBoard.table(sector.getPersistentData(), DELIVERIES);
        String previous = receipts.get(effect.id());
        String state = "";
        if (previous != null) {
            var receipt = CoopJson.parseObject(previous);
            if (!hash.equals(receipt.get("hash"))) return "REVIEW";
            state = (String) receipt.get("state");
        }
        String committed = deliveries.get(effect.item());
        if (committed != null && !hash.equals(committed)) return "REVIEW";
        boolean recoveredNow = false;
        if (committed == null && !"APPLIED".equals(state)) {
            int copies = localCopies(sector, fleet, effect.item());
            if (copies > 1 || copies == 0 && !(state.isEmpty() || "APPLYING".equals(state))) return "REVIEW";
            if (copies == 0) {
                // The engine applies fleet changes and writes campaign saves on the same thread.
                receipts.put(effect.id(), coop.compat.CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLYING")));
                recover(fleet, effect.item(), effect.payload());
                recoveredNow = true;
            }
        }
        deliveries.put(effect.item(), hash);
        receipts.put(effect.id(), coop.compat.CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLIED")));
        if (recoveredNow) GAPZPostEncounters.init();
        return "APPLIED";
    }

    private static long seed(String target) {
        long n = UUID.fromString(CareerBoard.hash(target)).getLeastSignificantBits();
        return n == 0 ? 1 : n;
    }

    static void offer(SectorAPI sector, CareerEntitlements entitlements,
                      BiPredicate<String, String> nativeOwned, Predicate<String> targetHeld) {
        CoopZigguratVictory.resumeFinales(sector, targetHeld);
        var data = sector.getPersistentData();
        var records = CareerBoard.table(data, "zigguratVictories");
        for (var entry : records.entrySet()) {
            String target = entry.getKey();
            Map<String, Object> record = CoopJson.parseObject(entry.getValue());
            String round = (String) record.get("round");
            String owner = (String) record.get("owner");
            String wreckId = (String) record.get("wreck");
            if (wreckId.isEmpty()) continue;
            var defeat = CoopEncounterRounds.defeat(data, round, target);
            var casualty = CoopEncounterRounds.casualties(data, round, target);
            if (defeat == null || casualty == null
                    || !owner.equals(CoopZigguratVictory.provenOwner(data, round, target, (String) record.get("member")))) continue;
            CoopZigguratEncounter.restoreConfirmedScan(sector);
            if (!recorded(record, "nativeRecovery")) continue;
            if (targetHeld.test(target)) continue;
            if (!recorded(record, "targetRetired")) {
                if (!retireLostTarget(sector, target)) continue;
                record.put("targetRetired", 1);
                entry.setValue(coop.compat.CoopNexCommandLedger.json(record));
            }
            String member = memberId(target);
            String source = "black-site-" + CareerBoard.hash(target);
            entitlements.reserveAsset(source, NATIVE_RECOVERY, "泽古拉特计划", TITLE, owner,
                    KIND, member, target, 1, nativeOwned.test(owner, member));
            if (entitlements.assetComplete(source, NATIVE_RECOVERY)) {
                retireWreck(sector.getEntityById(wreckId), owner, member);
                if (nativeOwned.test(owner, member)) NativeZigguratPostPatrol.schedule(sector, owner, member);
            }
        }
    }

    private static boolean recorded(Map<String, Object> record, String key) {
        return record.get(key) instanceof Number value && value.intValue() == 1;
    }

    private static boolean retireLostTarget(SectorAPI sector, String target) {
        for (var location : sector.getAllLocations()) {
            for (var fleet : location.getFleets()) {
                if (!target.equals(fleet.getId()) || !fleet.isAlive()) continue;
                if (!CoopZigguratEncounter.isNativeBoss(fleet) || fleet.getBattle() != null || fleet.isDespawning())
                    return false;
                // The room released the hold and the exact stock flagship loss is already journaled.
                // Finish the campaign removal if a disconnected producer never sent BATTLE_RESULT.
                fleet.despawn(FleetDespawnReason.DESTROYED_BY_BATTLE, null);
                return !fleet.isAlive();
            }
        }
        return true;
    }

    private static void retireWreck(SectorEntityToken wreck, String owner, String member) {
        if (!CoopZigguratVictory.isExactNativeWreck(wreck)) return;
        var memory = wreck.getMemoryWithoutUpdate();
        if (!owner.equals(memory.getString(CoopZigguratVictory.REMOTE_OWNER))
                || !member.equals(memory.getString(OWNER_MEMBER)) || memory.getBoolean(CLEANUP)) return;
        memory.set(CLEANUP, true);
        Misc.fadeAndExpire(wreck);
    }

    static void recover(CampaignFleetAPI fleet, String id, String target) {
        if (proof(target, id).isEmpty() || Global.getSector().getPlayerFleet() != fleet)
            throw new IllegalArgumentException("invalid stock Ziggurat recovery");
        if (owns(fleet, id)) return;
        var variant = Global.getSettings().getVariant(VARIANT).clone();
        variant.addTag(Tags.SHIP_CAN_NOT_SCUTTLE);
        variant.addTag(Tags.SHIP_UNIQUE_SIGNATURE);
        var salvage = new PerShipData(variant, ShipCondition.WRECKED, TITLE, null, 0f);
        salvage.fleetMemberId = id;
        var nativeRecovery = new CoopZigguratRecovery();
        nativeRecovery.playerFleet = fleet;
        nativeRecovery.random = CoopHullDamageRandom.forSalvage(seed(target), 50);
        nativeRecovery.addMember(salvage);
        if (nativeRecovery.members.size() != 1) throw new IllegalStateException("stock recovery rejected Xenorphica");
        var member = nativeRecovery.members.get(0);
        member.setShipName(TITLE);
        float minHull = fleet.getStats().getDynamic().getValue(Stats.RECOVERED_HULL_MIN, 0f);
        float maxHull = fleet.getStats().getDynamic().getValue(Stats.RECOVERED_HULL_MAX, 0f);
        float minCR = fleet.getStats().getDynamic().getValue(Stats.RECOVERED_CR_MIN, 0f);
        float maxCR = fleet.getStats().getDynamic().getValue(Stats.RECOVERED_CR_MAX, 0f);
        float hull = Math.max(minHull + nativeRecovery.random.nextFloat() * (maxHull - minHull),
                member.getStatus().getHullFraction());
        member.getStatus().setHullFraction(hull);
        member.getRepairTracker().setCR(minCR + nativeRecovery.random.nextFloat() * (maxCR - minCR));
        fleet.getFleetData().addFleetMember(member);
        fleet.getFleetData().setSyncNeeded();
        if (!owns(fleet, id)) throw new IllegalStateException("stock recovered hull is absent");
    }
}
