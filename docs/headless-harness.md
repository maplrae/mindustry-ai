# 无头跑局底座（harness）

> 无头经济跑局、时间机制、死锁判定与验收矩阵的单一事实来源。改无头计时/加速/判定前先读这里。

[← 返回 README](../README.md) · 测试冒烟清单见 [testing.md](testing.md)

## 跑局底座与时间机制（工单 03）

- **入口**：`.\harness-econ.ps1`（单局或多实例并行）。模块在 `tools/harness/EconHarness.psm1`：`Start-EconRunAsync` / `Wait-EconRun` / `Invoke-EconRun`。
  ```powershell
  # 单局：30 游戏分钟（108,000 tick），加速 8x（约 4 分钟墙钟）
  .\harness-econ.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Ticks 108000 -Speed 8
  # 快速冒烟
  .\harness-econ.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Ticks 1800 -Speed 4
  # 4 个实例并行（Spec: Map|MapFile|Seed[|Role][|Speed]），各自独立 config/端口/日志
  .\harness-econ.ps1 -Spec "Passage|.tools/.../passage.msav|42","Maze|.tools/.../maze.msav|42","Fork|.tools/.../fork.msav|42","Fortress|.tools/.../fortress.msav|42" -Ticks 108000 -Speed 8 -Parallel 4
  ```
- **计时**：`ServerMiningTest` 不再用墙钟秒。`mindustryai.test.*` 系统属性权威清单（代码里只核对这张表）：
  | 属性 | 含义 | 默认 | 设置入口 |
  |---|---|---|---|
  | `mindustryai.serverTest` | 测试钩子总开关 | false | `install()` 门控 |
  | `mindustryai.test.ticks` | 局时长（tick）；缺省回落 `seconds×60` | 10800（180 游戏秒） | harness `-Ticks` / server-test `-Seconds` |
  | `mindustryai.test.seconds` | 旧口径：游戏秒 ×60 换算 tick | 180 | server-test `-Seconds` |
  | `mindustryai.test.sampleTicks` | 采样间隔（tick） | 1800（30 游戏秒） | 暂无 CLI |
  | `mindustryai.test.speed` | 加速倍率（同步放大 graphics delta） | 1 | harness `-Speed` |
  | `mindustryai.test.team` | 受测队伍名 | sharded | `-Team` |
  | `mindustryai.test.buildSpeed` | `buildSpeedMultiplier`（真实扣料，只是施工快） | 8 | `-BuildSpeed` |
  | `mindustryai.test.seed` | 固定 `Mathf.rand`（仅随机矿脉图有效，见下） | - | `-Seed` |
  | `mindustryai.test.coreUnit` | 是否预置核心原生 Beta 布景 | true | `-NoCoreUnit` 关 |
  | `mindustryai.test.role` | enemy/duel 角色验收模式 | - | `-Role` |
  | `mindustryai.test.roleDisableAt` | N 游戏秒后关角色（验证快照恢复） | 0 | `-RoleDisableAt` |
  | `mindustryai.test.preset` | 建造预设（economy-only / industrial / full-military / legacy-0.6）；缺省沿用 Settings 当前值 | - | `-Preset` |
  | `mindustryai.test.dump` | final 时 dump 传送带 | false | `-Dump` |
  采样 `t=` 表示游戏秒（`tick/60`），同时打印 `tick=`；`done` 行为 `done ticks=… gameSeconds=… wallSeconds=… speed=… tps=…`。
