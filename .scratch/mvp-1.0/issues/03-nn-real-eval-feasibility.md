# 真实环境 NN 评测通道与 NN 游戏内实际接入度调研

Type: research
Status: resolved
Blocked by:

## Question

为决定“NN v2 在 1.0 的职责边界与真实环境准入门禁”，查清两组一手事实：
1. **NN 当前在游戏内到底接了哪些头、接在哪一步**：阅读 `src/mindustryai/nn/`（尤其 `NnPolicy`、`ActionSpace`、`PolicyGate`）与 `src/mindustryai/ai/ArmyCommander.java`、`src/mindustryai/MindustryAIMod.java`、`src/mindustryai/ai/SimpleBrain.java` 等调用方，核实 build / army / target / layout 四个头各自是否在真实游戏循环里被消费、触发频率、观测特征（`NnWorldViewBuilder` 38 维）在真实游戏与离线训练模拟器之间有哪些口径差异。特别核实：离线胜率 98% 的四头全参与是否在游戏内只兑现了其中一部分（例如只有 army 头被消费，或者 build 头只是建议而未落到 `TeamData.plans`）。
2. **不启动图形客户端的真实环境评测可行性**：检查 `server-test.ps1`、`src/mindustryai/server/ServerMiningTest.java`、`D:\Downloads\server-release.jar` 是否存在及现有加载 mod 的方式，评估能否在专用服务器中：加载本 mod、为两队开启 AI 角色与镜像地图、通过配置或接口开启 `nnEnabled`、自动推进若干分钟并采集胜负/资源曲线/NN 回退原因计数/单次推理耗时与 tick 耗时。识别障碍（如依赖客户端渲染类、`ClientLoadEvent` 预训练在无客户端时是否执行、`ServerMiningTest` 当前硬编码逻辑）。同时核对 `.tools/Mindustry-git`（官方 v160.8 源码）中 `CommandAI`、`TeamData.plans`、服务器 headless 运行方式的支持情况。

输出中文 Markdown 调研报告到 `.scratch/mvp-1.0/research/03-nn-real-eval-feasibility.md`，引用具体文件与行号，不改 `src/` 代码。

## Answer

完整调研报告（含逐头调用链、`file:line` 对照表、38 维特征口径差异清单、权重/预训练路径、专用服务器加速与胜负机制源码依据、门禁约束与工程改动量估计）：[research/03-nn-real-eval-feasibility.md](../research/03-nn-real-eval-feasibility.md)。

### 执行摘要

1. **游戏内只有 `army` 头真正影响行为，且当前编译产物里连它也不执行**：
   - 全游戏侧唯一 `NnPolicy.decide` 调用在 `src/mindustryai/ai/ArmyCommander.java:227-258`（每 90 tick），且只在 `nnDecision.network()`（四头整组过门控）为真时读取 `action(ARMY)`，映射为 `GATHER/DEFEND/ATTACK`（`RETREAT` 被并入 `DEFEND`）。回退基线硬编码为 `[HOLD, ArmyTactics决策, NONE, DIRECT]`，不是 `RuleTeacher`。
   - `build` 头输出从不写 `TeamData.plans`/`Actuator`；`target` 头不参与目标/移动决策；`layout` 头（NN v2 的 5 类）完全没接，游戏内布线的 `brain.LayoutTactics` 是另一套 4 类小网络，且其结果在 `SimpleBrain.java:2164-2170` 也只记日志/HUD（布线固定 `allowJunction=true`）。
   - `ModSettings.MILITARY_ENABLED=false`（`ModSettings.java:38`）使 `RoleManager` 跳过 `ArmyCommander.update`（`RoleManager.java:262, 279, 290`），`MINING_ONLY=true`（第 47 行）让 `SimpleBrain` 只跑 `EconomyModules`。因此原样编译下 `nnEnabled=true` 在局内一次 `NnPolicy.decide` 都不会执行。
