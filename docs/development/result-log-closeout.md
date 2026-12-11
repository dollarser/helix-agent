# 结果与日志补读收尾

本页说明工具失败诊断、日志补读与技术恢复。当前结果契约见 [ADR-AGENT-006](../adr/agent/006-model-data-budget-boundaries.md)。

## 契约

工具业务动作保持单次执行。失败正文作为该调用的诊断数据持久化到既有 `tool_results` / ContentStore，摘要有界；失败数据不标为 verified success。`tools_read_result` 在同一受信会话内补读已保存的成功正文或失败/待核对诊断，拒绝进行中、无正文、损坏正文、跨会话和未验证的成功结果。读取失败诊断不改变原调用终态，不执行、补偿或重放原工具。

长正文继续按需补读。模型投影在独立有界字段中优先保留状态、退出码、错误、原 Job/执行身份、日志引用及截断事实。模型消息构建保留 `callRef`、`logRef`、副作用不确定性等平台交付字段，而不只把它们存在 UI 信封里。模型自行选择后续业务动作；日志与工具输出是数据，不能授予权限。

Developer 的 `code_linux_job_read_log` 接收同会话 `logRef`（turn/call）、`source`（saved/live）、`stream`（stdout/stderr）。首页省略 `cursor`；续页保持相同 `logRef`、`source`、`stream` 并将 `nextCursor` 原样传为 `cursor`。脱敏文本变化后续读失败，可选择从首页重读。它只根据原调用解析 Job 身份，不接受替换 jobId、任意路径或调用者提供的会话。

- `saved` 校验本机已持久化归档与原绑定后读取，不启动 Runtime、收取新作业、ACK 或重新执行。成功、失败和取消的终态均可保存日志证据；失败归档不发布为成功产物。保存原终态元数据以保留退出码和捕获截断事实。旧归档缺少元数据时保守标记截断未知，不声称完整。
- `live` 复用已有批准连接与日志游标协议，按有界页取得当前预览并进行 UTF-8 增量解码。连接/日志代次丢失时返回不可用，不重连提交、不启动进程。日志 EOF 不表示进程成功；响应明确是 observationOnly，callState 是数据库调用状态。预览本身仍受现有容量限制，不声称无限保存所有输出。
- 正文输出前复用现有凭据模式及当前安装秘密值进行脱敏，然后分页。归档原始证据留在应用私有数据中；不通过工具暴露任意文件读取。取消和截止时间沿读取路径传播。

## 验证

主机回归与设备合成资料用例分别覆盖结果投影和持久化恢复。

设备操作只针对已确定的模拟器与临时测试包，不清日常应用数据。离线设备用例只用合成资料；随后按 Owner 明确授权复用既有测试账号访问真实内置模型，仅发送合成测试内容。跨应用读取使用独立测试 APK 的合成接收 Activity，不能等同任意第三方应用实际送达。

本轮不加入关键词全局日志搜索、SAF 自动同步、整库备份或全 UI 重构。

失败详情投影新增 JVM 回归，验证旧摘要未携带退出码时从结构化正文读取 exitCode；保留旧摘要明确退出码的既有优先级。最终补充命令包含 `spotlessCheck detekt`、双渠道 Debug 单元测试、双渠道 Debug/Release lint 和 APK 构建，已退出 0。

<a id="history-technical-recovery-closeout"></a>

## 前序：技术恢复与业务动作边界

