package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.campaign.CargoAPI;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessageTransport;
import coop.net.CoopNetStartupConfig;
import coop.session.CoopSessionState;
import coop.util.CoopLog;
import coop.rewards.CoopRewardJson.ObjectValue;
import coop.rewards.CoopRewardJson.ArrayValue;
import java.util.*;
import java.util.function.BiConsumer;

/** Host-issued encounter permits and owner-scoped asset receipts. Never deposits into host cargo. */
final class CoopRewardCampaignLedger {
    static final String PERMITS="coop.rewardBattlePermits.v1";
    static final String ASSETS="coop.sharedRewardAssetStates.v1";
    static final String DELIVERIES="coop.sharedRewardDeliveryConfirmations.v1";
    private static final String GRANTS="coop.sharedRewardUnconfirmedGrants.v1";
    private static final String DIRTY="coop.sharedRewardDirtyAssets.v1", OUTBOX="coop.sharedRewardAssetOutbox.v1", COUNTERS="coop.sharedRewardAssetCounters.v1";
    private final CoopMessageTransport service;
    private final CoopSessionState session;
    private final BiConsumer<String,ObjectValue> send;
    private java.util.function.BiPredicate<String, String> soloStockHold = (permit, target) -> false;
    private java.util.function.LongSupplier now = System::currentTimeMillis;
    private long nextRetry;

    CoopRewardCampaignLedger(CoopMessageTransport service,CoopSessionState session,BiConsumer<String,ObjectValue> send){this.service=service;this.session=session;this.send=send;}
    private boolean host(){return service.role()==CoopConnectionRole.HOST;}
    @SuppressWarnings("unchecked") private Map<String,String> store(String key){var data=Global.getSector().getPersistentData();var old=data.get(key);if(old instanceof Map<?,?>)return (Map<String,String>)old;var created=new LinkedHashMap<String,String>();data.put(key,created);return created;}
    static Set<String> strings(ArrayValue rows){Set<String> result=new LinkedHashSet<>();for(int i=0;i<rows.length();i++)result.add(rows.getString(i));return result;}
    ObjectValue permit(String id){
        Object saved=Global.getSector().getPersistentData().get(PERMITS);
        return saved instanceof Map<?,?> permits&&permits.get(id) instanceof String raw?new ObjectValue(raw):null;
    }
    void setSoloStockHold(java.util.function.BiPredicate<String,String> hold, java.util.function.LongSupplier clock) {
        soloStockHold = Objects.requireNonNull(hold);
        now = Objects.requireNonNull(clock);
    }
    List<ObjectValue> settledDelegatedPermits(){
        if(!host())return List.of();
        return store(PERMITS).values().stream().map(ObjectValue::new)
                .filter(p->session.localPlayerId().equals(p.getString("authority"))
                        &&!session.localPlayerId().equals(p.getString("producer"))
                        &&p.has("battle")&&!p.getString("battle").isEmpty()
                        &&p.has("participantsSealed")&&p.getBoolean("participantsSealed")
                        &&p.has("settlementReady")&&p.getBoolean("settlementReady")).toList();
    }

