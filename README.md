# Mindustry AI 指挥官

Mindustry v8（build 160.8，桌面端）Java mod。把 AI 真正接到游戏里：会看局势、花真实材料、造建筑、组军队，也能当队友、代打和辅助。

- **当前版本**：`0.6.12`（2026-12-20），历史构建保留在 `dist/`。
- **最新改动**：`brain/BeltFlow` 算清传送带/钻机吞吐与回本、钻机数量改成“基准 + 库存修正”、修掉铜堆在传送带上运不回核心的死锁。见 [CHANGELOG.md](CHANGELOG.md)。
- **离线验证**：`test-ai.ps1` 228 项（173 + NN v2 55）、`sim-layout.ps1` 27 项、`sim-nn.ps1` 100 局胜率 94.0%、`sim-nn-learn.ps1`（含 `-Resume` 继续训练）权重对 100 张评估地图胜率 98.0%、`sim-nn-human.ps1` 人类录制微调后 build 头人类动作准确率 21.1% → 69.3%（留一演示 38.3%）、对 100 张评估地图胜率 99.0%、`sim-ai.ps1` 3 项，全部不需要启动游戏。

## 五种角色

- **AI 敌人**：接管指定队伍，从采矿到出兵完整经济，按局势建造、进攻、防守。
- **双方托管**：玩家队和敌方队同时交给 AI，用于自动对战测试。
- **AI 队友**：给玩家配工程兵与护卫，把采矿/维修指令翻译成真实建筑。
- **AI 代打**：接管玩家单位，自主作战 + 辅助建造，WASD/开火立刻交还。
- **AI 辅助**：HUD 情报、威胁统计、指挥页与 `/ai` 聊天指令。

详细目标与边界见 [docs/roles.md](docs/roles.md)。

## 设计原则

- **公平优先**：正式模式真实扣材料、真实建造、真实供电；只有调试面板允许快速放置。
- **离线优先**：内置规则 AI 不依赖网络；LLM 不可用时自动降级。
- **只动自己的队伍**：不篡改玩家队伍规则，不偷玩家资源。
- **单机/本地主机**：不向他人服务器客户端注入 AI；检测到多人客户端时拒绝开启。
- **可观察**：关键决策写日志，HUD 能看到当前状态。
- **可回退**：每个版本独立 jar，`dist/` 保留历史构建。

## 版本规划

| 版本 | 里程碑 | 内容 | 状态 |
| --- | --- | --- | --- |
| `0.1.x` | M0 | 控制器接管、单位生成、真实建造、调试面板 | 已完成 |
| `0.2.x` | M1 | 四角色骨架、Observer/Actuator、最小经济闭环 | 已完成 |
| `0.3.x` | M2 | 电力、石墨/硅冶炼、地面工厂、防御 | 已完成 |
| `0.4.x` | M3 | 分矿、军队、布局与传送带、操控核心（`OrderBus`/编队/指挥页/聊天指令），至 `0.4.30` | 已完成，待游戏内复测 |
| `0.5.x` | M4 | LLM 桥接：高层意图、自然语言指令、失败回退规则（`0.5.0` 起） | 进行中，`0.5.2` 已归档 |
| `0.6.x` | M4.5 | 学习型 AI：WorldView、行为克隆/自博弈、NN 评估（`0.6.0` 起） | 进行中，`0.6.12` 已归档 |
| `1.0.0` | M5 | 五角色完整 MVP、平衡、稳定性、发布包 | 计划中 |

每个版本的验收目标、操控/神经网络路线见 [docs/roadmap.md](docs/roadmap.md)。

## 快速开始

```powershell
# 构建当前版本（gradle.properties 的 modVersion），自动归档到 dist/
.\build.ps1

# 构建并安装到 %APPDATA%\Mindustry\mods\（会清理旧版本）
.\build.ps1 -Install

# 离线测试与模拟（都不启动游戏）
.\test-ai.ps1        # 纯 Java 逻辑：网络、寻路、指令总线、编队、聊天指令
.\sim-layout.ps1     # 产线布局（交叉器、同物品汇流、路由器一对多）
.\sim-ai.ps1         # 离线战局模拟（双 AI 对抗）
.\sim-nn.ps1         # NN v2 vs 旧规则基线：100 局离线对战评估（不启动游戏）
.\sim-nn-learn.ps1   # NN v2 自学习：BC → DAgger → 自博弈，保存权重 reports/nn-v2.bin
.\sim-nn-learn.ps1 -Resume   # 从 reports/nn-v2.bin 继续训练（不退化才覆盖）
.\sim-nn-human.ps1   # 学习人类建造逻辑：解析 mindustry-recorder 录制 + 存档矿脉，微调 build 头 → reports/nn-v2-human.bin
# 无头经济跑局（官方服务器 + mod jar，-Ticks 按 state.tick 计，可多实例并行）
.\harness-econ.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Ticks 108000 -Speed 8
```

