package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.RuleBasedInteractionDialogPluginImpl;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.Commission;
import coop.career.CareerBoard.*;
import coop.compat.CoopNexCommandLedger;
import coop.fleet.CoopGuestMirrorHandle;
import coop.net.CoopJson;
import java.util.*;
import java.util.function.BiPredicate;

public final class PersonalCommissions {
    public static final String BACK = "coopCommissionBack";
    public static final String LOCAL="$coopPersonalCommission";
    static final String SALARY="commission-salary.";
    private static final Set<String> POSTS=Set.of(Ranks.POST_ADMINISTRATOR,Ranks.POST_BASE_COMMANDER,Ranks.POST_STATION_COMMANDER,Ranks.POST_OUTPOST_COMMANDER);
    private final SectorAPI sector;
    private final String host;
    private final CareerTransfers transfers;
    private final BiPredicate<String,MarketAPI> holdsDock;
    private final Map<String,String> contracts,accounts,salaryReceipts;
    PersonalCommissions(SectorAPI sector,String host,CareerTransfers transfers){
        this(sector, host, transfers, (owner, market) -> false);
    }
    PersonalCommissions(SectorAPI sector,String host,CareerTransfers transfers, BiPredicate<String,MarketAPI> holdsDock){
        this.sector=sector;this.host=host;this.transfers=transfers;
        this.holdsDock=holdsDock;
        contracts=CareerBoard.table(sector.getPersistentData(),"commissions");accounts=CareerBoard.table(sector.getPersistentData(),"payroll");
        salaryReceipts=CareerBoard.table(sector.getPersistentData(),"payrollReceipts");
    }
    private static String faction(Map<String,String> contracts,String player){
        var raw=contracts.get(player);return raw==null?"":(String)CoopJson.parseObject(raw).get("faction");
    }
    public static String forPlayer(SectorAPI sector,String player){
        return faction(CareerBoard.table(sector.getPersistentData(),"commissions"),player);
    }
    static String activeContract(SectorAPI sector, String player, String faction) {
        var contracts = CareerBoard.table(sector.getPersistentData(), "commissions");
        var raw = contracts.get(player);
        if (raw == null) return "";
        var row = CoopJson.parseObject(raw);
        Object storedPlayer = row.get("player");
        return faction.equals(row.get("faction")) && (storedPlayer == null || player.equals(storedPlayer))
                && row.get("id") instanceof String id && !id.isBlank() ? id : "";
    }

    private int period(){var c=sector.getClock();return c.getCycle()*12+c.getMonth()-1;}
    private String name(String id){var f=sector.getFaction(id);return f==null?id:f.getDisplayName();}
    static boolean isIssuer(MarketAPI market, PersonAPI person) {
        return person != null && person.getPostId() != null && POSTS.contains(person.getPostId())
                && person.getFaction() != null && market.getFactionId() != null && market.getFactionId().equals(person.getFaction().getId());
    }
    /** A real issuing officer at the current market, including stations and planetary ports. */
    public static boolean isIssuerContact(InteractionDialogAPI dialog) {
        var target = dialog == null ? null : dialog.getInteractionTarget();
        return target != null && !(target instanceof CampaignFleetAPI) && target.getMarket() != null
                && isIssuer(target.getMarket(), target.getActivePerson());
    }
    private boolean issuer(MarketAPI market,String player){
        if(market==null||market.isHidden()||market.getFaction()==null||market.getFaction().isPlayerFaction()
                ||!market.getFaction().getCustomBoolean("offersCommissions")||market.getFaction().getRelToPlayer()==null||
                !market.getFaction().getRelToPlayer().isAtWorst(Commission.COMMISSION_REQ))return false;
        var fleet=CoopGuestMirrorHandle.current(player);
        var site=market.getPrimaryEntity();
        if(fleet==null || site==null || fleet.getContainingLocation()==null || fleet.getContainingLocation()!=site.getContainingLocation())return false;
        // The port can orbit away from the guest's last position while its local dialog is open.
        if(!NativeCareerMissions.near(fleet,site) && !holdsDock.test(player,market))return false;
        for(PersonAPI p:market.getPeopleCopy())if(isIssuer(market,p))return true;
        return false;
    }
    static String cardId(String player) { return "commission." + player; }

