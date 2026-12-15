package mindustryai.ai;

import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;
import mindustryai.act.BeltLedger;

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
            SimpleBrain.Box lane = coalLaneNearCore(team, coreBox);
            if(lane == null){
                return false;
            }
            SimpleBrain.placeStructureNear(team, lane, coreBox, Blocks.combustionGenerator,
                    CORE_GAP, 1, BELT_GAP);
            return !team.data().plans.isEmpty();
        }

        // 供煤：只从煤矿线分线，不开新矿线。
        SimpleBrain.Box target = SimpleBrain.structureMissingInput(team,
                Blocks.combustionGenerator, Items.coal);
        if(target != null){
            SimpleBrain.branchFromBelt(team, Items.coal, target);
        }
        return !team.data().plans.isEmpty();
    }

    /**
     * 离核心 3~10 格、运煤的传送带里挑一个离核心最近的格子。
     *
     * 发电机贴着它放，分线支线就很短（1~2 格），不用为发电机重开一条煤线。
     */
    private static SimpleBrain.Box coalLaneNearCore(Team team, SimpleBrain.Box coreBox) {
        SimpleBrain.Box best = null;
        int bestDistance = Integer.MAX_VALUE;

        for(Building building : team.data().buildings){
            if(building.team != team || building.block != Blocks.conveyor){
                continue;
            }
            if(BeltLedger.itemAt(team, building.tile.x, building.tile.y) != Items.coal){
                continue;
            }

            int distance = distanceTo(building.tile.x, building.tile.y, coreBox);
            if(distance < CORE_GAP || distance > 10 || distance >= bestDistance){
                continue;
            }
            bestDistance = distance;
            best = SimpleBrain.box(building.tile.x, building.tile.y, Blocks.conveyor);
        }

        return best;
    }

    /** 格子到核心矩形的切比雪夫距离（贴边为 0）。 */
    private static int distanceTo(int x, int y, SimpleBrain.Box box) {
        int dx = Math.max(0, Math.max(box.x0() - x, x - box.x1()));
        int dy = Math.max(0, Math.max(box.y0() - y, y - box.y1()));
        return Math.max(dx, dy);
    }
}