更多命令（真实数值模拟、地图体检、录制分析）见 [docs/building.md](docs/building.md)。

## 当前进度

- **0.6.11**：经济模块化（`EconomyModules`：挖矿 → 发电 → 加工 → 窑炉，各自开关与预算门槛）：核心周围 3 格不建工厂、多台钻机直接并到同一条传送带、可在传送带格上直接建路由器分线；修掉传送带成环（铜在环里转圈）和 Fork 长线铺一半没铜两个死锁。
- **0.6.12**：神经网络 v2 模块化（`mindustryai.nn`）：38 维 WorldView、四头 ActionSpace + 动作掩码、共享主干多头网络 + 权重二进制持久化、决策压缩记录 + 二进制数据集导出、行为克隆 / DAgger / 小种群进化（对手池含规则与旧网络）、门控回退与 HUD `brain=nn/rule`；默认关闭，`/ai nn on|off` 切换。**人类建造学习** `sim-nn-human.ps1`：解析 `mindustry-recorder` 的 JSONL 录制并按队伍过滤、用同局 `.msav` 存档矿脉映射钻机矿种、重建 38 维特征微调 build 头；人类动作准确率 21.1% → 69.3%（留一演示 38.3%），100 图 vs 旧规则 98.0% → 99.0%，权重 `reports/nn-v2-human.bin`（游戏内优先加载 `mindustry-ai/nn-v2-human.bin`）。**石墨压机接煤修复**：放厂前干跑分线布线（`canBranchFromBelt`/`placeStructureNear` 可选 `feedItem`），压机不再被放进“有煤带但走不通”的死口袋；连续 20 轮分线失败后允许另开煤线（`pressCoalStall`）；另有两条长测死锁的修复——会输出物品的工厂旁不放路由器（`routerSafeNextTo`，避免产物占死容量 1 的路由器），用交叉器替换已建成传送带前先查铜够不够（避免主干被挖断、整局停摆）。Passage 种子 42 300 秒核心石墨 5、硅 19；600 秒修复分线抢煤（支线末格不被换路由器、分线路由器出口不直通邻机、煤基准钻机 6 台且不因库存高裁减、铜钻 4 台不变、窑炉留够 60 石墨才建）后：铜 444、硅 75、石墨 30（煤钻 6 台，`plans=0`）。
- **0.6.10**：`brain/BeltFlow` 算清吞吐与回本（传送带 5/s、机械钻 0.4/s、一条主干可并 8 台）；钻机数量改成“基准 + 库存修正”；修掉新线反向复用旧带子导致铜堆在带上（Fork 实测积压 105 → 4）、一种矿补不上挡住其它矿两个死锁；Maze 石墨 7 → 14。
- **0.6.9**：修掉两个挖矿死锁：气动钻机缺石墨时把计划队列占死（Maze 上煤/沙一直 0）、压机/熔炉计划被清掉后不会补；塞满的钻机不再算产能。AutoBuild 地图实测 Maze 煤 55/沙 52 并首次产出石墨，Fork 熔炉、Fortress 熔炉。
- **0.6.8**：用 AutoBuild 地图实测（Fortress/Fork/Maze）：矿脉搜索半径 30→60→90 逐级放宽（原来 Fork 没沙、Maze/Fortress 没煤，压机/熔炉空转）、钻机按游戏实际主矿计数（不再有压着废料的“假沙钻”）、候选够用即停止扫描；三张图都能拿到煤和沙，0 条 `plan-abandon`。
- **0.6.7**：挖矿稳定性：关掉原版自取计划（三台 builder 不再挤同一格）、建筑优先于传送带派工、纯挖矿入场门槛放宽到“煤/沙各 1 台”，服务器实测 150 秒压机已建成、三种料稳定进核心。
- **0.6.6**：挖矿复盘：缺料/赶路的计划不再被当成卡死拆掉（实测少拆 22 格传送带）、builder 不再守着缺料计划、计划校验忽略路过的单位、钻机可并入已建好的主干；服务器实测 120 秒 9 台钻机、煤/沙稳定进核心。
- **0.6.5**：纯挖矿重构：`MiningField` 矿田选点、`Reachability` 可达性、builder 派工；服务器实测 10 台钻机、铜/铅 +1/s。
- **0.6.4**：纯挖矿阶段：关闭军队/工厂/炮塔/重构器/维修器/代打与原版 RTS AI；铜/铅 4 台、煤/沙 3 台钻机，机械钻全部升级气动。
- **0.6.3**：主面板改为“角色/指挥/LLM/设置”四页；维修器不再刷屏；重构器避开工厂；威胁统计半径 1100 并去重。
- **0.6.2**：借鉴 AutoBuild：钻机位置按“矿数 − 压矿 − 距离”评分选点，线路绕开其它有价矿；`/ai mode output|efficiency` 切换产量/材料效率。
- **0.6.1**：策略文件注入 LLM prompt、`/ai build|attack|expand|miners|army|builders` 配置指令，能力边界见 [docs/player-parity.md](docs/player-parity.md)。
- **0.6.0**：WorldView（16 维世界特征）+ 世界状态评估网络（规则蒸馏、训练/留出验证），接入军队决策的姿态微调。
- **0.5.2**：LLM 建议历史与采纳统计（`/llm history`）、自动建议 HUD 开关、`/llm reject`、中/英 prompt 模板。
- **0.5.1**：LLM 支持 HUD 配置（endpoint/model/key）、3 轮上下文（`/llm reset`）、自动建议（默认关闭，只显示，点“应用建议”才执行）。
- **0.5.0**：LLM 桥接（OpenAI 兼容、默认关闭）：`/llm 自然语言` → 高层意图 JSON → 校验 → `OrderBus`；后台线程、超时/非法输出回退规则，建造仍走真实体系。
- **0.4.30**：队形（横线/楔形/纵队，窄路自动松散）、`/ai ...` 聊天指令、代打分队指令、队友跟随/停留/护卫/攻击、读档恢复编队号/姿态/指挥对象。
- **0.4.29**：操控核心 `Order`/`OrderBus`/`Squad`/`SquadManager`/`OrderExecutor`，HUD 指挥页与快捷键 1–4。
- **0.4.28**：异类线也可直行穿越交叉器；供料枢纽只用 1×1 路由器；布局图按物品着色。
- 更早的版本看 [CHANGELOG.md](CHANGELOG.md)，完整进度记录见 [docs/progress-history.md](docs/progress-history.md)。

