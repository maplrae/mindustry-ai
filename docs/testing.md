# 测试计划

> 离线测试、模拟、游戏内冒烟检查清单。

[← 返回 README](../README.md)

## 测试计划

按版本测试，避免一次改太多：

1. **0.1.0**：跑完 M0 六个面板测试，确认底层 API 正常。
2. **0.2.0**：进入地图，开“敌人”角色，观察是否自动下单钻机和传送带，材料是否真实扣除。
3. **0.2.x**：测试队友、代打、HUD 状态和日志文件。
4. **0.3.0**：测试电网、冶炼、工厂、防御。
5. **0.4.0**：主面板点“内置对称测试图”，确认地图生成、自动开 AI、双方核心和中央矿区正常；观察分矿、维修器、军队集结/进攻/防守、核心被拆后的重建。
6. **0.4.2**：重点确认地面工厂有铅/硅输入并持续出兵、维修器有电、切换 AI 队伍后旧队伍停止行动。
7. **0.4.3**：先跑 `.\test-ai.ps1` 确认离线逻辑全绿；进游戏后观察军队状态日志里的决策来源是否为“神经网络”，以及反复进攻/防守切换是否减少。
8. **0.4.4**：观察电力扩容后是否建满 6 台发电机；空军工厂是否出兵、T2 重构器是否收到硅/石墨并把 Dagger/Flare 升级为 Mace/Horizon；电弧炮是否有电开火；维护模式能否补建被拆的空军工厂、重构器和电弧炮。
9. **0.4.5**：先跑 `.\test-ai.ps1` 确认 42 项全绿；进游戏观察第二条铜/铅/石墨/硅线是否真实建成、玻璃窑炉和水泵/蒸汽发电机是否接上、电池是否储电、前推电网和 6 台电弧炮是否通电开火、钛矿线是否用气动钻机；开启代打确认它会自主作战、帮建排队的建筑、不再跟随鼠标，且按 WASD 能立即交还控制。
10. **0.4.6**：先跑 `.\test-ai.ps1` 确认 51 项全绿；再跑 `.\sim-ai.ps1` 看 600 秒局势建造/军队/代打模拟是否 19 项全过；进游戏观察 4 台双管炮是否建成并接上铜弹药、是否会在核心被打时开火还击；第二地面/空军工厂是否各自出兵、铜/铅/煤/沙钻头数量是否增加、铜/铅是否补上气动钻机、第二台 T2 重构器是否接上硅/石墨；故意让敌人打到核心，确认 AI 会补双管/散射炮（面板“局势”应显示对应项）；开启辅助角色确认玩家队伍有 Poly 工程兵帮建；开启代打确认被打时会先还击，附近友军够多时会带兵向敌方核心推进。
11. **0.4.7**：先跑 `.\analyze-recordings.ps1` 复核录制/存档解析结论；再跑 `.\test-ai.ps1` 和 `.\sim-ai.ps1` 确认全绿；进游戏开“双方托管”，确认玩家队和敌方队同时开工、面板同时显示两队阶段与军队状态；用“游戏速度”切到 2x/4x 观察建造与出兵节奏；关闭双方托管，确认玩家队停止自动下单、规则恢复、代打状态不再被强制开启。
12. **0.4.8**：跑 `.\test-ai.ps1` 确认留出集准确率 96%、`核心受损 -> 防守` 通过；跑 `.\sim-ai.ps1` 确认军队模拟 5 个采样点置信度、核心状态列与“核心安全时进攻置信度 >= 80%”检查都正常。
13. **0.4.9**：跑 `.\sim-layout.ps1` 检查三个布局场景全部通过；进游戏开新局，观察矿线是否单物品、交叉处是否出现交叉器、传送带是否绕开压机/熔炉的产出面；确认没有传送带混入两种物品。
14. **0.4.10**：跑 `.\sim-layout.ps1` 确认分配器场景通过；进游戏观察多台发电机/炮塔是否共用一个分配器、是否只开了一口矿；确认贴着分配器的设备不再被反复补线。
15. **0.4.11**：跑 `.\sim-layout-ai.ps1` 确认网络成功率 80/80、平均成本低于旧规则；检查“与人类规则一致率”与决策分布是否合理。
16. **0.4.12**：进游戏观察 HUD“布局”字段是否随局势变化（交叉器/绕行/直达），确认网络判断绕行时不再强行放交叉器、绕不过去时会自动回退；日志里检查 `layout-decision` 事件。
17. **0.4.13**：进游戏观察“多钻头”阶段是否在同一轮下单多台、矿线是否单物品、材料是否正常扣除；确认没有因为批量下单把计划队列塞满。
18. **真实数值模拟**：跑 `.\sim-game.ps1`，确认煤/沙/硅的瓶颈与游戏内体感一致；根据结果决定是否给同一矿脉增加到 2~4 台钻头并共用一个分配器。
19. **0.4.14**：进游戏观察煤线/沙线是否一次铺 2~3 台钻头、分配器枢纽周围是否有多条矿线、是否出现矿线堵死或计划队列塞满。
20. **0.4.15**：进游戏观察煤/沙线是否优先出现气动钻机、石墨不足时是否正常退回机械钻机；对比硅产量与 T2 升级速度。
21. **0.4.16**：进游戏确认钻机是否尽量盖满 4 格矿，以及气动/机械钻机的实际产量是否与源码一致。
22. **0.4.17**：进游戏观察机械钻机是否在石墨攒够后被原地换成气动钻机（日志 `drill-upgrade` 事件）、替换期间是否短暂停产、钻速是否提升。
23. **0.4.18**：先跑 `.\test-ai.ps1` 与 `.\sim-ai.ps1` 确认 51 + 26 项全绿；进游戏观察：普通传送带绕不过去时是否出现一对传送带桥（日志 `bridge-link`）、太阳能板是否贴着电力节点建成并在白天供电、Lancer 是否接电开火、前线是否出现中间留门的防御墙（日志 `front-wall`）；在没有水面的地图确认窑炉仍然建造并烧玻璃；确认硅熔炉/工厂/重构器的沙-煤、硅-铅、硅-石墨不会被两条同类料线冒充。
24. **0.4.19**：进游戏确认“AI 面板”“AI 调试”按钮不再压住原版顶部信息、两个按钮仍然对齐，以及打开 AI 面板后按 ESC 能直接关闭（不再需要点关闭按钮）。
25. **0.4.20**：进游戏确认：代打不再追远处敌人、只在核心附近开火；队友会在核心旁补钻机/维修器（日志 `ally-mine` / `ally-repair`）；面板切难度后 AI 建造节奏有变化；HUD 状态行出现“启动/经济/工业/军事/扩张/维持”；物流卡住时出现 `logistics-fallback` 且核心物品没有被直接送进工厂；读档后出现 `controller-reattach` 且 AI 能继续工作；维护期自由建造的太阳能/维修器位置合理。
26. **0.4.21**：跑 `.\sim-maps.ps1` 确认 114 张地图可解析、统计结果稳定；进游戏在缺钛/缺沙的地图上确认 AI 跳过对应阶段（日志 `stage-no-ore`）后仍能继续建别的，不会卡在某一阶段。
27. **0.5.0**：测试 LLM 开关、超时回退、动作校验。
28. **0.6.1**：先跑 `.\test-ai.ps1` 确认 136 项全绿；进游戏在聊天输入 `/ai build off` 确认建造阶段停住、再 `/ai build on` 恢复；`/ai attack off` 后军队不再主动进攻，`/ai army 10` 提高进攻兵力门槛；把打法写进 `%APPDATA%\Mindustry\mindustry-ai\strategy.md`，开启 LLM 后用 `/llm 帮我守住核心` 确认请求体带上了策略内容（可看 `logs/events.jsonl` 的 `llm-order` 事件与 HUD 提示）。
29. **0.6.2**：跑 `.\test-ai.ps1`（145 项）与 `.\sim-layout.ps1`（27 项）确认全绿；进游戏观察新钻机是否优先落在矿最满、离目标更近的位置，铜线/铅线是否绕开钛矿而不是直接压过去；`/ai mode efficiency` 后再开一局，确认钻机只落在至少一半有矿的位置、线路更短；`/ai mode output` 恢复。日志里没有新增报错。
30. **0.6.3**：打开 AI 面板确认只有“角色/指挥/LLM/设置”四个页签，切换页面后窗口高度不再变化、内容可滚动；重开一局让 AI 进入维护期，确认维修器最多 2 台、不会满基地都是；观察重构器是否与陆军/空军工厂隔开至少一格；敌人压到外围工厂时 HUD 威胁数应接近实际单位数，而不是 1~4。
31. **0.6.4**：新开一局（建议关掉敌方波次或沙盒）观察纯挖矿：不应出现工厂/炮塔/重构器/维修器，AI 只铺钻机、传送带、熔炉、压机、电力；铜/铅最终各 4 台、煤/沙各 3 台钻机；石墨够 100 后机械钻逐渐变成气动钻；状态行显示“军队/防御：已暂停”。确认没有因为跳过军工阶段而卡住，阶段能推进到维护期。
32. **0.6.5**：运行 `.\server-test.ps1 -Map Testing_Grounds -Seconds 120`（不启动客户端），确认日志出现 `[aimining]` 采样、钻机数量逐步增加、建造队列最终降到个位数；重点看铜/铅的 core 数量是否在施工结束后转正。进游戏时观察 builder 是否会主动走向远处矿线，而不是只站在核心。
33. **0.6.6**：再跑一次 `.\server-test.ps1 -Map Testing_Grounds -Seconds 120`，确认日志里没有 `[W] ... 放弃计划`、也没有 `plan-abandon` 事件（缺料/赶路的计划不再被拆）；煤、沙的 core 数量应从 0 稳步上涨（修复前全程为 0）；铜长期贴近 0 是正常现象（传送带每格 1 铜）。进游戏时观察：工程单位路过工地不会把正在施工的矿线删掉重排；核心缺料时 builder 会先去做别的能开工的计划，而不是全部守在压机旁边。
34. **0.6.7**：跑 `.\server-test.ps1 -Map Testing_Grounds -Seconds 150 -Dump`：三台 builder 不应再出现 `q=1 -> 同一个坐标`；`drill-backlog` 不应长期出现（出现说明某个钻机的出料口没接上）；结束时应已建成压机（阶段进入“熔炉”）。`-Dump` 打印的传送带坐标可以对着地图核对线路朝向，重点看每条矿线最后一格是否指向核心。进游戏观察：压机/熔炉不会再被铺带子挤掉材料，缺料时 builder 会先去做建筑。
35. **0.6.8**：用 AutoBuild 验证过的官方地图跑差异测试（`-MapFile` 指向 `.tools/Mindustry-git/core/assets/maps/default/`）：
    ```powershell
    .\server-test.ps1 -Map Maze -MapFile ".tools/Mindustry-git/core/assets/maps/default/maze.msav" -Seconds 120
    .\server-test.ps1 -Map Fork -MapFile ".tools/Mindustry-git/core/assets/maps/default/fork.msav" -Seconds 120
    .\server-test.ps1 -Map Fortress -MapFile ".tools/Mindustry-git/core/assets/maps/default/fortress.msav" -Seconds 120
    ```
    确认每种矿在地图上有矿时都能补到钻机（Maze 要有煤、Fork 要有沙）；`drill-backlog` 里不应出现我们造的钻机；`drill-backlog` 里的 `scrap` 钻机是 Fortress 地图自带建筑，可以忽略。注意这些地图的矿是随机生成的，单次数值会有波动，看趋势。
