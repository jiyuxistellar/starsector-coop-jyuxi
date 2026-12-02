package coop.net;

import java.nio.ByteBuffer;
import java.nio.channels.SocketChannel;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.LongSupplier;

/** Bounded first-frame classifier owned and polled under the transport lifecycle lock.
 * Preparation sockets never occupy a game peer or alter its connection/proof generation.
 * Ordinary traffic transfers its complete consumed prefix to the existing transport exactly once.
 * This class performs no blocking I/O and reads no engine/global state. */
final class CoopWorldSetupSockets implements AutoCloseable {
    static final int MAX_PENDING = 8;
    static final int MAX_FIRST_FRAME_BYTES = 8192;
    static final int MAX_RESPONSE_BYTES = 65536;
    static final long TIMEOUT_MILLIS = 3000L;
    private static final int READ_BYTES_PER_POLL = 8192;

    private static final class Pending {
        final SocketChannel channel;
        final long acceptedAt;
        final ByteBuffer first = ByteBuffer.allocate(MAX_FIRST_FRAME_BYTES+READ_BYTES_PER_POLL);
        ByteBuffer response;
        Pending(SocketChannel channel,long acceptedAt) {
            this.channel=channel;this.acceptedAt=acceptedAt;
        }
    }
    private final List<Pending> pending = new ArrayList<>();
    private final Function<String,String> responder;
    private final BiConsumer<SocketChannel,byte[]> ordinary;
    private final LongSupplier clockMillis;
    private final ByteBuffer read = ByteBuffer.allocate(READ_BYTES_PER_POLL);
    private boolean closed;

    CoopWorldSetupSockets(Function<String,String> responder,
            BiConsumer<SocketChannel,byte[]> ordinary,LongSupplier clockMillis) {
        this.responder=Objects.requireNonNull(responder,"responder");
        this.ordinary=Objects.requireNonNull(ordinary,"ordinary");
        this.clockMillis=Objects.requireNonNull(clockMillis,"clockMillis");
    }

    /** Takes ownership, including refusal paths. Call only for newly accepted channels. */
    boolean accept(SocketChannel channel) {
        Objects.requireNonNull(channel,"channel");
        if(closed||pending.size()>=MAX_PENDING) {closeChannel(channel);return false;}
        for(var existing:pending)if(existing.channel==channel)return true;
        try {
            channel.configureBlocking(false);
            pending.add(new Pending(channel,clockMillis.getAsLong()));
            return true;
        }catch(Exception failed){closeChannel(channel);return false;}
    }

    /** At most one <=8KiB read and one <=64KiB nonblocking write per pending channel per poll. */
    void poll() {
        if(closed)return;
        long now=clockMillis.getAsLong();
        // Handoff callbacks may close/reconfigure the owner. Never iterate a mutable collection
        // across that boundary, and never resurrect a channel after close().
        for(var item:List.copyOf(pending)) {
            if(closed)return;
            if(!pending.contains(item))continue;
            if(now-item.acceptedAt>=TIMEOUT_MILLIS) {discard(item);continue;}
            try {
                if(item.response==null)readFirstFrame(item);
                if(!pending.contains(item))continue;
                if(item.response!=null) {
                    item.channel.write(item.response);
                    if(!item.response.hasRemaining())discard(item);
                }
            }catch(Exception failed) {discard(item);}
        }
    }

    private void readFirstFrame(Pending item) throws Exception {
        read.clear();int count=item.channel.read(read);
        if(count<0) {discard(item);return;}
        if(count==0)return;
        byte[] chunk=read.array();int newline=-1;
        for(int i=0;i<count;i++)if(chunk[i]=='\n'){newline=i;break;}
        if(newline<0) {
            if(item.first.position()+count>MAX_FIRST_FRAME_BYTES) {discard(item);return;}
            item.first.put(chunk,0,count);return;
        }
        if(item.first.position()+newline>MAX_FIRST_FRAME_BYTES) {discard(item);return;}
        item.first.put(chunk,0,newline);
        byte[] frame=Arrays.copyOf(item.first.array(),item.first.position());
        String candidate=new String(frame,StandardCharsets.UTF_8);
        if(candidate.contains("\"coopWorldSetup\"")) {
            // Malformed UTF-8 cannot become a different authenticated JSON request after replacement.
            candidate=StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(frame)).toString();
            String answer=responder.apply(candidate);
            if(closed||!pending.contains(item))return;
            if(answer==null||answer.isBlank()||answer.indexOf('\n')>=0||answer.indexOf('\r')>=0) {
                discard(item);return;
            }
            byte[] encoded=(answer+"\n").getBytes(StandardCharsets.UTF_8);
            if(encoded.length>MAX_RESPONSE_BYTES) {discard(item);return;}
            item.response=ByteBuffer.wrap(encoded);
            return;
        }
        // Preserve the complete first frame, its exact delimiter, and every already-read byte
        // after it. Those bytes must be framed once by the ordinary transport, never re-encoded.
        item.first.put(chunk,newline,count-newline);
        byte[] consumed=Arrays.copyOf(item.first.array(),item.first.position());
        pending.remove(item); // Ownership changes BEFORE callback; close() cannot reclaim this socket.
        try {ordinary.accept(item.channel,consumed);}
        catch(RuntimeException failed) {closeChannel(item.channel);throw failed;}
    }

    int pendingCount() {return pending.size();}

    private void discard(Pending item) {pending.remove(item);closeChannel(item.channel);}
    private static void closeChannel(SocketChannel channel) {
        try {channel.close();}catch(Exception ignored){ }
    }
    @Override public void close() {
        if(closed)return;
        closed=true;
        for(var item:List.copyOf(pending))closeChannel(item.channel);
        pending.clear();
    }
}
