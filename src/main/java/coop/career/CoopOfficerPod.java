package coop.career;

import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.rulecmd.BaseCommandPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.SalvageSpecialInteraction.SalvageSpecialDialogPlugin;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.CryopodOfficerGen;
import com.fs.starfarer.api.impl.campaign.rulecmd.salvage.special.SleeperPodsSpecial;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import coop.seed.CoopWorldIdentity;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import static coop.compat.CoopNexCommandLedger.json;

/** Opens the original officer pod only after the authority assigns this site to one player. */
final class CoopOfficerPod extends SleeperPodsSpecial {
    private static final String SEED_KEY = "podSeed.";
    private final SectorAPI sector;
    private final String player, site, officer;
    private final SleeperPodsSpecialData original;
    private final SharedWreckSalvage.Route route;
    private final BooleanSupplier ready;

    private CoopOfficerPod(SectorAPI sector,String player,String site,SleeperPodsSpecialData original,SharedWreckSalvage.Route route,BooleanSupplier ready) {
        this.sector=sector;this.player=player;this.site=site;this.original=original;this.officer=original.officer.getId();
        this.route=route;this.ready=ready;
    }

    static String key(SectorAPI sector,SectorEntityToken target) {
        if(sector==null || target==null || !target.isAlive() || target.getContainingLocation()==null
                || target.getMemoryWithoutUpdate()==null || officerPod(Misc.getSalvageSpecial(target))==null)return null;
        var location = target.getContainingLocation();
        String stable = null;
        try {
            String key=CoopWorldIdentityRegistry.entityKey(target);
            if (key != null && !key.isBlank() && key.length() <= 200 && CoopWorldIdentityRegistry.resolveEntity(sector,key) == target)
                stable = key;
        } catch(IllegalArgumentException unavailable) { /* A runtime salvage site can lack an indexed address. */ }
        if (CoopWorldIdentity.reserved(stable) || stable != null && oldReceipt(sector, stable)) return stable;
        String seed = seedKey(location, target);
        return seed != null && seededPod(location, seed) == target ? seed : stable;
    }

    private static boolean oldReceipt(SectorAPI sector, String key) {
        var save = sector.getPersistentData();
        if (save == null) return false;
        if (CareerBoard.table(save, "officerPodOperations").containsKey(key)) return true;
        String actor = CoopCareerIntel.activeLocalPlayer(sector);
        return actor != null && SharedWreckSalvage.local(sector, actor).containsKey("pod|" + key);
    }

    private static String seedKey(LocationAPI location, SectorEntityToken target) {
        var memory = target.getMemoryWithoutUpdate();
        if (memory == null || !(memory.get(MemFlags.SALVAGE_SEED) instanceof Long seed) || seed == 0
                || target.getCustomEntityType() == null || officerPod(Misc.getSalvageSpecial(target)) == null) return null;
        try {
            String system = CoopWorldIdentityRegistry.locationKey(location);
            if (system == null || system.isBlank()) return null;
            return SEED_KEY + CareerBoard.hash(json(java.util.List.of(system, target.getCustomEntityType(), seed)));
        } catch (IllegalArgumentException unavailable) { return null; }
    }

    private static SectorEntityToken seededPod(LocationAPI location, String key) {
        var entities = location == null ? null : location.getAllEntities();
        if (entities == null) return null;
        SectorEntityToken found = null;
        for (var entity : entities) {
            if (entity == null || !entity.isAlive() || entity.getContainingLocation() != location
                    || !key.equals(seedKey(location, entity))) continue;
            if (found != null && found != entity) return null;
            found = entity;
        }
        return found;
    }

    static SectorEntityToken resolve(SectorAPI sector, LocationAPI location, String key) {
        return key.startsWith(SEED_KEY) ? seededPod(location, key) : CoopWorldIdentityRegistry.resolveEntity(sector, key);
    }

    private static SleeperPodsSpecialData officerPod(Object data) {
        if(!(data instanceof SleeperPodsSpecialData pod) || data.getClass()!=SleeperPodsSpecialData.class
                || pod.type!=SleeperSpecialType.OFFICER || pod.officer==null || pod.officer.getId()==null
                || pod.officer.getId().isBlank() || pod.min!=1 || pod.max!=1)return null;
        return pod;
    }

    static String officerId(SectorEntityToken target) {
        var pod=target==null?null:officerPod(Misc.getSalvageSpecial(target));
        return pod==null?null:pod.officer.getId();
    }

    static boolean available(SectorAPI sector,InteractionDialogAPI dialog,Map<String,MemoryAPI> scopes,String player,
                             SharedWreckSalvage.Route route,BooleanSupplier ready,boolean open) {
        var target=dialog==null?null:dialog.getInteractionTarget();
        String key=key(sector,target);
        if(key==null || scopes==null)return false;
        var memory=BaseCommandPlugin.getEntityMemory(scopes);
        var pod=memory==null?null:officerPod(memory.get(MemFlags.SALVAGE_SPECIAL_DATA));
        if(pod==null || pod!=Misc.getSalvageSpecial(target))return false;
        if(open) {
            var special=new CoopOfficerPod(sector,player,key,pod,route,ready);
            var plugin=new SalvageSpecialDialogPlugin(dialog.getPlugin(),special,pod,scopes);
            dialog.setPlugin(plugin);plugin.init(dialog);
        }
        return true;
    }

