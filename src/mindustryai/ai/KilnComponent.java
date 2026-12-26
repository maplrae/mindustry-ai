package mindustryai.ai;

import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.type.Item;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;
import mindustryai.schedule.BuildState;
import mindustryai.schedule.ComponentPriority;

/**
 * 窑炉组件：玻璃窑炉（沙 + 铅 -> 玻璃）。
 *
 * 窑炉要 0.6 电力，所以贴着已有燃烧发电机放；同时尽量靠近铅线/沙线（就近取料），
 * 并且离核心至少 3 格。电的连线范围是 6 格，所以矿线离发电机超过 4 格就不放，
 * 免得“贴着料却不通电”。
 */
public final class KilnComponent implements EconomyComponent {

    /** 窑炉造价 60 铜 + 30 石墨 + 30 铅，再加出料线和两条输入线。 */
    private static final int BUDGET_COPPER = 90;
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
    public ComponentPriority.Kind kind() {
        return ComponentPriority.Kind.ADVANCED;
    }

    @Override
    public boolean enabled() {
        return ModSettings.buildComponentEnabled(mindustryai.schedule.BuildPreset.ComponentId.ADVANCED_PROCESSING);
    }

    @Override
    public BuildState update(Team team, CoreBuild core) {
        // 工单 08：不再自己判"队列非空就整轮让位"——能不能开新批次由管线的
        // 焦点批次闸门（FocusBatch.mayQueue）统一决定；这里只管自己的前置条件。
        if(!MiningComponent.satisfied(team)
                || !SimpleBrain.canAfford(team, BUDGET_COPPER)
                // 保留一倍安全库存：压机石墨刚攒到 30 就被窑炉一次花光，石墨会长期归零。
                || SimpleBrain.coreStock(team, Items.graphite) < BUDGET_GRAPHITE * 2
                || SimpleBrain.coreStock(team, Items.lead) < BUDGET_LEAD){
            return BuildState.IDLE;
        }

        // 没有发电机就没有电，窑炉建了也停着。
        SimpleBrain.Box generator = SimpleBrain.structureBox(team, Blocks.combustionGenerator);
        if(generator == null){
            return BuildState.IDLE;
        }

        SimpleBrain.Box coreBox = SimpleBrain.box(core.tile.x, core.tile.y, core.block);
        // QUEUED 只看**自己本轮新排的计划数**（spec:103）；"队列非空"可能是别的组件排的。
        int before = team.data().plans.size;

        // 窑炉必须贴着发电机才通电；同时要贴着沙线和铅线，
        // 只贴发电机但离料线 10 格开外，建好了也是空转。
        if(SimpleBrain.structureBox(team, Blocks.kiln) == null){
            SimpleBrain.placePoweredStructure(team, Blocks.kiln, coreBox, CORE_GAP,
                    Items.sand, Items.lead);
            return team.data().plans.size > before ? BuildState.QUEUED : BuildState.IDLE;
        }

        if(!SimpleBrain.hasInput(team, coreBox, Items.metaglass)){
            SimpleBrain.connectStructures(team, Blocks.kiln, coreBox);
            return team.data().plans.size > before ? BuildState.QUEUED : BuildState.IDLE;
        }
        for(Item item : new Item[]{Items.sand, Items.lead}){
            SimpleBrain.feedStructure(team, Blocks.kiln, item);
            if(team.data().plans.size > before){
                return BuildState.QUEUED;
            }
        }
        return BuildState.IDLE;
    }
}
