# 旧阶段表与经济组件重叠 / 军工供应链依赖清单调研（Ticket 02）

> 纯静态源码调研（未运行构建、未启动游戏/服务器、未修改 `src/`）。
> 主要来源：`src/mindustryai/` 下的 Java 源码，以及官方 v160.8 源码 `.tools/Mindustry-git/core/src/mindustry/content/Blocks.java`（造价、耗电、配方、单位生产计划均以此为准）。

---

## 1. 61 个阶段完整清单与推进/跳过机制

### 1.1 表定义、状态机与推进规则

- **常量与目标数**（`src/mindustryai/ai/SimpleBrain.java:168-228`）：
  `MAX_STAGE_ATTEMPTS = 300`（:168）、`BATCH = 4`（:170）、`BUILDER_TARGET = 3`（:173）、`GENERATOR_TARGET = 2`、`POWER_EXPANSION_TARGET = 6`、`ARC_TARGET = 6`（注意阶段 27 硬编码建 2 台 arc，阶段 45 才补到 6）、`MENDER_TARGET = 2`、`POWER_NODE_TARGET = 3`、`BATTERY_TARGET = 3`、`DUO_TARGET = 4`、`FACTORY_TARGET = 2`、`RECONSTRUCTOR_TARGET = 2`、`REACTIVE_STAGE = 13`、`SOLAR_TARGET = 8`、`LANCER_TARGET = 2`、`WALL_TARGET = 10`、`COAL_LINE_DRILLS = 2`、`SAND_LINE_DRILLS = 3`、`MINING_COPPER_TARGET = 4`、`MINING_LEAD_TARGET = 4`、`MINING_COAL_TARGET = 3`（但 `baseDrills` 对煤返回 **6**，:1142）、`MINING_SAND_TARGET = 3`、`MINING_GATE_LEAD = 2`。
- **搜索半径**：`SEARCH_RADIUS = 30`、`MAX_SEARCH_RADIUS = 60`、`FAR_SEARCH_RADIUS = 90`、`EXTREME_SEARCH_RADIUS = 130`（`:106-123`）。`hasOreNearCore` 按“核心 130 格内有非实心、可达（BFS）且 `tile.drop()==item` 的矿格”判定并缓存（`:950-997`）。
- **阶段表**：`STAGE_NAMES`（`SimpleBrain.java:230-247`）共 61 项（0–60）。`Phase` 大阶段映射在 `src/mindustryai/ai/Phase.java:12-17`：0–3 启动、4–12 经济、13–27 工业、28–44 军事（**注意：28–44 里大多数其实是非军事阶段，Phase 名字与 `isMilitaryStage` 不一致**）、45–60 扩张、≥61 维持。
- **主循环 `update` → `updateActive`**（`SimpleBrain.java:434-595`），每次有效 tick（间隔 `20f / Difficulty.current().economy`）依次：
  1. `/ai build off`（`!ModSettings.buildEnabled()`）直接 return（`:449`）；无核心 return（`:458`）；重置 `routeBudget = ROUTE_BUDGET`（48）、跑 `updateReachability` 和 `Actuator.tickDispatch`（`:463-466`）。
  2. 派工程单位 `Actuator.ensureBuilders`（目标 3 台×难度系数）；`countBuilders == 0` 时直接 return（`:481-486`）——**没有 builder 时连军事跳过都不推进**。
  3. `!MINING_ONLY` 时调 `ensureFactoryProduction(team)` 和 `ensureReactive(team, core)`（`:488-492`），两者内部还有 `MILITARY_ENABLED` 检查。
  4. 每 60 tick `maybeUpgradeDrills`（核心石墨 ≥100、队列 <64 时把机械钻原地替换成气动钻计划，每轮 ≤2 台，`:494-496`、`:1007-1038`）；每 1200 tick `BeltLedger.prune`；`reconcilePlans` 清理失效计划（`:498-503`）。
  5. `!MINING_ONLY && !MILITARY_ENABLED` 时 `ensureKeyStructures`：`stage>=2` 无压机 → 在核心 1–3 格排压机并 return；`stage>=4` 无熔炉 → 核心 1–4 格排熔炉并 return（`:507-510`、`:605-617`）。
  6. **`if(!team.data().plans.isEmpty()) return;`（`:514-516`）**：只要队列里还有任何计划（含传送带），本轮直接结束——不执行阶段、不增加 `stageAttempts`。因此阶段推进速度实际取决于工程队清空队列的速度。
  7. `MINING_ONLY=true` → `miningOnly`（就是 `EconomyModules.update`，`:1061-1063`）后 return（`:519-522`）。
  8. `MINING_ONLY=false && MILITARY_ENABLED=false` → 先 `miningTargetsMet`（铜补到 `miningNeed`、铅 `MINING_GATE_LEAD=2`、煤/沙各 1 台；每种矿先查 `hasOreNearCore`；`ensureMining` 连续 >6 轮排不上钻机也返回 true 视为放行，`:1073-1096`、`:1170-1189`），未达标 return；达标后 `if(stage < 2) stage = 2`（`:526-534`），即**直接跳过阶段 0、1（铜/铅首条矿线由上面的 `ensureMining` 代建）**。
  9. `stage >= 61`（维护期）：先 `EconomyModules.update`；有排队计划则 return；否则依次 `maintain`（10s 一次，`timer.get(1, 600f)`）与 `FreeBuilder.ensure`（`:536-546`）。
  10. 阶段内：队列 ≥ `PLAN_LIMIT`(64) return；队列空且 `++stuckTicks > 15` 时调 `unstickLogistics`（只补熔炉沙/煤、压机煤、地面工厂硅的 `mineInputLine`，`:555-559`、`:4426-4442`）；重型阶段 **18、20、46** 受 `heavyTimer`（60 tick）节流（`:565-567`、`:627-629`）。
  11. 调 `runStage`（异常被捕获视为 `false`），结果分支（`:578-594`）：
      - `done == true` → 打 `stage-done`，调 `nextStage()`：`stage++`、`stageAttempts=0`、`noOreLogged=false`、`chainFailures.clear()`（`:620-625`）。
      - `noOreThisRound == true` → 打 `stage-skip`（`reason=no-ore`）并 `nextStage()`。**只有 `mineLine` 在 `!hasOreNearCore` 时设置 `noOreThisRound=true`**（`:936-938`）。`mineInputLine` 内部调 `mineLine` 也会设置它（`:2970`）；`mineToBox`/`mineField`/`ensureDrillCount` **不会**设置它（`:1214-1262`、`:5132-5143`）。
      - 其它失败：`++stageAttempts > 300`（即第 **301** 次失败判定）时打 `stage-skip`（无 reason 字段）并 `nextStage()`；否则原地重试，不前进也不后退。
      - **没有“无钛/无水”专用的 `noOreThisRound` 置位**：钛（46）和水泵（39）是在各自 helper 里直接返回 `true` 跳过（`:4527`、`:4774`）；蒸汽（40）无水也返回 `true`（`:4562-4565`）。`ensureSpareCore`（19）没有核心区时返回 `true` 立即跳过（`:2391-2395`）。
      - `MILITARY_ENABLED=false` 时 24 个军事阶段是在 `runStage` 首行返回 `true`（`:644-646`），**仍要求先通过 `:514` 队列空、`stage>=2` 门槛和 60 tick 节流（18/20/46 非军事）**，按每轮一次 `stage++` 逐格跳过，不是一次跳到 61。

### 1.2 `isMilitaryStage()` 精确索引核验

`SimpleBrain.java:635-641`：
```java
case 10, 11, 12, 13, 14, 17, 22, 23, 24, 25, 26, 27,
     44, 45, 47, 48, 49, 50, 51, 52, 56, 57, 59, 60 -> true;
```
第一行 12 个 + 第二行 12 个 = **恰好 24 个**（逐个数：10,11,12,13,14 是 5 个，+17 是 6 个，+22,23,24,25,26,27 共 6 个为 12 个；44,45 为 14，47–52 六个为 20，56,57 为 22，59,60 为 **24**）。与 `Phase` 的“军事(28–44)”完全不是同一集合（重叠仅 44，其它多落在 10–27 和 47–60）。另外 **39/40/41/42 水泵蒸汽、35–38 窑炉、43 电池、46 钛线、58 太阳能**均不在军事列表里，军工关闭且 `MINING_ONLY=false` 时仍会尝试建造。

### 1.3 全部 61 阶段明细表

造价来自 `.tools/Mindustry-git/core/src/mindustry/content/Blocks.java`（下简称 `Blocks.java`）：
- 机械钻机 12铜（`Blocks.java:2885`），气动钻机 18铜+10石墨（`:2897`）。
- 石墨压机 75铜+30铅，吃 2 煤→1 石墨，不耗电（`Blocks.java:1041-1050`）。
- 硅熔炉 30铜+25铅，吃 1 煤+2 沙→1 硅，耗电 **0.5/s**（`:1070-1083`）。
- 燃烧发电机 25铜+15铅，产电 1.0/s（`:2523-2525`）；电力节点 2铜+6铅、连线半径 6、最多连 10 个节点（`:2483-2486`）。
- 玻璃窑炉 60铜+30石墨+30铅，1 铅+1 沙→1 玻璃，耗电 **0.6/s**（`:1105-1117`）。

