package mindustryai.ai;

import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;

/**
 * 窑炉组件：玻璃窑炉（沙 + 铅 -> 玻璃）。
 *
 * 窑炉要 0.6 电力，所以贴着已有燃烧发电机放（1~3 格内，电直接连通），
 * 同时离核心至少 3 格。沙线、铅线优先从已有矿线分线，产物送回核心。
 *
 * 前置：有发电机（{@link PowerComponent}）、核心石墨 ≥ 30（压机产物）、
 * 铜/铅够本轮预算。
 */
public final class KilnComponent implements EconomyComponent {

    /** 窑炉造价 60 铜 + 30 石墨 + 30 铅，再加出料线和两条输入线。 */
    private static final int BUDGET_COPPER = 100;
    private static final int BUDGET_GRAPHITE = 30;
    private static final int BUDGET_LEAD = 40;
    /** 窑炉离核心至少几格。 */
    private static final int CORE_GAP = 3;

    @Override
    public String name() {
        return "窑炉";
    }

    @Override
    public boolean enabled() {
        return ModSettings.KILN_ENABLED;
    }

    @Override
    public boolean update(Team team, CoreBuild core) {
        if(!team.data().plans.isEmpty()
                || !MiningComponent.satisfied(team)
                || SimpleBrain.coreCopper(team) < BUDGET_COPPER
                || SimpleBrain.coreStock(team, Items.graphite) < BUDGET_GRAPHITE
                || SimpleBrain.coreStock(team, Items.lead) < BUDGET_LEAD){
            return false;
        }

        // 没有发电机就没有电，窑炉建了也停着。
        SimpleBrain.Box generator = SimpleBrain.structureBox(team, Blocks.combustionGenerator);
        if(generator == null){
            return false;
        }

        SimpleBrain.Box coreBox = SimpleBrain.box(core.tile.x, core.tile.y, core.block);

        // 窑炉贴着发电机放，电才连得上；同时离核心 3 格以上。
        if(SimpleBrain.structureBox(team, Blocks.kiln) == null){
            SimpleBrain.placeStructureNear(team, generator, coreBox, Blocks.kiln,
                    CORE_GAP, 1, 3);
            return !team.data().plans.isEmpty();
        }

        if(!SimpleBrain.hasInput(team, coreBox, Items.metaglass)){
            SimpleBrain.connectStructures(team, Blocks.kiln, coreBox);
            return !team.data().plans.isEmpty();
        }
        for(Item item : new Item[]{Items.sand, Items.lead}){
            SimpleBrain.feedStructure(team, Blocks.kiln, item);
            if(!team.data().plans.isEmpty()){
                return true;
            }
        }
        return false;
    }
}
