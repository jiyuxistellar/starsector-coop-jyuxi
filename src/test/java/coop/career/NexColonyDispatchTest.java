package coop.career;

import com.fs.starfarer.api.campaign.CommDirectoryAPI;
import com.fs.starfarer.api.campaign.CommDirectoryEntryAPI;
import com.fs.starfarer.api.campaign.PlanetAPI;
import com.fs.starfarer.api.campaign.econ.Industry;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.campaign.econ.SubmarketAPI;
import com.fs.starfarer.api.characters.PersonAPI;
import com.fs.starfarer.api.combat.MutableStat;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import com.fs.starfarer.api.impl.campaign.ids.Industries;
import com.fs.starfarer.api.impl.campaign.ids.Ranks;
import com.fs.starfarer.api.impl.campaign.intel.raid.RaidIntel;
import coop.colony.CoopColonyProvenance;
import exerelin.campaign.ColonyManager;
import exerelin.campaign.intel.colony.ColonyActionStage;
import exerelin.campaign.intel.colony.ColonyExpeditionIntel;
import exerelin.campaign.intel.fleets.OffensiveFleetIntel;
import org.junit.jupiter.api.Test;
import org.lwjgl.util.vector.Vector2f;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static coop.career.NativeContactProductionLifecycleTest.field;
import static coop.testing.ApiProxies.memory;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexColonyDispatchTest {
    @Test void thePayingGuestKeepsTheSameSurveyedPlanetAfterColdReadAndOnlyTheyOwnTheNewColony() throws Exception {
        try (var f = new NexFleetDispatchFixture()) {
            var source=f.port("personal-port",Factions.PLAYER,true);
            var site=new Destination(f,"surveyed");
            var old=site.market;
            var debit=order(f,"A",site);
            assertEquals(-82000,debit.quantity());
            site.reloadConditionMarket();
            f.reload();
            f.book.acknowledge("A",debit.id(),"APPLIED");
            f.dispatches.advance();
            var expedition=f.scripts.stream().filter(ColonyExpeditionIntel.class::isInstance)
                    .map(ColonyExpeditionIntel.class::cast).findFirst().orElseThrow();
            assertSame(source,expedition.getFrom());
            assertSame(site.planet,expedition.getTargetPlanet());
            assertSame(site.market,expedition.getTarget());
            assertNotSame(old,expedition.getTarget());
            assertEquals(450f,f.stock.getFleetRequestStock());
            assertTrue(f.dispatches.cards("B").stream().noneMatch(c -> c.id().contains("order.")));
            expedition.setPlayerVisibleTimestamp(f.time);
            var observer=new NexPublicCampaignIntel(f.sector,"H");
            field(RaidIntel.class,expedition,"currentStage",2);
            observer.refresh();
            var underway=observer.cards("B").get(0);
            assertEquals("正在执行",underway.state());
            assertEquals(site.planet.getId(),underway.target());
            assertTrue(underway.choices().isEmpty());
            assertFalse(site.market.isInEconomy());

            action(expedition).performRaid(null,site.market);
            f.reload();
            f.dispatches.advance();
            assertEquals(ColonyExpeditionIntel.ColonyOutcome.SUCCESS,expedition.getColonyOutcome());
            assertSame(site.market,f.sector.getEconomy().getMarket(site.market.getId()));
            assertEquals(Factions.PLAYER,site.market.getFactionId());
            assertTrue(site.market.isPlayerOwned());
            assertEquals(3,site.market.getSize());
            assertEquals(1,site.spaceportBuilds.get());
            assertEquals("A",CoopColonyProvenance.owner(site.market));
            assertFalse(new NexFleetRequestPorts(f.sector).eligible("B",site.market));
            observer=new NexPublicCampaignIntel(f.sector,"H");
            observer.refresh();
            assertEquals(underway.id(),observer.cards("B").get(0).id());
            assertEquals("已达成目标",observer.cards("B").get(0).state());
            assertTrue(f.card("A","order.").detail().contains("SUCCESS"));
            assertTrue(f.book.pending("H").isEmpty());
            assertTrue(f.book.pending("B").isEmpty());
        }
    }

    @Test void anotherGuestsPriorColonyAndTheOriginalPayersRecallRemainIndependent() throws Exception {
        try (var f = new NexFleetDispatchFixture()) {
            f.save.put(ColonyManager.PERSISTENT_KEY,new ColonyManager());
            f.port("personal-port",Factions.PLAYER,true);
            var race=new Destination(f,"race");
            var recall=new Destination(f,"recall");
            var a=launch(f,"A",race);
            var b=launch(f,"B",recall);
            field(RaidIntel.class,a,"currentStage",2);
            field(RaidIntel.class,b,"currentStage",2);
            race.establishFirst("B");
            action(a).performRaid(null,race.market);
            a.checkForTermination();
            f.dispatches.advance();
            assertEquals(ColonyExpeditionIntel.ColonyOutcome.QUEUE_JUMPED,a.getColonyOutcome());
            assertEquals("B",CoopColonyProvenance.owner(race.market));
            assertEquals("ENDED",f.card("A","order.").state());
            assertTrue(f.book.pending("A").isEmpty());

            var order=f.card("B","order.");
            assertEquals("无权操作此委托",f.dispatches.execute("A",order,"CANCEL"));
            assertEquals("已登记本人撤单，结算以原生舰队阶段为准",f.dispatches.execute("B",order,"CANCEL"));
            assertFalse(recall.market.isInEconomy());
            f.reload();
            f.dispatches.advance();
            var refund=f.book.pending("B").get(0);
            assertEquals(Math.round(82000*.67f),refund.quantity());
            assertTrue(f.book.pending("H").isEmpty());
            assertTrue(f.book.pending("A").isEmpty());
        }
    }

    private static CareerTransfers.Effect order(NexFleetDispatchFixture f,String actor,Destination site) {
        var quote=f.target(actor,NexPersonalDispatches.Kind.COLONY,site.market);
        assertEquals("已登记个人派舰委托",f.dispatches.execute(actor,quote,"REQUEST"));
        f.dispatches.advance();
        return f.book.pending(actor).get(0);
    }

    private static ColonyExpeditionIntel launch(NexFleetDispatchFixture f,String actor,Destination site) {
        var debit=order(f,actor,site);
        f.book.acknowledge(actor,debit.id(),"APPLIED");
        f.dispatches.advance();
        assertEquals("ACTIVE",f.card(actor,"order.").state());
        return f.scripts.stream().filter(ColonyExpeditionIntel.class::isInstance).map(ColonyExpeditionIntel.class::cast)
                .filter(e -> e.getTargetPlanet()==site.planet).findFirst().orElseThrow();
    }

    private static ColonyActionStage action(ColonyExpeditionIntel intel) throws Exception {
        var field=OffensiveFleetIntel.class.getDeclaredField("action");
        field.setAccessible(true);
        return (ColonyActionStage)field.get(intel);
    }

    private static final class Destination {
        final NexFleetDispatchFixture f;
        final String id;
        final PlanetAPI planet;
        final AtomicInteger spaceportBuilds=new AtomicInteger();
        MarketAPI market;

        Destination(NexFleetDispatchFixture f,String id) {
            this.f=f;
            this.id=id;
            var marks=memory(new HashMap<>());
            var point=new Vector2f(410,50);
            planet=proxy(PlanetAPI.class,(key,args) -> switch (key) {
                case "getId", "getName" -> id;
                case "isAlive" -> true;
                case "getMarket" -> market;
                case "getFaction" -> market.getFaction();
                case "getContainingLocation", "getStarSystem" -> f.system;
                case "getMemoryWithoutUpdate" -> marks;
                case "getLocation", "getLocationInHyperspace" -> point;
                default -> null;
            });
            f.entities.put(id,planet);
            reloadConditionMarket();
        }

        void reloadConditionMarket() {
            var memory=memory(new HashMap<>());
            var tariff=new MutableStat(.3f);
            var conditions=new HashSet<String>();
            var submarkets=new HashSet<String>();
            var admin=proxy(PersonAPI.class,(key,args) -> "getPostId".equals(key) ? Ranks.POST_ADMINISTRATOR : null);
            var entry=proxy(CommDirectoryEntryAPI.class,(key,args) -> switch (key) {
                case "getType" -> CommDirectoryEntryAPI.EntryType.PERSON;
                case "getEntryData" -> admin;
                default -> null;
            });
            var comm=proxy(CommDirectoryAPI.class,(key,args) -> "getEntriesCopy".equals(key) ? List.of(entry) : null);
            var spaceport=proxy(Industry.class,(key,args) -> { if ("startBuilding".equals(key)) spaceportBuilds.incrementAndGet(); return null; });
            Object[] state={Factions.NEUTRAL,0,true,false};
            var instance=new MarketAPI[1];
            instance[0]=proxy(MarketAPI.class,(key,args) -> switch (key) {
                case "getId", "getName" -> id+"-market";
                case "getPrimaryEntity" -> planet;
                case "getStarSystem", "getContainingLocation" -> f.system;
                case "getFactionId" -> state[0];
                case "getFaction" -> f.factions.get(state[0]);
                case "setFactionId" -> { state[0]=args[0]; yield null; }
                case "getSize" -> state[1];
                case "setSize" -> { state[1]=args[0]; yield null; }
                case "isPlanetConditionMarketOnly" -> state[2];
                case "setPlanetConditionMarketOnly" -> { state[2]=args[0]; yield null; }
                case "isPlayerOwned" -> state[3];
                case "setPlayerOwned" -> { state[3]=args[0]; yield null; }
                case "isInEconomy" -> f.markets.get(id+"-market")==instance[0];
                case "getSurveyLevel" -> MarketAPI.SurveyLevel.FULL;
                case "getConditions", "getIndustries", "getSubmarketsCopy" -> List.of();
                case "getIndustry" -> Industries.SPACEPORT.equals(args[0]) ? spaceport : null;
                case "getMemoryWithoutUpdate" -> memory;
                case "getCommDirectory" -> comm;
                case "getTariff" -> tariff;
                case "hasCondition" -> conditions.contains(args[0]);
                case "addCondition" -> { conditions.add((String)args[0]); yield args[0]; }
                case "removeCondition" -> { conditions.remove(args[0]); yield null; }
                case "hasSubmarket" -> submarkets.contains(args[0]);
                case "addSubmarket" -> { submarkets.add((String)args[0]); yield null; }
                case "getSubmarket" -> submarkets.contains(args[0]) && !"storage".equals(args[0])
                        ? proxy(SubmarketAPI.class,(name,unused) -> null) : null;
                default -> null;
            });
            market=instance[0];
        }

        void establishFirst(String actor) {
            market.setSize(3);
            market.setFactionId(Factions.PLAYER);
            market.setPlanetConditionMarketOnly(false);
            market.setPlayerOwned(true);
            CoopColonyProvenance.record(market,actor);
            f.markets.put(market.getId(),market);
        }
    }
}
