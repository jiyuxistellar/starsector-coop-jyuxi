package coop.career;
import coop.net.CoopJson;

import com.fs.starfarer.api.campaign.SectorAPI;
import coop.save.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;
import java.util.function.LongSupplier;

/** Guests pull their own saved fleet over their authenticated lease, then confirm locally. */
final class CareerFleetRecovery {
    static final String PULL = "FLEET_ARCHIVE_PULL", PART = "FLEET_ARCHIVE_PART";
    private static final String SAVED = "fleetArchive:saved", PIN = "fleetArchive:protected", LAST_COMPLETE = "fleetArchive:lastComplete", LOCAL = "fleetArchive:received";
    private static final Set<String> HOST_ARCHIVES = Set.of(SAVED,PIN,LAST_COMPLETE);
    private static final String FETCH = "ARCHIVE_FETCH", PROTECT = "ARCHIVE_PROTECT", APPLY = "ARCHIVE_APPLY", DISCARD = "ARCHIVE_DISCARD";
    // Leave room for base64 and envelope within the 180,000 byte CAREER message limit.
    private static final int PART_BYTES = 96 * 1024;
    private record Export(String request,String slot,String stamp,CoopGuestSnapshot source,byte[] wire,String hash,
                          DebrisReturnTransfer.Offer proof) {}
    static final String DEBIT_NOTICE = "DEBRIS_DEBIT_RECORDED";
    static final String DEBIT_ECHO = "debitEcho";
    // Volatile flow control only. The verified host journal remains the durable authority.
    private record PostedDebit(String operation,String request,String echo) {
        Map<String,Object> notice() {
            return Map.of("request",request,"stamp",operation,DEBIT_ECHO,echo);
        }
    }
    private final Map<String,PostedDebit> waiting = new HashMap<>();
    private String debitEcho="";
    private final Map<String,Export> exports = new LinkedHashMap<>();
    private final SectorAPI sector;
    private final String campaign;
    private final Map<String,Object> inbox;
    private final LongSupplier clock;
    private String ticket = "", selection, stamp, digest;
    private int total;
    private coop.util.CoopMemoryBuffer received;
    private long asked;
    private Map<String,Object> nativeIntent=Map.of();
    private Map<String,Object> registeredOffer=Map.of();
    private String offerLease="";
    private long offerReceived;

    Map<String,Object> registered(String owner,String seed) {
        return DebrisNativeResume.offer(sector.getPersistentData(),owner,campaign,seed);
    }

    void offered(String lease,Map<String,Object> message) {
        if (CoopDebrisCargo.localHold(sector.getPersistentData())) return;
        registeredOffer=Map.copyOf(message);
        offerLease=lease;
        offerReceived=clock.getAsLong();
    }

    interface Sender { void send(Map<String,Object> fields); }

    @SuppressWarnings("unchecked")
    CareerFleetRecovery(SectorAPI sector, String campaign, String scope, LongSupplier clock) {
        this.sector = sector; this.campaign = campaign; this.clock = clock;
        inbox = (Map<String,Object>)sector.getPersistentData().computeIfAbsent("coop.fleetRecovery.inbox."+CareerBoard.hash(scope),
                ignored -> new LinkedHashMap<String,Object>());
    }

    void reset() {
        pairFromArchive=false; waiting.clear(); debitEcho="";
        exports.clear(); ticket=""; received=null; nativeIntent=Map.of(); registeredOffer=Map.of(); offerLease="";
    }

    private CoopGuestSnapshot pick(String owner,String selection,String seed) {
        if (!HOST_ARCHIVES.contains(selection)) return null;
        var snap = LAST_COMPLETE.equals(selection) ? CoopGuestSnapshotStore.lastComplete(sector.getPersistentData(), owner)
                : CoopGuestSnapshotStore.archived(sector.getPersistentData(),owner,PIN.equals(selection));
        if (snap==null && LAST_COMPLETE.equals(selection)) snap=CoopGuestSnapshotStore.lastWallet(sector.getPersistentData(),owner);
        return snap != null && owner.equals(snap.getPlayerId()) && !campaign.isBlank() && campaign.equals(snap.getCampaignId())
                && seed != null && !seed.isBlank() && seed.equals(snap.getSeedString()) ? snap : null;
    }

