package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import coop.config.CoopNexWorldgenData;
import coop.config.CoopOptionsStore;
import coop.net.CoopConnectionRole;
import coop.net.CoopNetStartupConfig;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.HashSet;

/** Applies invitation settings at the native Nex menu boundary, before world generation. */
public final class CoopNexSetupImport {
    private CoopNexSetupImport() { }

    public static boolean applyInvitation(InteractionDialogAPI dialog,MemoryAPI memory) throws ReflectiveOperationException {
        if(CoopNetStartupConfig.fromSystemProperties().role()!=CoopConnectionRole.GUEST)return false;
        CoopOptionsStore options=CoopOptionsStore.system();
        String raw=options.rawOneShot(CoopNexWorldgenData.OPTION);
        if(raw.isBlank())return false;
        String identity=CoopNexWorldgenData.identity(options.rawOneShot(coop.config.CoopOptionsRegistry.NEW_GAME_SEED),
                options.rawOneShot(coop.config.CoopOptionsRegistry.SECTOR_SIZE),options.rawOneShot(coop.config.CoopOptionsRegistry.SECTOR_AGE),
                options.rawOneShot(coop.config.CoopOptionsRegistry.EXPECTED_CAMPAIGN_ID));
        if(!identity.equals(options.rawOneShot(CoopNexWorldgenData.IDENTITY_OPTION)))throw new IllegalArgumentException("邀请的世界设置已经改变，请重新导入邀请");
        CoopNexWorldgenData wanted=CoopNexWorldgenData.decode(raw);
        var status=CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
        if(!status.enabled()||!CoopNexWorldgenProfile.supportsCreationVersion(status.nexerelin().version())){
            throw new IllegalArgumentException("邀请需要势力争霸 0.12.2c 或 0.12.2d");
        }
        ClassLoader loader=CoopNexerelinCompat.scriptClassLoader();
        Class<?> type=Class.forName("exerelin.campaign.ExerelinSetupData",false,loader);
        Object setup=CoopNexPublicAccess.invoke(type,"getInstance");
        validateGenerationLimits(wanted);
        String scenario=(String)wanted.fields().get("startScenario");
        String requested=scenario.equals("<unset>")?null:scenario;
        Class<?> manager=Class.forName("exerelin.world.scenarios.ScenarioManager",false,loader);
        if(requested!=null){
            Object definition=CoopNexPublicAccess.invoke(manager,"getScenarioDef",requested);
            if(definition==null)throw new IllegalArgumentException("本机缺少邀请中的开局场景");
            String required=(String)CoopNexPublicAccess.field(definition,"requiredModId");
            if(required!=null&&!required.isBlank()&&!Global.getSettings().getModManager().isModEnabled(required)){
                throw new IllegalArgumentException("本机缺少开局场景依赖的模组");
            }
            if(Boolean.TRUE.equals(CoopNexPublicAccess.field(definition,"randomSectorOnly"))&&wanted.fields().get("corvusMode").equals(1L)){
                throw new IllegalArgumentException("该开局场景需要随机星域");
            }
        }
        Class<?> defaults=Class.forName("com.fs.starfarer.api.impl.campaign.rulecmd.newgame.NGCGetExerelinDefaults",false,loader);
        Class<?> scenarios=Class.forName("com.fs.starfarer.api.impl.campaign.rulecmd.newgame.Nex_NGCCustomScenario",false,loader);
        Class<?> config=Class.forName("exerelin.utilities.NexConfig",false,loader);
        Set<String> factions=new HashSet<>();
        for(Object id:(List<?>)CoopNexPublicAccess.invoke(config,"getFactions",false,false,false))factions.add((String)id);
        factions.add("independent");
        for(Object id:((Map<?,?>)CoopNexPublicAccess.field(setup,"factions")).keySet())factions.add((String)id);
        apply(setup,CoopNexWorldgenProfile.questEntries(),wanted,factions,new MenuActions(){
            public void selectScenario(String id) throws ReflectiveOperationException {
                CoopNexPublicAccess.invoke(scenarios,"selectScenario",dialog,memory,id);
            }
            public void refresh() throws ReflectiveOperationException {
                CoopNexPublicAccess.invoke(defaults,"loadMemoryKeysAndMisc",memory);
                CoopNexPublicAccess.invoke(scenarios,"setMenuOptionText",memory);
            }
        });
        return true;
    }

    private static void validateGenerationLimits(CoopNexWorldgenData data){
        if(data.fields().get("corvusMode").equals(0L)){
            for(String key:List.of("numSystems","numPlanets","numStations")){
                String setting=switch(key){
                    case "numSystems" -> "nex_randomSector_maxSystems";
                    case "numPlanets" -> "nex_randomSector_maxPlanets";
                    default -> "nex_randomSector_maxStations";
                };
                long count=(Long)data.fields().get(key);
                if(count<1||count>Global.getSettings().getInt(setting))throw new IllegalArgumentException("邀请中的"+CoopNexWorldgenData.label(key)+"超出本机生成范围");
            }
        }
    }

