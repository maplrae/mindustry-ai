package mindustryai.schedule;

import java.util.function.Predicate;

/**
 * 工单 07：旧 61 阶段表里"尚未迁移"的非军事部分（LegacyStageAdapter 的纯 Java 决策）。
 *
 * 规格（spec:122 expand 阶段）：未迁移的非军事旧阶段放进最末位的 LegacyStageAdapter
 * （严格受预算和 30 铜底线约束）；旧 24 个军事阶段不进适配器、直接停用；
 * 旧分矿阶段 18/20/28/29 由基础采矿组件接管，适配器跳过。
 *
 * 本类只做纯判定（跳过哪些阶段、下一个可跑阶段、预算是否放行、本轮该不该推进），
 * 真正的阶段执行（SimpleBrain.runStage）在 ai 包的 LegacyStageAdapter 里。
 * Contract 阶段（票 24）删除整个阶段表与适配器时，本类一并删除。
 */
public final class LegacyStagePlan {

    /** 由基础采矿组件接管、适配器必须跳过的旧分矿阶段。 */
    public static final int[] MINING_COMPONENT_STAGES = {18, 20, 28, 29};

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

    /** 是否由旧分矿阶段（18/20/28/29）——基础采矿组件接管，适配器跳过。 */
    public static boolean isSkippedMiningStage(int stage) {
        for (int s : MINING_COMPONENT_STAGES) {
            if (s == stage) {
                return true;
            }
        }
        return false;
    }

    /** 适配器是否允许跑这个阶段：军事阶段（24 个）与旧分矿阶段（18/20/28/29）都跳过。 */
    public static boolean isAdapterStage(int stage) {
        if (stage < 0 || stage >= StageGates.STAGE_COUNT) {
            return false;
        }
        return !isSkippedMiningStage(stage) && !StageGates.isMilitary(stage);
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
     * 预算放行判定（适配器受严格预算 + 30 铜底线约束）。
     * 用 {@link CopperBudget} 的 CORE_CHAIN 档但**不启用**"铜在涨放宽 3/4"（适配器是兜底，不抢铜）。
     */
    public static boolean budgetAllows(int stageCopperCost, int coreCopper, int heldCopper,
                                       boolean copperRising) {
        return CopperBudget.check(CopperBudget.Tier.CORE_CHAIN, stageCopperCost, coreCopper,
                heldCopper, false, false) == null;
    }

    /**
     * 本轮该不该推进旧阶段表。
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

    /** 适配器是否允许跑该阶段（Predicate 形式，供 StageGates.allowed 复用）。 */
    public static Predicate<BuildPreset.ComponentId> ignoreComponentSwitches() {
        return id -> true;
    }
}
