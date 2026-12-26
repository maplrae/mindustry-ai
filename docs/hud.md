# HUD 面板

> M0 调试面板与 M1/M3 主面板说明。

[← 返回 README](../README.md)

## M0 调试面板

进入任意存档/自定义地图后，右上角会出现 **AI 调试** 按钮：

1. **代打：自主作战 + 辅助建造** — 玩家单位不再跟随鼠标：优先帮你施工排队的建筑（还会把计划同步给 AI 工程兵），附近有敌人时靠近到射程内自动开火，没有敌人时回核心驻守；按 WASD 或鼠标开火立即交还控制。
2. **生成友军 Dagger** — 生成一个跟随玩家、自动攻击的友军单位。
3. **生成敌军 Dagger** — 在鼠标位置生成 Crux 敌军单位。
4. **Crux RTS AI：只读状态** — 查看 Crux 队伍当前的原版规则；本 mod 接管的队伍固定关闭 rtsAi/buildAi/aiCoreSpawn（工单 02），调试面板不再提供打开原版 RTS/核心刷兵的开关。
5. **测试真实建造** — 生成一个 Poly 工程单位，在玩家附近添加一个铜墙建造计划，验证材料扣除与施工流程。
6. **测试工厂生产** — 在玩家附近放置供电、地面工厂和材料，设置生产计划，验证出兵链路（调试用途，会临时放置建筑）。

> M0 面板只用于验证底层 API，不是最终玩法。

---

## M1/M3 主面板（已实现）

- 五角色开关：敌人 / 双方托管 / 队友 / 代打 / 辅助。
- **游戏速度**：主面板“游戏速度”按钮按 1x → 2x → 4x → 8x 循环，只放大每帧推进的游戏时间，不改变建造和战斗规则。
- AI 队伍选择：默认 Crux，可切换 Malis 等。
- **内置对称测试图（一键开局）**：确认后结束当前游戏，生成点对称测试图并自动开启敌人 AI；双方各两个核心区、中央争议矿区，AI 不享受无限资源。
- 状态区：核心资源、单位数、工程单位数、建造队列、当前建造阶段、附近威胁、军队数量和状态。
- 辅助角色开启后，左上角显示精简状态条。
- “远程多人开 AI”实验性开关：默认关闭，设置会保存到 Mindustry 的 `settings.json`。
- 保留 M0 调试入口。

---

## 指挥页与聊天指令（0.4.29 起，0.6.1 扩充）

- **主面板（0.6.3 起）**：顶部四个页签“角色 / 指挥 / LLM / 设置”，每页只显示本页按钮；内容区固定高度并可滚动，不会把窗口撑出屏幕。
- **角色页**：五角色开关、切换 AI 队伍、内置对称测试图、状态摘要。
- **指挥页**：编队 1–4、四种姿态、队形（横线/楔形/纵队/无）、集结/进攻/防守/跟随/移动/采矿/维修/取消；快捷键 `1–4` 选编队。
- **LLM 页**：开关、endpoint/model/key 设置（也可用环境变量 `MINDUSTRY_AI_LLM_KEY`）、自动建议开关、采纳/拒绝按钮。
- **动作指令**：`/ai attack|defend|follow|mine|repair|rally|retreat|cancel|status`，`/ai stance <激进|均衡|保守|经济>`，`/ai formation <横线|楔形|纵队|无>`，均有中文别名。
- **配置指令**（完整表见 [player-parity.md](player-parity.md)）：`/ai build on|off`、`/ai attack on|off`、`/ai expand on|off`、`/ai miners N`、`/ai army N`、`/ai builders N`、`/ai mode output|efficiency`、`/ai preset <economy-only|industrial|full-military|legacy-0.6>`、`/ai component <id> on|off`、`/ai nn on|off`（也接受中文键与 `开|关`）。
- **LLM 对话**：`/llm 自然语言`、`/llm history`、`/llm reject`、`/llm reset`。

> 0.6.4 起曾为纯挖矿阶段（军队/防御暂停）。票 06 起改为运行时预设：设置页可切换 `economy-only` / `industrial` / `full-military` / `legacy-0.6`，逐个开关 7 个建造组件，并在状态行显示预设；命令见 [player-parity.md](player-parity.md)（命令清单的唯一事实来源）。

完整的能做什么/不能做什么见 [player-parity.md](player-parity.md)。

---

