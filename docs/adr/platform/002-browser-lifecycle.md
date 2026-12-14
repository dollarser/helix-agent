# ADR-PLATFORM-002: 浏览器 View 与逻辑标签生命周期

Status: accepted
Date: 2026-09-16; revised 2026-11-04
HXA: HXA-160, HXA-276, HXA-277, HXA-279
Deciders: Project owner（2026-10-11 要求同步 Browser 插件贡献、资源与交互优化 ADR；不兼容旧版）

## Context

WebView 必须由正确的 Activity 生命周期持有，逻辑标签与页面实例不能混为一个跨 Activity 单例。

HXA-276/277/279 将 Browser 接入插件贡献，并增加标签发现、有界条件等待；这些能力必须复用现有 Activity owner、页面身份和观察链。

## Decision

### View 与逻辑标签所有权

Activity 持有 BrowserViewOwner，使用真实 Activity Context 惰性创建宿主；BrowserController 保留逻辑标签和当前 owner 的弱绑定。替换 owner 使旧绑定失效，迟到解绑不能销毁新 owner。所有旧页回调校验 owner/宿主身份。

后台切换不销毁 View；pause/resume 作用于匹配 owner，不把 onPause 当作 JS 全局暂停。JS 对话框还要求当前标签正在显示网页、页面无错误，且 WebView 已挂载到可见窗口、自身与祖先可见；仅 Activity 在前台或标签仍被选中不构成页面可见。返回原生首页、离开网页界面、切后台、导航、关闭、解绑或取消时终结已有结果一次；隐藏页后续 alert/confirm/prompt 立即取消并结束回调，不把保留网页等同于保留弹窗资格。保留平台 Autofill 能力并以真实服务 fixture 验证。

原生首页通过当前 AndroidX WebKit 的 `startUpWebView` 异步准备进程级引擎，不为预热创建空 WebView、页面或标签；只持有 Application Context，不引入实例池。初始化完成/失败分别记录，失败由用户明确重试，不循环重试或假报可用。用户在预热完成前立即导航时仍走原有导航入口，平台可能同步等待剩余初始化；预热不承诺消除全部主线程工作或固定提速。

普通离开浏览器保留同一 Activity 内的页面及标签；“浏览器首页”只显示原生导航面板，不向当前页面加载 `about:blank`，可返回原网页。“关闭标签”移除该逻辑标签与页面；菜单“关闭浏览器”说明未提交输入和进行中网页操作会结束，确认后释放全部页面，丢弃不记录历史标签及任务页，保存普通手动标签元数据并退出浏览器。关闭状态也保存，重新进入浏览器才重新打开资源入口；关闭不清历史、书签、Cookie、缓存或站点存储，也不等同于停止独立下载队列。

普通标签以私有、有界、原子替换的 version 1 会话文件保存完整地址、有限标题、桌面模式和选择；无 DOM、表单、页面历史栈、快照 token、旧 tab ID 或任务来源/权限。变更按顺序异步保存，明确关闭等待保存结果，失败仍释放页面并报告地址未保存。突然终止可能丢失尚未落盘的最新变更，不承诺原子回滚外部网页效果。初始化先读取已保存元数据再接受新标签；读取失败不静默覆盖原文件，可由明确清理历史操作重置。

进程重启以新 tab ID 恢复普通标签，先显示原生首页及可返回的标签信息；资源释放后的页面沿用明确“重新打开地址”入口，不自动重放 URL、POST、表单、工具或未知动作。Activity 替换与真实内存回收仍退休旧页面/观察身份，普通 `UI_HIDDEN` 不触发清理；处理当前系统实际提供的回收信号，不承诺内存压力通知一定到达。WebView 销毁释放页面、监听和 Activity 引用，不承诺引擎共享库、缓存或进程 RSS 立即归零。

“不记录历史（共享站点数据）”继续是现有准确语义：不记录该标签的浏览历史、不写恢复文件，明确关闭浏览器/进程终止后不恢复；与普通标签共享站点数据，不升级宣称独立 Cookie 配置或完整隐私隔离。

无宿主时非空 open 返回明确失败且不新建标签，navigate 返回稳定宿主不可用原因；历史/重载缺少真实页面时不假报执行成功。空标签仍可独立存在。页面销毁清理 loading/history 可用性与 DOM token，保留 URL/标题供显式导航；不自动加载 URL、重放 POST、表单或工具。恢复后由原任务正常继续路径决定下一步，不自动拉起 Activity、不改变 Goal 预算或批准契约。

