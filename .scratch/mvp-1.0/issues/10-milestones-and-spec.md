# 1.0 里程碑切分与路线规格定稿

Type: grilling
Status: resolved
Blocked by: 04, 05, 06, 07, 08, 09

## Question

把前面各票据的决议组装成一份可直接交给实施会话执行的《1.0 路线规格文档》（存于 `.scratch/mvp-1.0/spec.md`）并拍板最后切分：
1. 版本序列（例如 `0.7.x` 统一组件管线与经济验收达标 → `0.8.x` 军工恢复与 T1 攻防闭环 → `0.9.x` 双方托管/五角色自动场景与可选 NN 门禁 → `1.0.0` 全量验收与稳定性发布；具体切分由本票决定）：每个版本包含哪些组件/改动、退出标准对应哪条验收矩阵指标、必须跑哪些离线/服务器测试脚本。
2. 实施顺序中的硬依赖与可并行项：哪些可以两个实施会话同时干（如 LLM mock 测试与文档修正、独立经济组件与 NN 门禁评测钩子），哪些必须串行以免互相踩 `SimpleBrain` 或队列护栏。
3. 回退与安全网：每个里程碑用什么开关保留一键回退到旧行为的能力（`MINING_ONLY`/`MILITARY_ENABLED` 退役过程中如何用配置或版本 jar 回退）、离线测试基线（如 `test-ai.ps1` 当前 228 项）在每个版本如何只增不减地保持绿。
4. 收尾清单范围确认：把当前地图 `Not yet specified` 中剩余的“人工客户端冒烟清单条目”和“文档同步与发布包项”在本轮一并具体化，写入规格文档（并在本票内确认无需再立新票据，或毕业后立即更新地图使 `Not yet specified` 清空、无未决票据）。

完成标志：`.scratch/mvp-1.0/spec.md` 完整成文并经用户确认，路线已无任何需要先决定再动手的事项。

## Answer

用户确认：`all yes`（Q1–Q4 全部接受推荐方案）。完整成文的定稿规格已写入 [`.scratch/mvp-1.0/spec.md`](../spec.md)（移除草稿标记与全部“待票据”占位，保留 `Label: ready-for-agent` 供主线 `/to-tickets` 直接使用）。

### 1. 里程碑版本切分（Q1 yes）：跳过 `0.6.13`，走 `0.7.x → 0.8.x → 0.9.x → 1.0.0`

（跳过旧 `docs/roadmap.md` 中预留的 `0.6.13`：原预留主题是微操与评估，微操已永久 Out of scope，评估并入 0.9/1.0 无头门禁。）

- **`0.7.x`：公平地基修复 + 组件管线骨架 + 纯经济 30 分钟达标**
  - 内容：移除正式路径免费 Poly spawn（`Actuator.ensureBuilders` 拆为“只接管/统计现有工程单位不 spawn”与 debug 专用入口，清理 `SimpleBrain`/`RoleManager`/`AvatarManager`/`OrderExecutor`/`ServerMiningTest` 中的免费 spawn）；本 mod 队伍强制 `rtsAi=false, buildAi=false, aiCoreSpawn=false`；`MINING_ONLY`/`MILITARY_ENABLED` 改运行时 `Core.settings` 开关与预设（`economy-only`、`legacy-0.6`）；落地三态（`QUEUED/BUSY/IDLE`）、焦点批次（≤6 计划 / ≥70%）、30 铜底线、30s→60s→120s 退避；接入基础采矿（含普通矿线缺口补产）、基础加工（压机 1→2、熔炉 1→2，修 Maze 出料与退避）、电力（燃烧机扩至 ≥6 电/s 上限 8 台、节点、电池 ≤4）、高级加工（1 座窑炉 60 石墨门槛）；其余旧非军事阶段进末尾 `LegacyStageAdapter`（阶段 18/20/28/29 直接跳过）。
  - 无头驱动器基建：以 `state.tick` 计时（30 分钟 = 108,000 tick，加速时保证 tick 同步）、独立临时 config 与独立非 6567 端口（3–4 实例并行）、经济 15 局 + 死锁 5 条判定与报告输出。
  - 退出标准：`test-ai.ps1`（≥228 全绿）、`sim-layout.ps1` 通过并归档 jar；`economy-only` 下核心 15 局 `buildSpeedMultiplier=4` 达 **15/15** + Canyon **1/1**（此阶段必须已无免费 Poly）；另至少跑 5 图各种子 42 的 `buildSpeedMultiplier=1` 共 5 局全过（完整 15 局 1x 留到 `1.0.0`）。严禁靠切回 `legacy-0.6` 刷验收通过。
