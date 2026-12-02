package coop.config;

import coop.compat.CoopNexCommandLedger;
import coop.net.CoopJson;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/** Bounded creation data shared by the game, invitations and the launcher. */
public record CoopNexWorldgenData(Map<String,Object> fields,
                                 Map<String,Object> quests, boolean questsRecorded) {
    public static final String OPTION = "coop.nexWorldgen";
    public static final String MANIFEST_KEY = "coop-nex-worldgen-settings-v2";
    public static final String LEGACY = "UNAVAILABLE:legacy-nex-campaign-profile";
    public static final String INVALID = "UNAVAILABLE:invalid-nex-campaign-profile";
    public static final int MAX_JSON = 16384;
    public static final int MAX_INVITE = 65536;
    public static final String IDENTITY_OPTION = "coop.nexWorldgenIdentity";
    public static final List<String> FIELDS = List.of("numSystems","numPlanets","numStations",
            "maxPlanetsPerSystem","maxMarketsPerSystem","randomColonies","randomColoniesMaxSize",
            "procGenColonySizeOffset","factions","corvusMode","respawnFactions",
            "onlyRespawnStartingFactions","randomStartRelationships","randomStartRelationshipsPirate",
            "startRelationsMode","applyStartRelationsModeToPirates","homeworldPickMode",
            "homeworldAllowNeighbors","easyMode","hardMode","prismMarketPresent",
            "randomAntiochEnabled","useFactionWeights","randomFactionWeights","skipStory","startScenario");
    private static final Set<String> NUMBERS = Set.of("numSystems","numPlanets","numStations",
            "maxPlanetsPerSystem","maxMarketsPerSystem","randomColonies","randomColoniesMaxSize",
            "procGenColonySizeOffset");
    private static final Set<String> RANDOM_GENERATION = Set.of("numSystems","numPlanets","numStations",
            "maxPlanetsPerSystem","maxMarketsPerSystem","procGenColonySizeOffset",
            "useFactionWeights","randomFactionWeights");

    public CoopNexWorldgenData {
        if (!fields.keySet().equals(Set.copyOf(FIELDS))) throw new IllegalArgumentException("Nex 开局参数不完整");
        Map<String,Object> checked = new TreeMap<>();
        for (String key : FIELDS) {
            Object value = fields.get(key);
            if (key.equals("factions")) value = flags(value, 256);
            else if (key.equals("startRelationsMode")) value = choice(value, Set.of("DEFAULT","FLATTEN","RANDOM"));
            else if (key.equals("homeworldPickMode")) value = choice(value, Set.of("ANY","CORE","NON_CORE"));
            else if (key.equals("startScenario")) value = "".equals(value) ? "<unset>" : text(value, 128);
            else if (NUMBERS.contains(key)) value = integer(value, -100, 1000000);
            else value = integer(value, 0, 1);
            checked.put(key, value);
        }
        fields = Collections.unmodifiableMap(checked);
        Map<String,Object> chains = new TreeMap<>();
        if (quests.size() > 128 || (!questsRecorded && !quests.isEmpty())) throw new IllegalArgumentException("Nex 剧情配置无效");
        int count = 0;
        for (var entry : quests.entrySet()) {
            Map<String,Object> options = flags(entry.getValue(), 512);
            count += options.size();
            if (count > 512) throw new IllegalArgumentException("Nex 剧情项过多");
            chains.put(text(entry.getKey(), 128), options);
        }
        quests = Collections.unmodifiableMap(chains);
    }

    public String json() {
        String value = CoopNexCommandLedger.json(Map.of("version",2L,"fields",fields,
                "quests",quests,"questsRecorded",questsRecorded ? 1L : 0L));
        if (value.getBytes(StandardCharsets.UTF_8).length > MAX_JSON) throw new IllegalArgumentException("Nex 开局配置过长");
        return value;
    }

    public static CoopNexWorldgenData parse(String json) {
        if (json == null || json.getBytes(StandardCharsets.UTF_8).length > MAX_JSON) throw new IllegalArgumentException("Nex 开局配置过长");
        Map<String,Object> value = CoopJson.parseObject(json);
        if (!value.keySet().equals(Set.of("version","fields","quests","questsRecorded"))
                || integer(value.get("version"),2,2) != 2) throw new IllegalArgumentException("Nex 开局配置版本无效");
        return new CoopNexWorldgenData(object(value.get("fields")), object(value.get("quests")),
                integer(value.get("questsRecorded"),0,1) == 1);
    }

    public static CoopNexWorldgenData legacy(String json) {
        return new CoopNexWorldgenData(CoopJson.parseObject(json), Map.of(), false);
    }

    public String encode() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(json().getBytes(StandardCharsets.UTF_8));
    }

    public static CoopNexWorldgenData decode(String encoded) {
        if (encoded == null || encoded.length() > MAX_JSON * 2) throw new IllegalArgumentException("Nex 邀请配置过长");
        return parse(new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8));
    }

    public static String identity(String seed,String size,String age,String campaign){
        return coop.handshake.CoopChecksum.sha256Text(CoopNexCommandLedger.json(Map.of(
                "seed",seed.trim(),"size",size.trim(),"age",age.trim(),"campaign",campaign.trim())));
    }

    /** Parameters hidden in fixed-sector mode do not describe the generated shared world. */
    public Map<String,Object> effectiveFields() {
        Map<String,Object> result = new TreeMap<>(fields);
        if (fields.get("corvusMode").equals(1L)) RANDOM_GENERATION.forEach(result::remove);
        return result;
    }

    public static List<String> differences(String host, String guest) {
        if (INVALID.equals(host) || INVALID.equals(guest)) return List.of("配置记录损坏");
        try {
            CoopNexWorldgenData left = LEGACY.equals(host) ? null : parse(host);
            CoopNexWorldgenData right = LEGACY.equals(guest) ? null : parse(guest);
            if(left==null||right==null)return List.of();
            Map<String,Object> a = left.effectiveFields(), b = right.effectiveFields();
            List<String> result = new ArrayList<>();
            for (String key : a.keySet()) {
                if (b.containsKey(key) && !Objects.equals(a.get(key),b.get(key))) result.add(label(key));
            }
            if (left.questsRecorded && right.questsRecorded && !left.quests.equals(right.quests)) result.add("剧情跳过选项");
            return result;
        } catch (RuntimeException ex) {
            return List.of("配置记录无法读取");
        }
    }

    public static String label(String key) {
        return switch (key) {
            case "corvusMode" -> "随机星域开关";
            case "numSystems" -> "星系数量";
            case "numPlanets" -> "殖民行星数量";
            case "numStations" -> "空间站数量";
            case "maxPlanetsPerSystem" -> "每个星系的行星上限";
            case "maxMarketsPerSystem" -> "每个星系的市场上限";
            case "procGenColonySizeOffset" -> "随机殖民地规模偏移";
            case "randomColonies" -> "随机殖民地数量";
            case "randomColoniesMaxSize" -> "随机殖民地规模上限";
            case "factions" -> "启用的势力";
            case "respawnFactions", "onlyRespawnStartingFactions" -> "势力重生";
            case "startRelationsMode", "applyStartRelationsModeToPirates",
                 "randomStartRelationships", "randomStartRelationshipsPirate" -> "初始势力关系";
            case "useFactionWeights", "randomFactionWeights" -> "势力权重";
            case "homeworldPickMode", "homeworldAllowNeighbors" -> "母星选择";
            case "easyMode", "hardMode" -> "难度";
            case "prismMarketPresent" -> "棱镜自由港";
            case "randomAntiochEnabled" -> "随机安条克";
            case "skipStory" -> "旧版剧情跳过开关";
            case "startScenario" -> "自定义开局场景";
            default -> key;
        };
    }

    private static String choice(Object value, Set<String> choices) {
        String result = text(value, 128);
        if (!choices.contains(result)) throw new IllegalArgumentException("Nex 枚举选项无效");
        return result;
    }

    private static long integer(Object value, long min, long max) {
        if (!(value instanceof Long || value instanceof Integer)) throw new IllegalArgumentException("Nex 参数类型无效");
        long number = ((Number)value).longValue();
        if (number < min || number > max) throw new IllegalArgumentException("Nex 参数超出范围");
        return number;
    }

    private static String text(Object value, int max) {
        if (!(value instanceof String s) || s.isEmpty() || s.length() > max
                || s.chars().anyMatch(Character::isISOControl)) throw new IllegalArgumentException("Nex 配置标识无效");
        return s;
    }

    private static Map<String,Object> flags(Object value, int max) {
        Map<String,Object> input = object(value), result = new TreeMap<>();
        if (input.size() > max) throw new IllegalArgumentException("Nex 配置项过多");
        for (var entry : input.entrySet()) result.put(text(entry.getKey(),128),integer(entry.getValue(),0,1));
        return Collections.unmodifiableMap(result);
    }

    @SuppressWarnings("unchecked")
    private static Map<String,Object> object(Object value) {
        if (!(value instanceof Map<?,?> map) || map.keySet().stream().anyMatch(k -> !(k instanceof String))) {
            throw new IllegalArgumentException("Nex 配置对象无效");
        }
        return (Map<String,Object>)value;
    }
}
