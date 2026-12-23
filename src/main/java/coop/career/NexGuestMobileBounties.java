package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.MissionCompletionRep;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import com.fs.starfarer.api.impl.campaign.missions.cb.BaseCustomBounty;
import com.fs.starfarer.api.impl.campaign.missions.cb.CustomBountyCreator.CustomBountyData;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import coop.net.CoopJson;
import coop.time.CoopMarketTradePolicy;
import coop.util.CoopLog;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static coop.compat.CoopNexCommandLedger.json;

/** Exact stock Dissonant bounty offers, with owner-bound acceptance and battle receipts. */
public final class NexGuestMobileBounties {
    static final String PREFIX = "nex.mobile-bounty.";
    static final String REP = "NEX_GUEST_MOBILE_REP";
    private static final String CONTACT = "nex_dissonant";
    private static final String FACTION = "remnant";
    private static final String MISSION = "nex_remcb";
    private static final String JOURNAL = "nexGuestMobileBounties";
    private static final String PINS = "coop.nex.guestMobileBountyRefs.v1";
    private static final String TARGETS = "coop.nex.guestMobileBountyTargets.v1";
    private static final List<String> DIFFICULTIES = List.of("LOW", "NORMAL", "HIGH");

    private final SectorAPI sector;
    private final Map<String, Offer> offers = new LinkedHashMap<>();
    private final NexDetachedMobileOffer detached;

    NexGuestMobileBounties(SectorAPI sector) {
        this.sector = sector;
        detached = new NexDetachedMobileOffer(sector);
    }

    void advance() { detached.advance(); }

    void release() {
        offers.clear();
        detached.dismiss();
    }

    private record Offer(BaseCustomBounty bounty, BaseMissionHub hub, InteractionDialogAPI dialog,
                         Map<String, MemoryAPI> scopes, CustomBountyData preview, CampaignFleetAPI actor,
                         CampaignFleetAPI target, String targetId, String commander, String flagship, String difficulty, int price, String revision) {
        boolean same(Offer next) {
            return bounty == next.bounty && hub == next.hub && dialog == next.dialog && scopes == next.scopes
                    && preview == next.preview && actor == next.actor && target == next.target && price == next.price
                    && targetId.equals(next.targetId) && commander.equals(next.commander)
                    && flagship.equals(next.flagship) && difficulty.equals(next.difficulty);
        }
    }

    /** Captured from the exact native preview before the original contact accepts it. */
    private record Preview(String commander, String flagship, long at, boolean quoteConfirmed) {
        boolean matches(NexRemnantBountyTarget.Target target) {
            return target != null && commander.equals(target.commander()) && flagship.equals(target.flagship())
                    && at == target.observedAt();
        }

        String encode() {
            return json(Map.of("commander", commander, "flagship", flagship, "at", at,
                    "quoteConfirmed", quoteConfirmed ? 1 : 0));
        }

        static Preview decode(String value) {
            if (value.isEmpty()) return null;
            var row = CoopJson.parseObject(value);
            var commander = (String) row.get("commander");
            var flagship = (String) row.get("flagship");
            long at = ((Number) row.get("at")).longValue();
            return commander != null && (commander.isEmpty() || validId(commander)) && validId(flagship) && at >= 0
                    ? new Preview(commander, flagship, at, Long.valueOf(1).equals(row.get("quoteConfirmed"))) : null;
        }
    }

