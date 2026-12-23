package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.CargoStackAPI;
import com.fs.starfarer.api.campaign.SpecialItemData;
import coop.net.CoopJson;
import coop.save.CoopGuestFleetImage;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Portable native salvage stacks, including fractional cargo and an individually identified stored hull. */
final class SalvageAssets {
    static final String KIND="SALVAGE_ASSET";
    private SalvageAssets() {}

    static List<CareerTransfers.Effect> manifest(CargoAPI cargo,String prefix,String owner) {
        var rows=new ArrayList<CareerTransfers.Effect>();
        float credits=cargo.getCredits()==null?0f:cargo.getCredits().get();
        if (!Float.isFinite(credits) || credits<0f) throw new IllegalArgumentException("invalid salvage credits");
        if (credits>0f) rows.add(stack(prefix+"credits",owner,"CREDITS","credits",null,credits));
        for (var cargoStack:cargo.getStacksCopy()) {
            if (cargoStack==null || cargoStack.isNull()) continue;
            String key=prefix+rows.size();
            float quantity=cargoStack.getSize();
            String type=switch(cargoStack.getType()) {
                case RESOURCES -> "COMMODITY";
                case WEAPONS -> "WEAPON";
                case FIGHTER_CHIP -> "FIGHTER";
                case SPECIAL -> "SPECIAL";
                default -> throw new IllegalArgumentException("unknown salvage stack");
            };
            if ("SPECIAL".equals(type)) {
                var item=cargoStack.getSpecialDataIfSpecial();
                if (item==null) throw new IllegalArgumentException("missing special salvage item");
                rows.add(stack(key,owner,type,item.getId(),item.getData(),quantity));
            } else rows.add(stack(key,owner,type,stackId(cargoStack,type),null,quantity));
        }
        var mothballed=cargo.getMothballedShips();
        if (mothballed!=null) for (var ship:mothballed.getMembersListCopy()) {
            String image=CoopGuestFleetImage.portableFleetAsset(CoopGuestFleetImage.captureFleetAsset(ship,null));
            rows.add(new CareerTransfers.Effect(prefix+rows.size(),owner,KIND,ship.getId(),json(List.of("SHIP",image)),1));
        }
        return List.copyOf(rows);
    }

    private static String stackId(CargoStackAPI stack,String type) {
        if (stack.getData() instanceof String id && !id.isBlank()) return id;
        return switch(type) {
            case "COMMODITY" -> stack.getCommodityId();
            case "WEAPON" -> stack.getWeaponSpecIfWeapon().getWeaponId();
            case "FIGHTER" -> stack.getFighterWingSpecIfWing().getId();
            default -> throw new IllegalArgumentException("missing salvage item");
        };
    }

    private static CareerTransfers.Effect stack(String id,String owner,String type,String item,String data,float amount) {
        if (!Float.isFinite(amount) || amount<=0f) throw new IllegalArgumentException("invalid salvage quantity");
        if (amount==(int)amount && amount<=100_000_000 && !"SPECIAL".equals(type))
            return new CareerTransfers.Effect(id,owner,type,"CREDITS".equals(type)?"":item,"",(int)amount);
        return new CareerTransfers.Effect(id,owner,KIND,item,
                json(List.of(type,Float.toHexString(amount),data==null?"0":"1"+data)),1);
    }

    static boolean valid(String id,String item,String payload,int count) {
        if (count!=1 || item.isBlank() || !(id.startsWith("wreck-loot:") || id.contains(".fragments.loot."))) return false;
        try {
            var row=(List<?>)CoopJson.parse(payload);
            if (row.size()==2 && "SHIP".equals(row.get(0))) return row.get(1) instanceof String s && !s.isBlank();
            if (row.size()!=3 || !(row.get(0) instanceof String type) || !(row.get(2) instanceof String data)) return false;
            float amount=Float.parseFloat((String)row.get(1));
            if (!Float.isFinite(amount) || amount<=0f) return false;
            return switch(type) {
                case "CREDITS","COMMODITY","WEAPON","FIGHTER" -> "0".equals(data);
                case "SPECIAL" -> "0".equals(data) || data.startsWith("1");
                default -> false;
            };
        } catch (RuntimeException malformed) {
            return false;
        }
    }

    static String creditAmount(CareerTransfers.Effect effect) {
        if ("CREDITS".equals(effect.kind())) return Integer.toString(effect.quantity());
        if (!KIND.equals(effect.kind())) return null;
        var row=(List<?>)CoopJson.parse(effect.payload());
        return "CREDITS".equals(row.get(0))?CareerAssetCheckpoint.exact(Float.parseFloat((String)row.get(1))).toPlainString():null;
    }

