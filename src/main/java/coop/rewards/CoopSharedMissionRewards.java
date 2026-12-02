package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.GameState;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.DeliveryMissionIntel;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.presence.CoopMissionResultAccess;
import coop.rewards.CoopMissionPolicy.Kind;
import coop.rewards.CoopRewardJson.*;
import coop.net.*;
import coop.session.CoopSessionState;
import coop.util.CoopLog;
import java.util.*;
import java.util.function.BiConsumer;

/** Campaign-thread native-completion observer and reliable, per-task reward journal.
 * Only the actor executes the native mission. Other players receive scalar awards/information.
 * Reputation already uses CoopCampaignReplicator's native listener and must NOT be added again.
 */
final class CoopSharedMissionRewards {
    static final String LOCAL="coop.missionLocal.v1",HOST="coop.missionGrants.v1",RECEIPTS="coop.missionReceipts.v1",TRACKED="coop.missionTracked.v1";
    static final int CAPACITY=2048,MAX_CREDITS=1_000_000_000,MAX_XP=1_000_000_000;
    private static final String DELIVERY_CLASS=DeliveryMissionIntel.class.getName();
    private static final String MILITARY_BOUNTY="com.fs.starfarer.api.impl.campaign.missions.cb.MilitaryCustomBounty";
    private static final Set<String> CLOSED_WITHOUT_PAYMENT=Set.of("FAILED","CANCELLED","ABANDONED","EXPIRED");
    record Observation(String className,String title,boolean active,boolean finished,boolean success,boolean bar,
                       int maxCredits,int maxXp,int credits,int xp,String targetId,String targetName,String locationId,
                       String description,String nativeStatus,int deposit) {
        Observation(String className,String title,boolean active,boolean finished,boolean success,boolean bar,
                    int maxCredits,int maxXp,int credits,int xp,String targetId,String targetName,String locationId,String description) {
            this(className,title,active,finished,success,bar,maxCredits,maxXp,credits,xp,targetId,targetName,
                    locationId,description,finished?(success?"COMPLETED":"FAILED"):"ACCEPTED",0);
        }
    }
    interface Engine {
        Map<String,String> store(String key);
        Map<String,Object> tracked();
        List<?> missions();
        Observation read(Object mission);
        boolean campaign();
        boolean mapVisible();
        void award(int credits,int xp);
        void information(String key,ObjectValue grant);
        void message(String message);
    }
    private final CoopMessageTransport service;private final CoopSessionState session;
    private final BiConsumer<String,ObjectValue> send;private final Engine engine;private final Runnable assetsChanged;
    private long nextScan,nextRetry;
    private boolean noticesLoaded,existingTasksLoaded;
    private final Set<String> pendingNotices=new LinkedHashSet<>();
    CoopSharedMissionRewards(CoopMessageTransport service,CoopSessionState session,BiConsumer<String,ObjectValue> send,Runnable assetsChanged){this(service,session,send,assetsChanged,new NativeEngine());}
    CoopSharedMissionRewards(CoopMessageTransport service,CoopSessionState session,BiConsumer<String,ObjectValue> send,Runnable assetsChanged,Engine engine){this.service=service;this.session=session;this.send=send;this.assetsChanged=assetsChanged;this.engine=engine;}
    private boolean host(){return service.role()==CoopConnectionRole.HOST;}
    private String authority(){return host()?session.localPlayerId():session.remotePlayerId();}
    private String key(String id){return authority()+":"+id;}
    private ObjectValue row(String table,String id){String raw=engine.store(table).get(key(id));return raw==null?null:new ObjectValue(raw);}
    private void save(String table,ObjectValue row){String key=row.getString("authority")+":"+row.getString("id");var store=engine.store(table);if(!store.containsKey(key)&&store.size()>=CAPACITY)throw new IllegalStateException("mission journal full; retain save");store.put(key,row.toString());}
    private static String text(String value,int max){if(value==null)return "";if(value.length()>max)throw new IllegalArgumentException("mission text bounds");return value;}
    private static int amount(ObjectValue row,String field,int max){int n=row.getInt(field);if(n<0||n>max)throw new IllegalArgumentException("mission reward bounds");return n;}
    private static Kind kind(ObjectValue row){if(CoopMissionPolicy.isPersonalCommand(row.getString("class")))throw new IllegalArgumentException("personal native transaction cannot enter shared task rewards");Kind k=CoopMissionPolicy.forClass(row.getString("class"));if(k==null||k==Kind.PRIVATE)throw new IllegalArgumentException("unsupported mission class");return k;}
    private static void validate(ObjectValue row){
        for(String field:CoopMissionPolicy.forbiddenGrantFields())if(row.has(field))throw new IllegalArgumentException("progression/object payload is forbidden in scalar mission rewards: "+field);
        if(!row.getString("id").matches("[a-f0-9-]{36}")||row.getString("producer").isBlank()||row.getString("producer").length()>128)throw new IllegalArgumentException("mission identity");
        kind(row);text(row.getString("title"),512);text(row.getString("target"),256);text(row.getString("targetName"),512);text(row.getString("location"),256);text(row.getString("description"),4000);text(row.getString("sourceName"),128);
        if((row.getInt("credits")>0&&!CoopMissionPolicy.sharesComponent(row.getString("class"),CoopMissionPolicy.Component.CREDITS))||
           (row.getInt("xp")>0&&!CoopMissionPolicy.sharesComponent(row.getString("class"),CoopMissionPolicy.Component.EXPERIENCE)))throw new IllegalArgumentException("unsupported mission reward component");
        amount(row,"credits",MAX_CREDITS);amount(row,"xp",MAX_XP);amount(row,"maxCredits",MAX_CREDITS);amount(row,"maxXp",MAX_XP);
        if(row.has("deposit")){
            int deposit=amount(row,"deposit",MAX_CREDITS);
            if(!DELIVERY_CLASS.equals(row.getString("class"))||deposit==0
                    ||!row.getString("producer").equals(row.getString("depositPayer")))
                throw new IllegalArgumentException("invalid delivery deposit identity");
        }
        if(row.getInt("credits")>row.getInt("maxCredits")||row.getInt("xp")>row.getInt("maxXp"))throw new IllegalArgumentException("mission exceeds enrollment");
        if(kind(row)==Kind.INFORMATION&&(row.getInt("credits")!=0||row.getInt("xp")!=0||row.getString("target").isBlank()))throw new IllegalArgumentException("information is not money/asset grant");
    }
    private boolean sameScope(ObjectValue a,ObjectValue b){return a.getString("producer").equals(b.getString("producer"))&&a.getString("class").equals(b.getString("class"))&&a.getInt("maxCredits")==b.getInt("maxCredits")&&a.getInt("maxXp")==b.getInt("maxXp")
            &&(!a.has("deposit")||!b.has("deposit")||a.getInt("deposit")==b.getInt("deposit"))
            &&(!DELIVERY_CLASS.equals(a.getString("class"))||a.getString("target").isEmpty()
                    ||a.getString("target").equals(b.getString("target")));}