    private boolean pairFromArchive;
    private static final String REPAIR_PAIR="RESTORE_PAIRED_OP";
    private void addPostedReceipt(List<CareerBoard.Card> rows,String owner,String seed) {
        var save=sector.getPersistentData();
        if (!(save.get("coop.career.debrisOperations.v1") instanceof Map<?,?> ops)
                || !CoopDebrisFence.busy(save,owner)) return;
        for (Object key:ops.keySet()) {
            if (!(key instanceof String id)) continue;
            var offer=DebrisReturnTransfer.offer(save,campaign,seed,owner,id);
            if (offer==null) continue;
            var op=CoopDebrisFence.checked(offer.registration());
            if (!"COMMITTED".equals(op.get("state")) || !op.containsKey("challenge")
                    || !offer.imageHash().equals(CoopJson.parseObject(offer.proof()).get("posted"))) continue;
            rows.add(CareerBoard.Card.of(DebrisReturnTransfer.SLOT,5,"碎片场 · 核对已出单的本人归档",
                    "原操作 "+id+"。仅当本人旧档完整货舱版本、钱包及原订单凭据均一致时恢复存根。"
                    +"不覆盖当前交易。新设备请先预览最近完整归档。",owner,id,"房主已出单",
                    (String)op.get("seal"),List.of(new CareerBoard.Choice(REPAIR_PAIR,"核对原档并按原单更新本人货舱"))));
            return;
        }
    }

    List<CareerBoard.Card> hostCards(String owner,String seed) {
        var rows = new ArrayList<CareerBoard.Card>();
        addPostedReceipt(rows,owner,seed);
        var saved = pick(owner,SAVED,seed);
        var pinned = pick(owner,PIN,seed);
        if (saved != null) rows.add(card(owner,SAVED,saved,pinned==null || saved.getCapturedAtMillis()!=pinned.getCapturedAtMillis()));
        if (pinned != null && (saved==null || saved.getCapturedAtMillis()!=pinned.getCapturedAtMillis()))
            rows.add(card(owner,PIN,pinned,false));
        var complete = pick(owner, LAST_COMPLETE, seed);
        if (complete != null && complete != saved && complete != pinned)
            rows.add(card(owner, LAST_COMPLETE, complete, false));
        return rows;
    }

    private CareerBoard.Card card(String owner,String id,CoopGuestSnapshot snap,boolean canProtect) {
        var choices = new ArrayList<CareerBoard.Choice>();
        boolean conflict=CoopGuestSnapshotStore.conflictsWithLatestAssets(sector.getPersistentData(),snap);
        if (!conflict) choices.add(new CareerBoard.Choice(FETCH,"取回本人归档并预览"));
        if (canProtect && !snap.getFleetImage().isEmpty()) choices.add(new CareerBoard.Choice(PROTECT,"将这份归档保留为保护副本"));
        return CareerBoard.Card.of(id,3,PIN.equals(id) ? "本人舰队保护副本"
                        : LAST_COMPLETE.equals(id) ? (snap.getFleetImage().isEmpty()?"本人钱包归档":"本人最近一次完整舰队归档") : "房主存档中的本人舰队",
                describe(snap)+(conflict?" 房主保存了更新的资产记录，请选择最近一次完整归档。":""),
                owner,Long.toString(snap.getCapturedAtMillis()),"OPEN",id+snap.getCapturedAtMillis()+"|"+conflict,choices);
    }

    private String describe(CoopGuestSnapshot snap) {
        return "归档时间 "+java.time.Instant.ofEpochMilli(snap.getCapturedAtMillis())+"。"
                +snap.getShips().size()+" 艘舰船，"+snap.getOfficers().size()+" 位军官，"+snap.getCargo().size()
                +" 组货物，余额 "+(long)snap.getCredits()+"。"+(snap.getFleetImage().isEmpty()
                ? (CoopGuestFleetImage.recoverable(snap)?"含本人钱包和收款凭据。":"仅有舰队概要，可查看。"):"含配装、舰船编号、军官和货物明细。");
    }

    String protect(String owner, CareerBoard.Card row, String choice, String seed) {
        if (!SAVED.equals(row.id()) || !PROTECT.equals(choice) || !owner.equals(row.owner())) return null;
        var snap = pick(owner,SAVED,seed);
        if (snap == null || !row.target().equals(Long.toString(snap.getCapturedAtMillis())) || snap.getFleetImage().isEmpty())
            return "归档已变化，请刷新后重选";
        CoopGuestSnapshotStore.protect(sector.getPersistentData(),owner,snap);
        return "已保留本人舰队的保护副本";
    }

