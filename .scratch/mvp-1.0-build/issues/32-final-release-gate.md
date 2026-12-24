# 32: 1.0.0 Final Release Gate

**What to build:** 执行最终发布门禁：完整 15 局核心经济在 `buildSpeedMultiplier=1` 下跑满 30 游戏分钟 15/15 + Canyon 1/1；全量复跑 AI 敌人、双方托管、角色 T1–T5、LLM mock 全部达标；构建 `modVersion=1.0.0` 归档 `dist/` jar（保留历史 jar），确认未开启任何窗口。

**Blocked by:** 15, 25, 26, 27, 28, 30, 31

**Status:** ready-for-agent

- [ ] 核心经济 15 局（Passage/Maze/Fork/Fortress/Triad × 42/7/2026）在 `buildSpeedMultiplier=1` 下完整跑满 30 游戏分钟（108,000 tick）且 **15/15 全过** + Canyon 1/1（无免费 Poly、本 mod 队伍原版 AI/刷兵全关）
- [ ] AI 敌人主验收全量复跑通过（对原版靶子 6 局 ≥4 胜 + 6/6 无死锁/交战/闭环 + 镜像 3 局）
- [ ] 双方托管 6 局 5 条隔离不变量全过；角色 T1–T5 全过；LLM mock 5 类场景全过；`test-ai.ps1`（≥原基线全绿）、`sim-layout.ps1`、`sim-nn.ps1` 通过
- [ ] `gradle.properties` 设 `modVersion=1.0.0`，构建并归档 `dist/mindustry-ai-1.0.0-desktop.jar`（不删历史 jar）
- [ ] 人工冒烟 5 条清单随发布交付给用户（AI 不自动启动客户端窗口）；发布包内容与清单二核对完成
- [ ] 最终验收报告归档，NN 门禁结论与文档一致