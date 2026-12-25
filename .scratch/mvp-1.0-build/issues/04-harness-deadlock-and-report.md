# 04: Economy Harness — Deadlock Detector and Batch Report

**What to build:** 在无头经济跑局底座上补齐验收判定与批量报告：5 条死锁/假死一票否决判定、Canyon 缺矿降级检查、以及多地图多种子批量跑批和结构化报告输出。

**Blocked by:** 03

**Status:** done

- [x] 5 条死锁/假死判定自动生效（命中即该局失败）：`src/mindustryai/server/DeadlockDetector.java`（`-Dmindustryai.serverTest=true` 门控，正式路径零开销）——①ORE_STARVED（tick≥36000 后库存<5 且入流<0.05/s 持续 5400 tick、钻机≥1；判定统一在 60-tick 节拍跑，入流按相邻扫描库存差，窗口不会被每帧清零；前 3 分钟铜豁免靠窗口在 10 分钟后启动）；②PLAN_STALLED（排序签名不变 + plans 非空连续 10800 tick；空签名不开窗）；③PRESS_FULL（压机石墨≥9 且核心<50 持续 5400 tick）；④ROUTE_STORM（同 team+坐标+原因 1800 tick 内 >4 次，`SimpleBrain` 布线失败/分线失败钩子喂事件）；⑤BUILD_LOOP（同格建筑 10 分钟窗口变更 >3 次/传送带方向 >5 次，快照含「拆毁空格」标记——拆了再建同类型也记账）。采样行 `deadlock ok=… rules=…`，命中打 `DEADLOCK-VIOLATION`（harness/`server-test.ps1` 解析为失败）
- [x] Canyon 缺矿降级检查：`test-server-matrix.ps1 -Suite canyon`——不卡队列（PLAN_STALLED 不命中）、`no-reachable-ore` 告警（`DeadlockDetector.noteNoReachableOre` 钩子，实测 Canyon 命中 sand）、铜/**铅**/煤钻机推进、累计石墨 ≥20（口径近似：final 核心库存 ≥20 或窑炉落成兜底）
- [x] 跑批入口支持指定地图集 × 种子集并行跑局，生成逐局 PASS/FAIL 与失败原因的结构化报告（`test-server-matrix.ps1 -Suite economy|canyon|custom -SeedSet -Maps -Parallel`：JSON `report.json` + 文本 `summary.txt`，含日志路径、tick、第 10 分钟钻机、final 库存摘要、死锁规则；economy 套件含 Canyon 共 16 局）
- [x] 失败时保留现场日志目录路径（harness 默认保留现场，报告 `Dir`/`Log`/`SavedLog` 字段）
- [x] 不启动任何图形窗口（官方 server-release.jar headless；实测 2 实例并行 + Canyon 专项均无窗口）
- [x] `test-ai.ps1` 全绿（198 + 55 + 13；PS PARSE GUARD / FAIR GUARD 通过）