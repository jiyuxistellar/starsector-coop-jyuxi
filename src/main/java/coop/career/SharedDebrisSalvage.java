package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.FireBest;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageEntity;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import com.fs.starfarer.api.util.Misc;
import coop.compat.CoopRewardUiGuard;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentityRegistry;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.LongSupplier;
import coop.util.CoopLog;

import static coop.compat.CoopNexCommandLedger.json;

/** Reserves the original terrain before native salvage and publishes its resulting cursor. */
final class SharedDebrisSalvage {
    static final String REQUEST = "DEBRIS_SALVAGE_REQUEST";
    static final String RESULT = "DEBRIS_SALVAGE_RESULT";
    static final String STATE = "DEBRIS_SALVAGE_STATE";
    private static final String RETRY = "coopDebrisRetry", CANCEL = "coopDebrisCancel";
    private static final Set<String> OPTIONS = Set.of("salSalvage", "salPerform", RETRY, CANCEL);

    record Cursor(float density, long seed, boolean scavenged) {
        Cursor {
            if (!Float.isFinite(density) || density < 0f) throw new IllegalArgumentException("invalid debris density");
        }
        String wire() { return Float.toHexString(density) + ":" + seed + ":" + (scavenged ? 1 : 0); }
        static Cursor read(String wire) {
            var fields = wire.split(":", -1);
            if (fields.length != 3 || !Set.of("0", "1").contains(fields[2])) throw new IllegalArgumentException("invalid debris cursor");
            return new Cursor(Float.valueOf(fields[0]), Long.parseLong(fields[1]), "1".equals(fields[2]));
        }
    }

    private record Field(String location, String id, DebrisFieldTerrainPlugin plugin) {
        String key() { return CareerBoard.hash(json(List.of(location, id))); }
        Map<String, Object> wire() { return Map.of("location", location, "field", id); }
    }

    interface Route { Map<String, Object> send(Map<String, Object> request); }

    private final SectorAPI sector;
    private final String localPlayer;
    private final LongSupplier clock;
    private final Map<String, String> authorityRows;
    private final Map<String, String> cancellations;
    private final Map<String, String> localRows;
    private final Map<String, DebrisFieldTerrainPlugin> originals;
    private String checkingAccidents;

    @SuppressWarnings("unchecked")
    SharedDebrisSalvage(SectorAPI sector, String localPlayer, LongSupplier clock) {
        this.sector = sector;
        this.localPlayer = localPlayer;
        this.clock = clock;
        var saved = sector.getPersistentData();
        authorityRows = CareerBoard.table(saved, "sharedDebris");
        cancellations = CareerBoard.table(saved, "sharedDebrisCancelled");
        localRows = localTable(sector,localPlayer);
        originals = (Map<String,DebrisFieldTerrainPlugin>) saved.computeIfAbsent("coop.career.debrisPins", unused->new LinkedHashMap<>());
    }

    static boolean matches(InteractionDialogAPI dialog, String option) {
        var target = dialog == null ? null : dialog.getInteractionTarget();
        return option != null && OPTIONS.contains(option) && target != null
                && Entities.DEBRIS_FIELD_SHARED.equals(target.getCustomEntityType());
    }

    static String dialogKey(InteractionDialogAPI dialog) {
        var field=dialogField(dialog);
        return field == null ? null : field.key();
    }

    private static Field dialogField(InteractionDialogAPI dialog) {
        var target = dialog == null ? null : dialog.getInteractionTarget();
        if (target == null || !Entities.DEBRIS_FIELD_SHARED.equals(target.getCustomEntityType())) return null;
        var memory = target.getMemoryWithoutUpdate();
        if (memory == null) return null;
        Object value = memory.get(MemFlags.SALVAGE_DEBRIS_FIELD);
        if (!(value instanceof DebrisFieldTerrainPlugin debris) || debris.getEntity() == null || !debris.getEntity().isAlive()) return null;
        var terrain = debris.getEntity();
        var location = terrain.getContainingLocation();
        String id = CoopWorldIdentityRegistry.entityKey(terrain);
        String place = CoopWorldIdentityRegistry.locationKey(location);
        if (location == null || id == null || id.isBlank() || place.isBlank()) return null;
        return new Field(place, id, debris);
    }

