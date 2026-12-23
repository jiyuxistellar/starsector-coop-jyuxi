package coop.career;

import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;

import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty.Stage;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission.TimeLimitData;
import coop.combat.CoopBattleBridge;
import coop.combat.CoopDelegatedBattleCoordinator;
import coop.net.CoopNetStartupConfig;
import coop.net.CoopJson;
import coop.util.CoopLog;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

import static coop.compat.CoopNexCommandLedger.json;

/** The host holds the real bounty and fleet. The accepter and the sealed round receive the stock amounts. */
public final class CoopGuestMilitaryBounty {
    private static final String CONTRACTS = "guestMilitaryBounties";
    private static final String OBJECTS = "coop.career.guestMilitaryBountyObjects.v1";
    private static final int CAPACITY = 512;
    private static final String MANAGED = "coop-guest-military-contract";

    record Contract(String id, String host, String owner, String target, String flagship, int credits, int xp,
                    long accepted, String round, String authority, boolean returned, String state) {
        Contract {
            CareerBoard.word(id, 64);
            CareerBoard.word(host, 128);
            CareerBoard.word(owner, 128);
            CareerBoard.word(target, 256);
            CareerBoard.word(flagship, 256);
            if (host.equals(owner) || credits <= 0 || credits > 100_000_000 || xp < 0 || xp > 100_000_000)
                throw new IllegalArgumentException("invalid military bounty terms");
        }

        String encode() {
            return json(Map.ofEntries(Map.entry("id", id), Map.entry("host", host), Map.entry("owner", owner),
                    Map.entry("target", target), Map.entry("flagship", flagship), Map.entry("credits", credits),
                    Map.entry("xp", xp), Map.entry("accepted", accepted), Map.entry("round", round),
                    Map.entry("authority", authority), Map.entry("returned", returned ? 1 : 0), Map.entry("state", state)));
        }

        static Contract decode(String raw) {
            var fields = CoopJson.parseObject(raw);
            return new Contract((String) fields.get("id"), (String) fields.get("host"), (String) fields.get("owner"),
                    (String) fields.get("target"), (String) fields.get("flagship"), ((Number) fields.get("credits")).intValue(),
                    ((Number) fields.get("xp")).intValue(), ((Number) fields.get("accepted")).longValue(),
                    (String) fields.get("round"), (String) fields.get("authority"), ((Number) fields.get("returned")).intValue() == 1,
                    (String) fields.get("state"));
        }

        Contract at(String round, String authority, boolean returned, String state) {
            return new Contract(id, host, owner, target, flagship, credits, xp, accepted, round, authority, returned, state);
        }
    }

    private CoopGuestMilitaryBounty() {}

    public static boolean previewFleet(CampaignFleetAPI fleet) {
        var memory = fleet.getMemoryWithoutUpdate();
        return memory != null && memory.get(CoopMilitaryBountyOffers.PREVIEW_FLEET) instanceof String;
    }

    static boolean hasCapacity(SectorAPI sector) {
        return objects(sector.getPersistentData(), false).size() < CAPACITY;
    }

    public static boolean authoredTarget(SectorAPI sector, String host, String target) {
        if (sector == null || sector.getPersistentData() == null) return false;
        if (!(sector.getPersistentData().get("coop.career." + CONTRACTS + ".v1") instanceof Map<?, ?> rows)
                || !(rows.get(target) instanceof String raw)) return false;
        var contract = Contract.decode(raw);
        return host.equals(contract.host()) && ("ACTIVE".equals(contract.state()) || "VICTORY".equals(contract.state()));
    }

    public static boolean witnessSolo(SectorAPI sector, String host, String round, String actor, String target, Set<String> members) {
        if (!authoredTarget(sector, host, target) || sector.getClock() == null || members.isEmpty()) return false;
        var save = sector.getPersistentData();
        var contract = Contract.decode(table(save).get(target));
        if (!members.contains(contract.flagship())) return false;
        var registered = CoopEncounterRounds.get(save, round);
        if (registered == null) {
            registered = CoopEncounterRounds.seal(save, round, "", actor, actor, Set.of(actor), Set.of(target));
        }
        if (!registered.authority().equals(actor) || !registered.players().equals(Set.of(actor)) || !registered.targets().equals(Set.of(target)))
            return false;
        CoopEncounterRounds.confirmCasualties(save, round, actor, target, sector.getClock().getTimestamp(), members);
        recordWinningCasualty(sector, host, round, actor, target);
        var witnessed = Contract.decode(table(save).get(target));
        return "VICTORY".equals(witnessed.state()) && witnessed.round().equals(round) && witnessed.authority().equals(actor);
    }

