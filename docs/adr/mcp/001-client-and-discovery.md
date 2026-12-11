# ADR-MCP-001: MCP Client、传输与工具接入

Status: accepted
Date: 2026-09-16; revised 2026-10-16
HXA: HXA-070, HXA-286, HXA-291
Deciders: Project owner（2026-10-15 要求按评审更新目标设计和任务；接受范围见 Decision，实施另计）

## Context

MCP 需要 Android 可运行的 Client 底座，同时保持 core 与外部 SDK 解耦。

## Decision

采用 io.modelcontextprotocol:kotlin-sdk-client，HTTP 使用 Ktor OkHttp engine；版本以依赖清单和锁文件为准，不依赖 umbrella/server artifact。extensions:mcp 对外只暴露 McpClientFacade、McpClientSession 与 Helix 值类型，SDK/Ktor/OkHttp/JSON-RPC DTO 保持内部。

Client 不声明未实现的 sampling、elicitation 或 roots。initialize result 是协商版本事实源，按 request ID 提取并同步会话快照和传输 header；缺失版本时失败并关闭资源，不猜服务端版本。

工具发现、搜索与会话曝光复用统一 Registry；启用/禁用在 schema、搜索、缓存和实际调用中一致，外部 hints 不能授予权限。模型按内置 [mcp-installer 指引](../../../extensions/skills/src/main/resources/mcp-installer/SKILL.md)预览和安装服务。用户配置连接、选择会话来源的步骤见[插件作者指南](../../development/plugin-authoring.md#直接复用外部包与市场目录)。

取消 Helix 自设的全局64工具数量上限及请求/绑定/manifest联动计数校验，不以另一固定全局数量替代，不静默截断最终集合。工具数量不等于上下文成本；已有上下文预检、Provider已知协议限制和manifest字节容量仍有效。实际工具绑定必须完整记录，无法容纳则明确失败，不删绑定掩盖超限。默认工具复用共享常用契约及已选原生插件preferred组，避免动作可见而观察不可见；模式、功能开关与用户禁用先于曝光选择，优先级不注册工具或扩大能力。具体集合由当前源码与授权任务定义，不设随实现变化的固定计数门禁。

`tools_search` 复用同一注册表，覆盖已启用的内置、MCP、A2A 工具；完整名称优先，再按名称/描述/来源/参数字段及宿主维护的中英文别名相关性排序。全关键词和完整词命中用于排序，不排除互补的部分匹配或词形片段。名称、描述、参数字段及元数据保留子串召回；词边界提升排序质量而非缩减可用能力，camelCase字段、中文和限定名称仍可检索。精确名称被禁用时不自动替换成另一能力。搜索自身不进入结果。每次请求提供当前准入快照的简短来源和类别目录。发现工作集仅对本会话有效；下一次模型请求重新校验版本、当前模式和可用性，过滤失效或已撤销的成员。

工具检索元数据由已注册 `ToolDescriptor.discovery` 声明：`category` 是可选用途分类，`keywords` 是有界检索短语；未声明分类时才按名称命名空间推导。独立短名由工具本身声明用途，不再由 App 维护另一份名称例外表。发布时冻结关键词集合，检索元数据不进入执行授权契约，也不能扩展能力或可调用范围。搜索索引同时读取输入 schema 的嵌套参数名称与描述；不索引用户参数值、默认值或任意扩展元数据。来源目录修订覆盖名称、版本、描述、schema 与检索提示，而非只看版本号。

全局检索是默认路径。模型可用用途、动作或注册名作 `query`，可选 `source`、`category` 精确筛选和 `limit`（可选正整数，默认 8；实际最多返回 16 项）。外部限定名 `mcp__<server>__<action>` 必须同时匹配已安装端点的别名或 ID 和完整动作。不同完整命名空间的插件共享端点简称时，先按当前会话准入、实时可用性和显式筛选排除不可用项，再按注册名稳定排序并应用 `limit`。所有命中使用同一 `matched/tools` 列表，每项包含执行注册名及来源。`limit=1` 仅限定返回数量，不证明唯一性。下一次模型请求按既有工作集预算暴露 schema；实际调用沿用原绑定、策略与审批。当前会话零命中返回 `no_matches` 和重试提示，保留仍有效的工作集。重试保留用户指定的服务；用途或动作词可以改写，可省略仅用于检索的类别。

近期成员采用64KiB估计schema预算，本次匹配和前置契约不因该软预算丢弃，超出实际上下文或manifest字节容量仍明确失败。MCP按来源组在16KiB估计schema预算内提前提供，超过成本的来源继续可搜索；不再有合计16/17个工具的数量突变。成本使用与请求相同的最终路径说明、展示元数据及规范化schema投影，加现有每工具32-token包络估算，不再按未增强的descriptor计费；MCP组先以含名称的原始字节下界跳过已超预算目录，避免为未选中契约提前触发模型投影验证。这些预算只决定哪些工具提前曝光。请求的输入占用、自动压缩触发条件和回复空间预留遵循[上下文压缩契约](../agent/002-context-compaction.md)。近期预算包含本次匹配成本，超过64KiB的单工具或能力组可能在下一次搜索后需要重新发现；该静态缓存不随256K上下文扩大，不应称作大窗口自适应优化。以上是当前有界启发式，不是模型精确token容量、权限规则或普遍最优值；基于真实任务对照和当前上下文约束继续评估。Byte估计与最终Provider/token口径区别保留，动态缓存不是Room恢复事实。进程重开重新发现；搜索和加载从不授予执行许可。

依赖排除 ktor-server-websockets 必须由 Client fixture 和 Android/R8 检查证明可行；升级后若依赖链变化重新评估。仅对明确的可选 JVM TLS provider/日志 adapter 做定点 missing-class 处理，其他错误保持门禁。

### 同源依赖与 Resources 消费（HXA-286/291）

工具前置组从可信、经校验的贡献元数据取得，默认曝光与按需发现共用同一规则，取代所涉来源名/工具名分支。按当前会话资格过滤后才能加载；缺失、循环或撤销不能被补依赖绕过。保持下一请求 Schema 生效和原绑定校验，元数据不产生执行许可。

[HXA-291](../../completion-records/HXA-291.md) 补资源列举、模板发现和读取的模型工具入口，优先采用 list_mcp_resources/list_mcp_resource_templates/read_mcp_resource。复用现有 SDK facade、连接/认证和会话生命周期，处理分页、URI/模板参数、大小、类型与来源引用；不是服务端 tools/call 的伪装。

资源正文与元数据区分，文本和二进制分别进入有界内容/产物路径，保持不可信来源。没有 Resources 能力的服务明确不支持；本增量不启用 Prompts 执行、sampling、elicitation、stdio 或 MCP Apps。Notion/Linear 已结案账号流程不作为新增资源验收前置。

### 本地 stdio 的现状与候选边界

Standard 与 Pro 均包含远端 MCP 客户端。Pro 的 `developer` 源集另有使用有界 JSONL 帧的 `McpStdioJobBridge`；包内 command/stdio 仍明确诊断为需要 Runtime。HXA-291 只补 Resources，不由此启用本地进程。

未来常驻接入需先确定真实目标 server、安装依赖、隔离/凭据 owner 和资源期限；复用原 Registry/Dispatcher 与 Runtime，不按每请求重启 Job 代替双向流。原安装 revision/command identity、实例 generation、连接/requestId 及取消/超时/真实退出分别绑定；stdout 协议、stderr 诊断、背压和有界关闭须按实际协议验证。只协商已实现能力；HTTP OAuth 凭据不会自动导入进程 env，外部服务请求和消息不能获得本地权限。具体进入条件归 [Harness 第 23.12 节](../../architecture/harness-refactor-plan.md#2312-插件管理与提示审查接续)，本节不授权新增 Runtime 产品。

## Alternatives considered

直接实现最小 HTTP/JSON-RPC 可减少 SDK 依赖，但需要自行维护 session、SSE、取消和恢复，仅在 SDK 无法满足 Android 条件时评估。采用 Server/umbrella 依赖扩大无关能力，不采用。固定失配的旧依赖不是兼容方案；需要升级时同步整个实际依赖链并验证。

## Consequences

同一主题使用一份有效契约，避免并行实现各自解释权限和生命周期。代价是实现、UI、数据与恢复需要一起验证；accepted 表示决定，不代表相关任务全部完成。

## Verification

本次为现行决策整理，不新增功能通过结论。实现范围与实际命令结果以[实施状态](../../development/status.md)、对应 HXA 及完成记录为准；修改本契约后须覆盖成功、失败、取消、边界和恢复，不能用文档门禁代替设备/功能验收。

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## Decision history — 2026-10-15

接受 HXA-286 的依赖元数据接线及 HXA-291 Resources 消费闭环；工具总量仍无 Helix 固定全局上限，真实搜索/资源能力与已交付认证分开验收。 本轮只更新设计与任务，代码和验收由对应 HXA 记录。

## References

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## Decision history

- 2026-12-10：`tools_search.limit` 表示模型希望获得的最多项数；省略时为 8，正整数超过 16 仍执行搜索，实际最多返回 16 项。零、负数和非整数仍拒绝。沿用 [Codex 的可选正数 limit 与按需工具发现调研](../../research/topics/agent-design-practice-2026-11-25.md)，16 是 Helix 的返回预算而非输入上界。这样请求 20 项不必重试，也不扩大会话工具曝光或授权范围。

- 2026-12-04：当用途搜索返回的工具不能完成任务时，基础提示引导模型按实现方式查找。Android 公共 API 对应 `code_javascript_run`，Linux 环境的命令对应 `bash`。模型沿用精确名称搜索，再按当前请求提供的 schema、执行环境和权限行动。依据是 Gemini CLI 在系统提示中点名通用 shell 的适用环境，以及 Claude Code 分别提供通用命令执行和延迟工具发现。两个运行环境的映射是 Helix 本地选择。此前两次真实会话连续搜索专用设备工具共七次，均未发现可用的原生脚本入口。[Gemini CLI 系统提示](https://github.com/google-gemini/gemini-cli/blob/v0.10.0/packages/core/src/core/prompts.ts) · [Claude Code 工具参考](https://code.claude.com/docs/en/tools-reference)

  API 36 Developer Debug 覆盖安装后，在两个全新完全访问会话中逐字重放原问题。型号和 Android 版本用例搜索三次，硬件平台用例搜索两次；两者最后一次搜索都包含脚本工具名，随后模型请求曝光其 schema，各执行一段原生脚本。回执与最终回答分别为 `sdk_gphone64_arm64` / `16` 和 `ranchu`，与 `getprop` 一致。完整 Debug 门禁通过。此次实测限于这两个问题及该模拟器。

- 2026-12-03：`tools_search` 的匹配项返回名称、描述、来源和类别。模型按下一次请求中提供的名称调用，版本选择、快照校验与审计由宿主完成。[Anthropic Tool Search](https://platform.claude.com/docs/en/agents-and-tools/tool-use/tool-search-tool) 以 `tool_reference.tool_name` 引用发现项，未命中时返回空引用；[OpenAI Tool Search](https://developers.openai.com/api/docs/guides/tools-tool-search) 按名称空间加载延迟提供的工具定义。Helix 保留来源与下一请求可用的提示，使同名远端动作和曝光时机可辨。

- 2026-11-26：模型可用单个用途查询发现工具，已知名称可直接查找。[Claude Code](https://code.claude.com/docs/en/mcp#scale-with-mcp-tool-search) 支持按需发现，[Codex 固定提交](https://github.com/openai/codex/blob/0c7362d121d1c7f69540262425fd4e2209fd8e8d/codex-rs/core/src/tools/handlers/tool_search.rs) 接受普通查询并限制结果，[Anthropic 托管搜索](https://platform.claude.com/docs/en/agents-and-tools/tool-use/tool-search-tool#response-format) 分别返回匹配引用或空列表。Helix 按查询条件给出恢复提示：保留用户指定的服务，防止改投同名动作；模型为检索附加的类别可去掉。具体提示、返回上限及下一请求加载时机由 Helix 定义。

- 2026-11-28（精确来源筛选）：`tools_search.source` 使用目录返回的来源 ID，去除首尾空白后区分大小写。分别注册的 `mcp:Notes` 与 `mcp:notes` 可以有同名动作，选中的来源被禁用时返回空集。自由文本仍可跨来源检索。Gemini CLI 和 Codex 均保留服务器与原工具的映射；大小写匹配是 Helix 目录身份的本地约定。[Gemini CLI v0.10.0](https://github.com/google-gemini/gemini-cli/blob/v0.10.0/packages/core/src/tools/mcp-tool.ts#L81-L100) · [Codex rust-v0.46.0](https://github.com/openai/codex/blob/rust-v0.46.0/codex-rs/core/src/mcp_connection_manager.rs#L350-L354)

- 2026-11-25（重名反馈复核）：对照 Claude Code 和 Gemini CLI 的命名空间、Codex 的多项排名和 Anthropic 托管搜索的多引用返回，跨安装实例共享可读别名时沿用普通结果列表。安装阶段继续阻止单份清单的重复端点，可能更新已有插件时允许选择更新目标或单独安装。独立端点有独立注册身份，简称重复无需全局拒装或自动重命名。来源筛选可缩小范围；展示上限不能用来推断用户选定了排第一的实例。竞品参数和安装语义的证据范围见[专题对照](../../research/topics/agent-design-practice-2026-11-25.md#工具搜索忽略用户给出的服务名)。

- 2026-11-25：两个 MCP 服务提供同名动作时，仅取限定名的动作段会让 `limit=1` 选中另一服务。限定搜索按已安装端点的名称与生成 ID 绑定解析服务，再匹配原始动作名。多个端点同名时，显式来源可消歧；名称仍有歧义、来源冲突、未知、禁用或未准入时均返回空结果。普通关键词仍可跨来源搜索，执行沿用原绑定和授权链。

- 2026-11-16：Owner要求对照主流Agent深度优化工具选择/定义，无旧版兼容要求。将分类与检索提示归属到已注册工具契约，补参数描述与嵌套字段检索；默认全局搜索、过滤无命中返回恢复提示，保留精确过滤与下一请求生效、原权限链。此变更改善发现可理解性，不预设真实模型效率收益；任务验收与指定工具覆盖继续分开。

- 2026-11-13（大窗口召回修正）：Owner明确未来以≥256K模型为前提、任务成功率和工具可用性优先。撤回上一轮全关键词硬过滤及英文词边界准入，保留它们的排序优势和原子能力组，部分匹配、词干和字段片段仍可达；精确名称与授权边界不变。不为小窗口另加策略，不凭空扩大默认常驻或引入固定全局工具数。最终投影成本与诊断继续保留，16KiB eager/64KiB recent仍是已知静态启发式，不宣称解决大型schema往返淘汰或真实模型成功率；以256K任务组合、160项默认能力、80KiB schema重新发现的JVM回归明确当前边界。

- 2026-11-13：Owner要求参考主流Agent实际改进工具加载。采用最终modelSchema成本统一计费、可用全关键词匹配优先和词边界匹配，保留中文/限定名称、部分匹配回退、完整能力组及全部原授权边界。对照[OpenAI工具发现](https://developers.openai.com/api/docs/guides/tools-tool-search)与[Claude工具搜索](https://platform.claude.com/docs/en/agents-and-tools/tool-use/tool-search-tool)的按需活跃集合原则，不复制原生deferred协议、不套固定工具数或常驻数量。默认工具组暂不整体隐藏；改变近期保留成本不等于扩大执行许可，也不声称已完成整上下文自适应工作集或真实模型成功率验收。

- 2026-10-16（现状与运行资格）：Owner 要求收敛后续文档。区分 Resources 元数据与正文消费、有限 stdio Job 基础与常驻协议服务；保持 291 独立范围。依据 [MCP transport](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports) 和 [lifecycle](https://modelcontextprotocol.io/specification/2025-11-25/basic/lifecycle) 明确未来双向流/协商/关闭及凭据前置，不宣称本次已经实现常驻 stdio。

- 2026-10-13：Owner要求优化工具发现误调用并直接复用外部插件。工具描述/Skill/历史中的名称仅是发现线索，调用以本次实际schema为准；tools_search版本4明确schemaAvailability=next_request，仍重验撤销/版本，不在同批或旧请求开放。其他宿主的mcp__限定名可按远端动作部分检索，返回Helix当前名称；不注册执行别名、不自动调度或重放。Browser观察描述就近提醒动作需先发现。实际模型收益与设备验证另计，主机契约不冒充遵循率。

- 2026-10-12：Owner授权实施完整工具优化，HXA-280切片3将替换窗口改为新发现优先、可用前置契约及有界近期保留；MCP提前加载按来源组成本，取消16/17数量阈值。Mobile Use只将ui_device改为发现，坐标动作发现同时加载可用截图/设备契约；其他默认组保持。保留撤销、原身份、取消和UNKNOWN不重放；有界真实对照及成本取舍记录在任务证据，不预报收益。

- 2026-10-12：HXA-280切片2采用注册事实的只读来源/类别/字段投影与宿主中文别名，tools_search新增可选过滤及来源输出，版本随契约更新；目录仅来自当前会话准入快照，撤销即时过滤。没有复制竞品代码或将远端hints用于权限/常驻优先级。

- 2026-10-12：Owner要求结合Codex、Claude Code和DSH重新设计并实施工具优化，明确取消没有充分依据的全局64上限。采用原子注册/模型投影分离、实际上下文与Provider约束、完整绑定和字节存储边界；不全量常驻或引入新的脚本执行域。研究与候选切片见[工具专题第 12 节](../../research/topics/tool-exposure-and-discovery-2026-09-29.md#12-2026-10-12-工具架构重新评估与优化设计)，实施与实际验证由HXA-280承接；后续窗口/目录策略在同一ADR更新，不由历史计数倒推当前默认集合。

- 2026-09-28：所有者明确授权优化工具数量与曝光。AndroidWorld 小样本发现64截断留下 `ui_click` 却丢掉 `ui_snapshot`，且旧搜索仅支持MCP。收敛为基础集合、已开启自动化组和统一按需发现；不增加上限，不改变 Dispatcher/approval/effect owner。证据见[公开评测试跑](../../evidence/development/public-agent-pilot-2026-09-28.md)。

- 2026-09-28：19项候选的skill-004轨迹显示基础启停需要多次发现，耗尽固定模型调用预算。将Skill读取/启停作为同一默认基础组，收敛到21项（有自动化会话30项）；安装、预览、移除仍按需发现，保持64上限和独立权限检查。

- 2026-09-30：所有者要求继续优化历史审查遗留项。搜索优先完整名称及名称关键词，零命中不再清空仍有效的加载窗口；仍重新过滤禁用、撤销和替换，不累加窗口、不放宽权限。MCP 16/17 曝光策略和 schema 成本预算留待后续。

- 2026-10-10：所有者要求按 HXA-251 对照建议优化，明确授权 API36 与现有 Qwen 有界多任务对照。采用通用 base/工具描述提示：相关能力组合检索、精确名称单工具、命中替换窗口、同会话不在一批并行多次搜索、仅使用下一请求实际 schema；执行前未曝光/绑定失效拒绝先重新发现，UNKNOWN 副作用仍先核查。窗口、排名、禁用/模式、授权、取消及重放不变；描述变化仍受契约哈希约束，不继承失效批准。主机门禁与三类各两轮有效严格对照候选 6/6、基线 5/6，支持本次提示选择，不能继承旧 3/3 或推断普遍收益；[HXA-252](../../completion-records/HXA-252.md)与[完整证据](../../evidence/development/discovery-guidance-2026-10-10.md)保留环境/夹具失败及边界。

### 2026-11-08 文本 Resources 实施边界

本轮加入每来源命名空间内的 `list_mcp_resources`、`list_mcp_resource_templates`、`read_mcp_resource` 宿主 descriptor，直接调用 Resources 协议，不调用远端同名 tools/call。复用 MCP origin、Registry、Dispatcher/egress、原调用身份、deadline、凭据和真实连接关闭；来源撤销在每次协议请求与结果返回前复核。Resources-only 服务允许空工具选择启用；不支持 Resources 的来源不注册入口。

每页最多 128 项/256 KiB，读取正文最多 64 块/256 KiB UTF-8，发现扫描累计最多 1 MiB/每类 16 页，超限明确失败。远端 cursor 不跨连接：宿主 continuation 绑定来源和类别，重连后有界重读前序页，校验元数据链 hash，再使用当前连接的新 cursor；前序内容变化要求重新发现，不静默继续。此方案无持久缓存，不承诺可变远端列表的原子快照。

读取在同一连接重验列举 URI 或简单标量 `{variable}` 模板，先使用有界动态规划检查形状，重复变量再用共享工作预算内的显式栈搜索校验绑定一致性，不使用回溯正则或声称任意重复变量匹配为多项式算法。其余 RFC6570 运算符尚不支持；URI 始终是该 MCP server 的身份，不打开本地 `file://`。文本返回包含来源、URI、内容 hash 和不可信标识；服务返回不同 URI、二进制、未发现资源明确失败。二进制产物、订阅/通知、Prompts、stdio、MCP Apps 不在此切片。

主机协议夹具覆盖分页重连/错来源/变化/边界、正文、模板、恶意模板、撤销、错误 URI、无能力、二进制拒绝、超限和取消。最终统一主机门禁由本轮收口补录；未运行真实 Resources 服务、设备 Resources 验证或实际模型下一请求消费，不将 SDK 调用成功视为这些验收通过。

模板匹配共享每次发现 16,777,216 个工作单元的计算预算，DP cell、绑定搜索分支与逐字符比较共同消耗，跨模板/页/阶段不重置；超额返回 `MATCH_BUDGET_EXCEEDED`。DP 每8行、绑定搜索每1024个工作单元重新检查来源/取消并 `yield`，让同事件循环的 deadline 生效，避免累积 CPU 阻塞。搜索只保留模板深度的显式栈与 URI 区间，不递归、不复制候选值、不建立无界缓存。

2026-11-08 契约补正：依据 [RFC6570 §3.2.2](https://www.rfc-editor.org/rfc/rfc6570.html#section-3.2.2)，简单标量允许空展开；非空展开只消耗 ASCII unreserved 字符或完整 `%HH` 单元，不允许原始 reserved/非 ASCII 字符，不能拆开百分号编码。变量名称继续仅支持 `[A-Za-z0-9_]+`，不声称覆盖 RFC6570 的点号/百分号编码名称或全部标量语法；文字中的百分号也必须属于完整 `%HH`，不得跨文字/变量边界拼接。相同变量名必须在各处匹配完全相同的编码片段（不做 URI 解码、大小写或路径归一化）；相邻不同变量及相邻重复变量仍支持。新增空值、编码边界、重复绑定、歧义预算与搜索阶段取消/撤销/deadline 回归；最终通过结果由统一门禁补录。

### 2026-11-12 二进制 Resources 产物路径

`resources/read` 使用类型化 Text/Blob 内容边界。Blob 在 SDK 接缝校验严格 base64、URI 与已发现请求一致，正文全批校验后才允许宿主发布；每次读取累计二进制最多 1 MiB，文本仍累计 256 KiB、最多64块。二进制内容版本为解码字节 SHA-256，文本沿用原 hashFields 契约，不混淆二者。

发布只接受宿主原始 session/turn，写入 App 私有工作区 output 的随机名称，复用原子写入、quota、内容探测和 Room artifact 注册。远端 URI、MIME 不指定路径、不成为执行资源或授权，不自动上传图像给模型。结果保留来源 URI、声明 MIME、不可信标识及内容 hash；二进制仅返回本机产物/路径引用，不将 base64 放入模型上下文。后续查看、导出、执行等仍走已有工具权限路径。

文件已保存但注册失败明确返回 `SAVED_NOT_REGISTERED`、已验证路径和 hash，不捏造 artifactRef、不回滚文件；取消或撤销仍不得伪称成功，已发生的文件效果保留并遵循现行 UNKNOWN/review。发布前和返回前复查来源，发布过程中复核取消/deadline；缺宿主发布接缝明确失败。

决策依据：[MCP 2025-11-25 Resources](https://modelcontextprotocol.io/specification/2025-11-25/server/resources) 定义 Text/Blob 及 application-controlled 消费；[Codex Resources handler](https://github.com/openai/codex/blob/main/codex-rs/core/src/tools/handlers/mcp_resource/read_mcp_resource.rs) 使用独立 resources/read、解析实际服务器/环境并保留来源。采纳来源绑定和独立协议操作，Helix 按移动端现有工作区/产物路径做有界物化，不照搬其他宿主协议 JSON 回填，也不复制参考代码。

### 2026-11-17 分页身份与错误反馈收敛

Owner 要求参考近期真实故障和竞品优化，不维护旧实现兼容分支。区分模型侧 Helix continuation 与协议侧 opaque cursor：模型首请求可省略或传空串；上游空串、空格仍原样回传，仅 null/缺失表示结束。来源身份（server ID、完整 endpoint）及列表类别由同一实现生成和校验，重连继续校验前序页；来源变化、格式错误、元数据变化、循环或超限明确失败，不静默重置、漏页或伪装结束。

本地 continuation 预检发生在联网和发送标记前，以稳定类型区分无效参数与来源变化，给出重新列举的可执行提示；确认未发生连接/发送的参数失败不进入 UNKNOWN/review。未知传输与取消保持原有事实边界，不按错误文字猜测；JSON-RPC 错误必须由实际 request ID 关联的响应证明，裸 SDK 异常不代表已收到回复。响应见证使用 SDK 0.15 的 RequestOptions 对象身份关联 wire request ID，SDK 升级必须重跑真实 HTTP 与并发乱序回归；已收回复不意味着无副作用，也不授权自动重放。服务已明确返回 `isError=true` 时，通过通用 typed failed-output 保留完整文本、结构化内容及截断引用，同时持久化为失败；不在 Dispatcher 解析 MCP JSON，也不声称远端没有产生任何效果。

依据：[MCP Pagination](https://modelcontextprotocol.io/specification/2026-07-28/server/utilities/pagination)、[Codex pagination](https://github.com/openai/codex/blob/main/codex-rs/codex-mcp/src/pagination.rs)、[OpenAI Agents SDK 工具错误反馈](https://openai.github.io/openai-agents-python/tools/#handling-errors-in-function-tools)。采纳 opaque/null 边界、显式有界失败与模型可修正反馈，不复制参考代码或移植新的固定限制。

验收以生产 `McpToolRuntime.caller` 加实际 HTTP SDK 夹具覆盖双列表三页、上游空串/空格、空页继续、跨来源/endpoint/类别、元数据变化和防循环；Bridge 回归区分本地未发送、服务明确失败和传输未知。先前真实 Luna 二进制消费通过仅证明其对应候选，不替代本次重构的集成门禁或设备验收；最终候选事实由当前验收记录给出。

- 2026-11-25（安装约束）：完整插件服务命名空间由[安装 ADR](../connectors/003-ownership-and-installation.md)保证唯一。搜索处理合法来源之间的简称和动作重合，不负责让相同完整命名空间并存；服务上线后才公布的重复动作在注册时拒绝。

### 2026-12-10 · 按请求方法返回参数修正建议

对已通过请求 ID 关联的 JSON-RPC `-32602`，客户端保留数值和原工具调用身份。`tools/call` 指引模型核对该工具的输入 schema；只有 `resources/list` 和 `resources/templates/list` 提示省略 cursor 以重新列举。其他方法提示检查本次请求的参数。依据来自本地发出的请求方法，服务端错误文本不参与分类。Gemini CLI 同样将工具错误送回对应函数调用，Helix 在本地补充方法相关的修正提示。JSON-RPC 定义该码为参数无效，MCP 的分页规范把无效 cursor 列为其中一种情形。[JSON-RPC 错误码](https://www.jsonrpc.org/specification#error_object) · [MCP 分页错误](https://github.com/modelcontextprotocol/modelcontextprotocol/blob/2025-06-18/docs/specification/2025-06-18/server/utilities/pagination.mdx) · [Gemini CLI 调用适配器](https://github.com/google-gemini/gemini-cli/blob/b05fb545ef78e1ce2a0a1680b095542011640b0a/packages/core/src/tools/mcp-client.ts#L778-L818)
