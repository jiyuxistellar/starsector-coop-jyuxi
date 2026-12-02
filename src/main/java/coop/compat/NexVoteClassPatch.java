package coop.compat;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;

/** Adds two narrow callbacks to the reviewed 0.12.2d alliance voter before its first definition. */
final class NexVoteClassPatch {
    private static final String SUPPORTED = "1497574bf8d954b7d14b11c3f48936c62070277eb10de66a76b50ec36154993d";
    private static final String VOTER = "exerelin/campaign/alliances/AllianceVoter";
    private static final String HOOK = "coop/compat/CoopNativeAllianceVoteHook";
    private static final String MOTION = "(Ljava/lang/String;Ljava/lang/String;Z)V";
    private static final String BALLOT = "(ZLexerelin/campaign/alliances/Alliance;Ljava/lang/String;"
            + "Ljava/lang/String;Ljava/lang/String;Ljava/util/Set;F)L" + VOTER + "$Vote;";

    static byte[] patch(byte[] original) throws IOException, NoSuchAlgorithmException {
        String digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(original));
        if (!SUPPORTED.equals(digest)) throw new IOException("Unsupported Nex alliance voter digest " + digest);
        original = original.clone();
        ByteBuffer source = ByteBuffer.wrap(original);
        source.position(8);
        int poolCount = u2(source);
        String[] text = new String[poolCount];
        for (int i = 1; i < poolCount; i++) {
            int tag = Byte.toUnsignedInt(source.get());
            switch (tag) {
                case 1 -> {
                    byte[] value = new byte[u2(source)];
                    source.get(value);
                    text[i] = new String(value, StandardCharsets.UTF_8);
                }
                case 3, 4, 9, 10, 11, 12, 17, 18 -> source.position(source.position() + 4);
                case 5, 6 -> {
                    source.position(source.position() + 8);
                    i++;
                }
                case 7, 8, 16, 19, 20 -> source.position(source.position() + 2);
                case 15 -> source.position(source.position() + 3);
                default -> throw new IOException("Unsupported Nex constant pool tag " + tag);
            }
        }
        int poolEnd = source.position();
        var add = new Constants(poolCount);
        int dispatch = add.method(HOOK, "dispatch", MOTION);
        int selected = add.method(HOOK, "ballot",
                "(Ljava/lang/String;Ljava/lang/String;Ljava/lang/String;Z)Ljava/lang/Object;");
        int originalName = add.text("coopStockFactionVote");
        int originalVote = add.method(VOTER, "coopStockFactionVote", BALLOT);
        int voteClass = add.type(VOTER + "$Vote");
        int codeName = add.text("Code");
        int framesName = add.text("StackMapTable");

        source.position(poolEnd + 6);
        int interfaces = u2(source);
        source.position(source.position() + interfaces * 2);
        int fields = u2(source);
        for (int i = 0; i < fields; i++) {
            source.position(source.position() + 6);
            skipAttributes(source);
        }
        int methodCountAt = source.position();
        int methods = u2(source);
        int ballotName = 0;
        int ballotDescriptor = 0;
        boolean patchedDispatch = false;
        for (int i = 0; i < methods; i++) {
            int methodStart = source.position();
            u2(source);
            int name = u2(source);
            int descriptor = u2(source);
            if ("allianceVote".equals(text[name]) && MOTION.equals(text[descriptor])) {
                int attributes = u2(source);
                for (int j = 0; j < attributes; j++) {
                    int attr = u2(source);
                    int length = source.getInt();
                    int body = source.position();
                    if ("Code".equals(text[attr])) {
                        int tail = body + 8 + 171;
                        if (source.getInt(body + 4) != 177 || source.get(tail) != 1 || source.get(tail + 1) != 1
                                || Byte.toUnsignedInt(source.get(tail + 2)) != 184 || source.getShort(tail + 3) != 86) {
                            throw new IOException("Wrong native automatic vote dispatch instruction");
                        }
                        source.put(tail, (byte) 184);
                        source.putShort(tail + 1, (short) dispatch);
                        source.put(tail + 3, (byte) 0);
                        source.put(tail + 4, (byte) 0);
                        patchedDispatch = true;
                    }
                    source.position(body + length);
                }
            } else {
                if ("factionVote".equals(text[name]) && BALLOT.equals(text[descriptor])) {
                    ballotName = name;
                    ballotDescriptor = descriptor;
                    source.putShort(methodStart, (short) 0x000a); // private static native implementation
                    source.putShort(methodStart + 2, (short) originalName);
                }
                skipAttributes(source);
            }
        }
        if (!patchedDispatch || ballotName == 0) throw new IOException("Missing reviewed native vote methods");
        int methodsEnd = source.position();
        // Native arguments: isWar, alliance, faction, friend, rival, opposite members, strength ratio.
        // If the callback has an exact accepted vote, return it. Otherwise the original method runs.
        byte[] selector = instructions(44, 45, 25, 4, 26, 184, selected >> 8, selected,
                192, voteClass >> 8, voteClass, 89, 198, 0, 4, 176, 87,
                26, 43, 44, 45, 25, 4, 25, 5, 23, 6, 184, originalVote >> 8, originalVote, 176);

