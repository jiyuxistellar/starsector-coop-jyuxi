package coop.campaign;

import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import coop.net.CoopConnectionRole;
import coop.net.CoopJson;
import coop.net.CoopMessageTransport;
import coop.net.CoopMessages;
import coop.session.CoopSessionState;
import coop.util.CoopLog;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.LongSupplier;

import static coop.compat.CoopNexCommandLedger.json;

/** Reconciles the original hiring fee if a native officer's listing was already taken. */
final class CoopMarketOfficerCheckout {
    private static final String QUOTE = "$coopOfficerMarketQuote";
    private static final String PREFIX = "officer-checkout:";
    private static final String LOCAL = "coop.marketOfficerHires.local.v1";
    private static final String HOST = "coop.marketOfficerHires.host.v1";
    private static final String OWNERS = "coop.marketOfficerHires.owners.v1";

    enum State { SUBMIT, ACCEPT, REFUND, REVIEW }

    private record Hire(String authority, String market, String person, int bonus, State state) {
        String encode() {
            return json(Map.of("authority", authority, "market", market, "person", person, "bonus", bonus,
                    "state", state.name()));
        }

        static Hire decode(String raw) {
            var fields = CoopJson.parseObject(raw);
            return new Hire((String) fields.get("authority"), (String) fields.get("market"), (String) fields.get("person"),
                    Math.toIntExact((long) fields.get("bonus")), State.valueOf((String) fields.get("state")));
        }

        Hire at(State next) { return new Hire(authority, market, person, bonus, next); }
    }

    private final CoopMessageTransport net;
    private final CoopSessionState session;
    private final LongSupplier clock;
    private final CoopCampaignMarketRuntime.CampaignPort campaign;
    private final CoopCampaignMarketSession<?> marketSession;
    private final CoopMarketPeople people;
    private long nextRetry;

    CoopMarketOfficerCheckout(CoopMessageTransport net, CoopSessionState session, LongSupplier clock,
                              CoopCampaignMarketRuntime.CampaignPort campaign, CoopCampaignMarketSession<?> marketSession,
                              CoopMarketPeople people) {
        this.net = net;
        this.session = session;
        this.clock = clock;
        this.campaign = campaign;
        this.marketSession = marketSession;
        this.people = people;
    }

    static void recordQuote(PersonAPI officer, String market, int bonus) {
        var memory = officer.getMemoryWithoutUpdate();
        if (memory != null && bonus >= 0) memory.set(QUOTE, json(List.of(market, bonus)));
    }

    boolean capture(String market, PersonAPI officer) {
        var sector = Global.getSector();
        var memory = officer.getMemoryWithoutUpdate();
        var authority = session.remotePlayerId();
        if (sector == null || sector.getPersistentData() == null || authority == null || memory == null) return false;
        var quote = memory.getString(QUOTE);
        if (quote == null || !(CoopJson.parse(quote) instanceof List<?> row) || row.size() != 2
                || !market.equals(row.get(0)) || !(row.get(1) instanceof Long price)
                || price < 0 || price > Integer.MAX_VALUE) return false;
        var pending = table(sector, LOCAL);
        if (pending.values().stream().map(Hire::decode).anyMatch(hire -> hire.authority().equals(authority)
                && hire.person().equals(officer.getId()))) return true;
        var receipt = UUID.randomUUID().toString();
        var hire = new Hire(authority, marketSession.ids().toWire(market), officer.getId(), price.intValue(), State.SUBMIT);
        pending.put(receipt, hire.encode());
        submit(receipt, hire);
        return true;
    }

    void tick() {
        if (net.role() != CoopConnectionRole.GUEST || !campaign.active() || !net.isConnected()) return;
        long now = clock.getAsLong();
        if (now < nextRetry) return;
        nextRetry = now + 2500L;
        var sector = Global.getSector();
        if (sector == null || sector.getPersistentData() == null || !sector.getPersistentData().containsKey(LOCAL)) return;
        var rows = table(sector, LOCAL);
        for (var row : List.copyOf(rows.entrySet())) {
            var hire = Hire.decode(row.getValue());
            if (!hire.authority().equals(session.remotePlayerId())) continue;
            if (hire.state() == State.SUBMIT) submit(row.getKey(), hire);
            if (hire.state() == State.REFUND) refund(sector, rows, row.getKey(), hire);
        }
    }

