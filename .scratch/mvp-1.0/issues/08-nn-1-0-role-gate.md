# NN v2 在 1.0 的职责边界与准入门禁

Type: grilling
Status: resolved
Blocked by: 03

## Question

根据 NN 游戏内实际接入度调研与真实环境评测可行性结论，锁定 NN 在 1.0 的位置：
1. 四个动作头（build / army / target / layout）中，1.0 允许开启并参与游戏决策的是哪几个？每个头作用在哪一层（宏观建议覆盖规则 vs 直接决定组件选择 vs 仅控制军队姿态/目标）？如果调研发现离线 98% 胜率与游戏内实际接入存在落差（例如 build 头在游戏内根本没接），1.0 是否值得补齐 build 头接入，还是 1.0 只开放已验证的 arm/target 部分？
2. 真实环境准入测试怎么跑（专用服务器对局评测 / 其他可行通道）：对局对手是谁、跑多少局/多长时间、胜率或局势不劣于规则基线的具体阈值、回退率与非法动作上限、单次推理与单 tick 耗时上限是多少才算“不卡主循环”。
3. `PolicyGate` 回退与观测一致性的硬要求：哪些特征漂移或缺失属于“必须立即回退规则”的情况；人类录制权重 `nn-v2-human.bin` 与规则教师权重 `nn-v2.bin` 在 1.0 默认加载哪一份（或都不随包发布、保持默认关闭）？
4. NN 相关的训练迭代（如补钛/钍动作、加建筑数量/矿点空间特征、微操头）哪些明确放到 1.0 之后。

输出决议：1.0 开放的 NN 头与决策接口、准入门禁测试方案与通过数值、默认加载策略、明确不做的 NN 扩展。

## Answer

用户确认：`all yes`（Q1–Q4 全部接受推荐方案）。所有评测均在**后台无头服务器**进行，绝不启动图形窗口。

### 1. 1.0 开放的 NN 头与决策接口（Q1 yes）

- **1.0 只开放 `army` 一个宏观头**，作用层限定在 `ArmyCommander` 的宏观姿态建议（`GATHER` / `DEFEND` / `ATTACK` / `RETREAT`）：
  - 生效前提：`nnEnabled() == true`、网络权重已就绪、`cue == null` 且 `!commanded`（无玩家/LLM 非 AI 来源 `OrderBus` 指令覆盖），并受玩家 `/ai attack` 开关约束；微观寻路、开火、单位移动坐标继续交给原生 `CommandAI`，NN 永不干预。
  - **修正映射与硬性安全下限**：
    - `RETREAT` 不再并入 `DEFEND`，而是映射到撤回核心/维修器区域休整的位置逻辑（与票 07 撤退休整方向一致）；`GATHER`→`GATHER`、 defender→`DEFEND`、`ATTACK`→`ATTACK`。
    - `ATTACK` 只有在**票 07 硬下限与动作掩码同时满足**时才允许被采纳：可战斗单位数 ≥ `attackMin`（默认 `max(8, targetArmy())`）、`enemyCore != null`、核心最近 5 秒未挨打（`!core.wasRecentlyDamaged()`）、参战平均血量 ≥60%；`/ai attack off` 时禁止输出 ATTACK（自动防御仍工作）。网络无权越过安全下限发起裸攻。
  - **规则回退对齐**：传入 `PolicyGate` 的 `ruleActions` 由票 07 的**当前规则姿态**直接映射为 `army` 头兜底动作（不再硬编码 `HOLD / ArmyTactics / NONE / DIRECT` 让 `army` 与 `ArmyTactics` 两套不一致；未开放头填当前有效值占位、不消费）。
- **门控只看启用头（禁止连坐）**：`PolicyGate.Config` 增加启用头掩码（`activeHeads` / `boolean[] active`），`decide` 只对 `activeHeads` 中为 true 的头（1.0 仅 `army`）做 argmax 合法性检查与 `minConfidence` 置信度检查；未开放的 `build` / `target` / `layout` 头的输出与置信度**绝不参与是否回退的判定**，也绝不写入任何游戏建造或布线逻辑。
  - **掩码内先屏蔽非法项再算置信度**：对启用头在读取 top 概率前先按 `Mask` 屏蔽非法动作（将非法项概率置 0 后重新归一化），避免出现“兵力不足想选 ATTACK 被判 ILLEGAL 回退”的假性高回退；若启用头掩码下全部动作均非法，则由调用方 `ArmyCommander` 维持当前合法状态并回退规则。
- **明确 1.0 不消费其余三头**：`build` 不写入 `TeamData.plans` 或组件管线；`target` 不改行军目标；NN v2 `layout` 不接布线（游戏内原有 `brain.LayoutTactics` 逻辑保持原样，不受 `nnEnabled` 影响）。`DecisionRecorder` / `DatasetExporter` 默认关闭，仅在显式开启记录开关时写真实对局数据（供 1.x 重训）。
- 文档与 HUD 宣传纪律：不得以离线 `NnBattleArena` 的 94%/98% 胜率宣传游戏内 NN 强度。

