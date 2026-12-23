package coop.save;

import coop.handshake.CoopChecksum;
import java.io.IOException;
import java.util.*;

import static com.fs.starfarer.api.impl.campaign.ids.Commodities.CREW;
import static com.fs.starfarer.api.impl.campaign.ids.Commodities.HEAVY_MACHINERY;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.compat.CoopNexCommandLedger.map;

/**
 * Detached H-side snapshot transformations. Never edit a cached image in place.
 * The regular complete-image history check still decides whether a successor may be installed.
 */
public final class CoopDebrisArchive {
    private CoopDebrisArchive() {}

    public record Materials(float crew, float machinery) {
        public Materials {
            if (!Float.isFinite(crew) || !Float.isFinite(machinery) || crew < 0 || machinery < 0)
                throw new IllegalArgumentException("invalid accident materials");
        }
        public Map<String,String> wire() {
            return Map.of(CREW, Float.toHexString(crew), HEAVY_MACHINERY, Float.toHexString(machinery));
        }
        public static Materials read(Object raw) {
            var row = map(raw);
            return new Materials(Float.valueOf((String)row.get(CREW)), Float.valueOf((String)row.get(HEAVY_MACHINERY)));
        }
        public Materials minus(Materials loss) {
            var result = new Materials(crew - loss.crew, machinery - loss.machinery);
            if ((double)result.crew + loss.crew != crew || (double)result.machinery + loss.machinery != machinery)
                throw new IllegalArgumentException("accident amount cannot be represented exactly");
            return result;
        }
    }

    static String key(String id) { return json(List.of("RESOURCES", id, "", "")); }

    private static float amount(Map<String,Object> inventory, String id) {
        return Float.parseFloat((String)inventory.getOrDefault(key(id), "0"));
    }

    static Map<String,Object> image(CoopGuestSnapshot snapshot) {
        try {
            if (snapshot.getShips().isEmpty() || CoopGuestFleetImage.completeWallet(snapshot) == null)
                throw new IllegalArgumentException("complete archive required");
            var image = CoopGuestFleetImage.unpack(snapshot.getFleetImage());
            if (CoopAssetRevision.verified(image.get("cargoRevision"),image.get("cargo")) == null)
                throw new IllegalArgumentException("missing cargo revision");
            return image;
        } catch (IOException e) { throw new IllegalArgumentException("unreadable guest image",e); }
    }

    public static Materials materials(CoopGuestSnapshot snapshot) {
        var inventory = map(image(snapshot).get("cargo"));
        var result = new Materials(amount(inventory,CREW), amount(inventory,HEAVY_MACHINERY));
        for (var item : result.wire().entrySet()) {
            double count = snapshot.getCargo().stream().filter(s -> "RESOURCES".equals(s.getType())
                    && item.getKey().equals(s.getId())).mapToDouble(CoopGuestSnapshot.CargoStack::getQuantity).sum();
            if (count != Float.valueOf(item.getValue())) throw new IllegalArgumentException("cargo summary conflict");
        }
        return result;
    }

    /** Compare full image and summary, including the asset path. A matching balance is insufficient. */
    public static String fingerprint(CoopGuestSnapshot snapshot) {
        return CoopChecksum.sha256Text(snapshot.encodeBody());
    }

    private static CoopGuestSnapshot successor(CoopGuestSnapshot original, Map<String,Object> image) {
        try {
            var copy = CoopGuestSnapshot.decodeBody(original.encodeBody());
            String packed = CoopGuestFleetImage.pack(image);
            if (packed.isEmpty()) throw new IllegalArgumentException("debris archive size");
            copy.setFleetImage(packed);
            if (!CoopGuestFleetImage.preservesAssetHistory(original,copy))
                throw new IllegalArgumentException("asset history conflict");
            return copy;
        } catch (IOException e) { throw new IllegalStateException("failed to pack debris archive", e); }
    }

    public static CoopGuestSnapshot debit(CoopGuestSnapshot original, Materials amount, String revision) {
        var remaining = materials(original).minus(amount);
        var image = image(original);
        var inventory = new TreeMap<>(map(image.get("cargo")));
        var previous = CoopAssetRevision.verified(image.get("cargoRevision"),inventory);
        var path = new ArrayList<>(previous.path());
        if (!UUID.fromString(revision).toString().equals(revision) || path.contains(revision))
            throw new IllegalArgumentException("invalid cargo successor");
        path.add(revision);
        var changes = remaining.wire();
        changes.forEach((id,hex) -> {
            float count = Float.parseFloat(hex);
            if (count == 0f) inventory.remove(key(id));
            else inventory.put(key(id), Float.toString(count));
        });
        image.put("cargo",inventory);
        image.put("cargoRevision",new CoopAssetRevision.Revision(CoopChecksum.sha256Text(json(inventory)),path).wire());
        var updated = successor(original,image);
        var stacks = new ArrayList<>(updated.getCargo());
        stacks.removeIf(item -> "RESOURCES".equals(item.getType()) && changes.containsKey(item.getId()));
        new TreeMap<>(changes).forEach((id,hex) -> {
            float count = Float.parseFloat(hex);
            if (count > 0f) stacks.add(new CoopGuestSnapshot.CargoStack("RESOURCES",id,count));
        });
        updated.setCargo(stacks);
        if (!remaining.equals(materials(updated))) throw new IllegalStateException("debit readback failed");
        return updated;
    }

    public static CoopGuestSnapshot manifest(CoopGuestSnapshot charged, String id, String batch) {
        var image = image(charged);
        var salvage = new LinkedHashMap<>(map(image.getOrDefault("wreckSalvage", Map.of())));
        var batches = new LinkedHashMap<>(map(salvage.getOrDefault("batches",Map.of())));
        if (batches.putIfAbsent(id,batch) != null) throw new IllegalArgumentException("operation already archived");
        salvage.put("batches",batches);
        image.put("wreckSalvage",salvage);
        return successor(charged,image);
    }
}