36. **0.6.9**：再跑上面三张图，重点看两件事：一是队列不应被“永远开不了工的计划”占住（`plans` 里长期只有 `pneumatic-drill` 且石墨为 0 就是复现了旧 bug）；二是压机建成后应产出石墨（Maze 实测 150 秒有 7 石墨），`graphite-press` 计划被清掉后应在一轮内重新排上。`drill-backlog` 里持续出现的自家钻机说明该矿线堵了，正常情况下 AI 会换位置补一台。
37. **0.6.10**：跑 `.\test-ai.ps1`，确认 167 项全绿（新增 8 项传送带吞吐/回本）。服务器实测 Maze/Fork 各 150 秒，重点看 `heldCu`：它应该长期是个位数，如果涨到几十、同时核心铜是 0，说明带子被反向复用、铜堆在路上了。另外钻机数量现在按“基准 + 库存修正”，铜库存攒到接近 150 时铜钻会从 4 台往下降，这是预期行为。
38. **0.6.11 经济模块**：`ModSettings.MINING_ONLY = true` 时只跑 `EconomyModules`（挖矿 → 发电 → 加工 → 窑炉），阶段表整套不走，`stage=` 会一直停在“铜矿线”。验收看五点：
    - 四种矿只要有矿就要有钻机（Maze 期望 9~10 台、Fork 10 台）；
    - `plans` 不应长期挂着几十格传送带（一次只排一条线，且只排买得起的线）；
    - `drill-backlog` 里不应出现 10/10 塞满的自家钻机（塞满＝出料口没接出去，或带子成环）；
    - `heldCu` 应该是个位数到十几，涨到几十同时核心铜 0 就是成环/反向复用；
    - 加工/窑炉/发电机必须离核心 ≥3 格（日志里 `规划 graphite-press (x, y)` 的坐标不能贴着核心），并且有 `factory-link` 出料线。
    ```powershell
    .\server-test.ps1 -Map Maze -MapFile ".tools/Mindustry-git/core/assets/maps/default/maze.msav" -Seconds 180
    .\server-test.ps1 -Map Fork -MapFile ".tools/Mindustry-git/core/assets/maps/default/fork.msav" -Seconds 150
    ```
    实测：Fork 150 秒 10 台钻机（铜 4/铅 2/煤 2/沙 2）、铜 107/铅 71/煤 84/沙 79；Maze 180 秒压机建成（出料线 4 格）、石墨 2、熔炉已排。日志里应能看到 `belt-join`（钻机共用主干）、`从主干分线：路由器 … 支线 N 格`（在传送带格上建路由器分线）和 `belt-junction`（传送带经过传送带时在交点换成交叉器）。