### 2. 特征口径统一与 `PolicyGate` 硬规则（Q2 yes）

- **单一归一化常量源**：在 `NnWorldView`（纯 Java 模块）内定义唯一的 `NORMS` 分母表与字段语义，游戏 `NnWorldViewBuilder` 和训练侧（`NnBattleArena.viewFor`、`RuleTeacher` 采样）**共用同一构建/归一化函数或常量表**，消除当前资源分母 6～16.7 倍差异。
  - `WAVE` 维（1.0 主验收 `waves=false`）在训练与游戏内统一固定为 **0**（不删维，保持 38 维向量长度与网络结构兼容）。
  - `ARMY` / `ENEMY` / `ARMY_RATIO` 口径统一：己方统计可指挥战斗单位口径明确，敌方统计限定统一的可探测范围（核心 `THREAT_RADIUS` 或明确一致的观测范围），训练采样侧同步使用同一统计函数，消除“敌远处大军不计入导致 ratio 虚高”。
- **`PolicyGate` 跳变与硬回退**：
  - `minConfidence` 默认 **0.55**，只针对启用头（`army`）的掩码内归一化 top 概率判定。
  - `maxFeatureJump` 保持 **0.45** 用于连续数值型特征，**二值/布尔标志位（如 `CORE_DAMAGED` 0↔1 等状态翻转维）排除在跳变检测之外**；触发连续特征剧变回退时执行规则姿态并 `accept(features)` 更新基准，不连续锁死。
  - **硬回退情况（立即回退规则并写明原因）**：权重未加载/文件损坏、`features` 为空或长度不符、含 `NaN`/`Infinity`（发现 NaN 时**绝不写入 `state.lastFeatures`**）、推理过程抛异常。把当前 `NnPolicy.loadOrPretrainAsync` 里静默吞异常（`catch (Throwable ignored)`）改为输出 `Log.warn` + `JsonlLog` 事件（限频一次）。
- **状态隔离（双方托管与同 JVM 评测前提）**：将 `NnPolicy` 全局单个静态 `PolicyGate.State` 改为**按 `Team` 分桶的 `Map<Team, PolicyGate.State>`**（带清理 `resetForTeam` 防止长局/读档泄漏），使同一 JVM 两队各自评测互不影响；确认 `MultiHeadNetwork.predict` 无可变共享临时缓冲，若有则加同步或按实例缓冲。
- **1.0 权重加载与预训练策略**：
  - `nnEnabled` 默认 **false**；权重文件**不强制打进默认 jar**（默认零额外下载与零后台 CPU 占用）。
  - 加载优先级：`ModSettings` 显式指定模型路径 > 用户数据目录 `mindustry-ai/nn-v2.bin`；**移除默认优先加载 `nn-v2-human.bin` 的逻辑**（`nn-v2-human.bin` 只微调了不开放的 `build` 头，除非玩家显式指定路径否则不自动加载）。
  - **取消“文件不存在时默认后台预训练 1200 随机样本弱克隆权重并标 `ready=true`”的行为**；只有玩家显式放置权重文件或执行专门命令/动作（如 `/ai nn train`）时才触发离线式后台克隆预训练，且预训练期间 `ready=false` 继续用规则。
  - 日志与 HUD 明确显示：`NN：关闭` / `NN：brain=nn (来源文件) 回退率X%` / `NN：回退规则（原因）`；`PolicyGate.State` 的四类回退计数暴露只读 getter 供测试采集。

### 3. 真实环境准入测试（Q3 yes，全部后台无头）

