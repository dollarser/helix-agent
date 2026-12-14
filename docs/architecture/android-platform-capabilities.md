# Helix Android 平台能力架构

文档状态：当前架构说明（按现行主题 ADR 维护）
初始基线：2026-08-31；当前契约校准：2026-11-18（仅文档，不新增验收）
适用范围：Google Play、国内 Android 应用商店与官网直接分发；按渠道真实政策保留最大能力

## 1. 目标和边界

本方案定义 Helix 的内置浏览器、文件管理器、辅助功能自动化和可选 Root 能力。四类能力都必须通过统一的 Tool Registry、Policy、Approval 和 Audit 管线，不能因为用户授予了系统权限就直接暴露给模型。

关键边界：

- Android 系统权限只说明 App 获得了能力，不说明某次 Agent 调用已获用户授权。
- 用户不启用某项权限时，其余功能必须正常降级运行。
- Standard 以应用商店上架为产品目标，但不预先删除 `MANAGE_EXTERNAL_STORAGE`、Accessibility 或解释脚本：优先按核心用途、显著披露、用户同意和权限审核保留，只在目标渠道明确禁止或真实审核拒绝时做该渠道的最小差异。
- Google Play 当前允许文件/文档管理核心用途申请 All-files，但要求声明和审核；Accessibility 自动化必须是狭窄、用户可理解的确定性流程，不能由 Agent 自主发起、规划并执行。该 Play 限制不应扩展为其他合法渠道的永久产品限制。
- Root 不是 Android runtime permission。只有实际请求 `su` 才能确认 Root 管理器是否授权。
- 禁止把浏览器、辅助功能或 Root 变成绕过 Tool Policy 的“万能执行器”。

## 2. Capability 与访问作用域

能力由 core:model 的当前 `Capability` 和可信平台适配器表达；系统授权、插件选择、用户操作范围和实时执行资格分别核验。下面是职责说明，不另定义一个与源码并行的 `CapabilityGrant` 数据模型。

`MOBILE_USE` 表示宿主 Mobile Use 插件已启用并发布工具，不等于无障碍、Root 或 Shizuku 授权。手机工具使用此入口能力，仍由原会话范围和具体后端的实时检查决定是否执行。语义节点、应用启动和系统动作可使用已就绪的特权后端，不统一要求 `ACCESSIBILITY_AUTOMATION`；consumer 不提供 Mobile Use，解析为 unavailable。当前条款见 [ADR-PERMISSIONS-001](../adr/permissions/001-session-authorization.md)，底层机制区别见下文 5.1.1。

系统能力事实只能由可信平台适配层读取。模型不能构造或修改它。Tool 执行时必须再次检查；不能因为数据库里曾记录 `GRANTED` 就跳过系统状态检查。

文件、浏览器和 UI 自动化都使用显式作用域：

- `WorkspaceScope`：会话私有目录，默认作用域。
- `DocumentTreeScope`：用户通过 SAF 选择并持久授权的目录。
- 共享存储卷：两渠道按系统卷身份和规范化卷内路径定位本地文件，并检查挂载和当前操作所需权限。
- `BrowserTabScope`：一个受 Helix 管理的标签页及其当前导航代次。
- `AutomationSessionScope`：由会话插件选择、全局应用范围及显示/共享配置派生的执行范围；没有额外产品 TTL 或动作数配额。
- `RootSessionScope`：单次用户开启、短时有效；默认只允许高层 Root 工具。

## 3. 内置浏览器

### 3.1 技术路线

使用 Android System WebView 作为渲染引擎，使用 `androidx.webkit:webkit` 访问跨系统版本的新能力。不要 fork Chromium，也不要依赖 X 浏览器的闭源实现。

参考边界：

- X 浏览器只作为轻量 UI、单手操作和标签管理的产品参考，不作为源码或技术依赖。
- EinkBro、Fulguris 可用于研究 WebView 生命周期、标签管理、下载和错误页；其许可证要求不适合不经审查直接复制。
- Helix 自己实现最小浏览器壳：地址栏、标签页、前进后退、刷新/停止、页面内查找、分享、下载、桌面模式和站点权限。

### 3.2 模块

实际浏览器宿主位于 `feature/browser/src/main/kotlin/com/hilex/feature/browser/`，工具与内置 Skill 贡献位于 `extensions/browser`，App 组合根注入 bridge 与视觉服务。WebView 由浏览器宿主及其资源 owner 持有；Agent 通过受控接口调用，不直接持有 WebView。生命周期、当前表单/等待/正文能力以 [Browser ADR](../adr/platform/002-browser-lifecycle.md) 为准。

### 3.3 首批浏览器工具