    @Override public void optionSelected(String label,Object input) {
        if(!OPEN.equals(input) && !NOT_NOW.equals(input))return;
        var rows=SharedWreckSalvage.local(sector,player);
        String rowKey="pod|"+site,raw=rows.get(rowKey);
        var row=raw==null?new LinkedHashMap<String,Object>():new LinkedHashMap<>(CoopJson.parseObject(raw));
        String state=(String)row.get("state");
        if(NOT_NOW.equals(input)) {
            if(java.util.Set.of("PENDING","GRANTED","STARTING","AUTHORIZED").contains(java.util.Objects.toString(state,""))) {
                save(rows,rowKey,row,"CANCELLED");
                SharedWreckSalvage.settle(sector,player,SharedWreckSalvage.Attempt.read(row),"CANCEL",route);
            }
            super.optionSelected(label,input);return;
        }
        if(!ready.getAsBoolean()){hint("联机状态已变化，请重连后再开启休眠舱。");return;}
        if(!row.isEmpty() && !officer.equals(row.get("officer"))){hint("原休眠舱的军官记录已经变化。");return;}
        if(row.isEmpty() || "DENIED".equals(state) || "CANCELLED".equals(state)) {
            var attempt=new SharedWreckSalvage.Attempt(site,UUID.randomUUID().toString(),SharedWreckSalvage.OFFICER_POD);
            row.putAll(attempt.wire());row.put("officer",officer);state=save(rows,rowKey,row,"PENDING");
        }
        var attempt=SharedWreckSalvage.Attempt.read(row);
        state=SharedWreckSalvage.authorize(rows,row,attempt,route);
        if("TAKEN".equals(state) || "DONE".equals(state)) {
            finish("这座休眠舱的军官已被救出。");return;
        }
        if("AUTHORIZED".equals(state)) {
            if(Misc.getSalvageSpecial(dialog.getInteractionTarget())!=original || !SharedWreckSalvage.eligible(sector,sector.getPlayerFleet(),attempt)) {
                save(rows,rowKey,row,"CANCELLED");SharedWreckSalvage.settle(sector,player,attempt,"CANCEL",route);
                hint("原休眠舱或舰队位置已变化。");return;
            }
            if(hasOfficer()) {
                save(rows,rowKey,row,"CANCELLED");SharedWreckSalvage.settle(sector,player,attempt,"CANCEL",route);
                hint("已有相同编号的军官，原休眠舱仍保留。");return;
            }
            row.put("readback","yes");
            row.put("exceptionalBefore", CryopodOfficerGen.getNumExceptionalCreated());
            save(rows,rowKey,row,"APPLYING");
            try {
                super.optionSelected(label,input);
            } catch (RuntimeException | LinkageError interrupted) {
                coop.util.CoopLog.warn(CoopOfficerPod.class,"Native sleeper-pod result requires roster readback",interrupted);
            }
            state="APPLYING";
        }
        if("APPLYING".equals(state) && hasOfficer()) {
            finishExceptionalCount(sector, row);
            save(rows,rowKey,row,"DONE");SharedWreckSalvage.settle(sector,player,attempt,"DONE",route);
            if(!isDone())finish("原休眠舱军官已加入本人舰队。");
            return;
        }
        hint(switch(state){
            case "PENDING", "STARTING", "GRANTED", "AUTHORIZED" -> "等待房主确认，收到回执后继续开启休眠舱。";
            case "APPLYING" -> "等待核对原休眠舱军官的入队记录。";
            default -> "休眠舱由其他玩家处理，或当前不在有效范围。";
        });
    }

    private static String save(Map<String,String> rows,String key,Map<String,Object> row,String state) {
        row.put("state",state);rows.put(key,json(row));return state;
    }

    private boolean hasOfficer() {
        return hasOfficer(sector, officer);
    }

    static void finishExceptionalCount(SectorAPI sector, Map<String, Object> row) {
        if (!(row.get("exceptionalBefore") instanceof Number before)) return;
        var memory = sector.getMemoryWithoutUpdate();
        String key = CryopodOfficerGen.EXCEPTIONAL_OFFICERS_CREATED_KEY;
        if (memory != null && memory.getInt(key) == before.intValue()) memory.set(key, before.intValue() + 1);
    }

    static boolean hasOfficer(SectorAPI sector, String officer) {
        var fleet = sector.getPlayerFleet();
        return fleet != null && fleet.getFleetData() != null && fleet.getFleetData().getOfficersCopy()
                .stream().anyMatch(entry -> entry.getPerson() != null && officer.equals(entry.getPerson().getId()));
    }

    private void finish(String message) {
        addText(message);setDone(true);setShowAgain(false);
    }

    private void hint(String message) {
        addText(message);options.clearOptions();options.addOption("继续开启休眠舱",OPEN);options.addOption("暂不开启",NOT_NOW);
    }
}