    boolean receive(CoopMessages.Message message) {
        var payload = CoopMessages.payload(message);
        if (!"OFFICER".equals(payload.optionalString("kind", ""))) return false;
        String detail = payload.optionalString("detail", "");
        if (!detail.startsWith(PREFIX)) return false;
        var sector = Global.getSector();
        if (!campaign.active() || !Objects.equals(message.sessionId(), session.sessionId())
                || sector == null || sector.getPersistentData() == null) return true;
        try {
            if (detail.length() > 180 || !Submarkets.SUBMARKET_OPEN.equals(payload.requiredString("submarketId"))
                    || payload.requiredLong("qty") != 1) return true;
            var body = CoopJson.parseObject(detail.substring(PREFIX.length()));
            String id = (String) body.get("receipt");
            if (id == null || !id.matches("[a-f0-9-]{36}")) return true;
            int bonus = Math.toIntExact((long) body.get("bonus"));
            if (bonus < 0) return true;
            String actor = payload.requiredString("actingPlayerId");
            String person = payload.requiredString("itemId");
            String market = marketSession.ids().toLocal(payload.requiredString("marketId"));
            State state = State.valueOf((String) body.get("state"));
            if (net.role() == CoopConnectionRole.HOST && state == State.SUBMIT && actor.equals(message.senderId())
                    && CoopMarketTransactionReceiver.authenticatedActor(session, actor)) {
                decide(sector, actor, id, new Hire(session.localPlayerId(), market, person, bonus, state));
            } else if (net.role() == CoopConnectionRole.GUEST && actor.equals(session.localPlayerId())
                    && Objects.equals(session.remotePlayerId(), message.senderId())) {
                finish(sector, id, market, person, bonus, state);
            }
        } catch (RuntimeException | LinkageError unavailable) {
            CoopLog.warn(CoopMarketOfficerCheckout.class, "Could not reconcile the native officer hire", unavailable);
        }
        return true;
    }

    private void decide(SectorAPI sector, String actor, String id, Hire requested) {
        var decisions = table(sector, HOST);
        String key = actor + "/" + id;
        String raw = decisions.get(key);
        if (raw != null) {
            var original = Hire.decode(raw);
            if (requested.equals(original.at(State.SUBMIT))) send(id, original, actor);
            return;
        }
        var hired = table(sector, OWNERS);
        String owner = hired.get(requested.person());
        if (owner != null) {
            recordDecision(decisions, key, id, actor, requested.at(owner.equals(actor) ? State.ACCEPT : State.REFUND));
            return;
        }
        State status = people.claimOfficer(requested.market(), requested.person(), requested.bonus());
        if (status == State.ACCEPT) hired.put(requested.person(), actor);
        recordDecision(decisions, key, id, actor, requested.at(status));
        if (status != State.ACCEPT) return;
        marketSession.sync().applyTransaction(new CoopMarketSync.Transaction(requested.market(), Submarkets.SUBMARKET_OPEN,
                CoopMarketSync.ItemKind.OFFICER, requested.person(), 1, 0));
        var listing = CoopMessages.marketTxn(session.sessionId(), net.nextSeq(), clock.getAsLong(),
                marketSession.ids().toWire(requested.market()), Submarkets.SUBMARKET_OPEN, "OFFICER",
                requested.person(), 1, 0, actor);
        for (var guest : session.peerRegistry().snapshot()) {
            if (!actor.equals(guest.playerId()) && CoopMarketTransactionReceiver.authenticatedActor(session, guest.playerId()))
                net.sendToPeerIfConnected(guest.playerId(), listing);
        }
    }

    private void recordDecision(Map<String, String> decisions, String key, String id, String actor, Hire decision) {
        decisions.put(key, decision.encode());
        send(id, decision, actor);
    }

    private void submit(String id, Hire hire) {
        try {
            send(id, hire, session.localPlayerId());
        } catch (RuntimeException unavailable) {
            CoopLog.warn(CoopMarketOfficerCheckout.class, "Officer hire kept for retry", unavailable);
        }
    }

