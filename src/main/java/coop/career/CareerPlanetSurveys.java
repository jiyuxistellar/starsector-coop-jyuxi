package coop.career;

import coop.time.CoopCampaignStamp;
import com.fs.starfarer.api.EveryFrameScript;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI.SurveyLevel;
import com.fs.starfarer.api.campaign.listeners.SurveyPlanetListener;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepRewards;
import com.fs.starfarer.api.impl.campaign.intel.*;
import coop.campaign.CoopPersonalReputation;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import coop.presence.CoopMissionResultAccess;
import coop.seed.CoopWorldIdentityRegistry;
import java.lang.invoke.*;
import java.util.*;
import static coop.compat.CoopNexCommandLedger.json;

/** The survey listener on the visitor supplies the proof. A replicated FULL market alone cannot earn a payout. */
final class CareerPlanetSurveys implements SurveyPlanetListener {
    static final String PREFIX="planetSurvey.", REP="PLANET_SURVEY_STANDING";
    private static final String DUE="DUE";
    private static final VarHandle FACTION=factionField();
    private final SectorAPI sector;
    private final String host;
    private final Map<String,String> records,localTasks,observed,requested,siteReceipts;
    private final Map<String, String> taskPages = new LinkedHashMap<>();
    private final Map<String, Long> duePages = new LinkedHashMap<>();
    private final Map<String, Long> localDue = new LinkedHashMap<>();
    private int nextTaskPage;
    private int nextDue;
    private final Map<String,SurveyPlanetMissionIntel> missions;
    private int nextProof;
    @SuppressWarnings("unchecked")
    CareerPlanetSurveys(SectorAPI s,String host,String scope) {
        this.sector=s;this.host=host;var save=s.getPersistentData();records=CareerBoard.table(save,"surveyDelegations");
        localTasks=CareerBoard.table(save,"surveyAssignments."+CareerBoard.hash(scope));
        observed=CareerBoard.table(save,"surveyReports."+CareerBoard.hash(scope));
        requested=CareerBoard.table(save,"surveyPendingAssignments."+CareerBoard.hash(scope));
        siteReceipts=CareerBoard.table(save,"surveySiteReceipts."+CareerBoard.hash(scope));
        missions=(Map<String,SurveyPlanetMissionIntel>)save.computeIfAbsent("coop.career.surveyMissionRefs.v1",k->new LinkedHashMap<>());
    }
    private static VarHandle factionField() {
        try{return MethodHandles.privateLookupIn(SurveyPlanetMissionIntel.class,MethodHandles.lookup())
                .findVarHandle(SurveyPlanetMissionIntel.class,"faction",FactionAPI.class);}
        catch(ReflectiveOperationException|RuntimeException unavailable){coop.presence.Flight.caught("CATCH_CAREER_PLANET_SURVEYS","EXISTING_HANDLER",unavailable);return null;}
    }
    void listen(){var listeners=sector.getListenerManager();if(listeners!=null && !listeners.hasListener(this))listeners.addListener(this,true);}
    void release(){var listeners=sector.getListenerManager();if(listeners!=null)listeners.removeListener(this);}
    private static String address(PlanetAPI planet) {
        try{return planet==null?"":Objects.toString(CoopWorldIdentityRegistry.entityKey(planet),"");}
        catch(IllegalArgumentException ambiguous){coop.presence.Flight.caught("CATCH_CAREER_PLANET_SURVEYS","EXISTING_HANDLER",ambiguous);return "";}
    }
    private boolean available(SurveyPlanetMissionIntel m) {
        if(FACTION==null || m==null || m.getClass()!=SurveyPlanetMissionIntel.class || (!m.isPosted() && !m.isAccepted())
                || m.isEnding() || m.isEnded() || m.isHidden() || m.getPlayerVisibleTimestamp()==null || m.getDuration()==null
                || m.getDuration()<=m.getElapsedDays() || m.getMissionResult()!=null || !(FACTION.get(m) instanceof FactionAPI faction)
                || sector.getFaction(faction.getId())!=faction || GenericMissionManager.getInstance()==null
                || sector.getScripts().contains(m) || !GenericMissionManager.getInstance().getActive().contains(m))return false;
        var planet=m.getPlanet();
        if(planet==null || !planet.isAlive() || address(planet).isEmpty() || planet.getMarket()==null
                || planet.getMarket().getSurveyLevel()==SurveyLevel.FULL || CoopMissionResultAccess.explorationReward(m)<=0)return false;
        var ref=planet.getMemoryWithoutUpdate().get("$spm_eventRef");
        return m.isPosted()?ref==null:ref==m;
    }
    List<CareerBoard.Card> cards(String actor) {
        if(host.equals(actor))return List.of();
        var rows=new ArrayList<CareerBoard.Card>();
        for(var entry:sector.getIntelManager().getIntel(SurveyPlanetMissionIntel.class)) {
            if(!(entry instanceof SurveyPlanetMissionIntel m) || !available(m))continue;
            String id=missions.entrySet().stream().filter(e->e.getValue()==m).map(Map.Entry::getKey).findFirst().orElse(null);
            if(id==null) {
                id=UUID.randomUUID().toString();missions.put(id,m);
            }
            if(records.containsKey(id) || !m.isPosted())continue;
            rows.add(CareerBoard.Card.of(PREFIX+id,5,"接取行星调查："+m.getPlanet().getName(),"完成实地调查后，由执行人领取 "+CoopMissionResultAccess.explorationReward(m)+" 信用点及声望。",
                    actor,address(m.getPlanet()),"可接取",id,List.of(new CareerBoard.Choice("take","由本人调查"))));
        }
        for(var entry:records.entrySet()) {
            var r=CoopJson.parseObject(entry.getValue());
            if(!actor.equals(r.get("actor")) || !awaitsResult(r))continue;
            boolean due=DUE.equals(r.get("state"));
            rows.add(CareerBoard.Card.of(PREFIX+entry.getKey(),5,"调查 "+r.get("name"),
                    due?"调查期限已到，等待本人最后一次现场回执。":"驶抵目标，在本人的原版行星界面完成调查。",actor,
                    (String)r.get("site"),due?"核对原期限内的回执":"已交给本人",entry.getKey(),List.of()));
        }
        return rows;
    }
    String take(String actor,CareerBoard.Card card,String option) {
        String id=card.id().substring(PREFIX.length());var m=missions.get(id);
        if(!"take".equals(option) || host.equals(actor) || !actor.equals(card.owner()) || !available(m) || !m.isPosted()
                || records.containsKey(id)){if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","SURVEY_GATE","CHECK","HOLD","STALE_OR_UNAVAILABLE","","",actor,"","target",coop.presence.Flight.hash("target",card.id()),"sideEffect","NO_EXECUTION");return "调查委托已变化";}
        var manager=GenericMissionManager.getInstance();
        var list=manager.getActive();int index=list.indexOf(m);
        if(index<0){if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","SURVEY_GATE","CHECK","HOLD","LEFT_QUEUE","","",actor,"","target",coop.presence.Flight.hash("target",card.id()),"sideEffect","NO_EXECUTION");return "原生委托已离开任务队列";}
        var planet=m.getPlanet();var issuer=(FactionAPI)FACTION.get(m);
        var row=new LinkedHashMap<String,Object>(Map.of("actor",actor,"site",address(planet),"name",planet.getName(),"issuer",issuer.getId(),
                "payment",CoopMissionResultAccess.explorationReward(m),"state","STARTING"));
        if (sector.getClock()!=null) {
            row.put("accepted",sector.getClock().getTimestamp());
            row.put("daysAllowed",Float.toString(m.getDuration()-m.getElapsedDays()));
        }
        records.put(id,json(row));
        if(coop.presence.Flight.on())coop.presence.Flight.log("CAREER","SURVEY_RECORD","WRITE","INFO","STARTING",id,"",actor,"","target",coop.presence.Flight.hash("target",card.id()),"status","STARTING");
        m.setImportant(true);m.setMissionState(BaseMissionIntel.MissionState.ACCEPTED);m.missionAccepted();
        coop.presence.Flight.log("CAREER","SURVEY_ACCEPT","RETURN","INFO","NATIVE_RETURNED",id,"",actor,"","sideEffect","CALLBACK","state","STARTING");
        sector.getListenerManager().removeListener(m);m.setHidden(true);
        list.set(index,new SurveyClock(id,m));
        row.put("state","ACTIVE");records.put(id,json(row));
        coop.presence.Flight.log("CAREER","SURVEY_RECORD","WRITE","OK","ACTIVE",id,"",actor,"","target",coop.presence.Flight.hash("target",card.id()),"sideEffect",true,"written",true,"state","ACTIVE");
        return "已接取原生行星调查委托";
    }
    /** Replaces only this entry in RC8's GenericMissionManager. Deadlines keep advancing even when its player is offline. */
    private static final class SurveyClock implements EveryFrameScript {
        private final String id;private final SurveyPlanetMissionIntel mission;
        SurveyClock(String id,SurveyPlanetMissionIntel mission){this.id=id;this.mission=mission;}
        public boolean runWhilePaused(){return false;}
        public boolean isDone(){return mission.isDone();}
        public void advance(float amount) {
            if(mission.isEnding() || mission.isEnded()){mission.advance(amount);return;}
            var sector=Global.getSector();
            float elapsed=mission.getElapsedDays()+sector.getClock().convertToDays(amount);mission.setElapsedDays(elapsed);
            if(mission.getPlanet()==null || !mission.getPlanet().isAlive())finish(sector,id,mission,false);
            else if(mission.getDuration()!=null && elapsed>=mission.getDuration())due(sector,id,mission);
        }
    }
    public void reportPlayerSurveyedPlanet(PlanetAPI planet) {
        if(planet==null || planet.getMarket()==null || planet.getMarket().getSurveyLevel()!=SurveyLevel.FULL
                || !NativeCareerMissions.near(sector.getPlayerFleet(),planet))return;
        String site=address(planet);
        var clock=sector.getClock();
        var receipt=clock==null ? site : json(List.of(site,clock.getTimestamp()));
        if (site.isBlank()) return;
        siteReceipts.put(site, receipt);
        for(var e:localTasks.entrySet())if(site.equals(e.getValue()))observed.put(e.getKey(),receipt);
        for(var e:requested.entrySet())if(site.equals(e.getValue()))observed.put(e.getKey(),receipt);
    }
    boolean localRequest(CareerBoard.Card card,CareerBoard.Choice choice) {
        if(!card.id().startsWith(PREFIX) || !"take".equals(choice.id()) || card.target().isBlank())return true;
        var site = CoopWorldIdentityRegistry.resolveEntity(sector, card.target());
        if (site instanceof PlanetAPI planet && planet.getMarket() != null
                && planet.getMarket().getSurveyLevel() == SurveyLevel.FULL) return false;
        requested.put(card.id().substring(PREFIX.length()),card.target());
        return true;
    }
    void write(Map<String,Object> r) {
        r.put("surveyVersion",3);
        var all=new ArrayList<>(observed.entrySet());
        var clock=sector.getClock();
        if (clock != null && !localDue.isEmpty()) {
            long through = clock.getTimestamp();
            var withoutProof = localDue.entrySet().stream().filter(entry -> entry.getValue() <= through
                    && !observed.containsKey(entry.getKey())).map(Map.Entry::getKey).toList();
            if (!withoutProof.isEmpty()) {
                int start = Math.floorMod(nextDue, withoutProof.size());
                int count = Math.min(32, withoutProof.size());
                var page = new ArrayList<String>(count);
                for (int index = 0; index < count; index++) page.add(withoutProof.get((start + index) % withoutProof.size()));
                r.put("surveyNoWork", page);
                r.put("surveyThrough", through);
                nextDue = (start + count) % withoutProof.size();
            }
        }
        if (all.isEmpty()) { r.put("surveyWork",List.of()); nextProof=0; return; }
        int start=Math.floorMod(nextProof,all.size()),count=Math.min(32,all.size());
        var page=new ArrayList<List<?>>(count);
        for(int index=0;index<count;index++) {
            var e=all.get((start+index)%all.size());
            String proof=e.getValue();
            if(proof.startsWith("[") && CoopJson.parse(proof) instanceof List<?> data && data.size()==2)
                page.add(List.of(e.getKey(),data.get(0),data.get(1)));
            else page.add(List.of(e.getKey(),proof));
        }
        nextProof=(start+count)%all.size();
        r.put("surveyWork",page);
    }
    List<Map<String,Object>> host(String actor,Map<String,Object> request) {
        if(!(request.get("surveyVersion") instanceof Number version) || version.intValue()<1 || version.intValue()>3
                || !(request.get("surveyWork") instanceof List<?> reports) || reports.size()>32)return List.of();
        var tasks=new LinkedHashMap<String,String>();var ack=new ArrayList<String>();
        var due = new LinkedHashMap<String, Long>();
        var fleet=CoopGuestMirrorHandle.current(actor);
        for(Object item:reports) {
            if(!(item instanceof List<?> row) || (row.size()!=2 && (row.size()!=3 || version.intValue()<2))
                    || !(row.get(0) instanceof String id) || !(row.get(1) instanceof String site))continue;
            String raw=records.get(id);if(raw==null)continue;
            var record=CoopJson.parseObject(raw);
            if(!actor.equals(record.get("actor")) || !site.equals(record.get("site")))continue;
            var mission=missions.get(id);
            boolean active="ACTIVE".equals(record.get("state"));
            boolean present=active && row.size()==2 && fleet!=null && mission!=null && !mission.isEnding()
                    && mission.getDuration()!=null && mission.getElapsedDays()<mission.getDuration()
                    && NativeCareerMissions.near(fleet,mission.getPlanet());
            boolean captured=row.size()==3 && withinDeadline(sector.getClock(),record,row.get(2));
            if(awaitsResult(record) && mission!=null && mission.isAccepted() && mission.getPlanet()!=null && mission.getPlanet().isAlive()
                    && (present || captured) && site.equals(address(mission.getPlanet()))
                    && mission.getPlanet().getMarket()!=null && mission.getPlanet().getMarket().getSurveyLevel()==SurveyLevel.FULL)
                finish(sector,id,mission,true);
            else if (DUE.equals(record.get("state")) && mission!=null && row.size()==3 && row.get(2) instanceof Number stamp
                    && clockHasSeen(sector.getClock(),stamp) && !captured) finish(sector,id,mission,false);
            if(!awaitsResult(CoopJson.parseObject(records.get(id))) && !ack.contains(id))ack.add(id);
        }
        if (request.get("surveyThrough") instanceof Number through && clockHasSeen(sector.getClock(),through)) {
            var old = version.intValue() == 2 && request.get("surveyReceipts") instanceof List<?> known && known.size() <= 256
                    ? known : null;
            var absent = version.intValue() == 3 && request.get("surveyNoWork") instanceof List<?> ids && ids.size() <= 32
                    ? ids : List.of();
            for (var e:records.entrySet()) {
                var r=CoopJson.parseObject(e.getValue());
                var mission=missions.get(e.getKey());
                if (actor.equals(r.get("actor")) && DUE.equals(r.get("state")) && r.get("dueAt") instanceof Number deadline
                        && through.longValue() >= deadline.longValue() && mission != null
                        && (old != null ? !old.contains(e.getKey()) : absent.contains(e.getKey()))) {
                    finish(sector,e.getKey(),mission,false);
                    if (ack.size()<32) ack.add(e.getKey());
                }
            }
        }
        for(var e:records.entrySet()) {
            var r=CoopJson.parseObject(e.getValue());
            if (!actor.equals(r.get("actor")) || !awaitsResult(r)) continue;
            tasks.put(e.getKey(), (String) r.get("site"));
            if (DUE.equals(r.get("state")) && r.get("dueAt") instanceof Number until) due.put(e.getKey(), until.longValue());
        }
        var pages = new ArrayList<Map<String, Object>>();
        var batch = new LinkedHashMap<String, String>();
        var deadlines = new LinkedHashMap<String, Long>();
        int count = Math.max(1, (tasks.size() + 127) / 128);
        for (var task : tasks.entrySet()) {
            batch.put(task.getKey(), task.getValue());
            Long deadline = due.get(task.getKey());
            if (deadline != null) deadlines.put(task.getKey(), deadline);
            if (batch.size() == 128) {
                pages.add(taskPage(pages.size(), count, batch, deadlines, ack));
                batch.clear();
                deadlines.clear();
            }
        }
        if (!batch.isEmpty() || pages.isEmpty()) pages.add(taskPage(pages.size(), count, batch, deadlines, ack));
        return pages;
    }

    private static Map<String, Object> taskPage(int index, int count, Map<String, String> tasks, Map<String, Long> due, List<String> ack) {
        return Map.of("tasks", Map.copyOf(tasks), "ack", index == 0 ? ack : List.of(),
                "due", Map.copyOf(due), "page", index, "pages", count);
    }

    static boolean afterAcceptance(CampaignClockAPI clock,Object accepted,Object witnessed) {
        if (clock==null || !(accepted instanceof Number start) || !(witnessed instanceof Number completed)
                || !CoopCampaignStamp.integral(start) || completed.longValue()<start.longValue()) return false;
        return clockHasSeen(clock,completed);
    }
    private static boolean clockHasSeen(CampaignClockAPI clock,Number stamp) {
        return CoopCampaignStamp.integral(stamp) && CoopCampaignStamp.seen(clock,stamp.longValue());
    }
    static boolean withinDeadline(CampaignClockAPI clock,Map<String,Object> record,Object witnessed) {
        if (!afterAcceptance(clock,record.get("accepted"),witnessed)) return false;
        var stamp=(Number)witnessed;
        if (record.containsKey("dueAt") && (!(record.get("dueAt") instanceof Number limit)
                || !CoopCampaignStamp.integral(limit) || stamp.longValue()>limit.longValue())) return false;
        if (!(record.get("daysAllowed") instanceof String duration)) return true;
        float days=clock.getElapsedDaysSince(((Number)record.get("accepted")).longValue())
                -clock.getElapsedDaysSince(stamp.longValue());
        return Float.isFinite(days) && days>=0 && days<=Float.parseFloat(duration);
    }
    private static boolean awaitsResult(Map<String,Object> row) {
        return "ACTIVE".equals(row.get("state")) || DUE.equals(row.get("state"));
    }
    static void due(SectorAPI sector,String id,SurveyPlanetMissionIntel mission) {
        var records=CareerBoard.table(sector.getPersistentData(),"surveyDelegations");
        var raw=records.get(id);
        if (raw==null) return;
        var row=CoopJson.parseObject(raw);
        if (!"ACTIVE".equals(row.get("state"))) return;
        var clock=sector.getClock();
        if (clock==null || !(row.get("accepted") instanceof Number)) {
            finish(sector,id,mission,false);
            return;
        }
        row.put("dueAt",clock.getTimestamp());
        row.put("state",DUE);
        records.put(id,json(row));
        stopNative(mission);
    }
    private static void stopNative(SurveyPlanetMissionIntel mission) {
        var planet=mission.getPlanet();
        var memory=planet==null?null:planet.getMemoryWithoutUpdate();
        Object reference=memory==null?null:memory.get("$spm_eventRef");
        if (memory!=null && (reference==null || reference==mission)) mission.endMission();
        else mission.endAfterDelay();
    }
    void guest(Map<String,Object> body) {
        if (!(body.get("tasks") instanceof Map<?,?> tasks) || tasks.size() > 128
                || !(body.get("ack") instanceof List<?> ack) || ack.size() > 32) return;
        int page = body.get("page") instanceof Number index ? index.intValue() : 0;
        int pages = body.get("pages") instanceof Number count ? count.intValue() : 1;
        if (page < 0 || page >= pages) return;
        if (page == 0) {
            taskPages.clear();
            duePages.clear();
            nextTaskPage = 0;
        }
        if (page != nextTaskPage) return;
        for (var entry : tasks.entrySet()) {
            if (!(entry.getKey() instanceof String id) || !id.matches("[a-f0-9-]{36}")
                    || !(entry.getValue() instanceof String site) || site.isBlank() || site.length() > 240) return;
        }
        for (var entry : tasks.entrySet()) taskPages.put((String) entry.getKey(), (String) entry.getValue());
        if (body.get("due") instanceof Map<?,?> deadlines) {
            deadlines.forEach((id, stamp) -> {
                if (id instanceof String key && tasks.containsKey(key) && stamp instanceof Number n) duePages.put(key, n.longValue());
            });
        }
        nextTaskPage++;
        if (nextTaskPage == pages) {
            localTasks.clear();
            localTasks.putAll(taskPages);
            localDue.clear();
            localDue.putAll(duePages);
            for (var e : localTasks.entrySet()) {
                requested.remove(e.getKey());
                var proof = siteReceipts.get(e.getValue());
                if (proof != null) observed.putIfAbsent(e.getKey(), proof);
            }
        }
        for (var item : ack) if (item instanceof String id) {
            observed.remove(id);
            requested.remove(id);
        }
    }
    private static void finish(SectorAPI s,String id,SurveyPlanetMissionIntel m,boolean success) {
        var records=CareerBoard.table(s.getPersistentData(),"surveyDelegations");String raw=records.get(id);
        if(raw==null)return;
        var r=CoopJson.parseObject(raw);if(!awaitsResult(r))return;
        var actor=(String)r.get("actor");int reward=((Number)r.get("payment")).intValue();
        if(success)CareerTransfers.queue(s.getPersistentData(),new CareerTransfers.Effect(id+".survey.pay",actor,"CREDITS","","",reward));
        CareerTransfers.queue(s.getPersistentData(),new CareerTransfers.Effect(id+".survey.rep",actor,REP,(String)r.get("issuer"),"",success?1:-1));
        m.setMissionResult(new BaseMissionIntel.MissionResult(0,null));m.getMissionResult().custom="coop.survey/"+id;
        m.setMissionState(success?BaseMissionIntel.MissionState.COMPLETED:BaseMissionIntel.MissionState.FAILED);
        if (!DUE.equals(r.get("state"))) stopNative(m);
        r.put("state",success?"SUCCESS":"EXPIRED");records.put(id,json(r));
    }
    static boolean validRep(String id,String item,String payload,int quantity) {
        return id.matches("[a-f0-9-]{36}\\.survey\\.rep") && item.matches("[a-zA-Z0-9_.-]{1,150}") && payload.isEmpty() && (quantity==1 || quantity==-1);
    }
    static String applyRep(CareerTransfers.Effect e,String hash) {
        boolean success=e.quantity()>0;
        return CoopPersonalReputation.applyFaction(Global.getSector(),e.player(),e.id(),hash,e.item(),success?RepRewards.HIGH:-RepRewards.TINY,
                success?RepLevel.WELCOMING:RepLevel.INHOSPITABLE);
    }
}
