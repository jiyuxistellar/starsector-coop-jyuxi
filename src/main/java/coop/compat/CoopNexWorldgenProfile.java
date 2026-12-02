package coop.compat;

import coop.config.CoopNexVersions;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import coop.net.CoopJson;
import coop.util.CoopLog;
import coop.config.CoopNexWorldgenData;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;
import java.util.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** Captures shared world creation settings once; never substitutes current menu choices for an old save. */
public final class CoopNexWorldgenProfile {
    public static final String KEY="coop.nex.creationProfile.v1",CHECKSUM_KEY="coop-nex-worldgen-v1";
    public static final String PROFILE_KEY="coop.nex.creationProfile.v2";
    public static final String EXPORT_FILE="coop_nex_worldgen.json";
    private static final String QUEST_PREFERENCES_FILE="nex_questSkip";
    public static final List<String> FIELDS=List.of("numSystems","numPlanets","numStations","maxPlanetsPerSystem","maxMarketsPerSystem","randomColonies","randomColoniesMaxSize","procGenColonySizeOffset","factions","corvusMode","respawnFactions","onlyRespawnStartingFactions","randomStartRelationships","randomStartRelationshipsPirate","startRelationsMode","applyStartRelationsModeToPirates","homeworldPickMode","homeworldAllowNeighbors","easyMode","hardMode","prismMarketPresent","randomAntiochEnabled","useFactionWeights","randomFactionWeights","skipStory","startScenario");
    private CoopNexWorldgenProfile() { }
    /** Creation APIs audited in the actual C and D release JARs. All adapted campaign domains share this version contract. */
    static boolean supportsCreationVersion(String version) {
        return CoopNexVersions.supports(version);
    }
    public static Object normalize(Object v){
        if(v==null)return "<unset>";if(v instanceof Boolean b)return b?1L:0L;
        if(v instanceof Integer i)return i.longValue();if(v instanceof Long||v instanceof String)return v;
        if(v instanceof Enum<?> e)return e.name();
        if(v instanceof Map<?,?> map){if(map.size()>256)throw new IllegalArgumentException("too many factions");Map<String,Object> result=new TreeMap<>();for(var e:map.entrySet())result.put((String)e.getKey(),normalize(e.getValue()));return result;}
        throw new IllegalArgumentException("unsupported creation field "+v.getClass());
    }
    public static String canonical(Map<String,Object> fields){Map<String,Object> result=new TreeMap<>();for(String f:FIELDS){if(!fields.containsKey(f))throw new IllegalArgumentException("missing creation field "+f);result.put(f,normalize(fields.get(f)));}return CoopNexCommandLedger.json(result);}
    public static void captureNewCampaign(){
        try {
            SectorAPI sector=Global.getSector();
            if(sector==null||sector.getPersistentData().containsKey(KEY)||sector.getPersistentData().containsKey(PROFILE_KEY))return;
            var status=CoopNexerelinCompat.inspect(Global.getSettings().getModManager());
            if(!status.enabled()||!supportsCreationVersion(status.nexerelin().version()))return;
            Class<?> type=Class.forName("exerelin.campaign.ExerelinSetupData",false,CoopNexerelinCompat.scriptClassLoader());
            Object setup=CoopNexPublicAccess.invoke(type,"getInstance");Map<String,Object> fields=new TreeMap<>();
            for(String f:FIELDS)fields.put(f,CoopNexPublicAccess.field(setup,f));
            String legacy=canonical(fields);
            Map<String,Object> normalized=CoopJson.parseObject(legacy);
            String profile=new CoopNexWorldgenData(normalized,captureQuests(),true).json();
            sector.getPersistentData().put(KEY,legacy);
            sector.getPersistentData().put(PROFILE_KEY,profile);
        }catch(Exception|LinkageError ex){
            if(Global.getSector()!=null)Global.getSector().getPersistentData().put(PROFILE_KEY,CoopNexWorldgenData.INVALID);
            CoopLog.warn(CoopNexWorldgenProfile.class,"Nex world creation profile unavailable",ex);
        }
    }

    /** RC8 reads a missing common file as an empty string, which Nex treats as invalid JSON. */
    public static void prepareQuestSkipPreferences(SettingsAPI settings) {
        if(settings==null)return;
        try {
            var status=CoopNexerelinCompat.inspect(settings.getModManager());
            if(!status.enabled()||!supportsCreationVersion(status.nexerelin().version()))return;
            try {
                // Nex uses the engine cache; it can contain choices that are still being saved.
                if(settings.readJSONFromCommon(QUEST_PREFERENCES_FILE,true)!=null)return;
            }catch(JSONException malformed){
                // Read the raw file to distinguish no preferences from existing malformed data.
            }
            String raw=settings.readTextFileFromCommon(QUEST_PREFERENCES_FILE);
            if(raw!=null&&!raw.isBlank())return;
            settings.writeJSONToCommon(QUEST_PREFERENCES_FILE,new JSONObject().put("quests",new JSONArray()),true);
        }catch(IOException|JSONException|RuntimeException|LinkageError ex){
            CoopLog.warn(CoopNexWorldgenProfile.class,"无法初始化势力争霸的本地剧情跳过设置",ex);
        }
    }

