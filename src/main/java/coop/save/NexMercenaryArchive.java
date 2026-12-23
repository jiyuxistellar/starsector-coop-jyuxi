package coop.save;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.econ.MonthlyReport;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.CoreScript;
import com.fs.starfarer.api.impl.campaign.ids.Submarkets;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_MercHire;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import coop.campaign.CoopMemberIds;
import coop.campaign.CoopShipDetail;
import coop.campaign.CoopStoredShipDetails;
import exerelin.campaign.intel.merc.MercContractIntel;
import exerelin.campaign.intel.merc.MercDataManager;
import exerelin.campaign.intel.merc.MercFleetGenPlugin;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** A paid native contract is rebound to the recovered fleet without invoking the hiring path. */
public final class NexMercenaryArchive {
    private static final String PENDING="coop.career.mercenaryStorageRestore.v1";
    private static final String ACTIVE="$active", LOST="$lost";
    private static final String WAGE_PREFIX="nex_merc_";
    private static final CoopStoredShipDetails SHIPS=new CoopStoredShipDetails(NexMercenaryArchive.class);

    private NexMercenaryArchive() {}

    private static final class Native {
        static final VarHandle COMPANY=field("companyId",String.class), SEED=field("seed",Long.class),
                START=field("startingShipValue",long.class), DAYS=field("daysRemaining",float.class),
                OVER=field("contractOver",boolean.class), OFFER=field("offeredFleet",com.fs.starfarer.api.campaign.CampaignFleetAPI.class),
                SHIPS=field("ships",List.class), OFFICERS=field("officers",List.class), STORED=field("stored",Map.class);
        private static VarHandle field(String name,Class<?> type) {
            try {return MethodHandles.privateLookupIn(MercContractIntel.class,MethodHandles.lookup())
                    .findVarHandle(MercContractIntel.class,name,type);}
            catch (ReflectiveOperationException unavailable) {throw new ExceptionInInitializerError(unavailable);}
        }
    }

    private static MercContractIntel ongoing(SectorAPI sector) {
        if (sector.getIntelManager()==null) return null;
        return sector.getIntelManager().getIntel(MercContractIntel.class).stream().filter(item->!item.isEnding() && !item.isEnded())
                .map(MercContractIntel.class::cast).findFirst().orElse(null);
    }

    @SuppressWarnings("unchecked")
    private static List<FleetMemberAPI> ships(MercContractIntel intel) {return (List<FleetMemberAPI>)Native.SHIPS.get(intel);}
    @SuppressWarnings("unchecked")
    private static List<PersonAPI> officers(MercContractIntel intel) {return (List<PersonAPI>)Native.OFFICERS.get(intel);}
    @SuppressWarnings("unchecked")
    private static Map<FleetMemberAPI,CargoAPI> stored(MercContractIntel intel) {return (Map<FleetMemberAPI,CargoAPI>)Native.STORED.get(intel);}
    @SuppressWarnings("unchecked")
    private static Map<String,String> pending(SectorAPI sector) {
        var raw=sector.getPersistentData().get(PENDING);
        return raw instanceof Map<?,?> values?(Map<String,String>)values:Map.of();
    }
    private static String text(Object value,int limit) {
        if (!(value instanceof String text) || text.isBlank() || text.length()>limit)
            throw new IllegalArgumentException("佣兵合同中的编号无效");
        return text;
    }

