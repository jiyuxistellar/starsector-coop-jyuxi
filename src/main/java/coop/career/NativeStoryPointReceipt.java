package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.characters.MutableCharacterStatsAPI;
import coop.net.CoopJson;

import java.util.Map;
import java.util.function.Predicate;

import static coop.compat.CoopNexCommandLedger.json;

/** Gives the actual native bonus for a field choice and reverses only a provably untouched spend. */
final class NativeStoryPointReceipt {
    static final String KIND = "NATIVE_FIELD_STORY_POINT";
    static final String EXTRACTION = "extr_storyOption";
    static final String JAIL = "jabr_storyOptionBar";
    static final String OUTPOST = "rsom_avoidCombat";

    private NativeStoryPointReceipt() {}

    static boolean valid(String id, String option, String site, int count) {
        if (site.isBlank() || site.length() > 200) return false;
        String source;
        if (EXTRACTION.equals(option) || JAIL.equals(option)) source = "port\\.parley\\.[a-f0-9-]{36}\\.story";
        else if (OUTPOST.equals(option)) source = "outpost\\.[a-f0-9-]{36}\\.bluff";
        else if (VolturnInterception.BLUFF.equals(option)) source = "volturn\\.[a-f0-9-]{36}\\.story";
        else if (AcademyCelestialPatrol.STORY.equals(option)) source = "celestial-patrol\\.[a-f0-9-]{36}\\.story";
        else if (NativeKnightField.STORY.equals(option)) source = "[a-f0-9-]{36}\\.knight\\.story";
        else if (KnightPatherPatrol.STORY.equals(option)) source = "knight-patrol\\.[a-f0-9-]{36}\\.story";
        else if (PirateProtectionMercenaries.STORY.equals(option)) source = "pirate-merc\\.[a-f0-9-]{36}\\.story";
        else if (UsurpersIntervention.storyOption(option)) source = "usurpers\\.[a-f0-9-]{36}\\.story";
        else if (NexFragmentsSupport.STORY.equals(option) && NexFragmentsSupport.scene(site)) source = "fragments-room\\.[a-f0-9-]{36}\\.story";
        else if (FalseIdolsStation.STORY.equals(option) && FalseIdolsStation.validStory(site)) source = "idols-station\\.[a-f0-9-]{36}\\.story";
        else if (CoopPatherDefector.STORY.equals(option)) source = "[a-f0-9-]{36}\\.rumor\\.recruit";
        else if (CoopAcademyVipParley.STORY.equals(option)) source = "vipPirateParley\\.[a-f0-9-]{36}\\.story";
        else if (AcademyContactNegotiation.storyOption(option)) source = "[a-f0-9-]{36}\\.purchaseStory";
        else if (AcademyArtifactNegotiation.KANTA.equals(option) || AcademyArtifactNegotiation.SCAVENGER.equals(option))
            source = "[a-f0-9-]{36}\\.artifactStory";
        else return false;
        return count == -1 && id.matches(source) || count == 1 && id.matches(source + "\\.refund");
    }