2. **离线 98% 胜率不可外推**：`NnBattleArena` 四头全部直接改模拟数值（`build` 直接加建筑扣库存、`target` 给采集/攻防 ×1.05 加成、`layout` 改横/楔/纵/龟编队加成），而游戏内既无执行映射，三个头的低置信/非法还会通过 `PolicyGate` 连坐否决 `army` 头。`DecisionRecorder`/`DatasetExporter` 在游戏内无调用点。
3. **38 维特征漂移严重**：游戏 `NnWorldViewBuilder` 资源分母（铜 5000/铅 3000/煤 2000/沙 2000/硅 2000/石墨 500）是离线 `NnBattleArena.viewFor`（600/300/300/200/200/150）的 6~16.7 倍；`ORE_*` 一边是核心 90 格矿格数/200（无钛图钛恒 0），一边是地图富集倍率；离线 `BATTERY/PLAN_BELTS/PLAN_DRILLS/PLAN_FACTORIES/BUILDER_BUSY/AIR` 恒 0 而游戏内非零；`WAVE` 在离线是“己方进攻次数/10”，游戏内是生存波次/50；己方 `ARMY` 是全图单位而敌方 `ENEMY` 只数核心周围 1100 半径敌人。
4. **权重与预训练**：权重不打进 jar，读 `Vars.dataDirectory/mindustry-ai/nn-v2-human.bin`（优先）或 `nn-v2.bin`（`ModSettings.java:243-250`）。加载/预训练只在 `ClientLoadEvent` 或 `/ai nn on` 触发（`MindustryAIMod.java:64`、`ChatDispatch.java:97`）；官方 `ClientLoadEvent` 仅客户端发（`ClientLauncher.java:245`），专用服务器默认永不加载 NN v2 权重也不预训练。文件缺失时的后台预训练只是 1200 合成样本规则教师克隆（`NnPolicy.java:29-36, 60-63`），非竞技场自博弈权重，且加载失败静默吞异常无日志。
5. **专用服务器评测可行但需扩展测试入口**：`D:\Downloads\server-release.jar` 存在且为 build 160.8，服务器能从工作目录 `config/mods` 加载 mod（`ServerLauncher.java:43-84`），`ServerMiningTest` 由 mod 构造函数在 `-Dmindustryai.serverTest=true` 时安装（`MindustryAIMod.java:28`）。现有 `ServerMiningTest` 硬编码单队（默认 `sharded`）、关波次/原版 AI、`buildSpeedMultiplier` 默认 8、只跑 `SimpleBrain.update`，按墙钟 `mindustryai.test.seconds` 到时 `System.exit(0)`，不调 `RoleManager`/`ArmyCommander`、不判胜负。`SimpleBrain` 支持按队状态切换，两队可在主循环顺序调用；但 `Actuator.ensureBuilders` 会免费 `UnitTypes.poly.spawn` 补 Poly（`Actuator.java:431`），且当前常量下只挖矿不造兵。
6. **同 JVM 共跑偏置与门控状态**：`NnPolicy` 全局只有一个 `shared` 网络、一份静态 `PolicyGate.State`（`NnPolicy.java:19, 22`）——两队若共用，会把对方特征当上一帧特征算 `maxJump>0.45`，造成跨队 `SUDDEN_CHANGE` 连锁回退，统计也混算；多队同 JVM 评测必须先做按队 `State`/网络实例隔离，或开两个独立服务器进程（不同端口与 `config` 目录）。
7. **服务器加速、胜负与观测**：
   - 加速：官方服务器 `Time.setDeltaProvider` 上限 `maxDeltaServer=4`（`ServerControl.java:197`、`Vars.java:181`），`HeadlessApplication` 默认按 16.67ms `renderInterval` sleep（无 `speed` 命令）。只放大 delta 倍率会让实体加速但 `Vars.state.tick`（按 `Core.graphics.getDeltaTime()` 累加，`Logic.java:527-528`）不同步（`ECON_PHASE/MATCH_TIME` 依赖它）；压缩 `renderInterval` 缩短帧 sleep 更干净，测试时长应按逻辑 tick/游戏时间而非墙钟。
   - 胜负：非战役设 `attackMode=true` 时按存活核心队数 ≤1 触发 `GameOverEvent(winner)`（`Logic.java:359-368`；不设 `attackMode` 只看 `defaultTeam` 核心）；必须覆盖 `ServerControl.gameOverListener`（public，`ServerControl.java:106`），否则默认监听器会自动加载下一张图。
   - 观测：现有 `[aimining]` 日志、`army-state` JSONL（仅姿态切换时写，含 `brain=nn/rule` 但不含回退原因）与 `JsonlLog` 可用；`PolicyGate.State` 的四类回退计数已有 getter 可读，但单次推理耗时当前无统计，需测试钩子包裹计时（NN 加载来源日志也需补）。
8. **UI/无头安全**：`MainHud`/`DebugHud`/`SpeedControl` 仅在 `ClientLoadEvent` 安装，`SimpleBrain`/`ArmyCommander`/`Actuator` 不引用 `Vars.ui`；`LayoutTactics`/`WorldModel` 在服务器未预热会自动回退规则（不崩），`ArmyTactics` 首次 `decide` 会在主线程同步懒训练一次。
