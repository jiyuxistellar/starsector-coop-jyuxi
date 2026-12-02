package coop.compat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Phase 34D11: machine-readable inventory of Nexerelin feature domains and their current co-op
 * coverage. This is deliberately an evidence registry, not a claim that every listed authority
 * rule is already enforced by a runtime adapter.
 */
public final class CoopNexerelinDomainRegistry {
    public enum Domain {
        WORLD_GENERATION,
        FLEET_INTERACTION,
        NPC_STRATEGIC_AI,
        DIPLOMACY_ALLIANCES_WAR,
        MARKET_ECONOMY_COLONIES,
        INTEL_MISSIONS_EVENTS,
        HOSTILE_OPERATIONS,
        UI_ABILITIES_INTERACTIONS,
        SAVE_RECONNECT_RECOVERY,
        TACTICAL_COMBAT
    }

    public enum Coverage {
        PARTIAL_HOOKS,
        GENERIC_COOP_SYNC_ONLY,
        READ_ONLY_MIRROR,
        NOT_AUDITED,
        ENGINE_RUNTIME_UNVERIFIED
    }

    /** Intended authority boundary, not itself a permission to mutate game state. */
    public enum AuthorityBoundary {
        HOST_AUTHORITATIVE,
        HOST_ARBITRATED,
        LOCAL_PRESENTATION_WITH_HOST_COMMIT,
        NOT_YET_VALIDATED
    }

    public record DomainStatus(Domain domain, Coverage coverage, AuthorityBoundary authority,
                              String evidence, String remainingWork) {
        public DomainStatus {
            Objects.requireNonNull(domain, "domain");
            Objects.requireNonNull(coverage, "coverage");
            Objects.requireNonNull(authority, "authority");
            evidence = normalize(evidence);
            remainingWork = normalize(remainingWork);
        }

        public String diagnostic() {
            return domain.name() + "=" + coverage.name() + ";authority=" + authority.name()
                    + ";evidence=" + evidence + ";remaining=" + remainingWork;
        }
    }

    public record Summary(int total, int partialHooks, int genericOnly, int readOnlyMirror,
                          int notAudited, int runtimeUnverified) {
        public String diagnostic() {
            return "domains=" + total + ", partialHooks=" + partialHooks + ", genericSyncOnly="
                    + genericOnly + ", readOnlyMirror=" + readOnlyMirror + ", notAudited="
                    + notAudited + ", engineRuntimeUnverified=" + runtimeUnverified
                    + "; no domain is certified fully Nexerelin-compatible";
        }
    }

    private static final List<DomainStatus> STATUSES;
    private static final Map<Domain, DomainStatus> BY_DOMAIN;

