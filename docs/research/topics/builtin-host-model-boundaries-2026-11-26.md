# 随包能力中的宿主与模型职责（2026-11-26）

审查基线为本次修改前的 dev 工作树。Standard 随包 2 个插件、11 个技能，固定工具注册名 100 个（宿主 78、插件 22）。Developer 随包 4 个插件、13 个技能，固定注册名 133 个（宿主 91、插件 42）。这是源码装配清单。每个请求还受用户配置、会话选择、权限、模式和发现工作集约束。端点动态生成的 MCP、Connector、A2A 工具另外计算。未以这次静态审查推断设备通过率或模型成功率。

## 插件和技能

|插件（技能）|渠道及工具（同组共用前缀）|模型判断|宿主执行|
|---|---|---|---|
|Documents（document-reading）|两渠道，documents_: inspect/read/view|选文档、页、块、图像，判断覆盖和引用|固定文档引用和版本、解析和返回图像|
|Browser（browser）|两渠道，browser_: tabs/wait/open/search/navigate/back/forward/reload/snapshot/find/click/type/upload/scroll/screenshot/download/select/press/submit|选页和目标，区分输入、提交、上传，验证页面|维护会话标签页、解析节点、执行 WebView 操作|
|Mobile Use（android-ui-task）|Developer，ui_: snapshot/find/click/click_match/long_click/set_text/ime_enter/set_progress/scroll/back/home/wait/device/apps/launch/system/gesture/screenshot/workflow_lookup/workflow_save|在当前节点或实际图像选目标，处理屏幕交还与效果未知|授权屏幕绑定、图帧坐标映射、手势执行及取消|
|Chat Reply（chat-reply）|Developer，无自有工具|理解消息、给草稿，按要求填入并核验|读写界面借用已授权的 Mobile Use|

[浏览器绑定](../../../tools/browser/src/main/kotlin/com/helix/tools/browser/BrowserTools.kt) · [应用装配](../../../app/src/main/kotlin/com/helix/app/DefaultAppContainer.kt) · [Developer 注册](../../../app/src/developer/kotlin/com/helix/app/automation/AutomationModule.kt)

九个独立技能均随两渠道提供。[生成入口](../../../extensions/skills/src/main/kotlin/com/helix/extensions/skills/BuiltInSkills.kt)

|技能|模型判断|宿主执行|
|---|---|---|
|mcp-installer|选来源、确认预览、解释安装与连接状态|解析包、精确安装、匹配已装身份、保护凭据|
|skill-installer|选版本与目录，确定安装或启用范围|快照、安装与启用回执|
|skill-creator|编写、验证技能方法与验收条件|保存草案、验证格式及安装|
|helix-docs|选语言、主题和依据|供应当前版本、渠道、章节|
|organize-files-preview|提出分组、移动建议与冲突|有界枚举和读取|
|web-research|选来源、核实时效与论据|按用户配置搜索、取正文或操作页面|
|data-transform|定义转换规则及结果检查|隔离执行、限制资源、返回结果|
|repo-inspection|追踪源码证据|限定范围列举、搜索、读取|
|notification-digest|确定应用与时间窗，汇总当前仍活跃的通知|核实访问状态，过滤快照|

## 宿主注册工具

|工具家族与注册名|模型必须选择或理解|宿主负责|
|---|---|---|
|read, write, edit, glob, grep, files_stat, files_mkdir, files_copy, files_move, files_delete, files_archive, files_extract, view_image|资源与目标、改动内容、覆盖与操作效果|请求目录绑定、范围、版本与写入校验|
|session_create, session_queue, session_steer, session_status, session_history, session_search, session_read, session_rename, session_list, session_archive, session_restore|目标会话、操作与消息，区分排队和完成|会话身份、授权和状态持久化|
|memory_list, memory_search, memory_read, memory_write, memory_edit, memory_delete, knowledge_search, knowledge_read|事实内容、检索目标与范围|持久化、来源与访问检查|
|goal_create, goal_get, goal_update, goal_report, plan_submit, todo_write|用户目标、完成标准、检查结果|生命周期、原子修订更新与持久化|
|skills_list, skills_read, skills_read_resource, skills_scripts, skills_enable, skills_disable, skills_remove, skills_preview, skills_install, plugins_preview, plugins_install|来源、选中对象、作用域和预览差异|版本快照、安装验证及配置|
|device_open_page, device_permission_status, device_request_permission, device_open_url, device_open_settings, device_clipboard_read, device_clipboard_write, device_share_text, device_create_note, device_share_files, device_open_file|检查或请求、交接对象及实际效果|系统 grant、Intent 和原生输入|
|device_notifications_query, device_prepare_calendar_event, device_create_calendar_event, device_create_reminder, device_list_reminders, device_cancel_reminder|通知范围、时间、内容，预填或创建|过滤、调度、实际回执|
|http_fetch, web_search, web_fetch|搜索来源、获取正文或原始响应|服务和凭据、原生搜索准入|
|provider_setup, settings_inspect, settings_apply, time_now, ask_user, code_javascript_run|哪个服务、改动、问题或代码，以及外部效果|系统导航、安全输入、隔离执行|
|tools_search, tools_read_result|缺失能力、限定服务或原始结果|排序、工作集、身份与结果读取|
|Developer: root_status, root_file_read, root_package_info, root_process_list, root_log_read|诊断目标及证据范围|受限读取、授权及审计|
|Developer: bash, skills_run, code_linux_job_start, code_linux_job_status, code_linux_job_cancel, code_linux_job_collect, jobs_await, code_linux_job_read_log|命令、原位或快照、前后台、任务与流|执行器、取消、版本绑定和产物归属|