    private static void stampDeposit(ObjectValue row,int deposit){
        if(deposit<=0)return;
        row.put("deposit",deposit).put("depositPayer",row.getString("producer"));
        setNativeStatus(row,"ACCEPTED");
    }
    private static void setNativeStatus(ObjectValue row,String status){
        row.put("nativeStatus",status);
        if(row.has("deposit")){
            String outcome=switch(status){
                case "ACCEPTED" -> "HELD";
                case "COMPLETED" -> "RETURNED";
                default -> "FORFEITED";
            };
            row.put("depositState",outcome);
        }
    }
    private static String status(ObjectValue row,String fallback){
        return row.has("nativeStatus")?row.getString("nativeStatus"):fallback;
    }
    /** Called after the existing bar claim is accepted, before its native handle is discarded. */
    void accepted(Object mission){if(mission!=null&&engine.campaign())enroll(mission,true);}

    /** A native host payout remains paid by the original mission. Only this sealed battle can narrow its recipients. */
    boolean pinRegisteredMilitaryBounty(Object mission, String round, Set<String> participants) {
        if (!host() || mission == null || !MILITARY_BOUNTY.equals(mission.getClass().getName())
                || round.isBlank() || participants.isEmpty() || participants.stream().anyMatch(String::isBlank)) return false;
        var recipients = new TreeSet<>(participants);
        recipients.add(session.localPlayerId());
        if (recipients.size() > 4) return false;
        for (var entry : engine.tracked().entrySet()) {
            if (entry.getValue() != mission || !entry.getKey().startsWith(authority()+":")) continue;
            String id = entry.getKey().substring(authority().length()+1);
            var watching = row(LOCAL, id);
            var registered = row(HOST, id);
            if (watching == null || registered == null || !"WATCHING".equals(watching.getString("phase"))
                    || !"REGISTERED".equals(registered.getString("phase")) || !sameScope(registered, watching)
                    || !MILITARY_BOUNTY.equals(registered.getString("class"))
                    || !session.localPlayerId().equals(registered.getString("producer"))
                    || !authority().equals(registered.getString("authority"))) return false;
            var sealed = new ArrayValue(recipients);
            if (registered.has("nativeBountyRound"))
                return round.equals(registered.getString("nativeBountyRound"))
                        && sealed.toString().equals(registered.getJSONArray("nativeBountyPlayers").toString());
            registered.put("nativeBountyRound", round).put("nativeBountyPlayers", sealed);
            save(HOST, registered);
            return true;
        }
        return false;
    }
    private void enroll(Object mission,boolean accepted){
        if(engine.tracked().containsValue(mission))return;
        Observation o=engine.read(mission);if(o==null)return;Kind k=CoopMissionPolicy.forClass(o.className());
        if(k==null||k==Kind.PRIVATE||(!accepted&&(!o.active()||o.finished()||o.bar())))return;
        if(engine.tracked().size()>=256)throw new IllegalStateException("active native mission cap");
        String id=UUID.randomUUID().toString();var p=new ObjectValue().put("id",id).put("authority",authority()).put("producer",session.localPlayerId())
            .put("class",o.className()).put("title",text(o.title(),512)).put("sourceName",text(session.localName(),128))
            .put("target",text(o.targetId(),256)).put("targetName",text(o.targetName(),512)).put("location",text(o.locationId(),256)).put("description",text(o.description(),4000))
            .put("maxCredits",k==Kind.INFORMATION?0:o.maxCredits()).put("maxXp",k==Kind.INFORMATION?0:o.maxXp()).put("credits",0).put("xp",0)
            .put("registered",false).put("phase","WATCHING");
        setNativeStatus(p,"ACCEPTED");
        stampDeposit(p,o.deposit());
        // INFO may not have a resolved target until the native exchange is completed.
        if(k!=Kind.INFORMATION)validate(p);
        save(LOCAL,p);engine.tracked().put(key(id),mission);nextScan=0;nextRetry=0;
    }
    void tick(){tick(System.currentTimeMillis());}
    void tick(long now) {
        if (!engine.campaign()) return;
        flushMessages();
        if (now >= nextScan) {
            nextScan = now + 1000;
            scanNativeMissions();
        }
        if (now < nextRetry) return;
        nextRetry = now + 5000;
        for (String raw : new ArrayList<>(engine.store(LOCAL).values())) retryLocal(new ObjectValue(raw));
        if (host()) {
            for (String raw : new ArrayList<>(engine.store(HOST).values())) payParticipants(new ObjectValue(raw));
        }
        if (!host()) {
            for (String raw : new ArrayList<>(engine.store(RECEIPTS).values())) retryRecipient(new ObjectValue(raw));
        }
        flushMessages();
    }