    static {
        List<DomainStatus> entries = List.of(
                status(Domain.WORLD_GENERATION, Coverage.ENGINE_RUNTIME_UNVERIFIED,
                        AuthorityBoundary.HOST_AUTHORITATIVE,
                        "Seed/fingerprint and enabled-mod parity infrastructure exists; D11X also records 26 shared creation fields and hashes the saved profile; real worldgen equality is not verified end-to-end.",
                        "Compare both generated sectors, faction setup, starting relations and special-faction initialization."),
                status(Domain.FLEET_INTERACTION, Coverage.PARTIAL_HOOKS,
                        AuthorityBoundary.HOST_ARBITRATED,
                        "Native/Nexerelin fleet dialog detection, Engage observation and pre-battle OFFER/START gates exist.",
                        "Verify custom dialog variants, reinforcement/nearby fleet pulls, disengage paths and target changes in the real engine."),
                status(Domain.NPC_STRATEGIC_AI, Coverage.GENERIC_COOP_SYNC_ONLY,
                        AuthorityBoundary.HOST_AUTHORITATIVE,
                        "Generic NPC fleet set and motion replication exists.",
                        "Nex strategic assignments, special fleets, war-sim decisions and mission/AI script state are not replicated as Nex domain state."),
                status(Domain.DIPLOMACY_ALLIANCES_WAR, Coverage.PARTIAL_HOOKS,
                        AuthorityBoundary.HOST_AUTHORITATIVE,
                        "Generic faction relationship sync exists. D11-C captures a bounded host snapshot of audited Alliance/war-weariness/badboy fields; D11-D adds mirror freshness and authority-lifecycle fences. D11X offers host-approved native join/leave/create and war/peace vote submission for shared host faction assets. The guest still does not write native Nex state.",
                        "Safely reconcile alliance membership, war weariness and badboy on the guest, account for Nex event/Intel side effects and vote semantics, and test reconnect/replay in a live campaign."),
                status(Domain.MARKET_ECONOMY_COLONIES, Coverage.PARTIAL_HOOKS,
                        AuthorityBoundary.HOST_AUTHORITATIVE,
                        "Generic market transactions, selected submarkets and colony state synchronization exists. D11BZ adds Prism stock and native purchase history, Nex free-storage permissions, and additive commission guards without rule-ID collisions.",
                        "Nex resource pools, special market fields, colony/industry extensions and economic script timing need field-by-field audit."),
                status(Domain.INTEL_MISSIONS_EVENTS, Coverage.PARTIAL_HOOKS,
                        AuthorityBoundary.HOST_AUTHORITATIVE,
                        "D11-E mirrors selected InvasionIntel, NexRaidIntel and generic OffensiveFleetIntel summaries; D11-F adds a Coop-owned read-only summary of GroundBattleIntel; D11-G adds a bounded CovertActionIntel status mirror. None creates native Nex Intel or executes operations on the guest.",
                        "General Nex mission/Intel creation, progression, cancellation, failure, reward, archive/save and event-ledger semantics remain unaudited; ground battle unit-level synchronization and casualty application remain unsupported."),
                status(Domain.HOSTILE_OPERATIONS, Coverage.PARTIAL_HOOKS,
                        AuthorityBoundary.HOST_AUTHORITATIVE,
                        "D11-E reads bounded InvasionIntel/NexRaidIntel and generic OffensiveFleetIntel status; D11-F reads GroundBattleIntel market/factions/turn/deployment aggregates; D11-G reads CovertActionIntel definition/name/market/factions/status/result/level/cost/duration via an audited getter-only surface. D11X adds host-approved move/cancel/withdraw/deploy, covert abort and offensive abort, operating only on shared host assets.",
                        "Guest-side battle unit simulation, guest-owned per-unit movement/combat, casualty/loss application, rewards, independent covert operations assets, lossless terminal event delivery and live dual-client lifecycle remain unimplemented."),
                status(Domain.UI_ABILITIES_INTERACTIONS, Coverage.PARTIAL_HOOKS,
                        AuthorityBoundary.LOCAL_PRESENTATION_WITH_HOST_COMMIT,
                        "Coop ability arbitration and the fleet-interaction wrapper provide limited hooks.",
                        "Nex-specific abilities/dialogs must separate local presentation from persistent world mutations and player approval/voting."),
                status(Domain.SAVE_RECONNECT_RECOVERY, Coverage.PARTIAL_HOOKS,
                        AuthorityBoundary.HOST_AUTHORITATIVE,
                        "Generic save checkpoints, guest snapshots and reconnect/session cleanup exist. D11X adds saved command receipts, interrupted-execution quarantine, campaign-scoped retries, and stable native event IDs.",
                        "Native Nex graph serialization, vote completion, independent player resources and lossless terminal event/reward ledgers still require implementation and real save/restore validation."),
                status(Domain.TACTICAL_COMBAT, Coverage.ENGINE_RUNTIME_UNVERIFIED,
                        AuthorityBoundary.HOST_AUTHORITATIVE,
                        "D9/D10 code paths and virtual tests exist; the host remains intended combat authority.",
                        "Real Starsector engine and dual-Windows-client behavior still needs end-to-end validation."));
        EnumMap<Domain, DomainStatus> byDomain = new EnumMap<>(Domain.class);
        for (DomainStatus entry : entries) {
            if (byDomain.put(entry.domain(), entry) != null) {
                throw new ExceptionInInitializerError("Duplicate D11 domain " + entry.domain());
            }
        }
        if (byDomain.size() != Domain.values().length) {
            throw new ExceptionInInitializerError("D11 domain registry does not cover every domain");
        }
        STATUSES = Collections.unmodifiableList(new ArrayList<>(entries));
        BY_DOMAIN = Collections.unmodifiableMap(byDomain);
    }

    private CoopNexerelinDomainRegistry() {
    }

    public static List<DomainStatus> all() {
        return STATUSES;
    }

    public static DomainStatus get(Domain domain) {
        return BY_DOMAIN.get(Objects.requireNonNull(domain, "domain"));
    }

    public static Summary summary() {
        int partial = 0;
        int generic = 0;
        int readOnlyMirror = 0;
        int unaudited = 0;
        int runtimeUnverified = 0;
        for (DomainStatus entry : STATUSES) {
            switch (entry.coverage()) {
                case PARTIAL_HOOKS -> partial++;
                case GENERIC_COOP_SYNC_ONLY -> generic++;
                case READ_ONLY_MIRROR -> readOnlyMirror++;
                case NOT_AUDITED -> unaudited++;
                case ENGINE_RUNTIME_UNVERIFIED -> runtimeUnverified++;
            }
        }
        return new Summary(STATUSES.size(), partial, generic, readOnlyMirror, unaudited, runtimeUnverified);
    }

    private static DomainStatus status(Domain domain, Coverage coverage, AuthorityBoundary authority,
                                       String evidence, String remainingWork) {
        return new DomainStatus(domain, coverage, authority, evidence, remainingWork);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim();
    }
}
