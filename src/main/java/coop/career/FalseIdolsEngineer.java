package coop.career;

import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import coop.net.CoopJson;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols.Stage;
import static coop.compat.CoopNexCommandLedger.json;

/** Settles native lab fees and objections at Tanaica's original post. */
final class FalseIdolsEngineer {
    static final String PREFIX="VISIT.bffi.ENGINEER.";
    static final String PAY=PREFIX+"PAY";
    static final String OBJECT=PREFIX+"OBJECT";
    private static final int PRICE=10_000;
    private static final String QUOTE="falseIdolsEngineerObjection";
    private static final Set<String> STOCK=Set.of("bffi_talkToEngineer1","bffi_talkToEngineer13b","bffi_talkToEngineer13corruption",
            "bffi_talkToEngineer13corruption2","bffi_postEngJethroTalk4");
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final Map<String,String> records;
    private final Set<String> mayObject=new HashSet<>();

    FalseIdolsEngineer(SectorAPI sector,CareerTransfers transfers) {
        this.sector=sector;
        this.transfers=transfers;
        records=CareerBoard.table(sector.getPersistentData(),"falseIdolsEngineer");
    }

    private record Decision(String operation,String actor,String option,String phase) {
        static Decision read(String raw) {
            var row=(List<?>)CoopJson.parse(raw);
            return new Decision((String)row.get(0),(String)row.get(1),(String)row.get(2),(String)row.get(3));
        }
        String wire() { return json(List.of(operation,actor,option,phase)); }
        Decision at(String phase) { return new Decision(operation,actor,option,phase); }
        CareerTransfers.Effect fee(boolean refund) {
            String id=operation+".asher.fee"+(refund?".refund":"");
            return new CareerTransfers.Effect(id,actor,"CREDITS","","",refund?PRICE:-PRICE);
        }
    }

    static boolean stock(String option) { return option!=null && STOCK.contains(option); }

    static void write(SectorAPI sector,Map<String,Object> message) {
        var stats=sector.getPlayerMemoryWithoutUpdate();
        if (stats!=null) message.put(QUOTE,stats.getInt("$ethosCynical")<=1 && stats.getInt("$ethosMercenary")<=1 ? 1 : 0);
    }

    void observe(String actor,Map<String,Object> message) {
        if (message.get(QUOTE) instanceof Number flag && flag.longValue()==1) mayObject.add(actor);
        else mayObject.remove(actor);
    }

    boolean pending(String id) { return id!=null && records.containsKey(id); }

    private PersonAPI contact() {
        var economy=sector.getEconomy();
        var asher=economy==null?null:economy.getMarket("asher");
        var people=sector.getImportantPeople();
        var person=people==null?null:people.getPerson(People.NANOFORGE_ENGINEER);
        if (asher==null || !asher.isInEconomy() || asher.isHidden() || person==null || person.getMarket()!=asher
                || asher.getCommDirectory()==null || asher.getCommDirectory().getEntryForPerson(person.getId())==null) return null;
        return person;
    }

    private PersonAPI original(BornanewFilesFalseIdols mission) {
        var person=contact();
        return person!=null && mission.getData(Stage.TALK_TO_ENGINEER).important.stream().anyMatch(mark->mark.market==person.getMarket()
                && "$bffi_talkToEngineer".equals(mark.flag) && mark.memory!=null && mark.memory.getBoolean(mark.flag)) ? person : null;
    }

    private boolean live(BornanewFilesFalseIdols mission) {
        return sector.getMemoryWithoutUpdate().get(FalseIdolsChoices.REF)==mission && mission.getCurrentStage()==Stage.TALK_TO_ENGINEER
                && mission.getResult()==null && !mission.isEnding() && !mission.isEnded();
    }

    List<CareerBoard.Choice> choices(BornanewFilesFalseIdols mission,String actor) {
        String id=NativeCareerMissions.savedIdentity(sector,mission);
        if (id==null || pending(id) || !live(mission) || original(mission)==null) return List.of();
        var pay=new CareerBoard.Choice(PAY,"本人支付 10,000 信用点的原化验费");
        return mayObject.contains(actor)?List.of(pay,new CareerBoard.Choice(OBJECT,"质疑收费，请博恩纽表明教会职责")):List.of(pay);
    }

