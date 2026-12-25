package mindustryai.server;

import arc.util.Log;
import mindustry.Vars;
import mindustry.content.Blocks;
import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.gen.Building;
import mindustry.world.blocks.production.Drill.DrillBuild;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 工单 04：无头经济跑局的 5 条死锁/假死一票否决判定（测试专用，正式玩法零开销）。
 *
 * 只在 `-Dmindustryai.serverTest=true` 时由 {@link ServerMiningTest} 启用（enabled 才记账）；
 * `SimpleBrain` 通过 {@link #noteRouteFail} / {@link #noteNoReachableOre} 喂事件，
 * 未启用时这些调用是空操作，不影响正式玩法行为。
 *
 * 判定（全部按游戏 tick 窗口，60 tick = 1 游戏秒）：
 *  1 ORE_STARVED  第 10 游戏分钟后某矿核心库存 <5 且核心入流 <0.05/s 持续 90 游戏秒，且该矿有钻机；
 *                 前 3 分钟铜贴 0 属正常，豁免。
 *  2 PLAN_STALLED 同一批工程计划连续 180 游戏秒未建成也未被清理（签名不变且 plans 非空）。
 *  3 PRESS_FULL   压机石墨满仓（≥9/10）且核心石墨 <50 持续 90 游戏秒无送出。
 *  4 ROUTE_STORM  同一目标坐标 + 同一失败原因的布线/分线失败 30 游戏秒内 >4 次。
 *  5 BUILD_LOOP   同格建筑 10 游戏分钟内类型变更 >3 次（传送带按方向计 >5 次）。
 */
public final class DeadlockDetector {

    /** 60 tick = 1 游戏秒。 */
    private static final long SECONDS = 60L;

    private static volatile boolean enabled;

    // —— 判定 1：四矿枯竭 ——
    private static final long ORE_STARVE_TICKS = 90 * SECONDS;
    private static final long ORE_STARVE_AFTER = 10 * 60 * SECONDS;
    private static final double[] lastStock = new double[4];
    private static double lastStockTick;
    private static final double[] starveStart = {-1, -1, -1, -1};

    // —— 判定 2：计划僵死 ——
    private static final long PLAN_STALL_TICKS = 180 * SECONDS;
    private static String lastPlanSignature = "";
    private static double planStallStart = -1;
    private static double lastPlanCheckTick = -1;

    // —— 判定 3：压机满仓 ——
    private static final long PRESS_FULL_TICKS = 90 * SECONDS;
    private static final Map<Long, Double> pressFullStart = new HashMap<>();

    // —— 判定 4：布线失败风暴 ——
    private static final long ROUTE_STORM_WINDOW = 30 * SECONDS;
    private static final int ROUTE_STORM_LIMIT = 4;
    private static final Map<Long, List<Double>> routeFails = new HashMap<>();

    // —— 判定 5：拆建循环 ——
    private static final long BUILD_LOOP_WINDOW = 10 * 60 * SECONDS;
    private static final int BUILD_LOOP_LIMIT = 3;
    private static final int BELT_LOOP_LIMIT = 5;
    private static final Map<Long, List<double[]>> buildChanges = new HashMap<>(); // pos -> (tick, kind)
    private static final Map<Long, double[]> lastBuildSnapshot = new HashMap<>(); // pos -> (blockId, rot)，checkBuildLoop 内 clear+putAll 更新
    /** 命中的规则（聚合去重），sample/final 时打印。 */
    private static final List<String> violations = new ArrayList<>();

    /** BUILD_LOOP 快照里的“空格”标记（拆毁后的格子状态）。 */
    private static final int EMPTY_KIND = -1;

    private DeadlockDetector() {
    }

    /** 由 ServerMiningTest.install() 在属性开启时调用；其余情况保持空操作。 */
    public static void setEnabled(boolean value) {
        enabled = value;
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /** SimpleBrain 布线/分线失败事件（未启用时空操作）。 */
    public static void noteRouteFail(Team team, String label, int x, int y, String reason) {
        if (!enabled || team == null || x < 0) {
            return;
        }
        long tick = (long) Vars.state.tick;
        long key = routeKey(team.id, x, y, reason);
        List<Double> list = routeFails.computeIfAbsent(key, k -> new ArrayList<>());
        list.add((double) tick);
        // 只留窗口内的记录，防止长局内存膨胀。
        list.removeIf(t -> t < tick - ROUTE_STORM_WINDOW);
        if (list.size() > ROUTE_STORM_LIMIT) {
            raise("ROUTE_STORM", team, String.format(
                    "布线失败风暴：label=%s 坐标=(%d,%d) 原因=%s 30秒内 %d 次",
                    label, x, y, reason, list.size()));
            list.clear();
        }
    }

    /** SimpleBrain 无可达矿告警（Canyon 降级检查用，报告层读日志亦可）。 */
    public static void noteNoReachableOre(Team team, String item) {
        if (!enabled) {
            return;
        }
        Log.info("[aimining]   deadlock no-reachable-ore item=@（Canyon 降级预期信号）", item);
    }

    private static long routeKey(int teamId, int x, int y, String reason) {
        return ((long) teamId << 48) ^ ((long) x << 32) ^ ((long) y << 16) ^ reason.hashCode();
    }

    private static long posKey(int x, int y) {
        return ((long) x << 32) ^ (y & 0xffffffffL);
    }

    /** 每帧由 ServerMiningTest.update() 调用（enabled 时才做实际工作）；实际判定每 60 tick 一次。 */
    public static void update(Team team) {
        if (!enabled || team == null || team.core() == null) {
            return;
        }
        double tick = Vars.state.tick;
        if (tick - lastPlanCheckTick < 60) {
            return;
        }
        lastPlanCheckTick = tick;
        // 所有判定统一在 60-tick 节拍上跑：入流速率按相邻两次扫描的库存差算，
        // 不会因为“每帧都跑”把窗口反复清零（评审 H1）。
        checkOreStarved(team, tick);
        checkPlanStalled(team, tick);
        checkPressFull(team, tick);
        checkBuildLoop(team, tick);
    }

    /** 判定 1：四矿核心库存枯竭（含入流速率与钻机存在检查）。 */
    private static void checkOreStarved(Team team, double tick) {
        var core = team.core();
        int[] stocks = {core.items.get(Items.copper), core.items.get(Items.lead),
                core.items.get(Items.coal), core.items.get(Items.sand)};
        int[] drills = new int[4];
        for (Building building : team.data().buildings) {
            if (building instanceof DrillBuild drill && drill.dominantItem != null) {
                int idx = dominantIndex(drill.dominantItem.id);
                if (idx >= 0) {
                    drills[idx]++;
                }
            }
        }

        double dt = tick - lastStockTick;
        boolean hasRate = lastStockTick > 0 && dt >= 60;
        if (tick >= ORE_STARVE_AFTER && hasRate) {
            for (int i = 0; i < 4; i++) {
                String name = oreName(i);
                double inflow = (stocks[i] - lastStock[i]) / (dt / 60.0);
                boolean starved = stocks[i] < 5 && drills[i] >= 1 && inflow < 0.05;
                if (starved) {
                    if (starveStart[i] < 0) {
                        starveStart[i] = tick;
                    } else if (tick - starveStart[i] >= ORE_STARVE_TICKS) {
                        raise("ORE_STARVED", team, String.format(
                                "%s 核心库存 %d 且入流 %.2f/s 停滞持续 90s（钻机 %d 台）",
                                name, stocks[i], inflow, drills[i]));
                        starveStart[i] = tick; // 重置窗口，同一次枯竭不重复计
                    }
                } else {
                    starveStart[i] = -1;
                }
            }
        } else if (tick < ORE_STARVE_AFTER) {
            // 豁免：前 10 分钟（含前 3 分钟铜贴 0）不进入判定窗口，starveStart 保持 -1。
            java.util.Arrays.fill(starveStart, -1);
        }
        // 入流口径是“相邻两次扫描间的净库存差”（含消耗）——产耗平衡时净差低不代表断供，
        // 但配合库存 <5 的条件，误报风险可控（评审 judgement call，已记录）。
        System.arraycopy(toDouble(stocks), 0, lastStock, 0, 4);
        lastStockTick = tick;
    }

    /** 判定 2：同一批工程计划 180 游戏秒未建成未清理。 */
    private static void checkPlanStalled(Team team, double tick) {
        arc.struct.Queue<mindustry.game.Teams.BlockPlan> plans = team.data().plans;
        if (plans.isEmpty()) {
            planStallStart = -1;
            lastPlanSignature = "";
            return;
        }
        StringBuilder sig = new StringBuilder(plans.size * 12);
        List<String> parts = new ArrayList<>();
        for (var plan : plans) {
            if (plan.block != null) {
                parts.add(plan.x + "," + plan.y + ":" + plan.block.id);
            }
        }
        // 空签名（plans 全是 null-block 或空队列）视为“没有可判定的计划”，不开计时窗口。
        if (parts.isEmpty()) {
            planStallStart = -1;
            lastPlanSignature = "";
            return;
        }
        parts.sort(String::compareTo);
        for (String p : parts) {
            sig.append(p).append(';');
        }
        String signature = sig.toString();
        if (signature.equals(lastPlanSignature)) {
            if (planStallStart < 0) {
                planStallStart = tick;
            } else if (tick - planStallStart >= PLAN_STALL_TICKS) {
                raise("PLAN_STALLED", team, String.format(
                        "同一批计划 %d 条连续 180s 未建成未清理（首条 %s）",
                        plans.size, describeFirst(plans)));
                planStallStart = tick;
            }
        } else {
            planStallStart = -1;
        }
        lastPlanSignature = signature;
    }

    private static String describeFirst(arc.struct.Queue<mindustry.game.Teams.BlockPlan> plans) {
        return plans.isEmpty() || plans.first().block == null
                ? "-" : plans.first().block.name + "@" + plans.first().x + "," + plans.first().y;
    }

    /** 判定 3：压机石墨满仓且核心石墨 <50 持续 90 游戏秒。 */
    private static void checkPressFull(Team team, double tick) {
        var core = team.core();
        boolean coreLow = core.items.get(Items.graphite) < 50;
        for (Building building : team.data().buildings) {
            if (building.block != Blocks.graphitePress || building.items == null) {
                continue;
            }
            long key = posKey(building.tile.x, building.tile.y);
            boolean full = building.items.get(Items.graphite) >= 9;
            if (full && coreLow) {
                double start = pressFullStart.getOrDefault(key, tick);
                pressFullStart.put(key, start);
                if (tick - start >= PRESS_FULL_TICKS) {
                    raise("PRESS_FULL", team, String.format(
                            "压机 %s @(%d,%d) 石墨满仓 90s 未送出（核心石墨 %d）",
                            building.block.name, building.tile.x, building.tile.y,
                            core.items.get(Items.graphite)));
                    pressFullStart.put(key, tick);
                }
            } else {
                pressFullStart.remove(key);
            }
        }
    }

    /** 判定 5：同格建筑拆建循环（10 游戏分钟窗口）。prev 含“空格”标记，拆了再建同类型也记账。 */
    private static void checkBuildLoop(Team team, double tick) {
        Map<Long, double[]> seen = new HashMap<>();
        for (Building building : team.data().buildings) {
            int kind = building.block.id;
            int rot = building.block == Blocks.conveyor ? building.rotation : -1;
            long key = posKey(building.tile.x, building.tile.y);
            seen.put(key, new double[]{kind, rot});
            double[] prev = lastBuildSnapshot.get(key);
            if (prev == null) {
                // 第一次见到该格：登记但不计变更（历史未知）。
                lastBuildSnapshot.put(key, new double[]{kind, rot});
                continue;
            }
            boolean changed = prev[0] != kind || prev[1] != rot
                    || prev[0] == EMPTY_KIND; // 上次是“拆毁空格”，现在重建 → 记账
            if (changed) {
                List<double[]> list = buildChanges.computeIfAbsent(key, k -> new ArrayList<>());
                list.add(new double[]{tick, kind});
                list.removeIf(e -> e[0] < tick - BUILD_LOOP_WINDOW);
                boolean belt = kind == Blocks.conveyor.id || prev[0] == Blocks.conveyor.id;
                int limit = belt ? BELT_LOOP_LIMIT : BUILD_LOOP_LIMIT;
                if (list.size() > limit) {
                    raise("BUILD_LOOP", team, String.format(
                            "格子 (%d,%d) 在 10 分钟内建筑变更 %d 次（当前 %s）",
                            building.tile.x, building.tile.y, list.size(), building.block.name));
                    list.clear();
                }
            }
            lastBuildSnapshot.put(key, new double[]{kind, rot});
        }
        // 本扫描没看到的格子：如果之前有建筑，记为“拆毁空格”（保留 prev，让重建时能记账）。
        for (Long key : lastBuildSnapshot.keySet()) {
            if (!seen.containsKey(key) && lastBuildSnapshot.get(key)[0] != EMPTY_KIND) {
                List<double[]> list = buildChanges.get(key);
                if (list != null) {
                    list.add(new double[]{tick, EMPTY_KIND});
                    list.removeIf(e -> e[0] < tick - BUILD_LOOP_WINDOW);
                }
                lastBuildSnapshot.get(key)[0] = EMPTY_KIND;
                lastBuildSnapshot.get(key)[1] = -1;
            }
        }
    }

    private static void raise(String rule, Team team, String detail) {
        String line = rule + " team=" + team.name + " tick=" + (long) Vars.state.tick + " " + detail;
        if (!violations.contains(line)) {
            violations.add(line);
            Log.err("[aimining] DEADLOCK-VIOLATION @", line);
        }
    }

    /** 采样行摘要；isFinal 且有违规时打汇总标记。 */
    public static String summary(boolean isFinal) {
        if (!enabled) {
            return "off";
        }
        StringBuilder out = new StringBuilder("ok=").append(violations.isEmpty())
                .append(" rules=");
        out.append(violations.isEmpty() ? "-" : String.join(" | ", violations));
        if (isFinal && !violations.isEmpty()) {
            Log.err("[aimining] DEADLOCK-VIOLATION-SUMMARY @", String.join(" || ", violations));
        }
        return out.toString();
    }

    /** 报告层用：当前全部违规行。 */
    public static List<String> violationLines() {
        return new ArrayList<>(violations);
    }

    public static void resetForNewGame() {
        if (!enabled) {
            return;
        }
        java.util.Arrays.fill(lastStock, 0);
        lastStockTick = 0;
        java.util.Arrays.fill(starveStart, -1);
        lastPlanSignature = "";
        planStallStart = -1;
        lastPlanCheckTick = -1;
        pressFullStart.clear();
        routeFails.clear();
        buildChanges.clear();
        lastBuildSnapshot.clear();
        violations.clear();
    }

    private static int dominantIndex(int itemId) {
        if (itemId == Items.copper.id) return 0;
        if (itemId == Items.lead.id) return 1;
        if (itemId == Items.coal.id) return 2;
        if (itemId == Items.sand.id) return 3;
        return -1;
    }

    private static String oreName(int i) {
        return switch (i) {
            case 0 -> "copper";
            case 1 -> "lead";
            case 2 -> "coal";
            default -> "sand";
        };
    }

    private static double[] toDouble(int[] values) {
        double[] out = new double[values.length];
        for (int i = 0; i < values.length; i++) {
            out[i] = values[i];
        }
        return out;
    }
}
