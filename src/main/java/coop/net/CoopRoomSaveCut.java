package coop.net;

import coop.handshake.CoopChecksum;
import java.util.*;
import java.util.function.LongSupplier;
import static coop.compat.CoopNexCommandLedger.json;

/** One campaign-thread save. A marker is evidence of a cut, never a lease or a resume instruction. */
final class CoopRoomSaveCut {
    static final String KEY="coop.room.saveCut.v1";
    static final String PAIR="coop.room.saveGeneration.v3";
    private Object oldGeneration;
    private String generation;
    private static boolean paired(Map<String,Object> data,Object marker){
        return paired(data,marker,null);
    }
    private static boolean paired(Map<String,Object> data,Object marker,coop.presence.Flight.Cold cold){
        var generation=data.get(PAIR);
        if(marker==null){
            boolean ok=generation==null;
            if(cold!=null)cold.pair("UNKNOWN","",0,null,ok);
            return ok;
        }
        long sequence=previous(marker);
        var body=CoopJson.parseObject(((String)marker).substring(64));
        if("yes".equals(body.get("local"))){
            boolean ok=Objects.equals(generation,body.get("generation"));
            if(cold!=null)cold.pair("LOCAL","",sequence,(String)marker,ok);
            return ok;
        }
        Object domain=body.get("domainCheck");
        if(!"v3".equals(domain)){
            boolean ok=generation==null;
            if(cold!=null)cold.pair(domain==null||"v1".equals(domain)||"v2".equals(domain)?"LEGACY":"UNKNOWN","",sequence,(String)marker,ok);
            return ok;
        }
        Object request=null;
        boolean ok=generation instanceof String id && id.equals(request=body.get("request")) && !id.isBlank();
        if(cold!=null)cold.pair("SHARED",request instanceof String key?key:"",sequence,(String)marker,ok);
        return ok;
    }
    // Older v3 cuts did not sample these books. Include even absence of the
    // original envelope in new domain maps, so a late first row cannot be
    // mistaken for an old-format cut. No persistent ledger is created here.
    private static final String ORIGINAL="coop.delegatedWorldOutbox.v1";
    private static final List<String> OWNER_LOSS=List.of("coop.ownerLossOutbox.v1","coop.ownerLossInbox.v1",
            "coop.ownerLossAccepted.v1","coop.ownerLossAcks.v1");
    private static final List<String> BATTLE_XP=List.of("coop.sharedBattleXp.v1",
            "coop.sharedBattleXpReceipts.v1","coop.sharedBattleXpReports.v1");
    private static final List<String> DOMAINS=List.of("coop.career.debrisOperations.v1",
            "coop.career.debrisVisitSaves.v1","coop.career.pursuitOrders.v1","coop.career.rounds.v1",
            "coop.career.encounterReturnOutcomes.v1","coop.guestFleetSnapshots.v2",
            "coop.guestSnapshots.lastComplete.v1","coop.sharedRewardPools.v1",
            "coop.delegatedWorldReceipts.v1","coop.delegatedBattleJournal.v1",
            "coop.world.origins.v1","coop.world.disputes.v1","coop.world.lineage.v1",
            "coop.delegatedWorldQueries.v1","coop.delegatedWorldReplies.v1",
            "coop.guestSnapshots.lastWallet.v1","coop.guestFleetSnapshots.protected.v1",
            "coop.guestSnapshots.debrisHold.v1","coop.guestSnapshots.debrisConfirmed.v1",
            "coop.guestSnapshots.debrisUploads.v1","coop.career.debrisNativeResults.v1",
            "coop.career.debrisResultCopies.v1","coop.career.debrisHostOrder.v1",
            "coop.sharedRewardReceipts.v1","coop.sharedRewardPendingClaims.v1",
            "coop.sharedRewardDeliveryConfirmations.v1","coop.sharedRewardUnconfirmedGrants.v1",
            "coop.sharedRewardAssetStates.v1","coop.rewardBattlePermits.v1",
            "coop.career.roundDefeats.v1","coop.career.roundCasualties.v1",
            "coop.career.orders.v1","coop.career.orderPaymentConflicts.v1","coop.career.effects.v1","coop.career.effectResults.v1",
            "coop.career.assetAuthorizations.v1","coop.career.assetCreditReceipts.v1",
            "coop.sharedRewardDirtyAssets.v1","coop.sharedRewardAssetOutbox.v1","coop.sharedRewardAssetCounters.v1");
    interface Source {
        void expire(long now);
        String state(long now);
        boolean localSceneRequired();
    }
    private record Sample(String seats,Map<String,String> domains) {}
    private record Inspection(Map<String,Object> data,Object prior,Sample version,String request) {}
    private Inspection opening;
    private Map<String,Object> peers=Map.of();
    String request() { requireOpen(); return opening.request; }
    void peers(Map<String,Object> evidence) { requireOpen(); peers=Map.copyOf(evidence); }
    private boolean unresolved;
    boolean active() { return opening!=null || owner!=null; }

