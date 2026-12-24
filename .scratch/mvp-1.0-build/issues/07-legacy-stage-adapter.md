# 07: Legacy Stage Adapter Isolation

**What to build:** 把尚未迁移的非军事旧阶段表包进最末位的 `LegacyStageAdapter`（受严格预算和 30 铜底线约束），跳过旧分矿阶段 18/20/28/29 与 24 个军事阶段，使新组件管线与旧阶段表暂时隔离运行、互不双轨抢料。

**Blocked by:** 05, 06

**Status:** ready-for-agent

- [ ] `LegacyStageAdapter` 作为最末位组件接入新调度器，只在其它组件都 IDLE 时有机会推进
- [ ] 旧分矿阶段 18/20/28/29 与 24 个军事阶段在适配器中被跳过/禁用
- [ ] 适配器受预算和 30 铜预留底线约束，不绕过组件优先级乱插队
- [ ] 现有 `test-ai.ps1` 全绿，适配器本身有命中/让位行为测试
- [ ] 留下明确的迁移清单注释，标明 Contract 阶段要删除的全部旧阶段与函数