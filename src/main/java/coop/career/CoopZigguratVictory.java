package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CustomCampaignEntityAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin;
import com.fs.starfarer.api.impl.campaign.DerelictShipEntityPlugin.DerelictShipData;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.procgen.themes.BaseThemeGenerator;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.PerShipData;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.ShipCondition;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.ShipRecoverySpecial.ShipRecoverySpecialData;
import com.fs.starfarer.api.impl.campaign.world.TTBlackSite;
import com.fs.starfarer.api.util.Misc;
import coop.compat.CoopNexCommandLedger;
import coop.combat.CoopBattleResult;
import coop.net.CoopJson;
import coop.util.CoopLog;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import org.lwjgl.util.vector.Vector2f;

/** Applies the stock Black Site victory's campaign effects when the room host stayed on the map. */
public final class CoopZigguratVictory extends BaseCommandPlugin {
    static final String REMOTE_OWNER = "$coopZigguratRemoteOwner";
    static final String HULL = "ziggurat";
    private static final String NAME = "TTS Xenorphica";
    private static final String WRECK_VARIANT = "ziggurat_Hull";
    private static final String NATIVE_ACTORS = "zigguratNativeActors";
    private static final String PENDING_FINALES = "zigguratPendingFinales";
    private static final String VICTORIES = "zigguratVictories";

    public record NativeWreckProof(String round, String target, String member, String owner, LocationAPI location) {}

    private record Finale(String round, String target, String member, String owner, String location, float x, float y) {
        String encode() {
            return CoopNexCommandLedger.json(List.of(round, target, member, owner, location, Float.toString(x), Float.toString(y)));
        }

        static Finale decode(String raw) {
            if (!(CoopJson.parse(raw) instanceof List<?> fields) || fields.size() != 7)
                throw new IllegalArgumentException("invalid Black Site finale receipt");
            float x = Float.parseFloat((String) fields.get(5));
            float y = Float.parseFloat((String) fields.get(6));
            if (!Float.isFinite(x) || !Float.isFinite(y)) throw new IllegalArgumentException("invalid Black Site coordinates");
            return new Finale((String) fields.get(0), (String) fields.get(1), (String) fields.get(2), (String) fields.get(3),
                    (String) fields.get(4), x, y);
        }
    }

    // Host-private, one immutable native flagship witness per host-issued single-player permit.
    private static final String SOLO_WITNESSES = "zigguratSoloWitnesses";

    public static void beginGuestSolo(SectorAPI sector, String permit, String round, String actor, String target) {
        if (sector == null || sector != Global.getSector() || !(sector.getEntityById(target) instanceof CampaignFleetAPI fleet)
                || !target.equals(fleet.getId()) || fleet.getContainingLocation() == null
                || !CoopZigguratEncounter.isNativeBoss(fleet) || !stockConfiguration(fleet)) return;
        var flagship = fleet.getFlagship();
        if (!soleStockFlagship(fleet, flagship)
                || sector.getMemoryWithoutUpdate().getBoolean(TTBlackSite.DEFEATED_ZIGGURAT_KEY)) return;
        var witnesses = CareerBoard.table(sector.getPersistentData(), SOLO_WITNESSES);
        if (witnesses.containsKey(permit) || witnesses.size() >= 256) return;
        witnesses.put(permit, CoopNexCommandLedger.json(Map.of("round", round, "owner", actor,
                "target", target, "member", flagship.getId())));
    }

    static boolean soleStockFlagship(CampaignFleetAPI fleet, FleetMemberAPI flagship) {
        if (!stockFlagship(flagship) || flagship.getId() == null || flagship.getId().isBlank()
                || fleet.getFleetData() == null) return false;
        var members = fleet.getFleetData().getMembersListCopy();
        return members != null && members.size() == 1 && members.get(0) == flagship;
    }

