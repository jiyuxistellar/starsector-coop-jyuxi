package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.terrain.DebrisFieldTerrainPlugin;
import coop.fleet.CoopGuestMirrorHandle;
import coop.handshake.CoopChecksum;
import coop.net.*;
import coop.save.*;
import coop.seed.*;
import coop.session.CoopSessionState;
import java.util.*;
import java.util.function.*;
import static coop.career.DebrisFleetBinding.require;
import static coop.compat.CoopNexCommandLedger.json;

/** First interaction. No client-provided operation id, quantities, result or global salvage spec. */
final class DebrisFirstVisit {
    static final String ASK="DEBRIS_NATIVE_VISIT", REPLY="DEBRIS_VISIT_STATUS";
    static final String TABLE="debrisVisits";
    private static final long MAX_AGE=15000L;
    private record Receipt(String lease, String digest, long at) {}
    private record Pending(String key,String lease,long at,InteractionDialogAPI dialog) {}
    private final Map<String,Receipt> accepted=new HashMap<>();
    static final String LEAVE="DEBRIS_VISIT_LEAVE";
    final DebrisVisitReservations orders=new DebrisVisitReservations();
    private String offeredId="";
    // Only the reply to this interaction may present a new debit. SYNC also sends
    // reservations but it cannot supply the user's consent, even in the same lease.
    String confirmation(SectorAPI sector,InteractionDialogAPI dialog,String lease,String option,long now) {
        if (!"coopDebrisRetry".equals(option) || offered==null || offered.dialog!=dialog
                || !offered.lease.equals(lease) || now<offered.at || now-offered.at>MAX_AGE
                || sector.getCampaignUI()==null || sector.getCampaignUI().getCurrentInteractionDialog()!=dialog)
            return "";
        return offeredId;
    }
    // This is a request to verify the old reservation. It never authorizes a debit.
    String expired(SectorAPI sector,InteractionDialogAPI dialog,String lease,String option,long now) {
        if (!"coopDebrisRetry".equals(option) || pending!=null || offered==null || offered.dialog!=dialog
                || !offered.lease.equals(lease) || now<offered.at || now-offered.at<=MAX_AGE
                || sector.getCampaignUI()==null || sector.getCampaignUI().getCurrentInteractionDialog()!=dialog
                || CoopDebrisCargo.localHold(sector.getPersistentData())) return "";
        return offeredId;
    }
    private Pending pending, offered;

    Map<String,Object> leave(InteractionDialogAPI dialog,String lease) {
        var here=pending!=null?pending:offered;
        if (here==null || !here.lease.equals(lease) || here.dialog!=dialog) return Map.of();
        pending=offered=null;
        return Map.of("nonce",here.key);
    }

    void reset() { accepted.clear(); orders.reset(); pending=offered=null; }
    void accepted(CoopGuestSnapshot snapshot,String peer,long now) {
        accepted.put(snapshot.getPlayerId(),new Receipt(snapshot.getSessionId()+"|"+peer,
                CoopDebrisArchive.fingerprint(snapshot),now));
    }
    private static String digest(Object data) {return CoopChecksum.sha256Text(json(data));}