39. **0.6.11 组件开关**：三个下游组件各自独立（`PROCESSING_ENABLED` / `POWER_ENABLED` / `KILN_ENABLED`，默认都开）。单独关掉某个后，其余组件应照常工作；关掉发电时窑炉不应开工（没电）。所有下游组件都要等 `MiningComponent.satisfied` 和核心铜预算，所以早期几十秒看不到加工建筑是正常的；如果核心铜一路贴 0 或 `plans` 长期挂着几十格带子，说明有组件插队或线成环。
40. **0.6.11 固定矿脉种子**：Fork/Maze/Fortress 的矿是加载时随机撒的，单局波动大。加 `-Seed N` 固定 `Mathf.rand`，同一张图可以复现同一份矿脉：
    ```powershell
    .\server-test.ps1 -Map Maze -MapFile ".tools/Mindustry-git/core/assets/maps/default/maze.msav" -Seconds 150 -Seed 42
    ```
    启动日志会多出 `固定随机种子 42` 和 `[aimining] ores near130 cu=.. pb=.. coal=.. sand=.. | total ...`。同一张图、同一个种子跑两次，`ores` 行应完全相同；对比改动效果时固定种子跑，判断整体趋势时再换几个种子取平均。Maze 种子 42 可当回归用例（180 秒）：应看到 12 台钻机（铜 4/铅 2/煤 4/沙 2）、四种矿都有产出（沙约 100）、`heldCu` 个位数、压机/发电机/熔炉已建且硅 > 0（约 8）；若铜或沙为 0，先查传送带桥是否盖了已有带子（`bridgePlaceable`）以及成环检测对交叉器步骤的方向（`beltLoops`）；若熔炉有电有沙但硅 0，查煤分线是否走不通（`ProcessingComponent` 的 `COAL_FALLBACK_ROUNDS` 兜底）。