    String authorize(String target,String producer,Set<String> players){return authorize(target,producer,players,"");}
    String authorize(String target,String producer,Set<String> players,String battle){
        if(!host()||target==null||target.isBlank()||players.isEmpty()||players.size()>CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS||!players.contains(producer))throw new IllegalArgumentException("invalid reward encounter permit");
        for(String player:players)if(!player.equals(session.localPlayerId())&&session.peerRegistry().find(player).isEmpty())throw new IllegalArgumentException("unknown reward participant");
        if(store(PERMITS).size()>=256)throw new IllegalStateException("reward encounter permit journal full");
        var p=new ObjectValue().put("id",UUID.randomUUID().toString()).put("authority",session.localPlayerId()).put("target",target).put("producer",producer).put("players",new ArrayValue(players)).put("admittedPlayers",new ArrayValue(players)).put("participantsSealed",battle.isEmpty()).put("battle",battle).put("settlementReady",battle.isEmpty());
        var labels=new ObjectValue();
        for(var peer:session.peerRegistry().snapshot())
            if(players.contains(peer.playerId()))labels.put(peer.playerId(),peer.name());
        p.put("seatNames",labels);
        if(!battle.isEmpty()&&CoopSharedRewardService.isStockRemnantSalvageTarget(Global.getSector().getEntityById(target)))p.put("stockRemnantSalvage",true);
        if(!battle.isEmpty()&&!session.localPlayerId().equals(producer)){
            String stockDrops = CoopFixedNpcSalvage.arm(Global.getSector(),p.getString("id"),battle,producer,target,session.localPlayerId());
            if(stockDrops != null){
                p.put("stockExtraCargo",true);
                if(!stockDrops.isEmpty())p.put("stockDropInput",stockDrops);
            }
        }
        if (battle.isEmpty() && players.equals(Set.of(producer)) && !session.localPlayerId().equals(producer)) {
            String id = p.getString("id");
            p.put("soloStockSession", session.sessionId());
            if (CoopFixedNpcSalvage.armSolo(Global.getSector(), id, producer, target, session.localPlayerId(),
                    session.sessionId(), now.getAsLong(), () -> soloStockHold.test(id, target)))
                p.put("stockExtraCargo", true);
        }
        if(battle.isEmpty()&&players.equals(Set.of(producer))
                &&coop.career.CoopGuestMilitaryBounty.authoredTarget(Global.getSector(),session.localPlayerId(),target))
            p.put("soloMilitarySession",session.sessionId());
        store(PERMITS).put(p.getString("id"),p.toString());
        for(String player:players)if(!player.equals(session.localPlayerId()))sendPermit(player,p);
        return p.getString("id");
    }
    void sealParticipants(String id,Set<String> players){
        if(!host())throw new IllegalStateException("room host required");var p=permit(id);if(p==null)throw new IllegalArgumentException("unknown battle permit");
        var admitted=strings(p.getJSONArray(p.has("admittedPlayers")?"admittedPlayers":"players"));
        if(players.isEmpty()||!players.contains(p.getString("producer"))||!admitted.containsAll(players))throw new IllegalArgumentException("committed reward roster");
        if(p.has("participantsSealed")&&p.getBoolean("participantsSealed")&&!strings(p.getJSONArray("players")).equals(players))throw new IllegalArgumentException("changed committed reward roster");
        p.put("players",new ArrayValue(players)).put("participantsSealed",true);store(PERMITS).put(id,p.toString());
        for(String player:admitted)if(!player.equals(session.localPlayerId()))sendPermit(player,p);
    }
    void authorizeStockWings(String id, Set<String> targets) {
        var p = permit(id);
        if (!host() || p == null || p.getString("battle").isEmpty()
                || session.localPlayerId().equals(p.getString("producer"))) return;
        var sources = p.has("stockWingInputs") ? p.getJSONObject("stockWingInputs") : new ObjectValue();
        var round = coop.career.CoopEncounterRounds.get(Global.getSector().getPersistentData(), p.getString("battle"));
        if (round == null || !round.authority().equals(p.getString("producer")) || !round.targets().containsAll(targets)) return;
        var added = new ArrayList<String>();
        for (String target : new TreeSet<>(targets)) {
            if (p.getString("target").equals(target) || sources.has(target)) continue;
            String plan = CoopFixedNpcSalvage.armWing(Global.getSector(), id, p.getString("battle"),
                    p.getString("producer"), target, session.localPlayerId());
            if (plan != null) {
                sources.put(target, plan);
                added.add(target);
            }
        }
        if (added.isEmpty()) return;
        p.put("stockWingInputs", sources);
        store(PERMITS).put(id, p.toString());
        for (String target : added) sendWing(p, p.getString("battle"), target, sources.getString(target));
    }