    private record Claim(String id, String player, String target, int credits, int xp, float person, float faction,
                         float personFailure, float factionFailure, NexRemnantBountyTarget.Target binding,
                         String state, Preview preview) {
        String encode() {
            return json(Map.ofEntries(Map.entry("id", id), Map.entry("player", player), Map.entry("target", target),
                    Map.entry("credits", credits), Map.entry("xp", xp), Map.entry("person", Float.toHexString(person)),
                    Map.entry("faction", Float.toHexString(faction)), Map.entry("personFailure", Float.toHexString(personFailure)),
                    Map.entry("factionFailure", Float.toHexString(factionFailure)),
                    Map.entry("binding", binding == null ? "" : binding.encode()), Map.entry("state", state),
                    Map.entry("preview", preview == null ? "" : preview.encode())));
        }

        static Claim decode(String value) {
            var row = CoopJson.parseObject(value);
            String binding = (String) row.get("binding");
            return new Claim((String) row.get("id"), (String) row.get("player"), (String) row.get("target"),
                    ((Number) row.get("credits")).intValue(), ((Number) row.get("xp")).intValue(),
                    Float.parseFloat((String) row.get("person")), Float.parseFloat((String) row.get("faction")),
                    Float.parseFloat((String) row.get("personFailure")), Float.parseFloat((String) row.get("factionFailure")),
                    binding.isEmpty() ? null : NexRemnantBountyTarget.Target.parse(binding), (String) row.get("state"),
                    Preview.decode((String) row.getOrDefault("preview", "")));
        }

        Claim with(String state, NexRemnantBountyTarget.Target binding) {
            return new Claim(id, player, target, credits, xp, person, faction, personFailure, factionFailure, binding, state, preview);
        }

        Claim confirmQuote() {
            var verified = new Preview(preview.commander(), preview.flagship(), preview.at(), true);
            return new Claim(id, player, target, credits, xp, person, faction, personFailure, factionFailure, binding, state, verified);
        }

        boolean matchesQuote(BaseCustomBounty bounty) {
            return bounty.getCreditsReward() == credits && bounty.getXPReward() == xp
                    && Float.compare(bounty.getRepRewardSuccessPerson(), person) == 0
                    && Float.compare(bounty.getRepRewardSuccessFaction(), faction) == 0
                    && Float.compare(bounty.getRepPenaltyFailurePerson(), personFailure) == 0
                    && Float.compare(bounty.getRepPenaltyFailureFaction(), factionFailure) == 0;
        }
    }

    private Offer inspect(CampaignFleetAPI actor) {
        if (actor == null || !actor.isAlive() || actor.getBattle() != null || !NexInvasionReceipts.enabled(sector)
                || sector.getCampaignUI() == null || sector.getClock() == null || sector.getEconomy() == null
                || sector.getIntelManager() == null || sector.getImportantPeople() == null) return null;
        var dialog = sector.getCampaignUI().getCurrentInteractionDialog();
        if (dialog == null || !CoopMarketTradePolicy.nativeMarketPlugin(dialog.getPlugin()) || dialog.getOptionPanel() == null
                || !dialog.getOptionPanel().hasOption("contact_accept")) return null;
        var target = dialog.getInteractionTarget();
        var contact = target == null ? null : target.getActivePerson();
        var market = target == null ? null : target.getMarket();
        if (contact == null || contact != sector.getImportantPeople().getPerson(CONTACT)
                || !CONTACT.equals(contact.getId()) || contact.getFaction() == null || !FACTION.equals(contact.getFaction().getId())
                || market == null || !market.isInEconomy() || market.getPrimaryEntity() != target || contact.getMarket() != market
                || sector.getEconomy().getMarket(market.getId()) != market || !NativeCareerMissions.near(actor, target)) return null;
        var scopes = dialog.getPlugin().getMemoryMap();
        if (scopes == null) return null;
        var local = scopes.get(MemKeys.LOCAL);
        if (local == null || local != contact.getMemoryWithoutUpdate() || scopes.get(MemKeys.ENTITY) != target.getMemoryWithoutUpdate()
                || !MISSION.equals(local.getString("$missionId")) || !(local.get(BaseMissionHub.KEY) instanceof BaseMissionHub hub)
                || hub.getPerson() != contact || local.getBoolean(BaseMissionHub.CONTACT_SUSPENDED)
                || !(local.get("$nex_remcb_ref") instanceof BaseCustomBounty bounty)
                || !CoopGuestRemnantBounty.nativeContract(bounty) || bounty.getPerson() != contact
                || bounty.getHub() != hub || bounty.getCurrentStage() != null
                || hub.getOfferedMissions().stream().filter(candidate -> MISSION.equals(candidate.getMissionId())).count() != 1
                || hub.getOfferedMissions().stream().noneMatch(candidate -> candidate == bounty)
                || bounty.getRewardLimitPerson() != RepLevel.COOPERATIVE || bounty.getRewardLimitFaction() != RepLevel.COOPERATIVE
                || bounty.getPenaltyLimitPerson() != RepLevel.VENGEFUL || bounty.getPenaltyLimitFaction() != RepLevel.VENGEFUL) return null;
        var difficulty = local.getString(NexDetachedMobileOffer.DIFFICULTY);
        var preview = NativePreview.read(bounty);
        return offer(actor, bounty, hub, dialog, scopes, preview, difficulty, bounty.getCreditsReward(), UUID.randomUUID().toString());
    }