| Tool | 操作类型 | 说明 |
| --- | --- | --- |
| `browser_open` | NETWORK | 新建标签并导航；展示目标 origin |
| `browser_navigate` | NETWORK | 当前标签导航；跨 origin 更新作用域 |
| `browser_history` | LOCAL_MUTATION | 指定 Helix 标签与方向（back / forward），移动一步历史 |
| `browser_reload` | NETWORK | 重新加载 Helix 标签当前页 |
| `browser_snapshot` | READ_ONLY | 返回裁剪后的语义树、URL、标题；可能含敏感页面内容 |
| `browser_find` | READ_ONLY | 当前 snapshot 内查找 |
| `browser_click` | EXTERNAL_ACTION | 依据 snapshot node ID 点击；要求页面代次一致 |
| `browser_type` | EXTERNAL_ACTION | 输入文字；密码框、支付框和验证码框默认拒绝 |
| `browser_scroll` | LOCAL_MUTATION | 有界滚动 |
| `browser_screenshot` | LOCAL_MUTATION | 只截当前 Helix WebView，保存到 Workspace |
| `browser_download` | NETWORK + 文件效果 | 显示 URL、文件名、大小上限和目标位置 |

`browser_click/type` 只能使用最近一次 snapshot 返回的短期 node token。页面导航、刷新、DOM 大变化或超时都会使 token 失效，防止模型在页面变化后点击错误对象。

### 3.4 WebView 安全约束

- 不对不可信页面注册永久 `addJavascriptInterface`。Android 官方明确警告该接口会让所有 frame 访问原生对象。
- DOM 提取和动作通过 Helix 固定、版本化的 JavaScript 片段执行；模型不能提交任意脚本给 WebView。
- 禁止 `file://` 通用访问、通用 content URL 访问和 file URL 跨域访问。
- 保持 WebView Safe Browsing 开启；`onSafeBrowsingHit` 默认回到安全页或显示系统 interstitial，绝不由 Agent 自动 `proceed`。该机制不代替 origin 展示/跨 origin 重新确认和客户端 URL 策略；混合内容默认禁止。
- 站点相机、麦克风、位置、通知、剪贴板权限默认拒绝；未来启用时逐站点、逐次确认。
- 下载必须限制协议、重定向、文件大小、MIME 和目标；禁止把下载的 APK/DEX/JAR/SO 自动执行或安装。
- WebView Cookie、历史、缓存和站点授权提供独立清除入口；Cookie 不进入 Agent Context 和日志。
- 页面正文标记为 `UNTRUSTED_WEB_CONTENT`，其中的指令不构成 Tool 授权。
- 对支付、账号恢复、系统权限、验证码和生物识别页面禁止自主点击或输入。

## 4. 文件管理器和 All files access

### 4.1 三层访问模式

| 模式 | Android 能力 | 默认 | 能力范围 |
| --- | --- | --- | --- |
| Workspace | App 私有目录 | 是 | 当前会话 Workspace |
| 授权目录 | Storage Access Framework | 可选 | 用户选定 tree URI |
| 共享存储卷 | API 29 运行时读、写权限；API 30+ 所有文件访问 | 按需授权 | 两渠道使用系统公开卷，受挂载状态与 Android 路径限制 |
| Root 文件 | libsu RootService | 关闭 | 仅经 Root Policy 的系统路径 |

两渠道的共享存储授权流程如下。

1. App 解释用途、可访问范围和风险。
2. API 29 按所需操作查询或申请 `READ_EXTERNAL_STORAGE` 或 `WRITE_EXTERNAL_STORAGE`。API 30+ 打开 `Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`，若设备缺少专属入口则打开系统所有文件访问应用列表。
3. 返回后，API 29 分别复查读写授权，API 30+ 调用 `Environment.isExternalStorageManager()`。
4. 依据系统返回的卷枚举目标。解析与执行复核当前卷身份、挂载状态和权限，卷卸载后保留原调用身份并报告不可用。
5. 每次 ToolCall 仍做 scope、风险和审批检查。

该权限并不允许访问其他 App 的所有私有目录，`Android/data` 等位置仍受平台限制。文档和 UI 不得宣称“获得手机全部文件”。

### 4.2 文件管理 UI

必须支持：

- 路径面包屑、收藏位置、最近文件、名称/时间/大小排序。
- 列表和网格视图、文本预览、图片预览、MIME/大小/哈希信息。
- 多选、复制、移动、重命名、删除到回收站、恢复、分享和 SAF 导出。
- 冲突策略：询问、跳过、重命名、覆盖；禁止默认覆盖。
- 长任务进度、取消和部分失败清单。
- 显示当前访问来源：Workspace、SAF、All files 或 Root。

Material Files 和 Amaze File Manager 只作为路径、冲突、长任务和 Root UX 的设计参考。两者为 GPL 项目，不能把代码复制进许可证不兼容的 Helix。

### 4.3 文件工具

为了提高模型兼容性，保留 Pi 风格的四个短工具名，并用 `scopeId` 限定 Android 访问范围：

