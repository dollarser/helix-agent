# Bug Fix: 抽屉、返回、输入区、重新生成与配置建议收口

Status: fixed
Date: 2026-09-29
Related HXA: HXA-199, HXA-214, HXA-218, HXA-228
Affected modules: app

日期：2026-09-29。基线：本地 main `742d93b6` 加本轮交互修复。所有者明确授权本轮 API36 定向验证，以及能力查询、设置入口、当前会话模式/模型/思考强度建议；验证不包含真机、真实账号；后续获所有者授权本地提交，未推送。

## Problem

所有者报告抽屉易误开且过宽、返回层级不符预期、重新生成闪退，并要求终端独立、Provider 协议选择与输入区布局调整。设备验证另外暴露了草稿状态与异步刷新交错的问题。

## Impact

影响日常导航、消息重试及草稿连续性；终端原先无法在没有会话目录时正常启动。配置能力通过用户确认作用于后续请求，不扩展权限。

## Root cause

重新生成在进入 IO 协程之前读取 Room；会话导航主动清理返回栈；终端目录解析依赖当前聊天。异步持久刷新没有识别临时草稿，启动恢复在 IO 查询结束后没有与新的 UI 选择重新仲裁。

## Fix and invariants

- 关闭状态的抽屉只通过菜单按钮打开，已打开时仍可滑动关闭；宽度按实际窗口取 2/3，移除重复的会话搜索条目。历史列表中的搜索保留。
- 打开会话不再清空导航栈；顶栏返回、系统返回继续交给当前页面和导航栈处理，保留 Provider 分类、权限子页与弹窗的逐级返回。
- 终端的普通相对目录以 `workspaces/app/terminal` 为基准，不再读取当前会话目录，无会话也可启动。显式 `scope:` 入口、Advanced 可用性、终端租约、停止及结算边界不变。
- 自配置 Provider 可独立选择 OpenAI Chat Completions、OpenAI Responses、Anthropic Messages。保存和模型发现均使用实际选择的协议；变更协议会失效旧模型发现结果。API Key 继续显示且可不填。
- 输入框上方为语音（左）及附件/停止/发送（右）；下方为模式（左）、模型与思考强度（右）。窄屏与大字体保留可访问控件；权限与上下文选项仍在更多菜单中。
- 重新生成改为图标，保留无障碍名称。原实现点击后、启动后台任务前调用 `currentSession()`，在主线程触发 Room 读取；现在后台读取并固定点击时的 session，提交时再次校验，避免跨会话重试。保留旧回答的 supersession/audit，不复制用户消息。
- 修复草稿刷新边界：持久会话刷新若遇到新打开的临时草稿，不得按“数据库无此行”清除其 ID。启动恢复先在 IO 上查询，再在主线程检查并应用，不能覆盖用户已经选择的会话或草稿。
- 新增可通过 `tools_search` 发现的 `helix.settings`；没有扩张默认工具面或提高工具数量上限。`inspect` 返回平台能力状态、Standard/Advanced 说明和可选模型，不输出 endpoint/header/key。`propose` 仅产生原会话的临时待确认建议，工具结果明确 `applied=false`。
- 配置建议 ID 绑定 session/turn/tool call；仅原会话空闲时展示，连接显示可读名称。用户确认后，应用服务重新校验会话、执行状态、模型和思考选项，并在事务中应用。模型不能授予权限、切换安全 profile 或改变正在运行的 Turn；进程退出丢弃未确认建议，不自动重放。

## Alternatives considered

不提高默认工具数量、不让模型直接修改权限或执行中的配置，不引入新导航框架、第二条执行路径或数据库迁移。使用现有工具注册、应用服务和显式确认入口；返回测试以真实系统键及可见状态验收，不用固定睡眠代替状态断言。

## Regression verification

用应用服务确认投影指向当前临时草稿，再核对身份稳定且无数据库行。设置测试覆盖工具超时不生成建议、建议不自动生效、原会话确认、错误会话或模型拒绝、OFF 思考强度与安全 profile 保持。通过 UI 重新生成，核对单条用户消息、新 Turn 与旧回答被替代。独立终端 Activity 检查无会话启动、连接、结算和长命令租约到期。

`ConversationComposerDeviceTest`、`GroupedNavigationDeviceTest`、`HierarchicalNavigationDeviceTest`、`ProviderSettingsFormDeviceTest`、`ProviderOptionalKeyDeviceTest`、`ChatSubmissionReceiptDeviceTest`、`MessageRegenerateDeviceTest`、`SessionSearchDeviceTest`、`ChatSessionLifecycleDeviceTest`。

`ProotTerminalSessionDeviceTest` 从独立 Activity 进入，避开聊天首页自动建会话。发送前在主线程选定会话，核对持久身份与输入；对话框和抽屉在确认目标可见后用系统返回键退出。

## Residual risk

UI 协议选择夹具无法观测真实 SGLang 或云端服务的兼容性。模型额外调用、历史输出截断以及 OEM 行为须在对应层验证。

## Related records

- [当前状态](../development/status.md)
- [模式与元数据边界](../adr/permissions/002-review-modes.md)
- [模型与连接](../adr/provider/001-models-and-connection.md)
- [终端与后台任务](../adr/runtime/002-terminal-and-jobs.md)