41. **0.6.12 神经网络 v2（模块化，默认关闭）**：跑 `.\test-ai.ps1`，除原有 173 项外应看到 `NN v2 结果：通过 55，失败 0`（特征/掩码/记录/导出/多头网络/权重持久化/行为克隆/门控/DAgger/进化/运行时策略回读/推理延迟/人类录制建造学习）；`.\sim-layout.ps1` 27 项不变；跑 `.\sim-nn.ps1`，应看到训练 + 3 轮 × 5 图 DAgger 后 100 局 `NN 胜 88 / 负 0 / 平 12`、胜率 94.0%、非法动作 0、延迟 ~0.007 ms、结论 PASS；跑 `.\sim-nn-learn.ps1`，应看到 BC 85.0% → DAgger 96.7% → 12×8 代自博弈 96.7%、对手池含 `rule` 与 `snapshot-1..7`、权重保存到 `reports/nn-v2.bin` 且回读 OK、PASS；再跑 `.\sim-nn-learn.ps1 -Resume` 继续训练，应看到评估集 96.7% → 98.3% → 98.3%，100 张评估地图从 94.0%（88/0/12）提升到 98.0%（96/0/4），若某轮变差会保留检查点权重不退化。进游戏时默认 `NN：关闭（规则）`；聊天输入 `/ai nn on` 后 HUD 状态行出现 `NN：brain=nn/rule，回退率 x%`，会优先加载数据目录 `mindustry-ai/nn-v2-human.bin`（人类微调权重），没有则加载 `mindustry-ai/nn-v2.bin`（把 `reports/nn-v2.bin` 或 `reports/nn-v2-human.bin` 复制过去即可），没有文件才后台预训练；`/ai nn off` 关闭。检验回退：观察 `logs/events.jsonl` 的 `army-state` 事件里 `brain` 为 `nn` 或 `rule`、置信度合理，且门控不会让非法动作生效。
42. **0.6.12 人类录制建造学习**：确认 `D:\xiaorui\mindustry\mindustry-recorder` 有 JSONL 录制、`D:\xiaorui\mindustry\saves` 有同局 `.msav` 存档（或用 `-Records` / `-Saves` 指定）。跑 `.\sim-nn-human.ps1`：应看到解析 7 份录制、快照 23120 条、己方放置 1852 次、人类建造样本 332 条（铜 86/铅 47/煤 92/沙 30/压机 12/熔炉 14/发电 48/窑炉 3；钛/钍钻机 22 次未映射、跳过物流电网等 1498 次）；配置为 40 轮 × lr 0.002、人类样本重复 ×4、HOLD 锚点 600（约 67 条 HOLD）、规则合成 800、DAgger 0 图；基线人类 build 头 21.1% → 微调后训练集 69.3%、留一演示 38.3%（unknown 40.0 / Veins 45.0 / sharded 43.0 / crux 34.1）；固定 100 局对旧规则基线 98.0%（96 胜 0 负 4 平）→ 99.0%（98 胜 0 负 2 平）；结论 PASS、权重回读 OK，输出 `reports/nn-v2-human.bin`。快速自查可跑 `.\sim-nn-human.ps1 -Fast`（30 局评估）。注意：留一演示准确率才是对人类未见打法的泛化，训练集准确率会更高；同配置跨 JVM 多次运行应完全一致；如果对战退化或人类准确率没提升，脚本会自动保留基线权重并判 FAIL。
43. **0.6.12 石墨压机接煤**：跑 `.\server-test.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seconds 300 -Seed 42 -Dump`：压机不应再被放进“附近有煤带但每条路都走不通”的角落——日志里规划位置应避开核心上方的死口袋（修复后实测 `(138, 64)`），且不再反复出现 `coal 从主干分线失败：没有可行路线`；核心石墨应从 0 开始增长（300 秒实测 5）。若压机放好后仍无煤，先查 `canBranchFromBelt` 试算是否过严（试算与正式分支用同一套候选条件），以及 `pressCoalStall` 连续 20 轮失败后 `feedStructure` 另开煤线是否被 `WORTH_BUILDING`/预算挡住。
44. **0.6.12 长测死锁（路由器占死 / 交叉器拆主干）**：跑 600 秒（`-Seconds 600 -Seed 42 -Dump`）后检查三件事：① 最终 `dump` 里任何 `router@x,y` 四周不能紧邻 `graphite-press`/`silicon-smelter`/`kiln`，路由器库存不应被产物（石墨/硅/玻璃）占住（`routerSafeNextTo` 拦截）；② 最终 `dump` 里不应出现 `build1@` 这类半建工地长期不退（交叉器换主干时核心铜不足会永远建不完，`canApplyConveyorPlan` 已按 `3 × buildCostMultiplier × 替换处数` 拦住）；③ 核心铜不能长期 0 而 `heldCu` 持续堆积，`plans` 不应挂着同一个 `junction@` 不动（整局停摆的特征）。2026-12-23 死锁修复阶段实测 600 秒为铜 476/铅 322/石墨 25/硅 4（硅低是下面第 45 条的抢煤问题）；修掉抢煤后 600 秒为 **铜 498 / 铅 341 / 煤 188 / 沙 213 / 硅 62 / 石墨 22**（煤钻 3 台，`plans=0`）。
45. **煤被支线末端换路由器 / 邻机路由器抢煤（硅低、压机/发电机断煤）**：在 `server.log` 的 `structs` 行看发电机和熔炉/压机是否长期 `gen=0.00 ef=0.00` 或 `coal` 只有 0~1，而核心 `coal` 持续上涨、且 `events.jsonl` 里有多条对 `coal` 的 `belt-branch`。检查最终 `dump`：① 给工厂送煤的支线末端格子（朝向直指工厂的那格传送带）不能被换成 `router`（尤其不能被后来建的发电机 `tryDirectBranch` 换掉）；② 新建分线路由器四邻若有一条朝向远离路由器的传送带，沿那条带子走几格不能直通另一台吃煤机器（否则路由器一半煤会塞给那台机器）。相关防护：`beltTerminusFeedingFactory`、`branchHubFeedsOnlyTarget`/`routerExitLeadsToThief`，以及煤基准钻机 3 台且不因核心煤库存高而裁减（`baseDrills`/`miningNeed`）。

