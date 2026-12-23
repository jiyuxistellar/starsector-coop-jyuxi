package coop.career;

import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_IsFactionRuler;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_TransferMarket;
import com.fs.starfarer.api.util.Misc;
import coop.colony.CoopColonyProvenance;
import coop.net.CoopJson;
import exerelin.campaign.DiplomacyManager;
import exerelin.campaign.PlayerFactionStore;
import exerelin.campaign.SectorManager;
import exerelin.campaign.ai.action.StrategicActionDelegate.ActionStatus;
import exerelin.campaign.econ.TributeCondition;
import exerelin.campaign.intel.diplomacy.*;
import exerelin.campaign.intel.missions.ConquestMissionIntel;
import exerelin.utilities.NexUtilsFaction;
import java.util.*;
import java.util.function.Supplier;
import static coop.compat.CoopNexCommandLedger.json;

/** Resolves original faction offers and routes market offers to the proven colony owner. */
final class NexTimedProposals {
    static final String PREFIX=NexMissionWork.PREFIX+"diplomacy.";
    private static final Map<Class<? extends TimedDiplomacyIntel>,String> TYPES=Map.of(
            CeasefirePromptIntel.class,"停火或和平提案",InterventionIntel.class,"外交干预",
            AllianceOfferIntel.class,"结盟或合并联盟", TributeIntel.class,"殖民地贡赋",RequestMarketIntel.class,"请求移交市场");
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final String host;
    private final Supplier<Map<String,String>> participants;
    private final Map<String,TimedDiplomacyIntel> refs;
    private final Map<String,String> entries;
    private final List<TimedDiplomacyIntel> hiddenForOwner;
    private final IdentityHashMap<TimedDiplomacyIntel,String> known=new IdentityHashMap<>();

