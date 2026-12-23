package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.GAReturnHamatsu;
import com.fs.starfarer.api.impl.campaign.world.TTBlackSite;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.function.BiPredicate;
import static coop.compat.CoopNexCommandLedger.json;

/** The actual story member is held on the owner's save until the host confirms the native return or cancels. */
final class HamatsuReturn {
    static final String KIND = "HAMATSU_HANDOFF";
    static final String RECEIPT = "hamatsu-receipt.";
    static final String PURSUIT_OWNER = "$coopHamatsuPursuitOwner";
    private static final String CHOICE = "HAND_IN_HAMATSU";
    private static final String REFUSE = "KEEP_HAMATSU";
    private static final String CONFIRM = "CONFIRM_KEEP_HAMATSU";
    private static final String BACK = "RECONSIDER_HAMATSU";
    private static final String ESCROW = "coop.career.hamatsuEscrow.v1";
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String,String> docked;
    private final Map<String,String> pending;
    private final HamatsuKanta kanta;

    HamatsuReturn(SectorAPI sector, String host, CareerTransfers transfers, BiPredicate<String,String> docked) {
        this.sector = sector; this.host = host; this.transfers = transfers; this.docked = docked;
        pending = CareerBoard.table(sector.getPersistentData(), "hamatsuReturn");
        kanta = new HamatsuKanta(sector, transfers, docked);
    }

    boolean processing(String id) { return pending.containsKey(id) || kanta.holdsOriginal(id); }

    List<CareerBoard.Card> kantaCards(String actor, Map<String, IntelInfoPlugin> missions, Map<String, String> owners) {
        if (host.equals(actor)) return List.of();
        return missions.entrySet().stream().filter(entry -> entry.getValue() instanceof GAReturnHamatsu)
                .map(entry -> kanta.card(entry.getKey(), (GAReturnHamatsu) entry.getValue(), owners.get(entry.getKey()),
                        actor, pending.containsKey(entry.getKey())))
                .filter(java.util.Objects::nonNull).toList();
    }

    String executeKanta(CareerBoard.Card card, String actor, String choice, Map<String, IntelInfoPlugin> missions, Map<String, String> owners) {
        String id = card.id().substring(HamatsuKanta.CARD.length());
        if (host.equals(actor) || !(missions.get(id) instanceof GAReturnHamatsu mission)) return "坎塔面谈已变化";
        return kanta.choose(id, mission, owners.get(id), actor, pending.containsKey(id), card, choice);
    }

    void resumeGuestPickup(Map<String, IntelInfoPlugin> known, java.util.function.Predicate<String> connected,
                           java.util.function.BiConsumer<GAReturnHamatsu, String> assign) {
        var global = sector.getMemoryWithoutUpdate();
        var pickup = CareerBoard.table(sector.getPersistentData(), "hamatsuOriginalPickup");
        if (global == null || global.contains("$gaRH_ref") || global.getBoolean("$gaRH_missionCompleted")
                || global.getBoolean("$gaRH_completed") || global.getBoolean("$gaRH_failed")
                || global.getBoolean("$gaveHamatsuToKanta") || known.values().stream().anyMatch(GAReturnHamatsu.class::isInstance)
                || pickup.containsKey(TTBlackSite.HAMATSU_ID) || member(sector.getPlayerFleet(), false) != null) return;
        var holders = CoopGuestMirrorHandle.allCurrent().entrySet().stream()
                .filter(seat -> !host.equals(seat.getKey()) && holdsOriginalHamatsu(seat.getValue()))
                .map(Map.Entry::getKey).limit(2).toList();
        if (holders.size() != 1 || !connected.test(holders.get(0)) || sector.getImportantPeople() == null) return;
        var contact = sector.getImportantPeople().getPerson(People.IBRAHIM);
        var port = contact == null ? null : contact.getMarket();
        if (port == null) return;
        var mission = AcademyMainStory.create("gaRH", "$gaRH_ref", GAReturnHamatsu.class, port, null, sector);
        if (mission != null && open(mission)) {
            String holder = holders.get(0);
            assign.accept(mission, holder);
            pickup.put(TTBlackSite.HAMATSU_ID, holder);
        }
    }

    private static boolean holdsOriginalHamatsu(CampaignFleetAPI mirror) {
        return member(mirror, true) != null;
    }

