# 构建与多版本管理

> 环境要求、常用命令、版本号规则。

[← 返回 README](../README.md)

## 命令与环境

### 环境要求

- Windows / Linux / macOS 桌面版
- Mindustry **v8 build 160.8**
- JDK 17+（本机用 JDK 25，编译目标 17）

### 常用命令

```powershell
# 构建当前版本（gradle.properties 里的 modVersion）
.\build.ps1

# 构建指定版本
.\build.ps1 -Version 0.4.3

# 构建并安装到游戏 mods 目录（会先清理旧版本，避免同名冲突）
.\build.ps1 -Version 0.4.3 -Install

# 直接走 Gradle
.tools\gradle-9.2.1\bin\gradle.bat jar "-PmodVersion=0.4.3"

# 离线 AI 逻辑测试（不启动游戏进程，失败时退出码非 0）
.\test-ai.ps1

# 无头经济跑局（官方 server-release.jar，独立端口/目录；-Ticks 按 state.tick 计，-Speed 加速）
.\harness-econ.ps1 -Map Passage -MapFile ".tools/Mindustry-git/core/assets/maps/default/passage.msav" -Seed 42 -Ticks 108000 -Speed 8
# 多实例并行（Spec: Map|MapFile|Seed[|Role][|Speed]）
.\harness-econ.ps1 -Spec "Passage|.tools/.../passage.msav|42","Maze|.tools/.../maze.msav|42" -Ticks 108000 -Speed 8 -Parallel 4
# 参数与 mindustryai.test.* 属性权威清单见 docs/testing.md「工单 03」小节

# 离线战局模拟 + 双 AI 对抗（不启动游戏进程；先执行一次 .\build.ps1）
.\sim-ai.ps1
.\sim-nn.ps1
.\sim-nn-learn.ps1
.\sim-nn-learn.ps1 -Resume
.\sim-nn-human.ps1
# 人类录制微调（默认读取 D:\xiaorui\mindustry\mindustry-recorder 与同目录 saves，输出 reports/nn-v2-human.bin）
.\sim-nn-human.ps1 -Records 'D:\xiaorui\mindustry\mindustry-recorder' -Saves 'D:\xiaorui\mindustry\saves'

# 离线产线布局模拟（只编译纯 Java 规划器，不启动游戏；输出 reports/layout-scenarios.png）
.\sim-layout.ps1

# 规则布局 vs 神经网络布局对比（80 个随机地图；输出 reports/layout-network.png）
.\sim-layout-ai.ps1

# 真实数值战局模拟（加载游戏内容定义：成本/钻速/配方/发电；不启动游戏）
.\sim-game.ps1

# 离线分析录制与存档（只读；不启动游戏进程）
.\analyze-recordings.ps1
```

`test-ai.ps1` 只用 JDK 的 `javac` / `java` 编译 `src/mindustryai/brain/` 和 `tools/ai-test/AiBrainTest.java`，
产物在 `build/ai-test/`，覆盖（51 项）：

- 神经网络输出概率、训练收敛与留出集准确率；
- 战术决策的三种状态、硬性约束与规则兜底；
- 传送带 BFS 的直线、绕障、完全阻断、紧邻目标、路径上限；
- 单位 A* 的直线、绕墙、完全阻断、不穿墙角、节点上限。

产物：

```text
build/libs/mindustry-ai-<version>-desktop.jar
dist/mindustry-ai-<version>-desktop.jar      # 每次构建自动归档
```

安装：把**一个** jar 放到：

```text
%APPDATA%\Mindustry\mods\
```

> Mindustry 不能同时加载两个同名 mod。测试不同版本时，mods 目录里只留一个 `mindustry-ai-*-desktop.jar`。

### 版本号规则

- `0.x.y`：开发阶段。
- `x` 对应里程碑：0.1=M0，0.2=M1，0.3=M2，0.4=M3，0.5=M4。
- `y` 用于同一里程碑内的小修复。
- 每次构建都会把版本号写进 `mod.hjson` 和 `mindustryai-version.properties`，HUD 和日志能直接看到。

---

