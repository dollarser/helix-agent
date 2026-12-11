# 工具命名与契约整理

Owner 授权优化工具命名、参数与描述，并明确独立工具可以不带命名空间。采用按能力成组、独立操作保留清楚短名的原则，不把所有操作套入同一前缀，也不改变来源归属或执行权限。

2026-10-22 的 `731180793` 按功能整理工具，将设置查询、修改和页面导航分给不同入口。当时使用 `settings.apply` 等点号名称。2026-11-16 的 `3b9172a4e` 统一了各 Provider 使用的注册名，例如 `settings_apply`，并将浏览器替换与追加输入归入 `browser_type` 的 `mode` 参数。下表列出现行名称。来源隔离与命名规则见[工具 ADR](../adr/tools/001-descriptor-contract.md#可移植工具名与来源边界2026-11-16)。

新增自有工具时，在所属模块从执行字段定义派生模型输入，按属性路径选择公开的 Schema 关键词。外部 MCP 的参数来自服务端 `tools/list`。请求组装和协议编码的分工见[工具 ADR](../adr/tools/001-descriptor-contract.md#schema-proposal)，字段选择见[投影实现](../../tools/framework/src/main/kotlin/com/hilex/tools/framework/AuthoredModelInput.kt)。

## 当前命名边界

| 能力 | 当前公开名称 | 本轮处理 |
| --- | --- | --- |
| Goal 生命周期 | `goal_create`、`goal_get`、`goal_update`、`goal_report` | `goal_update` 提交目标 ID、读取时的修订和 `action`。例如只改轮数时使用 `edit` 和顶层 `max_goal_rounds`。宿主校验当前目标与修订，并在创建、编辑、暂停、恢复时核实直接用户输入的来源。[Goal ADR](../adr/goal/001-lifecycle-and-completion.md) |
| 设置查询 | `settings_inspect` | 无参数，只返回当前设置、可选模型及能力可用性 |
| 设置修改 | `settings_apply` | 走普通授权，调整后续输入默认值；运行中的会话只接受原 Provider/model |
| 供应商配置 | `provider_setup` | 预填自定义服务表单或进入指定订阅账号界面。用户在原生流程填写 Key、保存或登录 |
| 系统权限申请 | `device_request_permission` | 向前台提交指定权限的申请，包括两渠道的系统共享存储授权。Android 决定是否展示运行时权限框；返回后仍未获准时，用户可选择前往应用设置 |
| 系统权限查询 | `device_permission_status` | 只读查询指定权限，用户返回后可直接复核。共享存储在两渠道均可查询，API 29 分读写，API 30+ 查询所有文件访问 |
| 工具发现与结果 | `tools_search`, `tools_read_result` | 结果读取与发现归组；读取不重执行原工具 |
| 用户澄清 | `ask_user` | 保留独立短名，立即返回待答；回答不替代审批 |
| 文件和命令短名 | `read`、`write`、`edit`、`bash`、`view_image` | 同步 Linux 命令以 `bash` 注册并提供给模型，后台命令用同一工具传 `run_in_background: true`。`read` 读文件内容或列目录直接子项，按[工具 ADR](../adr/tools/001-descriptor-contract.md)区分字节和条目偏移。单处 `edit` 精确匹配当前唯一旧文本；批量替换和覆盖写严格绑定整文件版本。参见[工作区 ADR](../adr/workspace/002-manual-files-and-recovery.md) |
| 浏览器、会话、技能、记忆 | `browser_*`, `session_*`, `skills_*`, `memory_*` | 保持已有清晰分组；记忆契约按操作细化 |
| 本机、界面自动化与 Root | `device_*`, `ui_*`, `root_*` | 保持能力及来源边界，不混并为一个权限域 |
| 外部 MCP/A2A | 各自安装来源命名空间 | 不因内置工具整理改写外部工具名称或授予权限 |

旧 Goal 名、旧设置名及旧结果读取名从注册目录直接移除，不提供别名/调用转发。当前只读写现行工具名与稳定来源键，不保留旧名称/带版本来源键的启动迁移；不转移单次批准，不修改历史 ToolCall/审计，不删除已有 Goal、记忆、设置或会话。既有 `ask_user` 从始至终保持原公开名称，问题与回答持久身份不变。2026-11-15 Owner 明确不兼容旧内部版本后，移除早期一次性迁移实现；下文旧验收数字保留当时含义，不作为当前候选证据。

## 设置职责

删除旧设置提案队列、对应弹窗和重复页面快捷入口，不再返回“等待设置确认”这种与实际应用状态分离的成功结果。导航统一由已有 `device_open_page` 请求，补齐 `permissions` 和 `session` 白名单目标，保留原有权限页/会话设置页能力。

`settings_inspect` 输入仅为空对象；action/page/模式等字段由 schema 拒绝，执行器也在访问应用前拒绝。取消和过期同样不能读取应用。它归 READ_ONLY，不授予操作权限。

`settings_apply` 保持 LOCAL_MUTATION 与 DEVICE_SYSTEM_MUTATION 效果分类。修改必须绑定当前 live 工具调用/Turn，校验取消、时限、模型可用性及排队输入；当前运行参数不变。不能修改权限、安全档位、原生 QuickJS 开关或凭据。失败不会假装设置已经生效。

## 参数与结果

- 记忆输入逐字段说明逻辑 path、来源、正文、唯一字面匹配及替换内容；逻辑路径不等于 Workspace/设备路径。`expectedHash` 是当前内容 SHA-256；`new` 只供 memory_write 创建，编辑/删除不接受此 sentinel。Global/可信当前 Project 与原冲突检查不变。
- 记忆按 list/search、read、write/edit、delete 分别声明输出字段。正文始终标为不可信数据，不能变成指令或授权。输出校验不改写底层内容或掩盖失败。
- 工具结果分页明确 offset/nextOffset 为 Unicode code point，不是 UTF-16 单元或字节；持续读取到 truncated=false。结构包含引用、偏移、总字符数、正文与截断标志，nextOffset 仅在需要续页时返回。
- 设置查询/修改与 ask_user 也声明实际输出结构。用户澄清返回 AWAITING_ANSWER，不是已收到答案；超时或推荐选项不表示同意。
- 保留不同资源的 ID、内容版本和控件 token 的语义，不为了外观统一改成同一种模糊引用。

工具发现补充设置、用户澄清、设备和结果读取的中文检索词。这些词仅供发现，不能影响来源、分类、授权或执行绑定。

## 验证范围

本轮新增测试覆盖新旧目录边界、空参数查询拒绝写入/导航参数、取消/过期前不访问应用、设置未来输入结果、记忆版本 sentinel、真实文件记忆输出的 schema，以及成组/独立工具中文发现；页面测试校验补齐的权限页/会话设置页目标与现有原生路由一致。既有 Unicode 无损分页测试同时验证新结果 schema 与返回的读取工具名。

10 月命名整理的验收限于主机检查和两渠道 AndroidTest APK 编译。后续真实模型的自然选用按任务查证：[文件定位](../completion-records/HXA-289.md)、[跨会话找回](../completion-records/HXA-295.md)。两者各有成功样本，跨任务的稳定性仍缺少证据。Job 原身份观察、等待与取消的结果见 [HXA-236](../completion-records/HXA-236.md) 和 [HXA-248](../completion-records/HXA-248.md)。执行角色识别与屏幕产物披露的评估均已结束，保留现有可信边界，见 [HXA-288 完成记录](../completion-records/HXA-288.md#范围与验收要求)。

2026-11-26 的文件与 Goal 契约已通过完整 Debug 门禁及 Developer Debug 的 9 项 API 36 定向回归，日用模拟器已覆盖安装同一候选。浏览器导航上限与回执截断在独立候选上完成验收。各批覆盖与剩余验证见[随包能力审查收尾](../research/topics/builtin-host-model-boundaries-2026-11-26.md#当前契约验收与剩余验证)。

### 2026-10-22 命名整理的主机结果

- `GRADLE_OPTS='-Dorg.gradle.workers.max=1 -Dorg.gradle.parallel=false' scripts/check-all.sh --all`：通过，含格式、detekt、Debug/Release lint、全量 JVM 测试、两渠道 Debug/Release APK、release-smoke 测试 APK 编译、依赖锁、渠道/运行时边界及文档/ADR/i18n/秘密扫描。
- `./gradlew :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest --max-workers=1 -Dorg.gradle.parallel=false`：通过，未运行设备 instrumentation。
- 新增 10 个测试方法，应用层方法分别在两渠道执行；Consumer Debug 1427 项、Developer Debug 1562 项，各有 5 项既有条件跳过，均零失败/错误。Android 工具模块 63 项、存储模块 243 项，均零失败/错误/跳过。
- `DevicePageToolTest` 曾触发 Lint 内部 FIR 错误，根因未确定。相同源码下 `:app:lintConsumerDebug` 和完整门禁均通过，原有规则与基线保持有效。
- 主机验收通过后，将最终候选的构建指纹与对应源码绑定。后续只补充文档，没有修改应用/测试源码。

## 2026-11-23 模型接口审查范围

按生产装配而非 UI 名称盘点：`DefaultAppContainer` 与 `AppWorkspaceTools`、`AppAndroidTools`、`registerSessionRuntimeTools`，以及各渠道模块和本轮已交付的插件绑定。注册≠当前选中、就绪、暴露或获权。以下为族级检查和需要保留的差异，不是所有工具的真机通过记录。

| 工具族 | 模型需要选择；宿主不应让模型代填的事实 |
| --- | --- |
| 工具发现、结果与日志、时间 | 目录过滤不等于日志来源；工具结果引用不等于作业 ID。结果分页不重跑工具，原始截断不因分页而消失。 |
| 会话、委托、设置、澄清、Goal、Plan、Todo | 区分当前会话与显式目标；当前 caller/Turn 取自执行上下文。跨会话授权、CAS 和用户回答不得臆造。 |
| 记忆、知识、会话引用 | 各自保留来源身份和正文版本；片段、页游标和稳定引用不能互换。缺少整库访问不等于固定引用过期。 |
| 工作区/设备文件、归档、图像、文档 | 路径、内容版本、快照与渲染页的用途不同；当前目录和读取窗口不是写入授权。 |
| Android 系统、通知/日历、提醒、分享、Root、Mobile Use | 系统许可、包/display、节点版本、动作后观察来自各自宿主；动作回执不是用户目标已完成的证明。 |
| 浏览器、网络读取与搜索 | 当前页面不等于目标 URL，检索片段不等于正文，供应商原生搜索不是 Dispatcher 本地调用。 |
| QuickJS、PRoot、命令与作业 | 运行身份、目录映射、作业状态、产物和独立日志分别保留；未知效果不能自动重放。 |
| Skill、插件安装、MCP、Connector 与 A2A | 来源命名、固定 revision/请求绑定和远端任务身份分开；外部描述、成功文本或资源不授予本地执行权。 |

采用 [OpenAI function calling](https://developers.openai.com/api/docs/guides/function-calling) 的原则：由代码填入可确定的参数，保留模型真正需要选择的信息。参考 [Codex CLI](https://developers.openai.com/codex/cli/features/) 和 [Claude Code tools reference](https://code.claude.com/docs/en/tools-reference) 区分工具发现、文件读取、编辑、命令与审批；不据此更换平台执行机制。历史发现/日志混淆样本见[工具发现跟进](tool-discovery-followup.md)，当前分页和错误恢复决定见[工具 ADR](../adr/tools/001-descriptor-contract.md)。
