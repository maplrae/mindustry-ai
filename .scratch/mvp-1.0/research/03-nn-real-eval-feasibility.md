# 03 调研报告：NN v2 真实游戏接入现状与无头服务器评测可行性

> 调研方式：纯静态一手源码核查（本仓 `src/`、`.tools/Mindustry-git` v160.8 官方源码，外加只读 `javap` 反汇编 `D:\Downloads\server-release.jar` 内 `HeadlessApplication` 与 `version.properties`）。未启动图形客户端，未修改 `src/`。
> 版本核对：`D:\Downloads\server-release.jar` 内 `version.properties` 为 `number=8, build=160.8, modifier=release, buildDate=November 18, 2026`；`.tools/Mindustry-git` 提交 `19a0f40d44514f4802a8b79770456e7e32e34da0`（2026-11-18）。本报告所有未写绝对路径的相对路径均相对仓库根 `D:\xiaorui\mindustry-ai`；官方源码引用前缀 `.tools/Mindustry-git/`。

## 结论速览（关键事实 10 条）

1. **游戏内只有 `army`（ARMY，序号 1）头真正影响行为**：`src/mindustryai/ai/ArmyCommander.java:227-258` 每 90 tick（约 1.5s）在 `ModSettings.nnEnabled() && NnPolicy.ready() && cue == null && !commanded` 时调用 `NnPolicy.decide`，且仅当 `nnDecision.network()`（四头整组通过门控）为真时才用 `nnDecision.action(ARMY)` 改写军队姿态。
2. **`build`、`target`、`layout` 三个头在真实游戏中完全不被消费**：`ActionSpace` 四头定义为 `build/army/target/layout`（`src/mindustryai/nn/ActionSpace.java:71-83`），但全仓 `NnPolicy.decide` 的游戏侧唯一调用点是 `ArmyCommander.java:245`。`build` 输出从未到达 `TeamData.plans` 或 `Actuator`；`target` 不传给移动/集火目标（`targetCore` 仅由 `State.ATTACK` 决定，`ArmyCommander.java:349-369`）；`layout` 头也不参与布线（`SimpleBrain` 用的是另一套独立的 6→14→4 网络 `LayoutTactics`，且其输出在游戏内也只记录日志/显示，布线固定 `allowJunction=true`，`src/mindustryai/ai/SimpleBrain.java:2164-2170`）。
3. **游戏内回退基线不是 `RuleTeacher`**：传给 `NnPolicy.decide` 的 `ruleActions` 是硬编码的 `[HOLD, 当前ArmyTactics决策映射, NONE, DIRECT]`（`ArmyCommander.java:230-240`）。门控一旦因 build/target/layout 任一低置信或非法而整组回退（`src/mindustryai/nn/PolicyGate.java:143-169`），连 `army` 头一起回退。
4. **当前编译常量下 `ArmyCommander.update` 根本不会被调度**：`ModSettings.MILITARY_ENABLED = false`（`src/mindustryai/ModSettings.java:38`）是 `public static final boolean` 编译期常量；`RoleManager` 在 `RoleManager.java:262-265, 279-282, 290-293` 用 `if(ModSettings.MILITARY_ENABLED)` 包住 `ArmyCommander.update`，只有改常量重编译才恢复军队与 NN 调用。同时 `MINING_ONLY = true`（`ModSettings.java:47`）让 `SimpleBrain` 每 20 tick 只跑 `EconomyModules`（挖矿/加工/发电/窑炉）后直接返回（`SimpleBrain.java:519-521, 1061-1063`）。因此按当前 `src/` 原样编译，`nnEnabled=true` 在游戏里一次 `NnPolicy.decide` 都不会执行。
5. **离线 98% 胜率与游戏内差距是结构性的**：`NnBattleArena` 四头全部直接改数值世界（`build` 直接加钻机/压机/熔炉/发电机/窑炉并扣库存、`target` 给行军/攻防 1.05 倍加成、`layout` 改横线/楔形/纵队/龟缩编队，`src/mindustryai/sim/NnBattleArena.java:264-366, 425-433`），决策间隔 2 游戏秒（`src/mindustryai/sim/SimRules.java:21-23`）；游戏内只有一个 `army` 头改 `State`，且 `RETREAT` 被映射为 `State.DEFEND`（`ArmyCommander.java:252-255`）。
6. **38 维特征口径严重不一致**：`NnWorldViewBuilder` 与离线 `NnBattleArena.viewFor` 的资源归一化分母相差 6~16.7 倍（铜 5000 vs 600、铅 3000 vs 300、煤 2000 vs 300、沙 2000 vs 200、石墨 500 vs 150 等），矿点特征一边是核心 90 格内矿格数/200（钛矿通常恒 0），另一边是地图富集度 `map.copperRich()/1.2` 等；`NnWorldViewBuilder` 的 `ECON_PHASE` 按 `tick/(60*600)` 推进（10 分钟饱和到 1），`COPPER_TREND` 两边都硬编码 0.5。与 `HumanBuildDataset` 相比资源分母一致，但电力（按建筑表估算 vs 真实 `PowerGraph`）、建造队列（最近 60 tick 放置 vs 实时 `plans`）、核心血量/受损（恒 1/0）不同（`src/mindustryai/nn/HumanBuildDataset.java:300-385`）。
7. **权重不打包进 mod jar，且服务器默认不会加载/预训练 NN v2**：`ModSettings.nnModelPath()` 读 `Vars.dataDirectory/mindustry-ai/nn-v2-human.bin`，存在才用，否则读 `nn-v2.bin`（`src/mindustryai/ModSettings.java:243-250`）；jar 内无 `.bin` 资源（只读 zip 检查 `dist/mindustry-ai-0.6.12-desktop.jar` 无匹配项，`build.ps1` 也未拷贝权重）。`NnPolicy.loadOrPretrainAsync` 只在 `ClientLoadEvent`（`src/mindustryai/MindustryAIMod.java:31, 64-66`）或 `/ai nn on`（`src/mindustryai/ai/ChatDispatch.java:97-102`）触发；官方源码 `ClientLoadEvent` 仅在客户端 `ClientLauncher` 发出（`.tools/Mindustry-git/core/src/mindustry/ClientLauncher.java:245`），专用服务器上两个入口都不触发，文件不存在时虽会回退后台 `BehaviorCloner.pretrain`（1200 样本×120 轮规则教师，`NnPolicy.java:43-73, 29-36`），但需先把 `nnEnabled` 设为 true 并有人触发加载。
8. **专用服务器本身能跑 mod 和两队 `SimpleBrain`，现有 `ServerMiningTest` 是单队硬编码且按墙钟计时**：`ServerMiningTest` 由 mod 构造函数里的 `ServerMiningTest.install()` 注册（`src/mindustryai/MindustryAIMod.java:26-28`），要求 `-Dmindustryai.serverTest=true`；它只接管 `mindustryai.test.team`（默认 `sharded`）一个队，关闭波次与原版 AI，设 `buildSpeedMultiplier`（默认 8），只调 `SimpleBrain.update(team)`（`src/mindustryai/server/ServerMiningTest.java:71-145`），到墙钟 `mindustryai.test.seconds`（默认 180s）后 `System.exit(0)`（第 139-143 行），完全不调用 `RoleManager`/`ArmyCommander`/`Role.DUEL`，不判胜负。两队可仿照 `RoleManager.updateDuel`（`src/mindustryai/role/RoleManager.java:269-296`）分别 `SimpleBrain.update(teamA/teamB)`，建造走真实 `TeamData.plans` 和 `Actuator` 派工，不用 `BaseBuilderAI`；但注意 `Actuator.ensureBuilders` 会直接用 `UnitTypes.poly.spawn` 免费刷工程单位（`src/mindustryai/act/Actuator.java:431-445`），若严格“无免费单位”需依赖核心自带/地图初始工程单位而非补刷逻辑（这是现有规则 AI 本身的机制）。
9. **专用服务器游戏内加速的官方机制**：`ServerControl` 启动时设 `Time.setDeltaProvider(() -> Math.min(Core.graphics.getDeltaTime() * 60f, maxDeltaServer))`（`.tools/Mindustry-git/server/src/mindustry/server/ServerControl.java:197`），`maxDeltaServer` 默认 4（`.tools/Mindustry-git/core/src/mindustry/Vars.java:181`），`HeadlessApplication` 默认每帧 sleep 到 `renderInterval=16.6667ms`（`javap` 反汇编确认构造函数传 `0.016666668f` 且主循环 `Time.nanos()+renderInterval` 节流）。所以原版服务器没有 `speed` 控制台命令（`ServerControl.registerCommands` 命令列表第 477-1295 行无 speed），单靠 `Time.setDeltaProvider` 放大倍率只能放大每帧游戏时间步长（受 `maxDeltaServer` 和 `Interval.get` 逻辑影响），要真正“少墙钟跑 20 游戏分钟”需改 `renderInterval`/自旋循环或减小渲染间隔并配 `Time.setDeltaProvider`。客户端的 `SpeedControl` 只在 `ClientLoadEvent` 安装，服务器不会安装（`src/mindustryai/SpeedControl.java:28-47`）。
10. **胜负与观测已有官方和 mod 内抓手，但 `RoleManager` 的 `DUEL` 有客户端假设与军事常量耦合**：非战役 `attackMode=true` 时，`Logic.checkGameState` 在存活队伍数 ≤1 时触发 `GameOverEvent(winner)`（`.tools/Mindustry-git/core/src/mindustry/core/Logic.java:359-368`）；`ServerControl.gameOverListener` 默认会打印胜者、设置 `state.gameOver` 并尝试切下一张图（无人连接或无下图时 `net.closeServer()` + `state.set(State.menu)`，`ServerControl.java:106-133`），测试时应自定义 `gameOverListener` 先记录再退出/不自动换图，注意 `pvp=true` 且 `waves=false` 才是常规两队互推规则。`Role.DUEL` 在服务器上 `playerTeam()` 退到 `defaultTeam`（`RoleManager.java:466-471`），`enemyTeam()` 在 `waves=false` 时优先 `Team.crux`（第 473-495 行）；且 `MILITARY_ENABLED=false` 时 `applyEnemyRules` 关 `rtsAi`、不跑 `ArmyCommander`，`MINING_ONLY=true` 下两队只会挖矿+少量加工发电窑炉，不会造兵互攻。服务器 UI 类本身可被加载（类在 core jar 里），只要不调用 `MainHud.install/DebugHud.install`（仅客户端事件调用）或 `Vars.ui.show*`（`SimpleBrain` 不引用 `Vars.ui`），不会因 HUD 崩；`LayoutPlanner` 有共享静态 `distBuf/prevBuf/heap`（`src/mindustryai/brain/LayoutPlanner.java:444-446`），两队同线程顺序调用安全，但跨线程并行调用不安全。

