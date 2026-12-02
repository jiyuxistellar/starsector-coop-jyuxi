package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.FireBest;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.FleetAdvanceScript;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageGenFromSeed;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageGenFromSeed.SDMParams;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageGenFromSeed.SalvageDefenderModificationPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageGenFromSeed.SalvageDefenderModificationPluginImpl;
import coop.career.CoopEncounterRounds;
import coop.compat.CoopFleetInteractionDialogWrapper;
import coop.compat.CoopNexCommandLedger;
import coop.handshake.CoopChecksum;
import coop.net.CoopJson;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.function.Predicate;

/** RC8 survey probe, survey ship, and mothership defender aftermath. */
public final class CoopStockDerelictWake {
    private static final String KEY = "coop.exploration.stockDerelictWake.v1";
    private static final String GUEST = KEY + ".guest";
    private static final String HOST = KEY + ".delegated";
    private static final String ENTERED = "$coopStockDerelictEntry";
    private static final String COUNTER = SalvageGenFromSeed.DEFEATED_DERELICT_STR;
    private static final Map<InteractionDialogAPI, Entry> entries = new WeakHashMap<>();

    private CoopStockDerelictWake() {}

    private enum Phase { PENDING, NATIVE, WRITING, COUNTER_DONE, DONE, REVIEW }
    private record Entry(SectorAPI world, SectorEntityToken site, CampaignFleetAPI fleet, String token,
                         WeakReference<FleetInteractionDialogPluginImpl> plugin) {}
    public record DelegatedReceipt(String host, String actor, String round, String target, String roster) {
        String wire() { return CoopNexCommandLedger.json(List.of(host, actor, round, target, roster)); }

        static DelegatedReceipt read(String raw) {
            if (raw == null || raw.length() > 2500) return null;
            try {
                if (!(CoopJson.parse(raw) instanceof List<?> fields) || fields.size() != 5
                        || fields.stream().anyMatch(field -> !(field instanceof String s) || s.isBlank())) return null;
                return new DelegatedReceipt((String) fields.get(0), (String) fields.get(1), (String) fields.get(2),
                        (String) fields.get(3), (String) fields.get(4));
            } catch (IllegalArgumentException unreadable) {
                return null;
            }
        }
    }
    private record Receipt(String round, String authority, String owner, String fleet, String token, String siteProof,
                           List<String> members, List<Float> points, Phase phase, float before) {
        Receipt at(Phase phase, float before) {
            return new Receipt(round, authority, owner, fleet, token, siteProof, members, points, phase, before);
        }

        float after(float value) {
            for (float point : points) value += point;
            return value;
        }

        String wire() {
            return CoopNexCommandLedger.json(List.of(round, authority, owner, fleet, token, siteProof, members,
                    points.stream().map(point -> Float.toString(point)).toList(), phase.name(), Float.toString(before)));
        }

        static Receipt read(String raw) {
            if (raw == null) return null;
            if (raw.length() > 50_000 || !(CoopJson.parse(raw) instanceof List<?> fields) || fields.size() != 10)
                throw new IllegalArgumentException("stock defender proof");
            var members = ((List<?>) fields.get(6)).stream().map(String.class::cast).toList();
            var points = ((List<?>) fields.get(7)).stream().map(v -> Float.parseFloat((String) v)).toList();
            if (members.isEmpty() || members.size() > 256 || members.size() != points.size()
                    || members.size() != new HashSet<>(members).size()
                    || points.stream().anyMatch(point -> !Float.isFinite(point) || point < 0))
                throw new IllegalArgumentException("stock defender casualties");
            float before = Float.parseFloat((String) fields.get(9));
            if (!Float.isFinite(before)) throw new IllegalArgumentException("stock defender counter");
            return new Receipt((String) fields.get(0), (String) fields.get(1), (String) fields.get(2),
                    (String) fields.get(3), (String) fields.get(4), (String) fields.get(5), members, points,
                    Phase.valueOf((String) fields.get(8)), before);
        }
    }

