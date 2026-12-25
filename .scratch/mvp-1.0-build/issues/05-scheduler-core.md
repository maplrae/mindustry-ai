# 05: Build Component Scheduler Core (Pure-Java)

**What to build:** 一套不依赖游戏实体的纯 Java 建造调度与预算裁决内核：三态返回契约、焦点批次护栏、30 铜预留底线、静态/动态优先级规则、85%/95% 电力滞回状态机，并在 `test-ai.ps1` 离线测试中可验证。

**Blocked by:** None (can start immediately)

**Status:** done

- [x] 三态返回枚举 `QUEUED / BUSY / IDLE` 定义并覆盖语义边界测试（`schedule/BuildState.java`；联用测试：焦点组件施工时上报 BUSY、未放行组件 IDLE 让位、排上新批次即 QUEUED 场景由调用方驱动）
- [x] 焦点批次状态机（`schedule/FocusBatch.java`）：剩余计划数 ≤6（`FOCUS_MAX_PLANS`）或完成度 ≥70%（`FOCUS_DONE_RATIO`）前阻止其他组件另开新批次；焦点组件自身 `ownerMayContinue` 不受限；剩余 ≤6 零散收尾时紧急组件 `isUrgent` 插队；非焦点放行后开批转移焦点；`onCleared` 复位
- [x] 预算校验器（`schedule/CopperBudget.java`）：核心铜预留底线 ≥30（扣除本批铜耗与 `heldCu`）；"铜在涨放宽到 3/4"仅 CORE_CHAIN 白名单（基础加工/电力）与紧急 DEFENSE 可用；FACTORY/ADVANCED/ADVANCED_MINING 全额 + 30 安全垫；MINING 只须买得起
- [x] 静态优先级排序（`schedule/ComponentPriority.java`：采矿 → 加工/电力同级组 → 防御 → 工厂 → 高级加工 → 高级挖矿）与动态提升（威胁/保底防线时 DEFENSE 升全管线最高；低电时 POWER 升同级组首位——先于加工、与采矿并列轮转）
- [x] 电力滞回状态机（`schedule/PowerHysteresis.java`）：连续 <85% 触发；≥95% 保持满 1800 tick（30 游戏秒）解除；85~95% 之间重计保持时长；一次性喂满保持时长也可解除
- [x] 纯 Java 离线测试覆盖上述所有分支（`AiBrainTest.testSchedulerCore` 26 项），`test-ai.ps1` 全绿且用例总数 253 + 55 + 13 = 321 ≥ 228