---

## 一、四个 NN 头在游戏内的真实接入现状（含调用链与文件:行号表）

### 1.1 动作头定义与网络结构

- 头顺序与数量：`ActionSpace.HEADS = 4`，常量 `BUILD=0, ARMY=1, TARGET=2, LAYOUT=3`，`HEAD_NAMES = {"build","army","target","layout"}`（`src/mindustryai/nn/ActionSpace.java:71-77`）。
- 各头动作：
  - `build`（9 个）：`HOLD, MINE_COPPER, MINE_LEAD, MINE_COAL, MINE_SAND, PROCESS_GRAPHITE, PROCESS_SILICON, POWER_COAL, KILN_GLASS`（`ActionSpace.java:11-20`）。
  - `army`（4 个）：`GATHER, DEFEND, ATTACK, RETREAT`（`ActionSpace.java:29-33`）。
  - `target`（6 个）：`NONE, NEAREST_THREAT, ENEMY_CORE, OWN_CORE, ORE_FIELD, EXPANSION`（`ActionSpace.java:42-49`）。
  - `layout`（5 个）：`DIRECT, CROSS_JUNCTION, DETOUR, ROUTER_BRANCH, BRIDGE`（`ActionSpace.java:57-63`）。
- 网络：`MultiHeadNetwork` 共享主干 `input→32 tanh→20 tanh`（`NnPolicy.HIDDEN1=32, HIDDEN2=20`，`src/mindustryai/nn/NnPolicy.java:16-17`；tanh 在 `src/mindustryai/nn/MultiHeadNetwork.java:490, 497`），四个 softmax 头；`predict(float[])` 每次 new 输出数组（`MultiHeadNetwork.java:132-139`），`PolicyGate.decide` 里调用的是这个分配版本（`src/mindustryai/nn/PolicyGate.java:138`）。

### 1.2 全仓 `NnPolicy` / `nnEnabled` 调用点穷举

用 `grep` 对 `src/mindustryai` 搜索 `NnPolicy|nnPolicy|nnEnabled|DecisionRecorder|DatasetExporter|LayoutTactics\.|PolicyGate`，结果归类：

| 文件:行号 | 作用 | 是否在真实游戏循环执行 |
|---|---|---|
| `src/mindustryai/ModSettings.java:231-237` | `nnEnabled()` 读 `Core.settings.getBool("mindustryai.nn.enabled", false)`，默认 false | 读取配置的入口 |
| `src/mindustryai/MindustryAIMod.java:64-66` | `ClientLoadEvent` 里若 `nnEnabled()` 调 `NnPolicy.loadOrPretrainAsync(...,1200,120)` | 仅客户端；专用服务器不触发 `ClientLoadEvent` |
| `src/mindustryai/ai/ChatDispatch.java:97-102` | `/ai nn on` 写 `ModSettings.setNnEnabled(true)` 并 `loadOrPretrainAsync` | 聊天指令触发（服务器控制台不能直接跑 `ChatDispatch`，它处理 `PlayerChatEvent`） |
| `src/mindustryai/ai/ArmyCommander.java:227-258` | `ArmyCommander.update(team)` 内唯一 `NnPolicy.decide` 调用 | 只有调用方调用 `ArmyCommander.update` 才执行（当前被 `MILITARY_ENABLED=false` 挡住） |
| `src/mindustryai/ui/MainHud.java:591` | `NnPolicy.statusText(...)` 显示 `brain=nn/rule` 与回退率 | 仅客户端 HUD（`MainHud.install` 只在 `ClientLoadEvent`） |
| `src/mindustryai/sim/*`（`NnBattleArena`, `SelfPlayLearner`, `HumanBuildLearner`） | 离线竞技场、自博弈、人类微调评估直接调 `PolicyGate.decide` 或 `network.predict*` | 离线纯 Java，不经游戏循环 |

`DecisionRecorder`（`src/mindustryai/nn/DecisionRecorder.java`）与 `DatasetExporter`（`src/mindustryai/nn/DatasetExporter.java`）在游戏代码（`src/` 非 `nn`/`sim` 包）中**没有任何调用点**（grep 仅命中自身定义文件），游戏内不采集、不导出 NN v2 决策样本。

### 1.3 `army` 头的完整调用链与生效条件

调用链：
1. 客户端：`ClientLoadEvent` → `Events.run(Trigger.update, RoleManager::update)`（`MindustryAIMod.java:39`）。注意：**专用服务器当前不会注册 `RoleManager.update`**，因为这一行在 `ClientLoadEvent` 回调内（`MindustryAIMod.java:31-39`）。`ServerMiningTest` 自己另注册了一个 `Trigger.update`（`ServerMiningTest.java:67`）。
2. `RoleManager.update`（`src/mindustryai/role/RoleManager.java:194-240`）：
   - `Role.DUEL` → `updateDuel()`（第 218-219 行）→ 对 `playerTeam()` 和 `enemyTeam()` 分别 `SimpleBrain.update(team)`，且**仅当 `ModSettings.MILITARY_ENABLED`** 时调 `ArmyCommander.update(team)` + `OrderExecutor.update(team)`（第 279-282、290-293 行）。
   - `Role.ENEMY` → `updateEnemy()` → 同样 `if(ModSettings.MILITARY_ENABLED) ArmyCommander.update(team)`（第 261-265 行）。
3. `ArmyCommander.update(team)`：
   - 频率门控：`cmd.timer.get(0, 90f)`（`ArmyCommander.java:126`），每队 `Cmd` 独立（`states` 是 `HashMap<Team, Cmd>`，`ArmyCommander.java:79-90`），约每 90 游戏 tick（1.5 游戏秒）一次。
   - 基础规则网络：`ArmyTactics.decide(...)`（7 特征战术小网络 `brain.ArmyTactics`，不是 NN v2；`ArmyTactics.network()` 懒训练，`src/mindustryai/brain/ArmyTactics.java:58-63, 115-137`），随后 `WorldModel`（0.6.0 的 16 维姿态网络，`WorldModel.ready() && cue == null`）可能把 `next` 从 ATTACK 压成 DEFEND 或 GATHER 改成 ATTACK（`ArmyCommander.java:211-222`）。
   - NN v2 覆盖块：`if(ModSettings.nnEnabled() && NnPolicy.ready() && cue == null && !commanded)`（第 227 行）：
     - `nnView = NnWorldViewBuilder.build(team, Observer.snapshot(team), enemies[0], enemyCore != null)`（第 228-229 行）。
     - `ruleActions = {HOLD, armyRule, NONE, DIRECT}`（第 235-240 行），其中 `armyRule` 来自 `ArmyTactics` 决策而非 `RuleTeacher.army`。
     - `mask = ActionSpace.Mask.all()`，仅当 `enemyCore == null || cmd.army < attackMin` 时禁用 `ARMY` 的 `ATTACK`（第 241-244 行）。
     - 调 `NnPolicy.decide`（第 245 行）→ `PolicyGate.decide`（`src/mindustryai/nn/NnPolicy.java:123-127`）。`PolicyGate` 对**所有 4 个头**检查 argmax 是否被 mask 允许、最小 top 概率是否 ≥0.55、相邻两次特征最大跳变是否 ≤0.45（`PolicyGate.java:123-169`）。**任何一头不通过都会整组返回规则动作**。
     - `if(nnDecision.network())` 才读取 `nnDecision.action(ActionSpace.ARMY)`（第 248-249 行）：
       - `ATTACK` → `next = State.ATTACK`
       - `DEFEND` 或 `RETREAT` → `next = State.DEFEND`（**RETREAT 语义退化为 DEFEND**）
       - 其余（`GATHER`）→ `next = State.GATHER`
   - 之后还有规则护栏：`!ModSettings.attackEnabled()` 禁攻、`!ModSettings.expandEnabled()` 阻止 GATHER→ATTACK、`cmd.army < attackMin` 阻止进攻（第 262-273 行）。
   - 实际下发：只有状态**变化**时才写 JSONL `army-state`（含 `"brain": "nn"/"rule"`、`"confidence"`）和日志 `[mindustry-ai] <team> 军队状态：...`（第 275-288 行）；随后把 `State` 转成移动/攻击位置，`unit.command().commandPosition(...)`，进攻时 `commandTarget(enemyCore, false)`（第 343-370 行）。

**由此得出两个对评测至关重要的事实**：
- `PolicyGate` 统计的 `nnCount`（即 `nnDecision.network()==true`）不等于 `army` 决策改变了最终行为（可能跟规则一样，或被后面的 `attackEnabled/attackMin` 护栏改回）；JSONL 的 `brain:"nn"` 只在 `next != cmd.state` 的状态切换时记录，且 `brainNetwork` 直接取 `nnDecision.network()`（第 225、246、282 行）。
- `army` 输出要生效，必须先让 4 个头在 mask 下全部合法、4 头最小概率 ≥0.55、且 38 维特征无 >0.45 跳变。`build` 和 `layout` 头虽不改变行为，却会通过门控的 `minTop`/`illegal` **连坐否决 `army` 头**。

### 1.4 `build` / `target` / `layout` 头为何不进真实建造/目标/布线

