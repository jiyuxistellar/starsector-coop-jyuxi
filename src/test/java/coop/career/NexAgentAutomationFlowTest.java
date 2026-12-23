package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.FactionAPI;
import com.fs.starfarer.api.campaign.ReputationActionResponsePlugin.ReputationAdjustmentResult;
import com.fs.starfarer.api.campaign.SectorAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.CustomRepImpact;
import com.fs.starfarer.api.impl.campaign.CoreReputationPlugin.RepActionEnvelope;
import com.fs.starfarer.api.impl.campaign.ids.Factions;
import coop.campaign.CoopRepDelta;
import coop.save.CoopGuestSnapshotStore;
import exerelin.campaign.CovertOpsManager.CovertActionResult;
import exerelin.campaign.intel.agents.RaiseRelations;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static coop.career.NexAgentCovertActionsTest.resolve;
import static coop.career.NexAgentCovertActionsTest.start;
import static coop.career.NexAgentLifecycleTest.*;
import static coop.career.NexAgentProcurementFlowTest.overlay;
import static coop.testing.ApiProxies.proxy;
import static org.junit.jupiter.api.Assertions.*;

class NexAgentAutomationFlowTest {
    @Test void repeatDiplomacyWaitsForThePrivateStandingReceiptAndCancelsQueuedDebitExactlyOnce() throws Exception {
        try (var f=new NexAgentOfflineFixture()) {
            var target=f.world.port("diplomatic-target",Factions.TRITACHYON,true);
            var faction=installCooldown(f,target.getFaction());
            var other=f.world.port("b-location",Factions.HEGEMONY,4,true,f.world.system("b-location-system"));
            CareerBoard.table(f.world.save,"commissions").remove("A");
            f.assign("A",target);
            f.assign("B",other);
            f.credits("A",500_000);
            var a=hire(f,"A");
            hire(f,"B");
            NexSpecialForcesNavigationTest.publishProfile("A",f.credits("A"));
            var ownStanding=new PrivateRelations(f,"A",faction,-.4f);
            ownStanding.publish();
            int firstCost=start(f,"A",label -> label.equals("提高与"+faction.getDisplayName()+"的关系"));
            assertEquals(60_000,firstCost);
            var first=assertInstanceOf(RaiseRelations.class,a.active());
            assertEquals(CovertActionResult.SUCCESS,resolve(first,true));
            f.roster.advance();
            var standing=pending(f,"A","agent.standing.");
            assertTrue(RaiseRelations.getModifyRelationsCooldown(faction)>0);
            assertEquals("已开启本人特工自动外交",f.roster.execute("A",card(f,"A","REPEAT_DIPLOMACY"),"REPEAT_DIPLOMACY"));
            f.roster.advance();
            f.roster.advance();
            assertNoFee(f);
            f.world.time+=RaiseRelations.MODIFY_RELATIONS_COOLDOWN+10;
            f.roster.advance();
            f.roster.advance();
            assertNoFee(f);
            assertNull(a.active());
            assertEquals(-.4f,ownStanding.value.get());
            assertTrue(f.world.book.pending("B").isEmpty());
            ownStanding.receive(standing);
            assertTrue(ownStanding.value.get()>-.4f);
            assertEquals(0,f.world.sector.getPlayerFaction().getRelationship(faction.getId()));

            f.world.time+=3;
            f.roster.advance();
            f.roster.advance();
            var secondPayment=pending(f,"A","agent.fee.");
            assertNotEquals("agent.fee."+AgentStandingReceipt.Terms.read(standing.payload()).order(),secondPayment.id());
            assertEquals(-firstCost,secondPayment.quantity());
            assertEquals("已关闭本人特工自动外交",f.roster.execute("A",card(f,"A","REPEAT_DIPLOMACY"),"REPEAT_DIPLOMACY"));
            f.disconnect("A");
            f.reload();
            f.acknowledge("A",secondPayment);
            f.roster.advance();
            f.roster.advance();
            var refund=pending(f,"A","agent.refund.");
            assertEquals(firstCost,refund.quantity());
            f.present("A");
            f.acknowledge("A",refund);
            assertEquals("APPLIED",f.apply("A",refund));
            f.roster.advance();
            assertNull(a.active());
            assertEquals(500_000-8_000-firstCost,f.credits("A"));
            assertEquals(92_000,f.credits("B"));
            ownStanding.publish();
            assertEquals("已提交本人重复行动",f.roster.execute("A",card(f,"A","REPEAT_LAST"),"REPEAT_LAST"));
            f.roster.advance();
            f.acknowledge("A",pending(f,"A","agent.fee."));
            f.roster.advance();
            var repeated=assertInstanceOf(RaiseRelations.class,a.active());
            assertNotSame(first,repeated);
            var before=ownStanding.value.get();
            assertEquals(CovertActionResult.SUCCESS,resolve(repeated,true));
            f.roster.advance();
            var secondStanding=pending(f,"A","agent.standing.");
            assertNotEquals(standing.id(),secondStanding.id());
            ownStanding.receive(secondStanding);
            assertTrue(ownStanding.value.get()>before);
            assertTrue(f.world.book.pending("B").isEmpty());
            assertEquals(500_000-8_000-2*firstCost,f.credits("A"));
        } finally { CoopGuestSnapshotStore.clear(); }
    }

