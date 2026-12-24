# 26: Duel-Mode Isolation Acceptance

**What to build:** 无头驱动器跑双方托管 6 局验收：两队均为本 mod AI，检查 5 条隔离不变量、两队经济军工闭环、取消重挂缓存清理，暴露问题修复到 6/6 通过。

**Blocked by:** 16, 17, 18, 19, 20, 24

**Status:** ready-for-agent

- [ ] 3 图（含对称种子图）× 2 种子 = 6 局，每局 30 游戏分钟（108,000 tick）；至少 1 局在第 5 游戏分钟插入“取消指令 + 状态重挂/读档模拟”验证缓存清理
- [ ] 5 条隔离不变量每次采样自动断言、0 违例：① 指令不交叉（A 指令不出现在 B 的 `OrderBus.current` / 取消 A 不影响 B）；② 计划不跨队（B 的 plans 不混 A 请求，A builder 不执行 B 计划）；③ 编队不混编（`SquadManager` 中单位 team 与编队队伍一致）；④ 军队/门控状态独立（`ArmyCommander` 与 `PolicyGate.State` 计数不受对方 reset 影响）；⑤ 日志按队可区分（`JsonlLog` 带正确 `team` 字段）
- [ ] 两队各自完成四矿钻机齐备、地面工厂投产并产兵闭环，无死锁，0 崩溃 0 异常
- [ ] 双方托管不自动抢玩家单位（`tryDuelPilot` 已移除）；本 mod 队伍原版 AI/刷兵全关、无免费 Poly
- [ ] 报告归档，6/6 通过