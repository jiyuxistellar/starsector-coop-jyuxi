package coop.career;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CampaignFleetAPI;

import java.util.Map;

/** Original secret-outpost dialogue choices leave one personal Skinny Diego flag. */
enum NativeOutpostBluff {
    FANCY("借迪亚哥的口信取货", "$saidSkinnyDiegoBadAndFancy"),
    ACCIDENT("以迪亚哥出了事故为由取货", "$saidSkinnyDiegoUnlucky"),
    BROTHERS("以迪亚哥和老板闹翻为由取货", "$saidSkinnyDiegoBrotherFallout");

    static final String KIND = "SECRET_OUTPOST_PERSONAL_STORY";
    static final String REF = "$rsom_ref";
    private static final String CHOICE = "PORT_OUTPOST_BLUFF.";
    private final String text, flag;

    NativeOutpostBluff(String text, String flag) {
        this.text = text;
        this.flag = flag;
    }

    CareerBoard.Choice choice() { return new CareerBoard.Choice(CHOICE + name(), text + "（1 故事点）"); }

    static NativeOutpostBluff selected(String choice) {
        for (var mode : values()) if ((CHOICE + mode.name()).equals(choice)) return mode;
        return null;
    }

    static boolean stockOption(String option) {
        return option != null && (option.startsWith("rsom_") || option.equals("COOP_RSO_RAID"));
    }

    static boolean valid(String id, String option, String payload, int quantity) {
        return quantity == 1 && payload.isEmpty() && id.matches("transport\\.[a-f0-9-]{36}\\.diego")
                && selected(CHOICE + option) != null;
    }

    static String apply(CareerTransfers.Effect effect, CampaignFleetAPI fleet) {
        var sector = Global.getSector();
        if (sector == null || fleet == null || sector.getPlayerFleet() != fleet || sector.getCharacterData() == null
                || sector.getCharacterData().getMemoryWithoutUpdate() == null) return "WAIT";
        var memory = sector.getCharacterData().getMemoryWithoutUpdate();
        var mode = valueOf(effect.item());
        memory.set("$heardAboutSkinnyDiego", true);
        memory.set(mode.flag, true);
        return memory.getBoolean("$heardAboutSkinnyDiego") && memory.getBoolean(mode.flag) ? "APPLIED" : "WAIT";
    }
}
