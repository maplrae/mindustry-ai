package mindustryai.ai;

import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;
import mindustryai.log.JsonlLog;
import mindustryai.schedule.BuildState;
import mindustryai.schedule.LegacyStagePlan;
import mindustryai.schedule.StageGates;

/**
 * 工单 07：旧 61 阶段表适配器（expand 阶段临时组件，Contract 阶段随阶段表一起删除）。
 *
 * 职责：把还没迁移的**非军事**旧阶段（61 个里 33 个）包成最末位组件，只有当新组件管线
 * （{@link EconomyModules} 的挖矿/加工/发电/窑炉，票 08+ 还会加更多）本轮全部 IDLE 时才有机会推进；
 * 跳过旧分矿阶段 18/20/28/29（基础采矿组件接管）与 24 个军事阶段（票 16-18 的新组件接管）。
 *
 * 约束（spec:122）：
 * - 严格预算：每阶段推进前用 {@link LegacyStagePlan#budgetAllows} 校验（含 30 铜底线，
 *   且不享受"铜在涨放宽 3/4"——适配器是兜底，不抢铜）；
 * - 不绕过组件优先级：它排在最末位，前面任何组件排上计划本轮就返回 false 让位；
 * - 判据走纯 Java {@link LegacyStagePlan#decide}（离线可测）。
 *
 * 迁移清单（Contract 票 24 删除本类时一并清理）：
 * - {@code SimpleBrain.runStage()} 整个 switch（61 个 case）；
 * - {@code SimpleBrain.STAGE_NAMES} / {@code StageGates}（NAMES + componentFor + adapterSkips）；
 * - {@code SimpleBrain.stage}/{@code stageAttempts}/{@code nextStage()}；
 * - {@code SimpleBrain.mineDistant()} 环带函数、{@code ensureKeyStructures()}、
 *   {@code maintain()} 里已迁移的补建逻辑；
 * - {@code SimpleBrain.updateActive} 里旧阶段推进与 Phase 派生（Phase 改为组件/里程碑展示态）；
 * - {@code SimpleBrain} 里的 legacy 适配入口块（{@code legacyStage} 等）与
 *   {@code heavyTimer}/{@code isHeavyStage}/{@code noOreThisRound}/{@code MAX_STAGE_ATTEMPTS}；
 * - {@code LegacyStagePlan}（含 {@code decide}/{@code budgetAllows}/{@code stageCostCopper}）；
 * - {@code legacy-0.6} 预设执行路径（{@code ModSettings.legacyPipeline()} 与
 *   {@code BuildPreset.LEGACY_0_6}，spec:124 明确要求删除）；
 * - 本类全部方法。
 */
public final class LegacyStageAdapter implements EconomyComponent {

    @Override
    public String name() {
        return "旧阶段适配器";
    }

    /**
     * 是否启用：非 economy-only 预设才跑旧阶段表（economy-only 由新经济组件管线独占）。
     */
    @Override
    public boolean enabled() {
        return !ModSettings.economyOnly();
    }

