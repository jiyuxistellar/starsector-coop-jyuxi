package coop.career;

import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.HA_CMD;
import com.fs.starfarer.api.impl.campaign.ids.People;
import com.fs.starfarer.api.impl.campaign.intel.*;
import com.fs.starfarer.api.impl.campaign.intel.events.*;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import java.util.*;
import java.util.function.BiPredicate;
import static coop.compat.CoopNexCommandLedger.json;

/** Original contact offers with an explicit decision by the host for commitments affecting every colony. */
final class CareerColonyAccords {
    static final String PREFIX="colonyAccord.";
    private enum Action {
        TRI_TACH("ttDealConfirm","ttMakeDeal",Factions.TRITACHYON,"签订速子商贸协议",true),
        FUEL("sdDealConfirm","sdMakeDeal",Factions.DIKTAT,"签订独裁领燃料协议",true),
        END_FUEL("sdBreakDealConfirm","sdBreakDeal",Factions.DIKTAT,"解除燃料协议（对独裁领关系 −50）",false),
        MIGRATION("lcDealConfirm","lcMakeDeal",Factions.LUDDIC_CHURCH,"签订卢德教会移民协议",true),
        END_MIGRATION("lcBreakDealConfirm","lcBreakDeal",Factions.LUDDIC_CHURCH,"解除移民协议（对教会关系 −25）",false),
        LEAGUE("rh_acceptMembership","rh_joinLeague",Factions.PERSEAN,"加入英仙座联盟",true),
        LEAVE_LEAGUE("rh_confirmLeave","rh_leaveLeague",Factions.PERSEAN,"退出英仙座联盟",false),
        STOP_HANNAN("rh_confirmNoPay","rh_stopPaying",Factions.PERSEAN,"停止向汉南家族付款",false),
        RESUME_HANNAN("rh_confirmPayAgain","rh_restartPayments",Factions.PERSEAN,"恢复向汉南家族付款",true);
        final String option,initial,faction,title;final boolean sign;
        Action(String option,String initial,String faction,String title,boolean sign) {
            this.option=option;this.initial=initial;this.faction=faction;this.title=title;this.sign=sign;
        }
        boolean fuel(){return faction.equals(Factions.DIKTAT);}
        boolean league(){return faction.equals(Factions.PERSEAN);}
    }
    private record Contact(String market,String person,EnumSet<Action> actions,long time) {}
    private final SectorAPI sector;
    private final String host;
    private final Map<String,String> journal;
    private final Map<String,Contact> contacts=new HashMap<>();
    private final BiPredicate<String,String> dock;
    private final LeagueMembershipOrders league;
    CareerColonyAccords(SectorAPI sector,String host,BiPredicate<String,String> dock,CareerTransfers transfers) {
        this.sector=sector;this.host=host;this.dock=dock;
        journal=CareerBoard.table(sector.getPersistentData(),"colonyAccords");
        league=new LeagueMembershipOrders(sector,transfers);
    }
    static boolean stock(String option,InteractionDialogAPI dialog) {
        for(var a:Action.values())if(a.option.equals(option) && offers(a,dialog))return true;
        return false;
    }
    private static boolean offers(Action a, InteractionDialogAPI dialog) {
        if (!a.league()) return PersonalCommissions.isIssuerContact(dialog)
                && a.faction.equals(dialog.getInteractionTarget().getActivePerson().getFaction().getId());
        var target = dialog == null ? null : dialog.getInteractionTarget();
        var person = target == null ? null : target.getActivePerson();
        return person != null && person.getFaction() != null && a.faction.equals(person.getFaction().getId())
                && People.REYNARD_HANNAN.equals(person.getId());
    }
    static void write(SectorAPI s,Map<String,Object> body) {
        body.put("accordsVersion",1);
        var ui=s.getCampaignUI();var dialog=ui==null?null:ui.getCurrentInteractionDialog();
        if(dialog==null || dialog.getInteractionTarget()==null || dialog.getOptionPanel()==null)return;
        var person=dialog.getInteractionTarget().getActivePerson();
        if(person==null || person.getId()==null || person.getId().isBlank())return;
        var available=new ArrayList<String>();
        for(var a:Action.values()) if(offers(a,dialog)
                && (dialog.getOptionPanel().hasOption(a.initial) || dialog.getOptionPanel().hasOption(a.option)))available.add(a.name());
        if(available.isEmpty())return;
        body.put("accordPerson",person.getId());body.put("accordOptions",available);
    }
    void contact(String actor,Map<String,Object> body) {
        contacts.remove(actor);
        if(!(body.get("dockMarket") instanceof String market) || !(body.get("accordPerson") instanceof String person)
                || person.length()>160 || !(body.get("accordOptions") instanceof List<?> opts) || opts.size()>Action.values().length)return;
        var selected=EnumSet.noneOf(Action.class);
        for(var a:Action.values())if(opts.contains(a.name()))selected.add(a);
        if(!selected.isEmpty())contacts.put(actor,new Contact(market,person,selected,System.nanoTime()));
    }
    Map<String,Object> state() {
        int mask=(SindrianDiktatHostileActivityFactor.isMadeDeal()?1:0) | (SindrianDiktatHostileActivityFactor.brokeDeal()?2:0)
                | (LuddicChurchHostileActivityFactor.isMadeDeal()?4:0) | (LuddicChurchHostileActivityFactor.brokeDeal()?8:0);
        int tri=(TriTachyonDeal.hasDeal()?1:0) | (TriTachyonDeal.brokeDeal()?2:0) |
                (sector.getPlayerMemoryWithoutUpdate().getBoolean(TriTachyonHostileActivityFactor.COUNTER_RAIDED_TRITACH)?4:0);
        var sizes=(tri&1)==0?List.of(0,0):CrisisTradePartnership.colonySizes(sector);
        String leagueFlags=league.flags();
        var revisions=CareerBoard.table(sector.getPersistentData(),"colonyAccordRevisions");
        long version=Long.parseLong(revisions.getOrDefault("version","0"));
        if(!Integer.toString(mask).equals(revisions.get("mask")) || !Integer.toString(tri).equals(revisions.get("tri"))
                || !leagueFlags.equals(revisions.get("league")) || !sizes.toString().equals(revisions.get("triSizes"))){
            version++;revisions.put("mask",Integer.toString(mask));revisions.put("tri",Integer.toString(tri));revisions.put("version",Long.toString(version));
            revisions.put("league",leagueFlags);
            revisions.put("triSizes",sizes.toString());
        }
        float pather = patherDays(sector);
        return Map.of("mask",mask,"tri",tri,"league",leagueFlags,"version",version,"triSizes",sizes,
                "pather",pather < 0 ? -1 : Math.round(pather * 100f));
    }
    static void mirror(SectorAPI sector,String lease,Map<String,Object> body) {
        if(!(body.get("mask") instanceof Number raw) || raw.longValue()<0 || raw.longValue()>15
                || !(body.get("version") instanceof Number version) || version.longValue()<1)return;
        var seen=CareerBoard.table(sector.getPersistentData(),"receivedColonyAccords");
        if(lease.equals(seen.get("lease")) && version.longValue()<Long.parseLong(seen.getOrDefault("version","0")))return;
        int mask=raw.intValue();
        SindrianDiktatHostileActivityFactor.setMadeDeal((mask&1)!=0);SindrianDiktatHostileActivityFactor.setBrokeDeal((mask&2)!=0);
        LuddicChurchHostileActivityFactor.setMadeDeal((mask&4)!=0);LuddicChurchHostileActivityFactor.setBrokeDeal((mask&8)!=0);
        if(body.get("tri") instanceof Number flags && flags.longValue()>=0 && flags.longValue()<=7){
            int tri=flags.intValue();
            TriTachyonDeal.setHasDeal((tri&1)!=0);TriTachyonDeal.setBrokeDeal((tri&2)!=0);
            sector.getPlayerMemoryWithoutUpdate().set(TriTachyonHostileActivityFactor.COUNTER_RAIDED_TRITACH,(tri&4)!=0);
            CrisisTradePartnership.mirrorAccessibility(sector,(tri&1)!=0,body.get("triSizes"));
        }
        if (body.get("league") instanceof String flags) LeagueMembershipOrders.mirror(sector, flags);
        if (body.get("pather") instanceof Number rawPather) {
            long centidays = rawPather.longValue();
            if (centidays == -1 || centidays > 0 && centidays <= 1_000_000) {
                HA_CMD.setPatherAgreement(true,Math.max(0,centidays)/100f);
                if (centidays > 0) sector.getPlayerMemoryWithoutUpdate().unset(HA_CMD.PATHER_AGREEMENT_PERMANENT);
                seen.put("patherManaged","true");
            } else if (centidays == 0 && seen.remove("patherManaged") != null) HA_CMD.setPatherAgreement(false,0f);
        }
        seen.put("lease",lease);seen.put("version",Long.toString(version.longValue()));
    }
    private static float patherDays(SectorAPI sector) {
        if (sector.getMemoryWithoutUpdate() == null || sector.getPlayerMemoryWithoutUpdate() == null
                || !HA_CMD.playerHasPatherAgreement()) return 0;
        if (HA_CMD.playerPatherAgreementIsPermanent()) return -1;
        float days = HA_CMD.getPlayerPatherAgreementDays();
        if (days <= 0f) days = sector.getMemoryWithoutUpdate().getExpire(HA_CMD.PATHER_AGREEMENT);
        return Math.max(0,days);
    }
    private boolean valid(Action a) {
        if (a.league()) return league.valid(a.name());
        if(a==Action.TRI_TACH)return TriTachyonDeal.get()==null && !TriTachyonDeal.hasDeal() && !TriTachyonDeal.brokeDeal()
                && sector.getPlayerMemoryWithoutUpdate().getBoolean(TriTachyonHostileActivityFactor.COUNTER_RAIDED_TRITACH)
                && !sector.getPlayerFaction().isAtBest(Factions.TRITACHYON,RepLevel.HOSTILE);
        boolean active=a.fuel()?SindrianDiktatFuelDeal.get()!=null && SindrianDiktatHostileActivityFactor.isMadeDeal():
                LuddicChurchImmigrationDeal.get()!=null && LuddicChurchHostileActivityFactor.isMadeDeal();
        if(!a.sign)return active;
        if(active || sector.getPlayerFaction().isAtBest(a.faction,RepLevel.HOSTILE))return false;
        var event=HostileActivityEventIntel.get();if(event==null)return false;
        if(a.fuel()){
            var cause=event.getActivityCause(SindrianDiktatHostileActivityFactor.class,SindrianDiktatStandardActivityCause.class);
            return !SindrianDiktatHostileActivityFactor.brokeDeal() && !SindrianDiktatHostileActivityFactor.isPlayerDefeatedDiktatAttack()
                    && cause instanceof SindrianDiktatStandardActivityCause standard && standard.getProgress()>0;
        }
        var cause=event.getActivityCause(LuddicChurchHostileActivityFactor.class,LuddicChurchStandardActivityCause.class);
        return !LuddicChurchHostileActivityFactor.brokeDeal() && !LuddicChurchHostileActivityFactor.isDefeatedExpedition()
                && cause instanceof LuddicChurchStandardActivityCause standard && standard.getProgress()>0;
    }
    private PersonAPI issuer(Action a,String marketId,String id) {
        MarketAPI market=sector.getEconomy().getMarket(marketId);
        if(market==null || !market.isInEconomy() || market.getPrimaryEntity()==null || market.getCommDirectory()==null
                || !a.faction.equals(market.getFactionId()))return null;
        if (a.league()) return league.issuer(market,id);
        if (!market.getFaction().getCustomBoolean("offersCommissions")) return null;
        for(var person:market.getPeopleCopy()) {
            if(!id.equals(person.getId()) || !PersonalCommissions.isIssuer(market,person))continue;
            var entry=market.getCommDirectory().getEntryForPerson(person);
            if(entry!=null && !entry.isHidden() && entry.getEntryData()==person)return person;
        }
        return null;
    }
    private boolean at(String actor,Action a,Contact c) {
        return c!=null && c.actions().contains(a) && System.nanoTime()-c.time()<5_000_000_000L && dock.test(actor,c.market())
                && issuer(a,c.market(),c.person())!=null && NativeCareerMissions.near(CoopGuestMirrorHandle.current(actor),
                        sector.getEconomy().getMarket(c.market()).getPrimaryEntity()) && valid(a);
    }
    List<CareerBoard.Card> cards(String actor) {
        List<CareerBoard.Card> rows=new ArrayList<>();
        for(var a:Action.values()) {
            var raw=journal.get(a.faction);
            Map<String,Object> prior=raw==null?Map.of():CoopJson.parseObject(raw);
            String status=(String)prior.getOrDefault("status","");
            boolean pending=Set.of("PENDING","APPLYING","PAY","REFUND").contains(status);
            if(a.name().equals(prior.get("action")) && pending) {
                var actions=host.equals(actor) && "PENDING".equals(prior.get("status"))?
                        List.of(new CareerBoard.Choice("approve","批准"),new CareerBoard.Choice("decline","驳回")):List.<CareerBoard.Choice>of();
                String progress = switch (status) {
                    case "PAY" -> "等待本人付款回执";
                    case "REFUND" -> "等待本人退款回执";
                    case "APPLYING" -> "确认原生协议结果";
                    default -> "等待房主裁决";
                };
                rows.add(CareerBoard.Card.of(PREFIX+a.name()+".decision",8,a.title,"这项协议影响房间内的殖民地。",(String)prior.get("actor"),
                        (String)prior.get("market"),progress,prior.get("nonce")+"/"+status,actions));
            } else if(!pending && !host.equals(actor) && at(actor,a,contacts.get(actor))) {
                var contact=contacts.get(actor);
                var choices = a == Action.LEAGUE ? league.choices() : List.of(new CareerBoard.Choice("propose","提交提议"));
                rows.add(CareerBoard.Card.of(PREFIX+a.name(),8,a.title,"通过现场官员提交提议，房主批准后按原生规则生效。",
                        actor,contact.market(),"可提交提议",contact.person()+Objects.toString(prior.get("nonce"),""),choices));
            }
            if (a.name().equals(prior.get("action")) && !pending && (host.equals(actor) || actor.equals(prior.get("actor")))) {
                String result = switch (status) {
                    case "DONE" -> "原生协议结果已确认";
                    case "DECLINED" -> "提议已驳回";
                    case "STALE" -> "现场条件已变化，提议已失效";
                    case "REFUNDED" -> "本人已付款项已退回";
                    case "REVIEW" -> "协议结果待核对";
                    default -> "";
                };
                if (!result.isEmpty()) rows.add(CareerBoard.Card.of(PREFIX+a.name()+".receipt",8,a.title,
                        result,(String)prior.get("actor"),(String)prior.get("market"),result,
                        prior.get("nonce")+"/"+status,List.of()));
            }
        }
        return rows;
    }
    String execute(String actor,CareerBoard.Card card,String choice) {
        if(cards(actor).stream().noneMatch(card::equals) || card.choices().stream().noneMatch(item -> choice.equals(item.id())))return "协议或会面条件已变化";
        Action action=Action.valueOf(card.id().substring(PREFIX.length()).split("\\.")[0]);
        if(choice.equals("propose") || aLeagueProposal(action,choice)) {
            var contact=contacts.get(actor);
            var row = new LinkedHashMap<String,Object>(Map.of("action",action.name(),"market",contact.market(),"person",contact.person(),
                    "actor",actor,"nonce",UUID.randomUUID().toString(),"status","PENDING"));
            if (action == Action.LEAGUE) row.put("terms",choice);
            journal.put(action.faction,json(row));
            return "提议已送交房主";
        }
        if(!host.equals(actor))return "此项须房主裁决";
        var row=CoopJson.parseObject(journal.get(action.faction));
        if(choice.equals("decline"))return status(action,row,"DECLINED","提议已驳回");
        if(!choice.equals("approve") || !valid(action) || issuer(action,(String)row.get("market"),(String)row.get("person"))==null)
            return status(action,row,"STALE","现场条件已变化");
        if (action.league()) {
            league.commit(action.name(),row, journal);
            return "已提交联盟决定，等待原生结果与本人付款回执";
        }
        status(action,row,"APPLYING","正在签发");
        switch(action) {
            case TRI_TACH -> new TriTachyonDeal(null);
            case FUEL -> new SindrianDiktatFuelDeal(null);
            case END_FUEL -> SindrianDiktatFuelDeal.get().endAgreement(SindrianDiktatFuelDeal.AgreementEndingType.BROKEN,null);
            case MIGRATION -> new LuddicChurchImmigrationDeal(null);
            case END_MIGRATION -> LuddicChurchImmigrationDeal.get().endAgreement(LuddicChurchImmigrationDeal.AgreementEndingType.BROKEN,null);
            default -> throw new IllegalStateException("Unexpected colony agreement");
        }
        return reconcile(action,row);
    }
    private String reconcile(Action a,Map<String,Object> row) {
        if(a==Action.TRI_TACH)return TriTachyonDeal.get()!=null && TriTachyonDeal.hasDeal()
                ?status(a,row,"DONE","速子商贸协议已经生效"):status(a,row,"REVIEW","速子协议等待原生确认");
        boolean active=a.fuel()?SindrianDiktatFuelDeal.get()!=null && SindrianDiktatHostileActivityFactor.isMadeDeal():
                LuddicChurchImmigrationDeal.get()!=null && LuddicChurchHostileActivityFactor.isMadeDeal();
        boolean broken=a.fuel()?SindrianDiktatHostileActivityFactor.brokeDeal():LuddicChurchHostileActivityFactor.brokeDeal();
        return (a.sign?active:!active && broken)?status(a,row,"DONE","原生协议结果已确认"):status(a,row,"REVIEW","协议结果待核对");
    }
    void recover() {
        for(String raw:List.copyOf(journal.values())) {
            var row=CoopJson.parseObject(raw);
            var action=Action.valueOf((String)row.get("action"));
            if (action.league()) league.advance(action.name(),row,journal);
            else if("APPLYING".equals(row.get("status")))reconcile(action,row);
        }
    }
    private boolean aLeagueProposal(Action action,String choice) {
        return action == Action.LEAGUE && league.choices().stream().anyMatch(option -> choice.equals(option.id()));
    }
    private String status(Action a,Map<String,Object> row,String value,String text){row.put("status",value);journal.put(a.faction,json(row));return text;}
}
