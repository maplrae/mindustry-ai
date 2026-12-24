# 06: Runtime Component Switches and Presets

**What to build:** `MINING_ONLY` / `MILITARY_ENABLED` 编译期常量不再决定建造行为；改成 `Core.settings` 持久化的组件级运行时开关与预设档位（`economy-only`、`industrial`、`full-military`、迁移期 `legacy-0.6`），通过 HUD 或 `/ai` 指令实时切换、无需重编译。

**Blocked by:** 05

**Status:** ready-for-agent

- [ ] `ModSettings` 增加按组件 id 的持久化开关接口，热路径不再读编译期 `MINING_ONLY`/`MILITARY_ENABLED` 常量
- [ ] 四个预设档位可按名切换并即时影响建造决策：`economy-only`、`industrial`、`full-military`（1.0 默认）、`legacy-0.6`（仅迁移期对照，留下删除标记）
- [ ] `/ai` 命令与 HUD 可切换组件开关或预设，切换后状态持久化生效
- [ ] 关闭单个组件时管线跳过它（返回 IDLE）继续跑其余组件；`/ai build off` 仍为建造急停
- [ ] 离线测试覆盖开关持久化与预设行为；`test-ai.ps1` 全绿