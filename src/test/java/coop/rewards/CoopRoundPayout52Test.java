package coop.rewards;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.BattleAPI;
import com.fs.starfarer.api.combat.ShipHullSpecAPI;
import com.fs.starfarer.api.fleet.FleetMemberAPI;
import coop.combat.*;
import coop.net.CoopMessages;
import java.lang.reflect.Proxy;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static coop.rewards.CoopCrossRoundRecovery285Test.*;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopD11BKExperienceTest.Game;
import static coop.rewards.CoopD11DWDamagedRepairTest.Damaged;
import static coop.rewards.CoopRoundCustody033Test.enemy;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** Separate campaigns, original host/guest reward handlers. No launch or native campaign persistence. */
class CoopRoundPayout52Test {
    private final FactoryAPI factory=Global.getFactory();
    private final SettingsAPI settings=Global.getSettings();

    static void installShipFactory() {
        Global.setFactory(api(FactoryAPI.class,(m,a)->{
            if(!m.equals("createFleetMember"))return null;
            var base=ship();
            var id=new AtomicReference<>("fresh");
            return (FleetMemberAPI)Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),
                    new Class[]{FleetMemberAPI.class},(p,method,args)->switch(method.getName()){
                        case "setId" -> {id.set((String)args[0]);yield null;}
                        case "getId" -> id.get();
                        case "equals" -> p==args[0];
                        case "hashCode" -> System.identityHashCode(p);
                        default -> method.invoke(base,args);
                    });
        }));
        Global.setSettings(api(SettingsAPI.class,(m,a)->switch(m){
            case "createEmptyVariant" -> ship().getVariant();
            case "getHullSpec" -> ship().getHullSpec();
            case "getCurrentState" -> GameState.CAMPAIGN;
            default -> null;
        }));
    }

    @BeforeEach void start(){installShipFactory();}
    @AfterEach void restore(){Global.setSettings(settings);Global.setFactory(factory);}

    static void observe(CoopSharedRewardService service,BattleAPI battle,String round,End seat,String id) {
        service.observeRecoveryParticipant(battle,round,new CoopBattleEntityId(seat.id(),id).wireKey(),
                Coop274RecoverySettlementTest.ship(enemy(id),new boolean[]{false}));
    }
    static List<String> ids(End e){return e.world.ships.stream().map(FleetMemberAPI::getId).sorted().toList();}

    @Test void f01PartialRecoveryReplayMustNotCreateAnotherPoolForTheSameHull(){
        try(var p=new Game(3)){
            var s=p.host.rewards;
            var battle=Coop274RecoverySettlementTest.battle();
            var first=Set.of(p.host.id(),p.a.id(),p.b.id());
            var next=Set.of(p.host.id(),p.a.id());
            var deployed=new coop.combat.HostedPayoutExpiry52(p.host.session,"opening",Set.of(p.a.id(),p.b.id()),1);
            s.bindRecoveryEncounter(battle,"opening",first,"");
            observe(s,battle,"opening",p.a,"A1");
            for(int i=0;i<3;i++){
                String member="B"+i;
                s.observeRecoveryParticipant(battle,"opening",deployed.deploy(p.b.id(),member),
                        Coop274RecoverySettlementTest.ship(enemy(member),new boolean[]{false}));
            }
            deployed.expire(p.b.id());
            assertEquals(first,deployed.win(p.a.id()));
            var lost=List.of(enemy("6168"),enemy("616a"));
            s.nativeLosses(battle,lost);
            var outcome=s.finishRecoveryRound(battle).stream().filter(x->p.b.id().equals(x.ownerPlayerId())).findFirst().orElseThrow();
            assertEquals(3,outcome.survivors().size());
            assertEquals(first,s.freezeHostedParticipation(battle,"opening",true));
            p.host.session.peerRegistry().remove(p.b.id());
            var continued=new coop.combat.HostedPayoutExpiry52(p.host.session,"pursuit",Set.of(p.a.id()),61000);
            s.bindRecoveryEncounter(battle,"pursuit",next,"",true);
            observe(s,battle,"pursuit",p.a,"A2");
            var last=enemy("6174");
            s.nativeLosses(battle,List.of(lost.get(0),lost.get(1),last));
            s.finishRecoveryRound(battle);
            assertEquals(next,s.freezeHostedParticipation(battle,"pursuit",true));
            assertEquals(next,continued.win(p.a.id()));
            var calls=new ArrayList<List<String>>();
            java.util.function.Consumer<List<FleetMemberAPI>> capture=list->s.inNativeEncounter(battle,"",()->
                    s.captureShips(list,items->{
                        calls.add(items.stream().map(FleetMemberAPI::getId).toList());
                        p.host.world.ships.addAll(items);
                    },next));
            capture.accept(List.of(lost.get(0),last));
            capture.accept(lost);
            capture.accept(List.of(lost.get(1)));
            assertEquals(List.of(List.of("6168","6174"),List.of("616a")),calls,"never re-enter native recovery for an escrowed ship");
            assertEquals(3,pools(p.host).size());
            p.host.session.hostAcceptGuest(new coop.session.CoopPlayerInfo(p.b.id(),"B"),3);
            p.host.session.hostAcceptHandshakeForPeer(p.b.id());
            p.host.net.queue.clear();
            for(var e:p.guests){e.use();e.rewards.tick();}
            p.deliverAll();
            for(var pool:pools(p.host)){
                String id=pool.getString("id"),item=pool.getJSONArray("items").getJSONObject(0).getString("id");
                boolean child=item.equals("ship-6174");
                assertEquals(child?next:first,players(pool));
                p.host.use();s.submitChoice(id,child?Set.of(item):Set.of());
                p.a.use();p.a.rewards.submitChoice(id,Set.of());
                p.b.use();
                if(child)assertThrows(IllegalArgumentException.class,()->p.b.rewards.submitChoice(id,Set.of(item)));
                else p.b.rewards.submitChoice(id,Set.of(item));
            }
            var replay=messages(p.b,"CLAIM");
            assertEquals(2,replay.size());
            p.deliverAll();
            p.host.use();for(var claim:replay)s.handle(claim);
            p.deliverAll();
            assertEquals(List.of("6168","616a"),ids(p.b));
            assertEquals(List.of("6174"),ids(p.host));
            assertTrue(ids(p.a).isEmpty());
        }
    }

    @Test void f17FiveRepairsTwoRescuesOnlyProvedDestructionRetiresTheOwnersRows(){
        try(var p=new Game(2)){
            var owner=p.a.id();
            var round=CoopBattleIdentity.createId(p.host.session.sessionId(),p.host.id(),717);
            String ledger="shared:"+round+":"+owner;
            var keys=List.of("5b58","5c16","5c18","5c20","5c22");
            var originals=keys.stream().map(Damaged::new).toList();
            for(var d:originals)p.host.world.ships.add(d.member);
            p.host.rewards.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(owner,m.getId()));
            p.host.rewards.captureDamagedFleetRepairs(Set.of(owner,p.host.id()),"round:"+round);
            p.deliver(p.host,p.a);
            var items=CoopRewardPoolSettlement.itemIds(p.pool().getJSONArray("items"));
            String pool=p.pool().getString("id");
            assertEquals(5,items.size());
            p.a.rewards.submitChoice(pool,items);
            var rescued=new Damaged("rescue");
            var other=new Damaged("5c20");
            var replacement=(FleetMemberAPI)Proxy.newProxyInstance(FleetMemberAPI.class.getClassLoader(),
                    new Class[]{FleetMemberAPI.class},(x,m,a)->m.getName().equals("getHullSpec")?
                            api(ShipHullSpecAPI.class,(f,v)->f.equals("getHullId")?"lasher":null):m.invoke(other.member,a));
            p.a.world.ships.addAll(List.of(rescued.member,replacement));
            p.a.world.credits.set(113);
            p.a.world.saved.put("coop.appliedSharedLoss:"+ledger,true);
            p.deliverAll();
            var receipts=(Map<?,?>)p.a.world.saved.get("coop.sharedRewardReceipts.v1");
            String prefix=pool+":repair:"+owner+":";
            assertEquals(0,other.repairs.get(),"a namesake rescue cannot use the absent original's repair");
            for(var id:keys)assertNull(receipts.get(prefix+id));
            var loss=new CoopAllyBattleOutcome(owner,keys.subList(0,3),List.of());
            p.a.world.saved.put("coop.confirmedHullLoss:"+ledger,CoopMessages.allyBattleResult(
                    p.host.session.sessionId(),1,1,ledger,p.host.id(),loss).payloadJson());
            p.a.use();p.a.rewards.tick();
            for(int i=0;i<5;i++)assertEquals(i<3?"LOST_HULL":null,receipts.get(prefix+keys.get(i)));
            p.a.world.ships.remove(1);
            p.a.world.ships.add(originals.get(3).member);
            p.a.rewards=new CoopSharedRewardService(p.a.net,p.a.session);
            p.a.rewards.tick();p.a.rewards.tick();
            assertEquals(1,originals.get(3).repairs.get());
            assertEquals("APPLIED",receipts.get(prefix+keys.get(3)));
            assertNull(receipts.get(prefix+keys.get(4)));
            assertEquals(0,rescued.repairs.get());assertEquals(0,other.repairs.get());
            assertEquals(113,p.a.world.credits.get());
        }
    }

    @Test void f17ConfirmedFiveShipLossRetiresOldRepairsWithoutTouchingEitherRescue()throws Exception{
        try(var p=new Game(2)){
            String owner=p.a.id(),pilot=p.host.id();
            String round=CoopBattleIdentity.createId(p.host.session.sessionId(),pilot,718);
            String ledger="shared:"+round+":"+owner;
            var ids=List.of("5b58","5c16","5c18","5c20","5c22");
            var roster=Set.of(owner,pilot);
            for(String id:ids){
                p.host.world.ships.add(new Damaged(id).member);
                p.a.world.ships.add(enemy(id));
            }
            var s=p.host.rewards;
            s.setRecoveryOwner(m->new CoopSharedRewardService.RecoveryOwner(owner,m.getId()));
            s.captureDamagedFleetRepairs(roster,"round:"+round);
            p.deliver(p.host,p.a);
            var selected=CoopRewardPoolSettlement.itemIds(p.pool().getJSONArray("items"));
            var pool=p.pool().getString("id");
            p.a.rewards.submitChoice(pool,selected);
            p.deliver(p.a,p.host);
            var b=Coop274RecoverySettlementTest.battle();
            s.bindRecoveryEncounter(b,round,roster,"");
            for(var id:ids)s.observeRecoveryParticipant(b,round,new CoopBattleEntityId(owner,id).wireKey(),
                    Coop274RecoverySettlementTest.ship(enemy(id),new boolean[]{true}));
            assertEquals(ids,s.finishRecoveryRound(b).get(0).destroyedMemberIds());
            s.tick();
            var packet=messages(p.host,"LOSS_STATE").get(0);
            p.host.net.queue.removeIf(w->w.message()==packet);
            var replacement=new Damaged("5b58");
            var rescue=new Damaged("new-rescue");
            p.a.use();p.a.world.credits.set(87);
            coop.net.CoopPayoutCut52Test.applyAndReplayLoss(p.a.net,p.a.session,packet,()->{
                assertTrue(p.a.world.ships.isEmpty());
                assertEquals(true,p.a.world.saved.get("coop.appliedSharedLoss:"+ledger));
                for(var id:ids)assertTrue(CoopSharedRewardService.confirmedLoss(
                        p.a.world.saved,owner,"round:"+round,pilot,id));
                p.a.world.ships.addAll(List.of(replacement.member,rescue.member));
            });
            assertEquals(2,p.a.world.ships.size(),"duplicate loss must not remove a namesake rescue");
            p.a.rewards.setLossReady(id->Boolean.TRUE.equals(p.a.world.saved.get("coop.appliedSharedLoss:"+id)));
            p.deliver(p.host,p.a);p.a.rewards.tick();
            assertEquals(0,rescue.repairs.get());
            assertEquals(0,replacement.repairs.get(),"old repair followed the reused member id after confirmed destruction");
            assertEquals(87,p.a.world.credits.get());
            var receipts=(Map<?,?>)p.a.world.saved.get("coop.sharedRewardReceipts.v1");
            for(String id:ids)assertEquals("LOST_HULL",receipts.get(pool+":repair:"+owner+":"+id));
            System.out.println("F17 confirmed loss="+ids+" rescues=2 repair writes=0 retired=5 credits=87");
        }
    }

    @Test void f02MissingNativeCreditWriteDoesNotDoubleThePilot(){
        try(var p=new Game(2)){
            var dropped=new AtomicBoolean();
            p.host.world.saved.put(CoopSharedBattleExperience.RECEIPTS,new LinkedHashMap<String,String>(){
                @Override public String put(String key,String value){
                    return dropped.getAndSet(true)?super.put(key,value):null;
                }
            });
            p.gain(p.host,"lost-credit","",Set.of(p.host.id(),p.a.id()),1122);
            p.deliverAll();
            assertTrue(dropped.get());
            assertEquals(1122,p.xp(p.host).xp,"native gain already landed");
            assertEquals(0,p.xp(p.host).adds);
            assertEquals(1122,p.xp(p.a).xp);
        }
    }
}
