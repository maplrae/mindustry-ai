# 五角色自动验收场景与双方托管隔离方案

Type: grilling
Status: resolved
Blocked by:

## Question

把五种角色在 1.0 的验收方式落到可自动执行的场景定义（落实 Q4 主验收线与自动化策略）：
1. **AI 敌人**：验收对手是谁——官方原生 Crux RTS AI、本 mod 旧版本规则基线、还是镜像自身？验收“独立完整打一局”具体看哪些事件（经济里程碑时间、工厂产出单位数、至少一次主动进攻/防守成功、20–30 分钟内推平对手核心或达到胜利条件）？
2. **双方托管**：如何在同一张对称/常规地图上给两队各挂一套互不共享的 AI 状态（当前 `Role.DUEL` 的 `TeamState` / `Cmd` 是否已隔离干净）？自动化检查哪些隔离不变量（两队 `OrderBus` 指令不交叉、`SquadManager` 编队不混编、计划队列不跨队、日志能区分队伍、无互相共用缓存串状态）？双方托管对局与 AI 敌人对局是否可以共用同一套无头评测驱动器？
3. **AI 队友 / AI 代打 / AI 辅助**：各自设计哪几个可脚本化的验收场景（例如：队友收到模拟采矿/维修指令后在限定时间内转化为真实计划并完成、玩家未下令时不越权抢矿；代打在模拟攻击/移动意图后接管作战、模拟 WASD/开火后立即交还控制权；辅助在威胁接近与受击时 HUD/威胁统计数值正确且 `role` 不直接越权）？哪些自动化手段（服务器测试钩子/测试专用命令/离线单测覆盖类）可以在不污染正式玩法的前提下实现？
4. 客户端 UI 与交互部分哪些机器测不了，归入人工冒烟清单（供最终里程碑票据汇总）。

输出决议：五角色各自的自动验收场景、对手与通过标准、隔离不变量、自动化测试钩子原则、留给人肉的清单边界。

## Answer

用户确认：`all yes`（Q1–Q4 全部接受推荐方案，包含调研中发现的几处现有代码缺陷的修正要求）。**所有自动验收一律在后台无头服务器与离线纯 Java 测试里执行，绝不启动图形窗口。**

### 0. 先修已查实的现有缺陷（1.0 必做项）

1. **AI 敌人与双方托管禁用原版作弊 AI 和核心刷兵**：删除 `RoleManager.applyEnemyRules` 与 `applyDuelTeam` 在 `MILITARY_ENABLED=true` 时设置 `rtsAi=true`、`aiCoreSpawn=true` 的逻辑。本 mod 接管队伍后，强制该队 `rules.rtsAi = false`、`rules.buildAi = false`、`rules.aiCoreSpawn = false` 并作为验收不变量断言（彻底关闭原版核心刷兵与原版建造/RTS AI，只靠本 mod 组件管线 + 真实工程单位 + 工厂 + `ArmyCommander` 驱动）。
2. **双方托管不再自动接管玩家单位**：移除 `RoleManager.updateDuel` 中自动调用 `tryDuelPilot()` 的逻辑（双方托管就是两队全交给 AI，玩家单位保持玩家自己控制或原地待命，绝不默认拉去代打；玩家想挂机自行单独开“代打”角色）。
3. **队友 `MINE` / `REPAIR` 指令分开真实响应 + 去免费 Poly**：
   - `AllyOrders` 不再每 240 tick 不分指令类型地自动混补；收到 `MINE` 指令（`OrderBus` 非 AI 来源有效指令）时按上限补钻机，收到 `REPAIR` 时按受损建筑情况补维修器/派工程单位修已有建筑（无指令基线时仅做严格保守的被动守护且不反复狂排）。保留 `MAX_DRILLS=3` / `MAX_MENDERS=2` 上限与“已建成+已排队一起计数”防重复逻辑。
   - 队友与代打中所有 `Actuator.ensureBuilders` 免费 spawn Poly 调用移除（遵守票 05 公平决议）：辅助建造只把计划真实同步进 `TeamData.plans` 并用队伍现有工程单位施工，工程单位补充只走核心原生重生或真实生产。

### 1. AI 敌人验收：对手、纯净内核与通过标准（Q1 yes）

