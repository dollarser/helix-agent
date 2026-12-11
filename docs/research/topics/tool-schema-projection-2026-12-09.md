# 工具参数从注册到模型请求：实现与协议调研

2026-12-09。问题是同一个工具的源定义、模型声明与执行校验应如何分工。直接背景是普通对话因同请求中的 PDF 工具声明被拒绝。五组对照表中的“当前”和“待审”记录重构前的实现和送审时的建议。最终采用的规则见 [ADR-TOOLS-001 已批准修订](../../adr/tools/001-descriptor-contract.md#schema-proposal)。

## 证据与适用范围

| 来源和层次 | 可复核行为 | 对 Hilex 的意义 |
| --- | --- | --- |
| Gemini CLI 自带工具 | `read_file` 用路径和起止行表达读取请求；实现从工具定义取参数声明，并按模型解析声明。 | 字段名直接表达用户操作；行号起点、范围等放在参数旁。模型适配可与执行入口分开。[read-file.ts](https://github.com/google-gemini/gemini-cli/blob/47337ee168e88a99efc7a3f88fefcb539156d9e6/packages/core/src/tools/read-file.ts) |
| Gemini CLI 的 MCP 客户端 | 发现时先做包含/排除过滤，对可空双类型做目标方言转换，再以 `parametersJsonSchema` 提供声明；单项发现异常可记录并继续。执行保留 `serverToolName` 和调用参数，远端 `isError` 有独立处理。 | 外部定义进入模型时确有适配先例。转换具体取决于目标协议；Hilex 自身不能校验的源约束仍由现有注册准入处理。[发现](https://github.com/google-gemini/gemini-cli/blob/47337ee168e88a99efc7a3f88fefcb539156d9e6/packages/core/src/tools/mcp-client.ts) · [执行](https://github.com/google-gemini/gemini-cli/blob/47337ee168e88a99efc7a3f88fefcb539156d9e6/packages/core/src/tools/mcp-tool.ts) |
| Claude Agent SDK 的进程内自定义工具 | `@tool` 接受简写的类型字典或完整 Schema，`create_sdk_mcp_server` 将其作为 MCP 工具提供。完整描述能带业务约束；简单参数不要求作者维护两套完整 JSON。 | 插件作者应能复用结构定义。SDK 的进程内实现不能作为改变 Android 执行隔离的依据。[SDK 实现](https://github.com/anthropics/claude-agent-sdk-python/blob/57b4e4bec917aa2f040e0c4d904b121759abe55e/src/claude_agent_sdk/__init__.py) |
| Codex MCP 配置 | 支持按工具启用/排除、审批配置以及必需服务器的就绪要求。该文档没有规定统一裁剪正则。 | “已安装”“会话可用”“当前发送给模型”要分别检查。[Codex MCP](https://developers.openai.com/codex/mcp) |
| OpenAI 与 Anthropic API | OpenAI 函数参数支持 JSON Schema 子集，显式 strict 对对象封闭性、必填字段有额外要求；Chat 和 Responses 的外壳及默认行为有差异。Anthropic 的用户工具使用 `name/description/input_schema`，示例把单位、枚举放在参数上；额外输入示例消耗上下文。 | 结构化约束与自然语言各有用途。明确选用协议模式、检验实际请求；不要把某服务的 strict 或示例字段设成所有服务的默认值。[OpenAI](https://developers.openai.com/api/docs/guides/function-calling) · [Anthropic](https://platform.claude.com/docs/en/agents-and-tools/tool-use/define-tools) |
| MCP 2025-11-25 工具协议 | `tools/list` 提供 `inputSchema`，可附 `outputSchema`；服务端校验实际输入。声明结构化输出时结果要满足输出契约。`listChanged` 支持更新；协议错误和工具执行错误分别表达。 | 服务端义务、Hilex 本地可验证范围和模型服务接受度是三个判据。来源与输出约束应保真。[版本化协议](https://modelcontextprotocol.io/specification/2025-11-25/server/tools) |

上述源码链接固定到查阅的提交，MCP 协议链接固定到规范版本。未发现证据支持“主流 Agent 普遍删除所有 pattern”，或“兼容 OpenAI 接口意味着接受相同 JSON Schema 方言”。JSON Schema 的 `pattern` 描述字符串匹配，关键词本身不规定由模型执行。[JSON Schema 字符串规则](https://json-schema.org/understanding-json-schema/reference/string)

## DeepSeek Harness 从注册到实际调用

以下均核对官方仓库同一提交 `4b399c39a6d1479cd84ca591b4d7c88e24d38a96`。证据来自源码，本次没有运行 DSH 或测量它的模型成功率。

| 环节 | 该版本的行为与可采用的做法 |
| --- | --- |
| 自有工具与原生插件注册 | 文件插件在 `ctx.tools.register(defineTool(...))` 同处声明 `edit` 的字段及实现。`file_path`、`old_string`、`new_string` 必填，`replace_all` 可省略，执行解析时取 `false`。旧文本须匹配、空新文本表示删除等语义由工具说明和实现承担。Hilex 可在工具所属模块一次定义参数，并在执行处检查依赖文件内容的条件。[edit](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/tool-fs/src/edit.ts) |
| 从字段到校验 | `defineTool` 把各字段上的 `required: true` 汇总为对象的 `required`，并在调用作者的执行函数前检查参数，失败抛出 `ToolArgsError`。默认值注解不会改写实参。该简写的隐式根对象允许额外属性，嵌套对象显式指定开放性；这只说明 DSH 这条入口的默认值。Hilex 应按工具真实接收的字段决定开放性。[定义与校验](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/core/tools/src/schema.ts) |
| 当前模型可见声明 | 注册表保存定义。原生 executor 的 `describe` 按选中的定义调用 `projectToolSchema`；`assemble` 汇集并复制参数。已核对的 DeepSeek Messages 编码器从这里取 `name`、`description`，把 `parameters` 写入 `input_schema`，按需写 `defer_loading`。由此可直接采用注册定义→本轮选集→协议编码的职责顺序。[注册表](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/core/tools/src/index.ts) · [原生 executor](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/core/tool-executor-native/src/index.ts) · [组装](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/core/system-prompt/src/index.ts) · [最终编码](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/llm/llm-deepseek/src/serialize.ts#L160-L166) |
| MCP 发现与执行 | 桥将列举的 `tool.inputSchema` 作为 `parameters`，未在此处重建字段或补默认值。对模型使用按服务器区分的公开名，调用 `client.callTool` 时使用原 `tool.name` 和参数对象。取消信号传入调用，MCP 工具报错和成功结果违反 `outputSchema` 分开处理。桥会把 null 或原始标量参数替换成空对象；这项容错不能证明实际输入合法。Hilex 继续在授权前拒绝形状错误的输入。服务端按 MCP 协议校验入参，不能从原生 `defineTool` 推断外部工具也经过同一包装器。[MCP 桥](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/mcp/mcp-client/src/tools.ts) |

DSH 与 Gemini CLI 都保留远端调用名和调用参数；两者在 MCP 声明转换上存在具体差异。DSH 桥直接采用远端输入结构，Gemini CLI 在发现阶段转换目标方言不接受的可空表示。Claude Agent SDK 也支持作者只写一次参数结构。这些实现足以支持复用源定义、按目标编码和保留调用身份；没有依据为 Hilex 再设计通用关键词裁剪表或要求所有工具改用新的声明语言。

## 重构后复审：协议、运行值与验收边界

下表保留首次重构完成、按名称调用 Skill 落地前的复审观察。按模型能发现并填写什么、授权时校验了什么、最后送给外部服务或交给模型什么分别核对。五组表是对固定名的盘点；一个字段标有参考来源，不足以推导整个操作已采用该客户端的用法。

| 环节 | 本次复核与判据 |
| --- | --- |
| Skill 名称和预算 | 已实现的重名复合值在目录被裁剪时无法从分页列表直接取得。Gemini 专用激活声明给有候选的名称设置枚举，Codex 允许选择器保留同名项。[Skill 设计稿](../../adr/skills/001-authoring-and-installation.md#name-activation-proposal)给出取舍。当前工作集用空候选估算、请求用实际候选，两者仅因公开字段与名单无关而同价。引入名称枚举时必须把同一候选传到估算入口，并验证裁剪及零候选。[工作集](../../../app/src/main/kotlin/com/hilex/app/mcp/ToolDiscoveryWorkset.kt) · [请求装配](../../../app/src/main/kotlin/com/hilex/app/chat/ChatRequestAssembler.kt) |
| MCP 入参到 SDK | 本地以十进制精确判断 `integer`，SDK 适配则依次尝试 `Long`、`Double`。合法整数 `9223372036854775809` 走浮点分支时丢失精度；高精度小数也有同类边界。远端原名有直接依据，任意获准数值无损送达的结论应撤回。修复验收应检查合成服务实际收到的 JSON 数值，覆盖嵌套和普通数值。[数值准入](../../../tools/framework/src/main/kotlin/com/hilex/tools/framework/ToolJsonNumbers.kt) · [SDK 转换](../../../extensions/mcp/src/main/kotlin/com/hilex/extensions/mcp/McpSdkContentMapping.kt) |
| MCP 方言与输出 | 2025-11-25 规定省略 `$schema` 时默认 2020-12；现有输入适配只在显式声明时处理 `format`，同一合法日期字段可走不同的准入路径。应按协商版本对照显式／省略的同一工具。服务声明 `outputSchema` 时，服务端 MUST 保证符合，客户端 SHOULD 校验。当前远端声明进入来源摘要，宿主 descriptor 校验自己的结果封装，尚缺成功返回但 `structuredContent` 违反远端声明的端到端反例验证。错误结果、缺结构化结果和有效结果要分别检查。[版本化协议](https://modelcontextprotocol.io/specification/2025-11-25/server/tools) · [输入适配](../../../app/src/main/kotlin/com/hilex/app/mcp/McpToolSchemaAdapter.kt) · [结果封装](../../../extensions/mcp/src/main/kotlin/com/hilex/extensions/mcp/McpDynamicToolBridge.kt) |
| Provider 和注册身份 | Chat、Responses、Anthropic、Codex 订阅与 Antigravity 的宿主编码可逐出口检查。Antigravity 的受限 `parameters` 分支保留的 `enum` 值可能包含对象，公开 Google Schema 的枚举项为字符串；实际订阅端点对该形状的响应待测。注册快照递归复制、展示覆盖不改变执行契约哈希有实现及回归用例。101／131 和 21 项根封闭由两渠道注册断言支持；它们不能证明全部字段在每个 Provider 的兼容性或填参质量。[Google Schema](https://ai.google.dev/api/caching#Schema) · [受限出口](../../../runtime/cli-app/src/main/kotlin/com/hilex/runtime/cli/app/AntigravityRequest.kt) · [快照测试](../../../tools/framework/src/test/kotlin/com/hilex/tools/framework/ToolDescriptorTest.kt) |

### 五组逐工具表的抽核

| 组别 | 已核实的边界与应重审的具体字段 |
| --- | --- |
| 文件、运行时与时间（21） | Codex `view_image` 有同操作普通函数根封闭的直接声明。`bash.files/artifacts.items` 借用批量文件读取的 `paths`，`jobs_await.handles.items` 借用等待子 Agent 的 ID；这些只能佐证数据表示。四项 Filesystem 引用止于作者的 Zod 注册，最终 `tools/list` 的根关键词仍待核实。[逐项与固定源码](tool-schema-file-runtime-comparison.md) |
| 浏览器与联网（21） | Chrome 明确枚举历史前进／后退。上传对应元素与文件列表有[直接定义](https://github.com/ChromeDevTools/chrome-devtools-mcp/blob/df9c2410fd016eb67514afb07f5b2d8c548b6cc7/src/tools/input.ts#L582-L607)，`pageUrl`、`sha256` 的模型可见性、必填性及说明位置须按本地授权绑定分别论证。截图文件名也不能证明下载建议名应如何声明。[逐项对照](tool-schema-browser-comparison.md) |
| 设备、UI 与 Root（41） | [长按时长](https://github.com/mobile-next/mobile-mcp/blob/d1e946953e533dfa047932b2b1b998fe944323e7/src/server.ts#L858-L869)的 1–10000 ms 有同动作依据，共享 `ui_gesture.pattern.durationMillis` 却影响更多模式。`root_log_read.maxLines` 的上游上界为 10000 个日志条目，本地上限为 500 行；同一关键词、单位和具体数值要分别核对。41 项根省略是本地结果，作者未写该键不能证明所有 SDK 最终出站都省略。[逐项对照](tool-schema-device-comparison.md) |
| 会话与控制（43） | DSH 的目标更新 `revision/action` 和待办条目有同操作声明。`plan_submit.steps[].additionalProperties: false` 借用了 Codex 进度更新条目的封闭设置，DSH 审阅入口接收文本，两者无法合证结构化计划提交的条目必须封闭。Skill 激活还有前述 Gemini 的同操作反例。`settings_apply.reasoning` 可从 `settings_inspect` 取得当前组合支持的取值，属于用途说明缺口，未测得失败率。[逐项与固定源码](tool-schema-agent-comparison.md) |
| 文档（5） | Playwright 的 PDF 输出名可省略有直接源码。Gemini 文件读取的根形状不能同时证明文档检查、裁区渲染、Office 编辑的根关键词。社区裁区和页码只支持其具体工具的单位、值和执行语义；Hilex 编辑版本哈希与定位须以自身执行契约说明。Loupe 允许一份文档处理成功即读取，即使所属作业仍在运行。[逐项与固定源码](tool-schema-document-comparison.md) |

## 实施与验收背景

下列本地观察记录迁移前的实现，供回归对照。目标设计的依据见前文的上游源码和协议。

1. **注册与启用。** `ToolRegistry` 原子发布 descriptor 与 executor。插件有独立来源；插件携带的 MCP endpoint 仍走 MCP 注册。`McpToolSchemaAdapter` 对显式 2020-12 声明作有限适配，只在 Schema 节点处理 `format` 注解，保留来源摘要。A2A 使用宿主任务输入结构与卡片绑定。不能凭插件包名或工具名前缀判断参数归谁维护。[注册契约](../../adr/tools/001-descriptor-contract.md) · [MCP 适配](../../../app/src/main/kotlin/com/hilex/app/mcp/McpToolSchemaAdapter.kt) · [A2A 桥](../../../extensions/a2a/src/main/kotlin/com/hilex/extensions/a2a/A2aDynamicToolBridge.kt)
2. **发现与发包。** 工作集成本和请求组装都调用 `ToolModelSchemaProjection`，实际请求还传入会话 Skill 选择器。文件路径帮助、Bash 展示用途和动态 Skill 选择已有定制，多数输入约束沿用 descriptor。成本估算和最终声明须在相同的会话输入下核对。现有研究讨论过发现预算，这次不重设预算。[发现调研](tool-exposure-and-discovery-2026-09-29.md) · [工作集](../../../app/src/main/kotlin/com/hilex/app/mcp/ToolDiscoveryWorkset.kt) · [组装](../../../app/src/main/kotlin/com/hilex/app/chat/ChatRequestAssembler.kt)
3. **协议出口。** Chat Completions 用 `function.parameters`；Responses 用顶层 `parameters` 并显式关闭 strict；Anthropic 使用对应的工具声明。订阅运行时还存在 `parametersJsonSchema` 与 legacy `parameters` 的转换。只测试 App 里的公共投影会漏掉最后一次序列化。[订阅编码](../../../runtime/cli-app/src/main/kotlin/com/hilex/runtime/cli/app/AntigravityRequest.kt)
4. **返回和执行。** Dispatcher 在执行前按绑定的输入 Schema 校验；审批、执行限额、结果 Schema 和审计继续使用执行契约。文件是否已存在、哈希是否对应当前版本、用户是否允许写入，均需实际运行层核对。模型声明可描述这些前提，却无法证明其成立。[Dispatcher](../../../tools/framework/src/main/kotlin/com/hilex/tools/framework/ToolDispatcher.kt)

## 已有实验回答了什么

同一 Luna 服务、同一合成请求的四组对照中，原 PDF 定义和仅删除属性数量限制的定义均返回 400；仅移除文件名 `pattern` 或同时移除两类约束均收到完整工具调用。此实验不能区分服务拒绝哪些其他正则语法。修复后，API 36 Developer 候选的 113 项声明分批被 Luna 接受，`grep` 的前瞻也被接受。清单含当前选取的内置和随包工具，未穷尽插件组合或动态 MCP。这些结果是兼容性基线；当时的批测没有执行工具，也没有测首次填参正确率。[PDF 定义](../../../extensions/documents/src/main/kotlin/com/hilex/extensions/documents/HtmlPdfTool.kt) · [PDF 设备用例](../../../app/src/androidTestDeveloper/kotlin/com/hilex/app/documents/HtmlPdfSchemaProbeDeviceTest.kt)

## 逐工具对照

| 按名称查阅 | 固定工具名 | 调查范围 |
| --- | ---: | --- |
| [文件、执行与时间](tool-schema-file-runtime-comparison.md) | 21 | 工作区、图像、Bash、JavaScript、作业和时钟 |
| [会话与控制](tool-schema-agent-comparison.md) | 43 | 会话、Goal、计划、提问、记忆、知识、Skill、插件、设置与发现。另列 5 类 A2A/MCP 动态入口 |
| [浏览器与联网](tool-schema-browser-comparison.md) | 21 | 18 个浏览器绑定和 3 个本地联网函数。另列 Responses 托管搜索声明 |
| [Android 设备、UI 与 Root](tool-schema-device-comparison.md) | 41 | 18 个设备工具、Developer 的 18 个 UI 工具和 5 个 Root 工具 |
| [文档](tool-schema-document-comparison.md) | 5 | 检查、读取、查看、HTML 导出 PDF、Office 文本编辑 |

五表合计 131 个固定名称，包含渠道与功能配置的并集。每张表将直接同类、部分相近的操作和平台 API 旁证标在相应工具旁。A2A、独立及插件 MCP 的具体名称取决于卡片和服务发现，此次调查覆盖宿主注册规则，未枚举实时账户配置。Responses 托管搜索由 Provider 接收类型声明，单独计数。[生产装配入口](../../../app/src/main/kotlin/com/hilex/app/DefaultAppContainer.kt#L615)

### 关键词取舍的读法

表中的取舍针对 Hilex 自有工具的普通模型输入。对照的最小单位是 **工具、属性路径、关键词和值**。例如 Gemini CLI 的默认 `read_file` 要求字符串 `file_path`，省略路径的 `pattern` 和 `maxLength`，但给可选的一基行号保留 `minimum: 1`；这组源码不能为其他整数复制相同上下界提供依据。Playwright MCP `browser_pdf_save` 将输出名注册成 `z.string().optional().describe(...)`；工具未给这个字符串附加正则，SDK 对根对象的编码另行判断。[Gemini 输入 JSON](https://github.com/google-gemini/gemini-cli/blob/47337ee168e88a99efc7a3f88fefcb539156d9e6/packages/core/src/tools/definitions/model-family-sets/default-legacy.ts#L84-L108) · [Playwright PDF 输入](https://github.com/microsoft/playwright/blob/01d957d00167a1b8c6f43c90299e804747facca1/packages/playwright-core/src/tools/backend/pdf.ts#L21-L38)

业务值、输入约束和框架行为要分别核对。例如搜索工具可要求模型填写搜索正则；只有输入 Schema 节点实际带 `pattern` 才计为使用了正则约束。`description` 中写明的默认行为也不等同于 `default`。样本仅提供相邻操作或社区实现时，各表指明适用字段。对 Hilex 独有的宿主能力，表内记录实际调用所需的参数和缺少同类依据的部分；仅由运行时检查的限制不自动成为模型可见关键词。

**正则核查。** 在同一 Gemini CLI 提交的 `default-legacy.ts` 和 `gemini-3.ts` 两份内置工具声明中，逐文件检查未见 Schema 节点显式声明字符串匹配关键词 `pattern`。两份文件都有 `[PARAM_PATTERN]` 等属性名，位于 grep/glob 输入对象的 `properties` 下，代表模型要提交的搜索值。这一观察限于上述两份内置声明。MCP 服务器仍可提供自己的 `inputSchema`。[默认工具集](https://github.com/google-gemini/gemini-cli/blob/47337ee168e88a99efc7a3f88fefcb539156d9e6/packages/core/src/tools/definitions/model-family-sets/default-legacy.ts#L133-L160) · [Gemini 3 工具集](https://github.com/google-gemini/gemini-cli/blob/47337ee168e88a99efc7a3f88fefcb539156d9e6/packages/core/src/tools/definitions/model-family-sets/gemini-3.ts#L140-L166)

### 各出口实际能看到的关键词

| 当前出口 | 逐工具表的 JSON 到达哪里 |
| --- | --- |
| OpenAI Chat、Responses、Anthropic Messages | 分别把解析后的输入对象写入 `function.parameters`、顶层 `parameters`、`input_schema`。Responses 的自定义函数显式发送 `strict: false`。当前普通请求无 strict 强制封闭的理由。[Chat](../../../provider/openai-chat/src/main/kotlin/com/hilex/provider/openai/chat/ChatCompletionsRequestEncoder.kt#L145) · [Responses](../../../provider/openai-responses/src/main/kotlin/com/hilex/provider/openai/responses/ResponsesRequestEncoder.kt#L113) · [Messages](../../../provider/anthropic/src/main/kotlin/com/hilex/provider/anthropic/AnthropicRequestEncoder.kt#L132) |
| Codex 订阅 | 工具名编码与 Schema 独立，名称改写测试显式比对原、编码后 `inputSchemaJson`；随后由 Responses 编码器发送。[名称映射测试](../../../runtime/cli-app/src/test/kotlin/com/hilex/runtime/cli/app/CodexToolNamesTest.kt#L72) · [订阅请求](../../../runtime/cli-app/src/main/kotlin/com/hilex/runtime/cli/app/CodexSubscriptionModel.kt#L197) |
| Antigravity 订阅 | 常规分支将原对象写入 `parametersJsonSchema`。其 `claude-` / `gpt-oss-` 分支写 `parameters`，在 Schema 节点仅保留 `type, description, properties, required, items, enum, format, nullable, anyOf`。属性名称作为数据保留。故同一工具在此分支不会发送 `pattern`、数值或长度界限、`additionalProperties`；这是本地编码器行为，不能推断后台服务需要或禁止这些键。[允许的关键词](../../../runtime/cli-app/src/main/kotlin/com/hilex/runtime/cli/app/AntigravityRequest.kt#L27) · [递归编码](../../../runtime/cli-app/src/main/kotlin/com/hilex/runtime/cli/app/AntigravityRequest.kt#L70) |

## 字段证据的边界

| 已有观察 | 能支持的结论 |
| --- | --- |
| DSH `edit` 声明必填字符串和可选布尔参数，在字段旁说明用途；其输出对象显式封闭。 | 可参考同类输入的必填与省略语义。输出对象的设置不能证明输入对象也应封闭。 |
| DSH 的 MCP 桥转发服务端 `inputSchema`。 | 可参考第三方声明的传递方式。远端作者采用的关键词并非 DSH 自有工具的编写规范。 |
| OpenAI strict 模式对对象封闭性有要求。 | `additionalProperties: false` 有特定协议依据，适用范围限于启用该模式的出口。 |
| PDF 在保留长度、属性数量和对象封闭约束时获 Luna 接受。 | 四组对照定位了此次 400 的触发条件。首次填参效果未测。三个同类实现的输入声明和逐字段结论另见[HTML 转 PDF 对照](tool-schema-document-comparison.md#html-转-pdf-的三个独立-mcp-样本)。 |

上游实现与协议链接见前两节。对应实施范围见 [ADR 已批准修订](../../adr/tools/001-descriptor-contract.md#schema-proposal)。