| # | 名称 | 动作 / 建什么（`runStage` 行号 :650-748） | 材料与结构/前置门槛 | 跳过与失败推进条件 | 军事跳过 |
|---|---|---|---|---|---|
| 0 | 铜矿线 | `mineToBox(copper, coreBox)` 机械钻×1 送回核心（:651） | 目标框非空（核心）、`affordableDrill`(12铜)、矿格非实心可达、`affordableLine` 核心铜够钻机+全线、`MAX_LINE_PAYBACK=240s`（仅已有该矿钻机时生效，:1311） | `mineToBox` 不设 `noOre`；失败累计 301 次跳过；`MINING_ONLY=false&MIL=false` 时 `stage<2` 被直接改成 2 跳过 | 否 |
| 1 | 铅矿线 | `mineToBox(lead, coreBox)`（:652） | 同 0（铅） | 同 0 | 否 |
| 2 | 石墨压机 | `ensureStructure(graphitePress, coreBox, touch=true, 1..3)`（:653） | 75铜+30铅；已有任意压机即 true（:774）；核心框切比雪夫 1–3 格 | >300 次失败跳；`ensureKeyStructures` 在 `!MINING_ONLY&&!MILITARY_ENABLED` 时也会兜底补压机 | 否 |
| 3 | 压机煤线 | `mineLine(coal, pressBox, 2)>0`（:654-655） | 压机存在（否则 `mineLine` 返回 0，:930）；先气动后机械钻、2 台（`COAL_LINE_DRILLS`）；每台独立铺带回压机 | 压机为 null → 301 次失败跳；`!hasOreNearCore(coal)` → `no-ore` **当轮立即跳** | 否 |
| 4 | 硅熔炉 | `ensureStructure(siliconSmelter, coreBox, true, 1..4)`（:656） | 30铜+25铅；核心 1–4 格；注意**旧阶段表放置不检查电力节点/发电机**，熔炉 0.5 电要靠阶段 9 节点接上 | >300 次失败跳；`ensureKeyStructures` 在 `stage>=4` 兜底 | 否 |
| 5 | 熔炉沙线 | `mineLine(sand, smelterBox, 3)>0`（:657-658） | 熔炉存在；优先气动退机械，3 台沙钻 | 无沙矿 `no-ore` 立即跳；否则 301 次失败跳 | 否 |
| 6 | 熔炉煤线 | `mineLine(coal, smelterBox, 2)>0`（:659-660） | 熔炉存在；2 台煤钻 | 无煤 `no-ore` 立即跳 | 否 |
| 7 | 燃烧发电机 | `ensureStructure(combustionGenerator, smelter或core, true, 1..2)`（:661-662） | 25铜+15铅；贴硅熔炉（无熔炉退回核心）1–2 格 | >300 次失败跳 | 否 |
| 8 | 发电机煤线 | `mineToBox(coal, generatorBox)`（:663） | 发电机框非空；机械钻 1 台铺线到发电机 | `mineToBox` 不设 noOre → 缺煤图/发电机缺失会重试 301 次才跳 | 否 |
| 9 | 电网节点 | `hasBuilding(smelter) && hasBuilding(combustion) && ensureStructure(powerNode, smelter或core, false, 2..4)`（:664-667） | 硅熔炉与燃烧发电机**均已建成**；节点在熔炉 2–4 格（不强制 touch） | 前置缺一 → false，301 次后跳（跳过后 10 阶段地面工厂会用核心作参考框） | 否 |
| 10 | 地面工厂 | `ensureStructure(groundFactory, powerNode或core, true, 1..3)`（:668-669） | **真实造价 50铜+120铅+80硅**（`Blocks.java:6303`），3x3、耗电 1.2/s；贴电力节点（无节点用核心）1–3 格；`placeStructures` 用 `Build.validPlaceIgnoreUnits`，不查料线可接性 | `MIL=false` 立即 true 跳；`MIL=true` 时 301 次失败跳 | **是** |
| 11 | 工厂铅线 | `mineToBox(lead, groundFactoryBox)`（:671） | 地面工厂存在，铺铅线（供 Dagger 10铅 / Crawler? 见第 4 节） | `MIL=false` 跳；301 次失败跳（**注意：若工厂计划排在队列里，`team.data().plans` 非空会阻塞，直到工厂建好**） | **是** |
| 12 | 工厂硅线 | `connectStructures(siliconSmelter, groundFactoryBox)`（:672-673） | 已有硅熔炉且非 null 工厂框；`connectBoxes` 拉 conveyor（BFS `findPath` 上下 24 格外扩、上限 `MAX_PATH`，:5228-5238） | 熔炉/工厂缺失 → false，301 次跳 | **是** |
| 13 | 散射炮+双管 | `ensureStructure(scatter, coreBox, false, 4..8) && ensureStructureCount(duo, 2, coreBox, false, 2..6)`（:674-675） | 散射炮 **85铜+45铅**（`Blocks.java:3352`）核心 4–8 格；双管 **35铜** 补到 2 台（核心 2–6 格，`ensureStructureCount` 每轮下 `min(missing,4)` 个计划后立刻检查 `countStructures>=target`——**只数已建成建筑，不含 plans**，所以批量下的计划要下一轮等建完才 true，:780-790） | `MIL=false` 跳；301 次跳 | **是** |
| 14 | 炮塔弹药线 | `mineInputLine(scatter, lead) && feedTurrets(duo, copper)`（:677-678） | 所有散射炮都有铅输入（`mineInputLine` 走 `mineLine`：煤 2/沙 3/其它 1 台钻，:2958-2974）；双管炮铜弹药走 `feedTurrets`（优先路由器簇 `feedCluster`→`tryHub` 1x1 路由器+钻线，再退回 `feedFromDrill` 就近钻机拉带，:4925-4963） | `MIL=false` 跳；散射无铅矿时 `mineInputLine`→`mineLine` 置 noOre 立即跳；其它 301 次跳。`REACTIVE_STAGE=13`：stage≥13 且 `MIL=true` 时开局势反应 | **是** |
| 15 | 第二发电机 | `ensureGenerators(team, core, 2)`（:680） | 燃烧发电机已建成数 <2 时贴已有最后一台 1–4 格下最多 4 台计划并返回 false；≥2 后 `feedGenerators` 给所有缺煤发电机供煤（路由器簇或 `mineLine`），全接上才 true（:1506-1538） | 非军事；无煤可 `no-ore` 跳，否则 301 次跳 | 否 |
| 16 | 电网扩展 | `ensurePowerNodes` → 电力节点补到 `POWER_NODE_TARGET=3`（:681、:2377-2381） | 参考点=首个电力节点（无则核心），2–5 格 | 非军事；301 次跳 | 否 |
| 17 | 维修器 | `ensureStructureCount(mender, 2, powerNode或core, touch=true, 2..5)`（:682-683） | **造价 25铜+30铅，耗电 0.3/s，硅 boost 可选**（`Blocks.java:1922-1931`）；但 `touch=true` 要求与节点相邻且半径 2–5（切比雪夫环上满足相邻） | **被归为军事阶段**，`MIL=false` 跳过；不查是否有硅输入线 | 是 |
| 18 | 分矿 | `mineDistant(team, copper, core)`（:684） | 离核心 22–55 格环带找铜矿，≥2 格矿覆盖的机械钻+回核心 conveyor；单轮最多 `MAX_DISTANT_ATTEMPTS` 个位置（:1443-1503） | 非军事；重型阶段 60 tick 节流；301 次失败跳（**不设 noOre**） | 否 |
| 19 | 扩建核心 | `ensureSpareCore`（:685、:2384-2398） | 放 `Blocks.coreShard`：在核心半径 8–100 格内 `floor.allowCorePlacement` 的缓存核心区格放置（:2408-2435、:2675-2693） | 非军事；**无核心区直接返回 true 当轮跳过**（记 `spare-core-none`）；有核心区但材料不够等 301 次跳 | 否 |
| 20 | 分矿矿线 | `mineSpareCore`（:686、:2437-2443） | 有分矿核心（距主核心 >12 格瓦片，:2695-2700）时给备用核心铺铜矿线；无备用核心返回 true | 非军事；重型阶段 60 tick 节流；301 次跳 | 否 |
| 21 | 电力扩容 | `ensureGenerators(team, core, 6)`（:688） | 燃烧发电机扩到 6 台并接煤（同 15，`POWER_EXPANSION_TARGET=6`） | **非军事**：`MIL=false` 且 `MINING_ONLY=false` 时照样扩到 6 台；301 次跳 | 否 |
| 22 | 空军工厂 | `ensureStructure(airFactory, powerReference, touch=false, 2..6)`（:689-690） | **造价 60铜+70铅+60硅**，3x3，耗电 1.2/s（`Blocks.java:6315-6321`）；参考框为离核心最近的电力节点（`powerReference`，:755-770，无节点退核心）2–6 格；**只检查贴节点附近，不检查电力线是否连通，也不铺输入线** | `MIL=false` 跳；301 次跳 | **是** |
| 23 | 空军硅线 | `connectStructures(siliconSmelter, airFactoryBox)`（:691-692） | 硅熔炉→空军工厂 conveyor；**空军只接硅**（Flare 15硅 / Mono 30硅+15铅，`:6317-6318`） | `MIL=false` 跳；301 次跳 | **是** |
| 24 | T2 重构器 | `ensureStructure(additiveReconstructor, powerReference, false, 2..6)`（:693-694） | **造价 200铜+120铅+90硅，耗电 3/s，吃 40硅+40石墨/次**（`Blocks.java:6337-6341`）；额外约束 `nearFactory`：不能贴近（margin=1）任一地面/空军工厂（:865、:883-895） | `MIL=false` 跳；301 次跳 | **是** |
| 25 | 重构器硅线 | `connectStructures(siliconSmelter, reconstructorBox)`（:695-696） | 硅熔炉→重构器 | `MIL=false` 跳；301 次跳 | **是** |
| 26 | 重构器石墨线 | `connectStructures(graphitePress, reconstructorBox)`（:697-698） | 石墨压机→重构器（`outputItem` 压机=graphite、熔炉=silicon） | `MIL=false` 跳；301 次跳 | **是** |
| 27 | 电弧炮 | `ensureStructuresNearNodes(team, Blocks.arc, 2)`（:699） | **造价 50铜+50铅、耗电 3.3/s**（`Blocks.java:3621,3657`），无弹药；目标写死 **2 台**（非 `ARC_TARGET=6`），先贴节点 1–3 格（touch），不够再放宽 2–4 格（:802-831）；**无电力节点直接 false**（:809-810） | `MIL=false` 跳；无节点 301 次跳 | **是** |
| 28 | 第二铜线 | `mineToBox(copper, coreBox)`（:701） | 与阶段 0 完全同一调用；靠 `collectDrillSites` 避开已有钻机占地、`allowMerge`/`joinBelt` 并入同物品主干 | 非军事；301 次跳（无 noOre） | 否 |
| 29 | 第二铅线 | `mineToBox(lead, coreBox)`（:702） | 同 1 的第二次调用 | 非军事；301 次跳 | 否 |
| 30 | 第二石墨压机 | `ensureStructureCount(graphitePress, 2, coreBox, false, 2..6)`（:703） | 压机已建成数补到 2（每轮批量下 `min(missing,4)`） | 非军事；301 次跳 | 否 |
| 31 | 压机煤线2 | `mineInputLine(graphitePress, coal)`（:704） | **所有**压机都有煤输入才 true（:2965-2974） | 无煤 `no-ore` 立即跳（`mineLine` 内置）；301 次跳 | 否 |
| 32 | 第二硅熔炉 | `ensureStructureCount(siliconSmelter, 2, coreBox, false, 2..6)`（:705） | 熔炉已建成数补到 2（**不检查电力容量是否够 2×0.5 加上后续负载**） | 非军事；301 次跳 | 否 |
| 33 | 熔炉沙线2 | `mineInputLine(siliconSmelter, sand)`（:706） | 所有熔炉都有沙输入 | 无沙 `no-ore` 立即跳；301 次跳 | 否 |
| 34 | 熔炉煤线2 | `mineInputLine(siliconSmelter, coal)`（:707） | 所有熔炉都有煤输入 | 无煤 `no-ore` 立即跳；301 次跳 | 否 |
| 35 | 玻璃窑炉 | `ensureKiln`（:708、:4500-4503） | 必须**贴着任意已有电力节点**（`placeStructureNearAnyNode`：touch=true、1–4 格，遍历所有节点；:4483-4494）；**若没有任何电力节点返回 false**，即使发电机已建好 | 非军事；无电力节点 301 次后跳过（不是立即跳） | 否 |
| 36 | 窑炉沙线 | `kilnInput(core, sand)`（:709、:4505-4514） | 窑炉 null 返回 true；否则查 `hasInput` 后 `mineToBox(sand, kiln)` | 无沙矿不会置 noOre（走 `mineToBox`）→ 301 次跳 | 否 |
| 37 | 窑炉铅线 | `kilnInput(core, lead)`（:710） | 同 36（铅） | 301 次跳 | 否 |
| 38 | 窑炉出料 | `kilnOutput`（:711、:4516-4521） | 窑炉 null 返回 true；否则 `connectStructures(kiln → coreBox)` 把玻璃送回核心 | 301 次跳 | 否 |
| 39 | 水泵 | `ensurePump`（:712、:4524-4555） | 半径 6–56 格内有 `liquidDrop == water` 的真实水面格（:4451-4479）；已有机械泵 true；**窑炉不存在直接 true 跳过**（避免空等玻璃）；核心玻璃（metaglass）≥ **12** 才下单（机械泵造价 15铜+10玻璃，`Blocks.java:2300`） | **无水面或没有窑炉时返回 true 立即跳过**；玻璃 <12 或放不下累计 301 次跳 | 否 |
| 40 | 蒸汽发电机 | `ensureSteamGenerator`（:713、:4557-4569） | **造价 35铜+25石墨+40铅+30硅**，2x2，产电 **5.5/s**，吃可燃物+水 0.1/s（`Blocks.java:2554-2570`）；贴任意电力节点 1–3 格（`touch=true`） | **无水面返回 true 立即跳**（记 `water-none`）；无电力节点或材料缺 → 301 次跳 | 否 |
| 41 | 蒸汽发电机煤线 | `mineInputLine(steamGenerator, coal)`（:715） | 所有蒸汽机都有煤输入（煤 2 台钻） | 无煤 `no-ore` 立即跳；若蒸汽机因故未建（如无电节点跳过了 40），`structureBoxes` 为空 → `missing=false` → **返回 true 直接通过**（:2974） | 否 |
| 42 | 水管 | `ensureWaterPipe`（:716、:4571-4586） | 泵和蒸汽机任一缺失 → 返回 true 跳过；两端都已邻接 `conduit` → true；否则核心玻璃 ≥ **20** 后用 `connectBoxes` 铺 `Blocks.conduit` 连接泵与蒸汽机（** conduit 本身也要玻璃**，且此处只查核心库存不查铜） | 301 次跳 | 否 |
| 43 | 电池组 | `ensureStructuresNearNodes(team, battery, 3)`（:717） | 电池 **5铜+20铅**、缓冲 4000（`Blocks.java:2510-2513`），贴电力节点放到 3 块 | 非军事；无节点 301 次跳 | 否 |
| 44 | 前推电网 | `ensureFrontPower`（:718、:4591-4643） | 沿 `frontDirection`（指向最近敌方核心，无则地图中心）把最前电力节点向外推到投影 ≥12 格（`FRONT_DISTANCE=12`）；每轮最多推进 2 步；被地形挡住排不出节点时记日志返回 true | `MIL=false` 跳；无节点时 false（301 次跳） | **是** |
| 45 | 前线电弧炮群 | `ensureFrontArcs`（:719、:4698-4706） | 把 `arc` 补到 **`ARC_TARGET=6`**，参考点 `frontReference`（朝敌方向最远的电力节点，无节点退核心），贴参考 1–3 格；同样只数已建成数 | `MIL=false` 跳；301 次跳（注意阶段 27 只建 2 台，阶段 45 才扩到 6 台） | **是** |
| 46 | 钛矿线 | `ensureTitaniumLine`（:720、:4770-4806） | `hasTitaniumNear` 扫核心 2–55 格内是否有钛矿格（不查可达性/非实心，:4791-4802）；有则用**气动钻机** `mineToBox(titanium, coreBox, pneumaticDrill)`（18铜+10石墨，tier 3，`Blocks.java:2897`；机械钻 tier 2 不能采钛） | **附近 55 格无钛返回 true 立即跳**（记 `titanium-none`）；重型阶段 60 tick 节流；有钛但石墨不够气动钻时 `affordableDrill` 卡住，301 次后跳 | 否 |
| 47 | 双管炮 | `ensureStructureCount(duo, 4, coreBox, false, 2..6)`（:722） | 双管炮补到 `DUO_TARGET=4`（35铜/台） | `MIL=false` 跳；301 次跳 | **是** |
| 48 | 双管弹药线 | `feedTurrets(duo, copper)`（:723） | 所有双管炮有铜输入（`hasInput` 认台账/朝向带/路由器；`feedCluster` 或 `feedFromDrill`） | `MIL=false` 跳；301 次跳 | **是** |
| 49 | 第二地面工厂 | `ensureStructureCount(groundFactory, 2, powerReference, false, 2..6)`（:724-725） | 地面工厂补到 `FACTORY_TARGET=2`（每台 50铜+120铅+80硅，电 1.2） | `MIL=false` 跳；301 次跳 | **是** |
| 50 | 地面工厂补给 | `feedFactories(groundFactory, silicon, lead)`（:726、:5170-5190） | 找一台缺料（硅或铅）的地面工厂：硅用 `connectAny` 从**任意一台**硅熔炉拉带；铅用 `feedFromDrill`；两者都 `hasInput` 才算 true（**注意：原版 Dagger 只要硅+铅，Crawler 要硅+煤，但这里固定供硅+铅**，见第 4 节） | `MIL=false` 跳；硅熔炉缺失时 `connectAny` false → 301 次跳 | **是** |
| 51 | 第二空军工厂 | `ensureStructureCount(airFactory, 2, powerReference, false, 2..6)`（:727-728） | 空军工厂补到 2 台 | `MIL=false` 跳；301 次跳 | **是** |
| 52 | 空军工厂补给 | `feedFactories(airFactory, silicon)`（:729） | 从任意硅熔炉给缺硅空军工厂拉带 | `MIL=false` 跳；301 次跳 | **是** |
| 53 | 多钻头（铜铅） | `ensureDrillCount(copper, minerTarget(4)) && ensureDrillCount(lead, minerTarget(4))`（:730-731） | `minerTarget(4)` 被 `/ai miners N` 覆盖，否则铜 4、铅 `MINING_LEAD_TARGET=4`（注意常量 :204 是 4，与注释“铅 2”不一致）；`ensureDrillCount` **每轮只补 1 台**机械钻（`need = 1`，:5132-5142），且只统计非满无出口钻机 | 非军事；301 次跳（无 noOre） | 否 |
| 54 | 多钻头（煤沙） | `ensureDrillCount(coal, minerTarget(3)) && ensureDrillCount(sand, minerTarget(3))`（:732-733） | 煤 `MINING_COAL_TARGET=3`、沙 `MINING_SAND_TARGET=3`（`minerTarget` 可被 `/ai miners` 覆盖），机械钻每次 1 台 | 非军事；301 次跳 | 否 |
| 55 | 气动钻机 | `ensurePneumaticDrill(copper) && ensurePneumaticDrill(lead)`（:734-735、:5162-5167） | 铜、铅各有 ≥1 台气动钻机即过；否则 `mineToBox(..., pneumaticDrill)` 铺 1 台（需 18铜+10石墨，`affordableDrill` 严格查全造价，:1198-1212） | 非军事；石墨不够会等满 301 次后跳 | 否 |
| 56 | 第二 T2 重构器 | `ensureStructureCount(additiveReconstructor, 2, powerReference, false, 2..6)`（:736-737） | 增式重构器补到 `RECONSTRUCTOR_TARGET=2`；仍受 `nearFactory` 一格间距限制 | `MIL=false` 跳；301 次跳 | **是** |
| 57 | 第二重构器补给 | `feedReconstructors`（:738、:5193-5209） | 找一台缺硅或石墨的重构器，`connectAny` 从硅熔炉/石墨压机拉带；**两台重构器都要有硅+石墨才 true**（注释写“给所有”，代码 `structureMissingInput` 每次只处理一台，循环推进） | `MIL=false` 跳；301 次跳 | **是** |
| 58 | 太阳能 | `ensurePowerNodes && ensureStructuresNearNodes(solarPanel, 8)`（:741-742） | 先把电力节点补到 3，再在节点旁（1–3 touch，后放宽 2–4）放 `SOLAR_TARGET=8` 块太阳能板（造价 10铅+8硅、产电 0.12/s，`Blocks.java:2619-2621`） | 非军事；301 次跳 | 否 |
| 59 | Lancer 炮塔 | `ensurePowerNodes && ensureStructuresNearNodes(lancer, 2)`（:743-744） | 电力节点旁放 `LANCER_TARGET=2` 台 Lancer（**造价 60铜+70铅+60硅+30钛**，耗电 6/s，`Blocks.java:3580,3600`）；不查核心有没有钛（建造时核心无钛会卡施工，直到 301 次跳） | `MIL=false` 跳；无钛/301 次跳 | **是** |
| 60 | 前线防御墙 | `ensureFrontWalls`（:745、:4649-4695） | 核心朝敌方向距离 **9 格**拉一条 offset −8..8、跳过 `|offset|<=1`（中间留 3 格门）的墙，补到 `WALL_TARGET=10`；核心钛 ≥60 用钛墙（6钛/格），否则铜墙（6铜/格）（`Blocks.java:1709,1721`） | `MIL=false` 跳；301 次跳 | **是** |