    @SuppressWarnings("unchecked")
    NexTimedProposals(SectorAPI sector,String host,Supplier<Map<String,String>> participants,CareerTransfers transfers) {
        this.sector=sector;this.host=host;this.participants=participants;this.transfers=transfers;
        var data=sector.getPersistentData();
        refs=(Map<String,TimedDiplomacyIntel>)data.computeIfAbsent("coop.career.timedDiplomacyRefs.v1",k->new LinkedHashMap<>());
        hiddenForOwner=(List<TimedDiplomacyIntel>)data.computeIfAbsent("coop.career.timedDiplomacyHidden.v1",k->new ArrayList<>());
        entries=CareerBoard.table(data,"timedDiplomacyOffers");
        refs.forEach((id,intel)->known.put(intel,id));
    }
    private MarketAPI market(TimedDiplomacyIntel intel) {
        if (intel instanceof RequestMarketIntel demand) return demand.getMarket();
        if (intel instanceof TributeIntel tribute) {
            var location=tribute.getMapLocation(null);
            return location==null?null:location.getMarket();
        }
        return null;
    }
    private String recipient(TimedDiplomacyIntel intel) {
        if (intel instanceof InterventionIntel intervention) return intervention.getRecipientFactionId();
        var port=market(intel);
        if (port!=null) return port.getFactionId();
        return intel instanceof CeasefirePromptIntel || intel instanceof AllianceOfferIntel ? PlayerFactionStore.getPlayerFactionId() : null;
    }
    private String decisionOwner(TimedDiplomacyIntel intel) {
        var port=market(intel);
        return decisionOwner(host, port!=null && port.isPlayerOwned(), CoopColonyProvenance.owner(port));
    }
    static String decisionOwner(String host,boolean playerOwned,String provenOwner) {
        return playerOwned && provenOwner!=null && !provenOwner.isBlank() ? provenOwner : host;
    }
    private boolean live(TimedDiplomacyIntel intel) {
        if (intel==null || intel.getState()!=0 || intel.isEnding() || intel.isEnded()
                || intel.getStrategicActionDaysRemaining()<=0 || !sector.getIntelManager().hasIntel(intel)) return false;
        String faction=recipient(intel);
        if (faction==null || sector.getFaction(faction)==null || intel.getFactionForUIColors()==null) return false;
        var port=market(intel);
        if (intel instanceof TributeIntel || intel instanceof RequestMarketIntel)
            return port!=null && port.isInEconomy() && sector.getEconomy().getMarket(port.getId())==port
                    && Nex_IsFactionRuler.isRuler(port.getFaction()) && port.getFaction()!=intel.getFactionForUIColors();
        if (intel instanceof AllianceOfferIntel offer) {
            var mine = exerelin.campaign.AllianceManager.getFactionAlliance(faction);
            var theirs = exerelin.campaign.AllianceManager.getFactionAlliance(offer.getFactionForUIColors().getId());
            return compatible(mine,theirs,offer.getAlliance(),offer.getAlliance2());
        }
        return intel instanceof CeasefirePromptIntel
                || intel instanceof InterventionIntel && Nex_IsFactionRuler.isRuler(faction);
    }
    static boolean compatible(Object mine,Object theirs,Object first,Object second) {
        if (mine != null && mine == theirs) return false;
        return (mine == first && theirs == second) || (mine == second && theirs == first);
    }
    private boolean activeTribute(TimedDiplomacyIntel intel) {
        if (!(intel instanceof TributeIntel) || intel.getState()!=1 || intel.isEnding() || intel.isEnded()
                || !sector.getIntelManager().hasIntel(intel)) return false;
        var port=market(intel);
        return port!=null && port.isInEconomy() && sector.getEconomy().getMarket(port.getId())==port
                && port.hasCondition(TributeCondition.CONDITION_ID) && Nex_IsFactionRuler.isRuler(port.getFaction());
    }
    private static String members(exerelin.campaign.alliances.Alliance alliance) {
        return alliance == null ? "" : alliance.getName()+" ("+String.join(", ",new TreeSet<>(alliance.getMembersCopy()))+")";
    }
    private boolean canAdvise(String actor,String faction) {
        if(host.equals(actor) || !participants.get().containsKey(actor)) return false;
        String alignment=PersonalCommissions.forPlayer(sector,actor);
        return alignment!=null && faction.equals(alignment.isEmpty()?Factions.PLAYER:alignment);
    }
    private static boolean factionReply(TimedDiplomacyIntel intel) {
        return intel instanceof CeasefirePromptIntel || intel instanceof InterventionIntel;
    }
    private boolean canReply(String actor,String faction,TimedDiplomacyIntel intel) {
        if (!factionReply(intel) || Factions.PLAYER.equals(faction) || !Nex_IsFactionRuler.isRuler(faction)
                || !canAdvise(actor,faction)) return false;
        return participants.get().keySet().stream().noneMatch(other -> !actor.equals(other) && canAdvise(other,faction));
    }
    private String context(TimedDiplomacyIntel intel) {
        var recipient=sector.getFaction(recipient(intel));var port=market(intel);
        String detail=intel.getFactionForUIColors().getDisplayName()+" → "+recipient.getDisplayName();
        if(port!=null)detail+=" · "+port.getName();
        if(intel instanceof InterventionIntel intervention) {
            var friend=sector.getFaction(intervention.getFriendId());if(friend!=null)detail+=" · "+friend.getDisplayName();
        }
        if (intel instanceof AllianceOfferIntel a) detail+=" · "+members(a.getAlliance())+" · "+members(a.getAlliance2());
        if (intel instanceof TributeIntel) {
            if (activeTribute(intel)) detail+=" · 贡赋已生效";
            detail+=" · 拒付关系变化 "+Math.round(tributePenalty(port)*100f);
        }
        if (intel instanceof RequestMarketIntel) {
            detail+=" · 移交补偿 "+ConquestMissionIntel.calculateReward(port,true)+" 信用点";
        }
        return detail;
    }
    private void register(TimedDiplomacyIntel intel) {
        if(known.containsKey(intel) || !(live(intel) || activeTribute(intel))) return;
        String id=UUID.randomUUID().toString();
        var data=new LinkedHashMap<String,Object>();
        data.put("title",TYPES.get(intel.getClass()));data.put("detail",context(intel));data.put("faction",recipient(intel));
        data.put("owner",decisionOwner(intel));
        data.put("state","OPEN");data.put("votes",new LinkedHashMap<String,String>());
        var port=market(intel);data.put("market",port==null?"":port.getId());
        entries.put(id,json(data));refs.put(id,intel);known.put(intel,id);
    }
    private boolean factionResultConfirmed(TimedDiplomacyIntel intel,Map<String,Object> entry) {
        boolean accepted = intel.getState()==1;
        var recipient = sector.getFaction((String)entry.get("faction"));
        if (recipient==null) return false;
        var other = intel.getFactionForUIColors();
        if (intel instanceof InterventionIntel intervention) {
            if (accepted) other=sector.getFaction(intervention.getFriendId());
        } else if (!accepted) return true;
        return other!=null && recipient.isHostileTo(other)==!accepted && other.isHostileTo(recipient)==!accepted;
    }
    private boolean finish(String id,TimedDiplomacyIntel intel,Map<String,Object> entry) {
        String outcome="expire".equals(entry.get("decision")) ? "已到期" : switch(intel.getState()) {
            case 1->"已接受";case -1->"已拒绝或到期";default->"已结束";
        };
        boolean confirmed=true;
        if (factionReply(intel) && intel.getState()!=0) {
            confirmed=factionResultConfirmed(intel,entry);
            if (!confirmed) outcome="原生外交结果待核对";
            else if (intel.getStrategicActionDaysRemaining()<=0) outcome=intel.getState()==1 ? "按原规则到期后接受" : "按原规则到期后拒绝";
        }
        close(id,intel,entry,outcome);
        return confirmed;
    }
    private void close(String id,TimedDiplomacyIntel intel,Map<String,Object> entry,String outcome) {
        entry.put("state",outcome);entries.put(id,json(entry));refs.remove(id);known.remove(intel);
    }
    static boolean termsMatch(Map<String,Object> saved,String faction,String detail,String owner,String host){
        return Objects.equals(saved.get("faction"),faction) && Objects.equals(saved.get("detail"),detail)
                && Objects.equals(saved.getOrDefault("owner",host),owner);
    }
    private boolean sameTerms(Map<String,Object> row,TimedDiplomacyIntel intel) {
        var port=market(intel);
        return Objects.equals(row.get("market"),port==null?"":port.getId())
                && termsMatch(row,recipient(intel),context(intel),decisionOwner(intel),host);
    }
    void refresh() {
        for (var e:List.copyOf(refs.entrySet())) {
            var intel=e.getValue();
            var raw=entries.get(e.getKey());
            if(raw==null){refs.remove(e.getKey());known.remove(intel);continue;}
            var row=CoopJson.parseObject(raw);
            if (intel instanceof CeasefirePromptIntel && intel.getState()==0 && !intel.isEnding() && !intel.isEnded()
                    && !Objects.equals(row.get("faction"),recipient(intel))) {
                // Nexerelin resolves the ceasefire against the current commission when accepting it.
                intel.abortStrategicAction();
                close(e.getKey(),intel,row,"原提案接收势力已变化");
                continue;
            }
            if ("PERSONAL_COMMIT".equals(row.get("state"))) {
                finishPersonal(e.getKey(),intel,row);
                continue;
            }
            if (row.containsKey("compensation") && !settleCompensation(e.getKey(),intel,row)) continue;
            if ("OPEN".equals(row.get("state")) && (live(intel) || activeTribute(intel)) && !sameTerms(row,intel)) {
                close(e.getKey(),intel,row,"原提案条件已变化");
                continue;
            }
            if (activeTribute(intel) && "OPEN".equals(row.get("state"))) continue;
            if (intel.getState()!=0 || intel.isEnding() || intel.isEnded() || !sector.getIntelManager().hasIntel(intel)) {
                finish(e.getKey(),intel,row);
            }
        }
        for(var type:TYPES.keySet()) for(var intel:sector.getIntelManager().getIntel(type))
            if(intel.getClass()==type) register((TimedDiplomacyIntel)intel);
        reconcileNativeAccess();
        if(entries.size()>160) {
            var it=entries.keySet().iterator();
            while(entries.size()>160 && it.hasNext()) if(!refs.containsKey(it.next())) it.remove();
        }
    }
    List<CareerBoard.Card> cards(String actor) {
        List<CareerBoard.Card> cards=new ArrayList<>();
        var latestClosed=entries.keySet().stream().filter(id->!refs.containsKey(id)).toList();
        var recent=latestClosed.subList(Math.max(0,latestClosed.size()-12),latestClosed.size());
        for(var e:entries.entrySet()) {
            if(!refs.containsKey(e.getKey()) && !recent.contains(e.getKey()))continue;
            var row=CoopJson.parseObject(e.getValue());String faction=(String)row.get("faction");
            String owner=(String)row.getOrDefault("owner",host);
            var intel=refs.get(e.getKey());
            boolean delegate=canReply(actor,faction,intel);
            boolean authority=owner.equals(actor) || delegate;
            boolean adviser=canAdvise(actor,faction);
            if (!authority && !host.equals(actor) && !adviser) continue;
            String status=(String)row.get("state");
            String detail=(String)row.get("detail");List<CareerBoard.Choice> choices=List.of();
            if(live(intel) || activeTribute(intel)) {
                if (!sameTerms(row,intel)) continue;
                var votes=(Map<?,?>)row.get("votes");long agree=votes.entrySet().stream()
                        .filter(v->"yes".equals(v.getValue()) && canAdvise((String)v.getKey(),faction)).count();
                long disagree=votes.entrySet().stream().filter(v->"no".equals(v.getValue()) && canAdvise((String)v.getKey(),faction)).count();
                if (!activeTribute(intel)) detail+=" · 剩余 "+(int)Math.ceil(intel.getStrategicActionDaysRemaining())+" 天";
                detail+=" · 赞同 "+agree+"，反对 "+disagree;
                String own=(String)votes.get(actor);
                if (!authority && own!=null)detail+=" · 本人已"+("yes".equals(own)?"赞同":"反对");
                if("OPEN".equals(status)) {
                    status=authority?"等待本人答复":"等待归属人答复";
                    choices=authority?List.of(new CareerBoard.Choice("accept","接受原生提案"),new CareerBoard.Choice("reject","拒绝原生提案"))
                            :adviser?List.of(new CareerBoard.Choice("yes","建议接受"),new CareerBoard.Choice("no","建议拒绝")):List.of();
                    if (activeTribute(intel)) choices = authority
                            ? List.of(new CareerBoard.Choice("cancelTribute","拒绝继续纳贡"))
                            : adviser?List.of(new CareerBoard.Choice("yes","建议拒付"),new CareerBoard.Choice("no","建议继续纳贡")):List.of();
                } else status="正在核对原生决定";
            } else if(intel!=null || "OPEN".equals(status))continue;
            String identity=delegate ? faction+"/"+PersonalCommissions.activeContract(sector,actor,faction) : faction;
            cards.add(CareerBoard.Card.of(PREFIX+e.getKey(),10,(String)row.get("title"),detail,actor,(String)row.get("market"),
                    status,identity,choices));
        }
        return cards;
    }
    private boolean settleCompensation(String id,TimedDiplomacyIntel intel,Map<String,Object> row) {
        if (!(intel instanceof RequestMarketIntel demand) || intel.getState()!=1 || demand.getMarket().getFaction()!=intel.getFactionForUIColors()) return false;
        int amount=((Number)row.get("compensation")).intValue();
        if (amount==0) return true;
        float before=Float.parseFloat((String)row.get("before"));
        var credits=sector.getPlayerFleet().getCargo().getCredits();
        if ("NATIVE".equals(row.get("balancePhase"))) {
            if (credits.get()!=before+amount) return false;
            row.put("balancePhase","MOVE");entries.put(id,json(row));
        }
        if ("MOVE".equals(row.get("balancePhase"))) {
            if (credits.get()==before+amount) credits.subtract(amount);
            if (credits.get()!=before) return false;
            row.put("balancePhase","RESERVED");entries.put(id,json(row));
        }
        transfers.queue(new CareerTransfers.Effect("diplomacy.compensation."+id,(String)row.get("claimant"),"CREDITS","","",amount));
        return true;
    }