    private Field resolve(LocationAPI location, String id) {
        if (location == null || location.getTerrainCopy() == null) return null;
        DebrisFieldTerrainPlugin match = null;
        for (var terrain : location.getTerrainCopy()) {
            if (!terrain.isAlive() || !id.equals(CoopWorldIdentityRegistry.entityKey(terrain))
                    || !(terrain.getPlugin() instanceof DebrisFieldTerrainPlugin debris)) continue;
            if (match != null) return null;
            match = debris;
        }
        return match == null ? null : new Field(CoopWorldIdentityRegistry.locationKey(location), id, match);
    }

    private Field resolve(Map<String, Object> row) {
        var location = CoopWorldIdentityRegistry.resolveLocation(sector, (String) row.get("location"));
        return resolve(location, (String) row.get("field"));
    }

    Map<String, Object> authority(String player, CampaignFleetAPI fleet, Map<String, Object> request) {
        String location = CareerBoard.word((String) request.get("location"), 200);
        String id = CareerBoard.word((String) request.get("field"), 200);
        String nonce = (String) request.get("nonce");
        if (nonce == null || !UUID.fromString(nonce).toString().equals(nonce)) throw new IllegalArgumentException("invalid debris request");
        String key = new Field(location, id, null).key();
        String cancelKey = CareerBoard.hash(json(List.of(player, key, nonce)));
        var known = row(authorityRows, key);
        long now = clock.getAsLong();
        if ("HELD".equals(known.get("state")) && !known.containsKey("until")) {
            known.put("state", "LEGACY");
            authorityRows.put(key, json(known));
        }
        if (SalvageReservations.expired(known, now)) {
            cancellations.putIfAbsent(CareerBoard.hash(json(List.of(known.get("owner"), key, known.get("nonce")))), "CANCELLED");
            authorityRows.remove(key);
            known.clear();
        }
        boolean sameClaim = player.equals(known.get("owner")) && nonce.equals(known.get("nonce"));
        String verb = (String) request.get("verb");
        if ("CANCEL".equals(verb)) {
            if (sameClaim && "DONE".equals(known.get("state"))) return answer(request, "DONE", (String) known.get("cursor"));
            if (sameClaim && (!"HELD".equals(known.get("state")) || !(known.get("until") instanceof Number)))
                return answer(request, "REVIEW", "");
            if (sameClaim) {
                authorityRows.remove(key);
                originals.remove(key);
            }
            cancellations.putIfAbsent(cancelKey, "CANCELLED");
            return answer(request, "CANCELLED", "");
        }
        if (cancellations.containsKey(cancelKey)) return answer(request, "CANCELLED", "");
        if ("DONE".equals(known.get("state"))) return answer(request, sameClaim ? "DONE" : "TAKEN", (String) known.get("cursor"));
        if ("FINISH".equals(verb) && sameClaim && Set.of("WRITING", "LEGACY").contains(known.get("state"))) {
            var field = resolve(request);
            var original = originals.get(key);
            if (original!=null && field!=null && original!=field.plugin) return answer(request,"REVIEW","");
            Cursor start = Cursor.read((String) known.get("cursor"));
            Cursor end = Cursor.read((String) request.get("cursor"));
            var witness = original!=null ? original : field!=null ? field.plugin : null;
            if (witness!=null && hasSpecial(witness)) return answer(request,"REVIEW","");
            if (!end.scavenged || end.seed == start.seed || end.density > start.density || witness != null && !matchesDepletion(start, end,
                    witness.getParams().baseDensity)) return answer(request, "REVIEW", "");
            if (field != null) applyCursor(field.plugin, end, true);
            var settled = new LinkedHashMap<>(known);
            settled.put("cursor", end.wire()); settled.put("state", "DONE");
            authorityRows.put(key, json(settled));
            originals.remove(key);
            return answer(request, "DONE", end.wire());
        }
        if (!Set.of("CLAIM", "BEGIN").contains(verb) || !known.isEmpty() && !sameClaim)
            return answer(request, "DENIED", "");
        var field = fleet == null ? null : resolve(fleet.getContainingLocation(), id);
        if (field == null || !field.location.equals(location) || !eligible(fleet, field.plugin)
                || hasSpecial(field.plugin)) return answer(request, "DENIED", "");
        if ("BEGIN".equals(verb)) {
            if (!sameClaim) return answer(request, "DENIED", "");
            var original=originals.putIfAbsent(key,field.plugin);
            if (original!=null && original!=field.plugin) return answer(request,"REVIEW","");
            known.put("state", "WRITING");
            authorityRows.put(key, json(known));
            return answer(request, "AUTHORIZED", (String) known.get("cursor"));
        }
        if (sameClaim) return answer(request, "GRANTED", (String) known.get("cursor"));
        Cursor start = cursor(field.plugin, true);
        if (start.scavenged || start.density <= 0f) return answer(request, "TAKEN", start.wire());
        var grant = new LinkedHashMap<>(field.wire());
        grant.put("owner", player); grant.put("nonce", nonce); grant.put("state", "HELD"); grant.put("cursor", start.wire());
        grant.put("until", SalvageReservations.expiresAt(now));
        authorityRows.put(key, json(grant));
        return answer(request, "GRANTED", start.wire());
    }

