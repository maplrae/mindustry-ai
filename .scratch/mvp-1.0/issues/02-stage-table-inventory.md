# 旧阶段表与经济组件重叠/军工依赖清单调研

Type: research
Status: resolved
Blocked by:

## Question

为设计“统一组件化建造管线与旧阶段表退役方案”（并明确军工恢复范围），精确盘点当前代码：
1. `src/mindustryai/ai/SimpleBrain.java` 中 61 个阶段（编号 0–60）的完整清单：每个阶段建什么、入场条件、跳过的资源/前置原因；指出哪 24 个阶段被 `MILITARY_ENABLED=false` 在 `isMilitaryStage()` 中跳过。
2. `EconomyModules` 与 `MiningComponent` / `ProcessingComponent` / `PowerComponent` / `KilnComponent` 当前各自覆盖哪些建筑与功能，与旧阶段表哪些阶段功能重叠、哪些旧阶段完全没有组件对应（如第二矿线、水泵/蒸汽发电、电池、钛线、分矿、备用核心）。
3. `MILITARY_ENABLED=false` 或 `MINING_ONLY=true` 还在哪些非阶段表位置截断了逻辑（例如 `ensureFactoryProduction`、`ensureReactive`、`ensureKeyStructures`、`FreeBuilder`、`AvatarManager`、军队网络预训练等），恢复军工时这些截断点分别控制什么。
4. 军工建造链（地面工厂、空军工厂、T1/T2 单位、散射炮/双管炮/电弧炮/Lancer、墙、维修器、电网）各自依赖的输入材料、电力容量、供料线与放置位置逻辑，当前代码已经实现了哪些、哪些只是旧阶段表里的硬编码顺序。

输出中文 Markdown 调研报告到 `.scratch/mvp-1.0/research/02-stage-table-inventory.md`，引用具体文件与行号，不改 `src/` 代码。

## Answer