    private static Offer offer(CampaignFleetAPI actor, BaseCustomBounty bounty, BaseMissionHub hub,
                               InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, CustomBountyData preview,
                               String difficulty, int price, String revision) {
        if (preview == null || preview.fleet == null || difficulty == null || !DIFFICULTIES.contains(difficulty)
                || price <= 0 || price > 100_000_000) return null;
        var target = preview.fleet;
        var flagship = target.getFlagship();
        String targetId = NexRemnantBountyTarget.fleetIdentity(target);
        if (targetId.isEmpty() || flagship == null || !validId(flagship.getId())) return null;
        String commanderId = "";
        if (!target.isStationMode()) {
            var commander = target.getCommander();
            if (commander == null || flagship.getCaptain() != commander || !validId(commander.getId())) return null;
            commanderId = commander.getId();
        }
        return new Offer(bounty, hub, dialog, scopes, preview, actor, target, targetId, commanderId, flagship.getId(),
                difficulty, price, revision);
    }

    private Offer detachedOffer(String player, CampaignFleetAPI actor, String difficulty) {
        if (!DIFFICULTIES.contains(difficulty)) return null;
        var nativeOffer = detached.current(player, actor);
        if (nativeOffer == null) return null;
        var bounty = nativeOffer.bounty();
        if (bounty.getCurrentStage() != null || bounty.getRewardLimitPerson() != RepLevel.COOPERATIVE
                || bounty.getRewardLimitFaction() != RepLevel.COOPERATIVE
                || bounty.getPenaltyLimitPerson() != RepLevel.VENGEFUL || bounty.getPenaltyLimitFaction() != RepLevel.VENGEFUL) return null;
        CustomBountyData data = NativePreview.variant(bounty, difficulty);
        if (data == null || data.fleet == null || Global.getFactory() == null) return null;
        var scope = Global.getFactory().createMemory();
        scope.set(NexDetachedMobileOffer.DIFFICULTY, difficulty);
        int amount = BaseHubMission.getRoundNumber(data.baseReward * bounty.getRewardMult());
        var flagship = data.fleet.getFlagship();
        var commander = data.fleet.isStationMode() ? null : data.fleet.getCommander();
        return offer(actor, bounty, nativeOffer.hub(), null, Map.of(MemKeys.LOCAL, scope), data, difficulty, amount,
                CareerBoard.hash(json(List.of(nativeOffer.revision(), difficulty, amount,
                        NexRemnantBountyTarget.fleetIdentity(data.fleet), commander == null ? "" : String.valueOf(commander.getId()),
                        flagship == null ? "" : String.valueOf(flagship.getId())))));
    }

