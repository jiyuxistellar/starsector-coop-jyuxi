package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.submarkets.StoragePlugin;
import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;
import java.util.*;

/** Keep the actual old inventory (including officers, nested variants and special item data) separate from shared stock. */
public final class CoopLegacyLockerArchive {
    private static final String ARCHIVES="coop.colony.sealedLocalStock.v1";
    private static final String OWNERS="coop.colony.sealedLocalStockOwner.v1";
    private static final String SHIP_MOVES="coop.colony.sealedLocalStockShipMoves.v1";
    private CoopLegacyLockerArchive() {}
    @SuppressWarnings("unchecked")
    static boolean seal(Map<String,Object> save,SubmarketAPI locker,String token) {
        if(locker==null || !Submarkets.SUBMARKET_STORAGE.equals(locker.getSpecId()) || !(locker.getPlugin() instanceof StoragePlugin storage)
                || locker.getMarket()==null || locker.getFaction()==null || Global.getFactory()==null)return false;
        CargoAPI current=locker.getCargo();
        if(current==null || storage.getCargo()!=current)return false;
        var archives=(Map<String,List<Object>>)save.computeIfAbsent(ARCHIVES,unused->new LinkedHashMap<>());
        var previous=archives.get(token);
        if(previous==null){
            if(archives.size()>=256)return false;
            var fresh=Global.getFactory().createCargo(true);
            if(fresh==null || fresh==current)return false;
            fresh.initMothballedShips(locker.getFaction().getId());
            if(!fresh.isEmpty() || fresh.getCredits().get()!=0f || fresh.getMothballedShips()==null ||
                    !fresh.getMothballedShips().getMembersListCopy().isEmpty())return false;
            previous=new ArrayList<>(List.of(locker.getMarket().getId(),current,fresh));
            archives.put(token,previous);
        }
        if(!locker.getMarket().getId().equals(previous.get(0)))return false;
        if(current==previous.get(1))storage.setCargo((CargoAPI)previous.get(2));
        return locker.getCargo()==previous.get(2) && storage.getCargo()==previous.get(2);
    }

    @SuppressWarnings("unchecked")
    static void bind(Map<String, Object> save, String token, String campaign, String owner) {
        if (campaign == null || campaign.isBlank() || owner == null || owner.isBlank()) return;
        var bindings = (Map<String, List<String>>) save.computeIfAbsent(OWNERS, ignored -> new LinkedHashMap<>());
        bindings.putIfAbsent(token, List.of(campaign, owner));
    }

    public record Lot(String archive, String market, String kind, String item, float count) {
        public Lot {
            if (archive == null || !archive.matches("[a-f0-9-]{36}") || market == null || market.isBlank()
                    || market.length() > 200 || item == null || item.isBlank() || item.length() > 440
                    || kind == null || !Set.of("COMMODITY", "WEAPON", "FIGHTER", "SPECIAL", "SHIP", "CREDITS").contains(kind)
                    || !Float.isFinite(count) || count <= 0f || count > 100_000_000f
                    || "SHIP".equals(kind) && count != 1f) throw new IllegalArgumentException("Invalid archive lot");
        }
        public String identity() { return identity(item); }
        public String stockIdentity(String owner) {
            return "SHIP".equals(kind) ? identity(CoopMemberIds.wireId(owner, item)) : identity();
        }
        private String identity(String stockId) { return CoopChecksum.sha256Text(market + "\n" + kind + "\n" + stockId); }
        public String wire() {
            return coop.compat.CoopNexCommandLedger.json(Map.of("archive", archive, "market", market, "kind", kind, "item", item,
                    "count", Float.toHexString(count)));
        }
        public static Lot read(String raw) {
            var r = CoopJson.parseObject(raw);
            return new Lot((String) r.get("archive"), (String) r.get("market"), (String) r.get("kind"),
                    (String) r.get("item"), Float.parseFloat((String) r.get("count")));
        }
        public Lot count(float quantity) { return new Lot(archive, market, kind, item, quantity); }
    }

    private static Map<?, ?> table(Map<String, Object> save, String key) {
        return save.get(key) instanceof Map<?, ?> map ? map : Map.of();
    }

