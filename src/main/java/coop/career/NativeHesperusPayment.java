package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicPilgrimsPath;

import java.util.function.BiPredicate;
import java.util.function.Function;

/** Runs the Hesperus payment from the task card through the existing receipt journal. */
final class NativeHesperusPayment {
    private static final CareerBoard.Choice CHOICE = new CareerBoard.Choice(NativeHesperusReply.BRIBE,
            "支付 2,000 信用点贿赂交通管制员");

    private final NativePilgrimVisits visits;
    private final String host;
    private final Function<String, String> owner;
    private final Function<String, CampaignFleetAPI> fleet;
    private final BiPredicate<String, String> docked;

    NativeHesperusPayment(NativePilgrimVisits visits, String host, Function<String, String> owner,
                          Function<String, CampaignFleetAPI> fleet, BiPredicate<String, String> docked) {
        this.visits = visits;
        this.host = host;
        this.owner = owner;
        this.fleet = fleet;
        this.docked = docked;
    }

    CareerBoard.Choice choice(String id, LuddicPilgrimsPath mission, String player) {
        return canPay(id, mission, player) && visits.bribes.available(id) ? CHOICE : null;
    }

    String submit(String id, IntelInfoPlugin intel, String player) {
        if (!(intel instanceof LuddicPilgrimsPath mission) || !canPay(id, mission, player)
                || !visits.bribes.begin(id, player)) {
            return "贿赂条件、停靠或任务执行权已变化";
        }
        advance(id, mission);
        return "已登记贿赂，等待本人信用点及性格变化回执";
    }

    void advance(String id, LuddicPilgrimsPath mission) {
        // The private attitude receipt verifies the guest's dock at the time of application.
        visits.bribes.advance(id, player -> canPay(id, mission, player), player -> canApprove(id, mission, player));
    }

    boolean reviewable(String id, String player) { return visits.bribes.reviewable(id, player); }

    void recheck(String id, LuddicPilgrimsPath mission) {
        visits.bribes.recheck(id, player -> canPay(id, mission, player), player -> canApprove(id, mission, player));
    }

    String note(String id, String player) {
        return visits.bribes.note(id, player);
    }

    boolean ownsVisit(String id, String player) {
        return !host.equals(player) && player.equals(owner.apply(id));
    }

    boolean atHesperus(String player) {
        var shrine = NativePilgrimVisits.Shrine.HESPERUS;
        var actor = fleet.apply(player);
        return actor != null && actor.isAlive() && !actor.isDespawning() && actor.getBattle() == null
                && NativeCareerMissions.near(actor, visits.site(shrine)) && docked.test(player, shrine.site);
    }

    private boolean canApprove(String id, LuddicPilgrimsPath mission, String player) {
        return ownsVisit(id, player) && visits.matchesHesperusBribe(id, mission);
    }

    private boolean canPay(String id, LuddicPilgrimsPath mission, String player) {
        return canApprove(id, mission, player) && atHesperus(player);
    }
}