    void authorizeSoloStockWings(String id, String actor, String round, Set<String> targets,
                                java.util.function.BiPredicate<String,String> canSupport, long time) {
        var p = permit(id);
        if (!host() || p == null || !p.has("soloStockSession") || !p.getString("battle").isEmpty()
                || !session.sessionId().equals(p.getString("soloStockSession")) || !actor.equals(p.getString("producer"))
                || !players(id).equals(Set.of(actor)) || !coop.combat.CoopBattleIdentity.belongsTo(round, session.sessionId(), actor)
                || targets.size() > coop.career.CoopEncounterRounds.MAX_SUPPORTING_FLEETS + 1) return;
        String primary = p.getString("target");
        if (targets.equals(Set.of(primary)) && session.localPlayerId().equals(p.getString("authority"))) {
            coop.career.CoopZigguratVictory.beginGuestSolo(Global.getSector(), id, round, actor, primary);
            coop.career.NativePlanetkillerStart.beginGuestSolo(Global.getSector(), round, actor, primary);
        }
        var sources = p.has("stockWingInputs") ? p.getJSONObject("stockWingInputs") : new ObjectValue();
        for (String target : new TreeSet<>(targets)) {
            if (primary.equals(target) || sources.has(target) || !targets.contains(primary)
                    || !canSupport.test(primary, target)) continue;
            if (sources.value.length() >= coop.career.CoopEncounterRounds.MAX_SUPPORTING_FLEETS) break;
            if (CoopFixedNpcSalvage.armSoloWing(Global.getSector(), id, round, actor, target, session.localPlayerId(),
                    session.sessionId(), time, () -> soloStockHold.test(id, target))) sources.put(target, "");
        }
        if (sources.value.length() == 0) return;
        p.put("stockWingInputs", sources);
        store(PERMITS).put(id, p.toString());
        for (String target : new TreeSet<>(targets)) {
            if (sources.has(target) && round.equals(CoopFixedNpcSalvage.soloSourceRound(Global.getSector(), p, target)))
                sendWing(p, round, target, "");
        }
    }
    private void sendPermit(String player, ObjectValue permit) {
        var publicPermit = new ObjectValue(permit.toString());
        publicPermit.remove("stockWingInputs");
        send.accept(player, new ObjectValue().put("action", "PERMIT").put("permit", publicPermit));
    }
    private void sendWing(ObjectValue permit, String round, String target, String plan) {
        send.accept(permit.getString("producer"), new ObjectValue().put("action", "NPC_EXTRA_SALVAGE_SOURCE")
                .put("permit", permit.getString("id")).put("round", round).put("target", target).put("plan", plan));
    }
    void receiveStockWing(ObjectValue source) {
        var p = permit(source.getString("permit"));
        String target = source.getString("target"), round = source.getString("round"), plan = source.getString("plan");
        if (p == null || round.isBlank() || !p.getBoolean("participantsSealed")
                || !p.getString("authority").equals(session.remotePlayerId()) || !p.getString("producer").equals(session.localPlayerId())
                || target.isBlank() || target.length() > 256 || p.getString("target").equals(target)) return;
        if (p.has("soloStockSession")) {
            if (!p.getString("battle").isEmpty() || !p.getString("soloStockSession").equals(session.sessionId())
                    || p.getJSONArray("players").length() != 1 || !plan.isEmpty()
                    || !coop.combat.CoopBattleIdentity.belongsTo(round, session.sessionId(), session.localPlayerId())) return;
        } else if (!p.getString("battle").equals(round)) return;
        var sources = p.has("stockWingInputs") ? p.getJSONObject("stockWingInputs") : new ObjectValue();
        if (sources.has(target)) {
            if (!sources.getString(target).equals(plan)) throw new IllegalArgumentException("changed supporting fleet loot tables");
            return;
        }
        if (sources.value.length() >= coop.career.CoopEncounterRounds.MAX_SUPPORTING_FLEETS) return;
        if (!plan.isEmpty()) CoopStockFleetDropTables.decode(plan);
        p.put("stockWingInputs", sources.put(target, plan));
        store(PERMITS).put(p.getString("id"), p.toString());
    }
    boolean participantsSealed(String id){var p=permit(id);return p!=null&&(!p.has("participantsSealed")||p.getBoolean("participantsSealed"));}
    boolean verifiedPermit(String id,String battle,String target,String producer,Set<String> participants,boolean ready) {
        if (!host()) return false;
        var p=permit(id);
        return p!=null && id.equals(p.getString("id")) && session.localPlayerId().equals(p.getString("authority"))
                && battle.equals(p.getString("battle")) && target.equals(p.getString("target"))
                && producer.equals(p.getString("producer")) && p.getBoolean("participantsSealed")
                && participants.equals(strings(p.getJSONArray("players"))) && p.getBoolean("settlementReady")==ready;
    }
    private static final String SHIPS="deploymentShips";
    void freezeParticipation(String id,String round,Map<String,String> ships) {
        var p=permit(id);
        if (!host() || p==null || !session.localPlayerId().equals(p.getString("authority"))
                || !p.getString("battle").equals(round) || !p.getBoolean("participantsSealed")
                || !strings(p.getJSONArray("players")).containsAll(ships.keySet())
                || ships.values().stream().anyMatch(x->x.isBlank()||x.length()>512))
            throw new IllegalArgumentException("invalid deployment evidence");
        String seal=coop.compat.CoopNexCommandLedger.json(new TreeMap<>(ships));
        if(p.has(SHIPS)) {
            if(!p.getString(SHIPS).equals(seal))throw new IllegalArgumentException("changed deployment evidence");
            return;
        }
        if(p.getBoolean("settlementReady"))throw new IllegalStateException("late deployment evidence");
        store(PERMITS).put(id,p.put(SHIPS,seal).toString());
    }
    // Permit.players is historical admission. Every new distribution uses the separate final seal.
    private static boolean requiresProof(ObjectValue p) {
        return p.has(SHIPS) || p.has("battle") && coop.combat.CoopBattleIdentity.isNamespacedId(p.getString("battle"));
    }
    Set<String> payable(String id) {
        var p=permit(id);
        if(p==null)return Set.of();
        var original=strings(p.getJSONArray("players"));
        if(!requiresProof(p))return original;
        if(!p.has(SHIPS)||!p.getBoolean("settlementReady"))return Set.of();
        var ships=coop.net.CoopJson.parseObject(p.getString(SHIPS));
        if(!original.containsAll(ships.keySet())||ships.values().stream().anyMatch(v->!(v instanceof String s)||s.isBlank()))
            return Set.of();
        return Set.copyOf(ships.keySet());
    }
    boolean deployedForReadiness(String id,String owner,String witness) {
        var p=permit(id);
        return p!=null && p.has(SHIPS) && payable(id).contains(owner)
                && witness.equals(coop.net.CoopJson.parseObject(p.getString(SHIPS)).get(owner));
    }
    boolean currentAward(ObjectValue row) {
        if (!row.has("permit") || row.getString("permit").isEmpty()) return true;
        String id=row.getString("permit");
        var p=permit(id);
        return p!=null && p.getString("authority").equals(row.getString("authority"))
                && (!requiresProof(p) || payable(id).equals(strings(row.getJSONArray("players"))));
    }
    void settled(String id){if(!host())throw new IllegalStateException("room host required");var p=permit(id);if(p==null)throw new IllegalArgumentException("unknown settlement permit");p.put("settlementReady",true);store(PERMITS).put(id,p.toString());for(String player:strings(p.getJSONArray("players")))if(!player.equals(session.localPlayerId()))sendPermit(player,p);}
    void requireReady(String id){var p=permit(id);if(p!=null&&p.has("settlementReady")&&!p.getBoolean("settlementReady"))throw new IllegalStateException("battle return/loss barrier not committed");}
    void receivePermit(ObjectValue p){
        p.remove("stockWingInputs"); // Wing plans arrive individually so large battles cannot exceed the frame limit.
        Set<String> players=strings(p.getJSONArray("players"));
        var admittedRows = p.getJSONArray(p.has("admittedPlayers") ? "admittedPlayers" : "players");
        var allowed = strings(admittedRows);
        if (host() || !session.remotePlayerId().equals(p.getString("authority"))
                || allowed.size() > CoopNetStartupConfig.MAX_BATTLE_PARTICIPANTS
                || allowed.size() != admittedRows.length() || allowed.stream().anyMatch(String::isBlank)
                || !allowed.contains(session.localPlayerId()) || !allowed.containsAll(players)
                || players.size() != p.getJSONArray("players").length()
                || !players.contains(p.getString("producer")) || p.getString("target").isBlank())
            throw new IllegalArgumentException("foreign reward permit");
        String id=p.getString("id"),old=store(PERMITS).get(id);
        if(old!=null){var prior=new ObjectValue(old);
            for(String key:List.of("authority","producer","target","battle"))if(prior.has(key)&&!prior.getString(key).equals(p.getString(key)))throw new IllegalArgumentException("changed reward permit identity");
            if(prior.has("soloMilitarySession")!=p.has("soloMilitarySession")||
                    prior.has("soloMilitarySession")&&!prior.getString("soloMilitarySession").equals(p.getString("soloMilitarySession")))
                throw new IllegalArgumentException("changed military bounty permit");
            if (prior.has("soloStockSession")
                    && (!p.has("soloStockSession") || !prior.getString("soloStockSession").equals(p.getString("soloStockSession"))))
                throw new IllegalArgumentException("changed solo stock loot permit");
            if(prior.has("stockRemnantSalvage")!=p.has("stockRemnantSalvage")
                    ||prior.has("stockRemnantSalvage")&&prior.getBoolean("stockRemnantSalvage")!=p.getBoolean("stockRemnantSalvage"))
                throw new IllegalArgumentException("changed stock Remnant permit");
            if(prior.has("stockExtraCargo")!=p.has("stockExtraCargo")
                    ||prior.has("stockExtraCargo")&&prior.getBoolean("stockExtraCargo")!=p.getBoolean("stockExtraCargo"))
                throw new IllegalArgumentException("changed original extra cargo permit");
            if(prior.has("stockDropInput")!=p.has("stockDropInput")
                    ||prior.has("stockDropInput")&&!prior.getString("stockDropInput").equals(p.getString("stockDropInput")))
                throw new IllegalArgumentException("changed original fleet loot tables");
            var admitted=strings(prior.getJSONArray(prior.has("admittedPlayers")?"admittedPlayers":"players"));
            if(!admitted.containsAll(players)||p.has("admittedPlayers")&&!admitted.equals(strings(p.getJSONArray("admittedPlayers"))))throw new IllegalArgumentException("expanded reward admission");
            boolean wasSealed=prior.has("participantsSealed")&&prior.getBoolean("participantsSealed"),sealed=p.has("participantsSealed")&&p.getBoolean("participantsSealed");
            // A genuine older offer may omit the deployment proof. Even then, it may
            // not contradict an immutable roster by claiming it too was already sealed.
            if(wasSealed && sealed && !strings(prior.getJSONArray("players")).equals(players))
                throw new IllegalArgumentException("changed sealed reward participants");
            if(prior.has(SHIPS)){
                if(!p.has(SHIPS))return;
                if(!prior.getString(SHIPS).equals(p.getString(SHIPS)))throw new IllegalArgumentException("changed deployment proof");
            }
            if(wasSealed&&!sealed)return;
            if(prior.has("settlementReady")&&prior.getBoolean("settlementReady"))p.put("settlementReady",true);
            if (prior.has("stockWingInputs")) p.put("stockWingInputs", prior.getJSONObject("stockWingInputs"));
        }
        if(old==null&&store(PERMITS).size()>=256)throw new IllegalStateException("reward encounter permit journal full");
        store(PERMITS).put(id,p.toString());
    }
    Set<String> bountyRoster(coop.combat.CoopBattleResult result,String target){
        var sealed=coop.career.CoopEncounterRounds.get(Global.getSector().getPersistentData(),result.battleId());
        if(sealed!=null)return sealed.authority().equals(result.engagingPlayerId())&&sealed.targets().contains(target)?sealed.players():Set.of();
        // Pre-upgrade saves and single-player permits. Never borrow a shared permit from another round.
        for(String raw:store(PERMITS).values()){
            var p=new ObjectValue(raw);
            if(!p.getString("target").equals(target)||!p.getString("producer").equals(result.engagingPlayerId())
                    ||!p.getString("authority").equals(session.localPlayerId())||
                    p.has("settlementReady")&&!p.getBoolean("settlementReady"))continue;
            String battle=p.has("battle")?p.getString("battle"):"";
            var players=strings(p.getJSONArray("players"));
            if(!battle.isEmpty()&&battle.equals(result.battleId())&&p.has("participantsSealed")&&p.getBoolean("participantsSealed"))return players;
            if(battle.isEmpty()&&players.equals(Set.of(result.engagingPlayerId())))return players;
        }
        return Set.of();
    }
    Set<String> authorizedBountyTargets(coop.combat.CoopBattleResult result){
        var targets=new LinkedHashSet<String>();if(!host())return targets;
        for(String raw:store(PERMITS).values()){var p=new ObjectValue(raw);
            if(p.getString("authority").equals(session.localPlayerId())&&p.getString("producer").equals(result.engagingPlayerId())
                &&(!p.has("settlementReady")||p.getBoolean("settlementReady"))
                &&(!p.has("battle")||p.getString("battle").isEmpty()||p.getString("battle").equals(result.battleId())))targets.add(p.getString("target"));
        }return targets;
    }
    String forTarget(String target){String found="";for(String raw:store(PERMITS).values()){var p=new ObjectValue(raw);if(p.getString("target").equals(target)&&p.getString("producer").equals(session.localPlayerId())&&p.getString("authority").equals(host()?session.localPlayerId():session.remotePlayerId()))found=p.getString("id");}return found;}
    Set<String> knownPermits(){Set<String> ids=new LinkedHashSet<>();for(String raw:store(PERMITS).values()){var p=new ObjectValue(raw);if(p.getString("authority").equals(host()?session.localPlayerId():session.remotePlayerId())&&(!requiresProof(p)||p.has(SHIPS)&&p.getBoolean("settlementReady"))&&!(p.has("participantsSealed")&&!p.getBoolean("participantsSealed")&&p.has("battle")&&!p.getString("battle").isEmpty()))ids.add(p.getString("id"));}return ids;}
    void syncPermits(String player,Set<String> known){
        if(!host())return;
        for(String raw:store(PERMITS).values()){
            var p=new ObjectValue(raw);
            if(!p.getString("authority").equals(session.localPlayerId())
                    ||!strings(p.getJSONArray(p.has("admittedPlayers")?"admittedPlayers":"players")).contains(player))continue;
            if(!known.contains(p.getString("id")))sendPermit(player,p);
            if(player.equals(p.getString("producer"))&&p.has("stockWingInputs")){
                var sources=p.getJSONObject("stockWingInputs");
                var targets=sources.keys();
                while(targets.hasNext()){
                    String target=(String)targets.next();
                    if(CoopFixedNpcSalvage.sourceFinished(Global.getSector(),p,target))continue;
                    String round=p.has("soloStockSession")?CoopFixedNpcSalvage.soloSourceRound(Global.getSector(),p,target):p.getString("battle");
                    if(!round.isEmpty())sendWing(p,round,target,sources.getString(target));
                }
            }
        }
    }
    Set<String> players(String id){var p=permit(id);return p==null?Set.of():strings(p.getJSONArray("players"));}
    void validateProducer(String id,String producer,Set<String> players){validateProducer(id,producer,players,host()?session.localPlayerId():session.remotePlayerId());}
    void validateProducer(String id,String producer,Set<String> players,String authority){var p=permit(id);if(p==null||!p.getString("authority").equals(authority)||!p.getString("producer").equals(producer)||!strings(p.getJSONArray("players")).equals(players))throw new IllegalArgumentException("unauthorized reward producer/participants");}

