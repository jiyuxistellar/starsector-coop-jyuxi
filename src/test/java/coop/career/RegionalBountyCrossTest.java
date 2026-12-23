package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.FleetEventListener;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.campaign.rules.MemKeys;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.characters.ImportantPeopleAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.characters.FullName;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.intel.SystemBountyIntel;
import com.fs.starfarer.api.impl.campaign.intel.bar.PortsideBarData;
import com.fs.starfarer.api.impl.campaign.intel.bar.events.BarEventManager;
import com.fs.starfarer.api.impl.campaign.missions.PirateSystemBounty;
import com.fs.starfarer.api.impl.campaign.missions.hub.BaseMissionHub;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionCreator;
import com.fs.starfarer.api.impl.campaign.missions.hub.HubMissionBarEventWrapper;
import com.fs.starfarer.api.impl.campaign.rulecmd.missions.BarCMD;
import com.fs.starfarer.api.loading.BarEventSpec;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.career.fixtures.CareerEngineFixture;
import coop.campaign.CoopBarAcceptanceWatcher;
import coop.campaign.CoopBarSync;
import coop.campaign.CoopStoryChainGate;
import coop.combat.CoopBattleEntityId;
import coop.fleet.CoopGuestMirrorHandle;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.DynamicTest;
import org.junit.jupiter.api.TestFactory;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.json.JSONObject;
import org.lwjgl.util.vector.Vector2f;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import static org.junit.jupiter.api.Assertions.*;
import static coop.testing.ApiProxies.proxy;