## 公平工程单位与无头测试事实（2026-12-25）

- **无玩家局没有原版核心单位**：原版（v160.8）只通过 `CoreBlock.playerSpawn`（需要 `Player`）、`RtsAI`/`BaseBuilderAI` 的 `aiCoreSpawn && rtsAi/buildAi`、或实验开关 `prebuildAi` 生成核心单位。本 mod 验收关闭 `rtsAi/buildAi/aiCoreSpawn` 且无头局没有玩家，所以开局 `builders=0` 是正常现象。
- **测试布景**：`ServerMiningTest.start()` 按核心自带 `unitType` 预置一台核心原生工程单位（`seedCoreBuilder`：`type.create(team); unit.set(core); unit.add();`），等价于“核心初始单位”，用于验证施工池能接管原生 `Beta`（controller 由 `CommandAI` 换成 `BuilderAI`）。它由系统属性 `-Dmindustryai.test.coreUnit` 门控，默认开启；`server-test.ps1 -NoCoreUnit` 可关闭（此时没有 builder，经济不会开工）。
- **不要设 `spawnedByCore(true)`**：原版 `UnitComp.update()` 会立即 `unitDespawn` 所有 `spawnedByCore && !isPlayer()` 的单位，预置单位会在下一帧消失。
- **公平自检**：`ServerMiningTest.sample()` 打印 `fair-builders initialPoly=… poly=… peakPoly=… ok=… pool=… units=…`。`ok=true` 表示开局之后没有凭空出现新的 `Poly`；`pool=` 是 `Actuator.countBuilders(team)`（施工池成员数，不是已接管数）。`final` 时若 `ok=false` 会打印 `FAIR-BUILDER-VIOLATION`。
- **静态守卫**：`test-ai.ps1` 开头运行 `FAIR GUARD`，扫描 `src/mindustryai/{act,ai,role,observe,order,llm,nn,freebuild,sim,server}`，正式路径出现 `.spawn(`（`Actuator.spawnDebugBuilder` 内部那一行除外）、`ensureBuilders(` 或 `rtsAi/buildAi/aiCoreSpawn = true` 即失败。
- **通过命令**（不启动客户端）：
  ```powershell
  .\build.ps1
  .\server-test.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Seconds 40
  ```
  期望 `seedCoreBuilder unit=beta controller=CommandAI commandable=true`，30 秒采样 `pool=1`、`beta ctrl=BuilderAI`、`ok=true`。
