package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.econ.MarketAPI;
import com.fs.starfarer.api.impl.campaign.intel.BaseMissionIntel;
import coop.fleet.CoopGuestMirrorHandle;
import exerelin.campaign.intel.groundbattle.GroundBattleIntel;
import exerelin.campaign.intel.missions.ConquestMissionContact;
import exerelin.campaign.intel.missions.ConquestMissionIntel;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.lwjgl.util.vector.Vector2f;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static coop.compat.CoopNexCommandLedger.json;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexConquestSettlementTest {
    @ParameterizedTest
    @CsvSource({"true,A,B", "false,B,A"})
    void theSameNativeMarketUsesSeparatePublicAndPrivateRewardsAfterActualOwnershipChanges(boolean capture,String actor,String observer) throws Exception {
        var previous=Global.getSector();
        var settings=Global.getSettings();
        var factory=Global.getFactory();
        try {
            var world=new NexScientistJourneyTest.World();
            var sponsor=world.remnants;
            var enemy=faction("first-owner");
            var occupying=faction("interim-occupier");
            var owner=new AtomicReference<>(capture?enemy:occupying);
            var marks=NexScientistJourneyTest.World.memory();
            var entityMemory=NexScientistJourneyTest.World.memory();
            var center=proxy(SectorEntityToken.class,(method,args)->switch (method) {
                case "getId" -> "original-market-center";
                case "getMemoryWithoutUpdate" -> entityMemory;
                case "getContainingLocation" -> world.remoteSystem;
                case "getLocation" -> new Vector2f();
                default -> null;
            });
            var market=proxy(MarketAPI.class,(method,args)->switch (method) {
                case "getId", "getName" -> "original-conquest-market";
                case "getFaction" -> owner.get();
                case "getFactionId" -> owner.get().getId();
                case "getPrimaryEntity" -> center;
                case "getConnectedEntities" -> Set.of(center);
                case "getMemoryWithoutUpdate", "getMemory" -> marks;
                case "isInEconomy" -> true;
                case "getSize" -> 4;
                case "getStabilityValue" -> 10f;
                case "getIndustries" -> List.of();
                default -> null;
            });
            world.addedMarkets.put(market.getId(),market);

            var bulletin=new ConquestMissionIntel(market,sponsor,90);
            bulletin.setPlayerVisibleTimestamp(100L);
            bulletin.setMissionState(BaseMissionIntel.MissionState.POSTED);
            world.intel.add(bulletin);
            var contract=new ConquestMissionContact();
            contract.setMissionId("nex_conquest");
            contract.setPersonOverride(world.dissonant());
            contract.setCreditReward(77000);
            contract.setRepFactionChangesHigh();
            contract.setRepPersonChangesHigh();
            contract.setSuccessStage(ConquestMissionContact.Stage.COMPLETED);
            FourPlayerFieldReviewTest.field(contract,"currentStage",ConquestMissionContact.Stage.CAPTURE);
            NexMissionSite.CONQUEST.set(contract,market);
            NexMissionSite.SPONSOR.set(contract,sponsor);
            String privateId=UUID.randomUUID().toString();
            world.references().put(privateId,contract);
            world.intel.add(contract);
            world.go(actor,world.remoteSystem,0);
            world.go(observer,world.remoteSystem,0);

            var board=board(world);
            var assign=board.cards("H").stream().filter(c->c.id().equals(NexMissionWork.PREFIX+privateId)).findFirst().orElseThrow();
            assertTrue(board.execute("H",assign,"give."+CareerBoard.hash(actor)).contains("已交给"));
            board.advance();
            assertTrue(board.cards(observer).stream().noneMatch(c->c.id().equals(NexMissionWork.PREFIX+privateId)));
            var first=publicCard(board,observer);
            var second=publicCard(board,actor);
            assertEquals(first.id(),second.id());
            assertTrue(board.execute(observer,first,"REGISTER").contains("已更新"));
            assertTrue(board.execute(actor,second,"REGISTER").contains("已更新"));
            board=board(world);
            assertTrue(publicCard(board,actor).state().contains("已登记"));
            assertTrue(publicCard(board,observer).state().contains("已登记"));

            var stored=new LinkedHashMap<String,NexDirectConquest.Battle>();
            world.save.put("coop.career.nexDirectConquestBattles.v1",stored);
            NexDirectConquest.Battle battle;
            var host=world.fleets.remove("H");
            try {
                battle=new NexDirectConquest.Battle(market,capture?sponsor:occupying,enemy,actor,"original-occupation");
            } finally {
                world.fleets.put("H",host);
            }
            NexMissionSite.field(GroundBattleIntel.class,"outcome",GroundBattleIntel.BattleOutcome.class)
                    .set(battle,GroundBattleIntel.BattleOutcome.ATTACKER_VICTORY);
            NexMissionSite.field(NexDirectConquest.Battle.class,"contributed",boolean.class).set(battle,true);
            stored.put(privateId,battle);
            var orders=CareerBoard.table(world.save,"nexDirectConquestOrders");
            orders.put(privateId,json(List.of(actor,market.getId(),enemy.getId(),(capture?sponsor:occupying).getId(),
                    sponsor.getId(),"original-occupation",capture?"FIGHTING":"TRANSFERRING",market.getSize())));
            marks.set("$coopDirectConquestOccupation","original-occupation");

            board.reportMarketTransfered(market,sponsor,owner.get(),false,capture,List.of(),0f);
            assertNull(contract.getResult());
            assertNull(bulletin.getMissionResult());
            assertTrue(world.book().pending(actor).isEmpty());
            FactionAPI before=owner.getAndSet(sponsor);
            board=board(world);
            board.reportMarketTransfered(market,sponsor,before,false,capture,List.of(),0f);
            assertEquals(ConquestMissionContact.Stage.COMPLETED,contract.getCurrentStage());
            assertTrue(contract.getResult().success);
            assertTrue(bulletin.isCompleted());
            int publicReward=ConquestMissionIntel.calculateReward(market,true);
            assertTrue(publicReward>0);
            board=board(world);
            board.reportMarketTransfered(market,sponsor,before,false,capture,List.of(),0f);
            var paid=world.book().pending(actor).stream().filter(e->"CREDITS".equals(e.kind())).toList();
            assertEquals(2,paid.size());
            assertEquals(77000,paid.stream().filter(e->e.id().equals(privateId+".credits")).findFirst().orElseThrow().quantity());
            assertEquals(publicReward,paid.stream().filter(e->e.id().endsWith(".public-conquest.credits")).findFirst().orElseThrow().quantity());
            assertTrue(world.book().pending(observer).isEmpty());
            assertTrue(world.book().pending("H").isEmpty());
        } finally {
            CoopGuestMirrorHandle.clear();
            Global.setSector(previous);
            Global.setSettings(settings);
            Global.setFactory(factory);
        }
    }

    private static FactionAPI faction(String id) {
        return proxy(FactionAPI.class,(method,args)->"getId".equals(method)?id:null);
    }

    private static NexPrivateMissions board(NexScientistJourneyTest.World world) {
        var book=world.book();
        return new NexPrivateMissions(world.sector,"H",book,world::docked,()->Map.of("H","Host","A","A","B","B"),
                new NexGuestInvasions(world.sector,"H",book),a->true,()->100,()->30);
    }

    private static CareerBoard.Card publicCard(NexPrivateMissions board,String actor) {
        return board.cards(actor).stream().filter(c->c.id().startsWith(NexPublicConquest.PREFIX)).findFirst().orElseThrow();
    }
}