class RegionalBountyCrossTest {
    @ParameterizedTest @ValueSource(booleans = {true, false})
    void originalPirateBountySettlesTwoOpenBattlesForTheirOwnKillers(boolean delegatedFinishesFirst) throws Exception {
        var settings = Global.getSettings();
        var factory = Global.getFactory();
        var sector = Global.getSector();
        try {
            Global.setFactory(CareerEngineFixture.factory());
            var spec=new BarEventSpec(new JSONObject().put("bar event id","psb").put("plugin","test"));
            Global.setSettings(proxy(SettingsAPI.class, (name, args) -> switch (name) {
                case "getFloat" -> switch((String)args[0]) {
                    case "commRelayRangeAroundSystem" -> 1f;
                    case "unitsPerLightYear" -> 2000f;
                    default -> 5f;
                };
                case "getUnitsPerLightYear" -> 2000f;
                case "getAllBarEventSpecs" -> List.of();
                case "getBarEventSpec" -> spec;
                default -> null;
            }));
            var world = new PirateBountyFixture(delegatedFinishesFirst);
            var home = world.fight("native-home", victim("frigate", HullSize.FRIGATE, 10),
                    victim("destroyer", HullSize.DESTROYER, 26), victim("survivor", HullSize.CRUISER, 40));
            var guest = world.fight("delegated-guest", victim("capital", HullSize.CAPITAL_SHIP, 90),
                    victim("cruiser", HullSize.CRUISER, 60));
            var outside = world.fight("outside", victim("outside-victim", HullSize.CAPITAL_SHIP, 90));
            var before = world.snapshot(guest, world.inside);
            assertTrue(CoopRegionalBounties.quotes(world.sector, guest.enemy, world.inside).isEmpty());
            world.acceptByGuest();
            assertEquals(PirateSystemBounty.Stage.BOUNTY, world.bounty.getCurrentStage());
            assertTrue(world.listeners.contains(world.bounty));

            CoopEncounterRounds.seal(world.save, "before-acceptance", "", "B", "B", Set.of("B"), Set.of(guest.target));
            var capital = guest.original.get(0);
            world.recordDelegated("before-acceptance", "B", guest, before, Map.of(capital.getId(), killer("B")));
            assertTrue(world.transfers().pending("B").isEmpty());
            assertTrue(CoopRegionalBounties.quotes(world.sector, outside.enemy, world.outside).isEmpty());
            CoopEncounterRounds.seal(world.save, "outside", "", "B", "B", Set.of("B"), Set.of(outside.target));
            world.recordDelegated("outside", "B", outside, world.snapshot(outside, world.outside),
                    Map.of(outside.original.get(0).getId(), killer("B")));
            assertTrue(world.transfers().pending("B").isEmpty());

            assertEquals(1,CoopRegionalBounties.quotes(world.sector,guest.enemy,world.edge).size());
            var frozenGuest = world.snapshot(guest, world.edge);
            CoopEncounterRounds.seal(world.save, "guest-round", "", "B", "B", Set.of("B"), Set.of(guest.target));
            CoopEncounterRounds.seal(world.save, "home-round", "", "H", "H", Set.of("H", "A"), Set.of(home.target));
            var homeProof = CoopEncounterRounds.confirmCasualties(world.save, "home-round", "H", home.target, 4,
                    Set.of("frigate", "destroyer"));
            CoopCommissionBattleRewards.recordRegional(world.sector, homeProof, home.enemy, home.battle,
                    Map.of(home.original.get(0), killer("H"), home.original.get(1), killer("A"),
                            home.original.get(2), killer("A")));
            var ownKills = Map.of(capital.getId(), killer("B"), "cruiser", killer("C"));
            if (delegatedFinishesFirst) world.recordDelegated("guest-round", "B", guest, frozenGuest, ownKills);
            home.survivors.retainAll(List.of(home.original.get(2)));
            CoopCommissionBattleRewards.withNativeRegionalAwards(world.sector, home.battle, () -> {
                CoopCommissionBattleRewards.observeRegionalBattle(home.battle);
                world.bounty.reportBattleOccurred(home.enemy, world.inside, home.battle);
            });
            assertTrue(world.transfers().pending("A").isEmpty());
            if (!delegatedFinishesFirst) world.recordDelegated("guest-round", "B", guest, frozenGuest, ownKills);
            CoopEncounterRounds.settleCasualtyReturn(world.save, "home-round", "H", home.target);

            var frigatePay = world.pay(home.original.get(0), .5f);
            var destroyerPay = world.pay(home.original.get(1), .5f);
            assertTrue(destroyerPay > frigatePay);
            assertEquals(2000 + frigatePay, world.hostWallet.get());
            assertEquals(destroyerPay, world.cash("A"));
            assertEquals(world.pay(capital, 1f), world.cash("B"));
            assertEquals(2, world.standing("A"));
            assertEquals(2, world.standing("B"));
            assertTrue(world.transfers().pending("C").isEmpty());
            assertTrue(world.transfers().pending("H").isEmpty());

            CoopEncounterRounds.settleCasualtyReturn(world.save, "home-round", "H", home.target);
            world.recordDelegated("guest-round", "B", guest, frozenGuest, ownKills);
            assertEquals(destroyerPay, world.cash("A"));
            assertEquals(world.pay(capital, 1f), world.cash("B"));
            assertEquals(2000 + frigatePay, world.hostWallet.get());

            var expiring = world.snapshot(guest, world.inside);
            world.bounty.setCurrentStage(PirateSystemBounty.Stage.DONE, null, null);
            assertTrue(world.listeners.isEmpty());
            assertTrue(CoopRegionalBounties.quotes(world.sector, guest.enemy, world.inside).isEmpty());
            CoopEncounterRounds.seal(world.save, "expired", "", "B", "B", Set.of("B"), Set.of(guest.target));
            world.recordDelegated("expired", "B", guest, expiring, ownKills);
            assertEquals(world.pay(capital, 1f), world.cash("B"));
        } finally {
            Global.setSettings(settings);
            Global.setFactory(factory);
            Global.setSector(sector);
        }
    }

    static FleetMemberAPI victim(String id, HullSize size, int points) {
        var hull = proxy(ShipHullSpecAPI.class, (name, args) -> name.equals("getHullSize") ? size : null);
        return proxy(FleetMemberAPI.class, (name, args) -> switch (name) {
            case "getId" -> id;
            case "getHullSpec" -> hull;
            case "getFleetPointCost" -> points;
            default -> null;
        });
    }

    static CoopBattleEntityId killer(String seat) {
        return new CoopBattleEntityId(seat, seat + "-ship");
    }

    record BountyFight(String target, CampaignFleetAPI enemy, BattleAPI battle,
                               List<FleetMemberAPI> original, List<FleetMemberAPI> survivors) {}

