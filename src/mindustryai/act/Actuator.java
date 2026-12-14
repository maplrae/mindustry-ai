package mindustryai.act;

import arc.math.Mathf;
import arc.struct.Queue;
import arc.struct.Seq;
import arc.util.Log;
import arc.util.Nullable;
import mindustry.Vars;
import mindustry.ai.types.BuilderAI;
import mindustry.content.UnitTypes;
import mindustry.entities.units.BuildPlan;
import mindustry.game.Team;
import mindustry.game.Teams.BlockPlan;
import mindustry.gen.Building;
import mindustry.gen.Unit;
import mindustry.type.ItemStack;
import mindustry.world.Block;
import mindustry.world.Build;
import mindustry.world.blocks.ConstructBlock.ConstructBuild;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.log.JsonlLog;

import java.util.HashMap;
import java.util.HashSet;

/**
 * 动作执行器：所有建造都必须经过这里校验，再写进 TeamData.plans。
 *
 * 不直接改地图、不直接完成建筑，保留真实材料和真实施工时间。
 */
public final class Actuator {

    // 单条远距离矿线可能有几十格传送带；上限要能容纳一条完整链。
    private static final int MAX_PLANS = 192;
    /** 工程单位已经走到工地、却连续这么多轮都开不了工：位置或路线有问题，放弃。 */
    private static final int MAX_ARRIVED_ROUNDS = 6;
    /** 工程单位一直走不到工地（每轮 20 tick，约 30 秒）：走不到的计划放弃。 */
    private static final int MAX_TRAVEL_ROUNDS = 90;
    /** 队伍 -> 计划位置 -> 已经派出去多少轮。 */
    private static final HashMap<Team, HashMap<Long, Integer>> dispatchRounds = new HashMap<>();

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
        // 只看地形和已有建筑，不看单位：工程单位正好站在这一格时原版会把计划挪到队尾，
        // 如果这里按“被单位挡住”拒收，一条矿线会随机下不出去。
        if(!Build.validPlaceIgnoreUnits(block, team, x, y, rotation, true, true)){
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
     * 原版 BuilderAI 空闲时只取队伍队列的队首，不会挑“离自己近、现在就能建”的计划；
     * 我们的矿线常常离核心几十格，队首又经常是缺料的压机/熔炉，
     * 不重新分配的话 builder 会一直守着一个开不了工的工地。
     */
    public static void dispatchPlans(Team team) {
        assignPlans(team);
    }

    /**
     * 每轮调用一次：整理工程单位手里的计划，并处理真正卡死的工地。
     *
     * 0.6.6 之前的做法是“派出去 6 轮没开工就放弃”，结果把缺料的传送带整条拆掉，
     * AI 下一轮又重新规划一条更长的线，铜被反复浪费。这里改成三步：
     * 1. builder 手里已经撤销 / 放不下 / 缺料的计划直接摘掉，让它去接别的活；
     * 2. 现在就能开工的计划排到队伍队列前面，原版取队首时不会拿到缺料的计划；
     * 3. 只有“已经走到工地却开不了工”或“一直走不到”才放弃，缺料和赶路都不算。
     */
    public static void tickDispatch(Team team) {
        if (team == null) {
            return;
        }

        Seq<Unit> builders = builders(team);
        if (builders.isEmpty()) {
            return;
        }

        Queue<BlockPlan> plans = team.data().plans;
        HashMap<Long, Integer> rounds = dispatchRounds.computeIfAbsent(team, key -> new HashMap<>());
        HashSet<Long> current = new HashSet<>();
        for (BlockPlan plan : plans) {
            if (plan.block != null) {
                current.add(key(plan.x, plan.y));
            }
        }
        rounds.keySet().retainAll(current);

        for (Unit unit : builders) {
            for (int i = unit.plans.size - 1; i >= 0; i--) {
                BuildPlan plan = unit.plans.get(i);
                if (plan.breaking || plan.block == null || underConstruction(plan.x, plan.y, plan.block)) {
                    continue;
                }
                if (current.contains(key(plan.x, plan.y))
                        && placeable(team, plan.block, plan.x, plan.y, plan.rotation)
                        && startable(team, plan.block)) {
                    continue;
                }
                unit.plans.removeIndex(i);
            }
        }

        sortStartableFirst(team, plans);

        for (int i = plans.size - 1; i >= 0; i--) {
            BlockPlan plan = plans.get(i);
            if (plan.block == null) {
                continue;
            }

            Unit builder = building(builders, plan.x, plan.y);
            if (builder == null || underConstruction(plan.x, plan.y, plan.block)) {
                rounds.remove(key(plan.x, plan.y));
                continue;
            }
            // 缺料或位置被占不算卡死：材料到了、位置空出来就能建。
            if (!startable(team, plan.block)
                    || !placeable(team, plan.block, plan.x, plan.y, plan.rotation)) {
                rounds.remove(key(plan.x, plan.y));
                continue;
            }

            boolean arrived = builder.dst(plan.x * Vars.tilesize, plan.y * Vars.tilesize)
                    <= builder.type.buildRange;
            int count = rounds.merge(key(plan.x, plan.y), 1, Integer::sum);
            if (count > (arrived ? MAX_ARRIVED_ROUNDS : MAX_TRAVEL_ROUNDS)) {
                Log.warn("[mindustry-ai] @ 放弃计划 @ (@, @)：@ 轮没开工（@）",
                        team.name, plan.block.name, plan.x, plan.y, count,
                        arrived ? "已到工地" : "走不到工地");
                abandon(team, builders, plan);
                rounds.remove(key(plan.x, plan.y));
            }
        }

        assignPlans(team);
    }

    private static void assignPlans(Team team) {
        if (team == null) {
            return;
        }

        Seq<Unit> builders = builders(team);
        if (builders.isEmpty()) {
            return;
        }

        Queue<BlockPlan> plans = team.data().plans;
        HashSet<Long> taken = new HashSet<>();
        for (Unit unit : builders) {
            for (BuildPlan plan : unit.plans) {
                taken.add(key(plan.x, plan.y));
            }
        }

        for (Unit unit : builders) {
            // 只给空闲 builder 派新计划；缺料的计划先留在队列里，等矿线产出。
            if (unit.plans.size > 0) {
                continue;
            }

            BlockPlan best = null;
            float bestDistance = Float.MAX_VALUE;
            for (BlockPlan plan : plans) {
                if (plan.block == null || taken.contains(key(plan.x, plan.y))
                        || !startable(team, plan.block)) {
                    continue;
                }
                float distance = unit.dst(plan.x * Vars.tilesize, plan.y * Vars.tilesize);
                if (distance < bestDistance) {
                    bestDistance = distance;
                    best = plan;
                }
            }

            if (best == null) {
                break;
            }
            taken.add(key(best.x, best.y));
            unit.addBuild(new BuildPlan(best.x, best.y, best.rotation, best.block, best.config));
        }
    }

    /** 把现在就能开工的计划排到队列前面（保持原有先后），原版 BuilderAI 取队首时不会卡在缺料计划上。 */
    private static void sortStartableFirst(Team team, Queue<BlockPlan> plans) {
        if (plans.size < 2) {
            return;
        }

        Seq<BlockPlan> ready = new Seq<>();
        Seq<BlockPlan> waiting = new Seq<>();
        for (BlockPlan plan : plans) {
            if (plan.block == null || startable(team, plan.block)) {
                ready.add(plan);
            } else {
                waiting.add(plan);
            }
        }
        if (ready.isEmpty() || waiting.isEmpty()) {
            return;
        }

        plans.clear();
        for (BlockPlan plan : ready) {
            plans.add(plan);
        }
        for (BlockPlan plan : waiting) {
            plans.add(plan);
        }
    }

    private static Seq<Unit> builders(Team team) {
        Seq<Unit> builders = new Seq<>();
        for (Unit unit : team.data().units) {
            if (unit.isValid() && unit.controller() instanceof BuilderAI) {
                builders.add(unit);
            }
        }
        return builders;
    }

    private static boolean underConstruction(int x, int y, Block block) {
        Building existing = Vars.world.build(x, y);
        return existing instanceof ConstructBuild cons && cons.current == block;
    }

    private static boolean placeable(Team team, Block block, int x, int y, int rotation) {
        return Build.validPlaceIgnoreUnits(block, team, x, y, rotation, true, true);
    }

    private static void abandon(Team team, Seq<Unit> builders, BlockPlan plan) {
        team.data().plans.remove(plan);
        for (Unit unit : builders) {
            for (int i = unit.plans.size - 1; i >= 0; i--) {
                BuildPlan assigned = unit.plans.get(i);
                if (assigned.x == plan.x && assigned.y == plan.y) {
                    unit.plans.removeIndex(i);
                }
            }
        }
        BeltLedger.clearCell(team, plan.x, plan.y);
        JsonlLog.event("plan-abandon", "team", team.name, "block", plan.block.name,
                "x", plan.x, "y", plan.y);
    }

    private static long key(int x, int y) {
        return ((long)x << 32) ^ (y & 0xffffffffL);
    }

    /**
     * 核心里有没有开工所需的材料。
     *
     * 与原版一致：每种材料至少有 1 个就能开工（建造过程中再逐步扣料），
     * 之前按“全部材料齐了才算”太严，压机/熔炉要等很久才有人去碰。
     */
    private static boolean startable(Team team, Block block) {
        if (Vars.state.rules.infiniteResources || team.rules().infiniteResources) {
            return true;
        }
        CoreBuild core = team.core();
        if (core == null) {
            return false;
        }
        float costMultiplier = Vars.state.rules.buildCostMultiplier;
        for (ItemStack stack : block.requirements) {
            if (Mathf.round(stack.amount * costMultiplier) > 0 && !core.items.has(stack.item, 1)) {
                return false;
            }
        }
        return true;
    }

    /** 正在施工这个位置的工程单位（只看它队列里的第一条计划）。 */
    private static @Nullable Unit building(Seq<Unit> builders, int x, int y) {
        for (Unit unit : builders) {
            BuildPlan current = unit.buildPlan();
            if (current != null && !current.breaking && current.x == x && current.y == y) {
                return unit;
            }
        }
        return null;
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
        dispatchRounds.remove(team);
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
        // 原版空闲时每 60 tick（开了 buildAi 规则只有 10 tick）直接取队伍队首，
        // 不看距离也不看别人是不是已经在建同一个计划，三台 builder 会一起挤到同一格上。
        // 我们自己的派工每 20 tick 跑一次，会挑“最近、现在就能开工、还没人接”的计划，
        // 所以把原版的自取频率放慢，只留它做兜底。
        ai.rebuildPeriod = 120f;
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
