package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.econ.CommodityOnMarketAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.ids.Commodities;
import com.fs.starfarer.api.impl.campaign.ids.Conditions;
import com.fs.starfarer.api.impl.campaign.missions.AngryVIPTransport;
import com.fs.starfarer.api.impl.campaign.missions.LuddicPilgrimTransport;
import com.fs.starfarer.api.impl.campaign.missions.RuinsDataSwapMission;
import com.fs.starfarer.api.impl.campaign.missions.RaidSecretOutpostMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import coop.net.CoopJson;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.*;
import java.util.function.*;
import static coop.compat.CoopNexCommandLedger.json;

/** Native contracts with a single group or evidence item represented by mission state rather than fungible cargo. */
final class NativePassengerContracts {
    private static final String OFFER = "PORT_ESCROW", TAKE = "PORT_RECEIVE", DELIVER = "PORT_DROPOFF", RECOVER = "PORT_SALVAGE_DATA";
    private static final String DISTRACT="PORT_SWAP_DISTRACTION", RAID="PORT_SWAP_RAID";
    private static final String ADOPT_DATA = "PORT_ADOPT_LEGACY_DATA";
    static final String PILGRIMS = "PILGRIM_TRANSPORT_CREDIT";
    private static final VarHandle CONNECTIONS = field(BaseHubMission.class,"connections",List.class);
    private static final VarHandle TIME_LIMIT = field(BaseHubMission.class,"timeLimit",BaseHubMission.TimeLimitData.class);
    private static final VarHandle ELAPSED = field(BaseHubMission.class,"elapsed",float.class);
    private static final VarHandle RUIN_VARIANT = field(RuinsDataSwapMission.class,"variation",RuinsDataSwapMission.Variation.class);
    private static final VarHandle RUIN_NAME = field(RuinsDataSwapMission.class,"target",String.class);
    private static final VarHandle RUIN_ISSUER_MARKET = field(RuinsDataSwapMission.class,"market",MarketAPI.class);
    private static final VarHandle PILGRIM_VARIATION = field(LuddicPilgrimTransport.class,"variation",LuddicPilgrimTransport.Variation.class);
    private static final VarHandle PLUNDER = field(RaidSecretOutpostMission.class,"com",CommodityOnMarketAPI.class);
    private static final VarHandle QUANTITY = field(RaidSecretOutpostMission.class,"quantity",int.class);
    private enum Contract {
        PILGRIM(LuddicPilgrimTransport.class,"lpt","destination_entity",SectorEntityToken.class,"TRANSPORT"),
        VIP(AngryVIPTransport.class,"avipt","destination_market",MarketAPI.class,"TRANSPORT"),
        DATA(RuinsDataSwapMission.class,"rdsm","planet",PlanetAPI.class,"GO_TO_RUINS"),
        OUTPOST(RaidSecretOutpostMission.class,"rsom","planet",PlanetAPI.class,"GO_TO_OUTPOST");
        final Class<?> type;
        final String name, start;
        final VarHandle site;
        Contract(Class<?> type,String name,String site,Class<?> targetType,String start) {
            this.type=type;this.name=name;this.start=start;
            this.site=field(type,site,targetType);
        }
        static Contract of(Object mission) {
            if (mission != null) for (var c:values()) if (mission.getClass()==c.type && c.site!=null) return c;
            return null;
        }
        Object target(BaseHubMission mission,String stage) {
            if (this == DATA && "RETURN".equals(stage)) return mission.getPerson() == null ? null : mission.getPerson().getMarket();
            return site.get(mission);
        }
        boolean usesPlanetSite() { return this==DATA || this==OUTPOST; }
        String transition(String stage) {
            return switch (this) {
                case DATA -> "RETURN".equals(stage)?"$rdsm_returnedData":"$rdsm_gotData";
                case OUTPOST -> "$rsom_raidedOutpost";
                default -> "$"+name+"_completed";
            };
        }
    }
    private static VarHandle field(Class<?> owner,String name,Class<?> type) {
        try {return MethodHandles.privateLookupIn(owner,MethodHandles.lookup()).findVarHandle(owner,name,type);}
        catch(ReflectiveOperationException unavailable){return null;}
    }
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final Map<String,String> rows, owners;
    private final Function<String,CampaignFleetAPI> fleets;
    private final BiPredicate<String,String> docked;
    private final Predicate<String> connected;
    private final LongSupplier now, grace;

