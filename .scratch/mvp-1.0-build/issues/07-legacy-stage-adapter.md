# 07: Legacy Stage Adapter Isolation

**What to build:** 把尚未迁移的非军事旧阶段表包进最末位的 `LegacyStageAdapter`（受严格预算和 30 铜底线约束），跳过旧分矿阶段 18/20/28/29 与 24 个军事阶段，使新组件管线与旧阶段表暂时隔离运行、互不双轨抢料。

**Blocked by:** 05, 06

**Status:** done

- [x] `LegacyStageAdapter` 作为最末位组件接入新调度器：注册在 `EconomyModules` 最后一位；只有前面组件都没排上计划（`team.data().plans` 为空）时才推进；判据在纯 Java `schedule/LegacyStagePlan.decide`（生产调用点：适配器 `update`）
- [x] 旧分矿阶段 18/20/28/29 与 24 个军事阶段在适配器中被跳过：单一表在 `StageGates.isMigratedMiningStage` / `adapterSkips` / `isMilitary`；`LegacyStagePlan.isAdapterStage` / `nextAdapterStage`（61 阶段覆盖 33 个、跳过 4 分矿 + 24 军事）；运行时组件开关关闭的阶段由 `nextRunnableStage` 一并跳过
- [x] 适配器受预算和 30 铜预留底线约束（`LegacyStagePlan.budgetAllows` 走 `CopperBudget` CORE_CHAIN 且固定不放宽 3/4，含 heldCu 扣减与 30 底线；成本表 `stageCostCopper` 按官方造价：核 19=1000、第二压机=150、第二熔炉=60…）；不绕过组件优先级（排最末位 + `decide` 先判 pipelineBusy，返回 true 时调用方结束本轮）
- [x] 现有 `test-ai.ps1` 全绿（342+55+13=410）；适配器命中/让位行为测试：`AiBrainTest.testLegacyStagePlan` 39 项（跳过规则、nextAdapterStage/nextRunnableStage 跳转、预算含 heldCu 且不放宽、decide 四态、重阶段节流、成本表官方数字）
- [x] 迁移清单注释（`LegacyStageAdapter` 类 javadoc）：`runStage` 61 case、`STAGE_NAMES`/`StageGates`、`stage`/`stageAttempts`/`nextStage()`、`mineDistant`、`ensureKeyStructures`、`maintain` 已迁移补建、`updateActive` 旧阶段推进与 `Phase` 派生、legacy 适配入口块与 `heavyTimer` 等、`LegacyStagePlan`、`legacy-0.6` 预设执行路径（`ModSettings.legacyPipeline`/`BuildPreset.LEGACY_0_6`）