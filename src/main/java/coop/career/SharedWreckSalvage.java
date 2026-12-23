package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.rules.*;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.FireBest;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.Objectives;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageEntity;
import com.fs.starfarer.api.util.Misc;
import coop.compat.CoopRewardUiGuard;
import coop.net.CoopJson;
import coop.util.CoopLog;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** One writer for RC8's destructive wreck operations. A late packet cannot reclaim a cancelled reservation. */
final class SharedWreckSalvage {
    static final String REQUEST="WRECK_REQUEST", RESULT="WRECK_RESULT";
    static final String OFFICER_POD="coopOfficerPod";
    private static final Set<String> OPS=Set.of("salPerform","salDemolishConfirm",GalatiaTetraRecovery.RECOVER,
            AcademyGateDerelict.RECOVER,SharedFacilitySalvage.OPTION);
    record Attempt(String key,String nonce,String operation){
        Attempt{
            CareerBoard.word(key,200);
            if(!UUID.fromString(nonce).toString().equals(nonce) || !OPS.contains(operation) && !OFFICER_POD.equals(operation)
                    && !NativeRedPlanetBlueprint.PICK.equals(operation))
                throw new IllegalArgumentException("salvage request");
            if (SharedPlanetRuins.isKey(key) && !"salPerform".equals(operation))
                throw new IllegalArgumentException("planetary ruins require native salvage");
        }
        boolean officerPod(){return OFFICER_POD.equals(operation);}
        boolean redPlanet(){return NativeRedPlanetBlueprint.PICK.equals(operation);}
        boolean tetraRecovery(){return GalatiaTetraRecovery.RECOVER.equals(operation);}
        boolean gateRecovery(){return AcademyGateDerelict.RECOVER.equals(operation);}
        boolean shipRecovery(){return tetraRecovery() || gateRecovery();}
        boolean facility(){return SharedFacilitySalvage.OPTION.equals(operation);}
        boolean ruins(){return SharedPlanetRuins.isKey(key);}
        String localKey(){return officerPod()?"pod|"+key:redPlanet()?"shield|"+key:key;}
        Map<String,Object> wire(){return Map.of("wreck",key,"attempt",nonce,"operation",operation);}
        static Attempt read(Map<String,Object> r){return new Attempt((String)r.get("wreck"),(String)r.get("attempt"),(String)r.get("operation"));}
    }
    static String key(SectorAPI sector,SectorEntityToken site) {
        if (site instanceof PlanetAPI) return SharedPlanetRuins.key(sector, site);
        if (sector == null || site == null || !site.isAlive()
                || !Entities.WRECK.equals(site.getCustomEntityType()) && !stockDeepSite(site)
                && !SharedGalatiaTutorial.isOriginalProbe(sector, site)) return null;
        String tetra = GalatiaTetraRecovery.key(sector, site);
        if (tetra != null) return tetra;
        String gateWreck = AcademyGateDerelict.key(sector, site);
        if (gateWreck != null) return gateWreck;
        String distressDecoy = CoopDistressDecoys.key(site);
        if (distressDecoy != null) return distressDecoy;
        String id=CoopWorldIdentityRegistry.entityKey(site);
        return id!=null && !id.isBlank() && id.length()<=200 && CoopWorldIdentityRegistry.resolveEntity(sector,id)==site?id:null;
    }

    static boolean stockDeepSite(SectorEntityToken site) {
        if (!(site instanceof CustomCampaignEntityAPI) || !site.hasTag(Tags.SALVAGEABLE) || site.hasTag(Tags.STORY_CRITICAL)) return false;
        String type = site.getCustomEntityType();
        if (!Entities.DERELICT_SURVEY_PROBE.equals(type) && !Entities.STATION_RESEARCH.equals(type)) return false;
        var memory = site.getMemoryWithoutUpdate();
        return memory != null && memory.contains(MemFlags.SALVAGE_SEED);
    }

    static Map<String, Object> operation(SectorAPI sector, String site) {
        if (site == null || !sector.getPersistentData().containsKey("coop.career.wreckOperations.v1")) return Map.of();
        return CoopJson.parseObject(CareerBoard.table(sector.getPersistentData(), "wreckOperations").getOrDefault(site, "{}"));
    }

    private static SectorEntityToken original(SectorAPI sector,CampaignFleetAPI fleet,Attempt attempt) {
        if (attempt.ruins()) return SharedPlanetRuins.resolve(sector, attempt.key);
        if (attempt.facility()) return SharedFacilitySalvage.original(sector,fleet,attempt.key);
        if (GalatiaTetraRecovery.isKey(attempt.key)) return GalatiaTetraRecovery.resolve(sector, attempt.key);
        if (AcademyGateDerelict.isKey(attempt.key)) return AcademyGateDerelict.resolve(sector, attempt.key);
        if (CoopDistressDecoys.isKey(attempt.key)) return CoopDistressDecoys.resolve(sector,
                fleet == null ? null : fleet.getContainingLocation(), attempt.key);
        return attempt.officerPod() ? CoopOfficerPod.resolve(sector,fleet==null?null:fleet.getContainingLocation(),attempt.key)
                : CoopWorldIdentityRegistry.resolveEntity(sector,attempt.key);
    }