### 1.4 关于运行时跳过与“停滞”的补充结论

1. `stage` 只会 `+1`（`nextStage()`，:620-625），除 `!MILITARY_ENABLED` 时 `if(stage < 2) stage = 2`（:530）外**没有任何跳多级或回退**。
2. `stage-no-ore` 日志里的 reason 只有 `"no-ore"`（:587），触发面其实较窄：仅 `mineLine` 显式检查 `hasOreNearCore`（半径 130、非实心、BFS 可达），经由 `mineLine` 的阶段有 **3、5、6**（直接）、**14/31/33/34/41**（经 `mineInputLine`），以及 15/21 的 `feedGenerators` 兜底分支、48 的 `feedFromDrill` 兜底分支。其余矿线阶段 0、1、8、11、28、29、36、37 走 `mineToBox`/`mineField`，**无矿时不走 `no-ore` 快跳，而是等满 301 次失败判定**。
3. 真正的“停滞/卡住”来自 `:514` 的队列闸门：一旦某阶段排入了因缺材料（核心铜/铅/硅不足、被 `canApplyConveyorPlan` 拦截等）永远开不了工的计划，工程单位又不接手/建不完，`team.data().plans` 一直非空 → 阶段计数器和 `stageAttempts` 双双冻结（AGENTS.md 已记录过同类死锁）。另有 `MAX_STAGE_ATTEMPTS` 只在“`plans` 为空且本轮 `runStage` 返回 false”时才 `+1`，所以“排不上任何计划”每 20 tick 计 1 次，301 次≈6000 tick（100 秒，未乘难度系数）。