    private void scanNativeMissions() {
        for (Object mission : engine.missions()) {
            // On first load only, resume unfinished native missions already present in the save.
            Observation previous = existingTasksLoaded ? null : engine.read(mission);
            enroll(mission, previous != null && previous.active() && !previous.finished());
        }
        existingTasksLoaded = true;
        for (var entry : new ArrayList<>(engine.tracked().entrySet())) reconcileNative(entry.getKey(), entry.getValue());
    }

    private boolean localProducer(ObjectValue task) {
        return task != null && authority().equals(task.getString("authority"))
                && session.localPlayerId().equals(task.getString("producer"));
    }

    private void reconcileNative(String key, Object mission) {
        String id = key.substring(key.lastIndexOf(':') + 1);
        var task = row(LOCAL, id);
        if (!localProducer(task)) return;
        Observation observation = engine.read(mission);
        if (observation == null) {
            task.put("phase", "EXCLUDED");
            save(LOCAL, task);
            engine.tracked().remove(key);
            return;
        }
        Kind kind = kind(task);
        boolean informationReady = kind == Kind.INFORMATION && !observation.targetId().isBlank()
                && (observation.success() || observation.className().endsWith(".BlueprintIntel") && observation.active());
        if (!reconcileDeposit(id, task, observation) || !reconcileRoute(id, task, observation)) return;
        if (observation.finished() && !observation.success() && !informationReady) {
            String terminal = CLOSED_WITHOUT_PAYMENT.contains(observation.nativeStatus()) ? observation.nativeStatus() : "FAILED";
            setNativeStatus(task, terminal);
            task.put("phase", terminal);
        } else {
            if (!informationReady && (kind == Kind.INFORMATION || !observation.success())) return;
            if (!DELIVERY_CLASS.equals(observation.className())) deliveryRoute(task, observation.targetId(), observation.targetName(), observation.locationId());
            task.put("credits", kind == Kind.INFORMATION ? 0 : observation.credits())
                    .put("xp", kind == Kind.INFORMATION ? 0 : observation.xp())
                    .put("description", text(observation.description(), 4000)).put("phase", "COMPLETE");
            setNativeStatus(task, "COMPLETED");
            validate(task);
        }
        save(LOCAL, task);
        engine.tracked().remove(key);
        nextRetry = 0;
    }

