package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleBridge;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;

import static coop.compat.CoopNexCommandLedger.json;

/** Records the stock Diktat negotiation and mirrors its temporary non-hostility at host authority. */
final class NativeExecutorTruce {
    private static final float RANGE = 20_000f;
    private static final float DAYS = 8f;
    private static final String REASON = "pk";
    private static final Set<String> EXCLUDED = Set.of(People.MACARIO, People.HYDER, People.CADEN);
    private enum State { ALLOWED, STARTED, READY, APPLIED, EXPIRED, REVIEW }

    record Agreement(String effect, String target, String post, boolean stripped) {
        Agreement {
            CareerBoard.word(effect, 210);
            CareerBoard.word(target, 300);
            CareerBoard.word(post, 80);
        }

        Map<String, Object> wire() {
            return Map.of("effect", effect, "target", target, "post", post, "stripped", Boolean.toString(stripped));
        }
        String id() { return CareerBoard.hash(json(wire())); }
        static Agreement read(Map<String, Object> row) {
            String stripped = (String) row.get("stripped");
            if (!"true".equals(stripped) && !"false".equals(stripped)) throw new IllegalArgumentException("executor mode");
            return new Agreement((String) row.get("effect"), (String) row.get("target"),
                    (String) row.get("post"), "true".equals(stripped));
        }
    }

    record Proof(Agreement agreement, long time) {
        Map<String, Object> wire() {
            return Map.of("effect", agreement.effect(), "target", agreement.target(), "post", agreement.post(),
                    "stripped", Boolean.toString(agreement.stripped()), "time", time);
        }
        static Proof read(Map<String, Object> row) {
            return new Proof(Agreement.read(row), ((Number) row.get("time")).longValue());
        }
    }

    private record Receipt(String player, Proof proof, State state, List<String> fleets) {
        String saved() { return json(Map.of("player", player, "state", state.name(), "proof", proof.wire(), "fleets", fleets)); }
        Receipt withState(State next) { return new Receipt(player, proof, next, fleets); }
        static Receipt read(String raw) {
            var row = CoopJson.parseObject(raw);
            return new Receipt((String) row.get("player"), Proof.read(CoopJson.parseObject(json(row.get("proof")))),
                    State.valueOf((String) row.get("state")), ((List<?>) row.get("fleets")).stream().map(String.class::cast).toList());
        }
    }

    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String, String> receipts, canonicalOrders;

    NativeExecutorTruce(SectorAPI sector, CareerTransfers transfers, String scope) {
        this.sector = sector;
        this.transfers = transfers;
        receipts = CareerBoard.table(sector.getPersistentData(), "executorTruce." + CareerBoard.hash(scope));
        canonicalOrders = CareerBoard.table(sector.getPersistentData(), "executorTruce.canonical." + CareerBoard.hash(scope));
    }

    Agreement eligible(String player, CampaignFleetAPI fleet, SectorEntityToken target, PersonAPI officer, boolean stripped) {
        var effect = transfers.readyRecoveredPlanetkiller(player, fleet);
        var market = market(target);
        String id = CoopWorldIdentityRegistry.entityKey(target);
        if (effect == null || id == null || !canonicalOfficer(market, officer)) return null;
        var agreement = new Agreement(effect, id, officer.getPostId(), stripped);
        return find(agreement) == null ? agreement : null;
    }

    boolean allowed(String player, CampaignFleetAPI fleet, Agreement agreement) {
        if (!transfers.deliveredRecoveredPlanetkiller(player, agreement.effect()) || fleet == null || !fleet.isAlive()
                || fleet.getBattle() != null || sector.getClock() == null) return false;
        var target = CoopWorldIdentityRegistry.resolveEntity(sector, agreement.target());
        if (!NativeCareerMissions.near(fleet, target) || !canonicalOfficer(market(target), agreement.post())) return false;
        var saved = find(agreement);
        if (saved != null) return player.equals(saved.player()) && saved.state() == State.ALLOWED;
        if (receipts.values().stream().map(Receipt::read).anyMatch(row->player.equals(row.player())
                && row.proof().agreement().effect().equals(agreement.effect()))) return false;
        write(new Receipt(player, new Proof(agreement, sector.getClock().getTimestamp()), State.ALLOWED, List.of()));
        return true;
    }