---

## 2. EconomyModules 与阶段表的重叠与缺口

### 2.1 组件调度机制

`src/mindustryai/ai/EconomyModules.java:14-30`：
- 固定注册顺序（数组顺序即优先级）：`MiningComponent` → `ProcessingComponent` → `PowerComponent` → `KilnComponent`（注意 `SimpleBrain.java:1056` 注释写的“挖矿→发电→加工→窑炉”已过时，代码实际是**加工在发电之前**）。
- `update` 顺序遍历，`if(component.enabled() && component.update(team, core)) return;`：**谁返回 true（排上了计划，或内部判断正在等自己的计划）本轮就截断，后面的组件不再运行**。
- 通用预算函数 `SimpleBrain.canAfford(team, budget)`（:3026-3032）：核心铜 `>= budget` 直接通过；或 `>= budget*3/4` 且 `copperGrowing(team)`（铜在增长）也通过。

### 2.2 各组件详细参数与短路行为

| 组件 | enabled / 开关 | 目标与数量 | 预算与前置条件 | 每轮行为与短路（返回 true 即挡住后续所有组件） | 对应源码 |
|---|---|---|---|---|---|
| **MiningComponent** | `true`（永远启用，`MiningComponent.java:28-30`） | 铜、铅、煤、沙四种矿各补到 `miningNeed`：`baseDrills` = 铜 **4**（`MINING_COPPER_TARGET`）、铅 **2**（`MINING_GATE_LEAD`）、煤 **6**（`baseDrills` 硬编码 6，:1142）、沙 **2**（:1144）；库存 ≥2×目标（煤不减）减 1，缺口大按 120s 补齐折算加台，单矿上限 `MAX_DRILLS_PER_ORE=6`（:1108-1145）；可被 `/ai miners N` 覆盖 | 跳过 `!hasOreNearCore` 的矿种；单台机械钻 `affordableDrill`(12铜) + 整线 `affordableLine` + 回本 `MAX_LINE_PAYBACK=240s`（仅已有钻机时）；`countDrills` 不含塞满且无运输邻居的钻机（:5085-5092） | 按 铜→铅→煤→沙 顺序逐个 `ensureMining`，一旦 `team.data().plans` 非空立即 `return true`（**一次只排一条矿线/一台钻机**）。`MiningComponent.satisfied(team)`：所有有矿的矿种都满足 `countDrills >= miningNeed` **或** `miningStallRounds > STALL_GATE(20)` 才算 true（`MiningComponent.java:20,54-68`） | `MiningComponent.java:33-68`、`SimpleBrain.java:1108-1189` |
| **ProcessingComponent** | `ModSettings.PROCESSING_ENABLED`（当前 true） | 石墨压机 `PRESS_TARGET=2`；硅熔炉**只建 1 台**（`structureBox(siliconSmelter)==null` 才建，无第二熔炉目标） | 队列空且 `MiningComponent.satisfied(team)`；压机预算 `canAfford(90铜)` 且核心铅 ≥ **30**；熔炉预算 `canAfford(50铜)` 且核心铅 ≥ **25**；第 2 台压机额外要求：第 1 台已在、硅熔炉已建好、核心石墨 ≥ **20**、参考煤线与已有压机距离 ≥6（`laneFarFromExistingPress`） | 先给已有压机检查出料（240s 冷却，用 `outputReachesBox` 顺流追踪，防止把压机出料带去重铺）+ `feedStructureNearby` 分煤（连续失败 `COAL_FALLBACK_ROUNDS=20` 轮后允许 `feedStructure` 另开煤线），有排队计划即 return true；压机/第 2 台压机放置用 `placeStructureNear(..., CORE_GAP=3, r=1, BELT_GAP=5, avoidTransport=true, feedItem=coal)`（要候选真能分线）；再处理熔炉：缺失时 `placePoweredStructure`（要求 `hasFueledGenerator`！即已有燃烧发电机接了煤/efficiency>0，否则返回 false 且本组件 return false 让位给后面的 PowerComponent）；已有熔炉则接硅回核心 → 沙线（`feedStructure`）→ 煤分线/20 轮兜底新线 | `ProcessingComponent.java:21-159` |
| **PowerComponent** | `ModSettings.POWER_ENABLED`（当前 true） | 燃烧发电机固定目标 **`GENERATORS = 2`**（不扩到 6 台！） | 接煤分支不要求预算（已有发电机缺煤就 `branchFromBelt`）；新建要求：队列空 + `MiningComponent.satisfied` + `canAfford(70铜)` + 核心铅 ≥ **30**；煤矿线须在核心 0–10 格内（`LANE_RANGE=10`），发电机离核心 ≥3（`CORE_GAP=3`），贴矿线 1–2 格（`BELT_GAP=2`） | ① 队列空且有已建成发电机缺煤：对第一台 `structureMissingInput` 发电机 `branchFromBelt`（在传送带格换路由器分线，不开新矿线），成功即 return true；② 不满足预算/挖矿门槛 return false；③ 数量 <2：沿最近煤矿线调 `placeGeneratorTouchingLane` 贴线格放（不贴路由器/交叉器旁），放不下则优先贴已有第 1 台放（连电网），再退回贴矿线 1–2 格 `placeStructureNear`；排上计划即 return true，数量达标返回 false 让位 Kiln | `PowerComponent.java:18-97` |
| **KilnComponent** | `ModSettings.KILN_ENABLED`（当前 true） | 玻璃窑炉 **1 台**（`structureBox(kiln)==null` 才建） | 队列空 + `MiningComponent.satisfied` + `canAfford(90铜)` + 核心石墨 ≥ **`BUDGET_GRAPHITE*2 = 60`**（保留一倍库存防吃光压机石墨）+ 核心铅 ≥ **40**；**必须已有燃烧发电机**（`structureBox(combustionGenerator) != null`，否则 return false） | 用 `placePoweredStructure(team, kiln, coreBox, CORE_GAP=3, sand, lead)` 放（内部优先沙/铅线交汇处+电力节点接力，退回贴发电机放；要求 `hasFueledGenerator`、不贴运输带、压机 2/熔炉窑炉 3 个空邻格）；有窑炉后：核心还没玻璃输入（`hasInput(coreBox, metaglass)`）→ `connectStructures` 拉回核心；再依次给窑炉 `feedStructure(sand)`、`feedStructure(lead)`，任一步有排队计划 return true | `KilnComponent.java:19-78` |

**共性位置与布线约束**（来自 `SimpleBrain` 公共原语）：
- `CORE_GAP = 3`：组件建工厂都离核心矩形边缘至少 3 格，核心周围留通道。
- `avoidTransport` / `touchesTransport`：压机要求 2 个、熔炉和窑炉要求 3 个空闲非运输邻居（`factoryFreeNeighbors`，:3757-3759），防止产物 dump 进煤矿线堵死发电机。
- `feedStructure`（:4391-4404）：先 `branchFromBelt` 在已有传送带上换路由器分线，不行且队列空时 `mineInputLine` 另开新矿线。
- `placePoweredStructure`（:3352-3366）：先 `hasFueledGenerator`（有燃烧发电机 `efficiency>0` 或已有煤输入，:3368-3382）→ `placeFactoryNearLanesWithPower`（找两种料线相距 ≤12 的交汇区、半径 5 内选格，调 `findPowerNodePath` 最多 3 个节点接力，电力距离按 **5.5 格**算，:3466-3557）→ 退回 `placeStructureNextToGenerator`（贴发电中的发电机或计划中的发电机，要求附近有 `neededItems` 矿线，:3295-3317）。

### 2.3 与 61 阶段表的映射