    public static boolean choose(String action, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var sector = Global.getSector();
        if (sector == null || dialog == null || scopes == null) return false;
        var site = dialog.getInteractionTarget();
        if (!isStockSite(site) || !(dialog.getPlugin() instanceof RuleBasedInteractionDialogPluginImpl rulePlugin)
                || scopes != rulePlugin.getMemoryMap()) return false;
        var memory = site.getMemoryWithoutUpdate();
        if (memory != scopes.getOrDefault(MemKeys.ENTITY, scopes.get(MemKeys.LOCAL)) || !memory.getBoolean("$hasDefenders")) return false;
        var fleet = memory.getFleet("$defenderFleet");
        if (fleet == null || fleet.getId() == null || fleet.getId().isBlank() || !stockCounter(sector, site, fleet)) return false;
        var rule = sector.getRules().getBestMatching("sal_defenders", "TriggerAutomatedDefenses", dialog, scopes);
        if (rule == null || !isStockDefenseRule(site.getCustomEntityType(), rule.getId()) || rule.getScriptCopy().size() != 1) return false;
        if ("eligible".equals(action)) return true;
        if (!"open".equals(action) || !FireBest.fire("sal_defenders", dialog, scopes, "TriggerAutomatedDefenses")) return false;
        var plugin = nativeFleetPlugin(dialog);
        if (plugin != null && dialog.getInteractionTarget() == fleet) {
            String token = UUID.randomUUID().toString();
            fleet.getMemoryWithoutUpdate().set(ENTERED, token);
            entries.put(dialog, new Entry(sector, site, fleet, token, new WeakReference<>(plugin)));
        }
        return true;
    }

    private static boolean isStockSite(SectorEntityToken site) {
        if (site == null || site.getFaction() == null || !Factions.DERELICT.equals(site.getFaction().getId())) return false;
        String type = site.getCustomEntityType();
        return Entities.DERELICT_SURVEY_PROBE.equals(type) || Entities.DERELICT_SURVEY_SHIP.equals(type)
                || Entities.DERELICT_MOTHERSHIP.equals(type);
    }

    private static boolean isStockDefenseRule(String type, String rule) {
        return switch (type) {
            case Entities.DERELICT_SURVEY_PROBE -> "sal_triggerProbeDefenders".equals(rule);
            case Entities.DERELICT_SURVEY_SHIP -> "sal_triggerSurveyShipDefenders".equals(rule);
            case Entities.DERELICT_MOTHERSHIP -> "sal_triggerMothershipDefendersBoth".equals(rule)
                    || "sal_triggerMothershipDefendersOnlyDrones".equals(rule)
                    || "sal_triggerMothershipDefendersOnlyItself".equals(rule);
            default -> false;
        };
    }

    private static boolean stockCounter(SectorAPI sector, SectorEntityToken site, CampaignFleetAPI fleet) {
        if (fleet.getFaction() == null || !Factions.DERELICT.equals(fleet.getFaction().getId()) || sector.getGenericPlugins() == null)
            return false;
        var params = new SDMParams();
        params.entity = site;
        params.factionId = Factions.DERELICT;
        var plugin = sector.getGenericPlugins().pickPlugin(SalvageDefenderModificationPlugin.class, params);
        return plugin != null && plugin.getClass() == SalvageDefenderModificationPluginImpl.class;
    }

    private static FleetInteractionDialogPluginImpl nativeFleetPlugin(InteractionDialogAPI dialog) {
        var plugin = dialog.getPlugin();
        if (plugin instanceof CoopFleetInteractionDialogWrapper wrapper) plugin = wrapper.nativeDelegate();
        return plugin != null && plugin.getClass() == FleetInteractionDialogPluginImpl.class
                ? (FleetInteractionDialogPluginImpl) plugin : null;
    }

    private static Entry liveEntry(InteractionDialogAPI dialog) {
        var entry = entries.get(dialog);
        return entry != null && entry.world() == Global.getSector() && entry.fleet() == dialog.getInteractionTarget()
                && entry.plugin().get() == nativeFleetPlugin(dialog) ? entry : null;
    }