    static CareerTransfers.Effect refund(CareerTransfers.Effect debit) {
        return new CareerTransfers.Effect(debit.id() + ".refund", debit.player(), debit.kind(), debit.item(), debit.payload(), 1);
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts) {
        return apply(effect, hash, fleet, receipts, actor -> {
            var sector = Global.getSector();
            if (AcademyArtifactNegotiation.KANTA.equals(effect.item()) || AcademyArtifactNegotiation.SCAVENGER.equals(effect.item())
                    || CoopAcademyVipParley.STORY.equals(effect.item()))
                return CoopAcademyProbeEarly.localContact(actor, effect.payload());
            if (AcademyContactNegotiation.storyOption(effect.item()))
                return AcademyContactNegotiation.atSeller(sector, effect.payload());
            if (OUTPOST.equals(effect.item())) {
                var site = sector.getEntityById(effect.payload());
                return site instanceof com.fs.starfarer.api.campaign.PlanetAPI planet && site.isAlive()
                        && !planet.hasCondition(com.fs.starfarer.api.impl.campaign.ids.Conditions.DECIVILIZED)
                        && NativeCareerMissions.near(actor, site) && !CoopAcademyRuinsMission.adjacentThreat(actor);
            }
            if (VolturnInterception.BLUFF.equals(effect.item())) return VolturnInterception.sameLocalPatrol(actor,effect.payload());
            if (AcademyCelestialPatrol.STORY.equals(effect.item())) return AcademyCelestialPatrol.localContact(actor, effect.payload());
            if (KnightPatherPatrol.STORY.equals(effect.item())) return KnightPatherPatrol.localStory(sector,actor,effect.payload());
            if (PirateProtectionMercenaries.STORY.equals(effect.item())) return PirateProtectionMercenaries.localStory(actor,effect.payload());
            if (UsurpersIntervention.storyOption(effect.item()))
                return UsurpersIntervention.localSite(sector, actor, effect.item(), effect.payload());
            if (FalseIdolsStation.STORY.equals(effect.item())) return FalseIdolsStation.localStory(sector, actor, effect.payload());
            if (NexFragmentsSupport.STORY.equals(effect.item())) return NexFragmentsSupport.atControlRoom(actor, effect.payload());
            var location = CoopAcademyVipDelivery.localDock(sector);
            return location != null && effect.payload().equals(location.market())
                    && (!NativeKnightField.STORY.equals(effect.item()) || NativeKnightField.storyEligible(sector))
                    && (!CoopPatherDefector.STORY.equals(effect.item()) || CoopPatherDefector.hasSpace(actor));
        }, switch (effect.item()) {
            case EXTRACTION -> "为原生提取任务谈妥和平交接";
            case JAIL -> "在原港酒馆谈妥囚犯交接";
            case AcademyArtifactNegotiation.KANTA -> "冒称受坎塔指派取回学院物件";
            case AcademyArtifactNegotiation.SCAVENGER -> "说服拾荒者交出学院物件";
            case AcademyContactNegotiation.PIRATE_PURCHASE_BLUFF -> "与海盗议价购买学院技术物品";
            case AcademyContactNegotiation.PATHER_BLUFF -> "说服左径以低价交出学院技术物品";
            case AcademyContactNegotiation.PIRATE_RANSOM_BLUFF -> "与海盗谈妥较低的研究员赎金";
            case AcademyContactNegotiation.CHURCH_NEGOTIATION -> "说服卢德教会骑士免赎放人";
            case CoopAcademyVipParley.STORY -> "让原海盗相信贵宾受坎塔保护";
            case CoopPatherDefector.STORY -> "招募左径叛逃军官并取得基地线索";
            case VolturnInterception.BLUFF -> "用伪造的名单避过独裁领巡逻舰";
            case AcademyCelestialPatrol.STORY -> "说服原生左径巡逻放行观测舰队";
            case NativeKnightField.STORY -> "以塞亚冯的身份取得马扎洛特的线索";
            case KnightPatherPatrol.STORY -> "以柯顿修士的名义说服左径舰长放行";
            case PirateProtectionMercenaries.STORY -> "说服袭击海盗基地的原佣兵放弃合同";
            case UsurpersIntervention.MUTINY -> "说服独裁领巡逻舰交出舰长";
            case UsurpersIntervention.ESCAPE -> "协助独裁领巡逻舰舰长脱身";
            case UsurpersIntervention.TRICK -> "从乌姆布拉和平接出特工";
            case FalseIdolsStation.STORY -> "向左径站指挥官取得档案库的通行权";
            case NexFragmentsSupport.STORY -> "迫使原母舰工程师开启控制室";
            default -> "说服秘密前哨交出货物";
        });
    }

    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String, String> receipts,
                        Predicate<CampaignFleetAPI> eligible, String description) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet) return "WAIT";
        var stats = sector.getPlayerStats();
        if (stats == null || !stats.isPlayerStats()) return "WAIT";
        var saved = read(receipts, effect.id());
        if (saved != null && !hash.equals(saved.get("hash"))) return "REVIEW";
        if (saved != null && !"APPLYING".equals(saved.get("state"))) return (String) saved.get("state");
        if (effect.quantity() == 1) return refund(effect, hash, stats, receipts, saved);
        if (saved != null) {
            var before = (Map<?, ?>) saved.get("before");
            var after = (Map<?, ?>) saved.get("after");
            if (after == null) {
                // Checkpoint 57 recorded the completed Academy spend without its starting balance.
                if (!(saved.get("points") instanceof Number) || !CoopZigguratBlackmail.expected(stats, saved)) return "REVIEW";
                receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLIED")));
                return "APPLIED";
            }
            // When reloading the debit never repeats a partially spent point.
            return CoopZigguratBlackmail.expected(stats, after)
                    ? save(receipts, effect.id(), hash, "APPLIED", before, after) : "REVIEW";
        }
        if (!fleet.isAlive() || fleet.isDespawning() || fleet.getBattle() != null || stats.getStoryPoints() < 1 || !eligible.test(fleet))
            return save(receipts, effect.id(), hash, "REFUSED", Map.of(), Map.of());
        var settings = Global.getSettings();
        if (settings == null) return "WAIT";
        float fraction = settings.getBonusXP(effect.item());
        if (!Float.isFinite(fraction) || fraction < 0f || fraction > 1f) return "REFUSED";
        if (fraction > 0f && settings.getLevelupPlugin() == null) return "WAIT";
        var before = Map.of("points", stats.getStoryPoints(), "bonus", stats.getBonusXp(), "deferred", stats.getDeferredBonusXp());
        var after = fraction == 0f ? Map.of("points", stats.getStoryPoints() - 1,
                "bonus", stats.getBonusXp(), "deferred", stats.getDeferredBonusXp())
                : CoopZigguratBlackmail.expectedStorySpend(stats, settings, fraction);
        if (after == null) return "REVIEW";
        save(receipts, effect.id(), hash, "APPLYING", before, after);
        stats.spendStoryPoints(1, false, null, false, fraction, description);
        return CoopZigguratBlackmail.expected(stats, after)
                ? save(receipts, effect.id(), hash, "APPLIED", before, after) : "REVIEW";
    }

    private static String refund(CareerTransfers.Effect effect, String hash, MutableCharacterStatsAPI stats,
                                 Map<String, String> receipts, Map<String, Object> pending) {
        String debitId = effect.id().substring(0, effect.id().length() - ".refund".length());
        var debit = new CareerTransfers.Effect(debitId, effect.player(), effect.kind(), effect.item(), effect.payload(), -1);
        var snapshot = read(receipts, debitId);
        if (snapshot == null || !"APPLIED".equals(snapshot.get("state")) ||
                !CareerBoard.hash(json(debit.wire())).equals(snapshot.get("hash"))
                || !(snapshot.get("before") instanceof Map<?, ?> before) || !(snapshot.get("after") instanceof Map<?, ?> after)
                || before.isEmpty() || after.isEmpty()) return "REVIEW";
        if (pending == null && !CoopZigguratBlackmail.expected(stats, after)) return "REVIEW";
        int points = ((Number) before.get("points")).intValue();
        long bonus = ((Number) before.get("bonus")).longValue();
        long deferred = ((Number) before.get("deferred")).longValue();
        if (!matchesEither(stats.getStoryPoints(), points, after.get("points"))
                || !matchesEither(stats.getBonusXp(), bonus, after.get("bonus"))
                || !matchesEither(stats.getDeferredBonusXp(), deferred, after.get("deferred"))) return "REVIEW";
        save(receipts, effect.id(), hash, "APPLYING", after, before);
        stats.setBonusXp(bonus);
        stats.setDeferredBonusXp(deferred);
        stats.setStoryPoints(points);
        return CoopZigguratBlackmail.expected(stats, before)
                ? save(receipts, effect.id(), hash, "APPLIED", after, before) : "REVIEW";
    }

    private static boolean matchesEither(long current, long restored, Object spent) {
        return current == restored || current == ((Number) spent).longValue();
    }

    private static Map<String, Object> read(Map<String, String> receipts, String id) {
        String raw = receipts.get(id);
        return raw == null ? null : CoopJson.parseObject(raw);
    }

    private static String save(Map<String, String> receipts, String id, String hash, String state, Map<?, ?> before, Map<?, ?> after) {
        receipts.put(id, json(Map.of("hash", hash, "state", state, "before", before, "after", after)));
        return state;
    }
}
