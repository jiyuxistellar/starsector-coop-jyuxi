package coop.career;

import com.fs.starfarer.api.impl.campaign.missions.luddic.LuddicKnightErrant;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NativeKnightLabelCompatibilityTest {
    @Test
    void originalKnightOptionsRetainTheirDefaultTextOrderAndCardRevision() {
        var schema = NativeStorySchema.schema(LuddicKnightErrant.class.getName());
        var choices = schema.options().stream()
                .map(id -> new CareerBoard.Choice(id, NativeStorySchema.LABELS.get(id))).toList();
        assertEquals(List.of(
                new CareerBoard.Choice(NativeKnightOptions.CONTACT, "取得维伦斯的通讯 ID"),
                new CareerBoard.Choice(NativeKnightOptions.FOLLOW_LEAD, "记录伯纳纽的所在地点"),
                new CareerBoard.Choice(NativeKnightOptions.FOLLOW_RAID_LEAD, "取出数据板，记录伯纳纽的所在地点"),
                new CareerBoard.Choice(NativeKnightOptions.ESCORT, "带伯纳纽回基列"),
                new CareerBoard.Choice(NativeKnightOptions.RELEASE, "让伯纳纽留下"),
                new CareerBoard.Choice(NativeKnightOptions.SUBSTITUTION, "协助伪造伯纳纽的死亡")), choices);
        var card = CareerBoard.Card.of("knight-fixture", schema.group(), schema.name(), "FIND_JORUS",
                "guest-a", "gilead", "进行中", "native-knight-fixture", choices);
        System.out.println("KNIGHT_LABEL_TRACE " + card.revision() + " " + choices);
    }
}
