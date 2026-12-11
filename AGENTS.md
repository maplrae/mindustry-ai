# 项目约定（给接手的 agent）

Mindustry v8（build 160.8，桌面端）Java mod，源码在 `src/mindustryai/`，编译目标 JDK 17。

## 先读

- `README.md`：目标、版本规划、当前进度、测试计划。
- `CHANGELOG.md`：每个版本实际改了什么。

## 构建

```powershell
# 用 gradle.properties 里的版本号构建，并自动归档到 dist/
.\build.ps1

# 构建指定版本
.\build.ps1 -Version 0.4.3

# 构建并安装到 %APPDATA%\Mindustry\mods\
.\build.ps1 -Version 0.4.3 -Install
```

- 本地依赖优先用 `.tools/deps/dependencies-v160.8.jar`；`.tools/` 已在 `.gitignore` 中。
- `dist/` 保留每个版本的 jar，用于对比和回退，不要删除历史版本。
- 版本规则：`0.4.x` 是 M3 补丁，`0.5.x` 才进入 M4（LLM 桥接）。

## 工程约束

- 正式玩法不使用免费资源、不瞬间完成建筑；AI 建造必须走 `TeamData.plans` + `BuilderAI` 工程单位。
- 不使用 `BaseBuilderAI` 的免费填核心逻辑。
- 内置规则 AI 必须离线可用；LLM 只能是可选增强，不能阻塞主循环。
- 中文界面和日志，单机/本地主机优先。
- 改动后至少跑一次构建；没有用户明确允许，不要启动游戏做冒烟测试。

## 当前状态

- 最新归档：`0.4.3`（2026-12-11）。
- 已验证：编译、打包、`test-ai.ps1` 离线逻辑测试（32 项）、`dist/` 归档。
- 未验证：游戏内冒烟测试（需要用户同意后启动游戏）。
