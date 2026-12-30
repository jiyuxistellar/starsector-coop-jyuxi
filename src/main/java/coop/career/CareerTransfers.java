package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.SpecialItemData;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Items;
import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import java.util.*;

/** Authenticated host authorizes a fixed inventory delta. The affected client applies it to its actual fleet. */
final class CareerTransfers {
    private static final String SETTLED = "#";
    record Effect(String id,String player,String kind,String item,String payload,int quantity){
        Effect{
            CareerBoard.word(id,210);CareerBoard.word(player,160);CareerBoard.bounded(payload,(NexPersonalFleetCustody.EFFECT.equals(kind) || SalvageAssets.KIND.equals(kind))
                    ? coop.save.CoopGuestFleetImage.MAX_PORTABLE_ASSET_CHARS + 1024 : 24000);CareerBoard.bounded(item,240);
            if (quantity == 0 || Math.abs((long) quantity) > 100000000) throw new IllegalArgumentException("asset delta");
            var research = AcademyResearchEffects.rule(kind);
            boolean validKind = research != null ? research.validator().allows(id, item, payload, quantity)
                    : allowsOtherEffect(id, kind, item, payload, quantity);
            if (!validKind)
                throw new IllegalArgumentException("asset delta");
        }
        Map<String,Object> wire(){return Map.of("id",id,"player",player,"asset",kind,"item",item,"payload",payload,"qty",quantity);}
        static Effect parse(Map<String,Object> m){
            return new Effect((String)m.get("id"),(String)m.get("player"),(String)m.get("asset"),(String)m.get("item"),
                    (String)m.get("payload"),Math.toIntExact(((Number)m.get("qty")).longValue()));
        }
    }
    private static boolean allowsOtherEffect(String id, String kind, String item, String payload, int quantity) {
        if (kind == null) return false;
        return switch (kind) {
            case "OMEGA_CREDITS" -> id.matches("[a-f0-9-]{36}\\.omega\\.cost") && quantity<0 && item.isEmpty() && payload.isEmpty();
            case "CREDITS", "COMMODITY", "WEAPON", "FIGHTER", "STORY" -> true;
            case SalvageAssets.KIND -> SalvageAssets.valid(id,item,payload,quantity);
            case NativeSmugglingShipment.DEBIT -> id.matches("smuggling\\.[a-f0-9-]{36}\\.land")
                    && NativeSmugglingShipment.validDebit(item,payload,quantity);
            case NexStationInterception.DEBIT -> NexStationInterception.valid(id,item,payload,quantity);
            case NexDirectConquest.PROOF -> NexDirectConquest.validProof(id,item,payload,quantity);
            case StrayFlockTransport.CREW -> StrayFlockTransport.validCrew(id,item,payload,quantity);
            case StrayFlockTransport.ETHOS -> StrayFlockTransport.validEthos(id,item,payload,quantity);
            case NativeKnightField.TRAIT -> NativeKnightField.validTrait(id,item,payload,quantity);
            case KnightPatherPatrol.TRAIT -> KnightPatherPatrol.validTrait(id,item,payload,quantity);
            case NativeKnightField.CONTACT -> NativeKnightField.validContact(id,item,payload,quantity);
            case NexDefenseReinforcement.KIND -> NexDefenseReinforcement.valid(id,item,payload,quantity);
            case NexAdminDonation.KIND -> NexAdminDonation.valid(id,item,payload,quantity);
            case NexPersonalOutposts.MATERIAL -> NexPersonalOutposts.validMaterial(id,item,payload,quantity);
            case NexPersonalOutposts.CREW_PROOF -> NexPersonalOutposts.validCrewProof(id,item,payload,quantity);
            case NexPersonalOutposts.UPKEEP -> NexPersonalOutposts.validUpkeep(id,item,payload,quantity);
            case NexPersonalOutposts.DISPOSAL -> NexPersonalOutposts.validDisposal(id,item,payload,quantity);
            case NexDecivRevival.STANDING -> NexDecivRevival.validStanding(id,item,payload,quantity);
            case NexPersonalDebt.KIND -> NexPersonalDebt.valid(id,item,payload,quantity);
            case CoopRegionalBounties.STANDING -> CoopRegionalBounties.valid(id,item,payload,quantity);
            case NativeIndependentStory.IDOLS_AWARD -> NativeIndependentStory.validIdolsAward(id,item,payload,quantity);
            case FalseIdolsChoices.DEPOSIT -> FalseIdolsChoices.validDeposit(id,item,payload,quantity);
            case FalseIdolsChoices.TRAIT -> FalseIdolsChoices.validTrait(id,item,payload,quantity);
            case FalseIdolsChoices.ETHOS -> FalseIdolsChoices.validEthos(id,item,payload,quantity);
            case FalseIdolsLead.FLAG -> FalseIdolsLead.validFlag(id,item,payload,quantity);
            case FalseIdolsStation.FEE -> item.isEmpty() && FalseIdolsStation.validFee(id,payload,quantity);
            case NativeIndependentStory.ODDITY_ETHOS -> NativeIndependentStory.validOddityEthos(id, item, payload, quantity);
            case NativeIndependentStory.ODDITY_PROMISE -> NativeIndependentStory.validPromise(id, item, payload, quantity);
            case AcademyGateJourney.CREDENTIALS -> AcademyGateJourney.validCredentials(id, item, payload, quantity);
            case AcademyDaudAudience.KIND -> AcademyDaudAudience.valid(id, item, payload, quantity);
            case AcademyGateSurvey.KIND -> AcademyGateSurvey.valid(id, item, payload, quantity);
            case AcademyGateParleys.COMMISSION -> AcademyGateParleys.validCommission(id, item, payload, quantity);
            case AcademyKantaJourney.ACTOR_FACT -> AcademyKantaJourney.validFact(id, item, payload, quantity);
            case NexPersonalFleetCustody.EFFECT -> NexPersonalFleetCustody.valid(id, item, payload, quantity);
            case SharedGalatiaTutorial.FITTING -> SharedGalatiaTutorial.validFitting(id, item, payload, quantity);
            case SharedGalatiaTutorial.CORE_STANDING, SharedGalatiaTutorial.DEBRIEF_STANDING ->
                    SharedGalatiaTutorial.validCommanderStanding(kind, id, item, payload, quantity);
            case NativePassengerContracts.PILGRIMS -> id.matches("transport\\.[a-f0-9-]{36}\\.pilgrims") && item.isEmpty() && payload.isEmpty() && quantity==1;
            case MarketRaidObjective.GRANT,MarketRaidObjective.WITHDRAW -> MarketRaidObjective.valid(kind,id,item,payload,quantity);
            case FalseIdolsVisits.MET -> id.matches("[a-f0-9-]{36}\\.asher\\.met") && item.isEmpty() && payload.isEmpty() && quantity==1;
            case FalseIdolsVisits.COURSE -> FalseIdolsVisits.valid(id,item,payload,quantity);
            case CrisisPatherTithe.KIND -> CrisisPatherTithe.valid(id,item,payload,quantity);
            case CrisisPirateProtection.FEE, CrisisPirateProtection.STANDING -> CrisisPirateProtection.valid(kind,id,item,payload,quantity);
            case CareerWormholeAnchors.KIND -> CareerWormholeAnchors.valid(id,item,payload,quantity);
            case CareerFacilityConstruction.MATERIALS -> CareerFacilityConstruction.valid(id,item,payload,quantity);
            case StrayFlockReport.KIND -> StrayFlockReport.valid(id,item,payload,quantity);
            case UsurpersIntervention.IMOINU -> UsurpersIntervention.validImoinu(id,item,payload,quantity);
            case UsurpersCadenMeeting.ETHOS -> UsurpersCadenMeeting.validEthos(id,item,payload,quantity);
            case UsurpersHyderMeeting.TRAIT -> UsurpersHyderMeeting.validTrait(id, item, payload, quantity);
            case UsurpersHyderMeeting.MET -> id.matches("[a-f0-9-]{36}\\.hyder\\.met") && item.isEmpty() && payload.isEmpty() && quantity == 1;
            case UsurpersFieldReport.EXECUTOR_CLAIM -> id.matches("[a-f0-9-]{36}\\.sdtu\\.executorFlag")
                    && !item.isBlank() && payload.isEmpty() && quantity == 1;
            case UsurpersFieldReport.EXECUTOR_ETHOS -> id.matches("[a-f0-9-]{36}\\.sdtu\\.mercenary")
                    && "$ethosMercenary".equals(item) && payload.isEmpty() && quantity == 1;
            case HypershuntRepairs.KIT -> HypershuntRepairs.valid(id,item,payload,quantity);
            case PersonalStoryStanding.KIND -> PersonalStoryStanding.valid(id,item,payload,quantity);
            case AgentStandingReceipt.KIND -> AgentStandingReceipt.valid(id,item,payload,quantity);
            case NexPersonalDispatches.STANDING -> NexPersonalDispatches.validStanding(id, item, payload, quantity);
            case NexColonyExpeditionOrders.FAVOR -> NexColonyExpeditionOrders.validFavor(id,item,payload,quantity);
            case NexRebellionSupply.DEBIT -> NexRebellionSupply.validDebit(id,item,payload,quantity);
            case NexRebellionSupply.STANDING -> NexRebellionSupply.validStanding(id,item,payload,quantity);
            case ContactProduction.BLUEPRINTS,ContactProduction.STORAGE -> ContactProduction.valid(kind,id,item,payload,quantity);
            case CareerContactHulls.MARINE_PROOF -> CareerContactHulls.marineProof(id,item,payload,quantity);
            case CrisisActions.FAVOR -> CrisisActions.validFavor(id,item,payload,quantity);
            case CareerBaseRumors.CONTACT -> CareerBaseRumors.validContact(id,item,payload,quantity);
            case CoopPatherDefector.AWARD -> CoopPatherDefector.valid(id,item,payload,quantity);
            case NexPrismExchange.EFFECT -> NexPrismExchange.valid(id,item,payload,quantity);
            case NexStabilityPackages.REP -> NexStabilityPackages.validRep(id,item,payload,quantity);
            case CareerLegacyProcurement.REP -> CareerLegacyProcurement.validRep(id,item,payload,quantity);
            case CareerPlanetSurveys.REP -> CareerPlanetSurveys.validRep(id,item,payload,quantity);
            case DwellerSpecimenTransfers.EFFECT -> DwellerSpecimenTransfers.valid(id, item, payload, quantity);
            case CoopScavengerCharts.REVEAL -> CoopScavengerCharts.valid(id, item, payload, quantity);
            case LegacyLockerClaims.EFFECT -> LegacyLockerClaims.valid(id, item, payload, quantity);
            case NativeCommodityProduction.CONTACT -> NativeCommodityProduction.validContact(id, item, payload, quantity);
            case NexActorMerits.KIND -> NexActorMerits.valid(id,item,payload,quantity);
            case NexBattleMilestones.KIND -> NexBattleMilestones.valid(id,item,payload,quantity);
            case NexMercPatrolPackage.RETAINER, NexMercPatrolPackage.DUES -> NexMercPatrolPackage.valid(kind,id,item,payload,quantity);
            case NexFragmentsSupport.CHECK, NexFragmentsSupport.SUPPORT, NexFragmentsSupport.TRAIT ->
                    NexFragmentsSupport.valid(id, kind, item, payload, quantity);
            case NexShipReadiness.KIND -> NexShipReadiness.valid(id,item,payload,quantity);
            case HamatsuReturn.KIND -> HamatsuReturn.valid(id, item, payload, quantity);
            case HamatsuCallisto.KIND -> HamatsuCallisto.valid(id, item, payload, quantity);
            case HamatsuKanta.KIND -> HamatsuKanta.valid(id, item, payload, quantity);
            case "SHIP" -> quantity == 1 && !payload.isBlank();
            case "SPECIAL" -> quantity == 1 && !item.isBlank();
            case LeagueMembershipOrders.FORGE_DEBIT -> LeagueMembershipOrders.forgeDebit(id, item, payload, quantity);
            case NexCaptiveCores.ETHOS -> NexCaptiveCores.ethos(id,item,payload,quantity);
            case NexScientistJourney.ETHOS -> NexScientistJourney.validEthos(id,item,payload,quantity);
            case NexSalvationJourney.WITNESS -> quantity==1 && item.isEmpty() && payload.isEmpty()
                    && id.matches("[a-f0-9-]{36}\\.salvation\\.arroyo\\.witness");
            case NexCaptiveCores.CONTACT -> NexCaptiveCores.contactEffect(id,item,payload,quantity);
            case VolturnInterception.SEARCH -> VolturnInterception.validSearch(id,item,payload,quantity);
            case NativeStoryWaypoints.ETHOS -> quantity==1 && item.isEmpty() && payload.isEmpty() && id.matches("[a-f0-9-]{36}\\.brawl\\.antiAI");
            case AcademyArtifactNegotiation.BLUFF_COUNT -> AcademyArtifactNegotiation.validCount(id,item,payload,quantity);
            case "REMNANT_LIE" -> quantity==1 && item.isEmpty() && payload.isEmpty() && id.matches("[a-f0-9-]{36}\\.remnant\\.withhold");
            case "XP" -> quantity > 0 && item.isEmpty() && payload.isEmpty();
            case CoopZigguratRecovery.KIND -> quantity == 1 && !payload.isBlank()
                    && !CoopZigguratRecovery.proof(payload, item).isEmpty();
            case CoopZigguratBlackmail.KIND -> CoopZigguratBlackmail.valid(item, payload, quantity);
            case NativeZigguratPatrolChoice.KIND -> NativeZigguratPatrolChoice.valid(item, payload, quantity);
            case NativeZigguratPatrolChoice.RESIGNATION_REPUTATION ->
                    NativeZigguratPatrolChoice.validResignation(id, item, payload, quantity);
            case NativeZigguratPatrolChoice.PATROL_REPUTATION ->
                    NativeZigguratPatrolChoice.validStanding(id, item, payload, quantity);
            case NativeGileadBook.KIND -> NativeGileadBook.valid(item, payload, quantity);
            case NativeHesperusReply.KIND -> NativeHesperusReply.valid(item, payload, quantity);
            case NativeSensorTask.REPUTATION -> NativeSensorTask.validReputation(item, payload, quantity);
            case NativeProcurementHandoff.DEBIT -> NativeProcurementHandoff.validDebit(item, payload, quantity);
            case NexGuestMobileBounties.REP -> NexGuestMobileBounties.validReputation(item, payload, quantity);
            case NativeIndustryOutputs.SPECIAL -> NativeIndustryOutputs.validSpecial(item, payload, quantity);
            case CoopGuestMilitaryBountyStanding.KIND -> CoopGuestMilitaryBountyStanding.valid(id, item, payload, quantity);
            default -> false;
        };
    }

