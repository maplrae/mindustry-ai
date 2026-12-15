package mindustryai.ai;

import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;

/**
 * 发电组件：燃烧发电机 + 煤线。
 *
 * 发电机离核心至少 3 格（核心周围留通道），煤优先从已有煤矿线分线
 * （在传送带格上直接建路由器），分不出来再开新矿线。
 *
 * 只造发电机本身：现在还没有吃电的建筑（窑炉是第一个），
 * 建好后窑炉会贴着发电机放，电直接连通。
 */
public final class PowerComponent implements EconomyComponent {

    /** 先造几台。一台 1 电力，够一台窑炉（0.6）用。 */
    private static final int GENERATORS = 2;
    /** 发电机离核心至少几格。 */
    private static final int CORE_GAP = 3;
    /** 预算门槛：核心铜/铅不够就先攒，别把挖矿的钱花掉。 */
    private static final int BUDGET_COPPER = 100;
    private static final int BUDGET_LEAD = 30;

    @Override
    public String name() {
        return "发电";
    }

    @Override
    public boolean enabled() {
        return ModSettings.POWER_ENABLED;
    }

    @Override
    public boolean update(Team team, CoreBuild core) {
        if(!team.data().plans.isEmpty()
                || !MiningComponent.satisfied(team)
                || SimpleBrain.coreCopper(team) < BUDGET_COPPER
                || SimpleBrain.coreStock(team, Items.lead) < BUDGET_LEAD){
            return false;
        }

        SimpleBrain.Box coreBox = SimpleBrain.box(core.tile.x, core.tile.y, core.block);

        if(SimpleBrain.countStructures(team, Blocks.combustionGenerator) < GENERATORS){
            SimpleBrain.placeStructureAway(team, coreBox, Blocks.combustionGenerator,
                    CORE_GAP, CORE_GAP, 8);
            return !team.data().plans.isEmpty();
        }

        SimpleBrain.feedStructure(team, Blocks.combustionGenerator, Items.coal);
        return !team.data().plans.isEmpty();
    }
}
