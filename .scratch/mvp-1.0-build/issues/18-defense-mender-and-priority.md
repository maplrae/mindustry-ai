# 18: Defense Component — Mender and Dynamic Defense Priority

**What to build:** 防御维修组件补齐维修器（≤4、接电检查、第 2 台起要求电网供电率 ≥80%），并接入威胁触发/保底防线的动态最高优先级（静态高于单位工厂排序），收编旧 `ensureReactive` 的威胁查询职责。

**Blocked by:** 17

**Status:** ready-for-agent

- [ ] 维修器目标 ≤4，必须接电且第 2 台起要求供电率 ≥80%，不使用 `FreeBuilder.place` 裸放
- [ ] 保底防线触发：首台地面工厂投产 + 四矿钻机达标前提下 duo≥2 且 scatter≥2 及供弹线未齐时，防御维修组件升全管线动态最高优先级（决定新批次派发权；焦点批次先消化到放行阈值）
- [ ] 威胁触发：核心/建筑 1100px 内 ≥2 敌单位或最近 5 秒受击时同样提升优先级；收编 `ensureReactive` 威胁查询，无预算裸补逻辑退役
- [ ] 静态优先级中防御维修排在单位工厂之前；达数量上限不再新建
- [ ] 无头测试覆盖威胁/保底触发时的优先级提升；`test-ai.ps1` 全绿