    /**
     * 推进一步。本组件排在管线最末位（{@link EconomyModules}），
     * 前面的组件本轮排上计划（plans 非空）或返回 true 时不会被调到。
     *
     * @return true 表示本轮有在建/刚排的计划（让位语义：后面的组件不再排）
     */
    @Override
    public BuildState update(Team team, CoreBuild core) {
        int stage = SimpleBrain.legacyStage();

        // 军事阶段/18/20/28/29/被组件开关关掉的阶段：直接跳过（不执行、不耗预算）。
        int next = LegacyStagePlan.nextRunnableStage(stage, ModSettings::buildComponentEnabled);
        if(next < StageGates.STAGE_COUNT && next != stage){
            SimpleBrain.setLegacyStage(next);
            stage = next;
        }
        if(next >= StageGates.STAGE_COUNT && stage < StageGates.STAGE_COUNT){
            // 剩下的旧阶段全被跳过：把阶段号推到表尾，让 updateActive 进入维护期分支。
            SimpleBrain.setLegacyStage(StageGates.STAGE_COUNT);
            return BuildState.IDLE;
        }

        // 重阶段（46 钛矿线）扫描重：与旧实现一样按 heavyTimer 60 tick 节流。
        if(LegacyStagePlan.isHeavyAdapterStage(stage) && !SimpleBrain.legacyHeavyReady()){
            return BuildState.IDLE;
        }

        // 严格预算：本阶段预估铜耗 + 30 底线（不享受"铜在涨放宽 3/4"）。
        boolean budgetOk = LegacyStagePlan.budgetAllows(LegacyStagePlan.stageCostCopper(stage),
                SimpleBrain.coreCopper(team), heldCopper(team));

        // 真实判据（纯 Java，可离线测试）：管线忙 / 无阶段可跑 / 预算不足 / 放行。
        LegacyStagePlan.Outcome outcome = LegacyStagePlan.decide(
                !team.data().plans.isEmpty(), stage, budgetOk);
        switch(outcome){
            case YIELD_PIPELINE_BUSY -> {
                // 适配器只在队列为空时才被管线调到（EconomyModules 闸门），此分支是
                // LegacyStagePlan.decide 的防御分支：本轮没有排任何计划 → IDLE 让位。
                return BuildState.IDLE;
            }
            case YIELD_BUDGET -> {
                return BuildState.IDLE;
            }
            case EXHAUSTED -> {
                // 没有可跑的旧阶段了：把阶段号推到表尾，让 updateActive 进入维护期分支。
                if(stage < StageGates.STAGE_COUNT){
                    SimpleBrain.setLegacyStage(StageGates.STAGE_COUNT);
                }
                return BuildState.IDLE;
            }
            default -> {
                // RUN
            }
        }

        boolean done = false;
        boolean failed = false;
        try{
            SimpleBrain.resetLegacyNoOre();
            done = SimpleBrain.runLegacyStage(team, core);
        }catch(Throwable error){
            arc.util.Log.err("[aimining] legacy-stage 阶段 @ 出错", stage, error);
            failed = true;
        }
        if(done){
            aiLog("阶段完成：" + SimpleBrain.legacyStageName(stage), "stage-done", team, stage);
            SimpleBrain.advanceLegacyStage();
            return BuildState.QUEUED; // 阶段推进了，本轮不再排新计划（也挡住后面的组件）
        }
        if(SimpleBrain.legacyNoOre()){
            aiLog("阶段缺矿跳过：" + SimpleBrain.legacyStageName(stage), "stage-skip", team, stage);
            SimpleBrain.advanceLegacyStage();
            return BuildState.QUEUED;
        }
        if(failed){
            // 旧实现：异常也算一次失败尝试，累计到 MAX_STAGE_ATTEMPTS 后跳过该阶段。
            SimpleBrain.bumpLegacyStageAttempts();
            if(SimpleBrain.legacyStageAttempts() > SimpleBrain.legacyMaxStageAttempts()){
                aiLog("阶段连续失败跳过：" + SimpleBrain.legacyStageName(stage), "stage-skip", team, stage);
                SimpleBrain.advanceLegacyStage();
            }
            return BuildState.QUEUED;
        }
        SimpleBrain.bumpLegacyStageAttempts();
        if(SimpleBrain.legacyStageAttempts() > SimpleBrain.legacyMaxStageAttempts()){
            aiLog("阶段连续失败跳过：" + SimpleBrain.legacyStageName(stage), "stage-skip", team, stage);
            SimpleBrain.advanceLegacyStage();
            return BuildState.QUEUED;
        }
        // 本轮没有排上任何计划（阶段在等自己的工地完工）：按契约返回 IDLE 让位，
        // 不能拿"队列非空"冒充 QUEUED——那会让管线误判"本轮有推进"并清空 stuckTicks。
        return team.data().plans.isEmpty() ? BuildState.IDLE : BuildState.QUEUED;
    }

    /**
     * heldCu 近似口径：核心以外建筑（钻机/带子/工厂）里积压的铜。
     *
     * 与无头报告 `ServerMiningTest` 的 heldCu 同口径（已知近似，见 docs/headless-harness.md）；
     * spec:109 字面是"工程单位已领未用"，建筑内积压是它在 Java 侧唯一能量到的等价量，
     * 比"不扣"更保守（不会把已占用的铜重复算成可用预算）。
     */
    private static int heldCopper(Team team) {
        int held = 0;
        for(mindustry.gen.Building building : team.data().buildings){
            if(building.items != null && !(building instanceof CoreBuild)){
                held += building.items.get(Items.copper);
            }
        }
        return held;
    }

    /** 适配器日志：保留旧 JSONL 事件（stage-done/stage-skip）+ 新 [aimining] legacy-stage 标签。 */
    private static void aiLog(String message, String event, Team team, int stage) {
        arc.util.Log.info("[aimining] legacy-stage @", message);
        JsonlLog.event(event, "team", team.name, "stage", stage,
                "name", SimpleBrain.legacyStageName(stage));
    }
}