- **build 头**：游戏内所有 `TeamData.plans` 写入点都在 `Actuator.queue`（`team.data().plans.add(plan)`，`src/mindustryai/act/Actuator.java:57-79`）和 `SimpleBrain` 内部规划直接 `team.data().plans.add`（如 `SimpleBrain.java:5906`），驱动者是 `EconomyModules`（`MiningComponent`/`ProcessingComponent`/`PowerComponent`/`KilnComponent`，`src/mindustryai/ai/EconomyModules.java:14-30`）或 `MINING_ONLY=false` 时的阶段表 `runStage`（`SimpleBrain.java:519-572`）。没有任何代码把 `nnDecision.action(ActionSpace.BUILD)` 映射成 `Block` 再调 `Actuator.queue`。`ArmyCommander` 里 `ruleActions[BUILD]` 恒为 `HOLD` 且返回值完全未读。因此 **build 头输出从未到达 `TeamData.plans` 或 `Actuator`**。
- **target 头**：`ArmyCommander` 的 `ruleActions[TARGET]` 恒为 `NONE`（`ArmyCommander.java:238`），返回值不读；进攻目标固定为 `nearestEnemyCore(team, core)`（`ArmyCommander.java:162, 349-369, 415-428`），防守目标是核心或核心 600 像素内最近敌人（`ATTACKER_RADIUS = 600f`，`ArmyCommander.java:66, 295, 346-348`），与 `TargetAction` 六种枚举无一一对应执行器。
- **layout 头**：`ActionSpace.LayoutAction`（5 个值，含 `ROUTER_BRANCH`、`BRIDGE`）与游戏内 `brain.LayoutTactics.Strategy`（4 个值 `DIRECT/JUNCTION/DETOUR/HUB`，`src/mindustryai/brain/LayoutTactics.java:18-23`）**不是同一个枚举也不是同一个网络**。游戏内 `SimpleBrain.planConveyor` 调用的是 `LayoutTactics.decide`（6 维输入、4 头策略小网络），且第 2164-2167 行注释明确写着“布局网络的结果仍然记录到 HUD，但不再禁止交叉”，下一行直接 `LayoutPlanner.route(board, lane, MAX_PATH, true)` 固定允许交叉器，`decision` 只交给 `recordLayout` 记日志/JSONL `layout-decision`（`SimpleBrain.java:2164-2170, 2248-2274`）。所以游戏内真正参与布线决策的 NN 策略影响也是零（只记录）；而 NN v2 的 `layout` 头则连布线函数都没进。

### 1.5 与离线 `NnBattleArena` 四头全参与对照

| 头 | 离线 `NnBattleArena`（`src/mindustryai/sim/NnBattleArena.java`） | 游戏内当前代码 |
|---|---|---|
| `build` | `applyBuild` 直接按动作加铜/铅/煤/沙钻机（上限 8/8/12/8）、压机（≤2）、熔炉（≤2）、燃煤发电机（≤4）、窑炉（≤1）并扣库存（第 275-326 行） | 不读该输出，不影响 `TeamData.plans` |
| `army` | `applyArmy`：ATTACK 派 65% 兵力远征（至少 4、留 2）；DEFEND 在受围攻/敌远征且铜≥35 时直接加 1 座 Duo 炮塔（≤8）；RETREAT 召回远征军（第 328-354 行） | 只映射成 `State.GATHER/DEFEND/ATTACK` 给已有单位发 `CommandAI` 坐标；RETREAT 变 DEFEND；不直接造炮塔、不召回在途（只改集合点） |
| `target` | 存 `self.targetAction`（第 269 行）：`ORE_FIELD` 使四种矿采集 ×1.05（第 172-180 行）；`NEAREST_THREAT/OWN_CORE` 防守 ×1.05（第 425-428 行）；`ENEMY_CORE` 进攻 ×1.05（第 431-433 行） | 完全不读 |
| `layout` | `applyLayout`：`CROSS_JUNCTION`→楔形 WEDGE、`DETOUR`→纵队 COLUMN、`BRIDGE`→龟缩 TURTLE、其余→横线 LINE（第 356-366 行），影响行军速度/攻防倍率（`side.formation.attack/defense/travel`） | 完全不读（游戏内连 `Formation` 编队都不由它控制） |

离线基线对手也是固定写死的 `baselineActions`（铜<90 采铜、铅<80 采铅、煤<90 采煤、电饱和<0.8 建发电等，`NnBattleArena.java:368-404`），与游戏内 `SimpleBrain` 当前复杂的矿线布线/预算/线路贯通规则不是同一套 AI。

---

## 二、训练特征与游戏内 `NnWorldViewBuilder` 特征口径差异清单

对比三方：
- **游戏内**：`src/mindustryai/observe/NnWorldViewBuilder.java:46-164`
- **离线竞技场/DAgger 状态来源**：`src/mindustryai/sim/NnBattleArena.java:457-505`（`viewFor`，DAgger `collectStates` 也是收这里的 `nnView`，第 96-98 行）
- **规则教师合成预训练**：`src/mindustryai/nn/RuleTeacher.java:121-229`（`randomWorld` 大部分维度为 `[0,1)` 均匀分布随机数）
- **人类录制重建**：`src/mindustryai/nn/HumanBuildDataset.java:294-405`

注意最终采用权重 `nn-v2-human.bin` 的起点是 `reports/nn-v2.bin`（自博弈/DAgger 训练产物），再用 `HumanBuildDataset` + `RuleTeacher.dataset` 混合微调（`src/mindustryai/sim/HumanBuildLearner.java:128-137, 183-186`）。也就是说游戏内实际跑的 `build` 权重主要在 `HumanBuildDataset` 特征分布上微调，而它从来没在真实游戏里被消费过。

### 2.1 逐项差异表

| 索引/常量 | 游戏内 `NnWorldViewBuilder` | 离线 `NnBattleArena.viewFor` | 人类录制 `HumanBuildDataset` | 差异与分布漂移影响 |
|---|---|---|---|---|
| 0-6 经济库存 `COPPER..METAGLASS` | 分母：**铜5000、铅3000、煤2000、沙2000、硅2000、石墨500、玻璃1000**（第 55-61 行） | 分母：**铜600、铅300、煤300、沙200、硅200、石墨150、玻璃100**（第 459-465 行） | 与游戏内相同（5000/3000/2000/2000/2000/500/1000，第 300-306 行） | **严重尺度漂移**：游戏内库存为离线竞技场 1/16.7~1/6.7。例如游戏内煤=400 时 `COAL=0.2`，而离线规则阈值 `COAL<0.18`（`RuleTeacher.java:37`）对应离线竞技场煤 54，游戏内要煤 360 才到 0.18；人类录制样本通常资源也低，两个权重在这批特征上看到的尺度完全不同 |
| 7 `ITEM_FILL` | `snapshot.totalItems() / snapshot.itemCapacity()`（核心容量真实值，第 62-63 行） | 六种矿库存和 `/ 2000`（第 466-467 行） | `totalItems / (4000 * max(1, cores))`（第 307-308 行） | 分母口径不同；离线分母固定 2000 且不含玻璃/其他物，游戏内是核心总仓储容量比 |
| 8 `COPPER_TREND` | **恒 0.5**（第 64 行） | **恒 0.5**（第 468 行） | **恒 0.5**（第 309 行） | 各处一致恒 0.5（但 `RuleTeacher.randomWorld` 合成预训练里它是 `[0,1)` 随机，见下） |
| 9 `ECON_PHASE` | `clamp01(Vars.state.tick / 60 / 600)`（第 65 行） | `second / MATCH_SECONDS`，`MATCH_SECONDS=600`（第 469 行；`SimRules.java:21`） | `tick/60f/600f`（第 310 行） | 口径一致：10 游戏分钟达到 1.0 |
| 10 `POWER_SATISFACTION` | 遍历建筑拿**第一个有 `power.graph` 的建筑的电网** `produced/needed`（第 73-77, 118-122 行），无电网/无耗电时 1 | 模拟发电量/需求（第 471 行） | 按固定功率表累加 `GENERATOR_POWER`/`CONSUMER_POWER`（第 313-327 行），只统计部分方块且不计耗电效率 | 游戏内只取“遇到的第一个电网”，多电网基地不代表全厂；人类估算漏掉大量耗电建筑与发电衰减 |
| 11-12 `POWER_PRODUCED/NEEDED` | `produced/10`、`needed/10`（第 123-124 行） | `produced/6`、`demand/4`（第 472-473 行） | 与游戏内一致 `/10`（第 328-329 行） | 离线分母 6 和 4，与游戏内 `/10` 不同（发电 6 单位即满，需求 4 单位即满） |
| 13 `BATTERY` | 电网电池 `stored/capacity`，无电池为 0（第 125-127 行） | **恒 0**（第 474 行） | **恒 0**（第 330 行） | 离线永远 0；若游戏内有电池非 0 就是训练未见输入 |
| 14-17 `PLAN_COUNT/BELTS/DRILLS/FACTORIES` | 真实 `team.data().plans` 遍历分类（`/64, /64, /16, /8`），非 transportation/drills 全部算 `factoryPlans`（含炮塔、墙、电力节点等，第 78-90, 129-132 行） | `PLAN_COUNT=0`，**BELTS/DRILLS/FACTORIES 未赋值默认 0**（第 475 行，仅设 PLAN_COUNT 和 BUILDER_BUSY） | 用最近 **60 tick（1 秒）**内放置事件近似队列，`plans/64` 等（第 332-353 行） | 离线竞技场里 15、16、17 三维**永远 0**；游戏内真实队列非零时这些维度是分布外输入；人类录制的“1 秒放置数”不是“当前待建队列长度”（正常队列少，但大规模一次排线 60 tick 内全下完会瞬时冲高） |
| 18 `BUILDER_BUSY` | 工程单位中有 `buildPlan()` 的比例，无工程单位为 0（第 91-107, 133-134 行） | **恒 0**（第 476 行） | `plans > 0 ? 1f : 0f`（第 354 行），0/1 二值 | 离线恒 0；人类数据非 0 即 1；游戏内是连续比例。`RuleTeacher.build` 在 `BUILDER_BUSY>0.85` 时判 HOLD（`RuleTeacher.java:32-34`） |
| 19-25 军队构成 | 排除 `BuilderAI` 或 `buildSpeed>0` 的单位后计 `combatUnits`（注意：不看 `isCommandable` 或 `targetGround/targetAir`，非战斗特种非建造单位也会算入）；`enemyUnits` 参数来自 `ArmyCommander` 核心 `THREAT_RADIUS` 内敌人（第 97-116, 136-143 行） | `ownArmy = army + expedition`；`enemyArmy = enemy.army + enemy.expedition + enemy.siege`（含在途和围城敌军，第 478-486 行）；`ARMY_HEALTH` 是 `coreHp>50% ? 0.9 : 0.6` 硬编码近似，`AIR=0`，`ENEMY_CORE=1` | `army = max(0, snapshot.units() - 1)`（扣 1 个工程单位），`AIR=0`，`ARMY_HEALTH` 为 0 或 0.9，`ENEMY_CORE=1`（第 356-365 行） | 游戏内 `ARMY` 与 `ENEMY` 口径不对称：己方 `ARMY` 是全图（team.data().units）非 builder 单位，敌方 `ENEMY` 却只是核心周围 1100 像素内的威胁单位（`ArmyCommander.java:154`），远处敌方主力不在 `ENEMY` 里 → `ARMY_RATIO` 在游戏内虚高，更容易触发 ATTACK。离线双方 `army` 都是全场兵力 |
| 26 `THREAT` | `snapshot.threat / 20`，`threat` 是核心 1100 像素 + 最多 24 个最近受损建筑 400 像素内去重敌人数（第 146 行；`src/mindustryai/observe/Observer.java:78-114`） | `(siege + enemy.expedition*0.5)/10`（第 488 行），分母 10 且只算压境/在途兵力 | `enemy / 20`（第 366 行），`enemy` 来自录制快照全局敌人数 | 分母差一倍（游戏 20 vs 离线 10）：游戏内需要 20 个威胁才到 1.0，`RuleTeacher` 的 `THREAT>0.15`（`RuleTeacher.java:69`）在游戏内=3 个敌兵，在离线=1.5 个围城兵力。且游戏内包含敌方侦察兵路过核心 1100 像素就算威胁 |
| 27-28 `CORE_HEALTH / CORE_DAMAGED` | 真实核心血量比例、`core.wasRecentlyDamaged()`（第 147-149 行） | 真实模拟核心血量、`recentlyDamaged`（受击后 `siege<=0` 时清除，第 127-129, 257-259, 489-490 行） | **恒 1.0 和恒 0**（第 367-368 行） | 人类录制样本完全丢失核心受损状态；这两维在 build 人类微调里只有 1/0 固定值 |
| 29 `THREAT_PRESSURE` | `threat / max(1, combatUnits + 1)`（未先归一化再相除，第 150-151 行） | `siege / max(1, army + duo*1.5)`（第 491-492 行） | `threat / max(1, army + 1)`（第 369 行） | 注意 `RuleTeacher.randomWorld` 用的是 `threatNorm / max(0.25, armyNorm + 0.25)`（`RuleTeacher.java:215-216`），尺度口径又不一样（一个用原始人数除人数，一个用 0~1 归一化值相除） |
| 30-34 `ORE_*` | 核心为中心 ±90 格方形内非 solid 矿格数 `/200`（钛按 `Items.titanium` 矿格），按核心坐标缓存（第 154-157, 166-204 行） | **地图富集度系数** `/1.2` 或 `/1.25`，钛矿为 `map.titaniumRich()`（第 494-499 行） | 有地形时 `countNear(item, cx, cy, 90)/200`（中心用前 32 个放置点均值近似）；无地形按“是否见过该物品”填 **0.55 或 0.2**（第 372-380, 389-405 行） | **语义级不一致**：游戏/人类是矿格数量密度（0~1 取决于矿格数），离线是地图富集倍率（如 `copperRich()` 约 0.8~1.5 → 特征常在 0.65~1.0）。Serpulo 多数地图**无钛矿**，游戏内 `ORE_TITANIUM` 长期恒 0，而离线 `RuleTeacher.randomWorld` 均匀随机、竞技场给富集值；`RuleTeacher.layout` 在 `ORE_TITANIUM>0.4` 时输出 `CROSS_JUNCTION`（`RuleTeacher.java:105-107`），在真实无钛地图上这一规则教师分支几乎永不触发，但合成预训练里常触发 |
| 35 `MATCH_TIME` | `tick / 60 / 1200`（20 分钟到 1，第 160 行） | `second / 1200f`（第 501 行） | `tick/60f/1200f`（第 383 行） | 一致 |
| 36 `DIFFICULTY` | `Difficulty.current().ordinal()/3`（mod 自己的难度档，第 161 行；默认档见 `ModSettings.java:75` 默认 index=1，即 0.33） | **恒 0.33**（第 502 行） | **恒 0.33**（`DEFAULT_DIFFICULTY`，第 30, 384 行） | 游戏内若切到“简单/困难/残酷”，DIFFICULTY 变成 0 / 0.67 / 1.0，而离线几乎只见过 0.33；`RuleTeacher.randomWorld` 则是均匀随机。`RuleTeacher.target` 在 `DIFFICULTY>0.66` 时输出 `EXPANSION` |
| 37 `WAVE` | `Vars.state.wave / 50`（第 162 行） | `self.attacksSent / 10`（**己方已发起进攻波次**，不是游戏波次！第 503 行） | 录制真实游戏波次 `wave/50`（第 385 行） | **同名不同义**：离线 `WAVE` 是 NN 发起远征次数/10，游戏内是生存波次（测试若 `waves=false` 则恒 0），合成随机数据又是 0~1 均匀值 |

