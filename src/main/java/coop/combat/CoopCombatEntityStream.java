package coop.combat;

import java.util.*;
import coop.combat.CoopCombatAuthorityFrame.*;
import static coop.combat.CoopCombatAuthorityFrame.MAX_ENTITIES;
import static coop.combat.CoopCombatAuthorityFrame.MAX_WEAPONS;

/** BattleOnline generation/sync/request architecture adapted to our authority and lease gates.
 * Static definitions and armor revisions are battle scoped. Independently applicable dynamic
 * batches isolate packet loss; short IDs are monotonic and never reused within one battle.
 */
final class CoopCombatEntityStream {
    static final int MAGIC=0x43534533,MAX_IDS=1_000_000,MAX_CACHE=16384,MAX_RECORDS=512,HISTORY=32;
    static final int PROFILE=1,ARMOR=2,SHIP=3,SHOT=4,REMOVAL=5,HIT=6,BEAMS=7,DROP=8;
    record Armor(int revision,int width,int height,String cells){}
    record Profile(int revision,CoopCombatAuthorityFrame frame){}
    record Dynamic(long tick,long sim,long wall,long at,int profileRevision,int armorRevision,
                   EntityState entity,ShipState detail,List<WeaponState> weapons,CoopCombatNativeRuntime.State nativeState){}
    record Header(String session,String battle,String authority,long tick,long sim,long wall){}
    private static CoopCombatAuthorityFrameBinary.Output output(){return new CoopCombatAuthorityFrameBinary.Output(256);}
    private static CoopCombatAuthorityFrameBinary.Input input(byte[] b){return new CoopCombatAuthorityFrameBinary.Input(b);}
    private static void bounded(int n,int max){if(n<0||n>max)throw new IllegalArgumentException("stream count outside bounds");}
    private static void id(int n){if(n<=0||n>MAX_IDS)throw new IllegalArgumentException("stream entity id");}
    static EntityState shape(EntityState e){return new EntityState(e.entityId(),e.ownerPlayerId(),e.kind(),e.side(),e.specId(),e.displayName(),0,0,0,0,0,0,1,0,false,false,CoopShieldType.NONE,0,0,0,true,e.sourceEntityId(),e.sourceSlotId(),e.sourceWeaponId(),null);}
    static ShipState loadout(ShipState d){return d==null?null:new ShipState(d.entityId(),d.variantId(),1,0,0,1,0,0,"",d.vents(),d.capacitors(),d.hullMods(),d.wings(),false,1,VisualState.neutral());}
    static CoopCombatAuthorityFrame definition(CoopCombatAuthorityFrame f,EntityState e,ShipState d,List<WeaponState> weapons){
        var w=weapons.stream().map(x->new WeaponState(x.shipEntityId(),x.slotId(),x.weaponId(),0,0,false,false,0)).toList();
        return new CoopCombatAuthorityFrame(f.sessionId(),f.battleId(),f.authorityPlayerId(),0,0,List.of(shape(e)),w,List.of(),d==null?List.of():List.of(loadout(d)),List.of(),List.of(),0);
    }
    private static boolean sameDefinition(Profile p,EntityState e,ShipState d,List<WeaponState> weapons){
        if(p==null)return false;var f=p.frame();if(!sameShape(f.entities().get(0),e)||f.weapons().size()!=weapons.size())return false;
        if(d==null?!f.shipStates().isEmpty():f.shipStates().isEmpty()||!sameLoadout(f.shipStates().get(0),d))return false;
        for(int n=0;n<weapons.size();n++){var a=weapons.get(n);var b=f.weapons().get(n);if(!a.shipEntityId().equals(b.shipEntityId())||!a.slotId().equals(b.slotId())||!a.weaponId().equals(b.weaponId()))return false;}
        return true;
    }
    // Compare the static channels directly: constructing normalized shape/loadout records for
    // every unchanged entity created garbage on each authority sample.
    private static boolean sameShape(EntityState a,EntityState b){
        return a.entityId().equals(b.entityId())&&a.ownerPlayerId().equals(b.ownerPlayerId())
                &&a.kind()==b.kind()&&a.side()==b.side()&&a.specId().equals(b.specId())
                &&a.displayName().equals(b.displayName())&&a.sourceEntityId().equals(b.sourceEntityId())
                &&a.sourceSlotId().equals(b.sourceSlotId())&&a.sourceWeaponId().equals(b.sourceWeaponId());
    }
    private static boolean sameLoadout(ShipState a,ShipState b){
        return a.entityId().equals(b.entityId())&&a.variantId().equals(b.variantId())
                &&a.vents()==b.vents()&&a.capacitors()==b.capacitors()
                &&a.hullMods().equals(b.hullMods())&&a.wings().equals(b.wings());
    }
    static byte[] profileRecord(int key,Profile p){var o=output();o.writeByte(PROFILE);o.count(key);o.count(p.revision());byte[] data=CoopCombatAuthorityFrameBinary.encode(p.frame());o.count(data.length);o.write(data);return o.finish();}
    static byte[] armorRecord(int key,Armor a){var o=output();o.writeByte(ARMOR);o.count(key);o.count(a.revision());o.count(a.width());o.count(a.height());o.string(a.cells());return o.finish();}
    static byte[] dynamicRecord(int key,Profile profile,Armor armor,EntityState e,ShipState d,List<WeaponState> weapons,CoopCombatNativeRuntime.State nativeState){
        var o=output();boolean shot=transientKind(e.kind());
        o.writeByte(shot?SHOT:SHIP);o.count(key);o.count(profile.revision());o.count(d==null?0:armor.revision());
        o.writeFloat(e.x());o.writeFloat(e.y());o.writeFloat(e.velocityX());o.writeFloat(e.velocityY());o.writeFloat(e.facing());o.writeFloat(e.angularVelocity());
        if(shot){var m=e.propulsion();o.writeByte((e.alive()?1:0)|(m!=null?2:0)|(m!=null&&m.mine()!=null?4:0));
            if(m!=null){o.writeByte(m.commands());o.writeByte((m.flamedOut()?1:0)|(m.fizzling()?2:0));o.writeFloat(m.flightTime());if(m.mine()!=null)o.record(m.mine());}return o.finish();}
        int flags=(e.alive()?1:0)|(e.shieldPresent()?2:0)|(e.shieldActive()?4:0)|(d!=null?8:0)|(d!=null&&d.phased()?16:0);
        o.writeByte(flags);o.writeByte(e.shieldType().ordinal());o.writeFloat(e.hullFraction());o.writeFloat(e.fluxLevel());o.writeFloat(e.shieldFacing());o.writeFloat(e.shieldRadius());o.writeFloat(e.shieldArc());
        if(d!=null){o.writeFloat(d.hitpoints());o.writeFloat(d.currentFlux());o.writeFloat(d.hardFlux());o.writeFloat(d.combatReadiness());o.writeFloat(d.alpha());o.record(d.visual());}
        o.count(weapons.size());for(var w:weapons){o.writeLong(w.cooldownRemainingMillis());o.writeInt(w.ammoRemaining());int bits=CoopCombatWeaponBits.pack(w.angle(),w.disabled(),w.firing());o.writeByte(bits>>>8);o.writeByte(bits);}
        CoopCombatNativeRuntime.write(o,nativeState);return o.finish();
    }
    static final class Sender {
        private static final class Entry{int id,profileRevision,armorRevision;Profile profile,dynamicProfile;Armor armor,dynamicArmor;long seen,profileSent=-100,armorSent=-100,profileRepeat,armorRepeat;
            long profileAt=Long.MIN_VALUE,armorAt=Long.MIN_VALUE,dynamicAt=Long.MIN_VALUE,beamAt=Long.MIN_VALUE;
            long dynamicTick,dynamicSim,dynamicWall;byte[] lastDynamic,profileBytes,armorBytes;List<BeamState> lastBeams;boolean force;}
        final String epoch=UUID.randomUUID().toString();final String session,battle,authority;private final String wireSession,wireAuthority,wireBattle,wireEpoch;
        private final CoopCombatSyncDetail detail;
        private final Map<String,Entry> entries=new LinkedHashMap<>();
        private final Map<Integer,Entry> byId=new HashMap<>();
        private final Map<String,Long> requestsAt=new HashMap<>();
        private final Map<String,Long> terminalSentAt=new LinkedHashMap<>();
        private record HitAttempt(long at,int count){}
        private final Map<String,HitAttempt> hitSentAt=new LinkedHashMap<>();
        long terminalEventsSent,compressionCalls;
        private int nextId=1;private long serial;private CoopCombatAuthorityFrame lastFrame;
        long definitions,armorUpdates,dynamics,shots,requests,suppressedDynamics,throttledDynamics;
        Sender(String session,String battle,String authority){this(session,battle,authority,CoopCombatSyncDetail.PRECISE);}
        Sender(String session,String battle,String authority,CoopCombatSyncDetail detail){this.session=session;this.battle=battle;this.authority=authority;this.detail=Objects.requireNonNull(detail);wireEpoch=coop.net.CoopMessages.wireToken(epoch);wireSession=coop.net.CoopMessages.wireToken(session);wireAuthority=coop.net.CoopMessages.wireToken(authority);wireBattle=Base64.getUrlEncoder().withoutPadding().encodeToString(battle.getBytes(java.nio.charset.StandardCharsets.UTF_8));}
        boolean belongs(String s,String b,String a){return session.equals(s)&&battle.equals(b)&&authority.equals(a);}
        synchronized void request(String player,String ids,long now){
            if(player==null||player.isBlank()||ids==null||ids.length()>512)throw new IllegalArgumentException("rebuild request");
            if(requestsAt.size()>=8&&!requestsAt.containsKey(player))return;
            if(now<requestsAt.getOrDefault(player,Long.MIN_VALUE))return;
            String[] values=ids.split(",");bounded(values.length,32);var requested=new ArrayList<Entry>();
            for(String value:values){int key=Integer.parseInt(value);id(key);var e=byId.get(key);if(e!=null)requested.add(e);}
            requestsAt.put(player,now+200);for(var e:requested)e.force=true;requests++;
        }
        List<String> encode(CoopCombatAuthorityFrame f,Map<String,CoopCombatNativeRuntime.State> nativeStates,long now){
            var z=new java.util.zip.Deflater(java.util.zip.Deflater.BEST_SPEED);
            try{return encode(f,nativeStates,now,z);}finally{z.end();}
        }
        List<String> encode(CoopCombatAuthorityFrame f,Map<String,CoopCombatNativeRuntime.State> nativeStates,long now,java.util.zip.Deflater z){return encode(f,nativeStates,now,z,null);}
        List<String> encode(CoopCombatAuthorityFrame f,Map<String,CoopCombatNativeRuntime.State> nativeStates,long now,java.util.zip.Deflater z,CoopCombatWorkPool.Compression compression){
            List<PacketBatch> prepared;synchronized(this){prepared=prepare(f,nativeStates,now,z!=null);}
            return packetize(prepared,z,compression);
        }
        private record PacketBatch(byte[] raw,long serial,long at){}
        /** State/serial ownership is short and serial; no Deflater or helper wait under this lock. */
        private List<PacketBatch> prepare(CoopCombatAuthorityFrame f,Map<String,CoopCombatNativeRuntime.State> nativeStates,long now,boolean emit){
            if(!f.belongsTo(session,battle,authority))throw new IllegalArgumentException("sender scope");if(lastFrame!=null&&f.authorityTick()<lastFrame.authorityTick())return List.of();lastFrame=f;
            var records=new ArrayList<byte[]>();var details=new HashMap<String,ShipState>();var weapons=new HashMap<String,List<WeaponState>>();
            var beamsByShip=new HashMap<String,List<BeamState>>();
            for(var beam:f.beams())beamsByShip.computeIfAbsent(beam.sourceEntityId(),key->new ArrayList<>()).add(beam);
            for(var d:f.shipStates())details.put(d.entityId(),d);
            for(var w:f.weapons())weapons.computeIfAbsent(w.shipEntityId(),k->new ArrayList<>()).add(w);
            weapons.values().forEach(ws->ws.sort(Comparator.comparing(WeaponState::slotId)));
            Set<String> live=new HashSet<>();
            for(var e:f.entities()){
                live.add(e.entityId());Entry entry=entries.get(e.entityId());
                if(entry==null){if(entries.size()>=MAX_CACHE||nextId>MAX_IDS)throw new IllegalStateException("battle ID capacity reached");entry=new Entry();entry.id=nextId++;entries.put(e.entityId(),entry);byId.put(entry.id,entry);}
                entry.seen=f.authorityTick();var detail=details.get(e.entityId());var ws=weapons.getOrDefault(e.entityId(),List.of());
                if(!sameDefinition(entry.profile,e,detail,ws)){entry.profile=new Profile(++entry.profileRevision,definition(f,e,detail,ws));entry.profileBytes=profileRecord(entry.id,entry.profile);entry.profileRepeat=f.authorityTick()+2;entry.force=true;}
                if(detail!=null&&(entry.armor==null||entry.armor.width()!=detail.armorWidth()||entry.armor.height()!=detail.armorHeight()||!entry.armor.cells().equals(detail.armor()))){entry.armor=new Armor(++entry.armorRevision,detail.armorWidth(),detail.armorHeight(),detail.armor());entry.armorBytes=armorRecord(entry.id,entry.armor);entry.armorRepeat=f.authorityTick()+2;}
                if(entry.force||f.authorityTick()<=entry.profileRepeat||entry.profileAt==Long.MIN_VALUE||now-entry.profileAt>=2000){records.add(entry.profileBytes);entry.profileSent=f.authorityTick();entry.profileAt=now;definitions++;}
                if(detail!=null&&(entry.force||f.authorityTick()<=entry.armorRepeat||entry.armorAt==Long.MIN_VALUE||now-entry.armorAt>=2000)){records.add(entry.armorBytes);entry.armorSent=f.authorityTick();entry.armorAt=now;armorUpdates++;}
                // Never suppress generation/rebuild, terminal state, or a clock reset.
                long interval=this.detail.interval(e.kind());
                if(!entry.force&&e.alive()&&entry.dynamicAt!=Long.MIN_VALUE&&now>=entry.dynamicAt&&now-entry.dynamicAt<interval){
                    throttledDynamics++;continue;
                }
                byte[] dynamic=dynamicRecord(entry.id,entry.profile,entry.armor,e,detail,ws,nativeStates.get(e.entityId()));
                if(entry.force||entry.dynamicAt==Long.MIN_VALUE||now-entry.dynamicAt>=100||!Arrays.equals(entry.lastDynamic,dynamic)){
                    records.add(dynamic);entry.lastDynamic=dynamic;entry.dynamicProfile=entry.profile;entry.dynamicArmor=entry.armor;entry.dynamicAt=now;entry.dynamicTick=f.authorityTick();entry.dynamicSim=f.simulationMillis();entry.dynamicWall=f.authorityMillis();dynamics++;if(transientKind(e.kind()))shots++;
                }else suppressedDynamics++;
                entry.force=false;
            }
            for(var item:entries.entrySet())if(!live.contains(item.getKey())&&f.authorityTick()-item.getValue().seen<=3){var o=output();o.writeByte(DROP);o.count(item.getValue().id);records.add(o.finish());}
            for(var r:f.removals()){var o=output();o.writeByte(REMOVAL);o.record(r);records.add(o.finish());}
            terminalSentAt.entrySet().removeIf(e->now<e.getValue()||now-e.getValue()>2000);
            hitSentAt.entrySet().removeIf(e->now<e.getValue().at()||now-e.getValue().at()>2000);
            for(var h:f.hitEvents()){
                if(CoopCombatMissileEndCapture.terminal(h)){
                    var last=terminalSentAt.get(h.eventId());if(last!=null&&now-last<100)continue;
                    terminalSentAt.put(h.eventId(),now);terminalEventsSent++;
                    while(terminalSentAt.size()>512)terminalSentAt.remove(terminalSentAt.keySet().iterator().next());
                }
                if(!CoopCombatMissileEndCapture.terminal(h)){
                    var last=hitSentAt.get(h.eventId());if(last!=null&&(last.count()>=2||now>=last.at()&&now-last.at()<100))continue;
                    hitSentAt.put(h.eventId(),new HitAttempt(now,last==null?1:last.count()+1));while(hitSentAt.size()>1024)hitSentAt.remove(hitSentAt.keySet().iterator().next());
                }
                var o=output();o.writeByte(HIT);o.record(h);records.add(o.finish());
            }
            for(var e:f.entities())if(CoopCombatEntityReconciler.isShip(e.kind())){
                var beams=beamsByShip.getOrDefault(e.entityId(),List.of());
                var entry=entries.get(e.entityId());
                if(!beams.isEmpty()||entry.lastBeams==null||!entry.lastBeams.equals(beams)||now-entry.beamAt>=100){
                    var o=output();o.writeByte(BEAMS);o.count(entry.id);o.count(beams.size());for(var b:beams)o.record(new BeamState(b.fromX(),b.fromY(),b.toX(),b.toY(),b.width(),b.rgba(),b.brightness(),"",b.slotId()));records.add(o.finish());
                    entry.lastBeams=beams;entry.beamAt=now;
                }
            }
            entries.entrySet().removeIf(item->{if(now-item.getValue().dynamicAt>3000){byId.remove(item.getValue().id);return true;}return false;});
            if(!emit)return List.of();
            var result=new ArrayList<PacketBatch>();var batch=new ArrayList<byte[]>();int bytes=0;
            for(byte[] r:records){if(!batch.isEmpty()&&(bytes+r.length>4096||batch.size()>=MAX_RECORDS)){prepareBatch(f,batch,now,result);batch.clear();bytes=0;}batch.add(r);bytes+=r.length;}
            if(!batch.isEmpty())prepareBatch(f,batch,now,result);
            if(result.isEmpty())prepareBatch(f,List.of(),now,result); // source-clock heartbeat, not a fabricated entity sample
            return result;
        }
        // Scratch belongs to this battle's Sender, never to a long-lived game thread.
        // A caller thread uses one buffer; the tiny map cannot retain arbitrary task threads.
        private final Map<Thread,byte[]> compressionBuffers=new IdentityHashMap<>();
        private byte[] compress(byte[] raw,java.util.zip.Deflater z){
            if(raw.length>CoopCombatStreamWire.MAX_RECORD_BYTES)throw new IllegalArgumentException("stream record cap");
            synchronized(z){byte[] buffer;synchronized(this){var thread=Thread.currentThread();buffer=compressionBuffers.get(thread);if(buffer==null||buffer.length<raw.length+128){buffer=new byte[Math.max(8192,raw.length+128)];if(compressionBuffers.size()>=4&&!compressionBuffers.containsKey(thread))compressionBuffers.clear();compressionBuffers.put(thread,buffer);}}
                z.reset();z.setInput(raw);z.finish();int n=z.deflate(buffer);
                if(!z.finished())throw new IllegalArgumentException("compressed stream exceeds bound");return Arrays.copyOf(buffer,n);}

        }
        private void prepareBatch(CoopCombatAuthorityFrame f,List<byte[]> records,long now,List<PacketBatch> target){target.add(new PacketBatch(batch(f,records),++serial,now));}
        private List<String> packetize(List<PacketBatch> prepared,java.util.zip.Deflater z,CoopCombatWorkPool.Compression compression){
            if(prepared.isEmpty())return List.of();
            var raw=prepared.stream().map(PacketBatch::raw).toList();
            var packed=compression==null?raw.stream().map(row->compress(row,z)).toList():compression.compress(raw,row->compress(row,z));
            synchronized(this){compressionCalls+=packed.size();}
            var result=new ArrayList<String>();for(int i=0;i<prepared.size();i++){var item=prepared.get(i);result.addAll(CoopCombatStreamWire.encodeWithTokens(packed.get(i),wireBattle,wireSession,wireAuthority,wireEpoch,item.serial(),item.at()));}return result;
        }

