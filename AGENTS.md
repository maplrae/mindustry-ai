# 项目约定（给接手的 agent）

Mindustry v8（build 160.8，桌面端）Java mod，源码在 `src/mindustryai/`，编译目标 JDK 17。

## 先读

- `README.md`：入口（目标、五种角色、版本表、快速开始、文档索引）。
- `docs/roadmap.md`：版本规划与各版本验收目标；`docs/architecture.md`：技术架构。
- `docs/building.md`：构建/安装/多版本命令；`docs/testing.md`：测试清单；`docs/headless-harness.md`：无头跑局底座（时间机制/死锁判定/矩阵，改无头计时前先读）。
- `docs/player-parity.md`：AI 能力边界、`/ai` 配置指令与参考项目取舍。
- `docs/roles.md`：五种角色的目标与边界（工单 02 后双方托管是否关闭原版 AI 看这里）；`docs/hud.md`：主面板/调试面板（`Crux RTS AI` 按钮已改为只读状态）。
- `CODING_STANDARDS.md`：仓库评审规则（13 条判断题 + 已自动化的静态守卫清单）——做 code-review 前必读；写代码时至少守其红线（规则 1/6/7/8）。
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

# 无头经济跑局（独立端口/目录，-Ticks 按 state.tick 计，-Speed 加速）
.\harness-econ.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Ticks 108000 -Speed 8
.\harness-econ.ps1 -Spec "Map1|path1.msav|42","Map2|path2.msav|42" -Ticks 108000 -Speed 8 -Parallel 4

# 经济基线冒烟（复盘 08）：改 ai/ 管线或 SimpleBrain 采矿路径后必跑（~90s）；
# 与 docs/baseline-econ.md 对比钻机/传送带/终局队列/死锁判定，回归即 FAIL
.\smoke-econ.ps1            # -UpdateBaseline 更新基线（提交说明须写明行为变化原因）；-Expect "smelters>=2" 显式断言目标数字

# 经济验收矩阵（5 图 × 3 种子 + Canyon 降级专项；死锁一票否决 + JSON/文本报告）
.\test-server-matrix.ps1 -Suite economy -Speed 8 -Parallel 4
.\test-server-matrix.ps1 -Suite canyon -Speed 8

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
- `dist/` 保留每个版本的 jar，用于对比和回退，不要删除历史版本；最新版本号同名 jar 会被后续构建覆盖，要回退到某次验收时的精确构建用 git 历史里的 dist 快照（`git show <commit>:dist/<jar>`）。
- 版本规则：`0.4.x` 是 M3 补丁，`0.5.x` 才进入 M4（LLM 桥接）。

## 工程约束

- 正式玩法不使用免费资源、不瞬间完成建筑；AI 建造必须走 `TeamData.plans` + `BuilderAI` 工程单位。
- 不使用 `BaseBuilderAI` 的免费填核心逻辑。
- 内置规则 AI 必须离线可用；LLM 只能是可选增强，不能阻塞主循环。
- 中文界面和日志，单机/本地主机优先。
- 改动后至少跑一次构建；没有用户明确允许，不要启动游戏做冒烟测试。
- 带中文的 `.ps1`/`.psm1` 用 UTF-8 BOM 保存（PowerShell 5.1 兼容）；`test-ai.ps1` 的 `PS PARSE GUARD` 会用 5.1 解析器检查全部脚本。
- 测试布景只允许放在 `src/mindustryai/server/`（无头测试）或 `src/mindustryai/debug/`（调试面板），须用系统属性门控并注明“测试布景”；正式包（`act/ai/role` 等）不得直接 `create`/`add` 单位。

## 当前状态

- 最新归档：`0.6.12`（2026-12-20），M5 前的最后一次 0.6.x 补丁；历史细节见 `docs/progress-history.md`，逐版本变更见 `CHANGELOG.md`。
- **MVP 1.0 规划在 `.scratch/mvp-1.0/`**：`map.md`（决策地图）、`spec.md`（定稿规格）、`issues/`（10 张决策票）、`.scratch/mvp-1.0-build/issues/`（32 张实施票）。注意：**规划/决策票**在 `mvp-1.0/issues/`，**实施票**在 `mvp-1.0-build/issues/`，两个目录别混。
- 实施票 01–09 已完成、**10 为 `partial`**（逐票状态与已勾选验收项看票文件本身的 `Status:` / checkboxes；机制细节看 `docs/headless-harness.md` 与 `docs/testing.md`，不要在这里复述）。`test-ai.ps1` 的 `TICKET STATUS GUARD` 要求 `Status=done` 必须全部验收项勾选（复盘 10）——未达成项以 `partial` 记账。
  - ticket 01 公平工程单位池（`act/BuilderPoolRules`）、ticket 02 原版 AI 关闭与快照恢复（`role/VanillaAiRules`）、ticket 03 无头跑局底座（`tools/harness/`）、ticket 04 死锁判定与验收矩阵（`server/DeadlockRules`、`test-server-matrix.ps1`）、ticket 05 调度内核（`schedule/`）、ticket 06 组件开关与预设（`schedule/BuildPreset`、`ModSettings`）、ticket 07 旧阶段适配器（`ai/LegacyStageAdapter`、`schedule/LegacyStagePlan`）、ticket 08 三态契约与焦点批次派发（`schedule/FocusBatch`、`ai/EconomyModules`）、ticket 09 出料接通判定与失败退避（`schedule/OutputReach`、`schedule/RetryBackoff`、`schedule/WarnThrottle`）。票 24 Contract 时按 `LegacyStageAdapter` 类 javadoc 的迁移清单删除旧阶段表。
- 无头测试：`.\server-test.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Seconds 40`（`-Seconds` 为游戏秒＝×60 tick）会打印 `fair-builders ... ok=true` 与 `vanilla-ai-off ok=true ...`；`-Role enemy|duel` / `-RoleDisableAt <游戏秒>` 见 `docs/testing.md`。Passage 自带 sharded + crux 两个核心（Testing Grounds 只有 sharded，角色验收别用它）。
- **无头底座的单一事实来源是 `docs/headless-harness.md`**（`mindustryai.test.*` 属性表、时间机制、死锁判定细节、`-Seed` 边界）——改无头计时/加速/判定前先读那里，本文件不再复述参数。
- **提交前守卫**：`git config core.hooksPath .githooks` 一次即可让每次 commit 先跑 `test-ai.ps1 -Quick`（六条静态守卫 + AiBrainTest；`ai/` 包不在离线编译范围，有 `src/` 变更时钩子还会跑 `gradle compileJava`——复盘 09）。`-ShowPass` 可看逐条 PASS（默认只打段落标题/FAIL/汇总）。守卫清单与出处见 `CODING_STANDARDS.md` 的静态守卫表。