    static void supported(CampaignFleetAPI fleet,DebrisFieldTerrainPlugin field) {
        if(field==null || field.getEntity()==null)throw new IllegalArgumentException("B16 missing field");
        if(fleet==null || !fleet.isAlive() || fleet.isDespawning())throw new IllegalArgumentException("B16 fleet unavailable");
        if(fleet.getBattle()!=null || fleet.isInHyperspaceTransition())throw new IllegalArgumentException("B16 fleet battle/transition");
        var entity=field.getEntity();
        if(fleet.getContainingLocation()!=entity.getContainingLocation())throw new IllegalArgumentException("B16 wrong location");
        if(!SharedDebrisSalvage.contains(fleet,field)){
            var a=entity.getLocation();var b=fleet.getLocation();
            String geometry=a==null||b==null?"missing":("distance="+Math.hypot(a.x-b.x,a.y-b.y)
                    +" width="+field.getParams().bandWidthInEngine+" radius="+fleet.getRadius()
                    +" expansion="+(field.getExpander()==null?"?":field.getExpander().getBrightness())
                    +" geometry="+field.containsPoint(b,fleet.getRadius())+" mutex="+field.isPreventedFromAffecting(fleet));
            throw new IllegalArgumentException("B16 native contains field="+entity.getId()+" "+geometry);
        }
        if(field.isScavenged()||!(field.getParams().density>0)||!(field.getParams().baseDensity>0))
            throw new IllegalArgumentException("B16 depleted field");
        if(!entity.getMemoryWithoutUpdate().contains(MemFlags.SALVAGE_SEED))throw new IllegalArgumentException("B16 seed absent");
        var inspected=DebrisNativeSource.inspect(field);
        if(inspected.signature().isEmpty())throw new IllegalArgumentException("B16 unsupported native drops field="
                +entity.getId()+" reasons="+inspected.reasons());
    }

    private String localReason="";
    String localReason() { return localReason; }
    static String explain(String stage,Throwable failure) {
        String why=Objects.toString(failure.getMessage(),"");
        if (DebrisExtraStock.UNSTABLE_STOCK.equals(why))
            return "本场附加货物为临时库存或期限未核实，不能计入可打捞余量。";
        if ("offer".equals(stage) && "B16 no independent remainder".equals(why))
            return "本场另有未结订单，当前没有可接手的独立余量。";
        if ("offer".equals(stage) && "reserved B16 batch".equals(why))
            return "原批次已预留，不能重复打捞，请先核对已有订单。";
        if (why.contains("B16 depleted field")) return "这处碎片场已经耗尽，请核对原单或更换场地。";
        if (why.startsWith("B16 unsupported native drops")) {
            if(why.contains("XP=")) return "该场地附带原生经验奖励，当前共享打捞无法独立核算经验。";
            if(why.contains("SPECIAL")) return "该场地尚有未核实的原生特殊事件，请先同步场地事件。";
            return "该场地的守卫或原生掉落类型尚无法核对。";
        }
        if (why.startsWith("B16 native contains")) return "场地范围或轨道位置尚未对齐，请在轨道同步后重新靠近。";
        return switch(stage) {
            case "fleet/gantry","roster/effects" -> "申请人舰船或打捞加成尚未对齐，请待舰队同步后重试。";
            case "identity/market" -> "请先核对当前身份、市场交易和未结打捞单。";
            case "site/pending-order","reservation" -> "场地或已有订单尚待核查，请查看联机生涯情报。";
            case "archive/transport" -> "本人归档尚未完整发出，请检查连接。";
            default -> "本次舰队或场地尚未核实，请同步后重试。";
        };
    }

