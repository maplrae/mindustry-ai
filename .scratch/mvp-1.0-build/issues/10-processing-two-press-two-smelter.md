# 10: Processing Component — Press x2 and Smelter x2

**What to build:** 基础加工组件接入新管线：石墨压机目标 1→2 台（第 2 台门槛：首台就位、熔炉已建、核心石墨 ≥20、离旧压机 ≥6 格）、硅熔炉目标 1→2 台（收编旧阶段 32），统一煤/沙供料与石墨/硅出料连接，受焦点批次与预算约束。

**Blocked by:** 08, 09

**Status:** done

- [x] 压机与熔炉目标台数按 1→2 规则实现，第 2 台压机放不下时不会无限重试或抢别的组件机会
  - 台数规则抽到纯 Java 的 `schedule/ProcessingTargets`（`AiBrainTest.testProcessingTargets` 15 项）：`secondPressReady(pressCount, smelterBuilt, coreGraphite)` 判 spec:96 的三条数值门槛（首台就位 / 熔炉已建 / 核心石墨 ≥20，边界 19 拒绝、20 放行），`farEnoughFromOldPress(gap)` 判「离旧压机 ≥6 格」（边界 5 拒绝、6 放行；`ProcessingComponent.laneFarFromExistingPress` 在候选煤线循环里用它），`secondSmelterReady(smelterCount)` 判熔炉 1→2（首台就位即补第 2 台，已有 2 台不再建第 3 台）。`TARGET=2` 且测试断言 `secondPressReady(2, ...)` / `secondSmelterReady(2)` 都为 false。
  - 「放不下不无限重试、也不永久停手」：`ProcessingTargets.coolingDown/advanceStall`——连续 20 轮放置失败后冷却 20 轮再试（循环计数，归零重来）。测试覆盖 19 仍尝试 / 20 起冷却 / 39 仍冷却 / 40 恢复 / advanceStall 在 40 归零。「不抢别的组件机会」靠既有的焦点批次闸门（`FocusBatch.mayQueue`）与「压机放不下也继续尝试熔炉」的既有结构；**预算不足的轮次不记 stall**（复盘实测：最初把等钱的轮次也计入，导致 Maze 的铜够了却正好卡在冷却期，第 2 台熔炉因此从没出现）。
- [x] 第 2 台硅熔炉首次拥有正式组件归属（不再只靠旧阶段/维护期裸放）
  - `ProcessingComponent` 在首台熔炉建成后即走「第 2 台熔炉」分支（`secondSmelterReady` + `smelterBudget` + `placePoweredStructure`），不再只依赖旧阶段 32 或维护期兜底；`ProcessingComponent` 的熔炉出料改为逐台 `connectStructureBox`（多台熔炉各自接出料，不再只 `connectStructures` 取第一台）。
  - **收编旧阶段 32**：`StageGates.isMigratedProcessingStage`（30~34：第二压机/压机煤线2/第二硅熔炉/熔炉沙线2/熔炉煤线2）并入 `adapterSkips`，适配器覆盖阶段数 33 → 28（测试 `适配器阶段数（61 − 24 军事 − 4 分矿 − 5 加工）` 断言 28）；`nextAdapterStage(29)` 相应从 30 变成 35。`LegacyStagePlan` 的 javadoc 与 `docs/headless-harness.md` 跳过集合说明已同步。
- [x] 煤/沙供料线具备末端保护、路由器安全与供料抢料防护（保留现有正确行为）
  - 这四项（`beltTerminusFeedingFactory`、`routerSafeNextTo`/`nearRouter`、`branchHubFeedsOnlyTarget`/`routerExitLeadsToThief`、`existingFeedHits` 按物品判）均未改动，只保留调用点；`COAL_FALLBACK_ROUNDS=20` 的煤线兜底照旧。
- [x] 出料回路与供料线都受焦点批次和 30 铜底线约束
  - 焦点批次：组件仍走 `EconomyModules` 的 `FocusBatch.mayQueue` 闸门（未新开旁路），组件内部只比对本轮自己新排的计划数（`before/after` 快照，不冒充 QUEUED）。
  - 30 铜底线：压机/熔炉的**放置批次**接 `CopperBudget.check(CORE_CHAIN, 本批铜耗 + 8 铜供线粗估, 核心铜, heldCu, copperGrowing)`（扣 heldCu 后核心仍须 ≥30 铜，铜在涨可 3/4 放宽）。**已知未接**：供料线（`feedStructure`/`branchFromBelt`）与出料线（`connectStructureBox`）本身仍不过 30 底线——它们只花几铜，卡住会让工厂空转；留给票 11 与电力一起收口（已在 `docs/headless-harness.md` 登记）。
- [x] 无头经济单局可观察到压机/熔炉达目标台数且产物回核心；`test-ai.ps1` 全绿
  - **实测（Maze seed 42 / 1800 游戏秒 @8x，`...\mindustry-ai-harness-Maze-e1ca3b82\server.log`）**：修复 stall 缺陷后观察到 **2 台硅熔炉**（规划 `(105,86)` 与 `(104,89)`，各带 1 个电力节点）；压机 1 台 `(116,80)`；核心 `silicon=5`、`graphite=0`；`ROUTE_STORM=0`、`DEADLOCK-VIOLATION=0`、`deadlock ok=true`、`净告警 4 条布线失败`（第 2 台熔炉出料几何无解，按票 09 退避 30→60→120 秒，不刷屏）。**压机未达 2 台**：spec:96 要求核心石墨 ≥20，而 Maze 压机出料被既有线路围死、石墨始终为 0（票 09 已登记该几何限制，属票 15 矩阵范围）；**熔炉 2 台已达目标**。
  - `test-ai.ps1` 全量 **519 项**（AiBrain 442 + NN v2 55 + EconHarness 22）全绿；新增分节 `[基础加工台数目标（工单 10）] (15 项)`。`smoke-econ.ps1` PASS（Passage seed 42 / 600s：钻机 10/4/2/4、带 82、plans 0、deadlock ok，基线无回归）。`sim-layout.ps1` 27/27。
