# Android 设备、UI 与 Root 工具输入对照

截至 2026-12-09，生产注册链共有 **41 项**。两个渠道的公共入口注册 18 个 `device_*`；Developer 另通过 Mobile Use 插件绑定 18 个 `ui_*`，通过 Root 模块注册 5 个 `root_*`。Consumer 的对应模块入口为空。这里统计实现和注册，实际会话可见性仍取决于插件、能力及授权状态。[公共注册][host] · [系统工具][sys] · [通知与日历][nc] · [文件交接注册][files-reg] · [Developer 插件][dev] · [插件实际绑定][plugin] · [Developer Root][root-reg] · [Consumer UI][cu] · [Consumer Root][cr]

下表 `?` 表示字段可省，`()` 表示空对象。mobile-mcp 行中的 `device` 是必填设备标识。Appium 会话内工具另有共同的 `sessionId?: string`，省略时使用活动会话。AndroidWorld M3A 是 Google Research 的 Android agent，表中动作名对应其 JSON 输出的 `action_type`。Gemini CLI Workspace 扩展默认将注册名中的点转成下划线，表内采用默认 MCP 名。文中“查无”限于所核固定版本的内置工具或动作集。[mobile-mcp 注册][mobile] · [Appium 注册][appium] · [M3A 提示词][aw] · [Workspace 注册选项][wreg] · [名称转换][wnorm]

## 设备与 Android 应用交接（18 项）

| Hilex 工具 | Hilex 输入 | 上游正式工具及实际输入 | 差异或查无结果 |
|---|---|---|---|
| `device_info` | `()` | `appium_mobile_device_info(action="info", format?)`，`format` 供 `time` 分支使用。[定义][ainfo] | Hilex 固定读本机厂商、型号、Android 版本、API 级别和硬件，不选择动作或设备。[实现][info] |
| `device_open_url` | `url`，HTTP(S) 字符串 | `mobile_open_url(device, url)`，同样校验 HTTP(S)。[定义][murl] | Hilex 通过本机 Android 处理 URL，省去设备选择。[实现][url] |
| `device_open_settings` | `action` ∈ `unknown_app_sources / app_details`，`packageName` | 查无按设置页枚举和包名打开的专用工具。Appium 最近的是 `appium_mobile_permissions(action="get", id?, name?, permissionFilter?)`。[定义][perm] | Hilex 导航到 Android 设置；Appium 的 `get` 读取授权。[实现][settings] |
| `device_open_page` | `route` ∈ `home / settings / permissions / systemPermissions / session / account / models / memoryLibrary / reminders / tasks / plugins` | 查无 Hilex 原生路由对照。M3A `open_app(app_name)` 定位到应用。[动作][aw] | Hilex 选择应用内页面，未开放路径或深链字符串。[实现][page] |
| `device_permission_status` | `permission`，1–160 字符 | `appium_mobile_permissions(action="get", id?, name?, permissionFilter?)`，过滤值为 `denied / granted / requested`。[定义][perm] | Hilex 固定查询自身的一项授权，支持普通危险权限及无障碍、通知监听等特殊授权。[实现][pstatus] |
| `device_request_permission` | `permission`，同上；特殊名称含 `accessibility / shizuku / overlay / allFiles / notifications / notificationListener / calendar / batteryOptimization / exactAlarm` | `appium_mobile_permissions(action="update", id?, name?, permissions, permissionChangeAction?, target?)`；`permissions` 为字符串或数组，`target` 为 `pm / appops`。[定义][perm] | Hilex 发起可见的用户授权流程，提交请求与获得授权是两个结果。Appium 直接请求驱动改变目标应用权限，查无等价的用户交接工具。[实现][preq] |
| `device_clipboard_read` | `()` | `mobile_clipboard(device)`；`appium_mobile_clipboard(action="get")`。[Mobile][mclip] · [Appium][aclip] | Hilex 以独立工具区分读取和写入。[实现][clipr] |
| `device_clipboard_write` | `text` 字符串 | `mobile_clipboard(device, text)`；`appium_mobile_clipboard(action="set", content)`。[Mobile][mclip] · [Appium][aclip] | mobile-mcp 以 `text` 是否出现分支；Hilex 写入工具要求该字段。[实现][clipw] |
| `device_share_text` | `text, title?`，均为字符串 | 查无调用 Android 文本分享面板的正式工具。`mobile_clipboard(device, text)` 仅写剪贴板。[定义][mclip] | Hilex 将文本及可选主题交给系统选择器，接收应用由用户选择。[实现][share] |
| `device_create_note` | `text, title?` | `docs_create(title, content?)`。[定义][wdoc] | Workspace 创建云文档；Hilex 复用文本分享执行器，正文必填，标题可省，交接成功不能证明笔记已保存。[实现][note] |
| `device_share_files` | `paths: string[]`，1–8 项，每项最多 512 字符 | `appium_mobile_file(action="push", remotePath, payloadBase64)`。[定义][afile] | Appium 推送单个文件的内容。Hilex 把已授权的工作区文件交给选择器，查无同类多文件分享工具。[实现][files] |
| `device_open_file` | `paths: string[]`，恰好 1 项，最多 512 字符 | `appium_mobile_file(action="pull", remotePath)`。[定义][afile] | Appium 取回文件内容；Hilex 将文件交给本机查看应用。查无同类查看器交接工具。[实现][files] |
| `device_notifications_query` | `allowedPackages: string[], sinceEpochMillis: integer, untilEpochMillis: integer`，输入说明写时间窗不超过 24 小时，执行比较的常量差异见后文 | `appium_mobile_device_control(action="open_notifications")`。[定义][actrl] | Appium 打开通知栏；查无按包和时间读取活动通知记录的正式工具。[实现][notif] |
| `device_prepare_calendar_event` | `title, startEpochMillis, endEpochMillis, location?, notes?, timeZoneId?`，起止为整数毫秒，时区为 IANA 名 | `calendar_createEvent(start, end, …)`，详见表后完整字段。[定义][wcal] | Hilex 校验并持有草稿，返回 `draftId`。Workspace 此调用直接创建日程，查无独立准备步骤。[实现][prepare] |
| `device_create_calendar_event` | `draftId` 字符串 | `calendar_createEvent(start, end, …)`。[定义][wcal] | Hilex 只接收前一步的草稿 ID，再写设备日历；Workspace 在同一次调用接收事件内容。[实现][commitcal] |
| `device_create_reminder` | `time, label`，时间为带 UTC 偏移的 ISO 8601 字符串 | `tasks_create(taskListId, title, notes?, due?)`，`due` 为 RFC 3339 字符串。[定义][wtasks] | Workspace 向任务清单添加有可选到期日的任务。Hilex 要求具体通知时间，在本机安排提醒。[实现][rem] |
| `device_list_reminders` | `()` | `tasks_list(taskListId, showCompleted?, showDeleted?, showHidden?, showAssigned?, maxResults?, pageToken?, dueMin?, dueMax?)`。[定义][wtlist] | Hilex 列出至多 50 项活动提醒；Workspace 选择清单，可分页和过滤。[实现][rem] |
| `device_cancel_reminder` | `id` 字符串 | `tasks_delete(taskListId, taskId)`。[定义][wtdel] | Hilex 取消本机提醒；Workspace 删除指定清单中的云任务。[实现][rem] |

