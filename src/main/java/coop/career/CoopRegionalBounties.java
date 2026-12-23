package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.FleetEventListener;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActions;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.SystemBountyIntel;
import com.fs.starfarer.api.impl.campaign.missions.PirateSystemBounty;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.util.Misc;
import coop.combat.CoopBattleEntityId;
import coop.net.CoopJson;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.*;
import java.util.function.Predicate;
import static coop.compat.CoopNexCommandLedger.json;

/** Use the room's sealed victim and killer records for bounties issued by the campaign. */
final class CoopRegionalBounties {
    static final String STANDING = "REGIONAL_BOUNTY_STANDING";
    private static final String GRANTS = "regionalBountyGrants";
    private static final String CLAIMED = "regionalBountyCasualties";
    private static final String OFFERS = "coop.regionalBountyOfferIds.v1";
    private static final String NEX = "exerelin.campaign.intel.FactionBountyIntel";
    private static final String NEX_CONTACT = "exerelin.campaign.intel.missions.MilitarySystemBounty";
    private static final VarHandle SYSTEM_RESULT = field(SystemBountyIntel.class,"latestResult",SystemBountyIntel.SystemBountyResult.class);
    private static final VarHandle CONTACT_RESULT = field(PirateSystemBounty.class,"latestResult",PirateSystemBounty.BountyResult.class);
    private static final VarHandle CONTACT_RATE = field(PirateSystemBounty.class,"baseBounty",int.class);
    private static final VarHandle CONTACT_ENEMY = field(PirateSystemBounty.class,"enemy",FactionAPI.class);
    private static final VarHandle CONTACT_MARKET = field(PirateSystemBounty.class,"market",MarketAPI.class);

    record Quote(String id,String faction,String kind,float rate,List<String> contactTerms) {
        Quote(String id,String faction,String kind,float rate) {this(id,faction,kind,rate,List.of());}
    }
    record Loss(float size, float points) {}
    record NativeAward(Object receipt, int payment, float fraction, java.util.function.IntConsumer keep) {}
    private record GrantKey(Quote quote, String player) {}
    private record Amount(float credits, float points) {
        Amount add(Quote quote, Loss loss) { return new Amount(credits + quote.rate * loss.size, points + loss.points); }
    }

    private CoopRegionalBounties() {}

    private static VarHandle field(Class<?> type, String name, Class<?> value) {
        try { return MethodHandles.privateLookupIn(type, MethodHandles.lookup()).findVarHandle(type, name, value); }
        catch (ReflectiveOperationException unavailable) { return null; }
    }

    @SuppressWarnings("unchecked")
    static String id(SectorAPI sector, Object offer) {
        var ids = (Map<Object,String>) sector.getPersistentData().computeIfAbsent(OFFERS, unused -> new LinkedHashMap<>());
        if (ids.size() >= 4096 && !ids.containsKey(offer)) {
            ids.keySet().removeIf(key -> key instanceof com.fs.starfarer.api.campaign.comm.IntelInfoPlugin intel && intel.isEnded());
            if (ids.size() >= 4096) return "";
        }
        return ids.computeIfAbsent(offer, unused -> UUID.randomUUID().toString());
    }

    static MarketAPI activeSystemMarket(SystemBountyIntel bounty) {
        if (bounty.isEnding() || bounty.isEnded() || !(bounty.getTimeRemainingFraction() > 0f)) return null;
        var market = bounty.getMarket();
        if (market == null || !market.isInEconomy() || market.getFaction() == null) return null;
        var owner = market.getFaction();
        return (bounty.isCommerceMode() ? owner.isPlayerFaction() : owner == bounty.getFactionForUIColors()) ? market : null;
    }