    // Called on the campaign thread before save-time preparation mutates transient values.
    void inspect(Map<String,Object> data,Source source,long now) {
        if (unresolved || active()) throw new IllegalStateException("上次联机保存尚未结束或未核实");
        preflight(source);
        Object prior=data.get(KEY);
        if(!paired(data,prior))throw new IllegalStateException("存档批次不匹配");
        Sample observed=read(source,data,now);
        if (!Objects.equals(prior,data.get(KEY))) throw new IllegalStateException("预检时保存标记改变");
        opening=new Inspection(data,prior,observed,UUID.randomUUID().toString());
        coop.presence.Flight.log("SAVE","CUT_INSPECT","BEFORE","INFO","PRECHECK",opening.request,"","","","previous",prior!=null);
        CoopCareerCutTrace.event("INSPECT",()->"request="+coop.util.CoopCutTrace.tag(opening.request)+" saveGen="+(previous(prior)+1));
    }
    void requireOpen() {
        if (opening==null || owner!=null) throw new IllegalStateException("缺少本次保存预检");
    }
    private Object old;
    private String marker;
    private Map<String,Object> owner;

    static void preflight(Source source) {
        if (source.localSceneRequired())
            throw new IllegalStateException("当前战斗或追击还依赖原现场，普通保存已拒绝。请先完成现场返回。");
    }
    // Only value ledgers are admitted. In particular, do not hash native object identities or pins.
    private static String stamp(Object value,int depth,IdentityHashMap<Object,String> snapshots) {
        if (depth>16) throw new IllegalStateException("存档账本嵌套异常");
        if (value==null) return "null";
        if (value instanceof coop.save.CoopGuestSnapshot snapshot)
            return snapshots.computeIfAbsent(snapshot, k->"snapshot/"+CoopChecksum.sha256Text(snapshot.encodeBody()));
        if (value instanceof String s) return "text/"+CoopChecksum.sha256Text(s);
        if (value instanceof Number || value instanceof Boolean) return value.getClass().getName()+"/"+value;
        var rows=new ArrayList<String>();
        if (value instanceof Map<?,?> table) {
            for (var item:table.entrySet())
                rows.add(stamp(item.getKey(),depth+1,snapshots)+"="+stamp(item.getValue(),depth+1,snapshots));
            Collections.sort(rows);
            return "map/"+CoopChecksum.sha256Text(json(rows));
        }
        if (value instanceof Collection<?> entries) {
            for (var item:entries) rows.add(stamp(item,depth+1,snapshots));
            if (value instanceof Set<?>) Collections.sort(rows);
            return (value instanceof Set<?>?"set/":"list/")+CoopChecksum.sha256Text(json(rows));
        }
        throw new IllegalStateException("无法校验存档账本类型 "+value.getClass().getName());
    }
    private static Sample read(Source source,Map<String,Object> data,long now) {
        preflight(source);
        var domains=versions(data,true,true,true,true,true,null);
        return new Sample(source.state(now),domains);
    }
    private static Map<String,String> versions(Map<String,Object> data,boolean expanded,boolean latest,boolean orders,boolean battleXp,boolean originals,coop.presence.Flight.Cold cold) {
        var versions=new TreeMap<String,String>();
        var snapshots=new IdentityHashMap<Object,String>();
        var names=new LinkedHashSet<>(DOMAINS);
        coop.combat.CoopFreeSoloLedger.verifyArchive(data);
        if(data.containsKey(coop.combat.CoopFreeSoloLedger.KEY))names.add(coop.combat.CoopFreeSoloLedger.KEY);
        if(originals) {
            names.addAll(OWNER_LOSS);
            names.add(ORIGINAL);
            if(!data.containsKey(ORIGINAL))versions.put(ORIGINAL,"absent");
            for(String key:data.keySet())if(key!=null && (key.startsWith("coop.applyingSharedLoss:")
                    || key.startsWith("coop.appliedSharedLoss:") || key.startsWith("coop.confirmedHullLoss:")))names.add(key);
        }
        if(battleXp || originals)names.addAll(BATTLE_XP);
        coop.rewards.CoopCrGuard.verifyArchive(data);
        if(data.containsKey(coop.rewards.CoopCrGuard.KEY)){
            names.add(coop.rewards.CoopCrGuard.KEY);
        }
        if(orders) names.addAll(List.of("coop.career.debrisBranch.v1","coop.seedString"));
        if(latest){
            names.addAll(List.of(PAIR,"coop.marketGovernment.v1","coop.campaignId"));
            for(String key:data.keySet())if(key!=null&&key.startsWith("coop.personalReputation.v1."))names.add(key);
        }
        if (expanded) {
            names.addAll(List.of("coop.career.effectsByOwner.v2","coop.career.effectsForReview.v2"));
            for (String key:data.keySet())
                if (key!=null && (key.startsWith("coop.diktatEncounter.v1.") || key.startsWith("coop.diktatPatrolDamage.v1.")))
                    names.add(key);
        }
        for (var key:data.keySet())
            if (key!=null && (key.startsWith("coop.career.") && data.get(key) instanceof Map<?,?> rows
                    && rows.entrySet().stream().allMatch(item->item.getKey() instanceof String && item.getValue() instanceof String)
                    || key.startsWith("coop.career.assetCheckpoint.v2.") || key.startsWith("coop.career.receipts.")
                    || key.startsWith("coop.recovery.walletRevision.") || key.startsWith("coop.recovery.cargoRevision.")
                    || key.startsWith("coop.recovery.progressRevision."))) names.add(key);
        for (var name:names)
            if (data.containsKey(name)) {
                String version=stamp(data.get(name),0,snapshots);
                versions.put(name,version);
                if(cold!=null)cold.domain(name,version);
            }
        var holds=coop.combat.CoopEncounterTargetHolds.savedVersions(data);
        if (!holds.isEmpty()) versions.put("coop.encounterTargetHolds.v1",stamp(holds,0,snapshots));
        return versions;
    }
    private static long previous(Object raw) { return previous(raw,false); }
    private static long previous(Object raw,boolean priorToNewCut) {
        if (raw==null) return 0;
        if (!(raw instanceof String value) || value.length()<=64
                || !value.startsWith(CoopChecksum.sha256Text(value.substring(64))))
            throw new IllegalStateException("上次保存的切点标记无法校验，请保留旧档核查");
        var priorFields=CoopJson.parseObject(value.substring(64));
        Object sequence=priorFields.get("sequence");
        if (!(sequence instanceof Long n) || n<=0) throw new IllegalStateException("无效存档序号");
        if(priorToNewCut&&coop.presence.Flight.on())coop.presence.Flight.log("SAVE","PREVIOUS_CUT","CHANGE","OK","CHECKSUM_VERIFIED",priorFields.get("request") instanceof String request?request:"","","","","saveGeneration",n);
        return n;
    }
    // A local/guest save cannot inherit an earlier host publication for a different state.
    static Runnable local(Map<String,Object> data) {
        if(coop.combat.CoopFreeSoloLedger.verifyArchive(data))
            throw new IllegalStateException("未结的免费追击须与原战共同保存，已保留旧档。");
        Object prior=data.get(KEY);
        if(!paired(data,prior))throw new IllegalStateException("存档批次不匹配");
        if (prior==null) return ()->{};
        long sequence=previous(prior);
        var header=new TreeMap<String,Object>();
        header.put("sequence",sequence);header.put("local","yes");
        header.put("parent",CoopChecksum.sha256Text((String)prior));
        if(data.containsKey(PAIR))header.put("generation",data.get(PAIR));
        String body=json(header);
        String local=CoopChecksum.sha256Text(body)+body;
        data.put(KEY,local);
        return ()->{
            if (!data.replace(KEY,local,prior))
                throw new IllegalStateException("本地保存时联机标记被替换，请保留现场");
        };
    }
    /** Read-only admission check. A saved receipt is never used as a live lease. */
    static boolean loadedWorld(Map<String,Object> data,com.fs.starfarer.api.campaign.SectorAPI sector) {
        return loadedWorld(data,sector,null);
    }
    static boolean loadedWorld(Map<String,Object> data,com.fs.starfarer.api.campaign.SectorAPI sector,coop.presence.Flight.Cold cold) {
        if (!(data.get(KEY) instanceof String marker)) {
            if(cold!=null)cold.skipped("NO_MARKER");
            return true;
        }
        var raw=CoopJson.parseObject(marker.substring(64)).get("seats");
        if (!(raw instanceof String seats)) {
            if(cold!=null)cold.skipped("NO_SEATS");
            return true;
        }
        var stamp=CoopJson.parseObject(seats).get("appliedWorld");
        if(stamp==null){
            if(cold!=null)cold.skipped("NO_APPLIED_WORLD");
            return true;
        }
        return coop.campaign.CoopAppliedWorld.matchesLoaded(sector,(String)stamp,cold);
    }
    static boolean heldPrimaryMatches(Map<String,Object> seats, Map<?,?> responses, long cut) {
        if (!(seats.get("primaryOffline") instanceof List<?> holder) || holder.size()!=2
                || !(holder.get(0) instanceof String player) || player.isBlank()
                || !(holder.get(1) instanceof String leaseHash) || leaseHash.length()!=64
                || !(seats.get("room") instanceof String room) || room.isBlank()
                || responses.containsKey(player)
                || !List.of("RECONNECTING", "seed", leaseHash).equals(seats.get("peer/"+player))
                || !(seats.get("primary") instanceof String window)
                || !(CoopJson.parse(window) instanceof List<?> times) || times.size()!=3
                || !player.equals(times.get(0)) || !(times.get(1) instanceof Long start)
                || !(times.get(2) instanceof Long end) || cut<start || cut>=end) return false;
        return covered(seats,responses);
    }
    static boolean covered(Map<String,Object> seats,Map<?,?> responses) {
        for (var row:seats.entrySet()) {
            if (!row.getKey().startsWith("peer/")) continue;
            if (row.getKey().substring(5).isBlank() || !(row.getValue() instanceof List<?> seat)
                    || seat.size()!=3 || !Set.of("CONNECTED","DISCONNECTED","RECONNECTING").contains(seat.get(0))
                    || !Set.of("seed","lobby").contains(seat.get(1))
                    || !(seat.get(2) instanceof String hash) || !hash.matches("[0-9a-f]{64}")) return false;
            if ("CONNECTED".equals(seat.get(0)) && "seed".equals(seat.get(1))
                    && !responses.containsKey(row.getKey().substring(5))) return false;
        }
        return true;
    }

