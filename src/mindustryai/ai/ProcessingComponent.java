package mindustryai.ai;

import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;

/**
 * 加工组件：把矿变成石墨和硅。
 *
 * 工厂按“材料就近”安放：
 * - 石墨压机贴着煤矿线放（1~2 格），煤线只要分一小段就能进料；
 * - 硅熔炉贴着沙线放，沙线分一小段，煤再看附近有没有矿线可分。
 *
 * 建筑离核心至少 3 格（核心周围留通道），产物用传送带送回核心。
 * 没有对应矿线时先不建——宁可等，也不要为了建工厂跨半个基地拉长线。
 */
public final class ProcessingComponent implements EconomyComponent {

    /** 建筑离核心至少几格。 */
    private static final int CORE_GAP = 3;
    /** 材料线离核心最多几格；再远就不算“就近”。 */
    private static final int LANE_RANGE = 30;
    /** 工厂贴着矿线放，最多离带子几格。 */
    private static final int BELT_GAP = 2;
    /** 压机预算：75 铜 + 30 铅，再加一条出料线；比熔炉先开工。 */
    private static final int PRESS_BUDGET_COPPER = 90;
    /** 熔炉预算：30 铜 + 25 铅，再加出料线和沙线。 */
    private static final int SMELTER_BUDGET_COPPER = 120;

    @Override
    public String name() {
        return "加工";
    }

    @Override
    public boolean enabled() {
        return ModSettings.PROCESSING_ENABLED;
    }

    @Override
    public boolean update(Team team, CoreBuild core) {
        if(!team.data().plans.isEmpty() || !MiningComponent.satisfied(team)){
            return false;
        }

        SimpleBrain.Box coreBox = SimpleBrain.box(core.tile.x, core.tile.y, core.block);

        // 石墨压机：贴着离核心最近的煤矿线放（预算比熔炉低，先开工）。
        if(SimpleBrain.structureBox(team, Blocks.graphitePress) == null){
            if(SimpleBrain.coreCopper(team) < PRESS_BUDGET_COPPER){
                return false;
            }
            SimpleBrain.Box lane = SimpleBrain.laneNearCore(team, Items.coal, coreBox,
                    CORE_GAP, LANE_RANGE);
            if(lane == null){
                return false;
            }
            SimpleBrain.placeStructureNear(team, lane, coreBox, Blocks.graphitePress,
                    CORE_GAP, 1, BELT_GAP);
            return !team.data().plans.isEmpty();
        }
        if(!SimpleBrain.hasInput(team, coreBox, Items.graphite)){
            SimpleBrain.connectStructures(team, Blocks.graphitePress, coreBox);
            if(!team.data().plans.isEmpty()){
                return true;
            }
            // 出料线一时接不上也先把料接上：压机先攒石墨，出料线下一轮再试。
        }
        SimpleBrain.feedStructure(team, Blocks.graphitePress, Items.coal);
        if(!team.data().plans.isEmpty()){
            return true;
        }

        // 硅熔炉：贴着离核心最近的沙线放，煤再就近分线/接新线。
        if(SimpleBrain.structureBox(team, Blocks.siliconSmelter) == null){
            if(SimpleBrain.coreCopper(team) < SMELTER_BUDGET_COPPER){
                return false;
            }
            SimpleBrain.Box lane = SimpleBrain.laneNearCore(team, Items.sand, coreBox,
                    CORE_GAP, LANE_RANGE);
            if(lane == null){
                return false;
            }
            SimpleBrain.placeStructureNear(team, lane, coreBox, Blocks.siliconSmelter,
                    CORE_GAP, 1, BELT_GAP);
            return !team.data().plans.isEmpty();
        }
        if(!SimpleBrain.hasInput(team, coreBox, Items.silicon)){
            SimpleBrain.connectStructures(team, Blocks.siliconSmelter, coreBox);
            if(!team.data().plans.isEmpty()){
                return true;
            }
        }
        for(Item item : new Item[]{Items.sand, Items.coal}){
            SimpleBrain.feedStructure(team, Blocks.siliconSmelter, item);
            if(!team.data().plans.isEmpty()){
                return true;
            }
        }
        return false;
    }
}
