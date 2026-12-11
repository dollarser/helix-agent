# UI 原型接入与功能分层

范围：以当前真实能力为准，将原型作为视觉和任务组织参考，不以像素一致率为验收。保留现有 UI/账号在途修改和所有用户数据；首轮交付时未提交；后续复核获准本地提交，见[发现与语音复核](tool-discovery-followup.md)。基线为 `168cdbe5`。

## 首轮覆盖映射（2026-10-22）

下表将首轮 55 个原型视图映射到 Android 实现。对话框和 Activity 按实际入口呈现，加载、空态和失败由真实状态驱动。

| 视图 | Compose / 现有状态与接口 | 操作与适配边界 | 设计处理 |
| --- | --- | --- | --- |
| `startup` 启动与恢复 | [AppStartupScreen.kt](../../app/src/main/kotlin/com/hilex/app/AppStartupScreen.kt)；AppStartupScreen / StartupState | 启动、失败、预览库重建确认。独立启动首帧；不因视觉改版清库。 | 修复首帧主题 |
| `question-input` 请求用户输入 | [UserQuestionDialog.kt](../../app/src/main/kotlin/com/hilex/app/ui/UserQuestionDialog.kt)；UserQuestionService / UserQuestionDialog | 单选、多选、自填、取消。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `background` 后台工作与调用结果 | [BackgroundTaskDialog.kt](../../app/src/main/kotlin/com/hilex/app/ui/BackgroundTaskDialog.kt)；ChatService / BackgroundTaskUi | 状态、停止、结果、调用清单。运行、停止请求、退出、结果读取及模型消费分别呈现。 | 复用既有真实界面；共享主题影响 |
| `chat` 当前会话 | [ChatScreen.kt](../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/ChatScreen.kt)；ChatService.screen / ConversationIntents | 发送、停止、消息操作、草稿。需薄 UI 状态：原处语音、保留草稿、独立消息编辑；不触发隐式发送。 | 重新设计导航/输入/独立编辑 |
| `history` 全部会话 | [ConversationHistoryScreen.kt](../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/ConversationHistoryScreen.kt)；ChatService.sessions / sessionSearch | 搜索、打开、重命名、归档、恢复。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `search` 会话内搜索 | [ConversationSearch.kt](../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/ConversationSearch.kt)；ConversationSearchController / ChatService.findHistoryMessage | 搜索、定位消息。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `session` 会话设置 | [SessionSettingsScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/SessionSettingsScreen.kt)；ChatService / SessionPermissionEditService | 工作区、专家、连接器、导出、归档。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `history` 内的项目行 | [ProjectConversationList.kt](../../app/src/main/kotlin/com/hilex/app/projects/ui/ProjectConversationList.kt) | 点击项目名原地展开成员，齿轮打开设置，加号创建项目会话；按项目名或说明搜索。 | 原型 DOM 覆盖展开、收起、搜索和成员打开 |
| 项目行齿轮 | [ProjectEditor.kt](../../app/src/main/kotlin/com/hilex/app/projects/ui/ProjectEditor.kt) | 编辑名称、说明、共享指令和工作目录，访问项目记忆，确认删除。归档与恢复由会话行提供。 | 原型 DOM 覆盖设置、取消、删除及会话归档恢复 |
| `models` 模型与连接 | [SettingsScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/SettingsScreen.kt)；ProviderService / ProviderManager | 来源分组、连接、配置、选择。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用真实来源/目录；主题与导航更新 |
| `provider` 自配 API | [ProviderFormDialog.kt](../../app/src/main/kotlin/com/hilex/app/provider/ui/ProviderFormDialog.kt)；ProviderService / ProviderFormDialog | 模板、校验、保存、连接检测。直接复用三协议与校验；不复制 HTML 校验器。 | 复用原表单/校验；主题更新 |
| `subscription` 订阅服务 | [SubscriptionScreen.kt](../../runtime/cli-app/src/main/kotlin/com/hilex/runtime/cli/app/SubscriptionScreen.kt)；SubscriptionScreen / CLI Runtime | 登录、版本、认证目录。保留独立 Runtime Activity 与认证所有权，不模拟订阅登录。 | 原生视图换色/字号/限宽 |
| `local` 本地模型 | [LocalModelStorageSection.kt](../../app/src/main/kotlin/com/hilex/app/ui/LocalModelStorageSection.kt)；LocalModelStorageSnapshot / 既有 load、clear 回调 | 导入、加载、卸载、能力信息。仅呈现真实资产状态；不新增推荐目录或自动下载。 | 复用既有真实界面；共享主题影响 |
| `account` 账号与服务 | [AccountSettings.kt](../../app/src/main/kotlin/com/hilex/app/ui/AccountSettings.kt)；AccountSession / AccountSettings | 未登录、已登录、过期、退出。已有真实登录/过期；保留原模型搜索返回，不强制登录。 | 入口/视觉接入既有在途修改；账号链独立记录 |
| `tasks` 全部任务 | [TasksScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/TasksScreen.kt)；ChatService.backgroundTasks / recoveryPanels | 筛选、打开、精确停止。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用真实任务投影/动作；共享主题 |
| `goal` 目标详情 | [GoalDialog.kt](../../app/src/main/kotlin/com/hilex/app/ui/GoalDialog.kt)；ChatService / Goal controls | 进展、阻塞、暂停、继续、取消。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `plan` 计划审阅 | [PlanReviewDialog.kt](../../app/src/main/kotlin/com/hilex/app/ui/PlanReviewDialog.kt)；ChatService / PlanReviewDialog | 版本、审阅、执行边界。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `scheduled` 定时 Agent | [ScheduledAgentScreen.kt](../../app/src/main/kotlin/com/hilex/app/scheduled/ScheduledAgentScreen.kt)；ScheduledAgentService | 规则、时间、范围、启停、发生记录。无新增错过策略字段；保留 PLAN 与冻结范围。 | 复用既有真实界面；共享主题影响 |
| `artifacts` 全部成果 | [ArtifactsScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/ArtifactsScreen.kt)；ChatService.artifactFiles / backgroundTasks | 类型筛选、预览、引用、实际能力内分享。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 统一内容卡片 |
| `artifact` 成果详情 | [CommandResultDetailScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/CommandResultDetailScreen.kt)；ChatService / FileManagerService | 正文、来源、结果状态。复用既有有界模态预览与详情；宽屏保留原生阅读面，避免新建文件读取/权限路径。 | 复用有界原生预览/详情；不新增并行文件读取路径 |
| `knowledge` 知识库 | [KnowledgeScreen.kt](../../app/src/main/kotlin/com/hilex/app/knowledge/KnowledgeScreen.kt)；KnowledgeService / noteService | 来源/笔记、搜索、多选、问答。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 列表重排为单一滚动流/卡片/开关名称 |
| `source` 来源详情 | [KnowledgeScreen.kt](../../app/src/main/kotlin/com/hilex/app/knowledge/KnowledgeScreen.kt)；KnowledgeService | 原件、提取、引用、笔记。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用真实提取/引用/删除界面 |
| `note` 知识笔记 | [KnowledgeScreen.kt](../../app/src/main/kotlin/com/hilex/app/knowledge/KnowledgeScreen.kt)；KnowledgeNoteService | 编辑、引用快照、保存。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用原编辑/保存服务 |
| `question` 知识问答（历史提案） | [KnowledgeQuestionHistory.kt](../../app/src/main/kotlin/com/hilex/app/knowledge/KnowledgeQuestionHistory.kt) / 现有 ChatScreen | 2026-10-25 Owner 确认融合原型后移除独立生成链，新提问使用会话引用，旧记录保留。 | 新路径见[知识库与会话引用](knowledge-conversation-integration.md) |
| `collect` 收集到 Helix | [KnowledgeCaptureActivity.kt](../../app/src/main/kotlin/com/hilex/app/knowledge/KnowledgeCaptureActivity.kt)；KnowledgeService / KnowledgeCaptureActivity | 材料校验、收集、不自动发送。保留系统 SEND/SEND_MULTIPLE 与 URI 校验，不把模拟 URI 当真实文件。 | 复用既有真实界面；共享主题影响 |
| `memory` 人格与记忆 | [MemoryDialog.kt](../../app/src/main/kotlin/com/hilex/app/ui/MemoryDialog.kt)；MemoryService / MemoryDialog | 会话人格、记忆编辑、显式保存。保留现有会话/项目记忆所有权；不增加云同步。 | 复用既有真实界面；共享主题影响 |
| `reminders` 提醒 | [ReminderScreen.kt](../../app/src/main/kotlin/com/hilex/app/reminder/ReminderScreen.kt)；ReminderService | 列表、创建、暂停、时间解释。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `reminder` 编辑提醒 | [ReminderInterpretScreen.kt](../../app/src/main/kotlin/com/hilex/app/reminder/ReminderInterpretScreen.kt)；ReminderService / ReminderInterpretScreen | 时间/时区/重复、预览、确认。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `files` 文件管理器 | [FilesScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/FilesScreen.kt)；FileManagerService / SafTreeService | 位置、选择、预览、编辑、恢复、引用。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 统一入口卡片与共享主题 |
| `file` 文件编辑与预览 | [FilesScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/FilesScreen.kt)；FileManagerService / FilesPreviewDialog | 直接编辑、保存冲突、恢复。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `location` 文件位置 | [FileLocationNavigation.kt](../../app/src/main/kotlin/com/hilex/app/ui/FileLocationNavigation.kt)；LocalFileLocation / FileConversationHandoff | 应用工作区、授权目录。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `terminal` 终端 | [ManualTerminalScreen.kt](../../app/src/developer/kotlin/com/hilex/app/terminal/ManualTerminalScreen.kt)；ManualTerminalViewModel / ManualTerminalModule | 命令、运行、停止、会话。Developer 条件能力；保留真实 PTY、停止/退出/UNKNOWN 与恢复边界。 | 复用现有终端与主题 |
| `browser` 浏览器 | [BrowserScreen.kt](../../feature/browser/src/main/kotlin/com/hilex/feature/browser/ui/BrowserScreen.kt)；BrowserController / BrowserScreen | 地址、后退、标签、网页边界。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 仅原生外壳共享主题；不改外部网页内容 |
| `git` Git 状态 | [GitStatusScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/GitStatusScreen.kt)；ChatService.gitWorkspaceReader / GitWorkspaceReader | 当前会话仓库、差异、边界。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `extensions` 插件 | [ExtensionsScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/ExtensionsScreen.kt)；PluginService / ExtensionsScreen | 已添加/发现/添加；配置/提示与工具/详情。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 统一已装插件卡片与共享主题 |
| `plugin` 插件详情 | [ExtensionsScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/ExtensionsScreen.kt)；PluginService / plugin setup | 能力、前置、配置、启用、卸载。不添加全局插件启用开关；配置/工具/会话选择分开。 | 复用真实配置/工具/详情与权限；共享卡片；未安装新插件 |
| `market` 市场 | [ExtensionsScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/ExtensionsScreen.kt)；MarketplaceSection / existing install service | 检索、详情、实际能力内安装。仅用实际可用目录与安装能力；无可用目录时显示真实空/错误。 | 复用既有真实界面；共享主题影响 |
| `connectors` 连接器 | [ExtensionsScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/ExtensionsScreen.kt)；ConnectorSection / MCP service | 配置、OAuth 实际能力内、状态、会话启用。保留真实 OAuth/设备码/配置入口，不新增 IMA/腾讯文档伪连接器。 | 复用既有真实界面；共享主题影响 |
| `skills` 技能 | [StandaloneSkillsSection.kt](../../app/src/main/kotlin/com/hilex/app/ui/StandaloneSkillsSection.kt)；StandaloneSkillsSection / Skill service | 导入、创作、查看、使用。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `skill` 技能编辑 | [SkillSessionPanel.kt](../../app/src/main/kotlin/com/hilex/app/ui/SkillSessionPanel.kt)；SkillSessionPanel / Skill service | 内容、来源、保存、会话选择。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用既有真实界面；共享主题影响 |
| `settings` 通用设置 | [SettingsScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/SettingsScreen.kt)；SettingsScreen / preference services | 账号、语言、语音、网络、关于。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 入口改为图标行/统一分组 |
| `defaults` Agent 默认行为 | [RunControlSettingsSection.kt](../../app/src/main/kotlin/com/hilex/app/ui/RunControlSettingsSection.kt)；RunControlStore | 后续 Turn、输出、Goal 自动轮数。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用现有参数/保存契约；统一分组 |
| `permissions` 权限与安全 | [SettingsScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/SettingsScreen.kt)；SafetyProfileStore / SessionPermissionEditService / EgressRuleService | 会话预设、脚本调用工具、JavaScript 原生访问、LAN、出站规则。保留既有权限权威，不能从原型开关授予权限。 | 复用既有安全语义；统一分组；未扩大权限 |
| `system` 系统权限 | [SystemPermissionsScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/SystemPermissionsScreen.kt)；SystemPermissionsScreen / system launchers | 麦克风、通知、文件授权、拒绝。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用系统 launcher；未授予新权限 |
| `runtime` 终端 → 运行环境 | [SettingsScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/SettingsScreen.kt)；ProotToolModule / LinuxEnvironmentScreen | Pro 终端专属 Linux 状态与维护；准备度、能力中心直达同一页。订阅运行时仍有独立入口。 | 复用真实运行时状态与入口 |
| `proot` PRoot 环境 | [ProotEnvScreen.kt](../../runtime/proot-client/src/main/kotlin/com/hilex/runtime/proot/client/ProotEnvScreen.kt)；ProotEnvScreen / Runtime client | 安装、进度、取消、状态。Developer 条件能力；重建/清理不在视觉验收中实际执行。 | 复用既有真实界面；共享主题影响 |
| `storage` 存储管理 | [StorageUsageSection.kt](../../app/src/main/kotlin/com/hilex/app/ui/StorageUsageSection.kt)；StorageUsageService / StorageUsageSection | 分类、缓存、模型、清理确认。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用存储管理；统一分组；未实际清理 |
| `audit` 诊断与审计 | [AuditScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/AuditScreen.kt)；AuditLogService | 记录、筛选、报告、能力链接。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用真实筛选/脱敏投影；纯列表提取 |
| `readiness` 就绪检查 | [CapabilityReadinessScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/CapabilityReadinessScreen.kt)；AppContainer / readiness projection | 检查、缺失条件、对应设置。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用就绪事实；共享主题 |
| `capabilities` 能力目录 | [CapabilitiesScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/CapabilitiesScreen.kt)；AppContainer / capability projection | 渠道、条件、实际可用性。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 统一内容卡片 |
| `setup` 首次配置 | [StartupPermissionsScreen.kt](../../app/src/main/kotlin/com/hilex/app/ui/StartupPermissionsScreen.kt)；StartupPermissionsScreen / FirstLaunchStore | 可选权限、选择模型、就绪。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 展示可跳过的系统权限页 |
| `speech` 语音设置 | [CloudSpeechSettings.kt](../../app/src/main/kotlin/com/hilex/app/ui/CloudSpeechSettings.kt)；SpeechSettingsStore / VoiceCapture / ReadAloud | 本地/云端、资源、上传说明。原处转写；HTTP 分段与 WS 持续流式按实际配置标注；不称原生全双工。 | 替换语音弹窗为原处输入 |
| `network` 网络设置 | [NetworkSettingsActivity.kt](../../app/src/main/kotlin/com/hilex/app/network/NetworkSettingsActivity.kt)；NetworkSettingsActivity / hosts service | hosts 编辑、保存、校验。原型 catalog 的代理/DNS 文案不采用，实际只呈现已有 hosts 编辑器。 | 复用 hosts Activity；入口图标/主题；未修改网络配置 |
| `mobile` 设备自动化 | [MobileUseSettings.kt](../../app/src/developer/kotlin/com/hilex/app/automation/MobileUseSettings.kt)；MobileUseSettings / Advanced availability | Advanced、授权、可用性。Developer 条件能力；不新增系统权限或自动化授权。 | 复用既有真实界面；共享主题影响 |
| `about` 关于 Helix | [AboutHelixSection.kt](../../app/src/main/kotlin/com/hilex/app/ui/AboutHelixSection.kt)；AboutHelixSection / build metadata | 渠道、版本、许可。直接复用现有领域服务；仅调整呈现、导航和操作可发现性。 | 复用真实构建信息；共享分组 |

