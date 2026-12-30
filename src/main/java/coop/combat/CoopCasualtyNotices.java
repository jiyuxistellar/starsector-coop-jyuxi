package coop.combat;

import com.fs.starfarer.api.combat.CombatEngineAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.combat.CombatFleetManagerAPI;
import java.util.regex.Pattern;
import java.util.*;

/** Presentation only. Read native original member ids, never infer a death from a missing sprite. */
final class CoopCasualtyNotices {
    record Status(int side,String id,String name,CoopBattleStatus.ShipState state) {
        String key(){return side+"/"+id;}
        String display(){return (side==1?"敌方 ":"")+name+" ["+id+"] "+(state==CoopBattleStatus.ShipState.DISABLED?"失能":"被毁");}
    }
    private static final String UUID_TEXT="[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}";
    private static final Pattern TEMP_ID=Pattern.compile(UUID_TEXT,Pattern.CASE_INSENSITIVE);
    private static final Pattern TEMP_LINE=Pattern.compile(
            "((?:敌方 )?(?:空间站模块|战场单位) \\[)(" + UUID_TEXT + ")(\\] (?:失能|被毁))",Pattern.CASE_INSENSITIVE);

    // Abbreviate only after receipt and deduplication. Logs and wire carry the full original id.
    static String forHud(String line) {
        var m=TEMP_LINE.matcher(line);
        return m.matches()?m.group(1)+m.group(2).substring(0,8)+m.group(3):line;
    }

    private static String label(CombatFleetManagerAPI manager,FleetMemberAPI member,String name,String id) {
        if (!"temp".equals(name) || !TEMP_ID.matcher(id).matches()) return name;
        try {
            if (member.getFleetData()!=null) return name;
            var records=manager.getAllEverDeployedCopy();
            if (records!=null) for(var row:records) {
                if(row==null || row.getMember()!=member) continue;
                var ship=row.getShip();
                if(ship!=null && ship.getFleetMember()==member && ship.isStationModule()) return "空间站模块";
            }
            return "战场单位";
        } catch (RuntimeException | LinkageError unavailable) {
            coop.util.CoopLog.warn(CoopCasualtyNotices.class,"Cannot classify temporary combat unit "+id,unavailable);
            return name;
        }
    }

    /** Keep compact labels for ordinary UUIDs, disambiguate collisions only within a round. */
    static final class HudLabels {
        private String round="";
        private final Map<String,String> firstId=new HashMap<>();
        String render(String battle,String line) {
            if(!round.equals(battle)){round=battle;firstId.clear();}
            var m=TEMP_LINE.matcher(line);
            if (!m.matches()) return line;
            String id=m.group(2);
            String shortId=id.substring(0,8);
            if(firstId.size()>=4096&&!firstId.containsKey(shortId))return line;
            String first=firstId.putIfAbsent(shortId,id);
            return first==null||first.equals(id)?forHud(line):line;
        }
    }

    /** Host status carries a rolling tail. Display each native member once per round. */
    static final class Feed {
        final HudLabels labels=new HudLabels();
        private final Set<String> seen=new HashSet<>();
        private String battle="";
        List<String> receive(CoopBattleStatus status) {
            if(!battle.equals(status.battleId())){battle=status.battleId();seen.clear();}
            var lines=new ArrayList<String>();
            for(var line:status.killFeed()) {
                if(line==null || line.length()>300 || line.chars().anyMatch(Character::isISOControl)
                        || !line.endsWith("] 失能") && !line.endsWith("] 被毁"))continue;
                int start=line.lastIndexOf(" [");
                if(start<1 || start+2>=line.length()-4)continue;
                String key=(line.startsWith("敌方 ")?"1/":"0/")+line.substring(start+2,line.length()-4);
                if(seen.size()<4096 && seen.add(key))lines.add(line);
            }
            return lines;
        }
    }
    static Map<String,Status> sample(CombatEngineAPI engine){
        var result=new LinkedHashMap<String,Status>();
        var ambiguous=new HashSet<String>();
        var originals=new HashMap<String,FleetMemberAPI>();
        for(int side=0;side<=1;side++){
            var manager=engine.getFleetManager(side);
            if(manager==null)continue;
            include(result,ambiguous,originals,side,manager,manager.getDisabledCopy(),CoopBattleStatus.ShipState.DISABLED);
            include(result,ambiguous,originals,side,manager,manager.getDestroyedCopy(),CoopBattleStatus.ShipState.DESTROYED);
        }
        ambiguous.forEach(result::remove);
        return result;
    }
    private static void include(Map<String,Status> rows,Set<String> ambiguous,
                                Map<String,FleetMemberAPI> originals,int side,CombatFleetManagerAPI manager,
                                List<FleetMemberAPI> members,CoopBattleStatus.ShipState state){
        if(members==null)return;
        for(var member:members){
            if(member==null || member.isFighterWing())continue;
            var id=member.getId();
            if(id==null || id.isBlank() || id.length()>128)continue;
            String name=Objects.toString(member.getShipName(),"").strip();
            if(name.isBlank()||name.length()>128)name="舰船";
            name=label(manager,member,name,id);
            var status=new Status(side,id,name,state);
            var old=rows.putIfAbsent(status.key(),status);
            var first=originals.putIfAbsent(status.key(),member);
            if(old==null)continue;
            if(first!=member || !old.name().equals(name)){
                ambiguous.add(status.key());
                continue;
            }
            // RC8 shipDestroyed registers the very same deployed member in both
            // native lists. Only the original object can narrow this classification.
            if(state==CoopBattleStatus.ShipState.DESTROYED)rows.put(status.key(),status);
        }
    }
}