    static Map<String,Object> capture(SectorAPI sector) {
        var memory=sector.getPlayerMemoryWithoutUpdate();
        long debt=memory==null?0:memory.getLong(Nex_MercHire.MEM_KEY_UNPAID);
        var image=new LinkedHashMap<String,Object>();
        var wages=captureWages(sector);
        if (wages!=null) image.put("wages",wages);
        var contract=ongoing(sector);
        if (contract==null || Native.OFFER.get(contract)!=null) {
            if (debt>0 || !image.isEmpty()) image.put("debt",Long.toString(debt));
            return image;
        }
        var data=sector.getPlayerFleet().getFleetData();
        var active=data.getMembersListCopy();
        var currentOfficers=data.getOfficersCopy().stream().map(item->item.getPerson()).toList();
        var inventory=new LinkedHashMap<String,List<String>>();
        for (FleetMemberAPI member:ships(contract)) {
            String address=ACTIVE, refit="";
            if (!active.contains(member)) {
                var cargo=stored(contract).get(member);
                address=pending(sector).get(member.getId());
                if (address==null) address=storageAddress(sector,cargo,member);
                refit=Objects.requireNonNull(SHIPS.captureShipDetail(member),"无法读取租赁舰的原配装").encode();
            }
            if (inventory.putIfAbsent(member.getId(),List.of(address,refit))!=null)
                throw new IllegalStateException("租赁舰编号重复");
        }
        var row=new LinkedHashMap<String,Object>();
        row.put("company",Native.COMPANY.get(contract));
        row.put("seed",Objects.toString(Native.SEED.get(contract),""));
        row.put("starting",Long.toString((long)Native.START.get(contract)));
        row.put("days",Float.toString(contract.getDaysRemaining()));
        row.put("over",Boolean.toString(contract.isContractOver()));
        row.put("ships",inventory);
        row.put("officers",officers(contract).stream().filter(currentOfficers::contains).map(PersonAPI::getId).toList());
        image.put("debt",Long.toString(debt));
        image.put("lease",row);
        return image;
    }

    private record Wages(int cycle,int month,Map<String,Float> expenses) {
        private static Wages read(Object raw) {
            if (raw==null) return null;
            if (!(raw instanceof List<?> row) || row.size()!=3 || !(row.get(2) instanceof Map<?,?> balances) || balances.size()>512)
                throw new IllegalArgumentException("佣兵薪费归档无效");
            var parsed=new LinkedHashMap<String,Float>();
            for (var entry:balances.entrySet()) {
                String id=text(entry.getKey(),160);
                float amount=Float.parseFloat(text(entry.getValue(),32));
                if (!Float.isFinite(amount) || amount<0) throw new IllegalArgumentException("佣兵薪费无效");
                parsed.put(id,amount);
            }
            return new Wages(Integer.parseInt(text(row.get(0),12)),Integer.parseInt(text(row.get(1),12)),parsed);
        }
    }

    private static List<Object> captureWages(SectorAPI sector) {
        var clock=sector.getClock();
        if (clock==null) return null;
        var amounts=new LinkedHashMap<String,String>();
        if (sector.getPersistentData().get(CoreScript.SHARED_DATA_KEY) instanceof SharedData data) {
            var fleet=data.getCurrentReport().getRoot().getChildren().get(MonthlyReport.FLEET);
            if (fleet!=null) fleet.getChildren().forEach((id,node) -> {
                if (id.startsWith(WAGE_PREFIX) && node.upkeep>0 && Float.isFinite(node.upkeep))
                    amounts.put(id.substring(WAGE_PREFIX.length()),Float.toString(node.upkeep));
            });
        }
        return List.of(Integer.toString(clock.getCycle()),Integer.toString(clock.getMonth()),amounts);
    }

    private static void restoreWages(SectorAPI sector,Wages wages) {
        var clock=sector.getClock();
        if (wages==null || sector!=Global.getSector() || clock==null || clock.getCycle()!=wages.cycle() || clock.getMonth()!=wages.month()) return;
        var report=SharedData.getData().getCurrentReport();
        var fleet=report.getRoot().getChildren().get(MonthlyReport.FLEET);
        if (fleet!=null) fleet.getChildren().keySet().removeIf(id -> id.startsWith(WAGE_PREFIX)
                && !wages.expenses().containsKey(id.substring(WAGE_PREFIX.length())));
        wages.expenses().forEach((id,amount) -> {
            var node=report.getNode(MonthlyReport.FLEET,WAGE_PREFIX+id);
            node.upkeep=amount;
            var def=MercDataManager.getDef(id);
            if (def!=null) {
                node.name=String.format(MercContractIntel.getString("reportNode_name"),def.name);
                node.icon=def.getLogo();
            }
        });
    }

