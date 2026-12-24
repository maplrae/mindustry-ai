# 23: Aux Role — Threat Snapshot Verification

**What to build:** 确认辅助角色的威胁统计（1100px 半径内敌单位 + 核心受击补偿，按单位去重）可由 `Observer.snapshot(team).threat` 直接断言，并且辅助角色不越权建造或启动 `ArmyCommander`；补齐无头测试布景。

**Blocked by:** 20

**Status:** ready-for-agent

- [ ] `Observer.snapshot(team).threat` 数值在 1100px 内 3 敌单位 + 400px 内 1 攻击敌 + 1100px 外 5 敌单位的布景下符合半径规则（外圈 5 敌不计入）
- [ ] 开启辅助角色后，队伍 `team.data().plans` 不因其增加、`ArmyCommander` 不被辅助角色启动（不越权）
- [ ] 威胁统计与 HUD 解耦，无头环境可直接调用断言（不依赖 `MainHud` 加载）
- [ ] 相关测试覆盖；`test-ai.ps1` 全绿