    static boolean ownsCard(String player, Card card) {
        return cardId(player).equals(card.id()) && player.equals(card.owner());
    }

    List<Card> cards(String player){
        if(player.equals(host)||sector.getClock()==null)return List.of();
        String f=faction(contracts,player);List<Choice> actions=new ArrayList<>();
        if(f.isEmpty()&&sector.getEconomy()!=null){
            var markets=new LinkedHashMap<String,MarketAPI>();
            for(var m:sector.getEconomy().getMarketsCopy())if(issuer(m,player)) {
                if (holdsDock.test(player,m)) markets.put(m.getFactionId(),m);
                else markets.putIfAbsent(m.getFactionId(),m);
            }
            for(var m:markets.values())
                actions.add(new Choice("SIGN/"+m.getId(),"与"+name(m.getFactionId())+"签约"));
        }else if(!f.isEmpty())actions.add(new Choice("RESIGN","辞去委任"));
        String log=salaryLog(player);
        String details=f.isEmpty()?"未签约":"当前势力 "+name(f);
        if(!log.isEmpty())details+=" · "+log;
        var rows=new ArrayList<Card>();
        rows.add(Card.of(cardId(player),7,"个人势力委任",details,player,f,f.isEmpty()?"可签约":"已签约",
                contracts.getOrDefault(player,"")+":"+period(),actions));
        for (String id:transfers.disputed(player)) {
            String raw=salaryReceipts.get(id);
            if (raw==null) continue;
            var r=CoopJson.parseObject(raw);
            if (!player.equals(r.get("player"))) continue;
            rows.add(Card.of(SALARY+CareerBoard.hash(id),7,"个人委任工资回执",
                    name((String)r.get("faction"))+" · 账期 "+r.get("creditedPeriod")+" · "+r.get("credits")+" 信用点",
                    player,id,"待核对",raw,List.of(new Choice("RECHECK","重读本人这一期的入账回执"))));
        }
        return rows;
    }
    String recheckSalary(String player,Card card,String choice) {
        if (!"RECHECK".equals(choice) || !cards(player).contains(card) || !card.id().equals(SALARY+CareerBoard.hash(card.target())))
            return "工资记录已变化";
        var row=CoopJson.parseObject(salaryReceipts.get(card.target()));
        var effect=new CareerTransfers.Effect(card.target(),player,"CREDITS","","",((Number)row.get("credits")).intValue());
        return transfers.recheck(effect) ? "已复核本人原账期工资" : "原账期付款凭据已变化";
    }

    String execute(String player,Card card,String choice){
        String old=faction(contracts,player);
        if(choice.equals("RESIGN")&&!old.isEmpty()){
            endContract(player, old, "");
            return "已辞职";
        }
        if(!choice.startsWith("SIGN/")||!old.isEmpty())return "签约状态已变化";
        var m=sector.getEconomy().getMarket(choice.substring(5));if(!issuer(m,player))return "此处无法签约";
        long now=sector.getClock().getTimestamp();contracts.put(player,CoopNexCommandLedger.json(Map.of("id",UUID.randomUUID().toString(),
                "faction",m.getFactionId(),"player",player,"started",now,"since",now,"period",period(),"level",level(player))));
        return "委任已生效";
    }
    boolean endAtPatrol(String player, String faction, String expectedContract, String patrol) {
        if (player.equals(host) || sector.getClock() == null || expectedContract.isBlank()
                || !expectedContract.equals(activeContract(sector, player, faction))) return false;
        endContract(player, faction, patrol);
        return true;
    }

    private void endContract(String player, String faction, String patrol) {
        settle(player, faction, true);
        var row = new LinkedHashMap<>(CoopJson.parseObject(contracts.get(player)));
        row.put("player", player);
        row.put("ended", sector.getClock().getTimestamp());
        if (!patrol.isEmpty()) row.put("patrol", patrol);
        CareerBoard.table(sector.getPersistentData(), "commissionHistory").put((String) row.get("id"), CoopNexCommandLedger.json(row));
        contracts.remove(player);
    }

