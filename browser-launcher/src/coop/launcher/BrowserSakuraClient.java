package coop.launcher;

import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;

/** Fixed official release manifest; callers cannot supply an executable URL or expected hash. */
final class BrowserSakuraClient {
    static final String VERSION="0.51.0-sakura-15.1";
    record Release(String arch,long size,String sha256) {
        String filename(){return "frpc_"+arch+(arch.startsWith("windows")?".exe":"");}
        URI uri(){return URI.create("https://nya.globalslb.net/natfrp/client/frpc/"+VERSION+"/"+filename());}
    }
    static final List<Release> RELEASES=List.of(
        new Release("linux_amd64",7051212,"f4d07fca61c9a048e17cb171597f49171ce55b1a8bc2e0ab4e2b4d86c444f402"),
        new Release("windows_amd64",14209024,"64234a5178af28df1a91d416d5cd26012447eb74d0856d06febfb1c8606b0b5f"),
        new Release("darwin_amd64",19069136,"8c517c0c35435fbfddb88d25404fda72911a33b282a828cec8fb249aed02f650"),
        new Release("darwin_arm64",17917586,"42b34d535031b77995df97752e07bf00fc68d701ba6cb20adb62c2ceb4794cfb"));
    static Release current() throws IOException {
        String os=BrowserPlatform.currentPlatform(),arch=System.getProperty("os.arch","").toLowerCase(Locale.ROOT);
        String key=(os.equals("macos")?"darwin":os)+"_"+(Set.of("amd64","x86_64").contains(arch)?"amd64":Set.of("arm64","aarch64").contains(arch)?"arm64":"unsupported");
        return RELEASES.stream().filter(r->r.arch.equals(key)).findFirst().orElseThrow(()->new IOException("当前系统没有已核验的樱花客户端，请使用直连或已支持的平台。"));
    }
    static Path binary(Path state,Release release){return state.resolve(release.filename());}
    static void safe(Path p) throws IOException {
        Path cursor=p.toAbsolutePath().normalize();
        while(cursor!=null){if(Files.isSymbolicLink(cursor))throw new IOException("樱花运行路径不能为符号链接。");cursor=cursor.getParent();}
    }
    static void verify(Path p,Release release) throws Exception {
        safe(p);if(!Files.isRegularFile(p,LinkOption.NOFOLLOW_LINKS)||Files.size(p)!=release.size)throw new IOException("樱花客户端文件缺失或大小不符，请重新下载安装。");
        MessageDigest hash=MessageDigest.getInstance("SHA-256");try(InputStream in=Files.newInputStream(p)){byte[] b=new byte[65536];int n;while((n=in.read(b))!=-1)hash.update(b,0,n);}
        if(!HexFormat.of().formatHex(hash.digest()).equals(release.sha256))throw new IOException("樱花客户端 SHA256 校验失败，请重新下载安装。");
    }
    static void promote(InputStream in,Path target,Release release) throws Exception {
        safe(target);Path temp=target.resolveSibling(target.getFileName()+".download-"+UUID.randomUUID());
        try {
            try(OutputStream out=Files.newOutputStream(temp,StandardOpenOption.CREATE_NEW)){byte[] b=new byte[65536];long count=0,deadline=System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(150);int n;while((n=in.read(b))!=-1){if(System.nanoTime()>deadline)throw new IOException("樱花客户端下载超过总等待时间，请稍后重试。");count+=n;if(count>release.size)throw new IOException("樱花客户端下载超出预期大小。");out.write(b,0,n);}}
            verify(temp,release);safe(target);
            if(!release.arch.startsWith("windows"))Files.setPosixFilePermissions(temp,java.nio.file.attribute.PosixFilePermissions.fromString("rwx------"));
            try{Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}catch(AtomicMoveNotSupportedException e){Files.move(temp,target,StandardCopyOption.REPLACE_EXISTING);}
        } finally {Files.deleteIfExists(temp);}
    }
    static Path install(Path state) throws Exception {
        Release release=current();Path target=binary(state,release);safe(state);
        HttpURLConnection c=(HttpURLConnection)release.uri().toURL().openConnection();c.setInstanceFollowRedirects(false);c.setConnectTimeout(15000);c.setReadTimeout(30000);
        c.setRequestProperty("User-Agent","Mozilla/5.0 StarsectorCoop/"+BrowserBuildInfo.CORE_VERSION);c.setRequestProperty("Referer","https://www.natfrp.com/");
        try {if(c.getResponseCode()!=200)throw new IOException("樱花客户端下载失败（HTTP "+c.getResponseCode()+"），请稍后重试。");
            try(InputStream in=c.getInputStream()){promote(in,target,release);}return target;
        } finally {c.disconnect();}
    }
}