        static byte[] batch(CoopCombatAuthorityFrame f,List<byte[]> records){var o=output();o.writeInt(MAGIC);o.string(f.sessionId());o.string(f.battleId());o.string(f.authorityPlayerId());o.writeLong(f.authorityTick());o.writeLong(f.simulationMillis());o.writeLong(f.authorityMillis());o.count(records.size());for(byte[] r:records){o.count(r.length);o.write(r);}return o.finish();}
        static final class Cursor {final Map<Integer,Profile> profiles=new HashMap<>();final Map<Integer,Armor> armor=new HashMap<>();final Map<Integer,byte[]> dynamics=new HashMap<>();final Map<Integer,Long> sentAt=new HashMap<>();void clear(){profiles.clear();armor.clear();dynamics.clear();sentAt.clear();}}
        record Baseline(List<byte[]> batches,long tick,long simulation,long serial,int entities){Baseline{batches=List.copyOf(batches);}}
        private List<byte[]> independentRecords(Cursor cursor,long now,boolean full){return independentRecords(cursor,now,full,entries.values());}
        private List<byte[]> independentRecords(Cursor cursor,long now,boolean full,Collection<Entry> selected){
            var records=new ArrayList<byte[]>();for(var entry:selected){
                if(entry.lastDynamic==null||entry.dynamicProfile==null)continue;var profile=entry.dynamicProfile;var shape=profile.frame().entities().get(0);
                if(transientKind(shape.kind())&&now-entry.dynamicAt>600)continue;
                if(full||!profile.equals(cursor.profiles.get(entry.id))){records.add(profileRecord(entry.id,profile));cursor.profiles.put(entry.id,profile);}
                if(entry.dynamicArmor!=null&&(full||!entry.dynamicArmor.equals(cursor.armor.get(entry.id)))){records.add(armorRecord(entry.id,entry.dynamicArmor));cursor.armor.put(entry.id,entry.dynamicArmor);}
                if(full||entry.lastDynamic!=cursor.dynamics.get(entry.id)||now-cursor.sentAt.getOrDefault(entry.id,Long.MIN_VALUE/2)>=100){records.add(entry.lastDynamic);cursor.dynamics.put(entry.id,entry.lastDynamic);cursor.sentAt.put(entry.id,now);}
                if(entry.lastBeams!=null){var o=output();o.writeByte(BEAMS);o.count(entry.id);var beams=now-entry.beamAt<=250?entry.lastBeams:List.<BeamState>of();o.count(beams.size());for(var b:beams)o.record(new BeamState(b.fromX(),b.fromY(),b.toX(),b.toY(),b.width(),b.rgba(),b.brightness(),"",b.slotId()));records.add(o.finish());}
            }
            // Cursor cleanup is local to this recipient, never a cross-player ACK or definition cache.
            cursor.profiles.keySet().retainAll(byId.keySet());cursor.armor.keySet().retainAll(byId.keySet());cursor.dynamics.keySet().retainAll(byId.keySet());cursor.sentAt.keySet().retainAll(byId.keySet());return records;
        }
        private List<List<byte[]>> groups(List<byte[]> records){var result=new ArrayList<List<byte[]>>();var group=new ArrayList<byte[]>();int bytes=0;for(var row:records){if(!group.isEmpty()&&(bytes+row.length>4096||group.size()>=MAX_RECORDS)){result.add(List.copyOf(group));group.clear();bytes=0;}group.add(row);bytes+=row.length;}if(!group.isEmpty())result.add(group);return result;}
        List<String> emitFor(Cursor cursor,long now,java.util.zip.Deflater compressor){var result=new ArrayList<PacketBatch>();synchronized(this){if(lastFrame==null)return List.of();var stamped=new LinkedHashMap<Header,List<Entry>>();for(var entry:entries.values())if(entry.lastDynamic!=null)stamped.computeIfAbsent(new Header(session,battle,authority,entry.dynamicTick,entry.dynamicSim,entry.dynamicWall),k->new ArrayList<>()).add(entry);
            for(var group:stamped.entrySet()){var h=group.getKey();var clock=new CoopCombatAuthorityFrame(session,battle,authority,h.tick(),h.sim(),List.of(),List.of(),List.of()).withAuthorityMillis(h.wall());for(var rows:groups(independentRecords(cursor,now,false,group.getValue())))prepareBatch(clock,rows,now,result);}if(result.isEmpty())prepareBatch(lastFrame,List.of(),now,result);}return packetize(result,compressor,null);}
        /** Complete dependencies at a single captured authority boundary; no historical hits. */
        synchronized Baseline baseline(Cursor cursor,List<CoopCombatEncodeWorker.Input> complete,long now){return baseline(cursor,complete,now,List.of());}
        synchronized Baseline baseline(Cursor cursor,List<CoopCombatEncodeWorker.Input> complete,long now,List<Removal> tombstones){
            if(complete.isEmpty())throw new IllegalArgumentException("empty recovery capture");long cut=complete.get(0).frame().authorityTick();for(var page:complete){if(page.frame().authorityTick()!=cut)throw new IllegalArgumentException("non-atomic recovery pages");for(var entity:page.frame().entities()){var entry=entries.get(entity.entityId());if(entry!=null)entry.force=true;}encode(page.frame(),page.runtime(),now,null);}var roster=new HashSet<String>();for(var page:complete)for(var entity:page.frame().entities())roster.add(entity.entityId());entries.entrySet().removeIf(e->{if(!roster.contains(e.getKey())){byId.remove(e.getValue().id);return true;}return false;});cursor.clear();var raw=new ArrayList<byte[]>();int bytes=0;for(var rows:groups(baselineRecords(cursor,now,tombstones))){var b=batch(lastFrame,rows);bytes+=b.length;if(bytes>2*1024*1024)throw new IllegalStateException("baseline exceeds two MiB");raw.add(b);}if(raw.isEmpty())raw.add(batch(lastFrame,List.of()));return new Baseline(raw,cut,lastFrame.simulationMillis(),serial,entries.size());
        }
        private List<byte[]> baselineRecords(Cursor cursor,long now,List<Removal> tombstones){var rows=independentRecords(cursor,now,true);for(var death:tombstones){var o=output();o.writeByte(REMOVAL);o.record(death);rows.add(o.finish());}return rows;}
        synchronized String statistics(){return "compressionCalls="+compressionCalls+" definitions="+definitions+" armorUpdates="+armorUpdates+" dynamics="+dynamics+" lightweightShots="+shots+" rebuildRequests="+requests+" suppressedDynamics="+suppressedDynamics+" throttledDynamics="+throttledDynamics+" "+detail.statistics();}
    }
    static final class Receiver {
        private static final class Cached {
            Profile profile,appliedProfile;Armor armor,appliedArmor;Dynamic pending,applied;long touched,drop=-1,beamTick=-1,beamAt=Long.MIN_VALUE/2;List<BeamState> beams=List.of();
            Cached copy(){var x=new Cached();x.profile=profile;x.appliedProfile=appliedProfile;x.armor=armor;x.appliedArmor=appliedArmor;x.pending=pending;x.applied=applied;x.touched=touched;x.drop=drop;x.beamTick=beamTick;x.beamAt=beamAt;x.beams=beams;return x;}
        }
        final String session,battle,authority;
        final CoopCombatStreamWire.Assembly assembly;
        private final Map<Integer,Cached> cache=new LinkedHashMap<>();
        private final Set<Integer> missing=new LinkedHashSet<>();
        private final Map<String,Integer> identityKeys=new LinkedHashMap<>();
        private record CommitMutation(Runnable action) implements Runnable {public void run(){action.run();}}
        private record RemovalMutation(Runnable action) implements Runnable {public void run(){action.run();}}
        private Map<Integer,Cached> undo;private Map<String,Integer> undoKeys;
        private final Map<String,Removal> removals=new LinkedHashMap<>();private final Map<String,Removal> deathLedger=new LinkedHashMap<>();
        private final Map<String,Long> tombstones=new LinkedHashMap<>();
        private final Map<String,HitEvent> hits=new LinkedHashMap<>();
        private final Map<String,Long> hitReceivedAt=new LinkedHashMap<>();
        private String expectedEpochToken="";
        void expectEpoch(String epoch){expectedEpochToken=coop.net.CoopMessages.wireToken(epoch);}
        private long baselineSerialFloor=-1;private int hullCursor,transientCursor,weaponCursor;private String preferredOwner="",preferredControlled="";
        void prefer(String owner,String controlled){preferredOwner=owner;preferredControlled=controlled;}
        private boolean preferred(Cached c){var e=c.appliedProfile.frame().entities().get(0);return !preferredOwner.isEmpty()&&preferredOwner.equals(e.ownerPlayerId());}

