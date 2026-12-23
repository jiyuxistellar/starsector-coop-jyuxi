package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.academy.*;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.util.Misc;
import coop.net.CoopJson;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Only acceptances made through the board have a proven advance and a known debtor. */
final class AcademyAdvances {
    private static final String PREFIX="academy.advance.";
    private static final String TURN_INS = "academyAdvanceTurnIns";
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String,String> rows;
    AcademyAdvances(SectorAPI sector,CareerTransfers transfers) {
        this.sector=sector;this.transfers=transfers;rows=CareerBoard.table(sector.getPersistentData(),"academyAdvances");
    }
    static String family(Object m) {
        return m!=null && m.getClass()==GABuyArtifact.class?"gaBA":m!=null && m.getClass()==GARansomResearcher.class?"gaRR":"";
    }

    static boolean beginTurnIn(SectorAPI sector, String id, String actor, BaseHubMission mission, ResearchCustody custody) {
        if (!custody.deliverable(custody.get(id), actor) || !reserveTurnIn(sector, id, actor, mission)) return false;
        if (custody.beginDelivery(id, actor)) return true;
        CareerBoard.table(sector.getPersistentData(), TURN_INS).remove(id);
        return false;
    }

    private static boolean reserveTurnIn(SectorAPI sector, String id, String actor, BaseHubMission mission) {
        String terms = mission.getPerson() == null || mission.getRepRewardSuccessPerson() == 0f && mission.getRepRewardSuccessFaction() == 0f
                ? "" : CoopGuestMilitaryBountyStanding.nativeTerms(mission);
        if (terms == null) return false;
        var journal = CareerBoard.table(sector.getPersistentData(), TURN_INS);
        journal.put(id, json(Map.of("actor", actor, "id", UUID.randomUUID().toString(), "terms", terms)));
        return true;
    }

