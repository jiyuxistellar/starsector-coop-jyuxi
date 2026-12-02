package coop.combat;

import coop.net.CoopMessages;
import coop.net.CoopNetService;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class CoopCombatAuthorityFrameTransferTest {
    @Test
    void compressesFragmentsBelowDatagramCapAndReassemblesOutOfOrder() {
        CoopCombatAuthorityFrame original = largeFrame();
        List<String> packets = CoopCombatAuthorityFrameTransfer.encodeDatagrams(
                original, CoopMessages.wireToken("session-1"), CoopMessages.wireToken("host-player"), 1000);
        assertTrue(packets.size() > 1, "large frame should exercise fragmentation");
        assertTrue(packets.size() <= CoopMessages.MAX_DATAGRAM_CHUNKS);
        for (String packet : packets) {
            assertTrue(CoopMessages.utf8Length(packet) <= CoopNetService.MAX_DATAGRAM_BYTES);
            CoopMessages.Datagram datagram = CoopMessages.parseDatagram(packet);
            assertEquals(CoopMessages.Type.COMBAT_AUTHORITY_FRAME, datagram.type());
            assertEquals(1, datagram.sections().size());
        }

        CoopCombatAuthorityFrameAssembler assembler = new CoopCombatAuthorityFrameAssembler(
                "session-1", "battle-one", "host-player");
        List<String> reversed = new ArrayList<>(packets);
        Collections.reverse(reversed);
        Optional<CoopCombatAuthorityFrame> recovered = Optional.empty();
        for (String packet : reversed) {
            CoopMessages.Datagram datagram = CoopMessages.parseDatagram(packet);
            CoopMessages.DatagramSection section = datagram.sections().get(0);
            recovered = assembler.accept("host-player", section.body(), section.chunk(), 1010);
        }
        assertTrue(recovered.isPresent());
        assertEquals(original, recovered.orElseThrow());
        assertEquals(1, assembler.completedFrameCount());
    }

    @Test
    void rejectsWrongSenderBattleChunkIndexAndMixedChecksum() {
        CoopCombatAuthorityFrame frame = largeFrame();
        List<String> packets = CoopCombatAuthorityFrameTransfer.encodeDatagrams(
                frame, CoopMessages.wireToken("session-1"), CoopMessages.wireToken("host-player"), 1000);
        CoopMessages.Datagram first = CoopMessages.parseDatagram(packets.get(0));
        CoopMessages.DatagramSection section = first.sections().get(0);

        CoopCombatAuthorityFrameAssembler wrongSender = new CoopCombatAuthorityFrameAssembler(
                "session-1", "battle-one", "host-player");
        assertTrue(wrongSender.accept("intruder", section.body(), section.chunk(), 1001).isEmpty());

        CoopCombatAuthorityFrameAssembler wrongEpoch = new CoopCombatAuthorityFrameAssembler(
                "session-1", "battle-one", "host-player");
        assertTrue(wrongEpoch.accept("host-player", section.body(), section.chunk(),
                section.epoch() + 100, 1001).isEmpty());
        assertTrue(wrongEpoch.rejectedChunkCount() > 0);

        CoopCombatAuthorityFrameAssembler wrongBattle = new CoopCombatAuthorityFrameAssembler(
                "session-1", "battle-two", "host-player");
        assertTrue(wrongBattle.accept("host-player", section.body(), section.chunk(), 1001).isEmpty());

        assertThrows(IllegalArgumentException.class,
                () -> CoopCombatAuthorityFrameTransfer.decodeChunk(section.body(), section.chunk() + 1));

        CoopCombatAuthorityFrameAssembler mixed = new CoopCombatAuthorityFrameAssembler(
                "session-1", "battle-one", "host-player");
        boolean finalFrameProduced = false;
        for (int i = 0; i < packets.size(); i++) {
            CoopMessages.Datagram partDatagram = CoopMessages.parseDatagram(packets.get(i));
            CoopMessages.DatagramSection part = partDatagram.sections().get(0);
            String chunkBody = part.body();
            if (i == 1) {
                String[] fields = chunkBody.split("\\|", 7);
                String base64 = fields[6];
                fields[6] = (base64.startsWith("A") ? "B" : "A") + base64.substring(1);
                chunkBody = String.join("|", fields);
            }
            finalFrameProduced |= mixed.accept("host-player", chunkBody, part.chunk(), 1001 + i).isPresent();
        }
        assertFalse(finalFrameProduced, "a checksum mismatch must never produce a frame");
        assertTrue(mixed.rejectedChunkCount() > 0);
    }

    @Test
    void boundsPartialFrameRetentionAndExpiresOldAssemblies() {
        CoopCombatAuthorityFrame frame = largeFrame();
        List<String> packets = CoopCombatAuthorityFrameTransfer.encodeDatagrams(
                frame, CoopMessages.wireToken("session-1"), CoopMessages.wireToken("host-player"), 1000);
        CoopCombatAuthorityFrameAssembler assembler = new CoopCombatAuthorityFrameAssembler(
                "session-1", "battle-one", "host-player");
        CoopMessages.Datagram first = CoopMessages.parseDatagram(packets.get(0));
        CoopMessages.DatagramSection section = first.sections().get(0);
        assertTrue(assembler.accept("host-player", section.body(), section.chunk(), 1000).isEmpty());
        assertEquals(1, assembler.pendingFrameCount());
        // Trigger expiration with a new packet from a new tick (the old assembly is incomplete).
        String body = section.body().replace("|1|0|", "|2|0|");
        assembler.accept("host-player", body, section.chunk(), 1000 + CoopCombatAuthorityFrameAssembler.MAX_ASSEMBLY_AGE_MILLIS + 1);
        assertTrue(assembler.pendingFrameCount() <= 1);
    }

    private static CoopCombatAuthorityFrame largeFrame() {
        List<CoopCombatAuthorityFrame.EntityState> entities = new ArrayList<>();
        List<CoopCombatAuthorityFrame.WeaponState> weapons = new ArrayList<>();
        for (int i = 0; i < 190; i++) {
            String id = "ce1.aG9zdA." + java.util.Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(("member-" + i).getBytes(StandardCharsets.UTF_8));
            entities.add(new CoopCombatAuthorityFrame.EntityState(id, "host-player",
                    CoopSharedCombatFrame.EntityKind.SHIP, i % 3 == 0
                    ? CoopSharedCombatFrame.Side.FRIENDLY : CoopSharedCombatFrame.Side.HOSTILE,
                    "hull-" + (i % 19), "Test ship " + i, i * 57.25f, i * -11.75f,
                    i * .75f, -i * .25f, i * 13.1f, i * .12f, .95f - (i % 30) * .01f,
                    (i % 13) * .07f, (i % 2 == 0) ? 1f : 0f, i % 7 != 0));
        }
        for (int i = 0; i < 420; i++) {
            CoopCombatAuthorityFrame.EntityState ship = entities.get(i % entities.size());
            weapons.add(new CoopCombatAuthorityFrame.WeaponState(ship.entityId(), "WS" + (i % 8),
                    "weapon-" + (i % 53), i % 800, (i % 5 == 0) ? -1 : i % 90,
                    i % 3 == 0, i % 11 == 0));
        }
        // Weapon slot names repeat per ship in the real API, so build a second unique-slot variant if necessary.
        return new CoopCombatAuthorityFrame("session-1", "battle-one", "host-player", 25, 2500,
                entities, weapons, List.of());
    }
}