    static boolean holdsRecoveredHull(SectorAPI sector, String actor, CampaignFleetAPI fleet) {
        var victories = CareerBoard.table(sector.getPersistentData(), VICTORIES);
        for (var row : victories.entrySet()) {
            var receipt = CoopJson.parseObject(row.getValue());
            if (actor.equals(receipt.get("owner")) && receipt.get("wreck") instanceof String wreck && !wreck.isBlank()
                    && CoopZigguratRecovery.owns(fleet, CoopZigguratRecovery.memberId(row.getKey()))) return true;
        }
        return false;
    }

    /** The caller has authenticated the producer and checked encounter locks. Run before despawning the stock target. */
    public static void applyGuestSoloReturn(SectorAPI sector, CoopBattleResult result) {
        if (sector == null || sector != Global.getSector() || !"WIN".equals(result.outcome())
                || result.destroyedFleetIds().size() != 1 || !result.survivingFleets().isEmpty()) return;
        String target = result.destroyedFleetIds().get(0);
        if (!(sector.getEntityById(target) instanceof CampaignFleetAPI fleet) || !target.equals(fleet.getId())
                || !CoopZigguratEncounter.isNativeBoss(fleet) || !stockConfiguration(fleet)
                || !soleStockFlagship(fleet, fleet.getFlagship())) return;
        String member = fleet.getFlagship().getId();
        String round = result.battleId();
        String actor = result.engagingPlayerId();
        var data = sector.getPersistentData();
        var witness = CoopNexCommandLedger.json(Map.of("round", round, "owner", actor, "target", target, "member", member));
        if (!CareerBoard.table(data, SOLO_WITNESSES).containsValue(witness)) return;
        var roster = Set.of(actor);
        var targets = Set.of(target);
        var previous = CoopEncounterRounds.get(data, round);
        if (previous != null && (!previous.parent().isEmpty() || !actor.equals(previous.initiator())
                || !actor.equals(previous.authority()) || !roster.equals(previous.players())
                || !targets.equals(previous.targets()))) return;
        if (previous == null) CoopEncounterRounds.seal(data, round, "", actor, actor, roster, targets);
        long timestamp = sector.getClock().getTimestamp();
        CoopEncounterRounds.confirmDefeat(data, round, actor, target, timestamp);
        CoopEncounterRounds.confirmCasualties(data, round, actor, target, timestamp, Set.of(member));
        CoopEncounterRounds.settleDefeatReturn(data, round, actor, target);
        CoopEncounterRounds.settleCasualtyReturn(data, round, actor, target);
        applyRemote(sector, round, target, fleet);
    }

    /**
     * This is called after explicit defeat and exact member casualty proofs are stored.
     * The live authoritative object carries the stock context and the original flagship.
     */
    public static void applyRemote(SectorAPI sector, String roundId, String targetId, CampaignFleetAPI fleet) {
        if (sector == null || sector != Global.getSector() || fleet == null || !targetId.equals(fleet.getId())
                || !CoopZigguratEncounter.isNativeBoss(fleet) || fleet.getContainingLocation() == null) return;
        var flagship = fleet.getFlagship();
        if (!stockFlagship(flagship)) return;
        var data = sector.getPersistentData();
        var round = CoopEncounterRounds.get(data, roundId);
        if (round == null || !round.authority().equals(round.initiator())) return;
        String owner = provenOwner(data, roundId, targetId, flagship.getId());
        if (owner == null) return;
        rememberFinale(sector, roundId, fleet, flagship.getId(), owner);
        finishVictory(sector, roundId, targetId, flagship.getId(), owner, fleet.getContainingLocation(), fleet.getLocation(), false);
    }

