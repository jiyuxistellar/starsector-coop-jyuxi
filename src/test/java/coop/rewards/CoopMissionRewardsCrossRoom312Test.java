package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.SettingsAPI;
import coop.net.*;
import coop.rewards.CoopRewardJson.*;
import coop.rewards.CoopSharedMissionRewards.*;
import coop.testing.ApiProxies;
import org.junit.jupiter.api.*;
import java.util.*;
import java.util.function.BiPredicate;
import static coop.net.MissionTcpRoom312.*;
import static org.junit.jupiter.api.Assertions.*;

/** Real TCP after production claim arbitration; real mission journal and grants, injected Engine.
 * Native mission acceptance/completion is represented at Engine's explicit boundary. The reward
 * receiver is exercised directly after TCP decode, not through NetPump's native reward service.
 */
class CoopMissionRewardsCrossRoom312Test {
    static final String CLASS="com.fs.starfarer.api.impl.campaign.missions.academy.GADataFromRuins";
    SettingsAPI old;
    @BeforeEach void before(){old=Global.getSettings();Global.setSettings(ApiProxies.whiteSettings());}
    @AfterEach void after(){Global.setSector(null);Global.setSettings(old);}

    static final class Task {
        boolean complete;final int credits=8000,xp=1200;
        Observation read(){return new Observation(CLASS,"联合探查",!complete,complete,complete,true,
                credits,xp,complete?credits:0,complete?xp:0,"planet-312","星球 · 星系","system-312","");}
    }
    static final class Game implements Engine {
        final Map<String,Map<String,String>> saved=new LinkedHashMap<>();
        final Map<String,Object> tracked=new LinkedHashMap<>();
        final List<Object> missions=new ArrayList<>();final List<String> notices=new ArrayList<>();
        int credits,xp,awards;boolean campaign=true;
        public Map<String,String> store(String key){return saved.computeIfAbsent(key,k->new LinkedHashMap<>());}
        public Map<String,Object> tracked(){return tracked;}
        public List<?> missions(){return missions;}
        public Observation read(Object task){return ((Task)task).read();}
        public boolean campaign(){return campaign;}
        public boolean mapVisible(){return campaign;}
        public Float balance(){return (float) credits;}
        public void addCredits(int c){awards++;credits+=c;}
        public Experience experience(){return new Experience(xp,0);}
        public long bonusUsed(int xp){return 0;}
        public void addExperience(int x){xp+=x;}
        public void finishExperience(){}
        public void information(String key,ObjectValue grant){fail("scalar mission must not create information intel");}
        public void message(String text){notices.add(text);}
    }
    record Received(End to,CoopMessages.Message message,String action){}
    static final class Rig implements AutoCloseable {
        final MissionTcpRoom312 room;
        final Map<End,Game> games=new IdentityHashMap<>();
        final Map<End,CoopSharedMissionRewards> managers=new IdentityHashMap<>();
        final List<Received> packets=new ArrayList<>();final List<String> rejected=new ArrayList<>();
        BiPredicate<End,CoopMessages.Message> drop=(e,m)->false;
        Rig(int players)throws Exception{room=new MissionTcpRoom312(players);for(var e:room.ends){games.put(e,new Game());recreate(e);}}
        void recreate(End end){
            managers.put(end,new CoopSharedMissionRewards(end.net,end.session,(to,body)->send(end,to,body),()->{},games.get(end)));
        }
        void send(End from,String to,ObjectValue body){
            var message=new CoopMessages.Message(CoopMessages.Type.REWARD_POOL,from.session.sessionId(),
                    from.net.nextSeq(),room.now.get(),new ObjectValue().put("body",body.toString()).toString());
            if(from==room.host)assertTrue(from.net.sendToPeerIfConnected(to,message));else from.net.send(message);
        }
        void deliver()throws Exception{
            // Finite bounded drain, not load/stability exercise. Only actual received reward packets
            // enter this manager; senderId is supplied by production TCP framing/peer binding.
            for(int i=0;i<5;i++){
                room.deliverRewards((end,m)->{
                    if(m.type()!=CoopMessages.Type.REWARD_POOL||!end.session.sessionId().equals(m.sessionId()))return;
                    var body=new ObjectValue(CoopMessages.payload(m).requiredString("body"));String action=body.getString("action");
                    packets.add(new Received(end,m,action));if(drop.test(end,m))return;
                    try{assertTrue(managers.get(end).handle(action,body,m.senderId()));}
                    catch(IllegalArgumentException invalid){rejected.add(end.id()+":"+action+":"+m.senderId());}
                });
                Thread.sleep(2);
            }
        }
        void tick()throws Exception{room.now.addAndGet(5_001);for(var e:room.ends)managers.get(e).tick(room.now.get());deliver();}
        Task claim(End actor)throws Exception{
            if(actor==room.host)assertTrue(actor.replicator().hostClaimMissionLocally(MISSION));else room.request(actor,MISSION);
            room.await(()->actor.id().equals(actor.board().claimHolder(MISSION)),"real host accepted producer before enrollment");
            var task=new Task();games.get(actor).missions.add(task);managers.get(actor).accepted(task);tick();return task;
        }
        void nativeComplete(End actor,Task task){task.complete=true;games.get(actor).credits+=task.credits;games.get(actor).xp+=task.xp;}
        ObjectValue hostRow(){var rows=games.get(room.host).store(CoopSharedMissionRewards.HOST);assertEquals(1,rows.size());return new ObjectValue(rows.values().iterator().next());}
        ObjectValue body(CoopMessages.Message m){return new ObjectValue(CoopMessages.payload(m).requiredString("body"));}
        CoopMessages.Message grantTo(End end){return packets.stream().filter(p->p.to()==end&&p.action().equals("TASK_GRANT")).map(Received::message).findFirst().orElseThrow();}
        void assertPaidExactlyOnce(End actor){
            var roster=new LinkedHashSet<String>();var players=hostRow().getJSONArray("players");for(int i=0;i<players.length();i++)roster.add(players.getString(i));
            assertEquals(new LinkedHashSet<>(room.ends.stream().map(End::id).toList()),roster);
            assertEquals("PAID",hostRow().getString("phase"));assertTrue(rejected.isEmpty(),rejected.toString());
            for(var e:room.ends){var game=games.get(e);assertEquals(8000,game.credits,e.id());assertEquals(1200,game.xp,e.id());
                assertEquals(e==actor?0:1,game.awards,e.id());assertEquals(1,game.notices.size(),e.id());
                assertEquals(1,game.store(CoopSharedMissionRewards.RECEIPTS).size(),e.id());}
        }
        @Override public void close(){room.close();}
    }