    List<CareerBoard.Card> cards(String player, CampaignFleetAPI actor) {
        var data = sector.getPersistentData();
        var claims = CareerBoard.table(data, JOURNAL);
        var rows = new ArrayList<CareerBoard.Card>();
        boolean busy = false;
        for (String raw : claims.values()) {
            var claim = Claim.decode(raw);
            if (!player.equals(claim.player())) continue;
            busy |= !List.of("SUCCESS", "FAILED").contains(claim.state());
            var state = switch (claim.state()) {
                case "ACTIVE" -> "原生舰队已登记";
                case "SUCCESS" -> "已登记个人报酬";
                case "FAILED" -> "原生委托已失败";
                default -> "等待确切原生记录";
            };
            rows.add(CareerBoard.Card.of(PREFIX + claim.id(), 11, "余晖联系人赏金",
                    "原版目标 " + claim.target() + " · 赏金 " + claim.credits() + " 信用点", player,
                    claim.target(), state, claim.state(), List.of()));
        }
        var prior = offers.remove(player);
        if (busy) return rows;
        var current = inspect(actor);
        if (current == null) {
            addDetachedOffers(player, actor, rows);
            return rows;
        }
        var offer = prior != null && prior.same(current) ? prior : current;
        offers.put(player, offer);
        rows.add(card(player, offer, "offer"));
        return rows;
    }

    private void addDetachedOffers(String player, CampaignFleetAPI actor, List<CareerBoard.Card> rows) {
        if (detached.current(player, actor) == null) {
            var request = detached.requestCard(player, actor, PREFIX);
            if (request != null) rows.add(request);
            return;
        }
        for (String difficulty : DIFFICULTIES) {
            var offer = detachedOffer(player, actor, difficulty);
            if (offer != null) rows.add(card(player, offer, "detached." + difficulty));
        }
    }

    private static CareerBoard.Card card(String player, Offer offer, String kind) {
        return new CareerBoard.Card(PREFIX + kind, 11, "异响 · 原生余晖赏金",
                "当前报酬 " + offer.price() + " 信用点 · " + offer.difficulty(), player, offer.targetId(),
                "可接取", offer.revision(), List.of(new CareerBoard.Choice("ACCEPT", "接取当前原版赏金")));
    }

    String accept(String player, CampaignFleetAPI actor, CareerBoard.Card card, String choice) {
        if (!player.equals(card.owner())) return "只能处理本人委托";
        if (NexDetachedMobileOffer.REQUEST.equals(choice) && card.id().equals(PREFIX + "request")) {
            String outcome = detached.open(player, actor, card);
            if (detached.current(player, actor) != null
                    && DIFFICULTIES.stream().noneMatch(difficulty -> detachedOffer(player, actor, difficulty) != null)) {
                detached.dismiss();
                return "异响这次没有可接取的赏金";
            }
            return outcome;
        }
        boolean isDetached = card.id().startsWith(PREFIX + "detached.");
        var prior = isDetached ? detachedOffer(player, actor, card.id().substring((PREFIX + "detached.").length()))
                : offers.get(player);
        var fresh = isDetached ? prior : inspect(actor);
        if (!"ACCEPT".equals(choice) || (!isDetached && !card.id().equals(PREFIX + "offer"))
                || prior == null || fresh == null || !prior.same(fresh) || !prior.revision().equals(card.revision())
                || !prior.targetId().equals(card.target()))
            return "当前原生报价已变化，请刷新";

        return acceptOffer(player, actor, prior, isDetached);
    }

    private String acceptOffer(String player, CampaignFleetAPI actor, Offer prior, boolean isDetached) {
        var data = sector.getPersistentData();
        var claims = CareerBoard.table(data, JOURNAL);
        if (pins(data).values().stream().anyMatch(bounty -> bounty == prior.bounty())) return "原生报价已登记";
        var bounty = prior.bounty();
        if (!validDelta(prior.preview().repPerson) || !validDelta(prior.preview().repFaction)
                || !validDelta(bounty.getRepPenaltyFailurePerson()) || !validDelta(bounty.getRepPenaltyFailureFaction())
                || bounty.getXPReward() < 0 || bounty.getXPReward() > 100_000_000) return "当前原生报酬无法核对";
        if (isDetached && !detached.arm(player, actor, bounty)) return "联系人或原生委托状态已变化，请刷新";
        String id = UUID.randomUUID().toString();
        var preview = new Preview(prior.commander(), prior.flagship(), sector.getClock().getTimestamp(), false);
        var claim = new Claim(id, player, prior.targetId(), prior.price(), bounty.getXPReward(),
                prior.preview().repPerson, prior.preview().repFaction,
                bounty.getRepPenaltyFailurePerson(), bounty.getRepPenaltyFailureFaction(), null, "REVIEW", preview);
        claims.put(id, claim.encode());
        pins(data).put(id, bounty);
        targets(data).put(id, prior.target());
        offers.clear();
        try {
            prior.hub().accept(prior.dialog(), prior.scopes(), MISSION);
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Native mobile bounty acceptance requires readback", ex);
        } finally {
            claim = sealAcceptedQuote(bounty, claims, claim);
            if (isDetached) detached.dismiss();
        }
        try {
            var resumed = resumeReview(sector, claims, claim, bounty);
            if (resumed.state().equals("ACTIVE")) return "已原生接取余晖联系人赏金";
        } catch (RuntimeException | LinkageError ex) {
            CoopLog.warn(getClass(), "Native mobile bounty acceptance readback deferred " + id, ex);
        }
        return "原生报价已提交，等待目标核对";
    }

