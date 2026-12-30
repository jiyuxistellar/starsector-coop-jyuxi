package desk;

import coop.launcher.BrowserPlatform;
import coop.presence.Flight;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardOpenOption.*;
import org.json.JSONObject;

/** Restrict the diagnostic launcher to clean, explicitly supplied, local game copies. */
final class Local {
    final Path root;
    final String build;
    static final List<String> SEATS=List.of("H","G1","launcher");
    static final String TEST="[a-f0-9]{32}";
    static final String ADDON="coop_v2_single01";
    static final String MAIN="coop/jars/coop.jar";
    static final String EXTRA=ADDON+"/jars/coop-v2-single01.jar";
    final Path sessions;
    final Path reports;
    Local(Path root,String build)throws IOException {
        this.root=root.toAbsolutePath().normalize();this.build=build;
        require(Flight.plain(this.root)&&!this.root.toString().startsWith("\\\\"),"请在本机普通目录解压，不要使用网络目录或重定向目录");
        sessions=directory(this.root,"sessions");reports=directory(this.root,"exports");
    }
    static void require(boolean b,String why)throws IOException {if(!b)throw new IOException(why);}
    static Path directory(Path folder,String name)throws IOException{
        require(name.matches("[a-zA-Z0-9_-]+")&&Flight.plain(folder),"检测到目录重定向，请保留原件");
        Path p=folder.resolve(name);
        if(!Files.exists(p,NOFOLLOW_LINKS))Files.createDirectory(p);
        require(Flight.plain(p),"需要独立、未重定向的目录");return p;
    }
    static Path file(Path p)throws IOException{
        require(Flight.plain(p.getParent())&&Files.isRegularFile(p,NOFOLLOW_LINKS)&&p.toRealPath().equals(p),"缺少或重定向了 "+p.getFileName());
        return p;
    }
    static String read(Path p,long max)throws IOException{
        require(Files.size(file(p))<=max,"文件大小超出本地检查上限");return Files.readString(p);
    }
    static String sha(Path p)throws IOException {
        try{
            var hash=MessageDigest.getInstance("SHA-256");
            try(InputStream in=Files.newInputStream(file(p),NOFOLLOW_LINKS)){
                byte[] block=new byte[65536];for(int n;(n=in.read(block))>0;)hash.update(block,0,n);
            }
            return HexFormat.of().formatHex(hash.digest());
        }catch(java.security.GeneralSecurityException e){throw new IOException("不能核对 SHA-256");}
    }
    static void atomic(Path p,String text)throws IOException{
        require(Flight.plain(p.getParent()),"目录变化");
        Path t=Files.createTempFile(p.getParent(),"local-",".tmp");
        try{Files.writeString(t,text,WRITE,NOFOLLOW_LINKS);Files.move(t,p,StandardCopyOption.REPLACE_EXISTING);}
        finally{Files.deleteIfExists(t);}
    }
    static String id(){return UUID.randomUUID().toString().replace("-","");}
    Path newest()throws IOException {
        Path index=sessions.resolve("last.txt");
        if(Files.isRegularFile(index,NOFOLLOW_LINKS)){
            String id=read(index,40);
            if(id.matches(TEST)&&Flight.plain(sessions.resolve(id)))return sessions.resolve(id);
        }
        try(var stream=Files.list(sessions)){
            return stream.filter(p->p.getFileName().toString().matches(TEST)&&Flight.plain(p))
              .max(Comparator.comparingLong(p->p.toFile().lastModified())).orElse(null);
        }
    }
    Path newSession(String variant)throws IOException {
        require(variant.matches("[VD]"),"未知测试配置");
        Path prior=newest();
        require(prior==null||!active(prior),"请先停止上一测试的记录");
        String id=id();Path t=Files.createDirectory(sessions.resolve(id));
        for(String seat:SEATS)directory(t,seat);
        Files.createFile(t.resolve(variant));
        Files.writeString(t.resolve("session.json"),"{\"v\":1,\"testId\":\""+id+"\",\"profile\":\""+variant+"\",\"build\":\""+build+"\"}",CREATE_NEW);
        Files.copy(file(root.resolve("points.tsv")),t.resolve("points.tsv"));
        Files.writeString(t.resolve("record.on"),id,CREATE_NEW);
        atomic(sessions.resolve("last.txt"),id);
        return t;
    }
    static boolean active(Path session){return session!=null&&Flight.active(session,session.getFileName().toString());}
    static String variant(Path session)throws IOException {
        boolean v=Files.isRegularFile(session.resolve("V"),NOFOLLOW_LINKS),d=Files.isRegularFile(session.resolve("D"),NOFOLLOW_LINKS);
        require(v!=d,"本次配置不明确，只可导出");return v?"V":"D";
    }
    static void stop(Path t)throws IOException {
        require(active(t),"本次记录已停止");
        Files.move(file(t.resolve("record.on")),t.resolve("record.stopped"));
    }
    static String status(Path session,String seat){
        if(session==null)return "等待开始";
        try{
            Path health=session.resolve(seat).resolve("health.txt");
            if(!Files.exists(health,NOFOLLOW_LINKS))return "未见写入，在线状态未知";
            String[] a=read(health,256).split(" ");
            require(a.length==7&&a[0].matches("WRITING|STOPPED|INCOMPLETE")&&a[4].matches("[A-Z_]{1,48}")&&a[5].matches("[a-f0-9]{16}")&&a[6].matches("[A-Z_]{1,48}"),"状态未知");
            long age=System.currentTimeMillis()-Long.parseLong(a[1]),count=Long.parseLong(a[2]),drop=Long.parseLong(a[3]);
            boolean live=age>=0&&age<3500&&a[0].equals("WRITING")&&active(session);
            String tag=live?(a[4].startsWith("ACTIVE_")?"联机已观察":"联机待核"):"联机状态未知";
            String state=live?"正写入":a[0].equals("STOPPED")?"已收尾":a[0].equals("INCOMPLETE")?"写入中断":"未见新心跳";
            return tag+" · "+state+" · "+count+" 条 · 丢 "+drop+" · "+a[4]+" · "+switch(a[6]){
                case "MATCH" -> "主包与所选附加包相符";
                case "MISMATCH" -> "实载不符，请停止并导出";
                default -> "实载待核";
            };
        }catch(Exception e){return "暂未读到完整状态，请查看导出缺口";}
    }
    Map<String,String> inventory(Path dir)throws IOException{
        var index=new TreeMap<String,String>();
        require(Flight.plain(dir),"模组目录不可用");
        try(var walk=Files.walk(dir)){
            for(Path p:walk.toList()){
                if(Files.isDirectory(p,NOFOLLOW_LINKS)){require(Flight.plain(p),"模组目录被重定向");continue;}
                String name=dir.relativize(p).toString().replace('\\','/');
                index.put(name,sha(p));
            }
        }
        return index;
    }
    static void match(Map<String,String> expected,Map<String,String> observed)throws IOException{
        require(expected.equals(observed),"模组内容不一致，不能覆盖。请改用独立干净的测试副本");
    }
    /** No overwriting or merging. Stage under this seat, re-read before the final move. */
    void copyNew(Path mods,String name)throws IOException{
        require(Flight.plain(mods)&&(name.equals("coop")||name.equals(ADDON)),"需要干净的模组目录");
        Path source=root.resolve("kit").resolve(name),target=mods.resolve(name);
        var desired=inventory(source);
        if(Files.exists(target,NOFOLLOW_LINKS)){
            match(desired,inventory(target));return;
        }
        Path staged=Files.createTempDirectory(mods.getParent(),"coop-install-");
        for(String child:desired.keySet()){
            Path to=staged.resolve(child);
            Files.createDirectories(to.getParent());
            require(Flight.plain(to.getParent()),"安装目标已变化");
            Files.copy(file(source.resolve(child)),to);
        }
        match(desired,inventory(staged));
        Files.move(staged,target);
    }
    void checkKit()throws IOException{
        for(String line:read(root.resolve("checksums.txt"),2000000).lines().toList()){
            if(line.isEmpty())continue;
            require(line.matches("[a-f0-9]{64}  .+"),"安装清单格式错误");
            String rel=line.substring(66);
            require(rel.startsWith("kit/")||Set.of("station.jar","Start.cmd","coop-diag-export.jar","points.tsv","START-HERE.txt","build.tsv").contains(rel),"清单含非安装文件");
            Path path=root.resolve(rel).normalize();
            if(rel.startsWith("kit/"))require(path.startsWith(root.resolve("kit")),"清单目录不符");
            require(path.startsWith(root)&&sha(path).equals(line.substring(0,64)),"安装包校验不同，请重新解压完整包");
        }
    }
    Path seat(String profile,String who)throws IOException{
        require(profile.matches("[VD]")&&who.matches("H|G1"),"请选择本次房主或客机");
        Path path=root.resolve(profile).resolve(who);
        require(Flight.plain(path)&&Flight.plain(path.getParent()),"请先准备 "+profile+"/"+who+" 独立测试副本");
        for(String n:List.of("saves","mods","starsector-core","jre","starsector-core/cache","starsector-core/saves","starsector-core/logs","starsector-core/common")){
            Path candidate=path.resolve(n);
            if(Files.exists(candidate,NOFOLLOW_LINKS))require(Flight.plain(candidate),"游戏副本内有目录重定向");
        }
        return path;
    }
    void setupMods(Path home,String profile,boolean single)throws Exception{
        Path mods=directory(home,"mods");
        var required=new LinkedHashSet<String>();
        if(profile.equals("D")){
            for(String d:List.of("LazyLib","MagicLib","Nexerelin"))file(mods.resolve(d).resolve("mod_info.json"));
            required.addAll(List.of("lw_lazylib","MagicLib","nexerelin"));
            // Only known dependency files in this explicitly chosen test copy.
            // An installation hash is not evidence that its classes were loaded.
            for(String relative:List.of("LazyLib/jars/LazyLib-Kotlin.jar","LazyLib/jars/LazyLib.jar",
                    "LazyLib/jars/internal/Kotlin-Runtime.jar","LazyLib/jars/internal/LazyLib-Console.jar",
                    "MagicLib/jars/MagicLib-Kotlin.jar","MagicLib/jars/MagicLib.jar","Nexerelin/jars/ExerelinCore.jar")){
                String digest="";
                try{digest=sha(mods.resolve(relative));}catch(IOException|RuntimeException ignored){}
                String code=Path.of(relative).getFileName().toString().replace(".jar","").replace('-','_').toUpperCase(Locale.ROOT);
                Flight.log("SESSION","D_DEPENDENCY","READ",digest.isEmpty()?"UNKNOWN":"OK","INSTALL_ONLY",
                    home.getFileName()+"/"+code,"","","","mod",code,"dependencyHash",digest,"profile",profile,"seat",home.getFileName().toString());
            }
        }
        required.add("coop");if(single&&profile.equals("V"))required.add(ADDON);
        Path config=mods.resolve("enabled_mods.json");
        if(Files.exists(config,NOFOLLOW_LINKS)){
            var enabled=new JSONObject(read(config,262144)).getJSONArray("enabledMods");
            var ids=new HashSet<String>();for(int i=0;i<enabled.length();i++)ids.add(enabled.getString(i));
            require(ids.equals(required)&&ids.size()==enabled.length(),"现有启用清单不同，已保留。请仅在测试副本的原生 Mods 页勾选 "+required+"，退出后再开");
        }else{
            Files.writeString(config,"{\"enabledMods\":[\""+String.join("\",\"",required)+"\"]}",CREATE_NEW);
        }
        Flight.log("SESSION","ENABLED_CONFIG","READ","OK","INSTALL_ONLY","","","","","config",sha(config),"profile",profile,"single",single,"seat",home.getFileName().toString());
    }
    Path prepare(Path session,String who,boolean single)throws Exception{
        require(active(session),"尚未开始记录");
        String v=variant(session);
        require(!(v.equals("D")&&single),"争霸 D 不支持单敌附加入口");
        Path home=seat(v,who);
        checkKit();
        var layout=BrowserPlatform.inspect(home,"windows");
        BrowserPlatform.validateHost(layout);
        Path mods=directory(home,"mods");
        copyNew(mods,"coop");
        if(single)copyNew(mods,ADDON);
        setupMods(home,v,single);
        var paths=BrowserPlatform.withBrowserStatus(layout,BrowserPlatform.command(layout,mods.resolve("coop/jars/coop-forks.jar")));
        require(!paths.isEmpty(),"原生启动条件不全");
        String installed=sha(mods.resolve(MAIN)), extra=single?sha(mods.resolve(EXTRA)):"";
        String forks=sha(mods.resolve("coop/jars/coop-forks.jar"));
        String cfg=sha(mods.resolve("enabled_mods.json"));
        atomic(session.resolve(who).resolve("expected.sha"),build+" "+installed+" "+(single?extra:"NONE")+" "+forks+" "+cfg);
        Flight.log("SESSION","PAYLOAD_CHECK","VERIFY","OK","INSTALL_ONLY","","","","","seat",who,"profile",v,"installedJar",installed,"installedAddon",extra,
            "forks",forks,"api",sha(layout.core().resolve("starfarer.api.jar")),"vm",sha(layout.script()));
        return home;
    }
    ProcessBuilder launcher(Path session,Path home,String who)throws IOException{
        require(active(session)&&seat(variant(session),who).equals(home),"本次测试或副本已变化");
        Path bridge=home.resolve("mods/coop/CoopBrowser");
        Path state=directory(directory(directory(root,"launcher-state"),variant(session)),who);
        Path selected=state.resolve("game.json");
        if(!Files.exists(selected,NOFOLLOW_LINKS)){
            try{Files.writeString(selected,new JSONObject().put("root",home.toString()).toString(),CREATE_NEW);}
            catch(org.json.JSONException ex){throw new IOException("启动器目录登记失败");}
        }else try{
            require(home.equals(Path.of(new JSONObject(read(selected,65536)).getString("root")).toAbsolutePath().normalize()),"原启动器选择的目录不同。请保留原件并使用独立测试副本");
        }catch(org.json.JSONException ex){throw new IOException("启动器目录记录不完整");}
        Path temp=directory(state,"temp");
        var command=List.of(file(home.resolve("jre/bin/java.exe")).toString(),"-Dfile.encoding=UTF-8","-Djava.io.tmpdir="+temp,
             "-Dcoop.browser.home="+bridge,"-Dcoop.browser.state="+state,"-Dcoop.browser.port=0",
             "-cp","bridge.jar;lib\\*;payload\\jars\\*","coop.launcher.BrowserBridge");
        ProcessBuilder b=new ProcessBuilder(command).directory(bridge.toFile()).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        b.environment().put("COOP_TEST_ID",session.getFileName().toString());b.environment().put("COOP_TEST_SEAT",who);
        b.environment().put("TEMP",temp.toString());b.environment().put("TMP",temp.toString());
        return b;
    }
    String[] export(Path session)throws Exception{
        require(session!=null&&Flight.plain(session)&&session.getParent().equals(sessions)&&session.getFileName().toString().matches(TEST),"找不到本次记录");
        Path exporter=file(root.resolve("coop-diag-export.jar"));
        require(sha(exporter).equals("8b8d983a2e7be7a8a02f2277a769b9e6409e5bc579d6f3da63d44ac4b2f29d8c"),"导出工具校验不同，请重新解压原工具");
        require(Flight.plain(reports),"导出目录不可用");
        Path job=Files.createTempDirectory(reports,"job-");
        Path jvm=Path.of(System.getProperty("java.home"),"bin",File.separatorChar=='\\'?"java.exe":"java");
        var p=new ProcessBuilder(jvm.toString(),"-Xmx512m","-Dfile.encoding=UTF-8","-jar",exporter.toString(),session.toString(),job.toString())
            .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        byte[] line;try(var input=p.getInputStream()){line=input.readNBytes(16384);}
        int rc=p.waitFor();
        String[] parts=new String(line,java.nio.charset.StandardCharsets.UTF_8).stripTrailing().split("\t",-1);
        require(parts.length>=3&&((rc==0&&parts[0].equals("COMPLETE"))||(rc==2&&parts[0].equals("PARTIAL"))),"导出失败，请保留本次 sessions 目录及日志");
        Path z=Path.of(parts[1]).toAbsolutePath().normalize();
        require(z.getParent().equals(job)&&sha(z).equals(parts[2]),"导出后本地摘要核对失败");
        Path tmp=Files.createTempFile(job,"assemble-",".part"),result=reports.resolve(z.getFileName());
        coop.diag.IndexAttachment.add(z,tmp);
        String expected=sha(tmp);
        Files.move(tmp,result);
        require(expected.equals(sha(result)),"导出摘要读回不一致，请保留原目录");
        parts[1]=result.toString();parts[2]=expected;
        try{Files.delete(z);Files.delete(job);}catch(IOException ignored){}
        return parts;
    }
}
