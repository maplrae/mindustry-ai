# 01: Fair Builder Foundation (No Free Poly Spawn)

**What to build:** 正式模式下的工程单位来源彻底公平——不再免费生成飞行 Poly；AI 只用场上现有可施工的工程单位（含核心原生 Alpha/Beta），工程单位不足时就等真实补充。同步清理所有正式路径的免费 spawn 调用。

**Blocked by:** None (can start immediately)

**Status:** done

- [x] `Actuator` 拆分接口：正式模式只统计/接管现有可施工单位（`buildSpeed > 0 && isCommandable && !isPlayer`），不调用 `UnitType.spawn`；debug 面板专用 spawn 单独保留并被调用方严格隔离（`Actuator.adoptBuilders` 正式接管；`Actuator.spawnDebugBuilder` 仅 debug 使用）
- [x] `SimpleBrain`、`RoleManager`（队友）、`AvatarManager`（代打）、`OrderExecutor`、`ServerMiningTest` 中所有正式免费 spawn 调用被移除或替换为"接管现有单位"
- [x] 核心原生 `Alpha`/`Beta` 工程单位能被纳入施工池并接入派工，不再因只认 `BuilderAI` controller 而被漏算（`BuilderPoolRules` + `Actuator.isPoolBuilder` 接管后仍保留在池内）
- [x] 无头冒烟或离线测试验证：正式路径跑一局下来不会凭空出现新 Poly，工程单位总数只来自核心初始单位/原生重生（`ServerMiningTest` 新增 `fair-builders` 自检：initialPoly=0 peakPoly=0 ok=true，原生 Beta 被接管并施工）
- [x] `test-ai.ps1` 全绿（187 + 55 = 242 项 ≥ 228）

## 后续（2026-12-25 复盘）
- 在线公平守卫：`test-ai.ps1` 静态扫描正式路径 `.spawn(` / `ensureBuilders(`（`FAIR GUARD`）。
- 无头测试：`server-test.ps1 -NoCoreUnit` 可关掉核心原生 Beta 测试布景；`FAIR-BUILDER-VIOLATION` 时脚本退出码 1。
- 文档：`docs/testing.md` 新增「公平工程单位与无头测试事实」；`AGENTS.md` 当前状态瘦身并把 0.6.12 及更早细节移入 `docs/progress-history.md`；`/ai builders N` 已知缺口记录在 `docs/player-parity.md`（票 06 重做）。