    private static Claim sealAcceptedQuote(BaseCustomBounty bounty, Map<String, String> claims, Claim claim) {
        if (bounty.getCurrentStage() == null) return claim;
        try {
            if (bounty.getCurrentStage() != BaseCustomBounty.Stage.BOUNTY || !claim.matchesQuote(bounty)) return claim;
            Claim confirmed = claim.confirmQuote();
            claims.put(claim.id(), confirmed.encode());
            return confirmed;
        } finally {
            suppressNativeHostAwards(bounty);
        }
    }

    private static Claim resumeReview(SectorAPI sector, Map<String, String> claims, Claim claim,
                                      BaseCustomBounty bounty) {
        var preview = claim.preview();
        if (preview == null || !preview.quoteConfirmed() || sector.getIntelManager() == null) return claim;
        var data = sector.getPersistentData();
        var target = targets(data).get(claim.id());
        if (target == null || !claim.target().equals(NexRemnantBountyTarget.fleetIdentity(target))
                || NexRemnantBountyTarget.exactFleet(bounty) != target) return claim;
        var binding = claim.binding();
        if (binding == null) {
            binding = NexRemnantBountyTarget.observeAccepted(bounty, preview.at());
            if (!preview.matches(binding) || !claim.target().equals(binding.fleet())) return claim;
            // Store the exact acceptance separately from Intel visibility and ownership registration.
            claim = claim.with("REVIEW", binding);
            claims.put(claim.id(), claim.encode());
        }
        if (!preview.matches(binding) || !claim.target().equals(binding.fleet())
                || !sector.getIntelManager().hasIntel(bounty)) return claim;
        if (bounty.getCurrentStage() == BaseCustomBounty.Stage.BOUNTY && !hostAwardsSuppressed(bounty)) {
            suppressNativeHostAwards(bounty);
        }
        if (!hostAwardsSuppressed(bounty)
                || !NativeCareerMissions.registerGuestMobileBounty(data, bounty, claim.player())) return claim;
        var active = claim.with("ACTIVE", binding);
        claims.put(active.id(), active.encode());
        return active;
    }

    private static boolean hostAwardsSuppressed(BaseCustomBounty bounty) {
        return bounty.getCreditsReward() == 0 && bounty.getXPReward() == 0 && bounty.getRepRewardSuccessPerson() == 0f
                && bounty.getRepRewardSuccessFaction() == 0f && bounty.getRepPenaltyFailurePerson() == 0f
                && bounty.getRepPenaltyFailureFaction() == 0f;
    }

    private static void suppressNativeHostAwards(BaseCustomBounty bounty) {
        bounty.setCreditReward(0);
        bounty.setXPReward(0);
        bounty.setRepRewardPerson(0f);
        bounty.setRepRewardFaction(0f);
        bounty.setRepPenaltyPerson(0f);
        bounty.setRepPenaltyFaction(0f);
    }

    static boolean owns(Map<String, Object> data, Object bounty) {
        return data.containsKey(PINS) && pins(data).values().stream().anyMatch(accepted -> accepted == bounty);
    }

