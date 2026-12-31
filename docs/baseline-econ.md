# 经济基线（smoke-econ.ps1 用，复盘 08）

经济核心（`ai/` 管线、`SimpleBrain` 采矿路径）改动后跑 `.\smoke-econ.ps1`：
无头局（Passage / seed 42 / 600 游戏秒 @8x，约 90 秒墙钟）的终局采样与下面的
基线 JSON 对比——钻机/传送带数低于基线减容差、终局队列未清空、或 deadlock
判定未过即 FAIL（`test-ai.ps1` 对 `ai/` 包是盲的，离线测试全绿不代表经济没回归）。

- **基线含义**：只证明"没有回归"，不代表最优。钻机少、矿种缺（如 10 分钟时 sand=0）
  是当前实现的已知水平，属票 09/15 的改进空间；有意改变行为时用
  `.\smoke-econ.ps1 -UpdateBaseline` 更新，并在提交说明里写明原因。
- **快照来源**：工单 08 验收时的 Passage seed 42 跑局（与票 07 基线同档）。
- 容差：钻机/传送带/压机/熔炉允许 -1（浮点节奏抖动）；plansAtEnd 允许 0~6（零散收尾）。
- **压机/熔炉台数（复盘 10 新增，来自 `structs` 快照行）**：Passage 600 秒基线是 **0/0**
  ——600 秒内加工链还没启动（整局 `structs -`），所以这两项在此档只是"别把已有的建没了"的下界；
  **加工相关的门槛（压机/熔炉达目标台数、产物回核心）在票 15 的矩阵里**（1800 秒 × 5 图）。
  工单 10 实录：加了 30 铜底线门之后 Maze 1800 秒的压机从 1 台变 0 台，而 Passage 600 秒冒烟
  没有感知——这两项就是为了让这种变化至少在数字上可见（`Get-EconLogSummary` 也会报 Presses/Smelters）。
- **`-Expect`（复盘 10 / #5，显式断言）**：基线只防"变少"（下界），防不了"该变多却没变多"。
  验收"达到目标台数"这类**上界**目标时，用 `.\smoke-econ.ps1 -Expect "smelters>=2,presses>=1"` 显式声明；
  语法 `key>=N` / `key<=N` / `key==N`，逗号分隔，字段同基线 JSON（`mechDrills`…`presses`/`smelters`）。
  未达成的 `expect` 与基线回归同样计 FAIL。

<!-- smoke-econ.ps1 读下面这行 JSON（唯一机器可读行；更新基线用 -UpdateBaseline，它只替换这一行） -->

{"mechDrills": 10, "cuDrills": 4, "pbDrills": 2, "coalDrills": 4, "sandDrills": 0, "belts": 82, "plansAtEnd": 0, "presses": 0, "smelters": 0}
