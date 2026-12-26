# 08: Mining Component Wired Into Pipeline

**What to build:** 基础采矿组件接入新调度器：废除全局 `plans` 非空即 return 硬闸，按 `miningNeed` 缺口和 130 格内可达矿触发四矿钻机；普通平行矿线/远端矿完全复用同一选点、并线、预算和回本逻辑。

**Blocked by:** 01, 05, 06, 07

**Status:** done

- [x] 基础采矿组件通过新调度器驱动建造，`team.data().plans` 非空不再整轮阻止其它组件申请下一批机会：`EconomyComponent.update` 改三态（`BuildState`），`EconomyModules.update` 用 `FocusBatch.mayQueue` 逐组件裁决；`SimpleBrain.updateActive` 删掉全局 `plans` 硬闸，组件内部的 `plans.isEmpty()` 前置检查也一并删除
- [x] 四矿钻机按 `miningNeed` 缺口在 130 格内逐级放宽搜索部署，远端矿复用同一候选评分/`joinBelt` 并线/预算/回本判断，无远矿特设双轨参数：`mineField` 的 30→60→90→130 逐级放宽不变；旧 `mineDistant` 双轨已删除（唯一调用点阶段 18 自票 07 起被适配器跳过）
- [x] 钻机升级（气动）、主干吞吐上限、并入点上限等既有正确行为保留：`maybeUpgradeDrills`、`BeltFlow.drillsPerLane`、`BELT_JOIN_DRILLS`/`BELT_JOIN_MAX` 均未改动
- [x] 冷启动不在单批中排过多传送带抽干核心铜（受焦点批次与 30 铜底线约束）：`FocusBatch.FOCUS_MAX_BATCH_PLANS`(6) 按**建筑数**限制单批规模，超限整批回滚（`Actuator.remove` 同步清传送带台账）；矿线预算口径按 spec:109——基础采矿是收入来源不受 30 底线强制约束（票面原 wording 与 spec:109 冲突，按规则 6 spec 优先），只要求整条线一次买得起；非基础采矿组件的 30 底线 + heldCu 扣减仍由票 10/11 接到加工/电力组件（现只有旧阶段适配器在用）
- [x] 无头经济单局可观察到四矿钻机按缺口稳定部署；`test-ai.ps1` 全绿：新增无头采样字段 `focus=owner:remaining/total`（无头局实测 `focus=mining:1/32`）；`AiBrainTest` 分节计数行 `[焦点批次派发闸门（工单 08）] (39 项)`（复盘 08 起每节用例数直接可抄）；无头 Passage 种子 42 与票 07 基线同档（10 台钻机 cu=4/pb=2/coal=4，sand 10 分钟时为 0、约 24 游戏分钟齐备；`ORE_STARVED sand` 死锁违规基线同样存在，属票 15 矩阵），无回归——回归防护见 `smoke-econ.ps1` + `docs/baseline-econ.md`