    static boolean eligible(SectorAPI s,CampaignFleetAPI actor,Attempt a){
        if (actor == null || !actor.isAlive() || actor.isDespawning() || actor.getBattle() != null) return false;
        return eligible(s,actor,a,original(s,actor,a));
    }
    private static boolean eligible(SectorAPI s,CampaignFleetAPI actor,Attempt a,SectorEntityToken target){
        if (actor == null || !actor.isAlive() || actor.isDespawning() || actor.getBattle() != null) return false;
        if (SharedGalatiaTutorial.isOriginalProbe(s, target) && !"salPerform".equals(a.operation())) return false;
        String targetKey=a.facility()?SharedFacilitySalvage.key(target)
                :a.officerPod()?CoopOfficerPod.key(s,target):a.redPlanet()?NativeRedPlanetBlueprint.key(s,target):key(s,target);
        if (a.tetraRecovery() && (!GalatiaTetraRecovery.isKey(targetKey) || !GalatiaTetraRecovery.available(target))) return false;
        if (a.gateRecovery() && (!AcademyGateDerelict.isKey(targetKey) || !AcademyGateDerelict.available(target))) return false;
        if (a.ruins() && !SharedPlanetRuins.open(target)) return false;
        if (stockDeepSite(target)) {
            if (!Set.of("salPerform", "salDemolishConfirm").contains(a.operation())) return false;
            var memory = target.getMemoryWithoutUpdate();
            if (memory.getBoolean("$hasDefenders") || memory.getFleet("$defenderFleet") != null) return false;
        }
        if (CoopDistressDecoys.isKey(targetKey) && CoopDistressDecoys.armed(target)) return false;
        return a.key.equals(targetKey) && (a.redPlanet() || !wreckConsumed(target))
                && NativeCareerMissions.near(actor,target) && (!a.redPlanet() || NativeRedPlanetBlueprint.available(s,target));
    }
    @SuppressWarnings("unchecked")
    private static Map<String,SectorEntityToken> pinned(Map<String,Object> save) {
        return (Map<String,SectorEntityToken>)save.computeIfAbsent("coop.career.salvagePins", key->new LinkedHashMap<>());
    }

    static String arbitrate(SectorAPI sector, String actor, CampaignFleetAPI fleet, Attempt attempt, String verb, long now) {
        var save=sector.getPersistentData();
        String id=receipt(actor,attempt.nonce);
        boolean seeking=Set.of("CLAIM","BEGIN").contains(verb);
        var target=seeking?original(sector,fleet,attempt):null;
        var prior=seeking?pinned(save).get(id):null;
        if (prior!=null && prior!=target) return "DENIED";
        if ("CLAIM".equals(verb) && stockDeepSite(target) && "DONE".equals(operation(sector, attempt.key()).get("state"))) {
            finishConfirmedSite(sector, attempt);
            return "TAKEN";
        }
        if (attempt.shipRecovery() && "DONE".equals(verb)
                && !"DONE".equals(operation(sector, attempt.key).get("state"))
                && !recovered(sector, actor, fleet == sector.getPlayerFleet(), attempt)) return "WAIT";
        String result=arbitrate(save,actor,attempt,verb,seeking && eligible(sector,fleet,attempt,target),now);
        if ("AUTHORIZED".equals(result) && target!=null) {
            pinned(save).putIfAbsent(id,target);
            if (attempt.officerPod()) {
                String officer=CoopOfficerPod.officerId(target);
                if (officer!=null) CareerBoard.table(save,"wreckOfficers").putIfAbsent(id,officer);
            }
        } else if ("CANCELLED".equals(result) || "DONE".equals(result)) {
            if ("DONE".equals(result) && attempt.facility()) {
                var facility = pinned(save).get(id);
                if (facility != null) SharedFacilitySalvage.finish(sector,facility,attempt,facility.getContainingLocation(),null);
            }
            releasePin(save,id);
            if ("DONE".equals(result)) finishConfirmedSite(sector, attempt);
        }
        return result;
    }

    private static boolean recovered(SectorAPI sector, String actor, boolean local, Attempt attempt) {
        if (attempt.gateRecovery()) {
            return AcademyGateDerelict.recovered(sector, actor, local, attempt.key);
        }
        return local ? GalatiaTetraRecovery.localRecovered(sector.getPlayerFleet(), attempt.key)
                : GalatiaTetraRecovery.archivedRecovered(sector, actor, attempt.key);
    }