    static String applyCheckpoint(Map<String,Object> book,CareerTransfers.Effect effect,CampaignFleetAPI fleet) {
        String kind=effect.kind();
        String extra="0";
        float quantity=effect.quantity();
        if (KIND.equals(kind)) {
            var row=(List<?>)CoopJson.parse(effect.payload());
            kind=(String)row.get(0);
            if ("SHIP".equals(kind)) return ship(book,effect,(String)row.get(1),fleet);
            quantity=Float.parseFloat((String)row.get(1));
            extra=(String)row.get(2);
        }
        var cargo=fleet.getCargo();
        if ("CREDITS".equals(kind)) return CareerAssetCheckpoint.credit(book,effect,cargo,new java.math.BigDecimal(creditAmount(effect)));
        if ("COMMODITY".equals(kind)) return SalvageCommodityReserve.apply(book,effect,cargo,SalvageCommodityReserve.commodityAmount(effect));
        var type=switch(kind) {
            case "COMMODITY" -> CargoAPI.CargoItemType.RESOURCES;
            case "WEAPON" -> CargoAPI.CargoItemType.WEAPONS;
            case "FIGHTER" -> CargoAPI.CargoItemType.FIGHTER_CHIP;
            case "SPECIAL", NativeIndustryOutputs.SPECIAL -> CargoAPI.CargoItemType.SPECIAL;
            default -> null;
        };
        if (type==null || quantity<=0) return "REFUSED";
        Object item=switch(kind) {
            case "SPECIAL" -> new SpecialItemData(effect.item(),"0".equals(extra)?null:extra.substring(1));
            case NativeIndustryOutputs.SPECIAL -> NativeIndustryOutputs.special(effect);
            default -> effect.item();
        };
        float before=balance(cargo,type,item);
        float after=before+quantity;
        if (!Float.isFinite(before) || !Float.isFinite(after) || !Float.isFinite(quantity)
                || CareerAssetCheckpoint.exact(after).subtract(CareerAssetCheckpoint.exact(before))
                        .compareTo(CareerAssetCheckpoint.exact(quantity))!=0) return "REFUSED";
        float count=quantity;
        return CareerAssetCheckpoint.write(book,effect,before,after,()->balance(cargo,type,item),
                ()->add(cargo,effect.kind(),type,item,count),ignored->cargo.removeItems(type,item,count),
                Map.of("quantity",Float.toHexString(count),"after",Float.toHexString(after)));
    }

    private static void add(CargoAPI cargo,String effectKind,CargoAPI.CargoItemType type,Object item,float count) {
        switch(effectKind) {
            case "COMMODITY" -> cargo.addCommodity((String)item,count);
            case "WEAPON" -> cargo.addWeapons((String)item,(int)count);
            case "FIGHTER" -> cargo.addFighters((String)item,(int)count);
            case NativeIndustryOutputs.SPECIAL, "SPECIAL" -> cargo.addSpecial((SpecialItemData)item,count);
            default -> cargo.addItems(type,item,count);
        }
    }

    private static float balance(CargoAPI cargo,CargoAPI.CargoItemType type,Object item) {
        return switch(type) {
            case RESOURCES -> cargo.getCommodityQuantity((String)item);
            case WEAPONS -> cargo.getNumWeapons((String)item);
            case FIGHTER_CHIP -> cargo.getNumFighters((String)item);
            default -> cargo.getQuantity(type,item);
        };
    }

    private static String ship(Map<String,Object> book,CareerTransfers.Effect effect,String wire,CampaignFleetAPI fleet) {
        var inventory=fleet.getFleetData();
        if (inventory.getMembersListCopy().stream().anyMatch(member->effect.item().equals(member.getId()))) return "REFUSED";
        var asset=CoopGuestFleetImage.prepareFleetAsset(wire);
        if (asset.ship()==null || asset.officer()!=null || !effect.item().equals(asset.ship().getId())) return "REFUSED";
        boolean returned=false;
        try {
            inventory.addFleetMember(asset.ship());
            returned=true;
        } catch (RuntimeException | LinkageError interrupted) {
            // The original member object can be removed safely in this invocation.
        }
        var current=inventory.getMembersListCopy().stream().filter(member->effect.item().equals(member.getId())).findFirst().orElse(null);
        if (returned && current==asset.ship()) return CareerAssetCheckpoint.record(book,effect,"APPLIED",Map.of("quantity","1"));
        if (current==asset.ship()) {
            try { inventory.removeFleetMember(current); }
            catch (RuntimeException | LinkageError interrupted) { /* The final roster decides whether we can retry. */ }
        }
        if (inventory.getMembersListCopy().stream().noneMatch(member->effect.item().equals(member.getId())))
            return CareerAssetCheckpoint.retry(book,effect,"原舰未入编");
        return CareerAssetCheckpoint.record(book,effect,"REVIEW",Map.of("reason","原舰舷号仍需核对"));
    }
}