    static final class PirateBountyFixture {
        private static final int RATE = 600;
        final Map<String, Object> save = new LinkedHashMap<>();
        final MutableValue hostWallet = new MutableValue(2000f);
        final List<FleetEventListener> listeners = new ArrayList<>();
        final FactionAPI pirates;
        final PirateSystemBounty bounty;
        final String title;
        boolean hostile = true;
        final CampaignFleetAPI inside;
        final CampaignFleetAPI edge = proxy(CampaignFleetAPI.class, (n, a) ->
                n.equals("getLocationInHyperspace") ? new Vector2f(2000f, 0) : null);
        final CampaignFleetAPI outside = proxy(CampaignFleetAPI.class, (n, a) ->
                n.equals("getLocationInHyperspace") ? new Vector2f(2001f, 0) : null);
        final SectorAPI sector;
        final InteractionDialogAPI dialog;
        final BaseMissionHub hub;
        final CampaignFleetAPI docked;
        final HubMissionBarEventWrapper event;
        final MemoryAPI worldFlags=ApiProxies.memory(new LinkedHashMap<>());
        final MemoryAPI contactFlags=ApiProxies.memory(new LinkedHashMap<>());
        boolean dialogOpen;

        PirateBountyFixture(boolean fromBar) throws Exception {
            this(fromBar,new PirateSystemBounty(),"psb","pirates","海盗星系赏金");
        }

