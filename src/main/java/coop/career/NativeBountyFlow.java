package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Predicate;

/** Owns bounty offers and the native evidence published with the bounty cards. */
final class NativeBountyFlow {
    record Observation(String target, String revision, String detail) { }

    private final SectorAPI sector;
    private final String host;
    private final Predicate<String> connected;
    private final Function<String, CampaignFleetAPI> actors;
    private final CareerEntitlements entitlements;
    private final NexRemnantBountyTarget targets;
    private final NexGuestMobileBounties mobile;
    private final CoopMilitaryBountyOffers military;

    NativeBountyFlow(SectorAPI sector, String host, Predicate<String> connected,
            Function<String, CampaignFleetAPI> actors, CareerEntitlements entitlements, LongSupplier clock,
            BiPredicate<String, String> docked) {
        this.sector = sector;
        this.host = host;
        this.connected = connected;
        this.actors = actors;
        this.entitlements = entitlements;
        targets = new NexRemnantBountyTarget(sector.getPersistentData());
        mobile = new NexGuestMobileBounties(sector);
        military = new CoopMilitaryBountyOffers(sector, host, clock, docked);
    }

    void advance() {
        mobile.advance();
        military.advance();
        CoopPatherBaseBounty.advance(sector, host);
        CoopGuestMilitaryBounty.reconcile(sector, host);
        NexGuestMobileBounties.reconcile(sector, null);
    }

    void release() {
        mobile.release();
        military.clear();
    }

    boolean hasPrivateOwner(IntelInfoPlugin intel) {
        return NexGuestMobileBounties.owns(sector.getPersistentData(), intel);
    }

    String prepareMilitary(String player, CoopMilitaryBountyOffers.Query query) {
        return military.prepare(player, actors.apply(player), query);
    }

    List<CareerBoard.Card> cards(String player) {
        var result = new ArrayList<>(mobile.cards(player, actors.apply(player)));
        result.addAll(military.cards(player));
        return result;
    }

    String select(String player, CareerBoard.Card card, String choice) {
        if (card.id().startsWith(NexGuestMobileBounties.PREFIX)) {
            if (host.equals(player) || !connected.test(player)) return "当前玩家不能接取这份报价";
            return mobile.accept(player, actors.apply(player), card, choice);
        }
        if (card.id().startsWith(CoopMilitaryBountyOffers.PREFIX)) return military.select(player, card, choice);
        return null;
    }

    void recordNativeAcceptance(BaseCustomBounty bounty, BiFunction<IntelInfoPlugin, String, String> assign) {
        if (!CoopGuestRemnantBounty.nativeContract(bounty)
                || bounty.getCurrentStage() != BaseCustomBounty.Stage.BOUNTY) return;
        var manager = sector.getIntelManager();
        var fleet = NexRemnantBountyTarget.exactFleet(bounty);
        if (manager == null || !manager.hasIntel(bounty) || fleet == null || fleet.isStationMode()) return;
        String id = assign.apply(bounty, host);
        var clock = sector.getClock();
        if (clock != null) targets.forIntel(id, bounty, clock.getTimestamp());
    }

    Observation observe(String id, IntelInfoPlugin intel, String owner) {
        if (!NexRemnantBountyTarget.CLASS.equals(intel.getClass().getName()) || !(intel instanceof BaseCustomBounty bounty))
            return null;
        var clock = sector.getClock();
        var target = targets.forIntel(id, bounty, clock == null ? Long.MAX_VALUE : clock.getTimestamp());
        if (target == null) return new Observation("", "", "");
        String revision = "|commander=" + target.commander();
        boolean station = target.commander().isEmpty();
        var proof = NexRemnantBattleProof.find(sector.getPersistentData(), target, station ? owner : "");
        if (proof == null) return new Observation(target.fleet(), revision, "");
        String detail = " · " + (proof.pursuit() ? "追击回合" : "交战回合")
                + (station ? "空间站已确认被击败" : "所登记的旗舰已确认失去战斗能力");
        if (NexRemnantBattleProof.nativeSuccess(bounty)) {
            detail += " · 原生任务已结算";
            NexRemnantBattleProof.recordNativeHostPayout(entitlements, id, bounty, proof, owner, host);
        }
        return new Observation(target.fleet(), revision + "|battle=" + proof.round().id(), detail);
    }
}
