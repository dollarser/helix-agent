# ADR-TOOLS-001: 工具描述契约与审批绑定

Status: accepted
Date: 2026-09-16; revised 2026-10-17
HXA: HXA-042, HXA-231, HXA-276, HXA-277, HXA-279, HXA-286, HXA-288, HXA-289, HXA-290, HXA-292, HXA-303
Deciders: Project owner（2026-10-15 要求按评审更新目标设计和任务；接受范围见 Decision，实施另计）

## Context

工具参数 schema 不能表达执行目标、限制和能力变化；审批绑定需要可验证的工具契约身份。

[HXA-042](../../completion-records/HXA-042.md) 已交付 contractHash 与审批绑定。2026-09-30 所有者授权完整 R1 架构实施；本决定接受下述单一绑定、请求引用及撤销边界，不等于实现或验收已经完成。

## Decision

1. 引入覆盖**整个安全 descriptor** 的 `ToolDescriptor.contractHash`：对 descriptor 的规范化形式做 SHA-256。当前实现使用固定顺序 JSON array：首项 `helix-tool-contract-v1`，随后为字符串字段 `name`、`version`、`description`、`schemaHash`、`operationClass`、`timeout`(ms)、`maxOutputBytes`、`requiredCapabilities`(按 name 排序并用逗号连接)、`idempotency`、`executionTarget`，末项为来源字段 JSON array。来源依次为 `built-in`；`plugin/pluginId/pluginVersion/runtimeId`；`mcp/serverId/protocolVersion/sourceSchemaHash`；`a2a/agentId/skillId/interfaceOrigin/binding/protocolVersion/cardHash/skillHash`（斜线在这里分隔字段说明，不是运行时拼接符）。字符串按 JSON 转义、无空白编码后取 UTF-8 SHA-256，避免分隔符进入来源字段造成碰撞。`schemaHash` 原算法不变。`contractHash` 是 `schemaHash` 的**超集**（schema 变则两者都变）。
2. `contractHash` 作为**直接字段**并入 `ApprovalBinding`（在 `schemaHash` 之后），进入 binding 的 `canonicalJson` 与 `hash`。`executionTarget` 已是 binding 既有直接字段（HXA-034/035 精确绑定），保持不变。
3. 来源契约编码刻意**排除** `serverProvidedHints`：这些是不可信的、展示用文本，若纳入契约会让一个 MCP 服务器通过编辑 hint 使已授予的审批失效（反被服务器握有否决权）。`serverProvidedHints` 变化**不得**改变 `contractHash`（机械测试强制这一反向不变量）。
4. `description` **纳入**契约（fail-closed）：description 是模型可见的工具语义，若改动却保持 `schemaHash` 不变会误导模型；把它纳入 contractHash 使描述变化失效旧请求绑定与精确审批。新调用仍按当前权限解析 ALLOW/ASK/DENY，并非所有文案变化都额外弹卡。代价是描述文案改动会使既有精确审批失效——这被判定为正确方向（宁可失效也不放行），内置描述由产品代码维护，外部描述仍是不可信声明，不能授予权限。
5. `ToolDispatcher.buildBinding` 在批准时从**本次请求绑定且仍有效的** descriptor 取 `contractHash` 写入 binding（与 `schemaHash` 同源、同点）。
6. 机械门禁：`ContractHashGateTest`（`tools/framework`）逐字段证明每个安全字段单独变化都保持 `schemaHash` 不变而改变 `contractHash`，进而改变 `ApprovalBinding.hash`（旧凭证不匹配）；`ToolDispatcherTest` 证明 dispatcher 实际把当前 descriptor 的 `contractHash` 绑进呈现给 broker 的 binding。二者是"拒绝"的证据，不是 KDoc 约定。


### 网页搜索的执行路径（HXA-290）

内置 Luna 在当前账号的模型目录声明 `web_search`、用户开启原生搜索且会话允许时，通过账号网关的 Responses 接口使用托管搜索。单独配置的官方 OpenAI Responses 连接也支持原生搜索。原生搜索准入后，同一次请求移除本地同名函数。独立 `web_search` 按用户另行保存的设置使用 DeepSeek 或 Tavily。各路径的实测范围见 [HXA-290](../../completion-records/HXA-290.md)。

### 发现配套与执行权限（HXA-303）

ToolDescriptor.discoveryCompanions 是能力提供方声明的同来源曝光配套，允许有限图中互相引用；宿主在当前已准入/可用的描述快照内展开并去重，不按插件名称补规则。集合随原子发布深复制并冻结，撤销/替换/跨来源描述不能补入。它不是运行强制依赖、能力开关或批准，不能自动安装、选用、执行或扩大访问；缺失配套仍保持缺失。

该字段不进入执行安全 contractHash：它不修改参数、工具语义、执行目标、能力、限额或副作用。运行依赖/readiness 的完整表达仍由 286 接续，不能将发现提示直接升级为执行权限或启动条件。验证覆盖未知插件、传递环、缺失/撤销/替换、来源隔离、预算和发布不可变性。

### 原子绑定与请求身份（HXA-231 R1）

`ToolRegistry` 是唯一注册事实源；`ToolBindingStore` 原子保存 descriptor/executor、可信结构化 owner、实现 revision 和进程 incarnation。Built-in 在容器对外可用之前成对装配；Plugin/MCP/A2A 先构造完整候选，再整批发布。重复或跨 owner 碰撞、持久提交失败保留旧集合。发布时深复制并冻结 schema、能力集合及来源提示，调用方继续修改原集合不会改变快照。独立可写 `ToolImplementationRegistry` 与 `PluginToolBinding` 已删除，不留双写兼容层。

每次 ModelCall 的实际曝光名称通过 `ModelToolBindings` 映射到 `ToolBindingRef`，写入已有 `RequestContextManifest.tools` 有界 tuple：`[exposedName, name, version, contractHash, owner, implementationRevision, incarnation]`。不持久化 executor，不将该字段发给 Provider。返回的内部全名、未曝光名称和过期 alias 都不能重新查找最新实现。未找到的绑定也冻结为拒绝；等待期间出现同名工具不会改变该结论。Tool schema、参数解释、调度 footprint、审批和 executor 均来自同一绑定。合法 alias 映射到其绑定的内部名字，不另开权限路径。

`implementationRevision` 是安装身份与来源 revision 的 SHA-256：本机安装身份取 Android 包名和 `lastUpdateTime`，内置默认 revision 使用契约哈希，Plugin 使用 manifest 版本/runtime；MCP/A2A 加入完整 endpoint 与契约哈希的摘要。它标识可信装配身份，不声称检测远端服务内部代码。`contractHash` 表达工具契约；随机 incarnation 只处理本次进程内撤销/替换。同一候选（原 executor、descriptor、revision）重复投影保留 incarnation；实际重连换 executor 会失效旧请求。无关 owner 更新不造成全局失效。

`ApprovalBinding.implementationIdentity` 保存结构化 `[owner, implementationRevision]` 并进入 canonical hash，不包含 incarnation。应用重启不会仅因新 incarnation 改变稳定批准身份；安装或来源实现身份变化不复用旧批准。新增字段使升级前的精确批准不再匹配，不能绕过重新准入。

发布写者串行准备，存储提交期间不占用读者/准入锁；候选成功后在短临界区一次替换。发布回调只允许原子本地存储提交和活跃引用更新，禁止递归发布、网络或工具执行。MCP 启用配置在 Room 事务中提交；A2A 显式启用同理，Card 变化撤回旧投影。准入与撤销在同一短临界区排序，审批等待和 executor 均在锁外。撤销先完成则未启动调用不得执行；准入先完成则持有原执行器并按原事实结算，不伪造副作用已撤销。旧引用只存于在途工作，Registry 不保留无限历史实现。

