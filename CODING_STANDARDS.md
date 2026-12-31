# CODING_STANDARDS — 评审 agent 用的仓库规则

> 实现阶段不读本文件；评审阶段（code-review）以本文件为准。
> 机械可检的规则已做成 `test-ai.ps1` 里的静态守卫（FAIR GUARD / PS PARSE GUARD），
> 这里只放守卫替代不了的判断题与守卫本身的出处。

## 静态守卫（已自动化，评审时不必重复人查）

| 守卫 | 位置 | 拦截内容 |
|---|---|---|
| `FAIR GUARD` | `test-ai.ps1` | 正式路径（`act/ai/role/observe/order/llm/nn/freebuild/sim/server`）出现 `.spawn(`（白名单：`Actuator.spawnDebugBuilder` 内部一行）、`ensureBuilders(`、`rtsAi/buildAi/aiCoreSpawn = true` |
| `PS PARSE GUARD` | `test-ai.ps1` | 任意 `*.ps1`/`*.psm1` 在 PowerShell 5.1 解析失败（含中文无 BOM） |
| `String.format` 守卫 | `test-ai.ps1`（FAIR GUARD 内） | 正式路径 `String.format(...)` 格式串里混 arc `@` 占位符（会抛 `IllegalFormatConversionException`，工单 04 实录） |
| `SCHEDULE PUBLIC GUARD` | `test-ai.ps1`（复盘 07） | `schedule/` 的 `public static` 方法在 `src/` 里除声明外没有调用点（规则 8 的机械版；只有测试在用的"死模型"直接 FAIL） |
| `COMPONENT STATE GUARD` | `test-ai.ps1`（复盘 08） | 组件用"队列非空"冒充 `BuildState.QUEUED`（`plans.isEmpty() ? QUEUED` 三元式与 `if(!plans.isEmpty()) ... return QUEUED` 块两式；spec:103 应为 before/after 计划数快照对比） |
| `TICKET STATUS GUARD` | `test-ai.ps1`（复盘 10） | 实施票 `Status=done` 但正文仍有 `- [ ]`（状态与验收项矛盾——工单 10 两轮评审后 Status 仍写 done 而 2 项未勾选）。`done` 必须全 `[x]`；未达成的票写 `partial` 并在票内说明归属 |
| `UNUSED IMPORT GUARD` | `test-ai.ps1`（复盘 10） | `src/` 下形如 `import a.b.C;` 的单类 import 在正文里没有 `\bC\b`（javac 不报；工单 10 两轮评审各抓一次：新增的 `arc.util.Log`、删 `heldCopper` 后遗留的 `mindustry.content.Items`）。通配与静态 import 不在此列 |
| `TICKET EVIDENCE GUARD` | `test-ai.ps1`（复盘 10 / #2） | 票面的 `<!-- evidence: log=<harness 目录后缀> presses=0 smelters=2 route=4 violations=0 deadlock=true -->` 与日志实际不一致（用 `Get-EconLogSummary` 复算）。工单 10 曾从旧日志抄"压机 1 台"而引用日志是 0 台；日志已不在 `%TEMP%` 时不判 FAIL（SKIP） |

提交前守卫：`git config core.hooksPath .githooks` 一次让每次 commit 先跑 `test-ai.ps1 -Quick`（七条守卫 + AiBrainTest，跳过 NN 训练），有 `src/` 变更时再跑 `gradle compileJava`（`test-ai.ps1` 不编译 `ai/` 包，复盘 09）；`--no-verify` 可跳过 WIP 提交。

## 判断题（评审时逐条过）

### 1. 一票否决判定器必须先有离线测试（工单 04 硬规矩）
任何"判定器/守门员"类逻辑（死锁检测、验收门禁、三态返回判定）在接上无头跑局**之前**，
窗口/阈值状态机必须抽成无游戏类型依赖的纯类（参照 `server/DeadlockRules.java`），
输入全部为基本类型、可注入 tick 与快照，并在 `tools/ai-test/AiBrainTest.java` 覆盖：
每个规则的触发路径 + 豁免路径 + "前一帧正常/本帧异常"的窗口语义。
反例（工单 04 实录）：规则①每帧清窗变成死代码、规则③ format 串混 `@` 命中即抛异常——
4/5 条规则首次提交时是坏的，靠整轮无头矩阵才能发现，代价极高。

判定细则（工单 05 实录补充）：
- **每个 public 状态机方法/第二入口分支**必须有直接调它的测试（工单 05 实录：owner
  追加分支 0 覆盖，而那是唯一真 bug）。
- **预算/阈值类断言的期望值必须从 spec 数字独立推导**，并在测试注释里写明算式
  （如 `// core 80: 80-60=20 < 30 拒绝`），不得心算实现行为——工单 05 三个测试
  失败轮次全是期望值算错。
- **写测试前先把 spec 规则原文抄进测试注释**（如 `// spec:110 基础加工首台核心链`）：
  抄的时候自然会暴露实现没覆盖的口径（工单 05 出现 3 处：首台限定/大规模限定/轮转接缝），
  在评审前而不是评审时登记口径差异。
- 断言禁止恒真形态（`== false || true` 之类复制粘贴残渣）；`test-ai.ps1` 结尾会输出
  `测试用例总数` 汇总行，写工单/docs 时直接抄这一行，不要自己数。

