# Android UI 操作工具设计提案

2026-12-13 · 专题研究，供设计评审。目标接口从任务意图和可用观察出发设计，现行名称仅用于说明迁移关系。本文描述模型在已授权 Android 会话中观察和操作界面的目标接口。现行授权、显示屏、后端和动作回执契约见[会话授权 ADR](../../adr/permissions/001-session-authorization.md)。

## 设计规则

工具提供观察和动作能力。模型决定任务目标、操作对象、动作顺序和是否继续。工具执行给定动作或显式条件，返回候选、派发结果和可验证的效果。建议和示例不限定操作路径。

1. **按意图命名。** 想看整页用 `mobile_screen`，想确认某项现在是否存在用 `mobile_find`，需要等待一个条件用 `mobile_wait`。只有动作工具会点击、输入或滚动。
2. **按观察方式表达目标。** 点击和长按可以直接传目标屏幕上的点位，也可以按文字或资源 ID 定位；已从树中认出某项时可直接传短引用。模型只选择要做什么，语义路径由宿主从标签解析实际承接动作的控件。
3. **读操作允许多项，按选择器执行单目标动作时要求唯一。** 文本默认完整匹配。多个候选、界面采集不完整、目标离屏分别给出原因。不能从列表顺序推断用户想选哪一项。
4. **区分动作、平台响应和业务结果。** 输入已派发、编辑框出现新值、文件已经保存是三个事实。动作后的读屏失败仍保留原动作回执；效果未知时先观察，禁止自动重放。
5. **屏幕和权限属于原调用。** 所有调用沿用 schema 校验、能力与策略、授权解析、执行限额、验证与审计。节点引用和截图均绑定原会话及选定屏幕。拒绝或取消后不得通过换屏、换后端继续原动作。模型侧声明无法扩大授权。

### 模型选择完整动作，后端负责派发

点击、长按、输入、滑动和容器滚动各自表达一次完整意图。`mobile_gesture` 另可在一次调用中提交路径、时序和多个触点，覆盖拖动、缩放等动作。模型控制完整手势，执行端负责连续派发和中断清理；一次点按无需模型分两轮提交按下和抬起。MCP 可以承载这些动作，采用哪种传输协议与模型操作的粒度是两个独立决定。

| 模型指定的对象 | 宿主执行的动作 |
| --- | --- |
| `point` 或一组路径点 | 按位置派发。当前无障碍后端用 `AccessibilityService.dispatchGesture()`；Shizuku 和 root 后端用 `UiAutomation.injectInputEvent()` 执行触摸事件序列。后端由会话能力及授权确定。[无障碍派发](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationGestureDispatch.kt) · [特权输入](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/backend/ShizukuHierarchy.kt) · [root 服务](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/backend/RootAutomationService.kt) |
| `ref` 或 `selector` | 对解析出的动作承接节点执行对应的节点动作，例如 `performAction(ACTION_CLICK)`。歧义时返回候选；节点失效时报告原因，由模型决定重新定位还是改用坐标。工具不会把失败的节点动作自动换成旧位置上的点击。[节点执行器](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationNodeActionExecutor.kt) |

模型接口按当前后端实际支持的定位方式和动作公布能力。观察来源（截图、节点树、已知位置）和执行方式（坐标输入、节点动作）分别描述。Mobile MCP 的模型工具和 AndroidWorld 的评测动作均支持按元素或坐标点击；agent-device 的 CLI 还支持按文字或选择器直接操作。具体依据见文末对照表。

## `hilex_*`、`device_*` 与 `mobile_*` 的分类和选用

本次讨论范围内，现行 18 个 `device_*` 中有 6 个改归 `hilex_*`，3 个分享入口合并为 1 个，得到 6 个 `hilex_*` 和 10 个 `device_*`；现行 18 个 Mobile Use `ui_*` 调整为 16 个 `mobile_*`。三组目标工具共 32 个。以下场景使用目标名称，现行名称见后面的映射表；具体可用性取决于会话能力和授权。