    static boolean intact(Map<String,Object> data) {
        return intact(data,null);
    }
    static boolean intact(Map<String,Object> data,coop.presence.Flight.Cold reading) {
        Object prior=data.get(KEY);
        if(!paired(data,prior,reading))return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","PAIR","","","","");
        boolean freeHeld=coop.combat.CoopFreeSoloLedger.verifyArchive(data);
        if (previous(prior)==0) return coop.presence.Flight.check("SAVE","ARCHIVE_VERIFY","NO_MARKER","","","","",!freeHeld);
        var body=CoopJson.parseObject(((String)prior).substring(64));
        if(freeHeld && (!"v3".equals(body.get("domainCheck")) || !body.containsKey("responses")))return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","HELD_DOMAINS","","","","");
        boolean structuredV3="v3".equals(body.get("domainCheck"))
                && body.get("seats") instanceof String encodedSeats && encodedSeats.stripLeading().startsWith("{");
        if (!body.containsKey("responses")) return coop.presence.Flight.check("SAVE","ARCHIVE_VERIFY","LEGACY","","","","",!structuredV3); // earlier local-only markers
        if (!(body.get("responses") instanceof Map<?,?> responses)) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","RESPONSES","","","","");
        boolean latest="v3".equals(body.get("domainCheck"));
        boolean expanded=latest||"v2".equals(body.get("domainCheck"));
        // Older cuts did not include XP. Once an XP domain was captured,
        // include all three books so deletion or a newly added receipt is visible.
        boolean originals=body.get("domains") instanceof Map<?,?> saved && saved.containsKey(ORIGINAL);
        boolean battleXp=body.get("domains") instanceof Map<?,?> domains
                && BATTLE_XP.stream().anyMatch(domains::containsKey);
        if (body.containsKey("domainCheck") && (!expanded && !"v1".equals(body.get("domainCheck"))
                || !versions(data,expanded,latest,"v1".equals(body.get("holdEvidence")),battleXp,originals,reading).equals(body.get("domains")))) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","VERSION","","","","");
        // Old local-only samples may have an opaque seat string. Real v3 room cuts
        // preserve the primary window as immutable history, never as a new live lease.
        if (structuredV3) {
            var recorded=CoopJson.parseObject((String)body.get("seats"));
            if (!covered(recorded,responses)) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","SEAT_COVERAGE","","","","");
            if (recorded.containsKey("primaryOffline")
                    && (!(body.get("cut") instanceof Long cut) || !heldPrimaryMatches(recorded,responses,cut))) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","HELD_PRIMARY","","","","");
        }
        if (responses.isEmpty()) return true;
        var seats=CoopJson.parseObject((String)body.get("seats"));
        Object local=seats.get("appliedWorld");
        Object shared=seats.getOrDefault("sharedWorld",local); // v1-v3 single projection
        if (seats.containsKey("sharedWorld")) {
            if (!(local instanceof String cold) || !(shared instanceof String wire)) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","WORLD_PRESENT","","","","");
            var a=CoopJson.parseObject(cold);
            var b=CoopJson.parseObject(wire);
            for (String key:List.of("cursor","relations"))
                if (!(a.get(key) instanceof String) || !a.get(key).equals(b.get(key))) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","WORLD_FIELDS","","","","");
        }
        var images=coop.save.CoopGuestSnapshotStore.savedPlayers(data,false);
        for (var e:responses.entrySet()) {
            String player=(String)e.getKey();
            if (!(e.getValue() instanceof List<?> proof) || proof.size()<4 || proof.size()>7
                    || !(proof.get(2) instanceof Long seq) || seq<0
                    || !(seats.get("peer/"+player) instanceof List<?> seat) || seat.size()!=3
                    || !"CONNECTED".equals(seat.get(0)) || !"seed".equals(seat.get(1))
                    || !proof.get(1).equals(seat.get(2))) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","PEER_LINK","","",player,"");
            if (proof.size()>=5 && (!(proof.get(4) instanceof Long h) || h<0
                    || !(seats.get("hostSent") instanceof Long sent) || h>sent)) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","SENT_RANGE","","",player,"");
            boolean held="RECONCILING".equals(proof.get(0));
            boolean pairedHold=held && "v1".equals(body.get("holdEvidence"));
            int count=proof.size()-(pairedHold?1:0);
            if (count<4 || count>6) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","SHAPE","","",player,"");
            if (shared instanceof String world) {
                if (count!=6 || !CoopChecksum.sha256Text(world).equals(proof.get(5))) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","WORLD_HASH","","",player,"");
            } else if (count==6) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","WORLD_MISSING","","",player,"");
            var image=held?coop.save.CoopGuestSnapshotStore.lastComplete(data,player):images.get(player);
            if (pairedHold && (!(proof.get(count) instanceof String receipt)
                    || !coop.career.DebrisSaveProof.matches(data,image,receipt))) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","DEBRIS_PROOF","","",player,"");
            if (image==null || !player.equals(image.getPlayerId())
                    || !held && (!"VERIFIED".equals(proof.get(0)) || !image.getSessionId().equals(seats.get("room")))
                    || !proof.get(3).equals(CoopChecksum.sha256Text(image.encodeBody()))) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","SNAPSHOT","","",player,"");
        }
        for (var seat:seats.entrySet()) if (seat.getKey().startsWith("peer/")
                && seat.getValue() instanceof List<?> values && "CONNECTED".equals(values.get(0))
                && "seed".equals(values.get(1)) && !responses.containsKey(seat.getKey().substring(5))) return coop.presence.Flight.blocker("SAVE","ARCHIVE_VERIFY","MISSING_REPLY","","","","");
        return true;
    }
    void capture(Map<String,Object> data,Source source,LongSupplier clock) {
        if (unresolved) throw new IllegalStateException("上次发布结果待核，请核实存档并重新载入");
        if (owner!=null) throw new IllegalStateException("存档已在进行");
        if (opening!=null && (data!=opening.data || !Objects.equals(opening.prior,data.get(KEY)))) {
            unresolved=true;
            throw new IllegalStateException("保存前后战役或发布标记不一致，停止写入");
        }
        long start=clock.getAsLong();
        for (int i=0;i<2;i++) {
            long before=clock.getAsLong();
            if (before<start) break;
            source.expire(before);
            Object prior=data.get(KEY);
            if(!paired(data,prior))throw new IllegalStateException("上次存档批次不完整");
            if (opening!=null && !Objects.equals(opening.prior,prior)) {
                unresolved=true;
                throw new IllegalStateException("发布标记不再属于本次保存");
            }
            var sample=read(source,data,before);
            boolean revised=opening!=null && !opening.version.equals(sample);
        coop.presence.Flight.log("SAVE","CUT_ATTEMPT","READ","INFO","DOMAIN_SAMPLE",opening==null?"":opening.request,"","","","attempt",i+1,"revised",revised,"elapsedMs",before-start);
            long cut=clock.getAsLong();
            if (cut<before) break;
            source.expire(cut);
            if (!coop.presence.Flight.check("SAVE","CUT_COMPARE","CUT_DOMAIN",opening==null?"":opening.request,"","","",sample.equals(read(source,data,cut)))
                        || !coop.presence.Flight.check("SAVE","CUT_COMPARE","CUT_PRIOR",opening==null?"":opening.request,"","","",Objects.equals(prior,data.get(KEY)))) {
                    coop.presence.Flight.log("SAVE","CUT_RECHECK","CHECK","HOLD",i==0?"CONTINUE":"EXHAUSTED",opening==null?"":opening.request,"","","","attempt",i+1);
                    continue;
                }
            long end=clock.getAsLong();
            if (end<cut) break;
            // Include expiry observed during the second sample, before stamping the cut.
            if (end!=cut) {
                source.expire(end);
                if (!coop.presence.Flight.check("SAVE","CUT_COMPARE","END_DOMAIN",opening==null?"":opening.request,"","","",sample.equals(read(source,data,end)))
                        || !coop.presence.Flight.check("SAVE","CUT_COMPARE","END_PRIOR",opening==null?"":opening.request,"","","",Objects.equals(prior,data.get(KEY)))) {
                    coop.presence.Flight.log("SAVE","CUT_RECHECK","CHECK","HOLD",i==0?"CONTINUE":"EXHAUSTED",opening==null?"":opening.request,"","","","attempt",i+1);
                    continue;
                }
                cut=end;
            }
            // Serialize only immutable facts. The source cannot restore participants from this record.
            String request=opening==null?UUID.randomUUID().toString():opening.request;
            Sample observed=opening==null?sample:opening.version;
            String basis=CoopChecksum.sha256Text(json(List.of(observed.seats,observed.domains)));
            var stamped=new TreeMap<>(sample.domains);
            stamped.put(PAIR,stamp(request,0,new IdentityHashMap<>()));
            String body=json(Map.ofEntries(Map.entry("domainCheck","v3"),Map.entry("holdEvidence","v1"),Map.entry("request",request),Map.entry("sequence",Math.addExact(previous(prior,true),1L)),
                    Map.entry("cut",cut),Map.entry("responses",peers),Map.entry("seats",sample.seats),
                    Map.entry("domains",stamped),Map.entry("attempt",i+1),
                    Map.entry("inspected",basis),Map.entry("revised",revised?"yes":"no"),
                    Map.entry("parent",prior==null?"":CoopChecksum.sha256Text((String)prior))));
            String value=CoopChecksum.sha256Text(body)+body;
            owner=data; old=prior; marker=value;oldGeneration=data.get(PAIR);generation=request;
            try {
                data.put(PAIR,generation);
                data.put(KEY,value);
                if (!value.equals(data.get(KEY)) || !intact(data))
                    throw new IllegalStateException("保存切点或跨端关联回读失败");

        long observedGeneration=previous(prior)+1;
                coop.util.CoopLog.info(getClass(),"Coop cut STAGED request="+request+" cut="+cut+" seats="+peers.keySet()
                        +" revised="+revised+" sequence="+observedGeneration);
                coop.presence.Flight.log("SAVE","CUT_READBACK","VERIFY","OK","STAGED_ONLY",request,"","","","saveGeneration",observedGeneration,"attempt",i+1,"peers",peers.size(),"revised",revised,"cutMs",cut);
                return;
            } catch(RuntimeException|Error failure) {coop.presence.Flight.caught("CATCH_ROOM_SAVE_CUT","EXISTING_HANDLER",failure);
                try { finish(false); }
                catch (RuntimeException | Error rollback) {coop.presence.Flight.caught("CATCH_ROOM_SAVE_CUT","EXISTING_HANDLER",rollback); if (failure!=rollback) failure.addSuppressed(rollback); }
                throw failure;
            }
        }
        throw new IllegalStateException("存档采集超时或边界持续变化，本次未提交，请重试");
    }
    void finish(boolean published) {
        boolean inspected=opening!=null;
        String observedRequest=inspected?opening.request:"";
        if(inspected)coop.presence.Flight.log("SAVE","CUT_FINISH","BEFORE",published?"INFO":"HOLD",published?"PUBLISH_REQUEST":"ABORT",opening.request,"","","","unresolved",unresolved);
        if(inspected)CoopCareerCutTrace.event(published?"FINISH_TRUE":"ABORT",()->"request="+coop.util.CoopCutTrace.tag(opening.request)+" saveGen="+(previous(opening.prior)+1));
        opening=null;
        peers=Map.of();
        if (owner==null) {
            if (published && inspected) throw new IllegalStateException("缺少已核验切点，不能发布联机存档");
            return;
        }
        try {
            var found=owner.get(KEY);
            var current=owner.get(PAIR);
            boolean mine=marker.equals(found),myGeneration=generation.equals(current);
            coop.presence.Flight.log("SAVE","CUT_PAIR","READBACK",mine&&myGeneration?"OK":"INFO","MARKER_MATCH",observedRequest,"","","","published",published,"matched",mine,"verified",myGeneration);
            if ((!mine && (published||!Objects.equals(old,found)))
                    || (!myGeneration && (published||!Objects.equals(oldGeneration,current))))
                throw new IllegalStateException("保存切点冲突，保留现场，停止发布联机检查点");
            if (!published) {
                if(mine){if(old==null)owner.remove(KEY);else owner.put(KEY,old);}
                if(myGeneration){if(oldGeneration==null)owner.remove(PAIR);else owner.put(PAIR,oldGeneration);}
                if(!Objects.equals(old,owner.get(KEY))||!Objects.equals(oldGeneration,owner.get(PAIR)))
                    throw new IllegalStateException("保存切点未能还原");
        coop.presence.Flight.log("SAVE","RESTORE_PREVIOUS","VERIFY","OK","IN_MEMORY_ONLY",observedRequest,"","","","previous",old!=null);
            }
        } catch (RuntimeException | Error failure) {coop.presence.Flight.caught("CATCH_ROOM_SAVE_CUT","EXISTING_HANDLER",failure);
            unresolved=true;
            throw failure;
        } finally { owner=null; old=null; marker=null; oldGeneration=null;generation=null; }
    }
}
