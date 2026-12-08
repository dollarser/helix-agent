# ADR-WORKSPACE-002: 独立文件管理与传输恢复

Status: accepted
Date: 2026-09-16
HXA: HXA-173, HXA-180, HXA-182
Deciders: Project owner（当前有效决定；授权按需求合并重编，不新增功能接受范围）

## Context

文件管理需要独立可用，外部存储权限与中断恢复必须如实表达。

## Decision

- 手动文件管理入口不经过 Agent Loop。两变体按实时 Android 授权访问 Workspace、共享目录和可写 SAF；拒绝/撤销提供恢复入口和 SAF 替代，不承诺访问其他 App 私有目录。
- 手动操作和 Agent 工具使用相同的系统卷身份和实时 Android 权限；手动操作直接响应用户，Agent 调用按会话策略与审批执行。UI 不直接访问存储基础设施。
- 移除 SAF 来源时先释放该精确 tree URI 当前持久化的读写权限，再持久移除来源记录；失败不声称完成，保留可重试身份。同一来源的会话/项目绑定不独立持有系统授权；其他 tree 或单文档授权不受影响。原文件不删除，也不承诺撤销 Android 临时授权或已经打开的文件句柄。
- 支持浏览、预览、分享及实际后端允许的新建、重命名、复制、移动、删除。API29 写入和 API30+ 共享访问按对应平台能力检查；Provider 声明与执行结果共同决定可用性。
- 复制流式写入临时兄弟节点，验证大小/哈希后发布；移动在目标确认后删除源。同名不默认覆盖，显式覆盖先保存可恢复旧目标。目录批量操作和取消返回逐项部分结果，不宣称跨文件事务。
- Workspace 使用回收站；手动共享/SAF 的永久删除必须明确告知并确认。不允许修改存储根或内部控制状态。拟议的 Agent 可恢复外部删除是另一契约，不能把手动永久删除包装成可恢复。
- app-private noBackup 保存版本化、同步后原子替换的传输 journal，含 scoped 路径、操作 ID、阶段和内容指纹。操作与恢复串行，不能清理正在运行的操作。
- 恢复由用户发起，重验授权和资源。发布前回退旧目标并清理本次暂存；发布后校验目标、清理已验证备份、保留源剩余部分。不自动重放移动源删除，冲突/损坏/未知版本保留记录供核查。此机制不承诺字节断点续传或持久后台队列。

## Decision history — 2026-10-04：稳定文件首页与会话辅助入口

所有者明确要求文件功能作为独立文件管理器。首页以手机存储、固定常用文件夹和用户添加的位置为主，不将每个会话工作目录投影成一个首页存储位置；位置切换菜单遵循同一分类。Helix 本地文件是稳定的独立文件区，不能随当前会话改指向。

会话工作空间集中在单一辅助入口的可搜索列表中，保留真实目录身份、不可用状态和原清理保护。新建或切换会话不得改变当前浏览目录。默认会话目录的创建、绑定、工具授权与文件保留规则保持有效；本决定仅调整手动发现与导航，不删除或合并会话数据。

常用文件夹入口指向共享存储实际目录（下载、文档、相机、图片、视频、音乐），不是全盘 MIME 分类索引。授权不足按既有平台流程请求，拒绝或撤销显示失败并提供添加指定文件夹的替代；不得静默切换到会话目录。文件或目录可从条目三点菜单确认后复制到稳定的 Helix 本地文件目标 `Helix 文件 / input`，同名时提示冲突并保留原件。

## Decision history — 2026-10-04：文件交接与位置引用

所有者要求按竞品实践优化文件与会话流程，实施归入 [HXA-247](../../completion-records/HXA-247.md)。文件首页保留独立存储定位，显示“Helix 文件 / 保存在应用内”；最近打开和收藏仅保存 scoped 位置及文件/目录类型，打开时重新验证真实位置。移除记录不删除文件，路径移动或撤权后不猜测替代位置。记录有界、版本化，写入成功后才发布新状态，未知版本/损坏不静默覆盖。

“添加到当前会话 / 在新会话中处理”明确为附件副本入口，沿用分类、大小限额、导入和发送前检查；不会自动发送或赋予模型原文件写权限。SAF/工作空间分享允许按现有后端生成有界运输副本，向附件保留原显示文件名。新会话沿用当前精确模型，无模型时仍能准备附件。

