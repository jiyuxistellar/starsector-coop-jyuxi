package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.HALuddicPathDealFactor;
import com.fs.starfarer.api.impl.campaign.intel.events.HostileActivityEventIntel;
import com.fs.starfarer.api.impl.campaign.intel.events.LuddicPathHostileActivityFactor;
import com.fs.starfarer.api.impl.campaign.intel.group.GenericRaidFGI;
import com.fs.starfarer.api.impl.campaign.rulecmd.HA_CMD;
import coop.combat.CoopBattleBridge;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;
import coop.util.CoopLog;

import java.util.List;
import java.util.Map;

import static coop.compat.CoopNexCommandLedger.json;

/** Leases the original guest handoff and applies the two stock crisis effects in the canonical sector. */
final class NativePatherPlanetkiller {
    private static final String HIDDEN_COMMANDER = "hiddenStationCommander";
    private enum State { ALLOWED, READY, APPLYING, APPLIED, REVIEW }

    record Handoff(String effect, String target, String role) {
        Handoff {
            CareerBoard.word(effect, 160);
            CareerBoard.word(target, 300);
            CareerBoard.word(role, 80);
        }

        Map<String, Object> wire() { return Map.of("effect", effect, "target", target, "role", role); }
        String saved() { return json(wire()); }
        static Handoff read(Map<String, Object> body) {
            return new Handoff((String) body.get("effect"), (String) body.get("target"), (String) body.get("role"));
        }
    }

    private record Receipt(String owner, Handoff handoff, State state) {
        String saved() {
            return json(Map.of("owner", owner, "handoff", handoff.wire(), "state", state.name()));
        }

        Receipt withState(State state) { return new Receipt(owner, handoff, state); }

        static Receipt read(String raw) {
            var row = CoopJson.parseObject(raw);
            return new Receipt((String) row.get("owner"), Handoff.read(CoopJson.parseObject(json(row.get("handoff")))),
                    State.valueOf((String) row.get("state")));
        }
    }

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String, String> receipts;

    NativePatherPlanetkiller(SectorAPI sector, CareerTransfers transfers, String scope) {
        this.sector = sector;
        this.transfers = transfers;
        receipts = CareerBoard.table(sector.getPersistentData(), "patherPlanetkiller." + CareerBoard.hash(scope));
    }

    static Handoff contact(SectorAPI sector, String effect, SectorEntityToken target, PersonAPI person) {
        var market = market(sector, target);
        String role = contactRole(sector, market, person);
        String id = CoopWorldIdentityRegistry.entityKey(target);
        return role == null || id == null ? null : new Handoff(effect, id, role);
    }

    boolean authorize(String owner, CampaignFleetAPI actor, Handoff handoff) {
        if (!transfers.deliveredRecoveredPlanetkiller(owner, handoff.effect()) || actor == null || !actor.isAlive()
                || actor.getBattle() != null) return false;
        var site = CoopWorldIdentityRegistry.resolveEntity(sector, handoff.target());
        var market = market(sector, site);
        if (market == null || !NativeCareerMissions.near(actor, site)) return false;
        var entries = market.getCommDirectory() == null ? null : market.getCommDirectory().getEntriesCopy();
        if (entries == null || entries.stream().filter(entry -> entry.getEntryData() instanceof PersonAPI person
                && handoff.role().equals(contactRole(sector, market, person))).count() != 1L) return false;
        var existing = find(handoff.effect());
        if (existing != null && (!owner.equals(existing.owner()) || existing.state() != State.ALLOWED)) return false;
        if (existing == null && receipts.size() >= 4096) return false;
        write(new Receipt(owner, handoff, State.ALLOWED));
        return true;
    }

    boolean prove(String owner, Handoff handoff) {
        var receipt = find(handoff.effect());
        if (receipt == null || !receipt.owner().equals(owner) || !receipt.handoff().equals(handoff)
                || !transfers.deliveredRecoveredPlanetkiller(owner, handoff.effect())) return false;
        if (receipt.state() == State.ALLOWED) write(receipt.withState(State.READY));
        return receipt.state() == State.APPLIED;
    }