        PirateBountyFixture(boolean fromBar, PirateSystemBounty bounty, String spec, String enemyId, String title) throws Exception {
            this.bounty=bounty;
            this.title=title;
            pirates=proxy(FactionAPI.class, (n,a)->switch(n) {
                case "getId" -> enemyId;
                case "isHostileTo" -> hostile;
                default -> null;
            });
            var origin = proxy(MarketAPI.class, (n, a) -> switch (n) {
                case "getId" -> "pirate-bounty-target";
                case "getName" -> "Pirate base";
                case "getFaction" -> pirates;
                case "getLocationInHyperspace" -> new Vector2f();
                case "isInEconomy" -> true;
                default -> null;
            });
            var faction=proxy(FactionAPI.class,(n,a)->n.equals("getId")?"independent":null);
            var location=proxy(LocationAPI.class,(n,a)->null);
            var point=new Vector2f();
            var portRef=new AtomicReference<MarketAPI>();
            var issuer=proxy(PersonAPI.class,(n,a)->switch(n){
                case "getId" -> "stock-pirate-bounty-issuer";
                case "getName" -> new FullName("Stock","Bounty",FullName.Gender.MALE);
                case "getNameString" -> "Stock Bounty";
                case "getGender" -> FullName.Gender.MALE;
                case "getFaction" -> faction;
                case "getMarket" -> portRef.get();
                case "getMemoryWithoutUpdate","getMemory" -> contactFlags;
                default -> null;
            });
            var portFlags=ApiProxies.memory(new LinkedHashMap<>());
            var site=proxy(SectorEntityToken.class,(n,a)->switch(n){
                case "getId" -> "issuer";
                case "getMarket" -> portRef.get();
                case "getActivePerson" -> issuer;
                case "getMemoryWithoutUpdate" -> portFlags;
                case "getContainingLocation" -> location;
                case "getLocation" -> point;
                default -> null;
            });
            var port=proxy(MarketAPI.class,(n,a)->switch(n){
                case "getId" -> "issuer";
                case "getName" -> "Issuer port";
                case "getPrimaryEntity" -> site;
                case "getPeopleCopy" -> List.of(issuer);
                case "getFaction" -> faction;
                case "isInEconomy" -> true;
                default -> null;
            });
            portRef.set(port);
            var economy=proxy(EconomyAPI.class,(n,a)->n.equals("getMarket")
                    ? "issuer".equals(a[0])?port:origin.getId().equals(a[0])?origin:null : null);
            var people=proxy(ImportantPeopleAPI.class,(n,a)->n.equals("getPerson")&&issuer.getId().equals(a[0])?issuer:null);
            docked=proxy(CampaignFleetAPI.class,(n,a)->switch(n){
                case "isAlive" -> true;
                case "getContainingLocation" -> location;
                case "getLocation" -> point;
                default -> null;
            });
            var cargo = proxy(CargoAPI.class, (n, a) -> n.equals("getCredits") ? hostWallet : null);
            inside = proxy(CampaignFleetAPI.class, (n, a) -> switch (n) {
                case "getCargo" -> cargo;
                case "getLocationInHyperspace" -> new Vector2f();
                default -> null;
            });
            var manager = proxy(ListenerManagerAPI.class, (n, a) -> switch (n) {
                case "getListeners" -> a[0] == FleetEventListener.class ? List.copyOf(listeners) : List.of();
                case "addListener" -> { listeners.add((FleetEventListener) a[0]); yield null; }
                case "removeListener" -> { listeners.remove(a[0]); yield null; }
                case "hasListener" -> listeners.contains(a[0]);
                default -> null;
            });
            var intel=new ArrayList<IntelInfoPlugin>();
            var intelManager=proxy(IntelManagerAPI.class,(n,a)->switch(n){
                case "addIntel" -> {intel.add((IntelInfoPlugin)a[0]);yield null;}
                case "hasIntel" -> intel.contains(a[0]);
                case "getIntel" -> a.length==0?List.copyOf(intel):intel.stream().filter(((Class<?>)a[0])::isInstance).toList();
                default -> null;
            });
            var dialogPlugin=proxy(InteractionDialogPlugin.class,(n,a)->n.equals("getMemoryMap")?Map.of(MemKeys.LOCAL,contactFlags):null);
            dialog=proxy(InteractionDialogAPI.class,(n,a)->switch(n){
                case "getInteractionTarget" -> site;
                case "getPlugin" -> dialogPlugin;
                default -> null;
            });
            sector = proxy(SectorAPI.class, (n, a) -> switch (n) {
                case "getPersistentData" -> save;
                case "getMemoryWithoutUpdate" -> worldFlags;
                case "getPlayerFleet" -> inside;
                case "getListenerManager" -> manager;
                case "getIntelManager" -> intelManager;
                case "getCampaignUI" -> proxy(CampaignUIAPI.class, (method, args) -> method.equals("getCurrentInteractionDialog")&&dialogOpen?dialog:null);
                case "getImportantPeople" -> people;
                case "getEconomy" -> economy;
                case "getFaction" -> enemyId.equals(a[0]) ? pirates : faction;
                default -> null;
            });
            Global.setSector(sector);
            bounty.setMissionId(spec);
            bounty.setStartingStage(PirateSystemBounty.Stage.BOUNTY);
            bounty.setSuccessStage(PirateSystemBounty.Stage.DONE);
            FourPlayerFieldReviewTest.field(bounty,"personOverride",issuer);
            NativeContactProductionLifecycleTest.field(PirateSystemBounty.class,bounty,"market",origin);
            NativeContactProductionLifecycleTest.field(PirateSystemBounty.class,bounty,"enemy",pirates);
            NativeContactProductionLifecycleTest.field(PirateSystemBounty.class,bounty,"baseBounty",RATE);
            contactFlags.set("$missionId",spec);
            contactFlags.set("$"+spec+"_ref",bounty);
            if (fromBar) {
                hub=null;
                new BarEventManager();
                var bar=new PortsideBarData();
                event=new HubMissionBarEventWrapper(spec);
                assertTrue(CoopBarSync.writeEventSeed(event,38919L));
                bar.addEvent(event);
                FourPlayerFieldReviewTest.field(bounty,"isBarEvent",true);
                NativeContactProductionLifecycleTest.field(HubMissionBarEventWrapper.class,event,"mission",bounty);
                portFlags.set("$BarCMD",new BarCMD(){
                    @Override public HubMissionBarEventWrapper getWrapperFor(String id){return spec.equals(id)?event:null;}
                });
            } else {
                event=null;
                hub=new BaseMissionHub(issuer);
                BaseMissionHub.set(issuer,hub);
                bounty.setHub(hub);
                bounty.setCreator(proxy(HubMissionCreator.class,(n,a)->switch(n){
                    case "getSpecId" -> spec;
                    case "getAcceptedTimeoutDuration" -> 50f;
                    default -> null;
                }));
                hub.getOfferedMissions().add(bounty);
            }
        }

