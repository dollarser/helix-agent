# 操作分类权限与无进展保护：2026-09-28

## 范围与来源

所有者明确要求按前轮方案优化：取消 L0–L3 工具等级，以操作类型、效果范围与用户规则决定授权；长任务保持较大预算，同时识别无进展循环。本记录覆盖该增量，不替代历史系统基线或设备验收。

基于 `codex/tool-discovery-eval` / `8f26b704` 的未提交工作树，保留上一轮系统设置授权、暂停恢复、滑块及预算改动；未改写主 checkout 的插件工作，未提交、推送或合并。此处记录的是工作树验证，非干净提交的正式 P5。

## 实现

- 注册、Policy、Dispatcher、审批展示和新审计移除 `RiskLevel`、`baseRisk`、`dynamicRisk`。按 READ_ONLY / METADATA / LOCAL_MUTATION / NETWORK / EXTERNAL_ACTION / CODE_EXECUTION / PRIVILEGED 展示具体操作；网络上传/下载继续结合现有来源、目标与文件效果分类。
- 用户 ALLOW/ASK/DENY 与可信 effect footprint 仍是会话授权来源。工具声明、模型 intent、MCP/Skill 内容不产生权限；Capability、凭据、SSRF、Chat/Plan、精确 proof、执行前复检和 UNKNOWN/review 保留。未接入会话授权时，非只读/闭合元数据操作要求精确批准。
- 删除等级后 descriptor contractHash 改变，旧批准不能跨契约重用。旧审计缺少 operationClass 时不猜测分类，其余持久事实继续可读。无 Room 表结构修改。
- 最近 12 条持久调用/结果用于识别长度 1 或 2 的重复序列：连续 3 次给模型固定警告，6 次停止。签名包含工具身份/版本、规范业务参数 hash、结果状态、完整内容引用和摘要；忽略 call ID 与 modelIntent。
- 仅已结算失败/拒绝，或可信、幂等、已验证的稳定读取参与。参数/结果变化、成功修改、未结算或未验证结果打断序列。成功的 Accessibility、时间、Goal 状态及后台 Job 观察豁免；用户 steering 持久记录重置点。不是结果缓存，不把重复调用改写成成功。
- 警告作为固定 Harness 消息进入后续模型历史；不信任存储中的任意同名内容。停止保留真实结果，普通会话从保存结果继续；Goal 转 INPUT_REQUIRED，避免自动续跑同一循环；不确定副作用始终优先进入核实流程。
- 保留上一轮较大默认预算及已有用户配置。本轮不增加更小的通用调用上限。

```sh
./gradlew spotlessCheck test detekt \
  :app:lintConsumerDebug :app:lintDeveloperDebug \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest --continue
./scripts/check-all.sh --source
git diff --check
```

- 只识别固定长度 1/2 的稳定重复，未证明任意 AgentLoop 死循环都能检测。成功写入、长周期循环及生成不同但无用的参数仍主要受现有预算约束；一般文件读取轮询若长期完全不变可能触发，需要后续轨迹评估阈值。