    static void validateItems(ArrayValue items){
        if(items.length()>256)throw new IllegalArgumentException("reward item cap");Set<String> ids=new HashSet<>();
        for(int i=0;i<items.length();i++){
            var row=items.getJSONObject(i);if(row.getString("id").isBlank()||!ids.add(row.getString("id")))throw new IllegalArgumentException("reward identity");row.getString("name");
            if(row.has("recoveryOrigin")||row.has("requiredLossLedger")||row.has("recoveryPermit")){
                if(!row.getString("kind").equals("SHIP")||row.getString("fixedOwner").isBlank()||!row.getBoolean("recoveryChoice")||row.getString("recoveryOrigin").isBlank()||row.getString("recoveryOrigin").length()>1024)throw new IllegalArgumentException("recovery origin");
                if(row.has("requiredLossLedger")&&(!row.getString("requiredLossLedger").equals("shared:"+row.getString("recoveryOrigin")+":"+row.getString("fixedOwner"))||row.getString("recoveryPermit").length()>1024))throw new IllegalArgumentException("recovery loss identity");
                if(row.has("recoveryPermit")&&!row.has("requiredLossLedger"))throw new IllegalArgumentException("recovery permit without loss");
            }
            switch(row.getString("kind")){
                case "CARGO" -> {CargoAPI.CargoItemType.valueOf(row.getString("type"));row.getString("data");if(row.has("specialData"))row.getString("specialData");positive(row.getDouble("quantity"));}
                case "CREDITS" -> positive(row.getDouble("quantity"));
                case "REPAIR" -> {if(row.getString("memberId").isBlank()||row.getString("fixedOwner").isBlank()||!row.getBoolean("recoveryChoice"))throw new IllegalArgumentException("repair owner/identity");}
                case "SHIP" -> {if(row.getString("memberId").isBlank()||row.getString("hull").isBlank()||row.getString("fit").length()>16384)throw new IllegalArgumentException("reward ship");row.getString("shipName");unit(row.getDouble("hp"));unit(row.getDouble("cr"));if(row.has("baseCr"))unit(row.getDouble("baseCr"));if(row.getJSONArray("smods").length()>256)throw new IllegalArgumentException("reward s-mod cap");}
                default -> throw new IllegalArgumentException("reward kind");
            }
        }
    }
    private static void positive(double v){if(!Double.isFinite(v)||v<=0||v>1e12)throw new IllegalArgumentException("reward quantity");}
    private static void unit(double v){if(!Double.isFinite(v)||v<0||v>1)throw new IllegalArgumentException("reward fraction");}

