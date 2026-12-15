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
 * 只管加工建筑本身和输入/出料：
 * - 石墨压机：铜/煤 -> 石墨，接煤线，产物送回核心；
 * - 硅熔炉：沙 + 煤 -> 硅，接沙线/煤线，产物送回核心。
 *
 * 加工建筑离核心至少 3 格（核心周围留通道），所以必须接一条出料线；
 * 输入线优先从已有矿线分线（传送带上建路由器），没有再开新矿线。
 */
public final class ProcessingComponent implements EconomyComponent {

    /** 建筑离核心至少几格。 */
    private static final int CORE_GAP = 3;
    /** 预算门槛：压机 75 铜 + 30 铅，熔炉 30 铜 + 25 铅，再加出料线。 */
    private static final int BUDGET_COPPER = 120;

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
        if(!team.data().plans.isEmpty()
                || !SimpleBrain.hasOreNearCore(team, Items.coal)
                || !MiningComponent.satisfied(team)
                || SimpleBrain.coreCopper(team) < BUDGET_COPPER){
            return false;
        }

        SimpleBrain.Box coreBox = SimpleBrain.box(core.tile.x, core.tile.y, core.block);

        // 石墨压机：离核心 3 格以上，产物用传送带送回核心。
        if(SimpleBrain.structureBox(team, Blocks.graphitePress) == null){
            SimpleBrain.placeStructureAway(team, coreBox, Blocks.graphitePress,
                    CORE_GAP, CORE_GAP, 8);
            return !team.data().plans.isEmpty();
        }
        if(!SimpleBrain.hasInput(team, coreBox, Items.graphite)){
            SimpleBrain.connectStructures(team, Blocks.graphitePress, coreBox);
            return !team.data().plans.isEmpty();
        }
        SimpleBrain.feedStructure(team, Blocks.graphitePress, Items.coal);
        if(!team.data().plans.isEmpty()){
            return true;
        }

        // 硅熔炉：沙 + 煤，同样离核心 3 格以上。
        if(SimpleBrain.structureBox(team, Blocks.siliconSmelter) == null){
            SimpleBrain.placeStructureAway(team, coreBox, Blocks.siliconSmelter,
                    CORE_GAP, CORE_GAP, 8);
            return !team.data().plans.isEmpty();
        }
        if(!SimpleBrain.hasInput(team, coreBox, Items.silicon)){
            SimpleBrain.connectStructures(team, Blocks.siliconSmelter, coreBox);
            return !team.data().plans.isEmpty();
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