    static Class<?> questType() throws ClassNotFoundException {
        return Class.forName("exerelin.campaign.questskip.QuestChainSkipEntry",false,CoopNexerelinCompat.scriptClassLoader());
    }

    static List<?> questEntries() throws ReflectiveOperationException {
        Class<?> type=questType();
        Object entries=CoopNexPublicAccess.invoke(type,"getEntries");
        if(entries==null){
            CoopNexPublicAccess.invoke(type,"initEntries");
            entries=CoopNexPublicAccess.invoke(type,"getEntries");
        }
        if(!(entries instanceof List<?> list))throw new IllegalArgumentException("Nex 剧情列表不可用");
        return list;
    }

    static Map<String,Object> captureQuests() throws ReflectiveOperationException {
        Map<String,Object> result=new TreeMap<>();
        for(Object chain:questEntries()){
            String id=(String)CoopNexPublicAccess.field(chain,"id");
            Object values=normalize(CoopNexPublicAccess.invoke(chain,"getEnabledQuestMap"));
            if(result.put(id,values)!=null)throw new IllegalArgumentException("Nex 剧情链重复");
        }
        return result;
    }

    public static String handshakeValue(SectorAPI sector){
        if(sector==null||sector.getPersistentData()==null)return CoopNexWorldgenData.LEGACY;
        Map<String,Object> saved=sector.getPersistentData();
        try{
            if(saved.containsKey(PROFILE_KEY))return CoopNexWorldgenData.parse((String)saved.get(PROFILE_KEY)).json();
            if(saved.containsKey(KEY))return CoopNexWorldgenData.legacy((String)saved.get(KEY)).json();
            return CoopNexWorldgenData.LEGACY;
        }catch(RuntimeException ex){return CoopNexWorldgenData.INVALID;}
    }

    /** Export only the loaded world's saved creation record, never the current menu defaults. */
    public static void clearPublished(){
        try{Global.getSettings().writeJSONToCommon(EXPORT_FILE,new org.json.JSONObject(),true);}
        catch(Exception|LinkageError ex){CoopLog.warn(CoopNexWorldgenProfile.class,"Nex creation export could not be cleared at new-game entry",ex);}
    }

    public static void publishCurrent(){
        try{
            SectorAPI sector=Global.getSector();
            String profile=handshakeValue(sector);
            org.json.JSONObject out=new org.json.JSONObject();
            if(sector!=null&&coop.net.CoopNetStartupConfig.fromSystemProperties().role()==coop.net.CoopConnectionRole.HOST
                    &&!profile.startsWith("UNAVAILABLE:")){
                out.put("seed",sector.getSeedString());
                out.put("campaignId",coop.seed.CoopSeedSync.currentCampaignId());
                out.put("sectorSize",coop.newgame.CoopWorldSettings.currentSectorSize());
                out.put("starAge",coop.newgame.CoopWorldSettings.currentSectorAge());
                out.put("profile",CoopNexWorldgenData.parse(profile).encode());
                out.put("publishedAtMillis",System.currentTimeMillis());
            }
            Global.getSettings().writeJSONToCommon(EXPORT_FILE,out,true);
            if(profile.equals(CoopNexWorldgenData.LEGACY)){
                CoopLog.info(CoopNexWorldgenProfile.class,"Nex legacy save has no creation history; seed/campaign/world identity checks remain active");
            }else if(!profile.startsWith("UNAVAILABLE:")&&!CoopNexWorldgenData.parse(profile).questsRecorded()){
                CoopLog.info(CoopNexWorldgenProfile.class,"Nex legacy creation record has no quest history; known settings and seed/campaign/world identity checks remain active");
            }
        }catch(Exception|LinkageError ex){CoopLog.warn(CoopNexWorldgenProfile.class,"Nex creation profile export unavailable",ex);}
    }
    public static String checksum(SectorAPI sector){
        if(sector==null||sector.getPersistentData()==null)return "UNAVAILABLE:no-nex-campaign-profile";
        Object raw=sector.getPersistentData().get(KEY);if(!(raw instanceof String s))return "UNAVAILABLE:legacy-nex-campaign-profile";
        try{CoopJson.parseObject(s);byte[] bytes=MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8));return HexFormat.of().formatHex(bytes);}catch(Exception ex){return "UNAVAILABLE:invalid-nex-campaign-profile";}
    }
}