    private final Map<String,Object> save;
    private final Map<String,String> effects, results, receipts;
    private final NativePlanetkillerOwnership planetkiller;
    private static final String PENDING_INDEX="coop.career.effectsByOwner.v2";
    private static final String REVIEW_INDEX="coop.career.effectsForReview.v2";
    private final Map<String,LinkedHashSet<String>> waiting, review;
    private final Map<String,String> assetTickets,creditFacts;
    private final Map<String,LinkedHashSet<String>> cashInReserve=new HashMap<>();
    CareerTransfers(Map<String,Object> save,String scope){
        this.save=save;
        effects=CareerBoard.table(save,"effects");results=CareerBoard.table(save,"effectResults");
        receipts=CareerBoard.table(save,"receipts."+CareerBoard.hash(scope));
        planetkiller = new NativePlanetkillerOwnership(save, scope);
        if (!save.containsKey("coop.career.effectsCompacted.v2")) {
            effects.replaceAll((id,raw)->compactOrderEffect(id,raw,results.get(id)));
            save.put("coop.career.effectsCompacted.v2",1);
        }
        waiting=index(save,PENDING_INDEX,false);
        review=index(save,REVIEW_INDEX,true);
        assetTickets=CareerBoard.table(save,"assetAuthorizations");
        creditFacts=CareerBoard.table(save,"assetCreditReceipts");
        creditFacts.forEach((id,raw)->{
            var row=CoopJson.parseObject(raw);
            if (!"0".equals(row.get("remaining")) && new java.math.BigDecimal((String)row.get("remaining")).signum()>0)
                cashInReserve.computeIfAbsent((String)row.get("player"),ignored->new LinkedHashSet<>()).add(id);
        });
    }

