package coop.rewards;

import org.apache.log4j.*;
import org.apache.log4j.spi.LoggingEvent;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** Captures the real diagnostic logger without changing the observer's sink. */
public final class CoopAssetPairTrace implements AutoCloseable {
    private final String previous = System.getProperty("coop.cutAudit");
    private final Logger logger = Logger.getLogger("coop.rewards.CoopBattleAssetAudit");
    public final List<String> lines = new ArrayList<>();
    private final AppenderSkeleton appender = new AppenderSkeleton(){
        protected void append(LoggingEvent e){lines.add(e.getRenderedMessage());}
        public void close(){}
        public boolean requiresLayout(){return false;}
    };
    public CoopAssetPairTrace(boolean enabled){
        System.setProperty("coop.cutAudit", Boolean.toString(enabled));
        logger.addAppender(appender);
    }
    public String one(String... parts){
        var selected=lines.stream().filter(l->Arrays.stream(parts).allMatch(l::contains)).toList();
        assertEquals(1,selected.size(),()->"expected exactly one "+Arrays.toString(parts)+" in "+lines);
        return selected.get(0);
    }
    public static String field(String row, String key){
        return Arrays.stream(row.split(" ")).filter(y->y.startsWith(key+"=")).findFirst().orElseThrow().substring(key.length()+1);
    }
    @Override public void close(){
        logger.removeAppender(appender);
        if(previous==null)System.clearProperty("coop.cutAudit"); else System.setProperty("coop.cutAudit",previous);
    }
}