    private boolean reconcileDeposit(String id, ObjectValue task, Observation observation) {
        if (observation.deposit() > 0 && !task.has("deposit")) {
            stampDeposit(task, observation.deposit());
            retryRegistration(task);
            return true;
        }
        if (!task.has("deposit") || observation.deposit() == task.getInt("deposit")) return true;
        CoopLog.warn(getClass(), "Coop native escrow changed unexpectedly task=" + id + "; completion deferred");
        return false;
    }

    private boolean reconcileRoute(String id, ObjectValue task, Observation observation) {
        if (!DELIVERY_CLASS.equals(observation.className()) || observation.targetId().isEmpty()) return true;
        String previous = task.getString("target");
        if (previous.isEmpty()) {
            deliveryRoute(task, observation.targetId(), observation.targetName(), observation.locationId());
            retryRegistration(task);
            return true;
        }
        if (previous.equals(observation.targetId())) return true;
        CoopLog.warn(getClass(), "Coop native freight destination changed unexpectedly task=" + id);
        return false;
    }

    private void retryRegistration(ObjectValue task) {
        task.put("registered", false);
        save(LOCAL, task);
        nextRetry = 0;
    }

    private void retryLocal(ObjectValue task) {
        if (!localProducer(task)) return;
        String phase = task.getString("phase");
        if (phase.equals("DONE") || phase.equals("EXCLUDED")) return;
        boolean terminal = CLOSED_WITHOUT_PAYMENT.contains(phase);
        if (terminal && task.has("closedAck") && task.getBoolean("closedAck")) return;
        var registration = new ObjectValue(task.toString()).put("action", "TASK_REGISTER").put("credits", 0).put("xp", 0);
        setNativeStatus(registration, "ACCEPTED");
        if (kind(task) == Kind.INFORMATION && task.getString("target").isBlank()) return;
        if (host()) {
            register(registration, session.localPlayerId());
            if (phase.equals("COMPLETE")) complete(task, session.localPlayerId());
            else if (terminal) {
                close(task, session.localPlayerId());
                task.put("closedAck", true);
                save(LOCAL, task);
            }
            return;
        }
        if (!task.getBoolean("registered")) send.accept("", registration);
        else if (phase.equals("COMPLETE")) send.accept("", new ObjectValue(task.toString()).put("action", "TASK_COMPLETE"));
        else if (terminal) send.accept("", new ObjectValue(task.toString()).put("action", "TASK_CLOSE").put("nativeStatus", phase));
    }

    private void payParticipants(ObjectValue grant) {
        if (!authority().equals(grant.getString("authority")) || !grant.getString("phase").equals("PAYING")) return;
        var players = grant.getJSONArray("players");
        var acknowledgments = grant.getJSONObject("acks");
        for (int index = 0; index < players.length(); index++) {
            String player = players.getString(index);
            if (acknowledgments.has(player)) continue;
            if (player.equals(session.localPlayerId())) {
                if (apply(grant)) acknowledgments.put(player, true);
            } else send.accept(player, new ObjectValue(grant.toString()).put("action", "TASK_GRANT").put("player", player));
        }
        boolean complete = true;
        for (int index = 0; index < players.length(); index++) complete &= acknowledgments.has(players.getString(index));
        if (complete) grant.put("phase", "PAID");
        save(HOST, grant);
    }