        int constantBytes = add.bytes.position();
        var out = ByteBuffer.allocate(original.length + constantBytes + selector.length + 64);
        out.put(original, 0, 8);
        u2(out, add.count);
        out.put(original, 10, poolEnd - 10);
        out.put(add.bytes.flip());
        out.put(original, poolEnd, methodCountAt - poolEnd);
        u2(out, methods + 1);
        out.put(original, methodCountAt + 2, methodsEnd - methodCountAt - 2);
        u2(out, 0x000c); // protected static original entry point
        u2(out, ballotName);
        u2(out, ballotDescriptor);
        u2(out, 1);
        u2(out, codeName);
        out.putInt(12 + selector.length + 12);
        u2(out, 7);
        u2(out, 7);
        out.putInt(selector.length);
        out.put(selector);
        u2(out, 0);
        u2(out, 1);
        u2(out, framesName);
        out.putInt(6);
        u2(out, 1);
        out.put((byte) (64 + 16)); // single Vote reference remains on the branch stack
        out.put((byte) 7);
        u2(out, voteClass);
        out.put(original, methodsEnd, original.length - methodsEnd);
        return Arrays.copyOf(out.array(), out.position());
    }

    private static int u2(ByteBuffer input) { return Short.toUnsignedInt(input.getShort()); }

    private static void u2(ByteBuffer output, int value) { output.putShort((short) value); }

    private static void skipAttributes(ByteBuffer input) {
        int count = u2(input);
        for (int i = 0; i < count; i++) {
            input.getShort();
            int size = input.getInt();
            input.position(input.position() + size);
        }
    }

    private static byte[] instructions(int... octets) {
        byte[] code = new byte[octets.length];
        for (int i = 0; i < octets.length; i++) code[i] = (byte) octets[i];
        return code;
    }

    private static final class Constants {
        final ByteBuffer bytes = ByteBuffer.allocate(1024);
        int count;

        Constants(int count) { this.count = count; }

        int text(String value) {
            byte[] text = value.getBytes(StandardCharsets.UTF_8);
            bytes.put((byte) 1);
            u2(bytes, text.length);
            bytes.put(text);
            return count++;
        }

        int type(String name) {
            int nameIndex = text(name);
            bytes.put((byte) 7);
            u2(bytes, nameIndex);
            return count++;
        }

        int method(String type, String name, String signature) {
            int owner = type(type);
            int methodName = text(name);
            int descriptor = text(signature);
            bytes.put((byte) 12);
            u2(bytes, methodName);
            u2(bytes, descriptor);
            int pair = count++;
            bytes.put((byte) 10);
            u2(bytes, owner);
            u2(bytes, pair);
            return count++;
        }
    }
}
