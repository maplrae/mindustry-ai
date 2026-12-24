# 项目约定（给接手的 agent）

Mindustry v8（build 160.8，桌面端）Java mod，源码在 `src/mindustryai/`，编译目标 JDK 17。

## 先读

- `README.md`：入口（目标、五种角色、版本表、快速开始、文档索引）。
- `docs/roadmap.md`：版本规划与各版本验收目标；`docs/architecture.md`：技术架构。
- `docs/building.md`：构建/安装/多版本命令；`docs/testing.md`：测试清单。
- `docs/player-parity.md`：AI 能力边界、`/ai` 配置指令与参考项目取舍。
- `CHANGELOG.md`：每个版本实际改了什么。

## 构建

```powershell
# 用 gradle.properties 里的版本号构建，并自动归档到 dist/
.\build.ps1

# 构建指定版本
.\build.ps1 -Version 0.4.3

# 构建并安装到 %APPDATA%\Mindustry\mods\
.\build.ps1 -Version 0.4.3 -Install

# 离线 AI 逻辑测试（不启动游戏）
.\test-ai.ps1

# 人类录制建造学习（解析 mindustry-recorder + saves 存档矿脉，微调 NN v2 build 头）
.\sim-nn-human.ps1

# 离线战局模拟 + 双 AI 对抗（不启动游戏；先执行一次 .\build.ps1）
.\sim-ai.ps1

# 离线产线布局模拟（只编译纯 Java 规划器，不依赖游戏 jar）
.\sim-layout.ps1

# 真实地图体检：解析官方源码里的 .msav，检查 AI 建造前提（114 张）
.\sim-maps.ps1

# 同上，但走游戏源码的 SaveIO/SaveVersion/Blocks 读取逻辑
.\sim-maps-game.ps1

# 规则布局 vs 神经网络布局对比（80 个随机地图）
.\sim-layout-ai.ps1

# 真实数值战局模拟（加载游戏内容定义，不启动游戏）
.\sim-game.ps1

# 离线分析录制与存档（只读；不启动游戏）
.\analyze-recordings.ps1
```

- 本地依赖优先用 `.tools/deps/dependencies-v160.8.jar`；`.tools/` 已在 `.gitignore` 中。
- `dist/` 保留每个版本的 jar，用于对比和回退，不要删除历史版本。
- 版本规则：`0.4.x` 是 M3 补丁，`0.5.x` 才进入 M4（LLM 桥接）。

## 工程约束

- 正式玩法不使用免费资源、不瞬间完成建筑；AI 建造必须走 `TeamData.plans` + `BuilderAI` 工程单位。
- 不使用 `BaseBuilderAI` 的免费填核心逻辑。
- 内置规则 AI 必须离线可用；LLM 只能是可选增强，不能阻塞主循环。
- 中文界面和日志，单机/本地主机优先。
- 改动后至少跑一次构建；没有用户明确允许，不要启动游戏做冒烟测试。

## 当前状态