    private void retryRecipient(ObjectValue receipt) {
        if (!authority().equals(receipt.getString("authority")) || !receipt.has("grant")) return;
        if (receipt.has("ackSent") && receipt.getBoolean("ackSent")) return;
        var grant = receipt.getJSONObject("grant");
        if (apply(grant)) acknowledge(grant);
    }

    private void register(ObjectValue report,String sender){
        validate(report);if(!authority().equals(report.getString("authority"))||!sender.equals(report.getString("producer")))throw new IllegalArgumentException("foreign task registration");
        var old=row(HOST,report.getString("id"));if(old!=null&&!sameScope(old,report))throw new IllegalArgumentException("changed task permit");
        if(old==null){
            old=new ObjectValue(report.toString()).put("phase","REGISTERED");
            setNativeStatus(old,"ACCEPTED");
            save(HOST,old);
        }else if("REGISTERED".equals(old.getString("phase"))){
            boolean changed = false;
            if (report.has("deposit") && !old.has("deposit")) {
                stampDeposit(old, report.getInt("deposit"));
                changed = true;
            }
            if (DELIVERY_CLASS.equals(old.getString("class")) && old.getString("target").isEmpty()
                    && !report.getString("target").isEmpty()) {
                deliveryRoute(old, report.getString("target"), report.getString("targetName"), report.getString("location"));
                changed = true;
            }
            if (changed) save(HOST, old);
        }
        if(!sender.equals(session.localPlayerId()))send.accept(sender,new ObjectValue().put("action","TASK_REGISTERED").put("id",report.getString("id")));
    }
    private LinkedHashSet<String> roster(String producer){
        var players=new LinkedHashSet<String>();players.add(session.localPlayerId());players.add(producer);
        for(var peer:session.peerRegistry().snapshot())if(peer.handshakeValidated()&&peer.seedLocked()&&session.sessionId().equals(peer.sessionId()))players.add(peer.playerId());
        if(players.size()>4)throw new IllegalStateException("task player cap");return players;
    }
    private void complete(ObjectValue report,String sender){
        validate(report);var p=row(HOST,report.getString("id"));if(p==null||!sameScope(p,report)||!sender.equals(p.getString("producer"))||!authority().equals(report.getString("authority")))throw new IllegalArgumentException("unregistered native task result");
        if(!p.getString("phase").equals("REGISTERED")){
            if(CLOSED_WITHOUT_PAYMENT.contains(p.getString("phase")))throw new IllegalArgumentException("closed task cannot complete");
            if(p.getInt("credits")!=report.getInt("credits")||p.getInt("xp")!=report.getInt("xp")||!p.getString("target").equals(report.getString("target")))throw new IllegalArgumentException("changed completed task result");return;
        }
        var recipients = sender.equals(session.localPlayerId()) && MILITARY_BOUNTY.equals(p.getString("class"))
                && p.has("nativeBountyRound") ? p.getJSONArray("nativeBountyPlayers") : new ArrayValue(roster(sender));
        p.put("credits",report.getInt("credits")).put("xp",report.getInt("xp")).put("target",report.getString("target")).put("targetName",report.getString("targetName")).put("location",report.getString("location")).put("description",report.getString("description"))
            .put("phase","PAYING").put("players",recipients).put("acks",new ObjectValue());
        setNativeStatus(p,"COMPLETED");
        save(HOST,p);nextRetry=0;
        CoopLog.info(getClass(),"Coop mission completion id="+p.getString("id")+" class="+p.getString("class")+" producer="+sender+" creditsEach="+p.getInt("credits")+" xpEach="+p.getInt("xp")+" players="+p.getJSONArray("players").length());
    }
    private void close(ObjectValue report,String sender){
        validate(report);
        var p=row(HOST,report.getString("id"));
        String terminal=status(report,report.has("phase")?report.getString("phase"):"");
        if(p==null||!sameScope(p,report)||!sender.equals(p.getString("producer"))
                ||!authority().equals(report.getString("authority"))||!CLOSED_WITHOUT_PAYMENT.contains(terminal)
                ||"EXPIRED".equals(terminal)&&!DELIVERY_CLASS.equals(report.getString("class"))
                ||report.getInt("credits")!=0||report.getInt("xp")!=0)
            throw new IllegalArgumentException("invalid native task closure");
        String previous=p.getString("phase");
        if("REGISTERED".equals(previous)){
            p.put("phase",terminal);
            setNativeStatus(p,terminal);
            save(HOST,p);
        }else if(!terminal.equals(previous)){
            throw new IllegalArgumentException("changed terminal native task status");
        }
        if(!sender.equals(session.localPlayerId()))
            send.accept(sender,new ObjectValue().put("action","TASK_CLOSED").put("id",p.getString("id")).put("nativeStatus",terminal));
    }

