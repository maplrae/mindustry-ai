# 25: AI Enemy and Mirror Self-Play Headless Acceptance

**What to build:** 无头驱动器跑 AI 敌人主验收：对原版靶子 6 局（3 图 × 2 种子，3 张均衡图、原版驱动靶子队）达到 ≥4 胜且 6/6 无死锁/有实质交战+经济军工闭环；镜像自搏 3 局双队完成四矿钻机与工厂产兵闭环、0 崩溃。暴露的问题修复到通过。

**Blocked by:** 16, 17, 18, 19, 24

**Status:** ready-for-agent

- [ ] 无头驱动器可运行 AI 敌人对原版靶子模式（`waves=false, pvp=true, attackMode=true`，监听 `GameOverEvent` 并覆盖 `gameOverListener`），每局上限 30 游戏分钟（108,000 tick）
- [ ] 6 局对原版靶子 ≥4 局推平获胜；6/6 满足票 04 五条死锁否决线，且未胜局至少有 1 次真实主动出击（≥8 战斗单位朝敌核心推进 ≥150px 并交战）且累计摧毁敌方建筑 ≥2 或击杀敌方战斗单位 ≥5
- [ ] 6/6 第 15 游戏分钟前地面工厂投产且累计产兵 ≥6（提前获胜局按结束前产出核查）
- [ ] 镜像自搏 3 局：双方都完成四矿钻机齐备、≥1 地面工厂投产、累计产兵 ≥5，无死锁 0 崩溃 0 异常
- [ ] 本 mod 队伍全程 `rtsAi=false, buildAi=false, aiCoreSpawn=false`，无免费 Poly；报告归档