    @SuppressWarnings("unchecked")
    private static Map<String,LinkedHashSet<String>> index(Map<String,Object> save,String name,boolean disputed) {
        if (save.get(name) instanceof Map<?,?> existing) return (Map<String,LinkedHashSet<String>>)existing;
        var indexed=new LinkedHashMap<String,LinkedHashSet<String>>();
        var results=CareerBoard.table(save,"effectResults");
        CareerBoard.table(save,"effects").forEach((id,raw)->{
            String status=results.get(id);
            if (!raw.startsWith(SETTLED) && (disputed?isDisputed(status):status==null)) {
                String owner=(String)CoopJson.parseObject(raw).get("player");
                indexed.computeIfAbsent(owner,ignored->new LinkedHashSet<>()).add(id);
            }
        });
        save.put(name,indexed);
        return indexed;
    }

    private static boolean isDisputed(String status) {return "REFUSED".equals(status) || "REVIEW".equals(status);}

    void queue(Effect effect) { queue(save,effect); }

    static void queue(Map<String,Object> save,Effect effect) {
        var entries=CareerBoard.table(save,"effects");
        String raw=CoopNexCommandLedger.json(effect.wire());
        String existing=entries.putIfAbsent(effect.id(),raw);
        if (existing!=null && !matchesEffect(existing,raw)) throw new IllegalStateException("asset effect changed");
        // A save can land after putIfAbsent but before the owner index has been updated.
        // Rebuild only the identical unsettled row. Never re-open a tombstone or a refusal.
        if ((existing==null || !existing.startsWith(SETTLED))
                && !CareerBoard.table(save,"effectResults").containsKey(effect.id()))
            index(save,PENDING_INDEX,false).computeIfAbsent(effect.player(),ignored->new LinkedHashSet<>()).add(effect.id());
    }

    static boolean acceptsAll(Map<String,Object> save,List<Effect> batch) {
        var ledger=CareerBoard.table(save,"effects");
        var results=CareerBoard.table(save,"effectResults");
        var unique=new java.util.HashSet<String>();
        for (Effect effect:batch) {
            if (!unique.add(effect.id())) return false;
            var raw=ledger.get(effect.id());
            if (raw!=null && !matchesEffect(raw,CoopNexCommandLedger.json(effect.wire()))) return false;
            if (results.containsKey(effect.id()) && (raw==null || !"APPLIED".equals(results.get(effect.id())))) return false;
        }
        return true;
    }

    boolean canQueue(Effect effect) {
        String existing=effects.get(effect.id());
        return existing==null || matchesEffect(existing, CoopNexCommandLedger.json(effect.wire()));
    }

    boolean belongsTo(Effect effect) {
        String existing = effects.get(effect.id());
        return existing != null && matchesEffect(existing, CoopNexCommandLedger.json(effect.wire()));
    }

    private static boolean matchesEffect(String existing, String raw) {
        return existing.startsWith(SETTLED) ? existing.equals(SETTLED + CareerBoard.hash(raw)) : existing.equals(raw);
    }

    private static String compactOrderEffect(String id, String raw, String status) {
        if (raw.startsWith(SETTLED) || !"APPLIED".equals(status) && !"REFUSED".equals(status)) return raw;
        if (id.startsWith("nex-fire.") || id.startsWith("nex-ground.") || id.startsWith("agent.")
                || id.startsWith(NexGuestInvasions.PREFIX)) return SETTLED + CareerBoard.hash(raw);
        return raw;
    }
    List<Effect> pending(String player) {
        var ids=waiting.get(player);
        if (ids==null || ids.isEmpty()) return List.of();
        var batch=new ArrayList<Effect>(8);
        var used=new ArrayList<String>(8);
        var iterator=ids.iterator();
        while (iterator.hasNext() && batch.size()<8) {
            String id=iterator.next(),raw=effects.get(id);
            iterator.remove();
            if (raw==null || raw.startsWith(SETTLED) || results.containsKey(id)) continue;
            batch.add(Effect.parse(CoopJson.parseObject(raw)));
            used.add(id);
        }
        ids.addAll(used);
        return batch;
    }

    List<String> disputed(String player) {
        var ids=review.get(player);
        return ids==null?List.of():List.copyOf(ids);
    }

    private void reopen(Effect effect) {
        results.remove(effect.id());
        var holds=review.get(effect.player());
        if (holds!=null) holds.remove(effect.id());
        waiting.computeIfAbsent(effect.player(),ignored->new LinkedHashSet<>()).add(effect.id());
    }