    void onAuthenticatedJoin(String owner,String seed,java.util.function.BooleanSupplier current) {
        if (!current.getAsBoolean()) return;
        waiting.remove(owner);
        DebrisHostRecovery.resumePosted(sector.getPersistentData(),campaign,seed,owner,current);
    }

    void serve(String owner,String seed,Map<String,Object> query,Sender out) {
        serve(owner,seed,query,out,()->false);
    }

    void serve(String owner,String seed,Map<String,Object> query,Sender out,java.util.function.BooleanSupplier current) {
        if (!(query.get("request") instanceof String request) || request.length()!=36
                || !(query.get("slot") instanceof String slot) || !(query.get("offset") instanceof Number n)) return;
        long offset=n.longValue();
        if (!(query.get("stamp") instanceof String requested)) return;
        boolean debris = DebrisReturnTransfer.SLOT.equals(slot);
        var offer = exports.get(owner);
        boolean continuing=offer!=null && offer.request().equals(request) && offer.slot().equals(slot)
                && offer.stamp().equals(requested)
                && Objects.equals(seed,offer.source().getSeedString());
        // Recheck the full seal at both ends. Avoid re-inflating a fleet for every middle fragment.
        if (offset < 0 || offset % PART_BYTES != 0 || continuing && offset >= offer.wire().length) return;
        if (offset==0 && !continuing && current.getAsBoolean()) {
            if (debris && query.containsKey(DebrisNativeResume.KEY)
                    && !DebrisNativeResume.begin(sector.getPersistentData(),campaign,seed,owner,requested,
                    query.get(DebrisNativeResume.KEY),current)) {
                out.send(Map.of("request",request,"error","无法验证原预约、本人舰队或碎片场。已保留原记录，请先核对。"));
                return;
            }
            if (debris) {
                var prior=waiting.get(owner);
                if (prior!=null && prior.operation().equals(requested)) {
                    if (!prior.request().equals(request)) return;
                    if (query.containsKey(DebrisNativeResume.KEY) || !prior.echo().equals(query.get(DEBIT_ECHO))) {
                        // A duplicate of the initial pull is not an answer to this debit.
                        if (current.getAsBoolean()) out.send(prior.notice());
                        return;
                    }
                    if (!current.getAsBoolean()) return;
                    waiting.remove(owner);
                } else if (query.containsKey(DEBIT_ECHO)) {
                    // Only a live challenge can advance the journal. A retained export can
                    // still retransmit the identical part through the continuing path.
                    return;
                }
                if (DebrisHostRecovery.resume(sector.getPersistentData(),campaign,seed,owner,requested,
                        true,current,query.containsKey(DebrisNativeResume.KEY))) {
                    var pause=new PostedDebit(requested,request,UUID.randomUUID().toString());
                    waiting.put(owner,pause);
                    coop.util.CoopLog.info(getClass(),"Coop B16 debit awaiting owner op="+requested);
                    if (current.getAsBoolean()) out.send(pause.notice());
                    return;
                }
            }
            else if (LAST_COMPLETE.equals(slot)) {
                var source=pick(owner,slot,seed);
                if (source!=null && requested.equals(Long.toString(source.getCapturedAtMillis())))
                    onAuthenticatedJoin(owner,seed,current);
            }
            if (!current.getAsBoolean()) return;
        }
        DebrisReturnTransfer.Offer proof = null;
        if (debris) {
            if (continuing && offset > 0 && offset + PART_BYTES < offer.wire().length
                    && offer.proof().unchanged(sector.getPersistentData(),owner,requested)) proof = offer.proof();
            else proof = DebrisReturnTransfer.offer(sector.getPersistentData(),campaign,seed,owner,requested);
        }
        if (debris && (proof == null || continuing && !proof.equals(offer.proof()))) {
            exports.remove(owner);
            out.send(Map.of("request",request,"error","房主原单待补证、回传未确认或归档有更新，请核对后重新取回。"));
            return;
        }
        var selected=debris?proof.snapshot():continuing?offer.source():pick(owner,slot,seed);
        if (!debris && selected!=null && CoopGuestSnapshotStore.conflictsWithLatestAssets(sector.getPersistentData(),selected)) {
            exports.remove(owner);
            out.send(Map.of("request",request,"error","本人资产归档已更新，请取回最近一次完整归档"));
            return;
        }
        if (!continuing) {
            var snap = selected;
            if (offset != 0 || snap == null || !debris && !Long.toString(snap.getCapturedAtMillis()).equals(requested)) {
                out.send(Map.of("request", request, "error", "归档已更新，请重新选择"));
                return;
            }
            byte[] wire = debris ? proof.wire() : CoopGuestSnapshotStore.withLatestWallet(sector.getPersistentData(),snap).encodeBody().getBytes(StandardCharsets.UTF_8);
            if (wire.length == 0 || wire.length > CoopGuestFleetImage.MAX_ARCHIVE_BYTES) {
                out.send(Map.of("request", request, "error", "归档超过传输上限"));
                return;
            }
            offer = new Export(request,slot,requested,snap,wire,hash(wire),proof);
            exports.put(owner, offer);
        }
        if (offset<0 || offset>=offer.wire().length || offset%PART_BYTES!=0) return;
        int start=(int)offset,end=Math.min(start+PART_BYTES,offer.wire().length);
        out.send(Map.of("request",request,"hash",offer.hash(),"size",offer.wire().length,"offset",start,
                "part",Base64.getEncoder().encodeToString(Arrays.copyOfRange(offer.wire(),start,end))));
    }

