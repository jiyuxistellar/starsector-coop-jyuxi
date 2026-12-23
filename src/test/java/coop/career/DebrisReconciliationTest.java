package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.Entities;
import coop.net.CoopJson;
import coop.seed.CoopSeedSync;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

/** B16 negative guard and retained evidence. These tests cannot establish successful salvage. */
class DebrisReconciliationTest {
    private static final String K=CareerBoard.hash(json(List.of("system","debris")));
    private static final String NONCE="bad531b7-5f71-487c-8fda-d9e72f166713";
    private static final String BEFORE="0x1.8p-1:41:0", AFTER="0x0.0p0:93:1";
    private final Map<String,Object> save=new LinkedHashMap<>();
    private final SectorAPI sector=proxy(SectorAPI.class,(name,args)->switch(name){
        case "getPersistentData" -> save;
        case "getPlayerFleet" -> throw new AssertionError("unverified native inventory access");
        default -> null;
    });
    private final Map<String,String> host=CareerBoard.table(save,"sharedDebris");
    private final Map<String,String> local=SharedDebrisSalvage.localTable(sector,"A");
    private final List<String> text=new ArrayList<>();
    private final AtomicBoolean left=new AtomicBoolean();
    private DebrisReconciliation guard(){return new DebrisReconciliation(sector,"H",()->900000);}
    private Map<String,Object> row(String state){
        return new LinkedHashMap<>(Map.of("location","system","field","debris","nonce",NONCE,
                "owner","A","cursor",BEFORE,"state",state));
    }
    private InteractionDialogAPI dialog(String type){
        var target=proxy(SectorEntityToken.class,(name,args)->"getCustomEntityType".equals(name)?type:null);
        var panel=proxy(TextPanelAPI.class,(name,args)->{if ("addPara".equals(name)) text.add((String)args[0]);return null;});
        var options=proxy(OptionPanelAPI.class,(name,args)->null);
        return proxy(InteractionDialogAPI.class,(name,args)->switch(name){
            case "getInteractionTarget" -> target;
            case "getTextPanel" -> panel;
            case "getOptionPanel" -> options;
            case "dismiss" -> {left.set(true);yield null;}
            default -> null;
        });
    }
    @ParameterizedTest @ValueSource(strings={"H","A","B","C"})
    void noPlayerCanStartAChargeWithoutAnIndependentSource(String actor) {
        for (var verb:List.of("CLAIM","BEGIN","FINISH","CANCEL")) {
            var req=row("HELD");req.put("verb",verb);
            assertEquals("BLOCKED",guard().authority(actor,req).get("decision"));
        }
        assertTrue(host.isEmpty());
        assertTrue(local.isEmpty());
    }
    @Test void unresolvedFieldInAnActiveRoomShowsTheReasonAndAllowsClosing() {
        var d=dialog(Entities.DEBRIS_FIELD_SHARED);
        var gate=guard();
        for (var choice:List.of("salSalvage","salPerform","coopDebrisRetry")) gate.execute(d,choice);
        assertEquals(3,text.size());
        assertTrue(text.stream().allMatch(line -> line.contains("暂不能新开打捞")));
        gate.execute(d,"coopDebrisCancel");
        assertTrue(left.get());
        assertTrue(host.isEmpty());
        assertTrue(local.isEmpty());
    }
    @Test void registeredCommandInterceptsBothNativeOptionsWhenACoopSaveHasNoLiveLink(){
        var before=com.fs.starfarer.api.Global.getSector();
        try {
            com.fs.starfarer.api.Global.setSector(sector);
            save.put(CoopSeedSync.PERSISTENT_CAMPAIGN_ID,"campaign-A");
            var d=dialog(Entities.DEBRIS_FIELD_SHARED);
            var command=new com.fs.starfarer.api.impl.campaign.rulecmd.CoopSharedDebris();
            for (var choice:List.of("salSalvage","salPerform")) {
                for (var mode:List.of("matches","run")) {
                    assertTrue(command.execute("coopSharedDebrisSalvage",d,List.of(
                            new com.fs.starfarer.api.util.Misc.Token(mode,com.fs.starfarer.api.util.Misc.TokenType.LITERAL),
                            new com.fs.starfarer.api.util.Misc.Token(choice,com.fs.starfarer.api.util.Misc.TokenType.LITERAL)),Map.of()));
                }
            }
            assertEquals(2,text.size());
            assertTrue(host.isEmpty());assertTrue(local.isEmpty());
        } finally { com.fs.starfarer.api.Global.setSector(before); }
    }
    @Test void uninitializedOrOfflineCoopCannotFallThroughToTheNativeRule(){
        var d=dialog(Entities.DEBRIS_FIELD_SHARED);
        assertFalse(CoopCareerIntel.debris(sector,d,Map.of(),"salSalvage",true),"ordinary single player");
        save.put(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID,"A");
        assertFalse(CoopCareerIntel.debris(sector,dialog("other"),Map.of(),"salSalvage",true));
        assertFalse(CoopCareerIntel.debris(sector,d,Map.of(),"unrelated",true));
        for (var op:List.of("salSalvage","salPerform","coopDebrisRetry")) {
            assertTrue(CoopCareerIntel.debris(sector,d,Map.of(),op,false));
            assertTrue(CoopCareerIntel.debris(sector,d,Map.of(),op,true));
        }
        assertEquals(3,text.size());assertTrue(text.get(0).contains("暂不能"));
        assertTrue(CoopCareerIntel.debris(sector,d,Map.of(),"coopDebrisCancel",true));
        assertTrue(left.get());assertTrue(host.isEmpty());assertTrue(local.isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"WRITING","LEGACY","HELD","UNRECOGNIZED"})
    void noOldOrIncompleteEvidenceCanBeCancelledOrMadeTerminal(String state){
        var prior=row(state);
        if(!state.equals("HELD"))prior.put("until",120000);
        host.put(K,json(prior));
        guard().reconcileAuthority();
        var first=host.get(K);
        var retained=CoopJson.parseObject(first);
        assertEquals("RECONCILING",retained.get("state"));
        assertEquals(state,retained.get("reviewFrom"));
        assertEquals(NONCE,retained.get("operationId"));
        assertEquals("A",retained.get("owner"));
        assertEquals(BEFORE,retained.get("cursor"));
        for(int i=0;i<2;i++)for(String verb:List.of("CANCEL","BEGIN","FINISH","CLAIM")){
            var msg=row(state);msg.put("verb",verb);msg.put("cursor",AFTER);
            assertEquals("REVIEW",guard().authority("A",msg).get("decision"));
            msg.put("nonce",UUID.randomUUID().toString());
            assertEquals("DENIED",guard().authority("B",msg).get("decision"));
            guard().reconcileAuthority();
            assertEquals(first,host.get(K));
        }
        assertTrue(CareerBoard.table(save,"sharedDebrisCancelled").isEmpty());
    }
    @ParameterizedTest @ValueSource(strings={"CHECKING_ACCIDENTS","PERFORMING","CANCEL","AUTHORIZED","STARTING","ACCIDENTS"})
    void lateRepliesAndAnImportedCursorCannotEraseOrReauthorizeAPendingOperation(String state){
        var prior=row(state);prior.put("beforeAccidents","500:0x1.f4p8");
        local.put(K,json(prior));
        var check=new DebrisReconciliation(sector,"A",()->1);
        check.flush();
        String raw=local.get(K);
        var retained=CoopJson.parseObject(raw);
        assertEquals("RECONCILING",retained.get("state"));
        assertEquals("500:0x1.f4p8",retained.get("beforeAccidents"));
        assertEquals(NONCE,retained.get("operationId"));
        for (String decision:List.of("AUTHORIZED","CANCELLED","DONE","TAKEN","GRANTED")){
            var msg=row(state);msg.put("decision",decision);msg.put("cursor",AFTER);check.result(msg);
            assertEquals(raw,local.get(K));
        }
        var old=row("DONE");old.put("cursor",AFTER);
        SharedDebrisSalvage.restoreProofs(sector,"A",Map.of(K,json(old))).run();
        assertEquals(raw,local.get(K));
    }
    @Test void preStartHoldCanCancelButCannotStart(){
        var held=row("HELD");held.put("until",950000);
        host.put(K,json(held));
        held.put("verb","BEGIN");
        assertEquals("BLOCKED",guard().authority("A",held).get("decision"));
        held.put("verb","CANCEL");
        assertEquals("BLOCKED",guard().authority("B",held).get("decision"));
        assertEquals(1,host.size());
        assertEquals("CANCELLED",guard().authority("A",held).get("decision"));
        assertTrue(host.isEmpty());
        assertEquals("BLOCKED",guard().authority("A",held).get("decision"));
        assertEquals(1,CareerBoard.table(save,"sharedDebrisCancelled").size());
    }
    @Test void delayedAuthorizationCannotUpgradeAProvisionalReservation(){
        var pending=row("GRANTED");local.put(K,json(pending));
        var msg=row("AUTHORIZED");msg.put("decision","AUTHORIZED");
        new DebrisReconciliation(sector,"A",()->0).result(msg);
        assertEquals(json(pending),local.get(K));
        var old=row("HELD");old.put("until",1);host.put(K,json(old));
        msg.put("verb","BEGIN");
        assertEquals("BLOCKED",guard().authority("A",msg).get("decision"));
        assertTrue(host.isEmpty());
        assertEquals(1,CareerBoard.table(save,"sharedDebrisCancelled").size());
    }
    @Test void existingSettledReceiptsRemainReadableAndCannotReopen(){
        var done=row("DONE");done.put("cursor",AFTER);host.put(K,json(done));
        var saved=host.get(K);
        for(var verb:List.of("CLAIM","BEGIN","CANCEL","FINISH")){
            var req=row("HELD");req.put("verb",verb);
            assertEquals("DONE",guard().authority("A",req).get("decision"));
            assertEquals("TAKEN",guard().authority("B",req).get("decision"));
            assertEquals(saved,host.get(K));
        }
    }
    @Test void aDamagedRecordCannotBeSilentlyRecreatedOrFreezeAnotherField(){
        host.put(K,"{bad");host.put("other",json(row("WRITING")));
        var g=guard();g.reconcileAuthority();
        assertEquals("{bad",host.get(K));
        assertEquals("RECONCILING",CoopJson.parseObject(host.get("other")).get("state"));
        var request=row("HELD");request.put("verb","CANCEL");
        assertEquals("REVIEW",g.authority("A",request).get("decision"));
        assertEquals("{bad",host.get(K));
    }
}