    static boolean personalChoice(boolean active,String choice) {
        return active ? "cancelTribute".equals(choice) : Set.of("accept","reject").contains(choice);
    }

    private static float tributePenalty(MarketAPI port) {
        return -TributeIntel.REJECT_REP_PENALTY*Math.max(1,port.getSize()-1);
    }

    private boolean decidePersonal(String id,TimedDiplomacyIntel intel,Map<String,Object> row,String choice) {
        var port=market(intel);
        var sponsor=intel.getFactionForUIColors();
        boolean accept="accept".equals(choice);
        int credits=0;
        float delta=0;
        if (intel instanceof RequestMarketIntel && accept) {
            credits=ConquestMissionIntel.calculateReward(port,true);
            if (credits<0 || credits>100000000) return false;
            delta=Math.max(.01f,.02f*port.getSize()+Nex_TransferMarket.getRepChange(port,sponsor.getId()).getModifiedValue()/100f);
        } else if (intel instanceof TributeIntel && !accept) {
            delta=tributePenalty(port);
        }
        if (!Float.isFinite(delta) || Math.abs(delta)>1) return false;

        row.put("state","PERSONAL_COMMIT");row.put("decision",choice);row.put("proposer",sponsor.getId());
        row.put("creditValue",credits);row.put("standing",Float.toHexString(delta));
        entries.put(id,json(row));
        if (intel instanceof RequestMarketIntel && accept) {
            // This is the native physical handover. The native button also pays the host, so the
            // separately journaled credit and standing effects go directly to the proven owner.
            SectorManager.transferMarket(port,sponsor,port.getFaction(),false,false,null,0);
            if (port.getFaction()!=sponsor || port.isPlayerOwned()) return false;
            CoopColonyProvenance.clear(port);
            intel.setState(1);
            endNative(intel,ActionStatus.SUCCESS);
        } else if (intel instanceof TributeIntel tribute && !accept) {
            port.getMemoryWithoutUpdate().set(TributeIntel.REJECTION_FACTION_MEM_KEY,sponsor.getId());
            if (port.hasCondition(TributeCondition.CONDITION_ID)) port.removeCondition(TributeCondition.CONDITION_ID);
            tribute.setStatus(TributeIntel.TributeStatus.REJECTED);
            tribute.setImportant(false);
            var manager=DiplomacyManager.getManager();
            var brain=manager==null ? null : manager.getDiplomacyBrain(sponsor.getId());
            if (brain!=null) brain.reportDiplomacyEvent(port.getFactionId(),-delta);
            endNative(tribute,"expire".equals(choice)?null:ActionStatus.FAILURE);
        } else if (accept) intel.accept();
        else intel.reject();
        return finishPersonal(id,intel,row);
    }