    private static boolean owned(Map<String, Object> save, String token, String campaign, String owner) {
        Object binding = table(save, OWNERS).get(token);
        if (binding == null) return owner.equals(save.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID));
        return List.of(campaign, owner).equals(binding);
    }

    public static List<Lot> lots(SectorAPI sector, String campaign, String owner, String market) {
        var save = sector.getPersistentData();
        var result = new ArrayList<Lot>();
        for (var e : table(save, ARCHIVES).entrySet()) {
            if (!(e.getKey() instanceof String token) || !token.matches("[a-f0-9-]{36}")
                    || !owned(save, token, campaign, owner) || !(e.getValue() instanceof List<?> row)
                    || row.size() < 2 || !market.equals(row.get(0)) || !(row.get(1) instanceof CargoAPI cargo)) continue;
            var quantities = new TreeMap<String, Float>();
            for (var stack : cargo.getStacksCopy()) {
                String[] key = key(stack);
                if (key != null && Float.isFinite(stack.getSize()) && stack.getSize() > 0)
                    quantities.merge(key[0] + "\n" + key[1], stack.getSize(), Float::sum);
            }
            for(var e2 : quantities.entrySet()) {
                String[] fields = e2.getKey().split("\n",2);
                append(result, token, market, fields[0], fields[1], e2.getValue());
            }
            var ships = cargo.getMothballedShips();
            if (ships != null) for (var ship : ships.getMembersListCopy())
                append(result, token, market, "SHIP", ship.getId(), 1);
            if (cargo.getCredits() != null) append(result, token, market, "CREDITS", "credits", cargo.getCredits().get());
        }
        return result;
    }

    private static void append(List<Lot> result, String token, String market, String kind, String item, float count) {
        if (item != null && !item.isBlank() && item.length() <= 440 && Float.isFinite(count) && count > 0f && count <= 100_000_000f)
            result.add(new Lot(token, market, kind, item, count));
    }

    private static String[] key(CargoStackAPI stack) {
        if (stack == null) return null;
        if (stack.isSpecialStack() && stack.getSpecialDataIfSpecial() != null) {
            var data = stack.getSpecialDataIfSpecial();
            return new String[]{"SPECIAL", CoopMarketSync.specialItemId(data.getId(), data.getData())};
        }
        if (stack.isCommodityStack()) return new String[]{"COMMODITY", stack.getCommodityId()};
        if (stack.isWeaponStack() && stack.getWeaponSpecIfWeapon() != null)
            return new String[]{"WEAPON", stack.getWeaponSpecIfWeapon().getWeaponId()};
        if (stack.isFighterWingStack() && stack.getFighterWingSpecIfWing() != null)
            return new String[]{"FIGHTER", stack.getFighterWingSpecIfWing().getId()};
        return null;
    }

    private static Object cargoKey(Lot l) {
        return "SPECIAL".equals(l.kind())
                ? new SpecialItemData(CoopMarketSync.specialId(l.item()), CoopMarketSync.specialData(l.item())) : l.item();
    }

    private static CargoAPI.CargoItemType cargoType(Lot l) {
        return switch (l.kind()) {
            case "SPECIAL" -> CargoAPI.CargoItemType.SPECIAL;
            case "COMMODITY" -> CargoAPI.CargoItemType.RESOURCES;
            case "WEAPON" -> CargoAPI.CargoItemType.WEAPONS;
            case "FIGHTER" -> CargoAPI.CargoItemType.FIGHTER_CHIP;
            default -> throw new IllegalArgumentException("Not a stack");
        };
    }

    public static float stock(CargoAPI cargo, Lot lot, String player) {
        return stock(cargo, lot, player, player);
    }

    public static float stock(CargoAPI cargo, Lot lot, String claimant, String stockPlayer) {
        if ("SHIP".equals(lot.kind())) {
            var mothballed = cargo.getMothballedShips();
            if (mothballed == null) return 0f;
            String ship = CoopMemberIds.wireId(claimant, lot.item());
            return mothballed.getMembersListCopy().stream().anyMatch(member ->
                    CoopMemberIds.matchesLocal(ship, member.getId(), stockPlayer)) ? 1f : 0f;
        }
        if ("CREDITS".equals(lot.kind())) return cargo.getCredits() == null ? Float.NaN : cargo.getCredits().get();
        return cargo.getQuantity(cargoType(lot), cargoKey(lot));
    }

    /** Compare the original shared balance before applying a persisted allocation or its reversal. */
    public static boolean adjustShared(CargoAPI cargo,Lot lot,float before,boolean returning) {
        if (cargo==null || "SHIP".equals(lot.kind()) || !Float.isFinite(before) || before<0f) return false;
        float expected=before+(returning?lot.count():-lot.count());
        if (!Float.isFinite(expected) || expected<0f || expected==before) return false;
        float actual=stock(cargo,lot,"");
        if (actual==expected) return true;
        if (actual!=before) return false;
        if ("CREDITS".equals(lot.kind())) cargo.getCredits().set(expected);
        else if (returning) cargo.addItems(cargoType(lot),cargoKey(lot),lot.count());
        else cargo.removeItems(cargoType(lot),cargoKey(lot),lot.count());
        return stock(cargo,lot,"")==expected;
    }

    public static String recover(SectorAPI sector, String campaign, String owner, Lot lot, String operation, String proof,
                                 Map<String, String> receipts) {
        var save = sector.getPersistentData();
        if (!owned(save, lot.archive(), campaign, owner) || !(table(save, ARCHIVES).get(lot.archive()) instanceof List<?> row)
                || row.size() < 2 || !lot.market().equals(row.get(0)) || !(row.get(1) instanceof CargoAPI source)) return "REFUSED";
        var fleet = sector.getPlayerFleet();
        if (fleet == null || fleet.getBattle() != null || fleet.getCargo() == null || fleet.getCargo() == source) return "WAIT";
        String prior = receipts.get(operation);
        if (prior != null && prior.equals(proof + ".done")) return "APPLIED";
        if ("SHIP".equals(lot.kind())) {
            String result = moveShip(save, fleet.getFleetData(), source, owner, lot, operation, proof, prior, receipts);
            if (!"APPLIED".equals(result)) return result;
        } else {
            String result = moveStack(source, fleet.getCargo(), owner, lot, operation, proof, prior, receipts);
            if (!"APPLIED".equals(result)) return result;
        }
        bind(save, lot.archive(), campaign, owner);
        receipts.put(operation, proof + ".done");
        return "APPLIED";
    }

    @SuppressWarnings("unchecked")
    private static String moveShip(Map<String, Object> save, com.fs.starfarer.api.campaign.FleetDataAPI inventory,
            CargoAPI source, String owner, Lot lot, String operation, String proof, String prior, Map<String, String> receipts) {
        var mothballed = source.getMothballedShips();
        if (mothballed == null || inventory == null) return "REFUSED";
        var moves = (Map<String, FleetMemberAPI>) save.computeIfAbsent(SHIP_MOVES, ignored -> new LinkedHashMap<>());
        FleetMemberAPI ship = moves.get(operation);
        if (prior == null) {
            var ships = mothballed.getMembersListCopy().stream().filter(m -> lot.item().equals(m.getId())).toList();
            if (ships.size() != 1 || inventory.getMembersListCopy().stream().anyMatch(m ->
                    CoopMemberIds.matchesLocal(CoopMemberIds.wireId(owner, lot.item()), m.getId(), owner))) return "REFUSED";
            ship = ships.get(0);
            moves.put(operation, ship);
            receipts.put(operation, proof + ".ship");
        } else if (!prior.equals(proof + ".ship") || ship == null || !lot.item().equals(ship.getId())) {
            return "REVIEW";
        }
        if (mothballed.getMembersListCopy().contains(ship)) mothballed.removeFleetMember(ship);
        if (mothballed.getMembersListCopy().contains(ship)) return "WAIT";
        if (!inventory.getMembersListCopy().contains(ship)) {
            if (inventory.getMembersListCopy().stream().anyMatch(m -> lot.item().equals(m.getId()))) return "WAIT";
            inventory.addFleetMember(ship);
        }
        if (!inventory.getMembersListCopy().contains(ship)) return "WAIT";
        receipts.put(operation, proof + ".done");
        moves.remove(operation);
        return "APPLIED";
    }

    private static String moveStack(CargoAPI source, CargoAPI destination, String owner, Lot lot, String operation,
                                    String proof, String prior, Map<String, String> receipts) {
        float from = stock(source, lot, owner), to = stock(destination, lot, owner);
        float originalFrom, originalTo;
        if (prior == null) {
            originalFrom = from;
            originalTo = to;
        } else {
            var receipt = prior.split("\\|", -1);
            if (receipt.length != 3 || !proof.equals(receipt[0])) return "REVIEW";
            originalFrom = Float.parseFloat(receipt[1]);
            originalTo = Float.parseFloat(receipt[2]);
        }
        float expectedFrom = originalFrom - lot.count(), expectedTo = originalTo + lot.count();
        if (!Float.isFinite(expectedFrom) || !Float.isFinite(expectedTo) || expectedFrom < 0f
                || expectedFrom == originalFrom || expectedTo == originalTo) return "REFUSED";
        if (from == expectedFrom && to == expectedTo) return "APPLIED";
        if (to != originalTo || (from != originalFrom && from != expectedFrom)) return "REVIEW";
        receipts.put(operation, proof + "|" + Float.toHexString(originalFrom) + "|" + Float.toHexString(originalTo));
        if ("CREDITS".equals(lot.kind())) {
            if (from == originalFrom) source.getCredits().set(expectedFrom);
            if (stock(source, lot, owner) == expectedFrom) destination.getCredits().set(expectedTo);
        } else {
            var type = cargoType(lot);
            var data = cargoKey(lot);
            if (from == originalFrom) source.removeItems(type, data, lot.count());
            if (stock(source, lot, owner) == expectedFrom) destination.addItems(type, data, lot.count());
        }
        return stock(source, lot, owner) == expectedFrom && stock(destination, lot, owner) == expectedTo ? "APPLIED" : "WAIT";
    }
}
