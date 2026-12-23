package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.impl.campaign.RepairGantry;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Stats;
import coop.fleet.CoopGuestMirrorHandle;
import coop.handshake.CoopChecksum;
import coop.save.CoopDebrisArchive;
import coop.save.CoopGuestSnapshot;
import java.util.*;

import static coop.compat.CoopNexCommandLedger.json;

/**
 * A campaign mirror drives movement and combat, not the guest's economic inventory.
 * For RC8 salvage keep the real mirror for all spatial checks. Only the isolated calculation
 * sees the two accident stacks from the complete, already accepted guest snapshot.
 */
final class DebrisFleetBinding {
    private DebrisFleetBinding() {}

    static void require(boolean ok) {
        if (!ok) throw new IllegalArgumentException("B16 fleet or cargo cannot be verified");
    }

    private static String finite(float x) {
        require(Float.isFinite(x));
        return Float.toHexString(x);
    }

    private static Map<String,String> members(CampaignFleetAPI actor, boolean mirror) {
        var result=new TreeMap<String,String>();
        for (var member:actor.getFleetData().getMembersListCopy()) {
            String id=mirror ? CoopGuestMirrorHandle.sourceMemberId(actor,member.getId()) : member.getId();
            String hull=member.getHullId();
            require(id!=null && !id.isBlank() && hull!=null && !hull.isBlank() && result.put(id,hull)==null);
        }
        require(!result.isEmpty());
        return result;
    }

    /** Covers the modifiers read by checkAccidents, getValueRecoveryStat and generateSalvage in RC8. */
    private static String stats(CampaignFleetAPI fleet,Map<String,String> roster) {
        var dyn=fleet.getStats().getDynamic();
        var values=new ArrayList<Object>();
        values.add(roster);
        for (String key:List.of(Stats.NON_COMBAT_CREW_LOSS_MULT,Stats.SALVAGE_VALUE_MULT_FLEET_INCLUDES_RARE,
                Stats.FUEL_SALVAGE_VALUE_MULT_FLEET)) values.add(finite(dyn.getValue(key)));
        for (String key:List.of(Stats.SALVAGE_VALUE_MULT_FLEET_INCLUDES_RARE,Stats.SALVAGE_VALUE_MULT_FLEET_NOT_RARE)) {
            var flat=new ArrayList<String>();
            for (var mod:dyn.getStat(key).getFlatMods().values()) flat.add(finite(mod.value));
            Collections.sort(flat);
            values.add(flat);
        }
        values.add(finite(RepairGantry.getAdjustedGantryModifier(fleet,null,0)));
        return CoopChecksum.sha256Text(json(values));
    }

    static String guest(CampaignFleetAPI live) {
        require(live.isAlive() && !live.isDespawning() && live.getBattle()==null && !live.isInHyperspaceTransition());
        return stats(live,members(live,false));
    }

    static CampaignFleetAPI forRoll(String owner, CampaignFleetAPI mirror, CoopGuestSnapshot image, String witness) {
        require(owner.equals(image.getPlayerId()) && mirror!=null && mirror==CoopGuestMirrorHandle.current(owner)
                && mirror!=Global.getSector().getPlayerFleet() && !mirror.isInHyperspaceTransition()
                && mirror.getBattle()==null && !mirror.isDespawning());
        var roster=members(mirror,true);
        var recorded=new TreeMap<String,String>();
        for (var ship:image.getShips()) require(recorded.put(ship.getFleetMemberId(),ship.getHullId())==null);
        require(roster.equals(recorded) && stats(mirror,roster).equals(witness));
        // The applicant gantry was verified by stats(). RC8's global line is
        // replaced on its detached recovery stat, never on either live fleet.
        var amounts=CoopDebrisArchive.materials(image);
        var view=Global.getFactory().createCargo(true);
        require(view!=null && view!=mirror.getCargo() && view!=Global.getSector().getPlayerFleet().getCargo()
                && view.isEmpty());
        if (amounts.crew()>0) view.addCommodity(Commodities.CREW,amounts.crew());
        if (amounts.machinery()>0) view.addCommodity(Commodities.HEAVY_MACHINERY,amounts.machinery());
        var actor=new DebrisViews.CampaignFleetAPI(){
            @Override public com.fs.starfarer.api.campaign.CargoAPI getCargo(){return view;}
            @Override public com.fs.starfarer.api.fleet.MutableFleetStatsAPI getStats(){return mirror.getStats();}
            @Override public com.fs.starfarer.api.campaign.FleetDataAPI getFleetData(){return mirror.getFleetData();}
        };
        require(amounts.equals(NativeDebrisRoll.held(actor)) && amounts.crew()==view.getCrew());
        return actor;
    }
}