    @Test void twoSeatsHostNativeRewardIsOffsetAndRepeatedAcceptanceAndGrantStayIdempotent()throws Exception{
        try(var r=new Rig(2)){
            var actor=r.room.host;var guest=r.room.ends.get(1);var task=r.claim(actor);
            r.managers.get(actor).accepted(task);assertEquals(1,r.games.get(actor).tracked.size());
            r.nativeComplete(actor,task);for(int i=0;i<4;i++)r.tick();r.assertPaidExactlyOnce(actor);
            var grant=r.body(r.grantTo(guest));r.send(actor,guest.id(),grant);r.deliver();
            r.recreate(guest);r.tick();r.assertPaidExactlyOnce(actor);
            assertTrue(r.packets.stream().anyMatch(p->p.to()==actor&&p.action().equals("TASK_ACK")));
        }
    }
    @Test void threeSeatsSecondaryWinnerProducesCompletionWhileRejectedSeatCannotForgeIt()throws Exception{
        try(var r=new Rig(3)){
            var actor=r.room.ends.get(2);var loser=r.room.ends.get(1);var task=r.claim(actor);
            r.room.request(loser,MISSION);r.room.await(()->loser.claims().stream().anyMatch(m->m.type()==CoopMessages.Type.MISSION_CLAIM_REJECT),"loser receives native claim reject");
            assertTrue(r.games.get(loser).tracked.isEmpty());assertTrue(r.games.get(loser).store(CoopSharedMissionRewards.LOCAL).isEmpty());
            var registered=r.hostRow();var forged=new ObjectValue(registered.toString()).put("action","TASK_COMPLETE").put("credits",8000).put("xp",1200);
            r.send(loser,"",forged);r.deliver();
            assertEquals(List.of(r.room.host.id()+":TASK_COMPLETE:"+loser.id()),r.rejected);
            assertEquals("REGISTERED",r.hostRow().getString("phase"));for(var g:r.games.values())assertEquals(0,g.credits);
            r.rejected.clear();r.nativeComplete(actor,task);for(int i=0;i<5;i++)r.tick();r.assertPaidExactlyOnce(actor);
            assertEquals(1,r.room.claimsBy(actor.id()));assertEquals(0,r.room.claimsBy(loser.id()));
            assertEquals(actor.id(),r.hostRow().getString("producer"));
            for(var p:r.packets)if(p.action().equals("TASK_REGISTERED"))assertSame(actor,p.to(),"register ACK remains producer-private");
        }
    }
    @Test void fourSeatsMissingGrantAndAckRecoverAfterManagerRecreationWithoutPayingOtherSeatsAgain()throws Exception{
        try(var r=new Rig(4)){
            var actor=r.room.ends.get(2);var missing=r.room.ends.get(3);var lostAck=r.room.ends.get(1);var task=r.claim(actor);
            var dropped=new HashSet<String>();
            r.drop=(end,m)->{
                String action=r.body(m).getString("action");
                return end==missing&&action.equals("TASK_GRANT")&&dropped.add("grant")
                        ||end==r.room.host&&m.senderId().equals(lostAck.id())&&action.equals("TASK_ACK")&&dropped.add("ack");
            };
            r.nativeComplete(actor,task);r.tick();r.tick();
            assertEquals(Set.of("grant","ack"),dropped);assertEquals(0,r.games.get(missing).credits);
            assertEquals(8000,r.games.get(lostAck).credits);assertEquals("PAYING",r.hostRow().getString("phase"));
            var original=r.body(r.grantTo(missing));
            r.drop=(end,m)->false;for(var e:r.room.ends)r.recreate(e);
            for(int i=0;i<5;i++)r.tick();r.assertPaidExactlyOnce(actor);
            r.send(r.room.host,missing.id(),original);r.deliver();r.tick();r.assertPaidExactlyOnce(actor);
            for(var p:r.packets)if(p.action().equals("TASK_GRANT"))assertEquals(p.to().id(),r.body(p.message()).getString("player"));
        }
    }
}
