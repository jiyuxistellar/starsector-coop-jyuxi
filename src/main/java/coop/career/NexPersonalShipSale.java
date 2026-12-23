package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.HubMissionResult;
import com.fs.starfarer.api.impl.campaign.rulecmd.AddRemoveCommodity;
import com.fs.starfarer.api.impl.campaign.rulecmd.RemoveShip;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.Pair;
import coop.net.CoopJson;
import coop.util.CoopLog;
import exerelin.campaign.intel.missions.BuyShip;
import exerelin.utilities.NexConfig;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.invoke.VarHandle;
import java.text.ParseException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Settles the exact selected ship of the acting player, using the original Nex price and refunds. */
public final class NexPersonalShipSale {
    private static final String MISSION = "nex_bShip";
    private static final String ORDERS = "nexPersonalShipSaleOrders";
    private static final String OFFERS = "coop.nex.personalShipSaleOffers.v1";
    private static final Handles API = handles();
    private record Handles(VarHandle member, MethodHandle price, MethodHandle eligible,
                           MethodHandle sMods, MethodHandle reputation) {}

    private static Handles handles() {
        try {
            var access = MethodHandles.privateLookupIn(BuyShip.class, MethodHandles.lookup());
            var hubAccess = MethodHandles.privateLookupIn(BaseHubMission.class, MethodHandles.lookup());
            return new Handles(access.findVarHandle(BuyShip.class, "member", FleetMemberAPI.class),
                    access.findVirtual(BuyShip.class, "getPrice", MethodType.methodType(float.class)),
                    access.findVirtual(BuyShip.class, "getEligibleShips", MethodType.methodType(List.class, boolean.class)),
                    access.findVirtual(BuyShip.class, "getSModSpending", MethodType.methodType(Pair.class, FleetMemberAPI.class)),
                    hubAccess.findVirtual(BaseHubMission.class, "adjustRep", MethodType.methodType(
                            void.class, TextPanelAPI.class, HubMissionResult.class, RepActions.class)));
        } catch (ReflectiveOperationException unavailable) {
            return null;
        }
    }

    private record Quote(BuyShip offer, FleetMemberAPI member, int credits) {}

    private record Order(String player, String fleet, String ship, int credits, String core, int points, float bonusFraction) {
        String wire() {
            return json(Map.of("player", player, "fleet", fleet, "ship", ship, "credits", credits,
                    "core", core, "points", points, "bonusFraction", Float.toHexString(bonusFraction)));
        }

        static Order read(String wire) {
            var row = CoopJson.parseObject(wire);
            return new Order((String) row.get("player"), (String) row.get("fleet"), (String) row.get("ship"),
                    ((Number) row.get("credits")).intValue(), (String) row.get("core"),
                    ((Number) row.get("points")).intValue(), Float.parseFloat((String) row.get("bonusFraction")));
        }
    }

    private static Quote quote(SectorAPI sector, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        if (API == null || dialog == null || dialog.getInteractionTarget() == null || scopes == null) return null;
        var scope = scopes.get(MemKeys.LOCAL);
        if (scope == null || !MISSION.equals(scope.getString("$missionId"))
                || !(scope.get("$nex_bShip_ref2") instanceof BuyShip offer) || offer.getClass() != BuyShip.class
                || !(scope.get("$nex_bShip_member") instanceof FleetMemberAPI member)
                || API.member().get(offer) != member || !MISSION.equals(offer.getMissionId())) return null;
        var target = dialog.getInteractionTarget();
        var giver = offer.getPerson();
        var fleet = sector.getPlayerFleet();
        if (giver == null || giver != target.getActivePerson() || giver.getMarket() == null
                || giver.getMarket() != target.getMarket() || !ownsExactShip(fleet, member)) return null;
        try {
            List<?> eligible = (List<?>) API.eligible().invokeExact(offer, false);
            float value = (float) API.price().invokeExact(offer);
            if (eligible.stream().noneMatch(ship -> ship == member) || !Float.isFinite(value)
                    || value < 1 || value > 100_000_000f) return null;
            String price = Misc.getWithDGS(value);
            if (!price.equals(scope.getString("$nex_bShip_price"))) return null;
            int credits = Misc.getFormat().parse(price).intValue();
            float before = fleet.getCargo().getCredits().get();
            if (!Float.isFinite(before) || Math.round((double) (before + credits)) - Math.round((double) before) != credits)
                return null;
            return new Quote(offer, member, credits);
        } catch (RuntimeException | LinkageError | ParseException stale) {
            return null;
        } catch (Throwable failure) {
            if (failure instanceof Error error) throw error;
            return null;
        }
    }