    void advance() {
        if (Global.getSector() != sector || sector.getMemoryWithoutUpdate() == null
                || sector.getPlayerMemoryWithoutUpdate() == null) return;
        for (String raw : List.copyOf(receipts.values())) {
            var receipt = Receipt.read(raw);
            if (receipt.state() == State.READY) apply(receipt);
            if (receipt.state() == State.APPLYING) write(receipt.withState(State.REVIEW));
        }
    }

    private void apply(Receipt receipt) {
        if (!transfers.deliveredRecoveredPlanetkiller(receipt.owner(), receipt.handoff().effect())) return;
        var raid = GenericRaidFGI.get(LuddicPathHostileActivityFactor.ATTACK_KEY);
        var bridge = CoopBattleBridge.active();
        if (raid != null && (raid.getFleets() == null || raid.getFleets().stream().anyMatch(fleet -> fleet == null
                || fleet.getBattle() != null || (bridge != null && bridge.holdsEncounterTarget(fleet))))) return;
        var activity = HostileActivityEventIntel.get();
        int progress = activity == null ? 0 : Global.getSettings().getInt("HA_givePK");
        if (activity != null && progress < 0) return;
        var player = sector.getPlayerMemoryWithoutUpdate();
        boolean prior = HA_CMD.playerHasPatherAgreement() && HA_CMD.playerPatherAgreementIsPermanent();
        write(receipt.withState(State.APPLYING));
        try {
            if (!prior) {
                player.set(HA_CMD.PATHER_AGREEMENT, true);
                player.set(HA_CMD.PATHER_AGREEMENT_PERMANENT, true);
                if (activity != null) activity.addFactor(new HALuddicPathDealFactor(-progress), null);
                LuddicPathHostileActivityFactor.avertOrAbortAttack();
            }
            write(receipt.withState(State.APPLIED));
        } catch (RuntimeException | LinkageError ex) {
            write(receipt.withState(State.REVIEW));
            CoopLog.warn(getClass(), "Could not verify the canonical Pather planetkiller outcome", ex);
        }
    }

    private Receipt find(String effect) {
        var raw = receipts.get(effect);
        return raw == null ? null : Receipt.read(raw);
    }

    private void write(Receipt receipt) { receipts.put(receipt.handoff().effect(), receipt.saved()); }

    private static MarketAPI market(SectorAPI sector, SectorEntityToken target) {
        var market = target == null ? null : target.getMarket();
        return market != null && market.isInEconomy() && market.getPrimaryEntity() == target && market.getId() != null
                && sector.getEconomy() != null && market == sector.getEconomy().getMarket(market.getId()) ? market : null;
    }

    private static String contactRole(SectorAPI sector, MarketAPI market, PersonAPI person) {
        if (market == null || person == null || person.getFaction() == null
                || !Factions.LUDDIC_PATH.equals(person.getFaction().getId()) || sector.getIntelManager() == null) return null;
        var comms = market.getCommDirectory();
        var entry = comms == null ? null : comms.getEntryForPerson(person);
        if (entry == null || entry.isHidden() || entry.getEntryData() != person) return null;
        var memory = person.getMemoryWithoutUpdate();
        if (memory != null && memory.getBoolean(LuddicPathBaseIntel.PATHER_BASE_COMMANDER)) {
            for (var intel : sector.getIntelManager().getIntel(LuddicPathBaseIntel.class)) {
                if (intel instanceof LuddicPathBaseIntel base && base.getMarket() == market && base.getBaseCommander() == person
                        && !base.isEnding() && !base.isEnded()) return HIDDEN_COMMANDER;
            }
            return null;
        }
        String post = person.getPostId();
        return person.getMarket() == market && (Ranks.POST_BASE_COMMANDER.equals(post)
                || Ranks.POST_STATION_COMMANDER.equals(post) || Ranks.POST_OUTPOST_COMMANDER.equals(post)) ? post : null;
    }
}
