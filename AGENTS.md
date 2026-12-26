# 项目约定（给接手的 agent）

Mindustry v8（build 160.8，桌面端）Java mod，源码在 `src/mindustryai/`，编译目标 JDK 17。

## 先读

- `README.md`：入口（目标、五种角色、版本表、快速开始、文档索引）。
- `docs/roadmap.md`：版本规划与各版本验收目标；`docs/architecture.md`：技术架构。
- `docs/building.md`：构建/安装/多版本命令；`docs/testing.md`：测试清单；`docs/headless-harness.md`：无头跑局底座（时间机制/死锁判定/矩阵，改无头计时前先读）。
- `docs/player-parity.md`：AI 能力边界、`/ai` 配置指令与参考项目取舍。
- `docs/roles.md`：五种角色的目标与边界（工单 02 后双方托管是否关闭原版 AI 看这里）；`docs/hud.md`：主面板/调试面板（`Crux RTS AI` 按钮已改为只读状态）。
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
  - ticket 01 完成（`3fe221a` + `7c26e9d`）：正式路径不再免费 spawn Poly，`Actuator.adoptBuilders` 只接管现有可施工单位（核心原生 Alpha/Beta/Gamma、工厂真实产出的工程单位），`BuilderPoolRules` 判定资格；debug 面板专用 spawn 保留在 `Actuator.spawnDebugBuilder`。
  - ticket 02 完成（`b507f51` + `f5485bb`）：本 mod 接管的队伍（AI 敌人、双方托管两队、无头验收）强制 `rtsAi=false, buildAi=false, aiCoreSpawn=false`；`RoleManager.enforceVanillaAiOff` + 纯 Java `VanillaAiRules`（`Snapshot` / 按 teamId 的 `Book`）；`enable` 先存快照后关闭，`disable`/`cycleEnemyTeam`/`reset`/`reattachAfterLoad` 按快照恢复（无快照保持关闭）；调试面板 `M0Tests.toggleCruxRts` 改为只读。
- 公平红线：正式玩法不使用免费资源、不瞬间完成建筑；AI 建造必须走 `TeamData.plans` + `BuilderAI` 工程单位；`test-ai.ps1` 的 `FAIR GUARD` 静态拦截正式路径 `.spawn(`、`ensureBuilders(` 及 `rtsAi/buildAi/aiCoreSpawn = true`。
- 阶段现状：编译期常量 `MINING_ONLY`/`MILITARY_ENABLED` 已废弃（仅留 `@Deprecated` 只读兼容字段，热路径零读取）；建造行为由 `ModSettings.buildPreset()`（默认 `full-military`）+ `buildComponentEnabled(ComponentId)` 运行时决定，`/ai preset <name>` 与 `/ai component <id> on|off` 切换并持久化。ticket 06 已完成。
- 无头测试：`.\server-test.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Seconds 40`（`-Seconds` 为游戏秒＝×60 tick）会打印 `fair-builders ... ok=true` 与 `vanilla-ai-off ok=true violations=0 teams=sharded(false,false,false) crux(false,false,false)`；`-Role enemy|duel` 驱动正常 `RoleManager`，`-RoleDisableAt <游戏秒>` 关闭角色验证快照恢复。Passage 自带 sharded + crux 两个核心（Testing Grounds 只有 sharded，角色验收别用它）。
  - ticket 03 完成：无头跑局底座 `tools/harness/EconHarness.psm1` + `harness-econ.ps1`（`-Ticks` 默认 108000=30 游戏分钟、`-Speed` 同步放大 graphics delta 让 `state.tick` 与 `Time.delta` 同速、`-Parallel`/`-Spec` 并行、独立临时目录+随机空闲端口+独立日志）。
  - ticket 04 完成：5 条死锁/假死一票否决（`server/DeadlockDetector.java` + 纯状态机 `server/DeadlockRules.java`，`DEADLOCK-VIOLATION` 即该局 FAIL；`SimpleBrain` 布线失败/分线失败/无可达矿喂事件）+ Canyon 降级专项 + 验收矩阵 `test-server-matrix.ps1`（`-Suite economy|canyon|custom`，JSON/文本报告，失败保留现场）。
  - ticket 05 完成：建造调度内核 `src/mindustryai/schedule/`（纯 Java，未接线）：三态契约 `BuildState`、焦点批次 `FocusBatch`（≤6 计划或 ≥70% 放行、紧急插队、焦点自续）、铜预算 `CopperBudget`（30 底线 + heldCu 扣减 + 3/4 放宽白名单 + 工厂/高级 30 安全垫）、优先级 `ComponentPriority`（静态序 + 威胁/保底提防御 + 低电提电力）、电力滞回 `PowerHysteresis`（<85% 触发、≥95% 保持 30 游戏秒解除）。离线测试 `testSchedulerCore` 51 项；四组件适配此契约是后续 expand 工单。
  - ticket 06 完成：组件级运行时开关与预设（纯 Java `schedule/BuildPreset.java` + `ModSettings` 持久化到 `Core.settings`）：`economy-only`/`industrial`/`full-military`（默认）/`legacy-0.6`（迁移期对照，票 24 删除）；`/ai preset <name>`、`/ai component <id> on|off`、HUD 设置页按钮；关闭组件时管线跳过继续跑其余；`/ai build off` 仍是急停；无头 `-Preset` 接线；热路径不再读编译期常量。
  - ticket 07 完成：旧阶段适配器 `ai/LegacyStageAdapter`（注册在 `EconomyModules` 最末位，只有前序组件 IDLE 才推进；跳过 18/20/28/29 与 24 个军事阶段，跳过的集合在 `StageGates.adapterSkips`；严格预算 + 30 铜底线，不享受“铜在涨放宽”，成本表按官方造价；纯 Java 判定 `schedule/LegacyStagePlan`：`decide`/`nextRunnableStage`/`budgetAllows`/`stageCostCopper`）；`updateActive` 改为单一组件管线（删掉 `miningOnly`/`miningTargetsMet` 双轨）；`legacy-0.6` 只跑适配器；迁移清单写在类 javadoc（票 24 删除）。
  - **无头底座的单一事实来源是 `docs/headless-harness.md`**（`mindustryai.test.*` 属性表、时间机制、死锁判定细节、`-Seed` 边界）——改无头计时/加速/判定前先读那里，本文件不再复述参数。