## 关键状态与操作

| 场景 | 预期行为 |
| --- | --- |
| `blank` 新会话 / 空白 | 空会话显示输入入口，导航可用。 |
| `login-return` 模型 → 登录 → 返回 | 登录后返回原入口，保留草稿与查询。 |
| `expired` 账号过期 / 保留草稿 | 提示账号过期，保留草稿。 |
| `stream` 生成中 / 停止 | 重建或切换会话后正确显示生成状态，最终回复只持久化一次。 |
| `voice` 语音 → 输入框实时识别 → 原处编辑 | 识别文本在输入框内预览，可原处编辑。 |
| `approval` 工具审批 / 拒绝 | Activity 重建后拒绝调用，保留原绑定并持久化 DENIED。 |
| `unknown` 副作用未知 / 不重放 | 保留 UNKNOWN 状态，允许查询原调用，避免重放。 |
| `blocked` Goal 阻塞 / 恢复 | 显示阻塞原因和适用的恢复操作。 |
| `permission` 麦克风拒绝 | 拒绝权限后不采集音频。 |
| `error` 加载错误 / 重试 | 呈现对应错误和可用的重试入口。 |
| `empty` 检索空结果 | 知识库或内容检索为空时显示对应空态。 |
| `loading` 加载中 / 取消 | 显示当前主题的加载状态，取消后停止采集。 |
| `conflict` 文件版本冲突 | 显示文件版本冲突，保留恢复入口。 |
| `first` 首次启动 | 按当前主题显示首次提示及启动布局。 |
| `voice-timeout` 录音达到 120 秒 | 采集时长上限为 120 秒。 |
| `voice-focus-loss` 音频焦点丢失 / 停止 | 失去焦点、进入后台或切换会话时停止。 |
| `source-failure` 来源提取失败 / 保留原件 | 提取失败时保留原件。 |
| `catalog-signature` 目录签名失败 / 禁止安装 | 签名校验失败时禁止安装。 |
| `context-save-failure` 上下文保存失败 / 重试 | 显示持久化错误，可按既有规则重试。 |
| `system-picker` 系统选择器模拟 / 拒绝 URI | 沿用系统 SAF 与分享入口，校验 URI。 |
| `restart-review` 重启恢复 / 未知效果核对 | 重建后恢复编辑和会话状态，保留未知副作用的核对路径。 |

