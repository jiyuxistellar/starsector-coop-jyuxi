package coop.launcher;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/**
 * The model behind the host's <b>Campaign</b> drop-down and the one line of advice under both
 * cards. No Swing in here on purpose: what the player is told about which save to load is the part
 * worth testing, and a window is a bad place to test it from.
 *
 * <p><b>The drop-down.</b> "新建战役" is always first, because a first-time host has nothing
 * else. After it comes one entry per campaign this player has a save for, newest campaign first,
 * each naming that campaign's newest surviving save. A campaign this player has only ever been the
 * guest in is left out: hosting it would put the wrong side in charge of the world.
 *
 * <p><b>The advice line.</b> The launcher cannot load a save for anybody - the game's own menu does
 * that - so the whole job here is to name the right slot precisely enough that it cannot be
 * confused with the one next to it: character, level, save time, folder. When there is no save for
 * the campaign the answer is the other half of the co-op start, which is a new game on the shared
 * seed.
 */
public final class CoopCampaignPicker {

    /** What the picker calls a brand new campaign. Its campaign id is {@code ""}. */
    public static final String NEW_CAMPAIGN_ID = "";

    private CoopCampaignPicker() {
    }

    /**
     * One line of the drop-down.
     *
     * @param campaignId {@code ""} for the new-campaign entry
     * @param label      what the drop-down shows
     * @param folderName the save folder this entry loads, {@code ""} for a new campaign
     * @param seedString the seed that sector came from: the host's draft seed on the new-campaign
     *                   entry, and the seed the mod recorded in the save index on a saved campaign.
     *                   {@code ""} on a row written before the mod recorded seeds, which is the one
     *                   case the launcher must not overwrite the seed box for.
     * @param sectorSize the size that sector was generated at, and {@code ""} on a row that does
     *                   not record it. Same rule as the seed: never recorded means never overwrite.
     * @param sectorAge  the star age that sector was generated at, same rule
     */
    public record Entry(String campaignId, String label, String folderName, String seedString,
                        String sectorSize, String sectorAge) {

        public Entry {
            campaignId = text(campaignId);
            label = text(label);
            folderName = text(folderName);
            seedString = text(seedString);
            sectorSize = text(sectorSize);
            sectorAge = text(sectorAge);
        }

        public boolean newCampaign() {
            return campaignId.isEmpty();
        }

        /** {@link javax.swing.JComboBox} renders its items with this. */
        @Override
        public String toString() {
            return label;
        }
    }

    /**
     * The drop-down contents for a host: the new-campaign entry, then one entry per campaign with a
     * save on this machine.
     *
     * @param seed  the seed in the host's field; shown on the new-campaign entry so the two players
     *              can check they match before either of them presses anything
     */
    public static List<Entry> entries(String seed, CoopSaveIndexReader.Index index, ZoneId zone) {
        List<Entry> entries = new ArrayList<>();
        entries.add(newCampaignEntry(seed));
        if (index != null && index.ok()) {
            for (CoopSaveIndexReader.Save save : index.newestPerHostCampaign()) {
                entries.add(new Entry(save.campaignId(), save.label(zone), save.saveDirName(),
                        save.seedString(), save.sectorSize(), save.sectorAge()));
            }
        }
        return List.copyOf(entries);
    }

    /**
     * The first line of the drop-down on its own, for a seed that changed under it. It carries no
     * world settings: a new campaign's size and age are whatever the host's drop-downs say, and the
     * drop-downs are the draft.
     */
    public static Entry newCampaignEntry(String seed) {
        String trimmed = text(seed);
        return new Entry(NEW_CAMPAIGN_ID,
                trimmed.isEmpty() ? "新建战役" : "新建战役（种子 " + trimmed + "）", "",
                trimmed, "", "");
    }

    /**
     * True when the seed, sector size and star age fields still mean anything. They are new-game
     * settings: a save already has its sector, and letting somebody edit them next to a loaded
     * campaign says they can change it.
     */
    public static boolean worldControlsEnabled(Entry selected) {
        return selected == null || selected.newCampaign();
    }

    /**
     * What the seed box should hold once the picker has moved to {@code selected}.
     *
     * <p>The seed is not decoration. It travels in the invite, the partner's game generates its
     * whole sector from it, and the mod rebinds its runtime RNG off it - so a saved campaign shown
     * next to the seed of some unrelated new game is an invite that quietly builds the wrong world
     * on the other machine. Picking a saved campaign therefore puts that campaign's own seed in the
     * box, and going back to New restores whatever the host had drafted before.
     *
     * @param draftSeed   the seed the host last typed or generated for a new campaign
     * @param currentSeed what is in the box now, which is the answer whenever there is nothing
     *                    better: a save row written before the mod recorded seeds has none, and
     *                    blanking the box there would take a working invite away from a host who
     *                    knows their own seed
     */
    public static String seedAfterPick(Entry selected, String draftSeed, String currentSeed) {
        return afterPick(selected, Entry::seedString, draftSeed, currentSeed);
    }

