package coop.net;

import coop.util.CoopPerformanceDiagnostics;
import java.util.*;

/** Same FIFO semantics; primitive metadata avoids per-packet timestamp wrappers. Caller holds transport lock. */
final class CoopUdpDiagnosticQueue extends AbstractQueue<String> {
    private final ArrayDeque<String> values=new ArrayDeque<>();
    private long[] times=new long[64];private int[] sizes=new int[64];private int head,count;
    long bytes,peakBytes,oldestObservedNs;
    @Override public boolean offer(String value){
        Objects.requireNonNull(value);values.add(value);
        if(CoopPerformanceDiagnostics.enabled()){
            if(count==times.length){long[] t=new long[count*2];int[] s=new int[count*2];for(int i=0;i<count;i++){int n=(head+i)%count;t[i]=times[n];s[i]=sizes[n];}times=t;sizes=s;head=0;}
            int pos=(head+count)%times.length;times[pos]=System.nanoTime();sizes[pos]=CoopMessages.utf8Length(value);count++;bytes+=sizes[pos];peakBytes=Math.max(peakBytes,bytes);
        }return true;
    }
    @Override public String poll(){String value=values.poll();if(value!=null&&CoopPerformanceDiagnostics.enabled()){
        oldestObservedNs=Math.max(oldestObservedNs,Math.max(0,System.nanoTime()-times[head]));bytes-=sizes[head];head=(head+1)%times.length;count--;
    }return value;}
    @Override public String peek(){return values.peek();}
    @Override public int size(){return values.size();}
    @Override public Iterator<String> iterator(){return Collections.unmodifiableCollection(values).iterator();}
    @Override public void clear(){values.clear();bytes=0;head=count=0;}
    long oldestNs(){return count==0?oldestObservedNs:Math.max(oldestObservedNs,Math.max(0,System.nanoTime()-times[head]));}
    void sampled(){peakBytes=bytes;oldestObservedNs=0;}
}