    private static void finishConfirmedSite(SectorAPI sector, Attempt attempt) {
        String key = attempt.key;
        if (attempt.redPlanet()) {
            try { NativeRedPlanetBlueprint.finishReplica(sector, key); }
            catch (RuntimeException | LinkageError unreadable) {
                CoopLog.warn(SharedWreckSalvage.class,"Confirmed red planet visuals require readback",unreadable);
            }
        } else if (attempt.ruins()) SharedPlanetRuins.finish(sector, key);
        else if (GalatiaTetraRecovery.isKey(key)) GalatiaTetraRecovery.retire(sector, key);
        else if (AcademyGateDerelict.isKey(key)) AcademyGateDerelict.retire(sector, key);
        else {
            var site = CoopWorldIdentityRegistry.resolveEntity(sector, key);
            if (stockDeepSite(site) && !wreckConsumed(site) && site.isAlive()) Misc.fadeAndExpire(site);
        }
    }

    private static void releasePin(Map<String,Object> save,String id) {
        pinned(save).remove(id);
        CareerBoard.table(save,"wreckOfficers").remove(id);
        CareerBoard.table(save,"wreckOfficerReadbacks").remove(id);
    }

    static String arbitrate(Map<String, Object> save, String actor, Attempt attempt, String verb, boolean inRange) {
        return arbitrate(save, actor, attempt, verb, inRange, System.currentTimeMillis());
    }

    static String arbitrate(Map<String, Object> save, String actor, Attempt attempt, String verb, boolean inRange, long now) {
        var sites = CareerBoard.table(save, attempt.officerPod() ? "officerPodOperations"
                : attempt.redPlanet() ? "redPlanetOperations" : attempt.facility() ? "facilitySalvageOperations" : "wreckOperations");
        var past = CareerBoard.table(save, "wreckReceipts");
        String receipt = receipt(actor, attempt.nonce);
        String signature = json(attempt.wire());
        var existing = reservation(sites, past, attempt.key, now);
        boolean mine = actor.equals(existing.get("actor")) && signature.equals(existing.get("request"));
        String state = Objects.toString(existing.get("state"), "");
        if ("CANCEL".equals(verb)) {
            if ("DONE".equals(past.get(receipt))) return "DONE";
            if (mine && !"DONE".equals(state)) sites.remove(attempt.key);
            past.putIfAbsent(receipt, "CANCELLED");
            return "CANCELLED";
        }
        if ("DONE".equals(verb)) {
            if (!mine || !Set.of("WRITING", "DONE", "LEGACY").contains(state)) return "DENIED";
            existing.put("state", "DONE");
            sites.put(attempt.key, json(existing));
            past.put(receipt, "DONE");
            return "DONE";
        }
        if ("BEGIN".equals(verb)) {
            if (!mine || !inRange || "DONE".equals(state)) return "DENIED";
            existing.put("state", "WRITING");
            existing.putIfAbsent("began",now);
            sites.put(attempt.key, json(existing));
            return "AUTHORIZED";
        }
        if (!"CLAIM".equals(verb)) return "DENIED";
        if ((attempt.officerPod() || attempt.redPlanet() || attempt.facility() || attempt.ruins()) && "DONE".equals(state)) return "TAKEN";
        if (past.containsKey(receipt) || !inRange) return "DENIED";
        if (mine) return "GRANTED";
        if (!existing.isEmpty()) return "DENIED";
        if (!attempt.redPlanet() && !attempt.facility()) {
            var competing = CareerBoard.table(save, attempt.officerPod() ? "wreckOperations" : "officerPodOperations");
            var other = reservation(competing, past, attempt.key, now);
            if (!other.isEmpty() && (attempt.officerPod() || !"DONE".equals(other.get("state")))) return "DENIED";
        }
        sites.put(attempt.key, json(Map.of("actor", actor, "request", signature, "state", "HELD",
                "until", SalvageReservations.expiresAt(now))));
        return "GRANTED";
    }

    private static Map<String, Object> reservation(Map<String, String> sites, Map<String, String> past, String key, long now) {
        String raw = sites.get(key);
        if (raw == null) return Map.of();
        var row = new LinkedHashMap<>(CoopJson.parseObject(raw));
        if ("HELD".equals(row.get("state")) && !row.containsKey("until")) {
            // Pre-handshake saves may already have exposed loot to the claimant.
            row.put("state", "LEGACY");
            sites.put(key, json(row));
        }
        if (!SalvageReservations.expired(row, now)) return row;
        var attempt = Attempt.read(CoopJson.parseObject((String) row.get("request")));
        past.putIfAbsent(receipt((String) row.get("actor"), attempt.nonce), "CANCELLED");
        sites.remove(key);
        return Map.of();
    }