    CareerBoard.Card local(String owner, String seed) {
        var snap = CoopGuestSnapshotStore.archived(inbox,owner,false);
        if (snap==null || !campaign.equals(snap.getCampaignId()) || seed==null || !seed.equals(snap.getSeedString())) return null;
        String id=(String)inbox.get("selection");
        if (id==null) return null;
        if (id.equals(inbox.get("applied")) && CoopGuestSnapshotRecoveryExecutor.reopenEmptyLegacyRestore(inbox,sector,snap))
            inbox.remove("applied");
        boolean restored=id.equals(inbox.get("applied"));
        var progress=CoopGuestSnapshotRecoveryExecutor.progressFor(inbox,owner);
        boolean review=id.equals(progress.recoveryId())
                && progress.progress()==CoopGuestSnapshotRecoveryExecutor.Progress.RESTORE_NEEDS_REVIEW;
        var choices=new ArrayList<CareerBoard.Choice>();
        if (!restored && CoopGuestFleetImage.recoverable(snap)) choices.add(new CareerBoard.Choice(APPLY,
                snap.getFleetImage().isEmpty()?"确认恢复本人钱包":"确认恢复本人舰队与归档所列个人进度"));
        choices.add(new CareerBoard.Choice(DISCARD,"关闭本地预览"));
        String message=describe(snap)+(restored?" 本地已恢复。":snap.getFleetImage().isEmpty()?"":" 恢复前会备份当前状态。")+CoopGuestFleetImage.recoveryNote(sector,snap);
        return CareerBoard.Card.of(LOCAL,3,"本人舰队归档预览",message,owner,id,restored?"DONE":review?"待核对":"OPEN",id+restored,choices);
    }