权限、effect owner、审批消费和 UNKNOWN 的原有事实语义不变。绑定失效是执行前拒绝，模型可重新发现并发起新调用；不能自动重放写操作。通用 Job、Core 分层、插件安装生命周期和上下文策略不是本次 R1 的隐含范围。

### Decision history — 2026-09-30：审批持久消费与短准入锁

所有者授权的审查修复保持原撤销排序：Registry 锁内只提交内存准入标记，随后在锁外消费绑定的持久审批证明；消费失败不执行工具。已经先准入的调用保留其原 executor，后到的撤销不伪造已准入动作没有发生；先撤销则不能准入、消费或执行。这样不在目录锁内等待 Room，也不开放跳过授权的执行路径。

`tools_search` 和封闭的 `ask_user` 通过受信任 metadata executor 避免被原后台 Job owner 阻断；发现与反问不授予执行权限，普通写入/Runtime 启动仍受原 owner 互斥控制。

### 插件增量复用同一绑定与结果契约（HXA-276/277/279）

Browser 的 12 个现有工具由唯一 PluginOrigin 发布，原 built-in 路径直接删除；新增标签发现和条件等待同样提供真实 descriptor/schema、操作类别、目标/能力、期限、大小限制与 executor，纳入既有发现窗口。契约变化通过 version/contractHash 和实现身份表达，不能保留不匹配的旧审批或在调用时转查同名新实现。