    private static String receipt(String actor, String nonce) {
        return CareerBoard.hash(json(List.of(actor, nonce)));
    }

    /** Recover a half-written authority row only from the original world object or the matching local receipt. */
    static void reconcileAuthority(SectorAPI sector, String host, long now) {
        var save = sector.getPersistentData();
        var local = local(sector, host);
        for (String table : List.of("wreckOperations", "officerPodOperations", "redPlanetOperations", "facilitySalvageOperations")) {
            for (String raw : List.copyOf(CareerBoard.table(save, table).values())) {
                var authority = CoopJson.parseObject(raw);
                String state = (String) authority.get("state");
                if (!Set.of("WRITING", "LEGACY").contains(state) && !("HELD".equals(state) && !authority.containsKey("until"))) continue;
                var attempt = Attempt.read(CoopJson.parseObject((String) authority.get("request")));
                String actor = (String) authority.get("actor");
                String id=receipt(actor,attempt.nonce);
                var site=pinned(save).get(id);
                if (site==null) site=original(sector,null,attempt);
                boolean committed = attempt.redPlanet() ? NativeRedPlanetBlueprint.claimed(sector, site)
                        : attempt.officerPod() ? officerReadback(save,actor,id,authority)
                        : siteConsumed(attempt, site);
                if (attempt.shipRecovery()) committed = recovered(sector, actor, host.equals(actor), attempt);
                String localReceipt = host.equals(actor) ? local.get(attempt.localKey()) : null;
                if (!committed && !attempt.gateRecovery() && localReceipt != null) {
                    var evidence = CoopJson.parseObject(localReceipt);
                    if (attempt.equals(Attempt.read(evidence))) {
                        committed = "DONE".equals(evidence.get("state")) || "yes".equals(evidence.get("lootOffered"))
                                || attempt.officerPod() && evidence.get("officer") instanceof String officer
                                && CoopOfficerPod.hasOfficer(sector, officer);
                    }
                }
                if (!committed && !attempt.gateRecovery() && !host.equals(actor)) {
                    committed = archiveProves(coop.save.CoopGuestSnapshotStore.latest(actor), actor, attempt)
                            || archiveProves(coop.save.CoopGuestSnapshotStore.lastComplete(save, actor), actor, attempt);
                }
                if (committed && "DONE".equals(arbitrate(save, actor, attempt, "DONE", false, now))) {
                    if (attempt.facility() && site != null)
                        SharedFacilitySalvage.finish(sector,site,attempt,site.getContainingLocation(),null);
                    releasePin(save,id);
                    finishConfirmedSite(sector, attempt);
                }
            }
        }
    }

    private static boolean archiveProves(coop.save.CoopGuestSnapshot snapshot, String actor, Attempt attempt) {
        if (snapshot==null || !actor.equals(snapshot.getPlayerId())) return false;
        try {
            var manifest=coop.save.CoopGuestFleetImage.portableSalvage(snapshot);
            if (manifest.get("wrecks") instanceof Map<?,?> rows && rows.get(attempt.localKey()) instanceof String row) {
                var proof=CoopJson.parseObject(row);
                if (attempt.equals(Attempt.read(proof)) && "DONE".equals(proof.get("state"))) return true;
            }
            if (attempt.redPlanet()) return WreckLootReceipts.capturedPlanetaryShield(manifest, attempt, actor);
            if (!attempt.facility() && !"salPerform".equals(attempt.operation()) || !(manifest.get("batches") instanceof Map<?,?> batches)
                    || !(batches.get(attempt.nonce()) instanceof String raw)) return false;
            return attempt.key().equals(CoopJson.parseObject(raw).get("site"));
        } catch (RuntimeException malformed) {
            return false;
        }
    }

    static Map<String,String> portableProofs(SectorAPI sector, String actor) {
        var result=new LinkedHashMap<String,String>();
        local(sector,actor).forEach((key,value)->{
            var row=CoopJson.parseObject(value);
            var attempt=Attempt.read(row);
            if ("DONE".equals(row.get("state")) && key.equals(attempt.localKey()))
                result.put(key,json(new LinkedHashMap<>(row)));
        });
        return result;
    }

    static Runnable restoreProofs(SectorAPI sector, String actor, Object raw) {
        var values=WreckLootReceipts.strings(raw);
        for (var entry:values.entrySet()) {
            var row=CoopJson.parseObject(entry.getValue());
            if (!"DONE".equals(row.get("state")) || !entry.getKey().equals(Attempt.read(row).localKey()))
                throw new IllegalArgumentException("Invalid wreck outcome");
        }
        return () -> values.forEach((key,value)->{
            var rows=local(sector,actor);
            var finished=Attempt.read(CoopJson.parseObject(value));
            String existing=rows.get(key);
            if (existing==null || finished.equals(Attempt.read(CoopJson.parseObject(existing)))) {
                rows.put(key,value);
                var out=new LinkedHashMap<String,Object>(finished.wire());
                out.put("verb","DONE");
                outbox(sector,actor).put(finished.nonce(),json(out));
            }
        });
    }