    private String ownerKey(){return session.remotePlayerId()+":"+session.localPlayerId();}
    /** Only an existing current-owner OUTBOX awaits acknowledgement; DIRTY/GRANTS are local work. */
    boolean awaitingAssetAcknowledgement(){
        if(host()||!service.isConnected())return false;
        String authority=session.remotePlayerId(),owner=session.localPlayerId();
        if(authority==null||authority.isBlank()||owner==null||owner.isBlank())return false;
        try{var sector=Global.getSector();var data=sector==null?null:sector.getPersistentData();
            if(data==null||!(data.get(OUTBOX) instanceof Map<?,?> reports))return false;
            Object value=reports.get(authority+":"+owner);
            if(!(value instanceof String raw)||raw.length()>200000)return false;
            var report=new ObjectValue(raw);
            return "ASSETS".equals(report.getString("action"))&&owner.equals(report.getString("player"))
                    &&Long.parseLong(report.getString("revision"))>0;
        }catch(RuntimeException|LinkageError unavailable){return false;}
    }
    void dirty(String pool,String permit){dirty(pool,permit,session.remotePlayerId(),session.localPlayerId(),host());}
    void dirty(String pool,String permit,String authority,String owner,boolean host){if(!host){if(authority==null||owner==null)throw new IllegalStateException("unbound reward asset identity");store(DIRTY).put(authority+":"+owner,new ObjectValue().put("pool",pool).put("permit",permit).toString());nextRetry=0;}}
    void applied(String pool,String permit,String receipt){
        if(host()){store(DELIVERIES).put(session.localPlayerId()+":"+receipt,"APPLIED");return;}
        store(GRANTS).put(ownerKey()+"|"+receipt,pool);dirty(pool,permit);
    }
    private ArrayValue pendingReceipts(){var rows=new ArrayValue();String prefix=ownerKey()+"|";for(String key:store(GRANTS).keySet())if(key.startsWith(prefix)&&rows.length()<256)rows.put(key.substring(prefix.length()));return rows;}
    void tick(){
        if(host()||!service.isConnected()||Global.getSettings()!=null&&Global.getSettings().getCurrentState()==GameState.COMBAT)return;
        long now=System.currentTimeMillis();if(now<nextRetry)return;nextRetry=now+5000;
        String key=ownerKey(),dirty=store(DIRTY).get(key);
        if(dirty!=null)try{
            var context=new ObjectValue(dirty);long revision=Long.parseLong(store(COUNTERS).getOrDefault(key,"0"))+1;
            var report=new ObjectValue().put("action","ASSETS").put("player",session.localPlayerId()).put("revision",Long.toString(revision)).put("pool",context.getString("pool")).put("permit",context.getString("permit")).put("inventory",captureAssets()).put("receipts",pendingReceipts());
            if(coop.net.CoopMessages.utf8Length(report.toString())>200000)throw new IllegalArgumentException("asset report exceeds frame budget");
            store(COUNTERS).put(key,Long.toString(revision));store(OUTBOX).put(key,report.toString());store(DIRTY).remove(key);
        }catch(RuntimeException|LinkageError ex){CoopLog.warn(CoopRewardCampaignLedger.class,"Coop reward asset capture incomplete; host confirmation still pending",ex);}
        String pending=store(OUTBOX).get(key);if(pending!=null)send.accept("",new ObjectValue(pending));
    }
    void acknowledgeAssets(ObjectValue ack){
        String key=ownerKey(),raw=store(OUTBOX).get(key);
        if(raw==null)return;
        var report=new ObjectValue(raw);
        if(!report.getString("revision").equals(ack.getString("revision")))return;
        // H echoes the exact report. Check all evidence before touching this owner's outbox.
        var receipts=ack.getJSONArray("receipts");
        var expected=report.getJSONArray("receipts");
        if(receipts.length()!=expected.length()||!strings(expected).equals(strings(receipts)))return;
        for(String receipt:strings(expected))store(GRANTS).remove(key+"|"+receipt);
        store(OUTBOX).remove(key);
        if(pendingReceipts().length()>0)dirty(report.getString("pool"),report.getString("permit"));
    }

