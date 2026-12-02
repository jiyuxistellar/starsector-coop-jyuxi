package coop.career;

import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NativeMissionCardTextTest {
    private ResearchCustody.Entry entry(String state, boolean pending) {
        return new ResearchCustody.Entry("TRAVEL", "甲", "乙", state, 7, 0, pending);
    }

    @Test void handoffAndLegacyTelemetryUseTheRightPlayerAndWording() {
        assertEquals("旧档遥测来源待核对", NativeMissionCardText.custody(entry("UNKNOWN", false), CoopAcademyProbe.REPORT, ""));
        assertEquals("旧档持有记录待核对", NativeMissionCardText.custody(entry("UNKNOWN", false), "", ""));
        assertEquals("任务托管，交付权属于 乙", NativeMissionCardText.custody(entry("ESCROW", false), "", ""));
        assertEquals("遥测记录者 甲", NativeMissionCardText.custody(entry("HELD", false), CoopAcademyProbe.REPORT, ""));
    }

    @Test void surrenderReceiptTakesPriorityOverAPendingDelivery() {
        var pending = entry("HELD", true);
        assertEquals("佣兵回执", NativeMissionCardText.custody(pending, "", "佣兵回执"));
        assertEquals("已提交交付，等待原生结果核对", NativeMissionCardText.custody(pending, "", ""));
        assertEquals("已交付", NativeMissionCardText.custody(entry("DELIVERED", false), "", ""));
        assertEquals("原生任务已失败，交付权已结束", NativeMissionCardText.custody(entry("FAILED", false), "", ""));
    }

    @Test void renderedCardPreservesWireRevisionAndOrderedNonemptyNotes() {
        String detail = NativeMissionCardText.detail("归档", "巡逻", "", "托管", "终章", "", "运费");
        var opts = List.of(new CareerBoard.Choice("TAKE", "接手此任务"));
        var expected = CareerBoard.Card.of("id", 2, "学院", "归档 · 巡逻 · 托管 · 终章 · 运费", "", "", "ACTIVE",
                "row:click:7:baird:receipt:dialog", opts);
        String version = NativeMissionCardText.version("row", "click", entry("HELD", false), "baird", "receipt", "dialog");
        assertEquals(expected, CareerBoard.Card.of("id", 2, "学院", detail, "", "", "ACTIVE", version, opts));
        assertEquals("row:0:0:", NativeMissionCardText.version("row", "0", null, "", "", ""));
        assertEquals("row:0:0::dialog", NativeMissionCardText.version("row", "0", null, "", "", "dialog"));
        assertEquals("原始描述", NativeMissionCardText.detail("原始描述", "", ""));
    }

    @Test void archiveUpdatesChainTheSavedRevisionAndCanRemoveAChoiceWithoutChangingItsText() {
        var choices = List.of(new CareerBoard.Choice("TAKE", "接手"));
        var original = CareerBoard.Card.of("id", 2, "学院", "贵宾", "guest", "market", "已结束", "old-save", choices);
        assertSame(original, NativeMissionCardText.appendArchiveNote(original, ""));
        var freight = NativeMissionCardText.appendArchiveNote(original, "运费");
        var expected = CareerBoard.Card.of("id", 2, "学院", "贵宾 · 运费", "guest", "market", "已结束", original.revision(), choices);
        assertEquals(expected.wire(), freight.wire());
        var cleared = NativeMissionCardText.reviseArchive(freight, "", List.of());
        assertEquals(CareerBoard.Card.of("id", 2, "学院", "贵宾 · 运费", "guest", "market", "已结束", expected.revision(), List.of()), cleared);
        assertEquals(choices, original.choices());
    }
}