    private static void endNative(TimedDiplomacyIntel intel,ActionStatus result) {
        if (result!=null && intel.getStrategicAction()!=null) intel.getStrategicAction().end(result);
        intel.endAfterDelay();
    }

    private boolean finishPersonal(String id,TimedDiplomacyIntel intel,Map<String,Object> row) {
        String choice=(String)row.get("decision");
        if (!personalOutcome(intel,row,"accept".equals(choice))) {
            // An interrupted or unrelated market change must not mint a new payment.
            close(id,intel,row,"原生决定待核对");
            return false;
        }
        String owner=(String)row.get("owner");
        int credits=((Number)row.get("creditValue")).intValue();
        if (credits>0) transfers.queue(new CareerTransfers.Effect("diplomacy.compensation."+id,owner,"CREDITS","","",credits));
        float delta=Float.parseFloat((String)row.get("standing"));
        if (delta!=0) {
            String payload=PersonalStoryStanding.payload(null,(String)row.get("proposer"),delta,null);
            transfers.queue(new CareerTransfers.Effect(id+".diplomacyrep",owner,PersonalStoryStanding.KIND,"",payload,1));
        }
        finish(id,intel,row);
        return true;
    }

    private boolean personalOutcome(TimedDiplomacyIntel intel,Map<String,Object> row,boolean accepted) {
        if (intel.getState()!=(accepted?1:-1)) return false;
        var port=market(intel);
        if (intel instanceof RequestMarketIntel && accepted) {
            return row.get("proposer").equals(port.getFactionId()) && !port.isPlayerOwned();
        }
        if (intel instanceof TributeIntel) {
            if (accepted) return port.hasCondition(TributeCondition.CONDITION_ID);
            return !port.hasCondition(TributeCondition.CONDITION_ID) && row.get("proposer").equals(
                    port.getMemoryWithoutUpdate().getString(TributeIntel.REJECTION_FACTION_MEM_KEY));
        }
        return true;
    }

