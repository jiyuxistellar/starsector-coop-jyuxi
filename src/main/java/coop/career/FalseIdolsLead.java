package coop.career;

import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.LocationAPI;
import com.fs.starfarer.api.campaign.RepLevel;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.intel.bases.LuddicPathBaseIntel;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols;
import com.fs.starfarer.api.impl.campaign.missions.luddic.BornanewFilesFalseIdols.Stage;
import coop.fleet.CoopLocations;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Function;

/** One original trip from Bornanew's pickup to Pond's disposition on Chalcedon. */
final class FalseIdolsLead {
    static final String PREFIX = "VISIT.FIELD.BFFI_LEAD_";
    static final String PICKUP = PREFIX + "PICKUP";
    static final String FLAG = "FALSE_IDOLS_POND_FLAG";
    private static final String HISTORY = "falseIdolsPreviousSedge";
    private static final VarHandle BORNANEW = field("bornanew",PersonAPI.class), MENES = field("menes_yaribay",PersonAPI.class),
            HORUS = field("horus_yaribay",PersonAPI.class), POND = field("ulmus_pond",PersonAPI.class),
            CHALCEDON = field("chalcedon",MarketAPI.class), OLINADU = field("olinadu",MarketAPI.class),
            KAZERON = field("kazeron",MarketAPI.class), STATION = field("patherStation",LuddicPathBaseIntel.class);
    private final SectorAPI sector;
    private final CareerTransfers transfers;
    private final BiPredicate<String,String> docked;
    private final Function<String,CampaignFleetAPI> fleets;
    private final Map<String,Boolean> previousSedge = new HashMap<>();

    FalseIdolsLead(SectorAPI sector,CareerTransfers transfers,BiPredicate<String,String> docked,Function<String,CampaignFleetAPI> fleets) {
        this.sector = sector;
        this.transfers = transfers;
        this.docked = docked;
        this.fleets = fleets;
    }

    private enum Route {
        PICKUP("接原博恩纽登舰，前往欧利纳杜"),
        STEAL("接受梅内斯的宴会邀请，决定和博恩纽调换圣物"),
        BUY("接受梅内斯的宴会邀请，决定以买家身份鉴定圣物"),
        RAID("接受梅内斯的宴会邀请，准备陆战队行动"),
        HORUS("接受梅内斯的宴会邀请，先去找霍鲁斯"),
        KNIGHTS("将庞德交给骑士庇护，以他的线索前往左径站"),
        MENES_KIND("让庞德向梅内斯坦白，愿他获得原谅"),
        MENES_FOOL("让庞德向梅内斯坦白，讥讽梅内斯会原谅他"),
        PATH_BORNANEW("由博恩纽主导审问，留下庞德面对左径"),
        PATH_INSIST("坚持不让骑士庇护庞德，留下他面对左径"),
        SEDGE("查问庞德，按现场结果阻止塞奇并救助博恩纽"),
        RESUME("恢复已经调查出的原左径站坐标");
        final String text;
        Route(String text) { this.text = text; }
        CareerBoard.Choice choice() { return new CareerBoard.Choice(PREFIX + name(),text); }
    }

    private static VarHandle field(String name,Class<?> type) {
        try { return MethodHandles.privateLookupIn(BornanewFilesFalseIdols.class,MethodHandles.lookup())
                .findVarHandle(BornanewFilesFalseIdols.class,name,type); }
        catch (ReflectiveOperationException unavailable) { return null; }
    }

    private static PersonAPI person(BornanewFilesFalseIdols mission,VarHandle field) {
        return field == null ? null : (PersonAPI)field.get(mission);
    }

    private static MarketAPI port(BornanewFilesFalseIdols mission,VarHandle field) {
        return field == null ? null : (MarketAPI)field.get(mission);
    }

    static void write(SectorAPI sector,Map<String,Object> message) {
        if (sector.getPlayerMemoryWithoutUpdate() != null)
            message.put(HISTORY,sector.getPlayerMemoryWithoutUpdate().getBoolean("$shotSedge") ? 1 : 0);
    }

    void observe(String actor,Map<String,Object> message) {
        if (message.get(HISTORY) instanceof Number value && (value.longValue() == 0 || value.longValue() == 1))
            previousSedge.put(actor,value.intValue() == 1);
    }

    static boolean stock(String option) {
        return option != null && (option.startsWith("bffi_onBoardEnd") || option.startsWith("bffi_mmBornDo")
                || option.startsWith("bffi_pondNoSedgeOutro2") || option.equals("bffi_ulmusSedge8")
                || option.equals("BFFI_meetMenesEnd") || option.equals("bffi_ulmusTalkNoSedgeOut4"));
    }

