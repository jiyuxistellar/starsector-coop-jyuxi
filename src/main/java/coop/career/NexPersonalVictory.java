package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.colony.CoopColonyProvenance;
import coop.net.CoopJson;
import exerelin.campaign.AllianceManager;
import exerelin.campaign.PlayerFactionStore;
import exerelin.campaign.SectorManager.VictoryType;
import exerelin.campaign.intel.VictoryIntel;
import exerelin.campaign.intel.VictoryScoreboardIntel;
import exerelin.campaign.ui.VictoryScreenScript.CustomVictoryParams;
import exerelin.utilities.NexConfig;
import exerelin.utilities.NexUtilsMarket;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

import static coop.compat.CoopNexCommandLedger.json;

/** Uses stock conquest and diplomatic scores then interprets the recorded winner for each player. */
final class NexPersonalVictory {
    private static final VarHandle WINNER = field("factionId",String.class), TYPE = field("type",VictoryType.class);
    private static final VarHandle CUSTOM = field("customparams",CustomVictoryParams.class);
    private final SectorAPI sector;
    private final String host;
    private final Supplier<Set<String>> room;
    private final Map<String,String> alignments, history;
    private final Map<String,Score> faction = new HashMap<>(), colonies = new HashMap<>();
    private Score threshold = new Score(0,0,0);
    private long nextSweep;

    private record Score(int population,int industry,int friends) {
        Score addColony(int size,boolean hasIndustry) {return new Score(population+size,industry+(hasIndustry?1:0),friends);}
    }
    private record Result(String event,String winner,String type,String alignment,String outcome,String title) {
        String wire() {return json(List.of(event,winner,type,alignment,outcome,title));}
        static Result read(String raw) {
            if(raw==null)return null;
            var row=(List<?>)CoopJson.parse(raw);
            return new Result((String)row.get(0),(String)row.get(1),(String)row.get(2),(String)row.get(3),(String)row.get(4),
                    row.size()>5?(String)row.get(5):"");
        }
    }

    NexPersonalVictory(SectorAPI sector,String host,Supplier<Set<String>> room) {
        this.sector=sector;
        this.host=host;
        this.room=room;
        alignments=CareerBoard.table(sector.getPersistentData(),"nexVictoryAlignments");
        history=CareerBoard.table(sector.getPersistentData(),"nexPersonalVictories");
    }

    private static VarHandle field(String key,Class<?> type) {
        try {return MethodHandles.privateLookupIn(VictoryIntel.class,MethodHandles.lookup()).findVarHandle(VictoryIntel.class,key,type);}
        catch(ReflectiveOperationException | RuntimeException unavailable){return null;}
    }

    void advance(long now) {
        if(now<nextSweep || sector!=Global.getSector() || sector.getIntelManager()==null || sector.getEconomy()==null
                || sector.isInNewGameAdvance() || Global.getSettings()==null)return;
        nextSweep=now+3500;
        var currentAlignments=new HashMap<String,String>();
        room.get().forEach(actor->{
            String id=host.equals(actor)?PlayerFactionStore.getPlayerFactionId():PersonalCommissions.forPlayer(sector,actor);
            if(id==null || id.isBlank())id=Factions.PLAYER;
            if(sector.getFaction(id)!=null)currentAlignments.put(actor,id);
        });
        currentAlignments.forEach(alignments::putIfAbsent);
        readVictory();
        alignments.putAll(currentAlignments);
        var contestants=VictoryScoreboardIntel.getWinnableFactions();
        var size=new ArrayList<VictoryScoreboardIntel.ScoreEntry>();
        var industry=new ArrayList<VictoryScoreboardIntel.ScoreEntry>();
        var diplomacy=new ArrayList<VictoryScoreboardIntel.ScoreEntry>();
        int[] totals=VictoryScoreboardIntel.generateRankings(contestants,size,industry,diplomacy);
        threshold=new Score(VictoryScoreboardIntel.getNeededSizeForVictory(totals[0],size),
                (int)Math.ceil(totals[1]*Global.getSettings().getFloat("nex_heavyIndustryFractionForVictory")),Math.max(0,contestants.size()-1));
        faction.clear();colonies.clear();
        for(var id:contestants)faction.put(id,new Score(score(size,id),score(industry,id),score(diplomacy,id)));
        for(var market:sector.getEconomy().getMarketsCopy()) {
            if(market.isHidden() || !market.isPlayerOwned() || market.isPlanetConditionMarketOnly())continue;
            var actor=CoopColonyProvenance.owner(market);
            if(actor==null || !alignments.containsKey(actor))continue;
            colonies.put(actor,colonies.getOrDefault(actor,new Score(0,0,0)).addColony(market.getSize(),NexUtilsMarket.hasHeavyIndustry(market)));
        }
    }

