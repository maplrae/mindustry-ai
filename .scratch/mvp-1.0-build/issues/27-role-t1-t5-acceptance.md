# 27: Role T1–T5 Headless Acceptance

**What to build:** 在无头驱动器里自动执行队友采矿/维修/护卫让位、代打响应与立即交还、辅助威胁准确与零越权五个场景（T1–T5）并断言全部指标，全部通过。

**Blocked by:** 21, 22, 23

**Status:** ready-for-agent

- [ ] T1 队友采矿：发 `Source.PLAYER` `MINE` 指令 → 60 游戏秒内出现钻机计划/落成，总数 ≤3（`MAX_DRILLS`）；`CANCEL` 后不再追加；无指令对照不超上限
- [ ] T2 队友维修：核心 18 格内布景 2 栋受损建筑后发 `REPAIR` → 60 游戏秒内出现维修器计划/落成（≤2）或已有受损建筑修复推进（health 回升）
- [ ] T3 护卫让位：场内现有 Dagger 被 `CompanionAI` 接管后，玩家对该编队下非 AI 指令，护卫不抢占，`OrderExecutor` 按指令驱动
- [ ] T4 代打响应与交还：测试绑定单位开代打 + `ATTACK_MOVE` 10 游戏秒位移 ≥50px（或进入目标 2 格内）；注入模拟 WASD/`shooting` 后 ≤1 游戏秒 `enabled()==false`，AI 不再覆写移动
- [ ] T5 辅助：1100px 内外敌人布景下 `Observer.snapshot(team).threat` 数值准确；开启辅助后 `plans` 不增加、`ArmyCommander` 不被启动
- [ ] 五场景全部 PASS 并归档报告；全程无图形窗口