- **`0.8.x`：军工闭环 + 规则攻防 + 角色缺陷修正 + Contract 退役旧阶段表**
  - 内容：单位工厂组件（地面厂产 Dagger 上限 2 台，接电+配方供料+产兵配置）与防御维修组件（duo ≤8 供铜、scatter ≤6 供铅、维修器 ≤4 接电）上线；高级挖矿组件代码就位但 `full-military` 默认关；落实票 07 优先级（防御维修高于单位工厂、威胁/保底防线时动态最高、缺电电力组内优先、85%/95% 滞回）与 `industrial`/`full-military` 预设；`ArmyCommander` 与建造开关解耦并采用票 07 规则基线（`WorldModel` 默认不干预、出击 ≥8 等）；队友 `MINE/REPAIR` 分开响应、代打/护卫去免费 Poly、双方托管去自动 `tryDuelPilot` 与原版 AI；`SimpleBrain`/`OrderExecutor` 按队隔离；**完成 Contract**：移除 `LegacyStageAdapter`、旧 `STAGE_NAMES`/`runStage`/`stage`/`mineDistant`、删除 `legacy-0.6` 代码路径（回退靠 `dist/` jar），清理 `ensureKeyStructures`/维护期重叠与 `FreeBuilder` 越权，`Phase` 改纯展示标签。
  - 退出标准：`test-ai.ps1`（新增纯 Java 契约测试项，总数 >228）与 `sim-layout.ps1` 通过并归档 jar；`full-military` 下重跑经济 15 局快速门禁 **15/15**；票 09 AI 敌人主验收（对原版靶子 **6 局 ≥4 胜** 且 6/6 有实质交战+经济军工闭环、镜像自搏 **3 局**双队达标）；T1–T5 无头场景全过。
- **`0.9.x`：双方托管全量验收 + LLM mock 端到端 + NN 门控修复与 36 局门禁**
  - 内容：双方托管完整 6 局 5 条隔离不变量验收（含重挂/取消测试）；LLM 本地回环 HTTP mock OpenAI 端到端测试（接缝 S3）；NN `PolicyGate` 启用头门控+掩码内归一化、`NnWorldView` 统一归一化、`PolicyGate.State` 按队隔离、`NnPolicy` 加载策略修正、`ArmyCommander` army 头修正映射接入；离线重跑 `sim-nn-learn.ps1` 生成新 `nn-v2.bin`（备份旧权重）；无头跑 36 局门禁并采集性能/回退指标。
  - 退出标准：双方托管 6/6 隔离全过、LLM 五类场景（正常/非法/乱码/超时/500）全过、`test-ai.ps1` 全绿并归档 jar。NN 36 局门禁结果如实记入报告：**通过则在文档记 PASS，未通过则保留默认关闭并在发布说明标注“实验性未通过实战准入”，NN 未过不阻塞非 NN 部分发布**。
- **`1.0.0`：发布前全量无头硬门禁 + 文档与发布包**
  - 退出标准：`test-ai.ps1`（只增不减全绿）、`sim-layout.ps1`、`sim-nn.ps1` 通过；**票 04 核心经济 15 局在 `buildSpeedMultiplier=1` 下完整一轮 15/15 全过** + Canyon 1/1（全程无免费 Poly、本 mod 队伍原版 AI 全关）；票 09 主验收全量复跑通过（敌人 6 局 ≥4 胜+闭环、镜像 3 局、双方托管 6 局隔离全过）；T1–T5 全过、LLM mock 全过；文档与发布包清单全部完成；`modVersion=1.0.0` 构建归档 `dist/mindustry-ai-1.0.0-desktop.jar`（保留所有历史 jar）。向用户交付 5 条人工冒烟清单（AI 绝不主动开窗口执行）。

### 2. 串行与并行编排（Q2 yes）

- **主线串行（不可两人同时改 `SimpleBrain.java`）**：
  1. 公平地基 + 无头测试驱动器基建；
  2. 组件管线骨架（三态/焦点/预算）+ 四组件适配；
  3. 军工组件（单位工厂/防御维修/优先级）→ Contract 删旧阶段表。
  三步严格串行，前步测试全绿再进下一步。