    boolean orderDebit(String id) {
        String raw=effects.get(id);
        return raw!=null && !raw.startsWith(SETTLED) && CareerOrderPayments.orderDebit(Effect.parse(CoopJson.parseObject(raw)));
    }
    boolean managedResult(String id) {
        String raw=effects.get(id);
        return raw!=null && !raw.startsWith(SETTLED) && CareerAssetCheckpoint.managed(Effect.parse(CoopJson.parseObject(raw)));
    }

    Map<String,Object> transport(Effect effect) {
        var fields=new LinkedHashMap<>(effect.wire());
        if (CareerAssetCheckpoint.managed(effect))
            fields.put("assetAuthority",assetTickets.computeIfAbsent(effect.id(),ignored->UUID.randomUUID().toString()));
        return fields;
    }

    String applyHosted(String player,Effect effect,String ticket,CampaignFleetAPI fleet) {
        if (!CareerAssetCheckpoint.managed(effect)) return apply(player,effect,fleet);
        if (!player.equals(effect.player()) || !CareerAssetCheckpoint.sameAuthority(save,effect,ticket)) return "REVIEW";
        String result=apply(player,effect,fleet);
        if ("APPLIED".equals(result) || "REFUSED".equals(result) && CareerOrderPayments.orderDebit(effect))
            CareerAssetCheckpoint.bindAuthority(save,effect,ticket);
        return result;
    }

    /** Settle only from a complete fleet image already recorded by the room. */
    int acceptCheckpoint(String player,Map<String,Object> book) {
        var candidates=new LinkedHashSet<String>(waiting.getOrDefault(player,new LinkedHashSet<>()));
        candidates.addAll(review.getOrDefault(player,new LinkedHashSet<>()));
        int confirmed=0;
        for (String id:candidates) {
            var raw=effects.get(id);
            if (raw==null || raw.startsWith(SETTLED)) continue;
            var effect=Effect.parse(CoopJson.parseObject(raw));
            if (CareerAssetCheckpoint.refusedOrder(book,player,effect) && !"REFUSED".equals(results.get(id))
                    && CareerAssetCheckpoint.matchesAuthority(book,effect,assetTickets.get(id))) {
                if (isDisputed(results.get(id))) reopen(effect);
                coop.presence.Flight.log("CAREER","ASSET_PROOF","VERIFY","OK","REFUSAL_MATCH",id,"",player,"","outcome","REFUSED");
                acknowledge(player,id,"REFUSED");
                confirmed++;continue;
            }
            if (!CareerAssetCheckpoint.managed(effect) || !CareerAssetCheckpoint.proves(book,player,effect)
                    || !CareerAssetCheckpoint.matchesAuthority(book,effect,assetTickets.get(id))) continue;
            if (CareerOrderPayments.orderDebit(effect) && "REFUSED".equals(results.get(id))) {
                CareerBoard.table(save,"orderPaymentConflicts").putIfAbsent(id,CoopNexCommandLedger.json(Map.of(
                        "owner",player,"debit",CareerAssetCheckpoint.effectHash(effect),"checkpoint",book.get("checkpoint"))));
                continue;
            }
            if (isDisputed(results.get(id))) reopen(effect);
            coop.presence.Flight.log("CAREER","ASSET_PROOF","VERIFY","OK","AUTHORITY_MATCH",id,"",player,"","outcome","APPLIED");
            updateCreditFact(player,id,CareerAssetCheckpoint.walletProof(book,id));
            acknowledge(player,id,"APPLIED");
            confirmed++;
        }
        var cash=cashInReserve.get(player);
        if (cash!=null) for (String id:List.copyOf(cash)) {
            String raw=effects.get(id);
            if (raw==null || raw.startsWith(SETTLED) || !"APPLIED".equals(results.get(id))) continue;
            var effect=Effect.parse(CoopJson.parseObject(raw));
            if (CareerAssetCheckpoint.proves(book,player,effect)
                    && CareerAssetCheckpoint.matchesAuthority(book,effect,assetTickets.get(id)))
                updateCreditFact(player,id,CareerAssetCheckpoint.walletProof(book,id));
        }
        return confirmed;
    }

    private void updateCreditFact(String player,String id,Map<String,Object> terms) {
        if (terms.isEmpty()) return;
        String prior=creditFacts.get(id);
        if (prior!=null) {
            var old=CoopJson.parseObject(prior);
            if (!player.equals(old.get("player")) || !Objects.equals(old.get("earned"),terms.get("earned"))
                    || new java.math.BigDecimal((String)terms.get("remaining"))
                    .compareTo(new java.math.BigDecimal((String)old.get("remaining")))>0) return;
        }
        var fact=new LinkedHashMap<>(terms);
        fact.put("player",player);
        creditFacts.put(id,CoopNexCommandLedger.json(fact));
        var ids=cashInReserve.computeIfAbsent(player,ignored->new LinkedHashSet<>());
        if (new java.math.BigDecimal((String)terms.get("remaining")).signum()==0) ids.remove(id);
        else ids.add(id);
    }

    Map<String,Object> creditFact(Effect effect) {
        String raw=creditFacts.get(effect.id());
        if (raw!=null) return CoopJson.parseObject(raw);
        raw=localReceipt(effect);
        return raw==null?Map.of():CareerAssetCheckpoint.walletTerms(CoopJson.parseObject(raw));
    }

    boolean isQueued(String id) {
        return effects.containsKey(id);
    }

    String queuedPlayer(String id) {
        String raw = effects.get(id);
        return raw == null || raw.startsWith(SETTLED) ? null : (String) CoopJson.parseObject(raw).get("player");
    }

    String status(String id){
        if (save.get("coop.career.orderPaymentConflicts.v1") instanceof Map<?,?> conflicts && conflicts.containsKey(id))
            return "REVIEW";
        return results.getOrDefault(id,"PENDING");
    }
    boolean hasLocalReceipt(String id) { return receipts.containsKey(id); }

    boolean localApplied(Effect effect) {
        var saved = localReceipt(effect);
        if (saved == null) return false;
        var row = CoopJson.parseObject(saved);
        return "APPLIED".equals(row.get("state")) && CareerBoard.hash(CoopNexCommandLedger.json(effect.wire())).equals(row.get("hash"));
    }

    /** Re-send the exact already authorized effect so its owner can read the original receipt. */
    boolean recheck(Effect effect) {
        String raw = CoopNexCommandLedger.json(effect.wire());
        String existing = effects.get(effect.id());
        if (existing == null || !matchesEffect(existing, raw) || !Set.of("REVIEW", "REFUSED").contains(status(effect.id())))
            return false;
        effects.put(effect.id(),raw);
        reopen(effect);
        return true;
    }

