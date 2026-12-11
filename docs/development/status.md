# 当前实施状态

更新：2026-12-08。Hilex 0.1.0 已通过 GitHub 和 ModelScope 直接分发，Standard 和 Pro 均提供 Android 10 及以上使用的 ARM64 APK。[下载、校验与预览版过渡说明](../product/releases/v0.1.0.md)

本页维护当前能力、事实来源与开放边界。工作范围和操作授权以当前任务及 AGENTS 为准。

## 当前能力与唯一说明入口

| 领域 | 当前事实 | 说明入口 |
| --- | --- | --- |
| 对话与 UI | 编辑用户文本时可取消，或选择“修改并重新发送”，在原会话从所选消息重新生成回复。普通输入草稿独立保留。 | [消息修订与重新生成](../adr/agent/001-turn-coordination.md#9-revise-与-regenerate)、[UI 接入](ui-prototype-integration.md) |
| 内置模型与账号 | 邮箱登录；账号管理使用 Bearer，模型调用另带 ClientID。用户名注册选填、修改同步服务器，稳定账号 ID 不变；未登录可用自配 API、订阅或本地模型。云端目录成功缓存 5 分钟，失败保留缓存；完整目录确认下架时保留历史已选模型并引导切换，不静默替换或重放。账号额度使用同身份用量快照；精确模型能力和窗口沿 Provider 契约 | [账号](account-login-integration.md)、[HXA-307](tasks/HXA-307.md)、[Provider ADR](../adr/provider/001-models-and-connection.md) |
| 云端语音 | 云端 HTTP 识别上传 WAV，指定云合成模型支持 PCM 流式边收边播；自建模型 WS 支持 ready 后裸 PCM、ASR partial/final 与同回答 TTS 连续文本输入。ASR 进入 composer 编辑、不自动发送；停止朗读与取消 Agent 分离 | [语音契约](cloud-speech-integration.md) |
| 工作区与 PRoot | Linux 工具在获准的 POSIX 工作区原位执行，主应用按声明登记产物。PATH 在复核当前权限与目录身份后映射，SAF 文件工具直接访问 Provider。CLI 需要跨目录输入时由用户或获准的文件操作显式复制 | [原位执行](proot-in-place-execution.md)、[工作区 ADR](../adr/workspace/004-workspace-binding.md) |
| 日志与结果 | 工具状态、持久正文、日志流与模型投影分开；同会话已结算成功/失败可补读。日志收取/ACK 不重执行原命令，UNKNOWN 不自动重放；原位内部日志包不包含整份工作副本 | [结果日志](result-log-closeout.md)、[结果契约](../adr/agent/006-model-data-budget-boundaries.md) |
| 执行与恢复 | TurnEngine 驱动 durable 生命周期，SessionWorkScheduler 仲裁 Queue/Goal；业务工具单次执行，明确安全条件下保留有界技术恢复，未知副作用不视为回滚 | [总体架构](../architecture/overview.md)、[执行审计](../adr/permissions/003-dispatch-and-audit.md) |
| 终端 | 独立于聊天；进入/新建 shell 与核对历史执行分开。普通工具按 CPU 最多四、压力降一；手动 PTY 最多四、Job 最多四，共享六槽，UNKNOWN 不冒充已释放容量 | [恢复与绑定](terminal-recovery-provider-bindings.md)、[覆盖安装故障](../bug-fixes/2026-10-19-terminal-package-replacement.md) |
| 知识库、分享、提醒与朗读 | HXA-308～314 的知识库、检索问答、确认式提醒、本机朗读和最小定时 Agent 均已有有界交付；分享面板打开不等于接收 App 已保存 | [知识库/分享](knowledge-conversation-integration.md#history-knowledge-sharing-closeout)、[知识库 ADR](../adr/workspace/007-local-knowledge.md)、[Goal ADR](../adr/goal/001-lifecycle-and-completion.md) |
| 会话附件 | 非图片默认提供元数据及稳定文件引用，由工具按需读取；图片仍走规范化视觉载荷。项目切换不搬迁附件，导入快照恢复保留引用，移除/永久会话删除按共享引用保护并可恢复回收 | [附件契约](../adr/agent/003-attachments.md) |
| 文档与应用备份 | PDF 导入复用隔离解析器，区分页覆盖、无文本和部分提取；回答引用可打开修订绑定的页/片段。设置中的本地备份默认包含会话、记忆、配置与任务历史，原件/工作区可选，静态凭据独立加密且默认关闭；恢复先预检与明确确认，重启前消费者屏障、替换日志及失败回滚，任务暂停且不重放。不是进程/系统授权或账号登录镜像 | [PDF](../adr/workspace/006-pdf-reading.md)、[应用备份](../adr/workspace/008-content-backup.md) |
| 请求观测 | 消息操作按需显示持久请求的客户端首响应/首字、耗时、报告 Token 和全请求平均吞吐；缺失值为未知，不推算金额或服务器速度 | [结果投影](../adr/agent/006-model-data-budget-boundaries.md) |
| 工具、扩展与内置帮助 | Plugin/Skill/MCP 等贡献复用宿主授权与执行边界；技能按安装归属管理，当前消息输入框已有原子技能标记与斜杠发现，见[技能 ADR](../adr/skills/001-authoring-and-installation.md)；工具按来源发现和按需 schema，独立短名不机械命名空间化。内置帮助的资源读取仍是动态有效入口 | [工具契约](tool-contracts.md)、[安装归属 ADR](../adr/connectors/003-ownership-and-installation.md)、[插件计划](../architecture/plugin-platform-plan.md) |

消息中完整的 `math` 围栏和独占行块公式提供 KaTeX 离线预览，保留源码复制与原 Markdown；完整闭合的 `mermaid`、`svg` 围栏默认内嵌离线图，支持源码切换/复制/放大；完整有界 SVG 文件可在文件管理中预览，图内链接/配置和外部资源不执行；行内公式已接保守分隔符识别、原生位图混排及点击放大；不支持、未闭合和超限保持源码，Tiny 不支持图种同样回退。知识库设置已提供默认关闭的语义检索：明确选择资料和内置嵌入模型，复用受控 search/read；正文权威、本机派生缓存、修订/权限隔离及离线词法降级保持。连续转写、SAF 双向同步的已交付行为与验证边界见[增量条件](candidate-decisions.md#资料检索展示与输入增量)。

审计页支持对已脱敏工具调用字段进行全历史关键词分批检索，保留会话/工具/日期筛选；留存命令输出可跨会话分页搜索，系统日志搜索限当前 Helix 进程的有界快照。定时结果可在权限允许时发送无正文通知，点击仅审阅记录，不重放任务。

聊天时间线的展示、搜索和历史定位共用行索引。查询与窗口内容都相同时可复用匹配结果，流式内容变化后重新匹配。[Compose 性能实践](https://developer.android.com/develop/ui/compose/performance/bestpractices)

## 仍开放与未启动

| 范围 | 剩余条件 |
| --- | --- |
| 语音与模型 | 本机 Melo 朗读仍待在指定耳机上核对播放、停止与断开。云端语音的服务容量和指定声学场景分别验收。真实 token 偏差与物理内存峰值尚缺测量。[云端服务](tasks/HXA-307.md) · [本机朗读](tasks/HXA-310.md) |
| 单设备功能与恢复 | 按受影响路径核实明确的取消、恢复及资源故障。Owner 已关闭多设备／OEM／API 扩展与长期稳定性补测，未实测的组合保留为未覆盖。 |
| 未启动的扩展 | 生产子 Agent、远程、hooks/LSP、模型 PTY 等仍需独立需求与决策。[候选索引](candidate-decisions.md) |
| 正式发行 | 0.1.0 已直接分发。后续商店渠道、材料提交以及 OAuth 自有 HTTPS/App Link 的配置仍按各自条件决定。见[发行与外部条件](release-readiness.md)。 |

## 查阅方式

按任务编号查阅实现决策，请见[完成记录索引](../completion-records/index.md)。

现行规则见 [ADR](../adr/README.md) 与[总体架构](../architecture/overview.md)。开发预览版的渠道、版本源码和下载材料见 [v0.0.13 发布说明](../product/releases/v0.0.13.md)。