- **加速**：`-Speed N` → `-Dmindustryai.test.speed=N`。每帧（Trigger.update，早于 Logic 的 state.tick 累加）把（MockGraphics 的）`deltaTime` 放大 N 倍（上限 50ms 防大帧跳秒），并把 `Vars.maxDeltaServer` 抬到 `max(4, 4N)`，使 `state.tick` 与 `Time.delta` 同步前进；`firstFrameAfterStart` 重置起始 tick，避免把地图加载帧的超大 delta 计入。实测 `-Ticks 1200 -Speed 4`：ticks≈1200、gameSeconds=20、wall≈5–8s。
- **隔离**：每次运行独立临时目录（`%TEMP%\mindustry-ai-harness-<Map>-<guid>`，含 `config/mods`、`config/maps` 副本）、随机空闲端口（`config port N,host Map survival`，不用 6567）、独立 `server.log`/`server.err.log` 与独立数据目录；`-LogDir` 归档 `server.log`（和 `.err`）到该目录。默认保留现场目录，`-Clean` 成功时清理；失败一律保留。实测 4 实例并行：4/4 `ok=True done=True exit=0`，端口/日志互不干扰。
- **`server-test.ps1`**：保留旧单局入口，改为 `-Seconds` 游戏秒（`ticks=Seconds*60`）+ 自动避开 6567 端口。
- 全程官方 `server-release.jar`，无图形窗口；测试代码只在 `ServerMiningTest`（`-Dmindustryai.serverTest=true` 门控）内生效。
- **单测**：`tools/harness/EconHarness.Tests.ps1`（由 `test-ai.ps1` 调用，22 项）覆盖 done 正则解析、ANSI 剥离、违规标记识别、缺 done/缺日志兜底、端口探测、日志证据汇总——纯函数，不启动 java。
- **证据数字取数**：票面/文档里引用某局的告警与违规计数时，用 `Get-EconLogSummary -LogPath <server.log>`（`EconHarness.psm1`，复盘 09），不要裸 grep。它按行分类：`[W] [mindustry-ai]` 告警（再分 布线 / 分线 / 其它）、`DEADLOCK-VIOLATION` 按规则分桶、`deadlock ok=` 终局判定、`final` 行核心库存、布线告警首末时刻。背景：工单 09 收尾时裸 grep `布线失败` 把 `[W]` 告警、`DEADLOCK-VIOLATION` 行、`VIOLATION-SUMMARY` 行和 `deadlock ok=` 行混在一起（旧版被写成 61 条，实际 40 条 `[W]` + 15 条违规）。
- **时间机制权威事实**（改无头计时/加速前先读这里，不要再反编译）：
  1. `Logic.update`（`.tools/Mindustry-git/core/src/mindustry/core/Logic.java:509/527-528`）：每帧先 `Events.fire(Trigger.update)`（本 mod 测试钩子在这里跑，早于计时累加），再 `state.tick += Core.graphics.getDeltaTime() * 60f`（`state.tick` 是 double，tick 口径 = 60/游戏秒）。
  2. `ServerControl.java:197`：`Time.setDeltaProvider(() -> min(graphics.getDeltaTime()*60, Vars.maxDeltaServer))` —— 游戏实体/`Interval` 用 `Time.delta`，与 `state.tick` 读同一个 `MockGraphics.deltaTime` 字段（包可见，只能反射改；`HeadlessApplication.mainLoop` 顺序为 `listeners.update()` → `graphics.updateTime()`，所以本帧改的 delta 本帧生效、下帧被 updateTime 重置，不会叠加）。
  3. `HeadlessApplication` 有 `renderInterval`（默认 16.6ms sleep）；**缩小它不加速 tick**（tick 仍按真实墙钟 ×60），要加速只能放大 deltaTime（`Vars.maxDeltaServer` 是 public static，需要同步抬到 `max(4, 4N)`）。
  4. 地图加载那一帧 delta 很大（几百毫秒），会把 tick 一次推远 —— `firstFrameAfterStart` 在下一帧重置 `startTick` 基准。
  5. 实测锚点：speed 1 → ~60–80 tps；speed 4 → ~150–240 tps；speed 8 → ~440 tps（多实例争抢 CPU 时略低）。
  6. **`Time.time` 与 arc `Interval.get(id, n)` 的数值单位是 tick**（`Time.toSeconds = 60f`，`Interval.check` 用 `Time.time - times[id] >= n`），不是秒。要“30 游戏秒”得写 `30 * 60`——工单 09 前的 `linkWarnTimer.get(0, 30f)` 注释写“每 30 秒最多记一次”，实际只有 0.5 秒，Maze 日志因此每秒刷两条并触发 `ROUTE_STORM`（复盘 09 登记）。跨游戏秒的判定/限频/退避统一用 `Vars.state.tick`。