    private static void deliveryRoute(ObjectValue row, String target, String name, String location) {
        row.put("target", text(target, 256)).put("targetName", text(name, 512)).put("location", text(location, 256));
    }

    private boolean apply(ObjectValue grant){
        validate(grant);String id=grant.getString("id");var old=row(RECEIPTS,id);
        if(old!=null){
            var before=old.getJSONObject("grant");if(!sameScope(before,grant)||before.getInt("credits")!=grant.getInt("credits")||before.getInt("xp")!=grant.getInt("xp")||!before.getString("target").equals(grant.getString("target")))throw new IllegalArgumentException("changed task grant");
            if(old.getString("phase").equals("APPLIED"))return true;if(old.getString("phase").equals("APPLYING"))return false;
        }
        if(!engine.campaign())return false;
        var receipt=new ObjectValue().put("id",id).put("authority",authority()).put("grant",grant).put("phase","WAITING").put("noticePending",false);
        if(old!=null)receipt=old;
        save(RECEIPTS,receipt);
        boolean nativeActor=session.localPlayerId().equals(grant.getString("producer"));
        if(nativeActor){var local=row(LOCAL,id);if(local==null||!local.getString("phase").equals("COMPLETE")||local.getInt("credits")!=grant.getInt("credits")||local.getInt("xp")!=grant.getInt("xp"))throw new IllegalArgumentException("native reward offset missing");}
        receipt.put("phase","APPLYING");save(RECEIPTS,receipt);
        try{
            if(kind(grant)==Kind.INFORMATION){if(!nativeActor)engine.information(key(id),grant);}
            else if(!nativeActor)engine.award(grant.getInt("credits"),grant.getInt("xp"));
            receipt.put("phase","APPLIED").put("noticePending",true);save(RECEIPTS,receipt);pendingNotices.add(id);
            if(nativeActor){var local=row(LOCAL,id);local.put("phase","DONE");save(LOCAL,local);}
            assetsChanged.run();return true;
        }catch(RuntimeException|LinkageError ex){CoopLog.warn(getClass(),"Coop task grant uncertain; no blind replay id="+id,ex);return false;}
    }
    private void acknowledge(ObjectValue grant){
        send.accept("",new ObjectValue().put("action","TASK_ACK").put("id",grant.getString("id")));
        var receipt=row(RECEIPTS,grant.getString("id"));receipt.put("ackSent",true);save(RECEIPTS,receipt);
    }
    private void flushMessages(){
        if(!engine.mapVisible())return;
        // Hydrate once after load, then visit only actual pending notifications, never the entire
        // historical ledger every frame. The durable flag survives closing a market or reconnect.
        if(!noticesLoaded){for(String raw:engine.store(RECEIPTS).values()){
            var r=new ObjectValue(raw);if(authority().equals(r.getString("authority"))&&r.getBoolean("noticePending"))pendingNotices.add(r.getString("id"));
        }noticesLoaded=true;}
        for(String id:new ArrayList<>(pendingNotices)){
            var r=row(RECEIPTS,id);if(r==null||!r.getBoolean("noticePending")){pendingNotices.remove(id);continue;}
            var p=r.getJSONObject("grant");String message=kind(p).message;if(kind(p).sharedReward())message+="（"+p.getInt("credits")+" 星币，"+p.getInt("xp")+" 任务经验）";
            engine.message(message);r.put("noticePending",false);save(RECEIPTS,r);pendingNotices.remove(id);
        }
    }
    boolean handle(String action, ObjectValue body, String sender) {
        if (!action.startsWith("TASK_")) return false;
        if (host()) receiveMissionReport(action, body, sender);
        else if (authority().equals(sender)) receiveMissionReceipt(action, body);
        return true;
    }

    private void receiveMissionReport(String action, ObjectValue body, String sender) {
        if (!sender.equals(session.localPlayerId())) {
            var peer = session.peerRegistry().find(sender).orElse(null);
            if (peer == null || !peer.handshakeValidated() || !peer.seedLocked() || !session.sessionId().equals(peer.sessionId()))
                throw new IllegalArgumentException("unready mission peer");
        }
        switch (action) {
            case "TASK_REGISTER" -> register(body, sender);
            case "TASK_COMPLETE" -> complete(body, sender);
            case "TASK_CLOSE" -> close(body, sender);
            case "TASK_ACK" -> acknowledgeParticipant(body.getString("id"), sender);
            default -> { }
        }
    }

