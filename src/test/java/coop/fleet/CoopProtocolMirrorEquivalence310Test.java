package coop.fleet;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.loading.WeaponGroupSpec;
import coop.debug.CoopAgentCommands;
import coop.net.CoopMessages;
import coop.testing.ApiProxies;
import java.lang.reflect.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import static coop.testing.ProxyDefaults.defaultValue;
import static org.junit.jupiter.api.Assertions.*;

/** Replays only pre-existing 109 entry points against the two actual production JARs. */
class CoopProtocolMirrorEquivalence310Test {
    @AfterEach void clearGlobals() { Global.setSector(null); }
    interface Action { Object run() throws Throwable; }
    record Case(String id, Action action) { }

    @TestFactory Stream<DynamicTest> protocolFieldReaders() {
        List<Case> cases = new ArrayList<>();
        List<String> days = Arrays.asList(null, "null", "0", "17", "\"3.25\"", "\"NaN\"",
                "\"Infinity\"", "\"-Infinity\"", "\"bad\"", "\"\"", "[]", "{}");
        int n = 0;
        for (String day : days) {
            String body = "{\"markerId\":\"h#1\",\"playerId\":\"guest\",\"hullName\":\"战舰\","
                    + "\"hullClass\":\"CRUISER\",\"systemName\":\"yma\",\"location\":\"yma\","
                    + "\"markSeq\":9,\"note\":\"tag\",\"cause\":\"battle\""
                    + (day == null ? "" : ",\"day\":" + day) + "}";
            int index = n++;
            cases.add(new Case("ship-day-" + index, () -> CoopMessages.parseShipLost(message(body)).toString()));
            cases.add(new Case("mark-day-" + index, () -> CoopMessages.parseMark(message(body)).toString()));
        }
        List<String> fields = List.of("", ",\"countdownRemainingMillis\":17,\"elapsedMillis\":21",
                ",\"countdownRemainingMillis\":-9,\"elapsedMillis\":-3",
                ",\"countdownRemainingMillis\":null,\"elapsedMillis\":null",
                ",\"countdownRemainingMillis\":\"8\",\"elapsedMillis\":\"9\"",
                ",\"countdownRemainingMillis\":[],\"elapsedMillis\":{}",
                ",\"countdownRemainingMillis\":9223372036854775807,\"elapsedMillis\":-9223372036854775808");
        n = 0;
        for (String field : fields) {
            String body = "{\"players\":\"guest|name|READY|true|8|fine\\n"
                    + "bad\\nhost|房主|JOIN|false|bad|wait\",\"released\":\"true\",\"resetReason\":\"reason\"" + field + "}";
            cases.add(new Case("lobby-optional-" + n++, () -> CoopMessages.parseLobbyStatus(message(body)).toString()));
        }
        n = 0;
        for (String version : List.of("0", "-1", "2147483648", "9223372036854775807", "null", "\"2\"", "[]", "{}")) {
            for (String changed : List.of("\"coop.x\"", "null", "3")) {
                String body = "{\"coop.a\":\"a\",\"coop.b\":3,\"coop.c\":null,\"x\":\"ignored\","
                        + "\"policyVersion\":" + version + ",\"changedKey\":" + changed + "}";
                cases.add(new Case("options-" + n++, () -> CoopMessages.parseOptionsSnapshot(message(body)).toString()));
            }
        }
        cases.add(new Case("options-missing", () -> CoopMessages.parseOptionsSnapshot(message("{\"coop.a\":\"a\"}")).toString()));
        for (String body : List.of("not-json", "[]", "{\"day\":true}", "{\"players\":null,\"released\":null}")) {
            int index = cases.size();
            cases.add(new Case("bad-envelope-ship-" + index, () -> CoopMessages.parseShipLost(message(body)).toString()));
            cases.add(new Case("bad-envelope-mark-" + index, () -> CoopMessages.parseMark(message(body)).toString()));
            cases.add(new Case("bad-envelope-lobby-" + index, () -> CoopMessages.parseLobbyStatus(message(body)).toString()));
            cases.add(new Case("bad-envelope-options-" + index, () -> CoopMessages.parseOptionsSnapshot(message(body)).toString()));
        }
        return tests(cases);
    }

