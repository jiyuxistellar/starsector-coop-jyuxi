package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import coop.net.CoopJson;
import coop.save.*;
import coop.seed.*;
import coop.session.CoopSessionState;
import java.util.*;
import static coop.career.DebrisFleetBinding.require;
import static coop.career.DebrisHostJournal.Step.*;
import static coop.seed.CoopSeedSync.*;

/** Local H has no transport or guest upload. Retain a single private image across interrupted writes. */
final class DebrisLocalVisit {
    static final String IMAGE="coop.career.debrisHostImage.v1";
    static final String ACTIVE="coop.career.debrisHostOrder.v1";
    private static final String REVIEW="房主打捞待核。请在联机生涯情报核对原单、凭据和货舱，保留原档。";
    private boolean running;

    static CoopGuestSnapshot image(Map<String,Object> data,DebrisHostJournal.Ticket t) {
        if (t.owner().equals(data.get(PERSISTENT_LOCAL_PLAYER_ID)) && data.containsKey(IMAGE)) {
            var snap=(CoopGuestSnapshot)data.get(IMAGE);
            require(t.owner().equals(snap.getPlayerId()) && t.campaign().equals(snap.getCampaignId()));
            return snap;
        }
        return CoopGuestSnapshotStore.lastComplete(data,t.owner());
    }
    static void stage(Map<String,Object> data,DebrisHostJournal.Ticket t,CoopGuestSnapshot snap) {
        require(!data.containsKey(ACTIVE) && t.owner().equals(data.get(PERSISTENT_LOCAL_PLAYER_ID))
                && CoopDebrisFence.acceptsHost(data,snap));
        data.put(IMAGE,snap);
        data.put(ACTIVE,t.binding());
    }
    static void replace(Map<String,Object> data,DebrisHostJournal.Ticket t,String from,CoopGuestSnapshot next) {
        require(t.binding().equals(data.get(ACTIVE)) && t.owner().equals(data.get(PERSISTENT_LOCAL_PLAYER_ID))
                && t.owner().equals(next.getPlayerId()) && t.campaign().equals(next.getCampaignId())
                && from.equals(CoopDebrisArchive.fingerprint(image(data,t))));
        data.put(IMAGE,next);
    }
    boolean pending(SectorAPI sector) { return sector.getPersistentData().containsKey(ACTIVE); }

    String click(SectorAPI sector,CoopSessionState s,InteractionDialogAPI dialog,String option,long now) {
        if (running) return REVIEW;
        if (pending(sector)) return recover(sector,s);
        if (!"salSalvage".equals(option)) return "没有待处理的房主打捞单。";
        running=true;
        try {
            var data=sector.getPersistentData();
            var owner=s.localPlayerId();
            String campaign=(String)data.get(PERSISTENT_CAMPAIGN_ID);
            require(s.lobbyReleased() && sector.getCampaignUI().getCurrentInteractionDialog()==dialog
                    && owner.equals(data.get(PERSISTENT_LOCAL_PLAYER_ID))
                    && s.seedString().equals(data.get(PERSISTENT_SEED_STRING))
                    && !CoopDebrisCargo.localHold(data) && !CoopDebrisMarket.pending(data));
            var fleet=sector.getPlayerFleet();
            var mem=dialog.getInteractionTarget().getMemoryWithoutUpdate();
            var field=(DebrisFieldTerrainPlugin)mem.get(MemFlags.SALVAGE_DEBRIS_FIELD);
            DebrisFirstVisit.supported(fleet,field);
            require(field.getEntity().getMemoryWithoutUpdate()==mem);
            var t=new DebrisHostJournal.Ticket(campaign,
                    (String)data.getOrDefault(DebrisHostRecovery.BRANCH,UUID.randomUUID().toString()),owner,
                    CoopWorldIdentityRegistry.locationKey(fleet.getContainingLocation()),
                    CoopWorldIdentityRegistry.entityKey(field.getEntity()),UUID.randomUUID().toString());
            require(t.site().equals(SharedDebrisSalvage.dialogKey(dialog))
                    && !SharedDebrisSalvage.localTable(sector,owner).containsKey(t.site()));
            var snap=CoopGuestSnapshotFactory.capture(sector,s.sessionId(),owner,s.localName(),campaign,s.seedString(),now);
            new DebrisHostJournal(data,campaign,t.branch()).startLocal(t,sector,field,snap);
        } catch (RuntimeException | LinkageError invalid) {
            if (!pending(sector)) return "无法核实空闲批次、场地或舰队，已保护本次打捞。";
            coop.util.CoopLog.warn(getClass(),"B16 host retained pending order",invalid);
            return REVIEW;
        } finally { running=false; }
        return recover(sector,s);
    }
    String recover(SectorAPI sector,CoopSessionState s) {
        if (running) return REVIEW;
        running=true;
        try {
            var data=sector.getPersistentData();
            var raw=(String)data.get(ACTIVE);
            var key=(List<?>)CoopJson.parse(raw);
            var t=new DebrisHostJournal.Ticket((String)data.get(PERSISTENT_CAMPAIGN_ID),
                    (String)data.get(DebrisHostRecovery.BRANCH),s.localPlayerId(),
                    (String)key.get(4),(String)key.get(5),(String)key.get(6));
            require(t.binding().equals(raw) && s.lobbyReleased() && s.seedString().equals(data.get(PERSISTENT_SEED_STRING))
                    && s.seedString().equals(image(data,t).getSeedString()));
            DebrisVisitSave.restore(sector);
            var step=new DebrisHostJournal(data,t.campaign(),t.branch()).finishLocal(t,sector);
            if (step!=COMMITTED && step!=ABORTED) return REVIEW;
            data.remove(ACTIVE,raw);
            return step==COMMITTED?"房主原单已结算，请在联机生涯情报领取物资。":"已核实原单未扣料，未退款，可重新申请。";
        } catch (RuntimeException | LinkageError changed) { return REVIEW; }
        finally { running=false; }
    }
}