    /** Force a regular, complete GUEST_SNAPSHOT before the small request on the same TCP stream. */
    Map<String,Object> start(SectorAPI sector,CoopMessageTransport service,CoopSessionState session,
                             String lease,InteractionDialogAPI dialog,long now) {
        localReason="";
        String step="identity/market";
        try {
            var data=sector.getPersistentData();
            String who=session.localPlayerId();
            String campaign=(String)data.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID);
            require(campaign!=null && !campaign.isBlank() && who.equals(data.get(CoopSeedSync.PERSISTENT_LOCAL_PLAYER_ID))
                    && session.seedString().equals(data.get(CoopSeedSync.PERSISTENT_SEED_STRING))
                    && !CoopDebrisCargo.localHold(data) && !CoopDebrisMarket.pending(data));
            step="field/seed/native-drops";
            var target=dialog.getInteractionTarget();
            var field=(DebrisFieldTerrainPlugin)target.getMemoryWithoutUpdate().get(MemFlags.SALVAGE_DEBRIS_FIELD);
            var fleet=sector.getPlayerFleet();
            supported(fleet,field);
            coop.util.CoopLog.info(getClass(),"B16 native source field="+field.getEntity().getId()
                    +" dialog="+target.getId()+" drops="+DebrisNativeSource.signature(field));
            require(target.getMemoryWithoutUpdate()==field.getEntity().getMemoryWithoutUpdate());
            step="site/pending-order";
            String site=SharedDebrisSalvage.dialogKey(dialog);
            require(site!=null && !SharedDebrisSalvage.localTable(sector,who).containsKey(site));
            var place=CoopWorldIdentityRegistry.locationKey(fleet.getContainingLocation());
            String name=CoopWorldIdentityRegistry.entityKey(field.getEntity());
            step="fleet/gantry";
            String gain=DebrisFleetBinding.guest(fleet);
            step="archive/cargo";
            var shot=CoopGuestSnapshotFactory.capture(sector,session.sessionId(),who,session.localName(),campaign,
                    session.seedString(),now);
            step="archive/cargo ships="+shot.getShips().size()+" stacks="+shot.getCargo().size()
                    +" imageBytes="+shot.getFleetImage().length();
            require(CoopDebrisArchive.materials(shot).equals(NativeDebrisRoll.held(fleet)));
            String key=UUID.randomUUID().toString();
            var ask=Map.<String,Object>of("nonce",key,"location",place,"field",name,"image",
                    CoopDebrisArchive.fingerprint(shot),"effects",gain);
            step="archive/transport";
            var message=CoopMessages.guestSnapshot(session.sessionId(),service.nextSeq(),now,shot.encodeBody());
            require(CoopReliableTextParts.send(message,service::nextSeq,part->{
                require(service.sendToPeerIfConnected(session.remotePlayerId(),part));
            }));
            offered=null;
            pending=new Pending(key,lease,now,dialog);
            return ask;
        } catch (RuntimeException | LinkageError unavailable) {
            localReason=explain(step,unavailable);
            coop.util.CoopLog.warn(getClass(),"B16 first visit protected at "+step,unavailable);
            return Map.of();
        }
    }

    static DebrisFieldTerrainPlugin resolve(LocationAPI location,String name) {
        DebrisFieldTerrainPlugin found=null;
        for (var token:location.getTerrainCopy()) {
            if (!token.isAlive() || !name.equals(CoopWorldIdentityRegistry.entityKey(token))) continue;
            require(found==null && token.getPlugin() instanceof DebrisFieldTerrainPlugin);
            found=(DebrisFieldTerrainPlugin)token.getPlugin();
            require(found.getEntity()==token);
        }
        require(found!=null);
        return found;
    }

    static <T> void consumeReceipt(Map<String,T> receipts,String owner,T expected) {
        require(expected!=null && receipts.get(owner)==expected && receipts.remove(owner,expected)
                && !receipts.containsKey(owner));
    }

    static void writeVisit(Map<String,String> visits,String owner,String prior,String encoded) {
        if(prior==null) {
            require(!visits.containsKey(owner) && visits.putIfAbsent(owner,encoded)==null);
        } else require(visits.replace(owner,prior,encoded));
        require(encoded.equals(visits.get(owner)));
    }

    /** H records a verified request and reserves the batch. No roll until the matching hold returns. */
    Map<String,Object> register(SectorAPI sector,String owner,String seed,String session,String lease,
                                 Map<String,Object> body,long now,BooleanSupplier current) {
        if (!(body.get("nonce") instanceof String nonce) || nonce.length()!=36) return Map.of();
        String step="current/receipt";
        try {
            var fields=new HashSet<>(Set.of("kind","lease","nonce","location","field","image","effects"));
            boolean refresh=body.containsKey("expired");
            if(refresh)fields.add("expired");
            require(current.getAsBoolean() && body.keySet().equals(fields)
                    && nonce.equals(UUID.fromString(nonce).toString()));
            var receipt=accepted.get(owner);
            require(receipt!=null && lease.equals(receipt.lease) && now>=receipt.at && now-receipt.at<=MAX_AGE
                    && receipt.digest.equals(body.get("image")));
            var data=sector.getPersistentData();
            step="full-archive";
            var image=CoopGuestSnapshotStore.lastComplete(data,owner);
            var latest=CoopGuestSnapshotStore.latest(owner);
            String campaign=(String)data.get(CoopSeedSync.PERSISTENT_CAMPAIGN_ID);
            require(image!=null && latest!=null && owner.equals(image.getPlayerId()) && seed.equals(image.getSeedString())
                    && campaign.equals(image.getCampaignId()) && session.equals(image.getSessionId())
                    && receipt.digest.equals(CoopDebrisArchive.fingerprint(image))
                    && receipt.digest.equals(CoopDebrisArchive.fingerprint(latest))
                    && !CoopDebrisFence.busy(data,owner) && CoopDebrisFence.accepts(data,image));
            step="mirror/location";
            var actor=CoopGuestMirrorHandle.current(owner);
            var location=actor.getContainingLocation();
            String place=CareerBoard.word((String)body.get("location"),200);
            String name=CareerBoard.word((String)body.get("field"),200);
            require(location!=null && place.equals(CoopWorldIdentityRegistry.locationKey(location))
                    && CoopWorldIdentityRegistry.resolveLocation(sector,place)==location);
            step="native-terrain";
            var terrain=resolve(location,name);
            supported(actor,terrain);
            String effects=(String)body.get("effects");
            step="roster/effects";
            DebrisFleetBinding.forRoll(owner,actor,image,effects);
            step="reservation";
            var visits=CareerBoard.table(data,TABLE);
            var previous=visits.get(owner);
            String request=digest(List.of(owner,lease,nonce,place,name,effects,receipt.digest));
            if (previous!=null) {
                var row=CoopDebrisFence.checked(previous);
                if (nonce.equals(row.get("nonce"))) {
                    var branch=(String)data.get(DebrisHostRecovery.BRANCH);
                    var original=new DebrisHostJournal.Ticket(campaign,branch,owner,place,name,(String)row.get("id"));
                    require(request.equals(row.get("request")) && owner.equals(row.get("owner"))
                            && original.binding().equals(row.get("ticket")) && original.site().equals(row.get("site"))
                            && "REGISTERED".equals(row.get("state")) && "NOT_STARTED".equals(row.get("native"))
                            && receipt.digest.equals(row.get("before")));
                    return Map.of("nonce",nonce,"state","REGISTERED","id",row.get("id"));
                }
            }
            var branch=(String)data.getOrDefault(DebrisHostRecovery.BRANCH,UUID.randomUUID().toString());
            if(refresh) {
                step="expired-visit";
                var old=CoopDebrisFence.checked(previous);
                String prior=(String)body.get("expired");
                require(prior.equals(UUID.fromString(prior).toString()) && prior.equals(old.get("id")));
                var key=new DebrisHostJournal.Ticket(campaign,branch,owner,place,name,prior);
                var op=CoopDebrisFence.checked(CareerBoard.table(data,"debrisOperations").get(prior));
                require(key.binding().equals(old.get("ticket")) && key.binding().equals(op.get("ticket"))
                        && owner.equals(old.get("owner")) && owner.equals(op.get("owner"))
                        && key.site().equals(op.get("site")) && old.get("request").equals(op.get("visitDigest"))
                        && "OFFERED".equals(op.get("paired")) && "NOT_STARTED".equals(op.get("native"))
                        && "ABORTED".equals(op.get("state"))
                        && !CareerBoard.table(data,"debrisNativeResults").containsKey(prior)
                        && !CareerBoard.table(data,"debrisResultCopies").containsKey(prior));
                coop.util.CoopLog.info(getClass(),"B16 expired visit verified old="+prior+" native=NOT_STARTED state=ABORTED");
            }
            var ticket=new DebrisHostJournal.Ticket(campaign,branch,owner,place,name,UUID.randomUUID().toString());
            require(!CareerBoard.table(data,"sharedDebris").containsKey(ticket.site()));
            String extra=DebrisExtraStock.capture(terrain,ticket);
            require(extra.isEmpty() || DebrisExtraStock.ordinary(terrain,actor));
            var input=new LinkedHashMap<String,Object>();
            input.put("nonce",nonce);
            input.put("request",request);
            input.put("id",ticket.id());
            input.put("ticket",ticket.binding());
            input.put("owner",owner);
            input.put("effects",effects);
            input.put("site",ticket.site());
            input.put("start",SharedDebrisSalvage.cursor(terrain,false).wire());
            input.put("base",Float.toHexString(terrain.getParams().baseDensity));
            input.put("terrainDrops",DebrisNativeSource.signature(terrain));
            input.put("extraHash",digest(extra));
            input.put("inventory",CoopDebrisArchive.materials(image).wire());
            input.put("before",receipt.digest);
            input.put("state","REGISTERED");
            input.put("native","NOT_STARTED");
            require(current.getAsBoolean());
            data.putIfAbsent(DebrisHostRecovery.BRANCH,branch);
            require(branch.equals(data.get(DebrisHostRecovery.BRANCH)) && accepted.get(owner)==receipt);
            writeVisit(visits,owner,previous,json(Map.of("data",input,"hash",digest(input))));
            consumeReceipt(accepted,owner,receipt);
            if (current.getAsBoolean()) {
                step="offer";
                try {
                    new DebrisHostJournal(data,campaign,branch).offerVisit(ticket,actor,terrain);
                } catch (RuntimeException | LinkageError interrupted) {
                    // Preserve the refusal. A persisted offer still needs its original expiry.
                    orders.recover(data,ticket,request,lease,now);
                    throw interrupted;
                }
                orders.created(owner,ticket.id(),lease,now);
                coop.util.CoopLog.info(getClass(),"B16 offered op="+ticket.id()+" site="+ticket.site()
                        +" renewal="+refresh+" state=NOT_STARTED");
                return Map.of("nonce",nonce,"state","OFFERED","id",ticket.id());
            }
            return Map.of("nonce",nonce,"state","REGISTERED","id",ticket.id());
        } catch (RuntimeException | LinkageError rejected) {
            coop.util.CoopLog.warn(getClass(),"B16 host refused registration at "+step,rejected);
            return Map.of("nonce",nonce,"state","REFUSED","reason",explain(step,rejected));
        }
    }

    String reply(SectorAPI sector,String lease,Map<String,Object> reply,long now) {
        var local=pending;
        if (local==null || !lease.equals(local.lease) || !local.key.equals(reply.get("nonce"))
                || now<local.at || now-local.at>MAX_AGE) return null;
        pending=null;
        boolean ready="OFFERED".equals(reply.get("state")) && reply.get("id") instanceof String id && id.length()==36;
        offered=null;
        String info=ready?"房主已登记本单，尚未扣料。确认后将按本单结算打捞事故和货物，15 秒后需重新核对预约。":
                "REGISTERED".equals(reply.get("state"))?
                "房主已核对本次舰队与场地，登记号 "+reply.get("id")+"。共享打捞保护中，未扣料。":
                "本次未扣料。"+Objects.toString(reply.get("reason"),"请待同步后重新进入碎片场。");
        var ui=sector.getCampaignUI();
        if (ui!=null && ui.getCurrentInteractionDialog()==local.dialog) {
            if (ready) {
                offered=local;
                offeredId=(String)reply.get("id");
                var panel=local.dialog.getOptionPanel();
                panel.clearOptions();
                panel.addOption("核对本单并打捞","coopDebrisRetry");
                panel.addOption("离开碎片场","coopDebrisCancel");
            }
            local.dialog.getTextPanel().addPara(info);
        }
        return info;
    }
}
