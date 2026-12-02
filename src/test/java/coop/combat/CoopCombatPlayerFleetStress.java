package coop.combat;

import com.fs.starfarer.api.combat.*;
import com.fs.starfarer.api.loading.*;
import coop.net.*;
import org.lwjgl.util.vector.Vector2f;
import java.lang.management.ManagementFactory;
import java.lang.reflect.Proxy;
import java.nio.file.*;
import java.util.*;
import java.util.function.BiFunction;

/** Standalone final-JAR pressure standard; real capture/codec/authentication, no native FPS claim.
 * Recovered source. Historical reports were lost and are not reconstructed or claimed here. */
public final class CoopCombatPlayerFleetStress {
    static final String SESSION="stress-s",BATTLE="stress-b",HOST="host";
    static final List<String> PLAYERS=List.of(HOST,"guest-A","guest-B","guest-C");
    static final int STEP=33,LONG_TICKS=3640;
    static final long START=100_000;
    // Owned by one standalone JVM invocation, never by a native game session.
    static final List<String> failures=new ArrayList<>(),rows=new ArrayList<>();
    static final com.sun.management.ThreadMXBean CPU=(com.sun.management.ThreadMXBean)ManagementFactory.getThreadMXBean();
    static final long THREAD=Thread.currentThread().getId();
    static void check(boolean condition,String message){if(!condition&&!failures.contains(message))failures.add(message);}
    static String id(String owner,String member){return new CoopBattleEntityId(owner,"fleet-member:"+member).wireKey();}
    static long cpu(){return CPU.isCurrentThreadCpuTimeSupported()?CPU.getCurrentThreadCpuTime():0;}
    static long alloc(){return CPU.isThreadAllocatedMemorySupported()?CPU.getThreadAllocatedBytes(THREAD):0;}
    static long gc(){return ManagementFactory.getGarbageCollectorMXBeans().stream().mapToLong(b->Math.max(0,b.getCollectionTime())).sum();}
    static final class Times {
        final String name;final List<Long> wall=new ArrayList<>();long cpu,allocated;
        Times(String name){this.name=name;}
        void add(long start,long c,long a){wall.add(System.nanoTime()-start);cpu+=cpu()-c;allocated+=Math.max(0,alloc()-a);}
        void record(){var sorted=wall.stream().mapToLong(Long::longValue).sorted().toArray();if(sorted.length==0)return;
            rows.add("timing,"+name+",samples="+sorted.length+",p50Ns="+at(sorted,.5)+",p95Ns="+at(sorted,.95)+",p99Ns="+at(sorted,.99)+",maxNs="+sorted[sorted.length-1]+",cpuNs="+cpu+",allocatedBytes="+allocated);}
        static long at(long[] a,double p){return a[Math.min(a.length-1,(int)Math.ceil(a.length*p)-1)];}
    }
    @SuppressWarnings("unchecked") static <T>T api(Class<T> type,BiFunction<String,Object[],Object> calls){
        return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},(proxy,method,args)->{
            if(method.getDeclaringClass()==Object.class)return switch(method.getName()){
                case "hashCode"->System.identityHashCode(proxy);case "equals"->proxy==args[0];default->type.getSimpleName()+"@"+System.identityHashCode(proxy);};
            Object value=calls.apply(method.getName(),args==null?new Object[0]:args);if(value!=null)return value;
            Class<?> r=method.getReturnType();if(!r.isPrimitive()||r==void.class)return null;
            if(r==boolean.class)return false;if(r==float.class)return 0f;if(r==double.class)return 0d;if(r==long.class)return 0L;
            if(r==byte.class)return (byte)0;if(r==short.class)return (short)0;if(r==char.class)return (char)0;return 0;
        });
    }
    static final class Scene implements AutoCloseable {
        final int players,mains,total;int tick;
        final List<ShipAPI> ships=new ArrayList<>();final List<MissileAPI> missiles=new ArrayList<>();
        final List<DamagingProjectileAPI> shots=new ArrayList<>();final List<BeamAPI> beams=new ArrayList<>();
        final Map<ShipAPI,String> mapped=new IdentityHashMap<>();final Map<String,String> owners=new LinkedHashMap<>();
        final Set<String> retired=new HashSet<>(),mainIds=new LinkedHashSet<>(),specs=new LinkedHashSet<>();
        final CoopCombatAuthorityCapture capture=new CoopCombatAuthorityCapture();final CombatEngineAPI engine;
        Scene(int players){this(players,false);}
        Scene(int players,boolean allCapitals){this.players=players;mains=players*15+15+4;total=mains+128+512+1024;
            for(int p=0;p<players;p++)for(int n=0;n<15;n++){
                String player=PLAYERS.get(p),member=player+"-"+n,entity=id(player,member);ShipAPI s=ship(member,allCapitals?0:n,false,false,0);
                ships.add(s);mapped.put(s,entity);owners.put(entity,player);mainIds.add(entity);
            }
            for(int n=0;n<15;n++){String member="enemy-"+n;ships.add(ship(member,allCapitals?0:n,false,false,1));mainIds.add(id(HOST,member));}
            for(int n=0;n<4;n++){String member="station-"+n;ships.add(ship(member,n<2?0:9,false,true,1));mainIds.add(new CoopBattleEntityId(HOST,"engine-part:"+member).wireKey());}
            for(int n=0;n<128;n++)ships.add(ship("fighter-"+n,n,true,false,n%2));
            for(int n=0;n<512;n++){final int index=n;String spec=(n<64?"mine-":"missile-")+n;specs.add(spec);var m=api(MissileAPI.class,(name,args)->projectile(name,index,spec,true));missiles.add(m);shots.add(m);}
            for(int n=0;n<1024;n++){final int index=n;String spec="bullet-"+n;specs.add(spec);shots.add(api(DamagingProjectileAPI.class,(name,args)->projectile(name,index,spec,false)));}
            for(int n=0;n<96;n++){final int index=n;ShipAPI source=ships.get(n%mains);WeaponAPI weapon=source.getAllWeapons().get(0);
                beams.add(api(BeamAPI.class,(name,args)->switch(name){case "getSource"->source;case "getWeapon"->weapon;case "getFrom"->new Vector2f(index*7+tick,20);case "getTo"->new Vector2f(index*7+tick+600,100);case "getWidth"->6f;case "getBrightness"->1f;case "getCoreColor"->java.awt.Color.WHITE;default->null;}));}
            ShipAPI controlled=ships.get(0);
            engine=api(CombatEngineAPI.class,(name,args)->switch(name){case "getShips"->ships;case "getMissiles"->missiles;case "getProjectiles"->shots;case "getBeams"->beams;case "getPlayerShip"->controlled;case "getTotalElapsedTime"->tick*STEP/1000f;default->null;});
        }
        Object projectile(String name,int n,String spec,boolean missile){return switch(name){
            case "getProjectileSpecId"->spec;case "getSource"->ships.get(n%mains);case "getLocation"->new Vector2f(n*13+tick*2,n%13*47);
            case "getVelocity"->new Vector2f(missile?180:500,5);case "getFacing"->10f;case "getOwner"->n%2;
            case "isMine"->spec.startsWith("mine-");case "isFizzling"->false;case "getFlightTime"->tick*STEP/1000f;case "getMass"->1f;default->null;};}
        ShipAPI ship(String member,int shape,boolean fighter,boolean station,int side){
            int tier=shape<4?0:shape<8?1:shape<12?2:3;
            int cells=fighter?3:new int[]{20,15,10,5}[tier],guns=fighter?2:station?(tier==0?24:8):new int[]{20,14,8,4}[tier];
            float[][] grid=new float[cells][cells];for(int x=0;x<cells;x++)for(int y=0;y<cells;y++)grid[x][y]=25+(member.hashCode()&31)+((x*31+y*17)%97)*.25f;
            var armor=api(ArmorGridAPI.class,(name,args)->name.equals("getGrid")?grid:null);
            var flux=api(FluxTrackerAPI.class,(name,args)->switch(name){case "getCurrFlux"->1000f+tick%100;case "getHardFlux"->500f;default->null;});
            var spec=api(ShipHullSpecAPI.class,(name,args)->switch(name){case "getHullId"->fighter?"talon":new String[]{"onslaught","eagle","hammerhead","wolf"}[tier];case "getHullSize"->fighter?ShipAPI.HullSize.FIGHTER:new ShipAPI.HullSize[]{ShipAPI.HullSize.CAPITAL_SHIP,ShipAPI.HullSize.CRUISER,ShipAPI.HullSize.DESTROYER,ShipAPI.HullSize.FRIGATE}[tier];case "getHitpoints"->30000f;default->null;});
            var variant=api(ShipVariantAPI.class,(name,args)->switch(name){case "getHullVariantId"->"stress-"+tier;case "getHullMods"->List.of("heavyarmor");case "getWings"->List.of();case "getNumFluxVents"->20;case "getNumFluxCapacitors"->10;default->null;});
            var weapons=new ArrayList<WeaponAPI>();for(int w=0;w<guns;w++)weapons.add(weapon(w));
            return api(ShipAPI.class,(name,args)->switch(name){
                case "getId","getFleetMemberId","getName"->member;case "getOwner"->side;case "isAlive"->!retired.contains(member);case "isHulk"->retired.contains(member);case "isFighter"->fighter;case "isStationModule"->station;
                case "getLocation"->new Vector2f((member.hashCode()&8191)+tick*1.5f,shape*100);case "getVelocity"->new Vector2f(45,0);
                case "getHullSpec"->spec;case "getVariant"->variant;case "getAllWeapons"->weapons;case "getArmorGrid"->armor;case "getFluxTracker"->flux;
                case "getHitpoints","getMaxHitpoints"->30000f;case "getMaxFlux"->20000f;case "getHullLevel"->1f;case "getFluxLevel"->.3f;
                case "getAlphaMult","getExtraAlphaMult","getExtraAlphaMult2"->1f;case "getCurrentCR"->.7f;default->null;});
        }
        WeaponAPI weapon(int slotIndex){var slot=api(WeaponSlotAPI.class,(name,args)->name.equals("getId")?"WS"+slotIndex:null);return api(WeaponAPI.class,(name,args)->switch(name){case "getId"->"stress-gun-"+slotIndex;case "getSlot"->slot;case "getCooldownRemaining"->(tick+slotIndex)%20*.01f;case "getCurrAngle"->(tick+slotIndex)%360*1f;case "isFiring"->tick%4!=0;case "getChargeLevel"->.5f;default->null;});}
        CoopCombatAuthorityFrame frame(int tick){this.tick=tick;return capture.capture(engine,SESSION,BATTLE,HOST,tick,mapped::get,START+tick*STEP);}
        List<CoopCombatEncodeWorker.Input> recovery(int tick){this.tick=tick;return capture.recoveryPages(engine,SESSION,BATTLE,HOST,tick,START+tick*STEP,mapped::get);}
        @Override public void close(){capture.cleanup(engine);}
    }
    static final class Coverage {
        final String name;final Set<String> expected;final Map<String,Integer> first=new HashMap<>(),last=new HashMap<>();int gap;
        Coverage(String name,Collection<String> expected){this.name=name;this.expected=new HashSet<>(expected);}
        void visit(String key,int tick){if(!expected.contains(key))return;first.putIfAbsent(key,tick);Integer old=last.put(key,tick);if(old!=null)gap=Math.max(gap,tick-old);}
        void finish(int ticks,int bound){int discovery=first.values().stream().mapToInt(Integer::intValue).max().orElse(ticks),tail=last.values().stream().mapToInt(t->ticks-t).max().orElse(ticks);int worst=Math.max(discovery,Math.max(tail,gap));
            rows.add("coverage,"+name+",expected="+expected.size()+",seen="+first.size()+",firstMaxMs="+discovery*STEP+",maxGapMs="+gap*STEP+",tailMaxMs="+tail*STEP+",boundMs="+bound*STEP);
            check(first.size()==expected.size(),name+" lost entities: "+(expected.size()-first.size()));check(worst<=bound,name+" exceeded upfront coverage bound "+bound*STEP+"ms: "+worst*STEP+"ms");}
    }
    static void captureAndBaseline(int players)throws Exception{captureAndBaseline(players,false);}
    static void captureAndBaseline(int players,boolean allCapitals)throws Exception{
        String profile=players+"p"+(allCapitals?"-all-capital":"");
        try(var scene=new Scene(players,allCapitals)){
            var hull=new Coverage(profile+"-main",scene.mainIds);var mine=new Coverage(profile+"-mines",scene.specs.stream().filter(s->s.startsWith("mine-")).toList());
            var missiles=new Coverage(profile+"-missiles",scene.specs.stream().filter(s->!s.startsWith("bullet-")).toList());var bullets=new Coverage(profile+"-bullets",scene.specs.stream().filter(s->s.startsWith("bullet-")).toList());
            var times=new Times(profile+"-capture");int frames=120,maxEntities=0,maxWeapons=0;
            for(int t=1;t<=frames;t++){long c=cpu(),a=alloc(),n=System.nanoTime();var f=scene.frame(t);times.add(n,c,a);maxEntities=Math.max(maxEntities,f.entities().size());maxWeapons=Math.max(maxWeapons,f.weapons().size());
                for(var e:f.entities()){hull.visit(e.entityId(),t);mine.visit(e.specId(),t);missiles.visit(e.specId(),t);bullets.visit(e.specId(),t);}check(f.entities().size()<=256&&f.weapons().size()<=512,profile+" normal page violated production bounds");}
            hull.finish(frames,6);mine.finish(frames,16);missiles.finish(frames,16);bullets.finish(frames,32);times.record();
            int mineFirst=mine.first.values().stream().mapToInt(Integer::intValue).max().orElse(frames);check(mineFirst*STEP<=198,profile+" mine initial discovery exceeded strict198ms visual target: "+mineFirst*STEP+"ms");
            var pages=scene.recovery(frames);var all=new LinkedHashMap<String,CoopCombatAuthorityFrame.EntityState>();int weapons=0,armor=0;
            for(var input:pages){weapons+=input.frame().weapons().size();for(var e:input.frame().entities())all.put(e.entityId(),e);for(var s:input.frame().shipStates())armor+=s.armorWidth()*s.armorHeight();}
            check(all.size()==scene.total,profile+" full native recovery roster mismatch: "+all.size()+" expected "+scene.total);
            for(String player:PLAYERS.subList(0,players)){long owned=all.values().stream().filter(e->e.ownerPlayerId().equals(player)).count();check(owned==15,player+" must own exactly15 recovery hulls, got"+owned);}
            var sender=new CoopCombatEntityStream.Sender(SESSION,BATTLE,HOST);var snapshot=sender.baseline(new CoopCombatEntityStream.Sender.Cursor(),pages,START+frames*STEP);
            var packed=CoopCombatBaselineTransfer.pack(snapshot.batches());var transfer=new CoopCombatBaselineTransfer(packed.parts().size(),packed.bytes(),packed.sha256());
            for(int n=packed.parts().size()-1;n>=0;n--)transfer.part(n,packed.parts().get(n));
            var receiver=new CoopCombatEntityStream.Receiver(SESSION,BATTLE,HOST);for(byte[] raw:transfer.finish())receiver.acceptRaw(raw,START+frames*STEP);
            check(receiver.dependenciesComplete()&&receiver.baselineComplete(scene.total),profile+" baseline incomplete");receiver.flush(START+frames*STEP);
            int receivedWeapons=receiver.completeLoadouts().values().stream().mapToInt(List::size).sum();check(receivedWeapons==weapons,profile+" recovery weapon loss "+receivedWeapons+"/"+weapons);
            if(allCapitals){check(weapons==1820,profile+" expected1820 full weapons, got"+weapons);check(armor==32152,profile+" expected32152 armor cells, got"+armor);}
            rows.add("scene,"+profile+",main="+scene.mains+",fighters=128,missiles=512,mines=64,bullets=1024,beams=96,entities="+all.size()+",weapons="+weapons+",armorCells="+armor+",captureMaxEntities="+maxEntities+",captureMaxWeapons="+maxWeapons+",recoveryPages="+pages.size()+",rawBytes="+snapshot.batches().stream().mapToInt(b->b.length).sum()+",packedBytes="+packed.bytes()+",parts="+packed.parts().size());
        }
    }
    static CoopCombatInputCommand command(String player,String lease,long seq,String hull){return new CoopCombatInputCommand(SESSION,BATTLE,player,lease,seq,seq*STEP,hull,1f,0f,0f,0L,-1,false,false,"");}
    static void mineBurst(){try(var scene=new Scene(4)){
        for(int t=1;t<=30;t++){scene.tick=t;scene.capture.observeProjectiles(scene.engine);scene.frame(t);}
        var born=new ArrayList<MissileAPI>();var first=new HashMap<String,Integer>();
        for(int n=0;n<64;n++){final int index=n;String spec="mine-burst-"+n;var mine=api(MissileAPI.class,(name,args)->name.equals("isExpired")?scene.tick>=41:scene.projectile(name,index,spec,true));born.add(mine);scene.missiles.add(mine);scene.shots.add(mine);}
        for(int t=31;t<=40;t++){scene.tick=t;scene.capture.observeProjectiles(scene.engine);var frame=scene.frame(t);for(var e:frame.entities())if(e.specId().startsWith("mine-burst-"))first.putIfAbsent(e.specId(),t-30);}
        int maxSeen=first.values().stream().mapToInt(Integer::intValue).max().orElse(10),max=first.size()==64?maxSeen:10;
        check(first.size()==64,"short-lived mine burst visible only "+first.size()+"/64 before330ms lifetime ended");check(max*STEP<=198,"short-lived mine burst missed198ms discovery target: "+max*STEP+"ms");
        scene.missiles.removeAll(born);scene.shots.removeAll(born);for(int t=41;t<=48;t++){scene.tick=t;scene.capture.observeProjectiles(scene.engine);scene.frame(t);}
        rows.add("burst,players=4,baselineEntities=1743,additionalMines=64,peakEntities=1807,lifetimeMs=330,seenBeforeExpiry="+first.size()+",unseenAtExpiry="+(64-first.size())+",maxSeenDiscoveryMs="+maxSeen*STEP+",worstRequiredDiscoveryMs="+max*STEP+",thresholdMs=198");
    }}
    static void mutationCoverage(){try(var scene=new Scene(4)){
        var hull=new Coverage("mutable-main",scene.mainIds);var mines=new Coverage("mutable-mines",scene.specs.stream().filter(s->s.startsWith("mine-")).toList());
        var missiles=new Coverage("mutable-missiles",scene.specs.stream().filter(s->!s.startsWith("bullet-")).toList());var bullets=new Coverage("mutable-bullets",scene.specs.stream().filter(s->s.startsWith("bullet-")).toList());
        var extraMines=new ArrayList<MissileAPI>();var extraShots=new ArrayList<DamagingProjectileAPI>();ShipAPI added=null;int spawnedAt=-1;boolean deadResurrected=false;
        for(int t=1;t<=180;t++){
            if(t%7==0){Collections.reverse(scene.ships);Collections.reverse(scene.missiles);Collections.reverse(scene.shots);}
            if(t==40){for(int n=0;n<64;n++){final int index=n;var m=api(MissileAPI.class,(name,args)->scene.projectile(name,index,"mine-mutable-"+index,true));extraMines.add(m);scene.missiles.add(m);scene.shots.add(m);}
                for(int n=0;n<256;n++){final int index=n;var shot=api(DamagingProjectileAPI.class,(name,args)->scene.projectile(name,index,"bullet-mutable-"+index,false));extraShots.add(shot);scene.shots.add(shot);}}
            if(t==50){scene.missiles.removeAll(extraMines);scene.shots.removeAll(extraMines);scene.shots.removeAll(extraShots);}
            if(t==60){added=scene.ship("enemy-spawn",3,false,false,1);scene.ships.add(added);}
            if(t==80){scene.retired.add("enemy-spawn");scene.ships.remove(added);}if(t==90)scene.ships.add(added);
            var f=scene.frame(t);for(var e:f.entities()){hull.visit(e.entityId(),t);mines.visit(e.specId(),t);missiles.visit(e.specId(),t);bullets.visit(e.specId(),t);
                if(e.entityId().equals(id(HOST,"enemy-spawn"))){if(t>=60&&t<80&&spawnedAt<0)spawnedAt=t;if(t>=80&&e.alive())deadResurrected=true;}}
        }
        hull.finish(180,6);mines.finish(180,16);missiles.finish(180,16);bullets.finish(180,32);
        check(spawnedAt>=60&&spawnedAt-60<6,"new main hull starved under engine list reorder");check(!deadResurrected,"confirmed destroyed hull resurrected after late roster callback");
        rows.add("mutation,nativeReversals=25,mineBurst=64,bulletBurst=256,newHullFirstMs="+(spawnedAt<0?-1:(spawnedAt-60+1)*STEP)+",deadResurrected="+deadResurrected);
    }}
    static void largeLoadout(){for(boolean fighter:new boolean[]{false,true})for(int slots:new int[]{385,512})try(var scene=new Scene(4)){
        String member="giant-"+fighter+"-"+slots,entityId=fighter?new CoopBattleEntityId(HOST,"engine-part:"+member).wireKey():id(HOST,member);
        var giant=scene.ship(member,0,fighter,false,1);var roster=giant.getAllWeapons();roster.clear();for(int n=0;n<slots;n++)roster.add(scene.weapon(n));scene.ships.add(giant);
        var seen=new HashSet<String>();int largePages=0,ownLast=0,ownGap=0;
        for(int t=1;t<=60;t++){var f=scene.frame(t);for(var e:f.entities()){seen.add(e.entityId());if(e.entityId().equals(id(HOST,HOST+"-0"))){ownGap=Math.max(ownGap,t-ownLast);ownLast=t;}}
            int count=(int)f.weapons().stream().filter(w->w.shipEntityId().equals(entityId)).count();if(count>0){check(count==slots,"legal"+slots+"weapon hull was published with truncated loadout");largePages++;}}
        check(largePages>0,"legal"+slots+"weapon "+(fighter?"fighter":"main")+" permanently starved by lane reservation");check(seen.containsAll(scene.mainIds),"legal"+slots+"weapon hull starved ordinary main hulls");check(ownGap<=6,"large loadout starved controlled flagship >198ms");
        rows.add("large-loadout,lane="+(fighter?"fighter":"main")+",weaponsPerGiant="+slots+",completeLargePages="+largePages+",controlledMaxGapMs="+ownGap*STEP+",ordinaryMainsSeen="+scene.mainIds.stream().filter(seen::contains).count()+",mixedProfileLatencyBound=NOT_GENERALIZED");
    }}
    static void projectileOnlyMissiles(){try(var scene=new Scene(4)){
        scene.missiles.clear();var missiles=new Coverage("projectile-list-only-missiles",scene.specs.stream().filter(s->!s.startsWith("bullet-")).toList());
        for(int t=1;t<=45;t++){var f=scene.frame(t);for(var e:f.entities())missiles.visit(e.specId(),t);}missiles.finish(45,16);
    }}
    record NativeMineResult(int captured,int firstCaptureMs,int captureGapMs,int decoded,int firstDecodedMs,int stateChecks,int packets,List<String> problems){}
    static NativeMineResult nativeMineTrace(){try(var scene=new Scene(4)){
        scene.frame(1);
        var old=scene.missiles.stream().filter(m->m.getProjectileSpecId().startsWith("mine-")).toList();scene.missiles.removeAll(old);scene.shots.removeAll(old);
        var expectedBySource=new HashMap<String,CoopCombatAuthorityFrame.MineVisual>();
        for(int n=0;n<64;n++){final int index=n;float alpha=n%2==0?.35f:.7f;
            var expected=new CoopCombatAuthorityFrame.MineVisual(true,1.25f+n*.01f,250f+n,56.25f+n*.5f,alpha,n%2==0);
            ShipAPI source=scene.ships.get(n);String sourceId=scene.mapped.getOrDefault(source,id(HOST,source.getFleetMemberId()));expectedBySource.put(sourceId,expected);
            var mine=api(MissileAPI.class,(name,args)->switch(name){
                case "isMine","isMinePrimed"->true;case "isRenderGlowAbove"->index%2==0;
                case "getUntilMineExplosion"->1.25f+index*.01f;case "getMineExplosionRange"->250f+index;case "getGlowRadius"->56.25f+index*.5f;
                case "getSpriteAlphaOverride"->index%2==0?-1f:.7f;case "getCurrentBaseAlpha"->.35f;default->scene.projectile(name,index,"minelayer_mine_heavy",true);});
            scene.missiles.add(mine);scene.shots.add(mine);
        }
        var expected=new HashMap<String,CoopCombatAuthorityFrame.MineVisual>();var problems=new LinkedHashSet<String>();
        for(var page:scene.recovery(1))for(var e:page.frame().entities())if(e.specId().equals("minelayer_mine_heavy")){
            expected.put(e.entityId(),expectedBySource.get(e.sourceEntityId()));if(!e.sourceSlotId().isEmpty()||!e.sourceWeaponId().isEmpty())problems.add("scripted native mine origin must have blank weapon/slot");}
        if(expected.size()!=64||expected.values().stream().anyMatch(Objects::isNull))problems.add("native mine recovery identities/source count mismatch");
        var sender=new CoopCombatEntityStream.Sender(SESSION,BATTLE,HOST);var receiver=new CoopCombatEntityStream.Receiver(SESSION,BATTLE,HOST);
        var first=new HashMap<String,Integer>();var last=new HashMap<String,Integer>();var decoded=new HashMap<String,Integer>();int gap=0,checks=0,packets=0;
        for(int tick=1;tick<=60;tick++){
            var f=scene.frame(tick+1);long now=START+(tick+1L)*STEP;
            for(var e:f.entities())if(expected.containsKey(e.entityId())){first.putIfAbsent(e.entityId(),tick);var before=last.put(e.entityId(),tick);if(before!=null)gap=Math.max(gap,tick-before);
                var actual=e.propulsion()==null?null:e.propulsion().mine();if(!Objects.equals(expected.get(e.entityId()),actual))problems.add("native capture omitted/corrupted fuse/glow/effective alpha");}
            var wire=sender.encode(f,scene.capture.nativeStates(),now);packets+=wire.size();for(var packet:wire){var parsed=CoopMessages.parseDatagram(packet);for(var row:parsed.sections())receiver.accept(HOST,row.body(),row.chunk(),row.epoch(),now);}
            var publication=receiver.flush(now);if(publication!=null)for(var e:publication.entities())if(expected.containsKey(e.entityId())){decoded.putIfAbsent(e.entityId(),tick);checks++;var actual=e.propulsion()==null?null:e.propulsion().mine();if(!Objects.equals(expected.get(e.entityId()),actual))problems.add("production codec omitted/corrupted native MineVisual state");}
        }
        int firstMs=first.values().stream().mapToInt(Integer::intValue).max().orElse(60)*STEP,tail=last.values().stream().mapToInt(t->60-t).max().orElse(60),decodedMs=decoded.values().stream().mapToInt(Integer::intValue).max().orElse(60)*STEP;
        return new NativeMineResult(first.size(),firstMs,Math.max(gap,tail)*STEP,decoded.size(),decodedMs,checks,packets,List.copyOf(problems));
    }}
    static void nativeMines(){var r=nativeMineTrace();check(r.captured()==64&&r.firstCaptureMs()<=198&&r.captureGapMs()<=528,"real native64mine capture coverage missed fixed bound");check(r.decoded()==64,"real native64mine codec publication missing identities");check(r.firstDecodedMs()<=198,"real native64mine decoded first publication exceeded198ms");for(String p:r.problems())check(false,p);
        rows.add("native-mines,sceneEntities=1743,realSpec=minelayer_mine_heavy,blankWeapon=true,uniqueCaptured="+r.captured()+",firstCaptureMs="+r.firstCaptureMs()+",maxCaptureGapMs="+r.captureGapMs()+",uniqueDecoded="+r.decoded()+",firstDecodedMs="+r.firstDecodedMs()+",stateChecks="+r.stateChecks()+",packets="+r.packets()+",problems="+r.problems().size());}
    static void identities(){try(var scene=new Scene(4)){
        var model=new CoopCombatAuthorityModel(SESSION,BATTLE,HOST,scene.owners);model.requirePeerSessionAuthorization();model.requireNamespacedPlayerEntities();
        var leases=new LinkedHashMap<String,String>();for(String player:PLAYERS)leases.put(player,"lease-"+player);model.syncPeerSessionBindings(leases);
        for(String player:PLAYERS){check(model.entityOwners().values().stream().filter(player::equals).count()==15,player+" fleet identity missing");check(model.submitInput(command(player,leases.get(player),1,id(player,player+"-0")),player,START).accepted(),player+" own input rejected");}
        check(model.submitInput(command("guest-A",leases.get("guest-A"),2,id("guest-B","guest-B-0")),"guest-A",START).status()==CoopCombatAuthorityModel.InputStatus.ENTITY_IDENTITY_MISMATCH,"cross-player hull must reject");
        check(!model.submitInput(command("guest-A",leases.get("guest-A"),2,id("guest-A","guest-A-0")),"guest-B",START).accepted(),"forged authenticated sender accepted");
        check(!model.submitInput(command("ghost","ghost-lease",1,id("ghost","ghost-0")),"ghost",START).accepted(),"ghost joined authority ownership");
        String old=leases.remove("guest-C");model.syncPeerSessionBindings(leases);check(!model.submitInput(command("guest-C",old,2,id("guest-C","guest-C-0")),"guest-C",START).accepted(),"disconnected C still controls ship");
        leases.put("guest-C","lease-C-reconnected");model.syncPeerSessionBindings(leases);
        check(model.submitInput(command("guest-C",old,2,id("guest-C","guest-C-0")),"guest-C",START).status()==CoopCombatAuthorityModel.InputStatus.PEER_SESSION_MISMATCH,"old C lease accepted");
        check(model.submitInput(command("guest-C",leases.get("guest-C"),1,id("guest-C","guest-C-0")),"guest-C",START).accepted(),"valid C new lease cannot reconnect");
        for(String player:List.of(HOST,"guest-A","guest-B")){check(!model.submitInput(command(player,leases.get(player),1,id(player,player+"-0")),player,START).accepted(),player+" sequence watermark reset by C reconnect");check(model.submitInput(command(player,leases.get(player),2,id(player,player+"-0")),player,START).accepted(),player+" unaffected next input rejected");}
        rows.add("identity,host+3guests,ownedHullCount="+model.entityOwners().size()+",oldLeaseRejected=true,ghostRejected=true,crossOwnerRejected=true");
    }}
    static long workerCpu(){long sum=0;for(long id:CPU.getAllThreadIds()){var info=CPU.getThreadInfo(id);if(info!=null&&info.getThreadName().equals("coop-combat-codec")){long used=CPU.getThreadCpuTime(id);if(used>0)sum+=used;}}return sum;}
    /** Identical input trace with completion barriers; not realtime contention acceptance. */
    static void workers()throws Exception{
        var trace=new ArrayList<CoopCombatEncodeWorker.Input>();try(var scene=new Scene(4)){for(int t=1;t<=320;t++){var f=scene.frame(t);trace.add(new CoopCombatEncodeWorker.Input(f,scene.capture.nativeStates(),START+t*STEP));}}
        for(boolean async:new boolean[]{false,true}){String label=async?"async":"sync";var caller=new Times("4p-worker-"+label+"-caller-with-barrier");var sender=new CoopCombatEntityStream.Sender(SESSION,BATTLE,HOST);var clients=new ArrayList<CoopCombatSyncClient>();long bytes=0,packets=0,workerStart=workerCpu(),wallStart=System.nanoTime();
            try(var encoder=new CoopCombatEncodeWorker(sender,async)){
                for(String player:PLAYERS.subList(1,4)){var c=new CoopCombatSyncClient(SESSION,BATTLE,HOST,player,"lease-"+player,data->{},async,()->0L);c.prefer(id(player,player+"-0"));clients.add(c);}
                for(var input:trace){long c=cpu(),a=alloc(),n=System.nanoTime();encoder.offer(input);CoopCombatEncodeWorker.Output output=null;long deadline=System.nanoTime()+5_000_000_000L;
                    while(output==null&&System.nanoTime()<deadline){output=encoder.poll();if(output==null)java.util.concurrent.locks.LockSupport.parkNanos(100_000);}
                    if(output==null)throw new AssertionError(label+" encoder did not finish");if(output.error()!=null)throw new AssertionError(label+" encode error",output.error());
                    for(String packet:output.packets()){packets++;bytes+=CoopMessages.utf8Length(packet);var d=CoopMessages.parseDatagram(packet);for(var client:clients)for(var row:d.sections())client.accept(row.body(),row.chunk(),row.epoch(),input.at());}
                    for(var client:clients){CoopCombatSyncClient.Publication publication=null;deadline=System.nanoTime()+5_000_000_000L;
                        while(System.nanoTime()<deadline){var next=client.poll();if(next!=null&&next.sourceTick()>=input.frame().authorityTick()){publication=next;break;}if(async)java.util.concurrent.locks.LockSupport.parkNanos(100_000);}
                        check(publication!=null,label+" decoder completion timed out");if(publication!=null)client.applied(publication,0,input.at());}
                    if(input.frame().authorityTick()>80)caller.add(n,c,a);
                }
                caller.record();rows.add("worker,"+label+",frames="+trace.size()+",timedFrames=240,warmupFrames=80,receivers=3,callerWaitIncluded=true,totalWallMillis="+(System.nanoTime()-wallStart)/1_000_000+",totalWorkerCpuNs="+Math.max(0,workerCpu()-workerStart)+",superseded="+encoder.superseded()+",packets="+packets+",wireBytes="+bytes+",realtimeContention=UNTESTED");
                for(int i=0;i<clients.size();i++)rows.add("worker-decoder,"+label+","+PLAYERS.get(i+1)+","+clients.get(i).statistics());
            }finally{clients.forEach(CoopCombatSyncClient::close);}
        }
    }
    static final class Rig implements AutoCloseable {
        final Scene scene=new Scene(4);final Map<String,CoopCombatSyncClient> clients=new LinkedHashMap<>();
        final Map<String,String> previousScopes=new LinkedHashMap<>(),leases=new LinkedHashMap<>();
        final Map<String,Long> sent=new LinkedHashMap<>(),bytes=new LinkedHashMap<>(),applied=new LinkedHashMap<>(),localTicks=new LinkedHashMap<>();
        final Map<String,Times> decode=new LinkedHashMap<>();final Times encode=new Times("4p-sync-encode"),capture=new Times("4p-sync-capture");
        final CoopCombatEntityStream.Sender source=new CoopCombatEntityStream.Sender(SESSION,BATTLE,HOST);final CoopCombatSyncServer server;
        final CoopCombatAuthorityModel model=new CoopCombatAuthorityModel(SESSION,BATTLE,HOST,scene.owners);int acceptedInputs;
        int tick;long now=START,seq;boolean stalled;int healthyModeFailures,healthyMaxLag,reportedMaxLag,healthyMainAge,controlledAge;
        long cRecoveredAt=-1,cRecoveryCount,rejoinCut;boolean rejoinBaseline,rejoinDeathLedger;
        final String quietDead=id(HOST,"quiet-historical-death");
        Rig(){server=new CoopCombatSyncServer(SESSION,BATTLE,HOST,source,new CoopCombatSyncServer.Port(){
            public void control(String target,CoopCombatSyncJson data){var c=clients.get(target);if(c!=null)c.control(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,SESSION,++seq,now,data.toString(),HOST),now);}
            public boolean datagram(String target,String packet){sent.merge(target,1L,Long::sum);bytes.merge(target,(long)CoopMessages.utf8Length(packet),Long::sum);if(target.equals("guest-C")&&stalled)return true;var d=CoopMessages.parseDatagram(packet);for(var row:d.sections())clients.get(target).accept(row.body(),row.chunk(),row.epoch(),now);return true;}
            public CoopNetService.PeerPressure pressure(String target){return target.equals("guest-C")&&stalled?new CoopNetService.PeerPressure(100,10000,1000,0,0,0):new CoopNetService.PeerPressure(0,0,0,0,0,0);}
            public List<CoopCombatEncodeWorker.Input> recovery(long at){return scene.recovery(tick);}
            public boolean input(CoopCombatInputCommand command,long at){boolean accepted=model.submitInput(command,command.playerId(),at).accepted();if(accepted)acceptedInputs++;return accepted;}
        });for(String player:PLAYERS.subList(1,4)){leases.put(player,"lease-"+player);newClient(player);decode.put(player,new Times("4p-decode-"+player));}
            server.recipients(leases,now);model.requirePeerSessionAuthorization();model.requireNamespacedPlayerEntities();model.syncPeerSessionBindings(leases);
        }
        void newClient(String player){var old=clients.remove(player);if(old!=null)old.close();String lease=leases.get(player);
            var c=new CoopCombatSyncClient(SESSION,BATTLE,HOST,player,lease,data->server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,SESSION,++seq,now,data.toString(),player),now),false,()->0L);
            // Actual Bridge.ensureSyncClient callback. The client itself later sends REQUEST.
            String scope=SESSION+"|"+BATTLE;if(scope.equals(previousScopes.put(player,scope)))c.overloaded("replica connection recreated: authenticated baseline required");
            c.prefer(id(player,player+"-0"));clients.put(player,c);
        }
        CoopCombatSyncJson inputWire(CoopCombatInputCommand command,String lease){return new CoopCombatSyncJson().put("battleId",BATTLE).put("epoch",server.epoch).put("lease",lease).put("target",HOST).put("action","INPUT").put("command",command.encodeBody());}
        void spoof(){var before=server.state("guest-A").appliedTick;
            for(String sender:List.of("guest-A","ghost"))for(String lease:List.of("expired",leases.get("guest-B"))){var report=new CoopCombatSyncJson().put("battleId",BATTLE).put("epoch",server.epoch).put("lease",lease).put("target",HOST).put("action","REPORT").put("received",999999).put("applied",999999).put("simulation",999999).put("eventAck",0);
                server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,SESSION,++seq,now,report.toString(),sender),now);}
            check(before==server.state("guest-A").appliedTick,"forged/ghost REPORT advanced guest-A");check(server.state("ghost")==null,"ghost created sync state");
            int initial=acceptedInputs;for(String player:PLAYERS.subList(1,4)){var valid=command(player,leases.get(player),1,id(player,player+"-0"));server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,SESSION,++seq,now,inputWire(valid,leases.get(player)).toString(),player),now);}
            check(acceptedInputs==initial+3,"three independently authenticated guest inputs not accepted");initial=acceptedInputs;
            var crossBody=command("guest-B",leases.get("guest-B"),2,id("guest-B","guest-B-0"));server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,SESSION,++seq,now,inputWire(crossBody,leases.get("guest-A")).toString(),"guest-A"),now);
            var crossHull=command("guest-A",leases.get("guest-A"),2,id("guest-B","guest-B-0"));server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,SESSION,++seq,now,inputWire(crossHull,leases.get("guest-A")).toString(),"guest-A"),now);
            var own=command("guest-A",leases.get("guest-A"),2,id("guest-A","guest-A-0"));for(String key:List.of("battleId","epoch","target","lease")){var data=inputWire(own,leases.get("guest-A")).put(key,"forged");server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,SESSION,++seq,now,data.toString(),"guest-A"),now);}
            server.handle(new CoopMessages.Message(CoopMessages.Type.COMBAT_SYNC,"wrong-session",++seq,now,inputWire(own,leases.get("guest-A")).toString(),"guest-A"),now);check(acceptedInputs==initial,"spoofed context/cross-owner input reached authority");
        }
        void step(int tick){this.tick=tick;now=START+tick*STEP;stalled=tick>=607&&tick<1213;
            long c=cpu(),a=alloc(),n=System.nanoTime();var frame=scene.frame(tick);capture.add(n,c,a);
            if(tick==1600)server.capture(new CoopCombatAuthorityFrame(SESSION,BATTLE,HOST,tick,tick*STEP,List.of(),List.of(),List.of(),List.of(),List.of(new CoopCombatAuthorityFrame.Removal(quietDead,tick,true)),List.of(),now),now);
            server.capture(frame,now);c=cpu();a=alloc();n=System.nanoTime();var wire=source.encode(frame,scene.capture.nativeStates(),now);encode.add(n,c,a);
            server.normal(new CoopCombatEncodeWorker.Output(frame,wire,0,"",null),now);server.tick(now);
            for(var entry:clients.entrySet()){String player=entry.getKey();if(player.equals("guest-C")&&stalled)continue;var client=entry.getValue();c=cpu();a=alloc();n=System.nanoTime();var p=client.poll();
                if(p!=null){client.applied(p,10,now);applied.merge(player,1L,Long::sum);localTicks.put(player,p.sourceTick());
                    if(player.equals("guest-C")&&tick>1819&&p.baseline()){rejoinBaseline=true;rejoinCut=Math.max(rejoinCut,p.eventCut());rejoinDeathLedger|=p.removals().stream().anyMatch(r->r.entityId().equals(quietDead)&&r.destroyed());check(p.completeLoadouts().values().stream().mapToInt(List::size).sum()==1220,"fresh lease baseline lost complete weapon blueprints");}
                    if(tick>60&&!player.equals("guest-C")){for(String entity:scene.mainIds){var sample=p.motion().get(entity);if(sample!=null)healthyMainAge=Math.max(healthyMainAge,(int)(tick-sample.tick()));}var own=p.motion().get(id(player,player+"-0"));if(own!=null)controlledAge=Math.max(controlledAge,(int)(tick-own.tick()));}}
                client.tick(now);decode.get(player).add(n,c,a);
            }
            for(String player:List.of("guest-A","guest-B")){var state=server.state(player);if(tick>60&&state.mode!=CoopCombatPeerSyncState.Mode.NORMAL)healthyModeFailures++;reportedMaxLag=Math.max(reportedMaxLag,(int)Math.max(0,frame.authorityTick()-state.appliedTick));if(tick>60)healthyMaxLag=Math.max(healthyMaxLag,(int)Math.max(0,tick-localTicks.getOrDefault(player,-1L)));}
            if(tick>=1213&&cRecoveredAt<0&&server.state("guest-C").mode==CoopCombatPeerSyncState.Mode.NORMAL&&tick-localTicks.getOrDefault("guest-C",-1L)<=6)cRecoveredAt=now;
            if(tick==300)spoof();
            if(tick==1819){long at=server.state("guest-A").appliedTick,bt=server.state("guest-B").appliedTick;cRecoveryCount=server.state("guest-C").baselineRecoveries;leases.put("guest-C","lease-C-reconnected");newClient("guest-C");server.recipients(leases,now);model.syncPeerSessionBindings(leases);check(at==server.state("guest-A").appliedTick&&bt==server.state("guest-B").appliedTick,"C reconnect reset healthy state");}
        }
        void finish(){check(healthyModeFailures==0,"healthy A/B were penalized during C slowdown, samples="+healthyModeFailures);check(healthyMaxLag<=6,"healthy guest actual publication lag exceeded198ms: "+healthyMaxLag*STEP+"ms");check(healthyMainAge<=6,"healthy guest main hull motion age exceeded198ms: "+healthyMainAge*STEP+"ms");check(controlledAge<=6,"controlled flagship motion age exceeded198ms: "+controlledAge*STEP+"ms");
            check(cRecoveredAt>=0&&cRecoveredAt-(START+1213L*STEP)<=15_000,"C did not independently recover within15seconds after20second stall");
            long healthyCut=Math.max(server.state("guest-A").eventAck,server.state("guest-B").eventAck);check(rejoinBaseline&&rejoinDeathLedger&&rejoinCut>=healthyCut,"recreated C decoder did not recover complete historical event/death cut");check(server.state("guest-C").eventAck>=healthyCut,"recreated C decoder remained behind reliable event ledger");
            rows.add("fresh-lease,driver=Bridge.ensureSyncClient,request=client.tick,baseline="+rejoinBaseline+",historicalDeath="+rejoinDeathLedger+",cut="+rejoinCut+",healthyEventAck="+healthyCut+",rejoinedEventAck="+server.state("guest-C").eventAck);
            for(String player:PLAYERS.subList(1,4)){var s=server.state(player);check(s.mode==CoopCombatPeerSyncState.Mode.NORMAL,player+" final sync mode "+s.mode+": "+s.failure);check(localTicks.getOrDefault(player,-1L)>=LONG_TICKS-6,player+" final actual publication behind "+localTicks.get(player));rows.add("recipient,"+player+",packets="+sent.getOrDefault(player,0L)+",bytes="+bytes.getOrDefault(player,0L)+",appliedPublications="+applied.getOrDefault(player,0L)+",actualTick="+localTicks.get(player)+",reportedTick="+s.appliedTick+",eventAck="+s.eventAck+",mode="+s.mode+",recoveries="+(s.baselineRecoveries+(player.equals("guest-C")?cRecoveryCount:0))+",failure="+s.failure+","+clients.get(player).statistics());}
            rows.add("isolation,virtualMillis="+LONG_TICKS*STEP+",healthyActualMaxLagMs="+healthyMaxLag*STEP+",serverReportMaxLagMs="+reportedMaxLag*STEP+",healthyMainAgeMs="+healthyMainAge*STEP+",controlledAgeMs="+controlledAge*STEP+",healthyModeFailures="+healthyModeFailures+",CRecoveryAfterResumeMs="+(cRecoveredAt<0?-1:cRecoveredAt-(START+1213L*STEP)));capture.record();encode.record();decode.values().forEach(Times::record);
        }
        @Override public void close(){clients.values().forEach(CoopCombatSyncClient::close);server.close();scene.close();}
    }
    public static void main(String[] args)throws Exception{
        if(args.length!=3)throw new IllegalArgumentException("expected: mode output-directory final-production-jar");
        String mode=args[0];Path out=Path.of(args[1]);Files.createDirectories(out);long started=System.nanoTime(),gcStart=gc();Path expectedJar=Path.of(args[2]).toRealPath();
        for(Class<?> production:List.of(CoopCombatAuthorityCapture.class,CoopCombatEntityStream.class,CoopCombatSyncClient.class,CoopCombatSyncServer.class,CoopCombatAuthorityModel.class)){
            Path actual=Path.of(production.getProtectionDomain().getCodeSource().getLocation().toURI()).toRealPath();if(!actual.equals(expectedJar))throw new AssertionError("production class override forbidden: "+production.getName()+" from "+actual+" expected "+expectedJar);rows.add("production-class,"+production.getName()+",source="+actual);}
        if(mode.equals("all")||mode.equals("identity"))identities();if(mode.equals("workers"))workers();
        if(mode.equals("all")||mode.equals("capture"))for(int players:new int[]{2,4})try{captureAndBaseline(players);}catch(Throwable error){failures.add(players+"p capture/baseline exception: "+error);}
        if(mode.equals("all")||mode.equals("heavy"))try{captureAndBaseline(4,true);}catch(Throwable error){failures.add("4p-all-capital capture/baseline exception: "+error);}
        if(mode.equals("all")||mode.equals("burst"))mineBurst();if(mode.equals("all")||mode.equals("boundary")){mutationCoverage();largeLoadout();projectileOnlyMissiles();}
        if(mode.equals("all")||mode.equals("native-mines"))nativeMines();
        if(mode.equals("all")||mode.equals("sync"))try(var r=new Rig()){for(int t=1;t<=LONG_TICKS;t++)r.step(t);r.finish();}
        rows.add("environment,java="+System.getProperty("java.version")+",cpuCount="+Runtime.getRuntime().availableProcessors()+",wallMillis="+(System.nanoTime()-started)/1_000_000+",gcMillis="+(gc()-gcStart)+",heapUsedBytes="+(Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory())+",nativeFPS=UNTESTED");
        for(String f:failures)rows.add("FAIL,"+f);Files.write(out.resolve("player-fleet-stress-"+mode+".csv"),rows);rows.forEach(System.out::println);
        if(!failures.isEmpty())throw new AssertionError("stress failed ("+failures.size()+"): "+String.join("; ",failures));
    }
}
