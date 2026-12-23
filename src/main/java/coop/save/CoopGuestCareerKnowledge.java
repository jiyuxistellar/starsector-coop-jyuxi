package coop.save;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.impl.items.ShroudedSubstratePlugin;
import com.fs.starfarer.api.campaign.impl.items.WormholeScannerPlugin;
import java.util.*;
import java.util.function.*;

/** The recovering player keeps knowledge, contact history and character progress. */
final class CoopGuestCareerKnowledge {
    private CoopGuestCareerKnowledge() {}
    private record Book(String name,Set<String> known,Consumer<String> teach,Consumer<String> forget,Function<String,?> spec) {}
    private static List<Book> books(SectorAPI sector) {
        var f=Objects.requireNonNull(sector.getPlayerFaction());var c=Objects.requireNonNull(sector.getCharacterData());
        var s=Global.getSettings();
        return List.of(new Book("ships",f.getKnownShips(),id->f.addKnownShip(id,false),f::removeKnownShip,s::getHullSpec),
                new Book("weapons",f.getKnownWeapons(),id->f.addKnownWeapon(id,false),f::removeKnownWeapon,s::getWeaponSpec),
                new Book("wings",f.getKnownFighters(),id->f.addKnownFighter(id,false),f::removeKnownFighter,s::getFighterWingSpec),
                new Book("industries",f.getKnownIndustries(),f::addKnownIndustry,f::removeKnownIndustry,s::getIndustrySpec),
                new Book("factionMods",f.getKnownHullMods(),f::addKnownHullMod,f::removeKnownHullMod,s::getHullModSpec),
                new Book("personalMods",c.getHullMods(),c::addHullMod,c::removeHullMod,s::getHullModSpec));
    }
    static Map<String,Object> capture(SectorAPI sector) {
        var result=new TreeMap<String,Object>();
        for(var b:books(sector))result.put(b.name(),b.known().stream().sorted().toList());
        result.put("contacts", CoopContactArchive.capture(sector));
        var stats = sector.getPlayerStats();
        if (stats != null && stats.getLevel() > 0) result.put("progress", CoopPersonalProgress.capture(stats));
        boolean nex = hasNexCareerD();
        if (nex) result.put("prismPoints",capturePrismBalance(sector.getPersistentData()));
        var accounts=CoopPersonalOpeningAccounts.capture(sector);
        if(!accounts.isEmpty())result.put("openingAccounts",accounts);
        var report=coop.career.CoopGalatiaReport.capture(sector);
        if(!report.isEmpty())result.put("openingReport",report);
        if (nex) {
            var background = NexOpeningBackground.capture(sector);
            if (!background.isEmpty()) result.put("nexBackground", background);
            var milestones=NexMilestoneArchive.capture(sector);
            if (!milestones.isEmpty()) result.put("nexMilestones",milestones);
            var mercenaries=NexMercenaryArchive.capture(sector);
            if (!mercenaries.isEmpty()) result.put("nexMercenaries",mercenaries);
        }
        var itemKnowledge = captureItemKnowledge(sector);
        if (!itemKnowledge.isEmpty()) result.put("itemKnowledge", itemKnowledge);
        return result;
    }

    static Map<String, String> captureItemKnowledge(SectorAPI sector) {
        var player = sector.getPlayerMemoryWithoutUpdate();
        var sectorMemory = sector.getMemoryWithoutUpdate();
        if (player == null || sectorMemory == null) return Map.of();
        return Map.of("dwellerWeaponManufacture", Boolean.toString(player.getBoolean(ShroudedSubstratePlugin.PLAYER_CAN_MAKE_WEAPONS)),
                "wormholeScanner", Boolean.toString(sectorMemory.getBoolean(WormholeScannerPlugin.PLAYER_CAN_USE_WORMHOLES)));
    }