    static boolean ownsExactShip(CampaignFleetAPI fleet, FleetMemberAPI selected) {
        if (fleet == null || fleet.getFleetData() == null || fleet.getCargo() == null || fleet.getNumShips() <= 1
                || selected == null || selected.isFighterWing() || selected.getId() == null || selected.getId().isBlank())
            return false;
        FleetMemberAPI identified = null;
        for (var member : fleet.getFleetData().getMembersListCopy()) {
            if (!selected.getId().equals(member.getId())) continue;
            if (identified != null) return false;
            identified = member;
        }
        return identified == selected;
    }

    private static String saleId(String player, FleetMemberAPI member) {
        return CareerBoard.hash(player + "|" + member.getId());
    }

    private static Map<String, String> receipts(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), "nexPersonalShipSales");
    }

    public static boolean currentQuote(SectorAPI sector, String player, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var quote = quote(sector, dialog, scopes);
        return quote != null && quote.offer().getCurrentStage() == null
                && !receipts(sector).containsKey(saleId(player, quote.member()));
    }

    public static boolean settle(SectorAPI sector, String player, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var quote = quote(sector, dialog, scopes);
        if (quote == null || quote.offer().getCurrentStage() == null)
            return message(dialog, "所选舰船或报价已改变，请重选一艘本人仍持有的舰船。");
        var id = saleId(player, quote.member());
        if (receipts(sector).containsKey(id)) return message(dialog, "这艘船已有出售记录。");
        var fleet = sector.getPlayerFleet();
        var order = order(player, fleet, quote);
        if (order == null) return message(dialog, "目前无法读取原船的出售与返还条件。");
        orders(sector).put(id, order.wire());
        offers(sector).put(id, quote.offer());
        receipts(sector).put(id, "REMOVING");
        try {
            resume(sector, id, order, quote.offer(), dialog);
        } catch (RuntimeException | LinkageError interrupted) {
            CoopLog.warn(NexPersonalShipSale.class, "Native ship sale awaits readback " + id, interrupted);
        }
        String state = receipts(sector).get(id);
        if (state == null) return message(dialog, "本次出售未成交，原舰仍在本人的编队。");
        if (!"DONE".equals(state)) return message(dialog, "出售已登记，正在核对本人原舰及船款。");
        if (dialog.getVisualPanel() != null) dialog.getVisualPanel().showPersonInfo(quote.offer().getPerson(), true);
        if (dialog.getTextPanel() != null) {
            AddRemoveCommodity.addCreditsGainText(quote.credits(), dialog.getTextPanel());
            RemoveShip.addShipLossText(quote.member(), dialog.getTextPanel());
        }
        return true;
    }

    private static Order order(String player, CampaignFleetAPI fleet, Quote quote) {
        var member = quote.member();
        if (fleet.getId() == null || fleet.getId().isBlank()) return null;
        try {
            var captain = member.getCaptain();
            String core = captain != null && captain.isAICore() && !Misc.isUnremovable(captain) ? captain.getAICoreId() : "";
            if (core == null || (!core.isEmpty() && (Global.getSettings() == null
                    || Global.getSettings().getCommoditySpec(core) == null))) return null;
            var spending = (Pair<?, ?>) API.sMods().invokeExact(quote.offer(), member);
            int installed = (Integer) spending.one;
            float unrefunded = installed - (Float) spending.two;
            if (installed < 0 || !Float.isFinite(unrefunded)) return null;
            int points = 0;
            float bonusFraction = 0f;
            if (unrefunded >= 0f) {
                points = NexConfig.buyShipRefundFullSP ? installed : (int) unrefunded;
                bonusFraction = NexConfig.buyShipRefundFullSP ? 0f : unrefunded % 1f;
            }
            return new Order(player, fleet.getId(), member.getId(), quote.credits(), core, points, bonusFraction);
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        } catch (Throwable failure) {
            if (failure instanceof Error error) throw error;
            return null;
        }
    }

    static void advance(SectorAPI sector, String player) {
        if (API == null || sector == null || sector != Global.getSector() || !sector.getPersistentData().containsKey(OFFERS)) return;
        var pinned = offers(sector);
        for (String id : List.copyOf(pinned.keySet())) {
            String wire = orders(sector).get(id);
            if (wire == null) continue;
            var order = Order.read(wire);
            if (!player.equals(order.player())) continue;
            try {
                resume(sector, id, order, pinned.get(id), null);
            } catch (RuntimeException | LinkageError interrupted) {
                CoopLog.warn(NexPersonalShipSale.class, "Native ship sale awaits readback " + id, interrupted);
            }
        }
    }

    private static void resume(SectorAPI sector, String id, Order order, BuyShip offer, InteractionDialogAPI dialog) {
        var fleet = sector.getPlayerFleet();
        if (fleet == null || fleet.getBattle() != null || !order.fleet().equals(fleet.getId()) || fleet.getFleetData() == null
                || offer == null || offer.getCurrentStage() == null || !(API.member().get(offer) instanceof FleetMemberAPI member)
                || !order.ship().equals(member.getId()) || !id.equals(saleId(order.player(), member))) return;
        var receipts = receipts(sector);
        String state = receipts.get(id);
        if ("REMOVING".equals(state)) {
            if (hasShip(fleet, order.ship())) {
                if (!ownsExactShip(fleet, member)) return;
                fleet.getFleetData().removeFleetMember(member);
                if (hasShip(fleet, order.ship())) {
                    close(sector, id, false);
                    return;
                }
            }
            receipts.put(id, "CREDIT");
            state = "CREDIT";
        }
        var transfers = new CareerTransfers(sector.getPersistentData(), "nex.bShip." + order.player());
        if ("CREDIT".equals(state)) {
            if (hasShip(fleet, order.ship())) return;
            var credit = new CareerTransfers.Effect(id + ".shipSale", order.player(), "CREDITS", "", "", order.credits());
            String paid = transfers.apply(order.player(), credit, fleet);
            if ("REFUSED".equals(paid)) {
                receipts.put(id, "RETURN");
                state = "RETURN";
            } else {
                if (!"APPLIED".equals(paid)) return;
                receipts.put(id, "PAID");
                state = "PAID";
            }
        }
        if ("RETURN".equals(state)) {
            if (!hasShip(fleet, order.ship())) fleet.getFleetData().addFleetMember(member);
            if (fleet.getFleetData().getMembersListCopy().stream().anyMatch(ship -> ship == member)) close(sector, id, false);
            return;
        }
        if (!"PAID".equals(state)) return;
        if (!order.core().isEmpty() && !"APPLIED".equals(transfers.apply(order.player(),
                new CareerTransfers.Effect(id + ".core", order.player(), "COMMODITY", order.core(), "", 1), fleet))) return;
        var stats = sector.getPlayerStats();
        if (order.points() > 0 && (stats == null || !"APPLIED".equals(transfers.apply(order.player(),
                new CareerTransfers.Effect(id + ".sMods", order.player(), "STORY", "", "", order.points()), fleet)))) return;
        var text = dialog == null ? null : dialog.getTextPanel();
        if (order.bonusFraction() > 0f && (stats == null || !bonusRefund(stats, order.bonusFraction(), receipts, id, text))) return;
        try {
            API.reputation().invokeExact((BaseHubMission) offer, text, (HubMissionResult) null, RepActions.MISSION_SUCCESS);
        } catch (Throwable failure) {
            if (failure instanceof Error error) throw error;
            if (failure instanceof RuntimeException runtime) throw runtime;
            throw new IllegalStateException("Could not finish the original ship-sale reputation", failure);
        }
        offer.callEvent("nex_bShipPostAccept", dialog, Misc.tokenize("addContacts"), Map.of());
        close(sector, id, true);
        if (text != null && !order.core().isEmpty()) AddRemoveCommodity.addCommodityGainText(order.core(), 1, text);
    }

    private static boolean bonusRefund(MutableCharacterStatsAPI stats, float fraction, Map<String, String> receipts, String id,
                                       TextPanelAPI text) {
        String key = id + ".bonus";
        var raw = receipts.get(key);
        long current = stats.getBonusXp(), before, after;
        if (raw == null) {
            before = current;
            after = Math.addExact(before, Math.round(stats.getBonusXPForSpendingStoryPointBeforeSpendingIt() * fraction));
            receipts.put(key, json(List.of(before, after)));
        } else {
            var bounds = (List<?>) CoopJson.parse(raw);
            before = ((Number) bounds.get(0)).longValue();
            after = ((Number) bounds.get(1)).longValue();
        }
        if (current == before && before != after) stats.addBonusXP(after - before, text != null, text, false);
        return stats.getBonusXp() == after;
    }

    private static boolean hasShip(CampaignFleetAPI fleet, String shipId) {
        return fleet.getFleetData().getMembersListCopy().stream().anyMatch(ship -> shipId.equals(ship.getId()));
    }

    private static void close(SectorAPI sector, String id, boolean completed) {
        if (completed) receipts(sector).put(id, "DONE");
        else receipts(sector).remove(id);
        receipts(sector).remove(id + ".bonus");
        orders(sector).remove(id);
        offers(sector).remove(id);
    }

    private static Map<String, String> orders(SectorAPI sector) {
        return CareerBoard.table(sector.getPersistentData(), ORDERS);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, BuyShip> offers(SectorAPI sector) {
        return (Map<String, BuyShip>) sector.getPersistentData().computeIfAbsent(OFFERS, key -> new LinkedHashMap<>());
    }

    private static boolean message(InteractionDialogAPI dialog, String message) {
        if (dialog != null && dialog.getTextPanel() != null) dialog.getTextPanel().addPara(message);
        return true;
    }
}