    private static int score(List<VictoryScoreboardIntel.ScoreEntry> rows,String id) {
        return rows.stream().filter(row->id.equals(row.factionId)).mapToInt(row->row.score).findFirst().orElse(0);
    }

    void readVictory() {
        if(WINNER==null || TYPE==null || CUSTOM==null)return;
        var records=sector.getIntelManager().getIntel(VictoryIntel.class).stream()
                .filter(row->row instanceof VictoryIntel && !row.isEnded() && !row.isEnding()).map(VictoryIntel.class::cast)
                .filter(row->TYPE.get(row) instanceof VictoryType kind
                        && (kind!=VictoryType.CUSTOM || CUSTOM.get(row) instanceof CustomVictoryParams))
                .filter(row->WINNER.get(row) instanceof String winner && sector.getFaction(winner)!=null)
                .filter(row->row.getPlayerVisibleTimestamp()!=null)
                .sorted(java.util.Comparator.comparingLong(VictoryIntel::getPlayerVisibleTimestamp).reversed()).toList();
        if(records.isEmpty())return;
        var latest=records.get(0);
        var shared=records.stream().filter(row->TYPE.get(row)!=VictoryType.RETIRED).findFirst().orElse(null);
        alignments.forEach((actor,side)->recordResult(actor,side,host.equals(actor)?latest:shared));
    }

    private void recordResult(String actor,String side,VictoryIntel completed) {
        if(completed==null)return;
        var winner=(String)WINNER.get(completed);
        var type=(VictoryType)TYPE.get(completed);
        String cause=type.isConquest()?"conquest":type.isDiplomatic()?"diplomacy":type.name();
        String event=CareerBoard.hash(json(List.of(winner,cause,completed.getPlayerVisibleTimestamp())));
        var saved=Result.read(history.get(actor));
        if(saved!=null && event.equals(saved.event()))return;
        var custom=type==VictoryType.CUSTOM?(CustomVictoryParams)CUSTOM.get(completed):null;
        String title=custom==null || custom.name==null?"":custom.name.substring(0,Math.min(custom.name.length(),160));
        String outcome;
        if(type==VictoryType.RETIRED) outcome="本人已退休";
        else if(custom!=null && Factions.PLAYER.equals(winner)) outcome=custom.isDefeat?"剧情失败":"剧情胜利";
        else if(custom!=null && custom.isDefeat) outcome=side.equals(winner)?"剧情失败":"剧情结局已记录";
        else outcome=classify(winner,side,NexConfig.allyVictories,AllianceManager::areFactionsAllied);
        if(!outcome.isBlank())history.put(actor,new Result(event,winner,cause,side,outcome,title).wire());
    }

    static String classify(String winner,String alignment,boolean allyWins,BiPredicate<String,String> allied) {
        if(winner==null || winner.isBlank() || alignment==null || alignment.isBlank())return "";
        if(winner.equals(alignment))return "己方获胜";
        return allyWins && allied.test(winner,alignment)?"盟友获胜":"对手获胜";
    }

    List<CareerBoard.Card> cards(String actor) {
        var id=alignments.get(actor);
        if(id==null || sector.getFaction(id)==null || !faction.containsKey(id) && history.get(actor)==null)return List.of();
        var nativeScore=faction.getOrDefault(id,new Score(0,0,0));
        var personal=colonies.getOrDefault(actor,new Score(0,0,0));
        var result=Result.read(history.get(actor));
        String detail=sector.getFaction(id).getDisplayName()+" 的势力计分。人口 "+nativeScore.population()+" / "+threshold.population()
                +"，重工 "+nativeScore.industry()+" / "+threshold.industry()+"，友好势力 "+nativeScore.friends()+" / "+threshold.friends()
                +"。已确认归属的本人殖民地提供 "+personal.population()+" 人口计分和 "+personal.industry()+" 处重工。";
        if(result!=null) {
            var victor=sector.getFaction(result.winner());
            if ("CUSTOM".equals(result.type())) detail+=result.title().isBlank()?" 已记录原生剧情结局。":" 原生剧情结局为 "+result.title()+"。";
            else if ("RETIRED".equals(result.type())) detail+=" 房主已在原生情报中退休。";
            else if(victor!=null)detail+=" 原生"+(result.type().equals("conquest")?"征服":"外交")+"胜出势力为 "+victor.getDisplayName()+"。";
        }
        return List.of(CareerBoard.Card.of("nex-victory-"+CareerBoard.hash(actor),8,"争霸胜利计分",detail,actor,id,
                result==null?"本局尚无已记录的胜利":result.outcome(),result==null?id:result.event(),List.of()));
    }
}
