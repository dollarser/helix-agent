# 本机工具接入

Owner 授权参考 WorkBuddy 移动版迁移工具名、描述和常见操作方式，并明确不兼容旧工具入口。本实现保留原 Android/Agent 架构、Standard 能力与统一权限链路；未接入的第三方服务不显示为可用工具。

## 当前工具目录

`hilex_*` 管理应用自身功能，`device_*` 调用 Android 系统能力。

| 工具 | 参数要点 | 实际效果 |
| --- | --- | --- |
| `device_info` | 无 | 查询设备基本信息 |
| `hilex_permission_status` | `permission` | 查询当前授权 |
| `hilex_request_permission` | `permission` | 发起申请并在回调后复查 |
| `device_open_url` | `url` | 仅打开 HTTP/HTTPS 系统处理器 |
| `device_open_settings` | `action`, `packageName` | 打开现有白名单系统设置页，不修改设置 |
| `device_clipboard_read` | 无 | 前台受限、长度有界的剪贴板读取 |
| `device_clipboard_write` | `text` | 前台受限的文本写入 |
| `device_share` | `text` 和可选 `title`，或 1–8 个 `paths` | 分享文字或文件，可选择备忘录应用 |
| `device_open_file` | `path`，单个作用域引用 | 通过系统面板选择外部打开应用 |
| `device_notifications_query` | 应用白名单、起止 epoch 毫秒 | 在通知访问授权下查询有界快照 |
| `device_prepare_calendar_event` | 标题、起止 epoch 毫秒、可选时区/地点/说明 | 校验并持有结构化草稿，不写日历 |
| `device_create_calendar_event` | `draftId` | 授权及日历权限校验后写入系统 Calendar Provider |
| `hilex_create_reminder` | `time`（含 UTC offset 的 ISO 8601）, `label` | 保存 Helix 一次性近似通知提醒，返回实际调度状态 |
| `hilex_list_reminders` | 无 | 查询最多 50 个活动定时提醒及 ID，`hasMore` 表示截断 |
| `hilex_cancel_reminder` | `id` | 必须先在同一会话查询，按 ID 取消当前仍活动的提醒 |
| `hilex_open_page` | `route` 枚举 | 向原生 UI 请求导航；账号路由进入设置顶部账号区 |

页面枚举为 `home/settings/permissions/systemPermissions/session/account/models/memoryLibrary/reminders/tasks/plugins`。`permissions` 前往「权限与安全」管理 Agent 规则，`systemPermissions` 前往「授权管理」查看 Android 授权并由用户操作。不接受任意路由和任意 params，不提供不存在的 WorkBuddy 页面。`navigation-requested` 表示已排入应用内导航请求，不是渲染验收。

## 与参考产品的有意差异

- 这些操作由 Android 内置工具提供。外部 MCP 工具另按连接来源分配注册名，向服务端派发时使用其原名。
- 不保留旧工具入口、双目录或旧名称开关迁移。当前名称按原来源和作用域保存禁用选择；旧名称只用于拒绝旧入口的反例或历史记录，不解析为新绑定，单次批准不能转授新绑定。2026-11-15 Owner 再次明确不兼容旧内部版本，早期一次性选择迁移已移除，历史验收保留其当时范围。
- 不把 Helix 通知提醒冒充系统 Clock 的响铃闹钟。不提供无法可靠管理准确 ID 的 `list_alarms/cancel_alarm`；手动重复提醒、精确权限及恢复规则保持原有实现。
- 日历保留已有草稿→写入边界，不为靠近参考签名而绕过审阅、权限或实际写入结果。
- 分享和打开文件等待本次选择器回调。选中组件、复制或编辑只说明用户在面板中的选择。未收到回调时保留已派发事实，不能推断已取消、发送或保存。
- IMA/腾讯文档尚无本仓库已接入的专用服务契约，未注册其 authorize/save/revoke 假入口。将来直接保存必须走真实连接器，不得调用分享工具冒充直接落库；授权仍由用户完成并受 Helix 权限链路约束。

## 文件与取消边界

文件只接受 `scope:<scopeId>:<relativePath>`，不接受任意绝对路径、file URL、外部 content URI 或 HTTP URL。通过现有 WorkspaceArtifactStore 读取，保留根目录/SAF/路径治理；文件读取效果与设备交接效果同时进入权限分类。复制为独立缓存快照后通过限定 FileProvider 路径、ClipData 和临时只读 URI 授权交接，不能直接向接收应用暴露可变源文件。

每次最多 8 个文件、合计 20 MiB；读取过程中及启动面板前检查取消。失败/启动前取消清理本次暂存；已启动面板后不宣称交接回滚，不撤销正在交给用户处理的快照，缓存由 Android 管理。文件来自已授权作用域不代表已授权外发，仍需当前操作规则许可。

提醒取消不是删除用户数据；历史、修订与实际通知事实保留在现有 Room 服务。先查询 ID，服务锁内复检，持久取消先于撤销系统投影。通知关闭或调度降级如实返回，保存不是送达证明。进程死亡、取消或异常不能自动重放未知副作用。

## 验证范围

主机回归覆盖目录、分享选择器、文件引用与取消、导航白名单、提醒身份和恢复。设备验证检查接收方能否读取分享 URI、原生页面导航、通知权限与恢复。