    private void send(String id, Hire hire, String actor) {
        var message = CoopMessages.marketTxn(session.sessionId(), net.nextSeq(), clock.getAsLong(),
                marketSession.ids().toWire(hire.market()), Submarkets.SUBMARKET_OPEN, "OFFICER", hire.person(),
                1, 0, actor, PREFIX + json(Map.of("receipt", id, "bonus", hire.bonus(), "state", hire.state().name())));
        if (net.role() == CoopConnectionRole.HOST) net.sendToPeerIfConnected(actor, message);
        else net.send(message);
    }

    private void finish(SectorAPI sector, String id, String market, String officer, int bonus, State state) {
        var rows = table(sector, LOCAL);
        var raw = rows.get(id);
        if (raw == null || state == State.SUBMIT) return;
        var hire = Hire.decode(raw);
        if (hire.state() == State.REVIEW || !hire.authority().equals(session.remotePlayerId())
                || !market.equals(marketSession.ids().toLocal(hire.market()))
                || !officer.equals(hire.person()) || hire.bonus() != bonus) return;
        if (state == State.ACCEPT) {
            rows.remove(id);
            return;
        }
        var decided = hire.at(state);
        rows.put(id, decided.encode());
        if (state == State.REFUND) refund(sector, rows, id, decided);
    }

    private void refund(SectorAPI sector, Map<String, String> rows, String id, Hire hire) {
        if (Global.getCurrentState() == GameState.COMBAT) return;
        var fleet = sector.getPlayerFleet();
        if (fleet == null || fleet.getFleetData() == null || fleet.getCargo() == null || fleet.getCargo().getCredits() == null) return;
        var data = fleet.getFleetData();
        var officers = data.getOfficersCopy();
        if (officers == null) return;
        var officer = officers.stream().filter(row -> row != null && row.getPerson() != null
                && hire.person().equals(row.getPerson().getId())).findFirst().orElse(null);
        if (officer == null) {
            rows.put(id, hire.at(State.REVIEW).encode());
            var ui = sector.getCampaignUI();
            if (ui != null) ui.addMessage("招聘回执已收到，军官的当前归属需要核对。");
            return;
        }
        PersonAPI person = officer.getPerson();
        var assigned = data.getMembersListCopy().stream().filter(ship -> ship.getCaptain() == person).toList();
        var wallet = fleet.getCargo().getCredits();
        float before = wallet.get(), after = before + hire.bonus();
        if (!Float.isFinite(after) || hire.bonus() > 0 && after == before) return;
        campaign.begin();
        try {
            for (var ship : assigned) ship.setCaptain(null);
            data.removeOfficer(person);
            data.setSyncNeeded();
            if (listed(data.getOfficersCopy(), person)) throw new IllegalStateException("native officer could not leave roster");
            wallet.set(after);
            if (wallet.get() != after) throw new IllegalStateException("native officer fee refund");
        } catch (RuntimeException | LinkageError failure) {
            try {
                wallet.set(before);
                if (!listed(data.getOfficersCopy(), person)) data.addOfficer(officer);
                for (FleetMemberAPI ship : assigned) ship.setCaptain(person);
                data.setSyncNeeded();
            } catch (RuntimeException | LinkageError rollbackFailure) {
                failure.addSuppressed(rollbackFailure);
            }
            rows.put(id, hire.at(State.REVIEW).encode());
            CoopLog.warn(CoopMarketOfficerCheckout.class, "Native officer fee refund needs reconciliation", failure);
            return;
        } finally {
            campaign.end();
        }
        rows.remove(id);
        coop.save.CoopGuestFleetImage.recordCargoChange(sector, session.localPlayerId());
        var ui = sector.getCampaignUI();
        if (ui != null) ui.addMessage("该军官已离开候选名单，已退回本次招聘金。");
    }

    private static boolean listed(List<OfficerDataAPI> officers, PersonAPI person) {
        return officers.stream().anyMatch(officer -> officer.getPerson() == person);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> table(SectorAPI sector, String key) {
        return (Map<String, String>) sector.getPersistentData().computeIfAbsent(key, missing -> new LinkedHashMap<String, String>());
    }
}