附件交接捕获目标会话身份，异步阶段切换会话后拒绝重定向。手动手机存储与 Root 浏览权限不能作为 Agent 权限。

成果仍引用原文件；会话、任务和成果页共用真实可用性检查与交付操作，文件管理器定位使用成果原始 scoped 路径。分享完整文件与分享预览文本分开表达；预览或记录引用都不承诺可恢复修改。全局修改清单、修改前快照与冲突恢复仍需独立的正确性设计。

参考 [ChatGPT projects and chats](https://learn.chatgpt.com/docs/projects?surface=app) 的可选项目和资料交给具体会话、[Claude Cowork projects](https://support.claude.com/en/articles/14116274-organize-your-tasks-with-projects-in-claude-cowork) 的本地目录组织（2026-10-04 查阅官方文档，未逐家实机验收）。Helix 按 Android 实际存储授权落地，不照搬桌面权限模型。

## Decision history — 2026-11-03：执行回执与文件恢复分离

所有者要求复核主流 Agent 实践并优化文件结果保留。采用“持久执行事实、真实文件、可选备份分别管理”：`write` / `edit` 的成功回执记录目标、写后 `sha256` 和字节数，带哈希前置条件的写入额外返回经发布检查的 `previousSha256`；未检查旧版本的写入不虚构旧哈希。回执不是文件内容副本，哈希也不保证文件之后未再变化。模型重试、任务失败或取消不回滚已经发生的修改。

按任务需要保留可恢复版本时复用 `files_copy`：复制到明确的用户文件路径，重新读取目标并确认备份哈希与目标版本一致，再执行修改；冲突则重新观察，不能把不一致的备份当作修改前版本。备份是普通持久文件，按实际目录授权、空间与清理规则管理，不随当前 Turn 结束自动删除。不新增默认全盘快照或另一套执行器。

恢复须由用户意图触发并重新走正常工具授权。文本可读取备份后在重新读取当前目标后用 `write` 恢复；若当前内容已不同于修改回执的写后哈希，先报告冲突，不擅自覆盖。现有 `files_copy(overwrite=true)` 没有调用方指定的目标版本条件，不能冒充冲突安全恢复。二进制版本回滚、跨文件事务及自动检查点 UI 本轮未实现。新建文件的删除同样是独立工具动作，不是取消的隐含后果。

直接修改源文件、执行副本和成果引用继续遵循 [Workspace 绑定](004-workspace-binding.md)：发布成果不代表源文件写回，临时执行材料也不代表持久备份。终端/脚本或外部工具的任意写入不在文件工具备份保证内。

依据：[Claude Agent SDK file checkpointing](https://code.claude.com/docs/en/agent-sdk/file-checkpointing) 将可选写前备份与会话回退区分，且有工具覆盖边界；[LangGraph persistence](https://docs.langchain.com/oss/python/langgraph/persistence) 将会话状态检查点与其他持久存储区分。这里只采用分层与显式恢复原则，不宣称这些产品提供统一的外部副作用事务。实现证据为文件工具主机回归；不代表所有存储 Provider 或设备均已验收。

## Decision history — 2026-11-04：文件浏览与首页入口

所有者要求调整文件管理器布局：收藏和最近打开置于存储位置之后，双向同步归入导入与传输；首页提供明显的 Helix 文件回收站入口，其他工作空间仍使用原有位置内回收站。回收站仅适用于现有可恢复存储边界，不扩展为手机共享存储或 SAF 的全局回收站。

目录三点选项收纳收藏位置、顺序与视图。顺序支持名称、时间、大小、类型；类型按扩展名分组、同类型按名称，目录始终在前。新建文件创建空文件，拒绝同名覆盖，沿用手动后端的实时权限、路径与区域约束；不授予模型权限。

点击文本或图片进入全屏只读查看器，关闭后保留目录及滚动位置；文本可选择复制。查看器统一对本地、共享存储、Root 与 SAF 使用 1 MiB 文本和 8 MiB 编码图片边界；超过文本上限明确提示只显示开头，图片超限不解码并提示通过分享打开。SAF 图片须读取完整字节，不能把前缀当完整图片。文本按有界块惰性布局，图片先读尺寸再采样到不超过 2048 × 2048 像素；损坏或不支持的图片明确显示解码原因。不宣称文本编辑器或无限制大文件支持。此调整不改变公共目录和 SAF 原件访问、分享副本及会话附件语义。

交互参考 [Files by Google 的查看与排序说明](https://support.google.com/files/answer/9765314?hl=en) 和 [GNOME Files 的类型排序说明](https://help.gnome.org/gnome-help/files-sort.html)，仅采用交互原则，不复制实现。实际验证以本轮主机与指定模拟器回归记录为准。

## Decision history — 2026-11-04：真实 SAF 树授权路径修正

按所有者要求补真实文件提供方闭环时，系统 ExternalStorageProvider 暴露旧读取路径重复编码根文档 ID、并把树授权查询降为普通文档 URI 的问题。根 ID 只解码一次且保留字面 `+`；浏览、读取、分享暂存、文件夹导入和导出均保留原树 URI，派生子文档/目录 URI 使用 `DocumentsContract` 的树授权方法。导出新建使用公开 `createDocument`，不以普通 ContentProvider insert 冒充平台文档创建协议。权限仍由原注册表及实时系统授权检查决定，不扩大到其他目录。

验证使用系统选择器新授权的专用测试目录，覆盖原件与分享副本的完整字节、不同 UID 接收方及撤权后的拒绝访问；测试只撤销本次新增授权。自建 Provider 测试补树身份约束，不能代替真实提供方结果。具体通过/失败和候选身份留在本轮 ignored 收据；本段不代表全部 Provider 或真机通过。

## Decision history — 2026-11-04：按需完整文本阅读

所有者要求按后续优化顺序推进大文本与跨段选择。文本的 1 MiB 从整份文件的预览截断上限改为单页读取预算，按实际文件字节数计算页数，支持前后翻页及页码跳转；一次只保留当前页，不把整份大文件读入内存或复制为执行/分享材料。额外最多读取三个 UTF-8 边界字节，把跨界字符完整分配给前一页，后一页跳过对应续字节。空文件仍是一页；图片原有编码/解码预算不变。

每次翻页直接访问原绑定来源，沿原适配器复核授权，读取前后核对元数据并与打开时的记录比较；关闭/换页取消旧读取，旧完成不能发布到新页或新文件。元数据/已有有界哈希检查不等同大文件的不可变快照，不能保证发现外部保留大小和时间的同版本伪装改写。检测到变化时要求关闭后重开，不静默切换版本；查看不产生源写回。Root 使用有界偏移读取，不经全文件内存适配器。

同页可见惰性文本块共用选择范围，翻页重置选择。不承诺跨页或未布局文本的全选；本轮不是文本编辑器。实现与实际跨块复制、页码跳转、来源撤权/变化、取消、UTF-8 对齐验证分别记账，不能用纯解码器测试替代界面选择结果。

## Decision history — 2026-11-13：来源移除与系统持久授权一致

真实系统提供方回归发现来源记录移除后，包级持久读写授权仍保留。修正显式移除的生产接线，仅按精确 URI 释放系统实际持久化的模式，复核后再移除记录；注册表写入失败不提前丢失内存身份。撤权检测仍只反映实时不可用，不据提供方暂时失联自动扫撤其他授权。主机和真实选择器回归分别验证失败重试、读/写模式及其他来源保留；当轮通过结果与制品身份见 ignored 验证收据。

依据：[Android ContentResolver](https://developer.android.com/reference/android/content/ContentResolver#releasePersistableUriPermission(android.net.Uri,%20int)) 区分持久授权释放与仍可能有效的临时访问；应用来源注册表继续阻止被移除 scope 的后续访问。

## Decision history — 2026-11-22：快捷目录返回与文件查看

从首页的常用文件夹或收藏进入目录时，该目录是本次浏览的返回边界。子目录逐级返回，到达入口目录后返回首页。面包屑仅提供本次浏览范围内的祖先跳转，移除专门的根目录按钮。

图片使用查看器的内容区按比例显示，支持双指缩放和放大后平移。文本阅读区保留分页及选择复制。文件详情和分享、导出、改名等操作由查看器工具栏的菜单打开，给文件内容留出空间。

## Decision history — 2026-11-22：独立最近打开列表

首页保留一个「最近打开」入口，完整历史在独立页面显示。关闭从该页打开的文件时回到历史列表。从历史打开目录时，子目录逐级返回，到达入口目录后返回历史列表。历史列表的返回目标为文件管理器首页。

## Decision history — 2026-11-22：目录地址与复制

目录地址显示在来源工具栏下方。长路径优先显示末端，保留可水平滚动的祖先面包屑及快捷入口的返回边界。复制路径使用完整的 scope 引用，以区分同名目录和 SAF 来源。可写来源中的非根目录可从文件选项打开现有复制对话框，选择同一来源内的目标父目录及冲突策略。

## Decision history — 2026-11-22：直接复制到 Helix 文件

所有者要求移除文件管理器首页和三点菜单里的系统导入。文件及目录使用已授权的浏览来源直接复制到 `Helix 文件 / input`，继续提供添加本地存储位置。

## Decision history — 2026-11-22：复制目录路径与选择目标

路径按钮优先复制真实绝对路径；只有文档提供程序引用的目录沿用作用域引用。长按目录打开就地菜单，复制时在当前存储位置逐级选择目标文件夹，沿用原有冲突策略。

## Decision history — 2026-11-22：复制到 input 前确认

所有者要求在复制文件或目录到 `Helix 文件 / input` 前展示来源与目的地，用户确认后才开始复制。

## Decision history — 2026-11-22：回收站永久删除确认

彻底删除单项前显示原名称，清空前显示所确认的条目数。确认仅适用于弹窗打开时选定的回收站条目。

## Decision history — 2026-11-22：同名覆盖确认

复制、移动或导出显式选择覆盖策略时，先检查目标。仅存在同名目标时显示将受影响的文件；取消不执行该次操作。实际写入前复核确认过的目标，运行期间新增的同名文件不会被自动覆盖。

## Alternatives considered

让手动文件操作经过模型会增加不必要依赖；启动时自动重放移动可能重复删除；把 SAF 当 POSIX 会夸大原子性。均不采用。

## Consequences

同一主题使用一份有效契约，避免并行实现各自解释权限和生命周期。代价是实现、UI、数据与恢复需要一起验证；accepted 表示决定，不代表相关任务全部完成。

## Verification

本次为现行决策整理，不新增功能通过结论。实现范围与实际命令结果以[实施状态](../../development/status.md)、对应 HXA 及完成记录为准；修改本契约后须覆盖成功、失败、取消、边界和恢复，不能用文档门禁代替设备/功能验收。

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## References

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)

## Decision history — 2026-11-22：跨存储位置搬运

- 手动复制和移动使用应用内目标选择器。目标定位到可写存储位置和具体目录，支持在该目录新建文件夹，完成后可打开目标目录。
- 应用默认私有工作区可以和可写 Android 共享存储、已授权 SAF 目录互相搬运。Android 共享存储与 SAF 之间仅在可验证实际本地路径时执行，并校验源、目标没有重叠。其他独立工作区、Root 和两个独立 SAF 授权之间保留各自目录内操作。
- 覆盖确认和执行均绑定源与目标的存储范围和路径。执行重新检查写权限与确认时的内容指纹。跨位置移动走现有暂存、发布、复读校验与恢复记录，校验后才删除源。

## Decision history — 2026-11-22：当前目录递归搜索

文件管理器按名称匹配当前文件夹及其子文件夹，复用当前来源的目录读取和授权检查。结果显示相对父目录，打开或操作时继续使用来源和完整相对路径。搜索按广度遍历，最多查看 128 个目录、返回 500 项。目录列表截断、子目录无法读取或搜索达到上限时显示结果可能不完整。

## Decision history — 2026-11-26：模型文件编辑所依据的读取

模型对完整小文本作普通 `read` 后，可直接 `edit`，不必抄摘要。宿主仅从**生成该编辑的实际模型请求**里，按原助手批次匹配 `read` 调用、工具回复和绑定目录下的同一目标；利用回复里的本地调用引用核对所属会话、成功状态及已验证的持久结果内容摘要。完整文本须为同一窗口从 0 到 EOF、可无损还原 UTF-8 字节且不超过 32 KiB。结果包摘要只验证出处，文件版本另从实际投递的文本字节得出。在工具历史、审批和执行前将版本写入参数；不查执行时的文件来填前置条件。权限、写前版本复核及冲突恢复不变。

同一读取批次内同路径有多个不同版本、无全文件摘要的局部读取、预览、来源不明或不同会话均不自动绑定。并发同路径读取不靠完成顺序决定；未进入该请求的另一读取没有影响。没有请求证据的孤立调用和脚本不获得隐式版本。`write` 的覆盖条件不变，SAF 不承诺原子比较交换。

交互参考 [Claude Code 工具](https://code.claude.com/docs/en/tools-reference) 的 Read/Edit 和 [Gemini CLI 文件工具](https://geminicli.com/docs/reference/tools/) 的读取与精确替换，参见[既有调研](../../research/topics/tool-and-plugin-competitive-review-2026-10-15.md)。这些接口区分读取与替换，不证明它们使用相同并发算法。Helix 以请求可见内容绑定是本地选择：`FileReadIdentityTest` 的逆序完成探针表明，相同路径、相同待替换文本可以对应两个版本，对错误版本补摘要会把应拒绝的修改变成成功。`FileEditObservationTest` 验证实际投递与持久结果的对应边界。

## Decision history — 2026-11-26：串行重读与编辑冲突恢复

按生成 `edit` 的请求消息顺序，只取最近一个包含同一目标 `read` 的助手批次。每个目标读取都须有唯一、可核验的工具回复，且这些回复必须给出同一文件版本。串行重读可以刷新版本；同批次版本冲突、缺少回复、读取失败或证据不足时，要求重新读取目标，不回退到旧批次。其他文件的读取不影响目标。调用方显式传入的 `expectedSha256` 仍按原值检查。

普通完整小文本沿用上述字节校验。`read(includeSha256=true)` 即使只读目标片段，也由同一条流给出全文件 `sha256`，宿主在核实请求可见结果与持久成功结果一致后直接绑定该字段，模型无需抄摘要。执行读取内容时及发布写入前继续复核版本，冲突后先重读并对照当前内容，再决定如何编辑。`write` 的覆盖条件和 SAF 的并发保证沿用原契约。

DSH 挂载观察策略后在宿主记录读取版本，`edit` 只需路径和新旧文本，外部变更可触发 `FS_STALE_VERSION` 并要求重读。Claude Code 在部分配置下允许文件变化后仍按唯一精确匹配编辑；Codex 的 `apply_patch` 在当前文件中寻找补丁上下文。Helix 保留全文件版本校验，以保护读取后发生在替换片段之外的修改。按请求批次选择版本让串行重读能解除冲突，同时保留并发读取的歧义。[DSH 观察策略](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/fs-observation-policy/README.md) · [DSH edit](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/tool-fs/src/edit.ts) · [Claude Code Edit](https://code.claude.com/docs/en/tools-reference#edit-tool-behavior) · [Codex 文件补丁](https://github.com/openai/codex/blob/96eb400d1231f0199e96f640c740096087cf3e9b/codex-rs/apply-patch/src/file_update.rs)

## Decision history — 2026-11-26：按修改范围选择前置条件

普通单处 `edit` 以当前内容中唯一、精确的 `oldText` 为前置条件。其他位置变化可以与替换共存；依赖上下文时将上下文放入 `oldText`。执行器将匹配时读取的字节摘要传给发布层。显式 `expectedSha256` 始终严格校验。`replaceAll=true` 与 `write(overwrite=true)` 影响整文件，省略摘要时由宿主使用原请求中最近一批可核验的同文件读取；证据不足须重读。后端写前检查和写后读回各自只证明检查时的状态。

单处替换参考 Claude Code 的唯一精确匹配和 Codex 在当前文件中寻找补丁上下文的做法。严格操作借鉴 DSH 的观察版本检查，审批前持久绑定原调用是 Helix 的实现选择。参见[竞品源码与文档对照](../../research/topics/builtin-host-model-boundaries-2026-11-26.md)。

新建文件在发布点要求目标仍不存在。本地优先用硬链接发布已同步的临时文件，不支持时以 `CREATE_NEW` 独占创建；后一种路径中断可能留下部分新文件。快照覆盖在临时文件同步后、重命名前复核摘要，外部写入仍可能发生在复核与重命名之间。SAF 新建核对提供方返回的文档身份和名称，通过新建 URI 写入；提供方改名或写入后验证失败时，保留可能已有外部副作用的事实。

## Decision history — 2026-11-26：文件版本检查由宿主负责

`edit` 和 `write` 的公开参数移除 `expectedSha256`。DSH 的文件工具公开路径与修改内容，其观察策略在宿主侧检查文件版本；Claude Code 的普通编辑支持在当前文件中精确匹配。Helix 的批量替换和覆盖写继续由宿主根据读取事实校验版本，冲突时重读。[DSH Write](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/tool-fs/src/write.ts#L75-L85) · [DSH Edit](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/tool-fs/src/edit.ts#L87-L99) · [Claude Code Edit](https://code.claude.com/docs/en/tools-reference#edit-tool-behavior)

## Decision history — 2026-11-27：统一读取后的文件版本依据

模型读取当前目录 `.` 时，宿主使用本次请求绑定的工作区列出直属名称。只有已验证的 `type=file` 回执可提供对应文件的覆盖写入依据。若同一路径最近一次读取返回 `type=directory`，此前的文件读取证据失效。目录内各子文件的版本须通过读取相应文件确认。[统一读取契约](../tools/001-descriptor-contract.md#decision-history--2026-11-27用-read-读取文件和目录)

## Decision history — 2026-11-27：系统共享卷

Owner 统一两渠道手动与 Agent 文件操作的共享存储来源。手动文件管理器复制的本地路径可在对话中按卷定位；复制 SAF 引用时保留 Provider 身份。[路径契约](001-session-paths.md)

## Decision history — 2026-11-29：SAF 查询结果与后端选择

目录枚举成功并返回零行时，文件服务可显示空目录；查询子项或根文档元数据收到 null cursor 时，浏览和状态查询报告 provider I/O 失败。Android 的 `ContentResolver.query` 允许 provider 返回 null，也可能在 provider 崩溃时返回 null。Gemini CLI v0.34.0 的 `ls` 在 `readdir` 成功返回零项时报告空目录，在枚举失败时返回工具错误；VS Code 1.105.1 的磁盘文件服务也向调用方抛出枚举错误。[Android ContentResolver](https://developer.android.com/reference/android/content/ContentResolver#query(android.net.Uri,java.lang.String%5B%5D,java.lang.String,java.lang.String%5B%5D,java.lang.String)) · [Gemini CLI ls](https://github.com/google-gemini/gemini-cli/blob/v0.34.0/packages/core/src/tools/ls.ts#L198-L204) · [VS Code 文件服务](https://github.com/microsoft/vscode/blob/1.105.1/src/vs/platform/files/node/diskFileSystemProvider.ts#L110-L138)

生产容器与独立文件服务使用同一后端选择逻辑。原始 SAF scope 逐次核验树授权与访问模式；已绑定的 SAF 工作区还须逐次解析登记的来源、核对文档身份并限定相对路径，再访问对应树。Android 的持久授权和 provider 提供的文档能力共同约束写操作。[Android SAF](https://developer.android.com/training/data-storage/shared/documents-files#persist-permissions)

## Decision history — 2026-11-30：向已存在文件追加文本

`write(append=true)` 将 `content` 的 UTF-8 字节原样放在已有普通文件末尾，换行由调用方提供。目标不存在时先用普通 `write` 创建。`append` 与 `overwrite` 互斥。这样分段生成一个文件时无需用 `edit` 匹配末段文本。Amazon Q CLI 的 `fs_write` 同样公开追加操作并在目标缺失时失败，其追加测试包含自动补换行；Helix 保留原始分块边界，以便逐字节还原内容。[Amazon Q CLI 追加测试](https://github.com/aws/amazon-q-developer-cli/blob/15cc8f3cd18c4272925ce1c7053268eedff1ea0a/crates/chat-cli/src/cli/chat/tools/fs_write.rs#L1179-L1222)

追加沿用覆盖写的权限、目标版本检查和发布路径。脚本须在同一父执行中收到该目标的有效读取结果。版本冲突时重读目标；追加后文件大小受现有整文件哈希上限 32 MiB 约束。追加是非幂等操作，结果未知时须先核对已写内容再决定是否重试。

本次验收使用 API 36 上的 Developer Debug 候选和已登录的 `gpt-6-luna`。两个独立会话分别允许自由选择工具和要求使用隔离 JS，输入均为工作区中的 369,000 字节文件。自由组读取 `data-transform` 后完成 67 次追加，隔离组自主发现追加操作并成功追加 73 次。两组均通过隔离 JS 子调用写入，单一目标 `clean.txt` 与预期的 333,000 字节逐字节相同，最终答复均正确报告 9,000 行。[设备评测用例](../../../app/src/androidTestDeveloper/kotlin/com/hilex/app/eval/ScriptPagedDeliveryDeviceTest.kt)

同一冻结候选通过 `scripts/check-all.sh --debug`，门禁前后源码输入一致，双渠道应用与测试 APK 均与冻结件逐字节相同。日用 `Helix_API_36` 已覆盖安装 Developer APK，设备端摘要与验收候选一致。

## Decision history — 2026-12-01：按验证目标读回文件

Claude Code 建议提供可执行的结果判据；rclone 的文件校验在支持时比较内容摘要，需要直接比对时读取文件内容。Helix 复用已有读写工具：能在一个窗口容纳的数据可直接与预期内容比对，有独立预期摘要时可用 `read(maxBytes=1,includeSha256=true)` 取得全文件摘要，宿主仍须扫描整个文件（上限 32 MiB）。仅与写入回执比较能确认发布后的内容一致，业务属性仍需对照输入和用户要求。超出单个窗口且需检查内容时，在一次分页遍历中检查各项属性。该选择适用于任意数量和大小的产物。[Claude Code 验收实践](https://code.claude.com/docs/en/best-practices#give-claude-a-check-to-run) · [rclone 校验语义](https://rclone.org/commands/rclone_check/)

## Decision history — 2026-12-02：清空回收站覆盖完整确认集合

回收站一次列出当前作用域内全部可识别的条目。超过普通目录的 500 项展示上限时，确认数量仍取完整列表；执行只处理已确认的条目身份，保留确认后新增的条目和无法识别的文件。

## Decision history — 2026-12-03：回收站浏览、清空确认与部分失败

浏览每页最多返回 50 个直接子项名称，仅查询该页可识别条目的元数据。本地文件系统按名称排序时仍需枚举目录名称。翻页重新读取当前目录；并发变化可能使相邻页重复或跳过条目。读取失败显示错误与重试，成功枚举的空列表才可提示为空。点击清空时在所选工作区重新枚举全部可识别名称，不读取全部条目的大小。弹窗数量和执行集合取自同一次枚举；身份为工作区与编码后的回收站名称，同一原路径再次移入会得到新身份。目录枚举不提供事务时间点。取消确认无删除效果。

恢复到已占用位置时保留双方。内部普通文件用 `CREATE_NEW` 独占创建目标，通过同一打开的文件描述符复制并同步内容，核对目标与回收站内容的 SHA-256 后才移除条目。复制中断可能留下部分目标，回收站原件仍在；重试时按恢复冲突处理。API 29 上已在 SELinux Enforcing 的应用进程中观察到私有目录硬链接被拒绝。备份型工作区继续使用其收据与实际后端授权，未结算备份的清理可失败。清空按项记录已删除数量，已消失的条目不计成功；可重试失败通过新的确认只处理失败身份。手动批量清理不逐项计算工作区总字节数。页面仅向工作区开放，默认内部工作区以外须复核登记来源与可用/可写状态。

Files by Google 把“从回收站恢复”和“永久删除选中项并确认”作为独立的用户操作。GNOME Files 48 的目录枚举以可取消的有限批量请求后续条目信息。50 项页宽、跨页确认时捕获本地名称和失败项再次确认是 Helix 的本地选择；这些来源未规定其实现。[Files by Google 回收站](https://support.google.com/files/answer/10607740?hl=en) · [GNOME Files 48.0 目录枚举](https://github.com/GNOME/nautilus/blob/48.0/src/nautilus-directory-async.c)

## Decision history — 2026-12-03：Android 私有目录的恢复发布

API 29 的 `untrusted_app` 在恢复普通文件时收到 SELinux `{ link }` 拒绝，界面未报告恢复成功，磁盘保留原回收站条目。采用独占文件创建保证目标被抢先占用时停止恢复。文件大小超出可用空间、读取/写入或校验失败时保留原件，供用户检查目标后重试。[Android StandardOpenOption.CREATE_NEW](https://developer.android.com/reference/java/nio/file/StandardOpenOption#CREATE_NEW)

API 29、36 的最终 Developer Debug 隔离候选均通过真实文件移入、恢复后正文核对与永久删除；清空确认之后新增的条目保留，跨页清空部分失败后只重试已确认的失败项。三项各在两台模拟器实际执行，无跳过。回执在 `build/lifecycle-optimization/final/api29.log` 和 `api36.log`。

## Decision history — 2026-12-06：文件浏览与会话工作目录

按所有者要求移除从浏览目录创建任务草稿的入口。用户仍可将选定文件作为附件交给当前或新会话。会话工作目录由草稿的项目选择或会话设置确定。