    private boolean open(GAReturnHamatsu mission) {
        var mem = sector.getMemoryWithoutUpdate();
        return mem.get("$gaRH_ref") == mission && mission.getCurrentStage() == GAReturnHamatsu.Stage.RETURN_HAMATSU
                && !mission.isEnding() && !mission.isEnded() && !mem.getBoolean("$gaRH_completed") && !mem.getBoolean("$gaRH_failed");
    }

    private boolean atContact(String player, GAReturnHamatsu mission) {
        var fleet = CoopGuestMirrorHandle.current(player);
        var person = mission.getPerson();
        if (fleet == null || !fleet.isAlive() || fleet.getBattle() != null || person == null || sector.getImportantPeople() == null
                || sector.getImportantPeople().getPerson(People.IBRAHIM) != person || person.getMarket() == null
                || !person.getMemoryWithoutUpdate().getBoolean("$gaRH_returnHere")) return false;
        var market = person.getMarket();
        return market.getPeopleCopy().contains(person) && AcademyGateJourney.atPort(sector, docked, player, fleet, market);
    }

    static FleetMemberAPI member(CampaignFleetAPI fleet, boolean mirror) {
        if (fleet == null || fleet.getFleetData() == null) return null;
        FleetMemberAPI original = null;
        for (var m : fleet.getFleetData().getMembersListCopy()) {
            String id = mirror ? CoopGuestMirrorHandle.sourceMemberId(fleet, m.getId()) : m.getId();
            if (!TTBlackSite.HAMATSU_ID.equals(id)) continue;
            if (original != null || !originalHull(m)) return null;
            original = m;
        }
        return original;
    }

    private static boolean originalHull(FleetMemberAPI member) {
        return member != null && member.getHullSpec() != null && "venture".equals(member.getHullSpec().getBaseHullId());
    }

    List<CareerBoard.Choice> choices(String id, IntelInfoPlugin intel, String owner, String player) {
        if (!(intel instanceof GAReturnHamatsu mission) || host.equals(player) || !player.equals(owner)
                || kanta.holdsOriginal(id) || !open(mission) || !atContact(player, mission) || member(sector.getPlayerFleet(), false) != null
                || member(CoopGuestMirrorHandle.current(player), true) == null) return List.of();
        if (pending.containsKey(id)) {
            var row=CoopJson.parseObject(pending.get(id));
            if (!player.equals(row.get("actor")) || !"DECIDE".equals(row.get("phase"))) return List.of();
            return List.of(new CareerBoard.Choice(CONFIRM,"确定保留原舰，结束委托并承担易卜拉欣的报复"),
                    new CareerBoard.Choice(BACK,"重新考虑"));
        }
        var keep=new CareerBoard.Choice(REFUSE,"告诉易卜拉欣想保留原舰");
        if (!canSurrender(CoopGuestMirrorHandle.current(player)) || HamatsuCallisto.terms(mission) == null) return List.of(keep);
        return List.of(new CareerBoard.Choice(CHOICE, "将本人持有的 ISS Hamatsu 交还易卜拉欣"),keep);
    }

    List<CareerBoard.Card> receipts(String actor) {
        var result=new java.util.ArrayList<CareerBoard.Card>();
        for (var entry:pending.entrySet()) {
            var row=CoopJson.parseObject(entry.getValue());
            if (!actor.equals(row.get("actor"))) continue;
            String phase=(String)row.get("phase");
            if (List.of("DECIDE","REFUSE_VERIFY","REFUSE_COMMIT").contains(phase)) continue;
            result.add(CareerBoard.Card.of(RECEIPT+entry.getKey(),2,"ISS Hamatsu 原舰交还",
                    "按原舰托管和易卜拉欣报酬回执核对",actor,(String)row.get("market"),
                    "REVIEW".equals(phase)?"待核对":"正在结算",entry.getValue(),
                    List.of(new CareerBoard.Choice("RECHECK","复核本人的原舰和报酬"))));
        }
        return result;
    }

    String recheck(String actor,CareerBoard.Card card,String choice,Map<String,IntelInfoPlugin> known) {
        if (!"RECHECK".equals(choice) || !receipts(actor).contains(card)) return "原舰回执已变化";
        String id=card.id().substring(RECEIPT.length());
        var row=CoopJson.parseObject(pending.get(id));
        String tx=(String)row.get("tx"),market=(String)row.get("market"),phase=(String)row.get("phase");
        if ("REVIEW".equals(phase)) {
            var mission=known.get(id);
            if (rewardPaid(row,actor,tx) && mission instanceof GAReturnHamatsu nativeMission
                    && nativeMission.getCurrentStage()==GAReturnHamatsu.Stage.COMPLETED) phase="commit";
            else if (mission instanceof GAReturnHamatsu nativeMission
                    && nativeMission.getCurrentStage()==GAReturnHamatsu.Stage.FAILED) phase="return";
            else return "原船保留在本单托管中，等待与原任务一致的报酬或任务结局";
            row.put("phase",phase);
            pending.put(id,json(row));
        }
        if ("CALLISTO_PAYOUT".equals(phase)) HamatsuCallisto.read((String) row.get("callisto")).recheck(transfers, actor, tx, market);
        if (List.of("HOLD","commit","return").contains(phase))
            transfers.recheck(effect(actor,tx,market,phase.equals("HOLD")?"hold":phase));
        return "已提交本人原舰回执复核";
    }