- **`-Seed` 边界**：种子只影响带随机过滤器的地图（Maze/Fork/Fortress 等 `randomize()` 会重置 `Mathf.rand`）；Passage/Triad 等固定矿脉图忽略 `-Seed`。多种子矩阵请选随机图。

## 建造调度内核（工单 05）

纯 Java 调度内核（`src/mindustryai/schedule/`，无游戏实体依赖，全部在 `test-ai.ps1` 离线测试，`AiBrainTest.testSchedulerCore` 51 项）。后续工单把四经济组件适配到这套契约（expand 阶段），本文件只登记内核语义：

- **三态契约**（`BuildState.java`）：`QUEUED`（本轮排上新计划，结束本轮遍历）/ `BUSY`（焦点批次仍在施工，不开新批次并结束本轮）/ `IDLE`（无需求/缺前置/买不起，让位后续组件）。
- **焦点批次**（`FocusBatch.java`）：每队一个焦点批次（归属组件 + 提交规模）；剩余计划 ≤`FOCUS_MAX_PLANS`(6) 或完成度 ≥`FOCUS_DONE_RATIO`(70%) 前，其他组件不能开新批次；焦点组件自身 `ownerMayContinue` 不受限；零散收尾（≤6）时紧急组件（抢修电力/核心防御）`isUrgent` 插队；放行后非焦点组件开批转移焦点；`onCleared` 复位。
- **铜预算**（`CopperBudget.java`）：核心铜预留底线 ≥30（扣除本批铜耗与 heldCu）；"铜在涨放宽 3/4"白名单 = CORE_CHAIN（基础加工/电力）与紧急 DEFENSE；FACTORY/ADVANCED/ADVANCED_MINING 全额 + `SAFETY_MARGIN`(30) 安全垫；MINING 不受底线约束只须买得起。
- **优先级**（`ComponentPriority.java`）：静态序 采矿 → 加工/电力同级组 → 防御 → 工厂 → 高级加工 → 高级挖矿；动态提升（只影响新批次派发权）：威胁（≥2 敌战斗单位在半径内或 5 秒内受击）或保底防线未齐 → DEFENSE 升全管线最高；低电 → POWER 升同级组首位（先于加工；rank 介于采矿与加工之间，无并列轮转接缝——评审记录的简化）。
- **电力滞回**（`PowerHysteresis.java`）：**连续 2 次采样** <85% 触发低电保护（spec"连续 <85%"的操作化；解除时清触发计数）；≥95% 保持满 1800 tick（30 游戏秒）解除；85~95% 之间重计保持时长。低电时暂停单位工厂/高级加工/非紧急耗电建筑新建（接线后在组件侧生效），不拆已建成建筑腾电。
- **与 spec 的口径差异（已知/有意，评审记录）**：
  - 紧急插队：spec 原文"队列仅剩零散收尾时允许插队"字面上与普通放行等价；实现操作化为"未放行时紧急组件也可开新批次"（抢修电力/核心防御的实际需求）。
  - FACTORY/ADVANCED/ADVANCED_MINING 安全垫：spec"核心铜 ≥ 预算 + 30"按字面（核心铜不扣 heldCu）检查，剩余 ≥30 底线另行用扣 heldCu 口径保证——两条独立条件，不是此前实现的 60 单条叠加。
  - 3/4 放宽白名单的"基础加工**首台**核心链"限定未表达（API 无首台概念），CORE_CHAIN 档对全部基础加工/电力批次生效——接线时若需首台限定由组件侧自判。
  - "大规模新批次"限定：实现一律挡任何新批次（比 spec 字面更严，安全方向）。
  - 同级组无轮转接缝：POWER/PROCESSING 静态 rank 固定（电力 0.5 介于 0 与 1 之间），"轮转尝试"由未来调用方实现。

