# 22: Avatar Role — Test Hook and Input Yield

**What to build:** 代打去免费 Poly，提供仅测试模式生效的单位绑定入口与可注入输入谓词（默认仍读真实 WASD/开火），保证注入 WASD 或 `shooting` 后 ≤1 游戏秒 `enabled=false` 且不再覆写该单位控制。

**Blocked by:** 01, 20

**Status:** ready-for-agent

- [ ] `AvatarManager` 提供仅 `-Dmindustryai.serverTest=true` 或 `-Dmindustryai.serverDuelTest=true` 时生效的 `enableForUnitForTest(Unit)` 绑定入口；正式模式调用该入口直接拒绝并告警
- [ ] `takeoverRequested()` 的输入源可注入（默认实现仍读 `Core.input.axis(Binding.moveX/Y)` 与 `player.shooting`）
- [ ] 注入 WASD（moveX != 0）或 `shooting=true` 后 ≤1 游戏秒 `AvatarManager.enabled() == false`，AI 不再覆写单位移动/武器控制，controller 保持 `Player`
- [ ] `assistConstruction` 移除免费 spawn Poly 调用（只同步计划与真实施工）
- [ ] 单元/接缝测试覆盖交还路径；`test-ai.ps1` 全绿