    private static boolean rewardPaid(Map<String,Object> row,String owner,String tx) {
        var bridge=coop.combat.CoopBattleBridge.active();
        return row.get("grant") instanceof String grant && row.get("price") instanceof Number price
                && bridge!=null && bridge.hamatsuPaid(grant,owner,tx,price.intValue());
    }

    static boolean canSurrender(CampaignFleetAPI fleet) {
        return fleet != null && fleet.getFleetData() != null && fleet.getFleetData().getMembersListCopy().size() > 1;
    }

    NativeMissionChoice.NativeReply execute(String id, IntelInfoPlugin intel, String owner, String player, String choice) {
        if (!List.of(CHOICE,REFUSE,CONFIRM,BACK).contains(choice)) return null;
        if (choices(id, intel, owner, player).stream().noneMatch(c->c.id().equals(choice)))
            return new NativeMissionChoice.NativeReply("任务、停靠状态或原船归属已变化");
        var mission = (GAReturnHamatsu)intel;
        if (BACK.equals(choice)) {
            pending.remove(id);
            return new NativeMissionChoice.NativeReply("已返回交船选择");
        }
        if (CONFIRM.equals(choice)) {
            var row=CoopJson.parseObject(pending.get(id));
            row.put("phase","REFUSE_VERIFY");pending.put(id,json(row));
            return new NativeMissionChoice.NativeReply("核对原舰后，将按本人选择拒绝交还");
        }
        var row = new LinkedHashMap<String, Object>();
        row.put("actor", player);
        row.put("tx", UUID.randomUUID().toString());
        row.put("market", mission.getPerson().getMarket().getId());
        if (REFUSE.equals(choice)) {
            row.put("phase", "DECIDE");
            pending.put(id, json(row));
            return new NativeMissionChoice.NativeReply("易卜拉欣要求你重新考虑，选择尚未生效");
        }
        var terms = HamatsuCallisto.terms(mission);
        if (terms == null) return new NativeMissionChoice.NativeReply("原任务的归还报酬已变化");
        row.put("phase", "HOLD");
        row.put("callisto", terms.encode());
        pending.put(id, json(row));
        return new NativeMissionChoice.NativeReply("等待本人舰队交出原任务舰");
    }