    boolean negotiate(String player, CampaignFleetAPI fleet, Agreement agreement,
                      BooleanSupplier runNative, BooleanSupplier verifiedNative) {
        if (find(agreement) != null || sector.getClock() == null) return false;
        var proof = new Proof(agreement, sector.getClock().getTimestamp());
        var receipt = new Receipt(player, proof, State.STARTED, List.of());
        write(receipt);
        boolean complete = false;
        try {
            complete = runNative.getAsBoolean() && verifiedNative.getAsBoolean()
                    && agreement.effect().equals(transfers.readyRecoveredPlanetkiller(player, fleet));
            return complete;
        } finally {
            write(receipt.withState(complete ? State.READY : State.REVIEW));
            CareerAssetCheckpoint.notePlanetkiller(sector.getPersistentData(),player);
        }
    }

    boolean canCancel(String player,String award) {
        return receipts.values().stream().map(Receipt::read).noneMatch(row->player.equals(row.player())
                && award.equals(row.proof().agreement().effect()) && row.state()!=State.ALLOWED);
    }

    void cancelUnexecuted(String player,String award) {
        receipts.values().removeIf(raw->{
            var row=Receipt.read(raw);
            return player.equals(row.player()) && award.equals(row.proof().agreement().effect()) && row.state()==State.ALLOWED;
        });
    }

    private static final String TABLE_PREFIX="coop.career.executorTruce.";

    static Map<String,Object> portable(Map<String,Object> save,String owner) {
        var result=new java.util.LinkedHashMap<String,Object>();
        for (var entry:save.entrySet()) {
            if (!localTableName(entry.getKey()) || !(entry.getValue() instanceof Map<?,?> table)) continue;
            var rows=new java.util.LinkedHashMap<String,String>();
            for (var value:table.entrySet()) {
                var proof=Receipt.read((String)value.getValue());
                if (owner.equals(proof.player()) && proof.fleets().isEmpty() && proof.state()!=State.ALLOWED)
                    rows.put((String)value.getKey(),(String)value.getValue());
            }
            if (!rows.isEmpty()) result.put(entry.getKey(),rows);
        }
        return result;
    }

    private static boolean localTableName(String key) {
        return key.startsWith(TABLE_PREFIX) && key.substring(TABLE_PREFIX.length()).matches("[a-f0-9-]{36}[.]v1");
    }

    static boolean preserves(Object before,Object after) {
        if (!(before instanceof Map<?,?> prior) || prior.equals(after)) return true;
        if (!(after instanceof Map<?,?> current)) return false;
        for (var table:prior.entrySet()) {
            var newer=WreckLootReceipts.strings(current.get(table.getKey()));
            for (var entry:WreckLootReceipts.strings(table.getValue()).entrySet()) {
                String next=newer.get(entry.getKey());
                if (entry.getValue().equals(next)) continue;
                if (next==null) return false;
                var old=Receipt.read(entry.getValue());
                if (old.state()!=State.READY || !old.withState(State.APPLIED).equals(Receipt.read(next))) return false;
            }
        }
        return true;
    }

    static Runnable prepareRestore(Map<String,Object> save,String owner,Object raw) {
        if (raw==null) return ()->{ };
        var values=coop.compat.CoopNexCommandLedger.map(raw);
        var prepared=new java.util.LinkedHashMap<String,Map<String,String>>();
        values.forEach((key,value)->{
            if (!localTableName(key)) throw new IllegalArgumentException("停火归档编号无效");
            var rows=WreckLootReceipts.strings(value);
            rows.forEach((id,text)->{
                var receipt=Receipt.read(text);
                if (!id.equals(receipt.proof().agreement().id()) || !owner.equals(receipt.player())
                        || !receipt.fleets().isEmpty() || receipt.state()==State.ALLOWED
                        || !receipt.proof().agreement().effect().startsWith(CareerEntitlements.CARD_PREFIX))
                    throw new IllegalArgumentException("停火归档与原玩家或原件不一致");
            });
            prepared.put(key,rows);
        });
        return ()->prepared.forEach((key,rows)->{
            var table=CareerBoard.table(save,key.substring("coop.career.".length(),key.length()-3));
            rows.forEach(table::put);
        });
    }

