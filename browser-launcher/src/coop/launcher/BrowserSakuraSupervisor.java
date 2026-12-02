package coop.launcher;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.net.URLEncoder;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** Independent JDK-only owner of frpc; survives bridge exit only after exact game PID handoff. */
public final class BrowserSakuraSupervisor {
    private BrowserSakuraSupervisor() { }
    static String redact(String line,String token) {
        String value=line;
        if(token!=null&&!token.isEmpty())value=value.replace(token,"[已隐藏密钥]").replace(URLEncoder.encode(token,StandardCharsets.UTF_8),"[已隐藏密钥]");
        return value.replaceAll("(?i)((?:access[_ -]?)?token|authorization|natfrp_token)(\\s*[:=]\\s*|\\s+)[^\\s,;]+","$1=[已隐藏]");
    }
    static final class Log {
        private final Deque<String> lines=new ArrayDeque<>();private int size;
        synchronized void add(String line,String token){String safe=redact(line,token);if(safe.length()>4096)safe=safe.substring(0,4096);lines.addLast(safe);size+=safe.length();while(lines.size()>128||size>32768)size-=lines.removeFirst().length();}
        synchronized String text(){return String.join("\n",lines)+"\n";}
    }
    static void write(Path file,Properties values) throws IOException {
        BrowserSakuraClient.safe(file);Path tmp=file.resolveSibling(file.getFileName()+".tmp-"+UUID.randomUUID());
        try {try(OutputStream out=Files.newOutputStream(tmp,StandardOpenOption.CREATE_NEW)){values.store(out,"managed Sakura process");}
            try{Files.move(tmp,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(AtomicMoveNotSupportedException e){Files.move(tmp,file,StandardCopyOption.REPLACE_EXISTING);}
        } finally {Files.deleteIfExists(tmp);}
    }
    static Properties read(Path file) throws IOException {
        BrowserSakuraClient.safe(file);Properties p=new Properties();if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>4096)return p;
        try(InputStream in=Files.newInputStream(file)){p.load(in);}return p;
    }
    static boolean gameAlive(String pid,String started) {
        try{return ProcessHandle.of(Long.parseLong(pid)).filter(ProcessHandle::isAlive).flatMap(p->p.info().startInstant()).map(i->i.toString().equals(started)).orElse(false);}catch(Exception e){return false;}
    }
    private static void consume(InputStream in,Log log,String token) {
        try(in){ByteArrayOutputStream line=new ByteArrayOutputStream();int b;boolean clipped=false;
            while((b=in.read())!=-1){if(b=='\n'){log.add(clipped?"[已省略超长客户端输出]":line.toString(StandardCharsets.UTF_8),token);line.reset();clipped=false;}else if(line.size()<4096)line.write(b);else clipped=true;}
            if(line.size()>0)log.add(clipped?"[已省略超长客户端输出]":line.toString(StandardCharsets.UTF_8),token);
        }catch(IOException ignored){ }
    }
    public static void main(String[] args) throws Exception {
        if(args.length!=5)throw new IllegalArgumentException("需要受管樱花进程参数");
        Path state=Path.of(args[0]).toAbsolutePath().normalize(),binary=Path.of(args[1]).toAbsolutePath().normalize();
        BrowserSakuraClient.safe(state);BrowserSakuraClient.safe(binary);
        if(!binary.getParent().equals(state)||!args[3].matches("[a-f0-9-]{36}")||!args[4].matches("[1-9][0-9]{0,9},[1-9][0-9]{0,9}"))throw new IllegalArgumentException("樱花进程身份无效");
        ProcessHandle parent=ProcessHandle.of(Long.parseLong(args[2])).filter(ProcessHandle::isAlive).orElseThrow(()->new IOException("启动服务已退出"));String nonce=args[3],token=System.getenv("NATFRP_TOKEN");
        if(token==null||token.isEmpty())throw new IllegalArgumentException("缺少访问密钥");
        Path control=state.resolve("control-"+nonce+".properties"),ready=state.resolve("ready-"+nonce+".properties"),logFile=state.resolve("client.log");
        Log log=new Log();Process child=null;Thread reader=null;
        try {
            ProcessBuilder b=new ProcessBuilder(binary.toString(),"-n","--disable_log_color").directory(state.toFile()).redirectErrorStream(true);
            b.environment().put("NATFRP_TOKEN",token);b.environment().put("NATFRP_TARGET",args[4]);
            child=b.start();Process owned=child;Runtime.getRuntime().addShutdownHook(new Thread(()->owned.destroyForcibly(),"sakura-client-shutdown"));
            reader=new Thread(()->consume(owned.getInputStream(),log,token),"sakura-client-output");reader.setDaemon(true);reader.start();
            long launched=System.nanoTime(),flushed=0;boolean signalled=false,attached=false;String gamePid="",gameStart="";
            while(child.isAlive()) {
                Properties c=read(control);
                if(!nonce.equals(c.getProperty("nonce")))break;
                if(Boolean.parseBoolean(c.getProperty("stop","false")))break;
                if(!attached&&!c.getProperty("gamePid","").isEmpty()) {gamePid=c.getProperty("gamePid");gameStart=c.getProperty("gameStarted","");attached=true;}
                if(attached?!gameAlive(gamePid,gameStart):!parent.isAlive())break;
                if(!signalled&&System.nanoTime()-launched>TimeUnit.MILLISECONDS.toNanos(250)) {Properties p=new Properties();p.setProperty("nonce",nonce);p.setProperty("started","true");write(ready,p);signalled=true;}
                if(System.nanoTime()-flushed>TimeUnit.SECONDS.toNanos(1)){BrowserSakuraClient.safe(logFile);Files.writeString(logFile,log.text(),StandardCharsets.UTF_8);flushed=System.nanoTime();}
                Thread.sleep(100);
            }
            log.add("樱花客户端进程已结束；连接状态以游戏内报告为准。",token);
        } finally {
            if(child!=null){child.destroy();if(!child.waitFor(2,TimeUnit.SECONDS))child.destroyForcibly();}
            if(reader!=null)reader.join(1000);
            BrowserSakuraClient.safe(logFile);Files.writeString(logFile,log.text(),StandardCharsets.UTF_8);
            Files.deleteIfExists(ready);Files.deleteIfExists(control);
        }
    }
}