    NativePassengerContracts(SectorAPI sector,String host,CareerTransfers transfers,Map<String,String> owners,
                             Function<String,CampaignFleetAPI> fleets,BiPredicate<String,String> docked,
                             Predicate<String> connected,LongSupplier now,LongSupplier grace) {
        this.sector=sector;this.host=host;this.transfers=transfers;this.owners=owners;this.fleets=fleets;
        this.docked=docked;this.connected=connected;this.now=now;this.grace=grace;
        rows=table(sector);
    }
    private static Map<String,String> table(SectorAPI s) {return CareerBoard.table(s.getPersistentData(),"portPassengerContracts");}
    boolean locked(String id) {return rows.containsKey(id);}
    boolean pending(String id) {var r=row(id);return r!=null && Set.of("COMMIT","SITE").contains(r.get("state"));}
    private Map<String,Object> row(String id) { return rows.containsKey(id)?CoopJson.parseObject(rows.get(id)):null; }
    private void save(String id,Map<String,Object> row) {rows.put(id,json(row));}

    static boolean outpostDialogInUse(IntelInfoPlugin intel, InteractionDialogAPI dialog) {
        return Contract.of(intel) == Contract.OUTPOST && dialog != null && dialog.getInteractionTarget() != null
                && Contract.OUTPOST.target((BaseHubMission) intel, Contract.OUTPOST.start) == dialog.getInteractionTarget();
    }

    private static boolean live(SectorAPI sector, BaseHubMission m, Contract c) {
        return m.getResult()==null && !m.isEnding() && !m.isEnded() && c.name.equals(m.getMissionId())
                && sector.getMemoryWithoutUpdate().get("$"+c.name+"_ref")==m && beforeDeadline(m);
    }
    static boolean beforeDeadline(BaseHubMission m) {
        if (TIME_LIMIT==null || ELAPSED==null) return false;
        var limit=(BaseHubMission.TimeLimitData)TIME_LIMIT.get(m);
        return limit==null || (float)ELAPSED.get(m) <= limit.days;
    }
    static boolean contactMission(Object mission) {
        var c = Contract.of(mission);
        return c!=null && c.name.equals(((BaseHubMission)mission).getMissionId());
    }

    static String contactProof(SectorAPI sector, BaseHubMission mission) {
        var c = Contract.of(mission);
        if (sector==null || !contactMission(mission) || mission.getCurrentStage()!=null || mission.isMissionCreationAborted()
                || !live(sector,mission,c) || route(mission,c).size()!=(c==Contract.DATA ? 2 : 1)) return null;
        var issuer = mission.getPerson();
        var destination = switch (c) {
            case PILGRIM -> pilgrimageDestination(sector,mission);
            case VIP -> vipDestination(sector,mission);
            default -> ruinTarget(sector,mission,c);
        };
        if (issuer==null || issuer.getId()==null || issuer.getMarket()==null || issuer.getMarket().getId()==null
                || issuer.getFaction()==null || issuer.getFaction().getId()==null || destination==null) return null;
        List<?> terms;
        if (c==Contract.DATA) {
            var variant = RUIN_VARIANT==null ? null : RUIN_VARIANT.get(mission);
            var data = RUIN_NAME==null ? null : RUIN_NAME.get(mission);
            if (variant==null || data==null) return null;
            terms=List.of(variant.toString(),data);
        } else if (c==Contract.OUTPOST) {
            var goods=outpostGoods(mission);
            if (goods==null || destination instanceof PlanetAPI planet && planet.hasCondition(Conditions.DECIVILIZED)) return null;
            terms=List.of(goods.item(),goods.quantity());
        } else if (c==Contract.PILGRIM) {
            var variation=PILGRIM_VARIATION==null ? null : PILGRIM_VARIATION.get(mission);
            if (!mission.isBarEvent() || variation==null) return null;
            terms=List.of(variation.toString());
        } else {
            if (!mission.isBarEvent()) return null;
            terms=List.of();
        }
        // The same seeded bar creates its temporary giver independently on each client.
        var offer=new ArrayList<Object>(List.of(mission.getMissionId(),mission.isBarEvent() ? "" : issuer.getId(),issuer.getMarket().getId(),
                issuer.getFaction().getId(),destination instanceof MarketAPI market ? market.getId() : ((SectorEntityToken)destination).getId()));
        offer.addAll(terms);
        offer.add(mission.getCreditsReward());
        offer.add(mission.getXPReward());
        return CareerBoard.hash(json(offer));
    }

