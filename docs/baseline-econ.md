# 经济基线（smoke-econ.ps1 用，复盘 08）

经济核心（`ai/` 管线、`SimpleBrain` 采矿路径）改动后跑 `.\smoke-econ.ps1`：
无头局（Passage / seed 42 / 600 游戏秒 @8x，约 90 秒墙钟）的终局采样与下面的
基线 JSON 对比——钻机/传送带数低于基线减容差、终局队列未清空、或 deadlock
判定未过即 FAIL（`test-ai.ps1` 对 `ai/` 包是盲的，离线测试全绿不代表经济没回归）。

- **基线含义**：只证明"没有回归"，不代表最优。钻机少、矿种缺（如 10 分钟时 sand=0）
  是当前实现的已知水平，属票 09/15 的改进空间；有意改变行为时用
  `.\smoke-econ.ps1 -UpdateBaseline` 更新，并在提交说明里写明原因。
- **快照来源**：工单 08 验收时的 Passage seed 42 跑局（与票 07 基线同档）。
- 容差：钻机/传送带允许 -1（浮点节奏抖动）；plansAtEnd 允许 0~6（零散收尾）。

<!-- smoke-econ.ps1 读下面这行 JSON（唯一机器可读行；更新基线用 -UpdateBaseline，它只替换这一行） -->

{"mechDrills": 10, "cuDrills": 4, "pbDrills": 2, "coalDrills": 4, "sandDrills": 0, "belts": 82, "plansAtEnd": 0}