    static boolean eligible(CampaignFleetAPI fleet, DebrisFieldTerrainPlugin field) {
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null
                && fleet.getContainingLocation() == field.getEntity().getContainingLocation() && contains(fleet,field);
    }

    // RC8 DebrisFieldTerrainPlugin.advance leaves the expander at zero outside
    // the current location. On entering it calls forceIn before checking range.
    // Reproduce that check on a detached ring. Never advance or modify H's field.
    private static final class EnteredRing extends DebrisFieldTerrainPlugin {
        EnteredRing(DebrisFieldTerrainPlugin original) {
            entity=original.getEntity();
            params=original.getParams();
            ((com.fs.starfarer.api.impl.campaign.terrain.BaseRingTerrain)this).params=params;
            expander=new com.fs.starfarer.api.util.FaderUtil(0f,1f,1f);
            expander.forceIn();
        }
    }

    static boolean contains(CampaignFleetAPI fleet, DebrisFieldTerrainPlugin field) {
        if (field.containsEntity(fleet)) return true;
        var entity=field.getEntity();
        if (field.getClass()!=DebrisFieldTerrainPlugin.class || entity.isInCurrentLocation() || !entity.isAlive()
                || entity.getContainingLocation()==null || entity.getContainingLocation()!=fleet.getContainingLocation()
                || field.getParams().source!=DebrisFieldTerrainPlugin.DebrisFieldSource.GEN
                || field.getExpander()==null || field.getExpander().getBrightness()!=0f
                || coop.fleet.CoopGuestMirrorHandle.allCurrent().values().stream().noneMatch(x->x==fleet)) return false;
        var p=field.getParams();
        if (!(p.bandWidthInEngine>0) || !Float.isFinite(p.bandWidthInEngine)
                || p.middleRadius!=p.bandWidthInEngine*.5f || !Float.isFinite(fleet.getRadius())
                || fleet.getRadius()<0 || !Float.isFinite(Misc.getDistance(entity.getLocation(),fleet.getLocation()))) return false;
        return new EnteredRing(field).containsEntity(fleet);
    }

    static boolean matchesDepletion(Cursor start, Cursor end, float base) {
        float fraction = base > 0f ? start.density / base * SalvageEntity.FIELD_SALVAGE_FRACTION_PER_ATTEMPT : 0f;
        float remaining = Math.max(0f, start.density - Math.max(SalvageEntity.FIELD_MIN_SALVAGE_MULT, fraction));
        return end.scavenged && end.density >= 0f && Math.abs(end.density - remaining) <= .00001f;
    }

    static Map<String,String> localTable(SectorAPI sector,String actor) {
        return CareerBoard.table(sector.getPersistentData(),"localDebris." + CareerBoard.hash(actor));
    }

    static Map<String,String> portableProofs(SectorAPI sector,String actor) {
        var saved=new LinkedHashMap<String,String>();
        localTable(sector,actor).forEach((key,value)->{
            var row=CoopJson.parseObject(value);
            if (Set.of("FINISH","DONE").contains(row.get("state")) && Cursor.read((String)row.get("cursor")).scavenged())
                saved.put(key,value);
        });
        return saved;
    }

    static Runnable restoreProofs(SectorAPI sector,String actor,Object raw) {
        var values=WreckLootReceipts.strings(raw);
        for (var entry:values.entrySet()) {
            var row=CoopJson.parseObject(entry.getValue());
            if (!Set.of("FINISH","DONE").contains(row.get("state")) || !entry.getKey().equals(new Field(
                    CareerBoard.word((String)row.get("location"),200),CareerBoard.word((String)row.get("field"),200),null).key())
                    || !UUID.fromString((String)row.get("nonce")).toString().equals(row.get("nonce"))
                    || !Cursor.read((String)row.get("cursor")).scavenged()) throw new IllegalArgumentException("Invalid debris outcome");
        }
        return ()->values.forEach((key,value)->{
            var input=CoopJson.parseObject(value);
            var local=localTable(sector,actor);
            var prior=row(local,key);
            // A portable cursor cannot overwrite an existing local record, particularly a pending debit.
            if (prior.isEmpty()) {
                input.put("state","FINISH");
                local.put(key,json(input));
            }
        });
    }