    boolean choose(BornanewFilesFalseIdols mission,String actor,String option) {
        if (choices(mission,actor).stream().noneMatch(item->item.id().equals(option))) return false;
        String id=NativeCareerMissions.savedIdentity(sector,mission);
        var decision=new Decision(UUID.randomUUID().toString(),actor,option,"PENDING");
        if (PAY.equals(option) && !transfers.canQueue(decision.fee(false))) return false;
        records.put(id,decision.wire());
        if (PAY.equals(option)) transfers.queue(decision.fee(false));
        else advance(id,mission,actor,decision);
        return true;
    }

    void advance(Map<String,IntelInfoPlugin> missions,Map<String,String> owners) {
        for (var row:List.copyOf(records.entrySet())) {
            var intel=missions.get(row.getKey());
            var mission=intel instanceof BornanewFilesFalseIdols idols?idols:null;
            advance(row.getKey(),mission,owners.get(row.getKey()),Decision.read(row.getValue()));
        }
    }

    boolean reviewable(String id, String actor) {
        String raw = records.get(id);
        if (raw == null) return false;
        var row = Decision.read(raw);
        return row.actor().equals(actor) && List.of("REFUND", "REVIEW", "CHOSEN_REVIEW").contains(row.phase());
    }

    void recheck(String id, BornanewFilesFalseIdols mission, String owner) {
        var row = Decision.read(records.get(id));
        if ("CHOSEN_REVIEW".equals(row.phase())) {
            row = row.at("CHOSEN");
        } else if ("REFUND".equals(row.phase()) || PAY.equals(row.option()) && transfers.isQueued(row.fee(true).id())) {
            transfers.recheck(row.fee(true));
            row = row.at("REFUND");
        } else if (PAY.equals(row.option()) && (transfers.recheck(row.fee(false))
                || "APPLIED".equals(transfers.status(row.fee(false).id())))) {
            row = row.at("PENDING");
        } else if (OBJECT.equals(row.option()) && row.actor().equals(owner) && live(mission) && original(mission) != null) {
            row = row.at("PENDING");
        }
        records.put(id, row.wire());
        advance(id, mission, owner, row);
    }

    private void advance(String id,BornanewFilesFalseIdols mission,String owner,Decision row) {
        if (List.of("REVIEW", "CHOSEN_REVIEW").contains(row.phase())) return;
        boolean current=mission!=null && row.actor().equals(owner) && live(mission);
        var engineer=current?original(mission):null;
        boolean settling="CHOSEN".equals(row.phase());
        if (PAY.equals(row.option()) && !settling) {
            if (engineer!=null && !"REFUND".equals(row.phase())) transfers.queue(row.fee(false));
            String fee=transfers.status(row.fee(false).id());
            if (!transfers.isQueued(row.fee(false).id()) || "REFUSED".equals(fee)) { records.remove(id); return; }
            if ("REVIEW".equals(fee)) { records.put(id,row.at("REVIEW").wire()); return; }
            if (!"APPLIED".equals(fee)) return;
            if (engineer==null || "REFUND".equals(row.phase())) {
                records.put(id,row.at("REFUND").wire());
                transfers.queue(row.fee(true));
                if ("APPLIED".equals(transfers.status(row.fee(true).id()))) records.remove(id);
                return;
            }
        }
        if (engineer!=null) {
            records.put(id,row.at("CHOSEN").wire());
            if (FalseIdolsVisits.act(sector,mission,row.actor(),Stage.TALK_TO_ENGINEER.name())) {
                sector.getMemoryWithoutUpdate().set("$bffi_talkToUlmusPond",true);
                mission.checkStageChangesAndTriggers(null,null);
            }
        }
        if ((engineer!=null || settling) && mission!=null && row.actor().equals(owner) && mission.getCurrentStage()==Stage.TALK_TO_ULMUS_POND
                && sector.getMemoryWithoutUpdate().getBoolean("$bffi_talkToUlmusPond")) {
            if (OBJECT.equals(row.option())) {
                var original=engineer==null?contact():engineer;
                if (original!=null && original.getFaction()!=null) PersonalStoryStanding.queue(transfers,row.operation(),row.actor(),original,
                        original.getFaction().getId(),-.01f,RepLevel.SUSPICIOUS,0);
                FalseIdolsChoices.ethos(transfers,row.operation(),row.actor(),"$ethosOrder",0);
            }
            records.remove(id);
        } else if (engineer==null || !live(mission)) {
            records.put(id,row.at(settling ? "CHOSEN_REVIEW" : "REVIEW").wire());
        }
    }
}
