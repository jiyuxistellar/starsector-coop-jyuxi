package coop.presence;

import org.json.JSONObject;
import org.junit.jupiter.api.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import static org.junit.jupiter.api.Assertions.*;

class CoopBrowserStatusFileTest {
    private static Path gameRoot(Path base,String name) throws Exception {
        Path root=Files.createDirectory(base.resolve(name));
        Files.createDirectories(root.resolve("saves/common"));
        Files.write(root.resolve("starfarer_obf.jar"),new byte[]{0});
        return root;
    }
    private static Path target(Path root) { return root.resolve("saves/common/"+CoopBrowserStatusFile.FILE_NAME); }
    private static void await(java.util.function.BooleanSupplier condition) throws Exception {
        long stop=System.nanoTime()+Duration.ofSeconds(4).toNanos();
        while(!condition.getAsBoolean() && System.nanoTime()<stop) Thread.sleep(20);
        assertTrue(condition.getAsBoolean(),"asynchronous writer completed within bounded timeout");
    }
    private static void remove(Path root) throws Exception {
        try(var paths=Files.walk(root)){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(p);}
    }
    @Test void disabledPublicationDoesNotCreateWorkerOrWrite() {
        if(CoopBrowserStatusFile.enabled()) return; // Parent may opt into IPC for an integration run.
        long before=Thread.getAllStackTraces().keySet().stream().filter(t->t.getName().equals("coop-browser-status-writer")).count();
        CoopBrowserStatusFile.publish("ACTIVE","HOST",2);
        long after=Thread.getAllStackTraces().keySet().stream().filter(t->t.getName().equals("coop-browser-status-writer")).count();
        assertEquals(before,after);
    }
    @Test void realAsyncWriterPublishesBoundedStableJsonAndJvmIdentity() throws Exception {
        Path base=Files.createTempDirectory("coop-status-test-");
        try {
            Path root=gameRoot(base,"game"), file=target(root);
            long captured=System.currentTimeMillis();
            try(var publisher=new CoopBrowserStatusFile.Publisher(file)) {
                publisher.offer("ACTIVE","HOST",4,captured);
                await(()->publisher.writtenAt()==captured);
                String text=Files.readString(file);
                JSONObject json=new JSONObject(text);
                assertEquals(1,json.getInt("apiVersion"));
                assertEquals(ProcessHandle.current().pid(),json.getLong("pid"));
                assertEquals(ProcessHandle.current().info().startInstant().orElseThrow().toString(),json.getString("startedAt"));
                assertEquals(captured,json.getLong("updatedAt"));
                assertEquals("ACTIVE",json.getString("connectionStatus"));
                assertEquals("HOST",json.getString("role"));
                assertEquals(4,json.getInt("players"));
                assertEquals(7,json.length());
                assertTrue(text.length()<512);
                var modified=Files.getLastModifiedTime(file);
                Thread.sleep(1150);
                assertEquals(text,Files.readString(file),"old snapshot is not re-stamped without a game callback");
                assertEquals(modified,Files.getLastModifiedTime(file),"no periodic rewriting of stale state");
                assertFalse(publisher.rejected());
            }
        } finally { remove(base); }
    }
    @Test void latestSlotCoalescesAndGuestUnknownCountRemainsNull() throws Exception {
        Path base=Files.createTempDirectory("coop-status-test-");
        try {
            Path file=target(gameRoot(base,"game"));
            long captured=System.currentTimeMillis();
            try(var publisher=new CoopBrowserStatusFile.Publisher(file)) {
                for(int i=0;i<1000;i++) {
                    publisher.offer(i==999?"ACTIVE":"HANDSHAKING","GUEST",-1,captured+i);
                    assertTrue(publisher.pendingCount()<=1,"latest slot never accumulates a queue");
                }
                await(()->publisher.writtenAt()==captured+999);
                JSONObject json=new JSONObject(Files.readString(file));
                assertEquals("ACTIVE",json.getString("connectionStatus"));
                assertTrue(json.isNull("players"),"host TCP connection does not imply two total players");
                assertEquals(captured+999,json.getLong("updatedAt"));
            }
        } finally { remove(base); }
    }
    @Test void statusScalarsCannotInjectJsonOrClaimUnsupportedCounts() throws Exception {
        assertThrows(IllegalArgumentException.class,()->new CoopBrowserStatusFile.Snapshot("ACTIVE\",\"password\":\"x","HOST",2,1));
        assertThrows(IllegalArgumentException.class,()->new CoopBrowserStatusFile.Snapshot("ACTIVE","OWNER",2,1));
        assertThrows(IllegalArgumentException.class,()->new CoopBrowserStatusFile.Snapshot("ACTIVE","HOST",0,1));
        assertThrows(IllegalArgumentException.class,()->new CoopBrowserStatusFile.Snapshot("ACTIVE","HOST",5,1));
        assertThrows(IllegalArgumentException.class,()->new CoopBrowserStatusFile.Snapshot("ACTIVE","HOST",2,0));
    }
    @Test void invalidFilenameOrNonGameRootFailsClosedWithoutCreatingFile() throws Exception {
        Path base=Files.createTempDirectory("coop-status-test-");
        try {
            Path root=gameRoot(base,"game");
            Path arbitrary=root.resolve("saves/common/other.json");
            try(var publisher=new CoopBrowserStatusFile.Publisher(arbitrary)) {
                publisher.offer("WAITING","HOST",1,System.currentTimeMillis());
                await(publisher::rejected); assertFalse(Files.exists(arbitrary));
            }
            Path fake=Files.createDirectories(base.resolve("fake/saves/common")).resolve(CoopBrowserStatusFile.FILE_NAME);
            try(var publisher=new CoopBrowserStatusFile.Publisher(fake)) {
                publisher.offer("WAITING","HOST",1,System.currentTimeMillis());
                await(publisher::rejected); assertFalse(Files.exists(fake));
            }
        } finally { remove(base); }
    }
    @Test void symlinkedFileAndDirectoryNeverWriteOutsideRoot() throws Exception {
        Path base=Files.createTempDirectory("coop-status-test-");
        try {
            Path root=gameRoot(base,"game"), file=target(root);
            Path outside=Files.writeString(base.resolve("outside.txt"),"original");
            Files.createSymbolicLink(file,outside);
            try(var publisher=new CoopBrowserStatusFile.Publisher(file)) {
                publisher.offer("ACTIVE","HOST",2,System.currentTimeMillis());
                await(publisher::rejected); assertEquals("original",Files.readString(outside));
            }
            Files.delete(file); Files.delete(root.resolve("saves/common"));
            Path external=Files.createDirectory(base.resolve("outside"));
            Files.createSymbolicLink(root.resolve("saves/common"),external);
            try(var publisher=new CoopBrowserStatusFile.Publisher(file)) {
                publisher.offer("ACTIVE","HOST",2,System.currentTimeMillis());
                await(publisher::rejected); assertFalse(Files.exists(external.resolve(CoopBrowserStatusFile.FILE_NAME)));
            }
        } finally { remove(base); }
    }
    @Test void windowsAndMacAppMarkersUseSameFixedStatusDirectory() throws Exception {
        Path base=Files.createTempDirectory("coop-status-test-");
        try {
            for(String marker:new String[]{"starsector-core/starfarer_obf.jar","Contents/Resources/Java/starfarer_obf.jar"}) {
                Path root=Files.createTempDirectory(base,"game-");
                Files.createDirectories(root.resolve("saves/common"));
                Files.createDirectories(root.resolve(marker).getParent());
                Files.write(root.resolve(marker),new byte[]{0});
                assertEquals(target(root).getParent(),CoopBrowserStatusFile.validateTarget(target(root)));
            }
        } finally { remove(base); }
    }
    @Test void targetDirectoryAndMissingCommonAreRefused() throws Exception {
        Path base=Files.createTempDirectory("coop-status-test-");
        try {
            Path root=gameRoot(base,"game"), file=target(root);
            Files.createDirectory(file);
            assertThrows(java.io.IOException.class,()->CoopBrowserStatusFile.validateTarget(file));
            Files.delete(file); Files.delete(file.getParent());
            assertThrows(java.io.IOException.class,()->CoopBrowserStatusFile.validateTarget(file));
            assertThrows(java.io.IOException.class,()->CoopBrowserStatusFile.validateTarget(Path.of("saves/common/"+CoopBrowserStatusFile.FILE_NAME)));
        } finally { remove(base); }
    }
}
