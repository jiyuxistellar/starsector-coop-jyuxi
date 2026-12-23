package coop;

import com.thoughtworks.xstream.XStream;
import com.thoughtworks.xstream.io.xml.DomDriver;
import com.thoughtworks.xstream.converters.ConversionException;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CoopSaveVetoTest {
    @TempDir Path dir;
    @Test void threeRefusalsRetainGenerationAndRestoreThenRetry() throws Exception {
        var stream=new XStream(new DomDriver());
        CoopSaveVeto.install(stream);
        var state=new LinkedHashMap<String,Object>();
        var veto=new CoopSaveVeto();
        var pub=new CoopSavePublication();
        var announced=new AtomicInteger();
        Path old=dir.resolve("campaign.xml"),tmp=dir.resolve("campaign.xml.inprogress");
        state.put("receipt","first");
        Files.writeString(old,stream.toXML(state));
        byte[] bytes=Files.readAllBytes(old);
        state.put("receipt","next");
        for (var reason:List.of("外交事件尚未取得房主基线","世界事件不一致","保存前有待核联机业务")) {
            var restored=new AtomicInteger();
            try {
                pub.prepare(state,ok->assertFalse(ok),()->{
                    pub.restoreWith(restored::incrementAndGet);
                    throw new IllegalStateException(reason);
                });
                fail();
            } catch (IllegalStateException refused) { veto.arm(state,refused); }
            assertEquals(1,restored.get());
            assertFalse(pub.active());
            try (var out=Files.newOutputStream(tmp)) {
                var problem=assertThrows(ConversionException.class,()->stream.toXML(state,out));
                assertTrue(problem.getMessage().contains(reason));
            }
            assertTrue(veto.clear());
            assertFalse(veto.clear());
            assertEquals(Map.of("receipt","next"),state);
            assertFalse(pub.complete(state,true,announced::incrementAndGet));
            assertArrayEquals(bytes,Files.readAllBytes(old));
        }
        assertEquals(0,announced.get());
        pub.prepare(state,ok->assertTrue(ok),()->{});
        try (var out=Files.newOutputStream(tmp)) { stream.toXML(state,out); }
        Files.move(tmp,old,StandardCopyOption.REPLACE_EXISTING);
        assertTrue(pub.complete(state,true,announced::incrementAndGet));
        assertEquals(1,announced.get());
        assertEquals(state,stream.fromXML(Files.readString(old)));
    }
    @Test void saveVetoDoesNotCallAnUnidentifiedPersonalWriteAGroupSave() {
        var stream = new XStream(new DomDriver());
        CoopSaveVeto.install(stream);
        var state = new LinkedHashMap<String, Object>();
        var veto = new CoopSaveVeto();
        for (var failed : List.of(new IllegalStateException(), new IllegalStateException("原生个人档未就绪"),
                new IllegalArgumentException("detail is in the native log"))) {
            veto.arm(state, failed);
            String line = assertThrows(ConversionException.class, () -> stream.toXML(state)).getMessage();
            assertTrue(line.startsWith("本次保存已取消。"), line);
            assertFalse(line.contains("null") || line.contains("共同保存"), line);
            assertTrue(veto.clear());
        }
    }

    @Test void nativeRefusalKeepsDetailedCauseOutOfFixedDialogWithoutHidingItFromLog() {
        var stream = new XStream(new DomDriver());
        CoopSaveVeto.install(stream);
        var state = new LinkedHashMap<String, Object>();
        var veto = new CoopSaveVeto();
        String id = UUID.randomUUID().toString();
        String prefix = "个人档案与本次保存回执不符，请同步后重试 " + id;
        var inputs = Map.of(
            prefix + " / B16 碎片场原单尚未同步。请本人核对房主归档和货舱，完成回传后重新共同保存。", "原单",
            prefix + "/世界事件不一致 [colonies33, transmitters33]", "世界事件不一致",
            prefix + " / " + "未决业务".repeat(32), "回执不符",
            "外交事件尚未取得房主基线", "外交事件尚未取得房主基线",
            "未就绪\n" + "业务".repeat(80), "未就绪");
        for (var input : inputs.entrySet()) {
            var cause = new IllegalStateException(input.getKey());
            veto.arm(state, cause);
            var failure = assertThrows(ConversionException.class, () -> stream.toXML(state));
            String line = failure.getMessage();
            assertTrue(line.contains(input.getValue()), line);
            assertFalse(line.contains("Debugging information") || line.contains(id) || line.contains("\n"), line);
            assertTrue(line.length() <= 56, line);
            assertEquals(input.getKey(), cause.getMessage());
            assertTrue(veto.clear());
            assertTrue(state.isEmpty());
            assertDoesNotThrow(() -> stream.toXML(state));
        }
    }
}
