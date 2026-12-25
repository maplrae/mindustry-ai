# 03: Headless Economy Test Harness — Tick Timing and Port Isolation

**What to build:** 一个可复用的后台无头服务器跑局底座：以独立临时 `config` 目录和独立非 6567 端口启动 `server-release.jar` + mod jar，按 `state.tick` 计 30 游戏分钟（108,000 tick），能跑完单局经济测试并打印核心库存、钻机数、建筑与队列状态。

**Blocked by:** None (can start immediately)

**Status:** done

- [x] 测试驱动脚本/类能自动创建临时目录、复制 mod jar 与地图、用独立端口启动官方无头服务器，结束后清理或保留指定日志（`tools/harness/EconHarness.psm1` + `harness-econ.ps1`；`-LogDir` 归档、默认保留现场、`-Clean` 成功清理）
- [x] 计时与采样按 `state.tick`（不是墙钟秒），30 分钟 = 108,000 tick；若开启服务器加速则确保 tick 与逻辑同步（`ServerMiningTest` `-Dmindustryai.test.ticks` / `sampleTicks`；`-Speed N` 每帧放大 graphics delta 并抬 `Vars.maxDeltaServer`，`state.tick` 与 `Time.delta` 同步；`firstFrameAfterStart` 防 loading 大帧跳秒）
- [x] 单局能正常加载地图、启动受测 AI 队伍、按间隔输出核心库存/钻机/建筑/队列采样，结束时自动退出并输出 `done` 标记（`[aimining] done ticks=… gameSeconds=… wallSeconds=… speed=… tps=…`）
- [x] 支持至少 3–4 个实例并行且互不抢端口/日志/配置（`-Parallel 4` + `-Spec`；Passage/Maze/Fork/Fortress 4 实例实测 4/4 ok）
- [x] 全程不启动任何图形窗口；测试代码不修改正式玩法行为（仅 `ServerMiningTest`，`-Dmindustryai.serverTest=true` 门控）
- [x] `test-ai.ps1` 与现有测试不受影响（198 + 55 全绿；`server-test.ps1` 改为游戏秒 tick + 自动避开 6567 端口）