    private void acknowledgeParticipant(String id, String sender) {
        var grant = row(HOST, id);
        if (grant == null || !grant.has("players")) return;
        var players = grant.getJSONArray("players");
        for (int index = 0; index < players.length(); index++) {
            if (!sender.equals(players.getString(index))) continue;
            grant.getJSONObject("acks").put(sender, true);
            save(HOST, grant);
            return;
        }
    }

    private void receiveMissionReceipt(String action, ObjectValue body) {
        switch (action) {
            case "TASK_REGISTERED" -> {
                var task = row(LOCAL, body.getString("id"));
                if (task != null) {
                    task.put("registered", true);
                    save(LOCAL, task);
                    nextRetry = 0;
                }
            }
            case "TASK_CLOSED" -> {
                var task = row(LOCAL, body.getString("id"));
                String terminal = body.getString("nativeStatus");
                if (task != null && CLOSED_WITHOUT_PAYMENT.contains(terminal) && terminal.equals(task.getString("phase"))) {
                    task.put("closedAck", true);
                    save(LOCAL, task);
                }
            }
            case "TASK_GRANT" -> receiveGrant(body);
            default -> { }
        }
    }

    private void receiveGrant(ObjectValue body) {
        if(!authority().equals(body.getString("authority"))||!session.localPlayerId().equals(body.getString("player")))throw new IllegalArgumentException("foreign mission grant");
        validate(body);var old=row(RECEIPTS,body.getString("id"));
        if(old==null)save(RECEIPTS,new ObjectValue().put("id",body.getString("id")).put("authority",authority()).put("grant",body).put("phase","WAITING").put("noticePending",false));
        if(apply(body))acknowledge(body);
    }


    static final class NativeEngine implements Engine {
        @SuppressWarnings("unchecked") public Map<String,String> store(String key){return (Map<String,String>)Global.getSector().getPersistentData().computeIfAbsent(key,k->new LinkedHashMap<String,String>());}
        @SuppressWarnings("unchecked") public Map<String,Object> tracked(){return (Map<String,Object>)Global.getSector().getPersistentData().computeIfAbsent(TRACKED,k->new LinkedHashMap<String,Object>());}
        public List<?> missions(){var manager=Global.getSector().getIntelManager();return manager==null?List.of():manager.getIntel();}
        public boolean campaign(){return Global.getSector()!=null&&Global.getSettings()!=null&&Global.getSettings().getCurrentState()==GameState.CAMPAIGN;}
        public boolean mapVisible(){var ui=Global.getSector()==null?null:Global.getSector().getCampaignUI();return campaign()&&ui!=null&&!ui.isShowingDialog()&&ui.getCurrentCoreTab()==null;}
        public Observation read(Object obj){
            Kind policy=CoopMissionPolicy.forClass(obj.getClass().getName());if(policy==null||policy==Kind.PRIVATE)return null;
            if(coop.career.CoopGuestMilitaryBounty.owns(Global.getSector(), obj))return null;
            if (obj instanceof BaseHubMission mission) return readHub(mission, policy);
            if (obj instanceof BaseMissionIntel mission) return readBulletin(mission);
            return null;
        }

