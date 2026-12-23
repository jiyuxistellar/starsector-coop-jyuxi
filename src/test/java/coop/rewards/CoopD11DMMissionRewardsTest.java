package coop.rewards;

import coop.net.*;
import coop.rewards.CoopRewardJson.*;
import coop.rewards.CoopSharedMissionRewards.*;
import coop.rewards.CoopMissionPolicy.Kind;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.nio.file.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Deterministic 2/3/4 endpoint simulations, not Windows or live native-game acceptance. */
class CoopD11DMMissionRewardsTest {
    static final String SURVEY="com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins";
    static class Task {
        String name=SURVEY,target="planet-1";boolean complete,failed,bar;int credits=8000,xp=1200;
        Observation observation(){return new Observation(name,"任务测试",!complete&&!failed,complete||failed,complete,bar,credits,xp,complete?credits:0,complete?xp:0,target,"测试星球 · 测试星系","system-1","原生任务信息");}
    }
    enum Interruption { BEFORE_CREDITS, AFTER_CREDITS, BEFORE_XP, AFTER_XP, BEFORE_ACK }
    static class Fake implements Engine {
        Map<String,Map<String,String>> saved=new HashMap<>();Map<String,Object> active=new LinkedHashMap<>();List<Object> intel=new ArrayList<>();
        int credits,xp,bonus,awards,xpWrites,information,repWrites;
        boolean campaign=true,map=true,unavailable;
        Interruption interruption;
        List<String> messages=new ArrayList<>();Set<String> intelKeys=new HashSet<>();
        public Map<String,String> store(String key){return saved.computeIfAbsent(key,k->new LinkedHashMap<>());}
        public Map<String,Object> tracked(){return active;}
        public List<?> missions(){return intel;}
        public Observation read(Object mission){return ((Task)mission).observation();}
        public boolean campaign(){return campaign;}
        public boolean mapVisible(){return campaign&&map;}
        public Float balance(){return unavailable ? null : (float) credits;}
        public void addCredits(int credits) {
            interrupt(Interruption.BEFORE_CREDITS);
            awards++;
            this.credits += credits;
            interrupt(Interruption.AFTER_CREDITS);
        }
        public Experience experience(){return unavailable ? null : new Experience(xp, bonus);}
        public long bonusUsed(int xp){return Math.min(xp, bonus);}
        public void addExperience(int xp) {
            interrupt(Interruption.BEFORE_XP);
            xpWrites++;
            int used = (int) bonusUsed(xp);
            this.xp += xp + used;
            bonus -= used;
            interrupt(Interruption.AFTER_XP);
        }
        public void finishExperience(){}
        private void interrupt(Interruption at) {
            if (interruption != at) return;
            unavailable = true;
            throw new IllegalStateException(at.name());
        }
        public void information(String key,ObjectValue grant){if(intelKeys.add(key))information++;}
        public void message(String message){messages.add(message);}
    }
    record Packet(End from,String to,ObjectValue body){}
    static class Rig implements AutoCloseable {
        Party party=new Party();List<End> ends;Map<End,Fake> game=new IdentityHashMap<>();Map<End,CoopSharedMissionRewards> managers=new IdentityHashMap<>();Deque<Packet> wire=new ArrayDeque<>();long time;
        Rig(int count){ends=List.of(party.host,party.a,party.b,party.c).subList(0,count);for(End e:ends){if(e!=party.host)party.host.session.peerRegistry().recordSeedLock(e.id(),123,"seed","fp");game.put(e,new Fake());recreate(e);}}
        void recreate(End e){
            var local = game.get(e);
            managers.put(e,new CoopSharedMissionRewards(e.net,e.session,(to,b)->wire.add(new Packet(e,to,new ObjectValue(b.toString()))),()->{
                if (local.interruption == Interruption.BEFORE_ACK) throw new IllegalStateException("before ack");
            },local));
        }
        void tick(){time+=5000;for(End e:ends)managers.get(e).tick(time);deliver();}
        void deliver(){int n=0;while(!wire.isEmpty()){if(n++>10000)fail("message feedback loop");var p=wire.remove();End to=p.from==party.host?ends.stream().filter(e->e.id().equals(p.to)).findFirst().orElseThrow():party.host;managers.get(to).handle(p.body.getString("action"),p.body,p.from.id());}}
        Task begin(End actor,String name,boolean bar){var t=new Task();t.name=name;t.bar=bar;if(CoopMissionPolicy.forClass(name)==Kind.INFORMATION){t.credits=0;t.xp=0;}game.get(actor).intel.add(t);if(bar)managers.get(actor).accepted(t);tick();return t;}
        void finish(End actor,Task task){task.complete=true;game.get(actor).credits+=task.credits;game.get(actor).xp+=task.xp;for(int i=0;i<5;i++)tick();}
        ObjectValue hostRow(){return new ObjectValue(game.get(party.host).store(CoopSharedMissionRewards.HOST).values().iterator().next());}
        void assertPaid(int c,int x){for(End e:ends){var g=game.get(e);assertEquals(c,g.credits);assertEquals(x,g.xp);assertEquals(1,g.messages.size());assertEquals(0,g.repWrites);}assertEquals("PAID",hostRow().getString("phase"));}
        public void close(){party.close();}
    }
    @Test void everySharedCategoryEveryActorAndTwoThreeFourPlayersGetsFullRewardOnce()throws Exception{
        var lines=new ArrayList<String>();lines.add("players,actor,missionClass,creditsEach,xpEach,result");
        for(var policy:CoopMissionPolicy.supported().entrySet())if(policy.getValue().sharedReward())for(int count=2;count<=4;count++)for(int actor=0;actor<count;actor++)try(var r=new Rig(count)){
            var e=r.ends.get(actor);var t=r.begin(e,policy.getKey(),true);r.finish(e,t);r.assertPaid(8000,1200);assertEquals(0,r.game.get(e).awards);for(End other:r.ends)if(other!=e)assertEquals(1,r.game.get(other).awards);
            lines.add(count+","+actor+","+policy.getKey()+",8000,1200,PASS");
        }
        var out=Path.of("reports/D11DM/mission-reward-matrix.csv");Files.createDirectories(out.getParent());Files.write(out,lines);
    }
    @Test void messagesWaitForCampaignMapWithoutAModalDialog(){try(var r=new Rig(4)){
        var actor=r.party.a;for(var g:r.game.values())g.map=false;var t=r.begin(actor,SURVEY,true);r.finish(actor,t);
        for(var g:r.game.values()){assertEquals(8000,g.credits);assertTrue(g.messages.isEmpty());g.map=true;}r.tick();for(var g:r.game.values())assertEquals(List.of("联合探查已完成，获得奖励（8000 星币，1200 任务经验）"),g.messages);
    }}
    @Test void completedHistoricalAndFailedTasksAreNeverPaid(){try(var r=new Rig(3)){
        var old=new Task();old.complete=true;r.game.get(r.party.a).intel.add(old);r.tick();assertTrue(r.game.get(r.party.host).store(CoopSharedMissionRewards.HOST).isEmpty());
        var t=r.begin(r.party.a,SURVEY,true);t.failed=true;for(int i=0;i<3;i++)r.tick();for(var g:r.game.values())assertEquals(0,g.credits);
    }}
    @Test void goodsShipTransactionsRemainNativeAndUnshared(){try(var r=new Rig(4)){
        for(var p:CoopMissionPolicy.supported().entrySet())if(p.getValue()==Kind.PRIVATE){var t=r.begin(r.party.a,p.getKey(),true);t.complete=true;r.tick();}
        for(var g:r.game.values()){assertEquals(0,g.awards);assertTrue(g.messages.isEmpty());}assertTrue(r.game.get(r.party.host).store(CoopSharedMissionRewards.HOST).isEmpty());
    }}
    @Test void blueprintInformationSharesOnAcceptanceWithoutMoneyOrClonedLoot(){try(var r=new Rig(4)){
        var t=r.begin(r.party.b,"com.fs.starfarer.api.impl.campaign.missions.BlueprintIntel",true);for(int i=0;i<4;i++)r.tick();
        for(End e:r.ends){assertEquals(e==r.party.b?0:1,r.game.get(e).information);assertEquals(0,r.game.get(e).awards);assertEquals(1,r.game.get(e).messages.size());}
    }}
    @Test void ruinsExchangeWaitsForActualSuccessAndResolvedTarget(){try(var r=new Rig(3)){
        var t=r.begin(r.party.a,"com.fs.starfarer.api.impl.campaign.missions.RuinsDataSwapMission",true);r.tick();for(var g:r.game.values())assertEquals(0,g.information);
        t.complete=true;t.target="";r.tick();for(var g:r.game.values())assertEquals(0,g.information);
        t.target="planet-1";for(int i=0;i<5;i++)r.tick();assertEquals(1,r.game.get(r.party.host).information);assertEquals(1,r.game.get(r.party.b).information);
    }}
    @Test void cargoEscrowReturnIsNotCopiedAsReward(){assertEquals(8000,CoopMissionPolicy.netDeliveryReward(18000,10000));assertEquals(8000,CoopMissionPolicy.netDeliveryReward(8000,0));assertThrows(IllegalArgumentException.class,()->CoopMissionPolicy.netDeliveryReward(100,101));}
    @Test void missingGrantAndLostAckRecoverAcrossManagerRecreationWithoutDoublePayment(){try(var r=new Rig(4)){
        var t=r.begin(r.party.a,SURVEY,true);t.complete=true;r.game.get(r.party.a).credits=8000;r.game.get(r.party.a).xp=1200;
        r.time+=5000;r.managers.get(r.party.a).tick(r.time);r.deliver();r.time+=5000;r.managers.get(r.party.host).tick(r.time);var grant=r.wire.stream().filter(p->p.to.equals(r.party.c.id())).findFirst().orElseThrow();r.wire.remove(grant);r.deliver();assertEquals(0,r.game.get(r.party.c).credits);
        for(End e:r.ends)r.recreate(e);for(int i=0;i<4;i++)r.tick();r.assertPaid(8000,1200);
        r.managers.get(r.party.c).handle("TASK_GRANT",grant.body,r.party.host.id());assertEquals(8000,r.game.get(r.party.c).credits);r.tick();assertEquals(1,r.game.get(r.party.c).messages.size());
    }}
    @Test void grantDuringCombatIsSavedAndAppliedAfterReturningToCampaign(){try(var r=new Rig(3)){
        var t=r.begin(r.party.a,SURVEY,true);r.game.get(r.party.b).campaign=false;r.finish(r.party.a,t);assertEquals(0,r.game.get(r.party.b).credits);r.recreate(r.party.b);r.game.get(r.party.b).campaign=true;r.tick();assertEquals(8000,r.game.get(r.party.b).credits);
    }}
    @Test void completionBeforeRegisterAckIsRetriedInOrder(){try(var r=new Rig(3)){
        var e=r.party.a;var t=new Task();t.bar=true;r.game.get(e).intel.add(t);r.managers.get(e).accepted(t);t.complete=true;r.game.get(e).credits=8000;r.game.get(e).xp=1200;
        for(int i=0;i<7;i++)r.tick();r.assertPaid(8000,1200);
    }}
    @Test void academyRewardContinuesFromTheInterruptedComponentAndAcknowledgesOncePaid() {
        String widget = "com.fs.starfarer.api.impl.campaign.missions.academy.GADerelictArtifact";
        for (var interruption : Interruption.values()) try (var r = new Rig(4)) {
            var task = r.begin(r.party.a, widget, false);
            var receiver = r.game.get(r.party.b);
            receiver.bonus = 300;
            receiver.interruption = interruption;
            task.complete = true;
            r.game.get(r.party.a).credits = task.credits;
            r.game.get(r.party.a).xp = task.xp;
            r.tick();
            r.tick();
            assertEquals("PAYING", r.hostRow().getString("phase"), interruption.name());
            assertFalse(r.hostRow().getJSONObject("acks").has(r.party.b.id()));
            assertEquals(8000, r.game.get(r.party.c).credits);
            assertEquals(1200, r.game.get(r.party.c).xp);
            assertEquals(interruption == Interruption.BEFORE_CREDITS ? 0 : 8000, receiver.credits);
            assertEquals(interruption.ordinal() >= Interruption.AFTER_XP.ordinal() ? 1500 : 0, receiver.xp);
            var persisted = new LinkedHashMap<String,Map<String,String>>();
            receiver.saved.forEach((table, entries) -> persisted.put(table, new LinkedHashMap<>(entries)));
            receiver.saved = persisted;
            receiver.interruption = null;
            receiver.unavailable = false;
            r.recreate(r.party.b);
            for (int i = 0; i < 5; i++) r.tick();
            assertEquals("PAID", r.hostRow().getString("phase"), interruption.name());
            assertEquals(1, receiver.awards);
            assertEquals(1, receiver.xpWrites);
            assertEquals(8000, receiver.credits);
            assertEquals(1500, receiver.xp);
            assertEquals(0, receiver.bonus);
            assertEquals(1, receiver.messages.size());
        }
    }