- **工单 02 无头验证**（接管队伍的原版 AI 三项全程 false）：`server-test.ps1` 新增 `-Role enemy|duel`（每帧驱动 `RoleManager.update()`，采样打印 `vanilla-ai-off ok=true violations=0 teams=sharded(false,false,false) crux(false,false,false)`，`VANILLA-AI-VIOLATION` 时退出码 1）与 `-RoleDisableAt <秒>`（到点关闭角色并打印 `role-disabled restored rules:`；恢复值与接管前快照不一致时打 `VANILLA-AI-RESTORE-VIOLATION` 并使脚本退出码 1）。Passage 自带 sharded + crux 两个核心，可直接验证 AI 敌人与双方托管；Testing Grounds 只有 sharded 核心，角色验收别用它。
  ```powershell
  .\server-test.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Seconds 20 -Role duel
  .\server-test.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Seconds 12 -Role duel -RoleDisableAt 5
  ```
- **已知边界**：`TeamRule.prebuildAi`（实验开关，地图默认 false）不走 rtsAi/buildAi/aiCoreSpawn，工单 02 未强制关闭；若后续出现 AI 队无计划却用原版 schematic 自建，先查 `prebuildAi`。

## 工单 03：无头经济跑局底座（tick 计时与端口隔离，2026-12-25）

- **入口**：`.\harness-econ.ps1`（单局或多实例并行）。模块在 `tools/harness/EconHarness.psm1`：`Start-EconRunAsync` / `Wait-EconRun` / `Invoke-EconRun`。
  ```powershell
  # 单局：30 游戏分钟（108,000 tick），加速 8x（约 4 分钟墙钟）
  .\harness-econ.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Ticks 108000 -Speed 8
  # 快速冒烟
  .\harness-econ.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Ticks 1800 -Speed 4
  # 4 个实例并行（Spec: Map|MapFile|Seed[|Role][|Speed]），各自独立 config/端口/日志
  .\harness-econ.ps1 -Spec "Passage|.tools/.../passage.msav|42","Maze|.tools/.../maze.msav|42","Fork|.tools/.../fork.msav|42","Fortress|.tools/.../fortress.msav|42" -Ticks 108000 -Speed 8 -Parallel 4
  ```
