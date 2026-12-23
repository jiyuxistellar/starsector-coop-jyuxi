package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.BaseSalvageSpecial.ExtraSalvage;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import coop.save.CoopDebrisArchive.Materials;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** RC8 disables the scavenging ability after one roll, even at positive residual density.
 * Only a separately witnessed, permanent native cargo container can be collected afterwards.
 * Temporary, special and mission drops never qualify as an independent handoff. */
final class DebrisExtraStock {
    private DebrisExtraStock() {}
    private static void require(boolean ok) {
        if (!ok) throw new IllegalStateException("B16 missing or changed fixed stock");
    }
    // RC8 also lets producers write the ordinary slot with a timer, even 0 days.
    // Only the permanent sentinel can witness independent stock across a cut.
    static final String UNSTABLE_STOCK = "B16 temporary or unverified stock lifetime";
    private static void requirePermanent(MemoryAPI memory) {
        if (memory.getExpire(BaseSalvageSpecial.EXTRA_SALVAGE) != -1f)
            throw new IllegalStateException(UNSTABLE_STOCK);
    }

    // Equal manifests do not prove the field owns the actual cargo object. Recheck at
    // every capture (including debit), and on both sides of a recovered move.
    private static void requireIndependent(DebrisFieldTerrainPlugin field,ExtraSalvage stock) {
        var host=com.fs.starfarer.api.Global.getSector().getPlayerFleet();
        require(host!=null && stock.cargo!=null && stock.cargo!=host.getCargo());
        for (var fleet:field.getEntity().getContainingLocation().getFleets())
            require(fleet!=null && stock.cargo!=fleet.getCargo());
    }

    static String capture(DebrisFieldTerrainPlugin field, DebrisHostJournal.Ticket t) {
        var memory=field.getEntity().getMemoryWithoutUpdate();
        require(!memory.contains(BaseSalvageSpecial.TEMP_EXTRA_SALVAGE)
                && !memory.contains(MemFlags.SALVAGE_SPECIAL_DATA));
        var extra=BaseSalvageSpecial.getExtraSalvage(memory);
        if (extra==null) {
            require(!memory.contains(BaseSalvageSpecial.EXTRA_SALVAGE));
            return "";
        }
        requirePermanent(memory);
        requireIndependent(field,extra);
        var effects=SalvageAssets.manifest(extra.cargo,"wreck-loot:"+t.id()+":",t.owner());
        require(!effects.isEmpty());
        return json(Map.of("site",t.site(),"assets",effects.stream().map(CareerTransfers.Effect::wire).toList()));
    }

    static boolean ordinary(DebrisFieldTerrainPlugin field, CampaignFleetAPI actor) {
        var cargo=BaseSalvageSpecial.getExtraSalvage(field.getEntity()).cargo;
        return cargo!=actor.getCargo() && cargo!=com.fs.starfarer.api.Global.getSector().getPlayerFleet().getCargo()
                && (cargo.getCredits()==null || cargo.getCredits().get()==0f)
                && (cargo.getMothballedShips()==null || cargo.getMothballedShips().getMembersListCopy().isEmpty())
                && cargo.getStacksCopy().stream().allMatch(s->s.isCommodityStack() && s.getSize()>0);
    }

    static NativeDebrisRoll.Output fixed(String stock,SharedDebrisSalvage.Cursor start) {
        var none=new Materials(0,0);
        return new NativeDebrisRoll.Output(none,none,start,stock);
    }

    private static final String MOVES="coop.career.debrisExtraMoves.v1";

    // Keep both references in the same H save graph as the terrain. Recreating an equal-looking
    // object, or merely seeing an empty slot, never proves that our replacement happened.
    private record Move(ExtraSalvage original, ExtraSalvage replacement) {}
    private static Move checkedMove(DebrisFieldTerrainPlugin field,Map<String,Object> save,DebrisHostJournal.Ticket t,String seal) {
        if (!(save.get(MOVES) instanceof Map<?,?> table) || !(table.get(t.id()) instanceof List<?> link)
                || link.size()!=4 || !t.binding().equals(link.get(0)) || !seal.equals(link.get(1))
                || !(link.get(2) instanceof ExtraSalvage original) || !(link.get(3) instanceof ExtraSalvage after)
                || original==after || original.cargo==null || after.cargo==null || original.cargo==after.cargo)
            throw new IllegalStateException("B16 lost original stock binding");
        requireIndependent(field,original);
        requireIndependent(field,after);
        return new Move(original,after);
    }

    @SuppressWarnings("unchecked")
    static void bind(Map<String,Object> save,DebrisFieldTerrainPlugin field,DebrisHostJournal.Ticket t,
                     String expected,String seal) {
        require(!expected.isEmpty() && expected.equals(capture(field,t)));
        var source=BaseSalvageSpecial.getExtraSalvage(field.getEntity());
        var moves=(Map<String,Object>)save.computeIfAbsent(MOVES,ignored -> new LinkedHashMap<String,Object>());
        if (!moves.containsKey(t.id())) {
            var empty=com.fs.starfarer.api.Global.getFactory().createCargo(true);
            require(empty!=null && empty!=source.cargo && empty.isEmpty());
            moves.put(t.id(),new ArrayList<>(List.of(t.binding(),seal,source,new ExtraSalvage(empty))));
        }
        require(checkedMove(field,save,t,seal).original()==source);
    }

    static void takeBound(Map<String,Object> save,DebrisFieldTerrainPlugin field,DebrisHostJournal.Ticket t,
                          String expected,String seal) {
        var move=checkedMove(field,save,t,seal);
        var memory=field.getEntity().getMemoryWithoutUpdate();
        var current=BaseSalvageSpecial.getExtraSalvage(memory);
        if (current==move.replacement()) {
            requirePermanent(memory);
            return;
        }
        require(current==move.original() && move.replacement().cargo.isEmpty() && expected.equals(capture(field,t)));
        memory.set(BaseSalvageSpecial.EXTRA_SALVAGE,move.replacement(),-1f);
        require(BaseSalvageSpecial.getExtraSalvage(memory)==move.replacement());
        requirePermanent(memory);
    }

    static void finish(Map<String,Object> save,DebrisFieldTerrainPlugin field,DebrisHostJournal.Ticket t,String seal) {
        if (!(save.get(MOVES) instanceof Map<?,?> table) || !table.containsKey(t.id())) return;
        var move=checkedMove(field,save,t,seal);
        var memory=field.getEntity().getMemoryWithoutUpdate();
        var current=BaseSalvageSpecial.getExtraSalvage(memory);
        // A replacement wrapper can still point at the exact cargo being paid to B.
        // Independent later additions, even of identical quantities, are not ours to erase.
        require(current==null || current!=move.original() && current.cargo!=move.original().cargo);
        // A mod can append another stock after our write. Do not clear that cargo or a different slot.
        if (current==move.replacement() && current.cargo.isEmpty()) {
            requirePermanent(memory);
            memory.unset(BaseSalvageSpecial.EXTRA_SALVAGE);
            require(!memory.contains(BaseSalvageSpecial.EXTRA_SALVAGE));
        }
        table.remove(t.id());
        if (table.isEmpty()) save.remove(MOVES,table);
    }
}
