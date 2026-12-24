# 01: Fair Builder Foundation (No Free Poly Spawn)

**What to build:** 正式模式下的工程单位来源彻底公平——不再免费生成飞行 Poly；AI 只用场上现有可施工的工程单位（含核心原生 Alpha/Beta），工程单位不足时就等真实补充。同步清理所有正式路径的免费 spawn 调用。

**Blocked by:** None (can start immediately)

**Status:** ready-for-agent

- [ ] `Actuator` 拆分接口：正式模式只统计/接管现有可施工单位（`buildSpeed > 0 && isCommandable && !isPlayer`），不调用 `UnitType.spawn`；debug 面板专用 spawn 单独保留并被调用方严格隔离
- [ ] `SimpleBrain`、`RoleManager`（队友）、`AvatarManager`（代打）、`OrderExecutor`、`ServerMiningTest` 中所有正式免费 spawn 调用被移除或替换为"接管现有单位"
- [ ] 核心原生 `Alpha`/`Beta` 工程单位能被纳入施工池并接入派工，不再因只认 `BuilderAI` controller 而被漏算
- [ ] 无头冒烟或离线测试验证：正式路径跑一局下来不会凭空出现新 Poly，工程单位总数只来自核心初始单位/原生重生
- [ ] `test-ai.ps1` 全绿（≥228 项）