- **计时**：`ServerMiningTest` 不再用墙钟秒。`mindustryai.test.*` 系统属性权威清单（代码里只核对这张表）：
  | 属性 | 含义 | 默认 | 设置入口 |
  |---|---|---|---|
  | `mindustryai.serverTest` | 测试钩子总开关 | false | `install()` 门控 |
  | `mindustryai.test.ticks` | 局时长（tick）；缺省回落 `seconds×60` | 10800（180 游戏秒） | harness `-Ticks` / server-test `-Seconds` |
  | `mindustryai.test.seconds` | 旧口径：游戏秒 ×60 换算 tick | 180 | server-test `-Seconds` |
  | `mindustryai.test.sampleTicks` | 采样间隔（tick） | 1800（30 游戏秒） | 暂无 CLI |
  | `mindustryai.test.speed` | 加速倍率（同步放大 graphics delta） | 1 | harness `-Speed` |
  | `mindustryai.test.team` | 受测队伍名 | sharded | `-Team` |
  | `mindustryai.test.buildSpeed` | `buildSpeedMultiplier`（真实扣料，只是施工快） | 8 | `-BuildSpeed` |
  | `mindustryai.test.seed` | 固定 `Mathf.rand`（仅随机矿脉图有效，见下） | - | `-Seed` |
  | `mindustryai.test.coreUnit` | 是否预置核心原生 Beta 布景 | true | `-NoCoreUnit` 关 |
  | `mindustryai.test.role` | enemy/duel 角色验收模式 | - | `-Role` |
  | `mindustryai.test.roleDisableAt` | N 游戏秒后关角色（验证快照恢复） | 0 | `-RoleDisableAt` |
  | `mindustryai.test.dump` | final 时 dump 传送带 | false | `-Dump` |
  采样 `t=` 表示游戏秒（`tick/60`），同时打印 `tick=`；`done` 行为 `done ticks=… gameSeconds=… wallSeconds=… speed=… tps=…`。
- **加速**：`-Speed N` → `-Dmindustryai.test.speed=N`。每帧（Trigger.update，早于 Logic 的 state.tick 累加）把（MockGraphics 的）`deltaTime` 放大 N 倍（上限 50ms 防大帧跳秒），并把 `Vars.maxDeltaServer` 抬到 `max(4, 4N)`，使 `state.tick` 与 `Time.delta` 同步前进；`firstFrameAfterStart` 重置起始 tick，避免把地图加载帧的超大 delta 计入。实测 `-Ticks 1200 -Speed 4`：ticks≈1200、gameSeconds=20、wall≈5–8s。
- **隔离**：每次运行独立临时目录（`%TEMP%\mindustry-ai-harness-<Map>-<guid>`，含 `config/mods`、`config/maps` 副本）、随机空闲端口（`config port N,host Map survival`，不用 6567）、独立 `server.log`/`server.err.log` 与独立数据目录；`-LogDir` 归档 `server.log`（和 `.err`）到该目录。默认保留现场目录，`-Clean` 成功时清理；失败一律保留。实测 4 实例并行：4/4 `ok=True done=True exit=0`，端口/日志互不干扰。
- **`server-test.ps1`**：保留旧单局入口，改为 `-Seconds` 游戏秒（`ticks=Seconds*60`）+ 自动避开 6567 端口。
- 全程官方 `server-release.jar`，无图形窗口；测试代码只在 `ServerMiningTest`（`-Dmindustryai.serverTest=true` 门控）内生效。
- **单测**：`tools/harness/EconHarness.Tests.ps1`（由 `test-ai.ps1` 调用，13 项）覆盖 done 正则解析、ANSI 剥离、违规标记识别、缺 done/缺日志兜底、端口探测——纯函数，不启动 java。
- **时间机制权威事实**（改无头计时/加速前先读这里，不要再反编译）：
  1. `Logic.update`（`.tools/Mindustry-git/core/src/mindustry/core/Logic.java:509/527-528`）：每帧先 `Events.fire(Trigger.update)`（本 mod 测试钩子在这里跑，早于计时累加），再 `state.tick += Core.graphics.getDeltaTime() * 60f`（`state.tick` 是 double，tick 口径 = 60/游戏秒）。
  2. `ServerControl.java:197`：`Time.setDeltaProvider(() -> min(graphics.getDeltaTime()*60, Vars.maxDeltaServer))` —— 游戏实体/`Interval` 用 `Time.delta`，与 `state.tick` 读同一个 `MockGraphics.deltaTime` 字段（包可见，只能反射改；`HeadlessApplication.mainLoop` 顺序为 `listeners.update()` → `graphics.updateTime()`，所以本帧改的 delta 本帧生效、下帧被 updateTime 重置，不会叠加）。
  3. `HeadlessApplication` 有 `renderInterval`（默认 16.6ms sleep）；**缩小它不加速 tick**（tick 仍按真实墙钟 ×60），要加速只能放大 deltaTime（`Vars.maxDeltaServer` 是 public static，需要同步抬到 `max(4, 4N)`）。
  4. 地图加载那一帧 delta 很大（几百毫秒），会把 tick 一次推远 —— `firstFrameAfterStart` 在下一帧重置 `startTick` 基准。
  5. 实测锚点：speed 1 → ~60–80 tps；speed 4 → ~150–240 tps；speed 8 → ~440 tps（多实例争抢 CPU 时略低）。