页面发起的导航和显式导航共用 URL 策略。允许的页面请求由 WebView 在原 frame 中继续，不能通过 `loadUrl` 重放或把 iframe 提升为主页面；被拒绝的应用协议/本地文件请求只取消该次跳转，不把仍可用的来源页面改成错误页，也不启动外部应用。若禁止地址已经进入主文档提交回调，则停止并明确失效。快照区分加载中、页面错误、宿主不可用和观察期间页面变化，不能统一误报无页面。

挂载到 Compose 的 WebView 使用明确的匹配父容器尺寸，网页百分比高度必须相对真实视口计算；原生 View 非零、DOM 可读取并不能单独证明页面内容正常绘制。现代资源错误保留平台错误码，只使当前主文档失败；子资源或过期文档错误不替换整页。

数据清理放在菜单设置，不常驻页面底部。清理前说明影响：Cookie 可能导致退出网站账号，缓存只清共享网页资源、不删除网站存储，历史清理同时关闭全部标签和未提交的网页输入。Cookie 异步删除后再刷盘；界面不能在回调前宣布完成。浏览器导航保留地址、后退/前进、刷新/停止和菜单入口，触控与读屏语义独立于图形字符。

### 原生插件贡献与手动浏览（HXA-276）

`:extensions:browser` 保存宿主已知的 manifest、工具贡献和网页任务 Skill，App composition root 注入已有 BrowserToolBridge 与视觉服务；执行器复用现有工具实现，不创建独立 browser server。当前浏览器工具统一为 Browser 的 PluginOrigin（HXA-276 的 12 项及 HXA-279 的两项是历史交付基线，后续工具增量见本文件决定记录），走唯一 ToolRegistry 原子发布与同一 Dispatcher；直接删除旧 built-in 注册及内部来源假设，不保留双注册或旧批准转换。

新会话默认集合与组件就绪规则由 [ADR-CONNECTORS-003](../connectors/003-ownership-and-installation.md)定义。插件贡献不持有 Activity/WebView，也不因选择或状态查看而拉起 UI。手动浏览、书签、历史和用户导航属于浏览器功能；撤销 Agent 来源仅撤下后续准入，不能销毁用户正在浏览的标签。无 host、页面失效或视觉不可用返回真实原因；URL/origin、目标范围、generation/token 与像素披露要求保持有效。

### 资源引用与停止（HXA-277）