**有组件对应（重叠）的阶段**：
| 阶段索引 | 阶段内容 | 对应组件覆盖 | 重叠程度 / 差异 |
|---|---|---|---|
| 0, 1 | 铜矿线、铅矿线 | `MiningComponent` | **重叠**；且 `MIL=false, MINING_ONLY=false` 时阶段表本身就跳过 0/1（:530-531），铜铅目标由 `miningNeed`（4/2 基准）接管 |
| 3 | 压机煤线 | `ProcessingComponent`（`feedStructureNearby`/`feedStructure` 分线或开新线） | **重叠但方式不同**：组件优先从已有煤线分路由器支线，阶段表直接铺 2 台新煤钻；且组件不检查阶段表那台特定压机而是遍历所有压机 |
| 5, 6 | 熔炉沙线、熔炉煤线 | `ProcessingComponent`（沙 `feedStructure`、煤分线+20 轮兜底） | **重叠**；组件优先分线，阶段表强制新开 3 沙/2 煤钻线 |
| 2, 4 | 石墨压机、硅熔炉（第 1 台） | `ProcessingComponent` | **重叠**；组件多了铜铅预算（90/30 与 50/25）和就近料线放置；阶段表只按固定核心半径摆放 |
| 7, 8 | 燃烧发电机（第 1 台）、发电机煤线 | `PowerComponent` | **重叠**；`PowerComponent` 贴煤矿线放且只分线接煤，阶段表先贴熔炉放再单独 `mineToBox` 煤线 |
| 15（部分） | 第二发电机 | `PowerComponent`（目标同为 2 台） | **重叠于前 2 台**；`PowerComponent` 永不建第 3–6 台 |
| 30, 31 | 第二石墨压机、压机煤线2 | `ProcessingComponent`（`PRESS_TARGET=2` + 每台煤线检查） | **重叠但门槛更严**：组件要求先有硅熔炉且核心石墨 ≥20、离第 1 台 ≥6 格 |
| 32（部分重叠 33/34 供料逻辑） | 第二硅熔炉（2 台） | **无组件建第 2 台熔炉**；但 33/34（给熔炉补沙/煤线）被 `ProcessingComponent` 覆盖 | 33/34 重叠（组件对所有压机/熔炉遍历供料）；32 本身不重叠 |
| 35, 36, 37, 38 | 玻璃窑炉、窑炉沙线、窑炉铅线、窑炉出料 | `KilnComponent` | **重叠**；组件窑炉必须靠 `placePoweredStructure` 接电，阶段表窑炉只贴电力节点（阶段 35 在节点为 0 时卡住） |
| 53, 54（部分） | 多钻头（铜铅 4/4）、多钻头（煤沙 3/3） | `MiningComponent` 持续补矿（基准铜 4/铅 2/煤 6/沙 2，动态最高 6） | **目标数不同且持续生效**：组件不用 `ensureDrillCount` 固定目标而用 `miningNeed`；旧阶段 53/54 反而目标更低（铅 4 vs 基准 2 但煤 3 vs 基准 6） |
| （55 气动钻升级） | 气动钻机（铜铅各 1） | 不在 `MiningComponent` 内，由 `updateActive` 每轮的 `maybeUpgradeDrills`（石墨 ≥100、每轮 2 台）部分覆盖 | `MINING_ONLY=true` 时 `maybeUpgradeDrills` **也会执行**（在 `:494`，位于 `:519` MINING_ONLY 分支之前！）；但它升级的是已有机械钻而非新开线，不保证铜铅各 1 台气动 |

**完全没有组件对应的阶段表项**（即退役阶段表后必须另外安排或明确放弃的部分）：
- **第二硅熔炉（32）**：`ProcessingComponent` 只建 1 台熔炉；维护期 `maintain`（`SimpleBrain.java:2564-2567`）虽会把熔炉补到 2 台，但只在 `stage>=61` 维护期且 10s 一次的 `maintain` 里做，且是无预算检查的裸 `placeStructure`。
- **电力节点（9, 16）与电网扩容**：`PowerComponent` 只建燃烧发电机，**不主动建基础电网节点到 3 个的目标**（节点只在 `placePoweredStructure` 给熔炉/窑炉接电时按需作为中继排 1–3 个）；`ensurePowerNodes` 在组件流程里完全无人调用（仅 `maintain` 和 58/59 调）。
- **电力大扩容（21：6 台燃烧发电机）与电池（43）**：`PowerComponent` 封顶 2 台发电机（总产电 2/s），而 2 台熔炉(1.0)+2 压机(0)+窑炉(0.6)+维修器(0.6)+地面工厂(1.2)+空军工厂(1.2)+重构器(3.0)+电弧炮群(6×3.3=19.8) 等负载远超 2/s；组件体系没有电池、太阳能组件（太阳能只有 `maintain` 尾部的非军事补建和 `FreeBuilder`）。
- **水泵/蒸汽发电/水管链（39, 40, 41, 42）**：完全无组件覆盖（只在 `maintain` 且 `waterAvailable` 且非军工门控外运行）。**注意蒸汽发电机产电 5.5/s，是旧表唯一的大型电源**。
- **钛矿线（46）与钛需求**：完全无组件挖钛（`MiningComponent` 只循环 铜/铅/煤/沙）。而 Lancer（30 钛/台）、钛墙（6 钛）及地面工厂 Nova（20 钛/只）都需要钛；阶段 46 因 `ensureTitaniumLine` 用气动钻且需 55 格内有钛，本来就常跳过/失败。
- **第二矿线/分矿（18, 20, 28, 29）与多钻头硬编码补数（53, 54 特定目标）、气动钻专点（55）**：`MiningComponent` 的“单线优先并入主干/回本 240s”策略与阶段表反复 `mineToBox` 拉第二条平行线的策略不同；分矿核心（19）也没有组件建。
- **扩建核心/备用核心与核心重建（19, 20）**：`SimpleBrain.ensureSpareCore` 只在阶段 19 和 `maintain`（`team.cores().size < peakCores` 时才重建核心，:2451）触发；`MINING_ONLY=true` 或阶段表退役后若不走维护期，备用核心扩张无人做。
- **所有军工/防御/维修/扩产工厂链**：地面/空军工厂及第二座（10, 22, 49, 51）、硅/铅/石墨输入线（11, 12, 23, 25, 26, 50, 52, 57）、散射炮/双管/Lancer/电弧炮及弹药线（13, 14, 27, 45, 47, 48, 59）、维修器（17）、前线电网与墙（44, 60）——`EconomyModules` 四个组件全部不管，只散落在 `maintain` 的碎片补丁和 `FreeBuilder`（维护期太阳能+维修器，维修器还受 `MILITARY_ENABLED` 门控）里。

---

## 3. 非阶段表开关（`MINING_ONLY` / `MILITARY_ENABLED`）截断点

`ModSettings.java:38,47` 当前编译期硬编码 `MILITARY_ENABLED = false`、`MINING_ONLY = true`（都是 `public static final boolean` 字面量常量，**不是 `Core.settings` 可热改的运行时设置**，改值需改代码重编译）。其余子开关 `PROCESSING_ENABLED / POWER_ENABLED / KILN_ENABLED` 也为 `final true`（`ModSettings.java:54,61,68`）。

### 3.1 全仓 `MINING_ONLY` / `MILITARY_ENABLED` 命中点清单（阶段表本身以外）

| 文件:行号 | 所在方法 | 开关 | 跳过 / 改变的行为 |
|---|---|---|---|
| `src/mindustryai/ModSettings.java:38,47` | 常量定义 | 两者 | `MILITARY_ENABLED=false`、`MINING_ONLY=true` 默认值；注释写明是 0.6.4 / 0.6.11 临时开关 |
| `src/mindustryai/ai/SimpleBrain.java:488-492` | `updateActive` | `!MINING_ONLY` | 只有 `MINING_ONLY=false` 才调用 `ensureFactoryProduction` 和 `ensureReactive` |
| `src/mindustryai/ai/SimpleBrain.java:507-510` | `updateActive` | `!MINING_ONLY && !MILITARY_ENABLED` | 只有“非纯挖矿但军工关闭”才跑 `ensureKeyStructures`（每轮兜底裸排石墨压机/硅熔炉，无预算/料线检查）；**`MINING_ONLY=true` 时不跑**，因为那时有 `ProcessingComponent` 负责 |
| `src/mindustryai/ai/SimpleBrain.java:519-522` | `updateActive` | `MINING_ONLY` | `miningOnly`（= `EconomyModules.update`）后 return：跳过 `miningTargetsMet`、阶段表、`maintain`、`FreeBuilder`（注意 `:494` 的 `maybeUpgradeDrills` 在它之前，仍会升级钻机） |
| `src/mindustryai/ai/SimpleBrain.java:526-534` | `updateActive` | `!MILITARY_ENABLED` | 非纯挖矿且军工关闭时：先跑 `miningTargetsMet`（未满足 return），通过后 `stage<2 → stage=2` |
| `src/mindustryai/ai/SimpleBrain.java:536-546` | `updateActive` | 间接受 `MINING_ONLY` 控制可达性 | 维护期（`stage>=61`）先 `EconomyModules.update`，无计划再 `maintain` 和 `FreeBuilder.ensure`——这是 `MINING_ONLY=false` 时的维护期经济维护路径 |
| `src/mindustryai/ai/SimpleBrain.java:644-646` | `runStage` | `!MILITARY_ENABLED` | 24 个 `isMilitaryStage` 阶段直接返回 true 跳过 |
| `src/mindustryai/ai/SimpleBrain.java:1671-1673` | `ensureFactoryProduction` | `!MILITARY_ENABLED` | 直接 return：不把 `currentPlan == -1` 的 `UnitFactoryBuild` 设为 `block.plans` 里第一个 `unlockedNow()` 的单位计划 |
| `src/mindustryai/ai/SimpleBrain.java:2459-2465` | `maintain` | `!MILITARY_ENABLED` | 维护期额外补铜/铅/煤/沙钻机到 `MINING_*_TARGET`（4/4/3/3）；紧接着 `:2468-2544`、`:2626-2672` 大量 `MILITARY_ENABLED` 判断（共 20+ 处）分别控制：地面工厂供料(2468)、空军工厂重建/供硅(2478/2482)、重构器重建/供料(2491/2495)、补电弧炮到 6(2503)、地面工厂重建(2518)、前线电网(2527)、维修器(2537)、散射炮(2541)、散射炮铅弹(2626)、双管数量与铜弹药(2634/2638)、第 2 地面/空军工厂(2645/2650)、第 2 重构器(2655)、Lancer(2666)、墙(2670)。而 6 台燃烧发电机(2511)、电力节点(2522)、压机/熔炉/电池/窑炉/水泵/蒸汽(2545-2617)、太阳能(2662) **不受 `MILITARY_ENABLED` 门控** |
| `src/mindustryai/ai/SimpleBrain.java:4812-4814` | `ensureReactive` | `!MILITARY_ENABLED` | 直接 return：局势反应（防空补 scatter、地面防御补 duo、缺电补燃烧发电机到上限 `POWER_CAP=12`+太阳能、缺料 `ensureEconomy` 补熔炉/压机到 4 台上限）整体关闭；同时要求 `stage >= REACTIVE_STAGE(13)` 且 120 tick 一次 |
| `src/mindustryai/freebuild/FreeBuilder.java:68-70` | `ensure` | `MILITARY_ENABLED` | 太阳能（目标 8 块）不受门控；**维修器 `MENDER`** 只在 `MILITARY_ENABLED=true` 且队列 <32 时摆放（目标 2 台；仅统计已建成和 plans，不铺电/硅线，`ModuleLibrary.MENDER` 只是裸 `Blocks.mender`，`ModuleLibrary.java:34`） |
| `src/mindustryai/role/RoleManager.java:174-179` | `applyEnemyRules` | `!MILITARY_ENABLED` | 关掉 `rules.rtsAi`、`rules.buildAi`、`rules.aiCoreSpawn` 并 return；为 true 时 `rtsAi=true`、`aiCoreSpawn=true`（启用原版敌方 RTS 出兵） |
| `src/mindustryai/role/RoleManager.java:249-259` | `updateEnemy` | `MILITARY_ENABLED` | false 时强制把敌方 rules 的 `rtsAi/buildAi/aiCoreSpawn` 清 false；并且 `ArmyCommander.update(team)` 与 `OrderExecutor.update(team)` 只在 `MILITARY_ENABLED=true` 时调用（`:262-265`）。**注意 `SimpleBrain.update(team)` 在两种情况下都会调**（`:261`） |
| `src/mindustryai/role/RoleManager.java:279-282, 290-293, 301-311` | `updateDuel` / `applyDuelTeam` | `MILITARY_ENABLED` | 双方托管时同样：false 关 RTS/核心出兵 rules，且只对两队跑 `SimpleBrain.update`、不跑 `ArmyCommander` / `OrderExecutor`；true 时才跑军队与指令执行器 |
| `src/mindustryai/role/RoleManager.java:316-318` | `tryDuelPilot` | `!MILITARY_ENABLED` | 双方托管下不自动开启 `AvatarManager` 代打 |
| `src/mindustryai/role/RoleManager.java:371-378` | `updateAlly` | `MILITARY_ENABLED` | false 时不跑 `AllyOrders.update`（队友采矿/维修指令转建造也一并停了！尽管注释说挖矿），也不生成/接管护卫 `CompanionAI`；但 `Actuator.ensureBuilders`（`:369`）仍照常给玩家队补 Poly 工程兵 |
| `src/mindustryai/MindustryAIMod.java:43-49, 58-60` | 构造函数（`ClientLoadEvent`） | `MILITARY_ENABLED` | false 时不启动 `WorldModel.pretrainShared` 后台预训练线程（:43），也不后台预热 `ArmyTactics.network()` 神经网络（:58-60）。`LayoutTactics.trainIfNeeded`（布局网络，:61）和 `ModSettings.nnEnabled()` 的 NN v2 预训练（:64-66）**不受 `MILITARY_ENABLED` 影响** |
| `src/mindustryai/AvatarManager.java:103-105` | `update`（由 `DebugHud.java:39` 每帧 `Trigger.update` 驱动） | `!MILITARY_ENABLED` | 代打直接 return（不代玩家单位移动/攻击/辅助建造 `assistConstruction`）。`DebugHud` 按钮仍可切换 `AvatarManager.toggle()`，但 `update` 空转 |
| `src/mindustryai/ui/MainHud.java:597` | HUD 状态文本 | `MILITARY_ENABLED` | 仅显示“军队/防御：已暂停（专注挖矿）”，纯展示 |