    String select(String owner,String seed,CareerBoard.Card row,String choice,Sender out) {
        if (!owner.equals(row.owner())) return null;
        boolean debris = DebrisReturnTransfer.SLOT.equals(row.id()) && DebrisReturnTransfer.RECOVER.id().equals(choice)
                && row.choices().contains(DebrisReturnTransfer.RECOVER)
                && DebrisEvidence.cards(sector.getPersistentData(),owner,false).contains(row);
        boolean pair=DebrisReturnTransfer.SLOT.equals(row.id()) && REPAIR_PAIR.equals(choice)
                && !CoopDebrisCargo.localHold(sector.getPersistentData()) && received==null
                && row.choices().stream().anyMatch(x->x.id().equals(choice));
        if (pair || debris || HOST_ARCHIVES.contains(row.id()) && FETCH.equals(choice)) {
            pairFromArchive=pair;
            nativeIntent=Map.of();
            ticket=UUID.randomUUID().toString(); selection=row.id(); stamp=row.target();
            digest=""; total=0; received=new coop.util.CoopMemoryBuffer(coop.net.CoopReliableTextParts.MAX_PAYLOAD_BYTES+1024*1024); pull(out);
            if (pair) return "正在从房主取回原单，凭据吻合后将按原单更新本人货舱。";
            return debris ? "正在取回本人原单。核对通过后只补齐缺少的货舱变动。" : "正在向房主取回归档，传输完成后可预览";
        }
        if (!LOCAL.equals(row.id())) return null;
        var current=local(owner,seed);
        if (current==null || !row.revision().equals(current.revision())) return "归档已变化，请刷新";
        if (DISCARD.equals(choice)) {
            inbox.remove(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY); inbox.remove("selection");
            return "已关闭归档预览";
        }
        if (!APPLY.equals(choice) || sector.getPlayerFleet()==null || sector.getPlayerFleet().getBattle()!=null) return "请返回安全的大地图再恢复";
        var context=new CoopGuestSnapshotRecoveryExecutor.Context(owner,campaign,seed,clock.getAsLong());
        var plan=CoopGuestSnapshotRecoveryExecutor.prepare(inbox,context);
        if (!plan.executable()) return "归档无法执行或已经处理";
        var result=CoopGuestSnapshotRecoveryExecutor.executeWithReview(plan,inbox,context,snap->CoopGuestFleetImage.restore(sector,snap));
        if (result.status()==CoopGuestSnapshotRecoveryExecutor.Status.APPLIED || result.status()==CoopGuestSnapshotRecoveryExecutor.Status.ALREADY_APPLIED) {
            inbox.put("applied",row.target()); return "本人的舰队归档已完成处理与回读。";
        }
        return "恢复未完成。"+result.detail();
    }

    void clearVisitOffer() {
        if (registeredOffer.containsKey("effects")) registeredOffer=Map.of();
    }

    boolean canStartVisit(String lease) {
        long age=clock.getAsLong()-offerReceived;
        return received==null && (registeredOffer.isEmpty() || !offerLease.equals(lease) || age<0 || age>15000);
    }

    boolean resumeDialog(String owner,String seed,String lease,com.fs.starfarer.api.campaign.InteractionDialogAPI dialog,Sender out,String confirmation) {
        if (!CoopDebrisCargo.localHold(sector.getPersistentData())) {
            long age=clock.getAsLong()-offerReceived;
            if (received!=null || registeredOffer.isEmpty() || !offerLease.equals(lease) || age<0 || age>15000
                    || !DebrisNativeResume.accept(sector,owner,campaign,seed,dialog,registeredOffer,confirmation)) return false;
            registeredOffer=Map.of();
        }
        var intent=DebrisNativeResume.intent(sector,owner,dialog);
        if (intent.isEmpty()) return false;
        if (received!=null) return selection.equals(DebrisReturnTransfer.SLOT) && stamp.equals(intent.get("id"));
        debitEcho="";
        nativeIntent=intent;
        ticket=UUID.randomUUID().toString();
        selection=DebrisReturnTransfer.SLOT;
        stamp=(String)intent.get("id");
        digest=""; total=0; received=new coop.util.CoopMemoryBuffer(coop.net.CoopReliableTextParts.MAX_PAYLOAD_BYTES+1024*1024);
        pull(out);
        return true;
    }

    void continueDebit(Map<String,Object> body,Sender out) {
        if (received==null || received.size()!=0 || nativeIntent.isEmpty() || !debitEcho.isEmpty()
                || !DebrisReturnTransfer.SLOT.equals(selection) || !ticket.equals(body.get("request"))
                || !stamp.equals(body.get("stamp")) || !(body.get(DEBIT_ECHO) instanceof String echo)
                || !echo.matches("[a-f0-9]{8}(-[a-f0-9]{4}){3}-[a-f0-9]{12}")) return;
        debitEcho=echo;
        pull(out);
    }

    private void pull(Sender out) {
        asked=clock.getAsLong();
        if (!nativeIntent.isEmpty() && received.size()==0) {
            var query=new LinkedHashMap<String,Object>();
            query.put("request",ticket);
            query.put("slot",selection);
            query.put("stamp",stamp);
            query.put("offset",0);
            if (debitEcho.isEmpty()) query.put(DebrisNativeResume.KEY,nativeIntent);
            else query.put(DEBIT_ECHO,debitEcho);
            out.send(query);
        }
        else out.send(Map.of("request",ticket,"slot",selection,"stamp",stamp,"offset",received.size()));
    }
    void retry(Sender out) { if (received!=null && clock.getAsLong()-asked>=3500) pull(out); }