    private static boolean officerReadback(Map<String,Object> save,String actor,String receipt,Map<String,Object> authority) {
        var officer=CareerBoard.table(save,"wreckOfficers").get(receipt);
        if (officer==null || !(authority.get("began") instanceof Number began)) return false;
        var snapshot=coop.save.CoopGuestSnapshotStore.latest(actor);
        if (snapshot==null || snapshot.getCapturedAtMillis()<began.longValue() || snapshot.getFleetImage().isEmpty()) return false;
        var seen=CareerBoard.table(save,"wreckOfficerReadbacks");
        String stamp=Long.toString(snapshot.getCapturedAtMillis());
        if (stamp.equals(seen.get(receipt))) return false;
        seen.put(receipt,stamp);
        return coop.save.CoopGuestFleetImage.portableOfficerNames(snapshot).containsKey(officer);
    }

    interface Route{String send(Attempt attempt,String verb);}
    static Map<String,String> local(SectorAPI s,String player){return CareerBoard.table(s.getPersistentData(),"localWrecks."+CareerBoard.hash(player));}
    private static Map<String,String> outbox(SectorAPI s,String player){return CareerBoard.table(s.getPersistentData(),"wreckAck."+CareerBoard.hash(player));}
    static void settle(SectorAPI s,String player,Attempt a,String verb,Route route){
        var body=new LinkedHashMap<String,Object>(a.wire());body.put("verb",verb);
        outbox(s,player).put(a.nonce,json(body));
        String decision=route.send(a,verb);
        if(confirmed(verb,decision)){
            outbox(s,player).remove(a.nonce);
            if ("DONE".equals(verb)) markConfirmed(s, player, a);
        }
    }
    static void flush(SectorAPI s,String player,Route route){
        var rows=local(s,player);
        var ui = s.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        var inDialog = dialog == null ? null : dialog.getInteractionTarget();
        for (var entry : List.copyOf(rows.entrySet())) {
            var unresolved = CoopJson.parseObject(entry.getValue());
            String state = (String) unresolved.get("state");
            if ("DONE".equals(state) && !"yes".equals(unresolved.get("confirmed"))) {
                var attempt = Attempt.read(unresolved);
                if (!outbox(s,player).containsKey(attempt.nonce)) settle(s,player,attempt,"DONE",route);
                continue;
            }
            if (Set.of("GRANTED","STARTING","AUTHORIZED").contains(state) && ui != null) {
                var attempt = Attempt.read(unresolved);
                String attached = attempt.facility() ? SharedFacilitySalvage.key(inDialog)
                        : attempt.officerPod() ? CoopOfficerPod.key(s,inDialog)
                        : attempt.redPlanet() ? NativeRedPlanetBlueprint.key(s,inDialog) : key(s,inDialog);
                if (attempt.ruins() && inRuinsDefense(s, attempt, inDialog)) attached = attempt.key();
                if (!attempt.key.equals(attached)) {
                    boolean recovered = attempt.shipRecovery() && recovered(s, player, true, attempt);
                    save(rows,unresolved,attempt,recovered ? "DONE" : "CANCELLED");
                    settle(s,player,attempt,recovered ? "DONE" : "CANCEL",route);
                }
                continue;
            }
            if (!"APPLYING".equals(state)) continue;
            var attempt = Attempt.read(unresolved);
            var target = attempt.officerPod() ? null : original(s, s.getPlayerFleet(), attempt);
            boolean officerJoined = attempt.officerPod() && unresolved.get("officer") instanceof String officer
                    && CoopOfficerPod.hasOfficer(s, officer);
            boolean committed = WreckLootReceipts.captured(s, player, attempt) || "yes".equals(unresolved.get("lootOffered"))
                    || (attempt.redPlanet() && NativeRedPlanetBlueprint.claimed(s, target))
                    || officerJoined
                    || (!attempt.officerPod() && !attempt.redPlanet() && siteConsumed(attempt, target));
            if (committed) {
                if (officerJoined) CoopOfficerPod.finishExceptionalCount(s, unresolved);
                if (attempt.facility() && target != null)
                    SharedFacilitySalvage.finish(s,target,attempt,target.getContainingLocation(),null);
                save(rows, unresolved, attempt, "DONE");
                settle(s, player, attempt, "DONE", route);
                if (attempt.redPlanet() || attempt.ruins()) finishConfirmedSite(s, attempt);
            } else if ("yes".equals(unresolved.get("readback")) && safeToRetry(s, attempt, unresolved, target)) {
                save(rows, unresolved, attempt, "AUTHORIZED");
            }
        }
        var pending=outbox(s,player);
        for(var key:pending.keySet().stream().limit(4).toList()){
            String raw=pending.get(key);var row=CoopJson.parseObject(raw);var a=Attempt.read(row);String verb=(String)row.get("verb");
            String decision=route.send(a,verb);
            if(pending.remove(key,raw) && !confirmed(verb,decision))pending.put(key,raw);
            else if ("DONE".equals(verb) && "DONE".equals(decision)) markConfirmed(s, player, a);
        }
    }