## 修改前的审查发现与判据

1. document-reading 把结果里的 sourceSha256 写成后续调用所需输入。read/view 应按 documentRef 定位；引用与版本证据随结果提供。
2. mcp-installer 的未知结果恢复应给出实际只读入口：重新预览原路径、比较原 hash、检查 installedId。不能因缺确认重装。
3. Developer 实时日志续页允许省略哈希，导致不同版本可能拼接。绑定原对象、流、版本和位置，变化后让模型选择是否重读。
4. 文件编辑和 Goal 更新要求抄写版本。先验证读取与后续修改的可靠绑定，保留并发冲突检测、选中原对象、大文件与 Android 文档来源的 I/O 边界。执行时取最新值会绕过陈旧检查。
5. 普通 Browser 阅读和帮助查询存在无条件多读一层参考的路径。保留页面证据、图像回填、截断与适用版本，按需读取详细参考。
6. Mobile Use 常驻指令重复工作流保存 schema；发现提示解释预算逐出；只读路径带写入限制。只让模型看到影响当前选择与恢复的部分。
7. skill-creator 的成功安装回执已证明身份，额外列表只在结果不明或用户要求验证可发现性时有价值。可用性需要按作用域启用并读回。
8. 通用展示目的字段应按需要使用。web-research 应优先说明已支持的研究工具。

模型必须保留会改变用户结果的选择（目标对象、来源、表单是否提交、文件是否原位写入）。宿主掌握且可确定的执行身份、图像比例、授权与预算保留在宿主。发生目标过期、证据不足、权限不足、结果未知时再回传相关事实与可行行动。

## 已采纳的修改

- Documents 后续读取传 `documentRef`。`sourceSha256` 用于说明引用依据的版本。MCP 安装回执不明时，重新预览原路径，只有哈希匹配且返回 `installedId` 才能确认该包当前已安装。
- 普通浏览可以在技能正文中找到完整的读取路径。帮助查询可按语言索引或 manifest 直接读章节。Mobile Use 的工作流保存格式集中在工具 schema。`web-research` 区分查找来源、提取正文、交互浏览和获取原始响应。
- 创建技能后按成功回执记录已安装身份；用户要求可用时，按作用域启用并读回。通用发现提示保留用户指定的服务和下一请求的 schema。路径说明同时覆盖相对路径和显式作用域，普通调用可省略展示目的。
- Developer 的日志续读沿用原 `logRef`、`source`、`stream`，并把 `nextCursor` 作为 `cursor` 传入。宿主核对原调用、保存或实时来源、输出流、内容摘要和位置。内容变化时，调用者可以从首页重读该版本。[终端及作业 ADR](../../adr/runtime/002-terminal-and-jobs.md)

- 普通单处 `edit` 在当前内容中做唯一精确替换。对 `edit(replaceAll=true)` 和 `write(overwrite=true)`，宿主按同一目标最近一次读取批次绑定。同一目标的完整 UTF-8 小文本读取（不超过 32 KiB）已经提供可验证的版本，整文件操作可直接复用；片段或更大的文件用 `includeSha256=true` 读取。11 月 27 日复核修正了 `read`、`edit` 工具说明与系统提示之间的差异。若模型依次读到 A、B，宿主核对 B 的持久回执，在审批前绑定其内容摘要。同批次观察相互矛盾时重新读取，读取后发生的外部修改继续触发冲突。[文件 ADR](../../adr/workspace/002-manual-files-and-recovery.md)
- 对 `goal_update`，模型按 DSH 接口传入 `goal_get` 返回的目标 ID 和修订。2026-11-27 的契约进一步采用显式 `action` 和顶层 `max_goal_rounds`，宿主核对当前直接用户来源。下文 11 月 26 日关于引用原话、嵌套预算及 `status` 的模型样本均对应当时的接口。[Goal ADR](../../adr/goal/001-lifecycle-and-completion.md)

