# 31: 1.0 Documentation Sync and Release Notes

**What to build:** 按清单二同步修正过时文档并形成 1.0 发布说明：删除"LLM 尚未实现"、更新版本表与里程碑、移除 `MINING_ONLY`/61 阶段表旧描述、补充组件开关/公平规则/NN 说明/无头测试命令/CHANGELOG 实测数据，以及可选 `nn-v2.bin` 放置说明、默认配置与 5 条用户自验清单。

**Blocked by:** 24, 25, 26, 27, 28, 30

**Status:** ready-for-agent

- [ ] `docs/limitations.md`：删"LLM 桥接尚未实现"并改写 `LlmBridge` 准确描述；更新过时 M2 上限；保留仍成立边界；补 NN 默认关闭/仅 army 宏观头/权重放置说明
- [ ] `README.md` 与 `docs/roadmap.md`：版本表新增 `0.7.x/0.8.x/0.9.x/1.0.0` 与状态、明确跳过 `0.6.13`；删改 `MINING_ONLY`/61 阶段表旧说法；NN 说明去掉离线 98% 实战宣传、补 1.0 仅 army 宏观头与默认关；补 LLM 已本地 mock 端到端验证说明
- [ ] `AGENTS.md`：更新当前状态段（7 建造组件、三态契约、公平工程单位规则、原版 AI 关闭红线、新无头跑批命令）
- [ ] `docs/player-parity.md` 核对"AI 不能做"与代码一致（无免费单位、无核心刷兵）；`docs/testing.md` 与 `docs/building.md` 补无头矩阵脚本用法、`state.tick` 计时约定、发布前 1x 15 局检查流程与不自动开窗口纪律
- [ ] `CHANGELOG.md`：逐版本记录改动、测试结果与验收矩阵实测数据，诚实注明是否做过客户端人工冒烟
- [ ] 发布说明：主产物 `dist/mindustry-ai-1.0.0-desktop.jar` 默认配置、公平性承诺、实测矩阵结果、NN 门禁如实结论、可选 `nn-v2.bin` 放置路径与 5 条用户自验清单