    String accept(String owner,String seed,Map<String,Object> msg,Sender out) {
        return accept(owner,seed,msg,out,() -> false);
    }

    String accept(String owner,String seed,Map<String,Object> msg,Sender out,java.util.function.BooleanSupplier current) {
        if (received==null || ticket.isEmpty() || !ticket.equals(msg.get("request"))) return null;
        boolean debris = DebrisReturnTransfer.SLOT.equals(selection);
        if (debris && !current.getAsBoolean()) return null;
        if (msg.get("error") instanceof String error) { reset(); return error; }
        if (!(msg.get("offset") instanceof Number pos) || pos.longValue()!=received.size()
                || !(msg.get("size") instanceof Number size) || !(msg.get("hash") instanceof String expected)
                || !expected.matches("[0-9a-f]{64}") || !(msg.get("part") instanceof String part) || part.length()>4*((PART_BYTES+2)/3)) return null;
        if (received.size()==0) { if(size.longValue()<=0 || size.longValue()>CoopGuestFleetImage.MAX_ARCHIVE_BYTES) {reset();return "归档超过接收上限";} total=size.intValue();digest=expected; }
        byte[] bytes;
        try { bytes = Base64.getDecoder().decode(part); }
        catch (IllegalArgumentException malformed) { reset(); return "归档分段编码无效，请重新取回"; }
        if (size.longValue()!=total || !digest.equals(expected) || bytes.length!=Math.min(PART_BYTES,total-received.size())) {reset();return "归档分段不一致";}
        received.writeBytes(bytes);
        if (received.size()<total) {pull(out);return null;}
        byte[] body=received.toByteArray();
        try {
            if (!hash(body).equals(digest)) return "归档校验失败";
            if (debris) {
                String selectedTicket=ticket, selectedStamp=stamp;
                DebrisReturnTransfer.RestorePair pair=pairFromArchive ? (world,posted,op,debit,live) -> {
                    if (!pairFromArchive || !debris || !selectedTicket.equals(ticket) || !selectedStamp.equals(stamp)
                            || !owner.equals(posted.getPlayerId()) || !live.getAsBoolean())
                        throw new IllegalStateException("B16 original receipt selection changed");
                    DebrisNativeResume.restorePosted(world,posted,op,debit,live);
                } : null;
                return DebrisReturnTransfer.apply(sector,campaign,seed,owner,stamp,body,current,pair);
            }
            var snap=CoopGuestSnapshot.decodeBody(new String(body,StandardCharsets.UTF_8));
            if (!owner.equals(snap.getPlayerId()) || !stamp.equals(Long.toString(snap.getCapturedAtMillis()))) return "归档所有者或时间不匹配";
            var sample=new LinkedHashMap<String,Object>(inbox);
            sample.put(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY,Map.of(owner,snap));
            var ctx=new CoopGuestSnapshotRecoveryExecutor.Context(owner,campaign,seed,clock.getAsLong());
            var plan=CoopGuestSnapshotRecoveryExecutor.prepare(sample,ctx);
            if (!plan.executable() && plan.status()!=CoopGuestSnapshotRecoveryExecutor.Status.ALREADY_APPLIED) {
                coop.util.CoopLog.warn(getClass(),"Coop recovery preview held status="+plan.status()+" reason="+plan.detail());
                return "归档核对未通过（"+plan.status()+"）。请保留客户端和房主归档及对应日志。";
            }
            inbox.put(CoopGuestSnapshotStore.PERSISTENT_MAP_KEY,new LinkedHashMap<>(Map.of(owner,snap)));
            inbox.put("selection",plan.recoveryId());
            if (plan.status()==CoopGuestSnapshotRecoveryExecutor.Status.ALREADY_APPLIED) inbox.put("applied",plan.recoveryId());
            return "已收到本人舰队归档，可在待处理事项中预览";
        } finally {reset();}
    }
    private static String hash(byte[] body) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(body));}
        catch (NoSuchAlgorithmException impossible) {throw new IllegalStateException(impossible);}
    }
}