    private boolean archiveConfirms(String key,Map<String,Object> original) {
        String owner=(String)original.get("owner");
        var snapshot=coop.save.CoopGuestSnapshotStore.latest(owner);
        var manifest=coop.save.CoopGuestFleetImage.portableSalvage(snapshot);
        if (!(manifest.get("debris") instanceof Map<?,?> evidence) || !(evidence.get(key) instanceof String raw)) return false;
        var proof=CoopJson.parseObject(raw);
        if (!Set.of("FINISH","DONE").contains(proof.get("state")) || !Objects.equals(proof.get("location"),original.get("location"))
                || !Objects.equals(proof.get("field"),original.get("field")) || !Objects.equals(proof.get("nonce"),original.get("nonce"))
                || Cursor.read((String)proof.get("cursor")).seed()==Cursor.read((String)original.get("cursor")).seed()) return false;
        return "DONE".equals(authority(owner,null,request(proof,"FINISH")).get("decision"));
    }

    /** The native scavenged flag, density and seed can outlive an interrupted settlement message. */
    void reconcileAuthority() {
        for (var entry : List.copyOf(authorityRows.entrySet())) {
            var row = CoopJson.parseObject(entry.getValue());
            String state = (String) row.get("state");
            if (!Set.of("WRITING", "LEGACY").contains(state) && !("HELD".equals(state) && !row.containsKey("until"))) continue;
            var field = resolve(row);
            var pinned=originals.get(entry.getKey());
            if (field!=null && pinned!=null && field.plugin!=pinned) continue;
            var nativeField=pinned!=null?pinned:field==null?null:field.plugin;
            if (nativeField==null || nativeField.getEntity()==null) {
                try { archiveConfirms(entry.getKey(),row); }
                catch (RuntimeException malformed) { CoopLog.warn(getClass(),"Invalid archived debris outcome",malformed); }
                continue;
            }
            if (hasSpecial(nativeField)) continue;
            var before = Cursor.read((String) row.get("cursor"));
            var after = cursor(nativeField, false);
            if (!matchesDepletion(before, after, nativeField.getParams().baseDensity) || before.seed==after.seed) {
                try { archiveConfirms(entry.getKey(),row); }
                catch (RuntimeException malformed) { CoopLog.warn(getClass(),"Invalid archived debris outcome",malformed); }
                continue;
            }
            if (field!=null) applyCursor(field.plugin, after, true);
            row.put("state", "DONE");
            row.put("cursor", after.wire());
            authorityRows.put(entry.getKey(), json(row));
            originals.remove(entry.getKey());
        }
    }

    static Cursor cursor(DebrisFieldTerrainPlugin field, boolean seedIfMissing) {
        var terrain = field.getEntity();
        long seed = seedIfMissing ? Misc.getSalvageSeed(terrain, true) : terrain.getMemoryWithoutUpdate().getLong(MemFlags.SALVAGE_SEED);
        return new Cursor(field.getParams().density, seed, field.isScavenged());
    }

    // A density/seed update does not identify a special, its outcome or its
    // receipt. Only the matching special handler may remove the attachment.
    static boolean hasSpecial(DebrisFieldTerrainPlugin field) {
        return field.getEntity().getMemoryWithoutUpdate().contains(MemFlags.SALVAGE_SPECIAL_DATA);
    }

    static void applyCursor(DebrisFieldTerrainPlugin field, Cursor cursor, boolean settled) {
        var memory = field.getEntity().getMemoryWithoutUpdate();
        if (settled && !cursor.scavenged) return;
        if (hasSpecial(field)) throw new IllegalStateException("B16 special awaiting its own receipt");
        if(cursor.scavenged && Boolean.getBoolean("coop.cutAudit"))
            DebrisTransmitter.observe(com.fs.starfarer.api.Global.getSector(),"BEFORE_SCAVENGE");
        field.getParams().density = settled ? Math.min(field.getParams().density, cursor.density) : cursor.density;
        field.setScavenged(cursor.scavenged);
        memory.set(MemFlags.SALVAGE_SEED, cursor.seed);
        if (cursor.scavenged) {
            memory.set("$scavenged", true);
            if(Boolean.getBoolean("coop.cutAudit"))
                DebrisTransmitter.observe(com.fs.starfarer.api.Global.getSector(),"SCAVENGE_CURSOR");
        }
    }