    static boolean prepareHandoff(SectorAPI sector, BornanewFilesFalseIdols mission, String actor) {
        if (mission.getCurrentStage() != Stage.INVESTIGATE_PATHER_STATION) return true;
        var interceptors = CoopLocations.all(sector).stream().filter(Objects::nonNull).map(LocationAPI::getFleets)
                .filter(Objects::nonNull).flatMap(List::stream).filter(Objects::nonNull).filter(fleet -> {
                    var flags = fleet.getMemoryWithoutUpdate();
                    return fleet.isAlive() && !fleet.isDespawning() && flags != null && flags.get("$bffi_ref") == mission
                            && flags.getBoolean("$bffi_patherIntercept");
                }).distinct().limit(2).toList();
        if (interceptors.isEmpty()) return true;
        if (interceptors.size() > 1 || interceptors.get(0).getBattle() != null) return false;
        var fleet = interceptors.get(0);
        String owner = fleet.getMemoryWithoutUpdate().getString(CoopMissionPursuit.OWNER);
        if (owner != null) return CoopMissionPursuit.bindFalseIdols(fleet, owner, mission);
        if (fleet.hasScriptOfClass(CoopMissionPursuit.class)) return true;
        return CoopMissionPursuit.adoptFalseIdols(fleet, actor, mission, sector.getPlayerFleet());
    }

    private boolean exact(PersonAPI person) {
        return person != null && sector.getImportantPeople() != null && sector.getImportantPeople().getPerson(person.getId()) == person;
    }

    private boolean at(String actor,MarketAPI market) {
        var fleet = fleets.apply(actor);
        return fleet != null && fleet.isAlive() && !fleet.isDespawning() && fleet.getBattle() == null && !fleet.isInHyperspaceTransition()
                && market != null && market.isInEconomy() && !market.isHidden() && sector.getEconomy() != null
                && sector.getEconomy().getMarket(market.getId()) == market && docked.test(actor,market.getId())
                && NativeCareerMissions.near(fleet,market.getPrimaryEntity());
    }

    private static CommDirectoryEntryAPI directory(PersonAPI person,MarketAPI market) {
        return person != null && market != null && person.getMarket() == market && market.getCommDirectory() != null
                ? market.getCommDirectory().getEntryForPerson(person.getId()) : null;
    }

    private List<Route> eligible(Object intel,String actor) {
        if (!(intel instanceof BornanewFilesFalseIdols mission) || mission.isEnded() || mission.isEnding() || mission.getResult() != null
                || sector.getMemoryWithoutUpdate().get(FalseIdolsChoices.REF) != mission
                || !(mission.getCurrentStage() instanceof Stage stage)) return List.of();
        var born = person(mission,BORNANEW);
        if (!exact(born)) return List.of();
        if (stage == Stage.PICK_UP_BORNANEW) {
            var callPort = FalseIdolsOpening.boardingPort(sector, mission);
            return at(actor,callPort) || at(actor,born.getMarket()) && directory(born,born.getMarket()) != null
                    ? List.of(Route.PICKUP) : List.of();
        }
        if (stage == Stage.MEET_MENES_YARIBAY) {
            var menes = person(mission,MENES);
            var olinadu = port(mission,OLINADU);
            if (!at(actor,olinadu) || !exact(menes) || directory(menes,olinadu) == null) return List.of();
            var horus = person(mission,HORUS);
            return exact(horus) && directory(horus,port(mission,KAZERON)) != null
                    ? List.of(Route.STEAL,Route.BUY,Route.RAID,Route.HORUS) : List.of(Route.STEAL,Route.BUY,Route.RAID);
        }
        if (stage != Stage.GO_TO_CHALCEDON || !at(actor,port(mission,CHALCEDON)) || !exact(person(mission,POND)) || STATION == null)
            return List.of();
        var flags = sector.getMemoryWithoutUpdate();
        if (flags.getBoolean("$bffi_pondFateKilledBySedge") || STATION.get(mission) != null) return List.of(Route.RESUME);
        if (!previousSedge.containsKey(actor)) return List.of();
        if (Boolean.TRUE.equals(previousSedge.get(actor)))
            return List.of(Route.KNIGHTS,Route.MENES_KIND,Route.MENES_FOOL,Route.PATH_BORNANEW,Route.PATH_INSIST);
        return exact(sector.getImportantPeople().getPerson("sedge")) ? List.of(Route.SEDGE) : List.of();
    }

    List<CareerBoard.Choice> cards(Object intel,String actor) { return eligible(intel,actor).stream().map(Route::choice).toList(); }

