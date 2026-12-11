# 插件作者指南与组件支持范围

更新：2026-11-20。对应 [HXA-275](../completion-records/HXA-275.md)、[HXA-281](../completion-records/HXA-281.md) 和 [ADR-CONNECTORS-003](../adr/connectors/003-ownership-and-installation.md)。以下描述当前源码能力，不代表旧发布 APK 已支持。

## 格式与执行边界

以 Browser 为例，[required.md](../../extensions/browser/src/main/assets/plugins/browser/required.md) 提供会话选用后所需的短规则，[SKILL.md](../../extensions/browser/src/main/assets/plugins/browser/skills/browser/SKILL.md) 是按需读取或由用户显式激活的入口。长流程放在该 Skill 的 [references/browser-workflow.md](../../extensions/browser/src/main/assets/plugins/browser/skills/browser/references/browser-workflow.md)，模型调用 `skills_read_resource(skill,path)`，传本次请求中的准确名称和包根相对路径。宿主按原请求绑定读取。见 [Skill 调用契约](../adr/skills/001-authoring-and-installation.md#name-activation-proposal)。内容 hash 覆盖参考资料的字节，同名新文件不能替代已接受的快照。

随包的模型专用指引、`SKILL.md` 和模型专用参考资料只维护英文。`hilex-docs` 的用户指南按提问语言读取中英文章节；两种语言的 FFmpeg 章节都指向 Pro 终端的英文技术手册。见[用户指南清单](../../extensions/skills/src/main/resources/hilex-docs/references/manifest.json)和[终端手册](../../runtime/proot-app/src/main/assets/runtime/media/README.md)。

### 提示内容归属

2026-11-20 核对现有请求路径后，沿用以下分层，不新增提示框架：

| 层次 | 内容与边界 |
| --- | --- |
| 宿主环境 `env.*` | Android 宿主事实、当前工作目录、跨工具路径及版本冲突契约。文件参数默认值和读取大小限制由工具 schema 说明，不在环境段重复。 |
| 插件必要指导 / Skill | 跨工具操作规则放 `requiredInstructions`；流程、平台边缘情况放按需 Skill/参考资料。原生指导和目录来自当前已选且注册就绪的内容快照；未选、停用或注册失败不注入其指南。零工具指导插件仍有效，不能按工具数量删除。 |
| 单工具 description / 参数 | 作用、有效输入、结果含义和调用必需约束。Mobile Use 保留新鲜 token、坐标基准、输入能力、未知结果不重放；后端固定优先级由实现决定，不让模型据静态说明选后端。 |
| 动态状态 / 工具结果 | 当前能力、连接/目标/语义可用性、具体拒绝与恢复。注册就绪不等于系统权限齐备；短不可用状态可以保留，不当作执行许可。工具暴露另经模式、发现和禁用过滤，执行仍重新授权。 |

入口是 `PluginService.promptContext` → `NativeContentSnapshot` → `PromptContentContributions` / `SystemPromptContext`，工具经 `ToolModelSchemaProjection` 后交给 Provider。`PromptScope` 是装配审计分类，不是新的模型权限层。Browser 的内置标签边界、Terminal 的共享 UID/非 Android shell/原位与快照区别、文档的不可变引用和页码仍属于正确调用所需事实，不为压缩文本删除。

停用后的过滤约束新请求的目录、必要指导和新的 Skill/资源读取，不清除历史消息中已经观察到的内容，也不让历史节点 token 或旧权限恢复有效性。单个工具被禁用与整个插件停用不同；前者撤回该工具 schema，不能据此删除零工具指导或插件其他仍可用的能力。

工具发现缓存和最终 schema 投影均复查原生 owner 的会话选择、注册就绪及 descriptor 身份，避免注册失效后旧发现项仍暴露。该检查不解析执行 scope、不探测无关 runtime；执行端继续沿原 Dispatcher 授权，不以请求快照替代实时权限。

一手依据：[Codex AGENTS.md](https://developers.openai.com/codex/guides/agents-md)将项目指引与任务上下文分开，[Codex Skills](https://developers.openai.com/codex/skills)渐进加载目录和正文；[Claude Code Skills](https://code.claude.com/docs/en/skills)区分发现描述与工作流，[MCP tool search](https://code.claude.com/docs/en/mcp#scale-with-mcp-tool-search)区分服务说明与按需工具定义；OpenCode 分别提供[项目指引](https://opencode.ai/docs/instructions/)、[工具契约](https://opencode.ai/docs/tools/)和[按需 Skill](https://opencode.ai/docs/skills/)。采用职责分离和按需披露，不照搬桌面权限、上下文阈值或特定 Provider 协议；不推断未公开实现，也不将文本缩短当作任务完成率提升。

标准包使用根目录 `plugin.json`（Agent Plugins `1.0.0`）和 `mcp.json`。导入也接受 `connector.json`、MCP JSON 导出、`qwenwork.mcp/v1` 及下文列出的[外部宿主清单](#直接复用外部包与市场目录)。下表列出各组件在 Helix 中的实际支持范围。

| 组件或条件 | 当前处理 | 作者/用户操作 |
| --- | --- | --- |
| `skills/<name>/SKILL.md` 与包内资源 | 支持统一内容贡献和准确 source/name/hash 引用；当前调用资格另行检查 | 安装后启用内容并在会话选择来源；用户专用 Skill 需可信输入显式使用 |
| HTTPS Streamable HTTP MCP | 支持解析、显式配置、握手、工具选择及原 Dispatcher 调用 | 在设置中配置账号并测试连接；安装和读取状态不连接服务 |
| HTTP loopback MCP | 仅接受 loopback 地址；执行仍受渠道、网络 scope、SSRF 与审批约束 | 仅用于受控本地服务；普通远程 HTTP 不受支持 |
| 认证 Header、动态占位值、缺失地址 | 需要配置；导入诊断不包含原凭据 | 使用现有账号设置和 SecretStore，不把密钥写进包 |
| APK 已知 native | 仅 App composition root 已注册工厂可提供执行能力 | 宿主开发者接入；导入同名 runtime 声明不会创建工厂 |
| 未知或外部 native runtime | 不导入执行组件 | 修改包使用受支持组件；不能以声明获得宿主权限 |
| stdio、桌面脚本、`package.json` 安装步骤 | 不执行；独立报告运行时条件 | 提供受支持的远程 MCP 或宿主已知 native；不会自动安装 Node/运行脚本 |
| SSE MCP | 不执行该 transport | 服务提供 Streamable HTTP endpoint |
| 注册 app 映射 | 不自动连接应用或账户 | 使用宿主已有连接入口，不能复用外部宿主授权 |
| hooks、Agent 定义、命令、LSP、rules/workflows/monitors | 明确报告不支持，受支持的其他组件可独立保留 | 移除不适用组件或使用已有工具；不会新增执行引擎 |
| 包依赖声明 | 报告必要/可选声明，未解析满足性、未下载、未按名称绑定 | 作者说明实际前置条件；声明不是依赖已满足的证明 |
| `userConfig`/配置 schema | 保留诊断，不生成外部宿主表单或应用默认值 | 使用 Helix 已有配置入口 |
| Skill `context`、`agent`、`hooks` | 保留元数据并报告具体字段；当前模型读取拒绝不支持执行语义 | 改写为当前支持的普通 Skill，不把 fork 内容静默交给主 Agent |
| Skill `allowed-tools`、`model` | 仅提示性元数据，不授予工具访问或改变模型路由 | 真实权限和模型由用户及宿主设置决定 |

Claude Code 的[清单参考](https://code.claude.com/docs/en/plugins/manifest-reference)与[故障排查](https://code.claude.com/docs/en/plugins/troubleshooting)用于比较“声明、配置、加载”和组件失败的区分；Helix 保持 Android 宿主及原权限链。当前 Claude 的 dependencies 是必要依赖；某些外部对象中的 `optional:true` 只作为可选声明诊断，不宣称是 Claude 标准或已实现依赖求解。

## 诊断与安全

### 直接复用外部包与市场目录

“添加”中的插件导入选择原ZIP/JSON，不要求手改为Helix清单。根plugin.json的Agent Plugins 1.0.0仍权威；否则识别.codex-plugin/.claude-plugin/.codebuddy-plugin清单，也兼容同结构.workbuddy-plugin入口（不据此宣称厂商的官方路径）。外来skills支持路径数组及根路径，默认skills/仍扫描；mcpServers支持JSON路径、inline配置及其有序数组，后声明覆盖先声明。不运行MCP bundle下载、npm、setup或桌面脚本。

“发现 → 添加市场目录”接受市场ZIP/JSON，识别上述宿主目录中的marketplace.json及根marketplace.json。目录添加只登记发现源，里面的插件不会变成已安装或已启用。ZIP中的相对source逐项预览、安装；只有索引、远程Git/archive/npm/command引用或缺少内容时，条目引导选择下载好的原插件包，校验manifest名称后再预览。恶意路径与歧义索引拒绝，损坏候选不隐藏其他有效条目。未打包的来源不被静默联网解析。

目录更新与插件更新分开：再次添加相同来源可替换其发现快照，插件仍保留已安装版本；打开条目核对已安装/选中版本再确认安装。内容变化或并发版本变化要求重新预览。删除目录仅移除发现来源，已安装插件、账号及会话选择保留在“已添加”。不同市场的同名包不合并。

安装之后按需要配置Helix自己的MCP连接/账号，再通过“在会话中使用”选择来源。Codex/Claude/WorkBuddy的认证时机、已连接账号、平台注册App ID及MCP App UI不会随包复制；识别不等于执行支持，详情有支持范围。插件工具名字可能使用桌面限定名：tools_search可把mcp__限定名作为动作检索线索，返回Helix当前名称，执行仍只允许本请求实际schema。

市场缓存只保存准备后的组件投影与原输入hash，不保存外部MCP认证头或Token。已知MCP配置/宿主清单也不作为Skill资源复制；其他资源按原快照读取契约处理。输入/展开沿原16MiB归档边界，发现数据保存有64MiB物理预算；需要完整大仓库时可导入索引JSON，再逐条选择原包，不能将大小限制绕成未授权下载器。checksum只用于损坏检测，不是来源签名或执行授权。

预览、安装返回、组件就绪投影和模型结果共享 `PluginDiagnostics` 的结构化结果：`domain=PACKAGE_SUPPORT`、code、kind、逻辑组件/字段 path、state、action、omitted、requirement。path 是包内逻辑位置，不泄漏凭据值。`AVAILABLE` 仅表示包组件被支持，不等于已连接、已选中或获得执行批准；实时状态由 HXA-274 的同源 readiness 表达。支持范围默认折叠，展开仅查看。

目录逃逸、链接、恶意归档等安全错误整体拒绝。标准入口允许隔离的无效 Skill/MCP 组件只影响该组件；外部 Skill 的既有完整校验失败仍拒绝导入，不为了局部可用弱化安全校验。有效 Skill 与待配置 MCP 可共存。预览后安装固定内容 hash；内容变化或取消不提交原确认。

## 三种作者样例

样例在 [samples](../../extensions/plugin/src/test/resources/samples/README.md)。它们不是下载器、市场或新 SDK。

1. **纯 Skill**：`pure-workflow` 包含清单和文本工作流，无占位工具。用现有插件入口预览并安装，启用内容、会话选择，再通过 `skills_read` 选择当前请求提供的 skill 读取准确快照；取消选择后不可再读。首次读取不自动发送信息或执行包内脚本。
2. **已知 native**：`known-native/plugin.json` 展示宿主自己的零工具 `chat-reply` 工作流，[known-native/browser-plugin.json](../../extensions/plugin/src/test/resources/samples/known-native/browser-plugin.json) 展示有工具的 Browser。外部导入会明确省略 native；真实工厂来自 APK。使用应用已有来源、选择会话并读取其 Skill，停用后拒绝后续读取或工具调用。Browser 在双渠道提供，新会话默认选择可由用户修改；取消 Agent 选择不关闭手动标签。选择、导入清单或读取 Skill 都不创建页面或授予网站访问。
3. **远程 MCP**：`remote-mcp` 使用不可达占位域名，作者应替换为自己 HTTPS Streamable HTTP 服务。预览→安装→显式配置/连接→选择工具和会话→首次调用按真实授权链执行→取消选择及断开。设备回归使用受控 loopback JSON-RPC 服务代替真实账号，验证首次发送审批和停用后的网络零调用。

精确样例文件由 `PluginAuthorSampleTest` 使用生产解析器验证；`PluginAuthorExamplesDeviceTest` 使用同契约的唯一命名实例走生产安装、选择和 Dispatcher，避免同名资产冲突。真实模型沿用现有可信 Skill 输入回归，不操作第三方账号。

## 更新与卸载归属

内容快照按准确引用归属；包移除只撤销自己的引用，不能删除独立用户或其他包仍引用的内容。安装不连接服务，配置和凭据分开存储。更新保持现有安装事务、取消与内容 hash 规则；已有 endpoint 的用户配置按现有 identity 归属处理，不按相似 URL 自动合并。卸载清理所属 endpoint 配置/凭据和内容引用，不删除无关用户文件。捆绑 native 随 APK 更新，不提供外部包替换其工厂。

具体事务和共享引用以 [ADR-CONNECTORS-003](../adr/connectors/003-ownership-and-installation.md) 及现有 HXA-235 安装测试为准；本任务未增加数据迁移、依赖安装器、脚本 hooks 或第二份执行状态机。