## 焦点批次派发与基础采矿接入（工单 08）

工单 08 废除"`team.data().plans` 非空即整轮 return"的全局硬闸：组件自己按三态契约报告，管线用焦点批次闸门决定谁可以开新批次。

- **三态契约**（`EconomyComponent.update` 返回 `BuildState`）：`QUEUED`（本轮排上计划/推进阶段，结束本轮遍历）/ `BUSY`（焦点批次仍在施工，不开新批次并结束本轮）/ `IDLE`（无需求、缺前置、买不起或本轮无成果，让位后续组件）。组件顺序不再手写，由 `EconomyModules.orderByPriority` 按 `ComponentPriority` 静态基准序派生（旧阶段适配器无类别，恒排最末位）。
- **派发闸门**（`schedule/FocusBatch`，纯 Java，可离线测试）：
  - `mayQueue(kind, pendingPlans, urgent)`：没有在途计划 → 任何组件可开批；焦点组件自己 → 可继续补齐自己批次内的断点；焦点批次剩 ≤6（`FOCUS_MAX_PLANS`）或完成度 ≥70%（`FOCUS_DONE_RATIO`）→ 放行；紧急组件可插队；否则让位。
  - **剩余量口径**：焦点批次登记自己排出的计划坐标（`notePlan`/`countPending`），每轮按"还在队列里的**本批次**计划数"同步 `remaining`（`SimpleBrain.planStillQueued`）——用总队列长度同步会把别人的计划算进来，`remaining` 虚高、永远到不了放行阈值，闸门形同虚设。
  - `noteQueued(kind, before, after)`：同一组件继续排 → 规模并入增量；别的组件排 → 焦点转移，规模 = **本轮新排数量**。
  - `batchSizeAllowed`：`FOCUS_MAX_BATCH_BUILDINGS`(6) 是**建筑数**上限（一条 40 格矿线 = 1 钻机 + 40 传送带计划，按计划数算会截断整条线）；超限时整批回滚（`Actuator.remove` 同步清传送带台账，不留孤带/幽灵台账）。注意本上限约束"一次开几个建筑"，不约束带子长度——带长由 `affordableLine`（整条一次买得起）与回本判断约束。
  - 每队一个焦点批次（`SimpleBrain.TeamState.focusBatch`），无头采样行报告 `focus=owner:remaining/total`（remaining ≤ total）。
  - **被闸门挡下的组件不计入本轮成果**：管线以 `BUSY` 收尾（spec:104"焦点批次仍在施工"），不会清 `stuckTicks`、也不会走维护兜底。
