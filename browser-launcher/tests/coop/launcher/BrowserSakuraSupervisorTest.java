package coop.launcher;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

public final class BrowserSakuraSupervisorTest {
    private static int checks;
    private static void yes(boolean v,String message){checks++;if(!v)throw new AssertionError(message);}
    interface Check{boolean get()throws Exception;}
    private static void until(Check check,String message)throws Exception{long end=System.nanoTime()+TimeUnit.SECONDS.toNanos(8);while(System.nanoTime()<end){if(check.get()){yes(true,message);return;}Thread.sleep(30);}throw new AssertionError(message);}
    private record Owned(Path state,Path control,Process supervisor,Process parent,String nonce) { }
    private static Owned start(String token)throws Exception{
        Path state=Files.createTempDirectory("sakura-supervisor-");Path binary=state.resolve("fake-frpc");
        Files.writeString(binary,"#!/bin/sh\necho $$ > child.pid\nprintf '%s\\n' \"$NATFRP_TOKEN\"\nprintf '%s\\n' \"$NATFRP_TARGET\"\ni=0; while [ $i -lt 4090 ]; do printf x; i=$((i+1)); done; printf '%s\\n' \"$NATFRP_TOKEN\"\nwhile :; do sleep 1; done\n");binary.toFile().setExecutable(true,true);
        Process parent=new ProcessBuilder("/bin/sh","-c","sleep 30").start();String nonce=UUID.randomUUID().toString();Path control=state.resolve("control-"+nonce+".properties");Properties p=new Properties();p.setProperty("nonce",nonce);BrowserSakuraSupervisor.write(control,p);
        String code=Path.of(BrowserSakuraSupervisor.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();ProcessBuilder b=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin/java").toString(),"-cp",code,BrowserSakuraSupervisor.class.getName(),state.toString(),binary.toString(),String.valueOf(parent.pid()),nonce,"12,13");b.environment().put("NATFRP_TOKEN",token);b.redirectError(ProcessBuilder.Redirect.DISCARD);b.redirectOutput(ProcessBuilder.Redirect.DISCARD);Process supervisor=b.start();
        until(()->Files.exists(state.resolve("ready-"+nonce+".properties")),"supervisor started actual fake client");
        return new Owned(state,control,supervisor,parent,nonce);
    }
    private static void cleanup(Owned o)throws Exception{o.parent.destroyForcibly();o.supervisor.destroyForcibly();o.supervisor.waitFor(3,TimeUnit.SECONDS);}
    public static void main(String[] args)throws Exception{
        String secret="secret-prefix-OPAQUE-$`!=/";
        BrowserSakuraSupervisor.Log log=new BrowserSakuraSupervisor.Log();log.add("token="+secret,secret);yes(!log.text().contains(secret),"exact memory token redacted");
        for(int i=0;i<300;i++)log.add("x".repeat(4096),secret);yes(log.text().length()<34000,"log has fixed bound");
        yes(!BrowserSakuraSupervisor.gameAlive(String.valueOf(ProcessHandle.current().pid()),"wrong-start"),"PID reuse/start mismatch rejected");
        if(!BrowserPlatform.currentPlatform().equals("linux")){System.out.println("PASS "+checks+" assertions (Linux native supervisor fixtures not executed)");return;}
        Owned first=start(secret);
        try {yes(!first.supervisor.info().commandLine().orElse("").contains(secret),"secret absent from supervisor argv");
            until(()->Files.exists(first.state.resolve("client.log"))&&Files.readString(first.state.resolve("client.log")).contains("[已省略超长客户端输出]"),"bounded reader drops oversized raw line");
            String output=Files.readString(first.state.resolve("client.log"));yes(!output.contains(secret)&&!output.contains("secret-prefix"),"oversize boundary cannot expose token prefix");yes(output.contains("12,13"),"only specified tunnel IDs passed in environment");
            first.parent.destroyForcibly();until(()->!first.supervisor.isAlive(),"before handoff bridge exit stops supervisor and child");
            long child=Long.parseLong(Files.readString(first.state.resolve("child.pid")).trim());until(()->!ProcessHandle.of(child).map(ProcessHandle::isAlive).orElse(false),"owned frpc child cleaned");
        }finally{cleanup(first);}
        Owned second=start(secret);Process game=new ProcessBuilder("/bin/sh","-c","sleep 30").start();
        try {Properties p=new Properties();p.setProperty("nonce",second.nonce);p.setProperty("gamePid",String.valueOf(game.pid()));p.setProperty("gameStarted",game.info().startInstant().orElseThrow().toString());BrowserSakuraSupervisor.write(second.control,p);Thread.sleep(300);second.parent.destroyForcibly();Thread.sleep(350);yes(second.supervisor.isAlive(),"after handoff bridge exit preserves active game tunnel");
            game.destroyForcibly();until(()->!second.supervisor.isAlive(),"actual game exit cleans independent supervisor");
        }finally{game.destroyForcibly();cleanup(second);}
        Owned third=start(secret);try {Properties p=new Properties();p.setProperty("nonce",third.nonce);p.setProperty("stop","true");BrowserSakuraSupervisor.write(third.control,p);until(()->!third.supervisor.isAlive(),"explicit owned stop cleans helper");}finally{cleanup(third);}
        System.out.println("PASS "+checks+" assertions");
    }
}