### 3.2 顶层 Tick 组合行为对照（`SimpleBrain.update` + 外层调度）

前提：`ModSettings.buildEnabled() == true`、有核心、有 builder、定时器到点。外层 `RoleManager.update` 每帧驱动：`updateEnemy`/`updateDuel` 先 `SimpleBrain.update(team)`，`MILITARY_ENABLED` 决定是否额外跑 `ArmyCommander.update` 与 `OrderExecutor.update`。

| 阶段 | **`MINING_ONLY=true, MILITARY_ENABLED=false`（当前默认）** | **`MINING_ONLY=false, MILITARY_ENABLED=false`** | （参考）两者均 `true` |
|---|---|---|---|
| `updateActive` 前段（`:463-510`） | 派 builder（3 台基准）、跑 `Actuator.tickDispatch`、**执行 `maybeUpgradeDrills`**（石墨≥100 升级气动钻）、`BeltLedger.prune`、`reconcilePlans`。**不跑** `ensureFactoryProduction`/`ensureReactive`（因 `:488` `!MINING_ONLY`），**不跑** `ensureKeyStructures`（因 `:507` `!MINING_ONLY`） | 同左，但**会跑** `ensureFactoryProduction`（内部因 `MIL=false` 立即 return）和 `ensureReactive`（同样内部 return）；**会跑 `ensureKeyStructures`**（缺压机/熔炉就裸 `placeStructure` 排计划并 return） | 跑 `ensureFactoryProduction`（有效设 `currentPlan`）+ `ensureReactive`（`stage>=13` 生效）；不跑 `ensureKeyStructures` |
| 队列闸门（`:514`） | `plans` 非空一律 return | 同左 | 同左 |
| 挖矿与经济主路径 | 进入 `:519` `miningOnly` → `EconomyModules.update` → **只跑 4 个经济组件**（挖→加工→发电→窑炉，按组件内短路）；**永远不碰 `stage` 计数器**（`stage` 停留在初始 0 或被外部保存的值），`stageName` 一直显示“铜矿线”（除非 `stage` 已被之前非纯挖矿局推进），`completed` 永远 false | 先 `miningTargetsMet`（铜到 `miningNeed`、铅 2、煤 1、沙 1）→ `stage` 强推到 2 → 走 **61 阶段表非军事部分**：建压机/熔炉/煤沙线/发电机/节点、分矿、备用核心、6 台燃烧发电机、第二压机/熔炉、窑炉、水泵/蒸汽/水管、电池、钛线、多钻头、太阳能（跳过 24 个军事阶段） | `stage` 正常从 0 走满 0–60（含 24 个军事阶段）进入 ≥61 |
| 阶段走完后（`stage>=61`） | 不会自然到达（阶段表未推进） | `EconomyModules.update`（维护期经济交组件，与 `MINING_ONLY` 时同一套）→ 队列空后 `maintain`（10s 一次；含 `!MILITARY_ENABLED` 的 4 矿钻机补数 + 无门控的发电机 6 台/节点 3/压机熔炉及第 2 台/电池/窑炉/水蒸汽太阳能补建，跳过所有 `MILITARY_ENABLED` 包裹的军工块）→ `FreeBuilder.ensure`（补 8 太阳能，**不补维修器**因 `MIL=false`） | 维护期同样先 `EconomyModules.update` → `maintain`（含军工补建）→ `FreeBuilder`（含维修器，但裸放不拉电/硅线） |
| 外层军队与 RTS | `ArmyCommander`、`OrderExecutor`、`AllyOrders`、代打、敌方 `rtsAi/aiCoreSpawn` 全关；敌方/己方队伍原版出兵关闭 | 与左完全相同（`MILITARY_ENABLED=false` 决定外层全部军队行为） | `ArmyCommander`、`OrderExecutor`、AllyOrders、代打、敌方 RTS 全开 |

---

## 4. 军工供应链就绪度盘点（放置 vs 供料 vs 接电 vs 出兵指挥）

### 4.1 当前代码里可复用的建造/供料/接电原语分级

- **A 级（裸放置 / 只 `Actuator.queue`）**：`placeStructure` / `placeStructures`（`SimpleBrain.java:793-880`）——只查 `Build.validPlaceIgnoreUnits`、`overlapsPlanned`、`reachableNear`、`touch`（贴参考框）和 `nearFactory`（仅对 `additiveReconstructor` 生效，:865）。**不查电力、不查进料、不查核心是否有材料可负担**（只依赖工程单位开工时扣料，`affordableDrill` 只用于钻机）。`placeStructureNear`（:3685-3735）稍微严格：可加 `avoidTransport`（空邻格数）和 `feedItem`（放前干跑 `canBranchFromBelt` 确认能从附近矿线分线，:3723）。
- **B 级（放置 + 附近料线预检）**：`placePoweredStructure`（:3352-3366）+ `placeFactoryNearLanesWithPower`（:3401-3463）/ `placeStructureNextToGenerator`（:3295-3317）——要求 `hasFueledGenerator`、两种料线（`neededItems`）相距 ≤12 且候选位置离所需矿线近（`hasNeededLanes`）、不贴运输带、预留 2/3 个空邻格，**并顺带排 1–3 个电力节点计划**把电从燃烧发电机接过来。但**只自动排“节点 + 工厂”计划，不在放置函数内部把输入支线/输出线一次排齐**（输入和出料由 `ProcessingComponent` / `KilnComponent` 后续 tick 调 `feedStructure`/`connectStructures` 补）。目前调用方**只有 `ProcessingComponent`（熔炉）和 `KilnComponent`（窑炉）**，军工建筑无人调用 `placePoweredStructure`。
- **C 级（供料 / 拉带原语）**：
  - `connectStructures(sourceBlock, targetBox)` / `connectAny`（:1697-1709、:5212-5220）：从同类任一已建成 source 拉 conveyor 到 target，不建新钻机。`connectStructures` 只认 `structureBox` 返回的第一台源（多源失败时不如 `connectAny`）。
  - `feedFactories(team, factory, items...)`（:5170-5190）：硅走 `connectAny(siliconSmelter)`，石墨走 `connectAny(graphitePress)`，其它（如铅、铜）走 `feedFromDrill`（优先从已有该矿钻机拉带，不行再 `mineToBox` 开新矿，:4956-4963）。
  - `mineInputLine(block, item)`（:2958-2975）：直接给缺该物品的建筑开新矿线（`mineLine` 优先气动退机械，煤 2 台、沙 3 台、其它 1 台），**不从已有矿线分路由器**（那是 `feedStructure` 的行为）。
  - `feedTurrets(turret, item)`（:4925-4950）：优先 `feedCluster`/`tryHub`（多台炮塔围一个 1x1 路由器、共用一条钻机线，注意 `pollutingNeighbor` 禁止贴异类带），否则 `feedFromDrill`。只支持 `Item` 弹药（不能给电弧炮/Lancer 供电——它们不吃物品弹药）。
- **D 级（电网连接原语）**：`ensurePowerNodes`（补节点到 3）、`ensureStructuresNearNodes`（贴现有节点放耗电建筑，:802-831）、`findPowerNodePath`（:3470-3557，从候选耗电建筑找 1–3 个电力节点连到**燃烧发电机**，连线按 5.5 格算、不连其它类型电网）。`placeStructures` 本身**不会自动补电力节点**。

### 4.2 逐类军工设施就绪矩阵

造价/耗电/配方来源：`.tools/Mindustry-git/core/src/mindustry/content/Blocks.java`。

