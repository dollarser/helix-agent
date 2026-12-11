# HXA-229 API 36 Simulator Verification

## Provider-neutral presentation boundary

SessionInputProtocolDeviceTest 使用真实 ChatService、provider adapter、loopback HTTP 与 safe built-in Tool，覆盖 OpenAI Chat Completions、OpenAI Responses、Anthropic Messages。

每种协议都验证：

1. model-facing request tool schema 包含 optional __helix_intent；
2. synthetic model ToolCall 返回 intent “Read current time”；
3. durable tool_calls.modelIntent 保存该 intent；
4. durable argsJson 等于 {}，reserved field 没有泄漏到业务参数；
5. Tool 实际正常完成；
6. 下一轮 provider history 保持 tool-call/result identity pairing；
7. history arguments 不再包含 __helix_intent。

## UI / mobile layout

ToolTimelineLayoutDeviceTest 验证 collapsed 第一层显示 model intent、Harness state badge 独立可见、expanded 显示 Intent / Tool / Arguments / Result / Status / Call ID、raw arguments/result 仍可展开，并覆盖 320dp / 360dp / 412dp + fontScale=2.0。

ApprovalLayoutDeviceTest 在带 model intent 的 Tool row 上继续验证 approval card layout/interaction，不由 intent 替代审批 UI。

## Approval / UNKNOWN

SessionInputApprovalDeviceTest 的同一 batch 同时包含 READ_ONLY safe Tool 与 LOCAL_MUTATION / L2 Tool，两者均带 model intent。结果仍为 safe call 执行完成、mutation call 进入 approval 并在 deny 后变为 DENIED，mutation executor 执行次数保持 0；下一轮历史 arguments 已 strip reserved presentation metadata。

新增 executor failure 用例返回明确失败并在 batch 结算后检查 durable FAILED 与原失败 result；intent 不改变结果。UI 分别断言待审批、已拒绝和执行失败文本。Projection reopen 用例确认 intent/args/result 恢复，并验证 live duration 不被合并丢失。

TurnReviewResolutionDeviceTest 给 NEEDS_REVIEW ToolCall 持久化 modelIntent，分别覆盖 deterministic review 和 ACKNOWLEDGED_UNKNOWN；intent 保留，但 ToolCall state / ToolResult / review decision 仍保持 Harness durable truth。

## Room 重开与导出

真实关闭并重新打开 Room 后，COMPLETED / AWAITING_APPROVAL / DENIED / FAILED / NEEDS_REVIEW 的 intent、args、state 保持一致；同一业务 args 的 hash 不随 intent/state 变化。此项是 database reopen，不是额外 OS kill/relaunch。Export 包含 durable intent 并经过 SessionExportSanitizer；synthetic secret 被标记为 redacted，输出只含 sanitizer 结果。

使用 `scripts/run-owned-emulator.py` 运行匹配渠道的 App 与 storage instrumentation，按各自的测试 APK 指定 runner。`--classes` 接收逗号分隔的类名，`--output` 指向全新目录。保留 skip 和逐方法失败状态。

## Host-only boundary tests

JVM tests 覆盖：

- ToolCallPresentation 长度/单行/control-char typed invariant；
- schema augmentation 不改变业务 required；
- reserved key 出现在 properties 或 required 时 fail closed；
- bash / mcp.* / skill.* representative schema 共用一套 metadata contract；
- valid intent strip；
- missing intent 不影响业务 args；
- oversized / multiline / secret-like / result-claim intent 降级 fallback；
- malformed business JSON 不被 presentation parser 掩盖或修复。

活动分组与逐结果 LLM 摘要属于本任务范围之外。
