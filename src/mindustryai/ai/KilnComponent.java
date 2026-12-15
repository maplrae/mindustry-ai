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
 * 窑炉要 0.6 电力，所以贴着已有燃烧发电机放；同时尽量靠近铅线/沙线（就近取料），
 * 并且离核心至少 3 格。电的连线范围是 6 格，所以矿线离发电机超过 4 格就不放，
 * 免得“贴着料却不通电”。
 */
public final class KilnComponent implements EconomyComponent {

    /** 窑炉造价 60 铜 + 30 石墨 + 30 铅，再加出料线和两条输入线。 */
    private static final int BUDGET_COPPER = 100;
    private static final int BUDGET_GRAPHITE = 30;
    private static final int BUDGET_LEAD = 40;
    /** 窑炉离核心至少几格。 */
    private static final int CORE_GAP = 3;
    /** 矿线离发电机最多几格（窑炉离矿线 1~2 格，电范围 6 格）。 */
    private static final int LANE_FROM_GENERATOR = 4;
    /** 窑炉贴着矿线放，最多离带子几格。 */
    private static final int BELT_GAP = 2;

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

        // 窑炉：发电机附近找铅线（铅是窑炉特有的料），找不到再找沙线。
        if(SimpleBrain.structureBox(team, Blocks.kiln) == null){
            SimpleBrain.Box lane = SimpleBrain.laneNear(team, Items.lead, generator,
                    LANE_FROM_GENERATOR);
            if(lane == null){
                lane = SimpleBrain.laneNear(team, Items.sand, generator, LANE_FROM_GENERATOR);
            }
            if(lane == null){
                return false;
            }
            SimpleBrain.placeStructureNear(team, lane, coreBox, Blocks.kiln,
                    CORE_GAP, 1, BELT_GAP);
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
