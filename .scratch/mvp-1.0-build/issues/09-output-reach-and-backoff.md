# 09: Factory Output Throughput and Retry Backoff

**What to build:** 修复基础加工的出料判定与重试：压机/熔炉的产物接通过程能正确识别已通核心的出料线（不再每次重铺长带），出料受阻时按 30s→60s→120s 指数退避冷却，同坐标同原因失败告警 30 秒内 ≤4 次。

**Blocked by:** 08

**Status:** done

- [x] 出料已接通判定健壮：压机石墨/熔炉硅出料线顺流接到核心周边即视为已通，不重复铺新带
  - 判定抽到纯 Java 的 `schedule/OutputReach`（`AiBrainTest.testOutputReach` 21 项）：从工厂四边沿实际流向追踪传送带（正面拒收/侧进料）、路由器四向分流、交叉器直行、桥带跳到链接端再向三面扩散；按台账过滤其它物品的带子；只认“流进目标格”或建筑直贴目标，不再用旧代码“格子在核心包围盒 ±1（含斜角）”的假阳性判据（贴着核心朝外走会被误判成已通 → 压机满仓送不出）。`SimpleBrain.outputReachesBox` 改为塞真实网格给 `OutputReach`（含计划中的带子/交叉器/桥，计划优先于旧建筑）；`connectStructures`（熔炉/窑炉）也统一走 `connectStructureBox` 的已通判定，不再用 `hasInput(core)` 当替身。`ProcessingComponent` 删掉静态 `pressLinkTimes` 240s 硬冷却——已通由 `OutputReach` 判定、失败由退避控制。
- [x] 出料连接失败后按 30s→60s→120s 指数退避，失败期间不再每轮重试
  - `schedule/RetryBackoff`（`AiBrainTest.testRetryBackoffAndWarnThrottle` 21 项）：以 `Vars.state.tick` 为钟，`pairKey(source,target)` 为键；失败 30s→60s→120s（封顶 120s），冷却期间 `allowed()` 直接 false；成功后 `recordSuccess` 清零、下次从 30s 重算。`connectBoxes` 的传送带分支统一接入（压机、熔炉、窑炉、炮塔/工厂补料都受益）；本轮布线额度用完（`plan == null`）不算几何失败、不记退避。（`branchFromBelt` 只做告警限频、不接退避：给分线加退避会在 Passage 上拖住煤/沙输入，smoke 实测 belts 82→72、终局残留 12 条计划，已回滚。）
- [x] 同坐标同原因布线失败/分线失败告警在任意 30 游戏秒内不超过 4 次
  - `schedule/WarnThrottle`（同测试节 21 项）：`(x,y,reason)` 键 + 30 游戏秒（1800 tick）滑动窗口，上限 4 次；窗口边界与 `DeadlockRules.noteRouteFail` 的 `t < tick - 1800` 删除口径对齐（边界 tick 仍算在窗口内）。替换原 `linkWarnTimer.get(0, 30f)`——arc `Interval` 以 tick 计，`30f` 实际只有 0.5 游戏秒，正是 Maze 日志每秒刷两条的根因。**只挡 `Log.warn`**；`DeadlockDetector.noteRouteFail` 照实喂原始事件（复盘 09 发现两处调用原本都包在 `allow(...)` 里，`WarnThrottle` 上限 4 次 < `ROUTE_STORM` 的 >4 阈值，规则在生产路径已不可达；现已改为事件不受限频、分线告警键改用真实原因与 `DeadlockRules` 的 `(坐标, 原因)` 口径一致）。
- [x] 无头复现 Maze 类"压机满仓石墨送不出"场景可切实看到出料恢复或稳定退避而非刷屏
  - Maze seed 42 / 1800 游戏秒 @8x：硅熔炉 14 格出料线一次铺通（日志仅一条 `连接 silicon-smelter@105,85 -> 110,83：14 格`，不再“刚排好又判没通”）；压机 (116,80) 输出被钻机/既有线围死时，约 210 游戏秒内只有 4 条 `布线失败：没有可行路线`（失败时刻 09:44:22 / 09:44:26 / 09:44:33 / 09:44:48，间隔约 30→60→120 游戏秒），`ROUTE_STORM=0`、`DEADLOCK-VIOLATION=0`、终局 `deadlock ok=true rules=-`，旧版同窗口 40 条 `[W] 布线失败` + 15 条 ROUTE_STORM 违规全部消失（计数口径：`Get-EconLogSummary`）。复盘 09 把 `noteRouteFail` 移出限频闸门后重跑同局，仍是 4 条 `[W] 布线失败`、0 违规。终局核心 `silicon=9`、压机 `graphite=2`（压机仍有煤输入，output 几何无解属票 10 优化范围，退避已是稳定行为）。
- [x] `test-ai.ps1` 全绿
  - 502 项（AiBrain 425 + NN v2 55 + EconHarness 22）；新增两节：`[出料接通判定（工单 09）] (21 项)`、`[失败退避与告警限频（工单 09）] (21 项)`。`sim-layout.ps1` 27/27 通过；`smoke-econ.ps1` PASS（Passage seed 42 / 600s，钻机 11/4/2/5、带 82、plans 1、deadlock ok=true，基线无回归，无需 `-UpdateBaseline`）。