Workspace 的 `calendar_createEvent` 要求 `start`、`end` 各为一个对象，内含 `date` 或 `dateTime` 二选一。可选顶层字段为 `calendarId, summary, description, attendees, sendUpdates, addGoogleMeet, attachments, eventType, focusTimeProperties, outOfOfficeProperties, workingLocationProperties`。其中 `attachments[]` 接收 `fileUrl, title?, mimeType?`。这提供了日程内容的字段先例，无法证明上游存在本地草稿提交协议。[日期与附件][wdate] · [完整注册][wcal]

## Mobile Use（18 项）

Hilex 的 `token` 指向最近语义观察中的节点；`frame` 标识画面及其坐标映射。二者用途不同。M3A 的 `index` 引用当前元素编号，其模型提示没有暴露环境数据类中的所有字段；截图由宿主随观察送入模型。[语义描述符][sem] · [画面描述符][vis] · [M3A 动作][aw] · [M3A 图像输入][awimage]

为精确列出查询签名，表中 **Q** 展开为 `packageName?, text?, contentDescription?, viewId?, className?, clickable?, checkable?, checked?, match?, maxResults?, scrollable?, editable?`。三个状态 `clickable/checkable/checked` 及 `scrollable/editable` 为布尔值，`match` 为 `exact / contains`，默认 `exact`，`maxResults` 为 1–50，默认 20。[查询构造][query]