- **QUEUED 的判定口径**：组件只看**自己本轮新排的计划数**（对比进入 update 前后的队列长度），不能用"队列非空"冒充——队列里的计划可能是别的组件排的，冒充会让管线在本组件提前收工、后面的组件永远轮不到。
- **基础采矿组件**（`ai/MiningComponent`）：按 `miningNeed` 缺口逐级放宽 30→60→90→130 格选点；远端矿复用同一套 `DrillSites`/`MiningField` 评分、`joinBelt` 并线、`affordableLine` 预算与回本判断——**无远矿特设双轨**（旧 `SimpleBrain.mineDistant` 已删除，其唯一调用点阶段 18 自票 07 起被适配器跳过）。
- **预算口径**：基础采矿是收入来源，spec:109 的 30 铜底线**不**强制约束它（只要求整条线一次买得起——不能铺一半没钱、线接不通）。`CopperBudget` 的底线 + heldCu 口径的现行覆盖面：**基础加工（工单 10：压机/熔炉的放置批次，`CORE_CHAIN` 档，铜在涨可 3/4 放宽）** 与旧阶段适配器（`LegacyStagePlan.budgetAllows`）；**电力/窑炉组件仍用 `SimpleBrain.canAfford`**（留给票 11/13），且供料线（`feedStructure`/`branchFromBelt`）与出料线（`connectStructureBox`）**不**过 30 铜底线——它们只花几铜，卡住会让工厂空转。spec:106 的"紧急组件插队"在生产里也仍未接线（组件恒传 `urgent=false`，等防御/工厂组件接入）。
- **已知问题（票 08 未修，基线同样存在）**：Passage 种子 42 上煤/沙钻机在 130 格内有矿但连续多轮放不下（"附近无可达矿"告警）；四矿齐备要到约 24 游戏分钟（10 分钟时 sand=0，spec:137 的"第 10 分钟四矿齐备"门槛属票 15 验收矩阵，非票 08 范围）；`ORE_STARVED sand` 死锁违规在基线同样出现（属票 15 一票否决矩阵）。钻机升级（气动）仍由 `SimpleBrain.maybeUpgradeDrills` 驱动（未归入组件，票 08 范围内保留现状）。

## 出料接通与失败退避（工单 09）

基础加工的出料判定与重试抽成三个纯 Java 类（`src/mindustryai/schedule/`，`AiBrainTest` 里 `testOutputReach` 21 项 + `testRetryBackoffAndWarnThrottle` 21 项）：

- **出料已通判定**（`OutputReach.java`）：从工厂四边沿真实流向追踪——传送带按自身朝向走、下一格带子正对来向（正面拒收）则停；路由器四向分流；交叉器只能直行；桥带从带链接的一端跳到链接端、再向除来源方向外的三边扩散；台账记录为其它物品的带子不参与。只有**流进目标建筑格子**（或建筑直贴目标）才算已通，不再用旧 `outputReachesBox` 的“格子落在目标包围盒 ±1（含斜角）”判据——那个判据会把贴着核心却朝外走的带子当成已通（压机满仓送不出），也会漏掉桥带（反复重铺长带）。`SimpleBrain` 侧的网格视图**计划优先**：计划中的交叉器/新传送带比 `Vars.world.build` 里的旧带子优先，否则刚铺好的线会沿着旧带方向被误判成没通。`connectStructures`（熔炉/窑炉）统一走 `connectStructureBox` 的已通判定。
- **失败指数退避**（`RetryBackoff.java`）：按 `(source 左上角, target 左上角)` 配对，`Vars.state.tick` 为钟，失败后冷却 30s → 60s → 120s（封顶 120s），冷却期间直接返回不重试；成功后清零、下次从 30s 重算。传送带布线（`connectBoxes`）统一接入；本轮布线额度用完不算几何失败、不记退避。分线（`branchFromBelt`）只做告警限频：给它加退避会在 Passage 上拖住煤/沙输入（smoke 实测 belts 82→72、终局残留 12 条计划），已实测回滚。
- **告警限频**（`WarnThrottle.java`）：`(x, y, reason)` 键，30 游戏秒滑动窗口最多 4 次告警；边界与 `DeadlockRules.noteRouteFail` 的 `t < tick - 1800` 删除口径对齐。**只挡 `Log.warn`**；`DeadlockDetector.noteRouteFail` 照实喂原始事件（复盘 09 / `CODING_STANDARDS.md` 规则 12）。老代码的 `linkWarnTimer.get(0, 30f)` 是 arc `Interval`（按 tick 计，30f = 0.5 秒），这正是 Maze 日志每秒刷两条、触发 `ROUTE_STORM` 的根因。

## 基础加工双压机双熔炉（工单 10）

台数规则抽在纯 Java 的 `schedule/ProcessingTargets`（`AiBrainTest.testProcessingTargets` 15 项），放置与预算在 `ai/ProcessingComponent`：

