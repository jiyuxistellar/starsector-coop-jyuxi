package coop.campaign;

import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.SectorEntityToken;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.impl.campaign.BaseCampaignObjectivePlugin;
import com.fs.starfarer.api.impl.campaign.ids.MemFlags;
import com.fs.starfarer.api.impl.campaign.ids.Tags;

/** Native operational flags and the original time remaining on temporary effects. */
public record CoopObjectiveCondition(int mask, long observedAt, float hacked, float reset, float disabled) {
    private static final int HACKED = 1, RESET = 2, DISABLED = 4;
    private static final String HACK = BaseCampaignObjectivePlugin.HACKED;
    private static final String RESET_FLAG = BaseCampaignObjectivePlugin.RESET;
    private static final String NON_FUNCTIONAL = MemFlags.OBJECTIVE_NON_FUNCTIONAL;

    static int flags(SectorEntityToken site, MemoryAPI memory) {
        if (memory == null) return 0;
        // A relay's comm-sniffer is personal Intel and is maintained by the native relay plugin.
        return (memory.getBoolean(HACK) && !site.hasTag(Tags.COMM_RELAY) ? HACKED : 0)
                | (memory.getBoolean(RESET_FLAG) ? RESET : 0) | (memory.getBoolean(NON_FUNCTIONAL) ? DISABLED : 0);
    }

    public static CoopObjectiveCondition capture(SectorEntityToken site, CampaignClockAPI clock) {
        var memory = site.getMemoryWithoutUpdate();
        int mask = flags(site,memory);
        return new CoopObjectiveCondition(mask,clock == null ? 0L : clock.getTimestamp(),
                duration(memory,HACK,mask,HACKED),duration(memory,RESET_FLAG,mask,RESET),
                duration(memory,NON_FUNCTIONAL,mask,DISABLED));
    }

    private static float duration(MemoryAPI memory, String key, int mask, int flag) {
        if ((mask & flag) == 0) return 0f;
        float days = memory.getExpire(key);
        return !Float.isFinite(days) || days <= 0f ? -1f : days;
    }

    public String encode() {
        return mask + "|" + observedAt + "|" + hacked + "|" + reset + "|" + disabled;
    }

    public static CoopObjectiveCondition decode(String encoded) {
        var fields = encoded.split("\\|",-1);
        if (fields.length != 5) throw new IllegalArgumentException("objective condition fields");
        var state = new CoopObjectiveCondition(Integer.parseInt(fields[0]),Long.parseLong(fields[1]),
                Float.parseFloat(fields[2]),Float.parseFloat(fields[3]),Float.parseFloat(fields[4]));
        // RC8 uses a signed Gregorian clock (cycle 206 predates the Unix epoch).
        if (state.mask < 0 || state.mask > 7 || state.observedAt == Long.MIN_VALUE || state.observedAt == Long.MAX_VALUE || !validDuration(state.hacked)
                || !validDuration(state.reset) || !validDuration(state.disabled))
            throw new IllegalArgumentException("objective condition bounds");
        return state;
    }

    private static boolean validDuration(float days) { return Float.isFinite(days) && days >= -1f && days <= 3650f; }

    public void apply(SectorEntityToken site, CampaignClockAPI clock) {
        if (site == null || !site.isAlive() || !site.hasTag(Tags.OBJECTIVE)) return;
        var memory = site.getMemoryWithoutUpdate();
        if (memory == null) return;
        float elapsed = clock == null || observedAt == 0L ? 0f : Math.max(0f,clock.getElapsedDaysSince(observedAt));
        if (!site.hasTag(Tags.COMM_RELAY)) update(memory,HACK,HACKED,hacked,elapsed);
        update(memory,RESET_FLAG,RESET,reset,elapsed);
        update(memory,NON_FUNCTIONAL,DISABLED,disabled,elapsed);
    }

    private void update(MemoryAPI memory,String key,int flag,float duration,float elapsed) {
        if ((mask & flag) == 0 || duration >= 0f && duration <= elapsed) memory.unset(key);
        else if (duration < 0f) memory.set(key,true);
        else memory.set(key,true,duration - elapsed);
    }
}