    /**
     * What the Sector size drop-down should hold once the picker has moved to {@code selected}. Same
     * argument as the seed, and the same fallback: a row that does not record its size leaves the
     * drop-down where it was, because a wrong size in the invite builds the wrong sector on the
     * partner's machine just as surely as a wrong seed does.
     */
    public static String sectorSizeAfterPick(Entry selected, String draftSize, String currentSize) {
        return afterPick(selected, Entry::sectorSize, draftSize, currentSize);
    }

    /** What the Star age drop-down should hold once the picker has moved to {@code selected}. */
    public static String sectorAgeAfterPick(Entry selected, String draftAge, String currentAge) {
        return afterPick(selected, Entry::sectorAge, draftAge, currentAge);
    }

    /**
     * The one rule all three controls follow: the saved campaign's own value wins, New restores the
     * draft, and anything unrecorded leaves the control alone.
     *
     * @param recorded what to read off a saved entry; New is never asked, because a new campaign's
     *                 settings are the draft by definition
     */
    private static String afterPick(Entry selected, Function<Entry, String> recorded, String draft,
                                    String current) {
        if (selected == null || selected.newCampaign()) {
            String drafted = text(draft);
            return drafted.isEmpty() ? text(current) : drafted;
        }
        String saved = text(recorded.apply(selected));
        return saved.isEmpty() ? text(current) : saved;
    }

    /** The folder line under the picker, or {@code ""} when a new campaign is selected. */
    public static String folderLine(Entry selected) {
        if (selected == null || selected.newCampaign()) {
            return "";
        }
        return "存档目录：" + selected.folderName();
    }

    /**
     * The single line of advice for a campaign id: which save to load, or that there is none and a
     * new game is the way in.
     *
     * @param campaignId the campaign the invite or the picker names; {@code ""} for a new campaign
     */
    public static String hint(String campaignId, CoopSaveIndexReader.Index index, ZoneId zone) {
        String wanted = text(campaignId);
        if (wanted.isEmpty()) {
            return "请使用上方的种子开始新游戏。";
        }
        if (index == null) {
            return noSave();
        }
        switch (index.status()) {
            case ABSENT:
                return "本机尚未记录联机存档。请使用上方的种子开始新游戏。";
            case UNREADABLE:
                return "联机存档列表（" + CoopSaveIndexReader.INDEX_DISPLAY_PATH
                        + "）无法读取，启动器无法识别存档：" + index.problem() + "。仍然可以继续启动。";
            case TOO_NEW:
                return "联机存档列表（" + CoopSaveIndexReader.INDEX_DISPLAY_PATH
                        + "）由较新版本的模组写入，当前启动器无法识别存档：" + index.problem()
                        + "。仍然可以继续启动。";
            case OK:
            default:
                break;
        }
        CoopSaveIndexReader.Save save = index.newestFor(wanted);
        if (save == null) {
            return noSave();
        }
        String line = "加载存档“" + save.characterName() + "”，等级 " + save.level()
                + "，保存时间 " + save.savedLocal(zone) + "（目录：" + save.saveDirName() + "）。";
        boolean noSeed = save.seedString().isEmpty();
        boolean noWorld = !save.hasWorldSettings();
        if (noSeed && noWorld) {
            line += " 此存档没有记录创建时使用的种子、星区大小和恒星年龄，因此上方三个设置都不代表此战役。"
                    + "联机伙伴必须加载自己电脑上对应的存档，不能直接新建战役。";
        } else if (noSeed) {
            line += " 此存档没有记录种子，因此上方种子并非此战役的种子。"
                    + "联机伙伴必须加载自己电脑上对应的存档，不能直接新建战役。";
        } else if (noWorld) {
            line += " 此存档没有记录创建时的星区大小和恒星年龄，因此上方两项仍是当前草稿值，种子才属于此战役。";
        }
        return line;
    }

    private static String noSave() {
        return "本机没有此战役的联机存档。请使用上方的种子开始新游戏。";
    }

    /**
     * The entry in {@code entries} for {@code campaignId}, or the new-campaign entry when there is
     * none. Used to keep the player's pick across a refresh, and to fall back gracefully when the
     * campaign they had picked has just had its last save pruned.
     */
    public static Entry select(List<Entry> entries, String campaignId) {
        String wanted = text(campaignId);
        for (Entry entry : entries) {
            if (entry.campaignId().equals(wanted)) {
                return entry;
            }
        }
        return entries.isEmpty() ? newCampaignEntry("") : entries.get(0);
    }

    /**
     * Why a campaign id cannot travel in an invite, or {@code null} when it can. Kept next to the
     * picker because both ends of the wire have to agree on it; {@link CoopInvite} calls this.
     */
    static String campaignIdProblem(String campaignId) {
        String trimmed = text(campaignId);
        if (trimmed.isEmpty()) {
            return null;
        }
        if (trimmed.length() > 128) {
            return "当前值长度为 " + trimmed.length() + " 个字符，而战役 ID 必须是 UUID 格式";
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char character = trimmed.charAt(i);
            boolean allowed = (character >= 'a' && character <= 'z')
                    || (character >= 'A' && character <= 'Z')
                    || (character >= '0' && character <= '9')
                    || character == '-' || character == '_' || character == '.';
            if (!allowed) {
                return "\\\"" + character + "\\\" 不是战役 ID 允许使用的字符";
            }
        }
        return null;
    }

    private static String text(String value) {
        return value == null ? "" : value.trim();
    }
}
