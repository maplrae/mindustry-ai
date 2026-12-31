# 10: Processing Component — Press x2 and Smelter x2

**What to build:** 基础加工组件接入新管线：石墨压机目标 1→2 台（第 2 台门槛：首台就位、熔炉已建、核心石墨 ≥20、离旧压机 ≥6 格）、硅熔炉目标 1→2 台（收编旧阶段 32），统一煤/沙供料与石墨/硅出料连接，受焦点批次与预算约束。

**Blocked by:** 08, 09

**Status:** partial

> **Status 说明（复盘 10 登记）**：本票的规则、预算与节流机制已实现并有离线测试，
> 第 2 台硅熔炉在无头局里确实建到了目标台数；但**两项验收未达成**（下方未勾选的两项），
> 因此不写 `done`。按 `test-ai.ps1` 的 `TICKET STATUS GUARD` 约定：`done` 必须全部验收项勾选。
> 未达成项的归属：① 供料线/出料线的 30 铜底线 → 票 11（电力扩容）一起收口；
> ② 压机未达目标台数（无头局 0 台）→ 票 15 经济矩阵 + 票 10 的布局后续。

- [x] 压机与熔炉目标台数按 1→2 规则实现，第 2 台压机放不下时不会无限重试或抢别的组件机会
  - 台数规则抽到纯 Java 的 `schedule/ProcessingTargets`（`AiBrainTest.testProcessingTargets` 15 项）：`secondPressReady(pressCount, smelterBuilt, coreGraphite)` 判 spec:96 的三条数值门槛（首台就位 / 熔炉已建 / 核心石墨 ≥20，边界 19 拒绝、20 放行），`farEnoughFromOldPress(gap)` 判「离旧压机 ≥6 格」（边界 5 拒绝、6 放行；按**新压机自己的格子**量：`SimpleBrain.placeStructureNear(..., minGapTo)` → `farFromExisting`），`secondSmelterReady(smelterCount)` 判熔炉 1→2（首台就位即补第 2 台，已有 2 台不再建第 3 台）。`TARGET=2` 且测试断言 `secondPressReady(2, ...)` / `secondSmelterReady(2)` 都为 false。
  - 「放不下不无限重试、也不永久停手」：`ProcessingTargets.coolingDown/advanceStall`——连续 20 轮放置失败后冷却 20 轮再试（循环计数，归零重来）。测试覆盖 19 仍尝试 / 20 起冷却 / 39 仍冷却 / 40 恢复 / advanceStall 在 40 归零。「不抢别的组件机会」靠既有的焦点批次闸门（`FocusBatch.mayQueue`）与「压机放不下也继续尝试熔炉」的既有结构；**预算不足的轮次不记 stall**（复盘实测：最初把等钱的轮次也计入，导致 Maze 的铜够了却正好卡在冷却期，第 2 台熔炉因此从没出现）。
- [x] 第 2 台硅熔炉首次拥有正式组件归属（不再只靠旧阶段/维护期裸放）
  - `ProcessingComponent` 在首台熔炉建成后即走「第 2 台熔炉」分支（`secondSmelterReady` + `smelterBudget` + `placePoweredStructure`），不再只依赖旧阶段 32 或维护期兜底；`ProcessingComponent` 的熔炉出料改为逐台 `connectStructureBox`（多台熔炉各自接出料，不再只 `connectStructures` 取第一台）。
  - **收编旧阶段 32**：`StageGates.isMigratedProcessingStage`（30~34：第二压机/压机煤线2/第二硅熔炉/熔炉沙线2/熔炉煤线2）并入 `adapterSkips`，适配器覆盖阶段数 33 → 28（测试 `适配器阶段数（61 − 24 军事 − 4 分矿 − 5 加工）` 断言 28）；`nextAdapterStage(29)` 相应从 30 变成 35。`LegacyStagePlan` 的 javadoc 与 `docs/headless-harness.md` 跳过集合说明已同步。