    void retryZiggurat(Effect effect) {
        if (CoopZigguratRecovery.KIND.equals(effect.kind()) && Set.of("REVIEW","REFUSED").contains(status(effect.id()))
                && CoopNexCommandLedger.json(effect.wire()).equals(effects.get(effect.id())))
            reopen(effect);
    }
    void retryCustody(Effect effect) {
        if (NexPersonalFleetCustody.EFFECT.equals(effect.kind()) && Set.of("REVIEW","REFUSED").contains(status(effect.id()))
                && CoopNexCommandLedger.json(effect.wire()).equals(effects.get(effect.id()))) reopen(effect);
    }

    void acknowledge(String player,String id,String status){
        var raw=effects.get(id);
        if(raw==null || status==null || results.containsKey(id)){
            coop.presence.Flight.log("CAREER","ASSET_ACK","CHECK","SKIP",raw==null?"NO_ORDER":status==null?"NO_STATUS":"ALREADY_RECORDED",id,"",player,"","dedup",raw!=null&&status!=null);
            return;
        }
        var effect=Effect.parse(CoopJson.parseObject(raw));
        if(!effect.player.equals(player) || !Set.of("APPLIED","REFUSED","REVIEW").contains(status)
                && !(NexFragmentsSupport.TECH_FAILED.equals(status) && NexFragmentsSupport.techFailureReceipt(effect,status))){
            coop.presence.Flight.log("CAREER","ASSET_ACK","CHECK","HOLD","OWNER_OR_RESULT",id,"",player,"");return;
        }
        results.put(id,status);
        var pending=waiting.get(player);
        if (pending!=null) pending.remove(id);
        var held=review.get(player);
        if (held!=null) held.remove(id);
        if (isDisputed(status)) review.computeIfAbsent(player,ignored->new LinkedHashSet<>()).add(id);
        effects.put(id,compactOrderEffect(id,raw,status));
        coop.presence.Flight.log("CAREER","ASSET_ACK","WRITE","OK","ACK_RECORDED",id,"",player,"","outcome",coop.presence.Flight.outcome(status),"sideEffect","RESULT_TABLE","rebuildable","UNKNOWN");
    }
    String apply(String player,Effect effect,CampaignFleetAPI fleet){
        return apply(player,effect,fleet,receipts);
    }

    String localReceipt(Effect effect) {
        String checkpoint=CareerAssetCheckpoint.receipt(save,effect);
        return checkpoint==null?receipts.get(effect.id()):checkpoint;
    }

