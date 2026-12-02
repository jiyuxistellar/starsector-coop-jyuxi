package coop.steam;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.LockSupport;

/** Standalone process entry. It never loads Starsector classes or changes game networking settings. */
public final class SteamBridgeMain {
    private SteamBridgeMain(){}
    public static void main(String[] args){System.exit(run(args));}
    static int run(String[] args){
        Path ready=null;SteamworksTransport steam=null;SteamTunnel tunnel=null;
        var stop=new AtomicBoolean();var finished=new CountDownLatch(1);Thread hook=null;
        try{
            var options=parse(args);ready=Path.of(required(options,"ready-file")).toAbsolutePath();
            Files.createDirectories(ready.getParent());Files.deleteIfExists(ready);
            int appId=number(options.getOrDefault("app-id","480"),1,Integer.MAX_VALUE,"app-id");
            boolean probe=options.containsKey("probe");String role=options.getOrDefault("role","");
            boolean host=role.equals("host");
            var allowed=new LinkedHashSet<String>();String peer=null;int port=0;
            String key=System.getenv("COOP_STEAM_ROOM_KEY");if(key==null||key.isBlank())key=options.get("room-key");
            if(!probe){
                if(!host&&!role.equals("guest"))throw new IllegalArgumentException("role must be host or guest");
                if(host){
                    port=number(required(options,"game-port"),1,65535,"game-port");
                    for(String id:required(options,"allow").split(",",-1))if(!allowed.add(id)||!SteamTunnel.validSteamId(id))throw new IllegalArgumentException("invalid or duplicate allowed Steam ID");
                    if(allowed.isEmpty()||allowed.size()>3)throw new IllegalArgumentException("host requires 1-3 allowed Steam IDs");
                }else{
                    port=number(options.getOrDefault("local-port","0"),0,65535,"local-port");peer=required(options,"peer");
                    if(!SteamTunnel.validSteamId(peer))throw new IllegalArgumentException("invalid host Steam ID");allowed.add(peer);
                }
                if(key==null||!key.matches("[A-Za-z0-9_-]{16,128}"))throw new IllegalArgumentException("room key is missing or invalid");
            }
            steam=new SteamworksTransport(ready.getParent().resolve("steam-native"),allowed,appId);
            if(probe){writeReady(ready,true,steam.localId(),0,appId,null);System.out.println("Steam bridge probe ready");return 0;}
            tunnel=new SteamTunnel(host,port,peer,allowed,key,steam);
            var local=tunnel;hook=new Thread(()->{stop.set(true);try{finished.await(3,TimeUnit.SECONDS);}catch(InterruptedException ex){Thread.currentThread().interrupt();}},"coop-steam-stop");
            Runtime.getRuntime().addShutdownHook(hook);
            writeReady(ready,true,steam.localId(),tunnel.localPort(),appId,null);
            System.out.println("Steam bridge ready; role="+role+" localPort="+tunnel.localPort()+" appId="+appId);
            long parentPid=options.containsKey("parent-pid")?Long.parseLong(options.get("parent-pid")):0;
            long nextParentCheck=0;
            while(!stop.get()){
                long now=System.nanoTime()/1_000_000;
                if(parentPid>0&&now>=nextParentCheck){nextParentCheck=now+500;if(ProcessHandle.of(parentPid).map(ProcessHandle::isAlive).orElse(false)==false)break;}
                local.step(now);LockSupport.parkNanos(2_000_000);
            }
            return 0;
        }catch(Exception|LinkageError ex){
            String message=ex.getMessage();if(message==null||message.isBlank())message=ex.getClass().getSimpleName();
            System.err.println("Steam bridge unavailable: "+message);
            if(ready!=null)try{writeReady(ready,false,"",0,0,message);}catch(IOException ignored){}
            return 2;
        }finally{
            if(tunnel!=null)tunnel.close();else if(steam!=null)steam.close();finished.countDown();
            if(hook!=null)try{Runtime.getRuntime().removeShutdownHook(hook);}catch(IllegalStateException ignored){}
        }
    }
    static Map<String,String> parse(String[] args){
        Set<String> names=Set.of("role","game-port","local-port","peer","allow","room-key","ready-file","app-id","parent-pid","probe");
        var map=new LinkedHashMap<String,String>();
        for(int i=0;i<args.length;i++){
            String key=args[i];if(!key.startsWith("--")||!names.contains(key.substring(2)))throw new IllegalArgumentException("unknown Steam bridge option");key=key.substring(2);
            String value=key.equals("probe")?"true":i+1<args.length?args[++i]:null;
            if(value==null||value.startsWith("--")||map.putIfAbsent(key,value)!=null)throw new IllegalArgumentException("missing or duplicate Steam bridge option");
        }
        return map;
    }
    private static String required(Map<String,String> options,String key){String value=options.get(key);if(value==null||value.isBlank())throw new IllegalArgumentException("missing "+key);return value;}
    private static int number(String value,int min,int max,String name){try{int n=Integer.parseInt(value);if(n<min||n>max)throw new NumberFormatException();return n;}catch(NumberFormatException ex){throw new IllegalArgumentException("invalid "+name);}}
    static void writeReady(Path path,boolean ready,String id,int port,int appId,String message) throws IOException {
        String json="{\"ready\":"+ready+",\"steamId\":"+quote(id)+",\"localPort\":"+port+",\"appId\":"+appId+(message==null?"":",\"message\":"+quote(message))+"}\n";
        Path tmp=Files.createTempFile(path.getParent(),"steam-ready-",".tmp");
        try{
            Files.writeString(tmp,json,StandardCharsets.UTF_8);
            try{Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(AtomicMoveNotSupportedException ex){Files.move(tmp,path,StandardCopyOption.REPLACE_EXISTING);}
        }finally{Files.deleteIfExists(tmp);}
    }
    static String quote(String text){
        var out=new StringBuilder("\"");for(int i=0;i<text.length();i++){char c=text.charAt(i);switch(c){case '"'->out.append("\\\"");case '\\'->out.append("\\\\");case '\n'->out.append("\\n");case '\r'->out.append("\\r");case '\t'->out.append("\\t");default->{if(c<32)out.append(String.format(Locale.ROOT,"\\u%04x",(int)c));else out.append(c);}}}return out.append('"').toString();
    }
}
