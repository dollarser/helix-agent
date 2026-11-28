# 当前实施状态

更新：2026-11-29。本页只维护当前能力、事实来源与开放边界；当前对话决定工作范围，操作范围遵循当前任务与 AGENTS 的有效授权。历史命令、统计和安装流水留在原任务/证据，不在这里重复。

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

## 仍开放与未启动

| 范围 | 剩余条件 |
| --- | --- |
| 语音与模型 | 本机 Melo 朗读仍待在指定耳机上核对播放、停止与断开。云端语音的服务容量和指定声学场景分别验收。真实 token 偏差与物理内存峰值尚缺测量。[云端服务](tasks/HXA-307.md) · [本机朗读](tasks/HXA-310.md) |
| 单设备功能与恢复 | 按受影响路径核实明确的取消、恢复及资源故障。Owner 已关闭多设备／OEM／API 扩展与长期稳定性补测，未实测的组合保留为未覆盖。[资源复核](../evidence/development/resource-gate-review-2026-10-12.md) |
| 未启动的扩展 | 生产子 Agent、远程、hooks/LSP、模型 PTY 等仍需独立需求与决策。[候选索引](candidate-decisions.md) |
| 正式发行 | 选定渠道、正式签名与升级身份后，再做候选包验收及提交准备。OAuth 自有 HTTPS/App Link 也依赖发行身份。[发行与外部条件](roadmap.md#发行与外部条件) |

## 最新验收及未通过项

**11-29 长聊天搜索、历史定位与流式跟随**　展示、搜索与历史定位共用时间线行索引。相同查询在同一窗口投影上复用匹配结果，窗口或流式内容变化后重新匹配。流式跟随按实际布局滚动。双渠道 Debug 主机门禁通过。API 36 arm64 Developer Debug 的时间线和消息交互设备回归 13/13 通过，覆盖连续增长、上滑后保持阅读位置及显式回到最新。[Compose 性能实践](https://developer.android.com/develop/ui/compose/performance/bestpractices)

每轮使用同一份 2,000 Turn 夹具，按基线、候选、候选、基线交替安装。每版每项交互测 6 次。首轮搜索输入至旧消息可见的中位数从 833 增至 1,017 ms；消除重复扫描后，复测同轮基线与最终候选分别为 1,125 和 930 ms。复测历史跳转为 504 和 440 ms，抽屉为 114 和 116 ms，输入法为 143 和 40 ms。端到端计时含测试同步，两轮基线有波动。

独立启动 Activity 后每版执行两轮固定手势，四轮均确认可见消息位置改变。复测两版合并各自有效帧的 P95 为 35.25 和 33.84 ms，超过实际截止时间的比例分别为 60/906（6.62%）和 60/920（6.52%）。单轮 P95 范围重叠。两版交互计时共用 `probe2-test.apk`。构建来源见 `build/ui-interaction-20261129/retest/provenance.json`，两轮原值见同级 `perf/paired-results.json` 与 `perf-retest/paired-results.json`，逐方法回执见 `perf-retest/library-01/methods.json`。已关闭专用只读副本，日用 `Helix_API_36` 已覆盖安装，实装摘要与最终候选一致，见 `retest/install-daily.log`。

**11-29 公共实现与测试夹具整理**　双渠道 Debug 主机门禁通过，Developer Debug AndroidTest APK 已单独编译。设备运行器和 PRoot 恢复宿主脚本的 Python 测试共 25/25 通过。API 36 Developer Debug 代表用例 7/7 通过，覆盖审批、MCP、模型回环请求、取消断连、失败重试和私有进程初始化。PRoot 两阶段另有 2/2 通过：运行中终止 `:proot` 后按原 Job ID 查询，状态为 `ORPHANED`、无退出码，命令启动标记仍只有一条。日用 `Helix_API_36` 已覆盖安装，实装 APK 的 SHA-256 与设备回归候选一致。本轮构建、逐方法回执和安装记录位于 `build/cleanup-20261129/joint/`。本机默认 SGLang 端口连接被拒，未执行真实服务冒烟。

**11-29 模块职责重构**　双渠道 Debug 主机门禁通过。API 36 Developer Debug 集成回归 28/28，覆盖 Goal 容量复查与实际发送的搜索配置边界、会话切换、回答后重开草稿与附件，以及文件服务授权。独立 SAF 9/9，包含空游标与零行结果的区分；共享存储授权和撤权各 1/1。日用 `Helix_API_36` 已覆盖安装，实装摘要与设备回归 APK 一致。最终构建、逐项设备回执和安装记录位于 `build/modularity-20261129/receipt-checked/`。

**11-28 工具链**　双渠道 Debug 主机门禁通过。API 36 Developer Debug 干净基线 5/5，覆盖完整脚本[审批](../adr/permissions/003-dispatch-and-audit.md)、[MCP 发现](../adr/mcp/001-client-and-discovery.md)与禁用、[后台命令](../adr/runtime/002-terminal-and-jobs.md)注册与收取、等待不续租、运行时死亡后保留未知结果。旧模拟器两条夹具在安装前已为零字节，原因未明；重建后重启校验一致。该轮使用受控夹具。构建、实装摘要与设备证据在 `build/contract-review-20261128/` 下的 `verified-debug.log`、`accepted.sha256` 和 `device-accepted/clean-baseline/`。

| 领域 | 已验范围与边界 | 证据 |
| --- | --- | --- |
| 工作区与命令 | 两渠道主共享卷定位在 API 36 各通过 22 项、API 29 各通过 19 项。API 36 Developer 正式聊天四次 `bash` 首调用的输出、持久答复和界面均相符；目录选择器 9 项、文件来源显示 1 项通过，两种布局均只读两份文件并答对 | [HXA-288](../completion-records/HXA-288.md) · [架构收尾裁决](../evidence/development/architecture-closeout.md) · [Workspace 搜索与目录选择](../completion-records/HXA-289.md) |
| 媒体与 PDF | API 36 Developer 正式聊天发布快照，3,132 像素、后续请求和终答均核对通过；**原位同目录输出样本失败**。API 36 三页 PDF 回执进入最终请求，跨页回答 10/10，扫描页盲读为独立样本。附件按需读取通过真实模型回归，Debug/Release 主机、API 29/34/36 共 123 项 Debug 及 Consumer Release 4 项冒烟通过。**API 31–34/S Extensions 13+ 的 PDF 文本提取缺正向设备证据，补测已关闭** | [Advanced 媒体任务](../completion-records/HXA-240.md) · [有界 PDF 读取与总结](../completion-records/HXA-283.md) · [附件验收](../completion-records/HXA-049.md#2026-11-18-后续收尾) |
| 手机操作与浏览器 | API 36 Luna 按截图点击并报告新帧，旧帧被拒；**点击后短码盲读 1/2**。按钮替换后重新观察，服务端只收到一次提交，随机回执正确。API 35 httpbin 回显与提交一致。OnePlus/API 34 两个中断场景实测，Qwen 截图与坐标动作 2/2；API 36 已验插件引导和浮窗手势。第三方账号任务需另行指定 | [Mobile Use 与浏览器验收](../completion-records/HXA-292.md) · [会话执行交互](../completion-records/HXA-271.md) |
| 搜索与模型 | Luna 四项真实业务基线通过。API 36 DeepSeek 来源进入终答，Luna 原生搜索开启时留存引用、关闭时三次均未调用。Tavily 仅验离线协议。API 35 正式聊天获批读取并持久化 Hugging Face MCP 资源，随后答对两项事实。**API 36 两款本地模型同图各 0/1**；此前内置模型读对 PNG、JPEG 短码 | [搜索](../completion-records/HXA-290.md) · [MCP Resources](../completion-records/HXA-291.md) |
| 恢复与停止 | API 36 Luna 在回执已入库、未入库及单问未知结果三例均准确回复（3/3），无重复移动。Developer Debug 强杀后订阅与 PRoot 各重开两次，人工点击前确认原结果，各仅一份产物。PRoot 停止超时、本地模型提交确认前取消已实测；API 36 真实 Codex 在途停止后三层记录均为 `CANCELLED`，无续发。连续两次强杀后 Goal 每轮仅结算一次，耗尽拒绝第三轮，增额解阻后才获准 | [恢复](../completion-records/HXA-232.md) · [HXA-232](../completion-records/HXA-232.md#修复恢复答复的精确格式) · [订阅](../completion-records/HXA-190.md) |
| 执行与凭据 | Core 回放摘要匹配最终 Debug 源码；双进程死亡后两次恢复同一 Job，guest 只启动一次。API 36 子分支访问父 Job 被拒（1/1）；JS 死亡后终端及四个 Job 继续占槽，释放一槽后新 Job 成功。插件撤销、卸载和取消 4/4，在途调用全部退出后才清凭据。Notion、Linear 厂商撤销旧凭据后均由 HTTP 200 转为 401 | [Core 与上下文](../completion-records/HXA-234.md) · [原身份 Job 观察](../completion-records/HXA-236.md) · [执行容量与表单](../completion-records/HXA-238.md) · [插件生命周期](../completion-records/HXA-235.md) · [HXA-125](../completion-records/HXA-125.md) · [既有厂商撤销记录](mcp-oauth-acceptance.md) |
| 会话与提醒 | API 36 强杀后两个会话各自恢复草稿及权限，零消息、零 Turn。引导、终端、后台等待、跨会话查证及投递按既有范围归档。提醒重启与强制 Doze 见 10-19 模拟器记录，通知与强停恢复见 11-18 真机记录 | [输入框草稿与权限](../completion-records/HXA-239.md) · [引导与终端](../completion-records/HXA-237.md) · [J2 同执行等待与后台释放](../completion-records/HXA-248.md) · [受控跨会话查证与投递](../completion-records/HXA-295.md) · [本机提醒](../completion-records/HXA-309.md) |
| 账号与语音 | Owner 实测注册、登录、免密码改名、验证后发码、重置及新密码登录。Debug 门禁、API 36 Developer 28 项账号用例及 14 次布局复测通过；导航 26 项及录屏、目录 24 项核心和 9 项 UI 回归通过。API 36 生产额度读取与 TTS→ASR 往返通过，冻结 WAV 严格比对 10/10；**旧失败音频未复测**。Owner 真机口述与朗读正常 | [账号任务](tasks/HXA-307.md#2026-11-19-账号交互统一与免密码改名) · [账号导航](tasks/HXA-307.md#用户页返回闪烁) · [模型目录](tasks/HXA-307.md#2026-11-18-目录刷新与历史选择) · [会话列表](ui-prototype-integration.md#实际安装入口复核与内部路径隐藏2026-11-18) · [云端语音](tasks/HXA-307.md#2026-11-21-同句新音频的云识别基线) · [本机朗读](tasks/HXA-310.md) |
| 开发预览 | 11-18 UTC 发布 v0.0.12，证据覆盖本地主机、双渠道核心/R8、签名安装和分发；多设备、长稳与商店正式发行在范围外 | [发布记录](../evidence/development/v0.0.12-publication-2026-11-18.md) |

## 查阅方式

现行规则查 [ADR](../adr/README.md) 与[总体架构](../architecture/overview.md)；任务实施查[完成记录索引](../completion-records/index.md)和[证据索引](../evidence/README.md)。历史阶段记录是当时证据，不覆盖当前源码和接受的契约，也不授予新的设备、账号、清数据或发布权限。