## 文档

| 文档 | 内容 |
| --- | --- |
| [docs/roles.md](docs/roles.md) | 五种角色的完整目标与边界 |
| [docs/roadmap.md](docs/roadmap.md) | 版本规划、各版本验收目标、操控与神经网络路线 |
| [docs/architecture.md](docs/architecture.md) | 技术架构与数据流 |
| [docs/building.md](docs/building.md) | 构建、安装、多版本管理与版本号规则 |
| [docs/testing.md](docs/testing.md) | 离线测试与游戏内冒烟检查清单 |
| [docs/headless-harness.md](docs/headless-harness.md) | 无头跑局底座：时间机制、死锁判定、验收矩阵（单一事实来源） |
| [docs/hud.md](docs/hud.md) | M0 调试面板与 M1/M3 主面板 |
| [docs/limitations.md](docs/limitations.md) | 边界与已知限制 |
| [docs/player-parity.md](docs/player-parity.md) | AI 能做什么、不能做什么，命令与参考项目取舍 |
| [docs/progress-history.md](docs/progress-history.md) | 各版本完成情况（历史） |
| [CHANGELOG.md](CHANGELOG.md) | 每个版本实际改了什么 |
| [AGENTS.md](AGENTS.md) | 给接手 agent 的项目约定与当前状态 |

## 目录结构

```text
src/mindustryai/
  brain/       纯 Java 规则、网络、布局与寻路（可离线测试）
  order/       操控层：指令、编队、队形、聊天解析（纯 Java）
  ai/          游戏内 AI：建造、军队、代打、队友、指令执行
  act/         建房动作（Actuator）与传送带台账
  observe/     队伍快照与威胁统计
  role/        角色开关与调度
  ui/          HUD 面板
  freebuild/   维护期通用模块库
  log/         JSONL 事件日志
tools/         离线测试与模拟（ai-test / game-sim / map-sim / game-map）
docs/          从 README 拆出的详细文档
dist/          各版本 jar
```

## 约束

建造必须走 `TeamData.plans` + 真实工程单位，不用免费资源、不瞬间完成；没有用户明确允许，不启动游戏做冒烟测试。详见 [docs/limitations.md](docs/limitations.md)。