    private record OutpostGoods(String item,int quantity) { }

    private static OutpostGoods outpostGoods(BaseHubMission mission) {
        if (PLUNDER==null || QUANTITY==null || !(PLUNDER.get(mission) instanceof CommodityOnMarketAPI goods) || goods.getCommodity()==null)
            return null;
        String item=goods.getCommodity().getId();
        int count=(int)QUANTITY.get(mission);
        return item==null || item.isBlank() || count<1 || count>1_000_000 ? null : new OutpostGoods(item,count);
    }

    static String contactDetail(BaseHubMission mission) {
        var c=Contract.of(mission);
        if (c==Contract.VIP) return "送贵宾前往 " + ((MarketAPI)c.target(mission,c.start)).getName();
        var site=(SectorEntityToken)c.target(mission,c.start);
        String name=site.getName()==null ? site.getId() : site.getName();
        if (c==Contract.DATA) return "原遗迹 " + name + " · " + mission.getCreditsReward() + " 信用点";
        if (c==Contract.PILGRIM) return "送朝圣者前往 " + name;
        return "原前哨 " + name + " · 领取原委托指定的货物";
    }

    static boolean contactStarted(SectorAPI sector, BaseHubMission mission) {
        var c=Contract.of(mission);
        if (!contactMission(mission) || !c.start.equals(String.valueOf(mission.getCurrentStage())) || !live(sector,mission,c)) return false;
        return switch (c) {
            case PILGRIM -> pilgrimageDestination(sector,mission)!=null;
            case VIP -> vipDestination(sector,mission)!=null;
            default -> originalRuin(sector,mission,c)!=null;
        };
    }

    private static SectorEntityToken pilgrimageDestination(SectorAPI sector, BaseHubMission mission) {
        if (!(Contract.PILGRIM.target(mission,Contract.PILGRIM.start) instanceof SectorEntityToken site)
                || site.getId()==null || !site.isAlive() || sector.getEntityById(site.getId())!=site
                || site.getMemoryWithoutUpdate().get("$lpt_ref")!=mission) return null;
        return site;
    }

    private static MarketAPI vipDestination(SectorAPI sector, BaseHubMission mission) {
        if (!(Contract.VIP.target(mission,Contract.VIP.start) instanceof MarketAPI market)
                || !currentMarket(sector,market) || market.getMemoryWithoutUpdate().get("$avipt_ref")!=mission) return null;
        return market;
    }

    static boolean assignContact(SectorAPI sector, String id, BaseHubMission mission, String actor) {
        return contactStarted(sector, mission) && assign(sector,id,mission,Contract.of(mission),actor,false);
    }

    static boolean contactRegistered(SectorAPI sector, String id) { return table(sector).containsKey(id); }

    boolean assign(String id,Object intel,String actor) {
        var c=Contract.of(intel);
        if (c==null) return true;
        var m=(BaseHubMission)intel;
        return assign(sector,id,m,c,actor,actor.equals(host) && oldData(m));
    }