    public static void remember(SectorAPI sector, String round, String target, CampaignFleetAPI fleet, InteractionDialogAPI dialog) {
        var entry = liveEntry(dialog);
        if (entry == null || entry.world() != sector || fleet != entry.fleet() || !stockCounter(sector, entry.site(), fleet)) return;
        var storedRound = CoopEncounterRounds.get(sector.getPersistentData(), round);
        var losses = CoopEncounterRounds.casualties(sector.getPersistentData(), round, target);
        var snapshot = fleet.getFleetData().getSnapshot();
        if (storedRound == null || !storedRound.parent().isEmpty() || storedRound.players().size() < 2
                || !storedRound.players().contains(storedRound.initiator()) || losses == null || snapshot == null
                || snapshot.isEmpty() || snapshot.size() > 256 || snapshot.size() != losses.memberIds().size()
                || !fleet.getFleetData().getMembersListCopy().equals(snapshot)
                || !entry.token().equals(fleet.getMemoryWithoutUpdate().get(ENTERED))) return;
        var members = new ArrayList<String>();
        var points = new ArrayList<Float>();
        for (var member : snapshot) {
            float cost = member.getFleetPointCost();
            if (!losses.memberIds().contains(member.getId()) || members.contains(member.getId()) || !Float.isFinite(cost) || cost < 0) return;
            members.add(member.getId());
            points.add(cost);
        }
        String proof = CoopDefenderMarker.witnessed(sector).get(entry.site().getId());
        if (proof == null || CoopDefenderMarker.matchingSite(sector, entry.site().getId(), round, proof) != entry.site()) return;
        var rows = table(sector, true);
        if (rows.size() >= 256) return;
        rows.putIfAbsent(entry.site().getId(), new Receipt(round, storedRound.authority(), storedRound.initiator(),
                fleet.getId(), entry.token(), proof, List.copyOf(members), List.copyOf(points), Phase.PENDING, 0).wire());
    }

    public static Runnable bracket(InteractionDialogAPI dialog) {
        var entry = liveEntry(dialog);
        if (entry == null) return null;
        var sector = entry.world();
        String site = entry.site().getId();
        var rows = table(sector, false);
        var old = Receipt.read(rows.get(site));
        if (old == null || old.phase() != Phase.PENDING || !entry.token().equals(old.token())) return null;
        var global = sector.getMemoryWithoutUpdate();
        float before = global.getFloat(COUNTER);
        if (!Float.isFinite(before) || !Float.isFinite(old.after(before))) return null;
        var nativeCall = old.at(Phase.NATIVE, before);
        rows.put(site, nativeCall.wire());
        return () -> {
            if (sector != Global.getSector() || !nativeCall.wire().equals(rows.get(site))) return;
            float actual = global.getFloat(COUNTER);
            boolean entered = !entry.token().equals(entry.fleet().getMemoryWithoutUpdate().get(ENTERED));
            if (!entered) {
                rows.put(site, old.wire());
                return;
            }
            var memory = entry.site().getMemoryWithoutUpdate();
            boolean unlinked = memory.getBoolean("$defenderFleetDefeated") && memory.getFleet("$defenderFleet") == null;
            if (actual == nativeCall.after(before)) rows.put(site, nativeCall.at(Phase.COUNTER_DONE, before).wire());
            else if (unlinked || actual != before) rows.put(site, nativeCall.at(Phase.REVIEW, before).wire());
        };
    }

    public static void observeDelegatedGuest(SectorAPI sector, String host, String actor, String round,
            Set<String> players, String target, CampaignFleetAPI fleet, InteractionDialogAPI dialog,
            Set<String> localIds, Set<String> hostIds) {
        var entry = liveEntry(dialog);
        if (entry == null || fleet != entry.fleet() || sector == null || sector != entry.world() || sector.getClock() == null
                || host.isBlank() || host.equals(actor) || !target.equals(CoopExplorationDefenders.id(fleet))
                || !target.equals(CoopExplorationDefenders.PREFIX + entry.site().getId()) || players.contains(host)
                || !validIds(hostIds) || hostIds.size() != localIds.size()) return;
        var pending = table(sector, GUEST, true);
        if (pending.size() >= 256 || pending.containsKey(round)) return;
        var data = sector.getPersistentData();
        CoopEncounterRounds.seal(data, round, "", actor, actor, players, Set.of(target));
        long now = sector.getClock().getTimestamp();
        if (CoopEncounterRounds.confirmCasualties(data, round, actor, target, now, localIds) == null
                || CoopEncounterRounds.confirmDefeat(data, round, actor, target, now) == null) return;
        CoopDefenderMarker.remember(sector, round, target, fleet);
        remember(sector, round, target, fleet, dialog);
        var row = Receipt.read(table(sector, false).get(entry.site().getId()));
        if (row != null && row.round().equals(round) && row.token().equals(entry.token()))
            pending.put(round, new DelegatedReceipt(host, actor, round, target, fingerprint(hostIds)).wire());
    }