    /** Runs after the normal participant journal is sealed, before delegated NPC despawn can fail the stock bounty. */
    public static void reconcile(SectorAPI sector, String roundId) {
        if (sector == null || sector.getPersistentData() == null || !NexInvasionReceipts.enabled(sector)) return;
        var data = sector.getPersistentData();
        if (!data.containsKey(PINS)) return;
        var claims = CareerBoard.table(data, JOURNAL);
        for (var entry : List.copyOf(pins(data).entrySet())) {
            var raw = claims.get(entry.getKey());
            if (raw == null) continue;
            var claim = Claim.decode(raw);
            var bounty = entry.getValue();
            if (!CoopGuestRemnantBounty.nativeContract(bounty)) continue;
            try {
                reconcileClaim(sector, data, claims, claim, bounty, roundId);
            } catch (RuntimeException | LinkageError unavailable) {
                CoopLog.warn(NexGuestMobileBounties.class, "Guest native mobile bounty readback deferred " + claim.id(), unavailable);
            }
        }
    }

    private static void reconcileClaim(SectorAPI sector, Map<String, Object> data, Map<String, String> claims,
                                       Claim claim, BaseCustomBounty bounty, String roundId) {
        if (claim.state().equals("REVIEW")) claim = resumeReview(sector, claims, claim, bounty);
        if (!(claim.state().equals("ACTIVE") || claim.state().equals("SETTLING")) || claim.binding() == null) return;
        var match = NexRemnantBattleProof.find(data, claim.binding(), claim.player());
        boolean win = match != null && (roundId == null || match.round().id().equals(roundId));
        if (win && bounty.getCurrentStage() == BaseCustomBounty.Stage.BOUNTY) {
            var target = NexRemnantBountyTarget.exactFleet(bounty);
            if (target == null || targets(data).get(claim.id()) != target
                    || !claim.target().equals(NexRemnantBountyTarget.fleetIdentity(target))) return;
            claims.put(claim.id(), claim.with("SETTLING", claim.binding()).encode());
            bounty.setCurrentStage(BaseCustomBounty.Stage.COMPLETED, null, null);
        }
        if (win && NexRemnantBattleProof.nativeSuccess(bounty)
                && bounty.getResult().reward == 0 && bounty.getResult().xp == 0) {
            queue(data, claim, true);
            claims.put(claim.id(), claim.with("SUCCESS", claim.binding()).encode());
            forget(data, claim.id());
        } else if (bounty.getCurrentStage() == BaseCustomBounty.Stage.FAILED && bounty.getResult() != null
                && !bounty.getResult().success) {
            queue(data, claim, false);
            claims.put(claim.id(), claim.with("FAILED", claim.binding()).encode());
            forget(data, claim.id());
        } else if (bounty.getCurrentStage() == BaseCustomBounty.Stage.FAILED_NO_PENALTY
                && bounty.getResult() != null && !bounty.getResult().success) {
            claims.put(claim.id(), claim.with("FAILED", claim.binding()).encode());
            forget(data, claim.id());
        }
    }

    private static void queue(Map<String, Object> data, Claim claim, boolean success) {
        if (success) {
            CareerTransfers.queue(data, new CareerTransfers.Effect(claim.id() + ".credits", claim.player(), "CREDITS", "", "", claim.credits()));
            if (claim.xp() > 0) CareerTransfers.queue(data, new CareerTransfers.Effect(claim.id() + ".xp", claim.player(), "XP", "", "", claim.xp()));
        }
        var suffix = success ? ".success" : ".failure";
        float person = success ? claim.person() : claim.personFailure();
        float faction = success ? claim.faction() : claim.factionFailure();
        if (person > 0) CareerTransfers.queue(data, new CareerTransfers.Effect(claim.id() + ".person" + suffix, claim.player(),
                REP, "person" + suffix, Float.toHexString(person), 1));
        if (faction > 0) CareerTransfers.queue(data, new CareerTransfers.Effect(claim.id() + ".faction" + suffix, claim.player(),
                REP, "faction" + suffix, Float.toHexString(faction), 1));
    }