| Hilex 工具 | Hilex 输入 | 上游正式工具及实际输入 | 差异或查无结果 |
|---|---|---|---|
| `ui_device` | `()` | `mobile_get_screen_size(device)`、`mobile_get_foreground_app(device)`、`appium_get_window_size()`。[尺寸][msize] · [前台应用][mapps] · [窗口][asize] | Hilex 一次观察当前执行显示、可用能力和目标，还生成后续截图所需的 `frame`。[设备族][vis] |
| `ui_apps` | `query?` 或 `packageName?`，均为字符串，互斥；均省略可列举 | `mobile_list_apps(device)`；`appium_app_lifecycle(action="is_installed", id?, name?)`。[Mobile][mapps] · [Appium][aapp] | Hilex 分开处理可见启动项的模糊发现和包名精确核验；列表中缺失不能证明卸载。[设备族][vis] |
| `ui_launch` | `packageName` | `mobile_launch_app(device, packageName, locale?, arguments?, environment?)`，`environment` 仅 iOS；M3A `open_app(app_name)`。[Mobile][mlaunch] · [M3A][aw] | Hilex 以精确包名启动已授权目标；M3A 提示接收应用名，Mobile 另支持启动参数。[设备族][vis] |
| `ui_snapshot` | `()` | `mobile_list_elements_on_screen(device, format?)`，格式为 `text / json / raw`；`appium_get_page_source(saveToFile?, selector?, pattern?)`。[Mobile][mtree] · [Appium][atree] | Hilex 返回有界语义树和当前节点 token。Appium 的 XPath 或字面筛选要求保存到文件。[语义族][sem] |
| `ui_find` | Q | `appium_find_elements(strategy, selector)`，如 `id / accessibility id / xpath / -android uiautomator`。[定义][afind] | Hilex 提供各属性的独立字段和结果上限；Appium 以定位策略解释选择表达式。[查询][query] |
| `ui_click` | `token, observeAfter?: boolean` | `mobile_click_on_screen_at_coordinates(device, ref?, x?, y?)`；M3A `click(index)`。[Mobile][mclick] · [M3A][aw] | Mobile 接受引用或一对像素坐标，Hilex 语义点击只接收节点标识，另可请求动作后观察。[输入][semins] |
| `ui_click_match` | `packageName?, text?, contentDescription?, viewId?, className?, clickable?, checkable?, checked?, match?, timeoutMillis?, pollMillis?, observeAfter?` | 最近组合为 `appium_find_element(strategy, selector)` 后用 `appium_gesture(action="tap", elementUUID)`。[定位][afind] · [手势][ag] | 查无在一次正式调用中按上述条件等待、匹配并点击的同签名工具。Hilex 超时 0–60000 ms，轮询 50–1000 ms。[输入][query] |
| `ui_long_click` | `token` | `mobile_long_press_on_screen_at_coordinates(device, ref?, x?, y?, duration?)`；M3A `long_press(index)`。[Mobile][mlong] · [M3A][aw] | Hilex 的语义长按无时长参数；Mobile 的 `duration` 为毫秒，默认 500。[输入][semins] |
| `ui_set_text` | `token, text, submit?: boolean=false` | `mobile_type_keys(device, text, submit?)`；M3A `input_text(index, text)`；`appium_set_value(text, elementUUID?, w3cActions?)`。[Mobile][mtype] · [M3A][aw] · [Appium][aset] | Hilex 指定可编辑节点并选择是否提交；Mobile 对当前焦点输入，M3A 将 Enter 纳入该动作。[输入][semins] |
| `ui_ime_enter` | `token` | M3A `keyboard_enter()`；`mobile_press_button(device, button="ENTER")`。[M3A][aw] · [Mobile][mbtn] | Hilex 将 IME 动作绑定到观察到支持该动作的节点；上游发送按键时不传节点。[输入][semins] |
| `ui_set_progress` | `token, value: number` | 查无向指定语义节点直接赋进度值的动作。`mobile_drag_on_screen(device, fromRef?, x1?, y1?, toRef?, x2?, y2?, hold?)` 指定起终点。[定义][mdrag] | 拖动所需的空间目标不能代替控件的数值范围和语义赋值。[输入][semins] |
| `ui_scroll` | `token, direction`，值为 `forward / backward / up / down / left / right` | M3A `scroll(direction, index?)`；`mobile_swipe_on_screen(device, direction, x?, y?, distance?)`，两者方向均为上下左右。[M3A][aw] · [Mobile][mswipe] | Hilex 指定容器并从节点报告的方向中选择，包含逻辑前后；Mobile 的坐标表示手势起点。[输入][semins] |
| `ui_back` | `()` | M3A `navigate_back()`；`mobile_press_button(device, button="BACK")`。[M3A][aw] · [Mobile][mbtn] | M3A 同样有独立无参动作；Mobile 将返回键作为通用按键参数。[注册][sem] |
| `ui_home` | `()` | M3A `navigate_home()`；`mobile_press_button(device, button="HOME")`。[M3A][aw] · [Mobile][mbtn] | M3A 同样有独立无参动作；Mobile 还要求设备标识。[注册][sem] |
| `ui_wait` | Q，另有 `condition?` ∈ `present / absent / changed / stable`，`timeoutMillis?` 1–60000，`stableMillis?` 50–60000，`pollMillis?` 50–1000 | M3A `wait()`，执行器固定等 1 秒。[动作][aw] · [执行][awwait] | Hilex 等待包或节点条件；`maxResults` 只限制返回节点数。查无 M3A 提示层的条件或轮询字段。[输入][query] |
| `ui_system` | `action` 字符串枚举，见下 | `mobile_press_button(device, button)`；`appium_mobile_device_control(action="lock", seconds?)` 或 `action="open_notifications"`。[Mobile][mbtn] · [Appium][actrl] | Hilex 只执行本次 `ui_device.systemActions` 报告的动作；静态枚举是设备可能支持的并集。[设备族][vis] · [枚举][actions] |
| `ui_gesture` | `frame, coordinateSpace?, strokes? 或 pattern?`，后两者恰选其一，结构见下 | `appium_perform_actions(actions[])`，输入源含 `type, id, parameters?, actions`；`appium_gesture(action, …)` 按动作接收元素、坐标、方向、时长、缩放或定位器。[复合动作][aperform] · [手势字段][ag] · [扩展字段][ag2] | Hilex 以帧绑定坐标映射；Appium 使用会话与 W3C 输入源表达时序，未要求画面帧标识。[输入][gesture] |
| `ui_screenshot` | `frame, count?: integer=1`（1–4），`intervalMillis?: integer=1000`（500–3000） | `mobile_take_screenshot(device, maxSize?, scale?, clip?)`，裁剪框含 `x,y,width,height`；`appium_screenshot(elementUUID?, maxWidth?, returnRawBase64?)`。[Mobile][mshot] · [Appium][ashot] | Hilex 支持间隔采样，多帧拼图仅供观察；两种上游截图工具均无这种采样输入。[设备族][vis] |

`ui_system.action` 的静态值为 `back, home, recents, notifications, quick_settings, power_dialog, toggle_split_screen, lock_screen, dismiss_notification_shade, dpad_up, dpad_down, dpad_left, dpad_right, dpad_center, all_apps, headset_hook, menu, media_play_pause`。[枚举及平台 ID][actions]

`ui_gesture.coordinateSpace` 显式值仅 `screen`。每条 `strokes[]` 含 `points: [{x,y}], durationMillis, startMillis?`，最多 20 条，每条最多 512 个点。`pattern` 要求 `kind, center:{x,y}`，可加 `durationMillis`。`tap / double_tap / long_press` 仅用中心点；`swipe` 另需 `to:{x,y}`，可选 `fingers, spacing`；`pinch` 另需 `span, scale`；`rotate` 另需 `span, degrees`。[笔画与坐标][gesture] · [模式校验][pattern]

## Root（5 项）

在两个 MCP 的内置注册和 M3A 动作集中均查无选择 root 身份、请求 `su` 或提交任意 root 命令的模型输入。下表按具体操作匹配，即使两端都能返回文件或设备诊断信息，也分别核对寻址、权限和范围。[mobile-mcp 注册][mobile] · [Appium 内置注册][appium] · [M3A 动作][aw] · [Hilex Root 注册及输入][root]

