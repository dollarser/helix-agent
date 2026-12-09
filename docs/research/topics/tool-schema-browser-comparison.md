# 浏览器、联网与 Provider 托管工具：模型输入逐项对照

核对日期：2026-12-09。当前生产注册中有 **18 个 `browser_*`、3 个本地联网工具、1 种 Provider 托管声明**。最后一项与本地 `web_search` 同名，但不使用本地函数的输入 schema；两者不会同时发给模型。没有名为 `web` 的聚合函数。这里比较模型能传什么，不把执行器参数、工具结果或服务端 SDK 的能力当作工具输入。

## 清单从哪里来

- 浏览器：[App 安装 BrowserPlugin](../../../app/src/main/kotlin/com/hilex/app/DefaultAppContainer.kt) → [插件取 bindings](../../../extensions/browser/src/main/kotlin/com/hilex/extensions/browser/BrowserPlugin.kt) → [生产绑定表](../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/BrowserTools.kt)。表内有 15 个显式绑定，另从[节点动作枚举][node]注册 select、press、submit。`APPEND` 被排除：追加由 `browser_type.mode` 表达，不是第 19 个工具。
- 联网：[AppAndroidTools.register](../../../app/src/main/kotlin/com/hilex/app/AppAndroidTools.kt) 注册 `http_fetch`、`web_search`、`web_fetch`。注册不等于每轮可见或已获得联网授权。
- 浏览器上游取 [Playwright MCP 0.0.86 的生成工具表][pw]，按它[锁定的 Playwright 依赖](https://github.com/microsoft/playwright-mcp/blob/24f972d84083d56f87e95e41cf7dfa617b76f8a0/package.json)核对下表链接的 `inputSchema`。该版元素定位字段是 **`target`**（快照引用或唯一选择器），`element` 是可选的人类可读描述。两者都不等于 Hilex 的短期 `token`。

**读表约定：** `?` 表示可省略，其余字段必填；`{}` 表示无字段。Hilex 一列未标类型的字段均为字符串；方括号内数字表示字符串长度上限。浏览器的 `tabId[128]` 是工具回传的标签身份，不是索引；`token[512]` 取自对应标签最新快照。为减少重复，表中不再逐行标这两个上限。通用对象拒绝未声明的键，见[共享 schema](../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/BrowserToolSchemas.kt)。

## 浏览器：18 个生产绑定

| Hilex 工具及输入（链接为生产定义） | 上游同类工具及模型字段 | 对调用结果有影响的差异 |
|---|---|---|
| [`browser_tabs`][obs] `{}` | [PW `browser_tabs`][tabs]：`action=list/new/close/select, index?, url?, isolatedContext?` | Hilex 只列举本会话可见标签，不借列举切换、关闭或创建标签。后续调用显式传 `tabId`。 |
| [`browser_open`][nav] `url[65536]` | [PW `browser_tabs`][tabs]：`action=new, url?, isolatedContext?`；[Chrome `new_page`][chrome]：`url, background?, isolatedContext?, timeout?` | Hilex 总是新开标签。空白页要传空串，不是省略 `url`；无隔离上下文或前后台选择。非空导航使用 HTTP(S)，上限按 Unicode 码点。 |
| [`browser_search`][bsearch] `query[1..200], engine?` | [Gemini CLI `google_web_search`][gem]：`query`；[PW `browser_tabs`][tabs] 的 `action=new, url?` 可打开搜索结果页，但不接收 `query` 或 `engine` | Hilex 把查询发给搜索网站，在新标签启动导航，不返回 API 结果。`engine` 为 [google/bing/baidu/duckduckgo](../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/SearchEngines.kt)，默认取已保存的引擎。还须观察页面才能知道有没有结果。 |
| [`browser_navigate`][nav] `tabId, url[65536]` | [PW `browser_navigate`][navigate]：`url`；[Chrome `navigate_page`][chrome]：`pageId, type?, url?, handleBeforeUnload?, ignoreCache?, initScript?, timeout?` | PW 操作当前页；Hilex 与 Chrome 都显式指定目标，但 Hilex 只在此工具接收目标 HTTP(S) URL，不混入历史、刷新或脚本参数。导航启动不证明加载成功。 |
| [`browser_history`][history] `tabId, direction=back/forward` | [PW `browser_navigate_back`][navigate]：`{}`；[Chrome `navigate_page`][chrome]：`pageId, type=back/forward`（其他可选字段见上一行） | Hilex 合并两个历史方向，一次只走一步；调用者不提供目标 URL。 |
| [`browser_reload`][history] `tabId` | [Chrome `navigate_page`][chrome]：`pageId, type=reload, ignoreCache?, timeout?, …` | Hilex 单列刷新，模型不能改缓存策略、注入脚本或传新 URL。 |
| [`browser_snapshot`][inspection] `tabId, view?=full/text` | [PW `browser_snapshot`][snapshot]：`target?, filename?, depth?, boxes?` | Hilex 默认 `full` 含动作节点；`text` 用于阅读且省略节点。不能要求只截某节点、指定树深或把输出写到指定文件。 |
| [`browser_find`][inspection] `tabId, query[1..200]` | [PW `browser_find`][find]：`text?, regex?, maxResults?, filename?`；`text/regex` 二选一 | 两者均支持不区分大小写的子串。Hilex 只查**最近一次缓存快照**；重复查找不会让过期 token 重新有效。无正则、数量或文件参数。 |
| [`browser_wait`][obs] `tabId, query[1..200], condition=PRESENT/ABSENT, timeoutMillis:int[1..10000]` | [PW `browser_wait_for`][wait]：`time?`（秒，上限 30）、`text?, textGone?` | Hilex 必须给一个条件和毫秒预算，不提供纯休眠；在已稳定文档的有界语义树上观察，树被截断不能证明 `ABSENT`。 |
| [`browser_click`][interaction] `tabId, token` | [PW `browser_click`][snapshot]：`target, element?, doubleClick?, button?, modifiers?` | Hilex 不接收任意选择器、鼠标键、组合键或双击开关。目标过期须重新观察；动作已分发不等于页面业务成功。 |
| [`browser_type`][interaction] `tabId, token, text[1000], mode?=replace/append` | [PW `browser_type`][keyboard]：`target, text, element?, submit?, slowly?` | 默认替换，替换为空可清空；追加是模式，不附带 Enter 提交或逐字输入。敏感字段仍由宿主拒绝。 |
| [`browser_select`][node] `tabId, token, value[1000]` | [PW `browser_select_option`][snapshot]：`target, values:string[], element?` | Hilex 仅选一个启用的单选项，按确切值或可见标签匹配，歧义拒绝；不接收数组。 |
| [`browser_press`][node] `tabId, token, key` | [PW `browser_press_key`][keyboard]：`key` | Hilex 针对节点分发合成键事件，仅 `Enter/Escape/Tab/ArrowUp/ArrowDown/ArrowLeft/ArrowRight/Space`；不承诺浏览器默认动作，也不以 Enter 代替提交。 |
| [`browser_submit`][node] `tabId, token` | [PW `browser_type`][keyboard]：`target, text, element?, submit?, slowly?`；另可对提交按钮调用 [PW `browser_click`][snapshot] | PW 的 `submit` 表示键入后按 Enter，不是同名独立工具。Hilex 要求启用的提交按钮 token，请求表单提交并保留原生校验，不夹带文本。 |
| [`browser_scroll`][interaction] `tabId, dx:int, dy:int`（各 −100000..100000 CSS px） | [PW `browser_mouse_wheel`][mouse]：`deltaX, deltaY`，数值，Zod 默认各为 0 | Hilex 要求两个整数（单轴时另一个明传 0）且绑定标签；比较对象是上游视觉鼠标能力，不是通用页面定位工具。 |
| [`browser_screenshot`][output] `tabId` | [PW `browser_take_screenshot`][shot]：`element?, target?, type?, filename?, fullPage?, scale`（默认 `css`） | Hilex 捕获对应 WebView 当前页面为 PNG，宿主管理 Workspace 文件，返回引用；模型不能指定元素、整页、文件名、格式或像素比例。 |
| [`browser_upload`][upload] `tabId, token, pageUrl[2048], path[512], sha256[64]` | [PW `browser_file_upload`][files]：`paths?:string[]`；省略即取消文件选择器 | Hilex 一次一个文件，要求目标页和文件输入节点、授权的 `scope:` 引用及先前读取的源版本摘要，最多 1 MiB。不接收宿主绝对路径；挂接即可能向页面披露，不能据此宣称服务器已收到。 |
| [`browser_download`][output] `url[2048], suggestedName?[256]` | [Fetch MCP `fetch`][fetch]：`url, max_length?, start_index?, raw?, timeout_ms?`；[PW 工具表][pw]未列独立的 URL 下载保存工具 | 仅“按 URL 获取资源”相近。Hilex 保存到 Workspace 并回传文件引用、大小、摘要；名称是提示，不是目的路径，无 `tabId`。Fetch MCP 返回内容而不是保存文件，不能作为命名或落盘字段的同层先例。 |

## 联网：3 个本地函数

| Hilex 工具及输入 | 上游同类工具及模型字段 | 差异 |
|---|---|---|
| [`web_search`](../../../tools/android/src/main/kotlin/com/hilex/tools/android/WebSearchTool.kt) `query[2000]` | [Gemini CLI `google_web_search`][gem]：必填 `query:string`；[执行入口](https://github.com/google-gemini/gemini-cli/blob/47337ee168e88a99efc7a3f88fefcb539156d9e6/packages/core/src/tools/web-search.ts) 将查询交给 Gemini 搜索 | Hilex 由用户配置 Tavily Basic 或 DeepSeek 及其凭证；拒绝空白，DeepSeek 另限 128 个 Unicode 字符。`max_results/count=5`、搜索深度等是执行器的 API 请求字段，不对模型开放。返回片段和未核实的 URL，不证明已读取来源。 |
| [`web_fetch`](../../../tools/android/src/main/kotlin/com/hilex/tools/android/WebFetchTool.kt) `url[4096]` | [Fetch MCP `fetch`][fetch]：`url, max_length?=5000, start_index?=0, raw?=false, timeout_ms?`；[Gemini CLI `web_fetch`][gem]：`prompt`（内含 URL 与处理指令） | Hilex 一次取一个绝对 HTTP(S) URL，提取可读正文；不接提示词、多 URL、原始 HTML 开关或分页参数。结果区分请求 URL 与实际获取 URL，且有截断标记。 |
| [`http_fetch`](../../../tools/android/src/main/kotlin/com/hilex/tools/android/HttpFetchTool.kt) `url[2048], method?=GET/HEAD` | [Fetch MCP `fetch`][fetch]：同上；`raw=true` 取未简化内容，没有 `method` | Hilex 默认 GET；HEAD 只取元数据。返回状态、媒体类型、有界原始响应文本（正文最多 256 KiB），不是正文抽取。模型不能传 headers、请求体、凭证、超时或重定向策略。 |

## Provider：托管 `web_search` 不是第四个本地函数

| 层次 | Hilex 实际输入或可见事实 | 可复核的同类定义与差异 |
|---|---|---|
| 选入本轮 | [组装](../../../app/src/main/kotlin/com/hilex/app/chat/ChatRequestAssembler.kt)及[准入](../../../app/src/main/kotlin/com/hilex/app/search/NativeWebSearchAdmission.kt)要求原生搜索已启用、路由受支持、同名能力在本轮工具面已获准入。命中后移除本地 `web_search` 函数，置 `nativeWebSearch`；review 不发送托管声明。 | [官方路由判定](../../../provider/openai-responses/src/main/kotlin/com/hilex/provider/openai/responses/OpenAiResponsesProvider.kt)限 OpenAI Responses 的 `https://api.openai.com:443/v1`；另有内置模型、连接身份和模型目录声明都匹配的分支。兼容 Responses 协议本身不等于支持托管搜索。 |
| 发给 Provider 的声明 | [ResponsesRequestEncoder](../../../provider/openai-responses/src/main/kotlin/com/hilex/provider/openai/responses/ResponsesRequestEncoder.kt) 写 `tools:[{"type":"web_search"}]`（可与其他不同名函数并存），不写 `name`、`parameters` 或 `query`。 | [OpenAI Responses 请求类型][oai-req]要求 `type`，还支持可选 `external_web_access, filters, search_context_size, user_location`。这些是请求方配置，不是模型的搜索词。[内置网关契约](../../../app/src/main/kotlin/com/hilex/app/provider/HilexLunaRequestContract.kt)另以 `search_context_size=low`、`max_tool_calls=1` **估算转发预算**，估算对象与实际发出的字节分开，不能记作模型参数。 |
| 服务实际调用 | Hilex **不提供也不能验证服务内部的模型输入 schema**。能观察的是 [Responses 流事件、工具项及引用](../../../provider/openai-responses/src/main/kotlin/com/hilex/provider/openai/responses/ResponsesStreamDecoder.kt)，不是发往本地 Dispatcher 的 `{query}`。 | [OpenAI `web_search_call.action` 响应类型][oai-result]公开 `search`（`query?`, `queries?`, `sources?`）、`open_page`（`url?`）、`find_in_page`（`url`, `pattern`）。这些是可回传的动作记录，不能反推托管模型必填参数；也不是三个可注册的 Hilex 工具。 |

本表只认生产编码器实际发出的托管工具。上游支持其他内置能力，并不表示 Hilex 已注册；外部 MCP 动态发现的工具也不属于这份固定清单。以上是源码与公开协议核对，不是实机、真实搜索账户或 Provider 端到端验收。

## 模型输入关键词逐项复核（待审）

**本地现状。** 上表的必填标记对应根 `required`，其余参数出现在 `properties` 内。21 项根均为 `type: object`，都有 `properties`、`required`、`additionalProperties: false`。每个字段都有 `type` 和 `description`。下表只列这些共同项之外的关键词，位置均相对于 `properties`。本组没有输入节点声明 `pattern`、`format`、`default`、`minProperties`、`maxProperties`、数组或组合约束。`web_search` 输出的 `results.maxItems` 不计入输入。[浏览器构造器][bs] · [联网构造器][as]

这些工具在 App 公共投影中沿用 descriptor 输入，规范化只调整序列化。普通 Responses 函数写入 `parameters`；Antigravity 普通分支写入 `parametersJsonSchema`，其 legacy 分支递归保留 `type/properties/description/required/enum` 等白名单项，本组的长度、数值上下限及根 `additionalProperties` 在该分支均省去。下表的待审选择针对普通函数声明；执行前仍以本地完整 schema 和当前资源状态校验。[公共投影](../../../app/src/main/kotlin/com/hilex/app/application/tools/ToolModelSchemaProjection.kt) · [源输入选择](../../../app/src/main/kotlin/com/hilex/app/application/tools/FileToolArguments.kt) · [展示投影](../../../app/src/main/kotlin/com/hilex/app/application/tools/ToolPresentationMetadata.kt) · [订阅编码](../../../runtime/cli-app/src/main/kotlin/com/hilex/runtime/cli/app/AntigravityRequest.kt)

**比较依据。** PW 指 Playwright MCP 0.0.86 所锁定的 Playwright 提交。`tools/list` 将实际启用的工具交给 `toMcpTool`，由锁定的 Zod 4.6.7 默认 `toJSONSchema` 转换 `z.object`。其封闭对象输出 `additionalProperties: false`，字符串描述和枚举分别成为 `description`、`enum`，数组元素形状进入 `items`。对照列按这个出口和各工具定义读取。作为可复核的模型客户端路径，DeepSeek Harness 把 MCP 的 `inputSchema` 用作 `parameters`，投影时保留其内容，DeepSeek Messages 编码器写入 `input_schema`。这是固定源码路径，未采集这些组合的线上请求。[PW 工具列表处理器][pw-list] · [转换器][pw-json] · [Zod 版本锁][pw-lock] · [DSH MCP 桥][dsh-mcp] · [投影][dsh-project] · [编码器][dsh-wire]

Gemini CLI 的 `getSchema(modelId)` 选择模型家族的 `FunctionDeclaration`。以下查询与提示词对照取固定提交的 `default-legacy`；同一版 `web_fetch` 启用 Direct Web Fetch 时会直接改写为必填 `url:string`。Fetch MCP 则由函数签名生成声明，其协议测试逐键断言客户端列举到的完整 `inputSchema`，含 `url.format=uri`、`url.minLength=1`，根只要求 `url` 且未写 `additionalProperties`。`max_length` 上的 `minimum/maximum` 只限制返回字符数，不能移作 URL 长度的先例。[Gemini 声明][gem] · [解析器][gem-resolve] · [直取分支][gem-direct] · [Fetch 列举断言][fetch-list]

**共同待审选择。** 保留根对象、字段类型、字段说明与必填名单，使模型能填写执行器接收的形状。普通函数的根 `additionalProperties: false` 按操作取证。`browser_tabs/open/navigate/history/reload/snapshot/find/wait/click/type/select/press/scroll/screenshot/upload` 有 PW 或 Chrome 同一操作的封闭对象先例，建议保留。Chrome 将所选工具的字段构造成 strict 对象，作为 `inputSchema` 注册。[Chrome 对象构造][chrome-handler] · [注册入口][chrome-register]

`browser_search` 的搜索查询先例与 `browser_download` 的 URL 获取先例均省略根封闭键；`browser_submit` 只查到点击或键入后回车。三者普通模型声明建议省略该键。三个本地联网函数按各自下表中的直接实例判断。源 descriptor 的封闭根仍用于本地校验。上述提议按普通、非 strict 函数评审；目标协议若明确要求封闭对象，按其编码要求另行处理。上游 Zod `.default(...)`、上游说明中的默认行为、本地可选字段缺省时的执行值各有来源，均不自动给本地模型声明增加 `default`。以下“省略”仅指模型投影。表内 `上限` 为 `maxLength`，`长度` 区间为 `minLength/maxLength`，`数值` 区间为 `minimum/maximum`。`tabId` 上限均为 128，`token` 上限均为 512，两者都应照抄上一次结果，长度限制不能判断身份或有效期。

| 本地工具 | 现有字段关键词位置 | 同类模型声明中的关键词 | 普通模型声明的待审保留／省略及理由 |
|---|---|---|---|
| `browser_tabs` | 无字段，根 `required=[]` | [PW tabs][tabs] 的 `action.enum` 含 `list`，根要求 `action` | 保留空对象；可省略空 `required`，空 `properties` 加封闭根已完整表达零参数。无需引入操作枚举。 |
| `browser_open` | `url` 上限 65536 | [PW tabs][tabs] 的 `url` 为可选字符串，无长度；[Chrome new_page][chrome-pages] 为必填字符串 | 保留必填和空串开空白页的说明，省略长度及 URI 格式，避免把合法空串排除。 |
| `browser_search` | `query` 长度 1..200，`engine.enum` | [Gemini 查询][gem] 为必填字符串，无长度、引擎枚举 | 省略 `engine.enum` 与查询长度关键词。说明列出 `google/bing/baidu/duckduckgo`，省略时取已保存引擎；查询非空、最多 200。未查到同类模型字段用枚举选择这些引擎。 |
| `browser_navigate` | `tabId,url` 上限（URL 65536） | [PW navigate][navigate] 的必填 `url:string` 无长度、格式；[Chrome][chrome-pages] 用 `type.enum` 区分导航方式 | 保留目标标签及 HTTP(S) 说明，省略两处长度；截短任一输入都会改变目标。 |
| `browser_history` | `tabId` 上限，`direction.enum` | [Chrome][chrome-pages] 的 `type.enum` 含 `back/forward`；[PW][navigate] 分成两个无参对象 | 保留两个方向的枚举，省略标签长度。方向决定操作，身份由宿主解析。 |
| `browser_reload` | `tabId` 上限 | [PW reload][navigate] 为无字段对象；[Chrome][chrome-pages] 用 `type.enum` 的 `reload` | 保留必填身份，省略其长度；独立工具名已确定动作。 |
| `browser_snapshot` | `tabId` 上限，`view.enum` | [PW snapshot][snapshot] 的 `target:string` 无上限，`depth:number`，无 `view` | 省略 `view.enum` 和标签长度。[Chrome 快照][chrome-snapshot] 的细节开关是布尔 `verbose`。本地 `view` 说明列出 `full/text`，注明缺省取 `full`、`text` 只返回阅读内容。 |
| `browser_find` | `tabId` 上限，`query` 长度 1..200 | [PW find][find] 的 `text`、`regex` 是可选字符串，均无长度；`regex` 的 Zod `refine` 检查正则可解析性，二选一在 handler 检查 | 省略长度，在查询说明写明非空、最多 200 及字面子串；无需添加正则参数或 `pattern` 约束。 |
| `browser_wait` | `tabId` 上限，`query` 长度 1..200，`condition.enum`，`timeoutMillis` 数值 1..10000 | [PW wait][wait] 的 `time:number` 在说明写最多 30 秒，无对应 `maximum`；[Chrome wait_for][chrome-snapshot] 接受[毫秒整数][chrome-timeout]，无显式 1..10000 范围，文本数组的 `.min(1)` 限制元素数量 | 省略 `condition.enum`、`timeoutMillis.minimum/maximum` 及字符串长度。PW 用 `text/textGone` 表达出现或消失。说明列出 `PRESENT/ABSENT`、非空查询最多 200、超时必填 1..10000 毫秒。HTTP 读取超时的范围无法佐证页面等待。 |
| `browser_click` | `tabId,token` 上限 | [PW click][snapshot] 必填 `target:string` 无长度；`button.enum`、`modifiers.items.enum` 属于鼠标选项 | 省略身份长度，保留最新快照引用说明；鼠标选项无本地输入位置。 |
| `browser_type` | `tabId,token,text` 上限（文本 1000），`mode.enum` | [PW type][keyboard] 的 `target,text` 为必填字符串，无长度，`submit,slowly` 为可选布尔 | 省略 `mode.enum` 和三处长度。PW 的输入工具没有替换／追加枚举。说明列出 `replace/append`，注明缺省替换、替换为空可清空，以及文本最多 1000。 |
| `browser_select` | `tabId,token,value` 上限（值 1000） | [PW select][snapshot] 的 `values.type=array`、`items.type=string`，无元素长度 | 保留单个字符串，省略三处长度。值须匹配实际选项，无法从固定枚举产生。 |
| `browser_press` | `tabId,token` 上限，`key.enum` | [PW press_key][keyboard] 为必填 `key:string`，无枚举 | 省略 `key.enum` 和身份长度。[Chrome press_key][chrome-key] 同样以字符串接收键名。字段说明列出 `Enter/Escape/Tab/ArrowUp/ArrowDown/ArrowLeft/ArrowRight/Space`，执行入口校验。 |
| `browser_submit` | `tabId,token` 上限 | [PW type][keyboard] 以可选 `submit:boolean` 表示输入后回车；[PW click][snapshot] 用 `target:string` | 保留两个必填身份，省略长度；目标必须是可提交节点，只有执行时能确认。 |
| `browser_scroll` | `tabId` 上限，`dx,dy` 数值各 −100000..100000 | [PW wheel][mouse] 两个 `number` 均有 `default=0`，未指定滚动量业务上下限 | 保留整数类型和双轴必填；建议省略数值界限并在说明给出 CSS px 范围，同类没有该滚动范围关键词。省略标签长度，不补默认值。 |
| `browser_screenshot` | `tabId` 上限 | [PW screenshot][shot] 的 `type.enum`、`scale.enum/default` 控制格式和比例，`target:string` 无长度 | 省略标签长度，保留必填身份；输出格式和保存位置由宿主决定。 |
| `browser_upload` | `tabId,token,pageUrl,path,sha256` 上限分别 128/512/2048/512/64 | [PW upload][files] 只有可选 `paths`，`items.type=string`，无长度、路径正则或摘要字段 | 保留全部五个必填项和来源说明，省略五处上限。摘要取自先前读取，`maxLength=64` 单独无法表达小写十六进制或版本相符；执行器另有全串匹配及源版本检查。 |
| `browser_download` | `url,suggestedName` 上限 2048/256 | [Fetch][fetch-list] 的 `url` 有 `format: uri`、`minLength: 1`，无 `maxLength`；[PW screenshot][shot] 的可选 `filename:string` 无长度，只可旁证名称输入 | 省略两个上限，保留 HTTP(S) 来源及可选名称提示。URI 格式不能判定目标可访问，名称也不能指定落盘位置。 |
| `web_search` | `query` 上限 2000 | [Gemini][gem] 的 `query` 仅 `type/description`，根要求 `query` | 按 Gemini 查询声明省略根 `additionalProperties` 和查询上限，说明通用 2000 和 DeepSeek 的 128 字符限制；路由相关限制无法用单一静态上限表达。 |
| `web_fetch` | `url` 上限 4096 | [Gemini 直取][gem-direct] 必填 `url` 只有 `type/description`；[Fetch][fetch-list] 同字段有 `format/minLength`，均无上限 | Gemini 直取和 Fetch 均未写根 `additionalProperties`，建议省略该键及 URL 上限，不新增格式或长度下限；保留绝对 HTTP(S) 和单页语义，网络策略另行校验。 |
| `http_fetch` | `url` 上限 2048，`method.enum` | [Fetch][fetch-list] 有 `url.format/minLength` 和 `raw.type=boolean`，无 `method`；[Gemini 直取][gem-direct] 只有 URL | 按 Fetch URL 获取声明省略根 `additionalProperties` 和 URL 上限。所查同类均无 HTTP 方法枚举，省略 `method.enum`，在说明列出 `GET/HEAD`，注明省略时执行 GET、HEAD 只取元数据。 |

**托管声明另计 1 项。** 待审保留外层 `tools[].type="web_search"`，省略本地函数的 `properties/required/additionalProperties` 及查询长度。固定 SDK 的 `find_in_page` 动作中，`pattern` 位于**响应** `web_search_call.action.pattern`，值是要查找的文本；JSON Schema 的 `properties.<字段>.pattern` 才是字符串匹配约束。本地 21 项输入里两种位置均不存在。服务内部的模型声明未公开，不能据响应类型决定其内部必填项。[请求类型][oai-req] · [响应动作类型][oai-result]

[bs]: ../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/BrowserToolSchemas.kt
[as]: ../../../tools/android/src/main/kotlin/com/hilex/tools/android/AndroidSystemTools.kt
[pw-list]: https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/utils/mcp/server.ts#L74-L80
[pw-json]: https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/utils/mcp/tool.ts#L28-L36
[pw-lock]: https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/package-lock.json
[dsh-mcp]: https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/mcp/mcp-client/src/tools.ts#L344-L350
[dsh-project]: https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/core/tools/src/schema.ts#L641-L646
[dsh-wire]: https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/llm/llm-deepseek/src/serialize.ts#L160-L166
[gem-resolve]: https://github.com/google-gemini/gemini-cli/blob/47337ee168e88a99efc7a3f88fefcb539156d9e6/packages/core/src/tools/definitions/resolver.ts
[gem-direct]: https://github.com/google-gemini/gemini-cli/blob/47337ee168e88a99efc7a3f88fefcb539156d9e6/packages/core/src/tools/web-fetch.ts#L972-L993
[fetch-list]: https://github.com/modelcontextprotocol/servers/blob/e849e7cd19678b358ec1cd0465a74e122b6443c1/src/fetch/tests/test_protocol.py#L155-L202
[chrome-handler]: https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/df9c2410fd016eb67514afb07f5b2d8c548b6cc7/src/ToolHandler.ts#L280-L291
[chrome-register]: https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/df9c2410fd016eb67514afb07f5b2d8c548b6cc7/src/index.ts#L511-L522
[chrome-snapshot]: https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/df9c2410fd016eb67514afb07f5b2d8c548b6cc7/src/tools/snapshot.ts#L17-L87
[chrome-timeout]: https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/df9c2410fd016eb67514afb07f5b2d8c548b6cc7/src/tools/ToolDefinition.ts#L756-L770
[chrome-key]: https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/df9c2410fd016eb67514afb07f5b2d8c548b6cc7/src/tools/input.ts#L658-L675
[chrome-pages]: https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/df9c2410fd016eb67514afb07f5b2d8c548b6cc7/src/tools/pages.ts

[obs]: ../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/BrowserObservationTools.kt
[nav]: ../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/BrowserNavigationTools.kt
[bsearch]: ../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/BrowserSearchTool.kt
[history]: ../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/BrowserHistoryTools.kt
[inspection]: ../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/BrowserInspectionTools.kt
[interaction]: ../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/BrowserInteractionTools.kt
[node]: ../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/BrowserNodeActionTool.kt
[upload]: ../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/BrowserUploadTool.kt
[output]: ../../../tools/browser/src/main/kotlin/com/hilex/tools/browser/BrowserOutputTools.kt
[pw]: https://github.com/microsoft/playwright-mcp/blob/24f972d84083d56f87e95e41cf7dfa617b76f8a0/README.md#tools
[tabs]: https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/backend/tabs.ts
[navigate]: https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/backend/navigate.ts
[snapshot]: https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/backend/snapshot.ts
[find]: https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/backend/find.ts
[wait]: https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/backend/wait.ts
[keyboard]: https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/backend/keyboard.ts
[mouse]: https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/backend/mouse.ts
[files]: https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/backend/files.ts
[shot]: https://github.com/microsoft/playwright/blob/8124fc39233c4c349b9dbebd4abc4103738eae81/packages/playwright-core/src/tools/backend/screenshot.ts
[chrome]: https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/df9c2410fd016eb67514afb07f5b2d8c548b6cc7/docs/tool-reference.md#navigate_page
[gem]: https://github.com/google-gemini/gemini-cli/blob/47337ee168e88a99efc7a3f88fefcb539156d9e6/packages/core/src/tools/definitions/model-family-sets/default-legacy.ts#L413-L448
[fetch]: https://github.com/modelcontextprotocol/servers/blob/e849e7cd19678b358ec1cd0465a74e122b6443c1/src/fetch/src/mcp_server_fetch/server.py#L1036-L1113
[oai-req]: https://github.com/openai/openai-python/blob/2441cae4ec82c44782dfb392c57818489028784a/src/openai/types/responses/web_search_tool_param.py
[oai-result]: https://github.com/openai/openai-python/blob/2441cae4ec82c44782dfb392c57818489028784a/src/openai/types/responses/response_function_web_search.py