- **测试入口与运行方式**：新增专用服务器测试驱动（与正式玩法隔离，如 `ServerDuelTest` 由 `-Dmindustryai.serverDuelTest=true` 激活），只以无头方式运行（独立临时 `config` 目录、独立非 6567 端口、多进程并行 3–4 实例）；**绝不启动图形窗口**。测试规则：`waves=false, pvp=true, attackMode=true`，覆盖 `ServerControl.gameOverListener`（避免官方默认自动换图）或直接监听 `GameOverEvent` 记录胜负。
- **对局配置与样本量（主门禁）**：本 mod AI 对镜像规则基线——两队使用完全相同的 1.0 组件管线（默认 `full-military` 预设），一队 `nnEnabled=true`（只放行 army 头），另一队 `nnEnabled=false`（纯规则基线）：
  - **地图与轮换**：至少 **3 张对称或镜像均衡地图**（可用固定种子的对称测试地图或带 `MirrorFilter` 的官方图），每张地图跑 **12 局**（NN 队轮换分配 `sharded` 和 `crux` 消除出生点偏差）= **共 36 局**。
  - **局时上限与胜负判定**：每局最长 **30 游戏分钟（108,000 逻辑 tick，按 `state.tick`）**；一方核心全毁触发 `GameOverEvent(winner)` 记胜负；满 30 分钟未分核心存亡时按 tie-breaker 顺序判定（① 核心剩余血量比例更高者；② 累计摧毁敌方建筑+单位数/价值更高者；③ 核心资源库存总价值更高者；仍相同记平局，胜率平局计 0.5）。
  - **进程隔离复核**：36 局主要利用已按队隔离的 `PolicyGate.State` 在单 JVM 内跑两队以节省开销，但**至少额外跑 4 局“双进程跨 JVM 对局”**（两个独立服务器进程组队对战或各自跑独立基准对局对比指标）确认跨进程表现一致（若跨 JVM 直接对战在 headless 下联机握手复杂，可用“同图同种子双进程分别对同一规则 AI”的结果一致性替代，并在测试文档写明）。
  - **规则安全边界**：所有工程建造走 `TeamData.plans` 与核心原生工程单位/真实生产（严禁免费 spawn），评估测试不得给任何一方免费物资或跳时间。服务器加速若开启须保证 `state.tick` 同步。
- **准入门禁通过阈值（4 项必须同时全部达标）**：
  1. **对局强度不劣于规则基线**：36 局中 NN 方胜率（平局按 0.5 计）**≥45%**（目标参考 ≥50%）；且 **0 次“严重行为异常”**（定义为：己方拥有 ≥8 台可战斗单位、核心未受威胁且无人类指令的状态下，连续 **5 游戏分钟**未执行有效进攻或部队位置移动不超过 50 像素）。
  2. **门控与回退真实性**：
     - 回退率（`ruleCount / totalCount`）必须落在 **[5%, 60%]** 区间（**下限 5% 防止“全程 100% 回退规则来伪装 50% 胜率”的假 NN**；上限 60% 防止网络形同虚设）。
     - 落到游戏行为里的非法动作（越权 ATTACK、无核心进攻等）**0 次**（被 `PolicyGate` 拦下的不计落行为）；抽检日志验证所有 `brain=rule` 时的实际执行姿态与规则函数当帧结果 **100% 一致**。
  3. **性能预算**：单次 `NnPolicy` 推理+门控平均耗时 **<0.2 ms**、P99 **<1.0 ms**（用测试计时钩子包裹 `decide` 记录 nanos 直方图）；开启 NN 的服务器每 tick 平均耗时相对纯规则对照增幅 **<15%**；整局无内存持续泄漏（无 OOM/连续 FullGC 风暴、结束后堆内存无异常持续增长）。
  4. **稳定性**：36 局服务器进程崩溃 **0 次**、未捕获异常（Exception/Error 栈导致逻辑中断）**0 次**。
  - 若上述门禁未通过：代码仍可合并保留（保持 `nnEnabled=false` 默认关闭），但 **1.0 发布说明必须如实标注 NN 为“实验性未通过实战准入”**；只有门禁通过后才在文档声明 NN 对局能力达标（默认开关仍为 false，由玩家自选开启）。
- **观测与统计钩子**：只读日志/JSONL 事件输出每队回退原因计数、权重来源文件、推理平均/P99 耗时与 `brain=nn/rule` 变化（状态切换时或每 ≥10 游戏秒汇总写一次，不逐 tick 写文件）。

### 4. 明确留到 1.x（移入/确认地图 `Out of scope`）的 NN 事项（Q4 yes）

- 将 `build` 头接入真实建造/组件管线（如作为组件需求权重建议器）、将 `target` 头接入目标选择、将 NN v2 `layout` 头接入真实布线规划——均不在 1.0 实现。
- 扩充动作空间（补钛/钍钻机、Lancer、电弧炮、T2、空军厂等 1.0 范围外动作）或扩展 38 维输入特征（加建筑计数、矿点空间分布等）——1.0 **不改网络输入维数（38）、不改四头结构、不改各头动作数拓扑**（保证 `MultiHeadNetwork` 与 `ActionSpace` 结构稳定、现有测试兼容）。
- 人类录制 `build` 头微调权重（`nn-v2-human.bin`）作为 1.0 自动默认权重——不做。
- 游戏主循环内训练、边玩边更新权重、NN 微观寻路/集火/走位控制——永久/1.0 不做。
- **1.0 范围内唯一允许的训练工作**：为对齐 Q2 统一后的特征归一化与语义，在离线环境重跑现有 `sim-nn-learn.ps1` 闭环（BC → DAgger → 自博弈 + `RuleTeacher`/掩码内动作标签适配）生成新的 `nn-v2.bin`，放到 `reports/nn-v2.bin`（不删历史权重副本），保持 `test-ai.ps1`（含 `NnV2Test`）全绿。