    String apply(String player,Effect effect,CampaignFleetAPI fleet,Map<String,String> receipts){
        if(!player.equals(effect.player))return "REFUSED";
        if (coop.save.CoopDebrisFence.busy(save,player)) return "PENDING";
        if (CareerAssetCheckpoint.managed(effect)) {
            String old=receipts.get(effect.id());
            return CareerAssetCheckpoint.apply(save,effect,old,fleet,planetkiller);
        }
        if(ContactProduction.BLUEPRINTS.equals(effect.kind) || ContactProduction.STORAGE.equals(effect.kind))return ContactProduction.apply(effect);
        if(CareerContactHulls.MARINE_PROOF.equals(effect.kind)){
            if(fleet==null || fleet.getCargo()==null)return "PENDING";
            return fleet.getCargo().getMarines()>=effect.quantity?"APPLIED":"REFUSED";
        }
        if (NexDirectConquest.PROOF.equals(effect.kind)) return NexDirectConquest.localProof(effect,fleet);
        String hash=CareerBoard.hash(CoopNexCommandLedger.json(effect.wire()));
        if (NativeIndependentStory.ODDITY_PROMISE.equals(effect.kind()))
            return NativeIndependentStory.applyPromise(effect, hash, fleet, receipts);
        if (AcademyGateJourney.CREDENTIALS.equals(effect.kind()))
            return AcademyGateJourney.credentials(effect, hash, fleet, receipts);
        if (AcademyDaudAudience.KIND.equals(effect.kind())) return AcademyDaudAudience.apply(effect, hash, fleet, receipts);
        if (AcademyGateSurvey.KIND.equals(effect.kind())) return AcademyGateSurvey.apply(this, effect, hash, fleet, receipts);
        if (AcademyGateParleys.COMMISSION.equals(effect.kind())) return AcademyGateParleys.confirmCommission(effect, hash, fleet, receipts);
        if (AcademyKantaJourney.ACTOR_FACT.equals(effect.kind())) return AcademyKantaJourney.applyFact(effect, hash, fleet, receipts);
        if (NexPersonalFleetCustody.EFFECT.equals(effect.kind()))
            return NexPersonalFleetCustody.apply(effect, hash, fleet, receipts);
        if (SharedGalatiaTutorial.FITTING.equals(effect.kind()))
            return SharedGalatiaTutorial.applyFitting(effect, hash, fleet, receipts);
        if (SharedGalatiaTutorial.CORE_STANDING.equals(effect.kind()) || SharedGalatiaTutorial.DEBRIEF_STANDING.equals(effect.kind()))
            return SharedGalatiaTutorial.applyCommanderStanding(effect, hash);
        if (NexFragmentsSupport.CHECK.equals(effect.kind) || NexFragmentsSupport.SUPPORT.equals(effect.kind))
            return NexFragmentsSupport.apply(effect, hash, fleet, receipts);
        if (effect.kind.equals(CoopRegionalBounties.STANDING)) return CoopRegionalBounties.standing(effect, hash, fleet, receipts);
        if (effect.kind.equals(NativeIndependentStory.IDOLS_AWARD)) return NativeIndependentStory.awardIdols(this,effect,hash,fleet,receipts);
        if (effect.kind.equals(FalseIdolsChoices.DEPOSIT) || effect.kind.equals(FalseIdolsChoices.TRAIT))
            return FalseIdolsChoices.apply(this, effect, fleet);
        if (effect.kind.equals(FalseIdolsStation.FEE)) return FalseIdolsStation.applyFee(this, effect, fleet);
        if (effect.kind.equals(CrisisPatherTithe.KIND)) return CrisisPatherTithe.apply(this, effect, fleet);
        if (effect.kind.equals(CrisisPirateProtection.FEE) || effect.kind.equals(CrisisPirateProtection.STANDING))
            return CrisisPirateProtection.apply(effect,hash,receipts);
        if (effect.kind.equals(UsurpersIntervention.IMOINU)) return UsurpersIntervention.assent(effect,hash,fleet,receipts);
        var research = AcademyResearchEffects.rule(effect.kind);
        if (research != null) return research.applicator().apply(effect, hash, fleet, receipts);
        if (effect.kind.equals(NexShipReadiness.KIND)) return NexShipReadiness.apply(effect,hash,fleet,receipts);
        if (effect.kind.equals(VolturnInterception.SEARCH)) return VolturnInterception.search(effect,hash,fleet,receipts);
        if (effect.kind.equals(HamatsuReturn.KIND)) return HamatsuReturn.apply(effect, hash, fleet, receipts);
        if (effect.kind.equals(HamatsuCallisto.KIND)) return HamatsuCallisto.applyContact(effect, hash, fleet, receipts);
        if (effect.kind.equals(HamatsuKanta.KIND)) return HamatsuKanta.apply(this, effect, hash, fleet, receipts);
        if (effect.kind.equals(CoopZigguratRecovery.KIND)) return CoopZigguratRecovery.apply(effect, hash, fleet, receipts);
        if (effect.kind.equals(NexGuestMobileBounties.REP)) return NexGuestMobileBounties.applyReputation(effect, hash, fleet, receipts);
        if (effect.kind.equals(CrisisActions.FAVOR)) return CrisisActions.applyFavor(effect,hash);
        if(effect.kind.equals(CareerBaseRumors.CONTACT))return CareerBaseRumors.contact(effect,hash,receipts);
        if (effect.kind.equals(CoopPatherDefector.AWARD)) return CoopPatherDefector.apply(effect,hash,fleet,receipts);
        if (effect.kind.equals(CoopScavengerCharts.REVEAL)) return CoopScavengerCharts.reveal(effect, fleet);
        if (effect.kind.equals(LegacyLockerClaims.EFFECT)) return LegacyLockerClaims.apply(effect,hash,fleet,receipts);
        if (effect.kind.equals(NativeCommodityProduction.CONTACT)) return NativeCommodityProduction.awardContact(effect);
        if (effect.kind.equals(PersonalStoryStanding.KIND)) return PersonalStoryStanding.apply(effect,hash);
        if (effect.kind.equals(AgentStandingReceipt.KIND)) return AgentStandingReceipt.apply(effect,hash);
        if (effect.kind.equals(NexPersonalDispatches.STANDING)) return NexPersonalDispatches.applyStanding(effect,hash);
        if (effect.kind.equals(NexColonyExpeditionOrders.FAVOR)) return NexColonyExpeditionOrders.applyFavor(effect,hash);
        if (effect.kind.equals(NexRebellionSupply.STANDING)) return NexRebellionSupply.applyStanding(effect,hash);
        if (effect.kind.equals(NexPrismExchange.EFFECT)) return NexPrismExchange.apply(effect,hash,fleet);
        if (effect.kind.equals(NexStabilityPackages.REP)) return NexStabilityPackages.award(effect,hash);
        if (effect.kind.equals(CoopGuestMilitaryBountyStanding.KIND)) return CoopGuestMilitaryBountyStanding.apply(effect, hash, fleet);
        if (effect.kind.equals(NexCaptiveCores.CONTACT)) return NexCaptiveCores.applyContact(effect,fleet);
        if (effect.kind.equals(CoopZigguratBlackmail.KIND)) return CoopZigguratBlackmail.spend(effect, hash, fleet, receipts);
        if (effect.kind.equals(NativeZigguratPatrolChoice.KIND)) return NativeZigguratPatrolChoice.apply(effect, hash, fleet, receipts);
        if (effect.kind.equals(NativeZigguratPatrolChoice.RESIGNATION_REPUTATION))
            return NativeZigguratPatrolChoice.applyResignation(effect, hash, fleet);
        if (effect.kind.equals(NativeZigguratPatrolChoice.PATROL_REPUTATION))
            return NativeZigguratPatrolChoice.applyStanding(effect, hash, fleet);
        if(effect.kind.equals(CareerLegacyProcurement.REP))return CareerLegacyProcurement.applyRep(effect,hash);
        if(effect.kind.equals(CareerPlanetSurveys.REP))return CareerPlanetSurveys.applyRep(effect,hash);
        if (effect.kind.equals(NexActorMerits.KIND)) return NexActorMerits.apply(effect);
        if (effect.kind.equals(NexBattleMilestones.KIND)) return NexBattleMilestones.apply(effect,fleet);
        if (effect.kind.equals(NexMercPatrolPackage.RETAINER) || effect.kind.equals(NexMercPatrolPackage.DUES))
            return NexMercPatrolPackage.apply(this,effect,hash,fleet,receipts);
        if (effect.kind.equals(MarketRaidObjective.GRANT) || effect.kind.equals(MarketRaidObjective.WITHDRAW)) return MarketRaidObjective.apply(effect,fleet);
        if (effect.kind.equals(FalseIdolsVisits.MET)) return FalseIdolsVisits.met(fleet);
        if (effect.kind.equals(UsurpersHyderMeeting.MET)) return UsurpersHyderMeeting.met(fleet);
        if (effect.kind.equals(UsurpersFieldReport.EXECUTOR_CLAIM)) return UsurpersFieldReport.rememberExecutor(effect, fleet);
        if (effect.kind.equals(FalseIdolsLead.FLAG)) return FalseIdolsLead.applyFlag(effect,fleet);
        if (effect.kind.equals(NexSalvationJourney.WITNESS)) return NexSalvationJourney.applyWitness(fleet);
        if (effect.kind.equals(FalseIdolsVisits.COURSE)) return FalseIdolsVisits.course(effect,hash,fleet,receipts);
        if (effect.kind.equals(StrayFlockReport.KIND)) return StrayFlockReport.pay(this,effect,hash,fleet,receipts);
        if (effect.kind.equals(StrayFlockTransport.CREW)) return StrayFlockTransport.applyCrew(this,effect,fleet);
        if (effect.kind.equals(NativeKnightField.CONTACT)) return NativeKnightField.applyContact(effect,hash,fleet,receipts);
        if (effect.kind.equals(NexDefenseReinforcement.KIND)) return NexDefenseReinforcement.apply(this,effect,fleet);
        if (effect.kind.equals(NexAdminDonation.KIND)) return NexAdminDonation.apply(effect);
        if (effect.kind.equals(NexPersonalOutposts.MATERIAL)) return NexPersonalOutposts.payMaterial(this,effect,fleet);
        if (effect.kind.equals(NexPersonalOutposts.CREW_PROOF)) return NexPersonalOutposts.proveCrew(effect,hash,fleet,receipts);
        if (effect.kind.equals(NexPersonalOutposts.UPKEEP)) return NexPersonalOutposts.upkeep(effect,hash,receipts);
        if (effect.kind.equals(NexPersonalOutposts.DISPOSAL)) return NexPersonalOutposts.dispose(effect,hash,fleet,receipts);
        if (effect.kind.equals(NexDecivRevival.STANDING)) return NexDecivRevival.standing(effect,hash);
        if (effect.kind.equals(NexPersonalDebt.KIND)) return NexPersonalDebt.apply(this,effect,fleet,hash,receipts);
        if (effect.kind.equals("XP")) return NativeGrantJournal.experience(receipts,effect,hash,fleet);
        if ("COMMODITY".equals(effect.kind) && effect.quantity>0 && !effect.id.endsWith(".rebellion.refund"))
            return NativeGrantJournal.supplies(receipts,effect,hash,fleet);
        if (effect.kind.equals(NativeSensorTask.REPUTATION)) return NativeSensorTask.applyReputation(effect, hash, fleet, receipts);
        if (effect.kind.equals(NativeHesperusReply.KIND)) return NativeHesperusReply.apply(effect, hash, fleet, receipts);
        if (effect.kind.equals(NativeGileadBook.KIND)) return NativeGileadBook.apply(effect, hash, fleet, receipts);
        if (effect.kind.equals(NativeProcurementHandoff.DEBIT)) return NativeProcurementHandoff.applyDebit(effect, hash, fleet, receipts);
        String previous=receipts.get(effect.id);
        if(previous!=null){
            var row=CoopJson.parseObject(previous);
            if(!hash.equals(row.get("hash")))return "REVIEW";
            String state=(String)row.get("state");
            if(!state.equals("APPLYING"))return state;
            if(fleet!=null && fleet.getCargo()!=null && Float.compare(balance(fleet,effect),Float.parseFloat((String)row.get("after")))==0){
                receipts.put(effect.id,CoopNexCommandLedger.json(Map.of("hash",hash,"state","APPLIED")));return "APPLIED";
            }
            return "REVIEW";
        }
        if(fleet==null||fleet.getCargo()==null||fleet.getFleetData()==null)return "WAIT";
        if (NativeSmugglingShipment.DEBIT.equals(effect.kind)
                && !NativeSmugglingShipment.localDebit(effect,fleet)) return "REFUSED";
        if (NexStationInterception.DEBIT.equals(effect.kind)
                && !NexStationInterception.localDebit(effect,fleet)) return "REFUSED";
        if (NexRebellionSupply.DEBIT.equals(effect.kind) && !NexRebellionSupply.debitAllowed(effect,fleet)) return "REFUSED";
        float before=balance(fleet,effect),after=before+effect.quantity;
        if (before == 1f && alreadyHasUniqueAsset(fleet, effect)) {
            receipts.put(effect.id, CoopNexCommandLedger.json(Map.of("hash", hash, "state", "APPLIED")));
            return "APPLIED";
        }
        if(!Float.isFinite(before)||!Float.isFinite(after)||(after<0&&!NativeKnightField.allowsNegativeBalance(effect))||after==before
                || isStockPlanetkiller(effect) && before != 0f
                ||effect.kind.equals("SHIP")&&before!=0)return "REFUSED";
        // The native wallet stores a float. Its whole-credit change must match the authorized amount.
        if ("OMEGA_CREDITS".equals(effect.kind) && after<=0f) return "REFUSED";
        if (("CREDITS".equals(effect.kind) || "OMEGA_CREDITS".equals(effect.kind)) && Math.round((double) after) - Math.round((double) before) != effect.quantity)
            return "REFUSED";
        if ((NativeSmugglingShipment.DEBIT.equals(effect.kind) || NexStationInterception.DEBIT.equals(effect.kind)
                || NexRebellionSupply.DEBIT.equals(effect.kind))
                && Math.round((double) after) - Math.round((double) before) != effect.quantity) return "REFUSED";
        receipts.put(effect.id,CoopNexCommandLedger.json(Map.of("hash",hash,"state","APPLYING","after",Float.toString(after))));
        var cargo=fleet.getCargo();
        switch(effect.kind){
            case "CREDITS", "OMEGA_CREDITS" -> cargo.getCredits().add(effect.quantity);
            case NativeStoryWaypoints.ETHOS -> com.fs.starfarer.api.Global.getSector().getCharacterData().getMemory().set("$ethosAntiAI",(int)after);
            case NativeIndependentStory.ODDITY_ETHOS -> com.fs.starfarer.api.Global.getSector().getCharacterData().getMemory().set(effect.item, (int) after);
            case NexCaptiveCores.ETHOS, NexScientistJourney.ETHOS ->
                    com.fs.starfarer.api.Global.getSector().getPlayerMemoryWithoutUpdate().set(effect.item, (int)after);
            case AcademyArtifactNegotiation.BLUFF_COUNT -> com.fs.starfarer.api.Global.getSector().getCharacterData().getMemory().set("$kantaBluffs",(int)after);
            case "REMNANT_LIE" -> com.fs.starfarer.api.Global.getSector().getCharacterData().getMemory().set("$ethosLiar", (int)after);
            case NativePassengerContracts.PILGRIMS -> com.fs.starfarer.api.Global.getSector().getPlayerMemoryWithoutUpdate().set("$hasTransportedPilgrims", (int)after);
            case StrayFlockTransport.ETHOS, NativeKnightField.TRAIT, KnightPatherPatrol.TRAIT, FalseIdolsChoices.ETHOS, UsurpersCadenMeeting.ETHOS,
                    NexFragmentsSupport.TRAIT, UsurpersHyderMeeting.TRAIT, UsurpersFieldReport.EXECUTOR_ETHOS ->
                    com.fs.starfarer.api.Global.getSector().getPlayerMemoryWithoutUpdate().set(effect.item,(int)after);
            case "STORY" -> {
                var stats=com.fs.starfarer.api.Global.getSector().getPlayerStats();
                if(effect.quantity<0)stats.spendStoryPoints(-effect.quantity,false,null,false,0f,
                        effect.payload.isEmpty() ? "联机殖民地远征" : effect.payload);
                else stats.addStoryPoints(effect.quantity);
            }
            case "COMMODITY", NativeSmugglingShipment.DEBIT, NexStationInterception.DEBIT,
                    NexRebellionSupply.DEBIT -> {
                if(effect.quantity<0)cargo.removeCommodity(effect.item,-effect.quantity);else cargo.addCommodity(effect.item,effect.quantity);
            }
            case "WEAPON" -> {if(effect.quantity<0)cargo.removeWeapons(effect.item,-effect.quantity);else cargo.addWeapons(effect.item,effect.quantity);}
            case "FIGHTER" -> {if(effect.quantity<0)cargo.removeFighters(effect.item,-effect.quantity);else cargo.addFighters(effect.item,effect.quantity);}
            case "SPECIAL" -> cargo.addSpecial(special(effect), effect.quantity);
            case LeagueMembershipOrders.FORGE_DEBIT -> cargo.removeItems(CargoAPI.CargoItemType.SPECIAL, special(effect), 1);
            case NativeIndustryOutputs.SPECIAL -> cargo.addSpecial(NativeIndustryOutputs.special(effect), effect.quantity);
            case "SHIP" -> coop.rewards.CoopSharedRewardService.deliverCareerShip(fleet,effect.item,effect.payload);
            default -> throw new IllegalArgumentException("asset kind");
        }
        String result=Float.compare(balance(fleet,effect),after)==0?"APPLIED":"REVIEW";
        if ("APPLIED".equals(result) && (NexRebellionSupply.DEBIT.equals(effect.kind)
                || "COMMODITY".equals(effect.kind) && effect.id.endsWith(".rebellion.refund")))
            NexRebellionSupply.updateMarineRecord(effect,fleet);
        if ("APPLIED".equals(result)) receipts.put(effect.id,CoopNexCommandLedger.json(Map.of("hash",hash,"state",result)));
        return result;
    }