    /** Extends the native contract in place. The existing retainer and remaining ships stay with it. */
    public static boolean renewExpired(SectorAPI sector,MercContractIntel contract) {
        if (sector!=Global.getSector() || contract==null || contract!=ongoing(sector) || !contract.isContractOver()
                || Native.OFFER.get(contract)!=null) return false;
        float term=Global.getSettings().getFloat("nex_merc_company_contract_period");
        if (!Float.isFinite(term) || term<=0) return false;
        Native.DAYS.set(contract,term);
        Native.OVER.set(contract,false);
        return true;
    }

    private static String storageAddress(SectorAPI sector,CargoAPI cargo,FleetMemberAPI member) {
        if (cargo==null || cargo.getMothballedShips()==null || !cargo.getMothballedShips().getMembersListCopy().contains(member))
            return LOST;
        if (sector.getEconomy()!=null) for (var market:sector.getEconomy().getMarketsCopy()) {
            if (market.isInEconomy() && storage(sector,market.getId())==cargo) return market.getId();
        }
        throw new IllegalStateException("原仓库的租赁舰仍在，仓库地址无法读取");
    }

    private static CargoAPI storage(SectorAPI sector,String market) {
        var port=sector.getEconomy()==null?null:sector.getEconomy().getMarket(market);
        var locker=port==null || !port.isInEconomy()?null:port.getSubmarket(Submarkets.SUBMARKET_STORAGE);
        return locker==null?null:locker.getCargo();
    }

    static void restore(SectorAPI sector,Object saved,String owner,boolean undo) {
        if (saved!=null && !(saved instanceof Map<?,?>)) throw new IllegalArgumentException("佣兵合同归档无效");
        var image=saved==null?Map.of():(Map<?,?>)saved;
        long debt=image.isEmpty()?0:Long.parseLong(text(image.get("debt"),24));
        if (debt<0) throw new IllegalArgumentException("佣兵欠款无效");
        var wages=Wages.read(image.get("wages"));
        var existing=ongoing(sector);
        if (image.get("lease") instanceof Map<?,?> lease) restoreContract(sector,lease,owner,existing,undo);
        else if (!image.containsKey("lease")) {
            if (existing!=null) detach(sector,existing);
            sector.getPersistentData().remove(PENDING);
        } else throw new IllegalArgumentException("佣兵合同条款无效");
        var memory=Objects.requireNonNull(sector.getPlayerMemoryWithoutUpdate());
        if (debt==0) memory.unset(Nex_MercHire.MEM_KEY_UNPAID);
        else memory.set(Nex_MercHire.MEM_KEY_UNPAID,debt);
        restoreWages(sector,wages);
    }