## 重叠入口的取舍

Browser 原来的前进、后退共用同一标签页历史、权限和 WebView 执行路径。现统一为 `browser_history(tabId, direction)`，`direction` 取 `back` 或 `forward`。重新加载涉及网络，打开链接可以创建新标签，各自保留原入口。Browser 的固定注册名由 19 个变为 18 个；按本文基线口径，Standard 现有 99 个，Developer 有 132 个。界面仍可提供前进和后退两个按钮。[浏览器 ADR 与竞品对照](../../adr/platform/002-browser-lifecycle.md)

页面查找与点击的效果不同，观察与修改应能分别授权和验证。网页正文提取与原始 HTTP 获取的回执也不同，前者用于阅读，后者保留响应和字节信息。

### 独立 Skill 安装与 MCP 安装

保留 `skill-installer` 和 `mcp-installer` 两个入口。两者都需要预览本地来源，但用户验收安装的方式不同。独立技能通过 `skills_preview` 识别目录或 ZIP，安装得到不可变快照，用户要求可用时再按作用域启用并读回。MCP 配置和 Connector 包通过 `plugins_preview` 识别，安装回执只能证明注册成功，服务仍需按实际情况配置凭据、连接并选入会话。两者都可能接受 ZIP，扩展名无法确定用户想安装哪种能力。合并为一个技能仍需要模型做这项选择，同时会加载另一类安装的配置、恢复和验收说明。