    boolean choose(Object intel,String actor,String choice) {
        var route = eligible(intel,actor).stream().filter(row -> row.choice().id().equals(choice)).findFirst().orElse(null);
        if (route == null) return false;
        var mission = (BornanewFilesFalseIdols)intel;
        var flags = sector.getMemoryWithoutUpdate();
        if (route == Route.PICKUP) {
            flags.set("$bffi_goMeetMenesYaribay",true);
            mission.checkStageChangesAndTriggers(null,null);
            if (mission.getCurrentStage() != Stage.MEET_MENES_YARIBAY) return false;
            FalseIdolsOpening.recordBoarding(sector, mission, actor);
            return true;
        }
        if (mission.getCurrentStage() == Stage.MEET_MENES_YARIBAY) {
            flags.unset("$bffi_goMeetMenesYaribay");
            flags.set(switch (route) {
                case STEAL -> "$bffi_intendToSteal";
                case BUY -> "$bffi_intendToBeBuyer";
                case RAID -> "$bffi_intendToRaid";
                default -> "$bffi_intendToTalkHorus";
            },true);
            if (route == Route.HORUS) {
                directory(person(mission,HORUS),port(mission,KAZERON)).setHidden(false);
                flags.set("$bffi_goTalkToHorus",true);
            } else flags.set("$bffi_gotPartyInvite",true);
            mission.checkStageChangesAndTriggers(null,null);
            if (mission.getCurrentStage() != (route == Route.HORUS ? Stage.TALK_TO_HORUS : Stage.ATTEND_A_PARTY)) return false;
            String tx = UUID.randomUUID().toString();
            if (route == Route.RAID) {
                flags.set("$bornanewBadBoy",flags.getInt("$bornanewBadBoy") + 1);
                FalseIdolsChoices.ethos(transfers,tx,actor,"$ethosRuthless",0);
            } else if (route == Route.BUY) {
                FalseIdolsChoices.standing(transfers,tx,actor,person(mission,BORNANEW),Factions.LUDDIC_CHURCH,.02f,RepLevel.COOPERATIVE,0);
            }
            return true;
        }
        if (!(STATION.get(mission) instanceof LuddicPathBaseIntel) && !NativeIndependentStory.call(mission,"spawnPatherBase")) return false;
        if (!(STATION.get(mission) instanceof LuddicPathBaseIntel base) || base.getEntity() == null
                || !base.getEntity().getMemoryWithoutUpdate().getBoolean("$bffi_patherStationTarget")) return false;
        flags.unset("$bffi_followUlmusPond");
        flags.set("$bffi_investigatePatherStation",true);
        mission.checkStageChangesAndTriggers(null,null);
        if (mission.getCurrentStage() != Stage.INVESTIGATE_PATHER_STATION) return false;
        recordPond(mission,actor,route);
        return true;
    }

    private void recordPond(BornanewFilesFalseIdols mission,String actor,Route route) {
        String tx = UUID.randomUUID().toString();
        String flag = switch (route) {
            case KNIGHTS -> "$bffi_pondFateKnights";
            case MENES_KIND, MENES_FOOL -> "$bffi_pondFateMenes";
            case PATH_BORNANEW -> "$bffi_pondFatePath";
            case PATH_INSIST -> "$bffi_pondFatePathInsisted";
            case SEDGE -> "$bffi_playerKilledSedgeAfterPond";
            default -> "";
        };
        if (!flag.isEmpty()) transfers.queue(new CareerTransfers.Effect("false-idols." + tx + ".pond",actor,FLAG,flag,"",1));
        var flags = sector.getMemoryWithoutUpdate();
        if (route == Route.SEDGE) {
            flags.set("$bffi_pondFateKilledBySedge",true);
            flags.set("$bornanewShotDuringBFFI",true);
            flags.set("$bornanewWasShotBySedge",true);
            var sedge = sector.getImportantPeople().getPerson("sedge");
            var entry = directory(sedge,sedge.getMarket());
            if (entry != null) entry.setHidden(true);
        } else if (route == Route.MENES_KIND || route == Route.MENES_FOOL) {
            FalseIdolsChoices.ethos(transfers,tx,actor,"$ethosMercy",0);
            FalseIdolsChoices.ethos(transfers,tx,actor,route == Route.MENES_KIND ? "$ethosIdealistic" : "$ethosCynical",1);
        } else if (route == Route.PATH_BORNANEW) {
            flags.set("$bornanewBadBoy",flags.getInt("$bornanewBadBoy") + 1);
            FalseIdolsChoices.ethos(transfers,tx,actor,"$ethosRuthless",0);
        } else if (route == Route.PATH_INSIST) {
            FalseIdolsChoices.standing(transfers,tx,actor,person(mission,BORNANEW),Factions.LUDDIC_CHURCH,-.01f,RepLevel.SUSPICIOUS,0);
        }
    }

    static boolean validFlag(String id,String item,String payload,int amount) {
        return amount == 1 && payload.isEmpty() && id.matches("false-idols\\.[a-f0-9-]{36}\\.pond")
                && List.of("$bffi_pondFateKnights","$bffi_pondFateMenes","$bffi_pondFatePath","$bffi_pondFatePathInsisted",
                "$bffi_playerKilledSedgeAfterPond").contains(item);
    }

    static String applyFlag(CareerTransfers.Effect effect,CampaignFleetAPI fleet) {
        var sector = com.fs.starfarer.api.Global.getSector();
        if (sector == null || sector.getPlayerFleet() != fleet || sector.getPlayerMemoryWithoutUpdate() == null) return "WAIT";
        var memory = sector.getPlayerMemoryWithoutUpdate();
        memory.set(effect.item(),true);
        if ("$bffi_playerKilledSedgeAfterPond".equals(effect.item())) memory.set("$killedSedge",true);
        return "APPLIED";
    }
}
