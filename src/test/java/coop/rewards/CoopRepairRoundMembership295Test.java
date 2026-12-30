package coop.rewards;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.combat.CoopBattleIdentity;
import coop.net.CoopMessages;
import coop.rewards.CoopRewardJson.*;
import java.util.*;
import org.junit.jupiter.api.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopSharedRewardServiceTest.api;
import static org.junit.jupiter.api.Assertions.*;

/** Finite service/transport composition. API doubles expose native hull and readiness mutation;
 * this does not claim a multi-machine battle or a frame/performance test. */
class CoopRepairRoundMembership295Test {
    static final class Scene implements AutoCloseable {
        final Party room=new Party();
        final Map<FleetMemberAPI,CoopSharedRewardService.RecoveryOwner> owners=new IdentityHashMap<>();
        final List<End> all;
        final Map<End,CoopRepairReadiness273Test.Hull> original=new LinkedHashMap<>();
        final Map<End,CoopRepairReadiness273Test.Hull> mirrors=new LinkedHashMap<>();
        final CoopSharedRewardServiceTest.World side=new CoopSharedRewardServiceTest.World();
        final BattleAPI battle;
        final CampaignFleetAPI hostFleet;
        final SectorAPI sector;
        Scene(int count){
            all=List.of(room.host,room.a,room.b,room.c).subList(0,count);
            for(End absent:List.of(room.host,room.a,room.b,room.c).subList(count,4))room.host.session.removePeer(absent.id());
            for(End end:all){
                var hull=hull("original-"+end.id());original.put(end,hull);end.world.ships.add(hull.member);
                end.world.cargoItems.put("crew",20f);
                if(end!=room.host){
                    var mirror=hull("mirror-"+end.id());mirrors.put(end,mirror);side.ships.add(mirror.member);
                    owners.put(mirror.member,new CoopSharedRewardService.RecoveryOwner(end.id(),hull.member.getId()));
                }
            }
            room.host.rewards.setRecoveryOwner(owners::get);
            battle=api(BattleAPI.class,(m,a)->switch(m){
                case "getPlayerSide","getPlayerSideSnapshot" -> List.of(side.fleet);
                case "isInvolved","isPlayerInvolved" -> true;
                default -> null;
            });
            hostFleet=api(CampaignFleetAPI.class,(m,a)->switch(m){
                case "getBattle" -> battle;
                case "getFleetData" -> room.host.world.fleetData;
                case "getCargo" -> room.host.world.cargo;
                default -> null;
            });
            sector=api(SectorAPI.class,(m,a)->switch(m){
                case "getPlayerFleet" -> hostFleet;
                case "getPersistentData" -> room.host.world.saved;
                default -> null;
            });
            use(room.host);
        }
        static CoopRepairReadiness273Test.Hull hull(String id){
            var hull=new CoopRepairReadiness273Test.Hull(id);hull.crew=.5f;hull.override=.12f;return hull;
        }
        void use(End end){if(end==room.host)Global.setSector(sector);else end.use();}
        Set<String> roster(int mask){
            var result=new LinkedHashSet<String>();result.add(room.host.id());
            for(int i=1;i<all.size();i++)if((mask&(1<<(i-1)))!=0)result.add(all.get(i).id());
            return result;
        }
        String round(int sequence){return CoopBattleIdentity.createId(room.host.session.sessionId(),room.host.id(),sequence);}
        void bind(String round,Set<String> players,boolean inherited){
            use(room.host);room.host.rewards.bindRecoveryEncounter(battle,round,players,"",inherited);
            assertEquals(players,room.host.rewards.boundRecoveryPlayers(battle));
        }
        void finish(){use(room.host);room.host.rewards.finishRecoveryRound(battle);}
        void capture(Set<String> players){
            use(room.host);room.host.rewards.inNativeEncounter(battle,"",()->
                    room.host.rewards.captureDamagedFleetRepairs(players,"same-native-seed+target"));
        }
        List<ObjectValue> pools(){
            var raw=(Map<?,?>)room.host.world.saved.getOrDefault(CoopSharedRewardService.ROOT,Map.of());
            return raw.values().stream().map(value->new ObjectValue(value.toString())).toList();
        }
        ObjectValue pool(String id){return pools().stream().filter(p->p.getString("id").equals(id)).findFirst().orElseThrow();}
        void deliver(End from,End to){
            var rows=from.net.queue.stream().filter(w->to==room.host?w.to().isEmpty():w.to().equals(to.id())).toList();
            from.net.queue.removeAll(rows);use(to);for(var row:rows)to.rewards.handle(row.message());
        }
        void flush(){
            for(End end:all.subList(1,all.size()))deliver(end,room.host);
            for(End end:all.subList(1,all.size()))deliver(room.host,end);
            for(End end:all.subList(1,all.size()))deliver(end,room.host);
            for(End end:all.subList(1,all.size()))deliver(room.host,end);
        }
        void selectOwners(ObjectValue pool){
            String id=pool.getString("id");flush();
            for(End end:all){
                var wanted=ownedRows(pool,end.id());if(wanted.isEmpty())continue;
                use(end);end.rewards.submitChoice(id,wanted);flush();
            }
            assertTrue(pool(id).getBoolean("resolved"));
        }
        void injury(Set<String> players){
            for(End end:all)if(players.contains(end.id())){
                var hull=original.get(end);hull.hull=.42f;hull.raw=.02f;hull.armor=true;
                if(mirrors.containsKey(end)){var mirror=mirrors.get(end);mirror.hull=.42f;mirror.raw=.02f;mirror.armor=true;}
            }
        }
        void assertRepaired(Set<String> players,int repairs){
            for(End end:all){
                var hull=original.get(end);
                if(players.contains(end.id())){
                    assertEquals(1f,hull.hull);assertFalse(hull.armor);assertEquals(hull.cap,hull.raw);
                    assertEquals(repairs,hull.repairs);assertEquals("APPLIED",lastRepairReceipt(end));
                }else{assertEquals(.4f,hull.hull);assertEquals(.01f,hull.raw);assertEquals(0,hull.repairs);}
                assertEquals(.5f,hull.crew);assertEquals(.12f,hull.tracker.getCR());assertEquals(0,hull.overrideWrites);
                assertEquals(Map.of("crew",20f),end.world.cargoItems,"repair cannot fill a short crew or take crew from cargo");
                assertEquals(List.of(hull.member),end.world.ships,"repair retains the owner's exact original member");
            }
            for(var mirror:mirrors.values())assertEquals(0,mirror.repairs,"authority mirrors are never repaired in place of originals");
        }
        String lastRepairReceipt(End end){
            var receipts=(Map<?,?>)end.world.saved.getOrDefault("coop.sharedRewardReceipts.v1",Map.of());
            var entries=receipts.entrySet().stream().filter(e->e.getKey().toString().contains(":repair:"+end.id()+":"))
                    .map(e->e.getValue().toString()).toList();return entries.isEmpty()?null:entries.get(entries.size()-1);
        }
        void replayResolved(ObjectValue pool,Set<String> injured){
            var body=new ObjectValue().put("action","STATE").put("pool",pool);
            for(End end:all)if(players(pool).contains(end.id())){
                use(end);
                if(end!=room.host){var message=CoopD11BKExperienceTest.message(room.host,body);end.rewards.handle(message);end.rewards.handle(message);}
                new CoopSharedRewardService(end.net,end.session).tick();
                if(injured.contains(end.id())){
                    var hull=original.get(end);assertEquals(.42f,hull.hull);assertEquals(.02f,hull.raw);assertTrue(hull.armor);
                }
            }
        }
        void assertRepairCounts(Set<String> players,int expected){
            for(End end:all)assertEquals(players.contains(end.id())?expected:0,original.get(end).repairs);
        }
        @Override public void close(){room.close();}
    }
    static Set<String> players(ObjectValue pool){return CoopRewardCampaignLedger.strings(pool.getJSONArray("players"));}
    static Set<String> ownedRows(ObjectValue pool,String owner){
        var result=new LinkedHashSet<String>();var rows=pool.getJSONArray("items");
        for(int i=0;i<rows.length();i++){var row=rows.getJSONObject(i);assertEquals("REPAIR",row.getString("kind"));
            if(row.getString("fixedOwner").equals(owner))result.add(row.getString("id"));}
        return result;
    }
    static Set<String> rowOwners(ObjectValue pool){
        var owners=new LinkedHashSet<String>();var rows=pool.getJSONArray("items");
        for(int i=0;i<rows.length();i++)owners.add(rows.getJSONObject(i).getString("fixedOwner"));return owners;
    }

