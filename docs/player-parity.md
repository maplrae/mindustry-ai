# AI 能做什么、不能做什么

> 对齐参考项目的 PLAYER-PARITY 思路：明确 AI 与人类玩家的能力边界，避免把“AI 很强”误解成“AI 什么都能做”。

> 0.6.4 临时状态已由票 06 运行时化：建造行为由 `ModSettings.buildPreset()` / `buildComponentEnabled()` 决定（默认 `full-military`），不再有编译期常量开关；AI 只做采矿、冶炼、电力与物流的纯经济档是 `economy-only` 预设。

[← 返回 README](../README.md)

## 能力对照

| 维度 | AI 能做 | AI 不能做 |
| --- | --- | --- |
| 建造 | 通过 `TeamData.plans` 下单，由真实工程单位施工、真实扣材料 | 瞬间完成、免费放置、跳过建造时间、免费生成工程单位（只用场上现有的工程单位，不足就等核心原生补充或真实工厂生产） |
| 拆除 | 取消尚未开工的计划（`Actuator.remove`） | 拆除已经建成的建筑 |
| 采矿 | 在矿脉上铺钻机、按物品分流、机械钻机原地升级气动 | 凭空产出资源、直接把核心物品送进工厂 |
| 物流 | 传送带、路由器、交叉器、桥带，单物品产线 | 混装两种物品、穿过异类产出面 |
| 电力 | 电力节点、太阳能、蒸汽发电机、水泵、电池、前线电网 | 无线供电、超过真实发电量供电 |
| 军队 | 集结/防守/进攻、撤退低血单位、T1→T2 真实升级 | 免费生成战斗单位、让单位瞬移、操纵敌方单位 |
| 原版 AI | 接管队伍强制 `rtsAi=false, buildAi=false, aiCoreSpawn=false`（工单 02；`VanillaAiRules` 快照恢复） | 用原版 RTS/核心刷兵/原版建造 AI 代劳（`prebuildAi` 实验开关不在工单 02 三项内，已知边界） |
| 指挥 | `/ai` 动作与配置、编队 1–4、姿态、队形、HUD 指挥页 | 覆盖人类玩家的明确指令（人类优先） |
| LLM | 把自然语言转成一条高层意图（进攻/防守/跟随…） | 输出建造/拆除动作、直接改单位状态、阻塞主循环 |
| 观察 | 队伍快照、威胁统计、资源与阶段、WorldView 特征 | 读取迷雾中的敌方隐藏信息 |
| 角色 | 敌人、双方托管、队友、代打、辅助 | 仅远程客户端联机时接管他人服务器 |

## 建造顺序（真实资源）

1. 核心附近矿线（铜、铅）→ 石墨压机 → 硅熔炉（沙 + 煤）→ 窑炉（沙 + 铅）。
2. 电力（节点、太阳能、蒸汽发电机 + 水泵）→ 电池 → 前线电网。
3. 地面/空军工厂 → 双管炮、散射炮、Lancer、电弧炮 → 前线防御墙。
4. 分矿与钛线 → T2 重构器（硅 + 石墨）升级 T1 单位。
5. 维护期：用通用模块库补太阳能、维修器、被拆的防御。

阶段表名与组件归属见 `src/mindustryai/schedule/StageGates.java`（`NAMES` + `componentFor`，单一事实来源）。工单 07 起旧阶段表由 `ai/LegacyStageAdapter` 以最末位组件身份运行：跳过旧分矿阶段 18/20/28/29（工单 08）、旧加工阶段 30~34（工单 10）与 24 个军事阶段、受严格预算与 30 铜底线约束（不享受“铜在涨放宽”），只有前序组件（挖矿/加工/发电/窑炉）本轮都 IDLE 时才推进——新组件管线与旧阶段表互不双轨抢料。钻机选点会先给半径内所有可用位置打分（覆盖矿数 − 压住其它矿 − 连接距离），再逐个尝试接带；线路也会尽量绕开钛/铜等其它矿脉。

## 行为开关

| 命令 | 作用 | 默认 |
| --- | --- | --- |
| `/ai build on\|off` | 是否继续推进建造阶段 | on |
| `/ai attack on\|off` | 自动决策是否可以进攻（改为防守） | on |
| `/ai expand on\|off` | 是否允许从集结主动转进攻 | on |
| `/ai miners N` | 铜/铅/煤/沙的目标钻机数，0 = 阶段表默认 | 0 |
| `/ai army N` | 发起进攻的最少兵力（不低于 6），0 = 默认 | 0 |
| `/ai builders N` | 工程单位并发数，0 = 难度默认（**MVP 1.0 已知缺口**：票 01 移除免费 Poly 后该设置暂不影响施工池，等 `Actuator` 施工池接线工单） | 0 |
| `/ai mode output\|efficiency` | 钻机选点：产量优先 / 材料效率（至少盖住一半矿、更偏向就近） | output |
| `/ai preset <name>` | 切换建造预设：`economy-only` / `industrial` / `full-military` / `legacy-0.6`（迁移期对照档，Contract 删除）；切换即重写全部组件开关并持久化 | full-military |
| `/ai component <id> on\|off` | 单独开关一个建造组件（id 或中文名：mining/processing/power/advanced-processing/unit-factory/defense/advanced-mining） | 预设默认 |

**预设档位**：`economy-only`（基础采矿+基础加工+电力+高级加工）、`industrial`（+防御维修）、`full-military`（1.0 默认：再加单位工厂；高级挖矿默认关）、`legacy-0.6`（迁移期 A/B 对照：只跑最末位的旧阶段适配器，票 24 删除）。关闭单个组件时管线跳过它（等同返回 IDLE，旧阶段适配器按 `StageGates` 阶段→组件映射跳过对应阶段，不卡在禁用阶段等铜）继续跑其余组件；`/ai build off` 仍是建造急停。

开关只约束 AI 的自动决策；玩家/LLM 的明确指令仍然优先。

## 参考项目与取舍

| 项目 | 借鉴 | 状态 |
| --- | --- | --- |
| [mindustry-ai-player](https://github.com/DonatoDiaz/mindustry-ai-player) | 策略文件注入 prompt、`miners/army/builders/build/attack/expand` 命令集 | 0.6.1 已实现 |
| [mindustry-agent](https://github.com/ikuntar/mindustry-agent) | PLAYER-PARITY 能力边界文档 | 0.6.1 已实现（本文） |
| [Mindustry-Autobuild](https://github.com/Parallelopiped/Mindustry-Autobuild) | 钻机位置评分（矿数 − 压矿 − 距离）、矿脉保护、产量/材料效率两种目标 | 0.6.2 已实现评分选点、绕矿与 `/ai mode`；混合钻机填隙、水增益、蓝图预览未采纳 |
| [yamakajump/mindustry-ai](https://github.com/yamakajump/mindustry-ai) | 蓝图书/模块评分 | 部分：`freebuild/ModuleLibrary` 已有模块库 |

## 不打算做

- 不做免费资源、瞬间建造、全图视野。
- 不让 LLM 直接控制单位或进实时控制环。
- 不在游戏主循环里训练网络。
- 不为了胜率修改游戏规则或单位数值。
