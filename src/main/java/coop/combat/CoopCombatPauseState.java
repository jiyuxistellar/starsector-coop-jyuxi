package coop.combat;

import java.util.HashMap;
import java.util.Map;

/** One battle's reliable, authority-ordered pause toggles. Campaign pause is separate. */
final class CoopCombatPauseState {
    private final Map<String,Long> requests=new HashMap<>();
    private boolean paused,known;
    private long revision;
    boolean paused(){return paused;}
    boolean known(){return known;}
    boolean set(boolean value){if(known&&paused==value)return false;if(paused!=value)revision++;paused=value;known=true;return true;}
    long revision(){return revision;}
    boolean toggle(String actor,long sequence){
        if(sequence<0||sequence<=requests.getOrDefault(actor,-1L))return false;
        requests.put(actor,sequence);known=true;paused=!paused;revision++;return true;
    }
    boolean accept(long version,boolean value){
        if(version<0||known&&version<=revision)return false;
        revision=version;paused=value;known=true;return true;
    }
}