    @TestFactory Stream<DynamicTest> debugArgumentReaders() throws Exception {
        List<Case> cases = new ArrayList<>();
        List<Object> values = new ArrayList<>(Arrays.asList(true, false, "on", "off", "TRUE", "false", "1", "0", "yes", "no",
                "  On \t", "  oFF  ", "", " ", "unknown", 1, 0, 2, JSONObject.NULL, new JSONObject(), new JSONArray()));
        int n = 0;
        for (Object value : values) {
            JSONObject args = new JSONObject().put("on", value);
            int index = n++;
            cases.add(new Case("pause-on-" + index, () -> invoke(CoopAgentCommands.class, "requiredPauseState", args)));
            cases.add(new Case("ability-on-" + index, () -> invoke(CoopAgentCommands.class, "optionalAbilityState", args)));
            for (boolean fallback : List.of(false, true)) {
                cases.add(new Case("boolean-on-" + fallback + "-" + index,
                        () -> invoke(CoopAgentCommands.class, "optionalBoolean", args, "on", fallback)));
            }
        }
        for (String body : List.of("{}", "{\"state\":\" yes \"}", "{\"state\":\"bad\"}",
                "{\"on\":false,\"state\":\"bad\"}", "{\"on\":null,\"state\":\"on\"}")) {
            JSONObject args = new JSONObject(body);
            int index = cases.size();
            cases.add(new Case("pause-alias-" + index, () -> invoke(CoopAgentCommands.class, "requiredPauseState", args)));
            cases.add(new Case("ability-absent-" + index, () -> invoke(CoopAgentCommands.class, "optionalAbilityState", args)));
            cases.add(new Case("boolean-absent-" + index, () -> invoke(CoopAgentCommands.class, "optionalBoolean", args, "on", true)));
        }
        for (String body : List.of("{}", "{\"on\":true}", "{\"on\":\"bad\"}", "{\"state\":\"false\"}")) {
            int index = cases.size();
            cases.add(new Case("pause-dispatch-" + index, () -> new CoopAgentCommands().dispatch(
                    "{\"id\":45,\"cmd\":\"pause\",\"args\":" + body + "}", new EmptyContext())));
        }
        return tests(cases);
    }

    @TestFactory Stream<DynamicTest> mirrorEquipmentOwnershipAndNativeOrder() {
        List<Case> cases = new ArrayList<>();
        for (int players : List.of(2, 3, 4)) for (String mode : List.of("restore", "already-fit", "no-loadout", "failed-readback", "blocked-retry", "changed-body", "missing-owner", "missing-expected", "duplicate-expected", "expected-after-roster-read")) {
            cases.add(new Case("mirror-" + players + "-" + mode, () -> checkedMirror(players, mode)));
        }
        for (int players : List.of(2, 3, 4)) for (String mode : List.of("refresh-player", "refresh-npc", "refresh-player-fit", "refresh-owner-unmapped")) {
            cases.add(new Case("mirror-" + players + "-" + mode, () -> checkedMirror(players, mode)));
        }
        cases.add(new Case("mirror-first-owner-missing-expected", () -> firstOwnerWithoutExpectedStopsLookup()));
        cases.add(new Case("mirror-expected-after-apply", () -> checkedMirror(3, "expected-after-apply")));
        cases.add(new Case("mirror-absent", () -> { var m = new CoopFleetMirror(); assertNull(m.combatMemberForOwner("owner")); return "null"; }));
        return tests(cases);
    }