    void reconcile(Map<String,IntelInfoPlugin> known, Map<String,String> owners) {
        kanta.advance(known, owners);
        for (String id : List.copyOf(pending.keySet())) {
            var row = CoopJson.parseObject(pending.get(id));
            String player = (String)row.get("actor"), tx = (String)row.get("tx"), market=(String)row.get("market");
            String phase = (String)row.get("phase");
            var mission = known.get(id) instanceof GAReturnHamatsu m ? m : null;
            if (phase.equals("DECIDE")) {
                if (mission==null || !open(mission) || !player.equals(owners.get(id)) || !atContact(player,mission)) pending.remove(id);
                continue;
            }
            if (phase.startsWith("REFUSE_")) {
                refuse(id,row,player,tx,market,mission,owners.get(id));
                continue;
            }
            boolean committed = mission != null && mission.getCurrentStage() == GAReturnHamatsu.Stage.COMPLETED;
            if (phase.equals("HOLD")) {
                var hold = effect(player,tx,market,"hold");
                if (!transfers.isQueued(hold.id()) && (mission == null || !open(mission) || !player.equals(owners.get(id)) || !atContact(player,mission))) {
                    pending.remove(id); continue;
                }
                transfers.queue(hold);
                String status = transfers.status(hold.id());
                if (status.equals("REFUSED")) { pending.remove(id); continue; }
                if (!status.equals("APPLIED")) continue;
                if (mission == null || !open(mission) || !player.equals(owners.get(id)) || !atContact(player, mission)
                        || member(sector.getPlayerFleet(), false) != null) phase = "return";
                else phase = row.containsKey("callisto") ? "CALLISTO" : "NATIVE";
                row.put("phase",phase);
                pending.put(id,json(row));
            }
            if (phase.equals("CALLISTO")) {
                if (mission == null || !player.equals(owners.get(id)) || !HamatsuCallisto.finishNative(sector, mission)) continue;
                phase = "CALLISTO_PAYOUT";
                row.put("phase", phase);
                pending.put(id, json(row));
            }
            if (phase.equals("CALLISTO_PAYOUT")) {
                if (!HamatsuCallisto.read((String) row.get("callisto")).settled(transfers, player, tx, market)) continue;
                phase = "commit";
                row.put("phase", phase);
                pending.put(id, json(row));
            }
            if (phase.equals("NATIVE")) {
                if (mission != null && open(mission)) {
                    if (!player.equals(owners.get(id)) || !atContact(player,mission)) {
                        row.put("phase","return");pending.put(id,json(row));continue;
                    }
                    var bridge=coop.combat.CoopBattleBridge.active();
                    String grant=bridge==null ? null : bridge.bindHamatsuReward(mission,player,tx);
                    if (grant==null) continue;
                    var credits=sector.getPlayerFleet().getCargo().getCredits();
                    int price=mission.getCreditsReward();
                    float before=credits.get();
                    if (!Float.isFinite(before) || !(before+price>before)) continue;
                    row.put("grant",grant);row.put("price",price);row.put("hostBefore",Float.toHexString(before));
                    pending.put(id,json(row));
                    // Only the guest escrow changed a fleet. The native transferHamatsu rule would instead remove the host's ship.
                    sector.getMemoryWithoutUpdate().set("$gaRH_completed",true);
                    mission.checkStageChangesAndTriggers(null,null);
                    committed = mission.getCurrentStage() == GAReturnHamatsu.Stage.COMPLETED;
                    if (committed && (mission.getResult()==null || !mission.getResult().success || mission.getResult().reward!=price
                            || Float.compare(credits.get(),before+price)!=0)) {
                        row.put("phase","REVIEW");pending.put(id,json(row));continue;
                    }
                }
                if (!committed && mission != null && mission.getCurrentStage() == GAReturnHamatsu.Stage.RETURN_HAMATSU
                        && sector.getMemoryWithoutUpdate().get("$gaRH_ref") == mission
                        && sector.getMemoryWithoutUpdate().getBoolean("$gaRH_completed")) {
                    mission.checkStageChangesAndTriggers(null,null);
                    committed = mission.getCurrentStage() == GAReturnHamatsu.Stage.COMPLETED;
                }
                if (committed && row.containsKey("grant")) {
                    int price=((Number)row.get("price")).intValue();
                    if (mission.getResult()==null || !mission.getResult().success || mission.getResult().reward!=price) {
                        row.put("phase","REVIEW");pending.put(id,json(row));continue;
                    }
                }
                if (committed) phase = "commit";
                else if (mission == null || mission.getCurrentStage() == GAReturnHamatsu.Stage.FAILED) phase = "return";
                else continue;
                row.put("phase",phase);
                pending.put(id,json(row));
            }
            if (phase.equals("REVIEW") && committed && rewardPaid(row,player,tx)) {
                row.put("phase","commit");pending.put(id,json(row));phase="commit";
            }
            if (phase.equals("commit") || phase.equals("return")) {
                if (phase.equals("commit") && !row.containsKey("callisto") && !rewardPaid(row,player,tx)) continue;
                var release = effect(player,tx,market,phase);
                transfers.queue(release);
                if (!transfers.status(release.id()).equals("APPLIED")) continue;
                pending.remove(id);
            }
        }
    }