    private void reconcileNativeAccess() {
        Set<TimedDiplomacyIntel> owned=Collections.newSetFromMap(new IdentityHashMap<>());
        for (var intel:refs.values()) {
            if (!host.equals(decisionOwner(intel)) && (live(intel) || activeTribute(intel))) owned.add(intel);
        }
        for (var intel:List.copyOf(hiddenForOwner)) if (!owned.contains(intel)) {
            intel.setHidden(false);
            hiddenForOwner.remove(intel);
        }
        for (var intel:owned) if (!intel.isHidden()) {
            intel.setHidden(true);
            if (!hiddenForOwner.contains(intel)) hiddenForOwner.add(intel);
        }
        // A native TributeIntel can auto-refuse inside its advance call. Keep its ordinary
        // ticks and cancellation rules, but route an owned market's final tick through its ledger.
        var scripts=List.copyOf(sector.getScripts());
        for (var script:scripts) {
            if (script instanceof TributeDeadline clock) {
                if (owned.contains(clock.intel)) clock.control=this;
                else restore(clock);
            } else if (script instanceof TributeIntel tribute && owned.contains(tribute)) {
                sector.removeScript(tribute);
                sector.addScript(new TributeDeadline(tribute,this));
            }
        }
    }

    void release() {
        for (var intel:hiddenForOwner) intel.setHidden(false);
        hiddenForOwner.clear();
        for (var script:List.copyOf(sector.getScripts())) if (script instanceof TributeDeadline clock) restore(clock);
    }