    private static boolean inRuinsDefense(SectorAPI sector, Attempt attempt, SectorEntityToken target) {
        var site = SharedPlanetRuins.resolve(sector, attempt.key());
        var memory = site == null ? null : site.getMemoryWithoutUpdate();
        if (memory == null || !(memory.get("$defenderFleet") instanceof CampaignFleetAPI defender)) return false;
        if (defender == target) return true;
        var player = sector.getPlayerFleet();
        return player != null && defender.getBattle() != null && defender.getBattle() == player.getBattle();
    }
    private static boolean confirmed(String verb,String decision){
        return "CANCEL".equals(verb) && "CANCELLED".equals(decision) || "DONE".equals(verb) && "DONE".equals(decision);
    }
    private static void markConfirmed(SectorAPI sector, String player, Attempt attempt) {
        var rows = local(sector, player);
        String raw = rows.get(attempt.localKey());
        if (raw == null) return;
        var row = CoopJson.parseObject(raw);
        if (!"DONE".equals(row.get("state")) || !attempt.equals(Attempt.read(row))) return;
        row.put("confirmed", "yes");
        save(rows, row, attempt, "DONE");
    }

    static void result(SectorAPI s,String player,Map<String,Object> body){
        var a=Attempt.read(body);
        if(body.get("decision") instanceof String decision && Set.of("DONE","CANCELLED").contains(decision)){
            var pending=outbox(s,player).get(a.nonce);
            if(pending!=null){
                var request=CoopJson.parseObject(pending);
                if(a.equals(Attempt.read(request)) && confirmed((String)request.get("verb"),decision)){
                    outbox(s,player).remove(a.nonce);
                    if ("DONE".equals(decision)) markConfirmed(s, player, a);
                }
            }
        }
        var rows=local(s,player);String raw=rows.get(a.localKey());
        if(raw==null)return;
        var row=CoopJson.parseObject(raw);
        if (!a.equals(Attempt.read(row))) return;
        acceptDecision(rows, row, a, (String) body.get("decision"));
    }

    private static void acceptDecision(Map<String, String> rows, Map<String, Object> row, Attempt attempt, String decision) {
        String current = (String) row.get("state");
        if (decision == null || current == null) return;
        if ("PENDING".equals(current) && Set.of("GRANTED", "DENIED", "CANCELLED", "TAKEN").contains(decision)
                || "STARTING".equals(current) && Set.of("AUTHORIZED", "DENIED", "CANCELLED").contains(decision)) {
            save(rows, row, attempt, decision);
        }
    }

    static String authorize(Map<String, String> rows, Map<String, Object> row, Attempt attempt, Route route) {
        if ("PENDING".equals(row.get("state"))) {
            acceptDecision(rows, row, attempt, route.send(attempt, "CLAIM"));
        }
        if ("GRANTED".equals(row.get("state"))) save(rows, row, attempt, "STARTING");
        if ("STARTING".equals(row.get("state"))) {
            acceptDecision(rows, row, attempt, route.send(attempt, "BEGIN"));
        }
        return (String) row.get("state");
    }

    private static void save(Map<String, String> rows, Map<String, Object> row, Attempt attempt, String state) {
        row.put("state", state);
        rows.put(attempt.localKey(), json(row));
    }

    private static boolean wreckConsumed(SectorEntityToken target) {
        return target != null && (target.hasTag(Tags.FADING_OUT_AND_EXPIRING) || target.isExpired());
    }

    private static boolean siteConsumed(Attempt attempt, SectorEntityToken target) {
        return attempt.ruins() ? SharedPlanetRuins.explored(target) : wreckConsumed(target);
    }

