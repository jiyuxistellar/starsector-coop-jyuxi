package coop.diag;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.zip.*;

/** Independent local exporter. Only launcher-selected V1 files enter this process. */
public final class LocalDiagExport {
    private LocalDiagExport(){}
    public record Result(String status,Path zip,String sha256,String message){}
    public static void main(String[] args) {
        Result r;
        try{r=args.length==2?export(Path.of(args[0]),Path.of(args[1])):failed("参数应为本次测试目录和独立输出目录");}
        catch(Exception any){r=failed("请检查本次目录及输出路径");}
        String line=String.join("\t",r.status,r.zip==null?"":r.zip.toString(),r.sha256,r.message)+"\n";
        System.out.writeBytes(line.getBytes(StandardCharsets.UTF_8)); System.out.flush();
        System.exit(r.status.equals("COMPLETE")?0:r.status.equals("PARTIAL")?2:1);
    }
    private static Result failed(String reason){return new Result("FAILED",null,"","导出失败，未生成可交付 ZIP。"+reason);}
    public static Result export(Path sessionDir, Path outputDir){
        Path tmp=null; String why="无法确认本次测试编号或目录不安全";
        try{
            var snap=new Snapshot(sessionDir);
            Path out=outputDir.toAbsolutePath().normalize();
            if(out.startsWith(snap.root)||snap.root.startsWith(out)||out.toString().matches("(?s).*\\p{Cntrl}.*"))throw new IOException();
            Snapshot.cleanPath(out);why="独立输出目录不可写或空间不足";
            Files.createDirectories(out);Snapshot.cleanPath(out);
            if(!Files.isDirectory(out,LinkOption.NOFOLLOW_LINKS))throw new IOException();
            why="读取快照或构建报告失败";
            snap.scan();var report=new Report(snap);
            tmp=Files.createTempFile(out,".coop-export-",".partial");
            why="写入或校验失败，请检查输出空间与文件占用";
            try(Archive a=new Archive(tmp)){report.write(a);a.finish();}
            verify(tmp);
            String sha;
            try(InputStream in=Files.newInputStream(tmp)){sha=entry(in).sha;}
            Path path=out.resolve("Coop-"+snap.test+"-"+UUID.randomUUID()+".zip");
            Files.move(tmp,path);tmp=null;
            String msg=(snap.status().equals("COMPLETE")?"快照完整":"部分导出，请先看 04 缺口")+"，已校验 ZIP，收录 "+snap.events.size()+" 条。业务结论见 00。";
            return new Result(snap.status(),path,sha,msg);
        }catch(Exception ex){return failed(why);}
        finally{if(tmp!=null)try{Files.deleteIfExists(tmp);}catch(IOException ignored){}}
    }
    static MessageDigest digest(){
        try{return MessageDigest.getInstance("SHA-256");}catch(NoSuchAlgorithmException ex){throw new AssertionError(ex);}
    }
    record Info(long n,String sha,long crc){}
    static Info entry(InputStream in)throws IOException{
        MessageDigest md=digest();CRC32 crc=new CRC32();
        byte[] b=new byte[32768];int n;long size=0;
        while((n=in.read(b))!=-1){md.update(b,0,n);crc.update(b,0,n);size+=n;}
        return new Info(size,HexFormat.of().formatHex(md.digest()),crc.getValue());
    }
    static final String MANIFEST="04-integrity/manifest.tsv";
    static void verify(Path file)throws IOException{
        try(ZipFile z=new ZipFile(file.toFile(),StandardCharsets.UTF_8)){
            var records=new HashMap<String,Info>();
            Enumeration<? extends ZipEntry> en=z.entries();
            while(en.hasMoreElements()){
                var e=en.nextElement();
                try(InputStream in=z.getInputStream(e)){
                    var row=entry(in);
                    if(e.isDirectory()||row.n!=e.getSize()||row.crc!=e.getCrc()||records.put(e.getName(),row)!=null)
                        throw new IOException();
                }
            }
            if(records.remove(MANIFEST)==null||records.size()<10)throw new IOException();
            try(var in=new BufferedReader(new InputStreamReader(z.getInputStream(z.getEntry(MANIFEST)),StandardCharsets.UTF_8))){
                if(!"file\tbytes\tsha256".equals(in.readLine()))throw new IOException();
                String line;
                while((line=in.readLine())!=null){
                    String[] col=line.split("\t",-1);
                    if(col.length!=3)throw new IOException();
                    Info i=records.remove(col[0]);
                    if(i==null||!Long.toString(i.n).equals(col[1])||!i.sha.equals(col[2]))throw new IOException();
                }
                if(!records.isEmpty())throw new IOException();
            }
        }
    }
    interface Body {void write(Writer out)throws IOException;}
    static final class Archive implements Closeable {
        final ZipOutputStream zip;
        final StringBuilder table=new StringBuilder("file\tbytes\tsha256\n");
        Archive(Path p)throws IOException{
            zip=new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(p)),StandardCharsets.UTF_8);
            zip.setLevel(3);
        }
        void put(String path,Body body)throws IOException{
            var ze=new ZipEntry(path);zip.putNextEntry(ze);
            MessageDigest md=digest();
            var out=new BufferedWriter(new OutputStreamWriter(new DigestOutputStream(zip,md),StandardCharsets.UTF_8));
            body.write(out);out.flush();zip.closeEntry();
            if(!path.equals(MANIFEST))table.append(path).append('\t').append(ze.getSize()).append('\t').append(HexFormat.of().formatHex(md.digest())).append('\n');
        }
        void finish()throws IOException{put(MANIFEST,out->out.write(table.toString()));zip.finish();}
        public void close()throws IOException{zip.close();}
    }
}