- **AI 敌人方规则**：严格 `rtsAi=false, buildAi=false, aiCoreSpawn=false`，完全由本 mod 1.0 组件管线 + `ArmyCommander`（规则基线，`nnEnabled=false`）驱动。
- **A. 推平原生 RTS 敌人（主动进攻与完整闭环主测）**：
  - 对手：官方原版驱动的一队（测试靶子，可设 `rtsAi=true` 由官方原版控制敌方；AI 敌人方不开）。地图：3 张有合适核心间距与可达矿的地图（如固定种子的内置对称测试图、Passage 镜像或相对均衡地图）× 2 个固定种子 = **6 局**。规则 `waves=false, pvp=true, attackMode=true`，监听 `GameOverEvent` 并覆盖 `gameOverListener` 防换图，每局最长 **30 游戏分钟（108,000 tick，`state.tick`）**。
  - 通过标准：
    - **6 局至少 4 局获胜（≥2/3，核心摧毁对手获胜）**；
    - **6/6 全部无死锁**（遵守票 04 的 5 条经济死锁一票否决线），且未胜局也必须达成：**至少 1 次真实主动出击**（≥8 台战斗单位离开核心向敌方核心方向推进 ≥150 像素并发生交战）且累计摧毁敌方建筑 ≥2 或累计击杀敌方战斗单位 ≥5；
    - **6/6 经济军工闭环**：第 15 游戏分钟前至少 1 座地面工厂投产，到第 30 分钟（或获胜结束时，若提前获胜按截至结束计并注明）累计生产战斗单位 ≥6 台（提前获胜未满 6 台的局不强制按 30 分钟累计，记录实际出厂量并检查至少 ≥1 次出击条件成立）。
- **B. 镜像自搏稳定性（防守与双队同跑）**：
  - 本 mod 新 AI 敌人 vs 本 mod 新 AI 敌人镜像自搏，**3 局**（固定种子），每局上限 30 游戏分钟。
  - 通过标准：3/3 双方队伍均达成“四矿钻机齐备 + 至少 1 座地面工厂投产 + 累计生产 ≥5 台战斗单位”，且双方均无死锁一票否决事件、无进程崩溃与未捕获异常（此组不以胜率分配作硬性要求，但两队表现须对称合理）。

### 2. 双方托管（`Role.DUEL`）：隔离修正、5 条不变量与验收（Q2 yes）

- **代码层隔离修正（纳入实施）**：
  - `SimpleBrain` 顶部仍游离在 `TeamState` 之外的可变静态字段（如 `linkWarnTimer`、`layoutTeam`、`layoutStrategy`、`layoutConfidence`、`layoutNetwork`、`layoutLoggedAt`、`reachable`/`reachableTeam`/`reachableRound`、`noOreThisRound` 及新管线的焦点批次状态）**全部移入按队 `TeamState`**；`SimpleBrain.reset(team)` 只清指定队伍不影响另一队。
  - `OrderExecutor` 的 `timer`、`sent` 等共享可变状态改为按队存储，提供 `OrderExecutor.reset(team)` 按队清理；`RoleManager` 的 `duelPilotTried`/`duelRulesSaved` 在重开图与 `reset` 时正确归零；`Actuator`/`AllyOrders`/`Observer` 缓存确保按队隔离或 key 含队伍标识。
  - 把 `RoleManager.updateDuel` 的核心双队循环（`applyDuelTeam` 规则 + `SimpleBrain.update` + `ArmyCommander.update` + `OrderExecutor.update`）抽成可供正式 `RoleManager` 与无头测试驱动器共用的按队执行入口，避免测试另写一套与正式不一致的流程。
- **5 条隔离不变量（每次采样自动断言，命中任一即整局失败）**：
  1. **指令不交叉**：提交给队伍 A 的指令不出现在队伍 B 的 `OrderBus.current(teamB.id, ...)` 结果中（引用或内容坐标均不串）；取消 A 队指令不影响 B 队指令。
  2. **计划不跨队**：`teamB.data().plans` 不混入为 A 队提交的建造请求，A 队 builder 不执行 B 队计划（抽检 `BuilderAI`/`buildPlan` 归属）。
  3. **编队不混编**：`SquadManager` 1–4 号各编队中的 `unitId` 所属 `unit.team` 必须等于该编队所属队伍；同一 `unitId` 绝不同时出现在两队的编队中（换队先 `release`）。
  4. **军队与门控状态独立**：两队 `ArmyCommander` 状态与（若开启 NN 时）`PolicyGate.State` 计数器互不影响，`reset(A)` 不改变 B 队统计。
  5. **日志按队可区分**：`JsonlLog` AI 事件均携带正确的 `team` 标识，能独立还原 A、B 两队各自的建造时间线。
- **无头验收与通过标准**：
  - 与 AI 敌人、NN 门禁共用扩展后的同一个无头服务器评测驱动器（通过角色分配参数配置“两队均本 mod AI（双方托管模式）”）。
  - 规模：3 张地图（含固定种子对称图）× 2 种子 = **6 局**，每局 **30 游戏分钟（108,000 tick）**；其中至少 1 局在第 5 游戏分钟插入一次“指令取消 + 重挂/重载流程模拟”验证缓存清理。
  - 通过标准：6/6 全部满足 5 条隔离不变量（0 违例）、两队各自完成经济军工闭环（钻机齐备、地面工厂投产并出厂单位）、无死锁一票否决、0 崩溃 0 异常。

