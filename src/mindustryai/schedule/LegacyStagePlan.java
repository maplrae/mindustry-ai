package mindustryai.schedule;

/**
 * 工单 07：旧 61 阶段表里"尚未迁移"的非军事部分（LegacyStageAdapter 的纯 Java 决策）。
 *
 * 规格（spec:122 expand 阶段）：未迁移的非军事旧阶段放进最末位的 LegacyStageAdapter
 * （严格受预算和 30 铜底线约束）；旧 24 个军事阶段不进适配器、直接停用；
 * 旧分矿阶段 18/20/28/29 由基础采矿组件接管（工单 08），旧加工阶段 30~34 由基础加工组件接管
 * （工单 10，spec:96「收编旧阶段 32」），适配器跳过（集合见 {@link StageGates}）。
 *
 * 本类只做纯判定（跳过哪些阶段、下一个可跑阶段、预算是否放行、本轮该不该推进、阶段铜耗估算），
 * 真正的阶段执行（SimpleBrain.runStage）在 ai 包的 LegacyStageAdapter 里。
 * Contract 阶段（票 24）删除整个阶段表与适配器时，本类一并删除。
 */
public final class LegacyStagePlan {

    /** 适配器的推进裁决。 */
    public enum Outcome {
        /** 其它组件都 IDLE 且预算通过：可以推进当前阶段。 */
        RUN,
        /** 新组件管线（或其它组件）仍在施工，本轮让位。 */
        YIELD_PIPELINE_BUSY,
        /** 预算不通过（扣完本阶段铜耗和 heldCu 后核心铜不够 30）：让位等攒铜。 */
        YIELD_BUDGET,
        /** 没有可跑的旧阶段了（全部跳过/走完）：交给维护期。 */
        EXHAUSTED
    }

    private LegacyStagePlan() {
    }

    /** 适配器是否允许跑这个阶段：军事阶段（24 个）、已迁移分矿阶段（18/20/28/29）与已迁移加工阶段（30~34）都跳过。 */
    public static boolean isAdapterStage(int stage) {
        if (stage < 0 || stage >= StageGates.STAGE_COUNT) {
            return false;
        }
        return !StageGates.adapterSkips(stage);
    }

    /** 从 from 起（含）找下一个适配器可跑的阶段；没有返回 {@link StageGates#STAGE_COUNT}。 */
    public static int nextAdapterStage(int from) {
        int start = Math.max(0, from);
        for (int s = start; s < StageGates.STAGE_COUNT; s++) {
            if (isAdapterStage(s)) {
                return s;
            }
        }
        return StageGates.STAGE_COUNT;
    }

    /**
     * 从 from 起（含）找下一个"适配器可跑**且**运行时组件开关允许"的阶段。
     * 关掉某个组件开关时该阶段等同被跳过（不耗预算、不等铜）；没有返回 STAGE_COUNT。
     */
    public static int nextRunnableStage(int from, java.util.function.Predicate<BuildPreset.ComponentId> enabled) {
        int start = Math.max(0, from);
        for (int s = start; s < StageGates.STAGE_COUNT; s++) {
            if (isAdapterStage(s) && StageGates.allowed(s, enabled)) {
                return s;
            }
        }
        return StageGates.STAGE_COUNT;
    }

    /**
     * 预算放行判定（适配器受严格预算 + 30 铜底线约束）。
     * 用 {@link CopperBudget} 的 CORE_CHAIN 档且**固定不启用**"铜在涨放宽 3/4"
     * （适配器是兜底，不抢铜；spec:110 的 3/4 放宽只给基础加工/电力组件）。
     */
    public static boolean budgetAllows(int stageCopperCost, int coreCopper, int heldCopper) {
        return CopperBudget.check(CopperBudget.Tier.CORE_CHAIN, stageCopperCost, coreCopper,
                heldCopper, false, false) == null;
    }