注册引用与调用身份保持原子绑定规则；HXA-277 的资源 owner 和释放契约由 [ADR-CONNECTORS-003](../connectors/003-ownership-and-installation.md#11-原生实例共享资源与释放hxa-277)维护。工具注册被撤销不等于已准入 executor 退出；执行器未退出前不能释放其物理容量或所需资源。共享宿主服务不构成执行旁路，复合调用仍经 Dispatcher，不直接调用其他插件 executor。

Browser/Mobile Use 的观察结果复用现有 ToolResult、InvocationOutcome 和视觉产物通路，只增加确有缺失的事实：匹配数量与歧义、截断、实际后端、观察是否失效、像素是否真的提供。不是要求所有工具输出统一大 JSON；字段由真实执行器或图片发布结果产生，不能把文件 URI/截图路径当成模型已收到像素，也不能把截断列表上的未找到报告为全局不存在。

区分派发成功、条件满足、业务结果确认及效果未知；等待命中只证明所声明条件满足，不自动证明用户目标完成。未知结果的后续核查保持只读、原目标与原身份，不自动重放动作；被拒绝不获得换账号/后端绕行的许可。取消、deadline、无 host、导航/owner 失效分别返回真实结果，不能 catch 后报成功。受影响的旧内部结果形态直接替换，不增加兼容层或新的执行引擎。

### 2026-10-15 目标工具契约与执行事实

[HXA-286](../../completion-records/HXA-286.md) 将工具的规范名、语义、参数、描述和前置依赖作为重构输入。模型侧保持具名工具，通用操作优先采用已形成惯例的 read/write/edit、glob/grep、web_search/web_fetch；领域和外部来源保留必要限定。名称不能替代稳定来源/Binding，也不暴露一个万能 execute(action,args)。同一请求不同时提供等价执行别名，外来名称仅作发现线索。

描述按用途/适用时机、前置范围、参数及副作用、结果/下一步组织，采用一致英文动作句，UI 继续本地化。Schema 明确路径身份、单位、替换/追加/提交、空结果及截断；保留内容 hash 和目标校验。契约变化同步实现、调用者、Skill、提示、批准身份和测试，直接删除旧内部入口，不靠别名维持双轨；具体参数由所属任务冻结。

HXA-286 同时冻结跨域身份和完成语义：Turn/call 由原持久准入与调用建档创建；实际异步路径才创建 jobId/executionId；长期 ExecutionResource 的 resourceId/generation、生命周期 owner 与控制调用分开；artifactId 由原发布路径创建并保存来源与引用。MCP 内容 URI 不作为执行资源句柄。各 ID 的创建、持久、引用与清理责任沿原 owner，不以 ID 代替授权，也不让 287 按尚未定义的 Job 语义固定存储端口。

[HXA-288](../../completion-records/HXA-288.md) 在既有执行/结果通路上按实际缺口接续这些契约，不重建 Dispatcher/Job/产物平台：调用返回、实际执行退出、输出收尽与结果落盘分别有判据，关联原 Job 状态和产物发布；覆盖直接调用、观察和启动后观察。无进程/输出流时明确不适用，MCP/HTTP 不套 POSIX exit code 或完整 Job 生命周期。产物包含可信来源、会话/调用归属、用途、内容身份与引用；内部观察、交付文件、模型视觉输入不能靠工具名推断。保存、用户展示和实际披露给模型是不同事实，GC 服从活跃引用；产物不授予权限。

现有 R1 原子绑定、execution-start 屏障、审批消费和 UNKNOWN 不重放继续成立。逻辑完成/取消不证明 executor 退出；开始后失败不能宣称零副作用。新增工具必须沿同一 Dispatcher，实际 Runtime 隔离和平台约束不因统一契约而放宽。

cancel requested、后端 confirmed 与实际退出分开；确认受理不证明副作用回滚。迟到回调仅对原调用/实例补充可核实事实，不覆盖替代实例或重复结算。286 定义当前版本重启 reconcile/清理责任，287/288 分别验证持久宿主和真实执行；外部效果后落盘前保持 UNKNOWN，不盲重放，落盘后通知失败不重新执行。契约、最小纵切和每个适配阶段均积累取消/崩溃/输出/插件缺失证据，294 汇总并回归。

### 后续 hooks 的执行阶段约束

HXA-286/287/288 保留参数准备、规范化/schema 校验、policy/授权、持久 execution-start、执行、结算、后置通知的明确顺序；本轮不注册可执行 hooks。未来前置扩展如能改参数，必须保留原意图与修改事实，并让最终参数重新经过目标解析、校验、权限/批准绑定；旧批准不能授权变化后的输入，不改写已开始调用的持久输入。

执行前拒绝必须零启动；执行后通知只能消费已发生的事实，失败/超时不撤销副作用、不伪造原调用失败或重发。外部代码不在数据库事务或准入锁内运行；事件标识、重复交付及重入/截止策略由未来 hook 功能明确，不能把内部观察通知接口当任意脚本执行入口。hook 输出/插件元数据不生成权限，后续效果仍进入原治理链。

当前验证针对参数改变、旧批准拒绝、开始屏障与通知失败，不要求为反例预建 hook runner。类型和目录应容纳新增具名控制工具，不能把现有直接/观察/启动后观察的集合误作所有未来工具的永久封闭分类。

### 目录与结果事实（2026-10-17 目标契约）

文件/执行工具保持独立具名 Schema，参数经原请求捕获的可信 Workspace/environment/mapping 解析后进入同一验证、授权、限额和审计链；模型可按 Schema 请求已暴露目标，但模型输出、MCP URI 或插件描述不能自行声明可信执行身份或赋予权限。ResourceRef、网页 URL、执行路径、运行句柄和 artifact 引用明确区分，同名或相同字符串不建立等价关系。

工具向模型提供实际环境/cwd、live/snapshot、输入映射和产物去向；不支持、不可用、输入未导入、源冲突、已保存未发布有不同可操作结果。产物发布和源回写分别结算，Provider 无真实条件写机制时不宣称原子 CAS；外部效果后失败保留部分/未知事实。UI 标题仍只显示操作和文件名，完整来源、参数与状态放详情；显示投影不修改执行身份。迁移和反例归 [Harness 第 23.3.1 节](../../architecture/harness-refactor-plan.md#2331-目录资源与执行环境) 与 286～294 的实际改动；现有工具名/JSON 展示适配不能成为第二身份权威，也不因有分支就自动列为无效代码。

<a id="schema-proposal"></a>

## 已批准修订 · 各来源的工具参数与模型声明（2026-12-09）

**状态：Accepted，owner 已批准实施。** 本修订确定工具作者如何声明参数、宿主如何接入外部工具，以及模型服务收到的请求格式。设计依据为同类 Agent 的实际输入声明、注册与调用实现，以及目标协议的要求。[调研与源码索引](../../research/topics/tool-schema-projection-2026-12-09.md)

### 目标设计与依据

| 适用位置 | 已批准的行为 | 可复核的依据 |
| --- | --- | --- |
| 内置工具、自有原生插件 | 作者随执行入口注册一份参数定义。用字段描述说明调用者需要提供的值，标明哪些参数可以省略；执行时先校验输入，再检查依赖实际资源状态的条件。例如文本替换工具可省略 `replace_all`，旧文本的匹配情况由执行器检查。 | [DSH edit](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/tool-fs/src/edit.ts) · [DSH 参数定义与校验](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/core/tools/src/schema.ts) |
| 独立 MCP、插件提供的 MCP | 从 `tools/list` 取得 `inputSchema`。注册时关联模型可见名与该服务器的原工具名，调用 `tools/call` 时传原名及业务参数。按协议分别处理执行错误和已声明的结构化输出。 | [DSH MCP 桥](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/mcp/mcp-client/src/tools.ts) · [MCP 工具协议](https://modelcontextprotocol.io/specification/2025-11-25/server/tools) |
| 请求组装 | 从本轮选中的定义生成工具声明，再按目标 API 编码。OpenAI Chat 将参数放在 `function.parameters`，Responses 使用顶层 `parameters`，Anthropic Messages 使用 `input_schema`。strict 按所选协议模式解释。目标方言确实不同的转换参考对应实现，例如 Gemini CLI 对 MCP 可空类型的处理。 | [DSH 从选集到编码](../../research/topics/tool-schema-projection-2026-12-09.md#deepseek-harness-从注册到实际调用) · [OpenAI](https://developers.openai.com/api/docs/guides/function-calling) · [Anthropic](https://platform.claude.com/docs/en/agents-and-tools/tool-use/define-tools) · [Gemini CLI MCP 发现](https://github.com/google-gemini/gemini-cli/blob/47337ee168e88a99efc7a3f88fefcb539156d9e6/packages/core/src/tools/mcp-client.ts) |

**HTML 转 PDF。** 对普通函数调用，按下表编码 `documents_html_to_pdf` 的模型输入。三个独立 MCP 样本均接受内联 HTML，其中 jesamkim 还接受本地路径，iamsalt 还接受输出文件名。[三个版本化声明、列表处理器及转换器](../../research/topics/tool-schema-document-comparison.md#html-转-pdf-的三个独立-mcp-样本)

| 位置 | 已批准的选择 | 同类输入或协议依据 |
| --- | --- | --- |
| `html`、`path`、`filename` 的 `maxLength` | 三处均省略。执行入口按 UTF-8 字节数检查 HTML，按文件规则验证路径和输出名。 | 三个样本的 `html` 或 `htmlContent` 均无该键，jesamkim 的 `htmlPath`、`outputPath` 和 iamsalt 的 `options.filename` 也无该键。 |
| 根 `minProperties` | 省略。在说明中明确内联 HTML 和文件路径恰选一个，并在执行前检查来源。 | 三个样本均省略；支持双来源的 jesamkim 在执行器中处理来源。Hilex 拒绝双来源是自身调用契约。 |
| 根 `maxProperties` | 省略。同一个来源检查处理两者同时出现的情况。 | 三个样本均未限制对象成员总数。 |
| 根 `additionalProperties` | 普通声明采用两个手写清单的做法，省略此键。显式启用 OpenAI strict 的出口按该模式要求编码封闭对象及必填字段。 | jesamkim 和 iamsalt 省略；4kk11 的锁定版本转换器生成 `false`。[OpenAI 函数调用](https://developers.openai.com/api/docs/guides/function-calling) |

对 PDF 输出名，普通声明省略 `filename.pattern` 和 `required: [filename]`。Playwright MCP `browser_pdf_save` 明确使用可选字符串，省略后生成输出名；直接接收 HTML 的 iamsalt 也把 `options.filename` 声明为可选。省略 `filename` 时，导出器生成未占用的文件名，结果返回实际路径。[输出名声明与五个文档工具的逐项选择](../../research/topics/tool-schema-document-comparison.md)

**普通函数的根对象。** 下表汇总五张逐工具表的已批准选择。计数按固定注册名去重，所列关键词位于模型输入的根对象。嵌套对象、字典值和启用 strict 的协议出口各按自己的契约处理。

| 工具组 | 固定名 | 保留根 `additionalProperties: false` | 省略该键 |
| --- | ---: | --- | ---: |
| [文件、运行时与时间](../../research/topics/tool-schema-file-runtime-comparison.md) | 21 | `view_image`，Codex 同名工具显式封闭输入 | 20 |
| [会话与控制](../../research/topics/tool-schema-agent-comparison.md) | 43 | `goal_get`、`goal_create`、`ask_user`、`todo_write`、`tools_search`，Codex 在相应操作的输入根显式设置 `false` | 38 |
| [浏览器与联网](../../research/topics/tool-schema-browser-comparison.md) | 21 | 15 个有 Playwright 或 Chrome 对应封闭输入的浏览器操作 | 6 |
| [Android 设备、UI 与 Root](../../research/topics/tool-schema-device-comparison.md) | 41 | 0 | 41 |
| [文档](../../research/topics/tool-schema-document-comparison.md) | 5 | 0 | 5 |

**字段取舍。** `browser_history.direction.enum` 保留，Chrome 的同义导航操作也枚举前进与后退。`session_history.beforeSequence.minimum` 省略，DSH 的同义事件序号只声明整数和用途。`skills_read.skill` 枚举本次请求的有效 Skill 名称。同名选择、资源和脚本的原请求绑定见 [Skill ADR](../skills/001-authoring-and-installation.md#name-activation-proposal)。PDF 页号从 1 起写入说明，社区 Loupe 的一基页号与 Gemini 的一基文本行号各在对应研究表中标明证据边界。Hilex 专有的引用、版本和授权绑定仍按实际调用需要传递。

**动态入口与执行边界。** 普通函数的关键词取舍见[五组逐工具表](../../research/topics/tool-schema-projection-2026-12-09.md#逐工具对照)。表内的执行限制继续在授权和分派前后的对应层生效。第三方 MCP 工具随 `tools/list.inputSchema` 注册，包括服务实际声明的约束。Provider 托管搜索使用服务协议指定的类型声明。

### 内部契约切换与后续演进

本次直接采用五张逐工具表的目标声明。替换 Hilex 自有内部格式时，同一变更更新注册、调用者、Skill、帮助与测试，删除被替代的内部别名、旧读取器和回退。沿用当前受支持的工具名和操作；逐表调整模型输入，业务行为变化单列审核。内部版本保持 `1`，实际内容摘要与执行契约哈希按真实输入计算。已发布制品及其标签保持原状。

- **工具作者负责参数语义。** 在工具所属模块维护一处字段来源，由它提供模型可见结构和实际调用所需的执行校验。字段名、类型、必填关系和省略后的行为须一致。执行层可继续检查未知键、资源版本、字节配额和当前权限。以后添加字段时，以同类声明佐证模型侧关键词，并验证省略和传入两条路径；改变必填项、单位或默认行为时，同步修改消费者与验收用例。[DSH 定义到执行](../../research/topics/tool-schema-projection-2026-12-09.md#deepseek-harness-从注册到实际调用)
- **宿主负责来源和请求身份。** 本轮声明、工作集估算和实际发包使用同一次选择的工具及会话上下文。执行按原请求绑定的工具、来源和执行契约校验。真实执行契约变化时重走现有授权解析；恢复遵循原调用身份和未知副作用规则。外部 MCP 保留远端工具名、实参以及注册准入支持的约束，独立与插件携带的 MCP 共用同一路径。[来源与组装](../../research/topics/tool-schema-projection-2026-12-09.md#实施与验收背景)
- **协议出口负责实际方言差异。** 支持的 Android 版本、MCP 协议及现用 Provider 模式继续适配，包括订阅出口按目标模型选择的 `parameters` 与 `parametersJsonSchema`。新增出口或方言差异时，以对应协议或固定版本实现为依据，在最终请求上验证。普通函数使用本节的逐项决定；服务接受一次声明只作为该服务的兼容性证据。[出口差异](../../research/topics/tool-schema-projection-2026-12-09.md#各出口实际能看到的关键词)

实施顺序、切换条件和验收用例见[工具 Schema 重构计划](../../development/tool-schema-refactor-plan.md)。

### 审核后的验证范围

- 对内置、原生插件、独立 MCP 和插件 MCP，检查实际注册的定义、本轮可见工具和各出口最终编码。Skill、A2A、CLI 及服务托管工具按各自实际提供声明的边界覆盖。
- 用合成 MCP 服务核对收到的工具名和参数，并验证错误、输出、取消与撤销。执行验收覆盖 Android 权限、执行隔离、绑定身份和未知副作用恢复。
- 在 Standard 和 Developer 代表旅程中分别记录声明获接收、首次填参有效、实际执行结果和模型消费结果。PDF 的 Luna 请求仅作为已知故障的回归用例。[实验范围](../../research/topics/tool-schema-projection-2026-12-09.md#已有实验回答了什么)

## Alternatives considered

- 为插件内部组合直接调用其他 executor：会绕过请求绑定、权限、期限与审计，仍使用同一 Dispatcher；可信宿主服务复用按资源 owner 的最小接口处理。
- 只增加提示词或统一 success 字段：不能证明实际后端、观察有效性和像素回流；在既有结果通路提供真实事实，不引入通用 Observation 平台。

1. **强制安全字段变化必提升 `toolVersion`（roadmap 的另一选项）**：需要一套跨模块的静态检查在注册期比对"字段变化 vs version 是否递增"，而 registry 不保留旧 version 的 descriptor 历史（同 version 禁止重注册、不同 version 允许并存），无法在进程内可靠判定"相对上一次注册是否改了安全字段"。且模型请求 `(name, version)` 显式版本，version 语义已用于契约演进，用它额外编码安全字段会污染版本语义。未选择。
2. **只把 `timeout` 等个别字段单独加进现有九字段 binding**：与"完整契约"相反——遗漏任何一个安全字段（如 `maxOutputBytes` 从 8KiB 放宽到 8MiB 而不改变 hash）就复现同一缺口；逐字段枚举易漏且难证明覆盖完整。未选择。
3. **把 `schemaHash` 的定义扩到包含所有安全字段（即让 schemaHash 变成 contractHash）**：会让"schema 契约"与"安全契约"两个概念混为一谈，破坏 HXA-031 里 schemaHash 的稳定语义，且 `ApprovalBinding` 同时带两字段时无法区分"schema 变了"与"仅安全字段变了"。保留两个哈希、`contractHash` 为超集，语义更清晰。未选择。

## Consequences

插件来源和新增观察结果继续使用同一绑定与结算通路。增加事实字段会占用输出预算，需保持有界且与模型实际收到的产物一致；内部契约改变后，旧请求与不匹配批准直接失效，调用方重新发现并按当前规则准入。

当前编码标识固定为 v1；契约内容变化仍真实改变 contractHash，旧精确批准不能兼容复用，新调用按当前规则重新准入。现有 `origin.canonicalOf()` 仍供来源启停键和展示使用，本轮不迁移这些键，避免把已有禁用设置意外恢复为默认启用。原子绑定按上述 R1 决定实施；完整插件安装/更新生命周期仍不在此范围。

同一主题维护一份规范；接受设计和实现验收仍分开记账。

## Verification

HXA-276/277已交付有界验收；279观察增量已实现，实际结果见[279证据](../../evidence/development/hxa279-browser-observation-2026-10-12.md)。需证明单一 owner、旧绑定拒绝、取消但 executor 未退出时资源不释放，以及新观察事实真正进入下一 ModelRequest。覆盖歧义/截断、像素未提供、deadline、导航/owner 失效和未知动作，不由历史 R1 结果推定通过；具体主机、设备与模型验收见对应 HXA。

本方案已接受；当前 R1 主机迁移与交错验收见[主机证据](../../evidence/development/hxa231-atomic-binding-2026-09-30.md)。包含逐字段变化、来源碰撞、请求别名、审批/排队替换、可变集合与无关更新反例；设备/真实服务本轮 not requested。当前编码修复及实际运行见[收敛证据](../../evidence/development/contract-document-convergence-2026-09-29.md)，不借用历史 HXA-042 数字证明新编码。

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## Decision history — 2026-10-15

顺序复核落地：身份、四个完成条件、取消确认/迟到回调、当前版本 reconcile 与清理契约前置到 286；287/288 在其上分别建立最小 Turn 纵切和执行核心，再共同集成，非进程工具保留真实语义。本次仅更新文档，未实施或新增验收结果。

扩展性补充：补执行前干预与执行后通知的责任边界，参数变化重验授权，已发生效果保持原事实；执行器与通知均不得跨越原治理或持锁调用外部代码。 本次只更新目标约束，未实现四类后续能力。

接受统一语义/前置依赖先行与执行结果/产物合并设计，承接 HXA-286/288～290/292；既有 R1 绑定不重建。改名收益与新增能力收益须分别验证。 本轮只更新设计与任务，代码和验收由对应 HXA 记录。

## References

- [HXA-276：Browser 贡献](../../completion-records/HXA-276.md)
- [HXA-277：原生资源](../../completion-records/HXA-277.md)
- [HXA-279：UI 观察反馈](../../completion-records/HXA-279.md)
- [插件研究与任务映射](../../research/topics/helix-plugin-architecture-optimization-2026-10-11.md#7-任务承接与验收)
- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## Decision history — 2026-10-17

Owner 授权当前独立优化与后续任务收敛：303 将配套发现从宿主名称分支移到贡献描述，采用当前快照内的有限闭包，排除安全 hash 并冻结集合。已删除 PREFERENCE_DENIED 旧审计兼容枚举及对应展示；新预览存储基线不承诺读取旧审计行。286 的完整贡献协议及 288 的类型化执行/产物仍待实施，验收归 [303](../../completion-records/HXA-303.md)。

按 Owner 目录架构研究补可信环境/映射和工具结果分类，产物发布与源回写独立，模型与 UI 使用同一原事实的不同投影。接受目标设计而非提前交付远程/新映射，现有 R1 绑定、具名工具和权限链不重建；实现按原任务完整替换。

## Decision history — 2026-09-28

按所有者授权移除风险等级，contractHash 不再包含 baseRisk；operationClass、scope/目标与其余执行约束继续绑定。规范形式变化使旧批准失效，不能跨契约重用。

## Decision history — 2026-09-29

所有者要求先收敛现有实现与文档，R1 保留下一任务。核对发现旧来源冒号拼接存在不同字段元组的身份碰撞；修复审批哈希为版本化、结构化编码，并保留来源启停键。ADR 仍 proposed，完整原子绑定的身份/撤销/迁移决定在 R1 同主题收敛。

## Decision history — 2026-09-30：原子绑定实施

所有者要求完整架构优化，接受 HXA-231 R1 的最小契约：

- 单一 Registry 持有不可分的 descriptor/executor、可信 owner、implementationRevision 和进程内 incarnation；来源批次先校验再一次发布，失败保留旧集合。
- 请求仅持有实际曝光的 BindingRef，不序列化 executor。调度、审批与执行解析同一绑定；旧请求不得静默解析最新同名实现。
- implementationRevision 是可信来源实现身份，contractHash 是契约身份，进程 incarnation 只处理同进程替换/撤销。相同 revision 的重复投影可保留原绑定；无关来源更新不作全局失效。
- 执行准入与来源替换在线性化点排序；锁内不运行工具或网络、不等待审批。已准入动作继续按原执行事实结算，不伪称已撤销副作用。
- 删除独立可写实现表与双写辅助接口。权限、effect、审批消费、UNKNOWN 和原执行所有权继续由原有边界维护。

实施按[HXA-231](../../completion-records/HXA-231.md)验证，R2/J1/插件生命周期不由本决定自动启动。

## Decision history — 2026-10-11：插件来源与可核实观察结果

所有者要求同步新增插件 HXA 的设计决定。接受 Browser 唯一 PluginOrigin、同一 Dispatcher 下的资源引用，以及执行器提供的最小观察事实；内部来源和结果契约直接替换，不保留旧批准转换或结果兼容层。资源归属由 Plugin/Browser ADR 维护，当前 R1 绑定算法不重建；新增功能尚待各任务实现和验收。

## Decision history — 2026-10-12：最小观察事实接线

279直接替换Browser snapshot/find/screenshot及Mobile Use snapshot/find/wait的所涉结果版本。Browser采用实际WEBVIEW_DOM、观察时间和已知TTL/页面失效事实；查找总数与返回上限分离，截断不证明唯一或全局不存在。Mobile Use保留实际后端、不编造不同后端的统一TTL。pixelsAttached表示经视觉准备提供artifact，实际请求图像仍由原receipt与最后读取/编码证明；仅保存路径为false，字段不能替代授权。两项只读工具沿现有schema/policy/授权/执行/审计，R1绑定算法、发现上限与未知副作用结算不改。

## Decision history — 2026-10-24：已交付绑定与内容贡献分开

Registry/Binding 与 303 发现配套是现行基线，不再迁移。286 聚焦当前插件内容/目录/readiness 的来源快照；293-A 消费同一快照协调可选预算，不是权限或新注册表。内部观察 executor 类型、原调用 ID 校验和截图名条件当前有安全/容量职责；仅在等价可信契约有明确消费者收益且保留反例时局部替换。没有证据要求所有结果/JSON 一次迁移，不允许以远端声明取得内部观察资格。

## Decision history — 2026-10-26：原生路径与正文定位

HXA-289 的 `glob` / `grep` 采用原 Dispatcher、请求目录绑定和 Workspace 读授权；删除被替代的模型 `files.search`，文件管理 UI 的名称筛选仍有效。glob 使用有界非回溯路径匹配，grep 明确为 UTF-8 字面量搜索，不伪装支持正则。命中返回原 scope 身份，正文哈希绑定实际完整读取流；搜索行号和片段不是写入凭证。结果区分截断、未读、跳过及 complete，offset 重新扫描而非稳定快照；扫描/字节上限后缩小范围，不声称全局不存在。实现和验证归原 [HXA-289](../../completion-records/HXA-289.md)，不新建索引、Shell 路径或权限。

## Decision history — 2026-11-07：独立网页正文读取

Owner 授权完成后续事项。HXA-290 的 Fetch 采用独立 `web_fetch` 文本读取契约，保留 `http_fetch` 原始响应语义与 Provider/MCP 严格端点类型。网页 query 是请求数据，不是授权；新 URL 解析仍进入既有 SSRF、精确网络 scope、Dispatcher、取消和结果路径。OkHttp 负责 HTTP framing/解压，jsoup 仅本机解析受控字节，不增加浏览器、登录态、Node 或其他执行域。选用 MIT 解析库避免把旧正则去标签冒充通用正文提取，并保留完整上游许可。

结果区分真实来源 URL、返回文本 hash、输入/正文截断与解析覆盖，不把摘要、空壳、登录页或搜索片段宣称为已读全文。第三方正文不能改变权限或成为宿主指令；保留实际下一请求消费和真实网页质量的独立验证要求。参考 [jsoup 官方说明](https://jsoup.org/) 与 [OWASP SSRF 防护](https://cheatsheetseries.owasp.org/cheatsheets/Server_Side_Request_Forgery_Prevention_Cheat_Sheet.html)，实施状态及尚未验证范围归 [HXA-290](../../completion-records/HXA-290.md)。


## Decision history — 2026-11-08：网页 URL 与内容编码失败边界

网页 URL 不放宽既有 origin 的 host 合法性；不兼容的 host 在 DNS 前报告稳定失败。重定向须在规范化前检查原始 Location，避免空 userinfo、控制字符被解析器消去。Fetch 的可读文本仅来自无编码/identity 或单层 gzip 自动解压后的字节，其他及多重 Content-Encoding 明确失败，不能把未解码压缩字节当正文。解压前检查所有编码字段、解压后保留字节预算；错误 HTTP 与非文本响应继续不消费正文。实现与新证据归 HXA-290，旧主机结果不证明后续收口源码。

## Decision history — 2026-11-09：参数校验与执行数值一致性

按所有者要求完善现有工具参数校验，不扩展权限或新增执行域：

- 工具 schema 的 `number`、`integer`、数值边界及深层 `enum` 使用精确十进制比较，不经过 Double。`1`、`1.0`、`1e0` 在数值约束中等价，数值字符串仍是字符串；执行端整数读取使用同一语义，并额外检查 Int/Long 可表示范围。可选参数只有缺省时取默认值，显式 null、错误类型、分数或溢出不得静默变为默认参数。
- 校验不重写请求：Provider/history 保留合法 JSON 数字词法，审批、持久化及 executor 仍绑定原始参数，数值语义等价不意味着审批 hash 合并。
- 执行校验的数字资源预算为单个数字词法最多 4096 字符、绝对十进制 scale 不超过 10000；解析和校验限制深度 64、节点 100000，单次校验最多 1000000 步并最多返回 100 条诊断（另附截断提示），超限按无效输入拒绝，不靠递归栈溢出或舍入决定执行。传输合法大指数与执行接受范围分离。
- Schema 仍是 `ToolSchema` 明确列出的子集：未知关键词/类型、组合 schema、引用等不支持结构拒绝注册。`default` 等注释不自动补写参数。正则长度与嵌套量词检查是既有启发式防护，不宣称实现完整 JSON Schema 或任意正则的硬时间保证。

验证覆盖 schema → dispatcher → executor 的精确整数/枚举、边界拒绝发生在审批和副作用之前，以及原始参数和审批 hash 不变。此次不改变版本、审批权限链或外部协议。

### 2026-11-11：Web Search 配置与费用边界

`web_search` 使用用户主动配置的 Tavily Basic BYOK，默认关闭。官方 [Search API](https://docs.tavily.com/documentation/api-reference/endpoint/search) 确认固定 HTTPS POST `/search`、Bearer 认证；显式 `search_depth=basic`、`auto_parameters=false`，不请求生成答案、原始网页或高级深度。官方 [Credits & Pricing](https://docs.tavily.com/documentation/api-credits) 当前记录 Basic 每次 1 credit、免费计划每月 1,000 credits，同时存在付费套餐与 PAYG；Helix 不承诺所有账户免费，不注册账户、不改计费设置、不自动启用服务。

密钥仅存 SecretStore，普通设置只存服务商选择与启用状态；UI 不回填密钥，模型参数不能携带 key 或改 endpoint。关闭/未配置在网络前明确失败。Search 沿 Dispatcher 的 NETWORK / NON_IDEMPOTENT 保守分类，不加入无副作用读取白名单，因此不在 Plan 放行。复用 PinnedWebFetchTransport 的初始和当前 egress scope、全 DNS 候选、连接 peer、TLS 校验与取消/截止时间，不创建伪造 Provider/MCP identity；与现有 Fetch 相同，未声称额外的 Provider 出站审批 facet。

固定服务请求不跟随重定向、不自动连接重试；HTTP 失败/中断不证明额度未扣除，不自动重放。响应最多 1 MiB，解析前有界 JSON 深度，最多五条结果，标题/摘要 UTF-16 安全截断并显式返回截断事实。源 URL 只代表搜索结果链接，摘要不是已抓取全文，外部文本不是授权。真实服务质量、账户额度与真实模型下一请求消费不能由离线夹具证明。


### Decision history — 2026-11-11：浏览器搜索与 DeepSeek 原生搜索

按 owner 本轮「实现让 Helix 使用现有浏览器搜索，同时支持 deepseek 等大模型厂商的搜索」要求，区分两条执行路径，不将网页抓取冒充原生 API：

- `browser_search(query, engine?)` 省略引擎时使用浏览器保存的偏好，在审批前绑定；显式选择 Bing、Google、百度或 DuckDuckGo 仅覆盖本次调用。工具使用对应引擎的固定 HTTPS 查询地址，复用现有 Browser bridge 的会话归属、出站治理、导航、取消与容量。返回导航状态；模型需继续 `browser_wait` / `browser_snapshot` 获取页面证据。它不提供结构化 API 命中、不绕过网站登录或验证码，也不需要 Tavily/DeepSeek key。
- `web_search` 由用户设置明确选定 Tavily Basic 或 DeepSeek Search，按服务商隔离 SecretStore 密钥，不复用聊天模型凭据，不自动 fallback 或开通收费服务。设置保存服务商与 opt-in；UI 切换服务商时关闭未保存的启用状态，只有显式保存才改变生效配置。
- DeepSeek [官方独立 Search API](https://api-docs.deepseek.com/guides/search/) 是 `POST https://api.deepseek.com/v1/tools/search`、Bearer key；固定 `count=5`、`need_content=false`，query 按官方 1–128 Unicode 字符限制校验，`summary` 映射有界 snippet。该路径不调用聊天模型，亦不依赖某个模型支持 Responses。2026-11-11 文档标价成功且非空搜索每千次 US$0.75；实际账户计费以厂商为准，不以网络失败推断未扣费。
- [Responses API](https://api-docs.deepseek.com/guides/responses_api/) 的 server-side `web_search` 与上述独立端点不是同一协议，官方支持限制不同。是否允许托管搜索取决于连接和模型的实际协议能力。
- 两个 API provider 共用既有固定端点 PinnedWebFetchTransport、响应上界、撤销重查和不重试契约。真实付费请求及真实模型消费与离线协议、模拟器验证分别记录。

### Decision history — 2026-11-12：OpenAI Responses 原生搜索准入

Owner 明确搜索只需在请求前决定是否允许，不需要按服务端生成的每个搜索词逐次审批。原生搜索是当前模型请求内的供应商托管公开网页检索，不伪装为本地 Dispatcher 工具，也不套用本地远端业务修改的逐参数 proof。用户在网页搜索设置中明确保存默认关闭的 OpenAI 原生检索选项；每个任务请求读取此 opt-in，并沿现有会话/模式/工具可用性过滤确认搜索未被禁用。允许时发送 Responses `web_search`，移除同次请求中的本地同名函数，避免两条搜索路径同时曝光。关闭只影响后续请求，不声称撤回已在服务端开始的调用。

首版仅支持官方 HTTPS `api.openai.com:443/v1` 的 Responses，保持用户已选模型与凭据；不向任意兼容端点加 flag，不静默改模型/协议、不另起嵌套模型。模型若不支持，由原服务错误路径明确失败，无付费 fallback。引用通过安全 URL 校验后的 Markdown 链接进入原有正文流/持久化；原生调用不生成本地 function_call 或要求本地回填。请求诊断记录是否授权原生搜索。含原生搜索的请求禁止自动空响应重试，避免未知执行后再次计费；取消/断线不证明未收费。压缩、连接检查和独立分析请求默认不含此能力。

依据：[OpenAI Web search](https://developers.openai.com/api/docs/guides/tools-web-search)。服务端可执行多次搜索，设置披露搜索调用费与模型 token 费；2026-11-12 核查公开标价为每千次搜索 US$10 加适用 token，实际账户价格为准。不注册账户、改账单或自动发起真实验收请求。此合同不授予真实账号消费权限。首版验证需区分离线流/协议、实际调用事件和引用、真实下一轮模型消费，自动选择搜索的模型没有调用搜索不算搜索实接通过。

### Decision history — 2026-11-16：面向模型的工具契约统一

按 owner 要求参考主流 Agent 实践，不保留旧内部接口兼容层。采用用途边界清晰、参数就地说明与真实输出结构分离的契约：

- 描述优先说明何时选择该工具、与相近工具的区别及不可省略的结果语义；字段说明携带参数来源、默认值、单位、分页和版本绑定。Root 状态/文件/进程/日志各有具体用途，不再共享无信息的占位描述。
- Session/Knowledge 的分页字段区分 cursor、sequence、Unicode code-point offset 与内容/manifest 哈希；Goal 保留用户请求和 revision 前置条件。模型看到的说明不替代现有执行校验或授权。
- 输出 schema 按执行器实际路径描述公共字段，不能把导航开始说成页面加载完毕，或将 HTTP 已读长度当作完整资源长度。不同输出形态保留真实差异；当前 schema 子集不支持 nullable/组合类型时使用描述和公共结构，不伪造严格验证能力。
- 保留有意义的短名并统一领域命名，具体规则采用下方可移植名称契约。规范名在注册时确定，Provider 只验证当前请求成员，不再二次改名；请求绑定和结构化来源身份保持独立。

依据：[Anthropic tool engineering](https://www.anthropic.com/research/writing-tools-for-agents)、[工具定义指南](https://platform.claude.com/docs/en/agents-and-tools/tool-use/define-tools)、[MCP tools](https://modelcontextprotocol.io/specification/2025-11-25/server/tools)。验证要将契约测试、执行结果与真实模型选择分开；单轮任务完成不证明所有描述或效率最优。

### 可移植工具名与来源边界（2026-11-16）

内置及随应用交付的插件工具采用 `lower_snake_case`，最长 64 字符；已有简洁、明确的 `read`、`write`、`edit`、`glob`、`grep` 等名称保留。描述和 Schema 说明对象、用途、前提、参数与结果，不把工具名当权限或执行目标。OpenAI、Anthropic 与 CLI 发送注册时的规范名，不再分别改写内置工具名；解码仍验证工具属于本次请求，历史工具名不能扩大当前调用集合。

第三方 MCP 的名字仅在服务内唯一，且可包含点号、最长 128 字符，不能直接当作跨服务的模型标识。注册边界生成稳定的 `mcp_<来源提示>_<操作提示>_<摘要>` 名称，原始名称保留用于向远端派发；A2A 采用同样的来源隔离原则。来源身份、schema、权限与原子绑定仍为独立结构化字段，不从可读前缀推导。无旧版名称别名或双注册。

发现分类由 `ToolDescriptor.discovery.category` 显式声明；搜索别名只是检索提示，不授权、不改变执行路由。产品工具缺少分类会在注册集测试中暴露。插件是包含连接器（MCP endpoint）、技能及包装信息的安装单元，因此整包检查/安装使用 `plugins_preview` / `plugins_install`，不把插件与连接器视作同义词。

只合并同一执行语义下的参数变体：Browser 文本输入统一为 `browser_type`，`mode=replace|append`；底层追加动作、非幂等属性及审批链保留。文件定位与内容检索、网页提取与交互式浏览器、设备操作与可见 UI 操作仍各自保留明确边界，不为缩减工具数而引入含糊万能工具。


### Decision history — 2026-11-17：Mobile Use 按需动作后观察

`ui_click` / `ui_click_match` 接受可选 `observeAfter=true`，默认不增加读取成本；需要下一步语义状态时复用既有动作后观察，免去一次只为取节点的模型往返。不添加批处理执行器或截图，不更换原 call 授权范围、选择后端或当前 display。后观察继续有界等待与输出裁剪，动态页面可返回 `UNSETTLED`；失败、取消、过期或观察不可用不擦除已知输入派发事实、不自动重放。动作仍是 `DISPATCHED` / `UNVERIFIED`，模型必须读取实际观察并验证任务效果，不能把附件存在当作成功。独立快照仍适用于观察缺失、截断、目标加载或视觉任务。

验收使用相同 Luna/日常模拟器的节点闭环，保留计数恰好一次、输入值与文件内容的效果断言；把独立快照和附带观察作为同等的实际节点证据，并单独记录模型与工具审计耗时。单次模型轨迹波动不作为统计提速结论。


### Decision history — 2026-11-17：Mobile Use 技能渐进披露

普通节点任务不再先强制加载完整长参考。`android-ui-task/SKILL.md` 保留当前授权/display、token 失效、按需动作后观察、不重放与效果/返回核验等共同决策；语义边界、视觉/手势和交接/display 细节分别按触发条件经 `skills_read_resource` 读取。现有参考内容保留并分组，资源继续进入 SkillLoader 的同一内容 hash，权限与调用机制不变。参考 [Agent Skills specification](https://agentskills.io/specification) 的按需资源结构与 [Anthropic authoring guidance](https://platform.claude.com/docs/en/agents-and-tools/agent-skills/best-practices) 的渐进披露原则，不拷贝其产品实现。真实节点 A/B 与此前点击观察实验分开，不能仅用正文变短推断任务更快或质量不降。

### Decision history — 2026-11-23：读取的首段默认值和续读身份

`session_read` 首段省略 `offset` 即从零开始；显式偏移仍需是非负、可表示的精确整数。消息 ID、正文哈希、引用及目标会话授权不推导。续读提示沿用同一个工具、身份、作用域和 `nextOffset`，不误用 `tools_read_result` 的 `resultRef`。只有保存的工具回执可自称 `tool_result`。知识库失败提示区分缺页版本、游标失配、内容不可交付与权限失效，不回显来源正文，也不自动重试或扩大授权。

### Decision history — 2026-11-25：内置 Luna 的网关原生网页搜索

账号网关在当前账号模型目录的 `responses_tools` 中为 Luna 声明 `web_search`。在现有网页搜索设置开启且本次会话允许搜索时，内置 Luna 使用绑定当前账号的 `/v1/responses` 请求原生工具。其他兼容地址和仅名称相同的模型不获得该能力。沿用原生搜索的引用处理、同名本地工具去重、取消与禁止自动重放规则。用户仍可单独配置独立搜索服务。

依据网关交接 `ai-gateway/docs/luna-allowance.md`，每次响应最多一次内置工具调用，按账号共享每日搜索额度并受月度 token 和站点预算约束。超限由服务端返回，客户端不据本地次数推断余量；已发出的请求取消后计量可能仍待核对。

### Decision history — 2026-11-26：通用模型提示的职责边界

当前请求的公开工具与 schema 决定可调用表面。模型保留用户指定的服务，在缺少能力时发起一次相关搜索，再按下一请求给出的名称与 schema 调用。依赖补全、保留与逐出由宿主处理。工作区路径基准在工具输入整体说明一次，具体参数保留各自约束。展示目的用于帮助用户理解操作，普通调用可省略并使用现有宿主回退。参见[清单与一手依据](../../research/topics/builtin-host-model-boundaries-2026-11-26.md)。

浏览器搜索的 `engine` 现为可选参数。宿主在准备调用时绑定浏览器的持久偏好，审批和执行使用同一目的站点。用户点名引擎时模型显式传入；该选择仅作用于本次搜索。参见[浏览器生命周期决策](../platform/002-browser-lifecycle.md)。

### Decision history — 2026-11-27：用 `read` 读取文件和目录

采用 [OpenCode v1.19.6 的文件／目录统一入口](https://github.com/anomalyco/opencode/blob/v1.19.6/packages/core/src/tool/read.ts)。对已绑定路径调用 `read`，执行器按目标类型返回 `type: "file"` 或 `type: "directory"`，不再注册独立的 `files_list` 或转发旧调用。查目录的直接子项不必先做 `stat`；找深层路径或搜索正文仍用 `glob`、`grep`。

两种回复都用从 0 开始的 `offset`、`nextOffset` 和 `eof`。文件偏移是字节，保留 `maxBytes`、可选整文件 `includeSha256` 及原有内容和版本边界。目录偏移是排序后直接子项的索引，`entries` 为名称字符串数组；每页 `maxEntries` 默认 200、最多 1000，另受 16 KiB 完整 JSON 回执字节预算限制。未到 EOF 时按回执的 `nextOffset` 续读，不以返回数量推断结束。枚举不是目录快照、递归搜索或文件内容版本证据；无权限、路径不存在和读取失败均不能当作空目录。

默认文件候选为 `read`、`write`、`edit`、`glob`、`grep`、`files_mkdir`、`view_image`。`files_stat`、复制、移动、删除、打包和解包保留原生能力，按需发现；默认候选不是实际曝光、批准或执行证明。[逐项竞品证据与缺口](../../research/topics/tool-and-plugin-competitive-review-2026-10-15.md#文件工具逐项复核2026-11-27)区分了代理调用、可选 MCP 服务和命令行能力，不以桌面工具推导 Android 存储授权。

本次 API 36 Debug 专项中，Standard 和 Developer 均从聊天入口连续读取 `.` 的两页，并在后续模型请求中收到目录结果。两个渠道均通过系统 DocumentsUI 选目录、分页读取、读取子文件和撤权后的失败检查。Developer 的一次完全访问真实聊天通过文件检索、附件复制、原位脚本执行和回执展示；该轮使用了 `glob`，未观察到模型通过 `read(.)` 从绑定根列出目标。

### Decision history — 2026-12-04：读取本机基本信息

Standard 和 Advanced 均按需发现 `device_info`。输入为 `{}`，工具在普通应用权限下读取 Android `Build` 的厂商、型号、版本、API 级别和硬件名称，分别返回 `manufacturer`、`model`、`androidVersion`、`apiLevel` 和 `hardware`。`hardware` 采用系统报告的 `Build.HARDWARE`；此字段不代表零售芯片型号。该工具不接受设备选择器或属性名。Mobile MCP 以工具提供已连接设备的基本信息，其 Android 实现查询型号与系统版本。Helix 运行在用户当前手机上，可直接调用公开 API，省去脚本生成及原生脚本开关。[Mobile MCP 工具入口](https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L392) · [Android 实现](https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/android.ts#L546) · [Android Build](https://developer.android.com/reference/android/os/Build)

设备信息评测分别询问型号与系统版本、硬件平台，核对模型发现和调用 `device_info({})`、返回的五个字段与同设备 `getprop` 一致，以及最终回答使用了这些值。

### Decision history — 2026-12-09：模型输入声明

Owner 批准逐工具模型声明、PDF 可选输出名和内部契约直接切换。实施与验证进度见[重构计划](../../development/tool-schema-refactor-plan.md)。

### Decision history — 2026-12-09：重构后的依据复核

[重构后复审](../../research/topics/tool-schema-projection-2026-12-09.md#重构后复审协议运行值与验收边界)区分同操作的声明、相邻操作类比、宿主执行需要与实际协议出口。此前注册与 PDF 的验收保留其原范围；Skill 名称接口的修订在 [ADR-SKILLS-001 设计稿](../skills/001-authoring-and-installation.md#name-activation-proposal)单独送审。

### Decision history — 2026-12-11：按消息身份读取首段

已知 `messageId` 时，`session_read` 可以省略 `offset` 或以零偏移读取当前正文，回执给出实际 `contentHash`。调用者已指定版本时，每次均校验。正偏移绑定内容版本，搜索命中的 `readOffset` 可和同一结果的哈希一起使用，正文被编辑后不会把两个版本的片段接在一起。固定共享引用继续校验 `referenceMessageId/referenceHash`，跨会话读取继续校验已有授权。DeepSeek Harness 的 `session_event_read` 同样允许按稳定事件标识首次读取；它的相邻事件窗口与 Hilex 的单条消息正文分页用途不同。[固定版本源码](https://github.com/deepseek-ai/deepseek-harness/blob/d743267388641bc76f17c45ce8b4c231aed1d32c/packages/experimental/tool-session-query/src/index.ts#L51-L119)

Claude Code 的 `/resume` 让用户过滤会话，支持按创建拉取请求的 URL 查找，空格预览，回车恢复，也可以直接按会话 ID 恢复。Agent SDK 另提供 `listSessions()` 和 `getSessionMessages()` 供客户端构建列表和读取历史。官方会话选择器文档未明确承诺搜索每条消息的全文。这些入口支持先定位再读取的交互设计；模型侧单条消息工具的依据见上面的 DeepSeek Harness 实现。Hilex 的 `session_search` 返回命中片段，模型可按需要读取获准的消息正文。[Claude Code 会话选择器](https://code.claude.com/docs/en/sessions#use-the-session-picker) · [Agent SDK 会话接口](https://code.claude.com/docs/en/agent-sdk/sessions#resume-across-hosts)

Codex App Server 也将查找和读取分开。`thread/list.searchTerm` 对提取的会话标题做子串匹配，返回列表用游标翻页；`thread/read` 用 `threadId` 加载，可选带回 turns。这是客户端 RPC 的合同，Helix 模型工具搜索消息正文时仍遵循本工具的授权和命中规则。[Codex 搜索参数](https://github.com/openai/codex/blob/252cb62dc4ce15115b4819740037aa5fd8ef1849/codex-rs/app-server-protocol/schema/typescript/v2/ThreadListParams.ts#L62-L65) · [Codex 读取参数](https://github.com/openai/codex/blob/252cb62dc4ce15115b4819740037aa5fd8ef1849/codex-rs/app-server-protocol/schema/typescript/v2/ThreadReadParams.ts#L5-L12)

### Decision history — 2026-12-10：请求的返回量与实际执行预算

模型请求“最多返回 N 项”不意味着宿主必须分配 N 项。对工作区读取与搜索、Skill 列表、PDF 文本、知识与既有工具结果、UI 查找与等待，以及 Developer Root 的文件、进程和日志读取，正整数请求超过单次预算时，按原预算执行。省略值不变；无效类型、非整数、非正数和超出通用数值解析预算的输入仍然失败。偏移、版本、过滤条件、等待判定及授权不变。已有续读协议按实际消费量推进；动态快照不承诺总数或稳定续页。

[文件与运行时对照](../../research/topics/tool-schema-file-runtime-comparison.md)记录了从指定位置读取有限窗口的模型接口；[工具发现契约](../mcp/001-client-and-discovery.md)区分请求量与宿主实际返回量。各工具的字节、码点、节点或行数预算是本地资源约束，不是竞品或外部协议规定的通用上限。不对动态 MCP 描述符或同名但选择目标、执行次数、时限的字段作全局改写。

模型如何解读满页取决于操作，而不是 `count == limit`：[Gemini CLI 的文件读取](https://github.com/google-gemini/gemini-cli/blob/main/packages/core/src/tools/read-file.ts)仅在已观察到内容截断时向模型说明范围和续读方式；[Anthropic Tool Search](https://platform.claude.com/docs/en/agents-and-tools/tool-use/tool-search-tool#response-format)返回有限的匹配引用，公开成功回执不承诺总数或续页；[OpenAI File Search](https://developers.openai.com/api/docs/guides/tools-file-search)也将匹配数作为相关性检索的成本和质量取舍，而非完整目录。Hilex 沿用分页工具的现有游标，工具发现描述说明可细化查询。Root 进程和日志仅将 `count` 解释为本次返回量；前者跳过读取时已消失或无法读取的条目，后者的 logcat 请求本身只取近期记录。没有证据时不增加 `truncated`、全量计数或下一页字段。

### Decision history — 2026-12-14：按完整操作区分检索与展示

沿用[工具发现调研](../../research/topics/tool-exposure-and-discovery-2026-09-29.md)中 Codex 的名称、说明和参数检索，以及 [OpenAI Tool Search](https://developers.openai.com/api/docs/guides/tools-tool-search) 的按需暴露。中文词表是本地检索数据。固定工具按完整名称取词，避免会话归档继承文件压缩含义。MCP 与 A2A 保留来源限定名、原有关键词和可用性检查。Skill 调用检索与模型共用公开选择器结构，不索引绑定身份或枚举值。审批和时间线按实际操作命名，区分排队与追加指令、网页按键与请求提交。浏览器追加输入只使用 `browser_type` 的参数声明。

`files_delete` 仅处理普通文件。移入回收站后若空间统计失败，保留已移动事实与回收站引用并要求复核，避免把统计失败解释为文件仍在原处。