    private static boolean assign(SectorAPI sector,String id,BaseHubMission m,Contract c,String actor,boolean adoptData) {
        var rows=table(sector);
        if (c==Contract.DATA && (RUIN_VARIANT==null || RUIN_VARIANT.get(m)==null)
                || rows.containsKey(id) || !live(sector,m,c) || !adoptData && !c.start.equals(String.valueOf(m.getCurrentStage()))
                || !id.equals(NativeCareerMissions.savedIdentity(sector,m)) || c.target(m,c.start)==null) return false;
        String rep=CoopGuestMilitaryBountyStanding.nativeTerms(m);
        if (rep==null || m.getCreditsReward()<0 || m.getXPReward()<0) return false;
        var validated=route(m,c);
        if (validated.size()!=(c==Contract.DATA?2:1)) return false;
        var terms=new LinkedHashMap<String,Object>(Map.of("actor",actor,"state","TRAVEL","credits",m.getCreditsReward(),"xp",m.getXPReward(),"rep",rep));
        if(c==Contract.OUTPOST) {
            var goods=outpostGoods(m);
            if (goods==null) return false;
            terms.put("plunder",goods.item());terms.put("quantity",goods.quantity());
        }
        for (var link:validated) {
            String next=String.valueOf(link.to);
            link.checker=new OwnedTransition(id,next,link.checker);
        }
        rows.put(id,json(terms));
        isolate(m);
        return true;
    }

    @SuppressWarnings("unchecked")
    private static List<BaseHubMission.StageConnection> route(BaseHubMission mission, Contract c) {
        if (CONNECTIONS==null) return List.of();
        var connections=(List<BaseHubMission.StageConnection>)CONNECTIONS.get(mission);
        return connections.stream().filter(link -> expectedTransition(c,link)).toList();
    }

    private boolean oldData(BaseHubMission mission) {
        return Contract.of(mission) == Contract.DATA && mission.getCurrentStage() == RuinsDataSwapMission.Stage.RETURN
                && live(sector,mission, Contract.DATA) && sector.getMemoryWithoutUpdate().getBoolean("$rdsm_gotData")
                && !sector.getMemoryWithoutUpdate().getBoolean("$rdsm_returnedData");
    }

    private static boolean expectedTransition(Contract c, BaseHubMission.StageConnection n) {
        String from=String.valueOf(n.from),to=String.valueOf(n.to);
        if (!c.usesPlanetSite())return "COMPLETED".equals(to) && n.checker instanceof BaseHubMission.MemoryBooleanChecker checker
                && c.transition(c.start).equals(checker.flag);
        if (!(n.checker instanceof BaseHubMission.GlobalBooleanChecker checker) || !c.transition(from).equals(checker.flag))return false;
        if (c==Contract.DATA)return c.start.equals(from) && "RETURN".equals(to) || "RETURN".equals(from) && "COMPLETED".equals(to);
        return c.start.equals(from) && "COMPLETED".equals(to);
    }

    private static void isolate(BaseHubMission m) {
        m.setCreditReward(0);m.setXPReward(0);m.setRepPersonChangesNone();m.setRepFactionChangesNone();
        m.setDoNotAutoAddPotentialContactsOnSuccess();
    }

    private record OwnedTransition(String id,String next,BaseHubMission.ConditionChecker nativeFlag) implements BaseHubMission.ConditionChecker {
        @Override public boolean conditionsMet() {
            var sector=Global.getSector();
            if (sector==null) return false;
            var raw=table(sector).get(id);
            return raw!=null && next.equals(CoopJson.parseObject(raw).get("transition")) && nativeFlag.conditionsMet();
        }
    }