| 设施 | 官方造价 / 耗电 / 输入（`Blocks.java` 行号） | 当前有哪些代码会建它 | 放置逻辑 | 供料/弹药线（已接入调用处？） | 接电逻辑（已接入调用处？） | 缺口 / 风险结论 |
|---|---|---|---|---|---|---|
| **地面工厂** `groundFactory` | 50铜+120铅+80硅，1.2 电/s，3x3（:6303-6310）；plans：Dagger(10硅+10铅)、Crawler(8硅+10煤)、Nova(30硅+20铅+20钛) | 阶段 10/49；`maintain` 2518/2645；`unstickLogistics` 只补地面工厂硅线（4435） | 阶段 10：贴电力节点 1–3 touch；阶段 49/维护期：`powerReference`（最近节点框）2–6 格裸 `placeStructure(s)`。**无 `placePoweredStructure`、无空邻格/运输带避让**（除 `Build.validPlace`） | 有独立函数：`feedFactories(groundFactory, silicon, lead)`（50 维护期 2470）+ 阶段 11 `mineToBox(lead)` + 12 `connectStructures(siliconSmelter→)`。**但供料只固定硅+铅**：Crawler 需煤（未供）、Nova 需钛（未供）；且 `feedFactories` 要求硅+铅都接上才 true，不会根据 `currentPlan` 选配方供料 | **没有专门接电**：仅阶段 10 放在节点附近（靠原版电力节点激光自动连，条件是在 6 格内且无遮挡）；`maintain` 2518 放在核心 1–5 格裸放，不保证有电 | **半就绪**：放置+硅/铅供料函数已有，但电力靠“碰巧贴节点”或核心运气；当前计划生产 Dagger 时硅+铅够用（Dagger 只要硅+铅），若切 Crawler/Nova 则断料；3x3 工厂放核心旁可能堵出兵口（`nearFactory` 只管重构器离工厂远，不管工厂彼此/核心朝向） |
| **空军工厂** `airFactory` | 60铜+70铅+60硅，1.2 电/s，3x3（:6315-6321）；plans：Flare(15硅)、Mono(30硅+15铅) | 阶段 22/51；`maintain` 2478/2650 | `powerReference`（最近电力节点）2–6 格裸 `placeStructure(s)` | 阶段 23/52 和 `maintain` 2484：`connectStructures` / `feedFactories(airFactory, silicon)` **只供硅**——默认第 1 计划 Flare 只要 15 硅（够用），但如果切 Mono 还需要铅（未供） | 同地面工厂：只靠参考点在电力节点附近，无节点时 `powerReference` 退回核心（:769）放核心旁，未必通电 | **半就绪（偏 Flare）**：供硅链路齐；若 `ensureFactoryProduction` 兜底选计划，`block.plans` 第 0 个 Flare 已解锁，正好只要硅；多计划/Mono 与第二工厂无专门保障 |
| **T2 增式重构器** `additiveReconstructor` | 200铜+120铅+90硅，3 电/s，每次吃 40硅+40石墨，10s（:6337-6343）；可把 dagger→mace、nova→pulsar、crawler→atrax、flare→horizon、mono→poly 等（:6345-6352） | 阶段 24/56；`maintain` 2491/2655 | `powerReference` 2–6 格裸放；`placeStructures` 里唯一特殊规则：离已有陆/空工厂至少隔 1 格（`nearFactory`，:865,883-895） | **有完整双料函数**：阶段 25+26 分别 `connectStructures` 硅熔炉/石墨压机；`feedReconstructors`（57/维护期 2497）用 `connectAny` 给缺硅/石墨的重构器拉两条 conveyor | 只放在 `powerReference` 2–6 格附近，未验证 6 格激光距离（`powerNode` 激光半径是 **6 格**，而 3x3 重构器 `placeStructures` 的参考框中心偏移 + 切比雪夫 2–6 格很容易超出 6 格激光连线距离！）；无 `placePoweredStructure` | **半就绪**：硅+石墨供料逻辑是军工里最全的；但 3/s 电力负载大（基础 2 台发电机仅 2/s，6 台才 6/s），且放置半径 2–6 以节点中心偏移算可能断连 |
| **双管炮** `duo` | 35铜，**不耗电**，弹药铜/石墨/硅（:3276-3349） | 阶段 13（2 台）、47（4 台）；`maintain` 2634（4 台）；`ensureReactive` GROUND_DEFENSE（4835，需 `stage>=13`） | `coreBox` 2–6 格裸放 | `feedTurrets(duo, copper)`：路由器簇或钻机线供铜，支持多炮共用（48 阶段、`maintain` 2640） | 不需要电 | **就绪度最高**：放置+铜供弹闭环；只是 `ensureReactive` 补的双管没有自动紧跟 `feedTurrets`（靠 `maintain` 或阶段 48） |
| **散射炮** `scatter` | **85铜+45铅**（不是 40/25），**不耗电**，防空对地 flak，弹药铅等（:3351-3370） | 阶段 13；`maintain` 2541；`ensureReactive` ANTI_AIR（4834） | 核心 4–8 格裸放 | `mineInputLine(scatter, lead)`（阶段 14）、`maintain` 2627 `feedFromDrill`（铅） | 不需要电 | **基本就绪**：放置+铅弹药已有；但 `ensureReactive` 插队的散射炮在 `stage>=13` 后依赖 `maintain`（须 `stage>=61`）或人工供铅，**阶段 13–60 之间 `maintain` 不跑，插队多建的 scatter 没弹药的空窗期只能靠 `feedTurrets` 不管 scatter（`feedTurrets` 只在阶段 14 对 scatter 用的是 `mineInputLine`）**——确认：`feedTurrets` 调用处只传了 `Blocks.duo`（14、48、2640），从没对 scatter 调过 `feedTurrets` |
| **电弧炮** `arc` | 50铜+50铅，**3.3 电/s**，无物品弹药，只能对地（:3621,3648,3657） | 阶段 27（节点旁 2 台）、45（前线补到 6 台）；`maintain` 2503（前线补到 6） | 27：`ensureStructuresNearNodes` 贴电力节点（touch 1–3，后退 2–4）；45/维护期：`frontReference`（朝敌最远节点，无节点退核心）1–3 touch | 无需弹药 | 27 贴现有电力节点（在电力激光覆盖内较可靠）；45 前线参考节点也是沿已有节点前推（44 阶段先推电网） | **中等**：逻辑自洽但**严重依赖先有电力节点 + 44 前推电网 + 充足发电容量**；2 台燃烧发电机(2/s) 连 1 台 arc(3.3/s) 都带不动。`ensureStructuresNearNodes` 在没有任何电力节点时直接 false 卡 301 次 |
| **Lancer** `lancer` | **60铜+70铅+60硅+30钛**，**6 电/s**，无弹药、只对地（:3580,3593,3600） | 阶段 59；`maintain` 2666 | `ensurePowerNodes` 后 `ensureStructuresNearNodes(lancer, 2)` 贴电力节点放 | 无需弹药 | 贴现有电力节点 | **弱**：钛依赖在组件里无人挖（46 钛线若被跳/失败，核心钛常不足 30）；6/s 耗电单台就超过 2 台基础发电机；纯旧表硬编码顺序，无独立组件 |
| **维修器** `mender` | 25铜+30铅，**0.3 电/s**，硅是可选 boost（:1922-1931） | 阶段 17（2 台）；`maintain` 2537；`FreeBuilder.ensure`（仅 `MIL=true`） | 阶段 17/维护期：电力节点附近 touch 1–5（要求已有节点）；`FreeBuilder`：核心周围半径 2–24 逐圈找空地，**不管离节点/发电机多远** | 不需要（硅仅 boost，代码不供硅） | 阶段 17/维护期：靠贴节点；`FreeBuilder` 裸放**基本不通电**（核心周围 2–24 格随机空地，除非核心自身电网覆盖——核心不能给电，只能由核心自带 power graph? 核心不发电只导电相邻，FreeBuilder 不查） | **弱（尤其 FreeBuilder）**：`FreeBuilder` 注释声称“连线走 `LayoutPlanner#route`”，实际 `FreeBuilder.place` 只调 `Actuator.queue` 摆单个方块（`FreeBuilder.java:78-103`），完全没有接线 |
| **电力节点** `powerNode` | 2铜+6铅，laserRange 6、maxNodes 10（:2483-2488） | 阶段 9（1 台）、16（补到 3）、44/58/59；`maintain` 2522；`placePoweredStructure` 内部 `findPowerNodePath` 中继 | 裸放或 `ensureStructuresNearNodes` 邻近扩展；`findPowerNodePath` 严格按 5.5 格间距 BFS 找 ≤3 节点连到燃烧发电机（含计划中的发电机） | 不需要 | 节点自身即电网 | **基础可用**：`findPowerNodePath` 很扎实，但**只服务于 `placePoweredStructure`**，军工厂/电弧炮群/维修器都没用上它 |
| **电池** `battery` | 5铜+20铅，缓冲 4000（:2510-2513） | 阶段 43、维护期 2555（目标 3 块） | `ensureStructuresNearNodes(battery, 3)` 贴节点放 | 不需要 | 贴电力节点 | 仅旧表/维护期裸逻辑，无组件 |
| **燃烧发电机 / 电力扩容** | 25铜+15铅，产 1.0/s（:2523-2525） | `PowerComponent`（2 台）；阶段 7/15/21（2→6 台）；`maintain` 2511（补到 6）；`ensureReactive` POWER（补 +2 到 `POWER_CAP=12`） | 组件：贴煤矿线格放；阶段/维护：`ensureGenerators` 贴上一台发电机 1–4 格 | 组件用 `branchFromBelt` 分线；`feedGenerators` 用路由器簇或 `mineLine` | 相邻贴放自动并网或节点连接 | 组件（2 台）与旧表/维护（6 台）**两套目标冲突**：组件运行期只要 2 台已达标就返回 false，不扩 6 台 |
| **太阳能** `solarPanel` | 10铅+8硅，产 0.12/s（:2619-2621） | 阶段 58（8 块）、维护期 2662、`FreeBuilder.ensure`（8 块）、`ensureReactive` POWER | 节点旁（阶段/维护）或核心周围空地（`FreeBuilder`） | 不需要 | 节点旁可靠；`FreeBuilder` 不查接电 | `FreeBuilder` 放置同样可能离电网远 |
| **水泵 / 蒸汽 / 水管** | 泵 15铜+10玻璃；蒸汽 35铜+25石墨+40铅+30硅、5.5 电/s、水 0.1/s（:2300,2555-2558） | 阶段 39–42、维护期 2601–2617 | 泵必须放真实水格；蒸汽必须贴电力节点 touch 1–3 | 蒸汽煤线 `mineInputLine` / `mineToBox`；水管 `conduit` 连接泵与蒸汽（核心玻璃≥20 才铺） | 蒸汽贴节点放，泵不需要电（`mechanicalPump` 无 `consumePower`） | 整条链只在阶段表和 `maintain` 里，无组件；蒸汽的 5.5/s 电力是军工最现实的扩容电源，但依赖玻璃链先通 |