    public static DelegatedReceipt recordDelegatedHost(SectorAPI sector, String host, String actor, String round,
            String target, Set<String> members) {
        if (sector == null || !target.startsWith(CoopExplorationDefenders.PREFIX) || !validIds(members)) return null;
        var proof = new DelegatedReceipt(host, actor, round, target, fingerprint(members));
        if (hostConfirmed(sector, proof)) return proof;
        var data = sector.getPersistentData();
        var committed = CoopEncounterRounds.get(data, round);
        var losses = CoopEncounterRounds.casualties(data, round, target);
        var defeat = CoopEncounterRounds.defeat(data, round, target);
        if (committed == null || !committed.parent().isEmpty() || !committed.authority().equals(actor)
                || !committed.initiator().equals(actor) || !committed.targets().equals(Set.of(target))
                || losses == null || defeat == null || !losses.returnSettled() || !defeat.returnSettled()
                || !losses.authority().equals(actor) || !defeat.authority().equals(actor)
                || !losses.memberIds().equals(members)) return null;
        var fleet = CoopExplorationDefenders.resolve(sector, target);
        var site = CoopExplorationDefenders.origin(sector, fleet);
        if (!isStockSite(site) || !stockCounter(sector, site, fleet)) return null;
        var roster = fleet.getFleetData().getMembersListCopy();
        if (roster.size() != members.size() || !members.equals(new HashSet<>(roster.stream().map(m -> m.getId()).toList()))) return null;
        var staged = table(sector, HOST, true);
        if (staged.size() >= 256) return null;
        staged.putIfAbsent(round, proof.wire());
        return hostConfirmed(sector, proof) ? proof : null;
    }

    public static boolean hostConfirmed(SectorAPI sector, DelegatedReceipt proof) {
        return sector != null && proof.wire().equals(table(sector, HOST, false).get(proof.round()));
    }

    public static List<DelegatedReceipt> pendingGuest(SectorAPI sector, String host, String actor) {
        if (sector == null || host.isBlank() || actor.isBlank()) return List.of();
        return table(sector, GUEST, false).values().stream().map(DelegatedReceipt::read)
                .filter(proof -> proof != null && host.equals(proof.host()) && actor.equals(proof.actor()))
                .filter(proof -> {
                    var defeat = CoopEncounterRounds.defeat(sector.getPersistentData(), proof.round(), proof.target());
                    return defeat != null && !defeat.returnSettled();
                }).toList();
    }

    public static void confirmGuest(SectorAPI sector, DelegatedReceipt proof) {
        if (sector == null || !proof.target().startsWith(CoopExplorationDefenders.PREFIX)) return;
        var pending = table(sector, GUEST, false);
        if (!proof.wire().equals(pending.get(proof.round()))) return;
        var data = sector.getPersistentData();
        if (CoopEncounterRounds.settleCasualtyReturn(data, proof.round(), proof.actor(), proof.target()) != null)
            CoopEncounterRounds.settleDefeatReturn(data, proof.round(), proof.actor(), proof.target());
    }

    private static boolean validIds(Set<String> ids) {
        return !ids.isEmpty() && ids.size() <= 256 && ids.stream().noneMatch(id -> id == null || id.isBlank() || id.length() > 256);
    }

    private static String fingerprint(Set<String> members) {
        return CoopChecksum.sha256Text(CoopNexCommandLedger.json(members.stream().sorted().toList()));
    }

    static boolean blocksGenericRetirement(SectorAPI sector, String site) {
        var row = Receipt.read(table(sector, false).get(site));
        return row != null && row.phase() != Phase.DONE;
    }

    static void resume(SectorAPI sector, Predicate<String> targetHeld) {
        resume(sector, targetHeld, null, null);
    }

    public static void resumeGuest(SectorAPI sector, Predicate<String> targetHeld, String host, String actor) {
        if (!host.isBlank() && !actor.isBlank()) resume(sector, targetHeld, host, actor);
    }