    private boolean at(String actor,Object target) {
        var fleet=fleets.apply(actor);
        if (fleet==null || !fleet.isAlive() || fleet.isDespawning() || fleet.getBattle()!=null || fleet.isInHyperspaceTransition()) return false;
        if (target instanceof MarketAPI market) {
            return currentMarket(sector,market) && docked.test(actor,market.getId()) && NativeCareerMissions.near(fleet,market.getPrimaryEntity());
        }
        if (!(target instanceof SectorEntityToken site) || !site.isAlive() || !NativeCareerMissions.near(fleet,site))return false;
        var market=site.getMarket();
        return market==null || !market.isInEconomy() || sector.getEconomy()!=null
                && sector.getEconomy().getMarket(market.getId())==market && docked.test(actor,market.getId());
    }

    private static boolean currentMarket(SectorAPI sector, MarketAPI market) {
        return market != null && market.isInEconomy() && market.getPrimaryEntity() != null && sector.getEconomy() != null
                && sector.getEconomy().getMarket(market.getId()) == market;
    }

    private MarketAPI dataReceiver(BaseHubMission mission, String actor) {
        var issuer = mission.getPerson();
        if (issuer == null || issuer.getFaction() == null || sector.getEconomy() == null) return null;
        var destination = issuer.getMarket();
        if (currentMarket(sector,destination) && destination.getPeopleCopy() != null
                && destination.getPeopleCopy().stream().anyMatch(person -> person == issuer)) return destination;
        // A displaced issuer's original patent contract remains valid. Only their faction's
        // active ports can accept its sealed report once the original contact is absent.
        var original = RUIN_ISSUER_MARKET == null ? null : (MarketAPI)RUIN_ISSUER_MARKET.get(mission);
        if (currentMarket(sector,original) && original.getFaction() == issuer.getFaction() && at(actor, original)) return original;
        return sector.getEconomy().getMarketsCopy().stream()
                .filter(market -> market.getFaction() == issuer.getFaction() && !market.isHidden() && !market.isPlayerOwned())
                .filter(market -> at(actor, market))
                .min(Comparator.comparing(MarketAPI::getId)).orElse(null);
    }

    private boolean mayTake(String actor,String current,Map<String,Object> r) {
        if (actor.equals(current) || fleets.apply(actor)==null || !fleets.apply(actor).isAlive()) return false;
        if ("OFFERED".equals(r.get("state"))) return true;
        return "TRAVEL".equals(r.get("state")) && !current.equals(host) && !connected.test(current)
                && ResearchCustody.graceElapsed(((Number)r.getOrDefault("absent",0)).longValue(),now.getAsLong(),grace.getAsLong());
    }

    private static PlanetAPI ruinTarget(SectorAPI sector, BaseHubMission m, Contract c) {
        if (!c.usesPlanetSite() || !(c.target(m,c.start) instanceof PlanetAPI site) || site.getId()==null
                || sector.getEntityById(site.getId())!=site || !site.isAlive() || site.getMarket()==null || site.getMarket().isInEconomy()) return null;
        return site;
    }

    private static PlanetAPI originalRuin(SectorAPI sector, BaseHubMission m, Contract c) {
        var site=ruinTarget(sector,m,c);
        return site!=null && site.getMemoryWithoutUpdate().getBoolean("$"+c.name+"_targetPlanet") ? site : null;
    }

    private void addRuinChoices(BaseHubMission m,Contract c,String actor,List<CareerBoard.Choice> options) {
        var site=originalRuin(sector,m,c);
        if(site==null || CoopAcademyRuinsMission.adjacentThreat(fleets.apply(actor))) return;
        if(c==Contract.OUTPOST){
            if(!site.hasCondition(Conditions.DECIVILIZED) && CoopAcademyRuinsGroundRaid.validOutpost("rsom",site.getId(),1)) {
                options.add(new CareerBoard.Choice(RAID,"在原前哨派遣本人陆战队"));
                for (var bluff : NativeOutpostBluff.values()) options.add(bluff.choice());
            }
            return;
        }
        if(RUIN_VARIANT.get(m)==RuinsDataSwapMission.Variation.BASIC && !site.hasCondition(Conditions.DECIVILIZED))
            options.add(new CareerBoard.Choice(RECOVER,"在原遗迹回收数据"));
        else if(RUIN_VARIANT.get(m)==RuinsDataSwapMission.Variation.DECIV && site.hasCondition(Conditions.DECIVILIZED)){
            if(CoopAcademyRuinsDistraction.valid(CoopAcademyRuinsDistraction.DATA_SWAP_OPTION,site.getId(),-1))
                options.add(new CareerBoard.Choice(DISTRACT,"花费本人 10 补给和 1 故事点引开遗迹守卫"));
            if(RUIN_NAME!=null && CoopAcademyRuinsGroundRaid.validDataSwap("rdsm."+RUIN_NAME.get(m),site.getId(),1))
                options.add(new CareerBoard.Choice(RAID,"在本人遗迹菜单安排原版陆战行动"));
        }
    }