- 最新归档：`0.6.12`（2026-12-20）。**2026-12-22 补丁**：修“石墨压机接不上煤、石墨 0”——`SimpleBrain.canBranchFromBelt` 在放厂前干跑分支布线（试算结束恢复 `routeBudget`，最多 8 条候选），`placeStructureNear(..., Item feedItem)` 要求候选压机真能从附近煤线分出一条走得通的支线；`ProcessingComponent.pressCoalStall` 连续 20 轮附近分线失败后 `feedStructure` 另开煤线（与熔炉对称）。**2026-12-23 补丁**：修两处吞掉整局产量的死锁——① `routerSafeNextTo(team,bx,by)`：会输出物品的工厂（压机/熔炉/窑炉）旁不许放路由器（工厂 dump 会把路由器容量 1 占死、原料再也进不来；Passage 600 秒曾因此石墨恒为 1），`branchFromBelt`/`tryDirectBranch`/`canBranchFromBelt` 三处直贴判定都加了这个检查；② `canApplyConveyorPlan`：用交叉器替换已建成传送带前先查核心铜够不够付 `3 铜 × buildCostMultiplier × 替换处数`（铜 0 时换交叉器会永远停在工地、把主干挖断 → 铜/硅/石墨全 0 整局停摆，Passage 600 秒实测复现过）。Passage 种子 42 300 秒：压机改放 (138,64)，核心石墨 5、硅 19（修复前 600 秒仍为 0）。**2026-12-23 深夜补丁（煤被分线/抢料）**：修掉硅 4 的根因——① `beltTerminusFeedingFactory`：已经正对某台吃料机器送料的支线末格/带路（如熔炉煤支线末格），不能被 `tryDirectBranch`/`branchFromBelt` 换成给别的机器（尤其第二台发电机）分料的路由器（此前 `148,69` 被换掉，一半煤直送发电机）；② `branchHubFeedsOnlyTarget` + `routerExitLeadsToThief`：放分线路由器时，四邻不能贴着消耗该物品、类型又不同于本次目标的机器，四邻传送带出口沿带直行 6 格内也不能直达另一台吃该物品的机器（防止给压机建的路由器把煤顺手塞进直通隔壁发电机的带子）；③ 煤基准钻机数 `baseDrills` 2→6（2026-12-24 对比实测：3 台时 600s 铜 495/硅 65/石墨 23；4 台时铜 471/硅 78/石墨 32；6 台若无窑炉石墨保护会因压机石墨刚攒 30 就被窑炉一次花光而归零，加上窑炉门槛后 6 台表现优秀），铜钻基准 `MINING_COPPER_TARGET` 保持 4 台不变；同时 `KilnComponent` 建窑石墨门槛从 30 改为 `BUDGET_GRAPHITE*2=60`（防止一口吃光压机刚攒的石墨）。煤库存高时不减钻（核心煤高常是堵在主干/分线外，不是真够）。当前最终采用 **煤 6 台 + 铜 4 台 + 窑炉 60 石墨门槛**：Passage 种子 42 **600 秒：铜 444 / 铅 338 / 煤 635 / 沙 161 / 硅 75 / 石墨 30**，煤钻 6 台、铜钻 4 台、`plans=0`，无停摆（硅后半段约 +12/60s、石墨约 +6/60s 稳定净增；早前测试已回退“断煤饥饿强制补线”实验，详见 CHANGELOG）。
- 0.6.12 神经网络 v2（`src/mindustryai/nn/`，纯 Java 可离线测试，默认关闭）：`NnWorldView` 38 维特征（经济/电力/建造队列/军队构成/威胁/地图矿点/时间）；`ActionSpace` 四头离散动作 + `Mask` 合法掩码 + 位集编解码；`MultiHeadNetwork` 共享主干（输入→32→20 tanh）+ 建造/军队/目标/布局四个 softmax 头，Adam 逐样本训练、权重二进制读写（`MNW2`），另有 `trainHead` 只微调单头（主干/其它头逐位不变）；`DecisionRecorder` 1~2Hz 压缩（默认 0.5s/最多 300 条）、`DatasetExporter` 二进制样本（`MNN2`）；`RuleTeacher` 规则教师 + 合成世界；`BehaviorCloner`、`DaggerTrainer`（`Rollout` 接口 + 合成 rollout）、`EvolutionTrainer`（`Arena` 接口、对手池含规则与旧网络快照、精英+交叉+高斯变异）；`PolicyGate` 置信度不足（0.55）/非法动作/单特征跳变>0.45 时整组回退规则；`NnPolicy` 运行时共享策略只推理不训练。**人类录制学习**：`HumanRecording` 解析 mindustry-recorder JSONL（按 `session_start.team` 过滤己方放置，坏行计数）；`TerrainOres` 纯 Java 只读 `.msav` content 名字表 + floor/ore 段；`HumanBuildDataset` 把钻机按占地主力矿（2x2/3x3/4x4，钛/钍跳过）映射 `MINE_*`，压机/熔炉/窑炉/发电机映射对应动作，按游戏同口径重建 38 维特征（电力按已放置发电机/耗电建筑估算、队列按最近 60 tick 放置估算、矿点按基地附近 90 格统计、无地形按已见资源兜底），其它头沿用规则教师；`sim/HumanBuildLearner` + `tools/nn-sim/NnHumanTrain.java` + `sim-nn-human.ps1`：以 `reports/nn-v2.bin` 为起点，混合人类×4 + HOLD 锚点（600 条规则采样筛 HOLD）+ 800 规则合成，40 轮 lr 0.002 微调（默认不混 DAgger——低资源状态规则标签与人类冲突），留一演示评估 + 固定 100 图对战回归，不退化且人类准确率提升才采用并写 `reports/nn-v2-human.bin`（`ModSettings.nnModelPath` 优先加载数据目录 `mindustry-ai/nn-v2-human.bin`）；实测 7 份录制/23120 快照/1852 己方放置 → 332 人类样本（铜 86/铅 47/煤 92/沙 30/压机 12/熔炉 14/发电 48/窑炉 3，钛钍钻 22 未映射，跳过 1498），build 头人类准确率 21.1% → 69.3%（留一 38.3%），100 图对旧规则 98.0%（96/0/4）→ 99.0%（98/0/2）；修掉 `Map.of` 遍历顺序导致浮点累加不确定（`TreeMap` 固定）；`test-ai.ps1` 173 + 55 = 228 项。游戏侧 `observe/NnWorldViewBuilder`、`ModSettings.nnEnabled()`（默认 false）、`/ai nn on|off`、`MindustryAIMod` 后台预训练、`ArmyCommander` 可选覆盖并记录 `brain=nn/rule`、HUD 状态行显示 NN 状态。`src/mindustryai/sim/`：`SimRules`（真实成本/配方/多地图种子）、`ArenaSide`（资源/建筑/军队/编队）、`NnBattleArena`（四头全参与 + 编队战斗 + DAgger 状态收集 + 门控指标）；`sim-nn.ps1` 离线评估 100 局（合成 800 样本 + 3 轮 × 5 图 DAgger 1903 条后 vs 旧规则基线）：胜率 94.0%（88 胜 0 负 12 平）、非法动作 0、崩溃 0、单次决策 0.0072ms、内存 +1.3MB、回退 13.5%（低置信 3805 / 非法 0 / 突变 192），通过；**自学习闭环** `NnArenaEvaluator` + `SelfPlayLearner`：BC 85.0% → DAgger 96.7% → 12 个体 × 8 代自博弈（对手池 `rule` + `snapshot-1..7`，规则权重 ×2）→ 保留更优权重到 `reports/nn-v2.bin`；`sim-nn-learn.ps1 -Resume` 支持继续训练（换训练地图 + 小学习率微调 0.0025/15 轮 + 保留起点副本不退化），实测 100 张评估地图 94.0%（88 胜 0 负 12 平）→ **98.0%（96 胜 0 负 4 平）**，权重回读 OK；游戏内 `/ai nn on` 优先加载数据目录 `mindustry-ai/nn-v2.bin`，没有才后台预训练；`test-ai.ps1` 覆盖 AiBrainTest 173 项 + `NnV2Test` 55 项（共 228 项）；`sim-layout.ps1` 27 项。**无可达矿日志**：`SimpleBrain.hasOreNearCore` 找不到可达矿时 warn + JSONL `no-reachable-ore`；`ensureMining` 在队列空、材料够却连续 >6 轮排不上钻机时 warn `附近无可达矿：<item> 连续 N 轮放不下钻机…` + JSONL `mining-stall`（每种矿每轮只记一次）。**多地图补测**（种子 42，无客户端）：`MoltenLake` 内部名带空格，用 `-Map Molten_Lake` 可跑，120 秒 8 钻（4/2/2/0）、核心 cu28/pb41/coal26/sand0、煤线 25 格 + 2 发电机（1 台点火），沙线未排上并已打日志；Triad 120 秒硅 16/石墨 83；Glacier 硅 3；Passage 180 秒硅 1；Wasteland 石墨 8/熔炉通电；Veins 石墨 10/熔炉排上；Canyon 无沙矿；Islands 无可达煤。未做游戏内客户端冒烟测试。
- 2026-12-24 第二台石墨压机 + 出料误判修复：`ProcessingComponent.PRESS_TARGET = 2`——第 1 台压机煤/出料就位、且硅熔炉已建好（核心石墨 ≥ 20、预算够）后建第 2 台；`laneFarFromExistingPress` 要求第 2 台参考煤线离已有压机至少隔 6 格（避免上下叠放在 `(138,64)` 同抢一口煤）；**出料误判修复**：`hasInput(pressBox, graphite)` 查的是“朝向压机吹的带”，而压机出料带全部朝外，永远返回 false，导致压机每隔冷却时间重铺一条 20~30 格石墨长带白吃上百铜——`SimpleBrain.connectStructureBox` 内部改用 `outputReachesBox`（从压机四邻非原料传送带顺流往下游追踪，经路由器扩散、交叉器直行，40 步内到达核心周边即视为出料已通），配 240 秒重铺冷却。最终 Passage 种子 42（6 煤 4 铜 + 窑炉 60 石墨门槛）600 秒：**铜 328~329 / 铅 310 / 硅 75 / 石墨 45~47**，`plans=0`（1 号压机出料 293 秒只铺一次 4 格线不再重铺，第 2 台约 491 秒建在 `(145,71)` 接 3 格短线；已淘汰“禁止入口带换交叉器”（硅掉 57）与“铜≥110 提前建第 2 台”（石墨掉 40、铜掉 266）两项改动）。
- 0.6.11 只做经济链：`ModSettings.MINING_ONLY = true`（临时，改回 false 恢复完整阶段表）——只跑经济组件，阶段表（工厂/炮塔/第二核心等）整套跳过；经济拆成模块：`ai/EconomyComponent` 接口 + `ai/EconomyModules` 注册表（挖矿 → 加工 → 发电 → 窑炉，谁排上计划谁占住这一轮），`MiningComponent`（永远启用）、`PowerComponent`（`POWER_ENABLED`）、`ProcessingComponent`（`PROCESSING_ENABLED`，压机预算 90 铜、熔炉 120）、`KilnComponent`（`KILN_ENABLED`）；下游组件要等 `MiningComponent.satisfied`；**核心周围 3 格不建工厂**（`placeStructureAway`）；**工厂按材料就近安放**（`laneNearCore`/`laneNear`：压机贴煤矿线、熔炉贴沙线、发电机贴煤矿线、窑炉贴发电机附近铅/沙线，输入线 1~2 格，没有对应矿线就先不建）；工厂放置要求四周至少一格空地当进料口（`hasFreeNeighbor`），紧贴矿线时直接换路由器进料；超长矿线有回本门槛（`MAX_LINE_PAYBACK = 240s`，仅在已有该矿钻机时生效）；整段主干按吞吐限并入钻机数（`drillsAlongLane`，机械 8/气动 5/激光 1）；预算用 `canAfford`（够预算直接开工，只有 3/4 但铜在涨也开工，`copperGrowing` 每 30 秒采样）；`MINING_ONLY=false` 的维护期经济也交给 `EconomyModules`；**可以在传送带格上直接建路由器**（`branchFromBelt`，把主干一格换成路由器再接 ≤12 格支线，分线用，合并仍靠传送带直接对接）；**传送带经过传送带时在交点放交叉器**（已建成的同队带子也会进规划棋盘，穿过时生成 junction 步骤并覆盖那一格；**只换“直行”带子** `straightCrossable`：拐弯或侧面进料的带子换成交叉器会把物流送错方向、整条线堵死）；熔炉优先放在沙/煤矿线交汇处（`pairedLane`）；`SimpleBrain.joinBelt` 让多台钻机**直接并到已有传送带**（同一个并入点最多 4 台，第 5 台另起一线）；`miningOnly` 一次只排一条矿线、`affordableLine` 只排买得起的线；`beltLoops` 拒绝会成环的规划（Maze 曾出现 8 格环，铜在环里转圈、钻机 10/10 塞满、核心只有 8）。**路由器是一对多分配用的，容量 1，不能拿来做合并**。实测 150~180s：Maze 9~10 台钻机、铜 121/煤 88/沙 121、石墨 2（压机建成）、熔炉已排；Fork 10 台（铜 4/铅 2/煤 2/沙 2）、铜 107/铅 71/煤 84/沙 79。**发电/硅供料修复**：工厂放置避开传送带相邻格（`touchesTransport`，压机 2 个/熔炉窑炉 3 个空邻格）防止产物 dump 进煤线堵死发电机；`branchFromBelt` 的 `existingFeedHits` 按具体物品判输入（熔炉已有沙线不再挡煤分支）；发电机贴煤矿线格放、建好一台立刻接煤、正交相邻格直接换路由器直供（`tryDirectBranch`），`nearRouter` 禁止路由器连成串；耗电工厂要求发电机已接煤（`hasFueledGenerator`），放不下时贴料线放并用 1~3 个电力节点接力（`placePoweredStructure`/`findPowerNodePath`），料线就近范围 12 格；`branchFromBelt` 不再因布线额度耗尽静默放弃（`ROUTE_BUDGET` 48、支线上限 32 格）；`collectDrillSites`/`mineDistant` 用 `areaOccupied` 跳过已有建筑，避免把气动钻机计划排到已有机械钻机头上卡死队列；`ProcessingComponent` 压机/熔炉预算同时查铅（30/25）；`hasOreNearCore` 只认可采格（`!tile.solid()` 且可达）；`placePoweredStructure` 优先把熔炉/窑炉放在两路矿线交汇处并用电力节点接电，放不下才退回贴发电机；`mineFieldPass` 每轮至少选 4 个候选矿点（候选池至少 24 个）并逐个试布线，避免 Maze 窄走廊里首选矿点“没有可行路径”就整轮白跑；**传送带桥不能盖已有建筑**（`bridgePlaceable` 查 `Vars.world.build != null`，修掉 Maze 压机出料桥覆盖铜线进核心最后一格 → 四铜钻 10/10、heldCu 76、核心 0 死锁）；**`beltLoops` 交叉器步骤用路径行进方向**（不再用规划器固定 `rotation=0`，修掉沙线穿过铜线被误判成环、沙 150 秒为 0）；`server-test.ps1 -Seed N` 固定 `Mathf.rand` 复现矿脉（`ServerMiningTest` 启动最早期 `setSeed`，`start` 打印 `ores near130/total`）。Fork 160~240 秒实测发电机持续烧煤、硅熔炉产出硅 6~13；Maze 随机矿图 4 局煤钻 1~2 台；Maze 种子 42 修后 180 秒 12 台钻（铜 4/铅 2/煤 4/沙 2）、铜 34/铅 49/煤 81/沙 103、石墨 11、硅 8，压机/发电/熔炉已建并通沙通电（熔炉煤分支被线路挡住时 `ProcessingComponent` 连续失败 20 轮后 `feedStructure` 另开煤线）。`test-ai.ps1` 173 项、`sim-layout.ps1` 27 项。
- 0.6.10 新增/修复：`brain/BeltFlow`（传送带 5/s、机械钻 0.4/s、气动 0.6/s、激光 1.93/s；`drillsPerLane` 一条主干并 8/5/1 台；`paybackSeconds`/`worthBuilding` 算回本，离线测试 8 项）；`SimpleBrain.miningNeed` 把钻机数量改成“基准 + 库存修正”（铜基准 4、铅 2、煤/沙 2；缺口 ÷ 120 秒 ÷ 0.4 加台；库存超目标两倍收掉一台；上限 6）；`canApplyConveyorPlan` 复用已有带子必须同向（Fork 上反向复用让铜堆在带上 105 个、核心 0，随后“核心没铜不派工 → 线建不完”死锁）；`miningTargetsMet` 四种矿各自尝试、不再被一种矿挡住。试过并回退：“新线以路由器为线头共用主干”（router 3 铜在核心 0 铜时建不出，占死队列护栏，三台钻机全塞满、煤/沙归零）；当时的“下一步用路由器配对”结论已在 0.6.11 作废——正确做法是传送带直接对接。实测 `maps/default/{maze,fork}.msav`：Maze 150s 石墨 14、Fork 150s 铅 29/煤 42/铜 8，均进熔炉阶段。`test-ai.ps1` 158 → 167 项。
- 0.6.9 修复：`SimpleBrain.affordableDrill` 钻机材料没到位不排计划（气动钻机要 10 石墨，Maze 上石墨为 0 时排两个气动钻机计划、把“队列非空不推进阶段”的护栏占死，煤/沙一直 0 而铜攒到 85）；`drillDrops` 把塞满的钻机排除在产能外（出料口没接出去时 AI 会换位置补一台）；`ensureKeyStructures` 纯挖矿模式每轮兜底压机/熔炉（计划被 `reconcilePlans` 清掉后阶段表不会回头补，Fork 上曾 120 秒没石墨）。试过并回退：铜目标 6、距离成本 15、铺线留铜缓冲、“队列有可开工计划就继续铺线”（后者队列堆到 117 格、四台钻机全堵死）。实测 `maps/default/{maze,fork,fortress}.msav`：Maze 150s 煤 55/沙 52/石墨 7、Fork 150s 铅 45/煤 30/沙 45、Fortress 120s 铅 54/沙 21，三张图都进熔炉阶段。`test-ai.ps1` 158 项。
- 0.6.8 修复：矿脉搜索半径分三级（`SEARCH_RADIUS=30` → `MAX_SEARCH_RADIUS=60` → `FAR_SEARCH_RADIUS=90`），`hasOreNearCore` 用 90 格，修掉 Fork 没沙、Maze/Fortress 没煤导致压机/熔炉空转；`SimpleBrain.drillOutput` 按游戏规则取“覆盖最多的那种矿”作为钻机产出（已建成的读 `DrillBuild.dominantItem`），选点要求目标矿是主力矿，修掉 Fortress 上“3 格废料 + 1 格沙”的假沙钻；`collectDrillSites` 收集到 `count*8` 个候选就收工。用 AutoBuild 的地图 `maps/default/{fortress,fork,maze}.msav` 实测 120s：Maze 铜 91/沙 17、Fork 铅 48/煤 37/沙 37、Fortress 压机建成，0 条 `plan-abandon`；三张图共同问题是铜贴 0（矿距 30~90 格，线路吃铜）。`test-ai.ps1` 158 项。
- 0.6.7 修复/优化：`Actuator` 关掉原版自取计划（`rebuildPeriod = 1e9f`，原来三台 builder 会同时接队伍队首、一起走到同一格），`tickDispatch` 每 20 tick 按“最近、能开工、还没人接”派工，并加 `dedupeBuilders` 兜底；`assignPlans` 改成“先建筑、后传送带”（矿线每格 1 铜，三台 builder 全在铺带子时压机/熔炉永远等不到铜）；`SimpleBrain.miningTargetsMet` 放宽入场门槛（铜按目标、铅 2、煤/沙各 1，其余交给阶段表和维护期），`MINING_GATE_LEAD = 2`；`ServerMiningTest` 采样加 `belts`/`heldCu`/`drill-backlog`，`-Dump` 打印所有传送带坐标朝向，`server-test.ps1` 每次用独立临时目录。尝试过“主干离钻机十几格也并线”，实测会堵死主干（铅 150 秒为 0），已回退到只保留贴脸并线。服务器实测 Testing Grounds 150s：8 台钻机（铜 4/铅 2/煤 1/沙 1）、铅 63/煤 17/沙 29、压机已建成、0 条 `plan-abandon`。`test-ai.ps1` 158 项。
- 0.6.6 修复/优化：`act/Actuator` 派工三步（每轮摘掉 builder 手里已撤销/放不下/缺料的计划 → 现在能开工的计划排到队首 → 只有“已到工地却开不了工 6 轮”或“一直走不到 90 轮”才放弃；开工条件改成“每种材料至少 1 个”，与原版 `BuilderComp` 一致）；`Actuator.queue` / `SimpleBrain.canQueue` / `reconcilePlans` / `collectDrillSites` 改用 `Build.validPlaceIgnoreUnits`（原来工程单位站在工地上就会把计划判成建不成并删掉）；`SimpleBrain.tryMergeIntoTrunk` 认已建成的传送带、路由器可放背面或侧面，选点给能并入主干的位置加 `MERGE_BONUS`；`hasOreNearCore` 按“核心位置 + 物品”缓存；`server-test.ps1` 改成在临时目录里启动服务器（数据目录固定是“当前工作目录/config”）。服务器实测 Testing Grounds 120s：钻机 9 台（铜 4/铅 2/煤 1/沙 2）、核心 铜 1/铅 48/煤 26/沙 28、0 条 `plan-abandon`。`test-ai.ps1` 157 → 158 项。
- 0.6.5 新增：`brain/MiningField`（矿田选点，钻机间留一格）、`brain/Reachability`（BFS 可达区域，排除工程单位走不到的矿点）、`server/ServerMiningTest` + `server-test.ps1`（`D:\Downloads\server-release.jar` 专用服务器测试，不启动客户端）；`Actuator.dispatchPlans` 把计划派给空闲 builder（原版 BuilderAI 只建身边 buildRange 内计划），一次只推进一个阶段/一台钻机，缺料不派工。服务器实测 Testing Grounds 180s：铜/铅/煤/沙钻 4/2/1/3，铜/铅 +1/s。`test-ai.ps1` 145 → 157 项。
- 0.6.4 临时：`ModSettings.MILITARY_ENABLED = false`，暂停所有兵/攻击逻辑（军队、工厂、炮塔、重构器、维修器、代打、护卫、原版 RTS AI），专注挖矿。恢复时把常量改回 `true`。
- 0.6.3 修改：主面板拆成“角色/指挥/LLM/设置”四页（固定高度滚动区）；`FreeBuilder` 统计已排队的太阳能/维修器并在队列过满时停手，修掉维修器刷屏；`SimpleBrain` 的 `additiveReconstructor` 避开陆军/空军工厂一格；`Observer` 威胁半径 720 → 1100、被打建筑 400 像素补充扫描并按单位去重，`ArmyCommander` 用同一半径。`test-ai.ps1` 145 项、`sim-layout.ps1` 27 项不变。
- 0.6.2 新增：`brain/DrillSites`（钻机位置按“覆盖矿数 − 其它矿 − 距离”评分，产量/材料效率两种模式）；`SimpleBrain.tryMineToBox` 改为候选评分排序后逐个尝试；`LayoutPlanner.Board.penalty` + `planConveyor` 给其它有价矿加通行代价（能绕就绕，绕不开仍可铺）；`/ai mode output|efficiency`。`test-ai.ps1` 136 → 145 项，`sim-layout.ps1` 23 → 27 项。
- 0.6.1 新增：`llm/StrategyFile`（`%APPDATA%/Mindustry/mindustry-ai/strategy.md` 注入 LLM system prompt，最长 1200 字）；`/ai miners|army|builders N`、`/ai build|attack|expand on|off`（`ChatCommand.parseSetting` + `ChatDispatch`）；`ModSettings` 行为开关接入 `SimpleBrain`（build off 停止建造、builders/miners 覆盖目标）、`ArmyCommander`（attack/expand 开关、army 作为进攻下限，玩家/LLM 指令优先）；新增 `docs/player-parity.md`。`test-ai.ps1` 125 → 136 项。
- 0.6.0 新增：`brain/WorldView`（16 维世界特征，归一化）、`brain/WorldModel`（16→20→3 姿态网络，规则蒸馏、固定种子、训练/留出准确率）、`observe/WorldViewBuilder`；`ArmyCommander` 在网络预训练完成后按其姿态微调自动决策（有玩家/LLM 指令时不干预）；`ClientLoadEvent` 后台预训练。`test-ai.ps1` 118 → 125 项。
- 0.5.2 新增：`llm/SuggestionLog`（建议历史、采纳/拒绝统计、`/llm history`）、自动建议 HUD 开关、`/llm reject`、`llm/LlmPrompts` 中/英模板（`mindustryai.llm.language`）。`test-ai.ps1` 108 → 118 项。
- 0.5.1 新增：HUD 里直接配置 LLM endpoint/model/key；`llm/LlmHistory` 多轮上下文（3 轮、成对裁剪、`/llm reset`）；自动建议（默认关闭，每 60 秒最多一次，只显示到 HUD，点“应用建议”才执行）。`test-ai.ps1` 104 → 108 项。
- 0.5.0 新增：LLM 桥接（OpenAI 兼容、默认关闭）。`llm/Json` + `llm/LlmIntent`（纯 Java，可离线测试）、`ai/LlmBridge`（后台单线程、超时、失败回退，只把校验后的意图交给 `OrderBus`，来源 LLM、TTL 20 秒）；聊天 `/llm 自然语言` 触发；key 优先读环境变量 `MINDUSTRY_AI_LLM_KEY`；HUD 加 LLM 开关。`test-ai.ps1` 93 → 104 项。
- 0.4.30 新增：`order/Formation`（横线/楔形/纵队偏移，障碍处自动松散）、`order/ChatCommand` + `ai/ChatDispatch`（`/ai attack|defend|follow|mine|repair|rally|retreat|cancel|status|stance|formation`，中文别名）；`AvatarAI` 接入 FOLLOW/ATTACK_TARGET/HOLD/RETREAT，`CompanionAI` 接入跟随/停留/护卫/攻击；`CommandInput.save/restore` 用 `Core.settings` 在读档后恢复编队号/姿态/指挥对象；`test-ai.ps1` 76 → 93 项。
- 0.4.29 新增：操控核心 `order/Order`、`order/OrderBus`（队伍+编队、优先级 PLAYER>LLM>AI、TTL）、`order/Squad`/`SquadManager`（编队 1–4）、`ai/OrderExecutor`（原生 CommandAI 执行，采矿/维修走 AllyOrders/Actuator）、`ai/CommandInput`（HUD/快捷键入口）；HUD 指挥页 + 快捷键 1–4；ArmyCommander 消费全队指令并跳过有编队指令的单位；`test-ai.ps1` 51 → 76 项。
- 0.4.28 修复：**异类线也可以直行穿过交叉器**（交叉器按来源方向对面送出，两边直行不混流，异类交叉 +2 成本；交叉格禁止拐弯、已有交叉器不碰、终点必须空地）；**供料枢纽只用 1x1 路由器**（一台贴 3 台设备，多了分第二个；旧存档分配器仍识别）；`pollutingNeighbor` 禁止路由器贴着异类带；`producerItem` 对钻机按覆盖最多的矿判断；`LayoutImage` 按物品着色。`sim-layout.ps1` 23 项，`sim-layout-ai.ps1` 网络 77/80、成本 53.6，规则 70/80、72.1。
- 0.4.27 变更：`LayoutPlanner` 重新允许**同物品**传送带直行交叉（改成交叉器汇流，`CROSS_COST = 6`），异类带仍是墙；交叉格只能直行；`SimpleBrain` 的交叉器转换加物品校验；布局网络重新参与布线（DETOUR 禁用交叉器，失败回退）。`sim-layout.ps1` 15 → 20 项，`sim-layout-ai.ps1` 80 图：网络 77/80、成本 55.1，规则 70/80、73.6。
- 0.4.26 修复：`tryBridgeConnection` 不再把“布线额度用尽返回 null”当成“不需要接带”，避免留下孤桥；`ArmyCommander` 的战术网络输入改用 `wasRecentlyDamaged()`（`damaged()` 永久为真会让军队一直防守）；`LayoutPlanner` 注释与死代码清理。
- 0.4.25 修复：`queueChain` 先整线校验再下钻机；每轮最多 16 次 A*（`ROUTE_BUDGET`），失败位置 15 轮内不重试；`reconcilePlans` 每轮清掉建不成的旧计划；桥带限制 16 格且桥端不再互相接力；`directionToLane` 找不到方向时判失败；`Actuator.queue` 不再逐格写 `plan` 事件（旧版一局 21 万条 / 27 MB）。
- 0.4.24 修改：威胁统计半径 480 → 720，被打建筑周围也算，核心最近挨打但扫不到单位时至少记 1（只看 `wasRecentlyDamaged()`）；`LayoutPlanner` 复用 `dist/prev` 与 `int[]` 最小堆，`Observer.snapshot` 按队伍缓存 0.25 秒，`BeltLedger` 改用 `IntMap/IntSet` 并每 20 秒 `prune`。
- 0.4.23 修复：`LayoutPlanner.route` 把已有传送带/交叉器一律当墙（不再穿别人的带、不再放交叉器混物品），线路终点必须是空地；`tryMergeIntoTrunk` 让多钻机在主干背面放路由器并入同物品主干（`belt-merge`），目标没接料线时不合并。
- 0.4.22 新增：`sim-maps-game.ps1` + `tools/game-map/GameMapProbe.java`，直接用 `SaveIO` / `SaveVersion` / `Blocks` / `Items` 读地图并判定（114 张：可跑 72 / 不足 42 / 失败 0，与手写解析器结论一致）。
- 0.4.21 新增：`sim-maps.ps1` + `tools/map-sim/MapProbe.java` 纯 JDK 解析官方 `.msav`，体检 114 张地图（可跑 72 / 不足 42 / 解析失败 0）；`mineLine` 在核心 30 格内没有对应矿时直接跳过阶段（`stage-no-ore`）。
- 0.4.20 修改：代打只在核心附近亲自开火；`AllyOrders` 把队友采矿/维修翻译成真实建造；`Difficulty` 四档（简单/标准/困难/残酷）影响工程并发、阶段间隔与进攻兵力；`Phase` 显式状态机（启动→经济→工业→军事→扩张→维持）；物流兜底只补建造（核心不出料）；`SaveLoadEvent` 读档重挂；`freebuild/ModuleLibrary` + `freebuild/FreeBuilder` 自由建造（连线走 `LayoutPlanner.route`）。
- 已验证：编译、打包、`test-ai.ps1` 离线逻辑测试（51 项，留出集准确率 96%）、`sim-ai.ps1` 离线战局模拟（23 + 3 项）、`sim-layout.ps1` 产线布局模拟（15 项）、`sim-layout-ai.ps1` 布局策略对比（80 图，网络 80/80、成本低 26%）、`sim-game.ps1` 真实数值模拟（22 阶段，689s/714s）、`analyze-recordings.ps1` 录制/存档解析（5 + 3 份）、`dist/` 归档。
- 0.4.19 修改：HUD 的“AI 面板”“AI 调试”按钮 `padTop` 96 → 140；`MainHud` 主面板加 `keyDown(KeyCode.escape, hide)`，ESC 直接关闭。
- 0.4.18 新增：传送带桥、太阳能 x8、Lancer x2、前线防御墙 x10；窑炉去水（沙 + 铅，不吃水）；输入检测按 `BeltLedger` 识别物品；维护补全缺料线、太阳能/Lancer/墙、前线电网；阶段表 58 → 61。
- 0.4.17 新增：`maybeUpgradeDrills` 把煤/沙线上的机械钻机原地替换成气动钻机（同 `BlockGroup.drills`，`Build.validPlace` 放行覆盖），石墨 ≥ 100 才升、每轮最多 2 台、已排队的升级占配额；`mineLine` 仍先给目标铺新钻机。
- 0.4.7 新增：`Role.DUEL` 双方托管（每队独立 `TeamState` / `Cmd`）、`SpeedControl` 1x~8x、录制/存档离线分析。
- 0.4.8 修改：`ArmyTactics` 特征 8 → 7（去掉二值核心受损，改用连续核心血量），网络 7 → 16 → 3、训练 240 轮；模拟的“核心受损”改为敌人压过守军。
- 0.4.9 新增：`LayoutPlanner` 单物品产线布局（交叉器、避开异类产出面）、`BeltLedger` 每队传送带物品台账；矿线与产线连接全部走布局规划，规划失败会回滚。
- 0.4.10 新增：分配器/路由器一对多供料，多台发电机/炮塔共用一个分配器；贴着已接料的分配器也算输入。
- 0.4.11 新增：`LayoutTactics` 布局策略网络（6 → 14 → 4），学习“直达/交叉器/绕行/分配器”；离线对比旧规则平均成本低 26%。
- 0.4.12 修改：布局网络接入游戏内布线决策（网络选绕行时禁用交叉器，失败自动回退），后台预训练，HUD 显示布局策略；游戏内仍保留规则兜底。
- 0.4.13 修改：`ensureDrillCount` 批量补钻头，同一轮最多 4 台，受计划队列上限约束；施工仍由真实工程单位完成。
- 0.4.14 修改：煤/沙线多钻头（煤 2、沙 3），`mineInputLine` 按物品自动定钻数，分配器枢纽建成后补 2 条矿线；真实数值模拟地面工厂 419s → 157s。
- 0.4.15 修改：煤/沙线优先气动钻机（`mineLine`），石墨不足自动退回机械；模拟最终硅 651 → 703，但整体 689s → 714s。`sim-game.ps1` 现在同时跑两种钻机并输出 `reports/sim-resources.png`、`reports/sim-milestones.png`。
- 0.4.16 修改：按源码修正——气动与机械都是 2x2，`drillTime` 600 → 400（约 1.5 倍），不是 3x3/9 格；`mineToBox` 优先 4 格满矿再退 2 格。
- 工具：`sim-game.ps1` 用 `Vars.headless + ContentLoader.createBaseContent()` 加载官方内容定义，读取真实成本/钻速/配方/发电/传送带吞吐，模拟 AI 的 22 个建造阶段。首轮 755 秒完成，煤全程见底、电力最低 69%、沙后期见底，地面工厂因缺硅卡约 6 分钟。
- 官方源码：`.tools/Mindustry-git`（v160.8 浅克隆，已在 `.gitignore`）；`.tools/Mindustry-src` 是之前的反编译源码。
- 未验证：游戏内冒烟测试（需要用户同意后启动游戏）。

