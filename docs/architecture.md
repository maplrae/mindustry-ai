# 技术架构

> 代码分层、各角色执行路径、数据流。

[← 返回 README](../README.md)

## 技术架构（M1 起）

```text
src/mindustryai/
  MindustryAIMod.java        mod 入口、事件注册、版本日志
  ModInfo.java               运行时版本信息
  ModSettings.java           mod 设置持久化（远程多人开关等）
  SpeedControl.java          游戏加速（Time delta 提供器，1x/2x/4x/8x）
  AvatarManager.java         代打总控（帧更新、接管/交还）
  role/
    Role.java                五种角色定义
    RoleManager.java         角色开关、队伍绑定、每帧调度
  observe/
    TeamSnapshot.java        某一时刻的队伍快照
    Observer.java            采集核心、资源、单位、建筑、威胁
  act/
    Actuator.java            校验并执行建造计划、生成工程单位
    BeltLedger.java          每队传送带物品台账，防止混线
  brain/                     纯 Java，不依赖游戏类型，可离线测试
    TinyNetwork.java         小型 MLP（7 -> 16 -> 3），前向 + 反向传播
    ArmyTactics.java         战术特征、合成样本训练、规则兜底
    GridPathfinder.java      传送带 BFS 寻路
    LayoutPlanner.java       单物品产线布局：直行优先、交叉器、避开产出面
    LayoutTactics.java       布局策略网络：直达/交叉器/绕行/分配器选择
    UnitPathfinder.java      单位 A* 寻路（代打移动、绕墙/水面）
    BuildSituation.java      局势建造规则：对空/地面防御/补电/补产线优先级
  ai/
    AvatarAI.java            代打控制器
    CompanionAI.java         友军跟随控制器
    SimpleBrain.java         内置规则 AI：分阶段经济、建造与维护
    ArmyCommander.java       M3 军队指挥：集结/防守/进攻/撤退，T2 升级调度
  map/
    SymmetricTestMap.java    内置对称测试图生成与一键开局
  ui/
    MainHud.java             主面板（角色、状态、测试图入口）
  debug/
    DebugHud.java            M0 调试入口
    M0Tests.java             M0 技术验证动作
  log/
    JsonlLog.java            JSONL 事件日志
```

设计约束：

- 建造走 `TeamData.plans` + `BuilderAI` 工程单位，不直接改地图。
- 所有动作先经过 `Actuator` 校验，失败要记录原因。
- Observer 只读，不修改游戏状态。
- 军队战术由小型神经网络判断，置信度不足或违反硬性约束时回退到内置规则，不阻塞主循环。
- LLM 以后只输出动作意图，执行仍走 Actuator。

---