        void acceptByGuest() throws Exception {
            String option=event==null?"contact_accept":"contact_acceptBar";
            var scopes=Map.of(MemKeys.LOCAL,contactFlags);
            assertFalse(CoopCareerIntel.barHullCheckout(sector,dialog,scopes,option,false));
            worldFlags.set(CoopStoryChainGate.GUEST_MEMORY_FLAG,true);
            assertTrue(CoopCareerIntel.barHullCheckout(sector,dialog,scopes,option,false));
            worldFlags.unset(CoopStoryChainGate.GUEST_MEMORY_FLAG);

            var ledger=transfers();
            var shop=new CareerContactHulls(sector,"H",new CareerOrders(save,ledger),ledger,
                    (p,m)->"issuer".equals(m),()->Map.of("H","H","A","A","B","B","C","C"));
            var watcher=new CoopBarAcceptanceWatcher();
            watcher.poll();
            var preview=new LinkedHashMap<String,Object>(Map.of("dockMarket","issuer"));
            dialogOpen=true;
            CareerContactHulls.advertise(sector,preview);
            dialogOpen=false;
            CoopGuestMirrorHandle.publish("B",docked);
            try {
                shop.observe("B",preview);
                var offer=shop.cards("B").get(0);
                assertEquals(title,offer.title());
                var choice=offer.choices().get(0).id();
                assertFalse(shop.execute("A",offer,choice).contains("已接下"));
                NativeContactProductionLifecycleTest.field(PirateSystemBounty.class,bounty,"baseBounty",RATE+1);
                assertFalse(shop.execute("B",offer,choice).contains("已接下"));
                assertNull(bounty.getCurrentStage());
                NativeContactProductionLifecycleTest.field(PirateSystemBounty.class,bounty,"baseBounty",RATE);
                assertEquals("已接下"+title,shop.execute("B",offer,choice));
                assertFalse(shop.execute("B",offer,choice).contains("已接下"));
                var id=NativeCareerMissions.savedIdentity(sector,bounty);
                assertNotNull(id);
                assertEquals("B",CareerBoard.table(save,"owners").get(id));
                assertTrue(CoopCareerIntel.roomContactMissionAccepted(sector,bounty));
                if (event!=null) {
                    assertFalse(PortsideBarData.getInstance().getEvents().contains(event));
                    assertTrue(watcher.poll().isEmpty());
                } else assertTrue(hub.getOfferedMissions().isEmpty());
            } finally {
                CoopGuestMirrorHandle.clearIfSame("B",docked);
            }
        }

        BountyFight fight(String target, FleetMemberAPI... ships) {
            var original = List.of(ships);
            var survivors = new ArrayList<>(original);
            var roster = proxy(FleetDataAPI.class, (n, a) -> switch (n) {
                case "getSnapshot" -> new ArrayList<>(original);
                case "getMembersListCopy" -> List.copyOf(survivors);
                default -> null;
            });
            var enemy = proxy(CampaignFleetAPI.class, (n, a) -> switch (n) {
                case "getId" -> target;
                case "getFleetData" -> roster;
                case "getFaction" -> pirates;
                default -> null;
            });
            var battle = proxy(BattleAPI.class, (n, a) -> switch (n) {
                case "getNonPlayerSideSnapshot" -> List.of(enemy);
                case "getPlayerSideSnapshot" -> List.of(inside);
                case "getPrimary" -> inside;
                case "isPlayerInvolved" -> true;
                case "getPlayerInvolvementFraction" -> .5f;
                default -> null;
            });
            return new BountyFight(target, enemy, battle, original, survivors);
        }

        CoopCommissionBattleRewards.DelegatedRewards snapshot(BountyFight fight, CampaignFleetAPI at) {
            return CoopCommissionBattleRewards.snapshot(sector, fight.enemy, at);
        }

        void recordDelegated(String round, String owner, BountyFight fight, CoopCommissionBattleRewards.DelegatedRewards frozen,
                             Map<String, CoopBattleEntityId> kills) {
            CoopEncounterRounds.confirmCasualties(save, round, owner, fight.target, 5, kills.keySet());
            CoopCommissionBattleRewards.recordDelegated(sector, round, fight.target, frozen, "H", kills);
            CoopEncounterRounds.settleCasualtyReturn(save, round, owner, fight.target);
        }

        CareerTransfers transfers() { return new CareerTransfers(save, "H"); }
        int cash(String seat) {
            return transfers().pending(seat).stream().filter(e -> e.kind().equals("CREDITS")).mapToInt(CareerTransfers.Effect::quantity).sum();
        }
        long standing(String seat) {
            return transfers().pending(seat).stream().filter(e -> e.kind().equals(CoopGuestMilitaryBountyStanding.KIND)).count();
        }
        int pay(FleetMemberAPI ship, float share) {
            return (int) (RATE * Misc.getSizeNum(ship.getHullSpec().getHullSize()) * share);
        }
    }