        private long eventTick=-1,latestTick=-1,simulation,wall=-1,publication,receivedAt,nextRequest;
        private boolean dirty,retirementSweepPending;
        private Map<String,CoopCombatSnapshotBuffer.MotionSample> motionSamples=Map.of();
        private Map<String,List<WeaponState>> completeLoadouts=Map.of();
        long decodeUs,acceptedBatches,rejectedBatches,rollbackCopiedEntries,maintenancePasses,retirementPasses;
        Receiver(String session,String battle,String authority){this.session=session;this.battle=battle;this.authority=authority;assembly=new CoopCombatStreamWire.Assembly(battle);}
        boolean belongs(String s,String b,String a){return session.equals(s)&&battle.equals(b)&&authority.equals(a);}
        void accept(String sender,String body,int chunk,long serial,long now){
            if(!authority.equals(sender))throw new IllegalArgumentException("stream authority");if(serial<=baselineSerialFloor)return;if(!expectedEpochToken.isEmpty()&&!expectedEpochToken.equals(CoopCombatStreamWire.epochToken(body)))return;
            long start=System.nanoTime();try{byte[] raw=assembly.accept(body,chunk,serial,now);if(raw!=null)acceptRaw(raw,now);}catch(RuntimeException ex){rejectedBatches++;throw ex;}finally{decodeUs=(System.nanoTime()-start)/1000;}
        }
        void acceptRaw(byte[] raw,long now){
            if(raw.length>CoopCombatStreamWire.MAX_RECORD_BYTES)throw new IllegalArgumentException("stream size");
            var in=input(raw);if(in.readInt()!=MAGIC)throw new IllegalArgumentException("stream schema");
            var h=new Header(in.string(),in.string(),in.string(),in.readLong(),in.readLong(),in.readLong());
            if(!belongs(h.session(),h.battle(),h.authority())||h.tick()<0||h.sim()<0||h.wall()< -1)throw new IllegalArgumentException("stream header scope");
            if(h.tick()<latestTick-HISTORY)return;
            int count=in.count();bounded(count,MAX_RECORDS);var actions=new ArrayList<Runnable>();boolean changesRemovals=false;
            for(int n=0;n<count;n++){int length=in.count();bounded(length,CoopCombatStreamWire.MAX_RECORD_BYTES);if(length>in.available())throw new IllegalArgumentException("truncated stream record");byte[] data=new byte[length];in.readFully(data);var action=parse(data,h,now);changesRemovals|=action instanceof RemovalMutation;actions.add(action);}
            if(in.available()!=0)throw new IllegalArgumentException("stream trailing bytes");
            // Parsing precedes mutation. Semantic failures roll back only affected entity entries.
            undo=new LinkedHashMap<>();undoKeys=new LinkedHashMap<>();var oldMissing=new LinkedHashSet<>(missing);
            // A movement-only batch cannot mutate event ledgers. Keep rollback for the ledgers it can touch.
            var oldRemovals=changesRemovals?new LinkedHashMap<>(removals):null;var oldDeaths=changesRemovals?new LinkedHashMap<>(deathLedger):null;
            var oldRemovalTimes=changesRemovals?new LinkedHashMap<>(removalObservedAt):null;
            var oldTombstones=changesRemovals?new LinkedHashMap<>(tombstones):null;
            rollbackCopiedEntries+=oldMissing.size()+(oldRemovals==null?0:oldRemovals.size()+oldTombstones.size());
            // Hit inserts and repeated-removal observation times are non-validating. Commit only AFTER every entity
            // mutation has succeeded, so a semantic error needs no copy of the hit history.
            try{for(var action:actions)if(!(action instanceof CommitMutation))action.run();}
            catch(RuntimeException ex){
                for(var e:undo.entrySet()){if(e.getValue()==null)cache.remove(e.getKey());else cache.put(e.getKey(),e.getValue());}
                for(var e:undoKeys.entrySet()){if(e.getValue()==null)identityKeys.remove(e.getKey());else identityKeys.put(e.getKey(),e.getValue());}
                missing.clear();missing.addAll(oldMissing);
                if(oldRemovals!=null){deathLedger.clear();deathLedger.putAll(oldDeaths);removalObservedAt.clear();removalObservedAt.putAll(oldRemovalTimes);removals.clear();removals.putAll(oldRemovals);tombstones.clear();tombstones.putAll(oldTombstones);}
                throw ex;
            }finally{undo=null;undoKeys=null;}
            for(var action:actions)if(action instanceof CommitMutation)action.run();
            while(identityKeys.size()>MAX_CACHE*2)identityKeys.remove(identityKeys.keySet().iterator().next());
            boolean newerTick=h.tick()>latestTick;
            if(newerTick){latestTick=h.tick();simulation=h.sim();wall=h.wall();receivedAt=now;}
            acceptedBatches++;dirty=true;retirementSweepPending=true;
            if(newerTick){maintenancePasses++;
            cache.entrySet().removeIf(e->{var c=e.getValue();boolean expire=latestTick-c.touched>HISTORY&&(c.profile==null||transientKind(c.profile.frame().entities().get(0).kind()));if(expire)missing.remove(e.getKey());return expire;});
            // A hit can arrive after eight authority ticks while its ship is still smoothly
            // interpolating. Retain from first receipt, independently of snapshot catch-up.
            hits.entrySet().removeIf(e->now-hitReceivedAt.getOrDefault(e.getKey(),now)>1200);
            hitReceivedAt.keySet().retainAll(hits.keySet());
            if(tombstones.size()>MAX_CACHE*2)throw new IllegalStateException("battle tombstone bound");
            }
        }
        private void remember(int key){if(undo!=null&&!undo.containsKey(key)){var c=cache.get(key);undo.put(key,c==null?null:c.copy());}}
        private Cached cached(int key,long tick){id(key);remember(key);var c=cache.get(key);if(c==null){if(cache.size()>=MAX_CACHE)throw new IllegalArgumentException("stream cache cap");c=new Cached();cache.put(key,c);}c.touched=Math.max(c.touched,tick);return c;}
        private Runnable parse(byte[] bytes,Header h,long now){
            var i=input(bytes);int kind=i.readUnsignedByte();Runnable action;
            if(kind==PROFILE){
                int key=i.count(),rev=i.count();id(key);id(rev);int length=i.count();bounded(length,CoopCombatStreamWire.MAX_RECORD_BYTES);if(length>i.available())throw new IllegalArgumentException("profile length");byte[] data=new byte[length];i.readFully(data);var f=CoopCombatAuthorityFrameBinary.decode(data);
                if(!f.belongsTo(session,battle,authority)||f.entities().size()!=1||!f.hitEvents().isEmpty()||!f.removals().isEmpty()||!f.beams().isEmpty())throw new IllegalArgumentException("profile scope");
                var e=f.entities().get(0);if(!CoopBattleEntityId.hasConsistentOwnerTag(e.entityId(),e.ownerPlayerId(),authority))throw new IllegalArgumentException("profile owner");
                action=()->{
                    var prior=identityKeys.get(e.entityId());if(prior!=null&&prior>key)return;
                    if(prior==null||prior!=key){if(!undoKeys.containsKey(e.entityId()))undoKeys.put(e.entityId(),prior);identityKeys.put(e.entityId(),key);if(prior!=null){remember(prior);cache.remove(prior);missing.remove(prior);}}
                    var c=cached(key,h.tick());if(c.profile!=null){if(rev<c.profile.revision())return;if(!c.profile.frame().entities().get(0).entityId().equals(e.entityId()))throw new IllegalArgumentException("reused short ID");if(rev==c.profile.revision()&&!c.profile.frame().equals(f))throw new IllegalArgumentException("changed profile revision");}
                    // Recovery rosters can still contain hulks. Keep their validated
                    // definitions so the roster is complete; apply() preserves death.
                    c.profile=new Profile(rev,f);apply(key,c);
                };
            }else if(kind==ARMOR){
                int key=i.count(),rev=i.count(),width=i.count(),height=i.count();id(key);id(rev);bounded(width,64);bounded(height,64);String cells=i.string();
                new ShipState("validate","",1,0,0,1,width,height,cells,0,0,"","");var armor=new Armor(rev,width,height,cells);
                action=()->{var c=cached(key,h.tick());if(c.armor!=null&&rev<c.armor.revision())return;if(c.armor!=null&&rev==c.armor.revision()&&!c.armor.equals(armor))throw new IllegalArgumentException("changed armor revision");c.armor=armor;apply(key,c);};
            }else if(kind==SHIP||kind==SHOT){
                int key=i.count(),pr=i.count(),ar=i.count();id(key);id(pr);bounded(ar,MAX_IDS);
                float x=i.readFloat(),y=i.readFloat(),vx=i.readFloat(),vy=i.readFloat(),angle=i.readFloat(),angular=i.readFloat();int flags=i.readUnsignedByte();
                EntityState entity;ShipState detail=null;var weapons=new ArrayList<WeaponState>();CoopCombatNativeRuntime.State nativeState=null;
                if(kind==SHOT){bounded(flags,7);if((flags&4)!=0&&(flags&2)==0)throw new IllegalArgumentException("mine presentation requires missile propulsion");
                    MissileVisual propulsion=null;if((flags&2)!=0){int commands=i.readUnsignedByte(),status=i.readUnsignedByte();bounded(status,3);float flightTime=i.readFloat();propulsion=new MissileVisual(commands,(status&1)!=0,(status&2)!=0,flightTime,(flags&4)!=0?i.readMineVisual():null);}
                    entity=new EntityState("dynamic","",propulsion==null?CoopSharedCombatFrame.EntityKind.PROJECTILE:CoopSharedCombatFrame.EntityKind.MISSILE,CoopSharedCombatFrame.Side.FRIENDLY,"","",x,y,vx,vy,angle,angular,1,0,false,false,CoopShieldType.NONE,angle,0,0,(flags&1)!=0).withPropulsion(propulsion);
                }else{
                    bounded(flags,31);int shield=i.readUnsignedByte();if(shield>=CoopShieldType.values().length)throw new IllegalArgumentException("shield type");float hull=i.readFloat(),flux=i.readFloat(),sf=i.readFloat(),sr=i.readFloat(),sa=i.readFloat();
                    entity=new EntityState("dynamic","",CoopSharedCombatFrame.EntityKind.SHIP,CoopSharedCombatFrame.Side.FRIENDLY,"","",x,y,vx,vy,angle,angular,hull,flux,(flags&2)!=0,(flags&4)!=0,CoopShieldType.values()[shield],sf,sr,sa,(flags&1)!=0);
                    if((flags&8)!=0)detail=new ShipState("dynamic","",i.readFloat(),i.readFloat(),i.readFloat(),i.readFloat(),0,0,"",0,0,"","",(flags&16)!=0,i.readFloat(),i.readVisualState());
                    int n=i.count();bounded(n,512);for(int w=0;w<n;w++){long cooldown=i.readLong();int ammo=i.readInt(),bits=(i.readUnsignedByte()<<8)|i.readUnsignedByte();weapons.add(new WeaponState("dynamic",Integer.toString(w),"dynamic",cooldown,ammo,CoopCombatWeaponBits.firing(bits),CoopCombatWeaponBits.disabled(bits),CoopCombatWeaponBits.angle(bits)));}
                    nativeState=CoopCombatNativeRuntime.read(i);
                }
                if((detail==null)!=(ar==0))throw new IllegalArgumentException("armor/detail reference mismatch");
                var d=new Dynamic(h.tick(),h.sim(),h.wall(),now,pr,ar,entity,detail,List.copyOf(weapons),nativeState);
                action=()->{var c=cached(key,h.tick());if(h.tick()<=c.drop||c.pending!=null&&h.tick()<=c.pending.tick()||c.applied!=null&&h.tick()<=c.applied.tick())return;c.pending=d;apply(key,c);};
            }else if(kind==REMOVAL){
                var r=i.readRemoval();if(r.tick()>h.tick())throw new IllegalArgumentException("future removal");CoopBattleEntityId.fromWireKey(r.entityId());
                var known=removals.get(r.entityId());
                action=known!=null&&known.tick()>=r.tick()?new CommitMutation(()->removalObservedAt.put(r.entityId(),now)):new RemovalMutation(()->{removalObservedAt.put(r.entityId(),now);var old=removals.get(r.entityId());if(old!=null&&old.tick()>=r.tick())return;removals.put(r.entityId(),r);tombstones.put(r.entityId(),h.tick());deathLedger.put(r.entityId(),r);while(removals.size()>256)removals.remove(removals.keySet().iterator().next());cache.forEach((key,c)->{if(c.profile!=null&&c.profile.frame().entities().get(0).entityId().equals(r.entityId())){remember(key);c.applied=null;c.pending=null;missing.remove(key);}});});
            }else if(kind==HIT){var event=i.readHitEvent();if(event.authorityTick()>h.tick())throw new IllegalArgumentException("future hit");action=hits.containsKey(event.eventId())?()->{}:new CommitMutation(()->{if(!hits.containsKey(event.eventId())){hits.put(event.eventId(),event);hitReceivedAt.put(event.eventId(),now);}while(hits.size()>256){var first=hits.keySet().iterator().next();hits.remove(first);hitReceivedAt.remove(first);}});
            }else if(kind==BEAMS){int key=i.count();id(key);int n=i.count();bounded(n,256);var beams=new ArrayList<BeamState>();for(int b=0;b<n;b++)beams.add(i.readBeamState());action=()->{var c=cached(key,h.tick());if(h.tick()>c.beamTick){c.beams=List.copyOf(beams);c.beamTick=h.tick();c.beamAt=now;}if(c.profile==null)missing.add(key);};
            }else if(kind==DROP){int key=i.count();id(key);action=()->{var c=cached(key,h.tick());if(c.profile!=null&&transientKind(c.profile.frame().entities().get(0).kind())&&(c.applied==null||h.tick()>c.applied.tick())){c.drop=Math.max(c.drop,h.tick());c.applied=null;c.pending=null;missing.remove(key);}};
            }else throw new IllegalArgumentException("unknown stream record");
            if(i.available()!=0)throw new IllegalArgumentException("trailing stream record");return action;
        }
        private void apply(int key,Cached c){
            var d=c.pending;if(d==null){if(c.profile!=null)missing.remove(key);return;}
            if(c.profile==null||c.profile.revision()<d.profileRevision()||d.armorRevision()>0&&(c.armor==null||c.armor.revision()<d.armorRevision())){missing.add(key);return;}
            if(c.profile.revision()!=d.profileRevision()||d.armorRevision()>0&&c.armor.revision()!=d.armorRevision())return;
            var p=c.profile.frame();var e=p.entities().get(0);
            if(tombstones.containsKey(e.entityId())){c.pending=null;missing.remove(key);return;}
            if(transientKind(e.kind())!=transientKind(d.entity().kind())||p.weapons().size()!=d.weapons().size()||p.shipStates().isEmpty()!=(d.detail()==null))throw new IllegalArgumentException("dynamic profile mismatch");
            c.applied=d;c.appliedProfile=c.profile;c.appliedArmor=c.armor;c.pending=null;missing.remove(key);
        }
        long stateTick(String entity){long tick=tombstones.getOrDefault(entity,-1L);Integer key=identityKeys.get(entity);var c=key==null?null:cache.get(key);return c==null||c.applied==null?tick:Math.max(tick,c.applied.tick());}
        long appliedTick(){return latestTick;}long appliedSimulation(){return simulation;}
        void baselineFloor(long serial){baselineSerialFloor=serial;}
        void inheritTombstones(Receiver old){if(old!=null){tombstones.putAll(old.tombstones);deathLedger.putAll(old.deathLedger);retirementSweepPending=true;}}
        List<Removal> deaths(){return List.copyOf(deathLedger.values());}
        boolean baselineComplete(int expected){return expected>=0&&cache.size()==expected&&dependenciesComplete()&&cache.values().stream().allMatch(c->c.profile!=null&&(c.applied!=null||tombstones.containsKey(c.profile.frame().entities().get(0).entityId())));}
        boolean dependenciesComplete(){return missing.isEmpty()&&cache.values().stream().noneMatch(c->c.pending!=null);}
        /** Absolute damage is in dynamic state. Reliable hit messages only authorize presentation. */
        void reliable(CoopCombatAuthorityFrame events,long now,boolean show){
            if(!events.belongsTo(session,battle,authority))throw new IllegalArgumentException("event scope");
            eventTick=Math.max(eventTick,events.authorityTick());
            for(var r:events.removals()){tombstones.put(r.entityId(),r.tick());deathLedger.put(r.entityId(),r);removals.put(r.entityId(),r);removalObservedAt.put(r.entityId(),now);retirementSweepPending=true;}
            for(var h:events.hitEvents())if(CoopCombatMissileEndCapture.terminal(h)){tombstones.put(h.targetEntityId(),h.authorityTick());retirementSweepPending=true;}
            // A reliable control batch contains one frame per event. Ordinary hits cannot
            // change the retirement result until state/dependency work changes the cache.
            // Keep the original scan for those mutations, including late profiles missing armor.
            if(retirementSweepPending){
                cache.forEach((k,c)->{if(c.profile!=null&&tombstones.containsKey(c.profile.frame().entities().get(0).entityId())){c.applied=c.pending=null;missing.remove(k);}});
                retirementPasses++;retirementSweepPending=false;
            }
            if(show)for(var h:events.hitEvents())if(!hits.containsKey(h.eventId())){hits.put(h.eventId(),h);hitReceivedAt.put(h.eventId(),now);}
            while(hits.size()>256){var id=hits.keySet().iterator().next();hits.remove(id);hitReceivedAt.remove(id);}if(tombstones.size()>MAX_CACHE*2)throw new IllegalStateException("battle tombstone bound");dirty=true;
        }
        String requests(long now){
            if(now<nextRequest||missing.isEmpty())return "";nextRequest=now+250;
            var selected=missing.stream().limit(32).toList();missing.removeAll(selected);missing.addAll(selected);
            return selected.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        }
        void requestEntity(String entity){for(var entry:cache.entrySet())if(entry.getValue().profile!=null&&entry.getValue().profile.frame().entities().get(0).entityId().equals(entity)&&missing.add(entry.getKey()))retirementSweepPending=true;}
        private final Map<String,Long> removalObservedAt=new LinkedHashMap<>();
        CoopCombatAuthorityFrame flush(long now){
            if(removals.entrySet().removeIf(e->now-removalObservedAt.getOrDefault(e.getKey(),now)>1500))dirty=true;
            removalObservedAt.keySet().retainAll(removals.keySet());
            for(var c:cache.values())if(c.applied!=null&&transientKind(c.appliedProfile.frame().entities().get(0).kind())&&now-c.applied.at()>600){c.applied=null;dirty=true;}
            if(!dirty||latestTick<0)return null;dirty=false;
            var entities=new ArrayList<EntityState>();var weapons=new ArrayList<WeaponState>();var details=new ArrayList<ShipState>();var beams=new ArrayList<BeamState>();
            var samples=new HashMap<String,CoopCombatSnapshotBuffer.MotionSample>();
            var loadouts=new HashMap<String,List<WeaponState>>();
            var hulls=new ArrayList<Cached>();var transients=new ArrayList<Cached>();
            for(var c:cache.values())if(c.applied!=null&&c.appliedProfile!=null){
                var shape=c.appliedProfile.frame().entities().get(0);if(tombstones.containsKey(shape.entityId()))continue;
                (transientKind(shape.kind())?transients:hulls).add(c);
            }
            hulls.sort(Comparator.<Cached>comparingInt(c->c.appliedProfile.frame().entities().get(0).entityId().equals(preferredControlled)?0:preferred(c)?1:2)
                    .thenComparing(Comparator.comparingLong((Cached c)->c.applied.tick()).reversed()));
            var ordered=new ArrayList<Cached>();
            if(hulls.size()<=MAX_ENTITIES)ordered.addAll(hulls);
            else{
                // Keep the controlled hull, then fairly rotate other hulls only when hulls alone
                // exceed the protocol limit. Projectile traffic never displaces ordinary motion.
                var controlled=hulls.stream().filter(c->c.appliedProfile.frame().entities().get(0).entityId().equals(preferredControlled)).findFirst().orElse(null);
                if(controlled!=null){ordered.add(controlled);hulls.remove(controlled);}
                // Mixed receive times must not reorder the circular hull lane between flushes.
                hulls.sort(Comparator.<Cached>comparingInt(c->preferred(c)?0:1)
                        .thenComparing(c->c.appliedProfile.frame().entities().get(0).entityId()));
                int start=Math.floorMod(hullCursor,hulls.size()),count=MAX_ENTITIES-ordered.size();
                for(int n=0;n<count;n++)ordered.add(hulls.get((start+n)%hulls.size()));
                hullCursor=(start+count)%hulls.size();
            }
            int transientCount=Math.min(MAX_ENTITIES-ordered.size(),transients.size());
            if(transientCount>0){int start=Math.floorMod(transientCursor,transients.size());for(int n=0;n<transientCount;n++)ordered.add(transients.get((start+n)%transients.size()));transientCursor=(start+transientCount)%transients.size();}
            for(var c:ordered){
                var d=c.applied;var p=c.appliedProfile.frame();var shape=p.entities().get(0);
                var e=d.entity();float dt=(float)Math.max(0,Math.min(60,simulation-d.sim()))/1000f;
                var raw=new EntityState(shape.entityId(),shape.ownerPlayerId(),shape.kind(),shape.side(),shape.specId(),shape.displayName(),e.x(),e.y(),e.velocityX(),e.velocityY(),e.facing(),e.angularVelocity(),e.hullFraction(),e.fluxLevel(),e.shieldPresent(),e.shieldActive(),e.shieldType(),e.shieldFacing(),e.shieldRadius(),e.shieldArc(),e.alive(),shape.sourceEntityId(),shape.sourceSlotId(),shape.sourceWeaponId(),e.propulsion());
                samples.put(shape.entityId(),new CoopCombatSnapshotBuffer.MotionSample(raw,d.tick(),d.sim(),d.at()));
                entities.add(new EntityState(shape.entityId(),shape.ownerPlayerId(),shape.kind(),shape.side(),shape.specId(),shape.displayName(),e.x()+e.velocityX()*dt,e.y()+e.velocityY()*dt,e.velocityX(),e.velocityY(),e.facing()+e.angularVelocity()*dt,e.angularVelocity(),e.hullFraction(),e.fluxLevel(),e.shieldPresent(),e.shieldActive(),e.shieldType(),e.shieldFacing(),e.shieldRadius(),e.shieldArc(),e.alive(),shape.sourceEntityId(),shape.sourceSlotId(),shape.sourceWeaponId(),e.propulsion()));
                if(d.detail()!=null){var a=c.appliedArmor;var s=p.shipStates().get(0);var l=d.detail();details.add(new ShipState(shape.entityId(),s.variantId(),l.hitpoints(),l.currentFlux(),l.hardFlux(),l.combatReadiness(),a.width(),a.height(),a.cells(),s.vents(),s.capacitors(),s.hullMods(),s.wings(),l.phased(),l.alpha(),l.visual()));}
                if(!transientKind(shape.kind()))loadouts.put(shape.entityId(),p.weapons());
                if(now-c.beamAt<=250)for(var b:c.beams)if(beams.size()<256)beams.add(new BeamState(b.fromX(),b.fromY(),b.toX(),b.toY(),b.width(),b.rgba(),b.brightness(),shape.entityId(),b.slotId()));
            }
            // Dynamic weapon pages have their own fair budget. Never drop an entire hull's
            // transform because its weapon page does not fit. The immutable profile sidecar
            // preserves a complete authenticated blueprint even before that dynamic page arrives.
            var armed=ordered.stream().filter(c->!c.applied.weapons().isEmpty()).toList();
            int weaponCount=armed.stream().mapToInt(c->c.applied.weapons().size()).sum();
            int start=weaponCount<=MAX_WEAPONS||armed.isEmpty()?0:Math.floorMod(weaponCursor,armed.size());
            for(int n=0;n<armed.size();n++){
                int index=(start+n)%armed.size();var c=armed.get(index);var d=c.applied;var p=c.appliedProfile.frame();
                if(weapons.size()+d.weapons().size()>MAX_WEAPONS){weaponCursor=index;break;}
                for(int slot=0;slot<d.weapons().size();slot++){var w=d.weapons().get(slot);var spec=p.weapons().get(slot);weapons.add(new WeaponState(p.entities().get(0).entityId(),spec.slotId(),spec.weaponId(),w.cooldownRemainingMillis(),w.ammoRemaining(),w.firing(),w.disabled(),w.angle()));}
                weaponCursor=(index+1)%armed.size();
            }
            motionSamples=Map.copyOf(samples);
            completeLoadouts=Map.copyOf(loadouts);
            publication=Math.max(publication+1,Math.max(latestTick,eventTick));
            return new CoopCombatAuthorityFrame(session,battle,authority,publication,simulation,entities,weapons,new ArrayList<>(hits.values()),details,removals.values().stream().limit(256).toList(),beams,wall);
        }
        Map<String,CoopCombatNativeRuntime.State> nativeStates(){var result=new HashMap<String,CoopCombatNativeRuntime.State>();for(var c:cache.values())if(c.applied!=null&&c.appliedProfile!=null&&c.applied.nativeState()!=null)result.put(c.appliedProfile.frame().entities().get(0).entityId(),c.applied.nativeState());return result;}
        Map<String,CoopCombatSnapshotBuffer.MotionSample> motionSamples(){return motionSamples;}
        Map<String,List<WeaponState>> completeLoadouts(){return completeLoadouts;}
        long receivedAt(){return receivedAt;}
        String statistics(){return "streamRollbackCopiedEntries="+rollbackCopiedEntries+" streamMaintenancePasses="+maintenancePasses+" entityBatches="+acceptedBatches+" rejectedBatches="+rejectedBatches+" pendingBatches="+assembly.pending()+" missingDefinitions="+missing.size()+" decodeUs="+decodeUs+" streamRetirementPasses="+retirementPasses;}
    }
    static boolean transientKind(CoopSharedCombatFrame.EntityKind kind){return kind==CoopSharedCombatFrame.EntityKind.PROJECTILE||kind==CoopSharedCombatFrame.EntityKind.MISSILE;}
}