    /** Scope has already been checked against an actual host permit or a known host reward pool. */
    void receiveAssets(String sender,ObjectValue report){
        if(!host()||!sender.equals(report.getString("player")))throw new IllegalArgumentException("asset owner");
        long revision=Long.parseLong(report.getString("revision"));if(revision<=0)throw new IllegalArgumentException("asset revision");
        if(coop.net.CoopMessages.utf8Length(report.toString())>200000)throw new IllegalArgumentException("asset report cap");
        var inventory=report.getJSONObject("inventory");double credits=inventory.getDouble("credits");if(!Double.isFinite(credits)||credits<0)throw new IllegalArgumentException("asset credits");
        validateItems(inventory.getJSONArray("cargo"));validateItems(inventory.getJSONArray("ships"));
        for(String section:List.of("cargo","ships")){var rows=inventory.getJSONArray(section);for(int i=0;i<rows.length();i++)if("REPAIR".equals(rows.getJSONObject(i).getString("kind")))throw new IllegalArgumentException("repair instruction is not inventory");}
        var receipts=report.getJSONArray("receipts");
        var claims=strings(receipts);
        if(claims.size()!=receipts.length())throw new IllegalArgumentException("duplicate asset receipt");
        String old=store(ASSETS).get(sender);
        long prior=0;
        if(old!=null){
            var previous=new ObjectValue(old);
            prior=Long.parseLong(previous.getString("revision"));
            if(revision<prior)return;
            if(revision==prior && !sameEvidence(previous.value,report.value,0))
                throw new IllegalArgumentException("conflicting reward asset revision");
        }
        // Validate every subreceipt before recording any inventory change or sending an ACK.
        var deliveries=store(DELIVERIES);
        for(String receipt:claims){
            String key=sender+":"+receipt;
            if(deliveries.containsKey(key)&&!"APPLIED".equals(deliveries.get(key)))
                throw new IllegalStateException("asset receipt conflict");
        }
        if(revision>prior){
            store(ASSETS).put(sender,report.toString());
            CoopLog.info(CoopRewardCampaignLedger.class,"Coop reward assets confirmed owner="+sender+" revision="+revision+" pool="+report.getString("pool"));
        }
        for(String receipt:claims){
            var previous=deliveries.putIfAbsent(sender+":"+receipt,"APPLIED");
            CoopLog.info(getClass(),"Coop reward receipt confirmed owner="+sender+" revision="+revision
                    +" receipt="+receipt+" writes="+(previous==null?1:0));
        }
        send.accept(sender,new ObjectValue().put("action","ASSET_ACK").put("revision",Long.toString(revision)).put("receipts",report.getJSONArray("receipts")));
    }
    // JSONObject order is not contractual. Arrays, scalar types and all fields are evidence.
    private static boolean sameEvidence(Object left,Object right,int depth){
        if(depth>32)return false;
        if(left instanceof org.json.JSONObject a && right instanceof org.json.JSONObject b){
            if(a.length()!=b.length())return false;
            for(var it=a.keys();it.hasNext();){
                String key=(String)it.next();
                if(!b.has(key)||!sameEvidence(a.opt(key),b.opt(key),depth+1))return false;
            }
            return true;
        }
        if(left instanceof org.json.JSONArray a && right instanceof org.json.JSONArray b){
            if(a.length()!=b.length())return false;
            for(int i=0;i<a.length();i++)if(!sameEvidence(a.opt(i),b.opt(i),depth+1))return false;
            return true;
        }
        return Objects.equals(left,right);
    }