通用实例句柄、引用释放及错误规则归 [Plugin 资源契约](../connectors/003-ownership-and-installation.md#11-原生实例共享资源与释放hxa-277)。Browser 的注册监听和调用观察引用只拥有其生命周期内的订阅/工作；Activity 拥有 View，BrowserController 拥有逻辑标签，插件不能越权关闭其他消费者的宿主。

撤销、导航、owner 替换、页面销毁或 Stop 使相关观察/等待绑定失效，结束订阅并按原调用结算；迟到回调校验原 owner 和页面身份，不能唤醒替代实例。发出取消不释放尚未退出 executor 的引用；实际退出后仅释放一次。清理失败如实保留未释放事实，不能通过重放导航/表单恢复。

### 标签发现与有界等待（HXA-279）

首版只增加两项工具契约：

- **标签发现**：在原会话/目标 scope 和输出上限内返回准确 tab ID、允许披露的标题/URL、选中状态与页面/host 状态。只读列表不加载页面、不获取额外权限；别的上下文内容不能因共享 BrowserController 自动披露。无可操作页面与空列表按实际原因区分。
- **条件等待**：在已有只读页面观察上等待首版明确支持的页面/目标条件，绑定准确 tab、owner、页面身份及原调用 deadline；参数校验限定条件集合、等待上限与输出大小，不接受任意页面 JS。达到条件、超时、取消、页面/host 失效分别结算，页面变化不把旧 token 指向新页面；需要继续时重新观察并发起新调用。等待引用使用上节生命周期，不建第二个调度器。

首版`browser_tabs`只披露原会话调用创建的逻辑标签，或原准确BrowserTabScope；未识别scope不回退。来源标记只保存在现有不持久化逻辑标签，不是授权，也不回填手动标签或旧来源。未明确目标scope的手动/其他会话标签不进入列表。`browser_wait`在已稳定文档的有界正文与语义节点中判断子串 PRESENT/ABSENT，最多10秒并受原deadline及单调时间约束；加载中NO_PAGE，导航/host变化明确失效。正文或节点截断时不能证明 ABSENT，多匹配不提供唯一token。

标签列表只提供元数据，URL含HTML也不能作为当前页面正文的证据；读取正文使用真实snapshot。列表和快照的URL/标题按声明上限返回完整Unicode前缀并明确各自截断，不扩大schema；完整页面URL、origin、fingerprint和token身份不变，前缀不能当作完整导航目标。

匹配数量/歧义、截断、实际后端、观察过期与像素是否提供仅补执行器能够证明的字段；通用输出语义见 [ADR-TOOLS-001](../tools/001-descriptor-contract.md)。超时或未知效果不自动重放点击、发送、安装等动作，拒绝也不触发后端绕行。首版不扩展 tab close、完整 role/label locator、任意脚本 API 或通用 Observation 平台；Mobile Use 已有 `mobile_wait` 继续复用。

## Alternatives considered

- Application Context 继续使用：保留现状但缺少完整窗口功能。
- MutableContextWrapper：不足以保证旧 View 内部服务/窗口全部重新绑定。
- 独立进程/内核：扩大运行时与 IPC 成本，尚无证据可消除系统 Binder 缺陷。
- WebView 池、预创建空实例或 `configChanges` 绕过：增加页面与 Activity 生命周期复杂度，不采用；只采用官方进程级异步引擎启动接口。
- 由 Browser 插件接管 WebView 或关闭全部共享标签：混淆 Activity、手动浏览与 Agent 来源归属，采用资源句柄和准确实例引用。
- 一次引入完整 Playwright 式 API：超出当前六类验收旅程，先交付标签发现、有界等待和必要观察事实。

## Consequences

Browser 进入统一插件选择与工具治理，手动浏览继续按 Activity 生命周期运行。标签发现与等待增加真实订阅和页面失效处理，需要限定披露范围、期限与引用；缺少可用 host 时仍会失败，插件化不能替代 Android 宿主条件。

同一主题使用一份有效契约，避免并行实现各自解释权限和生命周期。代价是实现、UI、数据与恢复需要一起验证；accepted 表示决定，不代表相关任务全部完成。

## Verification

验收覆盖工具唯一来源、选择撤销、无 host、空列表与 scope 过滤、等待 deadline 与取消、导航失效、owner 替换、迟到回调、共享引用及清理失败。设备和模型对照应核对已有标签、延迟条件、旧 token、同名控件歧义、截图未披露和动作结果未知，并检查手动浏览与图像回流。

[界面用例](../../../app/src/androidTest/kotlin/com/hilex/app/ui/BrowserLifecycleUiDeviceTest.kt)覆盖原生首页、保留实际页面及未提交输入、关闭/取消、历史与 Cookie 保留、只保存普通标签、内存回收和保存失败；[进程用例](../../../app/src/androidTest/kotlin/com/hilex/app/ui/BrowserSessionRestartDeviceTest.kt)分三次进程验证普通恢复、关闭后恢复、新身份及不自动重放。回归还检查 MainActivity 后台或锁屏返回、重建、任务页面像素与旧 owner 回调。设备测试等待异步会话读取及 owner 绑定，并以系统返回键验证新弹窗取消，不把发出输入事件当作界面已处理。

页面销毁不能单独证明进程 RSS 归零。修改契约后须覆盖成功、失败、取消、边界和恢复。

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## References

- [Android：Optimize WebView startup](https://developer.android.com/develop/ui/views/layout/webapps/optimize-webview-startup)
- [Android：Manage and diagnose WebView memory](https://developer.android.com/develop/ui/views/layout/webapps/manage-webview-memory)

- [HXA-276：Browser 贡献](../../completion-records/HXA-276.md)
- [HXA-277：原生资源](../../completion-records/HXA-277.md)
- [HXA-279：标签发现与有界等待](../../completion-records/HXA-279.md)
- [插件研究与任务映射](../../research/topics/helix-plugin-architecture-optimization-2026-10-11.md#7-任务承接与验收)
- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## Decision history — 2026-10-11：Browser 贡献与交互增量

所有者要求将新增 HXA 同步为现有 ADR。本主题接受 Browser 原生贡献、Activity/View 归属与插件资源引用分离，以及首版标签发现/有界等待；直接删除旧 built-in 发布，不转换旧会话或批准。这样统一能力治理并复用真实浏览器生命周期，保持手动浏览与 Agent 来源独立。设计接受不表示工具或设备旅程已交付。

## Decision history — 2026-10-12：单一 Browser 贡献交付

按所有者授权完成 HXA-276：Browser 贡献与 Activity-owned WebView 分离，选择不创建页面或授予网站权限。

## Decision history — 2026-10-12：Browser 观察引用与宿主退休

HXA-277 保留 Activity 的 View 所有权和手动浏览；独立观察回调不互相取消，销毁时明确结算原请求，旧 owner/导航结果不更新新页面。观察注册结束不表示渲染器执行退出；插件停用不关闭手动标签。

## Decision history — 2026-10-12：有界标签发现与条件等待

Owner要求完成279。采用[Playwright Pages](https://playwright.dev/docs/pages)的上下文隔离和[Actionability](https://playwright.dev/docs/actionability)的有界观察思路，保留Android现有Activity/page身份与权限路径；不复制参考代码或引入完整locator/任意JS。原会话来源仅为逻辑资源事实；原调用的精确scope、owner/generation和取消/deadline限定披露及等待，未知动作不重放。手动标签无原会话来源时需要明确目标scope，这是首版范围限制，不能通过共享Controller自动扩权。固定合成旅程与像素编码、真实SDK失效分别验收。

实测长data URL导致原快照输出schema拒绝，按上限提供显式前缀/截断而保留完整执行身份；实测模型仅列标签结束读取任务，澄清元数据与当前正文证据。测试汇总原始及恢复全部Turn，像素自述使用明确二值答复和实际artifact事实，结果与遗留边界见279证据。

## Decision history — 2026-10-17：页面跳转拒绝不破坏来源文档

Owner 日常模拟器抖音手测暴露：应用协议跳转被正确拒绝，但旧回调把原 HTTPS 页面标成策略错误，后续快照只返回 `no_page`。按 [Android WebViewClient 官方契约](https://developer.android.com/reference/android/webkit/WebViewClient#shouldOverrideUrlLoading(android.webkit.WebView,%20android.webkit.WebResourceRequest)) 修正为同一 URL 策略决定原请求继续或取消；保留显式导航与禁止文档提交的失败边界，不增加外部应用启动或任意脚本权限。合成页面已在旧实现复现，修复和当前验证范围见 [v0.0.6 交付记录](../../evidence/development/v0.0.6-handoff-2026-10-17.md)。

## Decision history — 2026-10-17：页面视口与清理语义

HXA-306 按 Owner 实际抖音空白反馈补充可见渲染验收，修正 Compose 默认布局导致百分比高度为零；清理入口移入设置，缓存与网站存储不混淆，清理范围先说明。比较 Chrome 和同机独立 WebView 后定位宿主差异，保留 TLS、URL 策略及插件授权边界；具体结果由任务记录证明。

## Decision history — 2026-11-02：任务页面与手动标签分离

Owner 要求完成浏览器任务页面归属、恢复与返回原会话闭环。Agent 通过宿主已知 `originSessionId` 新建页面时保留当前标签选择；手动新建仍选择新标签，没有既有选择时首个任务页可成为当前页。新建未切换选择也不取消用户原页面的对话框。任务页面使用当前 Activity 窗口的真实尺寸建立独立视口，不通过选择用户标签获得截图，像素与动作仍绑定原 tab／owner／generation 和原调用授权。

任务页显示来源标签及返回原会话入口；返回事件先核对当前来源页面，过期回调不修改当前会话。这是宿主已有来源事实的导航，不授予网站权限，不把网页文本当会话身份，也不把工具结果写入当前其他会话。原调用结果继续使用既有持久执行身份回填。Activity 重建释放页面后明确提示页面状态已丢失，由用户点击重新打开地址；无自动 URL 加载、表单／POST 或未知动作重放。进程终止不新增逻辑标签持久恢复或授权继承；来源元数据仍不替代实际会话／精确目标范围检查。真实像素、保持选择、原会话回调和显式恢复分别验收，不能用状态机单测替代渲染证据。

## Decision history — 2026-11-04：首页预热、明确关闭与普通标签恢复

Owner 授权浏览器优化与模拟器验证，暂不使用真机或发布。采用项目已锁定的 WebKit 官方异步启动接口，不升级依赖、不创建预热空页。将原生首页与网页导航分开，普通退出保留实例，明确关闭才释放页面；普通手动标签地址/标题可持久恢复，但使用新身份且由用户重新打开。任务来源与不记录历史标签不持久化，继续保留活动调用的原身份、取消/未知结果和 URL 策略。此决定扩展 11-02 阶段未实现的普通标签恢复，不恢复旧页面执行、授权或未提交状态。验收按实际成功候选、合成页面/进程重启与资源释放证据结算，不外推到所有设备或网站。

同日设备复核实际复现：隐藏网页的延迟 alert 仍覆盖原生首页及其他界面，离开时已显示的确认框也未结束回调。修正为页面状态和实际 View 可见性共同限制弹窗，网页脱离窗口时取消已有结果，销毁时移除新增监听；不销毁为普通返回保留的页面。[延迟弹窗用例](../../../app/src/androidTest/kotlin/com/hilex/app/ui/BrowserDialogVisibilityDeviceTest.kt)验证隐藏页三种弹窗均完成取消、可见页三种弹窗正常交互，以及隐藏时已有结果只完成一次。


## Decision history — 2026-11-11：高频表单动作

Owner 要求补齐高频工具。在既有 Browser 贡献及授权链增加 `browser_type(mode=append)`、`browser_select`、`browser_press`、`browser_submit`，不接受任意脚本。动作使用短期 snapshot token，执行前再次校验 tab/origin/generation/fingerprint/TTL，保留敏感字段拒绝与主线程派发边界。四项均为 NON_IDEMPOTENT；页面变化后不能验证结果时返回需要复核的未知效果，禁止自动重放。

Append 只追加可编辑文本 input/textarea；select 只接受唯一、启用的单选 option 精确 value 或显示 label，二者合并命中必须唯一，缺失/重复/禁用不产生成功。Press 仅派发明确键集合的合成 keydown/keyup，不承诺原生默认动作；Enter 提交使用 submit。Submit 只对表单内启用的 submit 按钮调用原生 requestSubmit，保留浏览器约束验证及页面 preventDefault；performed 仅证明派发，不证明业务提交成功，需再观察页面/业务结果。动作异步派发队列中尚未开始的任务在超时/中断后不再启动；此改动不调整冷引擎启动时的同步 open 等待。

同轮增加 `browser_upload`：只接受单个不超过 1 MiB 的 `scope:` 文件、预读 SHA-256、精确 HTTP(S) pageUrl 和短期节点 token。Workspace 读取与远端副作用共同进入既有授权分类；读取后的实际内容 hash 必须匹配请求。派发前重新提取 DOM 由宿主复验指纹，并用随机的一次性 document→节点标记防止同 URL 导航或节点重排后重定向数据。标记不携带字节或宿主权限，最多保留十秒。文件作为有界不可变副本进入固定脚本，不开放裸路径、任意 content URI 或永久特权桥。input/change 可能立即外发，因此授权覆盖接收页面和文件；attached 仅代表赋给字段及事件派发，不代表服务器接收，未知结果不得自动重放。

验证区分 host、真实 WebView 合成页面和外部网站。合成页面覆盖动作、上传来源、页面反例及未知效果；真实账号业务需要独立验收。

### Decision history — 2026-11-11：现有浏览器搜索导航

`browser_search` 是 Browser 插件的具名导航工具，从 query 和有效 engine 生成固定 HTTPS 搜索地址，复用会话所属 tab 与当前 URL policy；不是结构化 API。导航拒绝或目标不匹配不能报告 started；仅实际接受导航返回 started，页面结果由后续 snapshot/wait 证据决定。引擎与浏览器设置共用 Google、Bing、百度、DuckDuckGo，不绕过验证码、登录或外站拒绝。

搜索开页将取消/截止时间检查传至主线程执行点。同步主线程 hop 超时或中断移除尚未执行的 Runnable；已开始的物理操作不能假称撤销，返回 unknown 并要求检查，不自动重放。共享 onMain 的这项排队取消修正沿用 Browser 原有 controller/host 归属，不引入另一执行域。原生 DeepSeek/Tavily 搜索则见工具契约 ADR，费用与凭据不由 Browser 导航默许。

## Decision history — 2026-11-11：有界正文观察

真实搜索回归中，只有交互节点的快照不能提供 IANA 普通段落证据。`browser_snapshot` 增加独立 `text` / `textTruncated`：读取当前可见 light DOM 文本，不读取表单值、可编辑内容、隐藏子树或脚本/样式；不跨 iframe/shadow root。字符上限 12000、独立遍历上限 20000，任一预算提前结束明确标记正文不完整。正文仍为不可信外部数据，不授予后续执行权限。

工具结果构造时正文位于 nodes 前，但持久结果规范化会重排 JSON 字段，大快照仍可能需要分页读取正文。`browser_find` 在最近快照中定位节点。`browser_wait` 也检查同次观察的正文，普通段落命中不会生成节点引用。正文遍历不改变动作节点顺序或索引，正文内容不进入动作树 fingerprint，不扩大动作令牌权限。主机重新校验正文类型/长度与截断字段。独立正文预算不代表节点预算截断，两个标记分别保留。

正文可见性按 light DOM / CSS 布局判断，不等同像素可见：`visibility:hidden` 不剪断可由子节点恢复 `visibility:visible` 的遍历；文本节点依据其父元素的计算 visibility 判断。正文不保证排除视口外、被遮挡、overflow 或 clip-path 完全裁切的文本。`textTruncated=false` 只表示未触及正文提取预算，不证明完整像素可见范围、frame 或 shadow 内容覆盖。

## Decision history — 2026-11-12：按用途选择快照正文视图

`browser_snapshot` 增加可选 `view=full|text`，默认 full 保留既有动作节点与 token；text 使用同一次宿主观察但不序列化 nodes，返回显式 view，并保留 URL/title、截断、origin、navigationGeneration、fingerprint、observedAtMillis、正文和实际观测 nodeCount。节点未返回不等于页面无节点。text 另返回同次观察的紧凑 links（text、href、原 token、hrefMayBeTruncated），最多 40 条且整个数组不超过 12 KiB UTF-8，只保留完整条目；树截断或条目省略以 linksTruncated 表达。原 href 提取在 200 UTF-16 单元处有界，达到该长度保守标记可能截断；href 只作展示，不能从缩略面包屑推断导航地址。浏览器点击使用原 link token，未返回的链接可用 browser_find 查找；其他交互仍可请求 full。所有动作保持原身份、有效期、schema 发现与权限链。文本提取的 12000 字符及遍历边界不变，节点/正文截断分别表达。两种视图都刷新观察，不将正文视图冒充保存结果的静态读取。

此选择针对真实长快照分页的共同成本，不按查询或网站裁剪。参考 [Playwright MCP](https://github.com/microsoft/playwright-mcp) 的定向查找与不同快照输出选择，以及 [Anthropic 上下文工程](https://www.anthropic.com/research/effective-context-engineering-for-ai-agents) 的按需读取原则；保留完整动作观察而非全局删除节点。实际效率与功能验证记入 HXA-290，不由实现本身推定。


### 2026-11-16: 合并文本输入动作

`browser_type` 统一文本输入，`mode=replace`（缺省）替换，`mode=append` 追加；不再单独发布追加工具。
两种模式共享字段目标、token、敏感字段拒绝及 EXTERNAL_ACTION/NON_IDEMPOTENT 边界，保留各自已有执行路径。
`browser_press` 仅派发按键事件，`browser_submit` 执行原生表单校验和提交，不能互相替代；
`browser_open` 新建标签、`browser_navigate` 改变已有标签，保留明确不同的目标/生命周期语义。
截图、结构快照与内容查找返回不同观察形式，不合并成含混的万能动作。

## Decision history — 2026-11-22：最近关闭的标签页

标签管理最多保留最近八个普通手动网页的地址和显示名称，仅在当前控制器内存保留。用户选择恢复时按当前导航规则打开新标签，经容量和页面宿主检查后重新加载地址。任务页、不记录历史的标签和非 HTTP(S) 页面不进入列表。关闭浏览器、清除历史或进程终止会清空列表。恢复使用新的标签身份，不恢复网页表单、后退栈和任务授权。

## Decision history — 2026-11-22：手动下载重试

下载失败的条目可在下载面板重试。每次重试都由用户重新选择 SAF 保存位置，取消选择时保留原失败状态。同一条目只允许一个保存尝试，重试从头下载并继续执行 URL 校验和大小限制。策略拒绝的条目仍只能关闭。

## Decision history — 2026-11-25：浏览器动作使用宿主签发的短节点引用

真实模型在两轮表单操作中八次传回与观察结果不符的长 token。`browser_snapshot` 和 `browser_find` 现在返回同一观察内的短引用。动作只在指定标签的当前宿主快照中精确匹配引用，不从调用参数解码节点索引，不纠错或猜测相近目标。新快照替换旧快照后，即使 DOM 内容未变，旧引用也不能用于动作。来源、导航代次、指纹、有效期、敏感字段及上传前的文件与实时 DOM 校验仍分别生效；引用不是授权。

## Decision history — 2026-11-26：标签历史前进与后退共用入口

`browser_history(tabId, direction)` 接受必填的 `back` 或 `forward`，一次沿该标签的历史移动一步。两个方向原本都按 `LOCAL_MUTATION` 执行，由同一个 WebView 历史桥接函数等待导航并读取 URL、origin 和前进/后退标志。历史和刷新回执分别用 `urlTruncated`、`originTruncated` 标记超长字段。标记为真时该字段仅供展示，不能用作完整地址或来源身份。没有可用历史时返回 `no-change` 与原因；未知标签返回无副作用失败；等待超时保留超时结果。合并后模型只需发现一个工具，仍须明确选择方向。`browser_reload` 与 `browser_navigate` 受 `NETWORK` 分类约束；`browser_open` 创建新的标签。它们保留各自的入口和回执。

Chrome DevTools MCP 将前进、后退列为 `navigate_page` 的类型，还允许加载 URL 和刷新。Playwright MCP 单列 `browser_navigate_back`，其页面观察和点击也分别公开。Helix 仅合并授权分类和结果相同的两个方向。页面查找返回观察中的目标引用，点击则消费引用并重新校验目标；保留两步允许模型在出现多项匹配时读证据并选择。[Chrome DevTools MCP 工具参考](https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/8c43179464d368a6a3c7f8ce2ee024e1e736b795/docs/tool-reference.md#navigate_page) · [Playwright MCP 工具参考](https://github.com/microsoft/playwright-mcp/blob/2337aff0213d28db41d3e3daf48cee19b3d0bd82/README.md#tools)

## Decision history — 2026-11-26：搜索引擎绑定与导航回执

[Chrome `chrome.search.query`](https://developer.chrome.com/docs/extensions/reference/api/search#method-query) 使用默认搜索提供方；[Firefox `browser.search.search`](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/API/search/search) 省略 engine 使用默认引擎，显式名称不存在则报错。这是扩展 API 行为，不是 Android WebView 提供的系统偏好。Helix 用自己的持久化浏览器设置：`browser_search(query)` 读取保存的引擎（未配置为 Google；不可读或无效的引擎配置则拒绝，不转发查询）；显式 `engine` 只覆盖本次，不改设置，不把未知值或 null 当成省略。工具与地址栏共用四种引擎及编码规则，但工具始终搜索，即使 query 看起来像 URL。有效引擎在持久化调用参数、审批展示和哈希之前固定；之后更改设置不改变本次发送目标，回执报告实际 engine 和导航 URL，不证明外站已加载。

open、navigate、snapshot 与历史/刷新共用有界展示字段的截断标记；前缀不能作来源身份，WebView 与节点令牌仍绑定原始 origin。参考 [Chrome DevTools MCP 页面工具](https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/main/src/tools/pages.ts) 与 [URL.origin](https://developer.mozilla.org/en-US/docs/Web/API/URL/origin)。

## Decision history — 2026-11-26：导航输入与回执展示分别限长

`browser_open` 和 `browser_navigate` 接受最长 65,536 个 Unicode 码点的 URL。schema 与执行器按同一单位检查，超限在调用浏览器前拒绝；预算内的完整目标交给原有 URL 策略和 WebView。回执仍按 2,048 个 UTF-16 单元展示 URL 前缀，必要时缩短以保留完整代理对，并标记 `urlTruncated`。长查询、签名链接和编码后的重定向目标因此可以超过旧的 2,048 上限。服务器、代理或 WebView 仍可能拒绝某个目标，取得页面内容须再次观察。

Chrome DevTools MCP 的 `new_page` 和 `navigate_page` URL 字符串 schema 未声明长度上限，Playwright MCP 的导航参数也只公开字符串。RFC 9110 §4.1 建议至少支持 8,000 字节的 URI；Chromium 文档分别列出处理与展示限制，Chrome 的处理上限为 2 MB。Helix 的 65,536 码点是移动 Agent 本地预算，用于限制可能被复制、持久化并进入审批记录的单个目标，未编码的字符串最多占 256 KiB UTF-8；它不是 WebView 或 HTTP 的通用极限。未采集真实链接长度分布，不据此估算任务成功率。[DevTools MCP 源码](https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/8c43179464d368a6a3c7f8ce2ee024e1e736b795/src/tools/pages.ts) · [Playwright MCP 接口](https://github.com/microsoft/playwright-mcp/blob/2337aff0213d28db41d3e3daf48cee19b3d0bd82/README.md#tools) · [RFC 9110 §4.1](https://www.rfc-editor.org/rfc/rfc9110#section-4.1) · [Chromium URL 指南](https://chromium.googlesource.com/chromium/src/+/main/docs/security/url_display_guidelines/url_display_guidelines.md)

## Decision history — 2026-12-10：首页搜索与顶栏分别编辑

首页搜索框和顶栏地址栏各自保留未提交的文字。在两框间切换焦点、输入或清空一框时，另一框保留原文。书签和历史建议使用当前焦点框的草稿。两个入口均提交各自的文字到既有搜索和导航流程，打开网页后顶栏显示该页地址。Chrome Android 的新标签页会将首页搜索交给地址栏；Helix 支持直接在首页输入，因此分别保存两处可见输入框的草稿。[Chromium 新标签页](https://github.com/chromium/chromium/blob/main/chrome/android/java/src/org/chromium/chrome/browser/ntp/NewTabPage.java)

[浏览器输入设备回归](../../../app/src/androidTest/kotlin/com/hilex/app/ui/BrowserSearchInputUiDeviceTest.kt)覆盖两框保留不同草稿、焦点切换时重新匹配书签建议，以及提交首页草稿后实际导航到对应搜索地址。

## Decision history — 2026-12-14：等待页面正文与节点

普通段落状态可从快照正文读到，仅在节点中等待会漏掉它，也会过早确认它已消失。[Playwright 的查找](https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/backend/find.ts)检索可访问性快照，[等待](https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/backend/wait.ts)使用页面文本定位器。[Chrome DevTools MCP](https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/df9c2410fd016eb67514afb07f5b2d8c548b6cc7/src/tools/snapshot.ts#L62-L97)也支持等待可访问名称或 DOM 文本，默认可匹配隐藏文本。

Hilex 复用 WebView 每次快照已有的正文可见性规则、预算和节点范围。`PRESENT` 任一部分命中即可，`ABSENT` 要求两部分均完整且均未命中。保持大小写不敏感的字面子串、原标签身份、导航失效、取消和等待期限。满足时 `textMatched`、`textTruncated` 表达正文事实，`matchCount`、`ambiguous`、`truncated` 只描述节点。仅正文命中时节点数为零，只有唯一且未截断的有效匹配节点才可提供动作引用。正文观察不证明像素可见，也不授予后续动作权限。

## Decision history — 2026-12-14：点击派发与导航结果

[Playwright](https://playwright.dev/docs/api/class-locator#locator-click) 默认等待点击引发的导航成功或失败。[Puppeteer](https://pptr.dev/api/puppeteer.page.click) 在元素被点击后返回，建议并行等待导航以免错过事件。[Android WebView](https://developer.android.com/reference/android/webkit/WebView#evaluateJavascript(java.lang.String,%20android.webkit.ValueCallback)) 异步返回脚本执行结果，加载状态可能先于点击回调变化。Hilex 沿用动作派发与后续页面观察分开的契约，避免正常跳转丢失有效回执，也避免把加载开始当作目的页已到达。

`browser_click` 派发前仍要求页面就绪、原节点令牌与实时目标一致。回调仍归属原视图、宿主、标签和导航代次，且页面正在加载时，仅接受原点击脚本版本、节点索引、标签、角色及字段完整且通过敏感字段复核的 `performed` 回执。它只能证明点击已派发。模型须重新观察页面才能判断导航及业务结果。回调丢失、归属变化、页面代次已更换或加载期间回执无法核实时保留未知结果，禁止自动重放。输入、提交、上传及其他脚本不使用此例外。

## Decision history — 2026-12-14：单窗口链接路由

[Browser Use 的点击实现](https://github.com/browser-use/browser-use/blob/a102128317f8051c49d2a55ced556a95700176c3/browser_use/browser/watchdogs/default_action_watchdog.py#L740) 在点击可能创建窗口后恢复原页面上下文。[agent-browser](https://github.com/vercel-labs/agent-browser/blob/d0f06133e8e30f699c6ac7d435e4dd04c899beea/cli/src/native/actions.rs) 将显式新标签打开作为单独的链接操作。Hilex 保持点击绑定原页面，需要独立标签时仍由模型调用 `browser_open`。

在原标签内处理普通 `_blank` 链接是对 [Android 单窗口模式](https://developer.android.com/reference/android/webkit/WebSettings#setSupportMultipleWindows(boolean)) 的本地适配。程序化点击没有用户激活，WebView 可能忽略新窗口请求。保持[自动弹窗限制和原导航策略](https://developer.android.com/develop/ui/views/layout/webapps/webview#ManageWindows)，仅对已选 HTML 锚点的 HTTP(S) 和 `about:blank` 目标，在一次点击期间将显式或继承的 `_blank` 临时定位至当前窗口。下载、命名窗口和脚本自行开窗不做此转换。路由选择参与节点指纹和动作复核，焦点变化后再次检查。点击后恢复临时属性，保留事件处理器另行选择的目标。由浏览器处理取消、相对地址、重定向和历史，不从快照的有限长度地址补发导航。`performed` 仍只证明派发。