    List<CareerBoard.Choice> choices(String id,Object intel,String actor) {
        var c=Contract.of(intel);var r=row(id);
        if (c==null || !(intel instanceof BaseHubMission m) || !live(sector,m,c)) return List.of();
        if (r == null) return host.equals(actor) && host.equals(owners.getOrDefault(id, host)) && oldData(m)
                ? List.of(new CareerBoard.Choice(ADOPT_DATA, "将旧档中已回收的原始数据登记为本人托管")) : List.of();
        String current=(String)r.get("actor");
        if (!actor.equals(current)) return mayTake(actor,current,r)
                ? List.of(new CareerBoard.Choice(TAKE,"接手原任务的乘客或任务资料")) : List.of();
        if ("OFFERED".equals(r.get("state"))) return List.of(new CareerBoard.Choice(OFFER,"收回交接申请"));
        if (!"TRAVEL".equals(r.get("state"))) return List.of();
        String stage=String.valueOf(m.getCurrentStage());
        var options=new ArrayList<CareerBoard.Choice>();
        options.add(new CareerBoard.Choice(OFFER,"把当前任务及乘客或资料托管给队友"));
        Object target = c == Contract.DATA && "RETURN".equals(stage) ? dataReceiver(m, actor) : c.target(m,stage);
        if (at(actor,target)) {
            if (!c.usesPlanetSite() || "RETURN".equals(stage)) options.add(new CareerBoard.Choice(DELIVER,"在原生地点交接并结算"));
            else if (stage.equals(c.start)) addRuinChoices(m,c,actor,options);
        }
        return options;
    }

