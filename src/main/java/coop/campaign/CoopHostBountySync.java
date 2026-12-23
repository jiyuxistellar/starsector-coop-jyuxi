package coop.campaign;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.intel.PersonBountyIntel;
import com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin;
import com.fs.starfarer.api.ui.*;
import coop.fleet.CoopLocations;
import coop.fleet.CoopMirrorTags;
import coop.seed.CoopWorldIdentityRegistry;
import java.util.*;
import org.json.*;

/** Host-owned bounty descriptions. Guest intel never generates targets or pays rewards. */
public final class CoopHostBountySync {
    private static final int MAX_ROWS=128, MAX_TYPES=32, MAX_SHIPS=1000;
    private static String text(String value) {
        String safe=Objects.toString(value,"");
        if(safe.length()>512)throw new IllegalArgumentException("bounty text cap");
        return safe;
    }
    /** Paths describe local assets only. No URLs, filesystem traversal or remote texture downloads. */
    public static String portraitPath(String value){
        String path=Objects.toString(value,"").replace('\\','/');
        if(path.length()>512||!path.startsWith("graphics/")||path.contains("..")||path.contains(":")||path.indexOf('\n')>=0||path.indexOf('\r')>=0)return "";
        String lower=path.toLowerCase(java.util.Locale.ROOT);return lower.endsWith(".png")||lower.endsWith(".jpg")||lower.endsWith(".jpeg")||lower.endsWith(".webp")?path:"";
    }
    private static final Set<String> unavailablePortraits=new HashSet<>(),availablePortraits=new HashSet<>();
    private static String loadedPortrait(String raw){
        String path=portraitPath(raw);if(path.isEmpty()||unavailablePortraits.contains(path)||Global.getSettings()==null)return "";
        try{if(!availablePortraits.contains(path)){Global.getSettings().loadTexture(path);if(availablePortraits.size()<512)availablePortraits.add(path);}return path;}catch(Exception|LinkageError ex){if(unavailablePortraits.size()<512)unavailablePortraits.add(path);return "";}
    }
    public record Ship(String hullId,String hullName,String size,int count) {
        public Ship {
            hullId=text(hullId);hullName=text(hullName);size=text(size);
            if(hullId.isBlank()||count<1||count>MAX_SHIPS)throw new IllegalArgumentException("bounty composition");
        }
    }
    public record Row(String id,String title,String fleet,String location,String clue,float credits,float days,
                      String systemName,String clueName,String factionName,String flagshipName,String flagshipHull,
                      int totalShips,int combatShips,float fleetPoints,List<Ship> composition,String portrait) {
        public Row {
            portrait=portraitPath(portrait);
            id=text(id);title=text(title);fleet=text(fleet);location=text(location);clue=text(clue);
            systemName=text(systemName);clueName=text(clueName);factionName=text(factionName);
            flagshipName=text(flagshipName);flagshipHull=text(flagshipHull);
            composition=List.copyOf(composition==null?List.of():composition);
            if(id.isBlank()||fleet.isBlank()||!Float.isFinite(credits)||credits<0||credits>1e9
                    ||!Float.isFinite(days)||days<0||days>1e6||totalShips< -1||totalShips>MAX_SHIPS
                    ||combatShips< -1||combatShips>totalShips||!Float.isFinite(fleetPoints)
                    ||fleetPoints<0||fleetPoints>1e6||composition.size()>MAX_TYPES)
                throw new IllegalArgumentException("bounty bounds");
            var ids=new HashSet<String>();int count=0;
            for(var ship:composition){if(!ids.add(ship.hullId()))throw new IllegalArgumentException("duplicate bounty hull");count+=ship.count();}
            if(count>Math.max(0,totalShips))throw new IllegalArgumentException("bounty roster count");
        }
        public Row(String id,String title,String fleet,String location,String clue,float credits,float days,
                   String systemName,String clueName,String factionName,String flagshipName,String flagshipHull,
                   int totalShips,int combatShips,float fleetPoints,List<Ship> composition){
            this(id,title,fleet,location,clue,credits,days,systemName,clueName,factionName,flagshipName,flagshipHull,totalShips,combatShips,fleetPoints,composition,"");
        }
        /** Older snapshots have unknown strength, never an invented zero-ship fleet. */
        public Row(String id,String title,String fleet,String location,String clue,float credits,float days) {
            this(id,title,fleet,location,clue,credits,days,"","","","","",-1,-1,0,List.of());
        }
    }
    static List<PersonBountyIntel> nativeBounties(SectorAPI sector) {
        if(sector==null||sector.getIntelManager()==null)return List.of();
        var result=new ArrayList<PersonBountyIntel>();
        var rows=sector.getIntelManager().getIntel(PersonBountyIntel.class);
        if(rows!=null)for(var intel:rows)if(intel instanceof PersonBountyIntel b
                &&!b.isEnded()&&!b.isEnding()&&!b.isHidden()&&b.getResult()==null)result.add(b);
        return result;
    }
    public static List<CampaignFleetAPI> targets(SectorAPI sector) {
        var result=new ArrayList<CampaignFleetAPI>();
        for(var b:nativeBounties(sector)){var fleet=b.getFleet();
            if(fleet!=null&&!fleet.isDespawning()&&fleet.getContainingLocation()!=null&&result.size()<MAX_ROWS)result.add(fleet);}
        return result;
    }
    public static List<Row> capture(SectorAPI sector) {
        var result=new ArrayList<Row>();
        var world = CoopWorldIdentityRegistry.currentOrNull(sector);
        for(var b:nativeBounties(sector)){
            if (!b.isPlayerVisible()) continue;
            var fleet=b.getFleet();if(fleet==null||fleet.getId()==null||fleet.isDespawning())continue;
            var clue=b.getHideoutLocation();
            var loc=clue!=null&&clue.getContainingLocation()!=null?clue.getContainingLocation():fleet.getContainingLocation();
            var types=new TreeMap<String,Ship>();int total=0,combat=0;float points=0;
            var members=fleet.getFleetData()==null?null:fleet.getFleetData().getMembersListCopy();
            if(members!=null)for(var member:members){
                if(member==null||member.isFighterWing())continue;
                total++;points+=Math.max(0,member.getFleetPointCost());
                if(!member.isCivilian()&&(member.getRepairTracker()==null||!member.getRepairTracker().isMothballed()))combat++;
                var spec=member.getHullSpec();if(spec==null)continue;
                String hull=text(spec.getHullId());if(hull.isBlank())continue;
                var old=types.get(hull);
                if(old!=null)types.put(hull,new Ship(hull,old.hullName(),old.size(),old.count()+1));
                else if(types.size()<MAX_TYPES)types.put(hull,new Ship(hull,spec.getHullName(),
                        spec.getHullSize()==null?"":spec.getHullSize().name(),1));
            }
            var flagship=fleet.getFlagship();
            String system = "";
            String lead = "";
            if (world == null) {
                if (loc != null) system = loc.getId();
                if (clue != null) lead = clue.getId();
            } else {
                try {
                    system = world.locationKey(loc);
                    lead = world.entityKey(clue);
                } catch (IllegalArgumentException unavailable) {
                    // Keep the published description when a clue has no shared navigation address.
                }
            }
            result.add(new Row("bounty:"+fleet.getId(),b.getName(),fleet.getId(),
                    system,lead,Math.max(0,b.getBountyCredits()),
                    Math.max(0,b.getDuration()-b.getElapsedDays()),loc==null?"":loc.getName(),
                    clue==null?"":clue.getName(),fleet.getFaction()==null?"":fleet.getFaction().getDisplayName(),
                    flagship==null?"":flagship.getShipName(),
                    flagship==null||flagship.getHullSpec()==null?"":flagship.getHullSpec().getHullName(),
                    members==null?-1:total,members==null?-1:combat,points,new ArrayList<>(types.values()),
                    b.getPerson()==null?"":b.getPerson().getPortraitSprite()));
            if(result.size()==MAX_ROWS)break;
        }
        return List.copyOf(result);
    }
    public static String encode(List<Row> rows) {
        if(rows.size()>MAX_ROWS)throw new IllegalArgumentException("bounty cap");
        try{
            var array=new JSONArray();
            for(var row:rows){
                var ships=new JSONArray();
                for(var ship:row.composition())ships.put(new JSONObject().put("hull",ship.hullId())
                        .put("name",ship.hullName()).put("size",ship.size()).put("count",ship.count()));
                array.put(new JSONObject().put("id",row.id()).put("title",row.title()).put("fleet",row.fleet())
                        .put("location",row.location()).put("clue",row.clue()).put("credits",row.credits()).put("days",row.days())
                        .put("systemName",row.systemName()).put("clueName",row.clueName()).put("factionName",row.factionName())
                        .put("flagshipName",row.flagshipName()).put("flagshipHull",row.flagshipHull())
                        .put("totalShips",row.totalShips()).put("combatShips",row.combatShips()).put("fleetPoints",row.fleetPoints())
                        .put("composition",ships).put("portrait",row.portrait()));
            }
            String body=array.toString();checkBody(body);return body;
        }catch(JSONException ex){throw new IllegalArgumentException("bounty JSON",ex);}
    }
    private static void checkBody(String body){
        if(body.length()>240000||coop.net.CoopMessages.utf8Length(body)>650000)throw new IllegalArgumentException("bounty payload cap");
    }
    public static List<Row> decode(String body) {
        checkBody(body);
        try{
            var array=new JSONArray(body);if(array.length()>MAX_ROWS)throw new IllegalArgumentException("bounty cap");
            var result=new ArrayList<Row>();var ids=new HashSet<String>();
            for(int i=0;i<array.length();i++){
                var value=array.getJSONObject(i);var ships=new ArrayList<Ship>();var list=value.optJSONArray("composition");
                if(list!=null){
                    if(list.length()>MAX_TYPES)throw new IllegalArgumentException("bounty types cap");
                    for(int n=0;n<list.length();n++){var ship=list.getJSONObject(n);ships.add(new Ship(ship.getString("hull"),
                            ship.getString("name"),ship.getString("size"),ship.getInt("count")));}
                }
                var row=new Row(value.getString("id"),value.getString("title"),value.getString("fleet"),
                        value.getString("location"),value.getString("clue"),(float)value.getDouble("credits"),(float)value.getDouble("days"),
                        value.optString("systemName",""),value.optString("clueName",""),value.optString("factionName",""),
                        value.optString("flagshipName",""),value.optString("flagshipHull",""),
                        value.optInt("totalShips",-1),value.optInt("combatShips",-1),(float)value.optDouble("fleetPoints",0),ships,value.optString("portrait",""));
                if(!ids.add(row.id()))throw new IllegalArgumentException("duplicate bounty");result.add(row);
            }
            return List.copyOf(result);
        }catch(JSONException ex){throw new IllegalArgumentException("bounty JSON",ex);}
    }
    public static void reconcile(SectorAPI sector,List<Row> rows) {
        if(sector==null||sector.getIntelManager()==null)return;
        var manager=sector.getIntelManager();var existing=new HashMap<String,Mirror>();
        for(var intel:new ArrayList<>(manager.getIntel())){
            if(intel instanceof Navigator)manager.removeIntel(intel);
            else if(intel instanceof Mirror m){if(existing.putIfAbsent(m.description().id(),m)!=null)manager.removeIntel(m);}
            else if(intel instanceof PersonBountyIntel b){manager.removeIntel(b);sector.removeScript(b);}
        }
        for(var row:rows){var mirror=existing.remove(row.id());if(mirror==null)manager.addIntel(new Mirror(row),true);else mirror.update(row);}
        for(var mirror:existing.values())manager.removeIntel(mirror);
    }
    /** Host-only index. Never use guest reconcile here: native bounty scripts must stay alive. */
    public static void reconcileHost(SectorAPI sector,List<Row> rows){
        if(sector==null||sector.getIntelManager()==null)return;
        var manager=sector.getIntelManager();Navigator first=null;
        for(var intel:new ArrayList<>(manager.getIntel()))if(intel instanceof Navigator nav){
            if(first==null)first=nav;else manager.removeIntel(nav);
        }
        if(rows.isEmpty()){if(first!=null)manager.removeIntel(first);return;}
        if(first==null)manager.addIntel(new Navigator(rows),true);else first.update(rows);
    }
    public static final class Navigator extends BaseIntelPlugin {
        public static final String PREFIX="coop.bounty.host.navigate:";
        private String snapshot;
        private transient List<Row> cached;
        public Navigator(List<Row> rows){update(rows);}
        public void update(List<Row> rows){snapshot=encode(rows);cached=List.copyOf(rows);}
        private List<Row> rows(){if(cached==null)cached=decode(snapshot);return cached;}
        @Override public String getName(){return "联合悬赏导航";}
        @Override public Set<String> getIntelTags(SectorMapAPI map){var tags=new HashSet<String>(super.getIntelTags(map));tags.add(com.fs.starfarer.api.impl.campaign.ids.Tags.INTEL_BOUNTY);return tags;}
        @Override public void createIntelInfo(TooltipMakerAPI info,com.fs.starfarer.api.campaign.comm.IntelInfoPlugin.ListInfoMode mode){info.addPara(getName(),0);}
        @Override public void createSmallDescription(TooltipMakerAPI info,float width,float height){
            info.addPara("选择悬赏设置自己的航线，完整说明与结算仍在原生悬赏情报中。",10);
            for(var row:rows()){
                info.addPara(row.title()+" · "+(long)row.credits()+" 信用点",10);
                info.addPara("所在星系："+row.systemName()+"；藏匿线索："+row.clueName(),5);
                var b=info.addButton("一键导航",PREFIX+row.id(),Math.max(1,Math.min(width,320)),24,8);
                if(b!=null)b.setEnabled(new Mirror(row).getMapLocation(null)!=null);
            }
        }
        @Override public boolean doesButtonHaveConfirmDialog(Object id){return id instanceof String str&&str.startsWith(PREFIX)?false:super.doesButtonHaveConfirmDialog(id);}
        @Override public void buttonPressConfirmed(Object id,IntelUIAPI ui){
            if(!(id instanceof String str)||!str.startsWith(PREFIX))return;
            for(var row:rows())if(str.equals(PREFIX+row.id())){new Mirror(row).buttonPressConfirmed(Mirror.NAVIGATE,ui);return;}
        }
    }
    public static void clear(SectorAPI sector){
        if(sector!=null&&sector.getIntelManager()!=null)for(var intel:new ArrayList<>(sector.getIntelManager().getIntel()))
            if(intel instanceof Mirror||intel instanceof Navigator)sector.getIntelManager().removeIntel(intel);
    }
    private static String sizeName(String size){
        return switch(size){case "FRIGATE"->"护卫舰";case "DESTROYER"->"驱逐舰";case "CRUISER"->"巡洋舰";
            case "CAPITAL_SHIP"->"主力舰";case "FIGHTER"->"战斗机";default->"舰船";};
    }
    public static final class Mirror extends BaseIntelPlugin {
        // Keep the 0.1.79 field names readable. Only strings/primitives reach the old XStream;
        // Java records must never be persisted by its unsafe reflection converter.
        private String id,title,fleet,location,clue,details;
        private float credits,days;
        private transient Row cached;
        public Mirror(Row row){update(row);}
        public void update(Row row){
            Objects.requireNonNull(row);cached=row;id=row.id();title=row.title();fleet=row.fleet();
            location=row.location();clue=row.clue();credits=row.credits();days=row.days();
            details=encode(List.of(row));
        }
        private Row description(){
            if(cached==null)cached=details==null||details.isBlank()?new Row(id,title,fleet,location,clue,credits,days):decode(details).get(0);
            return cached;
        }
        public static final String NAVIGATE="coop.bounty.navigate";
        @Override public void buttonPressConfirmed(Object id,IntelUIAPI ui){
            if(!NAVIGATE.equals(id))return;var sector=Global.getSector();if(sector==null)return;
            var target=getMapLocation(null);
            if(target!=null)sector.layInCourseFor(target);
            else if(sector.getCampaignUI()!=null)sector.getCampaignUI().addMessage("悬赏位置尚未同步，请稍后重试；不会创建虚假的目标舰队。");
        }
        @Override public boolean doesButtonHaveConfirmDialog(Object id){return NAVIGATE.equals(id)?false:super.doesButtonHaveConfirmDialog(id);}
        @Override public Set<String> getIntelTags(SectorMapAPI map){
            var tags=new HashSet<String>(super.getIntelTags(map));tags.add(com.fs.starfarer.api.impl.campaign.ids.Tags.INTEL_BOUNTY);return tags;
        }
        @Override public String getName(){return description().title()+"（共享悬赏）";}
        @Override public String getIcon(){String path=loadedPortrait(description().portrait());return path.isEmpty()?super.getIcon():path;}
        @Override public void createSmallDescription(TooltipMakerAPI info,float width,float height){
            Row row=description();
            String portrait=loadedPortrait(row.portrait());if(!portrait.isEmpty())info.addImage(portrait,Math.min(width,128),128,10);
            info.addPara("主机发布的联合悬赏。原目标被击败后，确认参战的玩家各获得一份赏金。",10);
            info.addPara("赏金："+(long)row.credits()+"；剩余："+(int)Math.ceil(row.days())+" 天",10);
            String name=row.systemName();
            if(name.isBlank()){var loc=CoopLocations.byId(Global.getSector(),row.location());name=loc==null?"位置情报待同步":Objects.toString(loc.getName(),"位置情报待同步");}
            info.addPara("所在星系："+name,10);
            info.addPara("藏匿线索："+(row.clueName().isBlank()?"具体地点情报待同步":row.clueName()),5);
            if(!row.factionName().isBlank())info.addPara("敌对势力："+row.factionName(),5);
            info.addPara(row.totalShips()<0?"舰队规模：情报待同步":
                    "舰队规模："+row.totalShips()+" 艘，其中战斗舰船 "+row.combatShips()+" 艘；舰队点数 "+(int)row.fleetPoints(),10);
            if(!row.flagshipName().isBlank()||!row.flagshipHull().isBlank())info.addPara("旗舰："+row.flagshipName()+" / "+row.flagshipHull(),5);
            for(var ship:row.composition())info.addPara(ship.hullName()+"（"+sizeName(ship.size())+"）× "+ship.count(),4);
            if(row.totalShips()>row.composition().stream().mapToInt(Ship::count).sum())info.addPara("其余舰型未列出；总规模以上方数字为准。",5);
            info.addPara("导航优先前往公开线索位置；目标实际位置以侦察为准。",10);
            var navigate=info.addButton("设为导航目标",NAVIGATE,Math.min(width,320),24,10);
            if(navigate!=null)navigate.setEnabled(getMapLocation(null)!=null);
        }
        @Override public void createIntelInfo(TooltipMakerAPI info,com.fs.starfarer.api.campaign.comm.IntelInfoPlugin.ListInfoMode mode){info.addPara(getName(),0);}
        @Override public SectorEntityToken getMapLocation(SectorMapAPI map){
            Row row=description();
            var sector=Global.getSector();if(sector==null)return null;
            var location=CoopLocations.byId(sector,row.location());
            var clue=row.clue().isEmpty()?null:CoopWorldIdentityRegistry.resolveEntity(sector,row.clue());
            if(clue!=null&&clue.getContainingLocation()!=null&&(location==null
                    ? row.location().equals(clue.getContainingLocation().getId()) : location==clue.getContainingLocation()))return clue;
            if(location!=null&&!row.clue().isEmpty()&&!coop.seed.CoopWorldIdentity.reserved(row.clue())){
                clue=location.getEntityById(row.clue());if(clue!=null)return clue;
            }
            if(location!=null&&location.getFleets()!=null)for(var fleet:location.getFleets())
                if(fleet.getMemoryWithoutUpdate()!=null&&row.fleet().equals(fleet.getMemoryWithoutUpdate().getString(CoopMirrorTags.NPC_MIRROR_TAG)))return fleet;
            return location instanceof StarSystemAPI system?system.getCenter():null;
        }
    }
}