- **压机 1→2**（spec:96 四条门槛）：`secondPressReady(pressCount, smelterBuilt, coreGraphite)` 判「首台就位 / 熔炉已建 / 核心石墨 ≥20」，`farEnoughFromOldPress(gap)` 判「离旧压机 ≥6 格」——按**新压机自己的格子**量（`SimpleBrain.placeStructureNear(..., minGapTo)` 的 `farFromExisting`）。
- **熔炉 1→2**（收编旧阶段 32）：`secondSmelterReady(smelterCount)` 首台就位即补第 2 台；旧加工阶段 30~34 已由 `StageGates.isMigratedProcessingStage` 标为已迁移，适配器跳过（适配器覆盖 33 → 28 个阶段）。
- **放不下时的节流**：`ProcessingTargets.coolingDown/advanceStall`——连续 20 轮放置失败后冷却 20 轮再试（不是无限重试，也不是从此不试）。旧实现是「一旦累到 20 就永久停手」（复位只在建造成功时），Maze 实测第二台因此再也没出现。
- **预算**：压机/熔炉的放置批次走 `CopperBudget.check(CORE_CHAIN, 建筑官方造价 + 8 铜供线粗估, 铜, heldCu, copperGrowing)`（30 底线；**3/4 放宽只给首台**——spec:110「首台核心链」，第 2 台起全额满足，供线估算只加一次不做双计）；供给与出料连接仍由退避/限频控制，不受 30 底线约束。
- **无头观测（如实登记，两局一致）**：Maze seed 42 / 1800 游戏秒（`...\mindustry-ai-harness-Maze-e1ca3b82\server.log` 与修正后的 `...\mindustry-ai-harness-Maze-3bf42aa3\server.log`）：**2 台硅熔炉**（`(105,86)` 与 `(104,89)`，各带 1 个电力节点）已建到 spec:96 的目标台数；**压机 0 台**（两局都无 `规划 graphite-press`，终局 dump 亦无 `graphite-press`；加 30 铜底线之前的票 09 局有 1 台 `(116,80)`，那不是本票的证据）；`ROUTE_STORM=0`、`DEADLOCK-VIOLATION=0`、`deadlock ok=true`、核心 `silicon=5`、`graphite=0`、3~4 条布线失败告警（第 2 台熔炉出料几何无解，按票 09 退避 30→60→120 秒不刷屏）。**压机 0 台的原因（本票引入的行为变化）**：30 铜底线把首台压机的门槛从旧 `canAfford(90)`（3/4 放宽=67.5）抬到 `75 + 8 供线估 + 30 底线 + heldCu`（涨铜 3/4 放宽后仍约 93）；两局核心铜峰值分别 78 / 73，始终不够。另 spec:96 第 2 台还要核心石墨 ≥20，而 Maze 压机出料被既有线路围死、石墨恒为 0（票 09 已登记的几何限制，属票 15 矩阵）。Passage/Fork/Fortress 30 分钟局里加工组件仍被 `MiningComponent.satisfied` 挡在门外（票 08 已知基线：四矿钻机数量长期不满足），压机/熔炉 0 台。
- **踩坑记录（复盘实测）**：`secondPressStall`/`secondSmelterStall` 最初在「预算不足」的轮次也自增，导致 Maze 的铜够了却正好卡在 20 轮冷却期、第 2 台熔炉 1800 秒内从未出现；改成只在「预算已过但落位失败」时计数后，同局立即出现第 2 台熔炉。
- **Maze 无头复现**（seed 42 / 1800 游戏秒 @8x，工单 09 验收时）：硅熔炉 14 格出料线只铺一次；压机输出被钻机/既有线围死时只在退避节点打 4 条 `布线失败：没有可行路线`（约 210 游戏秒内，30→60→120 秒间隔），`ROUTE_STORM=0`、`DEADLOCK-VIOLATION=0`、`deadlock ok=true`；旧版同窗口的 40 条 `[W] 布线失败` 与 15 条 ROUTE_STORM 违规不再出现（数字口径见 `Get-EconLogSummary`）。**该局的压机/熔炉台数与最新观测见下一节「基础加工双压机双熔炉（工单 10）」**（工单 10 把首台压机的铜门槛抬到约 93 之后，本场景的压机已建不出来；退避/限频机制本身不变）。

