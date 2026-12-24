# 02: Disable Vanilla AI and Core Spawn for Mod-Controlled Teams

**What to build:** 凡由本 mod 接管建造/指挥的队伍，都强制关闭原版 `rtsAi`、`buildAi` 和 `aiCoreSpawn`（不再由原版核心刷兵或原版 RTS AI 代劳）。AI 敌人与双方托管只靠本 mod 的组件管线、工程单位、工厂和 `ArmyCommander`。

**Blocked by:** None (can start immediately)

**Status:** ready-for-agent

- [ ] 删除 `RoleManager.applyEnemyRules` / `applyDuelTeam` 中在军工开启时设置 `rtsAi=true`、`aiCoreSpawn=true` 的分支
- [ ] 本 mod 接管队伍时强制 `rtsAi=false, buildAi=false, aiCoreSpawn=false`，作为不变量在验收时断言
- [ ] 关闭/移除角色时不把原版规则改乱（只恢复/清理本 mod 接管前的状态，不残留刷兵）
- [ ] 无头验证：AI 敌人与双方托管完整跑局期间，队伍规则中这三项始终保持 false
- [ ] `test-ai.ps1` 全绿