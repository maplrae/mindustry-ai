package mindustryai.act;

import arc.math.Mathf;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.Nullable;
import mindustry.Vars;
import mindustry.ai.types.BuilderAI;
import mindustry.content.UnitTypes;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.game.Teams.BlockPlan;
import mindustry.gen.Unit;
import mindustry.type.ItemStack;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.log.JsonlLog;

/**
 * 动作执行器：所有建造都必须经过这里校验，再写进 TeamData.plans。
 *
 * 不直接改地图、不直接完成建筑，保留真实材料和真实施工时间。
 */
public final class Actuator {

    // 单条远距离矿线可能有几十格传送带；上限要能容纳一条完整链。
    private static final int MAX_PLANS = 192;

    private Actuator(){
    }

    /** @return 是否成功加入建造队列。 */
    public static boolean queue(Team team, Block block, int x, int y, int rotation){
        return queue(team, block, x, y, rotation, null);
    }

    /**
     * 带配置加入建造队列。
     *
     * 传送带桥需要双端位置（Point2 相对坐标），普通建筑传 null 即可。
     * 配置会随 BlockPlan 交给工程单位，施工完成后由 ConstructBlock 调 playerPlaced 应用。
     */
    public static boolean queue(Team team, Block block, int x, int y, int rotation,
                                @Nullable Object config){
        if(!Vars.state.isGame() || block == null){
            return false;
        }
        if(team.data().plans.size >= MAX_PLANS){
            return false;
        }
        if(!Build.validPlace(block, team, x, y, rotation)){
            return false;
        }
        if(overlapsPlanned(team, block, x, y)){
            return false;
        }

        BlockPlan plan = new BlockPlan(x, y, (short)rotation, block, config);
        team.data().plans.add(plan);
        // 这里不再逐格写 JSONL：一条矿线就是几十格，旧版一局能写出 20 万条
        // “plan” 事件（27 MB），既占磁盘又拖慢主循环。汇总事件由调用方记。
        dispatchPlans(team);
        return true;
    }

    /**
     * 把队列里的计划分给工程单位。
     *
     * 原版 BuilderAI 只会在自己身边 buildRange 内找计划，不会主动走向远处工地；
     * 我们的矿线常常离核心几十格，不分配的话 builder 会一直站在核心，计划永远建不完。
     * 这里把计划塞进 builder 的 plans 队列，BuilderAI 就会朝它移动并施工。
     */
    public static void dispatchPlans(Team team) {
        if (team == null) {
            return;
        }

        Seq<Unit> builders = new Seq<>();
        for (Unit unit : team.data().units) {
            if (unit.isValid() && unit.controller() instanceof BuilderAI) {
                builders.add(unit);
            }
        }
        if (builders.isEmpty()) {
            return;
        }

        for (BlockPlan plan : team.data().plans) {
            if (plan.block == null || assigned(builders, plan)
                    || !affordable(team, plan.block)) {
                continue;
            }

            Unit best = null;
            int bestSize = Integer.MAX_VALUE;
            for (Unit unit : builders) {
                int size = unit.plans.size;
                if (size < bestSize) {
                    best = unit;
                    bestSize = size;
                }
            }

            // 只给空闲 builder 派新计划；材料不够的计划先留在队列里，等矿线产出。
            if (best == null || bestSize > 0) {
                break;
            }
            best.addBuild(new BuildPlan(plan.x, plan.y, plan.rotation, plan.block, plan.config));
        }
    }

    /** 队伍核心里的材料够不够建这个方块；避免 builder 守着一个缺料的计划干等。 */
    private static boolean affordable(Team team, Block block) {
        CoreBuild core = team.core();
        if (core == null || block.requirements.length == 0) {
            return true;
        }
        for (ItemStack stack : block.requirements) {
            if (!core.items.has(stack.item, stack.amount)) {
                return false;
            }
        }
        return true;
    }

    private static boolean assigned(Seq<Unit> builders, BlockPlan plan) {
        for (Unit unit : builders) {
            for (BuildPlan assigned : unit.plans) {
                if (assigned.x == plan.x && assigned.y == plan.y) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 检查一个计划是否会与队列里的建筑占用重叠。 */
    public static boolean overlapsPlanned(Team team, Block block, int x, int y){
        int x0 = x + block.sizeOffset, x1 = x0 + block.size - 1;
        int y0 = y + block.sizeOffset, y1 = y0 + block.size - 1;

        for(BlockPlan plan : team.data().plans){
            if(plan.block == null){
                continue;
            }
            int px0 = plan.x + plan.block.sizeOffset, px1 = px0 + plan.block.size - 1;
            int py0 = plan.y + plan.block.sizeOffset, py1 = py0 + plan.block.size - 1;

            if(x0 <= px1 && x1 >= px0 && y0 <= py1 && y1 >= py0){
                return true;
            }
        }
        return false;
    }

    /** 队列里是否已经有某个位置的计划。 */
    public static boolean plannedAt(Team team, int x, int y){
        for(BlockPlan plan : team.data().plans){
            if(plan.x == x && plan.y == y){
                return true;
            }
        }
        return false;
    }

    public static void remove(Team team, BlockPlan plan){
        team.data().plans.remove(plan);
    }

    public static void clear(Team team){
        int count = team.data().plans.size;
        team.data().plans.clear();
        BeltLedger.reset(team);
        if(count > 0){
            JsonlLog.event("plans-clear", "team", team.name, "count", count);
        }
    }

    /**
     * 确保队伍至少有一个能消费 TeamData.plans 的工程单位。
     * 建造速度取决于同时施工的工程单位数量，因此支持一次补多台。
     */
    public static boolean ensureBuilder(Team team, CoreBuild core){
        return ensureBuilders(team, core, 1);
    }

    /** 工程单位不足 target 时补一台，返回是否已经有工程单位。 */
    public static boolean ensureBuilders(Team team, CoreBuild core, int target){
        int count = countBuilders(team);
        if(count >= target){
            return count > 0;
        }

        Unit unit = UnitTypes.poly.spawn(team, core.x + Mathf.range(24f), core.y + Mathf.range(24f));
        if(unit == null){
            Log.warn("[mindustry-ai] 无法为队伍 @ 生成工程单位（可能达到单位上限）", team.name);
            return count > 0;
        }

        BuilderAI ai = new BuilderAI();
        ai.unit(unit);
        unit.controller(ai);
        JsonlLog.event("builder-spawn", "team", team.name, "unit", unit.type.name,
                "count", count + 1);
        return true;
    }

    public static int countBuilders(Team team){
        int count = 0;
        for(Unit unit : team.data().units){
            if(unit.isValid() && unit.controller() instanceof BuilderAI){
                count++;
            }
        }
        return count;
    }
}