- **可并行支线（不碰 `SimpleBrain` 主循环，分支/独立工作目录开发后统一合入）**：
  - 支线 A（LLM mock 测试与 `LlmBridge` 边界核查）：`0.7.x` 即可并行开工。
  - 支线 B（NN 纯 Java 层 `nn/` 改造与离线重训脚本）：可并行开发；但**接入 `ArmyCommander.java` 的调用点必须与主线协调**，等主线在 `0.8` 改完 `ArmyCommander` 后再合入，避免冲突。
  - 支线 C（新增独立无头对局驱动类如 `ServerDuelTest`，支持原版靶子/双方托管/NN 参数）：可与主线并行新增代码，在 `0.8` 组件就绪后接入跑验收。
- **构建与机器资源保护**：`build.ps1` 归档 jar 只在单一会话执行（避免并发写 `build/libs`/`dist/`）；实施阶段按窄切片在分支提交（本地图规划阶段绝不提交/清理用户现有未提交改动）。6 核机器最多同时跑 3–4 个无头服务器实例（各 `-Xmx1g`）；**测量 NN 推理/tick 性能时，跑批期间禁止同时跑 Gradle 构建或其他高 CPU 任务**（必要时并行实例降到 2 个）。

### 3. 回退与测试安全网（Q3 yes）

1. **运行时回退（不重编译、无需重启）**：HUD 或 `/ai` 切换 `Core.settings` 预设（`economy-only`/`industrial`/`full-military`）；`ModSettings.buildComponentEnabled(id)` 单独关闭出问题组件（返回 `IDLE` 让位）；保留 `/ai build off` 急停总开关；`/ai nn on|off` 默认关、LLM 开关默认关。
2. **开发期对照档**：`legacy-0.6` 仅在 `0.7–0.8` 迁移期用于 A/B 排障对照，Contract 阶段从代码删除，之后回退靠 `dist/` 历史 jar。
3. **二进制与 Git 回退**：`dist/` 历史 jar 永不删除，可随时在 mods 目录换回 `0.6.12` 或上一里程碑 jar；实施阶段每个窄切片独立 commit（expand–contract 分批保持每片测试绿），便于 `git revert`。
4. **测试基线只增不减**：`test-ai.ps1` 基线 **228 项**（173+55）。NN 旧预期因“四头连坐改按启用头”失效时，允许改写该用例预期为新契约并新增更多用例，**总数不得减少**；统一无头验收脚本（如 `test-server-matrix.ps1 -Suite economy|enemy|duel|roles|nn`）作为标准跑批入口；日志带时间戳归档，失败时保留现场目录路径供排查。

### 4. 收尾两份清单定稿（Q4 yes，无需再立新票据）

- **清单一（人工冒烟清单，仅交付给用户勾选，AI 绝不自动开窗口）**：① 主面板四页切换与 ESC；② 角色开关 HUD 状态行与 1 分钟内真实铺线一致（含 NN `brain=nn/rule` 行）；③ 指挥页编队 1–4/姿态按钮与快捷键 1–4 在 2 次点击内生效；④ 代打真实键盘 WASD/鼠标开火立即交还手感；⑤ 聊天框输入 `/ai status`、`/ai attack`、中文别名与 `/llm 防守`（无服务时单次友好提示不刷屏）。
- **清单二（文档与发布包清单，纳入 `1.0.0` 退出条件，实施会话直接执行）**：同步修正 `docs/limitations.md`（删“LLM 尚未实现”、更新军工/NN 边界）、`README.md`/`docs/roadmap.md`（加 0.7–1.0 版本表、删 `MINING_ONLY`/61 阶段表与 NN 98% 夸大宣传、标 `0.6.13` 不单独发布）、`AGENTS.md`（当前状态更新为 7 组件、三态、公平工程单位、无头命令）、`docs/player-parity.md`（核对无免费单位/核心刷兵描述与代码一致）、`docs/testing.md`/`docs/building.md`（无头矩阵脚本用法与发布门禁）、`CHANGELOG.md`（逐版本记录实测结果）。发布主产物 `dist/mindustry-ai-1.0.0-desktop.jar`，附可选 `nn-v2.bin` 放置路径说明、默认配置与公平保证说明、实测矩阵数据与 NN 门禁如实结论。

至此，通往 1.0 MVP 的路线已无任何剩余待决策事项。下一步按 `ask-matt` 主流程在同一上下文窗口执行 `/to-tickets` 拆分为实施票。