    private static void observe(Scene scene, String round, End end, String id, FleetMemberAPI mirror) {
        var key=new coop.combat.CoopBattleEntityId(end.id(),"fleet-member:"+id).wireKey();
        scene.room.host.rewards.observeRecoveryParticipant(scene.battle,round,key,
                Coop274RecoverySettlementTest.ship(mirror,new boolean[]{false}));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"2,leave","2,abort","2,child","3,leave","3,abort","3,child"})
    void v16ParentFlightDoesNotRepairUndeployedOldHullOrChargeItToTheChild(int seats,String path){
        try(var s=new Scene(seats)){
            var a=s.room.a;var all=s.roster(seats==2?1:3);
            var old=Scene.hull("724f");old.hull=.14235325f;old.raw=.04867654f;
            a.world.ships.add(old.member);
            var idle=Scene.hull("mirror-724f");idle.hull=.14235325f;idle.raw=.04867654f;
            s.side.ships.add(idle.member);
            s.owners.put(idle.member,new CoopSharedRewardService.RecoveryOwner(a.id(),"724f"));
            String first=s.round(724),pilot=s.original.get(a).member.getId();
            s.bind(first,all,false);
            for(End guest:s.all.subList(1,seats))
                observe(s,first,guest,s.original.get(guest).member.getId(),s.mirrors.get(guest).member);
            s.finish();
            if(path.equals("abort")){
                var cancel=s.room.host.rewards.repairsOnAbort(s.battle,first);
                cancel.run();cancel.run();
            }else{
                if(path.equals("child")){
                    String child=s.round(725);
                    s.bind(child,all,true);observe(s,child,a,"724f",idle.member);s.finish();
                }
                s.capture(all);s.capture(all);
            }
            var rows=new TreeMap<String,String>();
            for(var pool:s.pools())for(var id:ownedRows(pool,a.id()))
                assertNull(rows.put(id,pool.getString("repairEncounter")));
            assertEquals("round:"+first,rows.get("repair:"+a.id()+":"+pilot));
            assertEquals(path.equals("child")?"round:"+s.round(725):null,rows.get("repair:"+a.id()+":724f"));
            if(!path.equals("child")){
                for(var pool:s.pools())s.selectOwners(pool);
                assertEquals(1,s.original.get(a).repairs);
                assertEquals(0,old.repairs);assertEquals(.14235325f,old.hull);assertEquals(.04867654f,old.raw);
                assertEquals(20f,a.world.cargoItems.get("crew"));
            }
        }
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"deployed","retreated","namesake","reserve","foreign","replay"})
    void v16LocalRepairUsesTheReturnedOriginalAndNeverAReserveOrAReplay(String event){
        try(var s=new Scene(2)){
            var who=s.room.host;var owner=who.id();
            String first=s.round(944);
            var original=s.original.get(who).member;
            var reserve=Scene.hull("724f");who.world.ships.add(reserve.member);
            var players=s.roster(1);
            s.bind(first,players,false);
            observe(s,first,s.room.a,s.original.get(s.room.a).member.getId(),s.mirrors.get(s.room.a).member);
            s.finish();
            var returned=api(EngagementResultForFleetAPI.class,(m,a)->switch(m){
                case "getRetreated"->event.equals("retreated")?List.of(original):List.of();
                case "getDeployed"->switch(event){
                    case "deployed","foreign","replay" -> List.of(original);
                    case "namesake" -> List.of(Scene.hull(original.getId()).member);
                    default -> List.of();
                };
                case "getReserves"->List.of(reserve.member);
                default->null;
            });
            who.rewards.observeReturnedHulls(s.battle,returned);
            var wrong=api(EngagementResultForFleetAPI.class,(m,a)->List.of(reserve.member));
            who.rewards.observeReturnedHulls(event.equals("foreign")?Coop274RecoverySettlementTest.battle():s.battle,wrong);
            if(event.equals("replay")){
                s.bind(s.round(945),players,true);
                who.rewards.observeReturnedHulls(s.battle,returned);
                s.finish();
            }
            s.capture(players);
            var local=new TreeMap<String,String>();
            for(var pool:s.pools())for(var id:ownedRows(pool,owner))
                assertNull(local.put(id,pool.getString("repairEncounter")));
            if(event.equals("reserve")||event.equals("namesake"))assertTrue(local.isEmpty());
            else assertEquals(Map.of("repair:"+owner+":"+original.getId(),"round:"+first),local);
            assertEquals(0,reserve.repairs);
        }
    }

    @org.junit.jupiter.api.Test void f29CancelledChildOffersOriginalRepairsOnlyOnce(){
        try(var s=new Scene(2)){
            var roster=s.roster(1);String parent=s.round(1220);
            s.bind(parent,roster,false);s.finish();
            var cancel=s.room.host.rewards.repairsOnAbort(s.battle,parent);
            assertTrue(s.pools().isEmpty());cancel.run();cancel.run();
            assertEquals(1,s.pools().size());
            assertEquals("round:"+parent,s.pools().get(0).getString("repairEncounter"));
        }
    }

    @org.junit.jupiter.api.Test void f35RepairMustFollowTheExactLossEvenWithoutLocalPermit(){
        try(var scene=new Scene(2)){
            var seats=scene.roster(1);String battle=scene.round(1022);
            scene.bind(battle,seats,false);scene.capture(seats);
            var pool=scene.pools().get(0);var guest=scene.room.a;
            var saved=new HashSet<String>();guest.rewards.setLossReady(saved::contains);
            saved.add("shared:"+scene.round(1023)+":"+guest.id());
            scene.selectOwners(pool);
            assertEquals(0,scene.original.get(guest).repairs);
            saved.add("shared:"+battle+":"+guest.id());
            scene.use(guest);guest.rewards.tick();guest.rewards.tick();
            assertEquals(1,scene.original.get(guest).repairs);
        }
    }

    @TestFactory Collection<DynamicTest> aNewAcceptedRoundOnTheSameNativeBattleOffersNewDamageAgain(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int mask=0;mask<(1<<(count-1));mask++){
            int size=count,selected=mask;tests.add(DynamicTest.dynamicTest(size+"p H+guest-mask="+mask+" same native Battle, two accepted rounds",()->{
                try(var scene=new Scene(size)){
                    var actual=scene.roster(selected);scene.bind(scene.round(1),actual,false);scene.capture(actual);
                    assertEquals(1,scene.pools().size());var first=scene.pools().get(0);
                    assertEquals(actual,players(first));assertEquals(actual,rowOwners(first));
                    scene.capture(actual);assertEquals(1,scene.pools().size(),"the same round cannot offer duplicate repair rows");
                    scene.selectOwners(first);scene.assertRepaired(actual,1);
                    first=scene.pool(first.getString("id"));scene.injury(actual);
                    scene.capture(actual);assertEquals(1,scene.pools().size(),"new damage within the same round still has one owner choice");
                    scene.replayResolved(first,actual);scene.assertRepairCounts(actual,1);
                    scene.finish();scene.bind(scene.round(2),actual,true);scene.capture(actual);
                    assertEquals(2,scene.pools().size(),"a genuinely new accepted round needs a new selectable repair, despite identical native seed/target");
                    String firstId=first.getString("id");var second=scene.pools().stream().filter(p->!p.getString("id").equals(firstId)).findFirst().orElseThrow();
                    assertEquals(actual,players(second));assertEquals(actual,rowOwners(second));
                    assertFalse(second.getBoolean("resolved"),"round two must wait for the owners' new choices");
                    scene.capture(actual);assertEquals(2,scene.pools().size());scene.selectOwners(second);scene.assertRepaired(actual,2);
                    scene.injury(actual);scene.replayResolved(first,actual);scene.replayResolved(scene.pool(second.getString("id")),actual);scene.assertRepairCounts(actual,2);
                    for(End end:scene.all)if(!actual.contains(end.id()))assertFalse(end.world.saved.containsKey(CoopSharedRewardService.ROOT),"an uncommitted room member receives neither repairs nor a reward page");
                }
            }));
        }
        return tests;
    }

    @TestFactory Collection<DynamicTest> historicalOwnersKeepTheirOriginalRoundWithoutJoiningTheCurrentRepairPool(){
        var tests=new ArrayList<DynamicTest>();
        for(int count:List.of(2,3,4))for(int mask=0;mask<(1<<(count-1))-1;mask++){
            int size=count,selected=mask;tests.add(DynamicTest.dynamicTest(size+"p inherited H+guest-mask="+mask+" excludes historical owners",()->{
                try(var scene=new Scene(size)){
                    var firstPlayers=scene.roster((1<<(size-1))-1);var currentPlayers=scene.roster(selected);
                    scene.bind(scene.round(1),firstPlayers,false);scene.finish();
                    scene.bind(scene.round(2),currentPlayers,true);scene.capture(currentPlayers);
                    assertEquals(2,scene.pools().size(),"current survivors and departed previous-round owners have separate choices even with the same empty host permit");
                    var current=scene.pools().stream().filter(p->players(p).equals(currentPlayers)).findFirst().orElseThrow();
                    var historical=scene.pools().stream().filter(p->players(p).equals(firstPlayers)).findFirst().orElseThrow();
                    var departed=new LinkedHashSet<>(firstPlayers);departed.removeAll(currentPlayers);
                    assertEquals(currentPlayers,rowOwners(current));assertEquals(departed,rowOwners(historical));
                    assertNotEquals(current.getString("repairEncounter"),historical.getString("repairEncounter"));
                    scene.flush();scene.use(scene.room.host);
                    String foreign=historical.getJSONArray("items").getJSONObject(0).getString("id");
                    assertThrows(IllegalArgumentException.class,()->scene.room.host.rewards.submitChoice(historical.getString("id"),Set.of(foreign)));
                    for(End end:scene.all)if(departed.contains(end.id())){
                        scene.use(end);assertThrows(IllegalArgumentException.class,()->end.rewards.submitChoice(current.getString("id"),Set.of()));
                    }
                    scene.capture(currentPlayers);assertEquals(2,scene.pools().size(),"history does not get recaptured under the current round");
                    scene.selectOwners(current);scene.selectOwners(historical);scene.assertRepaired(firstPlayers,1);
                    scene.capture(currentPlayers);assertEquals(2,scene.pools().size());
                    scene.injury(firstPlayers);scene.replayResolved(scene.pool(current.getString("id")),firstPlayers);
                    scene.replayResolved(scene.pool(historical.getString("id")),firstPlayers);scene.assertRepairCounts(firstPlayers,1);
                }
            }));
        }
        return tests;
    }

    @Test void anUnboundLegacyEncounterRetainsItsOriginalSameEncounterDeduplication(){
        try(var scene=new Scene(2)){
            var onlyHost=Set.of(scene.room.host.id());scene.use(scene.room.host);
            scene.room.host.rewards.captureDamagedFleetRepairs(onlyHost,"legacy-one");scene.selectOwners(scene.pools().get(0));
            scene.assertRepaired(onlyHost,1);scene.injury(onlyHost);scene.use(scene.room.host);
            scene.room.host.rewards.captureDamagedFleetRepairs(onlyHost,"legacy-one");assertEquals(1,scene.pools().size());
            scene.room.host.rewards.captureDamagedFleetRepairs(onlyHost,"legacy-two");assertEquals(2,scene.pools().size());
        }
    }
}
