# ADR-WORKSPACE-001: 会话目录、相对路径与内容身份

Status: accepted
Date: 2026-09-16; revised 2026-11-27
HXA: HXA-163, HXA-190, HXA-191, HXA-286, HXA-288, HXA-289, HXA-293, HXA-296
Deciders: Project owner（2026-10-15 接受内容版本与后续扩展边界；未启用 LSP）

## Context

会话组织、路径解析、权限和文件身份是不同职责。文件工具需要可预测的相对路径，同时保留稳定的产物来源。

## Decision

- 新建会话先是内存草稿，发送以及需要持久身份的附件、设置或非空输入缓存会触发同一物化入口；未物化的空白草稿退出不保留。默认标题压缩空白并取前 20 个 Unicode code point，用户可改名。草稿附件不自动发送。
- 保存的 directoryRef 是模型安全的 scoped 引用；选择目录仅建立归属，不授予能力、不移动文件、不创建 worktree。目录失效仍可查看会话历史并显式重新选择。
- 内置文件工具在应用边界按会话目录解析相对路径；显式 scope 引用保持原锚点，MCP 参数不由宿主擅自改写。归一化在参数哈希、scope/policy、审批、调度之前完成。已选择目录无效时不静默回退其他根。 本地共享文件以系统卷身份和规范化卷内路径绑定。相对路径先在请求捕获的目录展开，显式绝对路径直接定位卷，两种写法落到同一授权、版本检查和持久目标。独立私有工作目录按其绑定定位；SAF 保留 Provider、树授权和文档身份。
- 工作目录接受普通用户文件，不强制 input/work/output；这些仅是约定目录。内部控制元数据与根级破坏操作仍受保护，保留符号链接/越界、quota、原子写和哈希检查。归档/解压需遵守各自目标契约。
- Artifact 保存真实 scope 与路径身份，不因会话切换目录重解释同名文件。项目材料保留来源和信任级别；内置系统段由固定代码 allowlist 选择，Workspace/MCP 内容不能替换系统指令。
- 文件工具可用时，每次请求的环境提示给出本次工作目录。历史调用保留执行前绑定的参数，历史工具结果和压缩匹配沿用同一份持久内容。`glob`、`grep` 在结果 `path` 记录搜索根的稳定引用，每个 `matches[].path` 相对于这个根，`matches[].number` 给出本次扫描中的一基命中序号。切换目录后读取历史命中时，使用原搜索根定位；新的相对调用仍在当前请求目录解析。
- 文件工具标题只显示操作与文件名，长名称按布局截短；目录及完整参数放展开详情。目录选择显示来源名称，完整引用可在详情查看/复制。显示名、缩略文本与路径标签都不参与定位、权限或持久关联。重名来源保留辨认信息，不创建短 ID 别名表，也不为显示效果搬移文件或重命名稳定 Workspace ID。
- 默认会话独立目录与外部目录直连由已接受的 [ADR-WORKSPACE-004](004-workspace-binding.md) 定义；具体可用性与恢复按该契约及当前实现验证。

### 内容版本与运行环境映射

HXA-296 在现有读取路径补齐显式完整哈希：普通窗口不扫描全文；请求版本凭据时，同一条有界、可取消的流提供窗口与完整文件 SHA-256。它不是窗口/工具结果哈希，不构成文件锁或跨多次读取的快照。编辑在计算替换前核对实际加载字节，再于发布时沿原版本检查；发布后异常不能宣称文件未改变。系统提示和 Schema 必须与此能力一致。

HXA-289/293 分别保留资源身份、内容版本/已验证指纹、定位范围和快照来源。相同路径不证明内容相同；搜索、分析或异步结果绑定请求时可确认的版本，无法确认则明示未知，修改前按现有 hash/scope 规则重读或拒绝过期引用。版本校验是冲突检测，不承诺跨进程文件锁或全目录原子快照，也不要求为搜索预先哈希整个目录。

宿主 Workspace 引用与 Runtime 内路径/URI 由可信适配器映射，保留原根/实例身份，不能靠模型参数更换目录或读写范围。行号/字符/字节位置及其单位明确；未来 LSP 位置编码、未保存缓冲版本与协议同步留在其适配器，不能把服务端文档版本、mtime 和内容 hash 当同一事实。

当前只用已有文件、快照和 Runtime 映射验证陈旧结果与跨 scope 反例，不安装语言服务器或新增通用编辑器。以后 LSP 返回的修改建议仍走文件治理与冲突检查，诊断/编辑建议不授予写权限。

### 资源引用与执行路径（2026-10-17 目标契约）