    boolean turnInRecoveredPlanetkiller(String player, CampaignFleetAPI fleet, int payment,
                                         java.util.function.BooleanSupplier nativeTurnIn,
                                         java.util.function.BooleanSupplier nativeCompletion) {
        return planetkiller.turnIn(player, fleet, payment, nativeTurnIn, nativeCompletion);
    }

    boolean turnInSelectedPlanetkiller(String player, CampaignFleetAPI fleet,int payment,NativePlanetkillerUse.Offer offer,
                                      java.util.function.BooleanSupplier invoke,java.util.function.BooleanSupplier verify) {
        return planetkiller.turnInSelected(player,fleet,payment,offer,invoke,verify);
    }

    boolean deliveredRecoveredPlanetkiller(String player, String id) {
        var raw = effects.get(id);
        if (raw == null || raw.startsWith(SETTLED) || !"APPLIED".equals(status(id))) return false;
        var effect = Effect.parse(CoopJson.parseObject(raw));
        return player.equals(effect.player()) && NativePlanetkillerOwnership.recoveredAward(effect);
    }

    Map<String,Object> readPlanetkillerProof(String player,String proof) {
        if (proof.isEmpty() || proof.length()>coop.save.CoopGuestSnapshot.MAX_ARTIFACT_PROOF_CHARS) return Map.of();
        try {
            var payload=CoopJson.parseObject(proof);
            var seal=CoopNexCommandLedger.map(payload.get("planetkiller"));
            if (!(seal.get("award") instanceof String award) || !deliveredRecoveredPlanetkiller(player,award)
                    || !NativePlanetkillerOwnership.validEvidence(seal,player,award)
                    || !(payload.get("receipt") instanceof String receipt)) return Map.of();
            var effect=Effect.parse(CoopJson.parseObject(effects.get(award)));
            var entry=CoopJson.parseObject(receipt);
            if (!"APPLIED".equals(entry.get("state")) || !CareerAssetCheckpoint.effectHash(effect).equals(entry.get("hash"))
                    || !effect.equals(Effect.parse(CoopNexCommandLedger.map(entry.get("effect"))))
                    || assetTickets.containsKey(award) && !assetTickets.get(award).equals(entry.get("authority"))) return Map.of();
            return seal;
        } catch (RuntimeException invalid) {return Map.of();}
    }

