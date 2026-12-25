# 02: Disable Vanilla AI and Core Spawn for Mod-Controlled Teams

**What to build:** 凡由本 mod 接管建造/指挥的队伍，都强制关闭原版 `rtsAi`、`buildAi` 和 `aiCoreSpawn`（不再由原版核心刷兵或原版 RTS AI 代劳）。AI 敌人与双方托管只靠本 mod 的组件管线、工程单位、工厂和 `ArmyCommander`。

**Blocked by:** None (can start immediately)

**Status:** done

- [x] 删除 `RoleManager.applyEnemyRules` / `applyDuelTeam` 中在军工开启时设置 `rtsAi=true`、`aiCoreSpawn=true` 的分支（统一走 `RoleManager.enforceVanillaAiOff` + 纯 Java `VanillaAiRules`；`updateEnemy`/`updateDuel`/`enable`/`clearEnemyRules` 全部强制关闭）
- [x] 本 mod 接管队伍时强制 `rtsAi=false, buildAi=false, aiCoreSpawn=false`，作为不变量在验收时断言（`ServerMiningTest.sample()` 的 `vanilla-ai-off` 行 + `server-test.ps1` 遇 `VANILLA-AI-VIOLATION` 退出码 1）
- [x] 关闭/移除角色时不把原版规则改乱（评审后改为 `VanillaAiRules.Book` 按 teamId 保存每支队伍接管前的快照：双方托管两队、AI 敌人各自独立；`disable`/`cycleEnemyTeam`/`reset`/`reattachAfterLoad` 都按快照恢复或保持关闭，不残留刷兵；调试面板 `toggleCruxRts` 改为只读）
- [x] 无头验证：`server-test.ps1 -Role duel` / `-Role enemy` 跑局期间采样 `vanilla-ai-off ok=true violations=0 teams=sharded(false,false,false) crux(false,false,false)`（Passage 自带两核心；任一次采样违规即打 `VANILLA-AI-VIOLATION` 并使脚本退出码 1）；`-RoleDisableAt 5` 验证关闭后 `role-disabled restored rules: sharded(false,false,false) crux(false,true,true)`（crux 恢复接管前 buildAi/aiCoreSpawn=true）
- [x] `test-ai.ps1` 全绿（198 + 55 = 253 项 ≥ 228）