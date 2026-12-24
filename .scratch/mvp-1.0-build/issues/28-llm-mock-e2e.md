# 28: LLM Local HTTP Mock End-to-End

**What to build:** 本地回环 HTTP mock OpenAI 兼容服务端到端测试：五类场景（合法意图 JSON、非法/建造拆除动作 JSON、乱码文本、慢响应超时、HTTP 500）覆盖 `LlmBridge` → JSON 解析 → 白名单 → `OrderBus` 全链路，确认默认关闭、无建拆权限、异常回退规则。

**Blocked by:** None (can start immediately)

**Status:** ready-for-agent

- [ ] 本地回环 mock HTTP 服务实现，覆盖五类响应场景，真实驱动 `LlmBridge` 发起 HTTP 请求
- [ ] 合法意图：进入 `OrderBus`，`source == LLM`，TTL 符合预期（20s），玩家 `PLAYER` 指令可覆盖
- [ ] 非法或含建造/拆除类动作的 JSON：被白名单拦截，不产生任何建筑或拆除工程计划
- [ ] 乱码、超时、HTTP 500：正确回退，后台线程不泄漏不卡主线程，规则基线继续正常运转
- [ ] LLM 默认关闭逻辑验证通过；五类场景全部 PASS 并归档报告