### 4.3 单位生产如何配置（`ensureFactoryProduction` 与原版机制）

源码：`SimpleBrain.java:1666-1691`（调用点在 `:488-489`，受 `!MINING_ONLY` 外层包裹和内部 `MILITARY_ENABLED` 双重门控）：
1. 遍历 `team.data().buildings` 中的 `UnitFactoryBuild factory`。
2. **只处理 `factory.currentPlan == -1` 的异常兜底情况**（注释：某些建造路径不触发 `created()`，导致 `currentPlan=-1` 工厂不收料）。正常由玩家/原版 `created()` 初始化的工厂 `currentPlan` 已经是 0，不会改动。
3. 在 `factory.block.plans` 里按顺序找第一个 `plan.unit.unlockedNow()` 的单位，直接给字段赋索引 `factory.currentPlan = i`（不是调 `factory.setPlan`/`rebuild`，也不清空已有进度），打 `factory-plan` JSONL 日志。
4. **没有任何“按兵种缺口/编队需求选择 Dagger 还是 Crawler、Flare 还是 Mono”的逻辑，也没有给工厂下达额外排产队列**（原版 `UnitFactory` 是自动循环生产 `currentPlan` 对应单位，只要材料与电力够就持续出，直到单位上限）。
5. T2 单位升级不靠工厂，靠 `ArmyCommander` 指挥地面单位**自己走进 `additiveReconstructor`**（见下）。

### 4.4 `ArmyCommander` 对军队/指挥对象的期望

源码：`src/mindustryai/ai/ArmyCommander.java`（由 `RoleManager.java:263,280,291` 在 `MILITARY_ENABLED=true` 时每帧调用，内部 `cmd.timer.get(0, 90f)` 即每 1.5 秒决策一次）：

- **筛选可控战斗单位**（`ArmyCommander.java:142-148`）：`unit.isValid() && unit.isCommandable() && unit.type.buildSpeed <= 0f && (unit.type.targetGround || unit.type.targetAir)`。
  - 含义：**工程单位（builder，buildSpeed > 0）和纯运输/采矿 Poly（buildSpeed > 0 或 targetGround/targetAir 视类型，Mono buildSpeed>0 所以被排除）不算军队**；工厂必须产出 Dagger/Crawler/Flare 这类 `buildSpeed==0` 且能攻击的战斗单位才会被 `ArmyCommander` 接管。Monos 被排除在战斗军队外（不会干扰矿区）。
- **不直接管理生产**：`ArmyCommander` 不检查工厂存在与否、不催建工厂、不修改 `factory.currentPlan`；它假定场上已经有（或将来会有）上述战斗单位，统计数量 `cmd.army` 后交给 `ArmyTactics.decide`（神经网络，输入军队数×难度、威胁数、核心近期受击、敌核心是否存在、平均血比、核心血比、核心铜/硅库存，`:176-182`）输出 ATTACK / DEFEND / GATHER。
- **玩家/LLM 指令优先**：`OrderBus.current(...)` 非 AI 指令可强制 ATTACK（需 `cmd.army > 0` 且 `enemyCore != null`）/DEFEND/GATHER（:191-206）；`attackMin = Math.max(ArmyTactics.ATTACK_MIN_ARMY, ModSettings.targetArmy())`（:208），`/ai attack off` 把 ATTACK 改回 GATHER（:263）。
- **原生 CommandAI 执行移动/攻击**（:358-370）：给每个战斗单位设 `unit.command()`（原版 `CommandAI`）的 `commandPosition`（进攻指敌核心、防守指最近攻击者/核心、集结指 `core` 朝敌方向前移 `RALLY_OFFSET` 的集结点）和 `commandTarget`。不设置 `UnitCommand` 特定命令时沿用各命令默认类型（进攻配 `commandTarget(enemyCore, false)`）。有玩家编队命令的单位跳过（同文件后段）。
- **T2 升级依赖重构器 + 电力 + 40 硅/40 石墨**（`ArmyCommander.java:298-336, 384-413`）：
  - `findReconstructor` 只认 **`Blocks.additiveReconstructor`**（`:386`）的第一台（找到即返回，不看其他重构器）。
  - 触发条件：`reconstructor != null && reconstructor.payload == null`（当前没有正在重构的单位）且 `canRunUpgrade`：电力 `reconstructor.power.status >= 0.01f`（:405，即要接在电网上且电力满足率 >0；严格说只查 `status < 0.01f` 返回 false，所以极低供电也会放行但生产极慢）且库存有 **`40 × buildCostMultiplier` 的硅和 40 × 倍率的石墨**（:409-412，用 `reconstructor.items` 自己仓库里的存货判定）。
  - 选人：遍历 `units`（即上面筛出的战斗单位，排除工程单位），`unit.health >= unit.maxHealth*0.6f && reconstructor.hasUpgrade(unit.type)`（:304），且 `!anyUnitEntering(units)`（没有别的单位正在进重构器）→ 给该单位下 `UnitCommand.enterPayloadCommand` 并设目标位置为重构器坐标，然后清掉 `cmd.commanded` 标记防止旧位置命令覆盖（:321-335）。
  - **重要推论**：如果军工恢复但只建工厂不建重构器（或重构器没电/没接上硅石墨线），军队照常由 `ArmyCommander` 指挥作战（T1 海），只是永远不升级 T2；反之若工厂不出兵（例如 `MINING_ONLY=true` 跳过工厂阶段或 `currentPlan=-1` 未修），`cmd.army == 0` 时 `ArmyCommander` 不会生成任何免费单位，只会空跑（`cmd.army` 为 0 时 ATTACK 也不会生效，`canEnter` 循环也没有对象）。

---

## 5. 给 Ticket 05（统一组件化建造管线 / 旧阶段表退役 / 军工恢复）的关键架构约束

1. **双开关正交但非完全对称**：`MINING_ONLY` 决定“是否碰阶段表与维护期”，`MILITARY_ENABLED` 除了挡 24 个阶段，还在 `RoleManager`、`AvatarManager`、`MindustryAIMod`（网络预训练）、`FreeBuilder`、`maintain`、`ensureReactive` 等十余处独立门控。只把 `MINING_ONLY` 改回 `false` 而保留 `MILITARY_ENABLED=false`，会立刻激活一批**非军事的旧阶段**（21 扩 6 台燃烧发电机、28/29 第二铜铅线、30/32 第二压机熔炉、39–43 水蒸汽电池、46 钛线、58 太阳能），造成与组件经济的铜/铅/石墨争夺（这正是当前 `MINING_ONLY=true` 要躲开的）。
2. **队列全局串行瓶颈**：阶段表要求 `team.data().plans.isEmpty()` 才推进（`SimpleBrain.java:514`），组件里 `ProcessingComponent`/`PowerComponent`/`KilnComponent` 也大多要求队列空，而 `MiningComponent` 排队计划后会 return true 独占一轮。若把军工做成新 `EconomyComponent` 挂进 `EconomyModules`，必须遵循 `EconomyComponent.update` 的契约（`EconomyComponent.java:25-30`）：没排上事要返回 false 让位给后面组件，且挖矿 `MiningComponent.satisfied` 是现有下游组件共同的入场门，军工组件若也绑死 `satisfied` 会在矿线受阻 20 轮以上才被放行。
3. **电力容量与连接缺口是军工恢复的首要硬约束**：组件发电上限 2 台燃烧发电机 = **2.0/s**，而一台地面工厂 1.2 + 空军工厂 1.2 + 硅熔炉 0.5×N + 重构器 3.0 + 电弧炮 3.3×N（6 台 19.8）+ Lancer 6.0×2。现有军工阶段几乎全用 `placeStructure`（裸放）或“靠近 `powerReference`”代替真正接电；新军工组件应复用 `placePoweredStructure`/`findPowerNodePath`（5.5 格间距、≤3 节点接力、要求 `hasFueledGenerator`），并把“发电扩容目标（至少扩到 6 台燃烧或恢复 5.5/s 蒸汽链）+ 电池”纳入军工前置，而不是沿用 21 阶段的固定位置。
4. **材料与供料缺口**：挖钛无组件（Lancer 30钛、Nova 20钛、钛墙都吃钛）；`feedFactories` 固定给地面工厂供硅+铅（默认 Dagger 正好够；若切 Crawler 需煤、Nova 需钛）、给空军工厂只供硅（Flare 够、Mono 差铅）；散射炮的弹药补充没进 `feedTurrets` 的定期维护（`maintain` 只在 `stage>=61` 跑，阶段中途 `ensureReactive` 插队建的 scatter 会缺铅弹）。工厂计划目前只靠 `ensureFactoryProduction` 在 `currentPlan==-1` 时选第一个 `unlockedNow()` 的计划（默认 Dagger / Flare），且该方法还被 `!MINING_ONLY` 外层包住——若新管线在纯组件模式下不出工厂或改了队列，要保证生产计划初始化和按需供料绑定。
5. **位置与防呆约束**：新组件工厂遵循 `CORE_GAP=3`、`touchesTransport` 禁贴带、压机 2/其它 3 个空邻格、`canBranchFromBelt` 放前干跑分线、`routerSafeNextTo`（防路由器吞工厂输出）和 `nearFactory`（重构器别堵工厂出兵口，同样新工厂也别互相贴死出兵口）。`FreeBuilder` 目前名不副实（只裸放单块，不接电不接带），不能把军工模块直接丢给 `FreeBuilder.place`。
6. **外层联动不可漏改**：恢复军工时仅改 `SimpleBrain` 阶段表不够——`MILITARY_ENABLED` 仍为 false 时，`ArmyCommander`/`OrderExecutor`（`RoleManager:262,279,290`）、`WorldModel`/`ArmyTactics` 预训练（`MindustryAIMod:43,58`）、代打（`AvatarManager:103`）、敌方 RTS（`RoleManager:174,249,301`）和 `AllyOrders` 都还是关的。若 Ticket 05 希望“组件化经济 + 独立军工开关”，应把军工建造组件的启用条件与军队指挥/RTS 开关拆开或明确统一为一个新设置项（并把 `final` 编译期常量改成可读设置的开关）。
