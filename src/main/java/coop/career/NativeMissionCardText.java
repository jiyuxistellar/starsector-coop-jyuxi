package coop.career;

import java.util.List;

/** Formats stable card details and revision inputs shared with saved boards and remote players. */
final class NativeMissionCardText {
    private NativeMissionCardText() { }

    static String detail(String original, String... notes) {
        var result = new StringBuilder(original);
        for (String note : notes) {
            if (!note.isEmpty()) result.append(" · ").append(note);
        }
        return result.toString();
    }

    static CareerBoard.Card appendArchiveNote(CareerBoard.Card row, String note) {
        return note.isEmpty() ? row : reviseArchive(row, note, row.choices());
    }

    /** Each visible change uses the previous revision as its identity, including changes to options alone. */
    static CareerBoard.Card reviseArchive(CareerBoard.Card row, String note, List<CareerBoard.Choice> choices) {
        return CareerBoard.Card.of(row.id(), row.group(), row.title(), detail(row.detail(), note),
                row.owner(), row.target(), row.state(), row.revision(), choices);
    }

    static String custody(ResearchCustody.Entry entry, String delivery, String surrender) {
        if (!surrender.isEmpty()) return surrender;
        if (entry.deliveryPending()) return "已提交交付，等待原生结果核对";
        boolean telemetry = CoopAcademyProbe.REPORT.equals(delivery);
        return switch (entry.state()) {
            case "UNKNOWN" -> telemetry ? "旧档遥测来源待核对" : "旧档持有记录待核对";
            case "ESCROW" -> "任务托管，交付权属于 " + entry.executor();
            case "DELIVERED" -> "已交付";
            case "FAILED" -> "原生任务已失败，交付权已结束";
            default -> (telemetry ? "遥测记录者 " : "任务持有人 ") + entry.holder();
        };
    }

    static String version(String row, String click, ResearchCustody.Entry entry, String academy,
                          String contract, String dialog) {
        String base = row + ":" + click + ":" + (entry == null ? 0 : entry.version()) + ":" + academy;
        if (!contract.isEmpty()) base += ":" + contract;
        if (!dialog.isEmpty()) base += ":" + dialog;
        return base;
    }
}
