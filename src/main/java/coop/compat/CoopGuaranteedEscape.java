package coop.compat;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.*;
import com.fs.starfarer.api.impl.campaign.FleetEncounterContext;
import com.fs.starfarer.api.impl.campaign.FleetInteractionDialogPluginImpl.OptionId;
import coop.util.CoopLog;

/** Session-scoped escape; native disengagement still performs encounter cleanup. */
final class CoopGuaranteedEscape {
    static void dispatch(InteractionDialogPlugin plugin,String text,Object option,boolean enabled) {
        Object next=option;
        if(enabled&&(option==OptionId.ATTEMPT_TO_DISENGAGE||option==OptionId.DISENGAGE)
                &&plugin.getContext() instanceof FleetEncounterContext context
                &&context.getBattle()!=null&&Global.getSector()!=null&&Global.getSector().getPlayerFleet()!=null) {
            // DISENGAGE checks this public flag before enemy pursuit/harassment.
            // CLEAN_DISENGAGE is a story-point option and is not used here.
            context.getDataFor(Global.getSector().getPlayerFleet()).setDidEnoughToDisengage(true);
            next=OptionId.DISENGAGE;
            CoopLog.info(CoopGuaranteedEscape.class,"Coop campaign escape guaranteed; native disengagement path selected");
        }
        plugin.optionSelected(text,next);
    }
}