    interface MenuActions {
        void selectScenario(String id) throws ReflectiveOperationException;
        void refresh() throws ReflectiveOperationException;
    }

    /** Validate all local fields and quests before invoking native selection or refresh callbacks. */
    static void apply(Object setup,List<?> chains,CoopNexWorldgenData wanted,Set<String> factionIds,MenuActions menu) throws ReflectiveOperationException {
        Map<String,Object> before=new LinkedHashMap<>(),after=new LinkedHashMap<>();
        if(!factionIds.containsAll(((Map<?,?>)wanted.fields().get("factions")).keySet())){
            throw new IllegalArgumentException("本机缺少邀请中的势力");
        }
        for(String field:CoopNexWorldgenData.FIELDS){
            Object value=CoopNexPublicAccess.field(setup,field);
            before.put(field,value instanceof Map<?,?> map?new LinkedHashMap<>(map):value);
        }
        for(var entry:wanted.effectiveFields().entrySet()){
            Object old=CoopNexPublicAccess.field(setup,entry.getKey());
            after.put(entry.getKey(),nativeValue(old,entry.getValue()));
        }
        Map<Object,Boolean> questBefore=new LinkedHashMap<>(),questAfter=new LinkedHashMap<>();
        if(wanted.questsRecorded()){
            Map<String,Object> local=new LinkedHashMap<>();
            for(Object chain:chains){
                String id=(String)CoopNexPublicAccess.field(chain,"id");
                if(local.put(id,chain)!=null)throw new IllegalArgumentException("本机剧情链重复");
            }
            if(!local.keySet().equals(wanted.quests().keySet()))throw new IllegalArgumentException("本机剧情链与邀请不同");
            for(var chain:local.entrySet()){
                Map<String,?> flags=(Map<String,?>)wanted.quests().get(chain.getKey());
                Map<String,Object> quests=new LinkedHashMap<>();
                for(Object quest:(List<?>)CoopNexPublicAccess.field(chain.getValue(),"quests")){
                    String id=(String)CoopNexPublicAccess.field(quest,"id");
                    if(quests.put(id,quest)!=null)throw new IllegalArgumentException("本机剧情项重复");
                }
                if(!quests.keySet().equals(flags.keySet()))throw new IllegalArgumentException("本机剧情项与邀请不同");
                for(var quest:quests.entrySet()){
                    questBefore.put(quest.getValue(),(Boolean)CoopNexPublicAccess.field(quest.getValue(),"isEnabled"));
                    questAfter.put(quest.getValue(),flags.get(quest.getKey()).equals(1L));
                }
            }
        }
        try{
            if(!Objects.equals(before.get("startScenario"),after.get("startScenario"))){
                CoopNexPublicAccess.setField(setup,"corvusMode",after.get("corvusMode"));
                menu.selectScenario((String)after.get("startScenario"));
            }
            for(var entry:after.entrySet())CoopNexPublicAccess.setField(setup,entry.getKey(),entry.getValue());
            setQuests(questAfter);
            for(var entry:after.entrySet()){
                if(!Objects.equals(entry.getValue(),CoopNexPublicAccess.field(setup,entry.getKey())))throw new IllegalStateException("Nex 参数未应用");
            }
            menu.refresh();
        }catch(ReflectiveOperationException|RuntimeException|LinkageError failure){
            try{
                for(var entry:before.entrySet())CoopNexPublicAccess.setField(setup,entry.getKey(),entry.getValue());
                setQuests(questBefore);
                menu.refresh();
            }catch(ReflectiveOperationException|RuntimeException|LinkageError restore){failure.addSuppressed(restore);}
            throw failure;
        }
    }

    private static void setQuests(Map<Object,Boolean> values) throws ReflectiveOperationException {
        for(boolean enabled:List.of(false,true)){
            for(var entry:values.entrySet()){
                if(entry.getValue()==enabled&&!entry.getValue().equals(CoopNexPublicAccess.field(entry.getKey(),"isEnabled"))){
                    CoopNexPublicAccess.invoke(entry.getKey(),"setEnabled",enabled);
                }
            }
        }
        for(var entry:values.entrySet()){
            if(!entry.getValue().equals(CoopNexPublicAccess.field(entry.getKey(),"isEnabled")))throw new IllegalStateException("Nex 剧情依赖与邀请不同");
        }
    }

    @SuppressWarnings({"unchecked","rawtypes"})
    private static Object nativeValue(Object current,Object value){
        if(current instanceof Boolean)return value.equals(1L);
        if(current instanceof Integer)return Math.toIntExact((Long)value);
        if(current instanceof Enum<?> option)return Enum.valueOf(option.getDeclaringClass(),(String)value);
        if(current instanceof Map<?,?> local){
            Map<String,?> flags=(Map<String,?>)value;
            Map<String,Boolean> result=new LinkedHashMap<>();
            flags.forEach((key,flag)->result.put(key,flag.equals(1L)));
            return result;
        }
        return value.equals("<unset>")?null:value;
    }
}