### 2.2 `RuleTeacher.randomWorld` 合成预训练的额外偏差

- `randomWorld` 把 38 维先全部设为 `random.nextFloat()`（`RuleTeacher.java:196-199`），只覆盖了军队、核心、威胁、矿点、时间三维等部分维度；像 `COPPER`、`COAL`、`POWER_*`、`PLAN_*`、`BUILDER_BUSY` 等在经济真实语境高度相关的特征在合成预训练里是**独立均匀分布**。`randomWorldForBuild` 为了凑 9 类平衡，手工固定 `PLAN_COUNT=0, BUILDER_BUSY=0` 并把触发库存直接写成 `0.05`（`RuleTeacher.java:132-191`）。
- 这导致：
  1. 背景预训练（游戏内无权重文件时的兜底 `NnPolicy.pretrainShared`，1200 样本 120 epoch，`NnPolicy.java:29-36, 62`）学到的分布是“合成随机特征 + 规则阈值标签”，与 `nn-v2.bin`（竞技场 DAgger + 自博弈）和 `nn-v2-human.bin`（人类特征微调）都不是同一分布。
  2. `PolicyGate.Config` 默认 `minConfidence=0.55`、`maxFeatureJump=0.45`、`detectSuddenChange=true`（`src/mindustryai/nn/PolicyGate.java:15-20`）。`NnWorldViewBuilder` 中 `THREAT`、`CORE_DAMAGED`、`ARMY_RATIO`、`PLAN_*` 都是易跳变维度：一次核心受击 `CORE_DAMAGED` 从 0 跳 1（跳变 1.0 > 0.45）、敌兵进出 1100 半径使 `ARMY_RATIO` 跳 0.5，都会触发 `SUDDEN_CHANGE` 整组回退（`PolicyGate.java:123-135`）。而且回退分支也调用 `state.accept(features)` 更新 `lastFeatures`（第 133 行），意味着抖动后下一拍基线已重置。跨队共用时问题更严重（见 §四.4）。

---

## 三、权重加载与预训练路径（服务器/客户端差异）

### 3.1 权重文件位置与加载优先级

- `ModSettings.nnModelPath()`（`src/mindustryai/ModSettings.java:243-250`）：
  1. 检查 `Vars.dataDirectory.child("mindustry-ai/nn-v2-human.bin").exists()`，存在则返回该路径；
  2. 否则返回 `dataDirectory/mindustry-ai/nn-v2.bin` 的路径（**不检查 `nn-v2.bin` 是否存在**，把判断留给调用方）。