### 2. 并行 runner 脚本的 per-run 判定取自完成对象
runner 脚本（`harness-econ.ps1`、`test-server-matrix.ps1`）里，完成回调/逐局判定/上报
必须取自完成的 handle 或结果对象（`$h.Tag` / `$res`），不得引用外层枚举变量 `$r`
——`$r` 在并行等待循环里是最后一次 dequeue 的残留值（工单 04 实录：Canyon 门禁
误挂到所有局）。

### 3. 测试钩子的每帧工作必须有节拍
无头测试钩子（`server/` 包，`Trigger.update` 每帧被调）里的扫描类工作
（全建筑遍历等）必须节流到固定节拍（60 tick）或 Interval；每帧全量扫描
是性能回归也是"窗口被每帧清零"类 bug 的温床。

### 4. 日志格式是 Java ↔ PowerShell 的隐式契约
`[aimining]` 采样/done 行的格式串（Java）与解析正则（`test-server-matrix.ps1`、
`EconHarness.psm1`）必须同步改；评审看到任何一边改动而另一边没动时必须标记。
解析正则禁止对精确时刻（如 `t=600s`）硬编码——加速下采样触发点会过冲，用区间。

### 5. 门禁与报告字段要分层
跑批报告（`test-server-matrix.ps1`）里，"该局 FAIL" 只能由**已实现的门**触发；
未实现/部分近似口径（如 Canyon 石墨"累计产出"用 final 库存近似）必须在
`docs/headless-harness.md` 标注为已知近似，不得在报告里伪装成完整口径。

### 6. 文档优先级：spec 原文 > 票面 > docs
工单完成后，对 spec 原文逐条 diff 票面与 docs 措辞（工单 04 实录：docs 把
spec 的"铜/铅/煤"丢成了"铜/煤"）。口径近似必须在两处都显式标注。

### 7. 测试布景的放置与门控（AGENTS.md 同款，评审复核）
布景只允许在 `src/mindustryai/server/`（无头）或 `src/mindustryai/debug/`（调试面板），
须系统属性门控并注明"测试布景"；正式包不得直接 `create`/`add` 单位。

### 8. 新增 public 符号必须有生产调用点或明确删除标记
工单内新增的 public 方法/字段/常量，必须在同一张票内有生产调用点，或注释写明
"票 N 使用、何时删除"。只有测试在用的模型是死模型——离线测试会覆盖与生产并行的
另一份实现，给出虚假的覆盖信心（工单 06 实录：`BuildPreset.State` 曾只被测试使用，
`ModSettings` 自己重写了一套；`EconomyModules.componentEnabled/entries`、`legacyPipeline()`
曾零调用）。评审时 grep 新 public 符号的调用点。

### 9. 阶段表这类"编号 ↔ 语义"的映射必须同表存放
阶段编号（如 0..60）与它的名字/组件归属分处两个文件时，调整顺序不会让编译失败，
只会悄悄错位（工单 06 实录：stage 47/48 被误归 `UNIT_FACTORY`，注释写成 26 个
实际 24 个军事阶段）。做法：把名字与归属放在同一张纯 Java 表（`StageGates.NAMES`
+ `componentFor`），数量从表长派生，并加一条离线断言核对长度与空项。

### 10. 查表的默认分支不能静默兜底
按编号/枚举取值的表（造价、阈值、配置）如果写 `default -> <小值>`，新增的编号会被
当成那个小值悄悄放行（工单 07 实录：`stageCostCopper` 的 `default -> 12` 把 1000 铜的
扩建核心当 12 铜预算放行）。做法：默认分支 `throw`（带编号与名字），并写一条
**遍历全部合法编号**的测试——新增编号忘了登记就会红。

### 11. 评审对象是提交，不是"评审期间还在变的工作区"
code-review 对着一个固定提交（`git log <base>..HEAD`）跑，并且在评审结束前不要继续改
工作区：否则评审报的是旧代码，实现已经修掉一半，两份结论对不上（工单 07 实录：
两个评审各跑 ~30 分钟，期间工作区已修掉它们报的问题，只能逐条对账）。
要么先提交再评审，要么评审期间只读。
评审中建了临时 worktree（如基线对比用的 `git worktree add`）的，报告末尾登记路径，
评审结束即删（工单 08 实录：`_base08`/`_t08a` 残留在 `D:\xiaorui\`，主代理收尾才发现）。
派评审的 focus list 控制在 ≤5 条、并要求"单条消息内交最终报告"（工单 08 实录：
10 条 focus list 让两个评审各跑 ~50 分钟、需两次催收才收尾）。

### 12. 一票否决判定器的输入不能穿过缓解措施
限频、退避、缓存这类抑制器如果挡在判定器前面，判定器就永远看不到风暴（工单 09
实录：`WarnThrottle` 上限 4 次，而 `ROUTE_STORM` 要 30 秒内 >4 次才触发——两处
`noteRouteFail` 都包在 `routeWarnThrottle.allow(...)` 里，规则在生产路径已不可达，
投票的"ROUTE_STORM=0"变成必然）。做法：喂原始事件，抑制器只管日志/动作；
确需保留不可达规则时，在票面与 `docs/headless-harness.md` 写明现状与保留理由。

### 13. 评审子代理失败就换模型改派，不要原样重试
评审返回 `RATE_LIMIT` / `QUOTA_EXCEEDED` 时立即换一个已授权的免费兜底模型改派
（工单 09 实录：第一次等 1h40m 才收到 `RATE_LIMIT` 且无报告，第二次换渠道又
`QUOTA_EXCEEDED`）；仍拿不到报告就主代理补该轴，并在最终回复写明"未获得独立评审"。