    private static boolean safeToRetry(SectorAPI sector, Attempt attempt, Map<String, Object> row, SectorEntityToken target) {
        if (attempt.officerPod()) return row.get("officer") instanceof String officer && !CoopOfficerPod.hasOfficer(sector, officer);
        if (attempt.redPlanet()) return NativeRedPlanetBlueprint.available(sector, target);
        if (attempt.facility()) return SharedFacilitySalvage.key(target) != null;
        if (attempt.ruins()) return SharedPlanetRuins.open(target) && key(sector, target) != null;
        return key(sector, target) != null && !wreckConsumed(target);
    }
    static boolean matches(SectorAPI s,InteractionDialogAPI d,String option){
        if(d!=null && redOption(option))return NativeRedPlanetBlueprint.key(s,d.getInteractionTarget())!=null;
        if (d != null && (SharedFacilitySalvage.OPTION.equals(option) || "coopWreckRetry".equals(option) || "coopWreckCancel".equals(option))
                && SharedFacilitySalvage.key(d.getInteractionTarget()) != null) return true;
        if (GalatiaTetraRecovery.RECOVER.equals(option)) {
            return d != null && GalatiaTetraRecovery.isKey(key(s, d.getInteractionTarget()))
                    && GalatiaTetraRecovery.available(d.getInteractionTarget());
        }
        if (AcademyGateDerelict.RECOVER.equals(option)) {
            return d != null && AcademyGateDerelict.isKey(key(s, d.getInteractionTarget()))
                    && AcademyGateDerelict.available(d.getInteractionTarget());
        }
        if (d != null && d.getInteractionTarget() instanceof PlanetAPI)
            return ("salExplore".equals(option) || "salPerform".equals(option)
                    || "coopWreckRetry".equals(option) || "coopWreckCancel".equals(option))
                    && SharedPlanetRuins.key(s, d.getInteractionTarget()) != null;
        return d!=null && (OPS.contains(option) || "coopWreckRetry".equals(option) || "coopWreckCancel".equals(option)) && key(s,d.getInteractionTarget())!=null;
    }
    static boolean redOption(String option) {
        return NativeRedPlanetBlueprint.PICK.equals(option) || NativeRedPlanetBlueprint.RETRY.equals(option)
                || NativeRedPlanetBlueprint.CANCEL.equals(option);
    }
    static void execute(SectorAPI s,String player,InteractionDialogAPI d,Map<String,MemoryAPI> scopes,String option,Route route){
        boolean red=redOption(option);
        String site=red?NativeRedPlanetBlueprint.key(s,d.getInteractionTarget())
                :SharedFacilitySalvage.key(d.getInteractionTarget());
        if (site == null) site = key(s,d.getInteractionTarget());
        if (site == null) return;
        boolean exploreRuins = SharedPlanetRuins.isKey(site) && "salExplore".equals(option);
        String rowKey=red?"shield|"+site:site;
        var rows=local(s,player);String raw=rows.get(rowKey);
        var row=raw==null?new LinkedHashMap<String,Object>():new LinkedHashMap<>(CoopJson.parseObject(raw));
        String state=(String)row.get("state");
        if("coopWreckCancel".equals(option) || NativeRedPlanetBlueprint.CANCEL.equals(option)){
            if(state!=null && !Set.of("APPLYING","DONE").contains(state)){
                var a=Attempt.read(row);row.put("state","CANCELLED");rows.put(rowKey,json(row));settle(s,player,a,"CANCEL",route);
            }
            d.dismiss();return;
        }
        boolean nativeOption=OPS.contains(option) || NativeRedPlanetBlueprint.PICK.equals(option) || exploreRuins;
        if(row.isEmpty() || Set.of("DENIED","CANCELLED").contains(state) && nativeOption){
            if(!nativeOption)return;
            var a=new Attempt(site,UUID.randomUUID().toString(),exploreRuins ? "salPerform" : option);
            if (exploreRuins) row.put("openRuins", "yes");
            row.putAll(a.wire());row.put("state","PENDING");rows.put(rowKey,json(row));
        }
        if(row.isEmpty())return;
        var a=Attempt.read(row);state=(String)row.get("state");
        state=authorize(rows,row,a,route);
        if("AUTHORIZED".equals(state)){
            if(!eligible(s,s.getPlayerFleet(),a)){row.put("state","CANCELLED");rows.put(rowKey,json(row));settle(s,player,a,"CANCEL",route);d.dismiss();return;}
            if (a.ruins() && (exploreRuins || "yes".equals(row.get("openRuins")))) {
                row.remove("openRuins");
                save(rows, row, a, "AUTHORIZED");
                var entityMemory = BaseCommandPlugin.getEntityMemory(scopes);
                boolean defenders = entityMemory != null && entityMemory.getBoolean("$hasDefenders");
                FireBest.fire(null, d, scopes, defenders ? "TriggerAutomatedDefenses" : "CheckSalvageSpecial");
                return;
            }
            if (a.facility()) {
                dismantle(s,player,d,scopes,route,rows,row,a);
                return;
            }
            if (a.shipRecovery()) {
                java.util.function.Consumer<Boolean> report = recovered -> {
                    save(rows, row, a, recovered ? "DONE" : "CANCELLED");
                    settle(s, player, a, recovered ? "DONE" : "CANCEL", route);
                };
                boolean opened = a.gateRecovery()
                        ? GalatiaTetraRecovery.openMember(d, scopes, AcademyGateDerelict.memberId(a.key), report)
                        : GalatiaTetraRecovery.open(d, scopes, a.key, report);
                if (!opened) {
                    save(rows, row, a, "CANCELLED");
                    settle(s, player, a, "CANCEL", route);
                }
                return;
            }
            row.put("readback","yes");
            save(rows,row,a,"APPLYING");
            boolean perform="salPerform".equals(a.operation);
            boolean ok=false;
            var afterDisplay = new ArrayList<Runnable>(1);
            Runnable observedLoot = () -> {
                row.put("lootOffered","yes");
                save(rows,row,a,"APPLYING");
            };
            var observed = perform || red ? CoopRewardUiGuard.escrowLoot(d, observedLoot,
                    cargo -> WreckLootReceipts.capture(s, player, a, cargo), afterDisplay::add)
                    : CoopRewardUiGuard.observeLoot(d, observedLoot);
            try {
                ok=a.redPlanet()?NativeRedPlanetBlueprint.openLoot(s,observed,scopes):
                        new SalvageEntity().execute("coopWreckOperation",observed,Misc.tokenize(perform?"performSalvage":"demolish"),scopes);
            } catch (RuntimeException | LinkageError interrupted) {
                CoopLog.warn(SharedWreckSalvage.class,"Native wreck operation requires readback",interrupted);
            }
            if(ok || "yes".equals(row.get("lootOffered")) || !red && siteConsumed(a, d.getInteractionTarget())){
                save(rows,row,a,"DONE");settle(s,player,a,"DONE",route);
                if (red && !ok && WreckLootReceipts.captured(s,player,a)) finishConfirmedSite(s, a);
                if (a.ruins()) finishConfirmedSite(s, a);
                if(ok && perform)FireBest.fire(null,d,scopes,"PostSalvagePerform");
                if (!afterDisplay.isEmpty()) {
                    var ui = s.getCampaignUI();
                    if (ui != null) ui.addMessage("打捞物资已保存，可在联机生涯情报逐项领取。");
                    afterDisplay.forEach(Runnable::run);
                }
                return;
            }
            state="AUTHORIZED";
            save(rows,row,a,state);
        }
        if(red && "TAKEN".equals(state))NativeRedPlanetBlueprint.finishReplica(s,site);
        if ("TAKEN".equals(state) && (a.ruins() || stockDeepSite(d.getInteractionTarget()))) finishConfirmedSite(s, a);
        if("DONE".equals(state))settle(s,player,a,"DONE",route);
        String siteName = red ? "红色行星" : a.ruins() ? "这处遗迹" : "这处残骸";
        d.getTextPanel().addPara(switch(state){
            case "PENDING","STARTING","GRANTED","AUTHORIZED"->"正在向房主确认" + siteName + "的打捞权。";
            case "APPLYING"->siteName + "已有原生结算记录，等待核对。";
            case "DONE","TAKEN"->red?"红色行星的护盾图纸已经结算。":siteName + "已经结算。";
            default->siteName + "已由其他玩家处理，或当前不在打捞范围。";
        });
        var options=d.getOptionPanel();options.clearOptions();
        if(Set.of("PENDING","STARTING","GRANTED","AUTHORIZED").contains(state))options.addOption("确认打捞权并继续",red?NativeRedPlanetBlueprint.RETRY:"coopWreckRetry");
        options.addOption(red?"离开红色行星":a.ruins()?"离开遗迹":"离开残骸",red?NativeRedPlanetBlueprint.CANCEL:"coopWreckCancel");
    }