| Hilex 工具 | Hilex 输入 | 上游正式工具及实际输入 | 差异或查无结果 |
|---|---|---|---|
| `root_status` | `()` | 查无查询 root grant、服务及本地授权会话状态的工具。`appium_mobile_device_info(action="info")` 只读设备信息。[定义][ainfo] | Hilex 查询现有状态，调用本身不产生授权。[实现][root] |
| `root_file_read` | `scopeId, relativePath, offset?: integer=0, maxBytes?: integer=65536`；读取量 1–262144 字节 | `appium_mobile_file(action="pull", remotePath)`。[定义][afile] | Appium 使用设备绝对路径，未暴露 root 或分段范围。Hilex 先解析既有授权范围，再从相对路径读取字节窗口。[实现][root] |
| `root_package_info` | `packageName`，精确 Android 包名 | `appium_app_lifecycle(action="query_state", id?, name?)`，Android `id` 为包名。[定义][aapp] | 上游查询运行状态；查无按 root 授权读取 UID、安装源路径、版本名的等价工具。[实现][root] |
| `root_process_list` | `limit?: integer=100`，范围 1–512 | 查无设备 OS 进程枚举工具。`mobile_list_apps(device)` 枚举应用。[定义][mapps] | 已安装应用清单不能证明进程正在运行，也不提供该进程的 PID。[实现][root] |
| `root_log_read` | `maxLines?: integer=200`（1–500），`minPriority?` ∈ `V / D / I / W / E / F / S`，默认 `I` | `mobile_get_device_logs(device, limit?, filter?: string[], saveTo?)`，`limit` 为 1–10000，默认 100。[定义][mlogs] | Mobile 对设备日志提供字段过滤及可选文件目的地；Hilex 选择最低优先级并限制返回行数。上游签名没有 root 身份字段。[实现][root] |

## 逐工具的模型关键词评审（待审）

以下对照普通函数调用的模型声明。上述三张签名表给出同名行的字段、必填性、对应工具及源码位置。当前工作树中，这 41 项沿用 descriptor 的 `inputSchema`，不命中文件路径帮助、Skill 选择或 shell 用途字段的投影分支。公共投影最后对对象键排序。这里核对到请求组装前的公共模型声明，未采集各 Provider 的最终网络请求。[模型投影](../../../app/src/main/kotlin/com/hilex/app/application/tools/ToolModelSchemaProjection.kt) · [输入投影分支](../../../app/src/main/kotlin/com/hilex/app/application/tools/FileToolArguments.kt) · [展示字段](../../../app/src/main/kotlin/com/hilex/app/application/tools/ToolPresentationMetadata.kt)

