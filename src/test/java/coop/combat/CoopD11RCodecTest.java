package coop.combat;

import org.junit.jupiter.api.Test;
import java.util.*;
import java.net.URLClassLoader;
import java.io.ByteArrayOutputStream;
import java.util.zip.DeflaterOutputStream;
import static org.junit.jupiter.api.Assertions.*;

class CoopD11RCodecTest {
    static CoopCombatAuthorityFrame detailed() {
        var ship=CoopCombatEntityReconcilerTest.ship(new CoopBattleEntityId("host","fleet-member:a").wireKey());
        byte[] armor={0x42,(byte)0xc8,0,0};
        var detail=new CoopCombatAuthorityFrame.ShipState(ship.entityId(),"wolf_Attack",123,400,200,.7f,
                1,1,Base64.getEncoder().encodeToString(armor),5,7,
                CoopCombatEngineReplica.pack(List.of("mod,with|unicode中文")),"");
        return new CoopCombatAuthorityFrame("s","b","host",7,700,List.of(ship),List.of(),List.of(),List.of(detail),
                List.of(new CoopCombatAuthorityFrame.Removal(new CoopBattleEntityId("host","fleet-member:dead").wireKey(),6,true)));
    }
    @Test void v4RoundTripsRealArmorFluxLoadoutAndTombstones() {
        var frame=detailed(); assertEquals(frame,CoopCombatAuthorityFrame.decodeBody(frame.encodeBody()));
        assertEquals(List.of("mod,with|unicode中文"),CoopCombatEngineReplica.unpack(frame.shipStates().get(0).hullMods()));
        assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrame.decodeBody(frame.encodeBody().replace("\nR|", "\nUNKNOWN|")));
    }
    @Test void rejectsInvalidArmorAndRevivedTombstonesInOneFrame() {
        assertThrows(IllegalArgumentException.class,()->new CoopCombatAuthorityFrame.ShipState("a","",1,2,3,.5f,0,0,"",0,0,"",""));
        assertThrows(IllegalArgumentException.class,()->new CoopCombatAuthorityFrame.ShipState("a","",1,2,1,.5f,1,1,"",0,0,"",""));
        var frame=detailed();
        assertThrows(IllegalArgumentException.class,()->new CoopCombatAuthorityFrame("s","b","host",7,700,
                frame.entities(),List.of(),List.of(),frame.shipStates(),List.of(new CoopCombatAuthorityFrame.Removal(frame.entities().get(0).entityId(),7,true))));
    }
    @Test void interoperatesWithLegacyZlibAndRejectsTruncationTrailingDataAndBombs() throws Exception {
        byte[] raw=detailed().encodeBody().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();try(var out=new DeflaterOutputStream(bytes)){out.write(raw);}
        byte[] compressed=bytes.toByteArray();assertArrayEquals(raw,CoopCombatAuthorityFrameTransfer.decompress(compressed,raw.length));
        assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameTransfer.decompress(compressed,raw.length-1));
        assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameTransfer.decompress(Arrays.copyOf(compressed,compressed.length-1),raw.length));
        assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameTransfer.decompress(Arrays.copyOf(compressed,compressed.length+1),raw.length));
        assertThrows(IllegalArgumentException.class,()->CoopCombatAuthorityFrameTransfer.decompress(compressed,0));
    }
    @Test void codecRunsUnderClassLoaderWhichRejectsSandboxForbiddenStreams() throws Exception {
        var location=CoopCombatAuthorityFrameTransfer.class.getProtectionDomain().getCodeSource().getLocation();
        try(URLClassLoader loader=new URLClassLoader(new java.net.URL[]{location},getClass().getClassLoader()) {
            @Override protected Class<?> loadClass(String name,boolean resolve) throws ClassNotFoundException {
                if(name.equals("java.io.ByteArrayOutputStream")||name.equals("java.util.zip.DeflaterOutputStream")
                        ||name.equals("java.util.zip.InflaterInputStream")) throw new SecurityException("game sandbox");
                if(name.startsWith("coop.combat.CoopCombatAuthorityFrameTransfer")) {
                    Class<?> result=findLoadedClass(name);if(result==null)result=findClass(name);
                    if(resolve)resolveClass(result);return result;
                }
                return super.loadClass(name,resolve);
            }
        }) {
            Class<?> codec=loader.loadClass(CoopCombatAuthorityFrameTransfer.class.getName());
            var encode=codec.getMethod("encodeDatagrams",CoopCombatAuthorityFrame.class,String.class,String.class,long.class);
            var packets=(List<?>)encode.invoke(null,detailed(),1+"",2+"",1000L);
            assertFalse(packets.isEmpty());
            var decompress=codec.getDeclaredMethod("decompress",byte[].class,int.class);decompress.setAccessible(true);
            ByteArrayOutputStream buffer=new ByteArrayOutputStream();try(var deflater=new DeflaterOutputStream(buffer)){deflater.write(new byte[]{1,2,3});}
            assertArrayEquals(new byte[]{1,2,3},(byte[])decompress.invoke(null,buffer.toByteArray(),3));
        }
    }
}