### 3. 队友 / 代打 / 辅助的无头可脚本化场景（Q3 yes）

- **最小测试接缝（仅限测试模式开启，不污染正式玩法）**：
  - `AvatarManager.takeoverRequested()` 抽成可替换/测试注入的输入谓词（默认仍读 `Core.input.axis(Binding.moveX/Y)` 与 `player.shooting`），并在 `avatarManager` 提供**仅 `-Dmindustryai.serverTest=true` 或 `-Dmindustryai.serverDuelTest=true` 测试模式生效**的 `enableForUnitForTest(Unit unit)` 绑定入口（无头下 `Vars.player` 为 null 时不再直接跳过）。正式模式调用该入口直接拒绝并打警告。
  - 无头威胁统计直接调用纯数据方法 `Observer.snapshot(team).threat`（不加载 `MainHud`，不依赖图形渲染）。
- **T1–T5 无头场景与通过标准**（在每局/测试段开始前重置干净测试状态，场布预置敌人/受损建筑属于测试输入布景，不给 AI 送物资，不违反公平原则）：
  - **T1 队友采矿指令**：模拟玩家队发 `Source.PLAYER` `Order.Type.MINE` → 60 游戏秒内 `plans` 出现钻机计划（或落成新钻机），且不超过 `MAX_DRILLS` 上限；发 `CANCEL` 后不再追加新钻机；对照组（无指令）不突破上限狂排。
  - **T2 队友维修指令**：核心 18 格内通过测试布景设置 2 栋受损建筑，发 `REPAIR` → 60 游戏秒内出现维修器计划/落成或已有建筑被工程单位修复推进（health 回升），且维修器 ≤ `MAX_MENDERS`。
  - **T3 队友护卫接管与让位**：场内存在非玩家单位（地图布景/真实生产的 Dagger）时 `RoleManager.updateAlly` 挂 `CompanionAI`；对其编队下 `Source.PLAYER` 指令后，护卫 AI **不抢占**该单位，由 `OrderExecutor` 按玩家指令驱动。
  - **T4 代打指令响应与立即交还**：测试入口 `enableForUnitForTest(unit)` 开启代打 → 下发 `ATTACK_MOVE` 到目标点，10 游戏秒内单位向目标位移 ≥50 像素（或进入目标 2 格内）→ 注入模拟 WASD（`moveX != 0`）或 `shooting=true` → **≤1 游戏秒内** `AvatarManager.enabled()==false`，AI 不再覆写该单位 `movePref` / 武器控制，单位 controller 仍为 `Player`（或不受 AI 干预状态）。
  - **T5 辅助威胁准确与零越权**：在核心 1100px 内放 3 敌单位 + 400px 内放置正在攻击的敌单位，1100px 外放 5 敌单位 → `Observer.snapshot(team).threat` 符合半径内统计与受击补偿规则（1100px 外的敌人不计入半径值）；开启辅助角色跑若干分钟后，`team.data().plans` 不因辅助增加、`ArmyCommander` 未因辅助被启动。
- **离线纯 Java 测试（接缝 S2，`test-ai.ps1`）持续扩充**：继续覆盖 `OrderBus`（PLAYER > LLM > AI、TTL、取消后同位置重发）、`SquadManager`（跨队不混编、换队 release、按队 clear）、聊天指令解析（含多余参数边界），全程不依赖游戏窗口，且现有测试项只增不减。

### 4. 仅人工冒烟清单边界（5 条，供票 10 汇总，未经用户当场许可绝不执行）（Q4 yes）

以下 5 项机器在无头环境测不了，列入交付给玩家的人工检查表（用户想验时自己在图形客户端勾选；AI 实施方不得主动运行）：
1. 主面板四页切换与 ESC 关闭（含固定滚动区显示不遮挡）。
2. 角色按钮开启 AI 敌人 / 双方托管后 HUD 状态文字与实际建城表现一致；开启 NN 后 HUD 显示 `brain=nn/rule` 与回退状态。
3. 指挥页点击编队 1–4 与姿态按钮、快捷键 1–4 生效且 2 次点击内完成、编队号显示正确。
4. 代打真实键盘 WASD / 鼠标左键开火交还手感与代打按钮开关。
5. 聊天框实际输入 `/ai status`、`/ai attack`、`/llm 防守`（无服务时友好降级提示不刷屏）与中文别名，输入焦点与回车发送正常。

其余一切经济、军工、对局胜负、双方托管隔离、队友/代打逻辑、LLM mock 回退、NN 门禁均强制后台无头自动验收。
