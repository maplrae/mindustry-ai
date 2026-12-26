package mindustryai.ai;

import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;
import mindustryai.schedule.BuildState;
import mindustryai.schedule.ComponentPriority;

/**
 * 发电组件：燃烧发电机 + 煤线。
 *
 * 发电机贴着已有煤矿线放（1~2 格），并且离核心至少 3 格（核心周围留通道），
 * 接煤只从煤矿线分线（在传送带格上建路由器），**不开新矿线**——
 * 发电机 25 铜只是小钱，但为它单独拉一条几十格的煤线会把挖矿预算吃光。
 */
public final class PowerComponent implements EconomyComponent {

    /** 先造几台。一台 1 电力，够一台窑炉（0.6）用。 */
    private static final int GENERATORS = 2;
    /** 发电机离核心至少几格。 */
    private static final int CORE_GAP = 3;
    /** 发电机贴着煤矿线放，最多离带子几格。 */
    private static final int BELT_GAP = 2;
    /** 煤矿线离核心最多几格；再远就等（电池线通常就在核心附近）。 */
    private static final int LANE_RANGE = 10;
    /** 预算门槛：核心铜/铅不够就先攒，别把挖矿的钱花掉。 */
    private static final int BUDGET_COPPER = 70;
    private static final int BUDGET_LEAD = 30;

    @Override
    public String name() {
        return "发电";
    }

    @Override
    public ComponentPriority.Kind kind() {
        return ComponentPriority.Kind.POWER;
    }

    @Override
    public boolean enabled() {
        return ModSettings.buildComponentEnabled(mindustryai.schedule.BuildPreset.ComponentId.POWER);
    }

    @Override
    public BuildState update(Team team, CoreBuild core) {
        SimpleBrain.Box coreBox = SimpleBrain.box(core.tile.x, core.tile.y, core.block);

        // 发电机已经建好但缺煤时，分线只花几铜（路由器 + 支线），
        // 不能被“建设预算 / 挖矿队列”挡在门外；一台一台建好就马上接煤，
        // 不能等两台都建完（等的时候别的组件可能先在矿线上放路由器，把分线位置占掉）。
        // 工单 08：这里的"队列非空"只用来避免和别人的工地抢同一段带子，
        // 是否开新批次由管线的焦点批次闸门统一决定。
        if(SimpleBrain.countStructures(team, Blocks.combustionGenerator) > 0){
            SimpleBrain.Box target = SimpleBrain.structureMissingInput(team,
                    Blocks.combustionGenerator, Items.coal);
            if(target != null && SimpleBrain.branchFromBelt(team, Items.coal, target)){
                return BuildState.QUEUED;
            }
        }

        // 工单 08：不再自己判"队列非空就整轮让位"——能不能开新批次由管线的
        // 焦点批次闸门（FocusBatch.mayQueue）统一决定；这里只管自己的前置条件。
        if(!MiningComponent.satisfied(team)
                || !SimpleBrain.canAfford(team, BUDGET_COPPER)
                || SimpleBrain.coreStock(team, Items.lead) < BUDGET_LEAD){
            return BuildState.IDLE;
        }

        // QUEUED 只看**自己本轮新排的计划数**（spec:103）；"队列非空"可能是别的组件排的。
        int roundStart = team.data().plans.size;
        if(SimpleBrain.countStructures(team, Blocks.combustionGenerator) < GENERATORS){
            // 优先放在煤矿线格子的正旁边：以后把那一格矿线换成路由器就能直接供煤，
            // 不用再拉支线，也不会被别的带子/建筑围死。
            for(SimpleBrain.Box laneBox : SimpleBrain.lanesNearCore(team, Items.coal, coreBox,
                    0, LANE_RANGE, 12)){
                if(SimpleBrain.placeGeneratorTouchingLane(team, laneBox, coreBox, CORE_GAP)){
                    return BuildState.QUEUED;
                }
            }
            // 贴着矿线放不下时退而求其次：矿线附近 2 格内找位置。
            // 矿线本身可以紧贴核心（煤矿离核心近时矿线只有 1~2 格）；
            // “离核心至少 3 格”约束的是建筑位置，由 placeStructureNear 的 avoid 检查负责。
            // 这里如果也按 CORE_GAP 过滤矿线，煤线就在核心边上的地图会一台发电机都放不下。
            SimpleBrain.Box lane = SimpleBrain.laneNearCore(team, Items.coal, coreBox,
                    0, LANE_RANGE);
            if(lane == null){
                return BuildState.IDLE;
            }
            // 第二台发电机优先贴着第一台（或它在建的 1x1）：贴在一起后电网直接连通，
            // 也不会为了放第二台去挑一条离煤线很近却和第一台隔开的位置。
            SimpleBrain.Box existing = SimpleBrain.structureBox(team, Blocks.combustionGenerator);
            if(existing != null){
                SimpleBrain.placeStructureNear(team, existing, coreBox, Blocks.combustionGenerator,
                        CORE_GAP, 1, 2);
                if(team.data().plans.size > roundStart){
                    return BuildState.QUEUED;
                }
            }
            SimpleBrain.placeStructureNear(team, lane, coreBox, Blocks.combustionGenerator,
                    CORE_GAP, 1, BELT_GAP);
            return team.data().plans.size > roundStart ? BuildState.QUEUED : BuildState.IDLE;
        }

        return BuildState.IDLE;
    }
}
