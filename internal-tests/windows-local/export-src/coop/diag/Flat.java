package coop.diag;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Restricted flat JSON codec. No duplicate properties, nested objects or permissive UTF-8. */
final class Flat {
    private final String s;
    private int i;
    private Flat(String s) { this.s=s; }
    private void ws(){while(i<s.length() && " \n\t\r".indexOf(s.charAt(i))>=0)i++;}
    private boolean take(char ch){ws();if(i>=s.length()||s.charAt(i)!=ch)return false;i++;return true;}
    private String string(){
        if (!take('"'))throw new IllegalArgumentException();
        StringBuilder b=new StringBuilder();
        while (i<s.length()) {
            char c=s.charAt(i++);
            if(c=='"')return b.toString();
            if(c<32)throw new IllegalArgumentException();
            if(c=='\\'){
                c=s.charAt(i++);
                switch(c){
                    case 'u' -> {c=(char)Integer.parseInt(s.substring(i,i+4),16);i+=4;}
                    case 'r' -> c='\r'; case 'n' -> c='\n'; case 't' -> c='\t';
                    case 'b' -> c='\b'; case 'f' -> c='\f'; case '"','/','\\' -> {}
                    default -> throw new IllegalArgumentException();
                }
            }
            b.append(c);
        }
        throw new IllegalArgumentException();
    }
    private Map<String,String> parse(){
        var m=new LinkedHashMap<String,String>();
        if(!take('{'))throw new IllegalArgumentException();
        if(!take('}')){
            do{
                String k=string();
                if(!take(':')||m.containsKey(k)||m.size()>=96)throw new IllegalArgumentException();
                ws(); String v;
                if(s.charAt(i)=='"')v=string();
                else{
                    int start=i;
                    while(i<s.length() && ",} \n\r\t".indexOf(s.charAt(i))<0)i++;
                    v=s.substring(start,i);
                    if(!v.matches("true|false|null|-?(0|[1-9][0-9]{0,25})(\\.[0-9]{1,20})?([Ee][-+]?[0-9]{1,3})?"))throw new IllegalArgumentException();
                    if(v.equals("null"))v="";
                }
                m.put(k,v);
            }while(take(','));
            if(!take('}'))throw new IllegalArgumentException();
        }
        ws(); if(i!=s.length())throw new IllegalArgumentException();
        return m;
    }
    static Map<String,String> read(byte[] raw) throws IOException {
        String s=StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(raw)).toString();
        return new Flat(s.startsWith("\ufeff")?s.substring(1):s).parse();
    }
    static String json(Map<String,String> m){
        StringJoiner j=new StringJoiner(",","{","}");
        m.forEach((k,v)->j.add("\""+k+"\":"+(Set.of("v","seq","monoNs").contains(k)&&v.matches("0|[1-9][0-9]*")?v:"\""+v.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n").replace("\t","\\t").replace("\r","\\r")+"\"")));
        return j.toString();
    }
}