    private void restore(TributeDeadline clock) {
        clock.control=null;
        sector.removeScript(clock);
        if (!clock.intel.isDone() && !sector.getScripts().contains(clock.intel)) sector.addScript(clock.intel);
    }

    private boolean expireTribute(TributeIntel intel,float amount) {
        var port=market(intel);
        if (!live(intel) || host.equals(decisionOwner(intel)) || !tributeStillValid(port,intel)) return false;
        var clock=sector.getClock();
        boolean elapsed=intel.getStrategicActionDaysRemaining()<=clock.convertToDays(amount);
        if (!elapsed && SectorManager.isFactionAlive(intel.getFactionForUIColors().getId())) return false;
        String id=known.get(intel);
        if (id==null) return false;
        var row=CoopJson.parseObject(entries.get(id));
        if (!sameTerms(row,intel)) {
            close(id,intel,row,"原提案条件已变化");
            register(intel);
            id=known.get(intel);
            if (id==null) return false;
            row=CoopJson.parseObject(entries.get(id));
        }
        decidePersonal(id,intel,row,elapsed?"expire":"reject");
        return true;
    }

    private static boolean tributeStillValid(MarketAPI port,TributeIntel intel) {
        if (port.getSize()>TributeCondition.MAX_SIZE || !port.getFaction().isPlayerFaction()) return false;
        var claimant=NexUtilsFaction.getClaimingFaction(port.getPrimaryEntity());
        return claimant==intel.getFactionForUIColors() && !claimant.isHostileTo(Factions.PLAYER)
                && claimant!=Misc.getCommissionFaction();
    }