    private void refuse(String id,Map<String,Object> row,String player,String tx,String market,
                        GAReturnHamatsu mission,String owner) {
        String phase=(String)row.get("phase");
        if ("REFUSE_VERIFY".equals(phase)) {
            if (mission==null || !open(mission) || !player.equals(owner) || !atContact(player,mission)
                    || member(sector.getPlayerFleet(),false)!=null || member(CoopGuestMirrorHandle.current(player),true)==null) {
                pending.remove(id);return;
            }
            var proof=effect(player,tx,market,"verify");
            transfers.queue(proof);
            String status=transfers.status(proof.id());
            if ("REFUSED".equals(status) || "REVIEW".equals(status)) {pending.remove(id);return;}
            if (!"APPLIED".equals(status)) return;
            row.put("pursuit", mission.rollProbability(0.5f) ? 1 : 0);
            row.put("phase","REFUSE_COMMIT");pending.put(id,json(row));
            phase="REFUSE_COMMIT";
        }
        if ("REFUSE_COMMIT".equals(phase)) {
            if (mission==null || !player.equals(owner) || mission.getCurrentStage()==GAReturnHamatsu.Stage.COMPLETED) {
                pending.remove(id);return;
            }
            Object pursuit = row.get("pursuit");
            boolean pursue = Boolean.TRUE.equals(pursuit) || pursuit instanceof Number value && value.intValue() == 1;
            if (mission.getCurrentStage()!=GAReturnHamatsu.Stage.FAILED) {
                var mem=sector.getMemoryWithoutUpdate();
                if (mem.get("$gaRH_ref")!=mission || mission.getCurrentStage()!=GAReturnHamatsu.Stage.RETURN_HAMATSU) return;
                if (pursue && !NativeKantaRetaliation.ensureHamatsu(sector,tx,player,mission.getGenRandom())) return;
                mem.set("$gaRH_failed",true);
                mission.checkStageChangesAndTriggers(null,null);
            }
            if (mission.getCurrentStage()!=GAReturnHamatsu.Stage.FAILED) return;
            if (pursue && !NativeKantaRetaliation.arm(sector,tx,player)) return;
            row.put("phase","REFUSE_STANDING");pending.put(id,json(row));
        }
        var penalty=effect(player,tx,market,"standing");
        transfers.queue(penalty);
        if ("APPLIED".equals(transfers.status(penalty.id()))) pending.remove(id);
    }

    static CareerTransfers.Effect effect(String actor,String tx,String market,String op) {
        return new CareerTransfers.Effect("hamatsu."+tx+"."+op,actor,KIND,TTBlackSite.HAMATSU_ID,json(Map.of("tx",tx,"market",market,"op",op)),1);
    }

    static Map<String,Object> pursuit(SectorAPI sector,String actor) {
        var scheduled=CareerBoard.table(sector.getPersistentData(),"hamatsuRetaliations");
        if (!scheduled.containsValue(actor)) return Map.of();
        var mirror=CoopGuestMirrorHandle.current(actor);
        if (mirror==null || mirror.getContainingLocation()==null) return Map.of();
        for (var fleet:mirror.getContainingLocation().getFleets()) {
            var mem=fleet.getMemoryWithoutUpdate();
            if (mem==null || !fleet.isAlive() || fleet.isDespawning() || !mem.getBoolean("$gaRH_consequences")
                    || !actor.equals(mem.get(PURSUIT_OWNER)) || !(mem.get("$coopHamatsuSchedule") instanceof String tx)
                    || !actor.equals(scheduled.get(tx))) continue;
            return Map.of("actor",actor,"fleet",fleet.getId(),"tx",tx);
        }
        return Map.of();
    }

    static void mirrorPursuit(SectorAPI sector,String actor,Map<String,Object> grant) {
        if (!actor.equals(grant.get("actor")) || !(grant.get("fleet") instanceof String id) || id.isBlank() || id.length()>200
                || !(grant.get("tx") instanceof String tx) || !tx.matches("[a-f0-9-]{36}")) return;
        var player=sector.getPlayerFleet();
        if (player==null || player.getContainingLocation()==null) return;
        var history=CareerBoard.table(sector.getPersistentData(),"hamatsuHails."+CareerBoard.hash(actor));
        for (var fleet:player.getContainingLocation().getFleets()) {
            var mem=fleet.getMemoryWithoutUpdate();
            if (mem==null || !id.equals(mem.get(coop.fleet.CoopMirrorTags.NPC_MIRROR_TAG))) continue;
            mem.set("$gaRH_consequences",true);
            // A new mirror of the same ship must retain both native one-use dialogue flags.
            if (id.equals(history.get(tx+".greeting")) || mem.getBoolean("$gaRH_encounteredAlready")) {
                mem.set("$gaRH_encounteredAlready",true);history.put(tx+".greeting",id);
            }
            if (id.equals(history.get(tx+".comm")) || mem.getBoolean("$ignorePlayerCommRequests")) {
                mem.set("$ignorePlayerCommRequests",true);history.put(tx+".comm",id);
            }
            return;
        }
    }