    public static void confirmSoloReturns(SectorAPI sector, String host, String round, String actor) {
        if (sector == null || sector.getPersistentData() == null) return;
        var data = sector.getPersistentData();
        var seal = CoopEncounterRounds.get(data, round);
        if (seal == null || !seal.authority().equals(actor) || !seal.players().equals(Set.of(actor))) return;
        for (String target : seal.targets()) confirmSoloReturn(sector, host, round, actor, target);
    }

    public static boolean confirmSoloReturn(SectorAPI sector, String host, String round, String actor, String target) {
        if (sector == null) return false;
        var data = sector.getPersistentData();
        var seal = CoopEncounterRounds.get(data, round);
        var raw = table(data).get(target);
        if (seal == null || raw == null || !seal.authority().equals(actor) || !seal.players().equals(Set.of(actor))
                || !seal.targets().contains(target)) return false;
        var contract = Contract.decode(raw);
        if (!contract.host().equals(host) || !contract.round().equals(round) || !contract.authority().equals(actor)) return false;
        if ("PAID".equals(contract.state()) || contract.returned()) return true;
        CoopEncounterRounds.settleCasualtyReturn(data, round, actor, target);
        confirmWinningReturn(sector, host, round, actor, target);
        return Contract.decode(table(data).get(target)).returned();
    }

    static boolean register(SectorAPI sector, String id, String host, String owner, BaseCustomBounty mission,
                            CoopVanillaRemnantBounty.Quote quoted) {
        var target = CoopVanillaRemnantBounty.originalTarget(mission);
        if (target == null || target.fleet() != quoted.data().fleet || mission.getCurrentStage() != Stage.BOUNTY
                || !sector.getIntelManager().hasIntel(mission) || sector.getEntityById(target.fleet().getId()) != target.fleet()
                || !target.fleet().getEventListeners().contains(mission) || mission.getCreditsReward() != quoted.credits()) return false;
        var save = sector.getPersistentData();
        var rows = table(save);
        var objects = objects(save, true);
        if (objects.size() >= CAPACITY || objects.containsKey(id)) return false;
        String previous = rows.get(target.fleet().getId());
        if (previous != null) {
            Contract closed = Contract.decode(previous);
            if (!closed.state().equals("PAID") && !closed.state().equals("FAILED")) return false;
        }
        var contract = new Contract(id, host, owner, target.fleet().getId(), target.flagship(),
                mission.getCreditsReward(), mission.getXPReward(), sector.getClock().getTimestamp(), "", "", false, "ACTIVE");
        var rep = CoopGuestMilitaryBountyStanding.terms(mission);
        if (rep == null) return false;
        var references = List.of(mission, target.fleet(), target.captain(), rep);
        if (previous != null) {
            // A surviving station may be offered again. Preserve its prior receipt under the old contract UUID.
            var old = Contract.decode(previous);
            rows.put("closed:" + old.id(), previous);
        }
        rows.put(contract.target(), contract.encode());
        objects.put(id, references);
        disableHostAwards(mission);
        bindUnderworldEscort(mission, owner);
        return true;
    }

    private static void bindUnderworldEscort(BaseCustomBounty mission, String owner) {
        // The stock trade fleet schedules its escort when the player nears the destination.
        if ("ucb".equals(mission.getMissionId()) && mission.getCurrentStage() == Stage.BOUNTY)
            NexMissionTravel.bind(mission, owner);
    }

    static void disableHostAwards(BaseCustomBounty mission) {
        mission.addTag(MANAGED);
        mission.setCreditReward(0);
        mission.setXPReward(0);
        mission.setRepRewardPerson(0f);
        mission.setRepRewardFaction(0f);
        mission.setRepPenaltyPerson(0f);
        mission.setRepPenaltyFaction(0f);
        mission.setDoNotAutoAddPotentialContactsOnSuccess();
    }

    public static boolean owns(SectorAPI sector, Object mission) {
        return sector != null && CoopVanillaRemnantBounty.exact(mission)
                && ((BaseCustomBounty) mission).getIntelTags(null).contains(MANAGED);
    }

