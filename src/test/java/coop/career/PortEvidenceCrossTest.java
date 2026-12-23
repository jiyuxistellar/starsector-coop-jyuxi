package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.*;
import com.fs.starfarer.api.impl.campaign.missions.AngryVIPTransport;
import com.fs.starfarer.api.impl.campaign.missions.RaidSecretOutpostMission;
import com.fs.starfarer.api.impl.campaign.missions.RuinsDataSwapMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseHubMission;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.*;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class PortEvidenceCrossTest {
    private record Case(String mission, String option, boolean deciv) { }

    @TestFactory Stream<DynamicTest> nativeEvidenceAndPortDeliveries() {
        var cases=List.of(new Case("rdsm","PORT_SALVAGE_DATA",false),new Case("rdsm","PORT_SWAP_RAID",true),
                new Case("rdsm","PORT_SWAP_DISTRACTION",true),new Case("rdsm","legacy-data",false),new Case("rsom","PORT_SWAP_RAID",false),
                new Case("rsom",NativeOutpostBluff.FANCY.choice().id(),false),
                new Case("rsom",NativeOutpostBluff.ACCIDENT.choice().id(),false),
                new Case("rsom",NativeOutpostBluff.BROTHERS.choice().id(),false),
                new Case("rsom","lost-target",false),new Case("rsom","retreated",false),new Case("rsom","expired",false),
                new Case("avipt","PORT_DROPOFF",false),new Case("avipt","expired",false));
        return List.of("A","B","C").stream().flatMap(actor->cases.stream().map(kind->DynamicTest.dynamicTest(actor+" "+kind,()->{
            var prior=Global.getSector();var oldSettings=Global.getSettings();var oldFactory=Global.getFactory();
            try {
                Global.setSettings(ApiProxies.whiteSettings());
                Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
                verify(actor,kind);
            } finally {CoopGuestMirrorHandle.clear();Global.setSector(prior);Global.setSettings(oldSettings);Global.setFactory(oldFactory);}
        })));
    }

    private void verify(String actor,Case kind) throws Exception {
        var port=new MarketRaidContractCrossTest.Port("H",false);
        var save=port.save;
        var loc=proxy(LocationAPI.class,(n,a)->n.equals("getFleets")?List.of():null);
        var point=new Vector2f(50,50);
        var ruinMarket=proxy(MarketAPI.class,(n,a)->null);
        var world=port.world;
        var siteMemory=ApiProxies.memory(new HashMap<>());
        var siteAlive=new AtomicBoolean(true);
        var site=proxy(PlanetAPI.class,(n,a)->switch(n){
            case "isAlive" -> siteAlive.get();case "getId" -> "ruins";case "getLocation" -> point;case "getContainingLocation" -> loc;
            case "hasCondition" -> kind.deciv;case "getMemoryWithoutUpdate" -> siteMemory;case "getMarket" -> ruinMarket;default -> null;
        });
        var fleets=new LinkedHashMap<String,CampaignFleetAPI>();
        for(String seat:List.of("H","A","B","C"))fleets.put(seat,proxy(CampaignFleetAPI.class,(n,a)->switch(n){
            case "isAlive" -> true;case "getLocation" -> point;case "getContainingLocation" -> loc;default -> null;
        }));
        var dockToken=proxy(SectorEntityToken.class,(n,a)->switch(n){
            case "isAlive" -> true;case "getId" -> "issuer";case "getLocation" -> point;case "getContainingLocation" -> loc;
            case "getMemoryWithoutUpdate" -> port.giver;default -> null;
        });
        var issuerPerson = new AtomicReference<com.fs.starfarer.api.characters.PersonAPI>();
        var issuerLocation = new AtomicReference<MarketAPI>();
        boolean[] portOpen = {true};
        var issuer=proxy(MarketAPI.class,(n,a)->switch(n){
            case "getId" -> "issuer";case "isInEconomy" -> portOpen[0];case "getPrimaryEntity" -> dockToken;
            case "getPeopleCopy" -> issuerPerson.get()!=null && "issuer".equals(issuerLocation.get().getId()) ? List.of(issuerPerson.get()) : List.of();
            case "getFaction" -> port.faction;
            case "getMemoryWithoutUpdate" -> port.giver;default -> null;
        });
        var alternate=proxy(MarketAPI.class,(n,a)->switch(n){
            case "getId" -> "alternate";case "isInEconomy" -> true;case "getPrimaryEntity" -> dockToken;
            case "getPeopleCopy" -> issuerPerson.get()!=null && "alternate".equals(issuerLocation.get().getId()) ? List.of(issuerPerson.get()) : List.of();
            case "getFaction" -> port.faction;
            default -> null;
        });
        issuerLocation.set(issuer);
        var person=proxy(com.fs.starfarer.api.characters.PersonAPI.class,(n,a)->switch(n){
            case "getId" -> "source";case "getFaction" -> port.faction;case "getMemoryWithoutUpdate" -> port.giver;
            case "getMarket" -> issuerLocation.get();case "getName","getGender" -> n.equals("getName")?port.issuer().getName():port.issuer().getGender();
            case "getNameString" -> "Original Contact";
            default -> null;
        });
        issuerPerson.set(person);
        var economy=proxy(EconomyAPI.class,(n,a)->switch (n) {
            case "getMarket" -> "issuer".equals(a[0]) ? issuer : "alternate".equals(a[0]) ? alternate : null;
            case "getMarketsCopy" -> List.of(issuer, alternate);
            default -> null;
        });
        var runningIntel=new ArrayList<IntelInfoPlugin>();
        var fixture=coop.career.fixtures.CareerEngineFixture.sector(save,runningIntel);
        var manager=proxy(IntelManagerAPI.class,(name,args)->switch(name) {
            case "getIntel" -> List.copyOf(runningIntel);
            case "hasIntel" -> runningIntel.contains(args[0]);
            case "addIntel" -> { runningIntel.add((IntelInfoPlugin) args[0]); yield null; }
            default -> null;
        });
        var contactSite=proxy(SectorEntityToken.class,(name,args)->switch(name) {
            case "getActivePerson" -> person;
            case "getMarket" -> issuerLocation.get();
            default -> null;
        });
        var dialog=proxy(InteractionDialogAPI.class,(name,args)->name.equals("getInteractionTarget")?contactSite:null);
        var ui=proxy(CampaignUIAPI.class,(name,args)->name.equals("getCurrentInteractionDialog")?dialog:null);
        var people=proxy(com.fs.starfarer.api.characters.ImportantPeopleAPI.class,(name,args)->
                name.equals("getPerson") && person.getId().equals(args[0]) ? person : null);
        var clock=proxy(CampaignClockAPI.class,(name,args)->name.equals("getTimestamp")?100L:null);
        var sector=proxy(SectorAPI.class,(n,a)->switch(n){
            case "getPersistentData" -> save;case "getMemoryWithoutUpdate","getMemory" -> world;
            case "getEntityById" -> "ruins".equals(a[0])?site:null;case "getEconomy" -> economy;
            case "getPlayerFleet" -> fleets.get("H");case "getIntelManager" -> manager;
            case "getListenerManager" -> fixture.getListenerManager();case "getCampaignUI" -> ui;
            case "getImportantPeople" -> people;case "getClock" -> clock;default -> null;
        });
        Global.setSector(sector);
        var m=switch(kind.mission){case "rdsm"->new RuinsDataSwapMission();case "rsom"->new RaidSecretOutpostMission();default -> new AngryVIPTransport();};
        m.setMissionId(kind.mission);
        FourPlayerFieldReviewTest.field(m,"personOverride",person);
        boolean swap=m instanceof RuinsDataSwapMission, outpost=m instanceof RaidSecretOutpostMission;
        Object start=swap?RuinsDataSwapMission.Stage.GO_TO_RUINS:outpost?RaidSecretOutpostMission.Stage.GO_TO_OUTPOST:AngryVIPTransport.Stage.TRANSPORT;
        Object done=swap?RuinsDataSwapMission.Stage.COMPLETED:outpost?RaidSecretOutpostMission.Stage.COMPLETED:AngryVIPTransport.Stage.COMPLETED;
        FourPlayerFieldReviewTest.field(m,"currentStage",start);m.addSuccessStages(done);
        String ref="$"+kind.mission+"_ref";
        world.set(ref,m);port.giver.set(ref,m);
        if(swap || outpost){
            siteMemory.set("$"+kind.mission+"_targetPlanet",true);
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"planet",site);
        }
        if(swap){
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"variation",kind.deciv?RuinsDataSwapMission.Variation.DECIV:RuinsDataSwapMission.Variation.BASIC);
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"target","archive");
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"market",issuer);
            m.connectWithGlobalFlag(start,RuinsDataSwapMission.Stage.RETURN,"$rdsm_gotData");
            m.connectWithGlobalFlag(RuinsDataSwapMission.Stage.RETURN,done,"$rdsm_returnedData");
        } else if(outpost){
            var resource=proxy(CommoditySpecAPI.class,(n,a)->n.equals("getId")?"drugs":null);
            var stock=proxy(CommodityOnMarketAPI.class,(n,a)->n.equals("getCommodity")?resource:null);
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"com",stock);
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"quantity",43);
            m.connectWithGlobalFlag(start,done,"$rsom_raidedOutpost");
            m.setTimeLimit(RaidSecretOutpostMission.Stage.FAILED,RaidSecretOutpostMission.MISSION_DAYS,null);
        } else {
            NativeContactProductionLifecycleTest.field(m.getClass(),m,"destination_market",issuer);
            m.setStageOnMemoryFlag(done,issuer,"$avipt_completed");
            m.setTimeLimit(AngryVIPTransport.Stage.FAILED,75f,null);
        }
        if(!outpost)m.setCreditReward(30000);
        save.put(NativeCareerMissions.REFERENCES,new LinkedHashMap<>(Map.<String,IntelInfoPlugin>of("m",m)));
        Map<String,String> owners=CareerBoard.table(save,"owners");var money=new CareerTransfers(save,"room");
        boolean guestContact = outpost || swap && !"legacy-data".equals(kind.option);
        Map<String,String> docked = new HashMap<>();
        for (var seat : fleets.keySet()) docked.put(seat, "issuer");
        java.util.function.BiPredicate<String,String> atPort = (seat, market) -> !guestContact || market.equals(docked.get(seat));
        var active=new NativePassengerContracts(sector,"H",money,owners,fleets::get,atPort,unused->true,()->1000,()->650);
        if ("legacy-data".equals(kind.option)) {
            FourPlayerFieldReviewTest.field(m, "currentStage", RuinsDataSwapMission.Stage.RETURN);
            assertTrue(active.choices("m",m,"H").isEmpty());
            world.set("$rdsm_gotData",true);
            assertTrue(active.choices("m",m,actor).isEmpty());
            active.choose("m",m,"H","PORT_ADOPT_LEGACY_DATA");
            active.choose("m",m,"H","PORT_ESCROW");
            active.choose("m",m,actor,"PORT_RECEIVE");
            assertEquals(actor,owners.get("m"));
            portOpen[0] = false;
            issuerPerson.set(null);
            active.choose("m",m,"H","PORT_DROPOFF");
            assertEquals(RuinsDataSwapMission.Stage.RETURN,m.getCurrentStage());
            active.choose("m",m,actor,"PORT_DROPOFF");
            assertEquals(RuinsDataSwapMission.Stage.COMPLETED,m.getCurrentStage());
            assertTrue(money.pending("H").isEmpty());
            assertEquals(30000,money.pending(actor).stream().filter(e -> e.kind().equals("CREDITS"))
                    .mapToInt(CareerTransfers.Effect::quantity).sum());
            return;
        }
        if (guestContact) {
            var hub = new BaseMissionHub(person);
            BaseMissionHub.set(person, hub);
            m.setHub(hub);
            m.setCreator(proxy(HubMissionCreator.class, (method, args) -> switch (method) {
                case "getSpecId" -> kind.mission;
                case "getAcceptedTimeoutDuration" -> 120f;
                default -> null;
            }));
            m.setStartingStage(start);
            FourPlayerFieldReviewTest.field(m,"currentStage",null);
            hub.getOfferedMissions().add(m);
            assertSame(m, CareerContactHulls.dialogOffer(dialog, kind.mission));
            var ad = new LinkedHashMap<String,Object>(Map.of("dockMarket", "issuer"));
            CareerContactHulls.advertise(sector, ad);
            var shop = new CareerContactHulls(sector, "H", new CareerOrders(save, money), money,
                    atPort, () -> Map.of("A", "A", "B", "B", "C", "C"));
            fleets.forEach(CoopGuestMirrorHandle::publish);
            String rival = "A".equals(actor) ? "B" : "A";
            shop.observe(actor, ad);
            shop.observe(rival, ad);
            var quote = shop.cards(actor).get(0);
            var rivalQuote = shop.cards(rival).get(0);
            assertEquals(outpost ? "已接下突袭秘密前哨" : "已接下遗迹数据交换", shop.execute(actor, quote, quote.choices().get(0).id()));
            assertFalse(hub.getOfferedMissions().contains(m));
            assertFalse(shop.execute(actor, quote, quote.choices().get(0).id()).startsWith("已接下"));
            assertFalse(shop.execute(rival, rivalQuote, rivalQuote.choices().get(0).id()).startsWith("已接下"));
            assertSame(m, runningIntel.get(0));
            assertEquals(actor, owners.get("m"));
            assertTrue(active.locked("m"));
        } else {
            assertTrue(active.assign("m",m,actor));owners.put("m",actor);
        }
        for(var other:fleets.keySet())if(!other.equals(actor))assertTrue(active.choices("m",m,other).isEmpty());
        if("expired".equals(kind.option)) {
            FourPlayerFieldReviewTest.field(m,"elapsed",outpost ? RaidSecretOutpostMission.MISSION_DAYS+1f : 76f);
            assertTrue(active.choices("m",m,actor).isEmpty());
            active.choose("m",m,actor,outpost ? "PORT_SWAP_RAID" : "PORT_DROPOFF");
            assertEquals(start,m.getCurrentStage());assertTrue(money.pending(actor).isEmpty());
            return;
        }
        if ("lost-target".equals(kind.option) || "retreated".equals(kind.option)) {
            active.choose("m",m,actor,"PORT_SWAP_RAID");
            var permit=money.pending(actor).get(0);
            var restored=new NativePassengerContracts(sector,"H",new CareerTransfers(save,"room"),owners,fleets::get,
                    atPort,unused->true,()->1100,()->650);
            if ("retreated".equals(kind.option)) {
                money.acknowledge(actor,permit.id(),"REFUSED");
                restored.resume("m",m);
                restored.choose("m",m,actor,"PORT_SWAP_RAID");
                assertNotEquals(permit.id(),money.pending(actor).get(0).id());
            } else {
                siteAlive.set(false);
                restored.resume("m",m);
                assertTrue(money.pending(actor).stream().anyMatch(effect -> effect.id().equals(permit.id()+".cancel")));
                money.acknowledge(actor,permit.id(),"APPLIED");
                restored.resume("m",m);
                restored.resume("m",m);
                assertTrue(restored.choices("m",m,actor).stream().noneMatch(choice -> choice.id().equals("PORT_SWAP_RAID")));
            }
            assertEquals(start,m.getCurrentStage());
            assertFalse(world.getBoolean("$rsom_raidedOutpost"));
            assertTrue(money.pending(actor).stream().noneMatch(effect -> "COMMODITY".equals(effect.kind())));
            return;
        }
        assertTrue(active.choices("m",m,actor).stream().anyMatch(c->kind.option.equals(c.id())));
        active.choose("m",m,actor,kind.option);
        var fee=money.pending(actor).stream().filter(e->e.id().endsWith(".raid") || e.id().endsWith(".fee")
                || e.id().endsWith(".bluff")).findFirst();
        if(fee.isPresent()){
            assertEquals(start,m.getCurrentStage());
            var reloaded=new NativePassengerContracts(sector,"H",new CareerTransfers(save,"room"),owners,fleets::get,
                    atPort,unused->true,()->1001,()->650);
            money.acknowledge("H",fee.get().id(),"APPLIED");reloaded.resume("m",m);assertEquals(start,m.getCurrentStage());
            money.acknowledge(actor,fee.get().id(),"APPLIED");reloaded.resume("m",m);reloaded.resume("m",m);
        }
        String beneficiary = actor;
        if (guestContact && swap) {
            assertEquals(RuinsDataSwapMission.Stage.RETURN,m.getCurrentStage());
            beneficiary = "A".equals(actor) ? "B" : "A";
            active.choose("m", m, actor, "PORT_ESCROW");
            var restored = new NativePassengerContracts(sector,"H",new CareerTransfers(save,"room"),owners,fleets::get,
                    atPort,unused->true,()->1100,()->650);
            restored.choose("m", m, beneficiary, "PORT_RECEIVE");
            assertEquals(beneficiary, owners.get("m"));
            issuerLocation.set(alternate);
            restored.choose("m", m, actor, "PORT_DROPOFF");
            restored.choose("m", m, beneficiary, "PORT_DROPOFF");
            assertEquals(RuinsDataSwapMission.Stage.RETURN,m.getCurrentStage());
            docked.put(beneficiary, "alternate");
            restored.choose("m", m, beneficiary, "PORT_DROPOFF");
            restored.choose("m", m, beneficiary, "PORT_DROPOFF");
        } else if(swap){
            assertEquals(RuinsDataSwapMission.Stage.RETURN,m.getCurrentStage());
            active.choose("m",m,actor,"PORT_DROPOFF");
        }
        assertEquals(done,m.getCurrentStage());assertTrue(m.getResult().success);
        active.choose("m",m,actor,kind.option);active.resume("m",m);
        assertEquals(outpost?43:30000,money.pending(beneficiary).stream().filter(e->e.kind().equals(outpost?"COMMODITY":"CREDITS"))
                .mapToInt(CareerTransfers.Effect::quantity).sum());
        if (guestContact && swap) {
            assertEquals(0, m.getResult().reward);
            var recipient = new CareerAssetCheckpointTest.Assets(beneficiary, 2000);
            var originalReward = money.pending(beneficiary).stream().filter(effect -> "CREDITS".equals(effect.kind())).toList();
            assertEquals(1, originalReward.size());
            assertEquals("REFUSED", recipient.transfers.apply(actor, originalReward.get(0), recipient.fleet));
            assertEquals("APPLIED", recipient.transfers.apply(beneficiary, originalReward.get(0), recipient.fleet));
            assertEquals("APPLIED", new CareerTransfers(recipient.save, "local").apply(beneficiary, originalReward.get(0), recipient.fleet));
            assertEquals(32000f, recipient.wallet.get());
        }
        if (outpost) {
            var recipient = new CareerAssetCheckpointTest.Assets(actor, 1000);
            var rewards = money.pending(actor).stream().filter(effect -> "COMMODITY".equals(effect.kind())).toList();
            assertEquals(1,rewards.size());
            var loot = rewards.get(0);
            assertEquals("drugs",loot.item());
            assertEquals("REFUSED",recipient.transfers.apply("H",loot,recipient.fleet));
            assertEquals("APPLIED",recipient.transfers.apply(actor,loot,recipient.fleet));
            assertEquals("APPLIED",new CareerTransfers(recipient.save,"local").apply(actor,loot,recipient.fleet));
            assertEquals(43f,recipient.cargo.getCommodityQuantity("drugs"));
            assertEquals(1000f,recipient.wallet.get());
        }
        var bluff = NativeOutpostBluff.selected(kind.option);
        var flags = money.pending(actor).stream().filter(effect -> NativeOutpostBluff.KIND.equals(effect.kind())).toList();
        if (bluff == null) assertTrue(flags.isEmpty());
        else {
            assertEquals(1, flags.size());assertEquals(bluff.name(), flags.get(0).item());
            var localMemory=ApiProxies.memory(new HashMap<>());
            var character=proxy(CharacterDataAPI.class,(name,args)->name.equals("getMemoryWithoutUpdate")?localMemory:null);
            Global.setSector(proxy(SectorAPI.class,(name,args)->switch (name) {
                case "getPlayerFleet" -> fleets.get(actor);
                case "getCharacterData" -> character;
                default -> null;
            }));
            assertEquals("WAIT",NativeOutpostBluff.apply(flags.get(0),fleets.get("H")));
            assertEquals("APPLIED",NativeOutpostBluff.apply(flags.get(0),fleets.get(actor)));
            assertTrue(localMemory.getBoolean("$heardAboutSkinnyDiego"));
            assertEquals(bluff == NativeOutpostBluff.FANCY,localMemory.getBoolean("$saidSkinnyDiegoBadAndFancy"));
            assertEquals(bluff == NativeOutpostBluff.ACCIDENT,localMemory.getBoolean("$saidSkinnyDiegoUnlucky"));
            assertEquals(bluff == NativeOutpostBluff.BROTHERS,localMemory.getBoolean("$saidSkinnyDiegoBrotherFallout"));
        }
        for(var other:fleets.keySet())if(!other.equals(beneficiary))assertTrue(money.pending(other).isEmpty());
    }
}