    private static void dismantle(SectorAPI sector,String player,InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,
                                  Route route,Map<String,String> rows,Map<String,Object> row,Attempt attempt) {
        var origin = dialog.getInteractionTarget();
        var location = origin.getContainingLocation();
        var before = Set.copyOf(location.getEntitiesWithTag(Tags.STABLE_LOCATION));
        var finish = new ArrayList<Runnable>(1);
        var wrapped = CoopRewardUiGuard.escrowLoot(dialog,null,
                cargo -> WreckLootReceipts.capture(sector,player,attempt,cargo),finish::add);
        row.put("readback","yes");
        save(rows,row,attempt,"APPLYING");
        try {
            new Objectives().execute("coopDisassembleFacility",wrapped,Misc.tokenize("doAction salvage"),scopes);
            finish.forEach(Runnable::run);
        } catch (RuntimeException | LinkageError interrupted) {
            CoopLog.warn(SharedWreckSalvage.class,"Native facility salvage requires readback",interrupted);
        }
        if (!WreckLootReceipts.captured(sector,player,attempt)) return;
        SharedFacilitySalvage.finish(sector,origin,attempt,location,before);
        save(rows,row,attempt,"DONE");
        settle(sector,player,attempt,"DONE",route);
        sector.getCampaignUI().addMessage("设施打捞物资已保存，可在联机生涯情报领取。");
    }
}
