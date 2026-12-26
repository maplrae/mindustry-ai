package mindustryai.ai;

import mindustry.content.Items;
import mindustry.game.Team;
import mindustry.world.blocks.storage.CoreBlock.CoreBuild;
import mindustryai.ModSettings;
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
 * - 不绕过组件优先级：它排在最末位，前面任何组件排上计划本轮就返回 false 让位。
 *
 * 迁移清单（Contract 票 24 删除本类时一并清理）：
 * - {@code SimpleBrain.runStage()} 整个 switch（61 个 case）；
 * - {@code SimpleBrain.STAGE_NAMES} / {@code StageGates.NAMES}；
 * - {@code SimpleBrain.stage}/{@code stageAttempts} 字段与 {@code nextStage()}；
 * - {@code SimpleBrain.mineDistant()} 环带函数、{@code ensureKeyStructures()}、
 *   {@code maintain()} 里已迁移的补建逻辑；
 * - {@code SimpleBrain.updateActive} 里的旧阶段推进循环；
 * - 本类 {@link #stageCostCopper(int)} 的估算表与全部适配入口；
 * - {@code StageGates}/{@code LegacyStagePlan} 纯 Java 判定类。
 */
public final class LegacyStageAdapter implements EconomyComponent {

    @Override
    public String name() {
        return "旧阶段适配器";
    }

    /**
     * 是否启用：非 economy-only 预设才跑旧阶段表（economy-only 由新经济组件管线独占）。
     * 军事阶段是否跑另由 {@code StageGates}/{@code legacy-0.6} 决定，本适配器只跑非军事阶段。
     */
    @Override
    public boolean enabled() {
        return !ModSettings.economyOnly();
    }

    /**
     * 推进一步。本组件排在管线最末位（{@link EconomyModules}），
     * 前面的组件本轮排上计划（plans 非空）或返回 true 时不会被调到。
     *
     * @return true 表示本轮排上了计划（或正在等自己刚排的阶段建完）
     */
    @Override
    public boolean update(Team team, CoreBuild core) {
        // 最末位护栏：其它组件已经排了计划就严格让位（不抢料、不抢工程单位）。
        if(!team.data().plans.isEmpty()){
            return false;
        }

        int stage = SimpleBrain.legacyStage();
        int next = LegacyStagePlan.nextAdapterStage(stage);
        if(next >= StageGates.STAGE_COUNT){
            // 没有可跑的旧阶段了：把阶段号推到表尾，让 updateActive 进入维护期分支。
            if(stage < StageGates.STAGE_COUNT){
                SimpleBrain.setLegacyStage(StageGates.STAGE_COUNT);
            }
            return false;
        }

        // 军事阶段/18/20/28/29 在适配器里直接跳过（不执行、不耗预算）。
        if(next != stage){
            SimpleBrain.setLegacyStage(next);
            stage = next;
        }

        // 重阶段（46 钛矿线等）扫描重：与旧实现一样按 heavyTimer 60 tick 节流。
        if(SimpleBrain.legacyHeavyStage(stage) && !SimpleBrain.legacyHeavyReady()){
            return false;
        }

        // 严格预算：本阶段预估铜耗 + 30 底线（不享受"铜在涨放宽 3/4"）。
        int cost = stageCostCopper(stage);
        if(!LegacyStagePlan.budgetAllows(cost, SimpleBrain.coreCopper(team), heldCopper(team), false)){
            return false;
        }

        boolean done;
        try{
            SimpleBrain.resetLegacyNoOre();
            done = SimpleBrain.runLegacyStage(team, core);
        }catch(Throwable error){
            arc.util.Log.err("[aimining] legacy-stage 阶段 @ 出错", stage, error);
            return false;
        }
        if(done){
            aiLog("阶段完成：" + SimpleBrain.legacyStageName(stage));
            SimpleBrain.advanceLegacyStage();
            return false; // 阶段推进了，本轮不再排新计划
        }
        if(SimpleBrain.legacyNoOre()){
            aiLog("阶段缺矿跳过：" + SimpleBrain.legacyStageName(stage));
            SimpleBrain.advanceLegacyStage();
            return false;
        }
        SimpleBrain.bumpLegacyStageAttempts();
        if(SimpleBrain.legacyStageAttempts() > SimpleBrain.legacyMaxStageAttempts()){
            aiLog("阶段连续失败跳过：" + SimpleBrain.legacyStageName(stage));
            SimpleBrain.advanceLegacyStage();
        }
        return !team.data().plans.isEmpty();
    }

    /** 适配器本阶段预估铜耗（保守估算；30 底线由 {@link LegacyStagePlan#budgetAllows} 再加）。 */
    static int stageCostCopper(int stage) {
        // 建筑阶段按官方造价；物流/供料阶段按几段传送带 + 分线器估算。
        return switch(stage){
            case 2, 4 -> 75;   // 压机 / 熔炉（铜 75 / 50，这里取上界）
            case 7, 15, 21 -> 70; // 燃烧发电机
            case 35 -> 90;     // 玻璃窑炉
            case 39 -> 25;     // 水泵
            case 40 -> 50;     // 蒸汽发电机
            case 43 -> 40;     // 电池组
            default -> 12;     // 矿线/传送带/节点等
        };
    }

    /** 工程单位已领未用的铜（核心以外建筑里的铜，口径与无头报告 heldCu 一致）。 */
    private static int heldCopper(Team team) {
        int held = 0;
        for(mindustry.gen.Building building : team.data().buildings){
            if(building.items != null && !(building instanceof CoreBuild)){
                held += building.items.get(Items.copper);
            }
        }
        return held;
    }

    /** 适配器日志前缀（统一标签，便于无头脚本按 [aimining] legacy-stage 过滤）。 */
    private static void aiLog(String message) {
        arc.util.Log.info("[aimining] legacy-stage @", message);
    }
}
