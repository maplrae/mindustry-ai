# 20: SimpleBrain Per-Team State Isolation and Shared Duel Driver

**What to build:** 把 `SimpleBrain` 中游离于 `TeamState` 之外的可变静态字段全部移入按队状态，`reset(team)` 只清指定队伍；`OrderExecutor` 的计时与缓存改为按队；移除 `RoleManager.updateDuel` 中自动 `tryDuelPilot` 抢玩家单位；抽出正式 `RoleManager` 与无头测试共用的按队双队驱动入口。

**Blocked by:** 08

**Status:** ready-for-agent

- [ ] `SimpleBrain` 游离静态字段（如告警计时、布局记录、可达性缓存、焦点批次状态等）移入按队 `TeamState`，两队交替运行不互相覆盖/污染
- [ ] `SimpleBrain.reset(team)` 只清指定队伍；`OrderExecutor` 的 `sent` 缓存与 `timer` 按队存储并支持按队 reset
- [ ] `RoleManager` 重开图/读档/重置时正确清零双队相关标记，不残留上一局状态
- [ ] 移除 `updateDuel` 自动调用 `tryDuelPilot()`（双方托管不自动接管玩家单位）
- [ ] 抽出 `RoleManager.updateDuel` 核心双队循环为可供正式与无头测试共用的按队执行入口
- [ ] 隔离行为有测试覆盖；`test-ai.ps1` 全绿