**证据层次。** Google Research M3A 的 JSON 示例直接写给模型，可证明动作和参数，但没有 JSON Schema 关键词。Gemini CLI Workspace 的 `inputSchema`、Microsoft Playwright MCP 的 `schema.inputSchema`、mobile-mcp 的 `paramsSchema` 和 Appium FastMCP 的 `parameters` 是工具作者提交注册的 Zod 源码。mobile-mcp 包装器显式调用 `z.object(paramsSchema)`，锁文件中 MCP server 为 2.4.0、Zod 为 4.6.7。`.describe()`、`.min()`、`.max()`、`.enum()`、`.default()` 分别是作者对相应字段的显式选择。锁定版 MCP server 的工具列表处理器将每项输入交给 `convertListedInputSchema`，后者调用 `standardSchemaToJsonSchema(inputSchema, "input")`。`properties`、`required` 数组和可能出现的方言标识属于这一步生成的 JSON 表示。[2.4.0 发布包列表处理器与转换函数](https://unpkg.com/@modelcontextprotocol/server@2.4.0/dist/mcp-uPg2RfP3.cjs) 未逐服务器抓取 `tools/list`，不能将转换器可能输出的 `additionalProperties: false` 归于每个工具的作者。下文优先采用 Android 同类调用，浏览器和云服务的证据仅用于行内说明的重合部分。[M3A 提示][aw] · [Workspace 注册][wreg] · [Playwright 点击与快照][pwsnapshot] · [mobile-mcp 包装](https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L177-L198) · [mobile-mcp 锁文件](https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/package-lock.json) · [FastMCP 注册][aperform]

**表的读法。** 每行“当前”均含根 `type: object`、`additionalProperties: false`。有字段即有 `properties` 及各字段 `type`，有必填字段即有根 `required`，成员见前表不带 `?` 的字段。下表同时标出显式空容器。字段名表示 `properties.<字段>`，`[]` 表示对应数组的 `items`。待审时保留调用所需的对象、字段类型、数组元素类型和非空必填清单。这些结构来自 MCP 输入对象和各注册签名。没有直接同类时，表中本地必填项只说明现有调用如何寻址或传值。对照每行所引的作者声明，设备 MCP 的对象注册、Workspace 的参数形状和 M3A 的提示示例都未为对应输入显式指定封闭策略；无直接同类的行也缺少这一层依据。因此这些行的普通投影均建议省略 `additionalProperties` 和空 `required`。可复核到生成器或 strict 协议的行为只归于相应出口。本节“写入说明”可用工具自身的操作说明表达；只有上游同语义字段也带说明时，才据此保留字段级 `description`。例如通知查询的包和时间窗、日历草稿 ID、截图帧、点击后观察、Root 文件授权范围及轮询周期均缺对应字段说明先例，待审省略这些位置的 `description`，把必要的本地调用约定放在工具说明。额外约束无同位置、同用途依据时省略，现有输入校验仍按执行契约处理。[MCP 工具输入](https://modelcontextprotocol.io/specification/2025-11-25/server/tools) · [协议出口与 strict](tool-schema-projection-2026-12-09.md#字段证据的边界)

### 设备与应用交接

| 工具 | 当前关键词位置（除上述结构） | 上游字段证据与待审取舍 |
|---|---|---|
| `device_info` | 根 `properties:{}, required:[]` | 保留空输入。Appium 用 `action` 复用设备查询；本机固定查询无需分支。[定义][ainfo] |
| `device_open_url` | `url.description,maxLength=2048` | 保留 `description` 写明 HTTP(S)，省略 `maxLength`。Mobile 的 `url` 为带说明的普通字符串，协议限制在回调检查，无 `format` 或 `pattern`。[定义][murl] |
| `device_open_settings` | `action.enum,description`，`packageName.maxLength=255,description` | 保留设置页和包名的说明。省略设置页 `enum` 与包名 `maxLength`，允许值列在说明中。Appium `id` 有目标说明，权限动作枚举覆盖读写权限，未声明 Android 设置页选择。[权限][perm] |
| `device_open_page` | `route.enum` | 说明列出可用路由，省略 `enum`。M3A `app_name` 选择应用，所核注册无 Hilex 应用内路由选择器。[动作][aw] |
| `device_permission_status` | `permission.description,minLength=1,maxLength=160`，继承请求工具输入 | 保留权限名说明，省略两端长度。Appium `get` 按授权状态过滤，未提供本机特殊授权名称的长度约束。[定义][perm] |
| `device_request_permission` | `permission.description,minLength=1,maxLength=160` | 保留用途说明，省略长度和特殊名称 `enum`。Appium `permissions` 接受字符串或字符串数组，没有对应长度；其 Android 更新分支不执行用户授权交接。[定义][perm] |
| `device_clipboard_read` | 根仅 `type,additionalProperties` | 保留无业务参数。Mobile 通过省略 `text` 读出内容，Appium 用 `get`；均不需读取范围参数。[Mobile][mclip] · [Appium][aclip] |
| `device_clipboard_write` | `text.description,maxLength=4000` | 保留正文说明，省略 `maxLength`。Mobile 的可省 `text` 是读写开关；独立写入口仍需正文。[定义][mclip] |
| `device_share_text` | `text/title.description,maxLength` 分别为 10000/512 | 保留正文与可选主题的交接说明，省略两处 `maxLength`。剪贴板工具只声明写入文本，无分享目标或主题上限依据。[定义][mclip] |
| `device_create_note` | 继承分享输入，`text/title.description,maxLength` 为 10000/512 | 保留正文和标题说明，省略两处长度。Workspace `docs.create` 的 `title/content` 都是带说明的字符串，云端新建的必填关系不适用于分享面板。[定义][wdoc] |
| `device_share_files` | `paths.minItems=1,maxItems=8`，`paths[].maxLength=512` | 保留数组及字符串 `items`，省略这三个数量、长度键。在说明写明 1–8 个已授权引用。Appium push 接收单个目的路径和内容，无多文件选择器输入。[定义][afile] |
| `device_open_file` | `paths.minItems=maxItems=1`，`paths[].maxLength=512` | 保留现有数组调用形状，说明恰交接一项；省略三处边界。Appium pull 接收单个远端路径，无本机查看器调用声明。[定义][afile] |
| `device_notifications_query` | `allowedPackages.items,description`，元素 `maxLength=128`；两个时间字段各有 `description` | 保留包列表、起止毫秒说明，省略元素长度。1–16 个包与时间窗写在说明中，输入没有 `minItems/maxItems` 或跨字段关键词。Appium 只打开通知栏，无包过滤与通知时间窗输入。[声明][notif] · [数组构造][nc] · [上游][actrl] |
| `device_prepare_calendar_event` | 六字段均有 `description`；`title/location/notes/timeZoneId.maxLength` 为 200/200/2000/64 | 保留字段用途、单位和时区说明，省略四个长度。Workspace `start/end` 接受说明日期语义的对象，`summary/description` 为字符串，没有本地草稿上限；不能照搬其日期结构。[定义][wcal] · [日期][wdate] |
| `device_create_calendar_event` | `draftId.description,maxLength=64` | 保留引用上一步返回值的说明，省略长度。Workspace 创建调用直接取日程内容，无草稿提交 ID。[定义][wcal] |
| `device_create_reminder` | `time/label.maxLength` 为 80/160 | 省略两处长度，用说明给出带偏移的时间样例。Workspace `due` 在 `describe` 中写 RFC 3339，未声明字符串长度或 `format`；其 `title` 即任务标题。[定义][wtasks] |
| `device_list_reminders` | 根 `properties:{}, required:[]` | 保留空输入。Workspace `maxResults/pageToken` 对应云清单分页，不能给本机无参列表增设限制键。[定义][wtlist] |
| `device_cancel_reminder` | `id.maxLength=64` | 保留提醒 ID 的字符串形状，省略长度。Workspace `taskId` 标识清单内任务，未声明 64 字符约束。[定义][wtdel] |

通知工具还有一个影响解读的源代码差异。描述写“最多 24h”，执行器与 `MAX_NOTIFICATION_WINDOW_MS` 比较，当前常量为 `24L * 86_400_000` 毫秒，即 24 天。模型输入只有时间字段说明，这两处数值均不能记成 `maximum`。本次仅核对并记录声明与执行边界。[执行比较][notif] · [常量][nc]

### Mobile Use

查询行中的“查询字段”指 `packageName/text/contentDescription/viewId/className`，它们的 `maxLength` 依次为 255/2000/2000/512/512。`match` 有 `enum` 和 `default="exact"`。`observeAfter` 有 `description` 和 `default=false`。轮询字段有 `minimum=50, maximum=1000, default=100, description`。以下仅在实际含这些字段的行引用。`ui_click_match` 不含 `maxResults`、`scrollable` 或 `editable`。[查询构造][query] · [语义字段构造](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationToolSchemas.kt)

| 工具 | 当前关键词位置（除公共结构） | 上游字段证据与待审取舍 |
|---|---|---|
| `ui_device` | 根 `properties:{}`，无 `required` | 保留无业务参数。Mobile 尺寸查询的唯一必填参数选择设备，本机显示和能力观察没有对应选择项。[定义][msize] |
| `ui_apps` | `query.minLength=1,maxLength=256,description`；`packageName.maxLength=255` | 保留模糊检索与精确核验的说明，省略三个长度键。Mobile 列举无需查询字符串；Appium `id/name` 的优先规则没有这组互斥输入，省略 `oneOf`。[Mobile][mapps] · [Appium][aapp] |
| `ui_launch` | `packageName.maxLength=255` | 省略长度。Mobile 直接声明带包名说明的 `z.string()`；M3A 的应用名不提供包名长度证据。[Mobile][mlaunch] · [M3A][aw] |
| `ui_snapshot` | 根无 `properties/required` | 保留空输入。Playwright `browser_snapshot` 仅提供可省文件名，Mobile 另有格式选择，Hilex 固定返回语义观察。[Playwright][pwsnapshot] · [Mobile][mtree] |
| `ui_find` | 查询字段、`match`；`maxResults.minimum=1,maximum=50,default=20,description`；五个状态字段只有布尔 `type` | 保留属性类型和返回上限的用途说明，省略五处长度、`match.enum/default`、`maxResults` 的范围及默认键。Appium `strategy/selector` 按定位策略解释表达式，没有这组逐属性匹配模式和结果数量输入。[定位][afind] |
| `ui_click` | `token.maxLength=32`；`observeAfter` | 保留节点引用和观察选项说明，省略长度及 `observeAfter.default`。M3A 用编号，Playwright、Mobile 的 `ref` 为字符串；均未声明对应引用长度或点击后观察开关的默认键。[M3A][aw] · [Playwright][pwsnapshot] · [Mobile][mclick] |
| `ui_click_match` | 查询字段、`match`、`observeAfter`、轮询字段；`timeoutMillis.minimum=0,maximum=60000` | 保留查询和时间单位说明，省略查询长度、匹配 `enum/default`、观察 `default`、超时和轮询上下限及轮询 `default`。Appium 分成定位与点按，未在一次调用暴露对应重试、采样和观察输入。[定位][afind] · [手势][ag] |
| `ui_long_click` | `token.maxLength=32` | 省略长度。M3A 明示目标编号，Mobile 接受 `ref?: string`，其数字界限属于按住时长。[M3A][aw] · [Mobile][mlong] |
| `ui_set_text` | `token/text.maxLength` 为 32/65536；`submit.description,default=false` | 保留 `submit` 的说明和可省性，省略两个长度与显式 `default`。Mobile 作者用 `z.boolean().optional().describe(...)` 写默认行为；M3A 用 `index,text` 定位输入。[Mobile][mtype] · [M3A][aw] |
| `ui_ime_enter` | `token.maxLength=32` | 保留本地节点绑定，省略长度。M3A `keyboard_enter` 无参数，Mobile 用 `button` 发送 Enter；两者均无 IME 节点标识格式。[M3A][aw] · [Mobile][mbtn] |
| `ui_set_progress` | `token.maxLength=32`，`value` 仅 `type:number` | 省略 token 长度及静态数值界限。Mobile 拖动以起终点操作，不接收控件当前可设数值范围。[定义][mdrag] |
| `ui_scroll` | `token.maxLength=32`；`direction.enum,description` | 保留方向 `enum/description`，Mobile 显式 `z.enum`，M3A 提示列四向。逻辑前后是本机节点报告的扩展值。省略引用长度。[Mobile][mswipe] · [M3A][aw] |
| `ui_back` | 根无 `properties/required` | 保留空输入。M3A 独立 `navigate_back` 仅含动作名。[动作][aw] |
| `ui_home` | 根无 `properties/required` | 保留空输入。M3A 独立 `navigate_home` 仅含动作名。[动作][aw] |
| `ui_wait` | `ui_find` 全部关键词，另有 `packageName.description`、`condition.enum`、轮询字段；`timeoutMillis/stableMillis` 的 `minimum` 为 1/50，`maximum` 均为 60000 | 保留选择条件、时间单位和结果数用途说明。省略查询长度、匹配和条件枚举、各数值边界和默认键。M3A `wait` 无参；Playwright `browser_wait_for(time?,text?,textGone?)` 明示出现、消失或等候秒数，未声明稳定窗口、轮询周期或对应数界。[M3A][aw] · [Playwright][pwwait] |
| `ui_system` | `action.enum` | 保留动作 `enum`。Appium 设备控制作者在 `action` 上枚举动作，Mobile `button` 则用字符串说明列出按钮。Hilex 枚举值域见前表，当前设备可用值随观察返回。[Appium][actrl] · [Mobile][mbtn] |
| `ui_gesture` | 见下表，含数组、嵌套对象和两类时间声明 | 保留笔画及点的形状、模式种类和有对应输入的时长边界；逐位置取舍见下表。[Appium 复合动作][aperform] · [Mobile 长按][mlong] |
| `ui_screenshot` | `frame.maxLength=64,description`；`count.minimum=1,maximum=4`；`intervalMillis.minimum=500,maximum=3000`；未写 `default` | 保留帧来源说明，省略帧长度和两组采样边界；采样数量、间隔及默认行为可写在说明。Mobile 和 Appium 的限制用于图像缩放或输出，两者均无间隔采样字段。[Mobile][mshot] · [Appium][ashot] |

| `ui_gesture` 内的位置 | 当前关键词与待审理由 |
|---|---|
| 根、`frame`、`coordinateSpace` | 根仅要求 `frame`。保留该绑定，省略 `frame.maxLength=64` 与 `coordinateSpace.enum=[screen]`。Appium 在 `origin` 的字符串说明中解释坐标系，未使用帧标识。`strokes/pattern` 的二选一写在工具说明，省略 `oneOf`。[输入][gesture] · [上游][aperform] |
| `strokes`、`strokes[].points` | 两数组各有 `items`，`maxItems` 分别为 20、512。保留两层 `items`，省略两处上限。Appium 有输入源数组和每源的动作数组，外层 `.min(1)`，没有相同位置的数量上限。[上游][aperform] |
| 笔画与坐标对象 | 笔画 `required=[points,durationMillis]`，各点 `required=[x,y]`，均有 `properties` 与封闭键。保留必需坐标和时长，按普通模式省略各对象的封闭键。`startMillis.minimum=0` 省略，上游动作序列没有绝对起始毫秒字段。省略 `durationMillis.minimum`。Appium 复合手势的单步毫秒时长允许 0，Hilex 笔画至少 1 毫秒，在说明中写明并由执行器校验。Mobile 的长按仅支持单动作时长的对照。[复合动作][aperform] · [长按][mlong] |
| `pattern`、`pattern.center/to` | `pattern.required=[kind,center]`，两种点各要求 `x,y`。保留嵌套形状与 `kind.enum`，Appium 用枚举区分手势种类。`to/span/scale/degrees` 按种类需要，由执行器检查，省略 `if/then`。每个对象的封闭键同上。[本地模式][pattern] · [上游动作][ag] |
| `pattern.durationMillis/fingers` | 两字段 `minimum=1`，`maximum` 分别为 10000、10。保留时长上下限，Appium 在多种手势共用的 `duration` 上显式 `.int().min(0).max(10000)`，Mobile 长按为 `.min(1).max(10000)`。具体下限依本地动作协议。省略手指数边界，Appium 用多个指针源。[Appium 时长][ag2] `spacing/span/scale/degrees` 只有 `type:number`，不从驱动限制补界限。[Mobile][mlong] · [Appium][aperform] |

### Root

| 工具 | 当前关键词位置（除公共结构） | 上游字段证据与待审取舍 |
|---|---|---|
| `root_status` | 根无 `properties/required` | 保留无参查询。设备信息工具不声明本地 root grant 或已授权会话输入。[设备信息][ainfo] |
| `root_file_read` | 四字段均有 `description`。`scopeId/relativePath.maxLength` 为 64/1024；`offset.minimum=0,maximum=Long.MAX_VALUE`；`maxBytes.minimum=1,maximum=262144` | 保留 scope、相对路径与字节单位说明，省略两个长度和四个数字边界。Appium pull 的 `remotePath` 是远端路径，没有授权范围、偏移或分段字节数；`Long.MAX_VALUE` 来自宿主表示。[本地][root] · [上游][afile] |
| `root_package_info` | `packageName.description,maxLength=255` | 保留包名说明，省略长度。Appium `id` 为带说明的应用标识，无长度约束，其 `query_state` 仅覆盖运行状态查询。[定义][aapp] |
| `root_process_list` | `limit.description,minimum=1,maximum=512`，无 `default` | 保留结果条数说明，省略上下限。Mobile `mobile_list_apps(device)` 不枚举正在运行的 OS 进程，无同用途的数量输入。[定义][mapps] |
| `root_log_read` | `maxLines.description,minimum=1,maximum=500`；`minPriority.description,maxLength=1,enum`；两字段均无 `default` | 保留 `maxLines.minimum: 1` 和说明。Mobile `limit` 显式 `.int().min(1).max(10000).default(100)`。省略 `maxLines.maximum`，Hilex 的 500 行上限写入说明并在执行时校验。省略 `minPriority.maxLength/enum`，用说明列出优先级。Mobile 的 `filter[]` 接受键值过滤表达式，无独立最低级别枚举，不能移用其正则。无需从上游补 `default`。[本地][root] · [上游][mlogs] |

[pwsnapshot]: https://github.com/microsoft/playwright/blob/ce480a952553175eae75342aad2c5e86cdf2cbba/packages/playwright/src/mcp/browser/tools/snapshot.ts#L21-L65
[pwwait]: https://github.com/microsoft/playwright/blob/ce480a952553175eae75342aad2c5e86cdf2cbba/packages/playwright/src/mcp/browser/tools/wait.ts#L20-L49

## CLI、平台 API 与模型输入的边界

mobile-mcp 的 Android 适配器会在内部调用 ADB；Appium 的驱动包装函数接收 `driver, cmd, params`；AndroidWorld 环境的 `JSONAction` 数据类带 `x, y` 等字段。三者只能说明底层具备相关表示或执行能力。上表采用 MCP 注册的 `inputSchema` 或具体 agent 提示里列出的动作，例如 M3A 的 `click(index)` 和 `wait()`。本次为静态注册与输入核对，未执行设备、账户或日志操作。[Android 适配器][madb] · [Appium 驱动包装][adriver] · [环境数据类][awenv] · [M3A 动作][aw]

[mobile]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L170-L1458
[murl]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L935-L955
[mclip]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L1198-L1218
[msize]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L745-L755
[mapps]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L618-L649
[mlaunch]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L653-L667
[mtree]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L891-L912
[mclick]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L760-L789
[mlong]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L858-L889
[mtype]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L989-L1008
[mbtn]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L914-L928
[mdrag]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L822-L856
[mswipe]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L957-L984
[mshot]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L1042-L1072
[mlogs]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L1222-L1244
[madb]: https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/android.ts#L442-L505
[appium]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/index.ts#L100-L158
[ainfo]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/session/device-info.ts#L27-L46
[perm]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/app-management/permissions.ts#L12-L151
[aclip]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/interactions/clipboard.ts#L7-L32
[afile]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/session/file-transfer.ts#L28-L85
[actrl]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/session/device-control.ts#L16-L122
[asize]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/interactions/window-size.ts#L8-L15
[aapp]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/app-management/app.ts#L17-L69
[atree]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/interactions/get-page-source.ts#L13-L54
[afind]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/interactions/find.ts#L15-L53
[ag]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/gestures/schema.ts#L10-L98
[ag2]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/gestures/schema.ts#L100-L172
[aset]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/interactions/set-value.ts#L15-L37
[aperform]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/gestures/perform-actions.ts#L7-L63
[ashot]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/tools/interactions/screenshot.ts#L124-L143
[adriver]: https://github.com/appium/appium-mcp/blob/03578790961ccbc5936ecdf0c65c74f4c424fa38/src/command.ts#L20-L39
[aw]: https://github.com/google-research/android_world/blob/55ddaf5edc6f6c25673aed343907d5b9dca66f84/android_world/agents/m3a.py#L43-L77
[awimage]: https://github.com/google-research/android_world/blob/55ddaf5edc6f6c25673aed343907d5b9dca66f84/android_world/agents/m3a.py#L390-L425
[awwait]: https://github.com/google-research/android_world/blob/55ddaf5edc6f6c25673aed343907d5b9dca66f84/android_world/env/actuation.py#L200-L201
[awenv]: https://github.com/google-research/android_world/blob/55ddaf5edc6f6c25673aed343907d5b9dca66f84/android_world/env/json_action.py#L106-L119
[wreg]: https://github.com/gemini-cli-extensions/workspace/blob/089927ead01433f38c65c12cdcd2ed9a18165277/workspace-server/src/index.ts#L208-L225
[wdoc]: https://github.com/gemini-cli-extensions/workspace/blob/089927ead01433f38c65c12cdcd2ed9a18165277/workspace-server/src/index.ts#L293-L306
[wcal]: https://github.com/gemini-cli-extensions/workspace/blob/089927ead01433f38c65c12cdcd2ed9a18165277/workspace-server/src/index.ts#L1060-L1185
[wdate]: https://github.com/gemini-cli-extensions/workspace/blob/089927ead01433f38c65c12cdcd2ed9a18165277/workspace-server/src/index.ts#L31-L78
[wtasks]: https://github.com/gemini-cli-extensions/workspace/blob/089927ead01433f38c65c12cdcd2ed9a18165277/workspace-server/src/index.ts#L1937-L1953
[wtlist]: https://github.com/gemini-cli-extensions/workspace/blob/089927ead01433f38c65c12cdcd2ed9a18165277/workspace-server/src/index.ts#L1889-L1935
[wtdel]: https://github.com/gemini-cli-extensions/workspace/blob/089927ead01433f38c65c12cdcd2ed9a18165277/workspace-server/src/index.ts#L1992-L2002
[wnorm]: https://github.com/gemini-cli-extensions/workspace/blob/089927ead01433f38c65c12cdcd2ed9a18165277/workspace-server/src/utils/tool-normalization.ts#L9-L36
[host]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/app/src/main/kotlin/com/hilex/app/AppAndroidTools.kt
[sys]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/android/src/main/kotlin/com/hilex/tools/android/AndroidSystemTools.kt
[nc]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/android/src/main/kotlin/com/hilex/tools/android/NotificationsCalendarTools.kt
[files-reg]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/app/src/main/kotlin/com/hilex/app/DefaultAppContainer.kt#L811-L815
[dev]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/app/src/developer/kotlin/com/hilex/app/automation/AutomationModule.kt
[plugin]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/MobileUsePlugin.kt
[root-reg]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/app/src/developer/kotlin/com/hilex/app/root/RootModule.kt
[cu]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/app/src/consumer/kotlin/com/hilex/app/automation/AutomationModule.kt
[cr]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/app/src/consumer/kotlin/com/hilex/app/root/RootModule.kt
[info]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/android/src/main/kotlin/com/hilex/tools/android/DeviceInfoTool.kt
[url]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/android/src/main/kotlin/com/hilex/tools/android/AndroidOpenUriTool.kt
[settings]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/android/src/main/kotlin/com/hilex/tools/android/AndroidOpenSettingsTool.kt
[page]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/app/src/main/kotlin/com/hilex/app/tool/DevicePageTool.kt
[pstatus]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/app/src/main/kotlin/com/hilex/app/tool/DevicePermissionStatusTool.kt
[preq]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/app/src/main/kotlin/com/hilex/app/tool/DevicePermissionTool.kt
[clipr]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/android/src/main/kotlin/com/hilex/tools/android/ClipboardReadTool.kt
[clipw]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/android/src/main/kotlin/com/hilex/tools/android/ClipboardWriteTool.kt
[share]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/android/src/main/kotlin/com/hilex/tools/android/AndroidShareTool.kt
[note]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/android/src/main/kotlin/com/hilex/tools/android/DeviceCreateNoteTool.kt
[files]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/app/src/main/kotlin/com/hilex/app/tool/DeviceFileTools.kt
[notif]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/android/src/main/kotlin/com/hilex/tools/android/NotificationsQueryTool.kt
[prepare]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/android/src/main/kotlin/com/hilex/tools/android/CalendarPrepareEventTool.kt
[commitcal]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/android/src/main/kotlin/com/hilex/tools/android/CalendarCommitEventTool.kt
[rem]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/app/src/main/kotlin/com/hilex/app/reminder/DeviceReminderTools.kt
[sem]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationTools.kt#L65-L89
[vis]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationDeviceTools.kt#L47-L146
[query]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationTools.kt#L640-L716
[semins]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationTools.kt#L579-L634
[gesture]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationDeviceTools.kt#L482-L503
[pattern]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationGesturePatternInput.kt
[actions]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/AutomationActions.kt
[root]: https://github.com/dollarser/helix-agent/blob/c326e45ed25716e15e5e11deba702603e476dc0b/tools/root/src/main/kotlin/com/hilex/tools/root/RootTools.kt
