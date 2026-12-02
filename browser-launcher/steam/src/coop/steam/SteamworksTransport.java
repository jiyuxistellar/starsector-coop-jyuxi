package coop.steam;

import com.codedisaster.steamworks.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;

/** Steamworks stays outside the game JVM. This adapter owns every native object and callback. */
public final class SteamworksTransport implements SteamTransport {
    private final SteamNetworking network;
    private final SteamUser user;
    private final SteamUtils utils;
    private final Set<String> allowed;
    private final Set<String> failures=new HashSet<>();
    private final Map<String,SteamID> ids=new HashMap<>();
    private final ByteBuffer read=ByteBuffer.allocateDirect(1024*1024),write=ByteBuffer.allocateDirect(65594);
    private final int[] available=new int[1];
    private final String local;
    private boolean closed;
    public SteamworksTransport(Path nativeParent,Set<String> allowed,int expectedAppId) throws IOException {
        this.allowed=Set.copyOf(allowed);
        try{
            loadNative(nativeParent);
            var result=SteamAPI.initEx();
            if(result!=SteamAPI.InitResult.OK)throw new IOException("Steam 初始化失败："+result+"；请先启动并登录 Steam，再重试连接。");
            SteamUser nextUser=null;SteamUtils nextUtils=null;SteamNetworking nextNetwork=null;
            try{
                nextUser=new SteamUser(new SteamUserCallback(){});
                nextUtils=new SteamUtils(new SteamUtilsCallback(){});
                if(nextUtils.getAppID()!=expectedAppId)throw new IOException("Steam 应用身份不匹配，无法启动联机桥接。");
                local=Long.toUnsignedString(SteamNativeHandle.getNativeHandle(nextUser.getSteamID()));
                if(!SteamTunnel.validSteamId(local))throw new IOException("Steam 尚未返回有效账号身份。");
                nextNetwork=new SteamNetworking(new SteamNetworkingCallback(){
                    @Override public void onP2PSessionRequest(SteamID remote){
                        String id=decimal(remote);
                        if(SteamworksTransport.this.allowed.contains(id))network.acceptP2PSessionWithUser(remote);
                    }
                    @Override public void onP2PSessionConnectFail(SteamID remote,SteamNetworking.P2PSessionError error){
                        failures.add(decimal(remote));System.err.println("Steam P2P connection failure: "+error.name());
                    }
                });
                nextNetwork.allowP2PPacketRelay(true);
            }catch(IOException|RuntimeException|LinkageError ex){
                if(nextNetwork!=null)nextNetwork.dispose();if(nextUser!=null)nextUser.dispose();if(nextUtils!=null)nextUtils.dispose();SteamAPI.shutdown();throw ex;
            }
            user=nextUser;utils=nextUtils;network=nextNetwork;
        }catch(SteamException|RuntimeException|LinkageError ex){throw new IOException("Steam 运行库加载失败："+ex.getClass().getSimpleName()+"。请确认系统和游戏 Java 的架构匹配。",ex);}
    }
    private static String decimal(SteamID id){return Long.toUnsignedString(SteamNativeHandle.getNativeHandle(id));}
    private SteamID id(String value){return ids.computeIfAbsent(value,k->SteamID.createFromNativeHandle(Long.parseUnsignedLong(k)));}
    @Override public String localId(){return local;}
    @Override public boolean send(String peer,int channel,byte[] data,boolean reliable) throws IOException {
        if(closed||!allowed.contains(peer)||data.length>write.capacity())return false;
        var state=new SteamNetworking.P2PSessionState();
        if(network.getP2PSessionState(id(peer),state)&&state.getBytesQueuedForSend()>4*1024*1024)return false;
        write.clear();write.put(data).flip();
        try{return network.sendP2PPacket(id(peer),write,reliable?SteamNetworking.P2PSend.Reliable:SteamNetworking.P2PSend.UnreliableNoDelay,channel);}
        catch(SteamException ex){throw new IOException("Steam P2P send failed",ex);}
    }
    @Override public List<Packet> receive(int max) throws IOException {
        var result=new ArrayList<Packet>();int bytes=0;
        for(int channel=0;channel<2;channel++){
            while(result.size()<max&&bytes<1024*1024&&network.isP2PPacketAvailable(channel,available)){
                if(available[0]<0||available[0]>read.capacity())throw new IOException("Steam packet exceeded receive bound");
                read.clear();var from=new SteamID();int count;
                try{count=network.readP2PPacket(from,read,channel);}catch(SteamException ex){throw new IOException("Steam P2P receive failed",ex);}
                if(count<=0)break;bytes+=count;String peer=decimal(from);
                if(!allowed.contains(peer)){network.closeP2PSessionWithUser(from);continue;}
                if(count>65594)continue;byte[] packet=new byte[count];read.position(0).limit(count);read.get(packet);result.add(new Packet(peer,channel,packet));
            }
        }
        return result;
    }
    @Override public void callbacks(){if(!closed)SteamAPI.runCallbacks();}
    @Override public void closePeer(String peer){if(closed)return;failures.remove(peer);network.closeP2PSessionWithUser(id(peer));}
    @Override public boolean healthy(String peer){return !closed&&!failures.contains(peer);}
    @Override public void close(){
        if(closed)return;for(String peer:allowed)network.closeP2PSessionWithUser(id(peer));closed=true;
        network.dispose();user.dispose();utils.dispose();SteamAPI.shutdown();
    }
    private static void loadNative(Path parent) throws IOException {
        String os=System.getProperty("os.name","").toLowerCase(Locale.ROOT),arch=System.getProperty("os.arch","").toLowerCase(Locale.ROOT);
        boolean mac=os.contains("mac") || os.contains("darwin");
        boolean win=os.startsWith("windows"),linux=os.contains("linux");
        boolean x64=arch.equals("amd64")||arch.equals("x86_64"),arm64=arch.equals("aarch64")||arch.equals("arm64");
        if(!(x64&&(win||linux||mac)||arm64&&mac))throw new IOException("Steam 桥接运行库暂不支持本机系统架构："+os+" / "+arch);
        Files.createDirectories(parent);Path dir=Files.createTempDirectory(parent,"native-");
        try{Files.setPosixFilePermissions(dir,PosixFilePermissions.fromString("rwx------"));}catch(UnsupportedOperationException ignored){}
        dir.toFile().deleteOnExit();
        final String api=win?"steam_api64.dll":mac?"libsteam_api.dylib":"libsteam_api.so";
        final String wrapper=win?"steamworks4j64.dll":mac?"libsteamworks4j.dylib":"libsteamworks4j.so";
        for(String name:List.of(api,wrapper)){
            Path target=dir.resolve(name);
            try(InputStream in=SteamAPI.class.getResourceAsStream("/"+name)){
                if(in==null)throw new IOException("Steam native library missing: "+name);Files.copy(in,target);
            }
            target.toFile().deleteOnExit();
        }
        if(!SteamAPI.loadLibraries(new SteamLibraryLoader(){
            @Override public boolean loadLibrary(String name){System.load(dir.resolve(name.equals("steam_api")?api:wrapper).toAbsolutePath().toString());return true;}
        }))throw new IOException("Steam native libraries could not initialize");
    }
}
