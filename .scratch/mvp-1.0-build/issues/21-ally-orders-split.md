# 21: Ally Orders — MINE and REPAIR Split Response

**What to build:** 队友 `MINE` 与 `REPAIR` 指令分开真实响应：收到 `MINE` 在 60 游戏秒内按上限补钻机（≤3），收到 `REPAIR` 按受损建筑情况补维修器（≤2）或派工程单位修已有建筑，`CANCEL` 后停止追加；移除队友免费 Poly spawn。

**Blocked by:** 01, 20

**Status:** ready-for-agent

- [ ] `AllyOrders` 区分 `Order.Type.MINE`（补钻机，最多 3 台，已建+已排队一起计数）与 `Order.Type.REPAIR`（受损 ≥2 建筑时补维修器最多 2 台，或已有受损建筑修复推进）
- [ ] 无 AI 指令基线时不无限狂排计划；`CANCEL` 收到后不再追加新计划
- [ ] 队友路径不调用免费 spawn Poly（只用玩家队现有工程单位）
- [ ] 护卫 `CompanionAI` 仍只接管场内现有 Dagger/战斗单位且避开玩家/LLM 正在指挥的单位
- [ ] 离线或测试接缝可验证 MINE/REPAIR 分流行为；`test-ai.ps1` 全绿