        private Observation readHub(BaseHubMission m, Kind policy) {
            if(!CoopMissionPolicy.acceptsSpec(m.getClass().getName(),m.getMissionId()))return null;
            var r=CoopMissionResultAccess.result(m);boolean nativeEnded=m.isEnding()||m.isEnded();var target=policy==Kind.INFORMATION?CoopMissionResultAccess.informationTarget(m):m.getMapLocation(null);
            int external=m instanceof com.fs.starfarer.api.impl.campaign.missions.ProcurementMission procurement?CoopMissionResultAccess.procurementContractPayment(procurement):0;
            int maximum=Math.addExact(Math.max(0,m.getCreditsReward()),external),paid=r==null?0:Math.addExact(Math.max(0,r.reward),external);
            if (m instanceof com.fs.starfarer.api.impl.campaign.missions.ProcurementMission procurement
                    && coop.career.NativeProcurementHandoff.routedPayout(Global.getSector(), procurement)) paid = 0;
            String targetName=target==null?"":Objects.toString(target.getName(),"");if(target!=null&&target.getContainingLocation()!=null)targetName+=" · "+target.getContainingLocation().getName();
            boolean finished=r!=null&&nativeEnded;
            boolean success=finished&&r.success;
            String nativeStatus=finished?(success?"COMPLETED":hubTerminalStatus(m.getCurrentStage())):"ACCEPTED";
            return new Observation(m.getClass().getName(),m.getSmallDescriptionTitle(),!nativeEnded,finished,success,CoopMissionResultAccess.bar(m),maximum,Math.max(0,m.getXPReward()),paid,r==null?0:Math.max(0,r.xp),target==null?"":Objects.toString(target.getId(),""),targetName,target==null||target.getContainingLocation()==null?"":Objects.toString(target.getContainingLocation().getId(),""),policy==Kind.INFORMATION?Objects.toString(m.getBlurbText(),""):"",nativeStatus,0);
        }

        private Observation readBulletin(BaseMissionIntel m) {
            var r=m.getMissionResult();
            int max=0,payment=r==null?0:Math.max(0,r.payment),deposit=0;
            if (m instanceof com.fs.starfarer.api.impl.campaign.intel.AnalyzeEntityMissionIntel analysis
                    && coop.career.NativeSensorTask.routedPayout(Global.getSector(), analysis)) payment = 0;
            String target = "", targetName = "", location = "";
            String nativeStatus=m.isCompleted()?"COMPLETED":m.isAbandoned()?"ABANDONED":m.isCancelled()?"CANCELLED":m.isFailed()?"FAILED":"ACCEPTED";
            if(m instanceof DeliveryMissionIntel d){
                var event=d.getEvent();
                max=event.getReward();
                deposit=event.getEscrow();
                if(r!=null&&m.isCompleted())payment=coop.career.NativeLegacyFreight.routedPayout(Global.getSector(), d)
                        ? 0 : CoopMissionPolicy.netDeliveryReward(payment,deposit);
                var market = event.getDestination();
                if (market != null) {
                    target = Objects.toString(market.getId(), "");
                    targetName = Objects.toString(market.getName(), "");
                    var where = market.getContainingLocation();
                    if (where != null) location = Objects.toString(where.getId(), "");
                }
                Float duration = d.getDuration();
                float elapsed = d.getElapsedDays();
                if (d.isFailed() && r != null && duration != null && Float.isFinite(duration) && duration > 0
                        && Float.isFinite(elapsed) && elapsed >= duration) nativeStatus = "EXPIRED";
            }else if(m instanceof com.fs.starfarer.api.impl.campaign.intel.ProcurementMissionIntel procurement)max=CoopMissionResultAccess.procurementIntelPayment(procurement);
            else max=CoopMissionResultAccess.explorationReward(m);
            return new Observation(m.getClass().getName(),m.getSmallDescriptionTitle(),m.isAccepted(),r!=null,m.isCompleted(),false,Math.max(0,max),0,payment,0,target,targetName,location,"",nativeStatus,deposit);
        }

        private static String hubTerminalStatus(Object stage){
            if(stage instanceof Enum<?> value){
                if(value.name().contains("ABANDON"))return "ABANDONED";
                if(value.name().contains("CANCEL"))return "CANCELLED";
            }
            return "FAILED";
        }
        public void award(int credits,int xp){var sector=Global.getSector();if(sector.getPlayerFleet()==null||sector.getPlayerStats()==null)throw new IllegalStateException("task recipient not ready");
            if(credits>0)sector.getPlayerFleet().getCargo().getCredits().add(credits);
            // Match the native task's base XP award. Each recipient keeps native character bonus rules.
            if(xp>0){sector.getPlayerStats().addXP(xp,null);sector.getPlayerStats().levelUpIfNeeded();}
        }
        public void information(String key,ObjectValue p){var manager=Global.getSector().getIntelManager();for(Object old:manager.getIntel(CoopMissionInformationIntel.class))if(old instanceof CoopMissionInformationIntel i&&key.equals(i.key()))return;
            manager.addIntel(new CoopMissionInformationIntel(key,p.getString("title"),p.getString("target"),p.getString("targetName"),p.getString("sourceName"),p.getString("description"),p.getString("location")),true);
        }
        public void message(String message){Global.getSector().getCampaignUI().addMessage(message);}
    }
}