资源引用表达 provider、稳定身份及可确认版本；执行路径表达 environment/实例 generation 中的路径与规则；展示文本只供阅读。相同 basename、URI 或 `/workspace` 不能证明同一资源。来源到 guest 相对目标的映射保留层级、版本和物化模式，拒绝目标冲突/越界；不可确认版本明确未知，输入复制不冒充全目录原子快照。

同一绑定的文件、exec、终端在能力支持时访问同一真实目录。cwd 是起点，授权根由工作区绑定决定。POSIX Job 原位执行，产物登记引用原文件。版本检查遵循具体 Provider 的能力。责任和流程见 [Harness 第 23.3.1 节](../../architecture/harness-refactor-plan.md#2331-目录资源与执行环境)。

## Alternatives considered

全局 cwd 会使会话串扰；先哈希再解析相对路径不能绑定实际目标；目录失效时回退会写错资源。均不采用。

## Consequences

同一主题使用一份有效契约，避免并行实现各自解释权限和生命周期。代价是实现、UI、数据与恢复需要一起验证；accepted 表示决定，不代表相关任务全部完成。

## Verification

本次为现行决策整理，不新增功能通过结论。实现范围与实际命令结果以[实施状态](../../development/status.md)、对应 HXA 及完成记录为准；修改本契约后须覆盖成功、失败、取消、边界和恢复，不能用文档门禁代替设备/功能验收。

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## Decision history — 2026-10-15

按扩展性评审接受资源/内容版本/定位与环境映射分离，由 HXA-289/293 承接当前文件反例。语言服务器协议与编辑器缓冲模型保留后续任务，不能据此声称 LSP 已接线。

## Decision history — 2026-10-16

Owner 要求系统提示审查发现的局部问题当前解决。HXA-296 将读取哈希、编辑已读版本和副作用事实收尾，不引入新存储/执行域；286 接续这些真实路径，保留现有外部文件乐观并发边界。

## Decision history — 2026-10-17

Owner 要求优化内部路径及显示，并以当前合理架构和扩展性为目标，不承担旧内部设计兼容。采用请求目录内的可执行相对引用，保持 Project、Session、Workspace、执行 cwd 和文件身份分开；原始压缩源保留 scope，避免摘要丢失目录来源。Owner 进一步明确文件工具标题只显示文件名，目录与完整信息放详情；该要求同样适用于带模型意图的文件调用。与竞品的对应关系、当前落地边界和验收见[路径与连接说明](../../evidence/development/path-presentation-2026-10-17.md)。不引入第二套存储/路径解析器、全局 cwd 或提前实现远程 Workspace。

同日追加决定：按 Owner 目录研究要求补资源/执行路径、显式工作副本和输入映射边界，由 286～289/293 接续；[竞品与源码依据](../../research/topics/tool-and-plugin-competitive-review-2026-10-15.md#11-2026-10-17-目录工作副本与执行环境)。规划不代表新映射实现；已交付的标题/投影验收保持原范围。

## Decision history — 2026-11-27：文件管理器复制的本地路径

当时采用已登记 PATH 工作区及 Developer 固定公共根匹配绝对路径，验证范围见 [HXA-288](../../completion-records/HXA-288.md)。同日后续决定改为按卷身份定位。Android 的本地路径由系统卷解析；云文档等 SAF 来源保留树或文档 URI。[Android 直接路径](https://developer.android.com/training/data-storage/manage-all-files) · [Android 文档提供方](https://developer.android.com/training/data-storage/shared/documents-files)

Gemini CLI 的文件搜索接受通过工作区检查的本地绝对路径，也按当前目标目录解释相对路径。Codex 执行命令时由当前轮次解析工作目录。虚拟资源接口有不同的消费者：VS Code 扩展通过 URI 选择文件提供方，GitHub MCP 的文件工具通过 owner、repo、path 指定一个仓库中的目标。这些接口分别为本地路径、URI 和结构化目标提供参照。[Gemini CLI 搜索](https://github.com/google-gemini/gemini-cli/blob/v0.24.0/packages/core/src/tools/ripGrep.ts) · [Codex 执行目录](https://github.com/openai/codex/blob/rust-v0.80.0/codex-rs/core/src/tools/handlers/unified_exec.rs) · [VS Code 虚拟工作区](https://code.visualstudio.com/api/extension-guides/virtual-workspaces) · [GitHub MCP 工具](https://github.com/github/github-mcp-server/blob/main/pkg/github/repositories.go)

内置登录模型 `gpt-6-luna` 在同一组 12 个场景中对照三种完整引用。按产品搜索格式保留一个完整根和相对命中，`scope:<id>:<path>`、严格百分号编码的 `workspace://`、顶层 `workspaceId` 与 `path` 分别正确读回 8、5、10 个目标；首次请求平均输入分别为 847.8、875.8、866.8 tokens。每例实际打开合成文件并核对模型原样回复的随机字节。顶层双字段在本轮表现最好，仍有一次跨工作区错读同名文件。URI 在五个涉及特殊字符的场景未生成符合实验编码规范的引用。逐行重复完整引用的独立压力组分别为 8、6、9 个，该组的对象嵌套在 `path` 字段。每场景每组仅一次，结果适用于主机协议探针；此次仅新增本地路径输入，保留既有跨工作区协议。

同日复测沿用相同 12 个合成场景、文件内容与计分条件，新增 Android 绝对路径组。`scope:`、Android 绝对路径、顶层双字段、严格编码 URI 分别正确读回 10/12、9/12、9/12、5/12。绝对路径组使用可读的 Alpha/Beta 目录名，其首次请求平均 798.7 tokens，数值与目录名长度有关。四组均在 100 条命中中选错第 93 项，跨工作区同名场景各组也均有失误。两轮中 `scope:` 与双字段名次互换；现有数据不足以支持迁移协议。维持当前目录相对路径、用户粘贴的本地绝对路径及跨来源稳定引用。

### 2026-11-27 设计复核：工作目录、文件寻址和目录外访问

以“当前在 A，读取显式给出的 A 外文件”为例，各产品能识别绝对路径，能否执行则随工具及策略变化。

| 对照 | 已核对的行为 |
| --- | --- |
| OpenCode v1.2.0 原生 Read | 相对路径按实例目录解析，绝对路径直接用于定位。对实例外目标检查 `external_directory`，随后仍检查 `read`。批准目录外访问有独立的权限语义。[Read](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/tool/read.ts) · [目录检查](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/tool/external-directory.ts) |
| Claude Code 文件工具 | 工作目录和附加目录影响免提示读取及编辑规则，管理员可设置阻止目录外读或写。具体结果取决于模式、规则与保护路径。[权限与工作目录](https://code.claude.com/docs/en/permissions#working-directories) |
| Codex rust-v0.80.0 执行沙箱 | `WorkspaceWrite` 策略模型允许读文件，写入范围包括 cwd 和配置的可写根等；cwd 同时是命令默认起点。这里观察的是执行沙箱，不能用于推断独立 Read 工具的参数或 Android 的可访问范围。[SandboxPolicy](https://github.com/openai/codex/blob/rust-v0.80.0/codex-rs/protocol/src/protocol.rs) |
| Gemini CLI v0.24.0 原生 Read | 按目标目录解析路径，验证时要求目标位于工作区或项目临时目录。完整路径可以被定位，范围检查仍可拒绝读取。[ReadFileTool](https://github.com/google-gemini/gemini-cli/blob/v0.24.0/packages/core/src/tools/read-file.ts) |

**Owner 已接受的文件寻址契约。** 相对路径使用本次请求捕获的 cwd。显式本地绝对路径以实际卷和卷内路径定位，目标身份独立于当前会话、项目登记和同一路径下的重叠工作区。SAF 目标仍由文档提供方和已有树授权定位。工具向模型继续接收单个路径参数；内部如何保存目标以及如何为 Runtime 映射 cwd 由各自适配器处理。模型无需选择承载文件的工作区。

策略使用已解析的目标和操作（读、写、移动的源与目的等）。在工作区信任等现有模式中，目标与已信任目录的包含关系仍是策略输入。审批期间切目录、撤销系统授权、文件内容变化分别由原调用身份、执行时系统能力检查和已有编辑版本检查处理。搜索保留一次实际根和相对命中，历史点击及后续读取继续指向原根。

两渠道从相同的系统卷列表定位共享目标，用户可以直接提供尚未登记为项目的本地文件路径。卷根、经系统确认的主卷别名和挂载位置须指向同一卷身份；卷卸载或权限撤销后调用按原目标失败。私有工作目录保留独立身份，系统保护路径继续受限。[渠道契约](../platform/001-distribution.md) · [授权模式](../permissions/001-session-authorization.md) · [手动文件管理](002-manual-files-and-recovery.md)

验收应在同一会话覆盖相对路径、项目外未登记文件、同文件多种拼写、跨目录复制及移动、审批时切目录与撤销 Android 授权；补测 SAF 云文档、卷卸载和只读提供方。新契约的实现与设备验收由 HXA-288 跟踪。

## Decision history — 2026-11-27：搜索根与历史结果

Claude Code 2.1.0 的内建 Grep 在生成结果时按当时 cwd 格式化路径，Glob 可逐项输出绝对路径。其普通工具回填先生成 tool_result，再进入历史。默认搜索工具随平台和版本变化。[固定版 Grep](https://unpkg.com/@anthropic-ai/claude-code@2.1.0/cli.js#:~:text=function%20hC0) · [固定版回填](https://unpkg.com/@anthropic-ai/claude-code@2.1.0/cli.js#:~:text=async%20function%20PQ2) · [官方工具说明](https://code.claude.com/docs/en/tools-reference)

Codex rust-v0.80.0 按 turn.cwd 解析 shell 的 workdir，回填实际命令输出，后续请求从保留的历史取消息。目录变动可作为新的环境上下文送入模型。截断、压缩继续服从各自的历史预算。[调用目录](https://github.com/openai/codex/blob/rust-v0.80.0/codex-rs/core/src/tools/handlers/unified_exec.rs#L145-L151) · [输出](https://github.com/openai/codex/blob/rust-v0.80.0/codex-rs/core/src/tools/handlers/unified_exec.rs#L240-L267) · [环境变化](https://github.com/openai/codex/blob/rust-v0.80.0/codex-rs/core/src/codex.rs#L1845-L1864) · [后续请求](https://github.com/openai/codex/blob/rust-v0.80.0/codex-rs/core/src/codex.rs#L2395-L2415)

Helix 采用生成一次、随历史回放的结果。文件工具启用时，已有环境提示逐请求给出当前目录。原生搜索返回一次实际绑定的 scope 根，命中行相对该根；Android SAF 使用逻辑资源身份。Gemini CLI v0.24.0 在显式绝对目录时同样只列一次根并给出相对命中；Claude Code、Codex 的常规搜索均无统一的根字段要求。[Gemini 搜索输出](https://github.com/google-gemini/gemini-cli/blob/v0.24.0/packages/core/src/tools/ripGrep.ts#L233-L281) · [OpenCode 已保存结果的历史转换](https://github.com/anomalyco/opencode/blob/v1.2.0/packages/opencode/src/session/message-v2.ts#L617-L649)

## References

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## Decision history — 2026-10-24：对齐已交付原位执行

当前正文取消“Job 仍默认快照”的过时前提，与 Workspace binding ADR 及原位/结果日志交付一致；保留当时历史快照记录，不以计划更新授权清数据或重建运行环境。

## Decision history — 2026-11-27：移除 Linux Job 快照模式

Owner 要求同步和后台 Linux Job 只在获准工作区原位执行。保留原件可另存结果，附件导入单独调研。[Claude Code 工作区写入](https://code.claude.com/docs/en/sandboxing) · [Codex CLI 工作目录](https://learn.chatgpt.com/docs/developer-commands?surface=cli)

## Decision history — 2026-11-27：两渠道共享卷文件目标

Owner 接受上述设计复核。卷身份与卷内路径确定原生工具的共享存储目标，cwd、项目登记和已有工具根不再决定该目标身份。沿用 OpenCode 和 Gemini CLI 对本地路径定位与范围检查的分工；Android 卷状态、系统授权和 SAF Provider 能力由宿主复核。

原生文件工具的路径参数与会话提示统一说明三种输入：当前目录相对路径、显式 scope 引用，以及用户粘贴的可访问 Android 绝对路径。引用历史搜索命中时，将命中行接在该次搜索结果的根下，保留子目录。用户明确要求当前目录中的同名文件时，按当前请求目录读取该文件名。归档和解压的源、目的地仍受各自工具的目录约束。

## Decision history — 2026-11-27：按序号引用搜索命中

Gemini CLI v0.24.0 的网页搜索工具把来源按 `[1]`、`[2]` 编号并送入模型，供模型精确引用。该版本的文件内容搜索按搜索目录组织匹配，区分文件路径与源文件行号。Helix 将前者的结果编号用于 `glob` 和 `grep`，保留后者的搜索目录语义；这是 Helix 对文件搜索的选择。[Gemini 搜索来源编号](https://github.com/google-gemini/gemini-cli/blob/v0.24.0/packages/core/src/tools/web-search.ts) · [Gemini 文件搜索](https://github.com/google-gemini/gemini-cli/blob/v0.24.0/packages/core/src/tools/ripGrep.ts#L233-L281)

OpenCode 的 Glob 将有序路径直接交给模型。Helix 同样依据已经返回的列表选文件，再把路径传给读取工具。若用户指的是助手另行筛选、排序后展示的列表，则以该展示顺序为准。[OpenCode Glob](https://github.com/anomalyco/opencode/blob/dc25669b6e14ee7730ae9ab5d3d5e876e2111fb0/packages/opencode/src/tool/glob.ts#L30-L73)

用户引用搜索工具返回的“第 N 项”时，从已返回的结果选 `number=N` 的行，按该次结果的 `path` 定位文件。第一条命中为 1，后续页从 `offset+1` 开始；`grep` 的 `line` 仍是源文件行号。分页会重扫，目录变化可能改变新扫描的排序；序号只描述产生该结果的扫描。已保存的历史按原样回放。