## 旧阶段适配器（工单 07）

`ai/LegacyStageAdapter` 是 `EconomyModules` 注册表的**最末位**组件（`COMPONENTS` 末尾），把还没迁移的非军事旧阶段包成组件，只有前面四个经济组件都 IDLE 时才推进。纯 Java 判定在 `schedule/LegacyStagePlan`（`AiBrainTest.testLegacyStagePlan` 37 项断言）。

- **跳过**：24 个军事阶段 + 已迁移的旧分矿阶段 18/20/28/29（工单 08 基础采矿接管）+ 已迁移的旧加工阶段 30~34（工单 10 基础加工接管：第二压机/压机煤线2/第二硅熔炉/熔炉沙线2/熔炉煤线2；规则 9 单一表在 `StageGates.adapterSkips` / `isMigratedMiningStage` / `isMigratedProcessingStage`）；61 阶段里适配器覆盖 28 个。运行时组件开关关掉的阶段由 `LegacyStagePlan.nextRunnableStage` 一并跳过（不卡在禁用阶段等铜）。
- **预算**：`LegacyStagePlan.budgetAllows` 走 `CopperBudget` 的 `CORE_CHAIN` 档但**固定不放宽**（`copperRising=false`，spec:110 的 3/4 放宽只给基础加工/电力组件）；成本来自 `LegacyStagePlan.stageCostCopper`（按 `Blocks.java` 官方造价逐阶段上界，核 19 = 1000 铜、第二压机 30 = 150、第二熔炉 32 = 60 等）。
- **让位判据**：`LegacyStagePlan.decide(pipelineBusy, stage, budgetOk)` → `YIELD_PIPELINE_BUSY` / `YIELD_BUDGET` / `EXHAUSTED` / `RUN`；返回 true（本轮有推进/在等自己的计划）时调用方结束本轮，不再走 `maintain`/`unstickLogistics` 等旧兜底。
- **legacy-0.6 对照档**：`EconomyModules.update` 在该预设下只跑最末位的适配器（四个新经济组件不参与），保持 A/B 对照语义（Contract 阶段整条丢弃）。
- **已知近似（评审登记）**：`heldCu` 口径 = 核心以外建筑（钻机/带子/工厂）里积压的铜，与无头报告 `ServerMiningTest` 同一近似（spec:109 字面"工程单位已领未用"，Java 侧只能量到建筑积压；保守方向）；`stageCostCopper` 的传送带按固定 12 铜/段估，不是逐条真实长度。
- **与旧实现的语义差异（评审登记）**：单管线化后删掉了旧 `miningTargetsMet` 入场门槛（"四种矿目标未满就先跑 0/1 阶段、stage<2 跳 2"），`legacy-0.6` 对照档也因此不再有这道门槛——旧阶段 0/1 直接由适配器跑；`ensureKeyStructures` 仍只在 `!economyOnly() && !militaryEnabled()` 时生效（票 08/24 处理）。
- **迁移清单**写在 `LegacyStageAdapter` 类 javadoc（单一事实来源；票 24 按那份清单删，本文件不复述）。

## 死锁判定与验收矩阵（工单 04）