    static List<Quote> quotes(SectorAPI sector, CampaignFleetAPI victim, CampaignFleetAPI winner) {
        var manager = sector == null ? null : sector.getListenerManager();
        var listeners = manager == null ? null : manager.getListeners(FleetEventListener.class);
        var enemy = victim == null ? null : victim.getFaction();
        if (listeners == null || enemy == null || enemy.isPlayerFaction() || winner == null) return List.of();
        var quotes = new ArrayList<Quote>();
        for (var listener : listeners) {
            if (listener instanceof SystemBountyIntel bounty && listener.getClass() == SystemBountyIntel.class) {
                var market = activeSystemMarket(bounty);
                if (market == null || market.getLocationInHyperspace() == null || winner.getLocationInHyperspace() == null
                        || !Misc.isNear(winner, market.getLocationInHyperspace())) continue;
                boolean commerce = bounty.isCommerceMode();
                if (!market.getFaction().isHostileTo(enemy)
                        && (!commerce || !enemy.isHostileTo(Factions.INDEPENDENT))) continue;
                if (commerce && (Misc.isTrader(victim) || Factions.INDEPENDENT.equals(enemy.getId()))) continue;
                var faction = market.getFactionId();
                add(quotes, id(sector, bounty), faction, "SYSTEM", bounty.getBaseBounty());
            } else if (listener != null && NEX.equals(listener.getClass().getName())) {
                // Load the optional native API only when this actual listener is present.
                NexQuote.add(sector, listener, victim, quotes);
            } else if (listener instanceof PirateSystemBounty contact && supportedContact(contact)) {
                addContact(sector,contact,enemy,winner,quotes);
            }
        }
        return List.copyOf(quotes);
    }

    private static boolean supportedContact(PirateSystemBounty m) {
        return m.getClass()==PirateSystemBounty.class && "psb".equals(m.getMissionId())
                || NEX_CONTACT.equals(m.getClass().getName()) && "nex_msb".equals(m.getMissionId());
    }

    static boolean originalOffer(Object mission) {
        return mission instanceof PirateSystemBounty m && supportedContact(m);
    }

    static String offerProof(BaseHubMission mission) {
        if (!originalOffer(mission) || mission.getCurrentStage()!=null || mission.isMissionCreationAborted()
                || CONTACT_MARKET==null || CONTACT_RATE==null || CONTACT_ENEMY==null
                || !(CONTACT_MARKET.get(mission) instanceof MarketAPI target) || !target.isInEconomy()
                || !(CONTACT_ENEMY.get(mission) instanceof FactionAPI enemy)) return null;
        var issuer=mission.getPerson();
        var faction=issuer==null?null:issuer.getFaction();
        int rate=(int)CONTACT_RATE.get(mission);
        if (target.getId()==null || enemy.getId()==null || faction==null || faction.getId()==null
                || !militaryTargetStillHostile(Global.getSector(),(PirateSystemBounty)mission,target)
                || rate<=0 || rate>1_000_000) return null;
        return CareerBoard.hash(json(List.of(target.getId(),enemy.getId(),faction.getId(),rate,
                Float.toHexString(PirateSystemBounty.BOUNTY_DAYS))));
    }

    static String offerDetail(BaseHubMission mission) {
        var target=(MarketAPI)CONTACT_MARKET.get(mission);
        return Objects.toString(target.getName(),target.getId())+" · 护卫舰基准 "+CONTACT_RATE.get(mission)+" 信用点";
    }

    static boolean activeContact(SectorAPI sector,PirateSystemBounty m) {
        return CONTACT_MARKET!=null && CONTACT_MARKET.get(m) instanceof MarketAPI market && market.isInEconomy()
                && m.getCurrentStage()==PirateSystemBounty.Stage.BOUNTY && !m.isEnding() && !m.isEnded()
                && m.getElapsedInCurrentStage()<PirateSystemBounty.BOUNTY_DAYS && supportedContact(m)
                && militaryTargetStillHostile(sector,m,market);
    }

    private static boolean militaryTargetStillHostile(SectorAPI sector, PirateSystemBounty mission, MarketAPI market) {
        if (!NEX_CONTACT.equals(mission.getClass().getName())) return true;
        var giver = mission.getPerson();
        var issuer = giver == null ? null : giver.getFaction();
        var enemy = market.getFaction();
        return sector != null && sector.getEconomy() != null && market.getId() != null
                && sector.getEconomy().getMarket(market.getId()) == market
                && CONTACT_ENEMY != null && enemy != null && CONTACT_ENEMY.get(mission) == enemy
                && issuer != null && issuer.getId() != null && enemy.isHostileTo(issuer.getId());
    }