    @TestFactory Stream<DynamicTest> contactBountyUsesItsOwnIssuerTargetAndTimeLimit() {
        var types=new LinkedHashMap<String,Class<?>>();types.put("psb",PirateSystemBounty.class);
        try { types.put("nex_msb",Class.forName("exerelin.campaign.intel.missions.MilitarySystemBounty")); }
        catch (ClassNotFoundException vanilla) { /* The selected original profile has no Nex API. */ }
        return List.of("A","B","C").stream().flatMap(actor->types.entrySet().stream().map(type->
                DynamicTest.dynamicTest(actor+" "+type.getKey(),()->{
            var oldSettings=Global.getSettings();var oldFactory=Global.getFactory();var oldSector=Global.getSector();
            try {
                Global.setFactory(coop.career.fixtures.CareerEngineFixture.factory());
                Global.setSettings(proxy(SettingsAPI.class,(n,a)->switch(n){case "getFloat"->5f;case "getUnitsPerLightYear"->2000f;default->null;}));
                var port=new MarketRaidContractCrossTest.Port("H",false);
                var bounty=(PirateSystemBounty)type.getValue().getDeclaredConstructor().newInstance();
                bounty.setMissionId(type.getKey());
                FourPlayerFieldReviewTest.field(bounty,"personOverride",port.issuer());
                FourPlayerFieldReviewTest.field(bounty,"currentStage",PirateSystemBounty.Stage.BOUNTY);
                var pirate=proxy(FactionAPI.class,(n,a)->switch(n){case "getId" -> "pirates";case "isHostileTo" -> true;default -> null;});
                var point=new Vector2f();
                var producer=proxy(MarketAPI.class,(n,a)->switch(n){
                    case "getId" -> "regional-contact-target";
                    case "getFaction" -> pirate;
                    case "getLocationInHyperspace" -> new Vector2f();
                    case "isInEconomy" -> true;
                    default -> null;
                });
                NativeContactProductionLifecycleTest.field(PirateSystemBounty.class,bounty,"market",producer);
                NativeContactProductionLifecycleTest.field(PirateSystemBounty.class,bounty,"enemy",pirate);
                NativeContactProductionLifecycleTest.field(PirateSystemBounty.class,bounty,"baseBounty",600);
                var manager=proxy(ListenerManagerAPI.class,(n,a)->n.equals("getListeners") && a[0]==FleetEventListener.class?List.of(bounty):null);
                var economy=proxy(EconomyAPI.class,(n,a)->"getMarket".equals(n) && producer.getId().equals(a[0]) ? producer : null);
                var sector=proxy(SectorAPI.class,(n,a)->switch(n){case "getListenerManager"->manager;case "getPersistentData"->port.save;case "getEconomy"->economy;default->null;});
                Global.setSector(sector);
                var actorFleet=proxy(CampaignFleetAPI.class,(n,a)->n.equals("getLocationInHyperspace")?point:null);
                var target=proxy(CampaignFleetAPI.class,(n,a)->n.equals("getFaction")?pirate:null);
                var other=proxy(CampaignFleetAPI.class,(n,a)->n.equals("getFaction")?port.faction:null);
                assertTrue(CoopRegionalBounties.quotes(sector,other,actorFleet).isEmpty());
                point.set(1_000_000f,0);assertTrue(CoopRegionalBounties.quotes(sector,target,actorFleet).isEmpty());
                point.set(0,0);
                var quote=CoopRegionalBounties.quotes(sector,target,actorFleet);
                assertEquals(1,quote.size());assertEquals(3,quote.get(0).contactTerms().size());
                var save=port.save;
                CoopEncounterRounds.seal(save,"contact-trial","",actor,actor,Set.of("H","A","B","C"),Set.of("enemy"));
                var proof=CoopEncounterRounds.confirmCasualties(save,"contact-trial",actor,"enemy",1,Set.of("destroyed"));
                CoopRegionalBounties.record(save,proof,quote,Map.of("destroyed",new CoopRegionalBounties.Loss(3,75)),
                        Map.of("destroyed",new CoopBattleEntityId(actor,"own")),"");
                CoopEncounterRounds.settleCasualtyReturn(save,"contact-trial",actor,"enemy");
                var pending=new CareerTransfers(save,"room");
                assertEquals(1800,pending.pending(actor).stream().filter(e->e.kind().equals("CREDITS")).mapToInt(CareerTransfers.Effect::quantity).sum());
                assertEquals(2,pending.pending(actor).stream().filter(e->e.kind().equals(CoopGuestMilitaryBountyStanding.KIND)).count());
                for(var otherSeat:List.of("H","A","B","C"))if(!otherSeat.equals(actor))assertTrue(pending.pending(otherSeat).isEmpty());
                bounty.getData(PirateSystemBounty.Stage.BOUNTY).elapsed=PirateSystemBounty.BOUNTY_DAYS;
                assertTrue(CoopRegionalBounties.stillActive(sector,quote).isEmpty());
            }finally{Global.setSettings(oldSettings);Global.setFactory(oldFactory);Global.setSector(oldSector);}
        })));
    }

