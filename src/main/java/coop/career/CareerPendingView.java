package coop.career;

import coop.rewards.CoopSharedRewardService.PendingPool;

import java.util.List;

/** One player's pending items as seen by a single Intel redraw. */
record CareerPendingView(String player, String notice, List<PendingPool> rewards,
                         List<CoopRecoveryOnly.Followup> recovery, List<CoopDwellerHullmods.Pending> specimenAnalyses,
                         List<Row> rows) {
    CareerPendingView {
        rewards = List.copyOf(rewards);
        recovery = List.copyOf(recovery);
        specimenAnalyses = List.copyOf(specimenAnalyses);
        rows = List.copyOf(rows);
    }

    record Row(CareerBoard.Card card, List<CareerBoard.Choice> choices) {
        Row {
            choices = List.copyOf(choices);
        }
    }
}