手机交互工具统一使用 `mobile_*` 前缀，名称在工具搜索、调用轨迹及独立展示时均能表达手机操作。Mobile Next 的模型工具同样以 `mobile_*` 命名。第一批迁移观察、查找、点击和长按，其余入口随对应批次迁移。[Mobile Next Mobile MCP](https://github.com/mobile-next/mobile-mcp)

**先看操作对象由谁管理，再看用户要求什么结果。** `device_*` 面向 Android 系统功能或内置应用提供的具名功能，例如读取系统剪贴板、打开某个包的 Android 设置页、写入系统日历。`hilex_*` 面向 Hilex 自己的页面、业务记录和应用权限，例如直达会话页、管理 Hilex 提醒，以及查询或申请 Hilex 自身所需的权限。权限工具按被授权的应用归类，即使申请流程需要打开 Android 系统设置页。`mobile_*` 用于观察或操作会话所选屏幕上的窗口、控件和画面，也包括为该屏幕发现和启动应用。即使三条路径最终显示相似的页面，回执也只报告各自能确认的结果。

| 场景 | 具名能力路径 | 屏幕交互路径与选用依据 |
| --- | --- | --- |
| 设备信息与屏幕状态 | `device_info` 读取厂商、型号和 Android 版本。 | `mobile_screen(view=summary)` 查询会话所选屏幕、窗口及可用动作。问“系统版本是多少”用前者，问“当前能在哪个窗口操作”用后者。这是名称相近的两个查询。[设备信息](../../../tools/android/src/main/kotlin/com/hilex/tools/android/DeviceInfoTool.kt) · [屏幕状态](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationDeviceTools.kt) |
| 打开设置或应用页面 | `device_open_settings` 接受 `packageName` 和 `action`。支持 `app_details`（应用详情）与 `unknown_app_sources`（该应用的安装未知应用设置）。要打开 Hilex 自己的设置，目标设计使用 `hilex_open_page`。 | `mobile_launch` 按包名启动应用，后续可在界面中导航。已知目的页时可先直达；若任务还要求确认开关状态，再用 `mobile_find` 或 `mobile_screen` 核对实际页面和控件。[系统设置](../../../tools/android/src/main/kotlin/com/hilex/tools/android/AndroidOpenSettingsTool.kt) · [Helix 页面](../../../app/src/main/kotlin/com/hilex/app/tool/DevicePageTool.kt) |
| 查询或查看通知 | `device_notifications_query` 读取指定应用在授权范围内的活动通知。 | 要求查看通知栏上实际展示的内容时，可在设备支持且已授权时用 `mobile_system` 展开，再观察屏幕。活动通知记录与当前可见条目各有自己的可见范围。[通知查询](../../../tools/android/src/main/kotlin/com/hilex/tools/android/NotificationsQueryTool.kt) |
| 打开文件、分享、保存笔记 | `device_open_file` 让用户选择用于打开文件的应用。目标工具 `device_share` 让用户选择接收文本或文件的应用。 | 分享调用等待 Android 原生结果。请求修改既有笔记时，需要在指定应用内定位原文件、编辑并核验保存。[文件工具](../../../app/src/main/kotlin/com/hilex/app/tool/DeviceFileTools.kt) · [笔记移交](../../../tools/android/src/main/kotlin/com/hilex/tools/android/DeviceCreateNoteTool.kt) |
| 创建日历事件 | `device_prepare_calendar_event` 生成草稿，`device_create_calendar_event` 凭草稿 ID 写入系统日历，成功回执确认写入。 | 两条路径可达成相同业务结果。只要求创建事件时可用日历工具；明确要求在某款日历应用中填写和保存时，用 UI 工具操作该表单，并核对保存后的事件。[日历草稿](../../../tools/android/src/main/kotlin/com/hilex/tools/android/CalendarPrepareEventTool.kt) · [日历写入](../../../tools/android/src/main/kotlin/com/hilex/tools/android/CalendarCommitEventTool.kt) |

判断入口是否重复，要比较它们操作的对象、执行的动作及回执。上面的跨系列场景可以共享业务终点，也可以前后衔接。现行 `ui_back`、`ui_home` 与 `ui_system` 中的返回、主页则是同一系列内的同一动作，因此提案将它们收进 `mobile_system`，并按当前屏幕公布的 `systemActions` 检查可用性。无论使用哪条路径，每次本地作用都经过该工具自己的授权与执行检查。

### 现行 18 个设备工具的取舍

| 现行工具 | 设计结论及依据 |
| --- | --- |
| `device_open_page` | 目标名称为 `hilex_open_page`。 主页、设置、权限页和会话都是应用路由。保留直达能力，回执区分已请求导航与已确认到达。 |
| `device_create_note`、`device_share_text`、`device_share_files` | **合并为 `device_share`。** 三者都发起 Android 系统分享。现行笔记入口复用文本分享执行器，用户在分享面板中选择笔记应用后，由接收应用完成保存。[笔记实现](../../../tools/android/src/main/kotlin/com/hilex/tools/android/DeviceCreateNoteTool.kt) · [文本分享](../../../tools/android/src/main/kotlin/com/hilex/tools/android/AndroidShareTool.kt) · [文件分享](../../../app/src/main/kotlin/com/hilex/app/tool/DeviceFileTools.kt) |
| `device_create_reminder`、`device_list_reminders`、`device_cancel_reminder` | 目标名称依次为 `hilex_create_reminder`、`hilex_list_reminders`、`hilex_cancel_reminder`。 Hilex 管理提醒 ID、列表与取消，Android 通知负责到时呈现。保留三个动作及现有取消范围，创建回执只确认已安排提醒。[提醒实现](../../../app/src/main/kotlin/com/hilex/app/reminder/DeviceReminderTools.kt) |
| `device_permission_status`、`device_request_permission` | 目标名称依次为 `hilex_permission_status` 和 `hilex_request_permission`。前者只读查询 Hilex 的授权状态，后者为 Hilex 发起授权流程。回执区分已发起申请、已打开设置页和已确认授权；原调用收到回调后复查所申请的权限并返回实际状态。Shizuku 的服务就绪状态与授权状态分别核对。[申请分支](../../../app/src/main/kotlin/com/hilex/app/tool/DevicePermissionTool.kt) · [权限查询](../../../app/src/main/kotlin/com/hilex/app/tool/DevicePermissionStatusTool.kt) |
| `device_prepare_calendar_event`、`device_create_calendar_event` | **保留准备与提交。** 草稿是系统日历写入的输入。取得草稿 ID 后仍可核对时间和内容，实际写入 Calendar Provider 才需要写权限，也只有这一步能确认事件创建。 |
| `device_open_settings`、`device_open_url`、`device_open_file` | **保留。** 分别按包名、HTTP(S) 地址、已授权文件请求 Android 打开对应界面。URL 和文件可以交给第三方处理程序。回执按实际可观察范围说明启动情况；确认页面内容需要进一步观察。 |
| `device_info`、`device_clipboard_read`、`device_clipboard_write`、`device_notifications_query` | **保留。** 查询设备属性、读写系统剪贴板、读取授权范围内的活动通知，都有明确的系统对象。需要知道屏幕上实际展示了什么时，使用 UI 观察。 |

### 有变化的应用与设备入口

| 目标入口与模型输入 | 返回时点与失败恢复 |
| --- | --- |
| `hilex_open_page(route)` | 内部导航确认目标路由已激活。`session` 从调用上下文取得会话身份并核对；未确认到达时报告已请求导航及最后已知路由。 |
| `hilex_permission_status(permission)`、`hilex_request_permission(permission)` | 查询立即返回实际状态。申请已获准时直接返回；需要交互时由原调用等待并复查。中断后可查询当前授权，旧回调只归原调用。 |
| `hilex_create_reminder(time, label)`、`hilex_list_reminders()`、`hilex_cancel_reminder(id)` | 创建返回已保存的提醒 ID 和调度结果；列举返回当前可见记录；取消返回指定 ID 的处理结果。未知 ID 或状态不明时可列举核对。 |
| `device_open_settings(action, packageName)`、`device_open_url(url)` | 返回已知启动结果和实际落点。启动资格、后台路由可用性及后续窗口操作分别处理，见下节。 |
| `device_open_file(path)` | 目标接口接受单个已授权工作区文件，选中查看器后返回组件。未取得回调时报告等待结果；文件读取效果另行核验。 |
| `device_share(text, title?)` 或 `device_share(paths)` | 执行同一次系统分享并等待回调，参数和可报告结果如下。 |

`device_share` 每次接受一种内容。分享文字时传非空 `text`，可附 `title` 作为分享主题。分享文件时传 `paths`，包含 1 至 8 个已授权的工作区文件引用，沿用 `scope:<scopeId>:<relativePath>` 格式。若同时传入 `text` 和 `paths`、缺少分享内容或文件超出授权范围，在打开分享面板前返回错误。

**正常返回时点是收到本次分享的 Android 选择器回调。** 启动成功后调用保持等待，无需观察面板。收到匹配的回调后立即返回它能确认的事实：选中应用时返回目标组件，复制或编辑时返回对应动作，类型未知时返回“已收到回调，动作未知”。到此调用完成，无需继续等待接收应用发送或保存。若执行期限内未收到回调，返回“等待回调超时”；等待被中断则报告中断。两者都保留已派发状态，不推断用户取消，也不自动重发。[Android 选择器结果类型](https://developer.android.com/reference/android/service/chooser/ChooserResult)

回调载荷按平台能力解析。API 22 起的 `EXTRA_CHOSEN_COMPONENT` 可标识选中组件；API 35 起的 `EXTRA_CHOOSER_RESULT` 才提供选中、复制、编辑或未知动作类型。旧版只报告实际收到的组件信息，缺少新版字段不代表用户取消。设备验收应分别覆盖旧版组件回调和新版动作回调，并单独覆盖未收到回调的路径。[Intent 回调字段](https://developer.android.com/reference/android/content/Intent#EXTRA_CHOOSER_RESULT)

系统分享和日历写入的效果边界可对照 [Android Sharesheet](https://developer.android.com/training/sharing/send) 与 [Calendar Provider](https://developer.android.com/identity/providers/calendar-provider)。

### 外部页面和选择器跟随哪块屏幕

设计目标是让 Agent 能继续操作刚打开的页面。`device_open_settings`、`device_open_url`、`device_open_file`、`device_share` 和 `mobile_launch` 优先在发起调用的会话所选屏幕启动，模型无需指定屏号。启动动作本身获准时，即使后台屏已销毁、显示身份无法确认或后台路由授权失效，也应走可用的 Android 默认启动路径。只在确认尚未派发时改走该路径。已派发或派发状态未知时不重复启动。Developer 的设置页和网址已有会话路由，文件打开和分享选择器目前走普通 Android 启动路径。以下跨屏接续行为是目标设计。

例如后台屏上的 Chrome 打开系统设置后，若后端能把主屏上的设置窗口与本次启动的处理组件、目标包及实际窗口关联，后续 `mobile_screen` 和节点动作应在能力与现有授权允许时接续到主屏上的设置窗口，重新观察并使用该窗口的新引用。仅观察到主屏有活动或其他应用在前台时，返回已知落点和“目标窗口未确认”，保留已派发事实。该接续只影响原会话；下一次动作重新核对当前窗口与权限。若后端无法操作主屏，已发出的启动仍按实际结果回报，说明页面所在屏幕及后续操作受限的原因。落点未知时报告未知。选择器和接收应用各自按可确认的实际落点接续，`device_share` 仍等待本次原生回调，无需读屏。[会话路由](../../../app/src/developer/kotlin/com/hilex/app/automation/AutomationModule.kt) · [系统 Intent 与分享](../../../tools/android/src/main/kotlin/com/hilex/tools/android/AndroidSystemBridgeImpl.kt) · [文件选择器](../../../app/src/main/kotlin/com/hilex/app/tool/DeviceFileHandoff.kt)

### 各工具应在何时返回

下表使用目标工具名。建议优先调整权限申请：前台宿主已经收到 Activity Result，工具可在同一次调用中把最终查到的权限状态交给模型。

| 工具 | 当前可用的证据 | 建议的正常返回条件 |
| --- | --- | --- |
| `hilex_request_permission` | 当前工具在发起申请后返回，前台宿主随后收到运行时权限或设置页的 Activity Result。[权限申请宿主](../../../app/src/main/kotlin/com/hilex/app/ui/PermissionRequestHost.kt) | 如果已获授权，直接返回。需要用户操作时，将回调关联到本次申请；收到回调后重新查询所申请的权限，再返回实际状态。设置页关闭只表示可以复查，不能据此认定用户授权或拒绝。 |
| `hilex_open_page` | 现行执行器发出导航请求，应用导航层另有当前目的地状态。[页面工具](../../../app/src/main/kotlin/com/hilex/app/tool/DevicePageTool.kt) · [导航宿主](../../../app/src/main/kotlin/com/hilex/app/MainActivity.kt) | 已在目标页时直接返回；否则等待导航层确认目标路由已激活。打开指定会话时同时匹配会话 ID，以免把仍显示的另一个会话误报为目标。 |
| `device_open_file`、`device_share` | 现行文件工具在启动选择器后返回。Android 选择器支持通过原生回调报告所选组件。[文件移交](../../../app/src/main/kotlin/com/hilex/app/tool/DeviceFileHandoff.kt) · [选择器回调](https://developer.android.com/training/sharing/send#share-interaction-data) | 等本次选择器回调。打开文件时，选中组件即可返回“已选择该应用打开文件”；查看器能否显示内容仍未知。分享按上文约定报告回调动作。两者均无需观察面板。 |
| `device_open_settings`、`device_open_url`、`mobile_launch` | Developer 后台导航可报告目标处理应用的实际屏幕；普通 Android 启动路径可能只有派发结果。[后台导航](../../../app/src/developer/kotlin/com/hilex/app/automation/AutomationModule.kt) · [系统启动路径](../../../tools/android/src/main/kotlin/com/hilex/tools/android/AndroidSystemBridgeImpl.kt) | 后端能确认落点时，报告请求屏幕和实际落点后返回。只有派发证据时，返回“已请求启动，落点未知”。无需等用户退出应用；浏览器已出现也不足以确认指定网址已加载。 |

已有完成凭据的工具沿用各自的结束条件：

- 现行 `ui_gesture` 的无障碍路径已等待 Android 的完成或取消回调。回执确认手势执行结果；需要核对页面变化的节点动作可使用提案中的 `after` 观察。[手势执行](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationGestureDispatch.kt)
- `device_create_calendar_event` 以 Calendar Provider 写入结果确认事件创建。`hilex_create_reminder` 和 `hilex_cancel_reminder` 分别以提醒保存、取消的结果结束；到时投递通知属于后续事件。[日历写入](../../../tools/android/src/main/kotlin/com/hilex/tools/android/CalendarBridgeImpl.kt) · [提醒操作](../../../app/src/main/kotlin/com/hilex/app/reminder/DeviceReminderTools.kt)
- `mobile_find`、`hilex_permission_status` 取得查询结果即可返回。`mobile_wait` 按条件是否满足或等待是否到期返回。

每次等待都绑定原调用身份及其目标。权限申请使用 Activity Result 时，Activity 重建后按稳定顺序重新注册回调，原调用和申请项的关联独立保存。恢复时只消费可归属的结果；实现验收应覆盖旋转、进程重建及随后发起同类新请求。[Android Activity Result 生命周期](https://developer.android.com/training/basics/intents/result)派发后超时或中断，保留已派发事实和已取得的回执，报告仍未确认的结果。迟到回调只归属原调用；即使下一次请求的参数相同，也不能由旧回调结束，更不能因缺少回调自动重发原动作。

## 目标、选择器与返回值

### 按坐标、选择器或引用指明目标

点击和长按的 `target` 三选一：`{"point":{"x":405,"y":157}}` 表示一次坐标点击的位置，`{"selector":{"text":"报告.pdf"}}` 表示在当前界面查找完整文字，`{"ref":"n42"}` 表示模型已从语义观察结果中认出的那一项。填写文本、调节数值等需要节点能力的动作使用后两种。坐标动作直接作用于画面，不要求界面树提供对应节点。

`ref` 是工具给观察项的临时简称。例如两个文件行都含“更多”时，模型可以根据同批结果里的文件名选其中一行的按钮。Android 的 `resourceId` 可以在每行布局中重复，`uniqueId` 也可能为空。宿主把短引用关联到原会话、授权、窗口、显示、后端及已发给模型的观察。向模型发出替换该批引用的新结果后，旧引用失效；节点消失或无法确认仍为原目标时也应提示重新观察。工具内部读树不要求模型重新取号。对于文字标签，各动作可以由不同祖先承接，只公布能够明确解析的动作。[Android 节点标识](https://developer.android.com/reference/android/view/accessibility/AccessibilityNodeInfo#getUniqueId()) · [agent-device 引用生命周期](https://github.com/callstackincubator/agent-device/blob/a57f2095e536337143def986398c613b5ef2026e/website/docs/docs/selectors.md)

直接坐标以原调用目标屏幕的左上角为原点，单位为当前方向下的屏幕像素。模型已有屏幕点位时即可点击、长按或滑动，无需先取图或读树。截图路径优先提供与屏幕像素一一对应的图。若实际提供缩放或裁剪图，宿主必须保留该观察的裁剪偏移、缩放、方向及目标显示，并在使用图上点位时映射回屏幕。只有能从本次调用上下文唯一确定坐标系时才执行；来源有歧义时提示明确屏幕点位或重新取得原尺寸截图，不以会话中最近一张图猜测。新截图不能替换在途调用的原图；过期映射只影响依赖该图的动作。现行 `ui_gesture` 要求单图 `frame`，上述直接坐标是目标接口。[现行手势入口](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationDeviceTools.kt)

**坐标如何交给模型。** 裸 `{x,y}` 始终表示屏幕像素。视觉输入优先返回原尺寸，或由宿主恢复为屏幕大小和原位置后再交给模型。若调用链传递的是裁剪图或缩放图上的点位，宿主须能将该动作唯一绑定到产生点位的那次图像观察，在派发前换算一次。只有裸点且来源无法区分时，返回歧义及获取原尺寸截图的方式。验收用两个不同按钮，使同一数值在原屏和裁剪图中分别命中一个；在派发前插入一张新截图，核对命中的按钮和实际派发次数。Mobile Next 提供屏幕像素尺寸、可裁剪的截图和坐标动作，OpenAI Computer Use 展示基于截图的动作循环。两者支持视觉坐标路径；裁剪偏移、原图绑定及在途调用的处理是 Hilex 的宿主责任。[Mobile Next Mobile MCP](https://github.com/mobile-next/mobile-mcp) · [OpenAI Computer Use](https://developers.openai.com/api/docs/guides/tools-computer-use/)

### 按坐标滑动、按节点翻页与寻找目标

- **模型决定下一步**：`mobile_swipe({"from":{"x":850,"y":1500},"to":{"x":850,"y":600}})` 表示手指在右侧列表向上滑一次。模型可取新截图再决定是否继续。手势完成只证明输入已执行。
- **只看下一页**：`mobile_scroll({"direction":"down"})` 对唯一可滚容器翻一次，返回动作回执。并排列表可用 `container` 指定。无需截图、坐标或文件名。
- **模型指定停止条件**：`mobile_scroll({"until":{"text":"报告.pdf"},"direction":"down"})` 表示沿列表向下查找。先检查可见内容，已经可见就返回候选和零步。只有一个明确滚动区域时省略 `container`；有多个可滚区域时返回候选，可用 `container` 的选择器或引用指定其中一个。目标在屏外时直接描述它即可。
- **多步执行**：持续使用仍有效的容器节点，每步检查取消、授权和目标可见性。节点失效后才重新定位原容器；列表内容更新本身是正常进展。无法确认原容器时停止，保留已完成步数。确认边界、达到限额和无法确认进展分别报告。纯视觉后端通过单次滑动和新截图查找；只有能实际检查目标条件的后端才提供自动查找。

| 选择器字段 | 语义 |
| --- | --- |
| `package?`、`resourceId?`、`className?` | 分别按应用包名、完整资源 ID、Android 类名精确过滤 |
| `text?`、`description?`、`match?` | 匹配可见文字或无障碍描述。`match` 默认 `exact`，可显式设为 `contains`，只影响这两个字段 |
| `state?` | 按已暴露的 `enabled`、`checked`、`selected`、`editable`、`scrollable` 等布尔状态过滤。查文字标签通常无需限定其本身可点击 |
| `within?` | 用当前容器引用或唯一容器选择器限制搜索范围。例如先限定文件行，再在该行查找“更多”。容器歧义时停止 |

各条件取交集。普通快照路径在判断唯一性时检查完整采集范围并按实际动作承接者去重。两个文本标签指向同一按钮时允许派发一次；两个独立文件行均匹配时返回候选。后端能提供独立精确层级复核时沿用该路径的目标一致性、实际点位及末次授权检查。

### 观察结果

节点按适用情况返回 `ref`、`text`、`description`、`resourceId`、`state`、`actions`、`context`，以及可读值、范围或 `scrollDirections`。`observedMatches` 是已采集部分里的匹配数，`captureComplete` 表示当前可读取的树是否采集完成，`hasMoreResults` 表示是否因返回上限而省略了已知候选。`limit=1` 不会让两个匹配变成唯一；完整读取当前树也无法证明长列表的后续页面没有同名文件。

`mobile_wait` 等待模型给出的可观察事实。例如用 `present` 匹配指定文件行的 `selected=true`，用 `absent` 等待加载提示消失。仅等待包出现，只能确认该包的窗口可见。采集不完整时无法确认消失。移动 Agent 有按选择器等待的先例；Playwright 的元素稳定性用于浏览器点击前检查，不能据此定义 Android 模型等待参数。[agent-device 选择器](https://github.com/callstackincubator/agent-device/blob/a57f2095e536337143def986398c613b5ef2026e/website/docs/docs/selectors.md) · [Playwright Actionability](https://playwright.dev/docs/actionability)

### 动作回执

| 字段 | 取值与含义 |
| --- | --- |
| `dispatch` | `none` 明确未派发；`sent` 已派发；`unknown` 无法确认是否派发 |
| `effect` | `unverified` 尚未验证；`observed` 有具体可描述的效果；`partial` 已知只完成一部分；`unknown` 可能已经生效 |
| `evidence?`、`observation?` | 可核实的事实及可选的新观察。例如 `editableValue` 与输入一致，仅证明字段当前值 |
| `error?` | 含稳定 `code`、具体 `message`、适用的候选或能力，以及可执行的 `recovery` 提示 |

支持 `after` 的动作可选 `none`（默认）或 `snapshot`。后者在同一次工具调用中附带有界新观察。读屏失败时分别报告已派发的动作和读取问题。只读查询用空数组表达正常的零命中，歧义对于检查列表也是正常结果。

## 16 个 UI 工具

模型可见 schema 按工具声明允许的输入分支，每个目标对象恰选一个字段。`clickTarget` 接受 `point`、`ref` 或 `selector`；`nodeTarget` 接受 `ref` 或 `selector`。滚动的 `until` 直接接受选择器，焦点输入只传文字。表中 `?` 表示可选。每行列出该工具特有或常见的失败情况。权限、取消、陈旧引用等错误共同遵循下一节。手势为带种类的参数对象，点位遵循上文屏幕像素及截图映射约定。

| 工具与用途 | 输入 | 返回值 | 典型失败 |
| --- | --- | --- | --- |
| `mobile_screen` 看整页、单张截图或屏幕概况 | `view?: tree / image / summary`（默认 `tree`）。首次调用前的工具说明列出本会话支持的视图，纯视觉会话明确给出 `mobile_screen({"view":"image"})`。`limit?` 仅用于树 | `package`、`display`、`capabilities`。树返回节点和完整性；单图返回截图和尺寸，由宿主关联坐标动作；概况返回窗口和 `systemActions` | `NO_WINDOW`、`TREE_UNAVAILABLE`、`IMAGE_UNAVAILABLE`、`PROTECTED_CONTENT` |
| `mobile_find` 立即查当前界面 | `selector`、`limit?` | `nodes[]`、`observedMatches`、`captureComplete`、`hasMoreResults` | `INVALID_SELECTOR`、`PACKAGE_MISMATCH`、`TREE_UNAVAILABLE`、`STALE_REF` |
| `mobile_wait` 在设备端等待条件 | `condition: present / absent`、`selector?`、`package?`、`timeoutMs?`。`present` 至少指定包或选择器；`absent` 需要选择器 | `condition`、`elapsedMs`、`evidence`、最终观察。仅等包窗口时只确认包可见 | `INVALID_CONDITION`、`PACKAGE_MISMATCH`、`WAIT_TIMEOUT`、`INCOMPLETE_OBSERVATION`。采集不完整时不能确认目标已消失 |
| `mobile_click` 按坐标、引用或唯一选择器点击 | `target: clickTarget`、`timeoutMs?`、`after?`。仅选择器可等待出现，默认立即检查；出现歧义即停止 | 动作回执和可选新观察 | `NO_MATCH`、`AMBIGUOUS_TARGET`、`INCOMPLETE_OBSERVATION`、`STALE_REF`、`TARGET_OFFSCREEN`、`POINT_OUT_OF_BOUNDS`、`STALE_FRAME`（依赖截图映射时）、`ACTION_UNSUPPORTED` |
| `mobile_long_press` 按坐标、引用或唯一选择器长按，进入选择态或上下文菜单 | 与 `mobile_click` 相同 | 动作回执；附加观察可用于验证选中标签或菜单 | 与点击相同；不支持时列出实际动作 |
| `mobile_type` 向当前焦点输入文字 | `text: string`，按会话当前可用的文字输入能力执行 | 在光标处输入或替换当前选区，报告实际派发结果；需确认时观察字段或搜索结果 | 后端缺少文字输入能力、焦点窗口变化或效果未知时说明原因。无需可访问的字段节点，不隐含提交 |
| `mobile_set_text` 替换可编辑字段，空串清空 | `target: nodeTarget`、`value: string`、`after?` | 动作回执；允许读回时附 `observedValue` 或 `valueMatches`，敏感值按现行规则保护 | `NOT_EDITABLE`、`TARGET_CHANGED`、`PLATFORM_REJECTED`、`OUTCOME_UNKNOWN` |
| `mobile_ime_action` 触发目标输入框当前的输入法动作，如搜索、下一项或发送。页面上的提交按钮用 `mobile_click` | `target: nodeTarget`、`after?`；动作由输入框决定 | 返回动作回执；仅在后端能识别具体动作时附 `imeAction`。是否发出消息要由页面或记录验证 | `IME_ACTION_UNAVAILABLE`、`TARGET_CHANGED`、`OUTCOME_UNKNOWN` |
| `mobile_set_value` 调整数值范围控件 | `target: nodeTarget`、`value: number`、`after?` | 动作回执；可读取时附 `observedValue`、`min`、`max` | `NOT_ADJUSTABLE`、`VALUE_OUT_OF_RANGE`、`PLATFORM_REJECTED` |
| `mobile_swipe` 按坐标滑动一次 | `from`、`to`，各含 `x`、`y`，表示手指起止像素 | 单次手势回执，后续由模型根据新画面决定 | `STALE_FRAME`、`POINT_OUT_OF_BOUNDS`、`GESTURE_UNSUPPORTED`、`OUTCOME_UNKNOWN` |
| `mobile_scroll` 沿列表方向翻页 | `direction`、`container?: nodeTarget`、`until?: selector`。省略 `until` 时只滚一次；条件查找可用 `maxSteps?`、`timeoutMs?` | 已完成的 `steps`、匹配候选和 `stopReason`：`step_completed`、`target_found`、`edge_reached`、`limit_reached`、`no_progress`。找到多个候选时一并返回 | `AMBIGUOUS_TARGET`、`NOT_SCROLLABLE`、`DIRECTION_UNAVAILABLE`、`TARGET_CHANGED`、`INCOMPLETE_OBSERVATION`、`OUTCOME_UNKNOWN`。中途失败保留步数 |
| `mobile_gesture` 执行一次完整的复杂坐标手势 | `gesture`，包含双击、拖动、缩放、旋转和有界多指路径；按种类提供坐标、时长或比例 | 绑定实际屏幕的动作回执 | `STALE_FRAME`、`POINT_OUT_OF_BOUNDS`、`TARGET_OCCLUDED`、`GESTURE_UNSUPPORTED`、`OUTCOME_UNKNOWN` |
| `mobile_apps` 查可启动应用或精确包安装状态 | `query?` 或 `package?`，二选一；都省略则列举 | 列表模式返回 `apps[]` 和截断信息；精确包模式返回 `installed / not_installed / unknown`。空列表仅说明当前查询无可见结果 | `INVALID_ARGUMENT`、`PACKAGE_QUERY_UNAVAILABLE` |
| `mobile_launch` 打开应用，优先使用会话所选屏幕，后台路由不可用时按普通 Android 路径启动 | `package`、`after?` | 动作回执；观察到后报告实际包和显示屏。系统改变落点时同时给出请求与实际落点 | `APP_NOT_FOUND`、`APP_NOT_LAUNCHABLE`、`DISPLAY_UNAVAILABLE` |
| `mobile_system` 执行返回、主页或受支持的系统动作 | `action`、`after?`。动作来自当前 `systemActions`，按动作检查授权 | 动作回执和可选新窗口观察 | `SYSTEM_ACTION_UNAVAILABLE`、`SCOPE_DENIED`、`OUTCOME_UNKNOWN` |
| `mobile_capture_series` 短时连续采样动态画面 | `count`、`intervalMs`，受后端张数、间隔和总时长限制 | 按序图片、采集时间；中断时报告失败位置与成功帧数。连续采样图只用于观察 | `IMAGE_UNAVAILABLE`、`PROTECTED_CONTENT`、`CAPTURE_INTERRUPTED` |

### 首次观察与无节点输入

agent-device 可在操作前查询指定会话的能力，文档也指出树取决于应用是否暴露可访问内容。Hilex 将已知视图写入现有工具说明，让模型可以直接选图或树。若会话平时支持树，但当前窗口临时不可读，显式请求 `tree` 时返回 `TREE_UNAVAILABLE` 和当下可尝试的视图；由模型决定是否取图。截图同样可能受保护。验收分别检查纯视觉会话首次调用前的说明、正常树读取，以及窗口临时失去树时的回执。[agent-device 会话能力](https://github.com/callstackincubator/agent-device/blob/a57f2095e536337143def986398c613b5ef2026e/website/docs/docs/capabilities.md)

无字段节点的搜索页可以先按坐标聚焦，再用 `mobile_type` 输入。若唯一的搜索入口在软键盘上，只要按键可见且可操作，模型即可选择点它。Mobile Next 分别暴露文字输入和 `mobile_press_button` 的 `ENTER`，支持将输入与按键分开；普通 Enter 在多行编辑器中可能插入换行。Android 的 `InputConnection.performEditorAction` 需要可用的输入连接及编辑器动作。现阶段 `mobile_ime_action` 保留必填节点目标。只有确认具体后端能在现有授权下对正确焦点执行编辑器动作，并找到同层 Agent 接口依据，才考虑允许省略目标。回执分别描述文字输入、按键或编辑器动作，以及实际观察到的搜索结果。[Mobile Next Mobile MCP](https://github.com/mobile-next/mobile-mcp) · [Android InputConnection](https://developer.android.com/reference/android/view/inputmethod/InputConnection#performEditorAction(int))

### 复杂手势的输入

下表是 `mobile_gesture` 的目标声明。每行给出可直接解析的完整参数示例；`kind` 选择一种形状，只接受该行字段。`center`、`from`、`to` 与路径点使用相同的屏幕像素规则。工具说明按当前后端列出支持的种类及实际执行上限。agent-device 对拖动、缩放和旋转分别给出端点、倍率和角度，Mobile Next 也允许用两个端点描述一次拖动。具体 JSON 字段和多指路径沿用本地执行器能表达的几何与时序，属于 Hilex 的接口设计。[agent-device 手势示例](https://github.com/callstackincubator/agent-device/blob/a57f2095e536337143def986398c613b5ef2026e/website/docs/docs/commands.md) · [本地手势输入说明](../../../extensions/mobile-use/src/main/assets/plugins/mobile-use/skills/android-ui-task/references/vision-and-gestures.md)

| 种类 | 最小调用示例 | 几何与时序 |
| --- | --- | --- |
| 双击 | `{"gesture":{"kind":"double_tap","center":{"x":240,"y":320}}}` | 在同一点执行两次点按，间隔由执行端控制。 |
| 拖动 | `{"gesture":{"kind":"drag","from":{"x":80,"y":160},"to":{"x":360,"y":480},"durationMs":450}}` | `durationMs` 是正整数毫秒，表示移动用时。可选 `holdMs` 为移动前按住的非负毫秒数，默认 0。 |
| 缩放 | `{"gesture":{"kind":"pinch","center":{"x":320,"y":480},"span":100,"scale":2,"durationMs":400}}` | `span` 是两指初始间距（正像素），`scale` 是结束间距与初始间距之比，必须大于零。 |
| 旋转 | `{"gesture":{"kind":"rotate","center":{"x":320,"y":480},"span":100,"degrees":90,"durationMs":400}}` | 两指绕中心转动，`span` 为初始间距，角度以度计，屏幕上顺时针为正。缩放与旋转的初始两指均在中心两侧的水平线上。 |
| 多指路径 | `{"gesture":{"kind":"paths","strokes":[{"startMs":0,"durationMs":300,"points":[{"x":160,"y":240},{"x":120,"y":240}]},{"startMs":0,"durationMs":300,"points":[{"x":240,"y":240},{"x":280,"y":240}]}]}}` | 每条轨迹对应一个触点。`startMs` 从本次手势开始计时，非负整数；`durationMs` 为正整数毫秒。`points` 依次连成路径，单点表示按住。触点数、点数和总时长遵守后端实际限制。 |

验收逐个解析最小示例，并在支持该种类的后端核对端点、缩放倍率、旋转方向和触点重叠时间。对不支持的种类、超限路径及中途取消分别核对拒绝阶段、已派发状态和剩余触点清理。

按坐标滑动使用 `mobile_swipe`，对语义容器滚动使用 `mobile_scroll`。现行 `ui_snapshot`、`ui_device` 和单张 `ui_screenshot` 的用途由 `mobile_screen` 承接，多张采样归入 `mobile_capture_series`；`ui_click_match` 归入 `mobile_click` 的选择器路径；`ui_long_click` 改为 `mobile_long_press` 并支持选择器；`ui_ime_enter` 和 `ui_set_progress` 分别由 `mobile_ime_action`、`mobile_set_value` 承接；`ui_back`、`ui_home` 归入 `mobile_system`。文本填写与提交彻底拆开，即使提交时撤权，先前填写成功的回执仍成立。现行曝光面见[节点工具](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationTools.kt)和[设备工具](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationDeviceTools.kt)。

## 失败时告诉模型什么

| 情况 | 回执与恢复 |
| --- | --- |
| 参数非法、当前包不符或完整观察无匹配 | 指出字段或实际包名；动作在派发前被拒绝时给出 `dispatch=none`。`NO_MATCH` 只涵盖查过的范围 |
| `AMBIGUOUS_TARGET` | 返回有限候选及可区分的上下文，以便传入 `within` 或已核对的 `ref`。不自动选第一项 |
| `INCOMPLETE_OBSERVATION` | 说明无法确认的是唯一性、缺失还是数量，同时保留已看到的候选 |
| `STALE_REF`、`STALE_FRAME`、`TARGET_CHANGED` | 区分应重新读树还是截图，保留真正的派发阶段。失效引用不重新猜测绑定 |
| `ACTION_UNSUPPORTED`、`DIRECTION_UNAVAILABLE` | 给出目标实际支持的动作或方向，避免原样再试 |
| `SCOPE_DENIED`、`DISPLAY_UNAVAILABLE`、`BACKEND_UNAVAILABLE` | 给出缺少的前置条件。平台调用前拒绝报告 `none`；丢失确认时保留 `unknown` |
| `PLATFORM_REJECTED`、`OUTCOME_UNKNOWN` | 按具体 API 判断派发。无障碍 `dispatchGesture()` 返回 `false` 表示未派发（`none`）；返回 `true` 表示已派发（`sent`），随后分别记录完成、取消或未取得回调。完成只证明手势执行。其他节点动作按对应 API 的语义解释；派发也无法确认时才返回 `unknown`。[Android dispatchGesture](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#dispatchGesture(android.accessibilityservice.GestureDescription,android.accessibilityservice.AccessibilityService.GestureResultCallback,android.os.Handler)) 提示检查实际界面；未知效果不得自动重放 |
| `WAIT_TIMEOUT` | 给出条件、耗时和最后可确认的观察，不由超时反推出前一步失败 |
| `CANCELLED`、`SCOPE_REVOKED` | 对多步操作逐项保留已发生的滚动或成功帧数。有已知部分效果时报告 `effect=partial`；副作用不明仍按未知处理 |

例如两个文件行都有一个“更多”按钮时，可返回：

```json
{
  "ok": false,
  "dispatch": "none",
  "effect": "unverified",
  "error": {
    "code": "AMBIGUOUS_TARGET",
    "message": "当前列表有两个可点击的“更多”按钮。",
    "candidates": [
      {"ref": "n12", "context": ["note.txt"]},
      {"ref": "n19", "context": ["note-copy.txt"]}
    ],
    "recovery": "按文件行限定搜索范围，或使用已核对行的引用。"
  }
}
```

模型服务限流由模型回合层报告 `RATE_LIMITED`。UI 工具回执只描述该次 UI 调用，方便区分模型尚未产生下一步、工具拒绝派发和 Android 已尝试动作。[Turn 协调 ADR](../../adr/agent/001-turn-coordination.md)

## 从界面目标到业务核验

以把 `Pictures/electronic_dance.mp3` 移到 `Music` 为例。先用 `mobile_screen` 确认界面和可观察到的目录。目标行可见时，用它的 `ref` 长按，或用完整文件名的选择器直接长按。目标在屏外时，调用 `mobile_scroll`，以完整文件名作为 `until` 向下找，多列表时指定 `container`，再操作返回的目标。界面同时有 `1oI7_electronic_dance.mp3` 时，完整名能排除这一项；若两个目录都有完全同名文件，则按目录或行上下文消歧。

长按后观察目标行是否进入选择态，选择移动，再核对目的目录，最后确认。只有观察到目的位置的目标及任务所需的源位置状态，才报告文件移动结果。接口评审可用同一输入分别考察打开指定行、长按指定行、点击同名行内按钮，以及遇到截断、陈旧引用、撤权和回执丢失时的实际派发次数。这些是验收条件，运行记录按仓库约定单独保存。

仅有截图时，同一任务可直接在目标列表上调用 `mobile_swipe`，观察新截图，发现文件后用 `mobile_long_press` 传入该行坐标。验收分别覆盖目标已可见、并排列表、容器重建、边界与无进展，以及画面旋转后拒绝过期截图映射。另用已知屏幕坐标在未截图时执行点按，核对裁剪或缩放图的点位换算，并验证节点失效后未自动派发坐标点击。

### 实施验收的四条完整路径

| 任务 | 可验证的结果与失败分支 |
| --- | --- |
| 看图搜索 | 覆盖页面有搜索按钮、仅软键盘有搜索键两种布局，分别观察输入后的字段、实际触发的入口和搜索结果。另在多行字段验证普通 Enter 的换行行为，检查已有文字及选区。焦点在派发前切换时，核对能否识别目标变化；按后端记录能否取得输入连接及实际编辑器动作。 |
| 只用节点浏览文件 | 在并排列表中选定容器翻一页，再按文件名寻找并选中目标；核对目标行和同名干扰项。另测目标已可见、到边界和容器消失。 |
| 后台 Chrome 打开系统设置 | 分别覆盖目标落在后台、能关联到主屏、主屏出现无关窗口。检查能否接续读取指定设置项；主屏无法操作时，启动回执仍如实保留。 |
| 等待系统结果 | 分享覆盖旧版组件、新版动作、无回调和接收方读取授权文件；权限申请覆盖旋转、进程重建和随后同类新请求。核对原调用收到对应结果、迟到回调未结束新调用，未知效果未被重放。 |

这些是能力验收场景。真实任务由模型选择工具与执行路径，夹具准备输入并核对实际效果。

## 设计来源与适用范围

| 来源与层次 | 可核查的行为 | 本方案的取舍 |
| --- | --- | --- |
| [Callstack agent-device 选择器，固定提交](https://github.com/callstackincubator/agent-device/blob/a57f2095e536337143def986398c613b5ef2026e/website/docs/docs/selectors.md) · 移动 Agent 命令 | 支持列候选及引用、等待选择器、按选择器操作、`scroll --until`；修改型 `find` 对多匹配报告候选 | 共用目标表达、显式等待、滚到条件成立。Helix 的 `mobile_find` 总是只读，精确文本为默认，且不提供猜第一项的捷径 |
| [Mobile Next Mobile MCP](https://github.com/mobile-next/mobile-mcp) · 模型工具 | 列元素、截图、点击、长按、滑动、输入、按键与启动应用；点击和长按可使用元素引用或坐标 | 点击、长按接受坐标或引用。`mobile_type_keys` 和 `mobile_fill_text` 分别支持焦点输入与替换文本。Mobile MCP 另有按方向滑动的工具；本提案用手指起止点明确指定滑动区域和方向 |
| [Google AndroidWorld JSONAction](https://github.com/google-research/android_world/blob/main/android_world/env/json_action.py) · Android Agent 评测动作 | `click` 支持元素索引或 `x/y`，另列 `long_press`、`swipe`、`scroll`、`input_text` | 为完整动作和多种定位方式提供独立参照；评测的元素索引不规定 Hilex 引用的寿命，也不决定生产工具数量 |
| [OpenAI Computer Use](https://developers.openai.com/api/docs/guides/tools-computer-use/) · 视觉模型工具 | 模型依据截图产生坐标点击等动作，执行端返回新截图供模型继续判断 | 视觉路径直接传坐标，由宿主关联截图；模型可以每滑一次就观察结果 |
| [Maestro scrollUntilVisible](https://docs.maestro.dev/api-reference/commands/scrolluntilvisible) · 移动测试框架 | 以选择器、方向、超时定义查找；默认从屏幕中心滑，文档指出这可能错过局部滚动面板 | 为多区域页面提供可选容器；Maestro 说明了局部滚动问题，模型侧按条件滚动的参考来自 agent-device |
| [Playwright Locators](https://playwright.dev/docs/locators) · Web 自动化定位器 | 单目标动作要求唯一，动作前重新解析；可从容器内定位或用后代条件过滤 | 支持选择器重新定位和 `within`；Android 可点击祖先、屏幕授权及截断检查采用 Helix 规则 |
| [Android UI Automator `UiObject2`](https://developer.android.com/reference/androidx/test/uiautomator/UiObject2) · Android 测试 API | View 消失可使对象过期；提供 `longClick`、`setText`、`clickAndWait`、`scrollUntil` 和条件等待 | 支持重新观察、单步动作、动作后观察和有界滚动的可行性参照。生产后端仍以自身实际可观察、可派发的能力为准 |
| [Helix 会话授权与动作回执](../../adr/permissions/001-session-authorization.md) · 现行本地契约 | 原会话与显示绑定、观察失效、点击祖先、动态滚动能力、截断和未知效果等已有约束 | 单一模型 `ref`、`mobile_screen` 三种视图、多帧采样独立入口和回执字段是本提案的接口组织选择。具体上限复用现行执行限制，模型端收益需通过对照验证 |