    @TestFactory Stream<DynamicTest> requireTheNewNativePaymentBeforeMovingCredits() {
        return List.of("A","B","C").stream().flatMap(actor -> List.of("paid","missing","foreign").stream().map(mode ->
                DynamicTest.dynamicTest(actor+" "+mode,()->nativePayment(actor,mode))));
    }

    private void nativePayment(String actor,String mode) throws Exception {
        var original=Global.getSector();
        var originalSettings=Global.getSettings();
        Map<String,Object> save=new HashMap<>();
        var local=new MutableValue(2000f);
        var cargo=proxy(CargoAPI.class,(n,a)->n.equals("getCredits")?local:null);
        var host=proxy(CampaignFleetAPI.class,(n,a)->n.equals("getCargo")?cargo:null);
        var fixture=coop.career.fixtures.CareerEngineFixture.sector(save,new ArrayList<>());
        var sector=proxy(SectorAPI.class,(n,a)->switch(n){
            case "getPlayerFleet" -> host;case "getPersistentData" -> save;case "getListenerManager" -> fixture.getListenerManager();default -> null;
        });
        var system=proxy(LocationAPI.class,(n,a)->null);
        var faction=proxy(FactionAPI.class,(n,a)->n.equals("isPlayerFaction")?true:null);
        var market=proxy(MarketAPI.class,(n,a)->switch(n){case "getContainingLocation"->system;case "getFaction"->faction;default->null;});
        try {
            Global.setSector(sector);
            Global.setSettings(coop.testing.ApiProxies.whiteSettings());
            var nativeOffer=new SystemBountyIntel(market,500,false);
            String issuer="native-award";
            save.put("coop.regionalBountyOfferIds.v1",Map.of(nativeOffer,issuer));
            var last=SystemBountyIntel.class.getDeclaredField("latestResult");last.setAccessible(true);
            var quote=new CoopRegionalBounties.Quote(issuer,"pirates","SYSTEM",500f);
            var victim=proxy(FleetMemberAPI.class,(n,a)->n.equals("getId")?"destroyed":null);
            var roster=proxy(FleetDataAPI.class,(n,a)->switch(n){case "getSnapshot"->new ArrayList<>(List.of(victim));case "getMembersListCopy"->List.of();default -> null;});
            var enemy=proxy(CampaignFleetAPI.class,(n,a)->n.equals("getFleetData")?roster:null);
            var battle=proxy(BattleAPI.class,(n,a)->n.equals("getNonPlayerSideSnapshot")?List.of(enemy):null);
            CoopEncounterRounds.seal(save,"test-battle","","H","H",Set.of("H","A","B","C"),Set.of("enemy"));
            var proof=CoopEncounterRounds.confirmCasualties(save,"test-battle","H","enemy",1,Set.of("destroyed"));
            CoopRegionalBountySettlement.reserve(sector,battle,proof,enemy,List.of(quote),Map.of("destroyed",new CoopRegionalBounties.Loss(1,8)),
                    Map.of("destroyed",new CoopBattleEntityId(actor,"owned")));
            var book=new CareerTransfers(save,"room");
            assertTrue(book.pending(actor).isEmpty());
            boolean matching=mode.equals("paid");
            var award=new SystemBountyIntel.SystemBountyResult(500,.5f,null);
            Runnable nativeCallback=()->{
                CoopRegionalBountySettlement.observe(mode.equals("foreign")?proxy(BattleAPI.class,(n,a)->null):battle);
                if (mode.equals("missing")) return;
                try {last.set(nativeOffer,award);}
                catch (IllegalAccessException impossible) {throw new AssertionError(impossible);}
                local.add(500);
            };
            CoopRegionalBountySettlement.run(sector,battle,nativeCallback);
            assertTrue(book.pending(actor).isEmpty());
            CoopEncounterRounds.settleCasualtyReturn(save,"test-battle","H","enemy");
            CoopRegionalBountySettlement.run(sector,battle,()->{});
            assertEquals(mode.equals("missing")?2000:matching?2250:2500,local.get());
            assertEquals(matching?250:0,book.pending(actor).stream().filter(e->e.kind().equals("CREDITS")).mapToInt(CareerTransfers.Effect::quantity).sum());
            for(var other:List.of("H","A","B","C"))if(!other.equals(actor))assertTrue(book.pending(other).isEmpty());
        } finally {Global.setSector(original);Global.setSettings(originalSettings);}
    }