    static Runnable backup(Map<String,Object> save) {
        var tables=new java.util.LinkedHashMap<String,Map<String,String>>();
        save.forEach((key,raw)->{
            if (localTableName(key)) tables.put(key,WreckLootReceipts.strings(raw));
        });
        return ()->{
            save.keySet().removeIf(key->localTableName(key) && !tables.containsKey(key));
            tables.forEach((key,rows)->{
                var table=CareerBoard.table(save,key.substring("coop.career.".length(),key.length()-3));
                table.clear();
                table.putAll(rows);
            });
        };
    }

    void projectLocal(String actor,CampaignFleetAPI fleet) {
        String award=transfers.readyRecoveredPlanetkiller(actor,fleet);
        if (award==null || sector.getClock()==null || sector.getMemoryWithoutUpdate()==null) return;
        var global=sector.getMemoryWithoutUpdate();
        for (String raw:receipts.values()) {
            var row=Receipt.read(raw);
            var agreement=row.proof().agreement();
            if (!actor.equals(row.player()) || !award.equals(agreement.effect())
                    || !Set.of(State.READY,State.APPLIED).contains(row.state())) continue;
            var target=CoopWorldIdentityRegistry.resolveEntity(sector,agreement.target());
            var market=market(target);
            if (!canonicalOfficer(market,agreement.post())) continue;
            float elapsed=sector.getClock().getElapsedDaysSince(row.proof().time());
            if (!Float.isFinite(elapsed) || elapsed<0) continue;
            for (var entry:market.getCommDirectory().getEntriesCopy()) if (entry.getEntryData() instanceof PersonAPI person
                    && agreement.post().equals(person.getPostId()) && canonicalOfficer(market,person)) {
                var officer=person.getMemoryWithoutUpdate();
                if (officer==null || officer.getBoolean("$demandedExecutor")) return;
                officer.set("$demandedExecutor",true);
                officer.set("$removeSpecialModifications",agreement.stripped());
                if (elapsed<7f && !global.getBoolean("$preparingExecutor")) global.set("$preparingExecutor",true,7f-elapsed);
                return;
            }
        }
    }

    List<Proof> pending(String player) {
        return receipts.values().stream().map(Receipt::read)
                .filter(row -> row.state() == State.READY && player.equals(row.player()))
                .map(Receipt::proof).limit(8).toList();
    }

    void finish(String player, Proof proof) {
        var saved = find(proof.agreement());
        if (saved != null && player.equals(saved.player()) && proof.equals(saved.proof()) && saved.state() == State.READY) {
            write(saved.withState(State.APPLIED));
            CareerAssetCheckpoint.notePlanetkiller(sector.getPersistentData(),player);
        }
    }

    boolean confirm(String player, Proof proof) {
        var receipt = find(proof.agreement());
        if (receipt == null || !player.equals(receipt.player()) || !receipt.proof().agreement().equals(proof.agreement())
                || !transfers.deliveredRecoveredPlanetkiller(player, proof.agreement().effect())
                || sector.getClock() == null || proof.time() > sector.getClock().getTimestamp()) return false;
        if (receipt.state() == State.ALLOWED) {
            if (proof.time() < receipt.proof().time()) return false;
            if (sector.getClock().getElapsedDaysSince(proof.time()) >= DAYS) {
                write(new Receipt(player, proof, State.EXPIRED, List.of()));
                return true;
            }
            var target = CoopWorldIdentityRegistry.resolveEntity(sector, proof.agreement().target());
            if (market(target) == null) return false;
            var fleets = Misc.findNearbyFleets(target, RANGE, NativeExecutorTruce::isDiktat).stream()
                    .map(CoopWorldIdentityRegistry::entityKey).toList();
            if (fleets.stream().anyMatch(id -> id == null || id.isBlank()) || Set.copyOf(fleets).size() != fleets.size()) return false;
            canonicalOrders.put(proof.agreement().id(), CareerBoard.hash(json(proof.wire())));
            write(new Receipt(player, proof, State.READY, fleets));
            return false;
        }
        if (!receipt.proof().equals(proof)) return false;
        if (receipt.state() == State.REVIEW && isCanonical(receipt)) {
            // Extending the same fleet flags to the original expiry is idempotent.
            apply(receipt);
            receipt = find(proof.agreement());
        }
        return receipt.state() == State.APPLIED || receipt.state() == State.EXPIRED;
    }

