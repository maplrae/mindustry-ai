# 通往 1.0 MVP 的路线图（已完成）

Label: wayfinder:map
Map status: completed（10/10 决策票据已解决，`Not yet specified` 已清空，定稿规格已交付）

## Destination

锁定 1.0.0 MVP 的验收定义与可执行路线图：五种角色（AI 敌人、双方托管、AI 队友、AI 代打、AI 辅助）在常规官方地图上、花真实材料并用真实工程单位施工的前提下完整打完一局；产出一份可直接交给实施会话的 1.0 路线规格文档，此后地图上不再有悬而未决的决策。

## Notes

- 领域：Mindustry v8（build 160.8）桌面端 Java mod；项目约定见 `AGENTS.md`，角色与路线背景见 `README.md`、`docs/roadmap.md`、`docs/player-parity.md`、`docs/limitations.md`。
- 术语以仓库根目录 `GLOSSARY.md` 为准；所有会话处理票据时遵守 `grilling` / `domain-modeling` 约定（先事实后决策，不与已有定义冲突）。
- Issue tracker：本地 Markdown tracker（见 `C:\Users\Admin\.dsh\skills\setup-matt-pocock-skills\issue-tracker-local.md`）。地图在 `.scratch/mvp-1.0/map.md`，子票据在 `.scratch/mvp-1.0/issues/NN-<slug>.md`。状态用 `Status:`（open / claimed / resolved），类型用 `Type:`，阻塞用 `Blocked by:`。
- **本地图只做规划与决策，不实施正式功能代码**（研究票据采集事实可写调研脚本/报告到 `.scratch/` 下，不修改 `src/` 正式逻辑）。
- **测试权限（最新）**：用户已明确解除“暂时不要测试”禁令（“可以测试”），**允许运行无头/离线测试**（离线脚本、`test-ai.ps1`、`sim-*` 以及后台无头 `server-release.jar` 多进程测试，独立临时目录与独立非默认端口）；**仍绝不启动任何图形客户端窗口**（任何图形窗口冒烟测试必须单独征得用户当场许可）。注意工作区已有未提交修改（含 `dist/mindustry-ai-0.6.12-desktop.jar` 与多个 `src/` 文件），不要擅自 checkout、reset、clean 或覆盖这些修改。
- 已确认的顶层设计约束（用户在 Q1–Q10 拍板，作为后续票据的前提，不再重复投票）：
  - **1.0 主验收线（Q4）**：① AI 敌人能在常规官方地图独立完整打一局（挖矿→军工出兵→攻防）；② 双方托管稳定对局且互不串指令。队友/代打/辅助复用同一内核，用模拟指令 + 自动化场景测试验收（不要求真人陪玩），外加一份人工冒烟清单。
  - **组件管线方向（Q6）**：收敛成一套组件化建造管线，军工拆成受预算与前置条件约束的组件；旧 61 阶段表逐步退役或仅作兜底，不简单地把 `MINING_ONLY=false`、`MILITARY_ENABLED=true` 一开了之。
  - **NN 定位（Q7）**：默认关闭的可选增强，只做宏观决策（建造类型、军队姿态、目标选择、布局策略），微观寻路/开火交给原生 CommandAI + 规则；上线门槛是真实游戏/服务器评测不弱于规则基线、低置信/异常 100% 回退且不卡主循环（离线 98% 不算数）。主训练路径仍是规则教师 BC + DAgger + 自博弈，人类录制作补充数据源。
  - **LLM 定位（Q8）**：默认关闭的高层可选参谋，不进实时控制环，不绕过 OrderBus/Actuator；1.0 验收用本地 mock OpenAI 兼容服务做端到端测试（正常 JSON、超时、非法 JSON、乱指令均回退规则），真实 API 联调可选、不阻塞 1.0。

## 当前规格（已定稿）

- [spec.md](spec.md)（Label: `ready-for-agent`，`Status: final`）：1.0.0 MVP 最终定稿规格。已合并全部 10 张决策票据的结论（含 7 建造组件、三态契约、军工与优先级、经济矩阵、NN 仅 army 头与 36 局门禁、五角色无头验收矩阵、`0.7.x → 0.8.x → 0.9.x → 1.0.0` 里程碑切分、串并行编排、回退安全网、人工冒烟与文档/发布包清单）。本地图已走完，后续按 `ask-matt` 主流程**在同一会话内紧接执行 `/to-tickets`**（拆分实施票时另放实施目录，不覆盖 `.scratch/mvp-1.0/issues/` 的决策票据；宽重构按 expand–contract 切片），实施票再逐个走 `/implement`。

## Decisions so far

<!-- the index: one line per closed ticket, enough to judge relevance, then zoom the link for the detail the ticket holds -->