OpenAI 的 `skill-installer` 按仓库目录安装技能。Claude Code 的插件可以同时打包技能和 MCP 配置，独立技能也能单独使用。Helix 保留这两条可独立完成的用户路径，插件内贡献的技能沿现有插件安装流程一起取得。[OpenAI skill-installer](https://github.com/openai/skills/blob/main/skills/.system/skill-installer/SKILL.md) · [Claude Code plugins](https://code.claude.com/docs/en/plugins)

## 验收记录

API 36 的浏览器 Dispatcher 回归发现，WebView 在长 `data:` 页面上返回了 2529 个码点的 URL，超过历史工具声明的 2048。宿主现沿用快照的前缀截断方式，历史与刷新回执分别标明 URL 和 origin 的完整性，并给 JSON 转义留出字节预算。浏览器映射类的 50 项 JVM 测试通过，其中包含已移动及无可用历史两种长地址结果。[浏览器回归](../../../tools/browser/src/test/kotlin/com/helix/tools/browser/BrowserToolsMappingTest.kt)

完整 Debug 闸门 `scripts/check-all.sh --debug` 和 Developer AndroidTest APK 构建均通过。`Helix_API_36_test` 上的 Developer Debug 七项定向回归全部通过，零跳过，覆盖普通读取绑定编辑版本、Goal 创建更新与陈旧版本拒绝、作业日志跨会话隔离、插件技能加载、浏览器长 URL 与撤销授权，以及安装预览后包内容变化。文件编辑使用本地脚本模型。随后将同一 APK 覆盖安装到日用 `Helix_API_36`，设备 `base.apk` 与验收候选的 SHA-256 一致。

## 浏览器导航与搜索偏好的复审

Chrome DevTools MCP 的 `navigate_page` 在按 URL 导航后报告请求的目标，前进和后退时读取页面的当前 URL。Playwright MCP 让调用者用 `browser_navigate` 指定目标，再通过页面快照观察内容。Helix 的打开与导航回执同样区分目标地址和已观察到的页面。HTTPS 来源包含协议、主机名及非默认端口，合法完整来源可能超过 Helix 的 256 字符展示上限。打开、导航及快照沿用历史与刷新已有的 `originTruncated` 和 `urlTruncated`，宿主保留完整来源用于身份校验。[Chrome DevTools MCP](https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/8c43179464d368a6a3c7f8ce2ee024e1e736b795/src/tools/pages.ts) · [Playwright MCP](https://github.com/microsoft/playwright-mcp/blob/2337aff0213d28db41d3e3daf48cee19b3d0bd82/README.md#tools) · [URL.origin](https://developer.mozilla.org/en-US/docs/Web/API/URL/origin)

专项 API 36 回归从 Dispatcher 导航到 259 字符的 HTTPS 来源。测试禁用 WebView 网络加载，已接受的目标完整、来源前缀标记为真，整个回执没有被截断。JVM 另检查打开、导航和快照的注册 schema 及 UTF-8 预算，并验证展示前缀相同但端口不同的两个来源会使旧节点引用失效。

Chrome 的 `search.query` 使用用户默认搜索提供方，打开位置可以单独指定。Firefox 的 `search.search` 允许省略 `engine` 沿用默认值，也允许显式选择已安装的引擎，无法匹配时返回错误。这为浏览器内搜索提供了直接对照。Helix 另有独立的 `web_search` 提供方设置，浏览器搜索只应读取浏览器自身的偏好。[Chrome Search API](https://developer.chrome.com/docs/extensions/reference/api/search) · [Firefox search.search](https://developer.mozilla.org/en-US/docs/Mozilla/Add-ons/WebExtensions/API/search/search)

浏览器搜索与地址栏共用 Google、Bing、百度和 DuckDuckGo 的查询地址与编码规则。省略 `engine` 时，宿主在准备调用时读取浏览器偏好，将有效引擎写入本次参数，审批与执行沿用该值。首次使用沿用浏览器的 Google 默认值；已保存的路由配置损坏或引擎未知时停止派发，避免把查询发送到另一站点。显式引擎只对本次生效。

配置的 `gpt-6-luna` 使用生产 `browser_search` 的模型可见 schema，在普通搜索、指定百度、指定 Bing 三个场景各运行三次。普通搜索 3/3 省略 `engine`，点名的 6/6 传入正确引擎，九次均保留查询主题。探针只提供该搜索工具，覆盖参数选择；应用派发和导航由设备测试单独验证。

在另外的合成工具历史中，普通 `read` 3/3 未索要哈希；播种完整读取回执后，`edit` 3/3 直接传入正确的路径和替换内容。加载最终 Browser Skill 后，阅读任务 3/3 使用 `browser_tabs`、`browser_snapshot` 回答页面问题，未额外读取工作流参考。唯一 Goal 修订场景中，3/3 直接选择暂停，没有重复读取。早期探针的工具 schema 与生产投影存在三处差异，出现遗漏用户原文的情况。将同一暂停请求、同一 `goal_get` 历史交错复测：生产 schema 和生产提示 3/3 准确引用原文，通过 `GoalRequestAuthority` 校验；只换回早期 schema 时为 0/3；保留生产 schema、换回早期提示时为 3/3。三处 schema 差异中具体哪一处影响选择尚未确定。该探针验证模型选择与本地授权校验，未在设备执行暂停或提交 Room。

本轮联合验收通过完整 Debug 闸门及 Developer AndroidTest APK 构建。同一冻结候选在 `Helix_API_36_test` 执行 8 项设备回归，全部通过、零跳过。新增搜索用例在禁用 WebView 网络加载的条件下核对百度默认、Bing 单次覆盖、查询编码、Room 参数、工具回执、会话标签的实际目标和保存偏好。该候选已覆盖安装到日用 `Helix_API_36`，设备端 `com.helix.agent.developer` 的 `base.apk` 与设备测试候选 SHA-256 一致。主机日志、设备运行记录和安装摘要保存在本地 `build/browser-defaults/final-3/`，真实模型参数选择记录在 `build/scoped-model-decisions/`。

调整导航输入上限后，浏览器映射的 53 项 JVM 测试全部通过。打开和导航均覆盖以 emoji 结尾的 65,536 码点边界，追加一个字符后在派发前拒绝。完整 Debug 闸门和 Developer AndroidTest APK 构建通过。`Helix_API_36_test` 上 8 项定向回归全部通过，零跳过。在禁用 WebView 网络加载时，含 8,000 字符查询值的完整目标进入标签页，回执只展示带标记的前缀。日用 `Helix_API_36` 已覆盖安装同一冻结候选，并核对设备端 APK 摘要。证据保存于 `build/browser-defaults/long-url-final/`。[浏览器导航决策](../../adr/platform/002-browser-lifecycle.md)

## 多个读取版本为何会出现

一次读取后对象改变，执行时要处理的是旧观察与当前状态的冲突；同一模型请求同时带有改变前后的两次读取时，还需决定写入依据。两次读取可以串行，同一路径多次读到相同字节只算一个文件版本，同一 Goal ID 和修订多次返回也只算一个版本。Helix 测试构造了 `A target` 与 `B target` 的逆序返回，两版都能匹配 `target`，因此补上最后返回的哈希可能掩盖基于旧内容作出的决定。[文件测试](../../../tools/files/src/test/kotlin/com/helix/tools/files/FileReadIdentityTest.kt) · [Goal 契约](../../adr/goal/001-lifecycle-and-completion.md)

Codex `apply_patch` 在执行时匹配补丁上下文，文件别处的改动有可能共存；其 Goal 存储单独检查预期目标 ID，防止旧操作更新替换后的目标。Claude Code 的公开变更记录给出了读后编辑检查以及用户清除或替换 Goal 与旧后台工作竞争的修复。Gemini CLI 的编辑工具在纠正失败的替换前比较磁盘内容哈希。这些实现都处理读取后状态变化的情况。Codex 的模型更新接口只接收 `status`，后台用量记账路径才会传入快照中的目标 ID。Helix 显式回传 ID 与修订的直接依据见下文 DSH 工具定义。[Codex 补丁匹配](https://github.com/openai/codex/blob/af71942309704997f4bdc86c020717646423c080/codex-rs/apply-patch/src/file_update.rs#L33-L156) · [Codex Goal 检查](https://github.com/openai/codex/blob/af71942309704997f4bdc86c020717646423c080/codex-rs/state/src/runtime/goals.rs#L876-L890) · [Claude Code Goal 修复](https://github.com/anthropics/claude-code/blob/9587741f62205d168459b1be9441fdb901a1b482/CHANGELOG.md#L950) · [Gemini CLI 编辑](https://github.com/google-gemini/gemini-cli/blob/60f8082b14ffa7f10b608270232f3f57b5abbec8/packages/core/src/tools/edit.ts#L577-L593)

DeepSeek Harness 固定提交 `4b399c39` 展示了两种不同的产品接口。DSH 随附组合默认关闭 `fs-observation-policy`。显式挂载时，宿主保存读取文件时的版本，编辑已变化的文件会失败并提示重读。`edit` 接收路径、新旧文本和可选的全部替换标记。Goal 的 `update_goal` 明确要求模型传入 `get_goal` 返回的 ID 和 revision，宿主同时比较这两个字段。本次按这一公开接口采用目标 ID 和修订。文件的公开入参则以 DSH 的 `edit` 和 `write` schema 为据：两者均无 `expectedSha256`。Android 的文档来源可能只提供窗口，文件读取也可能并发完成，因此还需分别验证读到的内容与批次。以上 DSH 结论来自公开源码，未在 DSH 运行同一测试。[DSH 文件观察策略](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/fs-observation-policy/README.md) · [DSH 编辑参数](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/tool-fs/src/edit.ts#L87-L99) · [DSH Goal 参数](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/tool-goal/src/index.ts#L235-L245) · [DSH 修订检查](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/goal/goal/src/index.ts#L458-L466)

此前由宿主绑定最近一次读取的中间版本通过完整 Debug 闸门，四个文件与 Goal 专项 JVM 测试类合计 38 项通过，`Helix_API_36_test` 的 7 项 Developer Debug 定向回归全部通过，零跳过。文件旅程使用本地脚本模型，在两次普通读取之间改动真实工作区文件，核对无显式哈希的 `edit` 绑定第二次读取并成功写入。Goal 用例核对旧读取被拒、携带两次读取后在 Room 暂存最新修订上的更新，以及恢复时清除未结算修改。日用 `Helix_API_36` 已覆盖安装同一候选并核对 APK 摘要。本地证据在 `build/host-model-boundaries/latest-read-final/`。

## 当前契约验收与剩余验证

2026-11-26 的文件与 Goal 接口通过 `scripts/check-all.sh --debug` 和 `:app:assembleDeveloperDebugAndroidTest`。`Helix_API_36_test` 的 Developer Debug 定向回归 9 项通过，零跳过。普通 `edit` 保留了读取后用户在匹配文本之外的改动；覆盖写经过审批后，持久化的业务参数中没有 `expectedSha256` 或 `observedFileVersion`，已验证回执中的 `previousSha256` 与原文件一致。Goal 用例覆盖目标被同修订的另一目标替换、同一目标修订过期，以及成功结算才生效。SAF 排他新建保留既有文件。日用 `Helix_API_36` 读回的 `base.apk` 与设备验收候选摘要一致。本地记录在 `build/host-model-boundaries/precedent-acceptance-20261126-183131/`。

随后在同款 API 36 测试模拟器以 `FULL_ACCESS` 运行真实 `gpt-6-luna`。用户指定单处编辑或整文件覆盖，提示未提供冲突恢复步骤。夹具在第一次读取完成后修改文件的另一行或同一 Goal 的描述。`build/live-conflicts/20261126-200436/` 三项通过，零跳过：

| 场景 | 执行与最终效果 |
| --- | --- |
| 单处编辑 | `read → edit → read`。一次精确替换成功，最终文件保留读取后用户改动的行。 |
| 整文件覆盖 | `read → write` 首次写入因版本冲突被拒。模型随后 `read → write → read`，重试合并了并发改动；最终文件的全文和摘要均通过断言。 |
| 只改 Goal 预算 | 首次更新使用旧修订，宿主拒绝。模型重新读取同一 Goal，将读取到的 ID 和新修订传回，预算结算为 7，并发修改的描述保留。此用例覆盖同一目标修订变化；同修订更换目标仍由确定性回归覆盖。 |

首轮 `build/live-conflicts/20261126-200132/` 的两项文件用例通过，覆盖写提示当时明确要求冲突后重读。该轮 Goal 用例在检查旧修订调用时发现，模型在预算之外附带了 `objective` 或 `status`，触发参数断言。该次回执未区分这两个字段，也未记录最终数据库状态。独立复测 `build/live-conflicts/20261126-200654/` 再次通过：同一 ID 的修订 0 被拒、修订 1 成功，两次只提交预算修改，最终预算为 7、并发描述保留、状态为 READY。三个 Goal 样本中两个完整通过，一个因额外字段失败。

11 月 26 日的 9 项定向回归覆盖进程内对照。该轮没有在 Goal 修改暂存后实际终止进程。

11 月 27 日改用 `action` 和顶层 `max_goal_rounds` 后，Consumer Debug 和 Developer Debug 均通过 11 个来源授权与参数契约用例。首次完整 Debug 门禁发现格式及 Detekt 问题，修正后 `scripts/check-all.sh --debug` 通过，门禁前后登记的 28 个 Goal 相关输入文件摘要一致。本轮本地记录在 `build/goal-contract/20261127-014121/`。

同一 Developer Debug 候选在 API 36 专用模拟器通过 33 项 Goal 回归，零跳过。随后完成独立的进程恢复用例，宿主两次在持久化就绪后发送 `SIGKILL`。对照阶段及最后一次重启的断言均通过，覆盖暂存修改被清除、原目标描述保留和用量预留恢复。四阶段回执位于该记录的 `device/recovery/`。

同一应用和测试 APK 在 API 36 上完成一次真实 `gpt-6-luna` 预算冲突用例。用户要求只将自动轮数上限从 4 改为 7。模型读到修订 0 后，夹具并发修改目标描述；宿主拒绝旧修订更新，模型重读同一 Goal，以修订 1 重试成功。两次更新都只提交 `goal_id`、`revision`、`action` 和 `max_goal_rounds`。成功结算后 Room 中上限为 7，并发描述保留，状态为 `READY`。本次真实模型回执在 `build/live-conflicts/20261127-014812/device/instrumentation.txt`。日用 `Helix_API_36` 已覆盖安装同一 `com.helix.agent.developer` 候选，从设备读回的 `base.apk` 与验收 APK 的 SHA-256 一致。

浏览器长 URL 的输入边界、显示截断和日用安装已在前述独立候选完成验收。当时的长任务观察、取消和显式工作区副本复核记录见 [HXA-288](../../completion-records/HXA-288.md#范围与验收要求)。

11 月 27 日另行复核了文件工具说明、反问回答、会话分支失败和自动压缩。首个联合候选通过完整 Debug 主机门禁及两个渠道的 AndroidTest APK 构建。API 36 Developer 运行 60 项，4 项在压缩界面回归中失败，流程在日用覆盖安装前停止。修正压缩测试入口与回环夹具后，最终候选重新通过完整 Debug 门禁、双渠道 AndroidTest APK 构建及 API 36 Developer 设备回归（61/61，零跳过）。日用 `Helix_API_36` 覆盖安装同一 Developer Debug APK，设备端 SHA-256 与验收候选一致。各项源码与竞品依据见[设计细节研究](agent-design-practice-2026-11-25.md#实现与验收记录)。

## 附件从选择到模型读取（2026-11-27）

### 当前生产路径

| 用户动作 | 宿主处理 | 模型可观察的结果 |
| --- | --- | --- |
| 在聊天中选文件或拍照 | `OpenDocument` 返回所选 URI，`TakePicture` 成功后取得相机文件的 FileProvider URI。回调核对发起选择的会话，取消或切换会话不会把文件加入另一会话。导入器流式复制到私有 `input/attachments/<id>/`，按实际字节限额、计算摘要、核对已知长度并探测类型。 | 此时附件在本地待发。用户可以移除或发送；模型请求尚未发生。[聊天入口](../../../feature/conversation/src/main/kotlin/com/helix/feature/conversation/presentation/ChatScreen.kt) · [导入器](../../../feature/files/src/main/kotlin/com/helix/feature/files/AttachmentImporter.kt) · [流式复制](../../../feature/files/src/main/kotlin/com/helix/feature/files/SafImportPipeline.kt) |
| 发送或重试普通附件 | 消息按顺序绑定 Artifact 和摘要。宿主重新读取快照并校验内容，缺失、变更或类型不支持时阻止发送。发送门禁在本地使用文本或提取结果做检查，实际用户消息由 `AttachmentContext` 组装。 | 模型收到名称、类型、字节数、摘要和已绑定的文件引用。普通文本按需 `read`；PDF/DOCX 按需通过 Documents 插件读取页、结构块或页图。宿主即使已在本地提取文本，首个请求仍写明“正文未载入”。[物化器](../../../feature/files/src/main/kotlin/com/helix/feature/files/AttachmentMaterializer.kt) · [发送门禁](../../../feature/files/src/main/kotlin/com/helix/feature/files/AttachmentSendGate.kt) · [请求中的附件块](../../../feature/conversation/src/main/kotlin/com/helix/feature/conversation/application/attachment/AttachmentContext.kt) |
| 发送图片 | 宿主端上规范化、剥离元数据，分别复核原件和派生件；按出网授权、请求视觉能力及预算选择实际图像。 | 消息可以保留图像元数据。判断模型本次能否看图要核对本次请求的图像输入；历史图像因能力或预算省略时，请求说明省略数量。[图片准备](../../../app/src/main/kotlin/com/helix/app/infrastructure/chat/StagedAttachmentProcessor.kt) · [请求选择及披露契约](../../adr/agent/003-attachments.md) |
| 要求把附件用于项目或终端 | 用户需要在工作区处理跨目录附件时，`files_copy` 可以将其复制到当前请求目录。Developer 终端在可映射的工作区原位执行。 | 文件工具使用附件块的来源引用；shell/Python 使用工作区副本的实际文件名。修改副本保留会话原件。[项目与执行路径](../../adr/agent/003-attachments.md#来源执行路径与恢复) |

### 官方同层对照与平台约束

- **DSH 上传普通文件。** 固定提交的宿主先保存不可变对象，再将文件投影为名称、字节数、摘要前缀及当前执行环境可读的只读路径。路径不可达时，模型得到限制说明；需要修改时先复制到可写位置。这直接支持普通附件按需读和区分来源、执行副本。Helix 的 Android 文件引用与终端路径由各自消费者解析。[DSH 附件存储](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/docs/subsystems/attachment.md) · [DSH 模型可见文本](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/llm/llm/src/content.ts#L154-L161)
  DSH 具体调用附件后端的 `fileHostPath(ref)` 取得本机对象位置，再由当前执行文件系统的 `processPathFromHostPath(hostPath)` 映射为进程可读路径。任一环节没有映射就返回不可达；交给另一个执行环境也要满足同样条件。[DSH 执行路径解析](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/llm/llm/src/index.ts#L1030-L1042)
- **OpenAI Code Interpreter。** Responses API 将模型输入中的文件自动上传到本次工具容器。调用方也可在自动容器配置中给出 `file_ids`，或指定已有容器 ID，再通过 Create container file 上传字节或关联 `file_id`。运行中的 Python 访问该容器里的文件；可通过容器文件列表及内容接口核对实际对象。这个先例依赖托管服务将字节送入指定环境，Helix 本地对应的是可核验的工作区复制与挂载。[OpenAI Code Interpreter](https://developers.openai.com/api/docs/guides/tools-code-interpreter/)
- **Claude Code 显式引用本地文件。** 用户在提示中输入 `@文件`，客户端可以直接将内容加入会话，受 Read 的 token 上限及文本文件大小限制。该入口说明直接包含正文也有客户端先例，适用条件是用户显式引用已有本地文件。文档没有说明 Android 选择器授权或跨重启快照行为。[Claude Code 文件引用](https://code.claude.com/docs/en/common-workflows#reference-files-and-directories)
- **Android 系统选择。** `ACTION_OPEN_DOCUMENT` 返回文档 URI，应用可通过 `ContentResolver.openInputStream` 读取。即使取得可持久化授权，文档移动或删除后仍可能要重新选择。Photo Picker 默认访问期限到应用停止或设备重启，长时操作可请求保留 URI 权限。Helix 的一次性复制让重试可以复核用户当时选定的字节；聊天入口源码此次核实到的是 `OpenDocument` 和拍照。Photo Picker 文档描述的是平台可选能力。[Android 文档访问](https://developer.android.com/training/data-storage/shared/documents-files#persist-permissions) · [Photo Picker 授权期限](https://developer.android.com/training/data-storage/shared/photopicker#persist-media-file-access)

### 已验证与候选

HXA-049 的历史设备记录覆盖项目显式复制与跨会话复用、shell/Python 读取副本及修改隔离、重启与备份恢复，也实际在快照发布后、Artifact 登记前杀进程，重启后回收并恢复原字节。该批还有一次真实模型文本用例，核对了模型发起读取、工具结果持久化以及最终回答包含仅存在于附件的随机标记。这一例支持文本附件按需读取，图片理解、所有第三方文档提供方以及 API 31–34/S Extensions 13+ 的 `PdfRendererPreV` 正向提取均超出这组证据。本次仅复核源码、官方资料及历史记录，未重跑设备或模型。[HXA-049 收尾与证据边界](../../completion-records/HXA-049.md#2026-11-18-后续收尾)

**当前模型调用示例。** 假设附件块给出的来源是 `scope:app:input/attachments/abc/report.csv`，用户要求在当前工作区用程序处理它。模型调用 `files_copy`，参数为 `{"source":"scope:app:input/attachments/abc/report.csv","destination":"report.csv"}`。实际使用时逐字取本次附件引用；`destination` 是文件名，按发起请求时的目录绑定。源可读、目标可写且工具获准时，可跨作用域复制；省略 `overwrite` 遇重名会失败。核对成功回执中的目标、长度和摘要后，在同一绑定目录用 `bash` 的 `{"script":"wc -c ./report.csv"}` 核对长度。示例以工作区根为 cwd；切换目录后须重新核对目标。无可挂载 POSIX 目录时，原生文件复制的成功回执只能证明目标有了副本；Linux 在提交命令前报告目录不可用。`files` 只校验工作区内输入，跨作用域来源不能靠这一字段自动复制。[参数绑定](../../../app/src/main/kotlin/com/helix/app/application/tools/FileToolArguments.kt) · [复制执行与回执](../../../tools/files/src/main/kotlin/com/helix/tools/files/FilesCopyTool.kt) · [Linux 工作区检查](../../../app/src/developer/kotlin/com/helix/app/proot/LinuxLiveWorkspace.kt)

**证据边界。** 既有脚本模型设备用例传入完整源和显式目标引用，断言项目副本字节、重复复制冲突和原件摘要。2026-11-27 在 API 36 Developer、Full Access 下补测了真实模型连续处理附件的旅程。首次完整尝试中 `files_copy` 进入 `NEEDS_REVIEW`，Turn 中断，目标未写入。成功样本中，`gpt-6-luna` 自行发现工具、建立目录、调用 `files_copy`，随后调用 `code_linux_run`。源与副本逐字节一致，原件和脚本保持不变；脚本在绑定项目目录中生成的随机回执与工具结果和最终回答均一致。这一例证明整条路径可走通，未测量成功率。HXA-049 的旧终端副本运行记录只证明当时的实现；本轮移除 `workspaceMode=snapshot`，其跨来源暂存与目录层级不再是当前接口或候选功能。[项目复制设备用例](../../../app/src/androidTest/kotlin/com/helix/app/chat/AttachmentE2eDeviceTest.kt) · [当前附件契约](../../adr/agent/003-attachments.md#来源执行路径与恢复)

## 一手对照

- [Claude Computer Use](https://platform.claude.com/docs/en/agents-and-tools/tool-use/computer-use-tool) 与 [Playwright MCP](https://github.com/microsoft/playwright-mcp) 分别展示图像与语义节点选择；宿主实际执行。
- [Agent Skills](https://agentskills.io/specification) 与 [Claude Code Skills](https://code.claude.com/docs/en/skills) 将目录、正文和按需资源分层。
- [Gemini CLI 文件工具](https://geminicli.com/docs/tools/file-system/) 的精确替换无需模型传整文件摘要。Helix 的 Android 文件版本和并发校验须独立保留。
- [MCP 分页](https://modelcontextprotocol.io/specification/2025-11-25/server/utilities/pagination) 使用不透明游标；这是列表协议，对本地日志仅有设计参考价值。
- [工具发现及恢复研究](agent-design-practice-2026-11-25.md) 区分竞品客户端、托管 API、Android 和本地选择。
