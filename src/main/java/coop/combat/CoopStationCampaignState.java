package coop.combat;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.*;
import com.fs.starfarer.api.util.Misc;
import org.json.*;
import java.util.*;
/** Host station campaign display. No player assets, station spawning, damage or reward scripts. */
final class CoopStationCampaignState {
    private final Map<String,Long> applied=new LinkedHashMap<>();
    private record Module(float hull,boolean detached,boolean permanent){}
    private record Member(String hull,float cr,List<Module> modules){}
    private record State(String market,String industry,float disrupted,List<Member> members){}
    static String capture(SectorAPI sector,String id){
        if(sector==null||sector.getEconomy()==null)return null;
        var market=sector.getEconomy().getMarket(id);if(market==null)return null;
        var industry=Misc.getStationIndustry(market);if(industry==null)return null;
        var fleet=Misc.getStationBaseFleet(market);if(fleet==null)fleet=Misc.getStationFleet(market);
        try{
            var members=new JSONArray();
            if(fleet!=null&&fleet.getFleetData()!=null)for(var member:fleet.getFleetData().getMembersListCopy()){
                if(members.length()>=8)throw new IllegalArgumentException("station root count");
                var status=member.getStatus();var modules=new JSONArray();int n=status.getNumStatuses();
                if(n<1)n=1;if(n>128)throw new IllegalArgumentException("station module count");
                for(int i=0;i<n;i++)modules.put(new JSONObject().put("h",status.getHullFraction(i)).put("d",status.isDetached(i)).put("p",status.isPermaDetached(i)));
                members.put(new JSONObject().put("hull",member.getHullId()).put("cr",member.getRepairTracker().getCR()).put("modules",modules));
            }
            return new JSONObject().put("market",id).put("industry",industry.getId()).put("disrupted",industry.getDisruptedDays()).put("members",members).toString();
        }catch(JSONException ex){throw new IllegalArgumentException("station encoding",ex);}
    }
    private static float number(JSONObject o,String key,float maximum)throws JSONException{
        double v=o.getDouble(key);if(!Double.isFinite(v)||v<0||v>maximum)throw new IllegalArgumentException("station number");return (float)v;
    }
    private static State decode(String raw){
        if(raw==null||raw.length()>65536)throw new IllegalArgumentException("station size");
        try{
            var p=new JSONObject(raw);String market=p.getString("market"),industry=p.getString("industry");
            if(market.isBlank()||market.length()>256||industry.isBlank()||industry.length()>256)throw new IllegalArgumentException("station identity");
            float disrupted=number(p,"disrupted",100000);var list=p.getJSONArray("members");if(list.length()>8)throw new IllegalArgumentException("station roots");
            var members=new ArrayList<Member>();for(int n=0;n<list.length();n++){
                var m=list.getJSONObject(n);String hull=m.getString("hull");if(hull.isBlank()||hull.length()>256)throw new IllegalArgumentException("station hull");
                var slots=m.getJSONArray("modules");if(slots.length()<1||slots.length()>128)throw new IllegalArgumentException("station modules");
                var modules=new ArrayList<Module>();for(int i=0;i<slots.length();i++){var x=slots.getJSONObject(i);modules.add(new Module(number(x,"h",1),x.getBoolean("d"),x.getBoolean("p")));}
                members.add(new Member(hull,number(m,"cr",1),List.copyOf(modules)));
            }
            return new State(market,industry,disrupted,List.copyOf(members));
        }catch(JSONException ex){throw new IllegalArgumentException("station state",ex);}
    }
    static String marketId(String raw){return decode(raw).market();}
    boolean alreadyApplied(String market,long seq){return seq<=applied.getOrDefault(market,-1L);}
    boolean apply(SectorAPI sector,String raw,long seq){
        var state=decode(raw);if(alreadyApplied(state.market(),seq)||sector==null||sector.getEconomy()==null)return false;
        var market=sector.getEconomy().getMarket(state.market());if(market==null)return false;
        var industry=Misc.getStationIndustry(market);if(industry==null||!state.industry().equals(industry.getId()))return false;
        var fleet=Misc.getStationBaseFleet(market);if(fleet==null)fleet=Misc.getStationFleet(market);
        // Resolve all roots before mutation. Never substitute the player or create a duplicate station.
        var targets=new ArrayList<FleetMemberAPI>();var used=Collections.newSetFromMap(new IdentityHashMap<FleetMemberAPI,Boolean>());
        for(var member:state.members()){
            FleetMemberAPI match=null;
            if(fleet!=null&&fleet!=sector.getPlayerFleet()&&fleet.getFleetData()!=null)for(var m:fleet.getFleetData().getMembersListCopy())if(!used.contains(m)&&member.hull().equals(m.getHullId())){match=m;break;}
            if(match==null||match.getStatus().getNumStatuses()<member.modules().size())return false;used.add(match);targets.add(match);
        }
        for(int n=0;n<targets.size();n++){
            var member=state.members().get(n);var target=targets.get(n);target.getRepairTracker().setCR(member.cr());var status=target.getStatus();
            for(int i=0;i<member.modules().size();i++){var module=member.modules().get(i);status.setHullFraction(i,module.hull());status.setDetached(i,module.detached());status.setPermaDetached(i,module.permanent());}
        }
        if(Math.abs(industry.getDisruptedDays()-state.disrupted())>.001f)industry.setDisrupted(state.disrupted(),false);
        if(fleet!=null&&fleet.getFleetData()!=null)fleet.getFleetData().setSyncNeeded();
        applied.put(state.market(),seq);while(applied.size()>64)applied.remove(applied.keySet().iterator().next());return true;
    }
    void clear(){applied.clear();}
}