    /**
     * 本轮该不该推进旧阶段表（LegacyStageAdapter.update 的真实判据，纯 Java 可离线测试）。
     *
     * @param pipelineBusy 其它组件（新管线）本轮是否已排上计划/仍在施工
     * @param stage        当前阶段号
     * @param budgetOk     预算是否通过（调用方已按 {@link #budgetAllows} 算好）
     */
    public static Outcome decide(boolean pipelineBusy, int stage, boolean budgetOk) {
        if (pipelineBusy) {
            return Outcome.YIELD_PIPELINE_BUSY;
        }
        if (nextAdapterStage(stage) >= StageGates.STAGE_COUNT) {
            return Outcome.EXHAUSTED;
        }
        if (!budgetOk) {
            return Outcome.YIELD_BUDGET;
        }
        return Outcome.RUN;
    }

    /** 适配器阶段是否需要 60 tick 重阶段节流（18/20/46；18/20 已被跳过，实际只剩 46）。 */
    public static boolean isHeavyAdapterStage(int stage) {
        return isAdapterStage(stage) && StageGates.isHeavyStage(stage);
    }

    /**
     * 适配器本阶段预估铜耗（按官方造价逐阶段取上界；30 铜底线由
     * {@link #budgetAllows} 再加）。
     *
     * 查表没有默认兜底：未登记的编号直接抛错（复盘 07——曾用 {@code default -> 12}
     * 把 1000 铜的扩建核心当 12 铜放行过）。新增阶段必须在本表显式登记，
     * 测试遍历全部适配器阶段断言不抛错。
     *
     * 已知近似（工单 07 评审登记）：传送带按固定 12 铜/段估算，不是逐条线路真实长度；
     * 单阶段多个建筑时取"目标台数 × 单台造价"上界。Contract 阶段整张表删除。
     * 对应官方造价见 `.tools/Mindustry-git/core/src/mindustry/content/Blocks.java`。
     */
    public static int stageCostCopper(int stage) {
        return switch (stage) {
            case 0, 1 -> 12;        // 铜/铅矿线（机械钻 12 + 带子）
            case 2 -> 75;           // 石墨压机（75 铜 / 30 铅）
            case 3 -> 12;           // 压机煤线
            case 4 -> 30;           // 硅熔炉（30 铜 / 25 铅）
            case 5, 6 -> 12;        // 熔炉沙/煤线
            case 7 -> 25;           // 燃烧发电机（25 铜 / 15 铅）
            case 8 -> 12;           // 发电机煤线
            case 9 -> 4;            // 电网节点（2 铜 + 6 铅，取上界）
            case 15, 21 -> 100;     // 燃机/电力扩容（4 台 × 25）
            case 16 -> 20;          // 电网扩展（多个节点）
            case 19 -> 1000;        // 扩建核心 core-shard（1000 铜 + 800 铅）
            case 30 -> 150;         // 第二石墨压机（2 台 × 75）
            case 31 -> 12;          // 压机煤线2
            case 32 -> 60;          // 第二硅熔炉（2 台 × 30）
            case 33, 34 -> 12;      // 熔炉沙线2/煤线2
            case 35 -> 60;          // 玻璃窑炉（60 铜）
            case 36, 37, 38 -> 12;  // 窑炉沙线/铅线/出料
            case 39 -> 30;          // 水泵 water-extractor（30 铜）
            case 40 -> 35;          // 蒸汽发电机（35 铜）
            case 41, 42 -> 12;      // 蒸汽机煤线/水管
            case 43 -> 40;          // 电池组（8 台 × 5，取上界）
            case 46 -> 12;          // 钛矿线（钻机 + 带子）
            case 53, 54 -> 48;      // 多钻头（4 台 × 12）
            case 55 -> 36;          // 气动钻机（2 台 × 18）
            case 58 -> 30;          // 太阳能（lead 为主，铜耗小）
            default -> throw new IllegalArgumentException(
                    "旧阶段成本未登记：" + stage + "（" + StageGates.name(stage) + "）");
        };
    }
}