    static void applyItemKnowledge(SectorAPI sector, Object archived, boolean undo) {
        if (!(archived instanceof Map<?, ?> flags)
                || !booleanText(flags.get("dwellerWeaponManufacture")) || !booleanText(flags.get("wormholeScanner")))
            throw new IllegalArgumentException("特殊物品解锁记录无效");
        var player = Objects.requireNonNull(sector.getPlayerMemoryWithoutUpdate());
        var sectorMemory = Objects.requireNonNull(sector.getMemoryWithoutUpdate());
        setLearned(player, ShroudedSubstratePlugin.PLAYER_CAN_MAKE_WEAPONS, "true".equals(flags.get("dwellerWeaponManufacture")), undo);
        setLearned(sectorMemory, WormholeScannerPlugin.PLAYER_CAN_USE_WORMHOLES, "true".equals(flags.get("wormholeScanner")), undo);
    }

    private static boolean booleanText(Object value) { return "true".equals(value) || "false".equals(value); }

    private static void setLearned(com.fs.starfarer.api.campaign.rules.MemoryAPI memory, String flag,
                                   boolean learned, boolean undo) {
        if (learned) memory.set(flag, true);
        else if (undo) memory.unset(flag);
        if ((learned || undo) && memory.getBoolean(flag) != learned)
            throw new IllegalStateException("特殊物品解锁回读不一致");
    }
    private static final String PRISM_POINTS = com.fs.starfarer.api.impl.campaign.rulecmd.Nex_BlueprintSwap.POINTS_KEY;
    static boolean hasNexCareerD() {
        var settings=Global.getSettings();
        if(settings==null || settings.getModManager()==null)return false;
        var mods=coop.compat.CoopNexerelinCompat.inspect(settings.getModManager());
        return mods.enabled() && mods.dependenciesPresent() && "0.12.2d".equals(coop.config.CoopNexVersions.identity(mods.nexerelin().version()));
    }
    static String capturePrismBalance(Map<String,Object> save) {
        if (!save.containsKey(PRISM_POINTS)) return "";
        Object value=save.get(PRISM_POINTS);
        if (!(value instanceof Float points) || !Float.isFinite(points) || points<0)
            throw new IllegalStateException("棱镜蓝图点数不可读取");
        return Float.toString(points);
    }
    static void restorePrismBalance(Map<String,Object> save,Object archived) {
        if (!(archived instanceof String text) || text.length()>32) throw new IllegalArgumentException("棱镜归档余额无效");
        if (text.isEmpty()) save.remove(PRISM_POINTS);
        else {
            float points=Float.parseFloat(text);
            if (!Float.isFinite(points) || points<0 || !Float.toString(points).equals(text)) throw new IllegalArgumentException("棱镜点数无效");
            save.put(PRISM_POINTS,points);
        }
        if (!text.equals(capturePrismBalance(save))) throw new IllegalStateException("棱镜点数回读不一致");
    }
    /** Keep newer consumable career records while recovering independent knowledge from the archive. */
    static void mergeAfterAssetConflict(Map<String,Object> archived,Map<String,Object> current) {
        if (archived.get("contacts") instanceof Map<?,?> old && current.get("contacts") instanceof Map<?,?> live) {
            var contacts=new LinkedHashMap<Object,Object>(old);
            contacts.putAll(live);
            archived.put("contacts",contacts);
        }
        if (current.get("progress") instanceof Map<?,?> live && archived.get("progress") instanceof Map<?,?> old)
            archived.put("progress",CoopPersonalProgress.withoutRewinding(old,live,Global.getSettings()::getSkillSpec));
        // These fields can contain a payment, spent balance, or active contract tied to current custody.
        for (String field:List.of("prismPoints","openingAccounts","nexBackground","nexMercenaries"))
            archived.remove(field);
        if (current.get("nexMilestones") instanceof Map<?,?> live && archived.get("nexMilestones") instanceof Map<?,?> old)
            archived.put("nexMilestones",NexMilestoneArchive.merge(old,live));
    }