## 当前差异与 Android 取舍

- 原型 55 路由不是 55 个 Android 全局目的地；系统授权、文件选择、订阅登录保留原生界面和 Activity 边界。
- 共用颜色、字重、行距与圆角；Android 触控目标至少 48dp，不照搬 HTML 的 44px 下限。宽屏限制内容宽度，窄屏优先保留输入与主操作，不增加底部全局导航。
- 原处语音是一项明确交互变更：复用 VoiceCapture，不改 ASR/TTS 协议。partial 只作输入框瞬时预览；final 才提交可编辑草稿；取消/会话切换/后台恢复原稿；不发送。云端上传告知和麦克风授权继续存在。
- 10 月 22 日接入原型时，编辑只保存正文，并标记基于旧正文生成的回复。现行编辑框提供“修改并重新发送”和“取消”，普通输入草稿独立。重发时，`MessageEditDialog` 把目标消息 ID、打开时的正文版本和新请求 ID 交给 `ChatService.sendSubmission`，由 `admitRevision` 复核准入。[编辑对话框](../../app/src/main/kotlin/com/hilex/app/ui/MessageEditDialog.kt) · [提交服务](../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/application/ChatService.kt) · [ADR-AGENT-001 §9](../adr/agent/001-turn-coordination.md#9-revise-与-regenerate)
- OAuth、目录下载、市场安装、分享和音频不得以演示数据冒充成功。不新增云同步、购买、远程设备或全双工能力。

## 分层与已有计划

沿用 [现有重构原则](feature-refactor-strategy.md) 与 [Harness 目标依赖](../architecture/harness-refactor-plan.md)：可信手动入口调用应用服务，模型操作仍经过原 Dispatcher；不重启历史 R/J 阶段。UI 的可重组状态、焦点、选择/取消和布局归呈现层；持久事实、校验与操作完成归既有服务。不要一页面一组 usecase/repository 空接口，不新增导航/事件框架。

本轮按实际消费者抽取展示组件与独立编辑命令；未建设平行运行时或空转用例层。Agent 引擎、工具执行器、Provider 编码/鉴权、知识库存储、PRoot 与技术恢复的执行语义保持。

采用 Android 官方的[可选 Domain 层](https://developer.android.com/topic/architecture/domain-layer)、[状态提升](https://developer.android.com/develop/ui/compose/state-hoisting)和[UI 事件](https://developer.android.com/topic/architecture/ui-layer/events)原则：页面状态汇合既有服务；滚动、展开、布局留在最低公共 UI 拥有者；重要审批和执行状态继续读取原持久事实，不新建容易丢事件的中转总线。

### 首轮接入时的边界与删除

- `AdaptiveHelixNavigation` 只决定同一份导航内容采用永久侧栏还是模态抽屉，宽度判断可独立测试，不改变渠道/能力。
- `InlineVoiceInput` 拥有前台采集与 Android 授权交互，`InlineVoiceControls` 只接收状态和回调；`VoiceCapture` 与服务协议保持原实现。删除 `OfflineVoiceDialog` 及其旧交互测试，替换为原处编辑测试。
- 10 月 22 日的 `MessageEditDialog` 通过 `ChatService.prepareMessageEdit/saveMessageEdit` 调用独立 `UserMessageEditor`，不调用发送、分支或 Provider。删除旧 `MessageRevisionDialog`、`MessageRevisionSource` 及无生产调用的旧编辑准备/保存/丢弃接口。普通 composer 不再有修订模式或自动弹旧编辑器。`loadComposerInput` 在既有 admission/cache 锁内核对旧缓存：已受理仅清匹配回执；未受理保留文本/附件为新的普通未发送草稿，不重放。旧已持久化 REVISE 请求的执行/回执契约不改，显式请求测试继续验证出网确认、附件绑定和去重。
- 用户明确要求的独立编辑需要新增受控存储命令：原消息 ID/序号保留，以版本条件更新正文和搜索投影，原正文保留为 SYSTEM 证据；只失效从旧正文派生的压缩摘要，不删除回复或执行记录。新增旧回复范围标记及分支复制标记；没有表结构/迁移变化。这是明确交互能力所需的持久化改动，并非声称所有存储文件未变。
- `SettingsEntryRow` 是原生设置入口的共享展示组件，实际动作继续调用原入口；不为开页面增加 usecase。
- `HelixCard` 统一项目、知识库、成果、文件、Git、插件和能力列表的原生内容分组。保留原点击/选择/语义 tag，不复制数据流或改变审批卡的强调语义。

## 界面回归边界

横屏大字体下，知识库搜索框与内容使用同一滚动容器。账号触摸目标至少 48 dp。编辑页重建后应保留草稿、消息身份和旧回复，不新建 Turn 或自动发送。

UI/state：主题、导航布局、共享卡片/入口、composer、原处语音、消息编辑器和旧回复标记。接口：独立手动消息编辑应用接口及页面状态投影。数据库命令：版本条件更新正文/搜索，保留原文证据，只失效派生摘要；无表结构或迁移变更。核心引擎、Dispatcher、Provider 协议、知识库索引、PRoot 执行与技术恢复未重构。CLI 子模块仅原生订阅 UI 与主题资源变化。

### 输入框权限入口修正（2026-10-23）

用户反馈会话权限独占一行。权限选择移入已有模式工具行，删除容器底部独立权限行；输入区、模型/附件/语音/发送行保持现行结构。入口最大宽度 140 dp、最小高度 48 dp，完全访问继续使用警示色，长标签单行省略但菜单显示完整选项。保存回调、失败提示、取消和权限判定均沿用原实现；无执行器、策略、存储或默认权限变更。


同日继续响应输入文字与下方菜单间距过大的反馈：文字区原先常态至少 64 dp、键盘时至少 40 dp，额外预留多行高度；改为单行 24 dp 基线，字体较大时由实际文字撑开，保留上下各 12 dp 留白和原有常态五行/键盘三行上限。菜单、按钮和权限触摸尺寸不压缩。新增空白/单行等高紧凑、三行自然增高回归。

### 会话长标题与时间布局（2026-11-18）

会话行中标题原来没有受剩余宽度约束，长标题会挤压右侧时间使其逐字换行。现由标题使用剩余空间、最多两行省略，时间保持单行且不换行；底部操作使用可换行布局，保留归档状态和可点击动作。修改位于 [SessionListSection.kt](../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/SessionListSection.kt)，没有改变会话数据或排序。

[SessionListLayoutDeviceTest](../../feature/conversation/src/androidTest/kotlin/com/hilex/feature/conversation/presentation/SessionListLayoutDeviceTest.kt) 覆盖窄屏、长中英文标题、大字体、状态与操作布局。

### 实际安装入口复核与内部路径隐藏（2026-11-18）

按所有者补充要求，列表不再显示内部工作目录引用；只删除表现层 Text，持久目录绑定不变。组件测试带真实形状的目录字段并断言不显示；新增 `SessionHistoryLayoutDeviceTest` 经主应用导航、Room 投影、真实主题进入活动/归档列表，验证长中英文标题、单行时间、路径隐藏、点击打开及原目录绑定保持。列表没有独立状态图标，状态覆盖指 Provider/模型信息、归档标识与操作按钮，不冒称测试了不存在的图标。