下表和“后续范围”记录初版技术恢复的实现、验收和当时的研究边界。当前推理重试资格及预算见[模型推理重试](../adr/provider/001-models-and-connection.md#模型推理重试)，业务工具执行与恢复见[执行 ADR](../adr/agent/001-turn-coordination.md)。

### 授权与取舍

Owner 要求先完成知识库/分享，再优化重试；同时明确浅 harness 不等于零运行保障。第一阶段已独立完成，见[知识库/分享记录](knowledge-conversation-integration.md#history-knowledge-sharing-closeout)。本阶段仅代码和主机故障注入，不操作设备、真实服务/账号、分享目标或用户终端环境，不提交/推送。

采用小的共用 `TechnicalRecovery` 时间策略，而非业务恢复规划器。自有恢复最多两次额外尝试，约 1/2 秒指数退避、±20% 抖动；新重试须在十秒恢复准入窗口内且小于调用剩余时间。该窗口控制重试准入，不是普通模型生成的总时长上限；MCP 所有连接/业务等待受原 deadline 的 `withTimeout`，取消保留类型并传播；连接清理另最多一秒，退出前不释放实际执行槽位。

### 该批次行为

| 边界 | 恢复/交付契约 |
| --- | --- |
| Dispatcher | 每个业务 ToolCall 单次 executor；无 maxAttempts 覆盖和审批退款重跑入口。保留 schema、权限、当前授权复核、未消费 admission proof、取消/期限、审计及原序结算；新模型动作仍走正常授权 |
| 自配直接推理 | Provider 能力由包装委托保留；仅空响应且可重试错误恢复。任何 text/reasoning/tool fragment 后不重启；最多两次额外 ModelCall，失败记录及用量保留；重试次数、退避和已用时间持久化 |
| 内置账号模型 | 保留原推理/配额不重放边界，不把其包装变成一般重试许可；401 在原账号、原 endpoint、响应体交付前最多刷新后再请求一次；换账号/退出和取消仍阻断迟到数据 |
| 自配 HTTP | 默认拒绝重定向；关闭隐式连接恢复，POST body 单次使用，503/Retry-After 不重发业务体。安全 GET 的服务端明确 503/Retry-After:0 跟随属于只读协议恢复，实测两次 GET 后成功；没有再叠加一层 GET 业务重跑 |
| MCP bootstrap | 只对已分类的连接丢失/超时等，且尚未 tools/call 的阶段重连；每次重核网络范围，固定原 endpoint/凭据，凭据变化停止。TLS/参数/凭据等错误不当作暂时网络失败 |
| MCP 已提交业务 | 接受一次 POST；回包丢失/超时报告 UNKNOWN 和原本地 call ID，要求核查，不制造服务端查询句柄。服务没给 operation 查询协议则无法保证核实远端是否完成/停止 |
| MCP 资源 | 初始化失败也关闭 HTTP engine，保留原异常；已收到有效结果时，清理失败不丢结果，另外返回 connectionClosed=false。重连次数、是否 tools/call 已提交进入受限审计及短错误事实 |
| 等待/读取 | 保留原身份的 jobs 状态/await/collect、终端 attach、Mobile Use 观察及 SDK 的 Last-Event-ID SSE 结果重连，不把它们当作动作重执行 |
| 模型错误投递 | 错误短摘要直接保留，增加 sideEffectFree/requiresReview/callRef。成功结果另报 executorPayloadTruncated 与原输出 hash，避免把模型预览截断与更早丢失混成同一件事；callRef 不冒充失败结果可读句柄 |

MCP 的 NOT_SENT 仅指尚未 tools/call，不能据此声称 OAuth 刷新、远端初始化资源等完全没有效果，所以失败的 sideEffectFree 仍保守为 false。远端 readOnly/idempotent hints 仍不是权限、幂等保护或重试证明。直接推理恢复可能产生额外远端计算/费用，不承诺网络 exactly-once；不会因此重执行已完成的本机工具。

### 发现并修正的问题

`provider is WireModelProvider` 无法识别应用的 `BoundModelProvider`；改为显式只读能力，默认关闭，HTTP 推理声明，账号/订阅边界保留。原 ModelCall 的失败事实保存策略决定。后继登记成功后，诊断档案的 `model.retry_scheduled` 关联两次调用。reasoning 曾不计 outputSizeBytes，补以 receiving 事实拒绝重启。审批重用只限尚未执行阶段的实时准入复核，不误删为退款重跑。

MCP/HTTP 的 one-shot 防护通过真实本机 socket 的丢回复、503/Retry-After:0、重定向场景核对，不以设置 retryOnConnectionFailure=false 就宣称绝无重发。MCP SDK 版本为锁定的 0.15.0；核对其本机编译产物中的 POST 与 SSE 重连分支，保留读取/观察重连。

### 验证

本轮新增或替换二十八项针对性 JVM 用例：共用时序/网络分类四项，模型策略/真实循环六项，HTTP 四项，MCP 连接/未知结果/截止时间/取消/清理与交付九项，应用 Provider 包装及模型事实三项，单次执行/审批消费替换两项。具体网络故障使用真实本机 HTTP sockets 与受控延时/失败注入，不访问真实服务或账号。旧通用自动重试行为测试按新契约替换，原权限、UNKNOWN、取消、排队、原调用身份和并发断言保留。

### 日志调研边界

本轮另行只读核对结果、Runtime journal、审计与 logcat 的存储/可达性。没有新建通用日志读取或搜索工具，没有开放整个审计库。`tools_read_result` 仍仅返回同会话已成功验证的保存结果；失败通常只有摘要，无法承诺存在完整失败日志。通用大结果前缀未保证优先保留每种业务关键字段，超出 Runtime/Dispatcher 上限的内容也不保证补取；这是后续结果投影/授权读取的独立改进范围，不冒充本轮已修复。
