package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.campaign.CoopShipDetail;
import coop.net.CoopJson;
import coop.save.CoopGuestFleetImage;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;

/** Records the actual local assets before they can leave a guest's fleet. */
final class NexPersonalFleetCustody {
    static final String EFFECT = "PERSONAL_SPECIAL_FORCES_ASSET";
    static final String PROOF = "NEX_PSF_CUSTODY_PROOF";
    static final String OWNER_TAG = "$coopPersonalSpecialForcesOwner";
    private static final String SAVE = "coop.nex.personalSFEscrow.v1";
    private static final String EFFECT_PREFIX = "psf.";

    record Selection(String ship, String officer) {
        Selection {
            CareerBoard.bounded(ship, 160);
            CareerBoard.bounded(officer, 160);
            if (ship.isEmpty() && officer.isEmpty() || "$player".equals(officer)) throw new IllegalArgumentException("invalid personal asset");
        }
        String wire() { return json(List.of(ship, officer)); }
        static Selection read(String wire) {
            var ids = (List<?>)CoopJson.parse(wire);
            if (ids.size() != 2) throw new IllegalArgumentException("invalid personal asset selection");
            return new Selection((String)ids.get(0), (String)ids.get(1));
        }
    }

    static CareerTransfers.Effect request(String owner, String order, String phase, String data) {
        return new CareerTransfers.Effect(EFFECT_PREFIX + order + '.' + phase, owner, EFFECT, phase, data, 1);
    }

    static boolean valid(String id, String phase, String data, int count) {
        if (count != 1 || !id.matches("psf\\.[a-f0-9-]{36}\\.(hold|commit|rollback|return)") || !id.endsWith('.' + phase)) return false;
        return switch (phase) {
            case "hold" -> Selection.read(data) != null;
            case "commit", "rollback" -> data.isEmpty();
            case "return" -> !data.isEmpty() && identities(data) != null;
            default -> false;
        };
    }

