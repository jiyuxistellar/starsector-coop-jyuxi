package coop.rewards;

import com.fs.starfarer.api.*;
import com.fs.starfarer.api.campaign.*;
import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import coop.combat.CoopBattleEntityId;
import coop.session.CoopSessionState;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import static coop.rewards.CoopD11AHRewardAuthorityTest.*;
import static coop.rewards.CoopRepairRoundMembership295Test.*;
import static coop.rewards.CoopRoundCustody033Test.enemy;
import static coop.rewards.CoopRoundPayout52Test.*;
import static coop.rewards.CoopSharedRewardServiceTest.*;
import static org.junit.jupiter.api.Assertions.*;

/** H/A/B have separate original fleets and stores. Only native asset and transport APIs are doubles. */
public final class PaidAbort54 implements AutoCloseable {
    private final FactoryAPI oldFactory=Global.getFactory();
    private final SettingsAPI oldSettings=Global.getSettings();
    private final CoopD11BKExperienceTest.Game room=new CoopD11BKExperienceTest.Game(3);
    private final End host=room.host;
    private final Map<End,CoopRepairReadiness273Test.Hull> hulls=new LinkedHashMap<>(), mirrors=new LinkedHashMap<>();
    private final World side=new World();
    private final BattleAPI battle=api(BattleAPI.class,(m,a)->switch(m){
        case "getPlayerSide","getPlayerSideSnapshot" -> List.of(side.fleet);
        case "isInvolved","isPlayerInvolved" -> true;
        default -> null;
    });
    private final CampaignFleetAPI fleet=api(CampaignFleetAPI.class,(m,a)->switch(m){
        case "getBattle" -> battle;
        case "getFleetData" -> host.world.fleetData;
        case "getCargo" -> host.world.cargo;
        default -> null;
    });
    private final SectorAPI original=view(host.world.saved);
    private final List<Wire> replay=new ArrayList<>();
    private final Map<String,AtomicInteger> points=new LinkedHashMap<>();
    private String winner,repairPool;
    public PaidAbort54(){
        installShipFactory();
        for(var e:room.all){
            points.put(e.id(),new AtomicInteger(20));
            e.world.credits.set(500);
            e.world.cargoItems.put("supplies",55f);
            var hull=Scene.hull("original-"+e.id());
            hulls.put(e,hull);
            e.world.ships.add(hull.member);
            if(e==host)continue;
            var mirror=Scene.hull("mirror-"+e.id());
            mirrors.put(e,mirror);
            side.ships.add(mirror.member);
        }
        host.rewards.setRecoveryOwner(ship->{
            for(var e:room.guests)if(mirrors.get(e).member==ship)
                return new CoopSharedRewardService.RecoveryOwner(e.id(),hulls.get(e).member.getId());
            return null;
        });
        useHost();
    }
    public void close(){room.close();Global.setSettings(oldSettings);Global.setFactory(oldFactory);}
    public SectorAPI view(Map<String,Object> store){
        return api(SectorAPI.class,(m,a)->switch(m){
            case "getPlayerFleet" -> fleet;
            case "getPersistentData" -> store;
            case "getPlayerStats" -> host.world.characterStats;
            default -> null;
        });
    }
    public void useHost(){Global.setSector(original);}
    public CoopSessionState session(){return host.session;}
    public Map<String,Object> store(){return host.world.saved;}
    public BattleAPI battle(){return battle;}
    public String a(){return room.a.id();}
    public String b(){return room.b.id();}
    public CoopSharedRewardService service(){return host.rewards;}
    public AtomicInteger points(String id){return points.get(id);}
    public Map<String,String> wallet(String id){
        var e=room.all.stream().filter(t->t.id().equals(id)).findFirst().orElseThrow();
        return Map.of("storyPoints",""+points(id).get(),"credits",Float.toHexString(e.world.credits.get()),
                "supplies",Float.toHexString(e.world.cargoItems.get("supplies")));
    }
    public void victory(String round,boolean inherited,boolean payOut){
        useHost();
        var s=service();
        var all=Set.of(host.id(),a(),b());
        s.bindRecoveryEncounter(battle,round,all,"",inherited);
        for(var e:room.guests){
            String key=new CoopBattleEntityId(e.id(),"fleet-member:"+hulls.get(e).member.getId()).wireKey();
            s.observeRecoveryParticipant(battle,round,key,Coop274RecoverySettlementTest.ship(mirrors.get(e).member,new boolean[]{false}));
        }
        var captured=enemy("salvage-"+round);
        s.nativeLosses(battle,payOut?List.of(captured):List.of());
        s.finishRecoveryRound(battle);
        s.observeReturnedHulls(battle,api(EngagementResultForFleetAPI.class,(m,a)->
                m.equals("getDeployed")?List.of(hulls.get(host).member):List.of()));
        assertEquals(all,s.freezeHostedParticipation(battle,round,true));
        if(!payOut)return;
        winner=round;
        room.xp(host).xp+=701;
        s.captureBattleExperience(battle,"native","",all,701);
        host.world.credits.add(2603);
        s.inNativeEncounter(battle,"",()->{
            s.captureGeneratedCredits(2603,all);
            s.captureCargo(loot(new ArrayList<>(List.of(stack("fuel",58)))),()->{},all);
            s.captureShips(List.of(captured),host.world.ships::addAll,all);
        });
        flush();
        assertEquals(3,pools().size());
        for(var pool:pools()){
            assertEquals(all,players(pool));
            var id=pool.getString("id");
            var items=CoopRewardPoolSettlement.itemIds(pool.getJSONArray("items"));
            for(var e:room.all){
                e.use();e.rewards.submitChoice(id,e==room.a?items:Set.of());
            }
        }
        flush();
        assertTrue(pools().stream().allMatch(p->p.getBoolean("resolved")));
        useHost();
    }
    private List<CoopRewardJson.ObjectValue> pools(){return CoopCrossRoundRecovery285Test.pools(host);}
    private void flush(){
        for(var e:room.guests)room.deliver(e,host);
        replay.addAll(host.net.queue);
        for(var e:room.guests)room.deliver(host,e);
        for(var e:room.guests)room.deliver(e,host);
        for(var e:room.guests)room.deliver(host,e);
        useHost();
    }
    public int repairs(){return (int)pools().stream().filter(p->p.has("repairEncounter")).count();}
    public void claimRepairs(String round){
        useHost();
        service().tick();
        flush();
        var rows=pools().stream().filter(p->p.has("repairEncounter")).toList();
        assertEquals(1,rows.size());
        var pool=rows.get(0);
        assertEquals("round:"+round,pool.getString("repairEncounter"));
        assertEquals(3,pool.getJSONArray("items").length());
        repairPool=pool.getString("id");
        for(var e:room.all){
            var ids=ownedRows(pool,e.id());
            assertEquals(Set.of("repair:"+e.id()+":"+hulls.get(e).member.getId()),ids);
            e.use();e.rewards.submitChoice(pool.getString("id"),ids);
        }
        flush();
        assertEquals(4,pools().size());
        assertTrue(pools().stream().allMatch(p->p.getBoolean("resolved")));
    }
    public void check(String payer,boolean repaired){check(payer,repaired,false);}
    private void check(String payer,boolean repaired,boolean laterDamage){
        for(var e:room.all){
            assertEquals(e.id().equals(payer)?19:20,points(e.id()).get());
            assertEquals(701,room.xp(e).xp);assertEquals(e==host?0:1,room.xp(e).adds);
            assertEquals(e==room.a?3103:500,e.world.credits.get());
            assertEquals(e==room.a?Map.of("supplies",55f,"fuel",58f):Map.of("supplies",55f),e.world.cargoItems);
            var hull=hulls.get(e);
            assertEquals(e==room.a?List.of(hull.member.getId(),"salvage-"+winner):List.of(hull.member.getId()),ids(e));
            assertTrue(e.world.ships.contains(hull.member));
            assertEquals(repaired?1:0,hull.repairs);
            if(repaired){
                var journal=(Map<?,?>)e.world.saved.get("coop.sharedRewardReceipts.v1");
                assertEquals("APPLIED",journal.get(repairPool+":repair:"+e.id()+":"+hull.member.getId()));
            }
            assertEquals(laterDamage?.42f:repaired?1f:.4f,hull.hull);
            assertEquals(laterDamage?.02f:repaired?hull.cap:.01f,hull.raw);
            assertEquals(laterDamage||!repaired,hull.armor);
            assertEquals(0,hull.overrideWrites);
            if(e!=host)assertEquals(0,mirrors.get(e).repairs);
        }
    }
    @SuppressWarnings("unchecked")
    public void restoreAndReplay(String payer){
        for(var hull:hulls.values()){
            hull.hull=.42f;hull.raw=.02f;hull.armor=true;
        }
        var xml=new XStream(new DomDriver());
        for(var e:room.all){
            var data=e.world.saved;
            var fresh=(Map<String,Object>)xml.fromXML(xml.toXML(data));
            data.clear();data.putAll(fresh);
            e.rewards=new CoopSharedRewardService(e.net,e.session);
        }
        for(var e:room.guests){
            e.use();
            for(var w:List.copyOf(replay))if(w.to().equals(e.id()))e.rewards.handle(w.message());
            e.rewards.tick();
        }
        useHost();service().tick();flush();
        assertEquals(4,pools().size());
        check(payer,true,true);
    }
}
