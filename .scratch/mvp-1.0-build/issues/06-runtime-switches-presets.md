# 06: Runtime Component Switches and Presets

**What to build:** `MINING_ONLY` / `MILITARY_ENABLED` 编译期常量不再决定建造行为；改成 `Core.settings` 持久化的组件级运行时开关与预设档位（`economy-only`、`industrial`、`full-military`、迁移期 `legacy-0.6`），通过 HUD 或 `/ai` 指令实时切换、无需重编译。

**Blocked by:** 05

**Status:** done

- [x] `ModSettings` 增加按组件 id 的持久化开关接口（`buildPreset()` / `setBuildPreset()` / `buildComponentEnabled(ComponentId)` / `setBuildComponentEnabled()`，键 `mindustryai.build.preset` + `mindustryai.component.<id>`）；热路径不再读编译期 `MINING_ONLY`/`MILITARY_ENABLED`（仅留 `@Deprecated` 只读兼容字段）
- [x] 四个预设档位可按名切换并即时影响建造决策：`economy-only`、`industrial`、`full-military`（1.0 默认）、`legacy-0.6`（仅迁移期对照，`LEGACY_PRESET_REMOVAL_NOTE` 标记票 24 删除）；纯 Java 内核 `src/mindustryai/schedule/BuildPreset.java`
- [x] `/ai` 命令（`/ai preset <name>`、`/ai component <id> on|off`，中英文别名）与 HUD 设置页（预设按钮 + 组件开关按钮）可切换，切换后状态持久化生效
- [x] 关闭单个组件时管线跳过它（`EconomyModules` 按 `BuildPreset.ComponentId` 跳过，等同返回 IDLE）继续跑其余组件；`/ai build off` 仍为建造急停；旧阶段表军事阶段按 DEFENSE/UNIT_FACTORY 细分
- [x] 离线测试覆盖开关持久化与预设行为（`AiBrainTest.testRuntimeSwitchesPresets` 36 项 + `testChatSetting` 新增 6 项）；`test-ai.ps1` 全绿（304 + 55 + 13 = 372）
- [x] 评审修复：旧阶段表阶段→组件映射抽成纯 Java `schedule/StageGates`（61 阶段全覆盖，24 个军事阶段拆 DEFENSE 10 / UNIT_FACTORY 14，47/48 双管+弹药归 DEFENSE）；关闭组件时阶段表按映射跳过；`ADVANCED_MINING` 开关接线（stage 46）；`ModSettings` 改用同一份 `BuildPreset.State`（缓存 + 写后失效）；补钻机/`ensureReactive`/`FreeBuilder` 门控按组件细分；`legacy-0.6` 走旧阶段表路径（区别于 economy-only 的组件管线）；HUD 奇数按钮行对齐；`/ai preset` 去掉重复 toast