    private static void resume(SectorAPI sector, Predicate<String> targetHeld, String host, String actor) {
        if (sector != Global.getSector()) return;
        var rows = table(sector, false);
        var guest = table(sector, GUEST, false);
        for (var item : List.copyOf(rows.entrySet())) {
            try {
                var row = Receipt.read(item.getValue());
                if (row.phase() == Phase.DONE || row.phase() == Phase.REVIEW) continue;
                String siteId = item.getKey(), target = CoopExplorationDefenders.PREFIX + siteId;
                var delegated = DelegatedReceipt.read(guest.get(row.round()));
                if (host == null ? delegated != null : delegated == null || !host.equals(delegated.host())
                        || !actor.equals(delegated.actor()) || !target.equals(delegated.target())) continue;
                if (targetHeld.test(target) || !settled(sector, row, target)) continue;
                var site = CoopDefenderMarker.matchingSite(sector, siteId, row.round(), row.siteProof());
                if (!isStockSite(site)) continue;
                var memory = site.getMemoryWithoutUpdate();
                var fleet = memory.getFleet("$defenderFleet");
                var ui = sector.getCampaignUI();
                var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
                if (dialog != null && (dialog.getInteractionTarget() == site || dialog.getInteractionTarget() == fleet)) continue;
                if (fleet != null && (!row.fleet().equals(fleet.getId()) || fleet.getBattle() != null
                        || !fleet.isEmpty() || !stockCounter(sector, site, fleet))) continue;
                if (fleet == null && !memory.getBoolean("$defenderFleetDefeated")) continue;

                var global = sector.getMemoryWithoutUpdate();
                float value = global.getFloat(COUNTER);
                boolean stamped = fleet != null && row.token().equals(fleet.getMemoryWithoutUpdate().get(ENTERED));
                if (row.phase() == Phase.PENDING || row.phase() == Phase.NATIVE && stamped) {
                    if (!stamped || !Float.isFinite(value) || !Float.isFinite(row.after(value))) continue;
                    row = row.at(Phase.WRITING, value);
                    rows.put(siteId, row.wire());
                }
                if (row.phase() == Phase.NATIVE || row.phase() == Phase.WRITING) {
                    float expected = row.after(row.before());
                    // RC8 FleetData.snapshot is transient. When the exact original fleet's
                    // snapshot expired at reload, use the ordered native costs sealed before loss.
                    if (fleet != null && value == row.before() && value != expected) global.set(COUNTER, expected);
                    else if (value != expected) {
                        rows.put(siteId, row.at(Phase.REVIEW, row.before()).wire());
                        continue;
                    }
                    if (global.getFloat(COUNTER) != expected) continue;
                    row = row.at(Phase.COUNTER_DONE, row.before());
                    rows.put(siteId, row.wire());
                }
                if (row.phase() == Phase.COUNTER_DONE && finishRetirement(sector, site, fleet, target)) {
                    rows.put(siteId, row.at(Phase.DONE, row.before()).wire());
                }
            } catch (RuntimeException | LinkageError pending) {
                // The verified row remains staged. No native scene, battle or reward is manufactured.
            }
        }
    }

    private static boolean finishRetirement(SectorAPI sector, SectorEntityToken site, CampaignFleetAPI fleet, String target) {
        if (fleet != null) return CoopExplorationDefenders.retireWithStockCounter(sector, target, fleet);
        // The original callback may have unlinked the fleet just before removing its advance script.
        site.getMemoryWithoutUpdate().unset("$hasDefenders");
        site.removeScriptsOfClass(FleetAdvanceScript.class);
        return true;
    }

    private static boolean settled(SectorAPI sector, Receipt row, String target) {
        var data = sector.getPersistentData();
        var round = CoopEncounterRounds.get(data, row.round());
        var defeat = CoopEncounterRounds.defeat(data, row.round(), target);
        var losses = CoopEncounterRounds.casualties(data, row.round(), target);
        return round != null && row.owner().equals(round.initiator()) && row.authority().equals(round.authority())
                && round.players().contains(row.owner()) && round.targets().contains(target) && defeat != null && losses != null
                && defeat.returnSettled() && losses.returnSettled() && row.authority().equals(defeat.authority())
                && row.authority().equals(losses.authority()) && losses.memberIds().equals(new HashSet<>(row.members()));
    }

    private static Map<String, String> table(SectorAPI sector, boolean create) {
        return table(sector, KEY, create);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, String> table(SectorAPI sector, String key, boolean create) {
        var data = sector.getPersistentData();
        if (data == null) return Map.of();
        var old = data.get(key);
        if (old instanceof Map<?, ?>) return (Map<String, String>) old;
        if (!create) return Map.of();
        var made = new LinkedHashMap<String, String>();
        data.put(key, made);
        return made;
    }
}
