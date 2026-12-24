# 29: NN Army Head, Gate and Feature Alignment

**What to build:** NN v2 门控与特征对齐：`PolicyGate` 启用头门控（仅 army）+ 掩码内归一化防连坐；`NnWorldView` 统一训练/游戏归一化分母（`WAVE` 恒 0）；二值位不做跳变检测；`PolicyGate.State` 按队隔离；`NnPolicy` 权重加载策略修正；`ArmyCommander` 把 army 头接入（RETREAT 独立映射 + 票 07 安全下限保护）。

**Blocked by:** 19, 20

**Status:** ready-for-agent

- [ ] `PolicyGate.Config` 增加 `activeHeads`（1.0 仅 army）；`decide` 只对启用头做 argmax 合法性与 `minConfidence=0.55` 检查；未开放头（build/target/layout）绝不参与回退判定
- [ ] 启用头先按 `Mask` 屏蔽非法动作概率再归一化判 top 置信度；规则兜底 `ruleActions` 由票 07 当前规则姿态映射，不硬编码四件套
- [ ] `NnWorldView` 定义唯一 `NORMS` 分母表，游戏与训练侧共用；`WAVE` 恒 0；敌方计数与 `ARMY_RATIO` 统一口径
- [ ] `maxFeatureJump=0.45` 只检查连续特征，二值状态位不参与跳变；NaN/Inf 立即回退且不写入 `lastFeatures`；权重缺失/损坏/推理异常打 warn + JSONL
- [ ] `PolicyGate.State` 按 `Team` 分桶隔离；`NnPolicy` 加载顺序移除默认 `nn-v2-human.bin`、无权重不自动预训练弱克隆
- [ ] `ArmyCommander` 接入 army 头：`RETREAT` 独立映射到撤退休整，`ATTACK` 不得越过票 07 安全下限；`test-ai.ps1` 覆盖新门控分支且总数 ≥原基线