package coop.campaign;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SubmarketPlugin.TransferAction;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.submarkets.MilitarySubmarketPlugin;
import coop.career.PersonalCommissions;
import coop.compat.CoopNexPublicAccess;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Reuses the native per-item military policy with the authenticated buyer's commission. */
final class CoopMilitaryMarketAccess extends MilitarySubmarketPlugin {
    private static final String NEX_MILITARY = "exerelin.campaign.submarkets.Nex_MilitarySubmarketPlugin";
    private static final String NEX_ALLIANCES = "exerelin.campaign.AllianceManager";
    private static final String AUTOMATED = "automated";

    private final boolean nex;
    private final String commission;

    private CoopMilitaryMarketAccess(SubmarketAPI shop, boolean nex, String commission) {
        this.nex = nex;
        this.commission = commission;
        init(shop);
    }

    static CoopMilitaryMarketAccess forActor(SectorAPI sector, SubmarketAPI shop, String player) {
        if (sector == null || shop == null || shop.getPlugin() == null || player == null || player.isBlank()) return null;
        Class<?> nativeClass = shop.getPlugin().getClass();
        boolean nex = NEX_MILITARY.equals(nativeClass.getName());
        if (!nex && nativeClass != MilitarySubmarketPlugin.class) return null;
        var faction = shop.getFaction();
        FactionAPI playerFaction = sector.getFaction(Factions.PLAYER);
        if (playerFaction == null || faction == null) return null;
        RepLevel level = faction.getRelationshipLevel(playerFaction);
        if (level == null || !level.isAtWorst(RepLevel.FAVORABLE)) return null;
        return new CoopMilitaryMarketAccess(shop, nex, PersonalCommissions.forPlayer(sector, player));
    }

    @Override
    protected boolean hasCommission() {
        String shopFaction = submarket.getFaction().getId();
        if (shopFaction.equals(commission)) return true;
        if (!nex || commission.isBlank()) return false;
        // In Nex genuine allied commissions can buy from one another. Resolve the commission of
        // this actor only; host PlayerFactionStore is not this guest's affiliation.
        try {
            Class<?> allianceType = Class.forName(NEX_ALLIANCES, false, submarket.getPlugin().getClass().getClassLoader());
            Object ownAlliance = CoopNexPublicAccess.invoke(allianceType, "getFactionAlliance", commission);
            return ownAlliance != null
                    && ownAlliance == CoopNexPublicAccess.invoke(allianceType, "getFactionAlliance", shopFaction);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    List<CoopMarketSync.StockItem> visibleStock(List<CoopMarketSync.StockItem> canonical, String hostId,
                                              CoopMarketInventory inventory) {
        var cargo = submarket.getCargoNullOk();
        if (cargo == null) return List.of();
        Set<String> allowed = new HashSet<>();
        var ships = cargo.getMothballedShips();
        if (ships != null) {
            for (var member : ships.getMembersListCopy()) {
                if (!isIllegalOnSubmarket(member, TransferAction.PLAYER_BUY)) {
                    allowed.add("SHIP:" + CoopMemberIds.wireId(hostId, inventory.memberIdOf(member)));
                }
            }
        }
        for (var stack : cargo.getStacksCopy()) {
            var item = inventory.classify(stack);
            if (item != null && !isIllegalOnSubmarket(stack, TransferAction.PLAYER_BUY)) {
                allowed.add(item.kind() + ":" + item.id());
            }
        }
        return canonical.stream().filter(item -> allowed.contains(item.key())).toList();
    }

    boolean permits(CoopMarketSync.ItemKind kind, String id, int quantity, String detail,
                    String hostId, CoopMarketInventory inventory, CoopStoredShipDetails hulls) {
        if (quantity == 0 || CoopPersonDetail.roleOf(kind) != null) return false;
        if (quantity < 0) return permitsSale(kind, id, quantity, detail, hulls);
        var cargo = submarket.getCargoNullOk();
        if (cargo == null) return false;
        if (kind == CoopMarketSync.ItemKind.SHIP) {
            if (quantity != 1 || cargo.getMothballedShips() == null) return false;
            for (FleetMemberAPI member : cargo.getMothballedShips().getMembersListCopy()) {
                if (CoopMemberIds.matchesLocal(id, inventory.memberIdOf(member), hostId)) {
                    return !isIllegalOnSubmarket(member, TransferAction.PLAYER_BUY);
                }
            }
            return false;
        }
        for (var stack : cargo.getStacksCopy()) {
            var item = inventory.classify(stack);
            if (item != null && item.kind() == kind && id.equals(item.id())) {
                return stack.getSize() >= quantity && !isIllegalOnSubmarket(stack, TransferAction.PLAYER_BUY);
            }
        }
        return false;
    }

    boolean permitsCommodity(String id, TransferAction action) {
        return !isIllegalOnSubmarket(id, action);
    }

    private boolean permitsSale(CoopMarketSync.ItemKind kind, String id, int quantity,
                                String detail, CoopStoredShipDetails hulls) {
        if (kind == CoopMarketSync.ItemKind.COMMODITY) {
            return permitsCommodity(id, TransferAction.PLAYER_SELL);
        }
        // The native market has no additional sale requirements for stocked non-ship assets.
        if (kind != CoopMarketSync.ItemKind.SHIP) return true;
        if (quantity != -1 || detail.isBlank()) return false;
        var ship = CoopShipDetail.decode(detail);
        if (!id.equals(ship.memberId())) return false;
        if (nex) return true; // Audited Nex plugin deliberately also buys automated hulls.
        if (List.of(ship.permaMods(), ship.refitMods(), ship.sMods(), ship.sModdedBuiltIns()).stream()
                .anyMatch(mods -> mods.contains(AUTOMATED))) return false;
        var member = hulls.createBaseMember(ship);
        return member != null && !isIllegalOnSubmarket(member, TransferAction.PLAYER_SELL);
    }
}