    void execute(InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes, String option, Route route) {
        var field = dialogField(dialog);
        if (field == null) return;
        var local = row(localRows, field.key());
        String state = Objects.toString(local.get("state"), "");
        if ("RECONCILING".equals(state) || ("CHECKING_ACCIDENTS".equals(state) && !field.key().equals(checkingAccidents))) {
            if (CANCEL.equals(option)) dialog.dismiss();
            else DebrisReconciliation.explain(dialog,option," 原打捞事故仍待核查。");
            return;
        }
        if ("PERFORMING".equals(state)) {
            recoverPerforming(field, local, route);
            local = row(localRows, field.key());
            state = Objects.toString(local.get("state"), "");
        }
        if (Set.of("DONE", "FINISH", "PERFORMING").contains(state)) return;
        if (CANCEL.equals(option)) {
            if (Set.of("PENDING", "GRANTED", "ACCIDENTS", "STARTING", "CHECKING_ACCIDENTS", "AUTHORIZED").contains(state))
                settleLocal(field.key(), local, "CANCEL", route);
            dialog.dismiss();
            return;
        }
        if (state.isEmpty() || Set.of("DENIED", "CANCELLED").contains(state)) {
            if (!"salSalvage".equals(option)) return;
            local = new LinkedHashMap<>(field.wire());
            local.put("nonce", UUID.randomUUID().toString());
            local.put("operation", option);
            local.put("checkAccidents", "yes");
            local.put("state", "PENDING");
            localRows.put(field.key(), json(local));
        }
        if ("PENDING".equals(local.get("state"))) {
            var agreement = route.send(request(local, "CLAIM"));
            if (agreement != null) result(agreement);
            local = row(localRows, field.key());
        }
        state = Objects.toString(local.get("state"), "");
        if ("GRANTED".equals(state) || "ACCIDENTS".equals(state)) {
            if ("GRANTED".equals(state) && "salSalvage".equals(local.get("operation"))) local.put("checkAccidents", "yes");
            local.put("state", "STARTING");
            localRows.put(field.key(), json(local));
            state = "STARTING";
        }
        if ("STARTING".equals(state)) {
            var agreement = route.send(request(local, "BEGIN"));
            if (agreement != null) result(agreement);
            local = row(localRows, field.key());
            state = Objects.toString(local.get("state"), "");
        }
        if ("AUTHORIZED".equals(state) || "CHECKING_ACCIDENTS".equals(state)) {
            if (!eligible(sector.getPlayerFleet(), field.plugin) || hasSpecial(field.plugin)) {
                settleLocal(field.key(), local, "CANCEL", route);
                dialog.dismiss();
                return;
            }
            Cursor agreed = Cursor.read((String) local.get("cursor"));
            if (field.plugin.isScavenged()) return;
            applyCursor(field.plugin, agreed, false);
            BaseCommandPlugin.getEntityMemory(scopes).set(MemFlags.SALVAGE_SEED, agreed.seed());
            if ("yes".equals(local.get("checkAccidents"))) {
                if (!field.key().equals(checkingAccidents)) {
                    checkAccidents(field, local, dialog, scopes);
                    return;
                }
                if (!"salPerform".equals(option)) return;
                local.remove("checkAccidents");
                local.remove("beforeAccidents");
            }
            local.put("state", "PERFORMING");
            localRows.put(field.key(), json(local));
            boolean ok = false;
            var afterDisplay = new ArrayList<Runnable>(1);
            String nonce = (String) local.get("nonce");
            var watched = CoopRewardUiGuard.escrowLoot(dialog, null,
                    cargo -> WreckLootReceipts.capture(sector, localPlayer, field.key(), nonce, cargo), afterDisplay::add);
            try {
                ok = new SalvageEntity().execute("coopDebrisSalvage", watched, Misc.tokenize("performSalvage"), scopes);
            } catch (RuntimeException | LinkageError interrupted) {
                CoopLog.warn(SharedDebrisSalvage.class, "Native debris operation requires readback", interrupted);
            }
            recoverPerforming(field, local, route);
            boolean salvaged = ok && field.plugin.isScavenged();
            if (salvaged) FireBest.fire(null, dialog, scopes, "PostSalvagePerform");
            if (!afterDisplay.isEmpty()) {
                var ui = sector.getCampaignUI();
                if (ui != null) ui.addMessage("碎片场物资已保存，可在联机生涯情报逐项领取。");
                afterDisplay.forEach(Runnable::run);
            }
            if (salvaged) return;
            state = Objects.toString(row(localRows, field.key()).get("state"), "");
        }
        if ("TAKEN".equals(state) && !hasSpecial(field.plugin) && local.get("cursor") instanceof String wire) applyCursor(field.plugin, Cursor.read(wire), true);
        dialog.getOptionPanel().clearOptions();
        if (Set.of("PENDING", "GRANTED", "STARTING", "ACCIDENTS", "AUTHORIZED").contains(state))
            dialog.getOptionPanel().addOption("继续打捞碎片场", RETRY);
        dialog.getOptionPanel().addOption("离开碎片场", CANCEL);
        dialog.getTextPanel().addPara("PENDING".equals(state) ? "正在确认这处碎片场的打捞许可。" : "这处碎片场的状态已变化。");
    }

