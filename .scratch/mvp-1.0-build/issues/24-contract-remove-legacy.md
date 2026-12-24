# 24: Contract — Remove Legacy Stage Table and Legacy Path

**What to build:** 全部组件与角色迁移完成后，删除 `LegacyStageAdapter`、61 项阶段表、`stage`/`stageAttempts` 状态字段、`mineDistant`、`legacy-0.6` 执行路径与重叠维护函数，`FreeBuilder` 不再用于正式管线建筑，`Phase` 仅作展示标签。

**Blocked by:** 10, 14, 16, 18, 21, 22, 23

**Status:** ready-for-agent

- [ ] 删除 `LegacyStageAdapter`、`STAGE_NAMES` 61 项数组、`runStage`、`stage`/`stageAttempts` 状态字段与 `mineDistant`
- [ ] 删除 `legacy-0.6` 预设代码执行路径（此后代码级回退靠 `dist/` 历史 jar）
- [ ] 清理 `ensureKeyStructures`、`maintain` 中已迁移的补建重叠逻辑；`FreeBuilder` 不用于正式管线的耗电/供料建筑；维修器归防御维修组件
- [ ] `Phase` 改为由当前活跃组件与里程碑派生的纯展示状态（只用于 HUD/日志，不驱动建造）
- [ ] 构建、`test-ai.ps1`（≥原基线上限）、`sim-layout.ps1` 全绿；无头经济回归不退化