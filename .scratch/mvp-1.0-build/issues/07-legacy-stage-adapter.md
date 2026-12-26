# 07: Legacy Stage Adapter Isolation

**What to build:** 把尚未迁移的非军事旧阶段表包进最末位的 `LegacyStageAdapter`（受严格预算和 30 铜底线约束），跳过旧分矿阶段 18/20/28/29 与 24 个军事阶段，使新组件管线与旧阶段表暂时隔离运行、互不双轨抢料。

**Blocked by:** 05, 06

**Status:** done

- [x] `LegacyStageAdapter` 作为最末位组件接入新调度器：注册在 `EconomyModules` 最后一位；只有前面组件都没排上计划（`team.data().plans` 为空）时才推进；判据在纯 Java `schedule/LegacyStagePlan`（`decide`）
- [x] 旧分矿阶段 18/20/28/29 与 24 个军事阶段在适配器中被跳过：`LegacyStagePlan.isAdapterStage` / `nextAdapterStage`（61 阶段覆盖 33 个适配器阶段、跳过 4 分矿 + 24 军事）
- [x] 适配器受预算和 30 铜预留底线约束（`LegacyStagePlan.budgetAllows` 走 `CopperBudget` CORE_CHAIN 且不享受“铜在涨放宽 3/4”，含 heldCu 扣减与 30 底线）；不绕过组件优先级（排最末位 + `decide` 先判 pipelineBusy）
- [x] 现有 `test-ai.ps1` 全绿（329+55+13=397）；适配器命中/让位行为测试：`AiBrainTest.testLegacyStagePlan` 22 项（跳过规则、nextAdapterStage 跳转、预算含 heldCu/不放宽、decide 的四态）
- [x] 迁移清单注释（`LegacyStageAdapter` 类 javadoc）：Contract 阶段（票 24）要删除的 `runStage` 61 case、`STAGE_NAMES`/`StageGates.NAMES`、`stage`/`stageAttempts`/`nextStage()`、`mineDistant`、`ensureKeyStructures`、`maintain` 已迁移补建、`updateActive` 旧阶段推进、`StageGates`/`LegacyStagePlan` 与 `stageCostCopper` 估算表