    private static Object checkedMirror(int players, String mode) {
        try { return runMirror(players, mode); }
        catch (AssertionError error) { throw error; }
        catch (Throwable error) { throw new AssertionError("Unexpected mirror failure",error); }
    }
    private static Object runMirror(int players, String mode) throws Throwable {
        Global.setSettings(ApiProxies.whiteSettings());
        List<String> trace = new ArrayList<>();
        var mirror = new CoopFleetMirror();
        List<FleetMemberAPI> members = new ArrayList<>();
        List<AtomicReference<ShipVariantAPI>> variants = new ArrayList<>();
        List<CoopFleetSnapshot.Member> expected = new ArrayList<>();
        Map<String,String> senderIds = new LinkedHashMap<>();
        for (int i = 0; i < players; i++) {
            String id = "local-" + i, owner = "player-" + i;
            Fit fit = new Fit(id, trace); fit.vents = 5 + i; fit.caps = 6;
            if (mode.equals("already-fit") || mode.equals("refresh-player-fit")) fit.id = "coop_fit_ready-" + i;
            var ref = new AtomicReference<>(fit.variant()); variants.add(ref);
            var status = api(com.fs.starfarer.api.fleet.FleetMemberStatusAPI.class,"status-"+i,trace,(name,args)->null);
            var repair = api(com.fs.starfarer.api.fleet.RepairTrackerAPI.class,"repair-"+i,trace,(name,args)->null);
            FleetMemberAPI member = api(FleetMemberAPI.class, "member-" + i, trace, (name, args) -> switch (name) {
                case "getId" -> id;
                case "getVariant" -> ref.get();
                case "getStatus" -> status;
                case "getRepairTracker" -> repair;
                case "setVariant" -> {
                    if (!mode.equals("failed-readback")) ref.set((ShipVariantAPI)args[0]);
                    if (mode.equals("expected-after-apply")) {
                        set(mirror,"expectedCombatMembers",List.of(expected(owner,"L1|77|88")));
                    }
                    yield null;
                }
                default -> null;
            });
            members.add(member); senderIds.put(id, owner);
            String body = mode.equals("no-loadout") ? "" : "L1|" + (5 + i) + "|6";
            expected.add(expected(owner, body));
        }
        String target = "player-" + (players - 1);
        if (mode.equals("missing-expected")) expected.remove(players - 1);
        if (mode.equals("duplicate-expected")) expected.add(0, expected(target, ""));
        List<CoopFleetSnapshot.Member> finalExpected = List.copyOf(expected);
        FleetDataAPI data = api(FleetDataAPI.class, "data", trace, (name, args) -> {
            if (name.equals("getMembersListCopy")) {
                if (mode.equals("expected-after-roster-read")) set(mirror, "expectedCombatMembers", finalExpected);
                return members;
            }
            return null;
        });
        CampaignFleetAPI fleet = api(CampaignFleetAPI.class, "fleet", trace, (name, args) -> name.equals("getFleetData") ? data : null);
        set(mirror, "mirrorFleet", fleet); set(mirror, "senderIdsByEngineId", senderIds);
        set(mirror, "expectedCombatMembers", mode.equals("expected-after-roster-read") ? List.of() : finalExpected);
        if (mode.equals("blocked-retry") || mode.equals("changed-body")) {
            map(mirror,"equipmentRetryBody").put(target, mode.equals("changed-body") ? "L1|1|2" : "L1|" + (4 + players) + "|6");
            map(mirror,"equipmentRetryAfter").put(target, Long.MAX_VALUE);
        }
        String requested = mode.equals("missing-owner") ? "foreign" : target;
        FleetMemberAPI result;
        if (mode.startsWith("refresh-")) {
            set(mirror,"lastFleetHash","fixed-hash");set(mirror,"builtMemberCount",players);
            set(mirror,"playerMirror",!mode.equals("refresh-npc"));
            if(mode.equals("refresh-owner-unmapped")) senderIds.clear();
            Method refresh = CoopFleetMirror.class.getDeclaredMethod("refreshRosterIfChanged",String.class,List.class);
            refresh.setAccessible(true);
            try { refresh.invoke(mirror,"fixed-hash",finalExpected); }
            catch(InvocationTargetException error) { throw error.getCause(); }
            result = members.get(players-1);
        } else result = mirror.combatMemberForOwner(requested);
        boolean refused = Set.of("failed-readback", "blocked-retry", "missing-owner", "missing-expected").contains(mode);
        if (refused) assertNull(result); else assertSame(members.get(players - 1), result);
        List<String> businessTrace = List.copyOf(trace);
        JSONArray state = new JSONArray();
        for (var ref : variants) {
            ShipVariantAPI v = ref.get();
            state.put(new JSONArray(Arrays.asList(v.getHullVariantId(), CoopShipLoadout.capture(v))));
        }
        // nanoTime is only an internal deadline. Record the owner/body and whether a deadline exists,
        // never claim equality of readings from independent JVM wall clocks.
        JSONArray retries = new JSONArray();
        Map<?,?> bodies = map(mirror,"equipmentRetryBody"), deadlines = map(mirror,"equipmentRetryAfter");
        for (String owner : senderIds.values()) retries.put(new JSONArray(Arrays.asList(owner,
                bodies.get(owner) == null ? JSONObject.NULL : bodies.get(owner), deadlines.containsKey(owner))));
        if (mode.equals("expected-after-apply")) {
            assertEquals("L1|"+(4+players)+"|6",CoopShipLoadout.capture(variants.get(players-1).get()));
            assertEquals(List.of(expected(target,"L1|77|88")), field(mirror,"expectedCombatMembers"));
            assertFalse(deadlines.containsKey(target));
        }
        return new JSONArray().put(result == null ? JSONObject.NULL : requested).put(new JSONArray(businessTrace))
                .put(state).put(retries).put(field(mirror,"expectedCombatMembers").toString()).toString();
    }

