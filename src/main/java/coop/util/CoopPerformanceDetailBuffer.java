package coop.util;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Bounded immutable summaries; its short queue lock is never the history writer's lock. */
final class CoopPerformanceDetailBuffer {
    static final int MAX_ROWS=32,MAX_TEXT=8192;
    private final ArrayDeque<String> pending=new ArrayDeque<>();
    private boolean closed;
    private long omitted;

    boolean offer(CoopPerformanceDiagnostics.DetailKind kind,String text){
        if(kind==null||text==null)return false;
        synchronized(this){if(closed)return false;}
        // Bound work before copying/sanitizing an untrusted exception or mod identifier.
        int length=Math.min(text.length(),MAX_TEXT);
        var row=new StringBuilder(length+80).append("Coop perf detail=").append(kind).append(' ');
        for(int i=0;i<length;i++){
            char c=text.charAt(i);
            row.append(Character.isISOControl(c)||Character.getType(c)==Character.FORMAT
                    ||c=='\u2028'||c=='\u2029'?' ':c);
        }
        if(text.length()>length)row.append(" truncated=true");
        String value=row.toString();
        synchronized(this){
            if(closed)return false;
            if(pending.size()==MAX_ROWS){pending.removeFirst();omitted++;}
            pending.addLast(value);return true;
        }
    }
    synchronized List<String> drain(){
        if(closed||pending.isEmpty()&&omitted==0)return List.of();
        var rows=new ArrayList<String>(pending.size()+1);
        if(omitted>0)rows.add("Coop perf detailOmitted="+omitted);
        rows.addAll(pending);pending.clear();omitted=0;return rows;
    }
    synchronized void close(){closed=true;pending.clear();omitted=0;}
}