    static Selection identities(String manifest) {
        var row = CoopGuestFleetImage.fleetAssetFields(manifest);
        String ship = row.get("ship") instanceof String detail ? CoopShipDetail.decode(detail).memberId() : "";
        return new Selection(ship, Objects.toString(row.get("officer"), ""));
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> journal(SectorAPI sector) {
        return (Map<String, Map<String, Object>>) sector.getPersistentData().computeIfAbsent(SAVE, key -> new LinkedHashMap<>());
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        String previous = receipts.get(effect.id());
        if (previous != null) {
            var recorded = CoopJson.parseObject(previous);
            if (!hash.equals(recorded.get("hash"))) return "REVIEW";
            if ("APPLIED".equals(recorded.get("state"))) return "APPLIED";
        }
        var sector = Global.getSector();
        if (fleet == null || sector == null || sector.getPlayerFleet() != fleet || fleet.getBattle() != null) return "PENDING";
        String order = effect.id().substring(EFFECT_PREFIX.length(), EFFECT_PREFIX.length() + 36);
        var escrow = journal(sector);
        var held = escrow.get(order);
        String result = switch (effect.item()) {
            case "hold" -> {
                var selected = Selection.read(effect.payload());
                if (held == null) {
                    var ship = member(fleet, selected.ship());
                    var officer = memberOfficer(fleet, selected.officer());
                    if (!matchesSelection(selected, fleet, ship, officer)) yield "REFUSED";
                    String manifest;
                    try { manifest = CoopGuestFleetImage.portableFleetAsset(CoopGuestFleetImage.captureFleetAsset(ship, officer)); }
                    catch (RuntimeException | LinkageError unavailable) { yield "REFUSED"; }
                    held = new LinkedHashMap<>(Map.of("player", effect.player(), "manifest", manifest));
                    if (ship != null) held.put("ship", ship);
                    if (officer != null) held.put("officer", officer);
                    if (ship != null && ship.getCaptain() != null) held.put("formerCaptain", ship.getCaptain());
                    if (officer != null) for (var member : fleet.getFleetData().getMembersListCopy()) {
                        if (member.getCaptain() == officer.getPerson()) { held.put("formerPost", member); break; }
                    }
                    escrow.put(order, held);
                }
                if (!effect.player().equals(held.get("player")) || !selected.equals(identities((String)held.get("manifest")))) yield "REVIEW";
                record(receipts, effect, hash, "APPLYING");
                remove(fleet, (FleetMemberAPI)held.get("ship"), (OfficerDataAPI)held.get("officer"));
                if (member(fleet, selected.ship()) != null || memberOfficer(fleet, selected.officer()) != null) yield "REVIEW";
                held.put("held", 1);
                yield "APPLIED";
            }
            case "commit", "rollback" -> {
                if (held == null) yield previous == null ? "REFUSED" : "APPLIED";
                if (!effect.player().equals(held.get("player"))) yield "REVIEW";
                record(receipts, effect, hash, "APPLYING");
                if ("rollback".equals(effect.item())) {
                    if (!install(fleet, (FleetMemberAPI)held.get("ship"), (OfficerDataAPI)held.get("officer"))) yield "REVIEW";
                    if (held.get("ship") instanceof FleetMemberAPI member && held.get("formerCaptain") instanceof com.fs.starfarer.api.characters.PersonAPI captain)
                        member.setCaptain(captain);
                    if (held.get("formerPost") instanceof FleetMemberAPI member && held.get("officer") instanceof OfficerDataAPI officer
                            && member(fleet, member.getId()) == member) member.setCaptain(officer.getPerson());
                }
                escrow.remove(order);
                yield "APPLIED";
            }
            case "return" -> {
                if (held == null) {
                    var ids = identities(effect.payload());
                    if (member(fleet, ids.ship()) != null || memberOfficer(fleet, ids.officer()) != null) yield "REVIEW";
                    var live = CoopGuestFleetImage.prepareFleetAsset(effect.payload());
                    held = new LinkedHashMap<>(Map.of("player", effect.player()));
                    if (live.ship() != null) held.put("ship", live.ship());
                    if (live.officer() != null) held.put("officer", live.officer());
                    escrow.put(order, held);
                }
                if (!effect.player().equals(held.get("player"))) yield "REVIEW";
                record(receipts, effect, hash, "APPLYING");
                if (!install(fleet, (FleetMemberAPI)held.get("ship"), (OfficerDataAPI)held.get("officer"))) yield "REVIEW";
                record(receipts, effect, hash, "APPLIED");
                escrow.remove(order);
                yield "APPLIED";
            }
            default -> "REFUSED";
        };
        return record(receipts, effect, hash, result);
    }

    private static String record(Map<String, String> receipts, CareerTransfers.Effect effect, String hash, String result) {
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", result)));
        return result;
    }

    private static boolean matchesSelection(Selection selected, CampaignFleetAPI fleet, FleetMemberAPI ship, OfficerDataAPI officer) {
        if (!selected.ship().isEmpty() && (ship == null || ship == fleet.getFlagship() || fleet.getFleetData().getNumMembers() <= 1
                || ship.getCaptain() != null && ship.getCaptain().isPlayer())) return false;
        return selected.officer().isEmpty() || officer != null && !officer.getPerson().isPlayer();
    }

    private static void remove(CampaignFleetAPI fleet, FleetMemberAPI ship, OfficerDataAPI officer) {
        var data = fleet.getFleetData();
        if (ship != null && member(fleet, ship.getId()) == ship) data.removeFleetMember(ship);
        if (officer != null && memberOfficer(fleet, officer.getPerson().getId()) == officer) {
            for (var member : data.getMembersListCopy()) if (member.getCaptain() == officer.getPerson()) member.setCaptain(null);
            data.removeOfficer(officer.getPerson());
        }
        data.setSyncNeeded();
    }

    private static boolean install(CampaignFleetAPI fleet, FleetMemberAPI ship, OfficerDataAPI officer) {
        var data = fleet.getFleetData();
        var registeredShip = ship == null ? null : member(fleet, ship.getId());
        var registeredOfficer = officer == null ? null : memberOfficer(fleet, officer.getPerson().getId());
        if (registeredShip != null && registeredShip != ship || registeredOfficer != null && registeredOfficer != officer) return false;
        if (officer != null && registeredOfficer == null) data.addOfficer(officer);
        if (ship != null && registeredShip == null) data.addFleetMember(ship);
        data.setSyncNeeded();
        return (ship == null || ship == member(fleet, ship.getId()))
                && (officer == null || officer == memberOfficer(fleet, officer.getPerson().getId()));
    }

    static FleetMemberAPI member(CampaignFleetAPI fleet, String id) {
        if (fleet == null || fleet.getFleetData() == null || id == null || id.isBlank()) return null;
        return fleet.getFleetData().getMembersListCopy().stream().filter(ship -> id.equals(ship.getId())).findFirst().orElse(null);
    }

    static OfficerDataAPI memberOfficer(CampaignFleetAPI fleet, String id) {
        if (fleet == null || fleet.getFleetData() == null || id == null || id.isBlank()) return null;
        return fleet.getFleetData().getOfficersCopy().stream().filter(member -> id.equals(member.getPerson().getId())).findFirst().orElse(null);
    }

    static List<Map<String, Object>> proofs(SectorAPI sector, String player) {
        var result = new ArrayList<Map<String, Object>>();
        for (var entry : journal(sector).entrySet()) {
            var row = entry.getValue();
            if (player.equals(row.get("player")) && row.containsKey("held"))
                result.add(Map.of("order", entry.getKey(), "asset", row.get("manifest")));
            if (result.size() == 4) break;
        }
        return result;
    }
}