    void advance() {
        if (Global.getSector() != sector || sector.getClock() == null) return;
        for (var raw : List.copyOf(receipts.values())) {
            var row = Receipt.read(raw);
            if (row.state() == State.READY && isCanonical(row)) apply(row);
            if (row.state() == State.STARTED) write(row.withState(State.REVIEW));
        }
    }

    private boolean isCanonical(Receipt row) {
        return !row.fleets().isEmpty() || CareerBoard.hash(json(row.proof().wire()))
                .equals(canonicalOrders.get(row.proof().agreement().id()));
    }

    private void apply(Receipt receipt) {
        float elapsed = sector.getClock().getElapsedDaysSince(receipt.proof().time());
        if (!Float.isFinite(elapsed) || elapsed < 0f) return;
        if (elapsed >= DAYS) {
            write(receipt.withState(State.EXPIRED));
            return;
        }
        if (!transfers.deliveredRecoveredPlanetkiller(receipt.player(), receipt.proof().agreement().effect())) return;
        List<CampaignFleetAPI> fleets = receipt.fleets().stream()
                .map(id -> CoopWorldIdentityRegistry.resolveEntity(sector, id))
                .filter(Objects::nonNull).filter(CampaignFleetAPI.class::isInstance).map(CampaignFleetAPI.class::cast)
                .filter(fleet -> fleet.isAlive() && isDiktat(fleet)).toList();
        var bridge = CoopBattleBridge.active();
        if (fleets.stream().anyMatch(fleet -> fleet.getBattle() != null
                || (bridge != null && bridge.holdsEncounterTarget(fleet)))) return;
        write(receipt.withState(State.STARTED));
        try {
            for (var fleet : fleets) extendTruce(fleet, DAYS - elapsed);
            write(receipt.withState(State.APPLIED));
        } catch (RuntimeException | LinkageError ex) {
            write(receipt.withState(State.REVIEW));
            throw ex;
        }
    }

    private static boolean isDiktat(CampaignFleetAPI fleet) {
        return fleet.getFaction() != null && Factions.DIKTAT.equals(fleet.getFaction().getId());
    }

    private static void extendTruce(CampaignFleetAPI fleet, float remaining) {
        var memory = fleet.getMemoryWithoutUpdate();
        String flag = MemFlags.MEMORY_KEY_MAKE_NON_HOSTILE;
        if (Misc.flagHasReason(memory, flag, REASON)) {
            float existing = memory.getExpire(flag + "_" + REASON);
            if (existing < 0f || existing >= remaining) return;
        }
        Misc.setFlagWithReason(memory, flag, REASON, true, remaining);
    }

    private Receipt find(Agreement agreement) {
        String raw = receipts.get(agreement.id());
        return raw == null ? null : Receipt.read(raw);
    }

    private void write(Receipt receipt) { receipts.put(receipt.proof().agreement().id(), receipt.saved()); }

    private MarketAPI market(SectorEntityToken target) {
        var market = target == null ? null : target.getMarket();
        return market != null && market.isInEconomy() && market.getPrimaryEntity() == target && market.getId() != null
                && sector.getEconomy() != null && market == sector.getEconomy().getMarket(market.getId()) ? market : null;
    }

    private static boolean canonicalOfficer(MarketAPI market, String post) {
        if (market == null || market.getCommDirectory() == null) return false;
        return market.getCommDirectory().getEntriesCopy().stream()
                .filter(entry -> entry.getEntryData() instanceof PersonAPI person && post.equals(person.getPostId())
                        && canonicalOfficer(market, person)).count() == 1L;
    }

    private static boolean canonicalOfficer(MarketAPI market, PersonAPI person) {
        if (market == null || person == null || person.getMarket() != market || person.getFaction() == null
                || !Factions.DIKTAT.equals(person.getFaction().getId()) || person.getId() == null || EXCLUDED.contains(person.getId())
                || market.getCommDirectory() == null) return false;
        String post = person.getPostId();
        var entry = market.getCommDirectory().getEntryForPerson(person);
        return entry != null && entry.getEntryData() == person && !entry.isHidden()
                && (Ranks.POST_BASE_COMMANDER.equals(post) || Ranks.POST_STATION_COMMANDER.equals(post)
                || Ranks.POST_OUTPOST_COMMANDER.equals(post));
    }
}
