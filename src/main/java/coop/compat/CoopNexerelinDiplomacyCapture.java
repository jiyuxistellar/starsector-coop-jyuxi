package coop.compat;

import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorAPI;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Version-audited, public MethodHandle reader for Nexerelin 0.12.2c diplomacy fields. It calls getters
 * only; it never invokes alliance/diplomacy mutation methods or creates Intel.
 */
public final class CoopNexerelinDiplomacyCapture {
    public static final String AUDITED_NEX_VERSION = "0.12.2c";
    private static final String ALLIANCE_MANAGER = "exerelin.campaign.AllianceManager";
    private static final String DIPLOMACY_MANAGER = "exerelin.campaign.DiplomacyManager";

    public CoopNexerelinDiplomacySnapshot capture(SectorAPI sector, long authorityTick,
                                                   ClassLoader requestedLoader) {
        if (sector == null) throw new IllegalArgumentException("sector is unavailable");
        if (authorityTick < 0) throw new IllegalArgumentException("authority tick must be non-negative");
        ClassLoader loader = requestedLoader;
        if (loader == null) loader = coop.compat.CoopNexerelinCompat.scriptClassLoader();
        if (loader == null) loader = CoopNexerelinDiplomacyCapture.class.getClassLoader();
        try {
            Class<?> allianceManager = Class.forName(ALLIANCE_MANAGER, false, loader);
            Class<?> diplomacyManager = Class.forName(DIPLOMACY_MANAGER, false, loader);
            
            
            

            Object allianceListValue = CoopNexPublicAccess.invoke(allianceManager,"getAllianceList");
            if (!(allianceListValue instanceof Collection<?> allianceList)) {
                throw new IllegalStateException("Nexerelin getAllianceList returned a non-collection");
            }
            if (allianceList.size() > CoopNexerelinDiplomacySnapshot.MAX_ALLIANCES) {
                throw new IllegalStateException("Nexerelin alliance count exceeds snapshot cap");
            }
            List<CoopNexerelinDiplomacySnapshot.Alliance> alliances = new ArrayList<>(allianceList.size());
            for (Object alliance : allianceList) {
                if (alliance == null) throw new IllegalStateException("Nexerelin alliance list contains null");
                String id = readPublicStringField(alliance, "uuId");
                String name = readStringGetter(alliance, "getName");
                String alignment = readStringGetter(alliance, "getAlignment");
                Object memberValue = invokeNoArgs(alliance, "getMembersSorted");
                if (!(memberValue instanceof Collection<?> memberCollection)) {
                    throw new IllegalStateException("Nexerelin getMembersSorted returned a non-collection");
                }
                if (memberCollection.size() > CoopNexerelinDiplomacySnapshot.MAX_MEMBERS_PER_ALLIANCE) {
                    throw new IllegalStateException("Nexerelin alliance member count exceeds snapshot cap");
                }
                List<String> members = new ArrayList<>(memberCollection.size());
                for (Object member : memberCollection) {
                    if (!(member instanceof String memberId)) {
                        throw new IllegalStateException("Nexerelin alliance member id is not a string");
                    }
                    members.add(memberId);
                }
                alliances.add(new CoopNexerelinDiplomacySnapshot.Alliance(id, name, alignment, members));
            }

            Collection<FactionAPI> liveFactions = sector.getAllFactions();
            if (liveFactions == null || liveFactions.size() > CoopNexerelinDiplomacySnapshot.MAX_FACTIONS) {
                throw new IllegalStateException("sector faction list is unavailable or exceeds snapshot cap");
            }
            Map<String, CoopNexerelinDiplomacySnapshot.FactionMetrics> factions = new TreeMap<>();
            for (FactionAPI faction : liveFactions) {
                if (faction == null || faction.getId() == null || faction.getId().isBlank()) continue;
                String id = faction.getId().trim();
                Float weariness = readNullableFiniteNumber(CoopNexPublicAccess.invoke(diplomacyManager,"getWarWeariness",id), "war weariness");
                Float badboy = readNullableFiniteNumber(CoopNexPublicAccess.invoke(diplomacyManager,"getBadboy",faction), "badboy");
                if (factions.putIfAbsent(id,
                        new CoopNexerelinDiplomacySnapshot.FactionMetrics(id, weariness, badboy)) != null) {
                    throw new IllegalStateException("sector has duplicate faction id " + id);
                }
            }
            return new CoopNexerelinDiplomacySnapshot(authorityTick, alliances, factions);
        } catch (ReflectiveOperationException | LinkageError | SecurityException ex) {
            throw new IllegalStateException("Nexerelin diplomacy read API is unavailable", ex);
        }
    }



    private static String readPublicStringField(Object object, String name) throws ReflectiveOperationException {
        Object value=CoopNexPublicAccess.field(object,name);
        if(!(value instanceof String text))throw new IllegalStateException("not a string field "+name);
        return text;
    }

    private static String readStringGetter(Object object, String name) throws ReflectiveOperationException {
        Object value = invokeNoArgs(object, name);
        if (value instanceof Enum<?> enumValue) return enumValue.name();
        if (value instanceof String string) return string;
        throw new IllegalStateException(object.getClass().getName() + "." + name + " returned an unsupported value");
    }

    private static Object invokeNoArgs(Object object, String name) throws ReflectiveOperationException {
        return CoopNexPublicAccess.invoke(object,name);
    }

    private static Float readNullableFiniteNumber(Object value, String field) {
        // Some factions legitimately have no value for a metric yet. Preserve that as unknown;
        // do not fail the entire snapshot and, crucially, do not turn it into a fabricated zero.
        if (value == null) return null;
        if (!(value instanceof Number number)) {
            throw new IllegalStateException("Nexerelin " + field + " getter returned a non-number");
        }
        float result = number.floatValue();
        if (!Float.isFinite(result)) throw new IllegalStateException("Nexerelin " + field + " is not finite");
        return result;
    }
}