    private static ObjectValue captureAssets(){
        var fleet=Global.getSector().getPlayerFleet();var cargo=fleet.getCargo();var stacks=Objects.requireNonNull(cargo.getStacksCopy(),"asset cargo unavailable");var rows=new ArrayValue();int n=0;
        for(var stack:stacks){if(stack.getSize()<=0)continue;var row=new ObjectValue().put("id","stock-"+(n++)).put("name",stack.getDisplayName()).put("kind","CARGO").put("type",stack.getType().name()).put("quantity",stack.getSize());Object data=stack.getData();if(data instanceof String id)row.put("data",id);else if(data instanceof com.fs.starfarer.api.campaign.SpecialItemData special)row.put("data",special.getId()).put("specialData",Objects.toString(special.getData(),""));else throw new IllegalArgumentException("unsupported asset cargo data");rows.put(row);}
        var ships=new ArrayValue();for(var member:Objects.requireNonNull(fleet.getFleetData().getMembersListCopy(),"asset fleet unavailable"))ships.put(CoopSharedRewardService.ship(member));
        validateItems(rows);validateItems(ships);double credits=cargo.getCredits().get();if(!Double.isFinite(credits)||credits<0)throw new IllegalArgumentException("asset credits");
        return new ObjectValue().put("credits",credits).put("cargo",rows).put("ships",ships);
    }
}
