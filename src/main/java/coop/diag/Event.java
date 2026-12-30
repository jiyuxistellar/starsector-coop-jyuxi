package coop.diag;

import java.time.*;
import java.util.*;
import java.util.regex.*;

/** Input boundary: reconstruct exclusively the diagnostic V1 business fields. */
final class Event {
    static final String ID="[0-9a-f]{20}";
    static final String REF="(?:H|G|LOCAL)\\.[0-9a-f]{16}\\.[0-9]{1,18}";
    static final String HEX="(?:[0-9a-f]{12}|[0-9a-f]{40}|[0-9a-f]{64})";
    static final String CODE="[A-Z][A-Z0-9_.:-]{0,79}";
    static final String LOC="(?:(?:coop|java|javax|jdk|com\\.fs\\.starfarer|org\\.lwjgl)\\.)?[A-Za-z_$][A-Za-z0-9_$.]{0,148}\\.[a-zA-Z_$<>][A-Za-z0-9_$<>]{0,88}#[1-9][0-9]{0,6}";
    static final Set<String> topics=Set.of("SESSION","START","BATTLE","CR","REWARD","SAVE","CAREER","PAUSE","INPUT","ERROR","MARK","LOSS","ASSET");
    static final Set<String> results=Set.of("OK","INFO","HOLD","SKIP","FAIL","UNKNOWN");
    static final Set<String> fields=words("v testId run seat seq utc zone monoNs build topic point stage result reason eventId parent op round ship actor generation data source exception stack");
    static final Set<String> ids=words("action actionId world worldId branch branchId room roomId session battle battleId combat encounter request requestId targetId player playerId memberId entityId mirrorId fleetId originalId trackerId ownerId operation saveId parentGen prevGen parentGeneration original rawId tx job scopeId controlId dialogId sceneId taskId ledger ledgerId checkpointId objectId opId");
    static final Set<String> links=words("sourceEvent priorEvent writerEvent triggerEvent causeEvent readEvent lastValidEvent firstEvent parentEvent");
    static final Set<String> hashes=words("jar mainJar loadedJar coopJar addon addonJar config configHash addonHash gameHash installedJar installHash loadedHash manifest packageHash dependencyHash dependencies modsHash jarSha jarSha256 addonSha configSha depsSha gameSha installSha loadedSha buildHash apiHash scriptHash apiJarHash vmHash vmScriptHash hash sha256 commit revision sourceCommit");
    static final Set<String> facts=words("""
        rttMs p95Ms cadenceHz historySize eventSize rule expected actual unit before after observed check exceptionAllowed basis effect conn term deadlineMs remainingMs retry subtype cut versionBefore versionAfter applied dedup rebuildable sideEffect owner authority writer target thread clockErrorMs dropped
        clockSkewMs zoneMs durationMs elapsedMs budgetMs timeoutMs waitMs costMs timeMs startedMs endMs attempt seqNo msgSeq messageSeq recheck rechecks limit count previous current old next value prev delta amount threshold valueType oldVersion newVersion version sourceVersion
        actor initiator sender receiver recipient operator executor selector role mode configMode game gameVersion java javaVersion nativeMode official profile preset buildType buildId mod modVersion installed loaded launcher addonVersion active started stopped safe flushed persisted lastSafeSeq loss lost skipped truncated gap queueDepth overflow segment
        scene dialog layer page control button actionType trigger mouse bound callback visible shown chosen selected selection pre post from to visibleBefore visibleAfter callbackOnly route local automatic ai delegate remote context launcherReady ready bothReady readyMs distance x y reinforcement reinforcements enemies seed seedId size age system created createCount targetCount grantCount fuel supplies crew credits wolf kite newGame reconnect cold load
        committed invited accepted eligible valid authorized revoked permitted authoritySeat deployment deployed deployedCount inPlay retained reserve participant participants registered registration roster rosterCount frozen freeze collected complete collectionClosed confirmed acceptedCount unused alive unique ambiguity ambiguous eligibleCount eligibleBefore eligibleAfter priorPaid excluding excluded exceptionType exceptionCode
        originalShip entity member originalMember mirror mirrored localMirror localIdentity isLocal engine tracker fleet origin source originalSource nativeSource sourceRead sourceNull nativeReady matched identity same sameShip sameMember sameObject sameRound sameTracker sameOwner sameSource frame firstFrame first nextFrame bound binding recovery recoveryBattle recoveryRound witness seen observedOnce reasonCode phase stage pathCode status result actionKind selectedBranch branchCode missing hasSource hasBattle hasBinding read readback written replaced removed replacement validBefore validAfter changed lastValid prior sourceBefore sourceAfter bindingBefore bindingAfter lookup key hit map lookupResult filter conflict permittedSkip evaluated shortCircuit expectedNext
        cr base effective baseCr effectiveCr tacticalCr preCr postCr cap damage hp hull lossType disabled destroyed retreated cost charge debit fee paid due owed actualDebit paidBefore paidAfter payable pending actualCredit credited actualPaid appliedFee account receipt receiptSeen acknowledged ack ackCount repair repairAllowed repairExecuted quote item loot xp contract reward pool countBefore countAfter personal
        requestKind saveKind operationKind kind channel business subType classCode generated queued sent arrived received parsed processed handled acceptedAt appliedAt hasEffect effectKnown sideEffects change idle sameText comparison deduplicated cutRelation beforeCut afterCut cutSeq barrier barrierId budgetLeftMs responseMs latencyMs atDeadline deadlineHit retries decision refused rejected published publishedBefore pointer oldValid unlocked restrictions continued confirmedBy canContinue failed temporary validation writtenCount allAck completeAck ackSeen canRebuild reasonBasis mask
        paused pausedBefore pausedAfter pauseOwner pauseSource holder requester scope overlap holders held acquired released release remaining controlHeld controlReturned nativeUi market dialogOpen returnTo mapPaused stopType handledBy downgrade cause caught throwPoint catchPoint fallback
        artifact payer screen display displayed saveGen stagedGen publishedGen genState stackTruncated originalLedger sameBattle sameLedger sameActor object sourceId sourceState bodyRead flagRead stateBefore stateAfter pendingAmount debitBasis previousState actualState reported recorded sourceKnown actionResult requested readBack reasonKind targetVersion assetVersion identityState primary eventCount n id ok found activeCount entered native deployedHere zero lostCount endFlag readyCount changes start stop identityMatch countAfter capture ownerMatch firstBound priorBound identityKnown verified report outcome firstSeen loadState gameMode econ clockError errorMs waiting missingCount droppedCount droppedEvents writtenSeq lastSeq currentSeq healthy prevRun
        """);
    private static final Pattern NUM=Pattern.compile("-?(?:[0-9]{1,20}(?:\\.[0-9]{1,14})?|\\.[0-9]{1,14})(?:[eE][+-]?[0-9]{1,3})?");
    private static final Pattern SAFE=Pattern.compile("(?:"+ID+"|"+REF+"|"+CODE+"|true|false|null|unknown|none|yes|no|ok|na|[vV]?[0-9]{1,4}(?:\\.[0-9]{1,4}){1,4}[a-z]?(?:-RC[0-9]{1,2})?|H\\+G1|G1\\+H|ms|ns|s|pct|cr|credits|count|main|game|launcher|-)");
    static Set<String> words(String s){return Set.copyOf(Arrays.asList(s.strip().split("\\s+")));}
    static boolean unknown(String s){return s==null||s.isBlank()||Set.of("UNKNOWN","unknown","-","?","NA","N_A","NOT_OBSERVED","NOT_EVALUATED","UNAVAILABLE","UNSEEN","REDACTED").contains(s);}
    static boolean anonymous(String s){return s!=null && s.matches(ID);}
    static boolean number(String s){return s!=null&&NUM.matcher(s).matches();}
    static String safeLoc(String v){return v!=null&&v.length()<250&&v.matches(LOC)?v:"";}
    static String safeCode(String v){return v!=null&&v.matches(CODE)?v:"";}
    static boolean identifier(String s){return anonymous(s)||s.matches("H|G|LOCAL|AI|SYSTEM|AUTO|LOCAL|REMOTE|HOST|GUEST|NATIVE|SERVER|USER|PLAYER|NONE|BOTH|CALLBACK");}
    private static String fact(String k,String v,boolean install){
        if(!facts.contains(k)&&!links.contains(k)&&!ids.contains(k)&&!hashes.contains(k))return null;
        if(v.isEmpty()||v.matches("-|UNKNOWN|NOT_OBSERVED|UNAVAILABLE|NOT_EVALUATED|NA|N_A|NULL|NONE|UNBOUND|NOT_TRIGGERED|NO_ACCESS|LOST|UNCHANGED"))return v;
        if(links.contains(k))return v.matches(REF)?v:null;
        if(install&&(hashes.contains(k)||k.equals("game")||k.equals("javaVersion")))return v.matches("[a-f0-9]{64}")?v:null;
        if(hashes.contains(k))return v.matches(HEX)?v:null;
        if(k.equals("java")||k.equals("javaVersion"))return v.matches("[0-9]{1,4}(?:\\.[0-9]{1,6}){0,4}(?:[_+-][0-9]{1,5})?")?v:null;
        if(k.equals("outcome")&&v.matches("saved|deferred|abandoned"))return v;
        if(k.equals("conn")||k.endsWith("Gen"))return anonymous(v)||v.matches("-?[0-9]{1,19}")?v:null;
        if(ids.contains(k))return anonymous(v)||v.matches("[0-9]{1,12}")?v:null;
        if(v.length()>120)return null;
        if(k.equals("actualCredit"))return number(v)?v:null;
        if(k.equals("credited"))return v.matches("true|false")?v:null;
        if(k.equals("prevRun")&&v.matches("[a-f0-9]{16}"))return v;
        if(k.equals("seed")&&v.equals("MN-987654321"))return v;
        if(k.equals("thread")&&v.matches("Thread-[0-9]{1,6}|AWT-EventQueue-[0-9]+|LWJGL|main|GameThread"))return v;
        if((k.equals("throwPoint")||k.equals("catchPoint")||k.equals("writer"))&&!safeLoc(v).isEmpty())return v;
        if(SAFE.matcher(v).matches()||number(v))return v;
        return null;
    }
    private String stack(String v){
        StringJoiner j=new StringJoiner("|");int n=0;
        for(String frame:v.split("[|;,\\r\\n]+")){
            if(frame.isEmpty())continue;
            frame=frame.strip().replaceFirst("^at +","");
            if(frame.length()<270)frame=frame.replaceFirst("\\([A-Za-z_$0-9]+\\.java:([0-9]+)\\)$","#$1");
            if(++n>128){redactions++;stackCut=true;break;}
            if(!safeLoc(frame).isEmpty()||frame.matches("(?:causedBy=)?(?:[a-zA-Z_$][A-Za-z0-9_$.]{0,132})(?:Exception|Error|Throwable)"))j.add(frame);
            else redactions++;
        }
        return j.toString();
    }
    final Map<String,String> m=new LinkedHashMap<>(),d=new LinkedHashMap<>();
    final String path;
    final long inputLine,rawLine,seq;
    final Instant time;
    int redactions=0;
    boolean stackCut;
    String code="",ruleAt="",ref="";
    int index;
    Event(Map<String,String> raw, String test, String seat, String run,String path,long inputLine,long rawLine){
        this.path=path;this.inputLine=inputLine;this.rawLine=rawLine;
        if(!test.equals(raw.get("testId"))||!seat.equals(raw.get("seat"))||!run.equals(raw.get("run"))||!"1".equals(raw.get("v")))throw new IllegalArgumentException();
        String s=raw.getOrDefault("seq","");
        if(!s.matches("0|[1-9][0-9]{0,17}"))throw new IllegalArgumentException();
        seq=Long.parseLong(s);
        String event=seat+"."+run+"."+seq;
        if(!event.equals(raw.get("eventId")))throw new IllegalArgumentException();
        for(var p:raw.entrySet()){
            String k=p.getKey(),v=p.getValue();
            if(!fields.contains(k)){redactions++;continue;}
            if(v.isBlank()){m.put(k,"");continue;}
            boolean valid=switch(k){
                case "v","testId","run","seat","seq","eventId" -> true;
                case "utc" -> v.length()<=35&&v.endsWith("Z")&&Instant.parse(v)!=null;
                case "zone" -> v.matches("Z|[+-][0-9]{2}:?[0-9]{2}")&&ZoneOffset.of(v)!=null;
                case "monoNs" -> v.matches("-?[0-9]{1,19}")&&Long.parseLong(v)>=Long.MIN_VALUE;
                case "build" -> v.matches("[0-9a-f]{12}");
                case "topic" -> topics.contains(v);
                case "point","stage","reason" -> v.matches(CODE);
                case "result" -> results.contains(v);
                case "parent" -> v.matches(REF);
                case "op","round","ship","generation" -> anonymous(v)||v.matches("[0-9]{1,12}");
                case "actor" -> identifier(v);
                case "source" -> !safeLoc(v).isEmpty();
                case "exception" -> v.matches("[A-Za-z_$][a-zA-Z_$.0-9]{0,150}(?:Exception|Error|Throwable)");
                case "stack" -> {v=stack(v);yield !v.isEmpty();}
                case "data" -> {
                    var pairs=new StringJoiner(" ");
                    Set<String> bad=new HashSet<>();
                    for(String item:v.strip().split("\\s+")){
                        int at=item.indexOf('=');
                        if(at<1||d.size()>=160){redactions++;continue;}
                        String name=item.substring(0,at),scalar=item.substring(at+1);
                        String value=fact(name,scalar,"PAYLOAD_CHECK".equals(raw.get("point")));
                        if(value==null||d.containsKey(name)||bad.contains(name)){redactions++;bad.add(name);d.remove(name);continue;}
                        d.put(name,value);
                    }
                    d.forEach((key,value)->pairs.add(key+"="+value));
                    v=pairs.toString();yield true;
                }
                default -> false;
            };
            if(valid)m.put(k,v);
            else if(!unknown(v))redactions++;
        }
        if(stackCut){d.put("stackTruncated","true");repack();}
        // The retired recorder put a second, mislabeled generation on these points.
        if(is("point","PROBE_BUILT REPLY_VERIFIED")&&!g("generation").isEmpty()){
            m.put("generation","");redactions++;
        }
        if(is("point","PREVIOUS_CUT CUT_READBACK")&&!f("conn").isEmpty()&&g("build").equals("62d11f8600c9")){
            d.remove("conn");redactions++;repack();
        }
        time=g("utc").isEmpty()?Instant.MAX:Instant.parse(g("utc"));
        code=g("source");ruleAt=f("rule");
        ref=id()+" @02-events/"+path+":"+rawLine+" (输入行 "+inputLine+")";
    }
    void repack(){
        StringJoiner items=new StringJoiner(" ");
        d.forEach((k,v)->items.add(k+"="+v));
        m.put("data",items.toString());
    }
    String value(String key){return g(key).isEmpty()?f(key):g(key);}
    String artifact(){return is("point","INSTALL_COMPARE CLASS_LOADED")?first("artifact","reason"):f("artifact");}
    String role(){return is("point","PAYLOAD_CHECK ENABLED_CONFIG")?f("actor"):first("actor","owner");}
    String generationScope(){
        if(is("point","PROBE_BUILT REPLY_VERIFIED"))return "";
        if(is("point","PREVIOUS_CUT"))return "PREVIOUS";
        if(is("point","CUT_READBACK"))return "STAGED";
        if(is("point","PUBLISHED_LOCAL")&&yes("published"))return "PUBLISHED";
        if(is("point","PERSONAL_RESULT REPORT_ACCEPTED"))return is("genState","PUBLISHED")&&!g("generation").isEmpty()?"PUBLISHED":"PERSONAL";
        return f("genState");
    }
    boolean simulated(){return is("profile","SIMULATED")||is("observed","OFFLINE")||is("reason","OFFLINE_SAMPLE");}
    String g(String key){return m.getOrDefault(key,"");}
    String f(String key){return d.getOrDefault(key,"");}
    String id(){return g("eventId");}
    String stream(){return g("seat")+"."+g("run");}
    String first(String... keys){
        for(String k:keys){String v=value(k);if(!unknown(v))return v;}
        return "";
    }
    boolean is(String k,String values){return Arrays.asList(values.split(" ")).contains(value(k));}
    boolean yes(String k){return is(k,"YES true TRUE 1 OK PRESENT VALID");}
    boolean no(String k){return is(k,"NO false FALSE 0 ABSENT INVALID");}
    String timeLocal(){
        if(time==Instant.MAX||g("zone").isEmpty())return "";
        try{return time.atOffset(ZoneOffset.of(g("zone"))).toString();}catch(DateTimeException e){return "";}
    }
    String utcDate(){return g("utc");}
}
