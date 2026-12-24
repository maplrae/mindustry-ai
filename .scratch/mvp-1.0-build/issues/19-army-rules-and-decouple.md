# 19: ArmyCommander Rule Baseline and Gating Decouple

**What to build:** `ArmyCommander` 运行改由角色分配与玩家行为开关（`/ai attack` 等）决定，不再被军工建造开关一刀切关闭；自动决策以 `ArmyTactics` 规则 + 票 07 明确数值为准（旧 `WorldModel` 默认不干预）。

**Blocked by:** 06

**Status:** ready-for-agent

- [ ] `ArmyCommander`/`OrderExecutor`/代打/队友的运行由角色与 `/ai` 行为开关决定，不再依赖 `MILITARY_ENABLED` 建造开关
- [ ] 自动决策基线：需要 `enemyCore != null`、核心最近 5 秒未挨打、平均血量 ≥60%、战斗单位数 ≥ `max(8, targetArmy())` 才 `ATTACK`；未达门槛 `GATHER` 集结；进攻中存活 <4 台退回 `GATHER`/`DEFEND` 重整
- [ ] 防守回防：核心最近 5 秒挨打或 `THREAT_RADIUS`（1100px）内 ≥2 敌单位立即切 `DEFEND`；平均血量 <35% 且敌人数 ≥ 己方人数时撤回核心维修器范围休整
- [ ] 旧 16 维 `WorldModel` 默认不参与姿态决策（可配置实验性开启，默认关闭）；玩家 `OrderBus` 非 AI 来源指令仍最高优先并可覆盖自动决策
- [ ] 纯 Java/规则测试覆盖各状态切换阈值；`test-ai.ps1` 全绿