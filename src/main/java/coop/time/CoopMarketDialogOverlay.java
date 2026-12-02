package coop.time;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
/** An overlay keeps the initialized market's transient rule memory alive until it resumes. */
public interface CoopMarketDialogOverlay {
    InteractionDialogPlugin marketDialogDelegate();
}
