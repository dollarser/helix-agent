# M7 合并后的接口与验证边界

更新时间：2026-09-05

M7 的 JVM 与双 flavor 构建检查覆盖集成接线。Android 协议行为、真实服务、APK 增量、依赖许可证及签名发布各有独立的验证入口。

| HXA | 当前边界 |
| --- | --- |
| 070 | MCP Kotlin SDK client + Ktor OkHttp engine。在 Android 验证 initialize/ping、版本 header 与缺失版本拒绝、取消后复用、关闭后新建 facade 重连、SSE `Last-Event-ID`、1 MiB 响应、HTTP 401、TLS 握手中断、bearer 与精确 loopback/DNS pinning、JSON/SSE 逐消息 16 MiB 上限，以及 Activity 前后台切换期间的 session 可用性。核对 runtime 增量与依赖许可证闭包；签名、SBOM 和 notice 归 M12 |
| 071 | disabled-by-default 配置、Secret alias、握手、规范 endpoint/residence、有界 capability/tool/resource/prompt snapshot |
| 072 | `mcp.<server>.<tool>` 动态注册、schema/contract hash、结果边界、egress/checkpoint |
| 073 | 锁定 argv/指纹、严格 stdout JSON-RPC、独立 bounded stderr、环境 allowlist、进程组取消与 Job 对账；没有主 App shell 或占位 stdio 回退 |
| 074 | Agent Skills Unicode/NFKC frontmatter validator；catalog 仅 name/description/source/hash；production 不依赖 `skills-ref` |
| 075 | 目录/zip 导入、traversal/symlink/特殊文件/zip bomb 防护、精确压缩比、流式有界 entry 枚举、内容寻址快照与更新预览；详见 [完成记录](../../completion-records/HXA-075.md) |
| 076 | Skill 分页 list/read/read_resource/enable/disable/remove 与五个内置 Skill；脚本不获得新执行器；设备期修复 `skills.list` 无界输出及纯 JVM 模块的 API 29 Java 新方法缺陷，详见 [完成记录](../../completion-records/HXA-076.md) |
| 077 | 官方 SDK 1.3.1.Final 因 Android 缺失 `java.net.http.HttpClient` 被严格拒绝且仅作隔离证据；production 选择最小 A2A v1.0 Client；物理真机、签名产物与完整发布 SBOM/notice 归 M12，详见 [完成记录](../../completion-records/HXA-077.md) |
| 078 | disabled-by-default Agent、Secret alias、Card/extended Card、接口与版本协商、有界 Skill snapshot、逐 Skill 启用与 hash 失效；设备期修复 Card 变化后旧内存 Registry 未同步撤销，详见 [完成记录](../../completion-records/HXA-078.md) |
| 079 | 独立 A2A Tool origin、固定 schema、Dispatcher/Policy/Approval/Audit 接线、Send/stream/Get/Cancel/Subscribe、持久 Task 对账、SSE `Last-Event-ID`、不明确送达 `NEEDS_REVIEW` 且不重发、不可信结果与 hash 复验/幂等复用的 Workspace Artifact 副本；详见 [完成记录](../../completion-records/HXA-079.md) |

HXA-079 的恢复不变量是：一个本地 `toolCallId` 最多绑定一个远端 Task；已有 Task 只允许 `GetTask`、`SubscribeToTask` 或 `CancelTask` 对账，绝不以新 Message 重发。远端结构化 `toolCall` 只保留为 `UNTRUSTED_A2A_CONTENT` 数据，不能直接调用本机 Tool，也不能继承本机 Capability、Approval、Secret 或 verifier 权限。

专项验证命令见 [M7 验证矩阵](../../development/verification-matrix.md)。
