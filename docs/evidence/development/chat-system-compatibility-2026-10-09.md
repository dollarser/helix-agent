# Chat system 消息兼容：2026-10-09

范围：[HXA-249](../../completion-records/HXA-249.md)。当前实际 Qwen3.8-27B / OPENAI_CHAT_COMPLETIONS，沿用应用正常 Provider/Keystore 路径。只使用合成文字和本轮新建 fixture 会话，没有导出配置、密钥、数据库或真实用户会话，没有执行模型生成的新脚本来诊断协议。

分拆与合并仅改变前导消息分组，事实文本不删除。

## 设计与验证

固定 OpenCode `388406238bd5ca15564a762840a2362c3a45bd9c` request.ts 默认聚合系统片段，官方 OpenAI Chat 文档提示参数支持受模型限制；来源链接与独立实现取舍见任务/Provider ADR。只在 Chat encoder 聚合连续前导 SYSTEM，同角色文本顺序、事实“不构成指令/权限”标记保留。后置 SYSTEM 不重排；工具调用/结果 ID 和原 canonical message 列表不变；其他协议不改，不新增回退、重试或权限授予。

真实模型测试入口 `LiveJobAwaitDeviceTest#realModelWaitsAndCollectsOneOriginalExecution` 与 `#realModelAutoWaitsAndSettlesOneOriginalExecution`，参数 liveJob=true、liveModel=Qwen3.8-27B、liveDiscoveryExplicit=true；探针额外 expectMultipleSystem=true。这两个用例使用新 synthetic 会话和预定两秒 marker 脚本，断言原 Job 只启动一次、文件内容完全匹配及 settlementPending=false；AUTO 额外验证 waitMode=AUTO、originalCallId 匹配、executionComplete/resultAvailable=true、无额外 await/collect。清理经正常控制入口，恢复原安全 profile，仅归档本测试会话和删除其输出。