    static boolean valid(String id,String item,String data,int qty) {
        if (qty!=1 || !TTBlackSite.HAMATSU_ID.equals(item)) return false;
        try {
            var p = CoopJson.parseObject(data);
            var tx = UUID.fromString((String)p.get("tx")).toString();
            return p.size()==3 && List.of("hold","return","commit","verify","standing").contains(p.get("op")) && id.equals("hamatsu."+tx+"."+p.get("op"))
                    && p.get("market") instanceof String m && !m.isBlank() && m.length()<=160;
        } catch (RuntimeException malformed) {return false;}
    }

    static boolean hasEscrow(SectorAPI sector, String actor, String tx) {
        return sector.getPersistentData().get(ESCROW) instanceof Map<?, ?> held
                && held.get(actor + "." + tx) instanceof FleetMemberAPI original && originalHull(original);
    }

    @SuppressWarnings("unchecked")
    static String apply(CareerTransfers.Effect effect, String hash, CampaignFleetAPI fleet, Map<String,String> receipts) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || fleet != sector.getPlayerFleet() || fleet.getFleetData()==null) return "WAIT";
        var args=CoopJson.parseObject(effect.payload());
        String op=(String)args.get("op"), tx=(String)args.get("tx");
        String key=effect.player()+"."+tx;
        var held=(Map<String,FleetMemberAPI>)sector.getPersistentData().computeIfAbsent(ESCROW, k -> new LinkedHashMap<String,FleetMemberAPI>());
        var previous=receipts.get(effect.id());
        if(previous!=null){
            var record=CoopJson.parseObject(previous);
            if(!hash.equals(record.get("hash")))return "REVIEW";
            if ("APPLIED".equals(record.get("state")) || "REFUSED".equals(record.get("state"))) return (String)record.get("state");
        }
        var current=member(fleet,false);
        boolean conflictingHull = current == null && fleet.getFleetData().getMembersListCopy().stream()
                .anyMatch(ship -> TTBlackSite.HAMATSU_ID.equals(ship.getId()));
        if (op.equals("standing")) {
            var person=sector.getImportantPeople()==null?null:sector.getImportantPeople().getPerson(People.IBRAHIM);
            return coop.campaign.CoopPersonalReputation.applyPerson(sector,effect.player(),effect.id(),hash,person,-0.4f,com.fs.starfarer.api.campaign.RepLevel.HOSTILE);
        }
        if (op.equals("verify")) {
            var market=sector.getEconomy()==null ? null : sector.getEconomy().getMarket((String)args.get("market"));
            if (current==null || fleet.getBattle()!=null || market==null || !NativeCareerMissions.near(fleet,market.getPrimaryEntity()))
                    return refuseEffect(receipts,effect.id(),hash);
            receipts.put(effect.id(),json(Map.of("hash",hash,"state","APPLIED")));
            return "APPLIED";
        }
        if (op.equals("hold")) {
            if (previous==null) {
                var market=sector.getEconomy()==null ? null : sector.getEconomy().getMarket((String)args.get("market"));
                if (current==null || !canSurrender(fleet) || market==null || fleet.getBattle()!=null || !NativeCareerMissions.near(fleet,market.getPrimaryEntity()))
                    return refuseEffect(receipts,effect.id(),hash);
                if (held.containsKey(key)) return "REVIEW";
                held.put(key,current);
                receipts.put(effect.id(),json(Map.of("hash",hash,"state","APPLYING")));
            }
            var original=held.get(key);
            if (!originalHull(original) || conflictingHull || current!=null && current!=original) return "REVIEW";
            if (current!=null) {
                if (!canSurrender(fleet)) {held.remove(key);return refuseEffect(receipts,effect.id(),hash);}
                fleet.getFleetData().removeFleetMember(original);
            }
            if(member(fleet,false)!=null)return "REVIEW";
        } else {
            var original=held.get(key);
            if (conflictingHull || original != null && !originalHull(original)
                    || original==null && previous==null || op.equals("commit") && current!=null) return "REVIEW";
            receipts.put(effect.id(),json(Map.of("hash",hash,"state","APPLYING")));
            if (op.equals("return")) {
                if (current!=null && original!=null && current!=original) return "REVIEW";
                if (current==null && original!=null) fleet.getFleetData().addFleetMember(original);
                if (member(fleet,false)==null) return "REVIEW";
            }
            held.remove(key);
        }
        receipts.put(effect.id(),json(Map.of("hash",hash,"state","APPLIED")));
        return "APPLIED";
    }

    private static String refuseEffect(Map<String,String> receipts,String id,String hash) {
        receipts.put(id,json(Map.of("hash",hash,"state","REFUSED")));
        return "REFUSED";
    }
}
