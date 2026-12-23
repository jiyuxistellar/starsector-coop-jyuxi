package coop.fleet;

import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.loading.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Owner roster equipment, independent of runtime variant IDs that only exist on one computer. */
public final class CoopShipLoadout {
    private CoopShipLoadout() { }
    private static final String PRIVATE_VARIANT_PREFIX = "coop_fit_";
    /** Engine save-time deflation must never resolve this fitted clone back to a stock _Hull. */
    static void protect(ShipVariantAPI variant, String memberId) {
        variant.setSource(VariantSource.REFIT);
        variant.setHullVariantId(privateVariantId(memberId));
        variant.setOriginalVariant(null);
    }
    public static String privateVariantId(String memberId) {
        return PRIVATE_VARIANT_PREFIX +
                UUID.nameUUIDFromBytes(Objects.toString(memberId, "mirror").getBytes(StandardCharsets.UTF_8));
    }
    static boolean protectedVariant(ShipVariantAPI variant) {
        return variant != null && variant.getHullVariantId() != null
                && variant.getHullVariantId().startsWith(PRIVATE_VARIANT_PREFIX);
    }
    public static boolean matches(FleetMemberAPI member, String expected) {
        if (expected == null || expected.isEmpty()) return true;
        return member != null && protectedVariant(member.getVariant())
                && canonical(expected).equals(canonical(capture(member.getVariant())));
    }
    // Slot order inside one group is not equipment identity. Group order/type/autofire still are.
    static String canonical(String body) {
        List<String> rows=new ArrayList<>();
        for(String row:body.split("\n",-1)) {
            String[] parts=row.split("\\|",-1);
            if(parts.length==4 && parts[0].equals("G")) {
                String[] slots=parts[3].split(",",-1); Arrays.sort(slots);
                row=parts[0]+"|"+parts[1]+"|"+parts[2]+"|"+String.join(",",slots);
            }
            rows.add(row);
        }
        return String.join("\n",rows);
    }
    public static String difference(FleetMemberAPI member,String expected) {
        String actual=member==null?"":capture(member.getVariant());
        String[] a=canonical(actual).split("\n",-1), e=canonical(expected).split("\n",-1);
        for(int i=0;i<Math.max(a.length,e.length);i++)
            if(i>=a.length||i>=e.length||!a[i].equals(e[i]))
                return "row="+i+" expected="+(i<e.length?e[i]:"<end>")+" actual="+(i<a.length?a[i]:"<end>");
        return "privateVariant="+(member!=null&&protectedVariant(member.getVariant()));
    }
    private static String encode(String s){return Base64.getUrlEncoder().withoutPadding().encodeToString(s.getBytes(StandardCharsets.UTF_8));}
    private static String decode(String s){return new String(Base64.getUrlDecoder().decode(s),StandardCharsets.UTF_8);}
    public static String capture(ShipVariantAPI variant) {
        if(variant==null)return "";
        List<String> rows=new ArrayList<>();
        rows.add("L1|"+variant.getNumFluxVents()+"|"+variant.getNumFluxCapacitors());
        var slots=variant.getNonBuiltInWeaponSlots();
        if(slots!=null)for(String slot:new TreeSet<>(slots)) {
            String weapon=variant.getWeaponId(slot);if(weapon!=null && !weapon.isBlank())rows.add("W|"+encode(slot)+"|"+encode(weapon));
        }
        var mods=variant.getHullMods();if(mods!=null)for(String mod:new TreeSet<>(mods))rows.add("H|"+encode(mod));
        var wings=variant.getWings();if(wings!=null)for(int i=0;i<wings.size();i++)
            if(wings.get(i)!=null && !wings.get(i).isBlank())rows.add("F|"+i+"|"+encode(wings.get(i)));
        var groups=variant.getWeaponGroups();if(groups!=null)for(var group:groups) {
            StringJoiner ids=new StringJoiner(",");for(String slot:group.getSlots())ids.add(encode(slot));
            rows.add("G|"+group.getType().name()+"|"+(group.isAutofireOnByDefault()?"1":"0")+"|"+ids);
        }
        // An observed empty fit can mean the owner repaired the hull's last built-in D-mod.
        // An empty wire field is reserved for an unavailable fit.
        if(rows.size()==1 && mods==null && variant.getNumFluxVents()==0 && variant.getNumFluxCapacitors()==0)return "";
        String result=String.join("\n",rows);
        if(result.length()>16384 || rows.size()>256)throw new IllegalArgumentException("loadout exceeds roster budget");
        return result;
    }
    public static void apply(FleetMemberAPI member,String body) {
        if(body==null || body.isEmpty())return;
        if(body.length()>16384)throw new IllegalArgumentException("oversized loadout");
        String[] rows=body.split("\n",-1);if(rows.length>256)throw new IllegalArgumentException("too many loadout rows");
        String[] header=rows[0].split("\\|",-1);
        if(header.length!=3 || !header[0].equals("L1"))throw new IllegalArgumentException("loadout version");
        int vents=Integer.parseInt(header[1]),caps=Integer.parseInt(header[2]);
        if(vents<0 || caps<0 || vents>1000 || caps>1000)throw new IllegalArgumentException("loadout flux");
        ShipVariantAPI original = member.getVariant();
        ShipVariantAPI copy = original.clone();
        if (copy == null || copy == original) throw new IllegalArgumentException("loadout requires a private variant");
        copy.setSource(VariantSource.REFIT);
        Set<String> expectedMods=new HashSet<>();
        for(int i=1;i<rows.length;i++) {
            String[] row=rows[i].split("\\|",-1);
            if(row.length==2 && row[0].equals("H")) expectedMods.add(decode(row[1]));
        }
        // H rows contain the owner's effective mods. RC8 suppresses a built-in D-mod on repair.
        // A stock clone otherwise puts it back and gives Derelict Operations a spurious discount.
        var suppressed = copy.getSuppressedMods();
        if (suppressed != null) for (String id : new ArrayList<>(suppressed)) {
            if (expectedMods.contains(id)) copy.removeSuppressedMod(id);
        }
        var hull = copy.getHullSpec();
        if (hull != null && hull.getBuiltInMods() != null) for (String id : hull.getBuiltInMods()) {
            if (!expectedMods.contains(id)) copy.addSuppressedMod(id);
        }
        var permanent = copy.getPermaMods();
        if (permanent != null) for (String id : new ArrayList<>(permanent)) {
            if (!expectedMods.contains(id)) copy.removePermaMod(id);
        }
        var ordinary=copy.getNonBuiltInHullmods();
        if(ordinary!=null) for(String mod:new ArrayList<>(ordinary))
            if(!expectedMods.contains(mod)) copy.removeMod(mod);
        var oldWings=copy.getWings();
        if(oldWings!=null) for(int bay=0;bay<oldWings.size();bay++) copy.setWingId(bay,null);
        for(String slot:new ArrayList<>(copy.getNonBuiltInWeaponSlots()))copy.clearSlot(slot);
        copy.getWeaponGroups().clear();copy.setNumFluxVents(vents);copy.setNumFluxCapacitors(caps);
        Set<String> weaponSlots=new HashSet<>();
        for(int i=1;i<rows.length;i++) {
            String[] row=rows[i].split("\\|",-1);
            switch(row[0]) {
                case "W" -> {
                    if(row.length!=3 || !weaponSlots.add(decode(row[1])))throw new IllegalArgumentException("duplicate weapon slot");
                    copy.addWeapon(decode(row[1]),decode(row[2]));
                }
                case "H" -> {if(row.length!=2)throw new IllegalArgumentException("hullmod row");copy.addMod(decode(row[1]));}
                case "F" -> {
                    if(row.length!=3)throw new IllegalArgumentException("wing row");int bay=Integer.parseInt(row[1]);
                    if(bay<0 || bay>=32)throw new IllegalArgumentException("wing bay");copy.setWingId(bay,decode(row[2]));
                }
                case "G" -> {
                    if(row.length!=4 || copy.getWeaponGroups().size()>=7)throw new IllegalArgumentException("group row");
                    var group=new WeaponGroupSpec(WeaponGroupType.valueOf(row[1]));group.setAutofireOnByDefault(row[2].equals("1"));
                    if(!row[3].isEmpty())for(String slot:row[3].split(","))group.addSlot(decode(slot));
                    copy.addWeaponGroup(group);
                }
                default -> throw new IllegalArgumentException("unknown loadout row");
            }
        }
        protect(copy, member.getId());
        member.setVariant(copy,false,true); // install only the completed private copy
    }
}
