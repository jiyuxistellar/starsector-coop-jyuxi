package coop.save;

import com.fs.starfarer.api.FactoryAPI;
import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.CommoditySpecAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.MonthlyReport;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.OfficerDataAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.combat.ShipVariantAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.fleet.FleetMemberStatusAPI;
import com.fs.starfarer.api.fleet.RepairTrackerAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.rulecmd.Nex_MercHire;
import com.fs.starfarer.api.impl.campaign.shared.SharedData;
import com.fs.starfarer.api.loading.VariantSource;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.NexPersonalMercenaries;
import coop.net.CoopJson;
import exerelin.campaign.intel.merc.MercContractIntel;
import exerelin.campaign.intel.merc.MercDataManager;
import exerelin.campaign.intel.merc.MercFleetGenPlugin;
import exerelin.campaign.intel.merc.MercSectorManager;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.awt.Color;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.listenerManager;
import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexMercenaryLifecycleTest {
    private static final String COMPANY="offline-contract";
    private static final int STARTING_WALLET=150_000;
    private static final int LEASE_TERM=180;

    @Test void samePortLeasesKeepTheirOwnRenewalWagesLossAndReturnAfterMachineRestore() throws Exception {
        var beforeSector=Global.getSector();
        var beforeSettings=Global.getSettings();
        var beforeFactory=Global.getFactory();
        var configs=new JSONObject().put("enabledFactions",new JSONArray()).put("disabledFactions",new JSONArray())
                .put("companies",new JSONObject());
        Global.setSettings(proxy(SettingsAPI.class,(key,args) -> switch (key) {
            case "getModManager" -> proxy(com.fs.starfarer.api.ModManagerAPI.class,
                    (name,values) -> name.equals("isModEnabled") && "nexerelin".equals(values[0]));
            case "getMergedJSONForMod" -> configs;
            case "getScriptClassLoader" -> MercFleetGenPlugin.class.getClassLoader();
            case "getColor" -> Color.WHITE;
            case "getString" -> "Mercenary contract";
            case "getSpriteName" -> "mercenary-icon";
            case "getCommoditySpec" -> proxy(CommoditySpecAPI.class,(method,a) -> "getLowerCaseName".equals(method) ? "crew" : null);
            case "doesVariantExist" -> "lease-fit".equals(args[0]);
            case "getFloat" -> switch ((String)args[0]) {
                case "nex_merc_company_contract_period" -> (float)LEASE_TERM;
                case "economyIterPerMonth" -> 4f;
                default -> 0f;
            };
            default -> null;
        }));
        Global.setFactory(proxy(FactoryAPI.class,(key,args) -> "createFleetMember".equals(key) ? vessel("detached",20_000,null) : null));
        var def=new MercDataManager.MercCompanyDef();
        def.id=COMPANY;
        def.factionId=Factions.INDEPENDENT;
        def.name="Offline contract company";
        def.feeUpfront=50_000;
        def.feeMonthly=8_000;
        def.fleetFeeMult=.1f;
        def.noAutofit=true;
        var previous=MercDataManager.companyDefs.put(COMPANY,def);
        float previousRefund=MercDataManager.feeUpfrontRefundMult,previousLoss=MercDataManager.valueDifferencePaymentMult;
        MercDataManager.feeUpfrontRefundMult=.5f;
        MercDataManager.valueDifferencePaymentMult=.8f;
        try {
            var a=new Room("A");
            var b=new Room("B");
            assertEquals(a.market.getId(),b.market.getId());
            a.select();
            var aOffer=a.newOffer();
            assertTrue(a.select("quote"));
            b.select();
            b.local.set("$nex_isAIMRep",false);
            assertTrue(b.select("invalidOffer"));
            assertTrue(b.local.getString("$coop_mercDeclined").contains("代理"));
            assertTrue(b.select("explainOffer"));
            b.local.set("$nex_isAIMRep",true);
            var bOffer=b.newOffer();
            b.credits.set(1);
            assertTrue(b.select("invalidOffer"));
            assertTrue(b.local.getString("$coop_mercDeclined").contains("信用点不足"));
            b.credits.set(STARTING_WALLET);
            b.offers.add(bOffer);
            assertTrue(b.select("invalidOffer"));
            assertTrue(b.local.getString("$coop_mercDeclined").contains("多份"));
            b.offers.remove(bOffer);
            assertFalse(b.select("invalidOffer"));
            assertTrue(NexPersonalMercenaries.dialog(b.sector,"B",b.dialog,a.scopes(),"invalidHire"));
            assertTrue(b.select("quote"));
            assertFalse(b.select("invalidHire"));
            b.hire();
            assertSame(bOffer,MercContractIntel.getOngoing());
            assertEquals(STARTING_WALLET,a.credits.get());
            a.select();
            assertFalse(a.select("invalidHire"));
            a.hire();
            assertSame(aOffer,MercContractIntel.getOngoing());
            assertNotSame(aOffer,bOffer);
            assertNotEquals(a.hiredCaptain.getId(),b.hiredCaptain.getId());
            var fee=54_000;
            assertEquals(STARTING_WALLET-fee,a.credits.get());
            assertEquals(STARTING_WALLET-fee,b.credits.get());
            assertEquals(3,a.members.size());
            assertEquals(3,b.members.size());
            aOffer.reportEconomyTick(0);
            aOffer.reportEconomyTick(1);
            assertEquals(4_000,a.upkeep());
            b.select();
            bOffer.reportEconomyTick(0);
            assertEquals(2_000,b.upkeep());
            b.members.remove(b.lost);
            bOffer.endContractPeriod();
            b.prepareReturn(bOffer);
            var bWire=archive(b);
            a.select();
            aOffer.endContractPeriod();
            a.prepareReturn(aOffer);
            assertTrue(a.select("canRenew"));
            assertFalse(NexPersonalMercenaries.dialog(a.sector,"A",a.dialog,b.scopes(),"renew"));
            assertTrue(a.select("renew"));
            assertFalse(a.select("renew"));
            assertEquals(LEASE_TERM,aOffer.getDaysRemaining());
            assertFalse(aOffer.isContractOver());
            assertSame(aOffer,MercContractIntel.getOngoing());
            assertEquals(STARTING_WALLET-fee,a.credits.get());
            assertEquals(4_000,a.upkeep());
            assertEquals(3,a.members.size());
            var aWire=archive(a);

            var movedA=new Room("A");
            movedA.select();
            movedA.members.add(vessel(a.survivor.getId(),20_000,movedA.hiredCaptain));
            movedA.members.add(vessel(a.lost.getId(),20_000,null));
            movedA.officers.add(movedA.hiredCaptain);
            movedA.credits.set(a.credits.get());
            movedA.copyLease(aWire);
            var ongoingA=MercContractIntel.getOngoing();
            assertEquals(LEASE_TERM,ongoingA.getDaysRemaining());
            assertNotSame(aOffer,ongoingA);
            assertEquals(STARTING_WALLET-fee,movedA.credits.get());
            assertEquals(4_000,movedA.upkeep());
            ongoingA.reportEconomyTick(2);
            assertEquals(6_000,movedA.upkeep());

            var movedB=new Room("B");
            movedB.select();
            movedB.members.add(vessel(b.survivor.getId(),20_000,movedB.hiredCaptain));
            movedB.officers.add(movedB.hiredCaptain);
            movedB.credits.set(b.credits.get());
            SharedData.getData().getCurrentReport().getNode(MonthlyReport.FLEET,"nex_merc_foreign").upkeep=99_000;
            SharedData.getData().getCurrentReport().getNode(MonthlyReport.FLEET,"ordinary-fleet").upkeep=3_000;
            movedB.copyLease(bWire);
            movedB.copyLease(bWire);
            var ongoingB=MercContractIntel.getOngoing();
            assertEquals(1,movedB.listeners.stream().filter(MercContractIntel.class::isInstance).count());
            assertEquals(2,movedB.members.size());
            assertEquals(20_000,ongoingB.getShipValueDiff());
            assertEquals(2_000,movedB.upkeep());
            var leaves=SharedData.getData().getCurrentReport().getNode(MonthlyReport.FLEET).getChildren();
            assertFalse(leaves.containsKey("nex_merc_foreign"));
            assertEquals(3_000,leaves.get("ordinary-fleet").upkeep);
            assertTrue(ongoingB.isContractOver());
            movedB.prepareReturn(ongoingB);
            assertFalse(movedB.select("invalidReturn"));
            assertTrue(movedB.select("reserveReturn"));
            assertFalse(movedB.select("reserveReturn"));
            new com.fs.starfarer.api.impl.campaign.rulecmd.CoopMercenaryCommand().execute(
                    "coopNexMercenaryReturn", movedB.dialog, List.of(new com.fs.starfarer.api.util.Misc.Token(
                            "processPayment",com.fs.starfarer.api.util.Misc.TokenType.LITERAL)),movedB.scopes());
            ongoingB.endEvent(movedB.market.getId());
            assertTrue(movedB.select("confirmReturn"));
            assertTrue(movedB.select("invalidReturn"));
            assertEquals(List.of(movedB.personal),movedB.members);
            assertTrue(movedB.officers.isEmpty());
            assertEquals(STARTING_WALLET-fee+11_000,movedB.credits.get());
            assertEquals(2_000,movedB.upkeep());
            assertFalse(archive(movedB).containsKey("lease"));
            var finalB=new Room("B");
            finalB.select();
            finalB.copyLease(archiveSelected(movedB));
            assertNull(MercContractIntel.getOngoing());
            assertEquals(2_000,finalB.upkeep());
            assertEquals(3,movedA.members.size());
            assertEquals(STARTING_WALLET-fee,movedA.credits.get());
            movedA.select();
            assertEquals(6_000,movedA.upkeep());
            assertSame(ongoingA,MercContractIntel.getOngoing());
        } finally {
            MercDataManager.feeUpfrontRefundMult=previousRefund;
            MercDataManager.valueDifferencePaymentMult=previousLoss;
            if (previous==null) MercDataManager.companyDefs.remove(COMPANY); else MercDataManager.companyDefs.put(COMPANY,previous);
            Global.setSector(beforeSector);
            Global.setSettings(beforeSettings);
            Global.setFactory(beforeFactory);
        }
    }

    @Test void payrollFromAnEndedLeaseRestoresOnlyIntoItsOriginalMonth() throws Exception {
        var beforeSector=Global.getSector();
        var beforeSettings=Global.getSettings();
        var config=new JSONObject().put("enabledFactions",new JSONArray()).put("disabledFactions",new JSONArray())
                .put("companies",new JSONObject());
        Global.setSettings(proxy(SettingsAPI.class,(key,args) -> "getMergedJSONForMod".equals(key) ? config : null));
        try {
            var original=new Room("A");
            original.select();
            SharedData.getData().getCurrentReport().getNode(MonthlyReport.FLEET,"nex_merc_closed").upkeep=1200f;
            var saved=archive(original);
            var sameMonth=new Room("A");
            sameMonth.select();
            sameMonth.copyLease(saved);
            assertEquals(1200f,SharedData.getData().getCurrentReport().getNode(MonthlyReport.FLEET,"nex_merc_closed").upkeep);
            assertNull(MercContractIntel.getOngoing());
            var newMonth=new Room("A");
            newMonth.month++;
            newMonth.select();
            var open=SharedData.getData().getCurrentReport().getNode(MonthlyReport.FLEET,"nex_merc_closed");
            open.upkeep=100f;
            newMonth.copyLease(saved);
            assertEquals(100f,open.upkeep);
        } finally { Global.setSector(beforeSector);Global.setSettings(beforeSettings); }
    }

    private static Map<String,Object> archive(Room room) {
        return CoopJson.parseObject(json(NexMercenaryArchive.capture(room.sector)));
    }

    private static Map<String,Object> archiveSelected(Room room) {
        var before=Global.getSector();
        try { Global.setSector(room.sector);return archive(room); }
        finally { Global.setSector(before); }
    }

    private static final class Room {
        final String actor;
        final Map<String,Object> saved=new LinkedHashMap<>();
        final List<FleetMemberAPI> members=new ArrayList<>();
        final List<PersonAPI> officers=new ArrayList<>();
        final List<Object> installed=new ArrayList<>(), scripts=new ArrayList<>(), listeners=new ArrayList<>();
        final List<MercContractIntel> offers=new ArrayList<>();
        final MemoryAPI port=memory(new LinkedHashMap<>()), player=memory(new LinkedHashMap<>()), local=memory(new LinkedHashMap<>());
        final MutableValue credits=new MutableValue(STARTING_WALLET);
        final LocationAPI system=proxy(LocationAPI.class,(key,args) -> null);
        final FactionAPI faction=proxy(FactionAPI.class,(key,args) -> switch (key) {
            case "getId", "getDisplayName" -> Factions.INDEPENDENT;default -> null;
        });
        final MarketAPI market;
        final PersonAPI hiredCaptain;
        final FleetMemberAPI personal, survivor, lost;
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        int crew=100;
        int month=6;

        Room(String actor) {
            this.actor=actor;
            hiredCaptain=proxy(PersonAPI.class,(key,args) -> switch (key) {
                case "getId" -> actor+"-officer";
                case "getMemoryWithoutUpdate" -> player;
                case "getFaction" -> faction;
                default -> null;
            });
            personal=vessel(actor+"-personal",80_000,null);
            survivor=vessel(actor+"-survivor",20_000,hiredCaptain);
            var defaultCaptain=proxy(PersonAPI.class,(key,args) -> switch (key) {
                case "isDefault" -> true;
                case "getMemoryWithoutUpdate" -> player;
                case "getFaction" -> faction;
                default -> null;
            });
            lost=vessel(actor+"-lost",20_000,defaultCaptain);
            members.add(personal);
            var portRef=new MarketAPI[1];
            var entity=proxy(SectorEntityToken.class,(key,args) -> switch (key) {
                case "getMarket" -> portRef[0];
                case "getLocation" -> new Vector2f();
                case "getContainingLocation" -> system;
                default -> null;
            });
            market=portRef[0]=proxy(MarketAPI.class,(key,args) -> switch (key) {
                case "getId", "getName" -> "same-port";
                case "getSize" -> 5;
                case "isInEconomy" -> true;
                case "getPrimaryEntity" -> entity;
                case "getMemoryWithoutUpdate" -> port;
                case "getFaction" -> faction;
                default -> null;
            });
            var text=proxy(TextPanelAPI.class,(key,args) -> "addPara".equals(key) || "addParagraph".equals(key)
                    ? proxy(LabelAPI.class,(method,unused) -> null) : null);
            dialog=proxy(InteractionDialogAPI.class,(key,args) -> switch (key) {
                case "getInteractionTarget" -> entity;
                case "getTextPanel" -> text;
                default -> null;
            });
            var roster=roster(members,officers);
            var cargo=proxy(CargoAPI.class,(key,args) -> switch (key) {
                case "getCredits" -> credits;
                case "getCrew" -> crew;
                case "addCrew" -> { crew+=(int)args[0];yield null; }
                case "removeCrew" -> { crew-=(int)args[0];yield null; }
                default -> null;
            });
            var fleet=proxy(CampaignFleetAPI.class,(key,args) -> switch (key) {
                case "getFleetData" -> roster;
                case "getCargo" -> cargo;
                case "isAlive" -> true;
                case "getFaction" -> faction;
                case "getContainingLocation" -> system;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
            var economy=proxy(EconomyAPI.class,(key,args) -> switch (key) {
                case "getMarket" -> market.getId().equals(args[0]) ? market : null;
                case "getMarketsCopy" -> List.of(market);
                default -> null;
            });
            var intel=proxy(IntelManagerAPI.class,(key,args) -> switch (key) {
                case "getIntel" -> installed.stream().filter(((Class<?>)args[0])::isInstance).toList();
                case "hasIntel" -> installed.contains(args[0]);
                case "addIntel" -> { installed.add(args[0]);yield null; }
                case "removeIntel" -> { installed.remove(args[0]);yield null; }
                default -> null;
            });
            var clock=proxy(CampaignClockAPI.class,(key,args) -> switch (key) {
                case "getCycle" -> 206;
                case "getMonth" -> month;
                case "getTimestamp" -> 100L;
                case "convertToDays" -> args[0];
                default -> null;
            });
            sector=proxy(SectorAPI.class,(key,args) -> switch (key) {
                case "getPersistentData" -> saved;
                case "getIntelManager" -> intel;
                case "getEconomy" -> economy;
                case "getClock" -> clock;
                case "getPlayerFleet" -> fleet;
                case "getPlayerFaction", "getFaction" -> faction;
                case "getPlayerMemoryWithoutUpdate", "getMemoryWithoutUpdate" -> player;
                case "getCampaignUI" -> proxy(CampaignUIAPI.class,(method,a) -> "getCurrentInteractionDialog".equals(method) ? dialog : null);
                case "getListenerManager" -> listenerManager(listeners);
                case "addScript" -> { scripts.add(args[0]);yield null; }
                case "removeScript" -> { scripts.remove(args[0]);yield null; }
                case "adjustPlayerReputation" -> new ReputationAdjustmentResult(0);
                default -> null;
            });
            port.set(Nex_MercHire.MEM_KEY_HIRES,offers);
            local.set("$nex_mercCompanyId",COMPANY);
            local.set("$nex_isAIMRep",true);
        }

        void select() {
            Global.setSector(sector);
            if (!saved.containsKey(MercSectorManager.DATA_KEY)) new MercSectorManager().init();
        }

        Map<String,MemoryAPI> scopes() { return Map.of(MemKeys.LOCAL,local,MemKeys.PLAYER,player); }
        boolean select(String action) { return NexPersonalMercenaries.dialog(sector,actor,dialog,scopes(),action); }

        MercContractIntel newOffer() throws Exception {
            var nativeOffer=new MercContractIntel(COMPANY);
            nativeOffer.onGameLoad(false);
            var roster=roster(new ArrayList<>(List.of(survivor,lost)),new ArrayList<>(List.of(hiredCaptain)));
            var fleet=proxy(CampaignFleetAPI.class,(key,args) -> switch (key) {
                case "getFleetData" -> roster;
                case "isInflated" -> true;
                default -> null;
            });
            field(nativeOffer,"offeredFleet",fleet);
            field(nativeOffer,"startingShipValue",nativeOffer.calcOfferedFleetValue());
            field(nativeOffer,"seed",(long)actor.charAt(0));
            offers.add(nativeOffer);
            return nativeOffer;
        }

        void hire() { new Nex_MercHire().hire(dialog,market,COMPANY); }
        void copyLease(Map<String,Object> wire) { NexMercenaryArchive.restore(sector,wire,actor,false); }
        float upkeep() { return SharedData.getData().getCurrentReport().getNode(MonthlyReport.FLEET,"nex_merc_"+COMPANY).upkeep; }
        void prepareReturn(MercContractIntel lease) {
            local.set("$nex_mercContract_ref",lease);
            local.set("$nex_mercNetPaymentVal",(long)Math.round(lease.getModifiedFeeUpfront()*.5f)
                    -Math.max(0,Math.round(lease.getShipValueDiff()*.8f)));
        }
    }

    private static FleetDataAPI roster(List<FleetMemberAPI> ships,List<PersonAPI> officers) {
        return proxy(FleetDataAPI.class,(key,args) -> switch (key) {
            case "getMembersListCopy" -> List.copyOf(ships);
            case "getOfficersCopy" -> officers.stream().map(p -> proxy(OfficerDataAPI.class,
                    (method,a) -> "getPerson".equals(method) ? p : null)).toList();
            case "addFleetMember" -> { ships.add((FleetMemberAPI)args[0]);yield null; }
            case "removeFleetMember" -> { ships.remove(args[0]);yield null; }
            case "addOfficer" -> { officers.add((PersonAPI)args[0]);yield null; }
            case "removeOfficer" -> { officers.remove(args[0]);yield null; }
            default -> null;
        });
    }

    private static FleetMemberAPI vessel(String id,float price,PersonAPI assigned) {
        var identity=new AtomicReference<>(id);
        var name=new AtomicReference<>("Lease ship");
        var captain=new AtomicReference<>(assigned);
        var variant=new AtomicReference<>(variant());
        var cr=new MutableValue(.6f);
        var hull=new MutableValue(.85f);
        var status=proxy(FleetMemberStatusAPI.class,(key,args) -> switch (key) {
            case "getHullFraction" -> hull.get();
            case "setHullFraction" -> { hull.set((float)args[args.length-1]);yield null; }
            case "getNumStatuses" -> 1;
            default -> null;
        });
        var repair=proxy(RepairTrackerAPI.class,(key,args) -> switch (key) {
            case "getCR", "getBaseCR" -> cr.get();
            case "getMaxCR" -> .7f;
            case "setCR" -> { cr.set((float)args[0]);yield null; }
            default -> null;
        });
        return proxy(FleetMemberAPI.class,(key,args) -> switch (key) {
            case "getId" -> identity.get();
            case "setId" -> { identity.set((String)args[0]);yield null; }
            case "getShipName" -> name.get();
            case "setShipName" -> { name.set((String)args[0]);yield null; }
            case "getMinCrew" -> 2f;
            case "getCaptain" -> captain.get();
            case "setCaptain" -> { captain.set((PersonAPI)args[0]);yield null; }
            case "getVariant" -> variant.get();
            case "setVariant" -> { variant.set((ShipVariantAPI)args[0]);yield null; }
            case "getHullSpec" -> variant.get().getHullSpec();
            case "getBaseBuyValue" -> price;
            case "getStatus" -> status;
            case "getRepairTracker" -> repair;
            default -> null;
        });
    }

    private static ShipVariantAPI variant() {
        var hull=proxy(ShipHullSpecAPI.class,(key,args) -> "getHullId".equals(key) ? "lease-hull" : null);
        var mods=new LinkedHashSet<String>();
        var builtIns=new LinkedHashSet<String>();
        return proxy(ShipVariantAPI.class,(key,args) -> switch (key) {
            case "getHullVariantId" -> "lease-fit";
            case "getHullSpec" -> hull;
            case "getSource" -> VariantSource.REFIT;
            case "getSMods" -> mods;
            case "getSModdedBuiltIns" -> builtIns;
            case "clone" -> variant();
            default -> null;
        });
    }

    private static void field(MercContractIntel lease,String name,Object value) throws Exception {
        var field=MercContractIntel.class.getDeclaredField(name);
        field.setAccessible(true);
        field.set(lease,value);
    }
}
