package coop.diag;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;

/** Only embedded, build-time constants are added. Never include user-chosen paths or game files. */
public final class IndexAttachment {
    private IndexAttachment(){}
    private static void copy(InputStream in, Writer out) throws IOException {
        if(in==null)throw new IOException("构建点表缺失");
        try(Reader r=new InputStreamReader(in,StandardCharsets.UTF_8)){r.transferTo(out);}
    }
    public static void add(Path checked,Path dest)throws IOException{
        LocalDiagExport.verify(checked);
        try(ZipFile z=new ZipFile(checked.toFile(),StandardCharsets.UTF_8);
            LocalDiagExport.Archive a=new LocalDiagExport.Archive(dest)){
            var files=z.entries();
            while(files.hasMoreElements()){
                ZipEntry e=files.nextElement();
                if(!e.getName().equals(LocalDiagExport.MANIFEST))a.put(e.getName(),w->copy(z.getInputStream(e),w));
            }
            for(String n:List.of("conditions.tsv","bindings.tsv","fields.tsv","readme.txt","source.tsv","build.tsv")){
                String key="05-code/"+n;
                a.put(key,w->copy(IndexAttachment.class.getResourceAsStream("/reference/"+n),w));
            }
            a.finish();
        }
        LocalDiagExport.verify(dest);
    }
}