- 不随 jar 打包：`dist/mindustry-ai-0.6.12-desktop.jar`（最新 dist jar）内 zip 条目无 `.bin`；`build.ps1:36-50` 只做 gradle `jar` 与复制，不打包 `reports/*.bin`。仓库根有 `reports/nn-v2.bin`（9688 字节）和 `reports/nn-v2-human.bin`（9688 字节），需手工复制到游戏数据目录 `mindustry-ai/` 下。本机当前用户数据目录 `%APPDATA%\Mindustry\mindustry-ai\` 只有 `events.jsonl`，没有这两个 `.bin`。
- 专用服务器的 `dataDirectory`：官方 `ServerLauncher.init()` 设 `Core.settings.setDataDirectory(Core.files.local("config"))`（`.tools/Mindustry-git/server/src/mindustry/server/ServerLauncher.java:43`），`Vars.init()` 中 `dataDirectory = settings.getDataDirectory()`（`Vars.java:337`）。所以 `server-test.ps1` 在临时目录 `$dir` 里运行时，`dataDirectory` 是 `$dir\config`，权重必须放在 `$dir\config\mindustry-ai\nn-v2-human.bin`（或 `nn-v2.bin`）。同理 `settings.json` 在 `$dir\config\settings.json`（`Vars.loadSettings` 调 `settings.load()`，`Vars.java:491-503`），若把桌面端 `%APPDATA%\Mindustry\settings.json` 原样复制过去，其中 `mindustryai.nn.enabled` 若为 true 会被服务器读取——但当前 mod 加载流程在服务器上没人根据它调 `loadOrPretrainAsync`（见下）。

### 3.2 加载与预训练触发流程

`NnPolicy.loadOrPretrainAsync(modelPath, 1200, 120)`（`src/mindustryai/nn/NnPolicy.java:43-73`）：
- 静态字段：`private static volatile MultiHeadNetwork shared; private static volatile boolean ready; private static volatile boolean pretraining;`（第 19-21 行），synchronized 方法内若 `ready || pretraining` 直接返回（第 44-46 行），即**整个 JVM 只会加载/训练一次，之后换路径或 `/ai nn off` 再 `/ai nn on` 都不会重载权重**（`reset()` 会把 `shared=null, ready=false` 并清 gate state，但 `reset()` 没有游戏内调用点，`NnPolicy.java:129-133`）。
- 后台守护线程 `mindustry-ai-nn-v2`：
  1. 若 `modelPath` 是常规文件则 `MultiHeadNetwork.load(modelPath)`（校验 magic `MNN2` 与 `FORMAT_VERSION=2`，`MultiHeadNetwork.java:24-25, 411-440`）；`catch(Throwable ignored)` 吞掉一切异常（包括维度不匹配之外的 IO/损坏错误）并记日志也没有——**加载失败没有任何日志**，静默转入预训练（`NnPolicy.java:51-59`）。
  2. 未加载成功则 `pretrainShared(1200, 120)`：新建 `MultiHeadNetwork(38, 32, 20, HEAD_SIZES, DEFAULT_SEED)`，用 `RuleTeacher.dataset` 生成 1200 训练 + 240 留出样本，`BehaviorCloner.pretrain` 以 lr=0.01、120 epoch 行为克隆（`NnPolicy.java:29-36`，`src/mindustryai/nn/BehaviorCloner.java:39-45`）。预训练完置 `ready=true`。**注意这套预训练权重不是 `reports/nn-v2.bin` 的自博弈+DAgger 权重，也没经过 98% 胜率验证的竞技场流程**。
  3. 若预训练也抛异常，同样静默 `ready=false`，主循环永久用规则兜底，仅 HUD `statusText` 能显示“加载/训练中（规则）”（`NnPolicy.java:64, 143-151`），无控制台日志。

**服务器/客户端差异对照**：
- 客户端：`ClientLoadEvent`（`ClientLauncher.java:245` 才 fire）里触发 `loadOrPretrainAsync`；同事件里 `LayoutTactics.trainIfNeeded`（后台线程）、`WorldModel.pretrainShared` 和 `ArmyTactics.network`（`MILITARY_ENABLED` 为真时）也启动预训练（`MindustryAIMod.java:43-65`）。`/ai nn on` 走 `PlayerChatEvent`（`MindustryAIMod.java:55`）→ `ChatDispatch.applySetting` 再次触发 `loadOrPretrainAsync`。
- 专用服务器：
  - `ClientLoadEvent` 永不触发，`MindustryAIMod` 构造函数里只执行了 `ServerMiningTest.install()` 和注册一个永不会触发的监听器（`MindustryAIMod.java:26-67`）。
  - 官方服务器触发命令流程是 `ServerControl` 构造时解析命令行 args 执行 `host ...`（`ServerControl.java:217-234, 512-565`）；控制台 stdin 命令通过 `serverInput` 读入并 `Core.app.post(() -> handleCommandString(line))`（`ServerControl.java:83-104`）。**控制台执行不了 `/ai nn on`**（`/ai` 是玩家聊天指令，`PlayerChatEvent` 需真实玩家发聊天，无头服务器无玩家连入时发不出；即使 `ServerControl` 有 `js` 命令（`ServerControl.java:667`）也只是脚本环境）。
  - 因此服务器上要启用 NN，需要在测试入口（如扩展 `ServerMiningTest` 或 `ServerLoadEvent`/`WorldLoadEvent` 监听器）显式 `ModSettings.setNnEnabled(true)` 并调 `NnPolicy.loadOrPretrainAsync(...)`（或写 `settings.json` 后再主动触发加载）。`LayoutTactics`/`ArmyTactics` 在服务器上也不会由 mod 入口预训练，但 `LayoutTactics.trainIfNeeded()` 在 `SimpleBrain` 首次规划前未训练时 `ready()=false` 直接走规则（`LayoutTactics.java:51-55`），`ArmyTactics` 若 `ArmyCommander` 被调用会同步懒训练 `network()`（`ArmyTactics.java:58-63, 115-116`，注意 `train()` 800 样本×240 轮是同步 CPU 开销，客户端是后台预热的，服务器首次军队调用会在主线程同步训练一次）。
  - `DecisionRecorder`/`DatasetExporter` 服务器上同样完全未被调用，采集评测数据需自行加采样钩子。

---

## 四、专用服务器跑真实 NN/双人对局评测的可行性与障碍（附官方源码依据）

### 4.1 现有 `ServerMiningTest` 与启动链路核对

- **服务器 jar 存在且版本匹配**：`D:\Downloads\server-release.jar` 存在（19,353,710 字节），内部 `version.properties` 确认 build `160.8`。
- **mod 加载机制**：`ServerLauncher.init`（`ServerLauncher.java:43-84`）：
  - `Core.settings.setDataDirectory(Core.files.local("config"))` → 工作目录下 `config/`。
  - `Vars.loadSettings()`、`Vars.init()` → `Vars.init` 内 `modDirectory = dataDirectory.child("mods/")`（`Vars.java:343`）并 `mods.load()`（`Vars.java:392`）。
  - `mods.load()` 扫描 `modDirectory` 下 jar/zip（`src/mindustryai` 外部：`.tools/Mindustry-git/core/src/mindustry/mod/Mods.java:514-550`），加载主类时 `main.getDeclaredConstructor().newInstance()`（`Mods.java:1204`）——**即 mod 构造函数在 mod 加载阶段就会执行，早于地图加载**；随后 `ServerLauncher.init` 里 `mods.eachClass(Mod::init)`（`ServerLauncher.java:81`）调用 `Mod.init()`（`MindustryAIMod` 未覆写 `init()`，逻辑全在构造函数），最后 fire `ServerLoadEvent`（第 83 行）。
  - 因此 `-Dmindustryai.serverTest=true` 必须**在 JVM 启动命令行 `-jar` 之前传入**，mod 构造函数执行时 `ServerMiningTest.ENABLED`（`static final boolean` 初始化读 `Boolean.getBoolean`）才为 true，`install()` 才注册 `Trigger.update` 并固定 `Mathf.rand` 种子（`src/mindustryai/server/ServerMiningTest.java:37, 54-69`）。`server-test.ps1:51-61` 正是这么做的。
- **地图加载与启动模式**：`server-test.ps1:67` 运行 `java @jvmArgs -jar $serverJar "host $Map survival"`。`ServerControl` 构造时 post 一个任务解析 args，按逗号分隔多条命令（`ServerControl.java:217-234`）。`host` 命令（第 512-565 行）查找地图（支持名字里 `_` 与空格互换，`plainName().replace('_',' ')`），`world.loadMap` + `logic.play()`。要双队对局，地图本身必须含两队核心（现有默认地图多为玩家 sharded 核心 + 无核心敌队/无核心位，需选带多核心的地图或加载后在对应队伍生成核心/单位——若走生成核心要慎重避免违反“正式规则”约束，选自带双核心 PVP/attack 地图更干净）。
- **`ServerMiningTest` 硬编码清单**（`src/mindustryai/server/ServerMiningTest.java`）：
  - 只选单一队伍 `mindustryai.test.team`（默认 `sharded`，第 76-82 行）；找到 `team.core()==null` 就每帧重试（第 84-90 行）。
  - 硬编码 `team.rules().rtsAi=false, buildAi=false, aiCoreSpawn=false`，`Vars.state.rules.waves=false`（第 93-97 行）——**关掉了 `attackMode` 之外的影响，但没有设置 `rules.pvp=true` 或 `rules.attackMode=true`**。
  - `rules.buildSpeedMultiplier` 默认 8（第 99-100 行），工程单位通过 `Actuator.ensureBuilders(team, core, 3)` 补到 3 台 Poly（第 102, 130 行）。
  - 每帧 `SimpleBrain.update(team)`（第 128 行）——内部 `Interval` 按 `Time.delta` 限频 20 tick（`SimpleBrain.java:453`）。
  - **计时用墙钟 `System.nanoTime()`**：注释明言“headless 下 Time.time 推进的是逻辑帧，不是真实秒”（第 104-108 行），每 30 **真实秒**采样，到 `mindustryai.test.seconds`（默认 180 **真实秒**）打 `final` 后 `System.exit(0)`（第 133-144 行）。
  - 采样内容：`[aimining] sample t=...s core cu=... pb=... coal=... sand=... silicon=... graphite=... rate ... drills ... plans ... belts ... heldCu ... builders ... stage ...` + `drill-backlog` + `structs`（第 273-307 行），外加 `logOres()` 矿量统计（第 179 行）。不采集胜负、不采集 NN 门控指标、不采集队伍 2。

### 4.2 两队无头对局与“免费资源 / 原版 AI”问题

- **双队大脑驱动**：可以完全绕开 `Role.DUEL`/`RoleManager`，在测试入口（改造后的 server test 或专用评测入口）每 `Trigger.update` 对 `Team A` 与 `Team B` 各调用 `SimpleBrain.update(team)`（以及当 `MILITARY_ENABLED=true` 重编译后的 `ArmyCommander.update(team)`）。`SimpleBrain` 已有按队隔离的 `TeamState`（`state.load()` 换入静态工作区、`finally state.save()` 存回，`src/mindustryai/ai/SimpleBrain.java:285-373, 434-444`），专为双方托管设计。`RoleManager.updateDuel()` 本质也就是对每个队分别调这两个方法（`RoleManager.java:275-295`）。
- **为什么要绕开 `Role.DUEL` 直接驱动**：
  1. `RoleManager.update` 只在 `ClientLoadEvent` 注册（`MindustryAIMod.java:39`），专用服务器默认不跑。
  2. `RoleManager.toggle`/`enable` 是 `private static`，外部只有 `toggle(Role)` 公开可用；`toggle(Role.DUEL)` 虽可在服务器调，但 `playerTeam()` 取 `Vars.player`（服务器 `Vars.player` 可能是默认空玩家对象）否则 `defaultTeam`（`RoleManager.java:466-471`），`enemyTeam()` 在 `waves=false` 时挑有核心的 `crux` 等候选队（第 473-495 行），`CANDIDATES` 顺序固定 `crux, malis, blue, green, sharded`（第 37 行），队伍绑定不如显式传 Team 清晰。
  3. `RoleManager` 的 `applyEnemyRules`/`applyDuelTeam` 在 `MILITARY_ENABLED=false` 时强制关 `rtsAi`，为真时开原版 `rtsAi=true, aiCoreSpawn=true`（第 171-183, 299-312 行）——原版 RTS AI 也会抢资源和造兵，干扰“本 mod 规则 vs NN”或“NN vs Rule”的归因。自己做测试驱动可以把两队 `rtsAi=false, buildAi=false, aiCoreSpawn=false`，`waves=false`，`pvp=true`，`attackMode=true`（开启互推胜负判定），让行为完全由被测大脑决定。
- **建造是否走真实计划、有没有 `BaseBuilderAI` 免费资源**：
  - 未使用 `BaseBuilderAI`：全仓 `src/` grep 无 `BaseBuilderAI` 引用（只 grep 到 `BuilderAI`）。建造全部通过 `Actuator.queue` 写 `team.data().plans`（`src/mindustryai/act/Actuator.java:57-79`），由原版 `BuilderAI` 工程单位施工并真实消耗核心/背包材料，施工速度受 `buildSpeedMultiplier` 影响（该倍率默认 8 是 `ServerMiningTest` 主动改的，评测门禁建议设为 1 或两队对称）。
  - **需要注意的“免费单位”点**：`Actuator.ensureBuilders` 在 builder 不足时直接 `UnitTypes.poly.spawn(team, ...)`（`Actuator.java:431-445`），`SimpleBrain.updateActive` 每次推进都会调 `Actuator.ensureBuilders(team, snapshot.core, builderTarget)`（`SimpleBrain.java:481-485`），`ServerMiningTest` 自己也每帧调 `ensureBuilders(..., 3)`（`ServerMiningTest.java:130`）。这是当前 mod 规则 AI 固有的工程兵补充机制，不是 NN 特有；若评测口径要求“严格不生成免费单位”，两队要对称处理或改成只接管已有 builder，否则建造能力依赖 Poly 生成速率。
  - `MINING_ONLY=true`（当前编译常量，`ModSettings.java:47`）下，两队只跑挖矿+加工+发电+窑炉组件（`SimpleBrain.java:519-521, 1061-1063`），不会造兵营、炮塔、工厂；即使把 `MINING_ONLY` 改 false，只要 `MILITARY_ENABLED=false`（第 507、526、644 行等），军事阶段与单位生产依然被跳过。因此**当前源码原样跑两队对局不会发生军事互推，20 分钟也很难分出核心摧毁胜负**，只会比较核心血量（不变）或经济指标。

### 4.3 客户端依赖与无头崩溃风险核查

- **`ClientLoadEvent` 相关**：只在客户端触发（`ClientLauncher.java:245`），因此 `DebugHud.install()`、`MainHud.install()`、`SpeedControl.install()`、`RoleManager::update` 注册、`WorldModel`/`ArmyTactics`/`LayoutTactics` 后台预热、`NnPolicy.loadOrPretrainAsync` 在服务器上**全部不会执行**（`MindustryAIMod.java:31-67`）。
- **HUD 与 `Vars.ui`**：
  - `MainHud.java`、`DebugHud.java` 导入 `arc.scene.ui.*`、`mindustry.ui.Styles`（`src/mindustryai/ui/MainHud.java:6-16`、`src/mindustryai/debug/DebugHud.java:6-14`）。在专用服务器上这些类文件存在于 core jar 内，`Vars.ui` 在 headless 下通常为 null 或仅在特定路径初始化；由于服务器从不调用 `install()`，`MainHud`/`DebugHud` 不会被类加载初始化（除非别处静态引用——`SimpleBrain` 只被 `MainHud` 单向引用，`SimpleBrain` 自身不 import `MainHud`/`DebugHud`）。
  - `SimpleBrain` 全文 grep 无 `Vars.ui`、`Vars.player`（第 3-54 行 import 也全是 world/ai/math/log 类）；`ArmyCommander` 同样无 `Vars.ui`；`OrderExecutor` 无 `Vars.player`/`Vars.ui`。
  - `AvatarManager`（`tryDuelPilot` 在 `MILITARY_ENABLED=false` 时直接 return，`RoleManager.java:315-318`）、`CommandInput`（只用 `Core.settings`）在服务器路径上也不会弹 UI。`JsonlLog.event` 写 `Vars.dataDirectory/mindustry-ai/events.jsonl`，纯文件 IO，headless 安全且自带 `try/catch(Throwable)`（`src/mindustryai/log/JsonlLog.java:19-46`）。
- **其它预训练触发点**：
  - `LayoutTactics`：只在 `SimpleBrain` 布线规划里调 `decide`（未 ready 走规则，`LayoutTactics.java:51-55`）和 `layoutName` 里调 `ready()`，服务器上不会自动 `trainIfNeeded`，因此服务器里 `SimpleBrain` 的布局日志恒为 `规则`，不崩但行为与客户端预训练后不一致（而且反正布线固定 `allowJunction=true`）。
  - `WorldModel`：只在 `ArmyCommander.update` 里检查 `WorldModel.ready()`（`ArmyCommander.java:211`），服务器未预热则 `ready=false` 不干预，不崩。
  - `ArmyTactics`：若启用 `ArmyCommander`，首次 `decide` 调 `network()` 同步训练一次（`ArmyTactics.java:58-63`），纯 Java `TinyNetwork`，无 UI 依赖。
  - `NnPolicy`：本身纯 Java（`NnPolicy`、`PolicyGate`、`MultiHeadNetwork` 零游戏 import），在 headless 下完全可加载和推理。

### 4.4 同 JVM 两队共享静态状态带来的偏置（重要）

若在同一专用服务器 JVM 内同时跑“NN 队”和“规则队”（尤其两队都调 `NnPolicy.decide`，如 NN vs NN 或不同权重对比）：

1. **`NnPolicy` 共享单例与共享门控状态（严重）**：
   - `NnPolicy` 只有一个全局 `shared` 网络（`NnPolicy.java:19`），不能同时让 A 队用权重 X、B 队用权重 Y；想让 A=NN、B=Rule，只能靠 A 队调 `NnPolicy.decide`、B 队完全不调（或调 `PolicyGate.decide` 传不同 `MultiHeadNetwork` 和独立 `State`）。
   - **`private static final PolicyGate.State state`（第 22 行）是全 JVM 共享的**！`PolicyGate.State` 里存着 `lastFeatures` 与累计计数（`PolicyGate.java:24-32`），`decide` 用它与当前特征算 `maxJump` 判 `SUDDEN_CHANGE`（`PolicyGate.java:123-135`）。如果两队交替调用 `NnPolicy.decide`：第 2 队拿第 1 队的特征当“上一次特征”，两队地图位置/库存/兵力不同，几乎每拍都可能 `maxJump>0.45` 造成**灾难性互相触发回退**；同时 `nnCount/ruleCount` 统计混成一锅，无法分队归因。`NnPolicy.reset()` 还会清掉另一队的状态。离线 `NnBattleArena` 之所以正确，是因为它给红蓝双方各 new 了独立的 `gateState` / `redGateState` 并直接调 `PolicyGate.decide`（`NnBattleArena.java:70-71, 105-117`）。
   - 解决路径：测试/正式代码需要每队独立的 `PolicyGate.State`（如按 `Team` 存 `PolicyGate.State` 或改为实例级 `NnPolicy`），并让不同策略显式传各自的 `MultiHeadNetwork`（不依赖全局 `shared`）。这是设计 1.0 门禁前必须知道的事实性约束。
2. **`PolicyGate.config` 也是全局 static final**（`NnPolicy.java:23`），两队共用阈值配置。
3. **`SimpleBrain` 与 `LayoutPlanner` 的共享可变静态**：
   - `SimpleBrain` 主体 `TeamState` 做了按队存取（`SimpleBrain.java:313-372`），但仍有未按队隔离的静态字段：`routeBudget` 每队进入 `updateActive` 时重置为 `ROUTE_BUDGET`（第 464 行，同线程顺序执行没问题）、`layoutTeam/layoutStrategy/layoutConfidence/layoutNetwork/layoutLoggedAt`（第 273-277 行，两队交替会导致 layout 日志/缓存每队视角互相覆盖，只影响观测不影响决策）、`linkWarnTimer`（第 92 行，日志限频共享）。同一线程（游戏主循环 `Trigger.update`）顺序调两队是安全的；**不要在多线程并行跑两队**（`LayoutPlanner` 的 `distBuf/prevBuf/heap` 是共享静态缓冲区，`LayoutPlanner.java:444-446`，`SimpleBrain` 大量静态工作区也假设单线程顺序调用）。
4. **其它随机源**：`ServerMiningTest` 在 `install()` 里 `Mathf.rand.setSeed(seed)`（`ServerMiningTest.java:61-65`）固定全局随机种子；单 JVM 内两队先后执行，后续随机数消耗取决于上一队行为，非严格镜像对称，需要多次换种子/换边消除偏差。

### 4.5 加速机制：如何在更少墙钟时间模拟 20 分钟游戏

官方源码链路与可改动点：

- **默认服务器时间流**：
  - `ServerControl.setup` 设置 `Time.setDeltaProvider(() -> Math.min(Core.graphics.getDeltaTime() * 60f, maxDeltaServer))`（`ServerControl.java:197`），`maxDeltaServer=4f`（`Vars.java:181`）。
  - `Time.setDeltaProvider` 是 `arc.util.Time` 的全局静态方法（客户端 `ClientLauncher.java:84` 与本 mod `SpeedControl.install` 的 `Time.setDeltaProvider`（`src/mindustryai/SpeedControl.java:34-45`）都证明这是官方/本仓统一加速入口）。
  - `HeadlessApplication`（反汇编 `D:\Downloads\server-release.jar` 中 `arc/backend/headless/HeadlessApplication.class`）：默认构造函数把 `0.016666668f`（1/60s）乘以 `1e9` 存为 `renderInterval = 16,666,668` 纳秒；`mainLoop` 每轮用 `Time.nanos()` 计算与 `nextTime` 的差并 `Threads.sleep(...)` 睡够间隔。`Core.graphics` 是 `MockGraphics`，`getDeltaTime()` 返回真实经过时间（上限受 sleep 后帧间隔约束，通常 ~0.0167s，所以默认服务器约 60 tick/墙钟秒，1 游戏秒 ≈ 1 真实秒）。
- **原版控制台命令限制**：
  - `ServerControl.registerCommands()`（`ServerControl.java:476-1300`）有 `host`、`pause`、`rules`、`fillitems`（直接塞满核心物品，禁用于正式评测）、`config`、`gameover`（强制触发 game over，第 1234-1242 行）等，**没有 `speed` 或 `timescale` 命令**。命令行参数按逗号分隔多条启动命令（`ServerControl.java:217-219`），例如 `"host Map attack"` 或 startup commands。
- **有效加速路径（供未来测试入口实现，不需改官方 jar）**：
  - 由于 `HeadlessApplication` 的 `renderInterval` 是 `protected` 字段且构造器 `HeadlessApplication(arc.ApplicationListener, float renderIntervalSeconds, Cons<Throwable>)` 公开，但 `ServerLauncher.main` 写死了 `new HeadlessApplication(new ServerLauncher(), ...)`（默认 60 FPS）；不改启动器的前提下，可在评测入口里：
    1. 用 `Core.app.getApplicationListener()` 或反射拿 `HeadlessApplication.renderInterval` 改小（例如改为 `0` 或 `0.0005f`，后者 `renderInterval<0` 才不 sleep，0 时会一直满速循环，字节码确认判断条件是 `renderInterval < 0` 走无 sleep 分支——严谨说反汇编第 64-71 行是 `renderInterval l2f fconst_0 fcmpl iflt 230`，即 **`<0` 才跳过 sleep**，设 0 会进入 `lcmp<=0` 分支不 sleep，也等价全速），并设 `maxDeltaServer` 放大（如 `maxDeltaServer = 60f` 或 `240f`）；
    2. 更稳妥可控的是调 `Time.setDeltaProvider(...)` 固定每帧返回固定逻辑帧步长（例如固定 `delta = 1.0f` 即 1 tick，或用倍率 × `maxDeltaServer`），同时缩短帧 sleep 间隔。固定 delta（如每帧 delta=1 或 2）比单纯放大墙钟 delta 更好，因为 `Interval.get` 内部按 `Time.delta` 扣减且单帧 delta 过大时工程单位/弹道跨格精度下降（本仓 `SpeedControl` 注释也承认高倍率降低碰撞/移动精度，`SpeedControl.java:14, 44`）。
  - 计时口径建议：**测试时长与采样用游戏逻辑 `Vars.state.tick` 或 `Time.time`（游戏内时间）而不是 `System.nanoTime()`**。`ServerMiningTest` 当前用墙钟（`ServerMiningTest.java:104-108, 133-140`），一旦开启加速，墙钟 180 秒会跑掉远超 180 游戏秒的内容。`Logic.update` 每帧未暂停时 `state.tick += Core.graphics.getDeltaTime() * 60f` 并 `Time.update()`（`.tools/Mindustry-git/core/src/mindustry/core/Logic.java:524-544`）——注意 **`Logic` 累加 `state.tick` 用的是 `Core.graphics.getDeltaTime()`（原始秒数），而游戏实体/`Interval` 用的是 `Time.delta`（来自 `Time.setDeltaProvider`）**！因此若用 `Time.setDeltaProvider` 放大 8 倍，实体按 8 倍速走，但 `Vars.state.tick` 仍按真实帧间隔走！而 `NnWorldViewBuilder` 的 `ECON_PHASE` 和 `MATCH_TIME` 读的正是 `Vars.state.tick`（`NnWorldViewBuilder.java:65, 160`），这会造成加速下时间特征推进变慢。更干净的加速是缩小 `renderInterval` 让墙钟帧率本身提高（这样 `Core.graphics.getDeltaTime()` 变小、`Time.delta` 每帧仍是小步长、`state.tick` 与实体推进同步，且不改变物理步长精度），例如 `renderInterval` 缩到 1ms（约 16 倍速，20 游戏分钟 ≈ 75 墙钟秒）或不 sleep 满速跑并在测试代码里统计 `state.updateId`/`Time.time`。这是官方代码层面非常具体的坑，建议在后续实现时实测核对。

### 4.6 胜负判定、观测数据回收与现有日志

- **胜负判定官方机制**（`src/mindustryai` 之外：`.tools/Mindustry-git/core/src/mindustry/core/Logic.java:327-373`）：
  - `Logic.update` 里 `runStateCheck = !net.client() && !world.isInvalidMap() && !state.isEditor() && state.rules.canGameOver`（`Logic.java:517`），满足条件才跑 `checkGameState`。
  - 非战役地图（`!state.isCampaign()`）：
    - 若 `!state.rules.attackMode && state.teams.playerCores().size == 0`：判 `waveTeam` 胜。`playerCores()` 返回的是 **`get(state.rules.defaultTeam).cores`（仅默认队伍的核心，不是所有玩家队核心）**（`.tools/Mindustry-git/core/src/mindustry/game/Teams.java:110-112`）！
    - 若 `state.rules.attackMode`：统计 `state.teams.getActive().count(t -> t.isAlive() && t.team != Team.derelict)`（`isAlive()` 即 `hasCore()`，`Teams.java:457-460`），当存活核心队数 `<=1`（或非 pvp 时默认队无核心）且 `!state.gameOver` 时，fire `GameOverEvent(leftWinnerTeam)`（`Logic.java:359-368`）。
  - 因此两队互推评测定下的规则组合建议：`waves=false`、`pvp=true`（或明确 `defaultTeam` 设置与 `attackMode=true` 组合）、`attackMode=true`、`canGameOver=true`。若只设 `waves=false` 而 `attackMode=false`，只有 `defaultTeam` 核心没了才结束，另一队核心没了不会触发 GameOver！
  - **服务器默认 `GameOverEvent` 行为陷阱**：`ServerControl.gameOverListener`（`ServerControl.java:106-133`）打印 `"Game over! Team @ is victorious..."`，然后 `maps.getNextMap(lastMode, state.map)` 找下一张图：若有图就设 `state.gameOver=true` 并 post `play(() -> world.loadMap(...))`（自动换图重开！）；无下图才 `net.closeServer(); state.set(State.menu)`。做门禁测试**必须替换 `ServerControl.instance.gameOverListener`（public 字段，`ServerControl.java:106`）或 `Events.on(GameOverEvent.class, ...)` 自行记录胜负并立即导出统计/停止**，避免它自动切图把状态冲掉。另外 `gameover` 控制台命令（`ServerControl.java:1234-1242`）会 `state.gameOver=true` 并 fire `GameOverEvent(waveTeam)`，可用于超时前强制收尾但不代表真实胜负。
  - 超时判定：若 20 游戏分钟未分胜负，测试入口自行判超时平局或按核心血量百分比/经济规模结算（离线 `NnBattleArena` 是按核心血量百分比差 ≤1% 判平、否则比核心血量，`NnBattleArena.java:151-159`）。

- **已有可观测信号（不改官方玩法也能拿到的）**：
  - **控制台 / `server.log`**：
    - `ServerMiningTest` 的 `[aimining]` 系列（核心六资源、速率、钻机分类数、`plans` 数与分类、传送带数、`heldCu`、builder 坐标与当前任务、`stage`、关键建筑电力/库存详情），按墙钟 30s 一条。
    - `SimpleBrain`/`ArmyCommander` 的 `Log.info`：`[mindustry-ai] @ 经济状态：...`、`完成建造阶段`、`@ 军队状态：@（单位 @，威胁 @，神经网络/规则 置信度 @%）`（`ArmyCommander.java:284-287`）、`SimpleBrain` 布局策略日志（限频 5s，`SimpleBrain.java:2266-2270`）。**注意军队状态日志只在 `next != cmd.state` 时打**，不是每次推理一条，所以单靠日志无法精确统计每次推理耗时或门控回退次数。
  - **JSONL 文件 `config/mindustry-ai/events.jsonl`**（`src/mindustryai/log/JsonlLog.java:19-40`）：每行含 `tick` 和事件字段。已接入的相关事件：`army-state`（含 `team`, `state`, `units`, `threat`, `brain: "nn"/"rule"`, `confidence`）、`army-wave`、`layout-decision`（含 `brain`/`confidence`）、`phase-change`、`stage-done`、`stage-skip`、`builder-spawn`、`plans-clear` 等。`brain` 字段只反映 `nnDecision.network()`（过门控比例的快照），**不区分回退原因**（`lowConfidenceCount` / `illegalCount` / `suddenChangeCount` 没有被 JSONL 输出）。
  - **`PolicyGate.State` 计数**：`NnPolicy.state()` 暴露 `nnCount(), ruleCount(), totalCount(), fallbackRate(), illegalCount(), lowConfidenceCount(), suddenChangeCount()`（`src/mindustryai/nn/PolicyGate.java:45-87`，`NnPolicy.java:114-116`）。这些 API 在服务器上现成可读，只要测试入口在采样点或结束时读出来 `Log.info` 打印即可拿到完整的四原因回退计数与回退率（前提是解决多队共享 `State` 的问题）。
  - **单次推理耗时与 tick 耗时**：当前游戏代码**没有测量/记录 NN 单次推理耗时**（离线 `NnBattleArena.java:104-107` 只在模拟里用 `System.nanoTime()` 累计了 `decisionNanos`，且包含 `PolicyGate.decide` 全过程）。现有 `PolicyGate.decide` 内部未记录耗时。要拿“单次推理 ms 上限”指标，需要在测试入口包裹 `PolicyGate.decide`/`NnPolicy.decide` 计时（但若只包住游戏外调用则测不到 `ArmyCommander` 内部那一次），或在 `PolicyGate`/`NnPolicy` 加轻量计时统计（如累计 nanos + maxNanos，改动极小）。同理单次 `SimpleBrain.update`/`ArmyCommander.update` 或整帧 `Trigger.update` 墙钟耗时，可在测试入口的 `Trigger.update` 钩子外层（或包裹被测调用）用 `System.nanoTime()` 统计均值/p95/max。

- **观测组合可行性结论**：
  - **NN vs Rule（同游戏内、两队）**：技术可行，但当前 `army` 是唯一被消费的 NN 头且需重编译 `MILITARY_ENABLED=true`（若还要扩到 build 则需新写 build 消费逻辑，属于改玩法）；两队必须各自独立 `PolicyGate.State` 与独立策略句柄（否则共享 `NnPolicy.state` 偏置严重，见 §4.4）；地图需带双方核心，规则设 `attackMode=true` 才能自然判出胜负。还有一个不对等点：如果“规则队”指本 mod 的 `SimpleBrain + ArmyTactics`（规则兜底），它的建造队列里根本不读 `build` 动作，只有军队姿态层有差别——差距预期很小（这正是离线 98% 胜率无法外推到游戏内的核心原因）。
  - **NN+Rule vs 原版 Crux RTS AI**：可行（给敌方 `rules.rtsAi=true, aiCoreSpawn=true` 或地图自带敌方核心 + wave 配置，本 mod 队 `rtsAi=false` 由 `SimpleBrain`/`ArmyCommander` 驱动），且原版 Crux 能产兵进攻拆核心，比两个纯挖矿 `SimpleBrain` 更容易分出胜负、更接近真实对抗压力；但原版 RTS AI 强度取决于地图与难度，离线 98% 的“旧规则基线”并不是原版 Crux。
  - **两进程隔离评测（最干净的 NN vs Rule 对照）**：起两个独立服务器进程（各自独立临时目录 `config/`、非默认不同端口——端口是官方 `Administration.Config("port", ...)`（`.tools/Mindustry-git/core/src/mindustry/net/Administration.java:536`，默认 `Vars.port` 即 6567），可在临时目录 `config/settings.json` 里预写 `"port"` 或用启动命令参数 `config port <port>,host ...`（`ServerControl` `config` 命令见 `ServerControl.java:817`）设置；`server-test.ps1` 每次独立临时目录就是避免抢 `server.log` 与配置的实践，`server-test.ps1:33-44`），A 进程 `nnEnabled=true` 跑 NN 队、B 进程跑纯规则队，对比各自与同条件原版/规则对手（或各自跑镜像 seed 的经济/生存曲线）。这样彻底避开 `NnPolicy`/`PolicyGate.State` 同 JVM 共享、以及 `PolicyGate` 单例只能装一份权重的问题；代价是要对比“互相对战”胜率时不如同场互打直接，或者仍用同 JVM 但先把 `PolicyGate.State` 按队隔离（小改动）。

---

## 五、对 1.0 NN 门禁设计的事实性约束（不做产品拍板，只列约束与可选工程路径）

### 5.1 硬事实约束

1. **门禁不能只跑离线 `sim-nn` 就宣称“NN 提升真实胜率”**：离线 98% 来自 `NnBattleArena` 的四头直接改模拟数值（`build` 直接造建筑、`layout` 改编队加成、`target` 加攻防采集 buff、`army` 直接生成远征军/炮塔），而游戏内只有 `army` 头改 `State`（且 RETREAT=DEFEND），其它三个头只参与门控否决。
2. **当前编译产物（`0.6.12` / 工作区常量）开启 `nnEnabled` 是空操作**：`MILITARY_ENABLED=false` 使 `ArmyCommander.update` 不被 `RoleManager` 调用，专用服务器上更连 `RoleManager.update` 都没注册。任何声称“测了当前构建的 NN 效果”的测试，必须先确认日志里真的出现了 `PolicyGate`/`NnPolicy` 计数增长或 `nn` 决策事件，而不能只看配置为 true。
3. **共享 `PolicyGate.State` 与单 `shared` 网络使“同进程 NN vs Rule / NN vs NN”必须先做状态隔离**：不隔离就会出现跨队特征互相判 `SUDDEN_CHANGE` 的连锁回退（跳变阈值 0.45 很容易在两队间触发），回退统计也混算。
4. **回退率统计口径要分清**：
   - `PolicyGate` 是**四头联合门控**：`fallbackRate = ruleCount/(nnCount+ruleCount)`（`PolicyGate.java:84-87`），但回退原因可能来自没被消费的 build/target/layout 头（例如 layout 头在 `ORE_TITANIUM` 或 `ECON_PHASE` 上的置信度不足），而 `ruleActions[BUILD]` 恒为 HOLD、`ruleActions[TARGET]` 恒为 NONE——回退后执行的根本不是 `RuleTeacher` 的四头规则。
   - HUD/日志里的 `brain=nn` 只表示 `nnDecision.network()==true`（`NnPolicy.java:136-141`，`ArmyCommander.java:246, 282`），且 `army-state` JSONL 只在姿态切换时写一条，不能当决策次数分母。
5. **特征门禁需要看绝对口径而非只看 0~1**：`ORE_TITANIUM` 在无钛图恒 0、`COPPER_TREND` 恒 0.5、`BATTERY` 离线恒 0，这类“死特征”对门控的 `maxJump` 不敏感但对 softmax 权重偏移有持续影响；同时游戏内 `ARMY_RATIO`（己方全图军队 vs 核心周围敌军）和 `THREAT`（分母 20）在高压或远距离交火时分布与离线显著偏移。`SUDDEN_CHANGE` 检测会把 `CORE_DAMAGED` 0→1 的正常受击当成剧变回退（跳变 1.0>0.45），门禁若设“回退率 ≤ X%”必须先明确受击场景算不算允许回退。
6. **权重文件与预训练兜底不可混为一谈**：服务器/新机器 `mindustry-ai/` 下没放 `.bin` 时，`loadOrPretrainAsync` 跑的是 1200 合成样本的临时预训练（不持久化、不记日志、权重与 `nn-v2-human.bin`/`nn-v2.bin` 完全不同）。门禁测试必须显式校验权重已加载（例如启动后打印实际加载文件路径与文件哈希/大小，而现有 `NnPolicy` 连加载成功日志都没有——这是观测上的小缺口）。
7. **胜负判定规则约束**：headless 测试必须显式设置 `attackMode=true`（或处理 `defaultTeam` 核心丢失逻辑）并覆盖/接管 `ServerControl.gameOverListener`（`ServerControl.java:106`），否则会出现“只判 `defaultTeam` 输”或“刚分胜负就自动切下一张图”的问题；`fillitems`、`gameover` 强制结束命令不可作为自然胜负依据。
8. **加速与时间口径约束**：用 `Time.setDeltaProvider` 放大步长会导致 `Vars.state.tick`（读 `Core.graphics.getDeltaTime()`）与实际实体推进速度脱节，影响 `NnWorldViewBuilder` 的 `ECON_PHASE/MATCH_TIME` 和 `ServerMiningTest` 的墙钟采样；门禁加速应优先压缩帧间隔 `renderInterval` 保持物理小步长，或测试采样统一按固定逻辑 tick 数推进并核对。

### 5.2 可选工程路径与改动量估计（仅估代码改动规模，不做选型拍板）

> 以下均为对“未来里程碑允许改代码时”的粗估，本次调研未改任何代码。

| 路径 | 要做什么 | 能测到什么 | 估计改动量 |
|---|---|---|---|
| **A. 最小可用：扩展现有 `ServerMiningTest` 做双队纯服务器评测（保持 `MINING_ONLY` 经济对抗或外部对手）** | 新增/参数化 server 测试入口（如 `mindustryai.serverEval=true`）：1) 读取两队名/端口无关参数；2) 对两队 `rtsAi=false` 并各调 `SimpleBrain.update(team)`；3) 计时与采样改用逻辑 tick/游戏时间；4) 记录 `GameOverEvent`、超时结算、核心资源/建筑曲线；5) 显式调 `NnPolicy.loadOrPretrainAsync` 并日志打印加载来源 | 真实客户端外两队的**经济/建造**表现（当前 `MINING_ONLY` 下主要是资源曲线，不会自然分军事胜负；若关 `MINING_ONLY` 且 `MILITARY_ENABLED=false` 也不会造兵，见 `SimpleBrain.java:526, 644`） | 小~中：`ServerMiningTest` 重构约 150~250 行 + 一个 ps1 脚本（约 60 行）。若不动 `MILITARY_ENABLED`，测不到 NN `army` |
| **B. 测游戏内真实的 `army` 头（NN vs Rule / 对原版 Crux）** | 在 A 基础上：1) 把 `MILITARY_ENABLED` 从编译期 `static final` 常量改为可配置/运行期可读（或提供 `-Dmindustryai.military=true` 开关重编译），让两队可产兵并启用 `ArmyCommander.update`（若启用 ArmyTactics 预热也放到服务器测试入口后台触发，避免主线程首帧训练）；2) 只让指定 NN 队调 `NnPolicy.decide`，给规则队用独立规则路径（或给 `NnPolicy`/`ArmyCommander` 增加按 `Team` 独立的 `PolicyGate.State` 与 `MultiHeadNetwork` 句柄）；3) 设置 `attackMode=true, pvp=true, waves=false`，覆盖 `gameOverListener`；4) 在 `NnPolicy`/`PolicyGate` 增加加载来源日志与推理耗时统计（均值/max）、按队暴露回退原因计数 | **当前游戏内 NN 唯一真实生效的部分**（军队姿态覆盖 + 门控回退）在真实对抗下的胜率、回退原因分布、单 tick 耗时 | 中：`ModSettings` 常量改动态约 20 处引用检查（grep 显示 `MILITARY_ENABLED` 在 `src` 约 40 处引用，大多只是 boolean 读取，改方法/字段读取不用全改逻辑，约 5~10 行核心改动）；按队 `PolicyGate.State` 隔离约 30~50 行；测试驱动与胜负/采样钩子约 200~300 行。合计约 300~500 行 Java + 脚本 |
| **C. 测离线 98% 对应的“四头真实参与”口径** | 除 B 外，还需把 `build` 头动作映射为真实的钻机/压机/熔炉/发电/窑炉建造建议或阶段优先级（经 `Actuator.queue`/`TeamData.plans` 落盘，并处理与 `EconomyModules`/`SimpleBrain` 当前选矿逻辑的仲裁）、`target` 头映射到目标选择/行军目标、`layout` 头定义与游戏布线/编队的对应关系；同时统一 `NnWorldViewBuilder` 与 `viewFor`/`HumanBuildDataset` 的归一化与语义口径（或按统一口径重训权重） | 四头全链路对真实建造的贡献 | **大**：涉及玩法层动作执行器设计、四头目标映射歧义（`TargetAction` 的 `ORE_FIELD/EXPANSION` 在游戏里无现成对应）、特征口径统一后离线权重失效需重训重验证，通常千行级改动 + 完整重训评估周期，不适合当作“评测通道小改” |
| **D. 多进程隔离对照（避免一切单 JVM 静态污染）** | 起两套独立 server 临时目录进程（各自加载同一 mod jar，一份权重开 NN、一份纯规则），各打同一个原版 Crux/固定脚本对手（同地图种子、对称位），各自输出 JSONL/日志后外部汇总胜率 | 消除同 JVM `NnPolicy`/`PolicyGate.State` 偏置的“NN 策略 vs 固定对手”胜率 | 在 B 的服务器测试入口基础上，不需要解决 `NnPolicy` 共享 state 的代码改动（B 中的隔离项可省），脚本改为并行/串行起 2 个独立端口进程（默认端口 6567，必须显式配不同 `port`：写入各自 `config/settings.json` 的 `port` 或启动参数加 `config port N`），ps1/python 编排约 100~150 行 |

补充提醒给后续 08 号议题：
- 若选 B 或 D 测“NN vs Rule”而不改 `SimpleBrain` 的经济层，两边的经济建造会完全相同（或仅因建筑布局不同而不同），差异只来自 `ArmyCommander` 中 `army` 头对姿态的覆盖——而 `ArmyCommander` 的 `ruleActions[ARMY]` 本身来自 `ArmyTactics`（7 维小网络+规则），NN v2 的 `army` 只是在它之上做二次覆盖。测试报告必须写清楚这一层对照关系。