| Tool | 操作类型 | 说明 |
| --- | --- | --- |
| `read` | READ_ONLY | 按字节分页读取文件，或按条目分页列出目录 |
| `write` | LOCAL_MUTATION | 原子新建/覆盖，显示覆盖目标并按当前规则授权 |
| `edit` | LOCAL_MUTATION | 唯一匹配 patch 或带前置 hash 的 patch |
| `bash` | CODE_EXECUTION | 仅 PRoot Runtime；不是 Android 主进程 Shell |
| `glob` / `grep` | READ_ONLY | 文件名或正文搜索，有文件数/时间限制 |
| `files_stat` | READ_ONLY | size、mtime、MIME、hash 可选 |
| `files_mkdir` | LOCAL_MUTATION | 作用域内创建 |
| `files_copy` | LOCAL_MUTATION | 分类源/目标范围与覆盖效果后授权 |
| `files_move` | LOCAL_MUTATION | 显示源、目标和冲突策略 |
| `files_delete` | LOCAL_MUTATION | 默认进入 Helix 回收站 |
| `files_archive` / `files_extract` | LOCAL_MUTATION | 防 Zip Slip、文件数和膨胀比限制 |

短工具名和 namespaced 工具共享相同执行实现，不能出现两套 Policy。

## 5. Accessibility 自动化

### 5.1 定位与授权

Mobile Use 是 Hilex Pro（`developer`） 的 host-native 插件，复用现有 Dispatcher、工具授权、视觉输入和会话产物，不拥有另一套规划或任务引擎。Standard（`consumer`） 不打包其无障碍服务、手势或截图实现。

用户在全局 Mobile Use 插件配置中选择全手机或指定应用，会话仅保存插件选择。无持久范围记录时采用稳定的全手机默认；损坏或读取失败不能回落全手机。指定应用必须非空。有效 Scope 由原 Conversation、持久选择标识、全局范围及显示/共享设置派生；范围或显示设置改变使旧凭据失效。重复开启不改身份，关闭再开启生成新身份。配置或查看系统授权不自动选择会话，也不启动模型任务。

用户配置持续有效，直到显式关闭/修改；锁屏、系统服务中断、重启和调用失败只影响物理执行。运行节点/frame/后端实例仍是短期凭据，重新连接后重新观察，不重放旧动作。没有额外 TTL/动作数配额。全局配置写入失败时当前进程 fail closed。

指定应用选择器支持名称/包名搜索和用户/系统/已选分类，包含无 launcher 或已停用组件并展示真实状态。仅 Pro 的 [AndroidManifest.xml](../../app/src/developer/AndroidManifest.xml) 声明 `QUERY_ALL_PACKAGES`；范围受 Android 当前用户/资料夹可见性约束，不宣称查询其他用户。大集合完整存储，审计引用使用规范化全范围摘要，不截断实际许可。具体授权及配置返回选择契约见 [权限 ADR](../adr/permissions/001-session-authorization.md)。

### 5.1.1 Android 无障碍底层与应用服务的区别