    static final class TributeDeadline implements EveryFrameScript {
        private final TributeIntel intel;
        private transient NexTimedProposals control;

        TributeDeadline(TributeIntel intel,NexTimedProposals control) {
            this.intel=intel;this.control=control;
        }
        @Override public boolean isDone() { return intel.isDone(); }
        @Override public boolean runWhilePaused() { return intel.runWhilePaused(); }
        @Override public void advance(float amount) {
            if (control==null || !control.expireTribute(intel,amount)) intel.advance(amount);
        }
    }

    String act(String actor,CareerBoard.Card card,String choice) {
        String id=card.id().substring(PREFIX.length());var intel=refs.get(id);
        if(!(live(intel) || activeTribute(intel)) || !entries.containsKey(id))return "提案已到期或结案";
        var row=CoopJson.parseObject(entries.get(id));String faction=recipient(intel);
        if(!"OPEN".equals(row.get("state")) || !sameTerms(row,intel))
            return "提案条件已经变化";
        String owner=decisionOwner(intel);
        boolean delegate=canReply(actor,faction,intel);
        if(!owner.equals(actor) && !delegate) {
            if(!canAdvise(actor,faction) || !Set.of("yes","no").contains(choice))return "这份提案不属于本人势力";
            Map<String,Object> votes=new LinkedHashMap<>();
            ((Map<?,?>)row.get("votes")).forEach((k,v)->votes.put((String)k,v));
            votes.put(actor,choice);row.put("votes",votes);entries.put(id,json(row));return "已登记本人的外交意见";
        }
        if (!host.equals(owner)) {
            if (!personalChoice(activeTribute(intel),choice)) return "未知的外交决定";
            return decidePersonal(id,intel,row,choice) ? "本人已答复原生提案" : "当前无法核对原生决定";
        }
        if (activeTribute(intel)) {
            if (!"cancelTribute".equals(choice)) return "当前贡赋已生效";
            row.put("state","COMMIT");entries.put(id,json(row));
            intel.reject();
            if (intel.getState()==-1) finish(id,intel,row);
            return "已按争霸规则拒付贡赋";
        }
        if(!Set.of("accept","reject").contains(choice))return "未知的外交决定";
        if ("accept".equals(choice) && intel instanceof RequestMarketIntel demand) {
            String payee=CoopColonyProvenance.owner(demand.getMarket());
            if (payee!=null && !host.equals(payee)) {
                int amount=ConquestMissionIntel.calculateReward(demand.getMarket(),true);
                float before=sector.getPlayerFleet().getCargo().getCredits().get();
                if (amount < 0 || amount > 100000000 || !Float.isFinite(before) || before+amount-before != amount) return "当前无法核对原生补偿金额";
                row.put("compensation",amount);row.put("claimant",payee);row.put("before",Float.toString(before));row.put("balancePhase","NATIVE");
            }
        }
        row.put("state","COMMIT");entries.put(id,json(row));
        if("accept".equals(choice))intel.accept();
        else if (intel instanceof AllianceOfferIntel a) a.onExpire(); // same extended cooldown as the stock Reject button
        else intel.reject();
        if (row.containsKey("compensation") && !settleCompensation(id,intel,row)) return "正在核对移交补偿";
        if (intel.getState()==0 || !finish(id,intel,row)) return "原生决定待核对";
        return delegate ? "本人已答复原生提案" : "房主已答复提案";
    }
}
