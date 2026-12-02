package coop.campaign;

import com.fs.starfarer.api.impl.campaign.abilities.BaseToggleAbility;
import com.fs.starfarer.api.ui.TooltipMakerAPI;

/**
 * Phase 33: the owner-side consent toggle for AI-ally battles. One row in
 * {@code data/campaign/abilities.csv}, one plugin, and no effect of its own — the <em>state</em> is
 * the whole feature.
 *
 * <p>What reads it: {@code CoopFleetSnapshotFactory} puts {@code isActive()} on the fleet snapshot,
 * and the engine that holds this fleet's mirror writes {@code FLEET_IGNORES_OTHER_FLEETS} from the
 * bit on every apply ({@code CoopFleetMirror.applyPlayerMirrorPosture}). That flag is the only thing
 * vanilla's {@code FleetInteractionDialogPluginImpl.pullInNearbyFleets} consults, so clearing it is
 * what makes the mirror joinable and setting it is what keeps the mirror out of fights the way every
 * shipped session before 0.1.4 did.
 *
 * <p><b>Nothing is replicated by the ability system.</b> {@code CoopAbilityArbiter} lists the id as
 * local, so activating it never sends an {@code ABILITY_ACTIVATE} and the partner's engine never
 * toggles its own copy: each player's toggle governs their own fleet and nobody else's. The state
 * persists the way any ability's does, in the save with the fleet.
 *
 * <p>Default off. A player who never opens the ability bar keeps the pre-0.1.4 behaviour exactly.
 */
public class CoopAllyToggleAbility extends BaseToggleAbility {

    /**
     * The ability id, matching the {@code abilities.csv} row. A compile-time constant so the readers
     * in {@code coop.fleet} and {@code CoopAbilityArbiter} inline it and never load this class —
     * which extends an engine class whose static initializer touches {@code Global}.
     */
    public static final String ABILITY_ID = "coop_ally";

    @Override
    protected void activateImpl() {
        // No effect. The toggle's state is read off the fleet by CoopFleetSnapshotFactory.
    }

    @Override
    protected void applyEffect(float amount, float level) {
        // As above: nothing to apply, per frame or otherwise.
    }

    @Override
    protected void deactivateImpl() {
        // As above.
    }

    @Override
    protected void cleanupImpl() {
        // As above.
    }

    @Override
    public boolean hasTooltip() {
        return true;
    }

    @Override
    public void createTooltip(TooltipMakerAPI tooltip, boolean expanded) {
        tooltip.addTitle("协同作战");
        tooltip.addPara("启用后，联机伙伴发起战斗时，你的舰队可能作为盟友加入。舰船由舰队 AI 操作；你无法直接下达命令或命令舰队撤退。", 10f);
        tooltip.addPara("战斗中的伤害和损失都是真实的。与你的伙伴并肩作战时被摧毁的舰船会从你的舰队中永久移除，无法恢复。", 10f);
        tooltip.addPara("战利品由你的伙伴获得，包括打捞物、信用点、回收舰体和经验。", 10f);
        tooltip.addPara("你的舰队只会加入针对其本来就敌对的势力的战斗。伙伴攻击中立舰队时，属于对方自己的战斗。", 10f);
        tooltip.addPara("关闭后，你的舰队不会被拉入伙伴的战斗。", 10f);
    }
}