- [1.0 里程碑切分与路线规格定稿](issues/10-milestones-and-spec.md)：跳过 `0.6.13`，走 `0.7.x`（公平地基+三态管线+纯经济 15/15）→ `0.8.x`（军工闭环+规则攻防+角色缺陷修正+Contract 删旧 61 表）→ `0.9.x`（双方托管 6 局隔离+LLM mock 端到端+NN 36 局门禁）→ `1.0.0`（15 局 1x 全过+主验收全复跑+文档/发布包）四个里程碑；主干严格串行、LLM/NN 纯 Java/独立测试驱动三类支线可并行；`test-ai.ps1` 228 项只增不减；定稿 `.scratch/mvp-1.0/spec.md` 完成并清空全部迷雾。

- [五角色自动验收场景与双方托管隔离方案](issues/09-five-role-acceptance.md)：先修 3 处现状缺陷（本 mod 队伍强关原版 rtsAi/buildAi/aiCoreSpawn、双方托管移除自动 tryDuelPilot 抢玩家单位、队友 MINE/REPAIR 分开真响应且队友与代打去掉免费 Poly）；AI 敌人对原版靶子 6 局≥4 胜且 6/6 有真实交战+经济闭环 + 镜像自搏 3 局双队闭环；双方托管 5 条隔离不变量 6 局全过（SimpleBrain 游离静态与 OrderExecutor 缓存按队化）；队友/代打/辅助 T1–T5 无头场景全过；仅 5 条界面/手感项留给用户人工勾选清单（AI 绝不自动开窗口）。

- [NN v2 在 1.0 的职责边界与准入门禁](issues/08-nn-1-0-role-gate.md)：1.0 只开放 `army` 头给 `ArmyCommander`（受票 07 ≥8 兵力/核心未受击/血量≥60% 硬下限保护，RETREAT 独立休整映射），其余 build/target/layout 头运行时完全不用且 `PolicyGate` 改为按启用头门控+掩码内归一化防连坐；`NnWorldView` 统一归一化分母、二值位不做跳变、按队隔离 `PolicyGate.State`、不默认加载 `nn-v2-human.bin`、无文件不自动预训练弱克隆；准入需无头镜像对局 36 局胜率≥45%、回退率落在 [5%,60%]、推理均值<0.2ms/P99<1ms、0 崩溃与严重行为异常。

- [1.0 经济合格线与验收矩阵](issues/04-acceptance-matrix.md)：核心集 Passage/Maze/Fork/Fortress/Triad × 种子 42/7/2026 共 15 局，按 `state.tick` 跑满 30 游戏分钟；定死钻机/库存/供电/累计硅石墨门槛与 5 条死锁一票否决线，要求 15/15 通过（含发布前一轮 1x 施工速度）+ Canyon 降级专项 1/1；只准后台无头服务器多进程跑，绝不启动窗口。（注：钻机齐备窗口后经票 05 联动调整为第 10 分钟。）
- [军工恢复范围与资源/电力优先级](issues/07-military-scope-priority.md)：1.0 军工收敛为地面工厂产 Dagger（上限 2 台）+ 双管/散射炮（纳入供铅线）/维修器；不做空军厂、T2、电弧炮、Lancer、墙群、水蒸汽链与主动备用核心扩张；钛线组件实现但默认关，高级加工只保留 1 座玻璃窑炉，电力靠燃烧机扩容（上限 8 台）+ 电池（≤4 块）。静态优先级：基础采矿 → 基础加工与电力同级组（缺电时电力组内最前）→ 防御维修（高于单位工厂）→ 单位工厂 → 高级加工 → 高级挖矿；威胁或保底防线触发时防御维修动态最高优先；85%/95% 供电率滞回保护；出击兵力默认 ≥8、集结重整阈值与 `ArmyTactics` 规则基线定死（旧 16 维 `WorldModel` 默认不干预）。
- [远矿与长途共享主干是否进 1.0 及其方案](issues/06-far-ore-long-haul.md)：>130 格远矿前哨、共享长途主干专线规划、跨水/崖远矿桥带网均划出 1.0；四矿搜索半径维持 30→60→90→130 逐级放宽，远端挖矿**完全复用基础采矿组件同一套选点/并线/预算/回本逻辑**（不搞远矿特设双轨）；跳过并最终删除旧 `mineDistant` 与阶段 18/20/28/29，普通平行矿线按 `miningNeed` 缺口触发（此答案同时覆盖票 07 移交问题 4）。
- [统一组件化建造管线与旧阶段表处置](issues/05-unified-build-pipeline.md)：锁定 7 个正式建造组件（基础采矿含普通平行矿线、基础加工含双压机双熔炉、电力含电池、高级加工含玻璃窑炉、单位工厂、防御维修、高级挖矿含钛）；三态契约（QUEUED/BUSY/IDLE）+ 焦点批次 + 30 铜预留底线替代全局队列硬闸；旧阶段表走 expand–contract 退役，开关运行时化并与军队指挥门控解耦；废除免费 `poly.spawn`，工程单位只用核心原生+真实生产，冷启动四矿齐备窗口同步改为 10 分钟。详见票据与 [ADR 0001](../docs/adr/0001-build-component-pipeline-and-fair-builders.md)。

