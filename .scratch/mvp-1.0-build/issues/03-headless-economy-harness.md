# 03: Headless Economy Test Harness — Tick Timing and Port Isolation

**What to build:** 一个可复用的后台无头服务器跑局底座：以独立临时 `config` 目录和独立非 6567 端口启动 `server-release.jar` + mod jar，按 `state.tick` 计 30 游戏分钟（108,000 tick），能跑完单局经济测试并打印核心库存、钻机数、建筑与队列状态。

**Blocked by:** None (can start immediately)

**Status:** ready-for-agent

- [ ] 测试驱动脚本/类能自动创建临时目录、复制 mod jar 与地图、用独立端口启动官方无头服务器，结束后清理或保留指定日志
- [ ] 计时与采样按 `state.tick`（不是墙钟秒），30 分钟 = 108,000 tick；若开启服务器加速则确保 tick 与逻辑同步
- [ ] 单局能正常加载地图、启动受测 AI 队伍、按间隔输出核心库存/钻机/建筑/队列采样，结束时自动退出并输出 `done` 标记
- [ ] 支持至少 3–4 个实例并行且互不抢端口/日志/配置
- [ ] 全程不启动任何图形窗口；测试代码不修改正式玩法行为
- [ ] `test-ai.ps1` 与现有测试不受影响