    @Test void legacyReceiptWithoutEvidenceIsIsolatedFromOtherAwards() {
        try (var r = new Rig(4)) {
            var first = r.begin(r.party.a, SURVEY, true);
            var receiver = r.game.get(r.party.b);
            receiver.interruption = Interruption.AFTER_CREDITS;
            r.finish(r.party.a, first);
            var receipts = receiver.store(CoopSharedMissionRewards.RECEIPTS);
            receipts.replaceAll((key, value) -> {
                var receipt = new ObjectValue(value);
                for (var name : List.of("componentJournal", "creditsBefore", "creditsAfter", "creditsPaid"))
                    receipt.remove(name);
                return receipt.toString();
            });
            receiver.interruption = null;
            receiver.unavailable = false;
            r.recreate(r.party.b);
            r.tick();
            var stuck = new ObjectValue(receipts.values().iterator().next());
            assertEquals("REVIEW", stuck.getString("phase"));
            assertTrue(receiver.messages.get(0).contains(stuck.getString("id")));
            var second = r.begin(r.party.c, SURVEY, true);
            r.finish(r.party.c, second);
            assertEquals(16000, receiver.credits);
            assertEquals(1200, receiver.xp);
            assertEquals(2, receiver.awards);
            assertEquals(1, receiver.xpWrites);
        }
    }
    @Test void unsupportedModsAndStoryMissionsDoNotInheritVanillaSharing(){assertNull(CoopMissionPolicy.forClass("other.mod.GADataFromRuins"));assertNull(CoopMissionPolicy.forClass("com.fs.starfarer.api.impl.campaign.missions.academy.GAAtTheGates"));}
    @Test void changedCompletionAndImpersonatedSenderAreRejected(){try(var r=new Rig(3)){
        var t=r.begin(r.party.a,SURVEY,true);r.finish(r.party.a,t);var old=r.hostRow();var fake=new ObjectValue(old.toString()).put("credits",9000).put("action","TASK_COMPLETE");
        assertThrows(IllegalArgumentException.class,()->r.managers.get(r.party.host).handle("TASK_COMPLETE",fake,r.party.a.id()));
        assertThrows(IllegalArgumentException.class,()->r.managers.get(r.party.host).handle("TASK_COMPLETE",old,r.party.b.id()));
    }}
    @Test void aGuestCannotGiveAnotherGuestAnUnapprovedGrant(){try(var r=new Rig(3)){
        var t=r.begin(r.party.a,SURVEY,true);r.finish(r.party.a,t);var grant=new ObjectValue(r.hostRow().toString()).put("action","TASK_GRANT").put("player",r.party.b.id());r.managers.get(r.party.b).handle("TASK_GRANT",grant,r.party.a.id());assertEquals(8000,r.game.get(r.party.b).credits);
    }}
    @Test void nativeCompletionSurvivesIntelRemovalAndManagerRecreation(){try(var r=new Rig(4)){
        var t=r.begin(r.party.a,SURVEY,true);r.game.get(r.party.a).intel.clear();r.recreate(r.party.a);r.finish(r.party.a,t);r.assertPaid(8000,1200);assertTrue(r.game.get(r.party.a).active.isEmpty());
    }}
    @Test void steadyFramesDoNotProducePerFrameNetworkTraffic(){try(var r=new Rig(3)){
        r.begin(r.party.a,SURVEY,true);r.tick();for(int i=0;i<1000;i++)for(End e:r.ends)r.managers.get(e).tick(r.time+1);assertTrue(r.wire.isEmpty());
    }}
    @Test void settledHistoryDoesNotSendAcknowledgementsForever(){try(var r=new Rig(4)){
        var t=r.begin(r.party.a,SURVEY,true);r.finish(r.party.a,t);r.assertPaid(8000,1200);
        for(int i=0;i<100;i++){r.time+=5000;for(End e:r.ends)r.managers.get(e).tick(r.time);}
        assertTrue(r.wire.isEmpty(),"settled task must produce no ongoing network traffic");
    }}

    @Test void anUnfinishedBarMissionAlreadyInTheSaveIsResumedOnFirstScan(){try(var r=new Rig(3)){
        var t=new Task();t.bar=true;r.game.get(r.party.a).intel.add(t);r.tick();r.finish(r.party.a,t);r.assertPaid(8000,1200);
    }}

}