    private static void finishVictory(SectorAPI sector, String roundId, String targetId, String member, String owner,
                                      LocationAPI location, Vector2f position, boolean restoring) {
        var data = sector.getPersistentData();
        var records = CareerBoard.table(data, VICTORIES);
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null) return;
        var matches = nativeWrecks(location);
        if (matches.size() > 1) return;
        boolean spawnStarted = false;
        String previous = records.get(targetId);
        boolean defeated = memory.getBoolean(TTBlackSite.DEFEATED_ZIGGURAT_KEY);
        if (previous == null) {
            if (defeated || !matches.isEmpty()) {
                // A pending proof was sealed before any stock wreck existed. Only a complete wreck
                // with the real stock defeat flag can be read back from the old native callback.
                if (!restoring || !defeated || matches.isEmpty() || !isExactNativeWreck(matches.get(0))) return;
            }
        } else {
            var record = CoopJson.parseObject(previous);
            if (!roundId.equals(record.get("round")) || !owner.equals(record.get("owner"))
                    || !member.equals(record.get("member")) || !"".equals(record.get("wreck"))) return;
            spawnStarted = Long.valueOf(1L).equals(record.get("spawnStarted"));
        }

        CustomCampaignEntityAPI wreck = matches.isEmpty() ? null : matches.get(0);
        var existingMemory = wreck == null ? null : wreck.getMemoryWithoutUpdate();
        if (existingMemory != null && existingMemory.contains(REMOTE_OWNER)
                && !owner.equals(existingMemory.get(REMOTE_OWNER))) return;
        if (wreck == null) {
            if (spawnStarted || defeated) return;
            var variant = stockWreckVariant();
            if (variant == null || position == null) return;
            var ship = new PerShipData(WRECK_VARIANT, ShipCondition.WRECKED, 0f);
            ship.shipName = NAME;
            var params = new DerelictShipData(ship, false);
            records.put(targetId, victory(roundId, owner, member, "", false, true));
            wreck = (CustomCampaignEntityAPI) BaseThemeGenerator.addSalvageEntity(
                    location, Entities.WRECK, Factions.NEUTRAL, params);
            prepareStockWreck(wreck, location, position, variant);
        } else if (!isExactNativeWreck(wreck)) {
            var variant = stockWreckVariant();
            if (variant == null || position == null) return;
            prepareStockWreck(wreck, location, position, variant);
        }
        if (!isExactNativeWreck(wreck) || wreck.getContainingLocation() != location) return;
        memory.set(TTBlackSite.DEFEATED_ZIGGURAT_KEY, true);
        storeReadback(records, roundId, owner, member, targetId, wreck);
    }

    private static void rememberFinale(SectorAPI sector, String round, CampaignFleetAPI target, String member, String owner) {
        var location = target.getContainingLocation();
        var point = target.getLocation();
        var memory = sector.getMemoryWithoutUpdate();
        if (location == null || location.getId() == null || location.getId().isBlank() || point == null
                || !Float.isFinite(point.x) || !Float.isFinite(point.y) || memory == null
                || memory.getBoolean(TTBlackSite.DEFEATED_ZIGGURAT_KEY) || !nativeWrecks(location).isEmpty()
                || !stockConfiguration(target)) return;
        var saved = CareerBoard.table(sector.getPersistentData(), PENDING_FINALES);
        if (saved.size() >= 32) return;
        saved.putIfAbsent(target.getId(), new Finale(round, target.getId(), member, owner, location.getId(), point.x, point.y).encode());
    }

    static void resumeFinales(SectorAPI sector, Predicate<String> targetHeld) {
        if (sector != Global.getSector()) return;
        var data = sector.getPersistentData();
        if (!data.containsKey("coop.career." + PENDING_FINALES + ".v1")) return;
        var saved = CareerBoard.table(data, PENDING_FINALES);
        var victories = CareerBoard.table(data, VICTORIES);
        for (var pending : List.copyOf(saved.entrySet())) {
            try {
                var finale = Finale.decode(pending.getValue());
                if (!pending.getKey().equals(finale.target())) continue;
                if (finaleComplete(victories.get(finale.target()), finale)) {
                    saved.remove(finale.target());
                    continue;
                }
                var defeat = CoopEncounterRounds.defeat(data, finale.round(), finale.target());
                var casualties = CoopEncounterRounds.casualties(data, finale.round(), finale.target());
                if (defeat == null || !defeat.returnSettled() || casualties == null || !casualties.returnSettled()
                        || !finale.owner().equals(provenOwner(data, finale.round(), finale.target(), finale.member()))
                        || targetHeld.test(finale.target()) || activeNativeTarget(sector, finale.target())) continue;
                var locations = sector.getAllLocations().stream().filter(loc -> finale.location().equals(loc.getId())).toList();
                if (locations.size() != 1) continue;
                var location = locations.get(0);
                var current = sector.getEntityById(finale.target());
                var inLocation = location.getEntityById(finale.target());
                if (current != null && inLocation != null && current != inLocation) continue;
                if (current == null) current = inLocation;
                if (current != null && (!(current instanceof CampaignFleetAPI fleet) || !isNativeExactLocation(fleet, location))) continue;
                if (location.getFleets().stream().anyMatch(fleet -> finale.target().equals(fleet.getId())
                        && !isNativeExactLocation(fleet, location))) continue;
                finishVictory(sector, finale.round(), finale.target(), finale.member(), finale.owner(), location,
                        new Vector2f(finale.x(), finale.y()), true);
                if (finaleComplete(victories.get(finale.target()), finale)) saved.remove(finale.target());
            } catch (RuntimeException | LinkageError failure) {
                CoopLog.warn(CoopZigguratVictory.class, "Black Site finale awaits native wreck readback", failure);
            }
        }
    }

    private static boolean isNativeExactLocation(CampaignFleetAPI fleet, LocationAPI location) {
        return fleet.getContainingLocation() == location && fleet.getBattle() == null && CoopZigguratEncounter.isNativeBoss(fleet)
                && stockConfiguration(fleet) && (!fleet.isAlive() || fleet.isEmpty());
    }

    static boolean stockConfiguration(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        var source = memory == null ? null : memory.get(MemFlags.FLEET_INTERACTION_DIALOG_CONFIG_OVERRIDE_GEN);
        return source != null && source.getClass() == TTBlackSite.ZigFIDConfig.class;
    }

    private static boolean activeNativeTarget(SectorAPI sector, String target) {
        var ui = sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        var current = dialog == null ? null : dialog.getInteractionTarget();
        return current != null && target.equals(current.getId());
    }

    private static boolean finaleComplete(String raw, Finale finale) {
        if (raw == null) return false;
        var victory = CoopJson.parseObject(raw);
        return finale.round().equals(victory.get("round")) && finale.owner().equals(victory.get("owner"))
                && finale.member().equals(victory.get("member")) && victory.get("wreck") instanceof String id && !id.isBlank();
    }

    private static CoopEncounterRounds.Round proof(Map<String, Object> data, String roundId, String targetId,
                                                    String memberId) {
        var round = CoopEncounterRounds.get(data, roundId);
        var defeat = CoopEncounterRounds.defeat(data, roundId, targetId);
        var casualties = CoopEncounterRounds.casualties(data, roundId, targetId);
        if (round == null || defeat == null || casualties == null || memberId == null || memberId.isBlank()
                || !round.players().contains(round.initiator())
                || !round.targets().contains(targetId) || !round.authority().equals(defeat.authority())
                || !round.authority().equals(casualties.authority()) || !casualties.memberIds().contains(memberId)) return null;
        return round;
    }

    static String provenOwner(Map<String, Object> data, String roundId, String targetId, String memberId) {
        var round = proof(data, roundId, targetId, memberId);
        if (round == null) return null;
        if (!round.authority().equals(round.initiator())) {
            var records = CareerBoard.table(data, NATIVE_ACTORS);
            if (!nativeActor(round, targetId, memberId).equals(records.get(roundId))) return null;
        }
        return round.initiator();
    }

    public static void recordNativeHostDefeat(SectorAPI sector, String roundId, CampaignFleetAPI target,
                                              FleetMemberAPI losingMember, String host) {
        if (sector == null || !CoopZigguratEncounter.isNativeBoss(target) || !stockFlagship(losingMember)) return;
        var data = sector.getPersistentData();
        var round = proof(data, roundId, target.getId(), losingMember.getId());
        if (round == null || !host.equals(round.authority()) || host.equals(round.initiator())) return;
        CareerBoard.table(data, NATIVE_ACTORS).putIfAbsent(roundId, nativeActor(round, target.getId(), losingMember.getId()));
        rememberFinale(sector, roundId, target, losingMember.getId(), round.initiator());
    }

    private static boolean stockFlagship(FleetMemberAPI member) {
        return member != null && member.getHullSpec() != null && HULL.equals(member.getHullSpec().getBaseHullId())
                && NAME.equals(member.getShipName());
    }

    private static String nativeActor(CoopEncounterRounds.Round round, String target, String member) {
        return CoopNexCommandLedger.json(Map.of("owner", round.initiator(), "target", target, "member", member));
    }

    public static NativeWreckProof bracketNativeCallback(SectorAPI sector, String roundId,
                                                          CampaignFleetAPI target, String dialogOwner) {
        var data = sector.getPersistentData();
        if (!CoopZigguratEncounter.isNativeBoss(target) || target.getContainingLocation() == null
                || sector.getMemoryWithoutUpdate().getBoolean(TTBlackSite.DEFEATED_ZIGGURAT_KEY)) return null;
        String known = CareerBoard.table(data, NATIVE_ACTORS).get(roundId);
        if (known == null) return null;
        var row = CoopJson.parseObject(known);
        String targetId = target.getId();
        String member = (String) row.get("member");
        if (!targetId.equals(row.get("target")) || !dialogOwner.equals(row.get("owner"))
                || !dialogOwner.equals(provenOwner(data, roundId, targetId, member))) return null;
        return new NativeWreckProof(roundId, targetId, member, dialogOwner, target.getContainingLocation());
    }

    public static void confirmNativeCallback(SectorAPI sector, NativeWreckProof proof, SectorEntityToken wreck) {
        if (proof == null || !isExactNativeWreck(wreck) || wreck.getContainingLocation() != proof.location()
                || !sector.getMemoryWithoutUpdate().getBoolean(TTBlackSite.DEFEATED_ZIGGURAT_KEY)) return;
        var data = sector.getPersistentData();
        if (!proof.owner().equals(provenOwner(data, proof.round(), proof.target(), proof.member()))) return;
        var records = CareerBoard.table(data, VICTORIES);
        if (records.containsKey(proof.target())) return;
        storeReadback(records, proof.round(), proof.owner(), proof.member(), proof.target(), wreck);
    }

    private static void storeReadback(Map<String, String> records, String round, String owner, String member,
                                      String target, SectorEntityToken wreck) {
        wreck.getMemoryWithoutUpdate().set(REMOTE_OWNER, owner);
        var recovery = (ShipRecoverySpecialData) Misc.getSalvageSpecial(wreck);
        boolean canRecover = !Boolean.TRUE.equals(recovery.storyPointRecovery);
        if (canRecover) CoopZigguratRecovery.pin(wreck, target);
        records.put(target, victory(round, owner, member, wreck.getId(), canRecover, true));
    }

    private static String victory(String round, String owner, String member, String wreck,
                                  boolean nativeRecovery, boolean spawnStarted) {
        return CoopNexCommandLedger.json(Map.of("round", round, "owner", owner, "member", member,
                "wreck", wreck, "nativeRecovery", nativeRecovery ? 1 : 0, "spawnStarted", spawnStarted ? 1 : 0));
    }

    private static List<CustomCampaignEntityAPI> nativeWrecks(LocationAPI location) {
        var custom = location.getCustomEntities();
        return custom == null ? List.of() : custom.stream()
                .filter(CoopZigguratVictory::isNativeWreckShell).toList();
    }

    private static boolean isNativeWreckShell(SectorEntityToken token) {
        return token instanceof CustomCampaignEntityAPI entity && Entities.WRECK.equals(entity.getCustomEntityType())
                && entity.getCustomPlugin() instanceof DerelictShipEntityPlugin derelict
                && derelict.getData() != null && derelict.getData().ship != null
                && WRECK_VARIANT.equals(derelict.getData().ship.variantId)
                && NAME.equals(derelict.getData().ship.shipName);
    }

    static boolean isExactNativeWreck(SectorEntityToken entity) {
        if (!isNativeWreckShell(entity) || entity.getMemoryWithoutUpdate() == null
                || !entity.getMemoryWithoutUpdate().getBoolean("$ziggurat")
                || !(Misc.getSalvageSpecial(entity) instanceof ShipRecoverySpecialData recovery)
                || recovery.ships == null || recovery.ships.size() != 1) return false;
        var ship = recovery.ships.get(0);
        return ship.variant != null && ship.variant.getHullSpec() != null
                && NAME.equals(ship.shipName) && HULL.equals(ship.variant.getHullSpec().getBaseHullId())
                && ship.variant.hasTag(Tags.SHIP_CAN_NOT_SCUTTLE) && ship.variant.hasTag(Tags.SHIP_UNIQUE_SIGNATURE);
    }

    private static ShipVariantAPI stockWreckVariant() {
        var settings = Global.getSettings();
        var variant = settings == null ? null : settings.getVariant(WRECK_VARIANT);
        return variant != null && variant.getHullSpec() != null && HULL.equals(variant.getHullSpec().getBaseHullId())
                ? variant : null;
    }

    private static void prepareStockWreck(CustomCampaignEntityAPI wreck, LocationAPI site, Vector2f source, ShipVariantAPI variant) {
        if (!isNativeWreckShell(wreck) || wreck.getContainingLocation() != site
                || wreck.getMemoryWithoutUpdate() == null || !wreck.getMemoryWithoutUpdate().contains(MemFlags.SALVAGE_SEED)) return;
        var derelict = (DerelictShipEntityPlugin) wreck.getCustomPlugin();
        var salvage = (PerShipData) derelict.getData().ship.clone();
        salvage.variant = variant.clone();
        salvage.variantId = null;
        salvage.variant.addTag(Tags.SHIP_CAN_NOT_SCUTTLE);
        salvage.variant.addTag(Tags.SHIP_UNIQUE_SIGNATURE);
        var recovery = new ShipRecoverySpecialData(null);
        recovery.notNowOptionExits = true;
        recovery.noDescriptionText = true;
        recovery.addShip(salvage);
        var location = wreck.getLocation();
        location.set(source.x + 50f - (float) Math.random() * 100f, source.y + 50f - (float) Math.random() * 100f);
        Misc.makeImportant(wreck, HULL);
        Misc.setSalvageSpecial(wreck, recovery);
        wreck.getMemoryWithoutUpdate().set("$ziggurat", true);
    }

    @Override
    public boolean execute(String ruleId, InteractionDialogAPI dialog, List<Misc.Token> params,
                           Map<String, MemoryAPI> memoryMap) {
        var target = dialog == null ? null : dialog.getInteractionTarget();
        if (target == null || target.getMemoryWithoutUpdate() == null) return false;
        var memory = target.getMemoryWithoutUpdate();
        if (memory.contains(REMOTE_OWNER)) return true;
        var sector = Global.getSector();
        if (sector == null || !memory.contains(CoopZigguratRecovery.OWNER_MEMBER)) return false;
        String member = memory.getString(CoopZigguratRecovery.OWNER_MEMBER);
        return CoopZigguratRecovery.delivered(sector, member) || CoopZigguratRecovery.owns(sector.getPlayerFleet(), member);
    }
}