    NativeMissionChoice.NativeReply choose(String id,Object intel,String actor,String action) {
        var bluff = NativeOutpostBluff.selected(action);
        if (bluff==null && !Set.of(OFFER,TAKE,DELIVER,RECOVER,DISTRACT,RAID,ADOPT_DATA).contains(action)) return null;
        if (choices(id,intel,actor).stream().noneMatch(c -> action.equals(c.id())))
            return new NativeMissionChoice.NativeReply("现场、交付权或原任务阶段已变化");
        if (ADOPT_DATA.equals(action)) {
            if (!assign(id, intel, actor)) return new NativeMissionChoice.NativeReply("无法确认旧档的原始数据和未交付状态");
            owners.put(id, actor);
            return new NativeMissionChoice.NativeReply("旧档原任务的数据已登记，可以由本人交付或托管给队友");
        }
        var r=row(id);var m=(BaseHubMission)intel;var c=Contract.of(m);
        if (bluff != null) {
            var site=originalRuin(sector,m,c);
            if(site==null || c!=Contract.OUTPOST)return new NativeMissionChoice.NativeReply("原前哨已变化");
            var fee=new CareerTransfers.Effect("outpost."+UUID.randomUUID()+".bluff",actor,NativeStoryPointReceipt.KIND,
                    NativeStoryPointReceipt.OUTPOST,site.getId(),-1);
            r.put("bluff",bluff.name());
            r.put("site",fee.wire());r.put("state","SITE");save(id,r);
            transfers.queue(fee);
            return new NativeMissionChoice.NativeReply("已确认话术，等待本人故事点回执");
        }
        switch(action) {
            case TAKE -> {
                r.put("actor",actor);r.put("state","TRAVEL");r.remove("absent");
                save(id,r);owners.put(id,actor);
                return new NativeMissionChoice.NativeReply("已接手同一份原版委托");
            }
            case OFFER -> {
                r.put("state","OFFERED".equals(r.get("state"))?"TRAVEL":"OFFERED");
                save(id,r);
                return new NativeMissionChoice.NativeReply("已更新托管选择");
            }
            case DISTRACT, RAID -> {
                var site=originalRuin(sector,m,c);
                if(site==null)return new NativeMissionChoice.NativeReply("原遗迹已变化");
                String attempt=(c==Contract.OUTPOST?"outpost.":"data-swap.")+UUID.randomUUID();
                var e=c==Contract.OUTPOST?new CareerTransfers.Effect(attempt+".raid",actor,CoopAcademyRuinsGroundRaid.OUTPOST,"rsom",site.getId(),1)
                        :RAID.equals(action)?CoopAcademyRuinsGroundRaid.dataSwapPermit(attempt,actor,(String)RUIN_NAME.get(m),site.getId())
                        :new CareerTransfers.Effect(attempt+".fee",actor,CoopAcademyRuinsDistraction.KIND,
                                CoopAcademyRuinsDistraction.DATA_SWAP_OPTION,site.getId(),-1);
                r.put("site",e.wire());r.put("state","SITE");save(id,r);
                transfers.queue(e);
                return new NativeMissionChoice.NativeReply("已登记本人在原遗迹的行动");
            }
            default -> {
                String stage=String.valueOf(m.getCurrentStage());
                r.put("state","COMMIT");
                r.put("transition",RECOVER.equals(action)?"RETURN":"COMPLETED");
                r.put("from",stage);
                save(id,r);
                resume(id,intel);
                return new NativeMissionChoice.NativeReply("已提交当前执行人的原生交接");
            }
        }
    }