    private static void addContact(SectorAPI sector,PirateSystemBounty mission,FactionAPI enemy,CampaignFleetAPI winner,List<Quote> quotes) {
        if(CONTACT_RATE==null || CONTACT_ENEMY==null || CONTACT_RESULT==null || !activeContact(sector,mission) || CONTACT_ENEMY.get(mission)!=enemy)return;
        var market=(MarketAPI)CONTACT_MARKET.get(mission);
        var giver=mission.getPerson();
        int rate=(int)CONTACT_RATE.get(mission);
        if(market.getLocationInHyperspace()==null || winner.getLocationInHyperspace()==null || giver==null || giver.getFaction()==null
                || !Misc.isNear(winner,market.getLocationInHyperspace()) || rate<=0 || rate>1_000_000)return;
        var low=CoopGuestMilitaryBountyStanding.regionalTerms(mission,RepRewards.TINY,RepRewards.TINY);
        var middle=CoopGuestMilitaryBountyStanding.regionalTerms(mission,RepRewards.SMALL,RepRewards.SMALL);
        var high=CoopGuestMilitaryBountyStanding.regionalTerms(mission,RepRewards.MEDIUM,RepRewards.SMALL);
        if(low==null || middle==null || high==null)return;
        String id=id(sector,mission), faction=giver.getFaction().getId();
        if(!id.isEmpty())quotes.add(new Quote(id,faction,"CONTACT",rate,List.of(low,middle,high)));
    }

    static List<Quote> stillActive(SectorAPI sector, List<Quote> quotes) {
        if (quotes.isEmpty() || !(sector.getPersistentData().get(OFFERS) instanceof Map<?,?> refs)) return List.of();
        var open = new HashSet<String>();
        for (var entry : refs.entrySet()) {
            var offer = entry.getKey();
            if (!(entry.getValue() instanceof String id)) continue;
            if (offer instanceof SystemBountyIntel bounty) {
                var market = activeSystemMarket(bounty);
                if (market != null && quotes.stream().anyMatch(q -> q.id.equals(id) && q.faction.equals(market.getFactionId()))) open.add(id);
            } else if (offer != null && NEX.equals(offer.getClass().getName()) && NexQuote.active(offer)) {
                open.add(id);
            } else if (offer instanceof PirateSystemBounty contact && activeContact(sector,contact)) {
                if (contact.getPerson()!=null && contact.getPerson().getFaction()!=null
                        && quotes.stream().anyMatch(q -> q.id.equals(id) && q.faction.equals(contact.getPerson().getFaction().getId()))) open.add(id);
            }
        }
        return quotes.stream().filter(q -> open.contains(q.id)).toList();
    }

    static Map<String,NativeAward> nativeAwards(SectorAPI sector, Set<String> pending) {
        if (!(sector.getPersistentData().get(OFFERS) instanceof Map<?,?> refs)) return Map.of();
        var result = new LinkedHashMap<String,NativeAward>();
        for (var entry : refs.entrySet()) {
            if (!(entry.getValue() instanceof String id) || !pending.contains(id)) continue;
            var offer=entry.getKey();
            if (offer != null && offer.getClass()==SystemBountyIntel.class && SYSTEM_RESULT!=null
                    && SYSTEM_RESULT.get(offer) instanceof SystemBountyIntel.SystemBountyResult award)
                result.put(id,new NativeAward(award,award.payment,award.fraction,previous -> award.payment=previous));
            else if (offer != null && NEX.equals(offer.getClass().getName())) {
                var award=NexQuote.lastAward(offer);
                if(award!=null)result.put(id,award);
            } else if (offer instanceof PirateSystemBounty mission && supportedContact(mission) && CONTACT_RESULT!=null
                    && CONTACT_RESULT.get(offer) instanceof PirateSystemBounty.BountyResult award) {
                result.put(id,new NativeAward(award,award.payment,award.fraction,previous -> award.payment=previous));
            }
        }
        return result;
    }

    private static final class NexQuote {
        private static final VarHandle RATE = field(exerelin.campaign.intel.FactionBountyIntel.class,"baseBounty",float.class);
        private static final VarHandle RESULT = field(exerelin.campaign.intel.FactionBountyIntel.class,"latestResult",
                exerelin.campaign.intel.FactionBountyIntel.FactionBountyResult.class);
        private static final java.lang.invoke.MethodHandle ELIGIBLE = eligible();
        private static java.lang.invoke.MethodHandle eligible() {
            var type = exerelin.campaign.intel.FactionBountyIntel.class;
            try {
                return MethodHandles.privateLookupIn(type, MethodHandles.lookup())
                        .findVirtual(type, "shouldPayout", java.lang.invoke.MethodType.methodType(boolean.class, CampaignFleetAPI.class));
            } catch (ReflectiveOperationException unavailable) { return null; }
        }
        static void add(SectorAPI sector, FleetEventListener listener, CampaignFleetAPI victim, List<Quote> quotes) {
            var bounty = (exerelin.campaign.intel.FactionBountyIntel) listener;
            var issuer = bounty.getFactionForUIColors();
            if (issuer == null || RATE == null || ELIGIBLE == null || bounty.isEnding() || bounty.isEnded()
                    || !(bounty.getTimeRemainingFraction() > 0f)) return;
            try {
                if ((boolean) ELIGIBLE.invokeExact(bounty, victim))
                    CoopRegionalBounties.add(quotes, id(sector, bounty), issuer.getId(), "NEX", (float) RATE.get(bounty));
            } catch (RuntimeException | LinkageError unavailable) {
                coop.util.CoopLog.warn(CoopRegionalBounties.class, "Could not read native faction bounty", unavailable);
            } catch (Throwable failure) { throw new IllegalStateException(failure); }
        }

