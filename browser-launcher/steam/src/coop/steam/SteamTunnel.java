package coop.steam;

import java.io.IOException;
import java.net.*;
import java.nio.*;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.util.*;

/** Optional transparent transport. All Steam calls and socket state belong to one pump thread. */
public final class SteamTunnel implements AutoCloseable {
    private static final long MAGIC=0x434f4f5053544d31L;
    private static final int HEADER=58, CHUNK=16384, QUEUE_BYTES=4*1024*1024, QUEUE_ITEMS=512;
    private static final int UDP_FRAGMENT=900, UDP_MAX=65507, UDP_ASSEMBLIES=8;
    private static final byte OPEN=1, ACK=2, DATA=3, UDP=4, FIN=5, ABORT=6, PING=7, PONG=8, FIN_ACK=9;
    private final boolean host;
    private final int gamePort;
    private final String remote;
    private final Set<String> allowed;
    private final Map<String,String> aliases=new HashMap<>();
    private final byte[] credential;
    private final SteamTransport steam;
    private final Selector selector;
    private final ServerSocketChannel listener;
    private final DatagramChannel guestUdp;
    private final Map<String,Peer> peers=new LinkedHashMap<>();
    private final Map<String,Set<UUID>> retired=new HashMap<>();
    private final ByteBuffer readBuffer=ByteBuffer.allocate(CHUNK),udpBuffer=ByteBuffer.allocate(65536);
    private SocketAddress guestUdpTarget;
    private boolean closed;
    private int datagramSequence;
    private static final class Assembly {
        final byte[][] pieces;final int total;final long at;int bytes,received;
        Assembly(int count,int total,long at){pieces=new byte[count][];this.total=total;this.at=at;}
    }
    private static final class Peer {
        final String id;final UUID epoch;final long opened;
        final ArrayDeque<byte[]> outbound=new ArrayDeque<>();
        final ArrayDeque<ByteBuffer> inbound=new ArrayDeque<>();
        final Map<Integer,Assembly> datagrams=new LinkedHashMap<>();
        SocketChannel tcp;DatagramChannel udp;SelectionKey key;
        boolean established,localFin,remoteFin,outputShutdown,localFinAck,finAckQueued;
        int outboundBytes,inboundBytes;long blockedAt,lastHeard,nextPing;
        Peer(String id,UUID epoch,long now){this.id=id;this.epoch=epoch;this.opened=now;lastHeard=now;}
    }
    public SteamTunnel(boolean host,int port,String peer,Set<String> allowed,String roomKey,SteamTransport transport) throws IOException {
        this.host=host;this.gamePort=port;this.remote=peer;this.steam=Objects.requireNonNull(transport);
        if(roomKey==null||!roomKey.matches("[A-Za-z0-9_-]{16,128}"))throw new IllegalArgumentException("room key must be 16-128 URL-safe characters");
        if(port<0||port>65535||host&&port==0)throw new IllegalArgumentException("invalid tunnel port");
        this.allowed=Set.copyOf(allowed);
        if(host&&(allowed.isEmpty()||allowed.size()>3))throw new IllegalArgumentException("host requires 1-3 allowed Steam IDs");
        if(!host&&(peer==null||!validSteamId(peer)))throw new IllegalArgumentException("guest requires host Steam ID");
        for(String id:allowed)if(!validSteamId(id)||id.equals(steam.localId()))throw new IllegalArgumentException("invalid allowed Steam ID");
        int alias=2;for(String id:new TreeSet<>(allowed))aliases.put(id,"127.0.0."+alias++);
        try{credential=MessageDigest.getInstance("SHA-256").digest(roomKey.getBytes(StandardCharsets.US_ASCII));}
        catch(NoSuchAlgorithmException ex){throw new AssertionError(ex);}
        selector=Selector.open();ServerSocketChannel server=null;DatagramChannel udp=null;
        try{
            if(host)for(String address:aliases.values()){
                // Platforms that require explicitly configured loopback aliases must fail
                // before reporting readiness. Never reconfigure the user's interfaces.
                try(var tcp=SocketChannel.open();var datagram=DatagramChannel.open()){
                    tcp.bind(new InetSocketAddress(address,0));datagram.bind(new InetSocketAddress(address,0));
                }catch(IOException ex){throw new IOException("本机不支持 Steam 桥接所需的独立回环地址："+address+"；原有直连仍可使用。",ex);}
            }
            if(!host){server=ServerSocketChannel.open();server.bind(new InetSocketAddress("127.0.0.1",port),1);server.configureBlocking(false);server.register(selector,SelectionKey.OP_ACCEPT);
                udp=DatagramChannel.open();udp.bind(new InetSocketAddress("127.0.0.1",((InetSocketAddress)server.getLocalAddress()).getPort()));udp.configureBlocking(false);udp.register(selector,SelectionKey.OP_READ);}
        }catch(IOException ex){if(server!=null)server.close();if(udp!=null)udp.close();selector.close();throw ex;}
        listener=server;guestUdp=udp;
    }
    public static boolean validSteamId(String value){
        if(value==null||!value.matches("[0-9]{1,20}"))return false;
        try{return Long.parseUnsignedLong(value)!=0;}catch(NumberFormatException ex){return false;}
    }
    public int localPort() throws IOException {return host?gamePort:((InetSocketAddress)listener.getLocalAddress()).getPort();}
    /** A bounded, nonblocking iteration. Monotonic milliseconds are supplied by the process. */
    public void step(long now) throws IOException {
        if(closed)return;
        steam.callbacks();
        for(var packet:steam.receive(256))receive(packet,now);
        selector.selectNow();
        var it=selector.selectedKeys().iterator();
        while(it.hasNext()){
            var key=it.next();it.remove();if(!key.isValid())continue;
            try{
                if(key.channel()==listener){accept(now);continue;}
                if(key.channel()==guestUdp){localUdp(null);continue;}
                var p=(Peer)key.attachment();if(peers.get(p.id)!=p)continue;
                if(key.channel()==p.udp){localUdp(p);continue;}
                if(key.isConnectable()&&p.tcp.finishConnect()){p.established=true;queue(p,ACK,new byte[0]);interest(p);}
                if(key.isValid()&&key.isReadable())read(p);
                if(key.isValid()&&key.isWritable())write(p);
            }catch(IOException|CancelledKeyException ex){var p=(Peer)key.attachment();if(p!=null)abort(p,"local socket failure");else throw ex;}
        }
        for(var p:new ArrayList<>(peers.values())){
            if(peers.get(p.id)!=p)continue;
            if(!steam.healthy(p.id)){abort(p,"Steam connection failure");continue;}
            if(!p.established&&now-p.opened>20000){abort(p,"Steam tunnel handshake timeout");continue;}
            if(p.established&&now-p.lastHeard>15000){abort(p,"Steam tunnel heartbeat timeout");continue;}
            if(p.established&&now>=p.nextPing){p.nextPing=now+1000;steam.send(p.id,1,frame(p,PING,new byte[0]),false);}
            p.datagrams.entrySet().removeIf(e->now-e.getValue().at>1000);
            flush(p,now);if(peers.get(p.id)==p){finish(p);interest(p);}
        }
    }
    private void accept(long now) throws IOException {
        for(int i=0;i<4;i++){
            SocketChannel tcp=listener.accept();if(tcp==null)return;
            if(!peers.isEmpty()||retired.getOrDefault(remote,Set.of()).size()>=256){tcp.close();continue;}
            var p=new Peer(remote,UUID.randomUUID(),now);p.tcp=tcp;tcp.configureBlocking(false);tcp.setOption(StandardSocketOptions.TCP_NODELAY,true);
            p.key=tcp.register(selector,0,p);peers.put(remote,p);guestUdpTarget=null;queue(p,OPEN,new byte[0]);
        }
    }
    private byte[] frame(Peer p,byte type,byte[] payload){
        var b=ByteBuffer.allocate(HEADER+payload.length);b.putLong(MAGIC).put((byte)1).put(type).put(credential).putLong(p.epoch.getMostSignificantBits()).putLong(p.epoch.getLeastSignificantBits()).put(payload);return b.array();
    }
    private void queue(Peer p,byte type,byte[] payload){
        byte[] data=frame(p,type,payload);
        if(p.outbound.size()>=QUEUE_ITEMS||p.outboundBytes+data.length>QUEUE_BYTES){abort(p,"reliable send queue exceeded");return;}
        p.outbound.add(data);p.outboundBytes+=data.length;
    }
    private void flush(Peer p,long now) throws IOException {
        for(int i=0;i<64&&!p.outbound.isEmpty();i++){
            byte[] data=p.outbound.peek();
            if(!steam.send(p.id,0,data,true)){
                if(p.blockedAt==0)p.blockedAt=now;
                if(now-p.blockedAt>10000)abort(p,"Steam send queue stalled");return;
            }
            p.blockedAt=0;p.outbound.remove();p.outboundBytes-=data.length;
        }
    }
    private void receive(SteamTransport.Packet packet,long now) throws IOException {
        if(packet.channel()!=0&&packet.channel()!=1)return;
        if(host?!allowed.contains(packet.peer()):!remote.equals(packet.peer()))return;
        byte[] data=packet.data();if(data.length<HEADER||data.length>HEADER+65536)return;
        var b=ByteBuffer.wrap(data);if(b.getLong()!=MAGIC||b.get()!=1)return;byte type=b.get();byte[] key=new byte[32];b.get(key);
        if(!MessageDigest.isEqual(key,credential))return;
        UUID epoch=new UUID(b.getLong(),b.getLong());
        if(type==UDP||type==PING||type==PONG?packet.channel()!=1:packet.channel()!=0)return;
        var p=peers.get(packet.peer());
        if(host&&type==OPEN){
            if(b.hasRemaining()||retired.getOrDefault(packet.peer(),Set.of()).contains(epoch))return;
            if(p!=null&&p.epoch.equals(epoch)){if(p.established)queue(p,ACK,new byte[0]);return;}
            if(retired.getOrDefault(packet.peer(),Set.of()).size()>=256)return;
            if(p!=null)remove(p,false);
            p=new Peer(packet.peer(),epoch,now);peers.put(p.id,p);
            try{
                p.tcp=SocketChannel.open();p.tcp.setOption(StandardSocketOptions.TCP_NODELAY,true);p.tcp.bind(new InetSocketAddress(aliases.get(p.id),0));p.tcp.configureBlocking(false);
                p.udp=DatagramChannel.open();p.udp.bind(new InetSocketAddress(aliases.get(p.id),0));p.udp.configureBlocking(false);p.udp.register(selector,SelectionKey.OP_READ,p);
                boolean connected=p.tcp.connect(new InetSocketAddress("127.0.0.1",gamePort));p.established=connected;
                p.key=p.tcp.register(selector,connected?SelectionKey.OP_READ:SelectionKey.OP_CONNECT,p);if(connected)queue(p,ACK,new byte[0]);
            }catch(IOException ex){abort(p,"game listener unavailable");}
            return;
        }
        if(p==null||!p.epoch.equals(epoch))return;
        p.lastHeard=now;
        if(type==ACK&&!host){if(b.hasRemaining())return;p.established=true;interest(p);}
        else if(type==DATA&&p.established&&!p.remoteFin){
            int size=b.remaining();if(size==0||size>CHUNK)return;
            if(p.inbound.size()>=QUEUE_ITEMS||p.inboundBytes+size>QUEUE_BYTES){abort(p,"reliable receive queue exceeded");return;}
            byte[] chunk=new byte[size];b.get(chunk);p.inbound.add(ByteBuffer.wrap(chunk));p.inboundBytes+=size;interest(p);
        }else if(type==UDP&&p.established)datagram(p,b,now);
        else if(type==FIN&&!b.hasRemaining()){p.remoteFin=true;finish(p);}
        else if(type==FIN_ACK&&!b.hasRemaining()){p.localFinAck=true;finish(p);}
        else if(type==ABORT&&!b.hasRemaining())remove(p,true);
        else if(type==PING&&!b.hasRemaining())steam.send(p.id,1,frame(p,PONG,new byte[0]),false);
    }
    private void read(Peer p) throws IOException {
        if(!p.established||p.localFin)return;
        for(int i=0;i<8&&p.outboundBytes<QUEUE_BYTES/2;i++){
            readBuffer.clear();int n=p.tcp.read(readBuffer);if(n==0)break;
            if(n<0){p.localFin=true;queue(p,FIN,new byte[0]);break;}
            byte[] data=new byte[n];readBuffer.flip();readBuffer.get(data);queue(p,DATA,data);if(peers.get(p.id)!=p)return;
        }
        interest(p);
    }
    private void write(Peer p) throws IOException {
        for(int i=0;i<32&&!p.inbound.isEmpty();i++){
            var b=p.inbound.peek();int n=p.tcp.write(b);p.inboundBytes-=n;if(b.hasRemaining())break;p.inbound.remove();
        }
        finish(p);interest(p);
    }
    private void finish(Peer p) throws IOException {
        if(p.remoteFin&&p.inbound.isEmpty()&&p.established&&!p.outputShutdown){p.tcp.shutdownOutput();p.outputShutdown=true;}
        if(p.remoteFin&&p.outputShutdown&&!p.finAckQueued){p.finAckQueued=true;queue(p,FIN_ACK,new byte[0]);}
        // A successful native send only enqueues bytes. Wait for the remote tunnel
        // to consume FIN before closing the local generation, and preserve the
        // native session so its last acknowledgement cannot be discarded in flight.
        if(p.localFin&&p.remoteFin&&p.localFinAck&&p.inbound.isEmpty()&&p.outbound.isEmpty())remove(p,false);
    }
    private void interest(Peer p){
        if(p.key==null||!p.key.isValid())return;
        int ops=!p.established&&host?SelectionKey.OP_CONNECT:0;
        if(p.established&&!p.localFin&&p.outboundBytes<QUEUE_BYTES/2)ops|=SelectionKey.OP_READ;
        if(p.established&&!p.inbound.isEmpty())ops|=SelectionKey.OP_WRITE;
        p.key.interestOps(ops);
    }
    private void localUdp(Peer hostPeer) throws IOException {
        DatagramChannel channel=host?hostPeer.udp:guestUdp;
        for(int i=0;i<64;i++){
            udpBuffer.clear();SocketAddress from=channel.receive(udpBuffer);if(from==null)return;
            Peer p=host?hostPeer:peers.get(remote);if(p==null||!p.established)continue;
            if(!(from instanceof InetSocketAddress address)||!address.getAddress().isLoopbackAddress())continue;
            if(host&&(!address.getAddress().getHostAddress().equals("127.0.0.1")||address.getPort()!=gamePort))continue;
            if(!host){if(guestUdpTarget==null)guestUdpTarget=from;if(!guestUdpTarget.equals(from))continue;}
            udpBuffer.flip();int total=udpBuffer.remaining();if(total>UDP_MAX)continue;
            int count=Math.max(1,(total+UDP_FRAGMENT-1)/UDP_FRAGMENT),id=++datagramSequence;
            for(int j=0;j<count;j++){
                int n=Math.min(UDP_FRAGMENT,udpBuffer.remaining());var body=ByteBuffer.allocate(12+n).putInt(id).putShort((short)j).putShort((short)count).putInt(total);
                byte[] chunk=new byte[n];udpBuffer.get(chunk);body.put(chunk);
                steam.send(p.id,1,frame(p,UDP,body.array()),false);
            }
        }
    }
    private void datagram(Peer p,ByteBuffer b,long now) throws IOException {
        if(b.remaining()<12)return;int id=b.getInt(),index=Short.toUnsignedInt(b.getShort()),count=Short.toUnsignedInt(b.getShort()),total=b.getInt();
        if(total<0||total>UDP_MAX||count!=Math.max(1,(total+UDP_FRAGMENT-1)/UDP_FRAGMENT)||index>=count)return;
        int expected=index==count-1?total-index*UDP_FRAGMENT:UDP_FRAGMENT;if(b.remaining()!=expected)return;
        var a=p.datagrams.get(id);
        if(a==null){if(p.datagrams.size()>=UDP_ASSEMBLIES)return;a=new Assembly(count,total,now);p.datagrams.put(id,a);}
        if(a.total!=total||a.pieces.length!=count)return;
        if(a.pieces[index]!=null)return;byte[] piece=new byte[b.remaining()];b.get(piece);a.pieces[index]=piece;a.received++;a.bytes+=piece.length;
        if(a.received!=count)return;p.datagrams.remove(id);if(a.bytes!=total)return;
        var data=ByteBuffer.allocate(total);for(byte[] row:a.pieces)data.put(row);data.flip();
        if(host)p.udp.send(data,new InetSocketAddress("127.0.0.1",gamePort));else if(guestUdpTarget!=null)guestUdp.send(data,guestUdpTarget);
    }
    private void abort(Peer p,String reason){
        if(peers.get(p.id)!=p)return;
        System.err.println("Steam tunnel peer closed: "+reason);
        try{steam.send(p.id,0,frame(p,ABORT,new byte[0]),true);}catch(IOException ignored){}
        remove(p,true);
    }
    private void remove(Peer p,boolean closeSteam){
        if(peers.get(p.id)!=p)return;peers.remove(p.id);retired.computeIfAbsent(p.id,k->new HashSet<>()).add(p.epoch);
        try{if(p.tcp!=null)p.tcp.close();}catch(IOException ignored){}
        try{if(p.udp!=null)p.udp.close();}catch(IOException ignored){}
        p.outbound.clear();p.inbound.clear();p.datagrams.clear();p.outboundBytes=p.inboundBytes=0;
        if(!host)guestUdpTarget=null;if(closeSteam)steam.closePeer(p.id);
    }
    @Override public void close(){
        if(closed)return;closed=true;for(var p:new ArrayList<>(peers.values()))abort(p,"sidecar stopped");
        try{if(listener!=null)listener.close();}catch(IOException ignored){}
        try{if(guestUdp!=null)guestUdp.close();}catch(IOException ignored){}
        try{selector.close();}catch(IOException ignored){}steam.close();
    }
}