    private void checkAccidents(Field field, Map<String, Object> local, InteractionDialogAPI dialog, Map<String, MemoryAPI> scopes) {
        var cargo = sector.getPlayerFleet().getCargo();
        String before = cargo.getCrew() + ":" + Float.toHexString(cargo.getCommodityQuantity(Commodities.HEAVY_MACHINERY));
        if (local.get("beforeAccidents") instanceof String saved && !saved.equals(before)) {
            dialog.getTextPanel().addPara("上次事故扣料尚待核对，请核对原舰队库存。");
            dialog.getOptionPanel().clearOptions();
            dialog.getOptionPanel().addOption("离开碎片场", CANCEL);
            return;
        }
        local.put("beforeAccidents", before);
        local.put("state", "CHECKING_ACCIDENTS");
        localRows.put(field.key(), json(local));
        checkingAccidents = field.key();
        boolean completed = false;
        try {
            completed = new SalvageEntity().execute("coopDebrisAccidents", dialog, Misc.tokenize("checkAccidents"), scopes);
        } catch (RuntimeException | LinkageError interrupted) {
            CoopLog.warn(SharedDebrisSalvage.class, "Native debris accident requires readback", interrupted);
        } finally {
            checkingAccidents = null;
            var current = row(localRows, field.key());
            if (!completed && "CHECKING_ACCIDENTS".equals(current.get("state"))) {
                current.put("reviewFrom","CHECKING_ACCIDENTS");
                current.put("state","RECONCILING");
                current.put("operationId",current.get("nonce"));
                current.put("owner",localPlayer);
                current.put("missingEvidence","HOST_NATIVE_DEBRIS_RESULT");
                localRows.put(field.key(),json(current));
            }
            if (completed && "CHECKING_ACCIDENTS".equals(current.get("state"))) {
                current.remove("checkAccidents");
                current.remove("beforeAccidents");
                current.put("state", "AUTHORIZED");
                localRows.put(field.key(), json(current));
            }
            coop.save.CoopGuestFleetImage.recordCargoChange(sector, localPlayer);
        }
    }

    private void recoverPerforming(Field field, Map<String, Object> local, Route route) {
        var before = Cursor.read((String) local.get("cursor"));
        var current = cursor(field.plugin, false);
        if (before.seed() != current.seed() && matchesDepletion(before, current, field.plugin.getParams().baseDensity)) {
            local.put("cursor", current.wire());
            settleLocal(field.key(), local, "FINISH", route);
        } else {
            local.put("reviewFrom", "PERFORMING");
            local.put("state", "RECONCILING");
            localRows.put(field.key(), json(local));
        }
    }