- **`-Seed` 边界**：种子只影响带随机过滤器的地图（Maze/Fork/Fortress 等 `randomize()` 会重置 `Mathf.rand`）；Passage/Triad 等固定矿脉图忽略 `-Seed`。多种子矩阵请选随机图。

## 工单 04：死锁判定与经济验收矩阵（2026-12-25）

- **5 条死锁/假死一票否决**（`src/mindustryai/server/DeadlockDetector.java`，仅 `-Dmindustryai.serverTest=true` 时记账；`SimpleBrain` 布线失败/分线失败/无可达矿三处喂事件，正式路径零开销）：每采样打 `[aimining] deadlock ok=… rules=…`，命中即打 `DEADLOCK-VIOLATION rule=…`（harness/matrix 解析为该局 FAIL）：
  1. `ORE_STARVED`：tick≥36,000（10 游戏分钟）后某四矿核心库存 <5 且入流 <0.05/s 持续 5,400 tick（90 游戏秒），且该矿钻机 ≥1；前 3 分钟铜贴 0 豁免（窗口本身在 10 分钟后才启动）。
  2. `PLAN_STALLED`：`TeamData.plans` 非空且排序签名（x,y:block 去序）连续 10,800 tick（180 游戏秒）不变。
  3. `PRESS_FULL`：任一压机石墨 ≥9/10 且核心石墨 <50 持续 5,400 tick。
  4. `ROUTE_STORM`：同 team+坐标+失败原因 1,800 tick（30 游戏秒）内 >4 次。
  5. `BUILD_LOOP`：同格建筑类型 10 游戏分钟窗口变更 >3 次（传送带方向变更 >5 次）。
  判定精度依赖采样/扫描间隔：矩阵跑批用 `-SampleTicks 300`（5 游戏秒）；检测器内部扫描每 60 tick 一次。
- **Canyon 降级专项**：`.\test-server-matrix.ps1 -Suite canyon`。判定 = 不卡队列（PLAN_STALLED 不命中）+ 有 `no-reachable-ore` 告警（Canyon 全图无沙，实测命中 `item=sand`）+ 第 10 分钟铜/煤钻机 ≥1 + 累计石墨 ≥20（或窑炉落成兜底口径）。
- **验收矩阵**：`.\test-server-matrix.ps1 -Suite economy`（Passage/Maze/Fork/Fortress/Triad × 种子 42/7/2026 = 15 局 **+ Canyon 1 局**，共 16 局；`-NoCanyonInEconomy` 可去掉 Canyon）；`-Suite custom -Maps Passage,Maze -SeedSet 42` 自选子集。参数：`-Ticks 108000`、`-Speed 8`（约 4.5 分钟墙钟/局）、`-BuildSpeed 8|1`（发布前必须 1x 全跑）、`-Parallel 4`、`-SampleTicks 300`（接线到 `-Dmindustryai.test.sampleTicks`，死锁窗口判定精度 5 游戏秒）、`-ReportDir`。输出 `reports/matrix/<ts>/report.json`（逐局 PASS/FAIL、失败原因、死锁规则、日志/现场路径、第 10 分钟钻机、final 库存）与 `summary.txt`。
- **Canyon 门槛口径**：铜/**铅**/煤第 10 分钟钻机 ≥1（锚定 `drills(...)` 组，避免匹配核心库存）；「累计石墨 ≥20」在无头局没有累计产出口径，近似为 final 核心库存 ≥20 或窑炉落成兜底（已知近似，评审记录）。
- **实现备忘（评审修复）**：死锁判定统一在 60-tick 节拍跑（ORE_STARVED 的入流按相邻扫描库存差，不在每帧清窗）；PLAN_STALLED 空签名（plans 全 null-block）不开窗；PRESS_FULL 格式串不再混 arc `@` 占位符；BUILD_LOOP 快照含「拆毁空格」标记，拆了再建同类型也记账；每局 JVM `-Xmx1g`（规格 §无头驱动器）。
- **失败现场**：harness 默认保留 `%TEMP%\mindustry-ai-harness-*` 目录，报告 `Dir` 字段即路径；矩阵汇总列出失败原因与现场路径。
- 实测：`-Suite custom -Maps Passage,Maze -SeedSet 42 -Ticks 1800 -Speed 8 -Parallel 2` 2/2 PASS（`deadlock ok=true rules=-`）；Canyon 专项 5 游戏秒冒烟按预期 FAIL 在「未到 10 分钟钻机门槛 + 石墨未累计」（机制正确，正式验收用 108,000 tick 跑满）。

---
