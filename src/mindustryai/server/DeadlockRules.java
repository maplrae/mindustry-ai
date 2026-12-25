package mindustryai.server;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 工单 04：5 条死锁/假死判定的纯 Java 状态机（无任何游戏类型依赖，可离线测试）。
 *
 * 时间口径：60 tick = 1 游戏秒；所有窗口/阈值都在这里，{@link DeadlockDetector}
 * 只负责从游戏世界采集输入（库存、钻机数、plans 签名、压机状态、建筑快照）并委托本类判定。
 * 判定器必须先在这里测试过窗口逻辑，才允许接到无头跑局上（复盘 04 硬规矩）。
 *
 * 输入约定：调用方以固定节拍（60 tick）喂 {@link #feed}；route-fail 事件随时喂 {@link #noteRouteFail}。
 */
public final class DeadlockRules {

    /** 60 tick = 1 游戏秒。 */
    public static final long TICKS_PER_SECOND = 60L;

    // —— 判定 1：四矿枯竭 ——
    public static final double ORE_STARVE_TICKS = 90 * TICKS_PER_SECOND;
    public static final double ORE_STARVE_AFTER = 10 * 60 * TICKS_PER_SECOND;
    /** 前 3 分钟铜贴 0 属正常；豁免靠判定窗口在 10 分钟后才启动。 */
    public static final double ORE_EXEMPT_TICKS = 3 * 60 * TICKS_PER_SECOND;

    // —— 判定 2：计划僵死 ——
    public static final double PLAN_STALL_TICKS = 180 * TICKS_PER_SECOND;

    // —— 判定 3：压机满仓 ——
    public static final double PRESS_FULL_TICKS = 90 * TICKS_PER_SECOND;
    public static final int PRESS_GRAPHITE_FULL = 9;
    public static final int CORE_GRAPHITE_LOW = 50;

    // —— 判定 4：布线失败风暴 ——
    public static final double ROUTE_STORM_WINDOW = 30 * TICKS_PER_SECOND;
    public static final int ROUTE_STORM_LIMIT = 4;

    // —— 判定 5：拆建循环 ——
    public static final double BUILD_LOOP_WINDOW = 10 * 60 * TICKS_PER_SECOND;
    public static final int BUILD_LOOP_LIMIT = 3;
    public static final int BELT_LOOP_LIMIT = 5;
    /** 快照里的“空格”标记（拆毁后的格子状态）。 */
    public static final int EMPTY_KIND = -1;

    /** 矿种顺序（copper/lead/coal/sand），与游戏 Items 对应由调用方保证。 */
    public static final int ORE_COUNT = 4;

    /** 一条违规：rule + 上下文 detail（不含 team，调用方自己拼）。 */
    public static final class Violation {
        public final String rule;
        public final String detail;

        Violation(String rule, String detail) {
            this.rule = rule;
            this.detail = detail;
        }
    }

    private final List<Violation> violations = new ArrayList<>();

    // —— 判定 1 状态 ——
    private final double[] lastStock = new double[ORE_COUNT];
    private double lastStockTick = -1;
    private final double[] starveStart = {-1, -1, -1, -1};

    // —— 判定 2 状态 ——
    private String lastPlanSignature = "";
    private double planStallStart = -1;

    // —— 判定 3 状态 ——
    private final Map<Long, Double> pressFullStart = new HashMap<>();

    // —— 判定 4 状态 ——
    private final Map<Long, List<Double>> routeFails = new HashMap<>();

    // —— 判定 5 状态 ——
    private final Map<Long, List<double[]>> buildChanges = new HashMap<>();
    private final Map<Long, double[]> lastBuildSnapshot = new HashMap<>();

    public DeadlockRules() {
    }

    /** 全部状态清零（新一局）。 */
    public void reset() {
        violations.clear();
        Arrays.fill(lastStock, 0);
        lastStockTick = -1;
        Arrays.fill(starveStart, -1);
        lastPlanSignature = "";
        planStallStart = -1;
        pressFullStart.clear();
        routeFails.clear();
        buildChanges.clear();
        lastBuildSnapshot.clear();
    }

    public List<Violation> violations() {
        return new ArrayList<>(violations);
    }

    public boolean hasViolations() {
        return !violations.isEmpty();
    }

    /**
     * 判定 4：布线/分线失败事件（同 team+坐标+原因 窗口计数）。
     *
     * @return 命中的违规（无则 null）
     */
    public Violation noteRouteFail(long tick, int x, int y, String label, String reason) {
        if (x < 0) {
            return null;
        }
        long key = ((long) x << 32) ^ (y & 0xffffffffL) ^ reason.hashCode();
        List<Double> list = routeFails.computeIfAbsent(key, k -> new ArrayList<>());
        list.add((double) tick);
        list.removeIf(t -> t < tick - ROUTE_STORM_WINDOW);
        if (list.size() > ROUTE_STORM_LIMIT) {
            list.clear();
            return add("ROUTE_STORM", String.format(
                    "布线失败风暴：label=%s 坐标=(%d,%d) 原因=%s 30秒内 >%d 次",
                    label, x, y, reason, ROUTE_STORM_LIMIT));
        }
        return null;
    }

    /**
     * 每 60 tick 喂一次的全量观察。
     *
     * @param tick        当前游戏 tick
     * @param stocks      四矿核心库存（copper/lead/coal/sand）
     * @param drills      四矿已落成钻机数
     * @param planSignature 工程计划排序签名（空串 = 无可判定计划）；调用方用
     *                    {@link #planSignature(List)} 由 (x,y:blockId) 列表生成
     * @param planCount   计划条数（日志摘要用）
     * @param planFirst   首条计划摘要（日志摘要用）
     * @param presses     压机观察：(posKey, pressGraphite)；核心石墨单传
     * @param coreGraphite 核心石墨库存
     * @param buildings   建筑观察：(posKey, (blockId, rot))；不含已拆毁格
     */
    public List<Violation> feed(double tick, int[] stocks, int[] drills, String planSignature,
                                int planCount, String planFirst,
                                List<long[]> presses, int coreGraphite,
                                List<double[]> buildings, int conveyorKind) {
        this.conveyorKind = conveyorKind;
        List<Violation> raised = new ArrayList<>();
        checkOreStarved(tick, stocks, drills, raised);
        checkPlanStalled(tick, planSignature, planCount, planFirst, raised);
        checkPressFull(tick, presses, coreGraphite, raised);
        checkBuildLoop(tick, buildings, raised);
        return raised;
    }

    /** 判定 1：四矿核心库存枯竭。 */
    void checkOreStarved(double tick, int[] stocks, int[] drills, List<Violation> raised) {
        double dt = tick - lastStockTick;
        boolean hasRate = lastStockTick >= 0 && dt >= TICKS_PER_SECOND;
        if (tick >= ORE_STARVE_AFTER && hasRate) {
            for (int i = 0; i < ORE_COUNT; i++) {
                double inflow = (stocks[i] - lastStock[i]) / (dt / TICKS_PER_SECOND);
                boolean starved = stocks[i] < 5 && drills[i] >= 1 && inflow < 0.05;
                if (starved) {
                    if (starveStart[i] < 0) {
                        starveStart[i] = tick;
                    } else if (tick - starveStart[i] >= ORE_STARVE_TICKS) {
                        raised.add(add("ORE_STARVED", String.format(
                                "%s 核心库存 %d 且入流 %.2f/s 停滞持续 90s（钻机 %d 台）",
                                oreName(i), stocks[i], inflow, drills[i])));
                        starveStart[i] = tick; // 重置窗口，同一次枯竭不重复计
                    }
                } else {
                    starveStart[i] = -1;
                }
            }
        } else if (tick < ORE_STARVE_AFTER) {
            // 豁免：前 10 分钟（含前 3 分钟铜贴 0）不进入判定窗口。
            Arrays.fill(starveStart, -1);
        }
        for (int i = 0; i < ORE_COUNT; i++) {
            lastStock[i] = stocks[i];
        }
        lastStockTick = tick;
    }

    /** 判定 2：同一批工程计划 180 游戏秒未建成未清理。 */
    void checkPlanStalled(double tick, String planSignature, int planCount, String planFirst,
                          List<Violation> raised) {
        // 空签名 = 没有可判定的计划，不开计时窗口（也防“空串==初值”直接开表的边界）。
        if (planSignature == null || planSignature.isEmpty()) {
            planStallStart = -1;
            lastPlanSignature = "";
            return;
        }
        if (planSignature.equals(lastPlanSignature)) {
            if (planStallStart < 0) {
                planStallStart = tick;
            } else if (tick - planStallStart >= PLAN_STALL_TICKS) {
                raised.add(add("PLAN_STALLED", String.format(
                        "同一批计划 %d 条连续 180s 未建成未清理（首条 %s）", planCount, planFirst)));
                planStallStart = tick;
            }
        } else {
            planStallStart = -1;
        }
        lastPlanSignature = planSignature;
    }

    /** 由 (x,y:blockId) 计划条目列表生成排序签名；调用方把 game BlockPlan 转成本格式。 */
    public static String planSignature(List<String> entries) {
        if (entries == null || entries.isEmpty()) {
            return "";
        }
        List<String> parts = new ArrayList<>(entries);
        parts.sort(String::compareTo);
        StringBuilder sig = new StringBuilder(parts.size() * 12);
        for (String p : parts) {
            sig.append(p).append(';');
        }
        return sig.toString();
    }

    /** 判定 3：压机石墨满仓且核心石墨 <50 持续 90 游戏秒。 */
    void checkPressFull(double tick, List<long[]> presses, int coreGraphite, List<Violation> raised) {
        boolean coreLow = coreGraphite < CORE_GRAPHITE_LOW;
        for (long[] press : presses) {
            long key = press[0];
            int pressGraphite = (int) press[1];
            boolean full = pressGraphite >= PRESS_GRAPHITE_FULL;
            if (full && coreLow) {
                double start = pressFullStart.getOrDefault(key, tick);
                pressFullStart.put(key, start);
                if (tick - start >= PRESS_FULL_TICKS) {
                    raised.add(add("PRESS_FULL", String.format(
                            "压机 pos=%d 石墨满仓 90s 未送出（核心石墨 %d）", key, coreGraphite)));
                    pressFullStart.put(key, tick);
                }
            } else {
                pressFullStart.remove(key);
            }
        }
    }

    /** 判定 5：同格建筑拆建循环（10 游戏分钟窗口）。prev 含“空格”标记，拆了再建同类型也记账。 */
    void checkBuildLoop(double tick, List<double[]> buildings, List<Violation> raised) {
        Map<Long, double[]> seen = new HashMap<>();
        for (double[] b : buildings) {
            long key = (long) b[0];
            int kind = (int) b[1];
            int rot = (int) b[2];
            seen.put(key, new double[]{kind, rot});
            double[] prev = lastBuildSnapshot.get(key);
            if (prev == null) {
                // 第一次见到该格：登记但不计变更（历史未知）。
                lastBuildSnapshot.put(key, new double[]{kind, rot});
                continue;
            }
            boolean changed = prev[0] != kind || prev[1] != rot || prev[0] == EMPTY_KIND;
            if (changed) {
                List<double[]> list = buildChanges.computeIfAbsent(key, k -> new ArrayList<>());
                list.add(new double[]{tick, kind});
                list.removeIf(e -> e[0] < tick - BUILD_LOOP_WINDOW);
                boolean belt = kind == conveyorKind || prev[0] == conveyorKind;
                int limit = belt ? BELT_LOOP_LIMIT : BUILD_LOOP_LIMIT;
                if (list.size() > limit) {
                    raised.add(add("BUILD_LOOP", String.format(
                            "格子 pos=%d 在 10 分钟内建筑变更 %d 次", key, list.size())));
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

    /** 传送带 blockId，由调用方每次 feed 注入（与 game Blocks.conveyor.id 对应）。 */
    private int conveyorKind = -1;

    private Violation add(String rule, String detail) {
        Violation v = new Violation(rule, detail);
        violations.add(v);
        return v;
    }

    private static String oreName(int i) {
        return switch (i) {
            case 0 -> "copper";
            case 1 -> "lead";
            case 2 -> "coal";
            default -> "sand";
        };
    }
}