    String readyRecoveredPlanetkiller(String player, CampaignFleetAPI fleet) { return planetkiller.readyAward(player, fleet); }

    NativePatherPlanetkiller.Handoff preparePather(String player, CampaignFleetAPI fleet, SectorAPI sector,
            SectorEntityToken target, PersonAPI contact) {
        String award = planetkiller.readyAward(player, fleet);
        return award == null ? null : NativePatherPlanetkiller.contact(sector, award, target, contact);
    }

    boolean turnInPather(String player, CampaignFleetAPI fleet, NativePatherPlanetkiller.Handoff handoff,
            java.util.function.BooleanSupplier nativeTurnIn, java.util.function.BooleanSupplier nativeCompletion) {
        return planetkiller.turnIn(player, fleet, 0, handoff, nativeTurnIn, nativeCompletion);
    }

    NativePatherPlanetkiller.Handoff pendingPather(String player) { return planetkiller.pendingPather(player); }

    void finishPather(String player, NativePatherPlanetkiller.Handoff handoff) { planetkiller.finishPather(player, handoff); }

    private static boolean alreadyHasUniqueAsset(CampaignFleetAPI fleet, Effect effect) {
        if (effect.kind.equals("SPECIAL")) return Items.JANUS.equals(effect.item) && effect.payload.isEmpty() || isStockPlanetkiller(effect);
        if (!effect.kind.equals("SHIP")) return false;
        var ship = CoopJson.parseObject(effect.payload);
        if (!"SHIP".equals(ship.get("kind")) || !effect.item.equals(ship.get("memberId"))) return false;
        return fleet.getFleetData().getMembersListCopy().stream().anyMatch(member ->
                effect.item.equals(member.getId()) && member.getHullSpec() != null
                        && member.getHullSpec().getHullId().equals(ship.get("hull")));
    }

    private static SpecialItemData special(Effect effect) {
        return new SpecialItemData(effect.item, effect.payload.isEmpty() ? null : effect.payload);
    }

    private static boolean isStockPlanetkiller(Effect effect) {
        return "SPECIAL".equals(effect.kind) && Items.PLANETKILLER.equals(effect.item) && effect.payload.isEmpty();
    }

    private static float balance(CampaignFleetAPI fleet,Effect e){
        CargoAPI cargo=fleet.getCargo();
        return switch(e.kind){
            case "CREDITS", "OMEGA_CREDITS" -> cargo.getCredits().get();
            case "STORY" -> com.fs.starfarer.api.Global.getSector().getPlayerStats().getStoryPoints();
            case NativeStoryWaypoints.ETHOS -> com.fs.starfarer.api.Global.getSector().getCharacterData().getMemory().getInt("$ethosAntiAI");
            case NativeIndependentStory.ODDITY_ETHOS -> com.fs.starfarer.api.Global.getSector().getCharacterData().getMemory().getInt(e.item);
            case NexCaptiveCores.ETHOS, NexScientistJourney.ETHOS ->
                    com.fs.starfarer.api.Global.getSector().getPlayerMemoryWithoutUpdate().getInt(e.item);
            case AcademyArtifactNegotiation.BLUFF_COUNT -> com.fs.starfarer.api.Global.getSector().getCharacterData().getMemory().getInt("$kantaBluffs");
            case "REMNANT_LIE" -> com.fs.starfarer.api.Global.getSector().getCharacterData().getMemory().getInt("$ethosLiar");
            case NativePassengerContracts.PILGRIMS -> com.fs.starfarer.api.Global.getSector().getPlayerMemoryWithoutUpdate().getInt("$hasTransportedPilgrims");
            case StrayFlockTransport.ETHOS, NativeKnightField.TRAIT, KnightPatherPatrol.TRAIT, FalseIdolsChoices.ETHOS, UsurpersCadenMeeting.ETHOS,
                    NexFragmentsSupport.TRAIT, UsurpersHyderMeeting.TRAIT, UsurpersFieldReport.EXECUTOR_ETHOS ->
                    com.fs.starfarer.api.Global.getSector().getPlayerMemoryWithoutUpdate().getInt(e.item);
            case "COMMODITY", NativeProcurementHandoff.DEBIT, NativeSmugglingShipment.DEBIT, NexStationInterception.DEBIT,
                    NexRebellionSupply.DEBIT ->
                    cargo.getCommodityQuantity(e.item);
            case "WEAPON" -> cargo.getNumWeapons(e.item);
            case "FIGHTER" -> cargo.getNumFighters(e.item);
            case "SPECIAL", LeagueMembershipOrders.FORGE_DEBIT ->
                    cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL, special(e));
            case NativeIndustryOutputs.SPECIAL -> cargo.getQuantity(CargoAPI.CargoItemType.SPECIAL, NativeIndustryOutputs.special(e));
            case "SHIP" -> (float)fleet.getFleetData().getMembersListCopy().stream()
                    .filter(m->e.item.equals(m.getId())).count();
            default -> throw new IllegalArgumentException("asset kind");
        };
    }
}