    private int level(String player){
        var fleet=CoopGuestMirrorHandle.current(player);
        return fleet!=null&&fleet.getCommander()!=null&&fleet.getCommander().getStats()!=null?Math.max(1,fleet.getCommander().getStats().getLevel()):1;
    }
    void payroll(){if(sector.getClock()!=null)for(String player:List.copyOf(contracts.keySet()))settle(player,faction(contracts,player),false);}
    private void settle(String player,String faction,boolean resign){
        var row=new LinkedHashMap<>(CoopJson.parseObject(contracts.get(player)));
        int previous=((Number)row.get("period")).intValue(),current=period();
        if(current<previous||current==previous&&!resign)return;
        long since=(Long)row.get("since");int lvl=((Number)row.get("level")).intValue();
        float monthly=Global.getSettings().getFloat("factionCommissionStipendBase")
                +Global.getSettings().getFloat("factionCommissionStipendPerLevel")*lvl;
        float days=sector.getClock().getElapsedDaysSince(since);
        int amount=(int)Math.floor(monthly*Math.max(0,days)/30f);
        if(amount>0){
            String key=row.get("id")+".salary."+previous+"."+current+(resign?".end":"");
            transfers.queue(new CareerTransfers.Effect(key,player,"CREDITS","","",amount));
            salaryReceipts.putIfAbsent(key, CoopNexCommandLedger.json(Map.of("player",player,
                    "contract",row.get("id"), "faction",faction, "creditedPeriod",current, "credits",amount)));
            accounts.put(player,key);
        }
        row.put("since",sector.getClock().getTimestamp());row.put("period",current);
        if(CoopGuestMirrorHandle.current(player)!=null)row.put("level",level(player));contracts.put(player,CoopNexCommandLedger.json(row));
    }
    private String salaryLog(String player) {
        String latest = accounts.getOrDefault(player, "");
        String raw = salaryReceipts.get(latest);
        // Pre-ledger saves stored the previous visible salary message directly.
        if (raw == null) return latest;
        var receipt = CoopJson.parseObject(raw);
        String notice = switch (transfers.status(latest)) {
            case "APPLIED" -> "已入账";
            case "REFUSED", "REVIEW" -> "待人工核对";
            default -> "待入账";
        };
        return name((String) receipt.get("faction")) + " 工资 " + receipt.get("credits") + " 信用点（" + notice + "）";
    }

    public static void awaitSnapshot(SectorAPI sector) {
        projectFaction(sector, "");
    }

    public static String localFaction(SectorAPI sector) {
        var character = sector == null ? null : sector.getCharacterData();
        var memory = character == null ? null : character.getMemoryWithoutUpdate();
        return memory == null ? "" : Objects.toString(memory.getString(LOCAL),"");
    }

    static void project(SectorAPI sector, Card contract) {
        projectFaction(sector, contract.target());
        var ui = sector == null ? null : sector.getCampaignUI();
        var dialog = ui == null ? null : ui.getCurrentInteractionDialog();
        if (!isIssuerContact(dialog) || !(dialog.getPlugin() instanceof RuleBasedInteractionDialogPluginImpl)) return;
        var panel = dialog.getOptionPanel();
        if (panel == null || panel.getOptionDataBeingConfirmed() != null
                || (!panel.hasOption("cutCommLink") && !panel.hasOption("cutCommLinkPolite"))) return;
        boolean employedHere = dialog.getInteractionTarget().getMarket().getFactionId().equals(contract.target());
        if (panel.hasOption(employedHere ? "cmsn_askCommission" : "cmsn_resignCommission"))
            returnToContact(dialog);
    }

    public static void returnToContact(InteractionDialogAPI dialog) {
        if (!(dialog.getPlugin() instanceof RuleBasedInteractionDialogPluginImpl rules)) return;
        var panel = dialog.getOptionPanel();
        panel.clearOptions();
        rules.updateMemory();
        rules.fireAll("PopulateOptions");
        if (!panel.hasOption("cutCommLinkPolite") && !panel.hasOption("cutCommLink")) {
            panel.addOption("切断通讯链接", "cutCommLink");
            panel.setShortcut("cutCommLink", 1, false, false, false, true);
        }
    }

    private static void projectFaction(SectorAPI sector, String faction) {
        var character = sector == null ? null : sector.getCharacterData();
        var memory = character == null ? null : character.getMemoryWithoutUpdate();
        if (memory == null) return;
        memory.set(LOCAL, faction);
        if (faction.isEmpty()) memory.unset(MemFlags.FCM_FACTION);
        else memory.set(MemFlags.FCM_FACTION, faction);
    }
}