        static boolean active(Object registered) {
            var bounty = (exerelin.campaign.intel.FactionBountyIntel) registered;
            return !bounty.isEnded() && !bounty.isEnding() && bounty.getTimeRemainingFraction() > 0;
        }
        static NativeAward lastAward(Object offer) {
            if(RESULT==null || !(RESULT.get(offer) instanceof exerelin.campaign.intel.FactionBountyIntel.FactionBountyResult award))return null;
            return new NativeAward(award,award.payment,award.fraction,previous -> award.payment=previous);
        }

        static CoopRegionalBountyIntel.Offer describe(SectorAPI sector, Object original) {
            var bounty = (exerelin.campaign.intel.FactionBountyIntel) original;
            var issuer = bounty.getFactionForUIColors();
            if (RATE == null || issuer == null || !active(bounty) || !bounty.isPlayerVisible()) return null;
            String identity = id(sector, bounty);
            if (identity.isEmpty()) return null;
            return new CoopRegionalBountyIntel.Offer(identity, CoopRegionalBountyIntel.Kind.FACTION,
                    bounty.getName(), issuer.getId(), "", (float) RATE.get(bounty),
                    Math.max(0f, bounty.getDuration() - bounty.getElapsedDays()));
        }
    }

    static boolean isPublicBounty(Object intel) {
        return intel != null && (intel.getClass() == SystemBountyIntel.class || NEX.equals(intel.getClass().getName()));
    }

    static CoopRegionalBountyIntel.Offer factionOffer(SectorAPI sector, IntelInfoPlugin intel) {
        return intel != null && NEX.equals(intel.getClass().getName()) ? NexQuote.describe(sector, intel) : null;
    }

    private static void add(List<Quote> quotes, String id, String faction, String kind, float rate) {
        if (!id.isEmpty() && faction != null && faction.matches("[\\w.-]{1,150}") && Float.isFinite(rate)
                && rate > 0f && rate <= 1_000_000f) quotes.add(new Quote(id, faction, kind, rate));
    }

    static Map<String, Loss> losses(List<FleetMemberAPI> members) {
        if (members == null) return Map.of();
        var result = new TreeMap<String, Loss>();
        Set<String> ambiguous = new HashSet<>();
        for (var member : members) {
            if (member == null || member.getHullSpec() == null || member.getHullSpec().getHullSize() == null
                    || member.getId() == null || member.getId().isBlank() || member.isFighterWing()) continue;
            float size = Misc.getSizeNum(member.getHullSpec().getHullSize()), points = member.getFleetPointCost();
            if (Float.isFinite(size) && size > 0f && Float.isFinite(points) && points >= 0f
                    && result.putIfAbsent(member.getId(), new Loss(size, points)) != null) ambiguous.add(member.getId());
        }
        ambiguous.forEach(result::remove);
        return result;
    }

    private static String key(CoopEncounterRounds.Casualties proof) {
        return json(List.of(proof.round(), proof.target()));
    }

    static void record(Map<String,Object> save, CoopEncounterRounds.Casualties proof, List<Quote> quotes,
                       Map<String,Loss> victims, Map<String,CoopBattleEntityId> kills, String nativePayee) {
        record(save,proof,quotes,victims,kills,nativePayee,Map.of(),amounts -> true);
    }