    /** Called at a confirmed native winning engagement, before the original target can disappear. */
    public static void recordWinningCasualty(SectorAPI sector, String host, String round, String authority, String target) {
        if (sector == null) return;
        var save = sector.getPersistentData();
        var rows = table(save);
        var raw = rows.get(target);
        if (raw == null) return;
        var contract = Contract.decode(raw);
        if (!host.equals(contract.host()) || !"ACTIVE".equals(contract.state()) || !contract.round().isEmpty()) return;
        var fact = exactCasualty(save, contract, round, authority);
        if (fact == null) return;
        var original = objects(save, false).get(contract.id());
        if (original == null || !(original.get(0) instanceof BaseCustomBounty mission)
                || !(original.get(1) instanceof CampaignFleetAPI fleet) || !(original.get(2) instanceof PersonAPI captain)) return;
        // Native combat can replace the flagship before this callback. The sealed losses identify the registered ship.
        if (!CoopVanillaRemnantBounty.hasBoundTarget(mission, fleet, captain) || sector.getEntityById(target) != fleet
                || !sector.getIntelManager().hasIntel(mission) || !fleet.getEventListeners().contains(mission)
                || !CoopVanillaRemnantBounty.beforeDeadline(mission, fleet.getContainingLocation())
                || mission.getCurrentStage() != Stage.BOUNTY || mission.getResult() != null
                || mission.getPerson().getMemoryWithoutUpdate().get("$" + mission.getMissionId() + "_ref") != mission) return;
        var limit = CoopVanillaRemnantBounty.timeLimit(mission);
        var witness = new java.util.ArrayList<>(original);
        witness.add(System.currentTimeMillis());
        if (limit != null) {
            witness.add(limit);
            witness.add(Float.toString(limit.days));
        }
        objects(save, true).put(contract.id(), witness);
        rows.put(target, contract.at(round, authority, false, "VICTORY").encode());
        if (limit != null) limit.days = Float.MAX_VALUE;
    }

    /** The round manager calls this only after the final winning return and losses have been sealed. */
    public static void confirmWinningReturn(SectorAPI sector, String host, String round, String authority, String target) {
        if (sector == null) return;
        var save = sector.getPersistentData();
        var rows = table(save);
        var raw = rows.get(target);
        if (raw == null) return;
        var contract = Contract.decode(raw);
        if (!host.equals(contract.host()) || !"VICTORY".equals(contract.state())
                || !round.equals(contract.round()) || !authority.equals(contract.authority())) return;
        var fact = exactCasualty(save, contract, round, authority);
        if (fact == null || !fact.returnSettled()) return;
        contract = contract.at(round, authority, true, "VICTORY");
        rows.put(target, contract.encode());
    }

    static boolean creditLine(CareerTransfers.Effect effect) {
        return "CREDITS".equals(effect.kind()) && effect.quantity()>0 && effect.id().length()==81
                && effect.id().endsWith("."+CareerBoard.hash(effect.player())+".credits")
                && effect.id().substring(0,36).matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    }

    static void reconcile(SectorAPI sector, String host) {
        var save = sector.getPersistentData();
        var rows = table(save);
        for (String raw : List.copyOf(rows.values())) {
            var contract = Contract.decode(raw);
            if (host.equals(contract.host()) && ("ACTIVE".equals(contract.state()) || "VICTORY".equals(contract.state()))) {
                try {
                    reconcile(sector, save, contract);
                } catch (RuntimeException | LinkageError unreadable) {
                    CoopLog.warn(CoopGuestMilitaryBounty.class, "Could not reconcile military bounty " + contract.id(), unreadable);
                }
            }
        }
    }