- **61 阶段与军事索引核验**：`STAGE_NAMES` 在 `SimpleBrain.java:230-247`（0–60 共 61 个）；`isMilitaryStage()`（`:635-641`）精确包含 **24 个**：`10–14`（5 个）、`17`（1 个）、`22–27`（6 个）、`44–45`（2 个）、`47–52`（6 个）、`56–57`（2 个）、`59–60`（2 个），合计 **5+1+6+2+6+2+2 = 24**，确认无误。注意它与 `Phase.java:12-17` 的“军事(28–44)”标签几乎不重合。
- **阶段推进与跳过机制**：`updateActive`（`SimpleBrain.java:434-595`）每 20 tick/难度跑一次；**只要 `team.data().plans` 非空就直接 return（`:514`）**，阶段计数与 `stageAttempts` 都冻结。`done=true` 或 `noOreThisRound` 或 `++stageAttempts > 300`（第 301 次失败判定）才 `nextStage()`（单次 `stage++` 且清零 attempts，`:620-625`）。
- **`stage-no-ore` 范围比预期窄**：`noOreThisRound` **只由 `mineLine`** 在 `!hasOreNearCore`（核心 130 格内非实心且 BFS 可达矿，`:950-997`）时置位（`:936-938`），因此只有直接调 `mineLine` 的阶段 **3、5、6** 及经 `mineInputLine` 的 **14、31、33、34、41** 等能无矿立即跳过；走 `mineToBox` 的 **0、1、8、11、28、29、36、37** 无矿时要等满 301 次失败。无水面时水泵（39，且要求有窑炉+核心玻璃≥12）和蒸汽机（40）是 helper 内部直接返回 `true` 跳过（`:4527-4538`、`:4562-4565`），无钛（46，仅扫 55 格、需气动钻）同样返回 true 跳（`:4771-4774`）。
- **`isMilitaryStage` 跳过的执行条件**：`MILITARY_ENABLED=false` 时 24 个军事阶段在 `runStage` 首行返回 `true`（`:644-646`），但仍需先通过 `:514` 队列空、builder>0 等前置，按每轮 `stage++` 逐格跳过。`MINING_ONLY=true` 时阶段表完全不执行，`stage` 计数器不动。
- **EconomyModules 注册顺序与短路**：实际顺序为 `Mining → Processing → Power → Kiln`（`EconomyModules.java:14-19`，注释“发电在加工前”已过时），`enabled() && update()` 返回 true 即短路本轮后续所有组件（`:24-30`）。`MiningComponent` 永远启用，基准钻数铜 4 / 铅 2 / 煤 **6**（`baseDrills` 硬编码）/ 沙 2、单矿上限 6（`SimpleBrain.java:1108-1145`），一次只排一条线；`satisfied` 允许单矿连续卡 20 轮后放行（`MiningComponent.java:54-68`）。
- **下游三组件预算与目标**：`ProcessingComponent`（`PROCESSING_ENABLED`）压机目标 2（90铜/30铅预算，第 2 台还要求熔炉已建+核心石墨≥20+离旧压机≥6 格）、熔炉**只建 1 台**（50铜/25铅），都先 `MiningComponent.satisfied` 并给压机 240s 出料冷却防重铺（`ProcessingComponent.java:57-159`）；`PowerComponent` 燃烧发电机**固定封顶 2 台**（预算 70铜/30铅、煤线在核心 10 格内、只分线不另开煤线，`PowerComponent.java:19-28`）；`KilnComponent` 窑炉 1 台（90铜/**60石墨（30×2 保留一倍）**/40铅，要求已有发电机，`KilnComponent.java:42-64`）。
- **与阶段表重叠汇总**：组件覆盖阶段 **0,1**（矿线）、**2,4**（首台压机/熔炉）、**3,5,6** 和 **31,33,34**（煤/沙供料，但优先分路由器支线而非新矿线）、**7,8,15**（前 2 台燃烧发电机）、**30,31**（第 2 压机，门槛不同）、**35–38**（窑炉+料线+出料）、部分覆盖 **53–55**（钻机数量逻辑改为 `miningNeed`，且 `maybeUpgradeDrills` 在 `:494` 于 MINING_ONLY 分支前仍会跑）。**第 2 硅熔炉（32）无组件覆盖**（仅维护期 `maintain` 裸补）。
- **完全无组件对应的阶段**：电力节点扩展 **9,16**（节点只在给熔炉/窑炉接电时作中继顺带排 1–3 个，没人保证补到 3 个基础节点）、**21 扩到 6 台燃烧发电机**与 **43 电池**、**39–42 水泵/蒸汽/水管**（蒸汽机 5.5/s 是最大单电源）、**46 钛矿线**（Lancer 30钛、钛墙、Nova 20钛都卡这里）、**18,20,28,29 分矿/第二平行矿线**、**19 备用核心扩张**（维护期只在 `cores < peakCores` 重建）、以及全部军工建筑与供弹/前线设施（10–14,17,22–27,44–45,47–52,56–57,59–60）。
- **非阶段表开关截断点很多**：`MINING_ONLY` 和 `MILITARY_ENABLED` 都是 `ModSettings.java:38,47` 的 `public static final` 编译期常量（当前 `false`/`true`），改值必须重编译。`MINING_ONLY` 还控制 `ensureFactoryProduction`/`ensureReactive` 调用（`SimpleBrain:488`）、`ensureKeyStructures` 裸兜底压机熔炉（`:507`，只在 `!MINING_ONLY && !MILITARY_ENABLED` 跑）；`MILITARY_ENABLED=false` 还关闭 `ensureFactoryProduction`（`:1671`）、`ensureReactive`（`:4812`，防空/地面防御/缺电补电上限 12/缺料补机全部停摆）、`maintain` 里约 20 处军工补建（`:2468-2672`）、`FreeBuilder` 维修器（`FreeBuilder.java:68`，太阳能不受限）、`RoleManager` 的 `ArmyCommander`/`OrderExecutor`/`AllyOrders`、敌方 `rtsAi`/`aiCoreSpawn` 和自动代打、`MindustryAIMod.java:43,58` 的 `WorldModel`/`ArmyTactics` 后台预训练、`AvatarManager.java:103` 代打逻辑（含辅助建造）。布局网络和 NN v2（`nnEnabled()`）不受 `MILITARY_ENABLED` 影响。
- **两种典型 tick 组合差异**：`MINING_ONLY=true, MIL=false` 只跑 builder 维护/派工、钻机石墨≥100 升级、`reconcilePlans` 和 4 个经济组件（无 `maintain`、无 `FreeBuilder`、不推进 `stage`）；`MINING_ONLY=false, MIL=false` 则先 `miningTargetsMet` 再把 `stage<2` 强推到 2，沿阶段表跑所有非军事项（包括 21 六台发电机、28–38 第二套冶炼、39–43 水电、46 钛、58 太阳能），走完后进维护期 `EconomyModules.update` + `maintain` + `FreeBuilder`（不含维修器）。两种情况下军队/RTS 都关闭。
- **军工建造链实现度普遍是“裸放置 + 分离的供料函数”，缺乏统一接电**：地面/空军工厂、重构器、炮塔绝大多数走 `placeStructure(s)`（`SimpleBrain:793-880`）或“靠近 `powerReference` 2–6 格”裸放，**不调用 `placePoweredStructure`**（后者目前只服务硅熔炉和窑炉）。`powerNode` 激光半径 6 格，而按节点参考框切比雪夫半径 2–6 放置 3x3 工厂/重构器很容易超出连线距离断电。
- **各军工项供料与电力现状**：双管炮（35铜、不耗电）+ `feedTurrets(duo, copper)`（路由器簇或钻机线）最完整；散射炮（85铜+45铅）在阶段 14 有铅线，但 `feedTurrets` 从不传 scatter，`ensureReactive` 在 stage 13–60 间插队补的散射炮只能靠偶发逻辑补铅（`maintain` 须 `stage>=61` 才跑）；电弧炮（3.3电/台）无弹药只需贴节点，目标在阶段 27 是 **2 台**、阶段 45 才补到 **6 台**；Lancer（30钛+6电/台）和维修器在 `FreeBuilder` 里只是裸放不查接电。
- **工厂生产配置机制**：`ensureFactoryProduction`（`SimpleBrain:1670-1691`）只在 `UnitFactoryBuild.currentPlan == -1` 时兜底选第一个 `unlockedNow()` 的计划（即地面默认 Dagger、空军默认 Flare），不做兵种结构决策，且被 `!MINING_ONLY` 和 `MILITARY_ENABLED` 双门控。`feedFactories` 固定给地面工厂供**硅+铅**（恰好满足 Dagger 10硅+10铅，但 Crawler 需煤、Nova 需钛均不供），给空军工厂只供**硅**（Flare 15硅够、Mono 30硅+15铅差铅）。
- **`ArmyCommander` 期望与 T2 条件**：只接管 `unit.isCommandable() && unit.type.buildSpeed <= 0f && (targetGround || targetAir)` 的战斗单位（排除工程单位和 Mono 等采矿/工程机，不生成免费单位，`ArmyCommander.java:142-148`），用原版 `CommandAI` 下发集结/防守/进攻坐标，消费 `OrderBus` 玩家/LLM 指令；T2 升级是它主动挑血量 ≥60%、`reconstructor.hasUpgrade` 的单位下发 `enterPayloadCommand` 走进**第一台 `additiveReconstructor`**，前提是该重构器 `power.status >= 0.01` 且自带库存有 **`40 × buildCostMultiplier` 的硅和石墨**（`ArmyCommander.java:298-412`）。
- **给 Ticket 05 最重要的架构约束**：① 退役旧阶段表不能只改 `MINING_ONLY`，必须同步处理 21/28–43/46/58 等“非军事但非组件”的旧阶段去留，并统一 `MILITARY_ENABLED` 的外层军队门控（或拆分“军工建造开关”与“军队指挥开关”）；② 电力缺口是军工第一瓶颈（`PowerComponent` 2 台燃烧机仅 2/s，而工厂 1.2+1.2、重构器 3、arc 3.3×6、Lancer 6×2），新军工组件应复用 `placePoweredStructure`/`findPowerNodePath`（≤3 节点接力、5.5 格间距）并纳入发电扩容/电池；③ 遵循 `EconomyComponent.update` 契约（排不上计划返回 false 让位、避免用全局队列空或 `MiningComponent.satisfied` 造成新的死锁，同时注意 `:514` 队列闸门将所有建造串行化）；④ 补齐钛矿组件/来源与按当前 `currentPlan` 配方的动态供料（替代硬编码硅+铅/只供硅）；⑤ 不要直接用 `FreeBuilder.place` 建耗电军工（它只裸放单块、注释宣称的连线并未实现）。
- [完整调研报告](../research/02-stage-table-inventory.md)