    void resume(String id,Object intel) {
        var c=Contract.of(intel);var r=row(id);
        if (c==null || r==null || !(intel instanceof BaseHubMission m) || "DONE".equals(r.get("state"))) return;
        String actor=(String)r.get("actor");
        if (!actor.equals(owners.get(id))) return;
        if ("SITE".equals(r.get("state"))) {
            if(!advanceSite(id,m,c,r))return;
        }
        if (!"COMMIT".equals(r.get("state"))) {
            long before=((Number)r.getOrDefault("absent",0)).longValue();
            long next=actor.equals(host)||connected.test(actor)?0:before==0?Math.max(1,now.getAsLong()):before;
            if (next!=before) {r.put("absent",next);save(id,r);}
        } else if (live(sector,m,c) && String.valueOf(m.getCurrentStage()).equals(r.get("from"))) {
            MemoryAPI memory=sector.getMemoryWithoutUpdate();
            var target=c.target(m,(String)r.get("from"));
            if (!c.usesPlanetSite()) {
                if (target instanceof MarketAPI market && market.isInEconomy() && market.getMemoryWithoutUpdate().get("$"+c.name+"_ref")==m)
                    memory=market.getMemoryWithoutUpdate();
                else if (target instanceof SectorEntityToken site && site.isAlive() && site.getMemoryWithoutUpdate().get("$"+c.name+"_ref")==m)
                    memory=site.getMemoryWithoutUpdate();
                else return;
            }
            memory.set(c.transition((String)r.get("from")),true);
            m.checkStageChangesAndTriggers(null,null);
        }
        if (m.getResult()==null) {
            if ("RETURN".equals(r.get("transition")) && "RETURN".equals(String.valueOf(m.getCurrentStage()))) {
                r.put("state","TRAVEL");r.remove("transition");r.remove("from");r.remove("site");save(id,r);
            }
            return;
        }
        if (m.getResult().success && "COMPLETED".equals(r.get("transition"))) {
            String prefix="transport."+CareerBoard.hash(id);
            for (String asset:List.of("credits","xp")) {
                int amount=((Number)r.get(asset)).intValue();
                if (amount>0) transfers.queue(new CareerTransfers.Effect(prefix+"."+asset,actor,asset.toUpperCase(Locale.ROOT),"","",amount));
            }
            if (c==Contract.PILGRIM) transfers.queue(new CareerTransfers.Effect(prefix+".pilgrims",actor,PILGRIMS,"","",1));
            if (c==Contract.OUTPOST) {
                transfers.queue(new CareerTransfers.Effect(prefix+".outpost",actor,"COMMODITY",(String)r.get("plunder"),"",((Number)r.get("quantity")).intValue()));
                if (r.get("bluff") instanceof String bluff)
                    transfers.queue(new CareerTransfers.Effect(prefix+".diego",actor,NativeOutpostBluff.KIND,bluff,"",1));
            }
            CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),CareerBoard.hash(prefix),actor,(String)r.get("rep"),true);
        } else if (!m.getResult().success && "FAILED".equals(String.valueOf(m.getCurrentStage()))) {
            CoopGuestMilitaryBountyStanding.queue(sector.getPersistentData(),CareerBoard.hash("transport."+CareerBoard.hash(id)),actor,(String)r.get("rep"),false);
        }
        r.put("state","DONE");save(id,r);
    }

    @SuppressWarnings("unchecked")
    private boolean advanceSite(String id,BaseHubMission m,Contract c,Map<String,Object> r) {
        var e=CareerTransfers.Effect.parse((Map<String,Object>)r.get("site"));
        var site=originalRuin(sector,m,c);
        boolean valid=live(sector,m,c) && c.start.equals(String.valueOf(m.getCurrentStage())) && site!=null
                && e.payload().equals(site.getId()) && (c!=Contract.OUTPOST)==site.hasCondition(Conditions.DECIVILIZED);
        String result=transfers.status(e.id());
        if("PENDING".equals(result)){
            if(valid)transfers.queue(e);
            else if(CoopAcademyRuinsGroundRaid.DATA_SWAP.equals(e.kind()) || CoopAcademyRuinsGroundRaid.OUTPOST.equals(e.kind())) {
                var undo=CoopAcademyRuinsGroundRaid.dataSwapRevocation(e);
                if(!transfers.isQueued(e.id()))return resetSite(id,r);
                transfers.queue(undo);
                if("APPLIED".equals(transfers.status(undo.id())))transfers.acknowledge(e.player(),e.id(),"REFUSED");
            }
            return false;
        }
        if("REFUSED".equals(result))return resetSite(id,r);
        if(!"APPLIED".equals(result))return false;
        if (NativeStoryPointReceipt.KIND.equals(e.kind())) {
            var refund=NativeStoryPointReceipt.refund(e);
            if (!valid || transfers.isQueued(refund.id())) {
                transfers.queue(refund);
                return "APPLIED".equals(transfers.status(refund.id())) && resetSite(id,r);
            }
        }
        if(!valid) {
            if(CoopAcademyRuinsDistraction.KIND.equals(e.kind())) {
                var supplies=new CareerTransfers.Effect(e.id()+".supplies",e.player(),"COMMODITY",Commodities.SUPPLIES,"",10);
                var point=new CareerTransfers.Effect(e.id()+".story",e.player(),"STORY","","",1);
                transfers.queue(supplies);transfers.queue(point);
                if(!"APPLIED".equals(transfers.status(supplies.id())) || !"APPLIED".equals(transfers.status(point.id())))return false;
            }
            return resetSite(id,r);
        }
        r.put("state","COMMIT");r.put("transition",c==Contract.OUTPOST?"COMPLETED":"RETURN");r.put("from",c.start);save(id,r);
        return true;
    }

    private boolean resetSite(String id,Map<String,Object> r) {
        r.put("state","TRAVEL");r.remove("site");r.remove("bluff");save(id,r);
        return true;
    }
}