    private static Object firstOwnerWithoutExpectedStopsLookup() {
        List<String> trace = new ArrayList<>();
        CoopFleetMirror mirror = new CoopFleetMirror();
        FleetMemberAPI first = api(FleetMemberAPI.class,"first",trace,(name,args)->name.equals("getId")?"first":null);
        FleetMemberAPI second = api(FleetMemberAPI.class,"second",trace,(name,args)->{
            if(name.equals("getId")) {
                set(mirror,"expectedCombatMembers",List.of(expected("owner","")));
                return "second";
            }
            return null;
        });
        FleetDataAPI data = api(FleetDataAPI.class,"data",trace,(name,args)->name.equals("getMembersListCopy")?List.of(first,second):null);
        CampaignFleetAPI fleet = api(CampaignFleetAPI.class,"fleet",trace,(name,args)->name.equals("getFleetData")?data:null);
        set(mirror,"mirrorFleet",fleet);
        set(mirror,"senderIdsByEngineId",Map.of("first","owner","second","owner"));
        set(mirror,"expectedCombatMembers",List.of());
        assertNull(mirror.combatMemberForOwner("owner"));
        assertEquals(List.of("fleet.getFleetData()","data.getMembersListCopy()","first.getId()"),trace);
        assertEquals(List.of(),field(mirror,"expectedCombatMembers"));
        return new JSONArray().put(JSONObject.NULL).put(new JSONArray(trace))
                .put(field(mirror,"expectedCombatMembers").toString()).put(map(mirror,"equipmentRetryBody").toString())
                .put(map(mirror,"equipmentRetryAfter").toString()).toString();
    }