    static FactionAPI installCooldown(NexAgentOfflineFixture f,FactionAPI faction) {
        var memory=faction.getMemoryWithoutUpdate();
        var expires=new HashMap<String,Float>();
        var timed=overlay(MemoryAPI.class,memory,Map.of(
                "set",args -> {
                    if (args.length==3) {
                        expires.put((String)args[0],f.world.time+(float)args[2]);
                        memory.set((String)args[0],args[1],(float)args[2]);
                    } else memory.set((String)args[0],args[1]);
                    return null;
                },
                "getExpire",args -> Math.max(0,expires.getOrDefault(args[0],0f)-f.world.time)));
        var read=overlay(FactionAPI.class,faction,Map.of("getMemoryWithoutUpdate",args -> timed));
        f.world.factions.put(faction.getId(),read);
        return read;
    }

    static final class PrivateRelations {
        final AtomicReference<Float> value;
        final FactionAPI target;
        final String actor;
        final NexAgentOfflineFixture f;
        final SectorAPI sector;

        PrivateRelations(NexAgentOfflineFixture f,String actor,FactionAPI target,float starting) {
            this.target=target;
            this.actor=actor;
            this.f=f;
            value=new AtomicReference<>(starting);
            new NexCollectivePeaceTest.CampaignDiplomacy(f.localSaves.get(actor));
            var localFaction=proxy(FactionAPI.class,(key,args) -> switch (key) {
                case "getId" -> Factions.PLAYER;
                case "getRelationship" -> value.get();
                default -> null;
            });
            sector=overlay(SectorAPI.class,f.world.sector,Map.of(
                    "getPlayerFaction",args -> localFaction,
                    "getPersistentData",args -> f.localSaves.get(actor),
                    "adjustPlayerReputation",args -> {
                        assertEquals(target.getId(),args[1]);
                        float delta=((CustomRepImpact)((RepActionEnvelope)args[0]).param).delta;
                        float rounded=Math.round(delta*100f)/100f;
                        value.updateAndGet(old -> Math.max(-1,Math.min(1,old+rounded)));
                        return new ReputationAdjustmentResult(rounded);
                    }));
        }

        void publish() { f.roster.observeStanding(actor,CoopRepDelta.encodeFactionStandings(Map.of(target.getId(),value.get()))); }

        void receive(CareerTransfers.Effect effect) {
            Global.setSector(sector);
            try {
                String other="A".equals(actor)?"B":"A";
                assertEquals("REFUSED",f.apply(other,effect));
                var terms=AgentStandingReceipt.Terms.read(effect.payload());
                assertEquals(target.getId(),terms.faction());
                f.acknowledge(actor,effect);
                assertEquals("APPLIED",f.world.book.status(effect.id()));
                float updated=value.get();
                assertEquals("APPLIED",f.apply(actor,effect));
                assertEquals(updated,value.get());
            } finally { Global.setSector(f.world.sector); }
            publish();
        }
    }

    private static void assertNoFee(NexAgentOfflineFixture f) {
        assertTrue(f.world.book.pending("A").stream().noneMatch(effect -> effect.id().startsWith("agent.fee.")));
    }
}