    @TestFactory Stream<DynamicTest> originalVictimsOnlyAfterReturnWithFourPlayers() {
        var seats=List.of("H","A","B","C");
        return seats.stream().flatMap(killer -> List.of("host","delegated").stream().flatMap(mode ->
                List.of("SYSTEM","NEX").stream().map(kind -> DynamicTest.dynamicTest(killer+" "+mode+" "+kind, () -> {
                    Map<String,Object> data=new LinkedHashMap<>();
                    String nativePayee=mode.equals("host")?"H":"";
                    String authority=mode.equals("host")?"H":"A";
                    var quote=new CoopRegionalBounties.Quote("native-offer","pirates",kind,500f);
                    var losses=Map.of("frigate",new CoopRegionalBounties.Loss(1,8),
                            "cruiser",new CoopRegionalBounties.Loss(3,25),"still-alive",new CoopRegionalBounties.Loss(8,70));
                    var kills=Map.of("frigate",new CoopBattleEntityId(killer,"owned-ship"),
                            "cruiser",new CoopBattleEntityId("not-in-battle","outside"),"still-alive",new CoopBattleEntityId(killer,"owned-ship"));
                    CoopEncounterRounds.seal(data,"round1","","A",authority,Set.copyOf(seats),Set.of("hostile"));
                    CoopRegionalBounties.record(data,new CoopEncounterRounds.Casualties("round1",authority,"hostile",1,true,
                            Set.of("frigate")),List.of(quote),losses,kills,nativePayee);
                    var before=new CareerTransfers(data,"root");
                    assertTrue(before.pending(killer).isEmpty());

                    var proof=CoopEncounterRounds.confirmCasualties(data,"round1",authority,"hostile",1,Set.of("frigate","cruiser"));
                    CoopRegionalBounties.record(data,proof,List.of(quote),losses,kills,nativePayee);
                    assertTrue(before.pending(killer).isEmpty());
                    var saveAgain=new LinkedHashMap<>(data);
                    CoopEncounterRounds.settleCasualtyReturn(saveAgain,"round1",authority,"hostile");
                    CoopEncounterRounds.settleCasualtyReturn(saveAgain,"round1",authority,"hostile");
                    var after=new CareerTransfers(saveAgain,"root");
                    var eligible=after.pending(killer);
                    if (nativePayee.equals(killer)) assertTrue(eligible.isEmpty());
                    else {
                        assertEquals(2,eligible.size());
                        assertEquals(500,eligible.stream().filter(e->e.kind().equals("CREDITS")).findFirst().orElseThrow().quantity());
                        assertEquals(9,eligible.stream().filter(e->e.kind().equals(CoopRegionalBounties.STANDING)).findFirst().orElseThrow().quantity());
                    }
                    for (var other:seats) if (!killer.equals(other)) assertTrue(after.pending(other).isEmpty());
                    CoopEncounterRounds.seal(saveAgain,"round2","round1","A",authority,Set.copyOf(seats),Set.of("hostile"));
                    var replay=CoopEncounterRounds.confirmCasualties(saveAgain,"round2",authority,"hostile",2,Set.of("frigate"));
                    CoopRegionalBounties.record(saveAgain,replay,List.of(quote),losses,kills,nativePayee);
                    CoopEncounterRounds.settleCasualtyReturn(saveAgain,"round2",authority,"hostile");
                    assertEquals(eligible,after.pending(killer));
                }))));
    }
}
