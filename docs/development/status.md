# 当前实施状态

更新：2026-11-28。本页只维护当前能力、事实来源与开放边界；当前对话决定工作范围，操作范围遵循当前任务与 AGENTS 的有效授权。历史命令、统计和安装流水留在原任务/证据，不在这里重复。

## 当前能力与唯一说明入口

| 领域 | 当前事实 | 说明与证据 |
| --- | --- | --- |
| 对话与 UI | 原生 UI 已接入设计原型参考，页面状态与既有业务服务分层；编辑用户消息不自动发送/建分支，历史回答保留旧输入标记。原型不创造后台能力 | [UI 接入](ui-prototype-integration.md) |
| 内置模型与账号 | 邮箱登录；账号管理使用 Bearer，模型调用另带 ClientID。用户名注册选填、修改同步服务器，稳定账号 ID 不变；未登录可用自配 API、订阅或本地模型。云端目录成功缓存 5 分钟，失败保留缓存；完整目录确认下架时保留历史已选模型并引导切换，不静默替换或重放。账号额度使用同身份用量快照；精确模型能力和窗口沿 Provider 契约 | [账号](account-login-integration.md)、[HXA-307](tasks/HXA-307.md)、[Provider ADR](../adr/provider/001-models-and-connection.md) |
| 云端语音 | 云端 HTTP 识别上传 WAV，指定云合成模型支持 PCM 流式边收边播；自建模型 WS 支持 ready 后裸 PCM、ASR partial/final 与同回答 TTS 连续文本输入。ASR 进入 composer 编辑、不自动发送；停止朗读与取消 Agent 分离 | [语音契约](cloud-speech-integration.md)、[最新非真机回归](../evidence/development/nondevice-client-acceptance.md) |
| 工作区与 PRoot | Linux 工具在获准的 POSIX 工作区原位执行，主应用按声明登记产物。PATH 在复核当前权限与目录身份后映射，SAF 文件工具直接访问 Provider。CLI 需要跨目录输入时由用户或获准的文件操作显式复制 | [原位执行](proot-in-place-execution.md)、[工作区 ADR](../adr/workspace/004-workspace-binding.md) |
| 日志与结果 | 工具状态、持久正文、日志流与模型投影分开；同会话已结算成功/失败可补读。日志收取/ACK 不重执行原命令，UNKNOWN 不自动重放；原位内部日志包不包含整份工作副本 | [结果日志](result-log-closeout.md)、[结果契约](../adr/agent/006-model-data-budget-boundaries.md) |
| 执行与恢复 | TurnEngine 驱动 durable 生命周期，SessionWorkScheduler 仲裁 Queue/Goal；业务工具单次执行，明确安全条件下保留有界技术恢复，未知副作用不视为回滚 | [总体架构](../architecture/overview.md)、[执行审计](../adr/permissions/003-dispatch-and-audit.md) |
| 终端 | 独立于聊天；进入/新建 shell 与核对历史执行分开。普通工具按 CPU 最多四、压力降一；手动 PTY 最多四、Job 最多四，共享六槽，UNKNOWN 不冒充已释放容量 | [恢复与绑定](terminal-recovery-provider-bindings.md)、[覆盖安装故障](../bug-fixes/2026-10-19-terminal-package-replacement.md) |
| 知识库、分享、提醒与朗读 | HXA-308～314 的知识库、检索问答、确认式提醒、本机朗读和最小定时 Agent 均已有有界交付；分享面板打开不等于接收 App 已保存 | [知识库/分享](knowledge-conversation-integration.md#history-knowledge-sharing-closeout)、[知识库 ADR](../adr/workspace/007-local-knowledge.md)、[Goal ADR](../adr/goal/001-lifecycle-and-completion.md) |
| 会话附件 | 非图片默认提供元数据及稳定文件引用，由工具按需读取；图片仍走规范化视觉载荷。项目切换不搬迁附件，导入快照恢复保留引用，移除/永久会话删除按共享引用保护并可恢复回收 | [附件契约](../adr/agent/003-attachments.md)、[HXA-049 本轮范围与边界](../completion-records/HXA-049.md#2026-11-18元数据按需读取与快照生命周期当前候选) |
| 文档与应用备份 | PDF 导入复用隔离解析器，区分页覆盖、无文本和部分提取；回答引用可打开修订绑定的页/片段。设置中的本地备份默认包含会话、记忆、配置与任务历史，原件/工作区可选，静态凭据独立加密且默认关闭；恢复先预检与明确确认，重启前消费者屏障、替换日志及失败回滚，任务暂停且不重放。不是进程/系统授权或账号登录镜像 | [PDF](../adr/workspace/006-pdf-reading.md)、[应用备份](../adr/workspace/008-content-backup.md) |
| 请求观测 | 消息操作按需显示持久请求的客户端首响应/首字、耗时、报告 Token 和全请求平均吞吐；缺失值为未知，不推算金额或服务器速度 | [结果投影](../adr/agent/006-model-data-budget-boundaries.md) |
| 工具、扩展与内置帮助 | Plugin/Skill/MCP 等贡献复用宿主授权与执行边界；技能按安装归属管理，当前消息输入框已有原子技能标记与斜杠发现，见[技能 ADR](../adr/skills/001-authoring-and-installation.md)；工具按来源发现和按需 schema，独立短名不机械命名空间化。内置帮助的资源读取仍是动态有效入口 | [工具契约](tool-contracts.md)、[安装归属 ADR](../adr/connectors/003-ownership-and-installation.md)、[插件计划](../architecture/plugin-platform-plan.md) |

消息中完整的 `math` 围栏和独占行块公式提供 KaTeX 离线预览，保留源码复制与原 Markdown；完整闭合的 `mermaid`、`svg` 围栏默认内嵌离线图，支持源码切换/复制/放大；完整有界 SVG 文件可在文件管理中预览，图内链接/配置和外部资源不执行；行内公式已接保守分隔符识别、原生位图混排及点击放大；不支持、未闭合和超限保持源码，Tiny 不支持图种同样回退。知识库设置已提供默认关闭的语义检索：明确选择资料和内置嵌入模型，复用受控 search/read；正文权威、本机派生缓存、修订/权限隔离及离线词法降级保持。连续转写、SAF 双向同步的已交付行为与验证边界见[增量条件](candidate-decisions.md#资料检索展示与输入增量)。

审计页支持对已脱敏工具调用字段进行全历史关键词分批检索，保留会话/工具/日期筛选；留存命令输出可跨会话分页搜索，系统日志搜索限当前 Helix 进程的有界快照。定时结果可在权限允许时发送无正文通知，点击仅审阅记录，不重放任务。

## 最新验收及未通过项

2026-11-28 工具链复核完成。[审批](../adr/permissions/003-dispatch-and-audit.md)按已绑定的内置执行器展示实际代码和运行限制；[MCP 发现](../adr/mcp/001-client-and-discovery.md)按目录来源 ID 精确筛选；[后台命令](../adr/runtime/002-terminal-and-jobs.md)已校正显式时长、提交前失败的结算、ORPHANED 恢复与 AUTO 输出上限。两渠道完整 Debug 主机门禁通过。API 36 Developer Debug 在干净的应用测试数据上通过 5/5，覆盖审批前查看完整脚本、发现与禁用、后台注册及输出收取、等待不延长租期、运行时死亡后保留未知结果。已核对实装摘要并保留日用主包。旧模拟器数据中两条夹具安装前已为零字节，重新生成后同步关机、重启校验一致；原损坏原因未确定。本轮设备使用受控夹具。证据位于本地 `build/contract-review-20261128/` 的 `verified-debug.log`、`accepted.sha256` 和 `device-accepted/clean-baseline/`。

2026-11-28 [HXA-288](../completion-records/HXA-288.md) 归档。两渠道共享存储按卷定位在 API 36 各通过 22 项、API 29 各通过 19 项（仅主共享卷）。API 36 Developer Debug 正式聊天中，Luna 的四次 `bash` 首调用均成功，实际输出、持久答复和界面文本逐项相符。执行角色识别维持现有实现，理由见[架构收尾裁决](../evidence/development/architecture-closeout.md)。

2026-11-25 [Core 与上下文](../completion-records/HXA-234.md)、[原身份 Job 观察](../completion-records/HXA-236.md)、[执行容量与表单](../completion-records/HXA-238.md)按各卡功能范围归档。Core 回放源码摘要与最终 Debug 工作树一致；主应用与 PRoot 双死亡后，两次恢复读到同一条原 Job 记录，guest 仅启动一次。

API 36 正式聊天中，Luna 依据截图与 frame 点击目标一次，并准确报告新 frame；复用旧帧的动作被拒绝。点击后才出现的视觉短码盲读两轮精确匹配 1/2。动态表单替换按钮后，模型重新观察并提交，服务端只收到一次请求，最终答复准确返回随机回执。API 35 浏览器向 httpbin 提交的字段与服务端回显逐字一致。[Mobile Use 与浏览器验收](../completion-records/HXA-292.md)

[恢复](../completion-records/HXA-232.md)的 PRoot 停止超时和本地模型提交确认前取消均已设备实测。已修复订阅 Runtime 关闭时中断终态写入的问题。API 36 真实 Codex 请求在途停止，原 Turn、ModelCall 和 Runtime Job 均持久化为 `CANCELLED`，延时复查无续发。普通聊天停止已验收，无需上游回执。[插件生命周期](../completion-records/HXA-235.md)已归档。两个在途调用逐个退出，最后一个退出后才清理凭据。[HXA-125](../completion-records/HXA-125.md) 已按 Notion、Linear 两个服务结案，两家旧凭据在厂商撤销后均从 HTTP 200 变为 401。见[既有厂商撤销记录](mcp-oauth-acceptance.md)。

2026-11-25 API 36 连续两次强杀后，[Goal](../completion-records/HXA-232.md) 预算每轮只结算一次，耗尽后拒绝第三轮，增额并解除阻塞后才获准。[子分支](../completion-records/HXA-236.md) 持有父 Job 句柄时，查询、等待、取消和收取均被拒，父会话仍能控制原 Job。该设备用例 1/1 通过。

同日独立 API 36 上，[插件](../completion-records/HXA-235.md) 撤销、卸载和取消用例 4/4 通过。[执行容量](../completion-records/HXA-238.md) 用例中，JS 进程死亡后，原终端与四个 PRoot Job 继续占槽；取消一个 Job 并释放容量后，新 Job 获准并返回预期输出。

2026-11-25 [有界 PDF 读取与总结](../completion-records/HXA-283.md)归档。日用 API 36 上，Luna 在正式聊天中读取三页合成 PDF，最终请求包含三页回执。逐项核对最终回答的跨页决策、数值和页码，10/10 通过。此前的扫描页六位码盲读为独立样本。

2026-11-25 [Workspace 搜索与目录选择](../completion-records/HXA-289.md)归档。会话和项目的工作目录选择器可按名称或目录标识筛选，确认前可辨认同名来源。日用 API 36 Developer Debug 的选择器 9 项、文件页来源显示 1 项均通过，覆盖精确选择、不可用状态和浏览后取消。Luna 在两种文件布局中各只读两份文件并准确回答。

2026-11-25 [Advanced 媒体任务](../completion-records/HXA-240.md)按快照产物发布范围归档。API 36 Developer Debug 的正式 Luna 聊天发布 `mirror.png`，独立解码核对 3,132 个像素，后续模型请求引用原工具回填，终答文件名、尺寸和完整摘要均匹配。原位同目录输出样本失败。

2026-11-25 [输入框草稿与权限](../completion-records/HXA-239.md)在日用 API 36 通过同一次主进程死亡复测：冷启动后两个会话各自恢复原草稿及权限，零消息、零 Turn。

2026-11-25 [会话执行交互](../completion-records/HXA-271.md)按已有设备证据归档。OnePlus/API 34 上两个进程中断场景已实跑，Qwen 截图和坐标动作 2/2；后续 API 36 已验证插件配置引导及浮窗手势。第三方账号任务需另行指定。

2026-11-25 按既有证据归档三项：[J2 同执行等待与后台释放](../completion-records/HXA-248.md)、[受控跨会话查证与投递](../completion-records/HXA-295.md)、[本机提醒](../completion-records/HXA-309.md)。提醒的系统重启与强制 Doze 取自 10-19 模拟器记录，通知与强停恢复取自 11-18 真机记录。

2026-11-25 单设备进程中断恢复专项已收尾。API 36 上真实 Luna 在归档回执已入库、尚未入库时均自动读回并只返回请求的回执号；单独询问缺少回执的原调用是否成功时，准确返回 `UNKNOWN`。最终候选 3/3 通过，每例只移动一次，无需手动继续。HXA-232 已归档。最终 Developer Debug 上，订阅与 PRoot 在主进程强杀后各重开两次，均在首次人工点击前自动确认原结果，每个原调用仅一份产物。双渠道 Debug 门禁通过，同一 Developer APK 已覆盖安装至日用 Helix_API_36。详见 [HXA-232](../completion-records/HXA-232.md#修复恢复答复的精确格式)。

2026-11-18 UTC 已发布 v0.0.12 开发预览，包含近期账号、模型目录、附件和 UI 收尾。当前发布的本地主机、双渠道核心/R8、签名安装及分发证据见[发布记录](../evidence/development/v0.0.12-publication-2026-11-18.md)；不扩大到多设备、长稳或商店正式发行。

Owner 已人工确认真实注册、邮箱密码登录、免密码改名、人机验证后手动发码、密码重置及新密码登录成功。注册、邮箱绑定和找回密码共用单卡验证页，proof 绑定用途与账号上下文并在发码时一次性消费。账号交互最终 Debug 门禁、API 36 Developer 的 28 项设备用例和 14 次窄屏／大字体复测通过。[账号任务](tasks/HXA-307.md#2026-11-19-账号交互统一与免密码改名)

用户页及通知、用量、资料、改密和找回密码页面共用导航窗口。API 36 导航与布局回归 26 项及录屏复测通过。模型目录缓存与刷新、保留历史选模及长标题布局通过 24 项核心与 9 项 UI 回归；会话列表保留目录绑定，隐藏内部目录引用。[账号导航](tasks/HXA-307.md#用户页返回闪烁) · [模型目录](tasks/HXA-307.md#2026-11-18-目录刷新与历史选择) · [会话列表](ui-prototype-integration.md#实际安装入口复核与内部路径隐藏2026-11-18)

附件按需读取通过真实模型回归，封闭目录内未登记快照可在启动时回收。附件候选通过 Debug/Release 主机门禁、API 29/34/36 共 123 项 Debug 回归及 Consumer Release 4 项冒烟。API 31–34/S Extensions 13+ 的 PDF 文本提取分支缺正向设备证据，已随扩展矩阵关闭补测。[附件验收](../completion-records/HXA-049.md#2026-11-18-后续收尾)

API 36 的生产额度读取及云 TTS→ASR 固定句往返通过。冻结 WAV 经账号 HTTP ASR 识别，严格比对 10/10；旧失败音频未复测。Owner 真机手测口述与朗读正常。[云端语音](tasks/HXA-307.md#2026-11-21-同句新音频的云识别基线) · [本机朗读](tasks/HXA-310.md)

Luna 通过四项固定真实业务基线。API 36 正式聊天中，DeepSeek 独立搜索返回的来源进入最终回答；内置 Luna 原生搜索开启时保存 Android 官网引用，关闭时三次请求均无原生搜索。Tavily 按官方协议通过离线用例。API 35 正式聊天已完成 Hugging Face 官方 MCP 资源读取、审批、落库和后续消费，准确回答正文中的两个事实。API 36 同图换模对照两款本地模型各 0/1。此前内置模型分别读对本机 PNG、JPEG 的随机短码。[搜索](../completion-records/HXA-290.md) · [MCP Resources](../completion-records/HXA-291.md)

Codex 订阅已按真实目录、正式文本聊天和在途停止结案，用户侧引导和移动终端按已验设备范围归档。[订阅](../completion-records/HXA-190.md) · [引导与终端](../completion-records/HXA-237.md)

## 仍开放与未启动

| 范围 | 剩余条件 |
| --- | --- |
| 语音与模型 | 本机 Melo 朗读仍待在指定耳机上核对播放、停止与断开。云端语音的服务容量和指定声学场景分别验收。真实 token 偏差与物理内存峰值尚缺测量。[云端服务](tasks/HXA-307.md) · [本机朗读](tasks/HXA-310.md) |
| 单设备功能与恢复 | 按受影响路径核实明确的取消、恢复及资源故障。Owner 已关闭多设备／OEM／API 扩展与长期稳定性补测，未实测的组合保留为未覆盖。[资源复核](../evidence/development/resource-gate-review-2026-10-12.md) |
| 未启动的扩展 | 生产子 Agent、远程、hooks/LSP、模型 PTY 等仍需独立需求与决策。[候选索引](candidate-decisions.md) |
| 正式发行 | 选定渠道、正式签名与升级身份后，再做候选包验收及提交准备。OAuth 自有 HTTPS/App Link 也依赖发行身份。[发行与外部条件](roadmap.md#发行与外部条件) |

## 查阅方式

现行规则查 [ADR](../adr/README.md) 与[总体架构](../architecture/overview.md)；任务实施查[完成记录索引](../completion-records/index.md)和[证据索引](../evidence/README.md)。历史阶段记录是当时证据，不覆盖当前源码和接受的契约，也不授予新的设备、账号、清数据或发布权限。