- **5 条死锁/假死一票否决**（`src/mindustryai/server/DeadlockDetector.java`，仅 `-Dmindustryai.serverTest=true` 时记账；`SimpleBrain` 布线失败/分线失败/无可达矿三处喂事件，正式路径零开销）：每采样打 `[aimining] deadlock ok=… rules=…`，命中即打 `DEADLOCK-VIOLATION rule=…`（harness/matrix 解析为该局 FAIL）：
  1. `ORE_STARVED`：tick≥36,000（10 游戏分钟）后某四矿核心库存 <5 且入流 <0.05/s 持续 5,400 tick（90 游戏秒），且该矿钻机 ≥1；前 3 分钟铜贴 0 豁免（窗口本身在 10 分钟后才启动）。
  2. `PLAN_STALLED`：`TeamData.plans` 非空且排序签名（x,y:block 去序）连续 10,800 tick（180 游戏秒）不变。
  3. `PRESS_FULL`：任一压机石墨 ≥9/10 且核心石墨 <50 持续 5,400 tick。
  4. `ROUTE_STORM`：同 team+坐标+失败原因 1,800 tick（30 游戏秒）内 >4 次。
  5. `BUILD_LOOP`：同格建筑类型 10 游戏分钟窗口变更 >3 次（传送带方向变更 >5 次）。
  判定精度依赖采样/扫描间隔：矩阵跑批用 `-SampleTicks 300`（5 游戏秒）；检测器内部扫描每 60 tick 一次。
- **Canyon 降级专项**：`.\test-server-matrix.ps1 -Suite canyon`。判定 = 不卡队列（PLAN_STALLED 不命中）+ 有 `no-reachable-ore` 告警（Canyon 全图无沙，实测命中 `item=sand`）+ 第 10 分钟铜/煤钻机 ≥1 + 累计石墨 ≥20（或窑炉落成兜底口径）。
- **验收矩阵**：`.\test-server-matrix.ps1 -Suite economy`（Passage/Maze/Fork/Fortress/Triad × 种子 42/7/2026 = 15 局 **+ Canyon 1 局**，共 16 局；`-NoCanyonInEconomy` 可去掉 Canyon）；`-Suite custom -Maps Passage,Maze -SeedSet 42` 自选子集。参数：`-Ticks 108000`、`-Speed 8`（约 4.5 分钟墙钟/局）、`-BuildSpeed 8|1`（发布前必须 1x 全跑）、`-Parallel 4`、`-SampleTicks 300`（接线到 `-Dmindustryai.test.sampleTicks`，死锁窗口判定精度 5 游戏秒）、`-ReportDir`。输出 `reports/matrix/<ts>/report.json`（逐局 PASS/FAIL、失败原因、死锁规则、日志/现场路径、第 10 分钟钻机、final 库存）与 `summary.txt`。
- **Canyon 门槛口径**：铜/**铅**/煤第 10 分钟钻机 ≥1（锚定 `drills(...)` 组，避免匹配核心库存）；「累计石墨 ≥20」在无头局没有累计产出口径，近似为 final 核心库存 ≥20 或窑炉落成兜底（已知近似，评审记录）。
- **实现备忘（评审修复）**：死锁判定统一在 60-tick 节拍跑（ORE_STARVED 的入流按相邻扫描库存差，不在每帧清窗）；PLAN_STALLED 空签名（plans 全 null-block）不开窗；PRESS_FULL 格式串不再混 arc `@` 占位符；BUILD_LOOP 快照含「拆毁空格」标记，拆了再建同类型也记账；每局 JVM `-Xmx1g`（规格 §无头驱动器）。
- **失败现场**：harness 默认保留 `%TEMP%\mindustry-ai-harness-*` 目录，报告 `Dir` 字段即路径；矩阵汇总列出失败原因与现场路径。
- 实测：`-Suite custom -Maps Passage,Maze -SeedSet 42 -Ticks 1800 -Speed 8 -Parallel 2` 2/2 PASS（`deadlock ok=true rules=-`）；Canyon 专项 5 游戏秒冒烟按预期 FAIL 在「未到 10 分钟钻机门槛 + 石墨未累计」（机制正确，正式验收用 108,000 tick 跑满）。

---
