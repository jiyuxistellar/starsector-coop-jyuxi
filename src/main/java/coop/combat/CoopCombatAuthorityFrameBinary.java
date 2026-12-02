package coop.combat;

import java.nio.charset.StandardCharsets;
import java.util.*;
import coop.combat.CoopCombatAuthorityFrame.*;

/**
 * Independent binary snapshots. Primitive big-endian fields and aggregate packet assembly adapted
 * from BattleOnline BOMessageWriter/BOMessageReader (Flanshwright / 手电筒_FW).
 * Our bounded per-frame string dictionary, schema, validation and compatibility fallback are new.
 * No BattleOnline runtime, private engine bridge, world replacement or shared dictionary is needed.
 */
public final class CoopCombatAuthorityFrameBinary {
    static final int MAGIC=0x43424632,LEGACY_MAGIC=0x43424631; // CBF2 adds optional native mine presentation
    static final int MAX_BYTES=CoopCombatAuthorityFrame.MAX_BODY_CHARS*4;
    private static final int MAX_STRINGS=16384;
    private CoopCombatAuthorityFrameBinary() { }
    public static boolean matches(byte[] b){return b.length>=4&&b[0]==67&&b[1]==66&&b[2]==70&&(b[3]==49||b[3]==50);}
    public static byte[] encode(CoopCombatAuthorityFrame frame){
        var out=new Output();out.writeInt(MAGIC);out.record(frame);return out.finish();
    }
    public static CoopCombatAuthorityFrame decode(byte[] bytes){
        if(bytes.length>MAX_BYTES)throw new IllegalArgumentException("binary frame exceeds cap");
        var in=new Input(bytes);
        int schema=in.readInt();
        if(schema!=MAGIC&&schema!=LEGACY_MAGIC)throw new IllegalArgumentException("unknown binary frame schema");
        in.mineVisuals=schema==MAGIC;
        var frame=in.readCoopCombatAuthorityFrame();
        if(in.available()!=0)throw new IllegalArgumentException("trailing binary frame data");
        return frame;
    }
    private static final CoopSharedCombatFrame.EntityKind[] KINDS=CoopSharedCombatFrame.EntityKind.values();
    private static final CoopSharedCombatFrame.Side[] SIDES=CoopSharedCombatFrame.Side.values();
    private static final CoopShieldType[] SHIELDS=CoopShieldType.values();
    static final class Output {
        private final Map<String,Integer> dictionary=new HashMap<>();
        private byte[] bytes;private int offset;
        Output(){this(16384);}
        Output(int initial){bytes=new byte[initial];}
        void ensure(int n){
            if(n<0||n>MAX_BYTES-offset)throw new IllegalArgumentException("binary frame exceeds cap");
            if(offset+n>bytes.length)bytes=Arrays.copyOf(bytes,Math.min(MAX_BYTES,Math.max(offset+n,bytes.length*2)));
        }
        byte[] finish(){return Arrays.copyOf(bytes,offset);}
        void writeByte(int value){ensure(1);bytes[offset++]=(byte)value;}
        void writeBoolean(boolean value){writeByte(value?1:0);}
        void writeInt(int value){ensure(4);for(int n=24;n>=0;n-=8)bytes[offset++]=(byte)(value>>>n);}
        void writeLong(long value){ensure(8);for(int n=56;n>=0;n-=8)bytes[offset++]=(byte)(value>>>n);}
        void writeFloat(float value){writeInt(Float.floatToIntBits(value));}
        void write(byte[] value){ensure(value.length);System.arraycopy(value,0,bytes,offset,value.length);offset+=value.length;}
        void count(int value) {
            if(value<0)throw new IllegalArgumentException("negative count");
            while(value>=128){writeByte((value&127)|128);value>>>=7;}writeByte(value);
        }
        void string(String text) {
            Integer id=dictionary.get(text);
            if(id!=null){count(id<<1);return;}
            if(dictionary.size()>=MAX_STRINGS)throw new IllegalArgumentException("string dictionary exceeds cap");
            byte[] bytes=text.getBytes(StandardCharsets.UTF_8);
            if(bytes.length>MAX_BYTES)throw new IllegalArgumentException("string exceeds cap");
            count((bytes.length<<1)|1);write(bytes);dictionary.put(text,dictionary.size());
        }
        void record(CoopCombatAuthorityFrame value) {
            string(value.sessionId());
            string(value.battleId());
            string(value.authorityPlayerId());
            writeLong(value.authorityTick());
            writeLong(value.simulationMillis());
            count(value.entities().size());for(var v:value.entities())record(v);
            count(value.weapons().size());for(var v:value.weapons())record(v);
            count(value.hitEvents().size());for(var v:value.hitEvents())record(v);
            count(value.shipStates().size());for(var v:value.shipStates())record(v);
            count(value.removals().size());for(var v:value.removals())record(v);
            count(value.beams().size());for(var v:value.beams())record(v);
            writeLong(value.authorityMillis());
        }
        void record(EntityState value) {
            string(value.entityId());
            string(value.ownerPlayerId());
            writeByte(value.kind().ordinal());
            writeByte(value.side().ordinal());
            string(value.specId());
            string(value.displayName());
            writeFloat(value.x());
            writeFloat(value.y());
            writeFloat(value.velocityX());
            writeFloat(value.velocityY());
            writeFloat(value.facing());
            writeFloat(value.angularVelocity());
            writeFloat(value.hullFraction());
            writeFloat(value.fluxLevel());
            writeBoolean(value.shieldPresent());
            writeBoolean(value.shieldActive());
            writeByte(value.shieldType().ordinal());
            writeFloat(value.shieldFacing());
            writeFloat(value.shieldRadius());
            writeFloat(value.shieldArc());
            writeBoolean(value.alive());
            string(value.sourceEntityId());
            string(value.sourceSlotId());
            string(value.sourceWeaponId());
            writeBoolean(value.propulsion()!=null);if(value.propulsion()!=null)record(value.propulsion());
        }
        void record(WeaponState value) {
            string(value.shipEntityId());
            string(value.slotId());
            string(value.weaponId());
            writeLong(value.cooldownRemainingMillis());
            writeInt(value.ammoRemaining());
            writeBoolean(value.firing());
            writeBoolean(value.disabled());
            writeFloat(value.angle());
        }
        void record(HitEvent value) {
            string(value.eventId());
            writeLong(value.authorityTick());
            string(value.sourceEntityId());
            string(value.targetEntityId());
            string(value.projectileEntityId());
            writeFloat(value.damage());
            writeFloat(value.empDamage());
            writeBoolean(value.shieldHit());
            writeBoolean(value.fatal());
            writeBoolean(value.hasPosition());
            writeFloat(value.hitX());
            writeFloat(value.hitY());
        }
        void record(ShipState value) {
            string(value.entityId());
            string(value.variantId());
            writeFloat(value.hitpoints());
            writeFloat(value.currentFlux());
            writeFloat(value.hardFlux());
            writeFloat(value.combatReadiness());
            writeInt(value.armorWidth());
            writeInt(value.armorHeight());
            string(value.armor());
            writeInt(value.vents());
            writeInt(value.capacitors());
            string(value.hullMods());
            string(value.wings());
            writeBoolean(value.phased());
            writeFloat(value.alpha());
            record(value.visual());
        }
        void record(Removal value) {
            string(value.entityId());
            writeLong(value.tick());
            writeBoolean(value.destroyed());
        }
        void record(BeamState value) {
            writeFloat(value.fromX());
            writeFloat(value.fromY());
            writeFloat(value.toX());
            writeFloat(value.toY());
            writeFloat(value.width());
            writeInt(value.rgba());
            writeFloat(value.brightness());
            string(value.sourceEntityId());
            string(value.slotId());
        }
        void record(VisualState value) {
            string(value.systemId());
            string(value.systemState());
            writeFloat(value.systemLevel());
            writeFloat(value.phaseLevel());
            writeFloat(value.extraAlpha());
            writeFloat(value.extraAlpha2());
            writeInt(value.hullRgba());
            writeInt(value.engineRgba());
            writeFloat(value.flameLength());
            writeFloat(value.flameWidth());
            writeFloat(value.flameGlow());
            writeBoolean(value.hulk());
            writeBoolean(value.venting());
        }
        void record(MissileVisual value) {
            writeInt(value.commands());
            writeBoolean(value.flamedOut());
            writeBoolean(value.fizzling());
            writeFloat(value.flightTime());
            writeBoolean(value.mine()!=null);if(value.mine()!=null)record(value.mine());
        }
        void record(MineVisual value){
            writeBoolean(value.primed());writeFloat(value.untilExplosion());writeFloat(value.explosionRange());
            writeFloat(value.glowRadius());writeFloat(value.spriteAlpha());writeBoolean(value.renderGlowAbove());
        }
    }
    @FunctionalInterface private interface Item<T>{T read();}
    static final class Input {
        private final List<String> dictionary=new ArrayList<>();
        private final byte[] bytes;private int offset;private boolean mineVisuals;
        Input(byte[] value){bytes=value;}
        int available(){return bytes.length-offset;}
        void require(int n){if(n<0||n>available())throw new IllegalArgumentException("truncated binary frame");}
        int readUnsignedByte(){require(1);return bytes[offset++]&255;}
        int readInt(){require(4);int value=0;for(int i=0;i<4;i++)value=(value<<8)|(bytes[offset++]&255);return value;}
        long readLong(){require(8);long value=0;for(int i=0;i<8;i++)value=(value<<8)|(bytes[offset++]&255);return value;}
        float readFloat(){return Float.intBitsToFloat(readInt());}
        void readFully(byte[] value){require(value.length);System.arraycopy(bytes,offset,value,0,value.length);offset+=value.length;}
        int count() {
            int value=0;
            for(int shift=0;shift<=28;shift+=7){int b=readUnsignedByte();
                if(shift==28&&(b&248)!=0)throw new IllegalArgumentException("oversized binary count");
                value|=(b&127)<<shift;if((b&128)==0)return value;}
            throw new IllegalArgumentException("oversized binary count");
        }
        boolean bool() {int b=readUnsignedByte();if(b>1)throw new IllegalArgumentException("invalid boolean");return b==1;}
        <T> T enumeration(T[] values) {int n=readUnsignedByte();if(n>=values.length)throw new IllegalArgumentException("invalid enum");return values[n];}
        <T> List<T> list(Item<T> read,int maximum) {
            int n=count();if(n>maximum)throw new IllegalArgumentException("record count exceeds cap");
            var result=new ArrayList<T>(n);for(int i=0;i<n;i++)result.add(read.read());return result;
        }
        String string() {
            int code=count();int n=code>>>1;
            if((code&1)==0){if(n>=dictionary.size())throw new IllegalArgumentException("invalid string reference");return dictionary.get(n);}
            if(n>MAX_BYTES||n>available()||dictionary.size()>=MAX_STRINGS)throw new IllegalArgumentException("string exceeds cap");
            byte[] bytes=new byte[n];readFully(bytes);
            String text=new String(bytes,StandardCharsets.UTF_8);
            if(!Arrays.equals(bytes,text.getBytes(StandardCharsets.UTF_8)))throw new IllegalArgumentException("invalid UTF-8");
            dictionary.add(text);return text;
        }
        CoopCombatAuthorityFrame readCoopCombatAuthorityFrame() {
            return new CoopCombatAuthorityFrame(
                string(),
                string(),
                string(),
                readLong(),
                readLong(),
                list(this::readEntityState,256),
                list(this::readWeaponState,512),
                list(this::readHitEvent,256),
                list(this::readShipState,256),
                list(this::readRemoval,256),
                list(this::readBeamState,256),
                readLong());
        }
        EntityState readEntityState() {
            return new EntityState(
                string(),
                string(),
                enumeration(KINDS),
                enumeration(SIDES),
                string(),
                string(),
                readFloat(),
                readFloat(),
                readFloat(),
                readFloat(),
                readFloat(),
                readFloat(),
                readFloat(),
                readFloat(),
                bool(),
                bool(),
                enumeration(SHIELDS),
                readFloat(),
                readFloat(),
                readFloat(),
                bool(),
                string(),
                string(),
                string(),
                (bool()?readMissileVisual():null));
        }
        WeaponState readWeaponState() {
            return new WeaponState(
                string(),
                string(),
                string(),
                readLong(),
                readInt(),
                bool(),
                bool(),
                readFloat());
        }
        HitEvent readHitEvent() {
            return new HitEvent(
                string(),
                readLong(),
                string(),
                string(),
                string(),
                readFloat(),
                readFloat(),
                bool(),
                bool(),
                bool(),
                readFloat(),
                readFloat());
        }
        ShipState readShipState() {
            return new ShipState(
                string(),
                string(),
                readFloat(),
                readFloat(),
                readFloat(),
                readFloat(),
                readInt(),
                readInt(),
                string(),
                readInt(),
                readInt(),
                string(),
                string(),
                bool(),
                readFloat(),
                readVisualState());
        }
        Removal readRemoval() {
            return new Removal(
                string(),
                readLong(),
                bool());
        }
        BeamState readBeamState() {
            return new BeamState(
                readFloat(),
                readFloat(),
                readFloat(),
                readFloat(),
                readFloat(),
                readInt(),
                readFloat(),
                string(),
                string());
        }
        VisualState readVisualState() {
            return new VisualState(
                string(),
                string(),
                readFloat(),
                readFloat(),
                readFloat(),
                readFloat(),
                readInt(),
                readInt(),
                readFloat(),
                readFloat(),
                readFloat(),
                bool(),
                bool());
        }
        MissileVisual readMissileVisual() {
            return new MissileVisual(
                readInt(),
                bool(),
                bool(),
                readFloat(),
                mineVisuals&&bool()?readMineVisual():null);
        }
        MineVisual readMineVisual(){
            return new MineVisual(bool(),readFloat(),readFloat(),readFloat(),readFloat(),bool());
        }
    }
}
