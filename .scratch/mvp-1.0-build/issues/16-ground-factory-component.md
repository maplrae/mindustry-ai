# 16: Ground Factory Component — Dagger Production

**What to build:** 单位工厂组件实现 1.0 地面工厂（上限 2 台），默认产 Dagger：放置 + `placePoweredStructure` 接电 + 按 `currentPlan` 配方供硅/铅 + 产兵配置完整闭环，收编旧 `ensureFactoryProduction`。

**Blocked by:** 12, 15

**Status:** ready-for-agent

- [ ] 地面工厂组件是唯一建厂路径（`ensureFactoryProduction` 被收编/替换），第 1 台正常产兵且硅/铅满足预算后才建第 2 台
- [ ] 工厂必须接电（节点接力距离校验）且按当前 `currentPlan` 实际配方供料（Dagger：硅+铅）
- [ ] 工厂输入线/电力任一未通时不视为完成，不堆空壳厂房占用计划队列
- [ ] 无头单局可观察到地面工厂落成、持续产 Dagger、电力与供料正常；`test-ai.ps1` 全绿