- [x] 煤/沙供料线具备末端保护、路由器安全与供料抢料防护（保留现有正确行为）
  - 这四项（`beltTerminusFeedingFactory`、`routerSafeNextTo`/`nearRouter`、`branchHubFeedsOnlyTarget`/`routerExitLeadsToThief`、`existingFeedHits` 按物品判）均未改动，只保留调用点；`COAL_FALLBACK_ROUNDS=20` 的煤线兜底照旧。
- [ ] 出料回路与供料线都受焦点批次和 30 铜底线约束（**部分完成**：放置批次已接，出料/供料线本身未接）
  - 焦点批次：**满足**。组件仍走 `EconomyModules` 的 `FocusBatch.mayQueue` 闸门（未新开旁路），组件内部只比对本轮自己新排的计划数（`before/after` 快照，不冒充 QUEUED）。
  - 30 铜底线：**仅压机/熔炉的放置批次**接 `CopperBudget.check(CORE_CHAIN, 建筑造价 + 8 铜供线粗估, 核心铜, heldCu, copperGrowing)`；扣 heldCu 后核心仍须 ≥30 铜；**3/4 放宽只给首台**（spec:110「首台核心链」；第 2 台起全额满足）。**未接**：供料线（`feedStructure`/`branchFromBelt`）与出料线（`connectStructureBox`）本身不过 30 底线——它们只花几铜（一条 13 格出料线 = 13 铜 + 退避），卡住会让刚建好的工厂空转，与 spec 的意图相悖；留给票 11 与电力一起收口（已在 `docs/headless-harness.md` 登记）。**这一项按评审判定为未完整满足，故不勾选。**
- [ ] 无头经济单局可观察到压机/熔炉达目标台数且产物回核心；`test-ai.ps1` 全绿（**部分完成**：熔炉 2 台、压机 0 台）
  <!-- evidence: log=Maze-e1ca3b82 presses=0 smelters=2 route=4 violations=0 deadlock=true -->
  <!-- evidence: log=Maze-3bf42aa3 presses=0 smelters=2 route=3 violations=0 deadlock=true -->
  - **实测（Maze seed 42 / 1800 游戏秒 @8x，两局：`...\mindustry-ai-harness-Maze-e1ca3b82\server.log` 与修正后的 `...\mindustry-ai-harness-Maze-3bf42aa3\server.log`）**：观察到 **2 台硅熔炉**（规划 `(105,86)` 与 `(104,89)`，各带 1 个电力节点）——达到 spec:96 的熔炉目标 2 台；**压机 0 台**（两局都没有 `规划 graphite-press`，终局 dump 亦无 `graphite-press`；加 30 铜底线之前的票 09 局有 1 台 `(116,80)`，但那是票 09 的证据，不能作为本票的依据）。核心 `silicon=5`、`graphite=0`、`ROUTE_STORM=0`、`DEADLOCK-VIOLATION=0`、`deadlock ok=true`、3~4 条布线失败告警（第 2 台熔炉出料几何无解，按票 09 退避 30→60→120 秒，不刷屏）。**压机未达 2 台且本局 0 台**：本票新增的 30 铜底线门（首台 75 + 8 供线估 + 30 底线 + heldCu，涨铜 3/4 放宽后仍约 93）把 Maze 的压机推迟到了 1800 秒之后（两局核心铜峰值 78 / 73）——这是**本票引入的行为变化，尚未解决**；另外 spec:96 第 2 台要求核心石墨 ≥20，而 Maze 压机出料被既有线路围死、石墨始终 0（票 09 已登记该几何限制）。
  - `test-ai.ps1` 全量 **519 项**（AiBrain 442 + NN v2 55 + EconHarness 22）全绿；新增分节 `[基础加工台数目标（工单 10）] (15 项)`。`smoke-econ.ps1` PASS（Passage seed 42 / 600s：钻机 10/4/2/4、带 82、plans 0、deadlock ok，基线无回归）。`sim-layout.ps1` 27/27。