- [代表性官方地图的经济地形与瓶颈事实调研](issues/01-economic-map-facts.md)：Passage/Maze/Fork/Fortress 130 格内四矿都不缺，瓶颈在冷启动铺线抽干铜（四图均出现过铜 0）和工厂出料几何（Maze 压机满仓石墨送不出且每秒重试布线失败、石墨恒 0）；Passage/Fork/Fortress 600s 已稳定产出石墨/硅且无队列卡死。详见 [完整报告](research/01-economic-map-facts.md)。
- [旧阶段表与经济组件重叠/军工依赖清单调研](issues/02-stage-table-inventory.md)：61 阶段中 24 个被 `isMilitaryStage()` 跳过且与非组件阶段（电力扩容/水电/电池/钛线/第二熔炉/分矿等）边界交错；四组件只覆盖部分前期阶段且发电封顶 2/s；军工链普遍是“裸放置 + 分离供料”且缺统一接电，`MILITARY_ENABLED` 还同时门控着军队指挥/代打/RTS。详见 [完整报告](research/02-stage-table-inventory.md)。
- [真实环境 NN 评测通道与 NN 游戏内实际接入度调研](issues/03-nn-real-eval-feasibility.md)：游戏内仅 `army` 头接 `ArmyCommander` 且当前编译常量下一次都不执行；build/target/layout 头只通过 PolicyGate 连坐否决 army 头；38 维特征训练/游戏归一化差 6~16.7 倍；`NnPolicy` 全局静态 `PolicyGate.State` 跨队共享；专用服务器可评测但需扩展测试入口与按队隔离门控。详见 [完整报告](research/03-nn-real-eval-feasibility.md)。

## Not yet specified

（空——全部迷雾均已清晰成票并全部关闭，地图到达终点。）

## Out of scope

- **NN 直接做微观控制**：不让 NN 改单位坐标、寻路或开火，不做集火/拉扯微操（用户 Q7 已定）。
- **LLM 直接建造/拆除建筑或进入实时控制环**：1.0 不开放 LLM 直接放置/拆除权限，也不把 LLM 放进主循环（用户 Q8 已定）。
- **非公平取胜手段**：免费资源、瞬间完成建筑、跳过施工时间、读取战争迷雾外敌方信息、篡改单位数值（项目一贯原则）。
- **远程多人服务器客户端 AI 注入**：`allowRemoteClients` 实验开关在 1.0 不转正，AI 仍只在单机/本地主机生效。
- **未经许可的图形客户端自动冒烟**：任何会话不得未经用户当场同意启动游戏窗口。
- **用图形客户端窗口做经济/对局验收**：1.0 经济验收与服务器对局评测一律在后台无头服务器运行（用户 Q5 强调“不要启动窗口”），不把图形客户端测试作为自动化验收手段。
- **票 03 调研发现的 NN 模拟器与游戏特征校准工作本身的独立决策票**：票 08「NN v2 在 1.0 的职责边界与准入门禁」已直接涵盖“开放哪些头、统一特征口径、门禁阈值”，不再单开一张“校准深度”票；校准工作量大小只作为票 08 决策的参考材料。
- **正式玩法中免费生成工程/战斗单位（`UnitType.spawn` 白送）**：1.0 任何非 debug 正式路径一律禁止用 `Actuator.ensureBuilders` 之类方法凭空 spawn `Poly` 或其他单位（用户票 05 Q5 拍板）；补充工程单位只能走核心原生重生机制或真实建造并通电供料的工厂/重构生产。
- **1.0 不做的高级军工与水电/扩张支线**（票「军工恢复范围与资源/电力优先级」用户拍板）：空军工厂（airFactory）、T2 重构器（additiveReconstructor）、电弧炮（arc，不对空且 3.3 电/台）、Lancer（6 电+30 钛）、大规模前线防御墙群、抽水泵+蒸汽发电机+水管链、主动备用核心扩张。以上均留作 1.x 方向（票 05 组件架构预留接口，未来可开启）。
- **NN v2 在 1.0 不开放的其余三头接入与网络扩容（票 08 用户确认）**：将 NN v2 的 `build` 头接入真实建造/组件管线、`target` 头接入目标选择、`layout` 头接入真实布线，均留到 1.x；1.0 不扩 38 维特征、不增加动作头/动作类别拓扑，也不把只微调了 `build` 头的 `nn-v2-human.bin` 作为自动默认权重。（注：NN 微观控制早已在 Out of scope，永久不做。）
- **>130 格远矿前哨、共享长途主干专线规划器、跨悬崖/深水远矿桥带网络**：1.0 不做（票「远矿与长途共享主干是否进 1.0 及其方案」用户拍板 `all yes`）。1.0 四矿搜索半径上限维持 130 格，远端挖矿完全复用基础采矿组件同一套逻辑；这三项留作 1.x 扩展方向。**【用户补充注明，适用 1.x】：1.x 若做“>130 格远矿前哨”，挖矿逻辑同样复用「基础采矿」组件（同一套选点/并线/预算/回本逻辑），只是搜索半径扩展超过 130 格并在远端组织矿点前哨；1.0 仍不实现。**