    static void resumeTurnIn(SectorAPI sector, String id, String host, BaseHubMission mission, ResearchCustody custody) {
        String family = family(mission);
        var record = custody.get(id);
        if (family.isEmpty() || record == null) return;
        var journal = CareerBoard.table(sector.getPersistentData(), TURN_INS);
        if (record.deliveryPending() && "RETURN_TO_ACADEMY".equals(record.stage())
                && "RETURN_TO_ACADEMY".equals(String.valueOf(mission.getCurrentStage())) && !mission.isEnding() && !mission.isEnded()) {
            var memory = sector.getMemoryWithoutUpdate();
            String prefix = "$" + family;
            if (memory.get(prefix + "_ref") != mission || !memory.getBoolean(prefix + "_needToReturn")) return;
            if (!host.equals(record.executor())) {
                String current = journal.get(id);
                if (current == null) {
                    if (!reserveTurnIn(sector, id, record.executor(), mission)) return;
                } else if (!record.executor().equals(CoopJson.parseObject(current).get("actor"))) return;
                mission.setRepRewardPerson(0f);
                mission.setRepRewardFaction(0f);
            }
            memory.set(prefix + "_completed", true);
            mission.checkStageChangesAndTriggers(null, null);
        }
        custody.confirmNativeDelivery(id, host, mission);
        String raw = journal.get(id);
        var result = custody.get(id);
        if (raw == null || result == null) return;
        if (mission.getResult() != null && !mission.getResult().success && (mission.isEnding() || mission.isEnded())) {
            journal.remove(id);
            return;
        }
        if (!"DELIVERED".equals(result.state())) return;
        var terms = CoopJson.parseObject(raw);
        if (!result.executor().equals(terms.get("actor"))) return;
        String standing = (String) terms.get("terms");
        if (!standing.isEmpty()) CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),
                (String) terms.get("id"), result.executor(), standing, true);
        journal.remove(id);
    }

    static boolean turnInPending(SectorAPI sector, String id) {
        return CareerBoard.table(sector.getPersistentData(), TURN_INS).containsKey(id);
    }

    void accepted(String id,String actor,BaseHubMission m) {
        int amount=NativeFieldContracts.advanceAmount(m);String type=family(m);
        if(amount<=0 || type.isEmpty() || sector.getMemoryWithoutUpdate().get("$"+type+"_ref")!=m || m.getCurrentStage()==null)return;
        var raw=json(Map.of("actor",actor,"type",type,"amount",amount,"phase","ISSUED"));
        if(rows.putIfAbsent(id,raw)==null)issue(id,actor,amount);
    }
    private void issue(String id,String actor,int amount) {
        transfers.queue(new CareerTransfers.Effect(PREFIX+id+".give",actor,"CREDITS","","",amount));
    }
    boolean owes(String actor,String type) {
        if(type.isEmpty())return false;
        for(String raw:rows.values()){
            var r=CoopJson.parseObject(raw);
            if(actor.equals(r.get("actor")) && type.equals(r.get("type")) && List.of("OWES","PAY").contains(r.get("phase")))return true;
        }
        return false;
    }
    private static boolean failed(BaseHubMission m) {
        return m.getResult()!=null && !m.getResult().success && Set.of("FAILED","FAILED_DECIV").contains(String.valueOf(m.getCurrentStage()));
    }
    void advance(Map<String,IntelInfoPlugin> refs) {
        for(String id:List.copyOf(rows.keySet())) {
            var r=CoopJson.parseObject(rows.get(id));String actor=(String)r.get("actor"), phase=(String)r.get("phase"),type=(String)r.get("type");
            int amount=((Number)r.get("amount")).intValue();
            if("ISSUED".equals(phase)){
                issue(id,actor,amount);
                if(!(refs.get(id) instanceof BaseHubMission m) || !type.equals(family(m)) || m.getResult()==null)continue;
                if(m.getResult().success || !failed(m)){r.put("phase","CLOSED");rows.put(id,json(r));continue;}
                var memory=sector.getMemoryWithoutUpdate();String key="$"+type;
                if(!memory.getBoolean(key+"_playerOwes") || !Misc.getWithDGS(amount).equals(Objects.toString(memory.get(key+"_failedCredits"),"")))continue;
                // The native failure trigger created this exact debt. Resolve it on the debtor's next Academy visit.
                r.put("phase","OWES"); rows.put(id,json(r));
                memory.unset(key+"_playerOwes"); memory.unset(key+"_failedCredits");
                if("gaBA".equals(type))memory.unset(key+"_failedItem");
            } else if("PAY".equals(phase)){
                var debit=new CareerTransfers.Effect((String)r.get("payment"),actor,"CREDITS","","",-amount);
                transfers.queue(debit);String reply=transfers.status(debit.id());
                if("APPLIED".equals(reply) || "REFUSED".equals(reply)){
                    r.put("phase",reply.equals("APPLIED")?"CLOSED":"OWES");rows.put(id,json(r));
                }
            }
        }
    }
    boolean retained(String id) {var raw=rows.get(id);return raw!=null && "ISSUED".equals(CoopJson.parseObject(raw).get("phase"));}
    private String port(CampaignFleetAPI fleet) {
        var p=sector.getImportantPeople()==null?null:sector.getImportantPeople().getPerson(People.SEBESTYEN);
        var m=p==null?null:p.getMarket();
        return m!=null && m.isInEconomy() && fleet!=null && fleet.isAlive() && fleet.getBattle()==null &&
                NativeCareerMissions.near(fleet,m.getPrimaryEntity())?m.getId():"";
    }
    List<CareerBoard.Card> cards(String actor,CampaignFleetAPI fleet) {
        if(rows.isEmpty())return List.of();
        String market=port(fleet);
        if(market.isEmpty())return List.of();
        var cards=new ArrayList<CareerBoard.Card>();
        for(var e:rows.entrySet()){
            var r=CoopJson.parseObject(e.getValue());
            if(actor.equals(r.get("actor")) && "OWES".equals(r.get("phase")))
                cards.add(CareerBoard.Card.of(PREFIX+e.getKey(),2,"归还学院预支款","本人欠款 "+r.get("amount")+" 信用点",
                        actor,market,"待归还",e.getValue(),List.of(new CareerBoard.Choice("REPAY","由本人付款"))));
        }
        return cards;
    }
    boolean handles(CareerBoard.Card card){return card.id().startsWith(PREFIX);}
    String repay(String actor,CampaignFleetAPI fleet,CareerBoard.Card card,String option) {
        if(!"REPAY".equals(option) || !cards(actor,fleet).contains(card))return "欠款或交付地点已变化";
        String id=card.id().substring(PREFIX.length());var r=CoopJson.parseObject(rows.get(id));
        r.put("payment",PREFIX+UUID.randomUUID()+".repay");r.put("phase","PAY");rows.put(id,json(r));return "已登记本人归还预支款";
    }
}