    private static CoopFleetSnapshot.Member expected(String id, String body) {
        return new CoopFleetSnapshot.Member(id,"apogee","apogee_Hull","ship","",1,1,"","","",false,0,"","",body);
    }
    private static CoopMessages.Message message(String body) {
        return new CoopMessages.Message(CoopMessages.Type.MARK,"session",9,1234,body,"host");
    }
    private static Stream<DynamicTest> tests(List<Case> cases) {
        return cases.stream().map(c -> DynamicTest.dynamicTest(c.id, () -> {
            JSONArray observation = new JSONArray();
            try { Object result = c.action.run(); observation.put("result").put(result == null ? JSONObject.NULL : result); }
            catch (Throwable error) { if(error instanceof AssertionError failure) throw failure; if(!(error instanceof RuntimeException)) throw new AssertionError("Unexpected reflection or linkage failure",error); observation.put("exception").put(error.getClass().getName()).put(error.getMessage()); }
            String encoded = Base64.getEncoder().encodeToString(observation.toString().getBytes(StandardCharsets.UTF_8));
            System.out.println("COOP_EQUIVALENCE protocol-mirror/" + c.id + " " + encoded);
        }));
    }
    private static Object invoke(Class<?> owner, String name, Object... args) throws Throwable {
        Class<?>[] types = Arrays.stream(args).map(x -> x instanceof Boolean ? boolean.class : x instanceof JSONObject ? JSONObject.class : String.class).toArray(Class<?>[]::new);
        Method method = owner.getDeclaredMethod(name, types); method.setAccessible(true);
        try { return method.invoke(null,args); } catch (InvocationTargetException error) { throw error.getCause(); }
    }
    private static void set(Object target,String name,Object value) {
        try { Field field=target.getClass().getDeclaredField(name);field.setAccessible(true);field.set(target,value); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    private static Object field(Object target,String name) {
        try { Field field=target.getClass().getDeclaredField(name);field.setAccessible(true);return field.get(target); }
        catch (ReflectiveOperationException e) { throw new AssertionError(e); }
    }
    @SuppressWarnings("unchecked") private static Map<Object,Object> map(Object target,String name) {
        return (Map<Object,Object>)field(target,name);
    }
    private static final class EmptyContext implements CoopAgentCommands.Context {
        public com.fs.starfarer.api.campaign.SectorAPI sector() { return null; }
        public coop.net.CoopNetPump pump() { return null; }
    }
    interface NativeCall { Object apply(String name,Object[] args); }
    @SuppressWarnings("unchecked") private static <T> T api(Class<T> type,String label,List<String> trace,NativeCall call) {
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(p,m,a)->{
            if (m.getDeclaringClass()==Object.class) return switch(m.getName()) {
                case "toString" -> label; case "hashCode" -> System.identityHashCode(p); case "equals" -> p==a[0]; default -> null;
            };
            trace.add(label+"."+m.getName()+"("+(a==null?"":Arrays.toString(a))+")");
            Object value=call.apply(m.getName(),a);
            return value!=null?value:defaultValue(m.getReturnType());
        });
    }
    private static final class Fit {
        final String label; final List<String> trace;
        String id="apogee_Hull", original="apogee_Hull"; int vents,caps;
        VariantSource source=VariantSource.HULL;
        final Map<String,String> weapons=new LinkedHashMap<>();
        final List<WeaponGroupSpec> groups=new ArrayList<>();
        Fit(String label,List<String> trace) { this.label=label;this.trace=trace; }
        ShipVariantAPI variant() { return api(ShipVariantAPI.class,label+"-variant",trace,(name,args)->switch(name) {
            case "clone" -> { Fit f=new Fit(label+"-copy",trace);f.id=id;f.original=original;f.vents=vents;f.caps=caps;f.source=source;f.weapons.putAll(weapons);f.groups.addAll(groups);yield f.variant(); }
            case "getHullVariantId" -> id;
            case "setHullVariantId" -> { id=(String)args[0];yield null; }
            case "getOriginalVariant" -> original;
            case "setOriginalVariant" -> { original=(String)args[0];yield null; }
            case "getSource" -> source;
            case "setSource" -> { source=(VariantSource)args[0];yield null; }
            case "getNumFluxVents" -> vents;
            case "setNumFluxVents" -> { vents=(int)args[0];yield null; }
            case "getNumFluxCapacitors" -> caps;
            case "setNumFluxCapacitors" -> { caps=(int)args[0];yield null; }
            case "getNonBuiltInWeaponSlots" -> new ArrayList<>(weapons.keySet());
            case "getWeaponId" -> weapons.get(args[0]);
            case "clearSlot" -> { weapons.remove(args[0]);yield null; }
            case "addWeapon" -> { weapons.put((String)args[0],(String)args[1]);yield null; }
            case "getWeaponGroups" -> groups;
            case "addWeaponGroup" -> { groups.add((WeaponGroupSpec)args[0]);yield null; }
            case "getHullMods", "getWings", "getNonBuiltInHullmods" -> List.of();
            default -> null;
        }); }
    }
}
