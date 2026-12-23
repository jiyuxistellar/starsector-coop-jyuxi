package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;
import com.fs.starfarer.api.campaign.CampaignUIAPI;
import com.fs.starfarer.api.campaign.CargoAPI;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.FleetDataAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.StarSystemAPI;
import com.fs.starfarer.api.campaign.comm.IntelInfoPlugin;
import com.fs.starfarer.api.campaign.comm.IntelManagerAPI;
import com.fs.starfarer.api.campaign.econ.EconomyAPI;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.listeners.FleetEventListener;
import com.fs.starfarer.api.campaign.listeners.ListenerManagerAPI;
import com.fs.starfarer.api.combat.ShipAPI.HullSize;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.intel.SystemBountyIntel;
import com.fs.starfarer.api.impl.campaign.intel.SystemBountyManager;
import com.fs.starfarer.api.impl.campaign.intel.events.CommerceBountyManager;
import com.fs.starfarer.api.util.Misc;
import com.fs.starfarer.api.util.MutableValue;
import coop.campaign.CoopCampaignReplicator;
import coop.combat.CoopBattleEntityId;
import coop.net.CoopConnectionRole;
import coop.net.CoopMessages;
import coop.testing.RecordingNetService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static coop.testing.TestSessions.activeGuestSession;
import static coop.testing.TestSessions.activeHostSession;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RegionalBountyNativeMarketsTest {
    private final SectorAPI previousSector = Global.getSector();
    private final SettingsAPI previousSettings = Global.getSettings();

    @BeforeEach void settings() {
        Global.setSettings(proxy(SettingsAPI.class,(m,a) -> switch (m) {
            case "getFloat" -> switch ((String)a[0]) {
                case "baseSystemBounty" -> 900f;
                case "baseCommerceSystemBounty" -> 350f;
                case "commRelayRangeAroundSystem" -> 1f;
                case "unitsPerLightYear" -> 2000f;
                default -> 0f;
            };
            case "getInt" -> 2;
            case "getUnitsPerLightYear" -> 2000f;
            default -> null;
        }));
    }

    @AfterEach void restore() {
        Global.setSector(previousSector);
        Global.setSettings(previousSettings);
    }

    @Test void normalAndCommerceManagersKeepTwoNativeOffersAndPayTheirOwnConfirmedKills() {
        var world = new World();
        var publicBounty = world.postSystemBounty();
        var commercial = world.postCommerceBounty();
        assertSame(world.issuer.market,publicBounty.getMarket());
        assertSame(world.commerce.market,commercial.getMarket());
        assertSame(world.independent,commercial.getFactionForUIColors());
        assertEquals(List.of(900f,350f),List.of(publicBounty.getBaseBounty(),commercial.getBaseBounty()));

        var frigate = victim("frigate",HullSize.FRIGATE);
        var destroyer = victim("destroyer",HullSize.DESTROYER);
        var survivor = victim("remaining",HullSize.CRUISER);
        var nativeFight = world.fight("normal-fleet",false,frigate,destroyer);
        var delegated = world.fight("delegated-fleet",false,frigate,survivor);
        var trader = world.fight("excluded-trader",true,frigate);
        var edge = world.playerAt(2000f);
        var outside = world.playerAt(2001f);
        assertEquals(List.of(900f,350f),CoopRegionalBounties.quotes(world.sector,delegated.enemy,edge).stream()
                .map(CoopRegionalBounties.Quote::rate).toList());
        assertEquals(List.of(900f),CoopRegionalBounties.quotes(world.sector,trader.enemy,edge).stream()
                .map(CoopRegionalBounties.Quote::rate).toList());
        assertTrue(CoopRegionalBounties.quotes(world.sector,delegated.enemy,outside).isEmpty());
        var guestOffer = CoopCommissionBattleRewards.snapshot(world.sector,delegated.enemy,edge);
        CoopEncounterRounds.seal(world.save,"room-home","","H","H",Set.of("H","A"),Set.of(nativeFight.enemy.getId()));
        CoopEncounterRounds.seal(world.save,"room-guest","","B","B",Set.of("B"),Set.of(delegated.enemy.getId()));
        var proof = CoopEncounterRounds.confirmCasualties(world.save,"room-home","H",nativeFight.enemy.getId(),1,
                Set.of(frigate.getId(),destroyer.getId()));
        CoopCommissionBattleRewards.recordRegional(world.sector,proof,nativeFight.enemy,nativeFight.battle,
                Map.of(frigate,killer("H"),destroyer,killer("A")));
        nativeFight.survivors.clear();
        CoopCommissionBattleRewards.withNativeRegionalAwards(world.sector,nativeFight.battle,() -> {
            CoopCommissionBattleRewards.observeRegionalBattle(nativeFight.battle);
            publicBounty.reportBattleOccurred(nativeFight.enemy,world.host,nativeFight.battle);
            commercial.reportBattleOccurred(nativeFight.enemy,world.host,nativeFight.battle);
        });
        world.finish("room-guest","B",delegated,guestOffer,frigate);
        assertEquals(0,world.cash("A"));
        CoopEncounterRounds.settleCasualtyReturn(world.save,"room-home","H",nativeFight.enemy.getId());
        int destroyerPay = (int)(900 * Misc.getSizeNum(HullSize.DESTROYER) * .5f)
                + (int)(350 * Misc.getSizeNum(HullSize.DESTROYER) * .5f);
        assertEquals(2625f,world.wallet.get());
        assertEquals(destroyerPay,world.cash("A"));
        assertEquals(1250,world.cash("B"));
        assertEquals(2,world.paymentCount("A"));
        assertEquals(2,world.paymentCount("B"));
        assertEquals(0,world.cash("C"));

        delegated.survivors.remove(frigate);
        var outsidePursuit = CoopCommissionBattleRewards.snapshot(world.sector,delegated.enemy,outside);
        CoopEncounterRounds.seal(world.save,"room-chase","room-guest","B","B",Set.of("B"),Set.of(delegated.enemy.getId()));
        world.finish("room-chase","B",delegated,outsidePursuit,survivor);
        assertEquals(1250,world.cash("B"));
        world.finish("room-guest","B",delegated,guestOffer,frigate);
        assertEquals(2,world.paymentCount("B"));

        var stale = CoopRegionalBounties.quotes(world.sector,delegated.enemy,edge);
        world.commerce.owner = world.hegemony;
        assertEquals(List.of(900f),CoopRegionalBounties.stillActive(world.sector,stale).stream()
                .map(CoopRegionalBounties.Quote::rate).toList());
    }

    @Test void guestDropsLegacyListenersAndReconcilesEachOriginalOfferAtItsOwnMarket() {
        var hostWorld = new World();
        var publicBounty = hostWorld.postSystemBounty();
        var commercial = hostWorld.postCommerceBounty();
        var guestWorld = new World();
        guestWorld.postSystemBounty();
        guestWorld.postCommerceBounty();
        assertEquals(2,guestWorld.listeners.size());
        var clock = new AtomicLong(10_000);
        var net = new RecordingNetService(CoopConnectionRole.HOST);
        var host = new CoopCampaignReplicator(net,activeHostSession(),clock::get);
        var guest = new CoopCampaignReplicator(new RecordingNetService(CoopConnectionRole.GUEST),activeGuestSession(),clock::get);
        Global.setSector(hostWorld.sector);
        host.tickHostBountySync();
        var first = net.sent.get(0).withSenderId("host-player");
        Global.setSector(guestWorld.sector);
        guest.handle(first);
        assertTrue(guestWorld.listeners.isEmpty());
        assertFalse(guestWorld.intel.stream().anyMatch(SystemBountyIntel.class::isInstance));
        var displays = guestWorld.regional();
        assertEquals(List.of(guestWorld.issuer.body,guestWorld.commerce.body),displays.stream().map(i -> i.getMapLocation(null)).toList());
        assertEquals(List.of("系统赏金 · Issuer Port","商业赏金 · Commerce Port"),displays.stream().map(CoopRegionalBountyIntel::getName).toList());

        Global.setSector(hostWorld.sector);
        assertTrue(hostWorld.listeners.containsAll(List.of(publicBounty,commercial)));
        hostWorld.commerce.hasCommerce = false;
        hostWorld.small.hasCommerce = false;
        hostWorld.commerceManager.advance(3f);
        assertTrue(commercial.isEnding());
        clock.addAndGet(5_000);
        host.tickHostBountySync();
        Global.setSector(guestWorld.sector);
        guest.handle(net.sent.get(1).withSenderId("host-player"));
        guest.handle(first);
        assertEquals(List.of(displays.get(0)),guestWorld.regional());
        assertEquals(2000f,guestWorld.wallet.get());
    }

    private static CoopBattleEntityId killer(String actor) { return new CoopBattleEntityId(actor,actor+"-ship"); }

    static FleetMemberAPI victim(String id, HullSize size) {
        var spec = proxy(ShipHullSpecAPI.class,(m,a) -> "getHullSize".equals(m) ? size : null);
        return proxy(FleetMemberAPI.class,(m,a) -> switch (m) {
            case "getId" -> id;
            case "getHullSpec" -> spec;
            case "getFleetPointCost" -> 12;
            default -> null;
        });
    }

    record Fight(CampaignFleetAPI enemy, BattleAPI battle, List<FleetMemberAPI> survivors) { }

    static final class World {
        final Map<String,Object> save = new LinkedHashMap<>();
        final Map<String,Object> memory = new LinkedHashMap<>();
        final MutableValue wallet = new MutableValue(2000f);
        final List<IntelInfoPlugin> intel = new ArrayList<>();
        final List<IntelInfoPlugin> queued = new ArrayList<>();
        final List<FleetEventListener> listeners = new ArrayList<>();
        final FactionAPI player = faction(Factions.PLAYER);
        final FactionAPI hegemony = faction(Factions.HEGEMONY);
        final FactionAPI independent = faction(Factions.INDEPENDENT);
        final FactionAPI pirates = faction(Factions.PIRATES);
        final StarSystemAPI system = proxy(StarSystemAPI.class,(m,a) -> switch (m) {
            case "getId" -> "same-system";
            case "getBaseName","getName" -> "Same System";
            case "getFleets" -> List.of();
            default -> null;
        });
        final Port issuer = new Port("issuer","Issuer Port",hegemony,5,false);
        final Port commerce = new Port("commerce","Commerce Port",player,6,true);
        final Port small = new Port("small","Small Colony",player,4,true);
        final CampaignFleetAPI host = playerAt(0f);
        final CommerceBountyManager commerceManager = new CommerceBountyManager();
        final ListenerManagerAPI listenerManager = proxy(ListenerManagerAPI.class,(m,a) -> switch (m) {
            case "getListeners" -> a[0] == FleetEventListener.class ? List.copyOf(listeners) : List.of();
            case "addListener" -> listeners.add((FleetEventListener)a[0]);
            case "removeListener" -> listeners.remove(a[0]);
            default -> null;
        });
        final IntelManagerAPI intelManager = proxy(IntelManagerAPI.class,(m,a) -> switch (m) {
            case "getIntel" -> a == null ? List.copyOf(intel) : intel.stream().filter(((Class<?>)a[0])::isInstance).toList();
            case "getCommQueue" -> List.copyOf(queued);
            case "queueIntel" -> queued.add((IntelInfoPlugin)a[0]);
            case "addIntel" -> { publish((IntelInfoPlugin)a[0]); yield null; }
            case "removeIntel" -> { intel.remove(a[0]); queued.remove(a[0]); yield null; }
            default -> null;
        });
        final CampaignClockAPI nativeClock = proxy(CampaignClockAPI.class,(m,a) -> switch (m) {
            case "convertToDays" -> a[0];
            case "getTimestamp" -> 142L;
            default -> null;
        });
        final EconomyAPI economy = proxy(EconomyAPI.class,(m,a) -> switch (m) {
            case "getMarketsCopy","getMarkets" -> List.of(issuer.market,commerce.market,small.market);
            case "getNumMarkets" -> 3;
            default -> null;
        });
        final SectorAPI sector = proxy(SectorAPI.class,(m,a) -> switch (m) {
            case "getPlayerFleet" -> host;
            case "getEconomy" -> economy;
            case "getClock" -> nativeClock;
            case "getListenerManager" -> listenerManager;
            case "getIntelManager" -> intelManager;
            case "getCampaignUI" -> proxy(CampaignUIAPI.class,(method,args) -> null);
            case "getPersistentData" -> save;
            case "getMemoryWithoutUpdate" -> memory(memory);
            case "getFaction" -> Map.of(Factions.PLAYER,player,Factions.HEGEMONY,hegemony,
                    Factions.INDEPENDENT,independent,Factions.PIRATES,pirates).get(a[0]);
            case "getEntityById" -> List.of(issuer,commerce,small).stream().filter(p -> p.body.getId().equals(a[0]))
                    .map(p -> p.body).findFirst().orElse(null);
            case "adjustPlayerReputation" -> new ReputationAdjustmentResult(0f);
            case "getAllLocations","getStarSystems" -> List.of(system);
            default -> null;
        });

        private static FactionAPI faction(String id) {
            var flags = memory(new LinkedHashMap<>());
            return proxy(FactionAPI.class,(m,a) -> switch (m) {
                case "getId","getDisplayName" -> id;
                case "getMemoryWithoutUpdate" -> flags;
                case "isPlayerFaction" -> Factions.PLAYER.equals(id);
                case "isHostileTo" -> (Factions.HEGEMONY.equals(id) && Factions.PIRATES.equals(a[0] instanceof FactionAPI f ? f.getId() : a[0]))
                        || (Factions.PIRATES.equals(id) && Factions.INDEPENDENT.equals(a[0]));
                default -> null;
            });
        }

        private void publish(IntelInfoPlugin event) {
            queued.remove(event);
            intel.add(event);
            if (event instanceof com.fs.starfarer.api.impl.campaign.intel.BaseIntelPlugin nativeEvent) {
                if (event instanceof SystemBountyIntel system && !system.isCommerceMode()) system.reportMadeVisibleToPlayer();
                nativeEvent.setPlayerVisibleTimestamp(142L);
            }
        }

        SystemBountyIntel postSystemBounty() {
            Global.setSector(sector);
            var manager = new SystemBountyManager();
            manager.addOrResetBounty(issuer.market);
            var bounty = manager.getActive(issuer.market);
            publish(bounty);
            return bounty;
        }

        SystemBountyIntel postCommerceBounty() {
            Global.setSector(sector);
            commerceManager.advance(3f);
            return CommerceBountyManager.getCommerceBounty(system);
        }

        List<CoopRegionalBountyIntel> regional() {
            return intel.stream().filter(CoopRegionalBountyIntel.class::isInstance)
                    .map(CoopRegionalBountyIntel.class::cast).toList();
        }

        CampaignFleetAPI playerAt(float x) {
            var cargo = proxy(CargoAPI.class,(m,a) -> "getCredits".equals(m) ? wallet : null);
            return proxy(CampaignFleetAPI.class,(m,a) -> switch (m) {
                case "getCargo" -> cargo;
                case "getLocationInHyperspace" -> new Vector2f(x,0);
                default -> null;
            });
        }

        Fight fight(String id, boolean trader, FleetMemberAPI... members) {
            var original = List.of(members);
            var survivors = new ArrayList<>(original);
            var flags = memory(new LinkedHashMap<>(Map.of(MemFlags.MEMORY_KEY_TRADE_FLEET,trader)));
            var data = proxy(FleetDataAPI.class,(m,a) -> switch (m) {
                case "getSnapshot" -> new ArrayList<>(original);
                case "getMembersListCopy" -> List.copyOf(survivors);
                default -> null;
            });
            var enemy = proxy(CampaignFleetAPI.class,(m,a) -> switch (m) {
                case "getId" -> id;
                case "getFaction" -> pirates;
                case "getFleetData" -> data;
                case "getMemoryWithoutUpdate" -> flags;
                default -> null;
            });
            var battle = proxy(BattleAPI.class,(m,a) -> switch (m) {
                case "getNonPlayerSideSnapshot" -> List.of(enemy);
                case "getPlayerSideSnapshot" -> List.of(host);
                case "getPrimary" -> host;
                case "getPlayerInvolvementFraction" -> .5f;
                case "isPlayerInvolved" -> true;
                default -> null;
            });
            return new Fight(enemy,battle,survivors);
        }

        void finish(String round, String actor, Fight fight, CoopCommissionBattleRewards.DelegatedRewards observation, FleetMemberAPI loss) {
            var target = fight.enemy.getId();
            CoopEncounterRounds.confirmCasualties(save,round,actor,target,1,Set.of(loss.getId()));
            CoopCommissionBattleRewards.recordDelegated(sector,round,target,observation,"H",Map.of(loss.getId(),killer(actor)));
            CoopEncounterRounds.settleCasualtyReturn(save,round,actor,target);
        }

        int cash(String actor) {
            return new CareerTransfers(save,"H").pending(actor).stream().filter(e -> "CREDITS".equals(e.kind()))
                    .mapToInt(CareerTransfers.Effect::quantity).sum();
        }

        long paymentCount(String actor) {
            return new CareerTransfers(save,"H").pending(actor).stream().filter(e -> "CREDITS".equals(e.kind())).count();
        }

        final class Port {
            FactionAPI owner;
            boolean hasCommerce;
            final SectorEntityToken body;
            final MarketAPI market;

            Port(String id,String name,FactionAPI owner,int size,boolean industry) {
                this.owner = owner;
                this.hasCommerce = industry;
                body = proxy(SectorEntityToken.class,(m,a) -> switch (m) {
                    case "getId" -> id+"-body";
                    case "getContainingLocation" -> system;
                    case "getLocation" -> new Vector2f();
                    default -> null;
                });
                market = proxy(MarketAPI.class,(m,a) -> switch (m) {
                    case "getId" -> id;
                    case "getName" -> name;
                    case "getFaction" -> this.owner;
                    case "getFactionId" -> this.owner.getId();
                    case "getSize" -> size;
                    case "getPrimaryEntity" -> body;
                    case "isInEconomy" -> true;
                    case "getContainingLocation","getStarSystem" -> system;
                    case "getLocationInHyperspace" -> new Vector2f();
                    case "hasIndustry","hasFunctionalIndustry" -> hasCommerce && Industries.COMMERCE.equals(a[0]);
                    default -> null;
                });
            }
        }
    }
}