    void flush(Route route) {
        var dialog = sector.getCampaignUI() == null ? null : sector.getCampaignUI().getCurrentInteractionDialog();
        var attached = dialogField(dialog);
        for (var entry : List.copyOf(localRows.entrySet())) {
            var local = CoopJson.parseObject(entry.getValue());
            String state = (String) local.get("state");
            if ("PERFORMING".equals(state)) {
                var field = resolve(local);
                if (field != null) recoverPerforming(field, local, route);
            } else if (Set.of("CANCEL", "FINISH").contains(state)) {
                settleLocal(entry.getKey(), local, state, route);
            } else if (Set.of("DONE", "DENIED", "TAKEN").contains(state)
                    && (attached == null || !entry.getKey().equals(attached.key()))) {
                localRows.remove(entry.getKey());
            } else if ((attached == null || !entry.getKey().equals(attached.key()))
                    && Set.of("PENDING", "GRANTED").contains(state)) {
                settleLocal(entry.getKey(), local, "CANCEL", route);
            }
        }
    }

    private void settleLocal(String key, Map<String, Object> row, String verb, Route route) {
        row.put("state", verb); localRows.put(key, json(row));
        var answer = route.send(request(row, verb));
        if (answer != null) result(answer);
    }

    void result(Map<String, Object> answer) {
        String key = new Field((String) answer.get("location"), (String) answer.get("field"), null).key();
        var local = row(localRows, key);
        if (local.isEmpty() || !Objects.equals(local.get("nonce"), answer.get("nonce"))) return;
        String status = (String) answer.get("decision");
        String own = (String) local.get("state");
        if ("RECONCILING".equals(own) || "CHECKING_ACCIDENTS".equals(own) || "PERFORMING".equals(own)) return;
        if ("CANCELLED".equals(status)) {
            if ("CANCEL".equals(own) && !local.containsKey("beforeAccidents")) localRows.remove(key);
            return;
        }
        if ("DONE".equals(status)) { local.put("state", "DONE"); localRows.put(key, json(local)); return; }
        boolean claim = "PENDING".equals(own) && Set.of("GRANTED", "DENIED", "TAKEN").contains(status);
        boolean begin = "STARTING".equals(own) && Set.of("AUTHORIZED", "DENIED", "TAKEN").contains(status);
        if (!claim && !begin) return;
        local.put("state", status);
        local.put("cursor", answer.get("cursor"));
        localRows.put(key, json(local));
    }

    List<Map<String, Object>> snapshots(LocationAPI location) {
        if (location == null || location.getTerrainCopy() == null) return List.of();
        var pages = new ArrayList<Map<String, Object>>();
        var rows = new ArrayList<Map<String, Object>>();
        for (var terrain : location.getTerrainCopy()) {
            if (!(terrain.getPlugin() instanceof DebrisFieldTerrainPlugin plugin) || !plugin.isScavenged() || !terrain.isAlive()) continue;
            Field field = new Field(CoopWorldIdentityRegistry.locationKey(location), CoopWorldIdentityRegistry.entityKey(terrain), plugin);
            if (field.id == null || field.id.isBlank()) continue;
            var update = new LinkedHashMap<>(field.wire());
            update.put("cursor", cursor(plugin, false).wire());
            rows.add(update);
            if (rows.size() == 128) {
                pages.add(Map.of("rows", List.copyOf(rows)));
                rows.clear();
            }
        }
        if (!rows.isEmpty()) pages.add(Map.of("rows", List.copyOf(rows)));
        return pages;
    }

    void applySnapshot(Map<String, Object> state) {
        if (!(state.get("rows") instanceof List<?> rows) || rows.size() > 128) return;
        for (var raw : rows) {
            var row = coop.compat.CoopNexCommandLedger.map(raw);
            var field = resolve(row);
            // The next SYNC resends both missing receipts and depleted fields.
            // A page can arrive before DONE. Keep its seed so DONE can verify it.
            if (field != null && !hasSpecial(field.plugin))
                applyCursor(field.plugin, Cursor.read((String) row.get("cursor")), true);
        }
    }

    private static Map<String, Object> request(Map<String, Object> local, String verb) {
        return Map.of("location", local.get("location"), "field", local.get("field"), "nonce", local.get("nonce"),
                "verb", verb, "cursor", "FINISH".equals(verb) ? local.get("cursor") : "");
    }

    static Map<String, Object> answer(Map<String, Object> request, String decision, String cursor) {
        return Map.of("location", request.get("location"), "field", request.get("field"), "nonce", request.get("nonce"),
                "decision", decision, "cursor", cursor);
    }

    private static Map<String, Object> row(Map<String, String> table, String key) {
        String raw = table.get(key);
        return raw == null ? new LinkedHashMap<>() : new LinkedHashMap<>(CoopJson.parseObject(raw));
    }
}