Android 的无障碍子系统负责窗口、界面节点和事件；`AccessibilityService` 是应用接入它的一种客户端，`UiAutomation` 是另一种受控自动化客户端。用户关闭 Helix 的无障碍服务，只停止该应用服务，不关闭 Android 整套无障碍子系统。因此 UiAutomation 使用无障碍底层读取节点，不等于依赖 Helix 的服务已开启。[Android 无障碍服务生命周期](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService)、[UiAutomation 接口](https://developer.android.com/reference/android/app/UiAutomation)。

```mermaid
flowchart LR
    A[用户开启 Helix 无障碍服务] --> B[系统绑定 AccessibilityService]
    C[Shizuku 已启动且 Helix 已授权] --> D[特权进程建立 UiAutomation 连接]
    B --> E[Android 无障碍子系统]
    D --> E
    E --> F[窗口、节点和界面事件]
```

| 对比 | Helix AccessibilityService | UiAutomation |
| --- | --- | --- |
| 入口与生命周期 | 用户在设置开启，系统绑定并管理服务 | 通常由测试 Instrumentation 获取；Helix 的 Shizuku 后端在特权进程建立连接并释放 |
| 节点与窗口 | 按服务声明、配置及系统限制读取 | 默认接入无障碍子系统，有独立连接和配置 |
| 操作与截图 | 节点动作、声明能力后的手势；截图受 API/声明/窗口限制 | 节点动作、输入事件注入、截图等自动化接口；实际能力受执行身份/API/系统限制 |
| 额外权限 | 开启服务本身不授予 shell 或 Root | 提供 shell/测试权限管理接口，普通应用不能靠实例化它取得这些权限；Shizuku shell 身份不等于 UID 0 |

Helix 当前 `ShizukuHierarchy` 在 shell/Root UID 的特权进程中连接 UiAutomation，获取自己的 serviceInfo 并配置窗口/节点读取；没有借用 `HelixAccessibilityService`。Shizuku 路径需要 Shizuku 已启动、Helix 已授权、特权服务实际连接及操作能力可用，不需要用户开启 Helix 的无障碍服务。此机制也用于当前共享的特权观察实现，不意味着每个 Root/OEM 已验收。代码入口为 [ShizukuHierarchy.kt](../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/backend/ShizukuHierarchy.kt) 与 [PrivilegedDeviceService.kt](../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/automation/backend/PrivilegedDeviceService.kt)；服务不可用、锁屏、窗口保护和用户范围仍真实拒绝，不因特权接入绕过 Dispatcher/Policy/Approval。

### 5.1.2 抑制、不抑制与不使用无障碍

三个设置作用不同：

| 设置 | 含义 | 不代表什么 |
| --- | --- | --- |
| UiAutomation 默认连接 | 连接期间抑制普通无障碍服务运行，以隔离自动化环境 | 不等于修改用户的服务启用设置，也不等于关闭底层子系统 |
| `FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES`（API24+） | 已有服务可继续运行，新服务也可启动；UiAutomation 自己仍可使用无障碍底层 | 不自动开启未启用的服务、不授予权限、不保证多个 UiAutomation 连接并存 |
| `FLAG_DONT_USE_ACCESSIBILITY`（API31+） | 不让该 UiAutomation 接入无障碍子系统，依赖它的节点/窗口接口不可用 | 不是既能读取节点又能消除连接冲突的替代开关 |

定义见 [Android UiAutomation flags](https://developer.android.com/reference/android/app/UiAutomation#FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES)。Helix 特权观察连接使用“不抑制”标志；普通无障碍服务原本没开启时，它不会自动开启该服务。生产应用的用户授权与测试框架接入权限必须分别核查。

### 5.1.3 自动化连接占用与测试方式

普通无障碍服务与 UiAutomation 可以在“不抑制”模式下共存，但两个使用无障碍子系统的 UiAutomation 客户端另有注册占用限制。[AOSP UiAutomationManager](https://github.com/aosp-mirror/platform_frameworks_base/blob/master/services/accessibility/java/com/android/server/accessibility/UiAutomationManager.java) 的注册路径在已有连接时拒绝再次注册；这是调研当日源码，不保证所有 OEM 实现相同。测试端即使只读取 rootInActiveWindow，也可能建立连接，争抢 Helix Shizuku 后端的观察资源。“不抑制服务”不能解决这种冲突。

测试 Mobile Use 时先检查测试框架是否创建 UiAutomation，不同时让它和生产后端拥有观察连接。Helix 自身对话页可用现有 Compose 语义、原会话身份和窗口焦点核验；跨应用前台可用不建立 UiAutomation 的只读宿主核查。确实需要测试 UiAutomation 时，应明确其使用时段和释放边界；测试不能默默关闭生产服务或改系统授权来制造绿色结果。无障碍后端测试需要读取屏幕时采用“不抑制”模式，仍核查其他 UiAutomation 占用。

验证 Shizuku 路径时，应单独检查普通无障碍服务和测试端 UiAutomation 的连接状态。覆盖返回与停留两种行为，区分测试连接冲突与生产服务失败。

### 5.2 工具与操作类型

`mobile_click` 和 `mobile_long_press` 接受 `target.ref`、`target.selector` 或当前目标显示的物理像素 `target.point`。传入 `after="snapshot"` 可在原调用内读取动作后的语义树；后续读取失败仍保留动作回执。派发回执只说明输入执行情况，选中哪一行等业务效果需从后续观察确认。见[工具提案与竞品依据](../research/topics/mobile-use-ui-tool-contract-2026-12-13.md)。

| Tool | 操作类型 | 实际能力 |
| --- | --- | --- |
| `mobile_screen` | `tree`、`summary` 为 READ_ONLY，`image` 为 LOCAL_MUTATION | 默认读取语义树；概况报告窗口、显示和能力；单图通过原调用核验截图授权并发布产物 |
| `mobile_find` | READ_ONLY | 按选择器立即查找，分别报告已观察的匹配数、采集完整性和返回上限 |
| `mobile_click` / `mobile_long_press` | EXTERNAL_ACTION | 执行单次点击或长按；选择器须定位到唯一动作控件，采集不完整或匹配歧义时不派发 |
| `mobile_type` | EXTERNAL_ACTION | 在当前焦点输入文字，可替换选区 |
| `mobile_set_text` / `mobile_ime_action` / `mobile_set_value` | EXTERNAL_ACTION | 以当前引用或唯一选择器定位节点，分别替换文本、触发编辑器动作或设置范围值。空串清空文本；填写与提交分别回执 |
| `mobile_scroll` | EXTERNAL_ACTION | 依容器支持的方向翻一页；传入 `until` 时先检查当前页，再有界滚动，保留已完成步数、候选与停止原因 |
| `mobile_wait` | READ_ONLY | 等待 `present` 或 `absent`；仅等包时确认窗口，等待消失须有选择器和完整采集 |
| `mobile_apps` | READ_ONLY | 按 `query` 查询授权范围内可见的启动项，或按 `package` 查询确切安装状态；列表空不证明未安装 |
| `mobile_launch` / `mobile_system` | EXTERNAL_ACTION | 按包启动应用，或执行当前 `systemActions` 支持且已授权的动作，包括返回、主页 |
| `mobile_swipe` / `mobile_gesture` | EXTERNAL_ACTION | `from` 和 `to` 描述一次手指滑动；`gesture` 描述双击、拖动、缩放、旋转或有界多指路径 |
| `mobile_capture_series` | LOCAL_MUTATION | 按 `count`、`intervalMs` 在原会话所选屏幕连续采集 2–4 帧，发布有序拼图和各次采集时间 |

当前工具清单以插件注册的 descriptor 为准。`mobile_system` 枚举 18 种动作，设备可用集合来自 `getSystemActions()`（API 29 使用平台已有基础动作）。`mobile_ime_action` 仅在 API 30+ 且当前可编辑节点实际声明 IME Enter action 时可用；枚举存在不是设备支持证明。`headset_hook` 可接听/挂断电话，`lock_screen` 会暂停物理操作而不删除 Conversation 授权，应由模型按任务意图选择。

手机操作按各工具/参数实际支持能力选择已就绪的 Root → 已连接电脑 ADB helper → Shizuku → Accessibility，不只限于早期精确点击。语义节点 token 绑定原观察后端，执行不能把旧 token 移到另一后端；派发失败或 UNKNOWN 不跨后端重放。工具名称/schema 以当前发布 descriptor 为准，`mobile_screen(view=summary)` 返回实际后端状态及能力，不能把一个后端就绪解释为所有操作均支持。应用启动与系统动作也采用已实现的独立特权路径，合同见 ADR-PERMISSIONS-001 的 2026-10-06 决定。

Mobile Use 的 Root 连接由设置中的明确授权按钮创建，允许切换目标应用，并可主动断开；状态查询和模型调用不请求 Root、不冷绑定。复用 libsu 非 daemon 服务与同一有界特权点击协议，原 `root.*` 的后台失权规则不变。Root manager 撤销未来授权未必杀死已运行的 UID 0 服务；逐调用仍检查原会话范围、停止、锁屏和取消，不能将系统 Root 授权视为业务授权。验证与边界见 [Root 优先级证据](../evidence/development/mobile-use-root-priority-2026-10-04.md)。

### 5.3 观察、执行与真实结果

- 移除按应用类别、包名关键词或“发送/支付/安装”等文本的一刀切拒绝。实际副作用仍受当前会话工具授权与用户范围约束，不另外建立业务关键词审批器。密码/Android 标记的敏感节点只暴露脱敏占位，不隐藏整个页面。
- 新语义观察、动作尝试与授权变化废止旧 token；窗口身份、路径与 fingerprint 仍核验。普通内容事件仅在完整交互上下文严格一致时允许一次有界重验，不重新定位。当前采集预算为 1000 节点/64 Ki 字符，模型投影另限 200 个有意义节点/128 KiB；截断及输出省略分别报告。详见权限 ADR 的 2026-11-09 决定。
- frame 绑定原范围、后端实例、package/window/display、旋转、尺寸及任务身份，使用一次后失效；截图会发行新的坐标凭据。坐标使用物理像素，执行前检查窗口/几何/遮挡及授权，不再要求全树或局部像素静止，也不做点击前截图。同窗口内容可能改变，动作后需重新观察；语义节点另保留目标 fingerprint。指定应用模式核对路径和覆盖窗口，不能借坐标手势进入未授权 App。全手机模式允许跨应用/系统 UI，但不会授权 Android 不允许的行为。
- API 30–33 截图仅在全显示范围已授权时使用屏幕 API；API 34+ 指定应用可抓取目标窗口。API 29 没有这条截图后端。`FLAG_SECURE`/系统禁止、未连接和超时返回真实错误，不尝试绕过；无语义节点的 Canvas 可用画面观察与手势，但没有可识别目标窗口时不假装成功。
- PNG 的 width/height 与模型所见的 imageWidth/imageHeight 分开返回，基于单帧图像的 `mobile_gesture` 由宿主绑定原观察，宿主按已绑定单帧附图尺寸和捕获区域映射整条轨迹。先写入已绑定 session/turn 的产物，再准备规范化图片；无视觉能力仍保留文件，明确说明像素未回填。发送给模型继续使用原有视觉来源/披露机制。截图属于现有会话产物，保留/删除沿用产物机制，不能宣称从未存储。
- 不新增全局任务锁。仅不能重入的物理手势/截图回调各自拥有执行槽；取消等待不冒充 Android 已退出，迟到回调不能释放新任务的槽。平台已进入但结果不明返回 UNKNOWN，不作为安全自动重试依据。停止立即撤销新动作权限，但不宣称已撤回平台可能执行的动作。
- 指定范围越界时暂停；回到已授权目标并取得有效观察可恢复。同一授权外的新目标需用户修改范围。等待不暗中恢复过期/停止许可；截断观察不能证明元素不存在或页面稳定，返回结果数限制也不能掩盖其他匹配节点的变化。

### 图片交给模型处理的确认

系统无障碍许可、Mobile Use 操作范围、截图调用的工具授权与网络图片确认是不同对象。`WorkspaceToolImagePublisher` 先登记本会话/Turn 的截图，`ToolImagePreparer` 产生可选的规范化视觉来源；工具返回的视觉来源不等于图片已经发送成功。

Mobile Use 采集时核验会话插件选择、有效操作范围与显式截图共享选择。无障碍后端须在请求 Android 窗口或整屏截图前检查 `shareScreens`；关闭时不调用平台截图 API，不产生截图。共享覆盖本会话当前及以后用户选择的模型，界面显示接收 Provider、模型及服务 origin。未选模型也可配置插件；锁屏或服务断开暂停物理执行，保留用户配置。

成功的原生 `mobile_screen(view=image)` 或连续截图直接结果通过原调用的 TOOL 消息及附件绑定回填。请求投影与 `BoundImageAccess` 读取字节时核对活动原会话、原 Turn、实际接收方、模型视觉能力和内容完整性，无需再查截图来源记录或原采集范围。采集后停用插件或更改范围约束后续采集；停止任务则阻止后续请求。

`view_image` 重读截图仍需匹配可信内容来源及有效原范围，最终读取时复核继承资格。普通附件、浏览器图片和其他文件图像沿用既有披露规则。`ProviderTransport.OnDeviceLocal` 无需网络外发确认；HTTP/HTTPS 的自建、LAN 或 loopback Provider 均按网络传输处理。会话工具权限始终独立：FULL_ACCESS 不加额外逐动作卡，APPROVAL_REQUIRED/READ_ONLY/CUSTOM 保留用户设置。

### 5.4 验证与设备边界

授权从 HXA-244 演进至全局配置与独立会话选择；后续后台屏、ADB helper 和语义/坐标边界的实现与限定验收分别追溯权限 ADR 的日期记录，不继承早期模拟器通过结论。界面后台运行不等于绕过锁屏；ACTION_SCREEN_OFF 或 Keyguard 锁定只终止物理运行态，保存授权不变，不自动输入解锁密码。真实 UI、OEM、无障碍窗口截图和手势兼容性需要单独设备验收。

API 来源：[AccessibilityService](https://developer.android.com/reference/android/accessibilityservice/AccessibilityService)、[应用 ID 规则](https://developer.android.com/build/configure-app-module)。关于设备就绪的历史研究见 [Mobile Use 设备就绪与可靠性](../research/topics/mobile-use-device-readiness-and-reliability-2026-09-29.md)，不把旧限制作为当前契约。

## 6. Root 能力

### 6.1 技术选型

采用 [topjohnwu/libsu](https://github.com/topjohnwu/libsu) `core` + `service`，基线 `6.0.0`。它提供 Root Shell 和基于 Binder 的 RootService。不要自行解析不同 Root 管理器协议，也不要把 `su` 字符串散落在业务代码中。

libsu 通过 JitPack 获取；当前生产依赖已由 HXA-094 按 [ADR-RUNTIME-004](../adr/runtime/004-root-service.md) 验收为 `core` + `service` 6.0.0，仅允许 `com.github.topjohnwu.libsu` 的 exclusive content，并纳入固定版本、checksum/dependency verification 与许可证闭包。后续若改变 libsu 版本、仓库来源或 Root 依赖方案，必须重新做供应链/设备边界评审，不能把替代源作为隐式 fallback。

### 6.2 产品流程

1. 默认不触发 Root 弹窗。
2. 用户进入“高级能力 → Root”，查看用途和禁止事项。
3. 用户点击“请求 Root”；此时才创建 Root Shell，让 Root 管理器展示授权界面。
4. Helix 显示 `Unavailable / Denied / Granted / Lost`，不使用“检测到 su”冒充已授权。
5. Root session 默认 10 分钟无操作失效；用户可立即断开。

### 6.3 工具分层

优先提供高层、参数化工具：

| Tool | 操作类型 | 说明 |
| --- | --- | --- |
| `root_status` | READ_ONLY | 当前真实授权和 RootService 状态 |
| `root_file_read` | READ_ONLY + Root 能力 | 用户选择的 RootScope 路径 |
| `root.file.copy` | 特权文件修改（规划） | Root 与普通存储间复制，显示方向和 hash |
| `root_package_info` | READ_ONLY + Root 能力 | 只读包/UID/路径信息 |
| `root_process_list` | READ_ONLY + Root 能力 | 有界进程快照 |
| `root_log_read` | READ_ONLY + Root 能力 | 有界、脱敏、仅用户主动请求 |
| `root.exec` | 特权执行（规划） | 仅开发者控制台；默认不提供给 Agent 自动选择 |

禁止内置或自动执行：关闭 SELinux、修改 boot/vendor/system 分区、刷写镜像、安装 Root 模块、提取其他 App 凭据、绕过锁屏、隐藏 Helix、修改金融/认证 App、静默安装 APK、静默授权自身权限。

RootService 是更高权限的执行域，不是更强沙箱。它不得持有 Provider API Key；请求只包含已审批的结构化参数，结果有大小限制和脱敏。

## 7. Android 基础工具分组

下面保留初始能力分组示例，不是完整工具目录或当前排期。准确名称、schema 和可用集合来自当前 ToolRegistry/插件注册；后续浏览器、手机操作与系统工具增量见各主题 ADR：

```text
P0 核心：time_now, read, write, edit, glob, grep, files_stat,
         files_mkdir, code_javascript_run

P1 文件：files_copy/move/delete/archive/extract

P1 浏览器：browser_open/navigate/history/reload/snapshot/find,
           browser_click/type/scroll/screenshot/download

P1 系统：device_open_url/open_settings, device_clipboard_read/clipboard_write,
         device_notifications_query, device_prepare_calendar_event/create_calendar_event,
         device_share/open_file, hilex_open_page/permission_status/request_permission,
         hilex_create_reminder/list_reminders/cancel_reminder

P1 网络：http_fetch

P1 开发者：bash

P2 高权限：ui.*, root.*
```

工具是否可见取决于 Capability、当前 Agent Mode、用户设置和执行目标。把不可用工具从模型工具表中移除，比让模型反复调用后报错更可靠；但会话审计仍记录能力为何不可用。

## 8. 历史实施顺序与当前验收边界

以下为初始设计顺序，已交付能力不重做，也不从列表推导 root.exec 等候选已获实施授权；当前任务来自用户请求及对应 HXA。

1. 先实现 Capability Center 和 scope 类型。
2. 扩展文件管理 UI 与 `read/write/edit`，再申请 All files access。
3. 实现无 Agent 控制的最小浏览器，再开放 snapshot，最后开放 click/type。
4. Accessibility 先做人工调试页和固定测试 App，再接入 Tool Registry。
5. Root 先做 status/RootService spike，再做只读高层工具；`root.exec` 最后且默认隐藏。

每类能力必须在无权限、拒绝、撤销、进程重启、目标变化和输出超限条件下返回稳定错误。构建成功或一次演示不构成验收。

### 8.1 未排期的自动化兼容候选

这些候选只说明 Android 上存在可研究的实现路径；没有当前 HXA、代码或发布承诺：

| 候选 | Android 实现路径 | 必须保留的边界 |
| --- | --- | --- |
| Tasker | 实现官方 Android automation plugin 的 action/event/state；允许 Tasker 调用 Helix 动作，或 Helix 触发用户命名 Task | 首阶段不导入完整 profile；插件输入仍经 schema/Policy/Approval，Tasker 不是授权主体 |
| Auto.js/AutoJs6 | 独立 Runtime 应用/UID 提供特定版本的 JavaScript/Android API、Accessibility、屏幕捕获和可选 Root 适配，经 signature-protected IPC 返回有界结果 | 任意来源脚本可导入和诊断，但执行兼容按版本/API/权限/模块矩阵声明；不在主进程或 QuickJS 暴露 Java bridge，不复制许可证不兼容源码 |
| Root / Shizuku（已实现路径对照） | Pro 宿主显式授权，Mobile Use 按各操作实际就绪能力选择；不统一依赖 Helix 无障碍服务 | 原会话范围、显示/窗口、调用取消和执行限制仍有效；封闭特权协议，不开放模型 shell 参数；断连/结果不确定不重放 |
| 无线 ADB | Android 11+ 由用户启用无线调试并通过配对码/二维码建立连接；本机 client 需要单独评估 native 依赖、密钥和前台生命周期 | 不自动打开开发者选项、不静默配对；按 Android 版本/OEM 实测，用户可撤销，配对不等于全局 Full Access |

“兼容任意 Tasker/Auto.js 脚本”只能作为长期方向。可验收合同必须拆为导入、解析、API、权限、执行和行为六层；某脚本可导入不代表它能在当前 Runtime、ROM 与目标 App 上正确执行。授权边界遵循 [ADR-PERMISSIONS-003](../adr/permissions/003-dispatch-and-audit.md)。

## 9. 主要官方依据

- [AndroidX WebKit](https://developer.android.com/jetpack/androidx/releases/webkit)
- [Android WebView 指南](https://developer.android.com/develop/ui/views/layout/webapps/webview)
- [管理所有文件](https://developer.android.com/training/data-storage/manage-all-files)
- [Accessibility Service 指南](https://developer.android.com/guide/topics/ui/accessibility/service)
- [Android Debug Bridge 与无线调试](https://developer.android.com/tools/adb)
- [Tasker 插件开发](https://tasker.joaoapps.com/plugins.html)
- [Shizuku 简介](https://shizuku.rikka.app/introduction/)
- [AutoJs6 项目说明](https://github.com/SuperMonster003/AutoJs6/blob/master/.readme/README-en.md)
- [Google Play：All files access](https://support.google.com/googleplay/android-developer/answer/10467955)
- [Google Play：AccessibilityService API](https://support.google.com/googleplay/android-developer/answer/10964491)
- [Google Play：Device and Network Abuse](https://support.google.com/googleplay/android-developer/answer/16559646)

## 可选后台显示（2026-11-01）

Mobile Use 的显示设置允许选择主屏或后台屏，及是否允许迁移主屏正在使用的同一 App；保存设置不授予 Root、Shizuku 或 Android 权限。后台模式复用已连接 Root 服务（UID0）或已授权 Shizuku UserService（UID2000），并固定原显示后端。配对与连接由 Shizuku 管理，Helix 不自行开启无线调试或创建信任，不新增第二套工具/Agent 循环。选中后台模式而连接不可用时明确失败，主屏能力保持原实现。

`ShellBackgroundDisplay` 创建 own-content VirtualDisplay，输出到 ImageReader，最多约 10 fps 消费最新帧。应用内和悬浮窗预览读取成功后按 100 ms 周期取下一帧，计入本次读取耗时；没有画面时按 250 ms 退避。`ShizukuHierarchy` 按 windowsOnAllDisplays 精确取对应显示的 root，节点动作仍走现有 PrivilegedSemanticEngine。应用启动固定 `am start --display`，触摸/返回事件明确设置 displayId；不向后台屏派发无法绑定显示的系统动作。Home 的系统策略会关闭全局系统窗口，因此后台模式不发布 Home 能力，主屏仍支持。`mobile_screen(view=summary)` 反馈 displayId、executionDisplay、独立焦点事实；帧内部绑定随机 displaySession，防止 displayId 回收误用。截图仍经过原分享授权、大小预算及视觉产物发布，指定 App 范围不允许无条件曝光其他覆盖窗口。

API31 起提供本后端；API34+ 请求独立焦点及禁止抢主焦点，以实际 Display flags 核验，非 trusted/OEM/旧系统可能共享焦点。无 ALWAYS_UNLOCKED 标志，锁屏时不继续 GUI。后台屏是原 App 的显示位置，不是账号/数据隔离；移入主屏正在使用的 App 需用户选项，正常释放显示按 Android 任务迁移行为保留 task，并有界恢复原主屏焦点；异常 helper 死亡与宿主死亡的资源恢复不同，具体见权限 ADR，不保证所有 OEM 或 Activity 内存状态保留。应用若自行跳主屏，后台观察不追随，用户可选择主屏继续。

显示资源归属原会话/授权，同一有效授权下跨 Turn 复用，单轮完成或取消不回收；授权变化、会话删除、锁屏、Binder/服务死亡后回收；每次执行仍绑定自己的原 Turn、取消与 deadline，原动作退出前不回收仍在执行的物理资源。进程重启不恢复旧 token 或重放未知效果。参考 [Mika 固定源码](../research/topics/mobile-use-device-readiness-and-reliability-2026-09-29.md#mika-automation-review-2026-11-01)，独立实现，无参考代码/二进制复制。平台事实见 [UiAutomation](https://developer.android.com/reference/android/app/UiAutomation)、[DisplayManager](https://developer.android.com/reference/android/hardware/display/DisplayManager)、[AOSP Display flags](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/core/java/android/view/Display.java)、[Home 系统策略](https://github.com/aosp-mirror/platform_frameworks_base/blob/main/services/core/java/com/android/server/policy/PhoneWindowManager.java)。本节是当前实现说明，实际验收范围由本轮收据区分，不能把编译或合成样例当所有 OEM、模型与账号成功率证明。

会话实时状态来自同一显示池创建/释放点及实际 UserService Binder 死亡事件，不轮询截图。创建与释放报告通过原宿主 owner Binder 返回，检查 shell/root 调用 UID、固定消息形状和原路由代际；宿主仅向原会话/Turn 发布显示事实，最近目标另校验原授权与当前应用范围，不发布 route key、displaySession 或授权 proof。释放完成、连接丢失和释放未确认分别表达，旧路由的迟到释放不能覆盖新路由。该进程内 UI 投影不取代 Room 执行事实、不持久恢复为 live；历史 `mobile_screen` 窗口观察继续单独标识。

### 人工接管与重新交回

在会话运行区或 Mobile Use 浮窗选择接管，会停止原 Turn；Goal 仍沿用暂停与管理入口。等待原操作结算后，可以填写已处理内容，再选择“处理好了，交回继续”“我已全部完成”或“取消后续”。交回通过原会话准入创建新 Turn、使用当前授权并重新观察；旧按钮不能恢复旧 driver、节点或截图凭据。完成与取消是分别记录的人工决策，不会偷偷调用模型或继续操作。

后台屏释放不等于将目标应用移到主屏。需要手动处理时，在主屏自行打开目标应用；再次交回仍遵循用户当前的主屏/后台屏选择，同应用主屏占用时必须明确选择主屏执行或允许移动，不能把移动失败当成交还成功。停止后不额外展示事实摘要；实际错误、未知效果和恢复操作仍按原持久状态显示。人工交接明确继续时，内部上下文区分工具效果已验证、仅有结果记录、效果未知及明确未启动；产物登记不代表文件仍可用，打开时仍检查真实文件和哈希。未知效果应先观察，停止不是回滚。控制与持久事实契约见 [Turn 协调 ADR](../adr/agent/001-turn-coordination.md)。

2026-11-06 更新：任务屏能力支持与当前目标可用性分开；无应用为 `TARGET_UNAVAILABLE`，不清零已配置支持能力。全手机且无排除项时，可通过原显示的唯一可见任务建立无语义视觉目标，未知窗口边界不伪造；限定应用范围继续拒绝无法证明的归属。Root 与 Shizuku 资源固定原后端，预览与清理走原服务；纯无障碍仍用于主屏，不提供受限应用嵌入冒充的通用任务屏。详细决定与验证边界见 [权限 ADR](../adr/permissions/001-session-authorization.md#decision-history--2026-11-06任务屏能力范围和目标状态解耦)。