    private static void reconcile(SectorAPI sector, Map<String, Object> save, Contract contract) {
        var original = objects(save, false).get(contract.id());
        if (original == null || !(original.get(0) instanceof BaseCustomBounty mission)) return;
        bindUnderworldEscort(mission, contract.owner());
        if ("VICTORY".equals(contract.state()) && !contract.returned()) {
            var proof = exactCasualty(save, contract, contract.round(), contract.authority());
            if (proof != null && CoopDelegatedBattleCoordinator.settledTargetWin(save, contract.round(), contract.authority(), contract.target())) {
                CoopEncounterRounds.settleCasualtyReturn(save, contract.round(), contract.authority(), contract.target());
                contract = contract.at(contract.round(), contract.authority(), true, "VICTORY");
                table(save).put(contract.target(), contract.encode());
            } else if (original.size() >= 5 && returnGraceEnded(original, contract.target())) {
                restoreDeadline(mission, original);
                objects(save, true).put(contract.id(), List.copyOf(original.subList(0, 4)));
                contract = contract.at("", "", false, "ACTIVE");
                table(save).put(contract.target(), contract.encode());
            }
        }
        if (!contract.returned()) {
            if ("ACTIVE".equals(contract.state()) && mission.getResult() != null && !mission.getResult().success) {
                if (mission.getCurrentStage() == Stage.FAILED)
                    CoopGuestMilitaryBountyStanding.queue(save, contract.id(), contract.owner(), (String) original.get(3), false);
                close(save, contract, "FAILED");
            }
            return;
        }
        var fact = exactCasualty(save, contract, contract.round(), contract.authority());
        if (fact == null || !fact.returnSettled()) return;
        var roster = CoopEncounterRounds.get(save, contract.round()).players();
        var eligible = new LinkedHashSet<>(new TreeSet<>(roster));
        eligible.add(contract.owner());
        if (eligible.size() > coop.net.CoopNetStartupConfig.MAX_ROOM_PLAYERS_V1) return;
        var grants=new java.util.ArrayList<CareerTransfers.Effect>();
        for (String player : eligible) {
            String key = contract.id() + "." + CareerBoard.hash(player);
            grants.add(new CareerTransfers.Effect(key + ".credits", player, "CREDITS", "", "", contract.credits()));
            if (contract.xp() > 0)
                grants.add(new CareerTransfers.Effect(key + ".xp", player, "XP", "", "", contract.xp()));
        }
        CoopGuestMilitaryBountyStanding.effects(contract.id(), contract.owner(), (String) original.get(3), true, grants::add);
        // Compare every existing line before any native transition or missing-line repair.
        if (!CareerTransfers.acceptsAll(save,grants)) return;
        var fingerprints=CareerBoard.table(save,"militaryBountyReturnTerms");
        String terms=CareerBoard.hash(json(List.of(contract.id(),contract.host(),contract.owner(),contract.target(),
                contract.flagship(),contract.round(),contract.authority(),Long.toString(fact.campaignTimestamp()),
                grants.stream().map(g->List.of(g.id(),g.player(),g.kind(),g.item(),g.payload(),Integer.toString(g.quantity()))).toList())));
        String prior=fingerprints.putIfAbsent(contract.id(),terms);
        if (prior!=null && !prior.equals(terms)) return;
        restoreDeadline(mission, original);
        if (mission.getCurrentStage() == Stage.BOUNTY && mission.getResult() == null) {
            var memory = mission.getPerson().getMemoryWithoutUpdate();
            if (memory.get("$" + mission.getMissionId() + "_ref") != mission) return;
            memory.set("$" + mission.getMissionId() + "_completed", true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        var result = mission.getResult();
        if (mission.getCurrentStage() != Stage.COMPLETED || result == null || !result.success || result.reward != 0 || result.xp != 0)
            return;
        if (!CareerTransfers.acceptsAll(save,grants)) return;
        for (var grant:grants) CareerTransfers.queue(save,grant);
        close(save, contract, "PAID");
    }

    private static boolean returnGraceEnded(List<Object> original, String target) {
        long waited = System.currentTimeMillis() - (Long) original.get(4);
        var active = CoopBattleBridge.active();
        return waited >= CoopNetStartupConfig.fromSystemProperties().reconnectGraceMillis()
                && (active == null || !active.holdsCampaignTargetId(target));
    }

    private static void restoreDeadline(BaseCustomBounty mission, List<Object> original) {
        if (original.size() == 7 && original.get(5) instanceof TimeLimitData limit
                && limit == CoopVanillaRemnantBounty.timeLimit(mission) && limit.days == Float.MAX_VALUE)
            limit.days = Float.parseFloat((String) original.get(6));
    }

    private static void close(Map<String, Object> save, Contract contract, String phase) {
        table(save).put(contract.target(), contract.at(contract.round(), contract.authority(), contract.returned(), phase).encode());
        objects(save, true).remove(contract.id());
    }

    private static CoopEncounterRounds.Casualties exactCasualty(Map<String, Object> save, Contract contract,
                                                                String round, String authority) {
        var committed = CoopEncounterRounds.get(save, round);
        if (committed == null || !authority.equals(committed.authority()) || !committed.targets().contains(contract.target()))
            return null;
        var fact = CoopEncounterRounds.casualties(save, round, contract.target());
        return fact != null && authority.equals(fact.authority()) && fact.campaignTimestamp() >= contract.accepted()
                && fact.memberIds().contains(contract.flagship()) ? fact : null;
    }

    static List<Contract> contracts(SectorAPI sector, String owner) {
        return table(sector.getPersistentData()).values().stream().map(Contract::decode)
                .filter(contract -> Objects.equals(owner, contract.owner())).toList();
    }

    private static Map<String, String> table(Map<String, Object> save) {
        return CareerBoard.table(save, CONTRACTS);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<Object>> objects(Map<String, Object> save, boolean create) {
        var value = create ? save.computeIfAbsent(OBJECTS, ignored -> new java.util.LinkedHashMap<>()) : save.get(OBJECTS);
        return value instanceof Map<?, ?> rows ? (Map<String, List<Object>>) rows : Map.of();
    }
}
