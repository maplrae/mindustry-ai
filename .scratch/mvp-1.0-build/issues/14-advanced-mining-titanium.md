# 14: Advanced Mining — Titanium Line (Default Off)

**What to build:** 高级挖矿组件实现钛线能力并复用基础采矿的选点/并线/预算/布线引擎；在 1.0 预设 `full-military` 中默认 `enabled=false`，玩家手动开启时在 130 格内找钛并要求核心石墨 ≥80 与预算满足。

**Blocked by:** 08

**Status:** ready-for-agent

- [ ] 高级挖矿组件代码与管线接口完整实现，复用基础采矿同一套选点/并线逻辑（无独立远矿算法）
- [ ] `full-military` 中默认关闭；手动开启后可在有钛且石墨 ≥80、预算满足时拉钛线
- [ ] 1.0 不做 Lancer/Nova/钛墙等钛用户（保持范围外），组件关闭时不产生任何钛相关计划
- [ ] 纯 Java 或组件级测试覆盖默认关闭与手动开启条件；`test-ai.ps1` 全绿