    static Runnable prepareProgressRestore(SectorAPI sector, String owner,
                                           Map<String,Object> career, Map<String,Object> current,
                                           CoopAssetRevision.Revision incoming) {
        if (!(career.get("progress") instanceof Map<?,?> archived)
                || !(current.get("progress") instanceof Map<?,?> live)) return () -> { };
        var save = sector.getPersistentData();
        var revision = CoopAssetRevision.PROGRESS.current(save, owner);
        boolean keepLocal = revision != null && (!revision.describes(live) || incoming == null || !incoming.follows(revision));
        if (keepLocal) {
            career.put("progress", CoopPersonalProgress.keepWithPermanent(live, archived, Global.getSettings()::getSkillSpec));
        } else if (revision == null && incoming == null && CoopPersonalProgress.started(live)) {
            career.put("progress", CoopPersonalProgress.withoutRewinding(archived, live, Global.getSettings()::getSkillSpec));
        }
        boolean adopt = !keepLocal && incoming != null && incoming.describes(career.get("progress"));
        return () -> {
            if (adopt) CoopAssetRevision.PROGRESS.install(save, owner, incoming);
            CoopAssetRevision.PROGRESS.record(save, owner, CoopPersonalProgress.capture(sector.getPlayerStats()), false);
        };
    }

    static void apply(SectorAPI sector,Map<String,Object> record,String owner,boolean undo) {
        for(var b:books(sector)) {
            if(!(record.get(b.name()) instanceof List<?> ids) || ids.size()>16000)throw new IllegalArgumentException("图纸归档字段无效");
            var wanted=new LinkedHashSet<String>();
            for(Object token:ids){
                if(!(token instanceof String id) || id.isBlank() || id.length()>200 || !wanted.add(id))
                    throw new IllegalArgumentException("图纸编号无效");
                if(!b.known().contains(id)){Objects.requireNonNull(b.spec().apply(id));b.teach().accept(id);}
            }
            if(undo)for(String id:Set.copyOf(b.known()))if(!wanted.contains(id))b.forget().accept(id);
        }
        CoopContactArchive.restore(sector, record.get("contacts"), undo);
        if (record.containsKey("progress")) {
            if (!(record.get("progress") instanceof Map<?,?> progress) || sector.getPlayerStats() == null)
                throw new IllegalArgumentException("无法恢复个人角色进度");
            CoopPersonalProgress.restore(sector.getPlayerStats(), progress, Global.getSettings()::getSkillSpec, undo);
        }
        if (record.containsKey("prismPoints")) {
            if (!hasNexCareerD()) throw new IllegalStateException("个人归档包含争霸 D 棱镜余额");
            restorePrismBalance(sector.getPersistentData(),record.get("prismPoints"));
        }
        if (record.containsKey("nexBackground")) {
            if (!hasNexCareerD()) throw new IllegalStateException("个人归档包含争霸 D 出身");
            NexOpeningBackground.restore(sector, record.get("nexBackground"), undo);
        } else if (undo && hasNexCareerD()) NexOpeningBackground.revertNewBackground(sector, record);
        if(record.get("openingAccounts") instanceof Map<?,?> accounts)CoopPersonalOpeningAccounts.apply(sector,accounts,undo);
        if(record.containsKey("openingReport") || undo)
            coop.career.CoopGalatiaReport.restore(sector,record.get("openingReport"),owner,undo);
        if (record.containsKey("nexMilestones")) {
            if (!hasNexCareerD()) throw new IllegalStateException("个人归档包含争霸 D 里程碑");
            NexMilestoneArchive.restore(sector,record.get("nexMilestones"));
        }
        if (record.containsKey("nexMercenaries") || undo && hasNexCareerD()) {
            if (!hasNexCareerD()) throw new IllegalStateException("个人归档包含争霸 D 佣兵合同");
            NexMercenaryArchive.restore(sector,record.get("nexMercenaries"),owner,undo);
        }
        if (record.containsKey("itemKnowledge")) applyItemKnowledge(sector, record.get("itemKnowledge"), undo);
        var now=capture(sector);
        for(var b:books(sector))if(!((List<?>)now.get(b.name())).containsAll((List<?>)record.get(b.name())))
            throw new IllegalStateException("图纸回读不一致");
    }
}
