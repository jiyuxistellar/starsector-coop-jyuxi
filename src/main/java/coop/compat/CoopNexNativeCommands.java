package coop.compat;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.fleets.RouteManager;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;

import java.util.*;
import java.util.function.Supplier;
import static coop.compat.CoopNexCommandLedger.*;

/** Fixed audited public native actions. All assets and fees belong to the host, explicitly. */
public class CoopNexNativeCommands {
    public static final String ASSETS_KEY="coop.nex.nativeAssets.v1";
    private final Supplier<SectorAPI> sectors;
    private final CoopNexMembershipActions membership;
    private final CoopNexGroundOwnerActions groundOwners;
    private final Map<String,Object> assets;
    private final Set<Object> seen=Collections.newSetFromMap(new IdentityHashMap<>());
    private Supplier<Set<String>> protectedAssets=Set::of;
    @SuppressWarnings("unchecked")
    public CoopNexNativeCommands(Supplier<SectorAPI> sectors,Map<String,Object> data) {
        this.sectors=sectors;
        membership = new CoopNexMembershipActions(sectors);
        groundOwners = new CoopNexGroundOwnerActions(sectors);
        Object old=data.get(ASSETS_KEY);
        if(old==null){old=new LinkedHashMap<String,Object>();data.put(ASSETS_KEY,old);}
        if(!(old instanceof Map))throw new IllegalStateException("invalid native asset store");assets=(Map<String,Object>)old;
    }
    public void setProtectedAssets(Supplier<Set<String>> source){protectedAssets=source;}
    private static Class<?> type(String name)throws Exception{return Class.forName(name,false,CoopNexerelinCompat.scriptClassLoader());}
    private static Class<?> boxed(Class<?> t){return t==boolean.class?Boolean.class:t==int.class?Integer.class:t==float.class?Float.class:t==long.class?Long.class:t;}
    protected static Object invoke(Object receiver,String name,Object... args)throws Exception {
        return CoopNexPublicAccess.invoke(receiver,name,args);
    }
    private String bind(Object value){
        Objects.requireNonNull(value);seen.add(value);for(var e:assets.entrySet())if(e.getValue()==value)return e.getKey();
        if(assets.size()>=2048)throw new IllegalStateException("native asset cap");String id=UUID.randomUUID().toString();assets.put(id,value);return id;
    }
    private static List<?> list(Object value){if(!(value instanceof Collection<?> c)||c.size()>4096)throw new IllegalArgumentException("native collection cap");return new ArrayList<>(c);}
    private static boolean yes(Object o,String name)throws Exception{return Boolean.TRUE.equals(invoke(o,name));}
    private static String clean(Object o){String s=String.valueOf(o).replace('\n',' ').replace('\r',' ').replace('\0',' ');return s.substring(0,Math.min(240,s.length()));}
    private static String hash(String s)throws Exception{return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(s.getBytes(java.nio.charset.StandardCharsets.UTF_8)));}
    private void add(List<Offer> result,String action,Object asset,String argument,String revision,String label,String effects)throws Exception {
        if(result.size()>=128)return;String key=bind(asset),rev=hash(revision);result.add(new Offer(hash(action+'\n'+key+'\n'+argument+'\n'+rev),action,key,argument,rev,clean(label),clean(effects)));
    }
    private static String offensiveRevision(SectorAPI sector, RaidIntel raid) throws Exception {
        String source = raid.getRouteSourceId();
        if (source == null || source.isBlank()) return null;
        MarketAPI origin = (MarketAPI) invoke(raid, "getMarketFrom");
        MarketAPI target = (MarketAPI) invoke(raid, "getTarget");
        FactionAPI targetFaction = (FactionAPI) invoke(raid, "getTargetFaction");
        Object status = invoke(raid, "getStrategicActionStatus");
        String originId = origin == null ? "" : origin.getId();
        String targetId = target == null ? "" : target.getId();
        String factionId = targetFaction == null ? "" : targetFaction.getId();
        String marketFactionId = target == null ? "" : target.getFactionId();
        if (!(status instanceof Enum<?> phase)
                || origin != null && (originId == null || originId.isBlank())
                || target != null && (targetId == null || targetId.isBlank()
                        || marketFactionId == null || marketFactionId.isBlank())
                || targetFaction != null && (factionId == null || factionId.isBlank())) return null;
        List<String> routes = offensiveRouteRevisions(sector, source);
        if (routes == null) return null;
        return json(List.of(raid.getCurrentStage(), phase.name(), source, originId, targetId,
                factionId, marketFactionId, routes));
    }

    private static List<String> offensiveRouteRevisions(SectorAPI sector, String source) {
        var memory = sector.getMemoryWithoutUpdate();
        if (memory == null || !(memory.get(RouteManager.KEY) instanceof RouteManager manager)
                || manager.getNumRoutesFor(source) == 0) return List.of();
        List<String> routes = new ArrayList<>();
        for (var route : manager.getRoutesForSource(source)) {
            if (route == null) return null;
            var current = route.getCurrent();
            var from = routeEndpoint(current == null ? null : current.getFrom());
            var destination = routeEndpoint(current == null ? null : current.getDestination());
            if (from == null || destination == null) return null;
            routes.add(json(List.of(Objects.toString(route.getSeed(), ""), route.getTimestamp(),
                    route.getCurrentIndex(), Objects.toString(route.getCurrentSegmentId(), ""), from, destination)));
        }
        routes.sort(Comparator.naturalOrder());
        return routes;
    }

    /** An unnamed native waypoint is stable when its location and coordinates are known. */
    private static List<String> routeEndpoint(SectorEntityToken endpoint) {
        if (endpoint == null) return List.of();
        String id = endpoint.getId();
        if (id != null && !id.isBlank()) return List.of(id);
        var location = endpoint.getContainingLocation();
        String locationId = location == null ? null : location.getId();
        var point = endpoint.getLocation();
        if (locationId == null || locationId.isBlank() || point == null
                || !Float.isFinite(point.x) || !Float.isFinite(point.y)) return null;
        return List.of(locationId, Float.toHexString(point.x), Float.toHexString(point.y));
    }

    public List<Offer> catalogue()throws Exception {
        SectorAPI sector=sectors.get();List<Offer> result=new ArrayList<>();seen.clear();
        if(sector==null||sector.getIntelManager()==null)return List.of();
        for(Object intel:list(sector.getIntelManager().getIntel())) {
            if(result.size()>=128)break;
            if(!intel.getClass().getName().startsWith("exerelin.")||yes(intel,"isEnded")||yes(intel,"isEnding"))continue;
            if(type("exerelin.campaign.intel.groundbattle.GroundBattleIntel").isInstance(intel)) {
                if(yes(intel,"isResolving"))continue;
                for(Object unit:list(invoke(intel,"getAllUnits"))) {
                    if(result.size()>=128)break;
                    if(!yes(unit,"isPlayer")||((Number)invoke(unit,"getSize")).intValue()<=0||yes(unit,"isReorganizing"))continue;
                    Object location=invoke(unit,"getLocation"),destination=invoke(unit,"getDestination"),side=invoke(intel,"getSide",invoke(unit,"isAttacker"));
                    int points=((Number)invoke(side,"getMovementPointsRemaining")).intValue(),cost=((Number)invoke(unit,"getDeployCost")).intValue();
                    String rev=invoke(intel,"getTurnNum")+":"+invoke(unit,"getSize")+":"+invoke(unit,"getMorale")+":"+(location==null?"":bind(location))+":"+(destination==null?"":bind(destination));
                    String label=clean(invoke(unit,"getName"));
                    if(destination!=null)add(result,"GROUND_CANCEL",unit,"",rev,label+"：取消移动","主机地面部队；原生返还移动点");
                    if(location!=null&&!yes(unit,"isWithdrawing")&&points>=cost)add(result,"GROUND_WITHDRAW",unit,"",rev,label+"：撤退","主机地面部队；占用原生移动点");
                    for(Object industry:list(invoke(intel,"getIndustries"))) {
                        if(industry==location)continue;String target=bind(industry),name=clean(invoke(industry,"getName"));
                        if(location!=null&&!yes(unit,"isWithdrawing")&&(destination!=null||points>=cost))add(result,"GROUND_MOVE",unit,target,rev,label+"：移动到 "+name,"主机地面部队；消耗原生移动点");
                        if(location==null&&yes(unit,"isFleetInRange")&&cost>=0&&points>=cost&&sector.getPlayerFleet()!=null&&sector.getPlayerFleet().getCargo().getSupplies()>=cost)add(result,"GROUND_DEPLOY",unit,target,rev+":"+cost,label+"：部署到 "+name,"消耗主机舰队补给 "+cost+"，适用原生部署损耗");
                    }
                }
            } else if(type("exerelin.campaign.intel.agents.CovertActionIntel").isInstance(intel)) {
                if(yes(intel,"isPlayerInvolved")&&yes(intel,"canAbort"))add(result,"COVERT_ABORT",intel,"",invoke(intel,"getCost")+":"+invoke(intel,"getResult"),clean(invoke(intel,"getName"))+"：终止","主机间谍行动；退款与故事点由原生流程处理");
            } else if(type("exerelin.campaign.intel.fleets.OffensiveFleetIntel").isInstance(intel)) {
                if (yes(intel, "isPlayerSpawned") && invoke(intel, "getOutcome") == null) {
                    String revision = offensiveRevision(sector, (RaidIntel) intel);
                    if (revision != null) {
                        add(result, "OFFENSIVE_ABORT", intel, "", revision,
                                clean(invoke(intel, "getName")) + "：终止",
                                "主机派遣舰队；原生处理路线与终止结果，不保证全额退款");
                    }
                }
            }
        }
        Class<?> manager=type("exerelin.campaign.AllianceManager");String faction=(String)invoke(type("exerelin.campaign.PlayerFactionStore"),"getPlayerFactionId");
        FactionAPI player=sector.getFaction(faction);Object own=invoke(manager,"getFactionAlliance",faction);
        if(own!=null&&!Boolean.TRUE.equals(invoke(own,"isPermaMember",faction)))add(result,"ALLIANCE_LEAVE",own,faction,String.valueOf(invoke(own,"getMembersSorted")),"主机势力：退出联盟","改变主机原生势力联盟关系");
        if(own==null)for(Object alliance:list(invoke(manager,"getAllianceList")))if(Boolean.TRUE.equals(invoke(alliance,"canJoin",player)))add(result,"ALLIANCE_JOIN",alliance,faction,String.valueOf(invoke(alliance,"getMembersSorted")),"主机势力：加入 "+invoke(alliance,"getName"),"加入原生联盟，不创建客机个人势力");
        for(FactionAPI other:sector.getAllFactions()) {
            if(result.size()>=128)break;
            String id=other.getId();if(id.equals(faction)||id.equals("player")||id.equals("neutral")||!Boolean.TRUE.equals(invoke(type("exerelin.campaign.SectorManager"),"isFactionAlive",id)))continue;
            Object otherAlliance=invoke(manager,"getFactionAlliance",id);if(own!=null&&own==otherAlliance)continue;
            String target=bind(other),rev=String.valueOf(player.getRelationship(id));
            if(own==null&&otherAlliance==null&&Boolean.TRUE.equals(invoke(invoke(manager,"getManager"),"canAlly",faction,id)))add(result,"ALLIANCE_FORM",player,target,rev,"主机势力：与 "+other.getDisplayName()+" 结盟","由原生联盟创建流程检查并执行");
            if(own!=null)add(result,player.isHostileTo(id)?"ALLIANCE_PEACE_VOTE":"ALLIANCE_WAR_VOTE",player,target,rev,"主机联盟：对 "+other.getDisplayName()+(player.isHostileTo(id)?" 提议和平":" 提议战争"),"提交原生联盟投票；主机可能仍须在原生界面表态，提交不代表通过");
        }
        Set<String> pinned=protectedAssets.get();assets.entrySet().removeIf(e->!seen.contains(e.getValue())&&!pinned.contains(e.getKey()));
        return List.copyOf(result);
    }
    List<Offer> guestCatalogue(String owner, List<Offer> hostOffers) throws ReflectiveOperationException {
        List<Offer> menu = new ArrayList<>(membership.catalogue(owner));
        groundOwners.catalogue(owner).stream().limit(Math.max(0, 128 - menu.size())).forEach(menu::add);
        hostOffers.stream().filter(offer -> !offer.action().startsWith("ALLIANCE_"))
                .limit(Math.max(0, 128 - menu.size())).forEach(menu::add);
        return List.copyOf(menu);
    }

    String executeFor(String owner, String host, Offer offer) throws Exception {
        if (CoopNexGroundOwnerActions.owned(offer)) {
            if (host.equals(owner)) throw new PreconditionFailed("该部队属于发起命令的客机");
            return groundOwners.execute(owner, offer);
        }
        if (CoopNexMembershipActions.owned(offer)) {
            if (host.equals(owner)) throw new PreconditionFailed("该联盟选项属于发起申请的客机");
            return membership.execute(owner, offer);
        }
        if (!host.equals(owner) && offer.action().startsWith("ALLIANCE_"))
            throw new PreconditionFailed("旧请求未绑定本人势力，请刷新并重新申请");
        return execute(offer);
    }

    public String execute(Offer offer)throws Exception {
        final boolean fresh;
        try{fresh=catalogue().contains(offer);}catch(Exception|LinkageError ex){throw new PreconditionFailed("无法复核原生菜单，尚未执行命令");}
        if(!fresh)throw new PreconditionFailed("原生状态已变化，请刷新后重新请求");
        Object asset=assets.get(offer.asset()),arg=assets.get(offer.argument());
        switch(offer.action()) {
            case "GROUND_MOVE" -> invoke(asset,"setDestination",arg);
            case "GROUND_CANCEL" -> invoke(asset,"cancelMove");
            case "GROUND_WITHDRAW" -> invoke(asset,"orderWithdrawal");
            case "GROUND_DEPLOY" -> invoke(asset,"deploy",arg,null);
            case "COVERT_ABORT" -> invoke(asset,"abort");
            case "OFFENSIVE_ABORT" -> invoke(asset,"abortStrategicAction");
            case "ALLIANCE_JOIN" -> invoke(type("exerelin.campaign.AllianceManager"),"joinAllianceStatic",offer.argument(),asset);
            case "ALLIANCE_LEAVE" -> invoke(invoke(type("exerelin.campaign.AllianceManager"),"getManager"),"leaveAlliance",offer.argument(),asset);
            case "ALLIANCE_FORM" -> invoke(type("exerelin.campaign.AllianceManager"),"createAlliance",invoke(asset,"getId"),invoke(arg,"getId"));
            case "ALLIANCE_WAR_VOTE","ALLIANCE_PEACE_VOTE" -> invoke(type("exerelin.campaign.alliances.AllianceVoter"),"allianceVote",invoke(asset,"getId"),invoke(arg,"getId"),offer.action().equals("ALLIANCE_WAR_VOTE"));
            default -> throw new PreconditionFailed("未开放的命令");
        }
        return "主机已执行；最终损失、退款与事件状态以主机原生推进及后续快照为准";
    }
}
