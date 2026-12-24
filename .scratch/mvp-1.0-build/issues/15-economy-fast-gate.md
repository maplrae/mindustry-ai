# 15: Economy 15-Game Fast Gate and 1x Smoke

**What to build:** 跑完 5 图 × 3 种子共 15 局经济矩阵（`buildSpeedMultiplier=4`）达到 15/15，并跑 5 图种子 42 的 `buildSpeedMultiplier=1` 共 5 局全过，输出归档报告。这是 0.7.x 的退出门槛。

**Blocked by:** 01, 02, 04, 08, 09, 10, 11, 12, 13, 14

**Status:** ready-for-agent

- [ ] 5 局图×种子组合为 Passage/Maze/Fork/Fortress/Triad × 42/7/2026，在无免费 Poly、原版 AI 全关的 `economy-only` 预设下 15/15 通过（按票 04 门槛：第 10 分钟四矿钻机齐备、第 15 分钟后核心库存下限、第 10 分钟发电/加工里程碑、第 18 分钟 ≥6 电/s、30 分钟累计硅 ≥600/石墨 ≥250、24–30 分钟净产率闸值、5 条死锁一票否决）
- [ ] 另加 5 图种子 42 的 `buildSpeedMultiplier=1` 5/5 全过
- [ ] 报告归档完整（逐局结果、失败原因、日志路径）
- [ ] 严禁通过切回 `legacy-0.6` 预设或关闭管线的方式通过验收
- [ ] 构建归档 `dist/` jar 且 `test-ai.ps1`、`sim-layout.ps1` 全绿