    private static void restoreContract(SectorAPI sector,Map<?,?> lease,String owner,MercContractIntel existing,boolean undo) {
        String company=text(lease.get("company"),160);
        long seed=Long.parseLong(text(lease.get("seed"),24)), starting=Long.parseLong(text(lease.get("starting"),24));
        float days=Float.parseFloat(text(lease.get("days"),32));
        if (starting<0 || !Float.isFinite(days) || Math.abs(days)>365_000
                || !("true".equals(lease.get("over")) || "false".equals(lease.get("over")))
                || MercDataManager.getDef(company)==null || !(lease.get("ships") instanceof Map<?,?> plan)
                || plan.isEmpty() || plan.size()>512 || !(lease.get("officers") instanceof List<?> roster) || roster.size()>512)
            throw new IllegalArgumentException("佣兵合同条款无效");
        boolean same=existing!=null && company.equals(Native.COMPANY.get(existing)) && Long.valueOf(seed).equals(Native.SEED.get(existing));
        if (existing!=null && !same && !undo) throw new IllegalStateException("现有佣兵合同和归档中的原合同不同");
        var data=sector.getPlayerFleet().getFleetData();
        var fleet=data.getMembersListCopy();
        var officers=new ArrayList<PersonAPI>();
        for (var item:roster) {
            String id=text(item,256);
            var found=data.getOfficersCopy().stream().map(info->info.getPerson()).filter(person->id.equals(person.getId())).toList();
            if (found.size()!=1 || officers.contains(found.get(0))) throw new IllegalStateException("租赁军官与原舰队归档不符");
            officers.add(found.get(0));
        }
        var ships=new ArrayList<FleetMemberAPI>();
        var cargoes=new HashMap<FleetMemberAPI,CargoAPI>();
        var waiting=new LinkedHashMap<String,String>();
        for (var entry:plan.entrySet()) {
            String id=text(entry.getKey(),256);
            if (!(entry.getValue() instanceof List<?> slot) || slot.size()!=2) throw new IllegalArgumentException("租赁舰位置无效");
            String address=text(slot.get(0),200);
            if (ACTIVE.equals(address)) {
                var found=fleet.stream().filter(member->id.equals(member.getId())).toList();
                if (found.size()!=1) throw new IllegalStateException("本人舰队仍缺原租赁舰");
                ships.add(found.get(0));
                continue;
            }
            var detail=CoopShipDetail.decode(text(slot.get(1),100_000));
            if (!id.equals(detail.memberId())) throw new IllegalArgumentException("租赁舰与原配装编号不符");
            var cargo=LOST.equals(address)?null:storage(sector,address);
            var actual=storedShip(cargo,owner,id);
            if (actual==null) {
                actual=SHIPS.rebuildForRecovery(detail,true,false,detail.baseCR());
                if (!LOST.equals(address)) waiting.put(id,address);
            } else cargoes.put(actual,cargo);
            ships.add(actual);
        }
        var contract=same?existing:new MercContractIntel(company);
        Native.SEED.set(contract,Long.valueOf(seed));
        Native.START.set(contract,starting);
        Native.DAYS.set(contract,days);
        Native.OVER.set(contract,"true".equals(lease.get("over")));
        Native.OFFER.set(contract,(Object)null);
        Native.SHIPS.set(contract,ships);
        Native.OFFICERS.set(contract,officers);
        Native.STORED.set(contract,cargoes);
        for (var member:ships) tag(member);
        contract.onGameLoad(false);
        if (!same) {
            if (existing!=null) detach(sector,existing);
            sector.getIntelManager().addIntel(contract,false);
            sector.addScript(contract);
            sector.getListenerManager().addListener(contract);
        }
        if (waiting.isEmpty()) sector.getPersistentData().remove(PENDING);
        else sector.getPersistentData().put(PENDING,waiting);
    }

    private static void tag(FleetMemberAPI member) {
        var buffs=member.getBuffManager();
        if (buffs!=null && buffs.getBuff(MercFleetGenPlugin.MERC_BUFF_ID)==null)
            buffs.addBuffOnlyUpdateStat(new MercFleetGenPlugin.MercBuff());
    }

    private static void detach(SectorAPI sector,MercContractIntel contract) {
        sector.getListenerManager().removeListener(contract);
        sector.removeScript(contract);
        sector.getIntelManager().removeIntel(contract);
    }

    private static FleetMemberAPI storedShip(CargoAPI cargo,String player,String id) {
        if (cargo==null || cargo.getMothballedShips()==null) return null;
        var matches=cargo.getMothballedShips().getMembersListCopy().stream().filter(member->
                CoopMemberIds.matchesLocal(CoopMemberIds.wireId(player,id),member.getId(),player)).toList();
        return matches.size()==1?matches.get(0):null;
    }

    public static boolean resolveStorage(SectorAPI sector,String player) {
        var waiting=pending(sector);
        if (waiting.isEmpty()) return true;
        var current=ongoing(sector);
        if (current==null) return false;
        for (int index=0;index<ships(current).size();index++) {
            var original=ships(current).get(index);
            String address=waiting.get(original.getId());
            if (address==null) continue;
            var cargo=storage(sector,address);
            var actual=storedShip(cargo,player,original.getId());
            if (actual==null) continue;
            tag(actual);
            ships(current).set(index,actual);
            stored(current).put(actual,cargo);
            waiting.remove(original.getId());
        }
        if (waiting.isEmpty()) sector.getPersistentData().remove(PENDING);
        return waiting.isEmpty();
    }
}