    private static boolean validId(String id) {
        return id != null && !id.isBlank() && id.length() <= 200 && id.indexOf('\0') < 0;
    }

    private static boolean validDelta(float delta) {
        return Float.isFinite(delta) && delta >= 0f && delta <= 1f;
    }

    static boolean validReputation(String item, String payload, int quantity) {
        if (quantity != 1 || !List.of("person.success", "person.failure", "faction.success", "faction.failure").contains(item)) return false;
        try {
            float delta = Float.parseFloat(payload);
            return delta > 0 && validDelta(delta) && Float.toHexString(delta).equals(payload);
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    static String applyReputation(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet || !NexInvasionReceipts.enabled(sector)) return "WAIT";
        var previous = receipts.get(effect.id());
        if (previous != null) {
            var row = CoopJson.parseObject(previous);
            return hash.equals(row.get("hash")) && "APPLIED".equals(row.get("state")) ? "APPLIED" : "REVIEW";
        }
        var person = sector.getImportantPeople() == null ? null : sector.getImportantPeople().getPerson(CONTACT);
        boolean individual = effect.item().startsWith("person.");
        if (sector.getFaction(FACTION) == null || individual && (person == null || !CONTACT.equals(person.getId())
                || person.getFaction() == null || !FACTION.equals(person.getFaction().getId()))) return "WAIT";
        float delta = Float.parseFloat(effect.payload());
        boolean success = effect.item().endsWith(".success");
        var terms = new MissionCompletionRep(success ? delta : 0f, RepLevel.COOPERATIVE,
                success ? 0f : -delta, RepLevel.VENGEFUL);
        var action = new RepActionEnvelope(success ? RepActions.MISSION_SUCCESS : RepActions.MISSION_FAILURE, terms, null, true, false);
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLYING")));
        var applied = individual ? sector.adjustPlayerReputation(action, person) : sector.adjustPlayerReputation(action, FACTION);
        if (applied == null) return "REVIEW";
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }

    @SuppressWarnings("unchecked")
    private static Map<String, BaseCustomBounty> pins(Map<String, Object> data) {
        return (Map<String, BaseCustomBounty>) data.computeIfAbsent(PINS, ignored -> new LinkedHashMap<>());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, CampaignFleetAPI> targets(Map<String, Object> data) {
        return (Map<String, CampaignFleetAPI>) data.computeIfAbsent(TARGETS, ignored -> new LinkedHashMap<>());
    }

    private static void forget(Map<String, Object> data, String id) {
        pins(data).remove(id);
        targets(data).remove(id);
    }

    private static final class NativePreview {
        private static final MethodHandle GETTER = find("showData");
        private static final MethodHandle LOW = find("dataLow");
        private static final MethodHandle NORMAL = find("dataNormal");
        private static final MethodHandle HIGH = find("dataHigh");

        private static MethodHandle find(String name) {
            try {
                return MethodHandles.privateLookupIn(BaseCustomBounty.class, MethodHandles.lookup())
                        .findGetter(BaseCustomBounty.class, name, CustomBountyData.class);
            } catch (ReflectiveOperationException | RuntimeException unavailable) {
                return null;
            }
        }

        static CustomBountyData read(BaseCustomBounty bounty) {
            return get(bounty, GETTER);
        }

        static CustomBountyData variant(BaseCustomBounty bounty, String difficulty) {
            return get(bounty, switch (difficulty) {
                case "LOW" -> LOW;
                case "NORMAL" -> NORMAL;
                case "HIGH" -> HIGH;
                default -> null;
            });
        }

        private static CustomBountyData get(BaseCustomBounty bounty, MethodHandle getter) {
            if (getter == null) return null;
            try {
                return (CustomBountyData) getter.invokeExact(bounty);
            } catch (RuntimeException | Error failure) {
                throw failure;
            } catch (Throwable failure) {
                throw new IllegalStateException("Original Remnant offer preview unavailable", failure);
            }
        }
    }
}