    static void record(Map<String,Object> save, CoopEncounterRounds.Casualties proof, List<Quote> quotes,
                       Map<String,Loss> victims, Map<String,CoopBattleEntityId> kills, String nativePayee,
                       Map<String,Float> fractions, Predicate<Map<String,Integer>> settle) {
        if (proof == null || quotes.isEmpty() || kills.isEmpty()
                || !proof.equals(CoopEncounterRounds.casualties(save, proof.round(), proof.target()))) return;
        var round = CoopEncounterRounds.get(save, proof.round());
        if (round == null || !round.authority().equals(proof.authority())) return;
        var journal = CareerBoard.table(save, GRANTS);
        var claimed = CareerBoard.table(save, CLAIMED);
        String key = key(proof);
        if (!journal.containsKey(key)) {
            var amounts = new LinkedHashMap<GrantKey,Amount>();
            Map<String,String> newClaims = new LinkedHashMap<>();
            for (var victim : new TreeMap<>(kills).entrySet()) {
                var source = victim.getValue();
                var loss = victims.get(victim.getKey());
                if (source == null || source.playerId().equals(nativePayee) || !round.players().contains(source.playerId())
                        || source.localEntityId().isBlank() || !proof.memberIds().contains(victim.getKey()) || loss == null) continue;
                for (var quote : quotes) {
                    var token = CareerBoard.hash(json(List.of(quote.id, round.encounter(), proof.target(), victim.getKey())));
                    if (claimed.containsKey(token) || newClaims.putIfAbsent(token, key) != null) continue;
                    var group = new GrantKey(quote, source.playerId());
                    amounts.put(group, amounts.getOrDefault(group, new Amount(0f, 0f)).add(quote, loss));
                }
            }
            var effects = new ArrayList<Map<String,Object>>();
            var totals = new LinkedHashMap<String,Integer>();
            for (var payment : amounts.entrySet()) {
                var group = payment.getKey();
                var fraction=fractions.getOrDefault(group.quote.id,1f);
                int credits = (int) (payment.getValue().credits*fraction);
                if (credits <= 0 || credits > 100_000_000) continue;
                var base = "bounty.region." + CareerBoard.hash(json(List.of(key, group.quote.id, group.player)));
                effects.add(new CareerTransfers.Effect(base + ".credit", group.player, "CREDITS", "", "", credits).wire());
                totals.merge(group.quote.id,credits,Math::addExact);
                // Encode zero fleet points with +1 because the asset journal requires a positive quantity.
                int points = Math.min(999_999, (int) (payment.getValue().points*fraction));
                if(group.quote.contactTerms.size()==3) {
                    int tier=points<30?0:points<70?1:2;
                    CoopGuestMilitaryBountyStanding.effects(CareerBoard.hash(base),group.player,group.quote.contactTerms.get(tier),true,
                            effect -> effects.add(effect.wire()));
                } else effects.add(new CareerTransfers.Effect(base + ".rep", group.player, STANDING, group.quote.faction, group.quote.kind, points + 1).wire());
            }
            if (effects.isEmpty()) return;
            String encoded=json(effects);
            if (!settle.test(totals)) return;
            journal.put(key, encoded);
            claimed.putAll(newClaims);
        }
        if (proof.returnSettled()) queue(save, proof);
    }

    static void queue(Map<String,Object> save, CoopEncounterRounds.Casualties proof) {
        if (!(save.get("coop.career." + GRANTS + ".v1") instanceof Map<?,?> journal)
                || !(journal.get(key(proof)) instanceof String raw)) return;
        // The fixed award stays in the same persistent world as the authenticated battle and can be retried.
        for (var wire : (List<?>) CoopJson.parse(raw)) {
            CareerTransfers.queue(save, CareerTransfers.Effect.parse(coop.compat.CoopNexCommandLedger.map(wire)));
        }
    }

    static boolean valid(String id, String faction, String payload, int points) {
        return id.matches("bounty\\.region\\.[a-f0-9-]{36}\\.rep") && faction.matches("[\\w.-]{1,150}")
                && Set.of("SYSTEM","NEX").contains(payload) && points > 0 && points <= 1_000_000;
    }

    static String standing(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String,String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet || sector.getFaction(effect.item()) == null) return "WAIT";
        String raw = receipts.get(effect.id());
        if (raw != null) {
            var old = CoopJson.parseObject(raw);
            return hash.equals(old.get("hash")) && "APPLIED".equals(old.get("state")) ? "APPLIED" : "REVIEW";
        }
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLYING")));
        var action = "NEX".equals(effect.payload()) ? RepActions.COMMISSION_BOUNTY_REWARD : RepActions.SYSTEM_BOUNTY_REWARD;
        var context = new RepActionEnvelope(action, (float) (effect.quantity() - 1), null, null, true, false);
        if (sector.adjustPlayerReputation(context, effect.item()) == null) return "REVIEW";
        receipts.put(effect.id(), json(Map.of("hash", hash, "state", "APPLIED")));
        return "APPLIED";
    }
}
