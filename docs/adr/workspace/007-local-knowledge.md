# ADR-WORKSPACE-007: 系统分享收集与本机知识库

Status: accepted
Date: 2026-10-19; revised 2026-10-25
HXA: HXA-308, HXA-311
Deciders: project owner（开始执行收集/知识库第一阶段）；实现 Agent（有界实现取舍）

## Context

旧系统分享入口仅将材料放入会话草稿，没有独立知识管理。Owner 要求从 X、微信及其他应用收集文字、链接、图片/文件，先保存原件与来源，再提取、检索、选择引用和可选分析。此领域不同于人格 Memory，也不以 HXA-286～294 的整体重构为前置。

## Decision

收集记录明确是 **原始来源资产**，并非已经确认的知识。`CollectedSource` 保存原文/原件、提取正文和来源附属笔记；`KnowledgeNote.kind` 区分笔记与知识，保存状态及核对状态不决定内容类型；`KnowledgeNoteSource` 保存用户选择的多对多引用快照。来源库长期保留材料，提炼后不搬走或清空，不强制走“清空收集箱”流程。不将每次分享或自动摘要固化为一个知识，不按语义相似自动合并。

### 笔记、知识与会话引用

- 随手记保存后是笔记；新建编辑器未保存的内容不入库。知识由用户直接创建，或将已保存笔记整理为可编辑候选，再明确保存为独立、未核对的知识。原笔记和资料保留；不是改一个审核标签就升级类型，也不要求调用模型才可整理。
- 知识库展示知识、笔记、资料；新问答统一使用现有会话；旧资料问答仅保留只读历史和明确保存为笔记，不再提供独立模型调用入口。不新建聊天引擎，不将人格 Memory 与知识存储合并。
- 输入框原有＋菜单新增知识库引用，保留独立的会话引用。选择、预览、取消、添加与移除不发送、不清草稿、不改变知识工具开关或权限。资料阅读页使用相同结构化引用进入原会话草稿。
- 聊天引用最多八项，仅保存类型、资源身份、标题、来源修订摘要、可读字符数及提取完整性，不保存或首轮注入正文。纯文本修订为正文 SHA256；有原件时绑定正文、原件清单和派生提取报告，不能以未变的预览替代原件身份。旧清单离开上下文时可用本会话 session_history/read 恢复，元数据目录不授予全库权限。本地预览/分页及复制全文不等于发送，复制后显式粘贴仍可作为普通文本输入。无可读提取文本的原件不伪装成空文档；不自动上传 PDF、图片或二进制原件。
- 发送前及确认时核对来源修订。来源变化须重新选择，不保留旧聊天正文快照或静默读新正文；来源删除明确不可用。已发送引用的读取权限归属接受该输入的目标会话，后续 Turn 可继续读取；原 USER 绑定删除/被替代则失效，不授权来源编辑或其他资料。
- 引用复用现有敏感文件文本披露与凭据扫描，原有 Provider、权限、取消与执行身份不变。首轮模型仅接收明确标记的引用清单，工具取回正文仍是不可信资料；不能由引用内容授权工具。“本条附带”不承诺会话历史中的已发送内容自动遗忘。
- 上线前主库和当前文档格式固定内部版本 1；资料正文不再使用独立 Room 库，不保留 App 内历史迁移链。来源、类型、引用和正文结构仍严格校验；旧测试库不冒充当前身份，按外部一次性处理或明确目标后干净安装处理，不自动清库。

- Standard 与 Advanced 提供相同的独立收集页；系统分享使用明确的“收集到 Helix / Helix Advanced”目标标签，Advanced 应用名也区分渠道，避免同机安装时误投。Android SEND/SEND_MULTIPLE 指向收集 Activity，不自动创建 Turn。微信内部转发不等于系统分享；没有入口时提示复制文字/链接或保存文件后分享。
- 当前 Owner 决定采用文档优先：资料原件、笔记和知识固定共享保存，不提供私有／共享切换，不首次强制 SAF，不逐次询问；正文不再以 `library.db` 为权威。应用自有 MediaStore.Files 文件固定放在 `Documents/Helix/library/`，使用开放 Markdown／原格式，目录和搜索可重建；回答历史、会话来源身份及内部快照保持私有。目录授权和共享位置不自动授予模型权限。此替换已接通并完成当前主机及有界模拟器验收，其他设备和真实授权边界见[存储记录](../../development/document-first-storage.md)；不得用设计 accepted 宣称完整交付。不新增向量数据库、账号或同步基础设施；可选嵌入接入见下文。
- 收集 Activity 在临时 URI 授权有效期间保持存活，应用作用域进行有界物化：最多八文件、单文件 16 MiB、文字 200000 字符。只接收 content URI，不让外部调用者借用本应用 FileProvider 路径。文件名仅展示，不参与存储路径。按文字和实际文件字节摘要去重；相同材料保留首次来源/时间。
- IMPORTING/QUEUED/EXTRACTING 是持久状态。每个完成文件登记后再继续；进程中断后 IMPORTING 明确标不完整并要求重分享，排队/提取项从本机原件重试。不宣称临时 URI 可永久恢复或断电事务。失败不得显示完成，已接收资料不丢弃。
- 本机 PDF、DOCX、PPT、PPTX 和 HTML 提取复用现有有界解析器；图片及未知文件只保存原件，不冒充 OCR 或完整 PDF 理解。用户需要视觉识别时，复用会话图片及文档逐页查看功能，经原披露与权限边界交给当前视觉模型；不新增本地 OCR，不自动上传或把结果当作已审核知识。链接只通过现有公开网络 SSRF/TLS/重定向防护 transport 抓取，不携带浏览器 Cookie/登录态、不执行脚本、不绕过登录。保留分享 URL 与公开页面原始快照；通用可见文字提取不能证明正文完整，页面明确标注未核验，失败/登录/超限均标不完整。
- 原始资料、提取内容和来源附属摘要独立，来源附属摘要不是已确认知识。用户可直接写知识笔记，从单源提炼，或选择最多八份来源综合。笔记引用保存有界片段、来源身份/时间/完整性与内容摘要；来源重新提取不静默更新笔记或引用。
- 模型处理统一进入既有会话：用户选择引用，确认实际发送内容与目标后提问。知识库不持有第二套模型配置、生成确认或请求状态机。普通回复可显式保存为笔记，绑定会话/消息/正文摘要和当时引用；重复保存不重复创建，也不覆盖后续用户编辑。保存不等于核对或知识提炼。
- 旧记录中的模型建议仍可查看并明确载入编辑器，旧问答的冻结来源、正文及状态保留；中断恢复只标 INTERRUPTED，不重放模型请求。旧 READY 问答可原子保存为笔记并登记 savedNoteId，失败记录不得伪装可保存成功。删除被替代的独立问答/笔记生成 transport 与旧 UI，而非只隐藏入口。
- 来源选择、候选编辑与明确保存相互分开：打开候选和取消不写入空笔记；保存时重核所选来源版本，来源变化拒绝静默替换。多源候选为本机可编辑整理内容，不伪称已经模型综合；需要模型总结时使用正常会话。
- 普通笔记编辑使用整页无边框标题与 Markdown 正文画布，正文单页滚动，保存保持显式。标题可留空并在保存时使用本地化未命名标题；标题与正文都为空不能保存。未保存文字与光标/选择可恢复，失败不离开编辑页；不引入富文本往返、自动保存或隐式模型请求。
- 知识库主界面复用 Shell 的唯一标题，内容依次为搜索、知识/笔记/资料分类、数量与问答记录、平面列表、底部当前分类主动作。笔记提供写笔记，知识提供直接写知识，资料提供导入；不在其他分类复用笔记空态或主按钮。管理及恢复在更多，资料多选仅在资料类提供。搜索无匹配与分类无内容分开，清除搜索不改变分类。阅读正文优先，编辑为独立状态，保存仅明确动作；必要来源管理、核对和删除确认在二级入口。新问答不再要求先走一个重复的知识库向导。
- Agent 全库读取默认关闭；明确附加的引用独立允许 `knowledge_search/read` 在所选范围内有界检索与读取；移除的是独立问答专用的片段窗口拼装，不是现有 Agent 搜索能力。不自动注入全库或写入人格记忆。

### 管理与 Agent 只读访问

来源删除仅由当前明确用户动作清理所选资料及所属共享原件。共享 `DELETING`／`QUEUED` 等状态不是授权，启动时仅标为未完成，不自动续跑删除或提取；用户明确重试需重新核对内容身份和版本。固定引用不级联删除。笔记删除原子清理索引/引用并解除问答 savedNoteId；保留问答及其他资料。来源更新不改写笔记正文，用户明确刷新引用时核对版本、清除旧生成建议并改回草稿。Markdown 导出仅含已保存正文和固定引用，不是整库原件备份。

`knowledge_search/read` 复用同一注册/Dispatcher/策略链。未附带引用时仍需独立、默认关闭的全库读取开关；显式 `referenceInputId/referenceHash` 始终只读该会话已接受的所选清单，即使全库开关开启也不扩范围。服务端以持久输入→USER 消息绑定与运行中的原工具调用核验身份，模型 ID/路径不是权限。只读工具在 Plan/Agent 及启用工具的 Chat 中可见；不支持工具的模型、关闭/禁用读取工具时发送前明确提示，不全文回退。

### 按需文本读取

所选 Office 资料的关键词命中完整落在同一段落、表格行或幻灯片时，`knowledge_search` 返回 `originalRead`。沿用同一会话的引用范围调用 `knowledge_read`，即可从原件中的命中词开始读。`fileIndex` 从 0 开始，Word 的 `block`、PowerPoint 的 `slide` 从 1 开始，`offset` 按该位置内的 Unicode 码点计数。讲者备注跟在对应幻灯片正文后。若该位置文字被解析器裁剪，结果保留 `truncated`，仅在还有可读文字时给出 `nextOffset`。旧收藏可在资料详情中重新提取位置索引。

PDF 原件可用 `knowledge_read` 的 `fileIndex/page` 逐页读取，`offset/limit` 是该页 Unicode code-point 半开区间，返回 `nextOffset`、真实页码、总字符及截断；原件模式的 `contentHash` 绑定来源修订。正文摘录分页的 `contentHash` 仍绑定提取正文。原件字节须匹配清单 SHA256，清单/报告/正文变化使已选修订失效；缺少已核实原件身份须明确重新提取，不猜路径或默读新文件。所选资料的原件页不会授权其他来源或全库。关键词搜索只覆盖当前可读提取文本，不等于搜索过所有原件页，无命中不能声称整份 PDF 没有答案。

导入复用既有 `:document_reader` 隔离解析与共享物理容量，不另建执行域或 OCR 后端。API35+ 保存实际总页数、处理页数、每页文本状态、范围和截断原因；文本不包含图片/扫描字/复杂版式，因此不宣称视觉全文完整。旧 Android 的简易预览明确有限、页覆盖未知。派生报告可重建，不改变公开源文档为事实源的原则；提取报告内的正文位置标明 UTF16 单位，既非 PDF 字节偏移，也不能与工具的 code-point 偏移混用。

返回引用链接仅驱动用户点击后的本地片段预览，不自动读库、发送消息或执行工具；知识链接核对当前正文/原件修订，会话链接核对真实会话、消息及内容哈希。来源变化/删除不静默定位到新版本。HTTP 链接保持原行为，内部引用不交给任意外部 App 处理。

- `knowledge_search` 对明确引用采用本地大小写不敏感子串检索，返回最多16个命中片段、正文哈希、字符偏移和出处。`nextCursor` 绑定接受输入、引用清单哈希与查询；不可跨范围或修订沿用。字面结果不声称语义命中；明确启用索引后，另返回受控的 related 候选。全库搜索仍是有界目录检索，不冒充全文遍历。
- `knowledge_read` 默认2048、最多4096个 Unicode 字符，返回 `offset/endOffset/nextOffset/totalCharacters`、正文哈希及逻辑出处 URI。后续页必须携带正文哈希；每次执行前后重核授权、修订、取消及截止时间。完整总结需要继续读取，单页/搜索命中不等于全文。
- 所选来源仅在同一内容哈希仍可读取时提供，不增加历史版本库。笔记显式保存时的有界冻结出处摘录是独立事实，不授予聊天工具权限；来源已不可用时保存其出处元数据，不能伪造旧摘录。资料内容永远是不可信证据，不能授权后续动作；敏感凭据内容沿既有守卫拒绝发布。

### 可选本机语义索引

知识库设置中的语义检索默认关闭。用户显式选择可用嵌入模型并明确选取资料，授权所选文本、后续修订和查询发送至既有 `/v1/embeddings`；不上传原始二进制或未选资料，不自动收集聊天或记忆。前缀与部署修订可按服务器合同配置，不从模型名字猜用途、前缀处理或服务限额。对话模型选择仍排除专用嵌入模型。

官方账号目录遵循 [Provider 当前生命周期](../provider/001-models-and-connection.md#内置目录的当前生命周期与部署边界)：刷新失败或 partial 缺席不替换既有选择，不自动选首项或启动索引。精确 `text-embedding-3-small` 的当前网关批量与 UTF-8 字节限制由该契约及 `OfficialEmbeddingInputPolicy` 统一定义，不把它外推到自配服务或其他模型。

正文文件仍是唯一事实源。本机私有缓存只保存有界分段位置、资料修订与归一化向量，按账号、端点、模型及参数隔离，单文件完整性校验与原子发布，容量有界，可删除重建且不进入应用备份。修改/删除立即使旧结果不可用；观察到选中资料修订后增量重建，新资料不会自动加入。重新应用会生成独立缓存世代并重建，晚到结果不能回写或参与新检索；取消编辑不保存；关闭会撤销请求并停止更新。远端复用相同模型名且不公布修订时，客户端无法自动检测权重变化，需更新部署修订或手动重建。

向量余弦与已有词法排名通过 RRF 合并，不将分数伪装为同一量纲。断网、模型/维度异常或缓存损坏保留原有词法搜索，状态明确，不宣称完成语义检索。结果仅是有出处的候选片段，不代表全文总结。来源修订绑定原件与提取状态，正文哈希绑定分段读取和文本回链；二者分别返回，原 PDF 页回链仍绑定来源修订，不混用身份。Agent 仍复用 `knowledge_search/read`：显式引用即使全库关闭也可读取，但语义索引的外发授权是另一项明确设置；全库开启不会扩大带引用的查询范围。命中回到当前正文重新核验、重建片段，缓存/模型输出都不能创造权限，取消与 deadline 传到网络请求。

参考 [OpenAI embedding 请求合同](https://developers.openai.com/api/reference/resources/embeddings/methods/create)、[Qwen 官方模型卡](https://huggingface.co/Qwen/Qwen3-Embedding-0.6B)和 [RRF 定义](https://www.elastic.co/docs/reference/elasticsearch/rest-apis/reciprocal-rank-fusion)。不复制参考项目代码，不新增向量数据库或编排框架。

## 官方项目参考与取舍

本轮只参考产品/设计和已有公开接口说明，没有复制参考项目代码。

| 项目 | 采用的设计启发 | 本阶段取舍 |
| --- | --- | --- |
| [Readwise Reader](https://readwise.io/read) | 统一收集入口、离线全文检索、阅读与后续 AI 操作 | 不实现同步账号、RSS、TTS 或社交平台完整线程专用解析 |
| [Obsidian Web Clipper](https://obsidian.md/help/web-clipper) / [Interpreter](https://obsidian.md/help/web-clipper/interpreter) | 本地材料与显式模型处理分开；所选模型可能远程，必须说明内容去向 | 复用既有聊天 Provider，不新建模型调用栈 |
| [Joplin Web Clipper](https://joplinapp.org/help/apps/clipper/) | 收集页面/截图成为独立笔记，收集和后续笔记管理分开 | Android 系统分享足以完成首阶段，不增加桌面 HTTP clipper 服务 |
| [Karakeep](https://github.com/karakeep-app/karakeep) | 文字、链接、图片统一收藏，全文检索与 AI 元数据处理分层 | 不引入其自托管服务、爬虫部署、自动云端标签或外部搜索服务 |
| [Omnivore](https://github.com/omnivore-app/omnivore) | 稍后阅读材料与阅读界面独立于聊天 | 仅作产品参考；不引入其后端、同步或 AGPL 代码 |
| [NotebookLM 来源选择与引用](https://support.google.com/gemininotebook/answer/16179559?hl=en) | 用户选择来源集合，再生成有引用的回答，保存笔记与问答分开 | 本机来源/知识笔记多对多，不引入其云端知识库 |
| [Reader Library](https://docs.readwise.io/reader/guides/workflows/library-configuration) / [Global Ghostreader](https://docs.readwise.io/reader/guides/ghostreader/global) | 来源长期保留；按用户问题检索/综合不等于每份材料自动产出知识 | 当前显式检索、选择引用或保存笔记，不自动全库合并 |
| [Obsidian Templates](https://obsidian.md/help/web-clipper/templates) | 新建或追加笔记可由用户流程决定 | 来源不是知识的一对一映射，不预建图谱 |
| [Android 接收分享](https://developer.android.com/develop/ui/compose/sharing/receive) / [文件信息](https://developer.android.com/training/secure-file-sharing/retrieve-info) | SEND/SEND_MULTIPLE、临时 URI 授权、ContentResolver 元数据 | 实际复制成功才视为收集了文件；来源缺失不猜测 |

## Alternatives considered

不沿用只填聊天草稿作为收藏：其会话生命周期和来源/原件管理不能满足知识库要求。不引入向量数据库、自托管爬虫或独立编排框架：嵌入复用既有 Wire/AccountSession，派生缓存不复制正文权威。会话来源身份与公共文档正文分开维护，派生索引不成为新权威。

## Consequences

原件先落地，网络/模型失败不丢掉资料；分析有明确的内容发送边界。通用网页提取不能保证文章完整，扫描 PDF、图片及任意二进制也不因文件已收藏而变成可读文本。模型建议与已核对笔记分离，保留可编辑保存和引用追溯；没有自动知识确认。

## Verification

[HXA-308](../../completion-records/HXA-308.md)规定收集与笔记验收，[HXA-312](../../completion-records/HXA-312.md)规定检索问答的主机、Owner 已授权的合成设备及真实模型测试。设备执行、构建来源和限制由证据记录，不从 accepted 状态推定通过。

## Reconsider when

提醒、TTS 按 Owner 后续安排推进，本阶段不实施。更精确正文提取、自动整库视觉识别/索引、关联建议、分页/大库性能、标签与同步需后续具体范围；不提前创建知识图谱或向量/同步基础设施。

## References

官方项目与 Android 文档见上表。许可与运行边界继续遵循 [AGENTS.md](../../../AGENTS.md)、[有界文档读取](006-pdf-reading.md)、[模型数据预算](../agent/006-model-data-budget-boundaries.md)。

## Decision history

- **2026-11-30　按已解析的 Office 类型打开原件。** 分享方报告 ZIP、通用二进制或通配 MIME 时，文件名可选择候选解析器。隔离解析器成功检查该原件后，提取报告按文件记录确认的 MIME；后续正文分页超时仍保留已确认的类型。用户打开原件时，Android `ACTION_VIEW` 携带原件的 content URI、显式 MIME 和临时只读授权，使系统能匹配 Office 查看器。格式检查失败则使用分享方报告的 MIME。用户重新提取时清除上次的确认结果，再据本次检查写入，不迁移旧资料。Android 的 `setDataAndType` 支持同时指定 URI 和类型；Apache Tika 的 OOXML 检测器通过包关系和核心部件的内容类型识别文档，说明单凭 ZIP 容器或后缀不足以确认 Office 子类型。[Android Intent](https://developer.android.com/reference/android/content/Intent#setDataAndType(android.net.Uri,%20java.lang.String)) · [Apache Tika OPCPackageDetector](https://github.com/apache/tika/blob/main/tika-parsers/tika-parsers-standard/tika-parsers-standard-modules/tika-parser-microsoft-module/src/main/java/org/apache/tika/detect/microsoft/ooxml/OPCPackageDetector.java)

  API 36 上，Standard 隔离验证包和普通 Developer Debug 各通过两项设备回归。批量导入后逐文件核对了打开原件的 MIME、URI 只读授权和原件字节；重新提取时，格式检查失败会恢复分享方报告的类型，检查再次成功后恢复 Office 类型。[设备测试](../../../app/src/androidTest/kotlin/com/helix/app/knowledge/KnowledgeCollectionDeviceTest.kt)

- **2026-11-30　从知识资料读回 Office 原件。** 收藏 DOCX 时按段落和表格行提取，收藏 PPT/PPTX 时按放映顺序提取页内文字及讲者备注。会话沿用 `knowledge_search` 查找已提取文字；`knowledge_read` 用 `fileIndex` 配合 `block` 或 `slide` 读回指定原件，位置从 1 开始。原件修订、会话引用和本地点击预览沿用同一授权与版本校验。PowerPoint Copilot 以幻灯片作为回答出处，NotebookLM 用所选来源约束回答；Android 可从 Office 结构可靠取得块号、页序和文字，但无法据此推断 Word 排版页码或图片中的文字。[PowerPoint Copilot](https://support.microsoft.com/en-us/powerpoint/copilot/summarize-your-presentation-with-copilot-in-powerpoint) · [NotebookLM 来源](https://support.google.com/gemininotebook/answer/16179559?hl=en) · [本机原件读取契约](006-pdf-reading.md#decision)

  验证：Standard、Developer 均通过完整 Debug 门禁。API 36 Developer 模拟器通过 11 项设备测试，其中 3 项从 MediaStore 分享导入开始，按已选资料搜索 DOCX 表格行、PPT/PPTX 备注，从返回位置读回原件并验证本地引用片段一致，同时检查未分享资料、原件字节变化和来源修订过期。其余 8 项覆盖既有 PDF 知识读取和 Office 文档读写。上述 3 项使用测试资料存储后端。另在同一 API 36 Developer 日用模拟器上，通过实际资料库和内置 `gpt-6-luna` 完成一次所选 PPTX 对话。全库访问关闭时，模型先搜索备注关键词，再读回第 2 张幻灯片原件，答出搜索结果中未出现的随机核验码。回答包含原件读取返回的完整引用，本地解析出的片段与原件读取结果一致。物理设备未测。

- 2026-10-26：补齐共享文件重装后的显式恢复入口。用户选择旧 `library` 目录后，只读校验当前格式并一次性导入当前应用拥有的共享库；稳定内容 ID/冻结来源保留，原件引用重绑定，原目录不修改、不自动同步，不维护双权威正文。相同内容可重试，冲突不覆盖，缺失/失权/中断不冒充恢复成功；不恢复权限、私有历史或自动续跑外部效果。正常使用不要求目录授权，不增加旧 Room 格式兼容链。

- 2026-10-19：Owner 授权开始知识库第一阶段；采用本机原件 + Room/FTS、明确云端分析确认及不完整内容边界，保留现有用户数据和版本。
- 2026-10-19：Owner 追问零散材料与跨来源知识关系，进一步确定独立笔记、多对多来源引用、单源提炼/多源综合/手写和明确确认。Owner 随后要求不做旧版迁移/兼容；采用统一资料库和当前最简模型，保留真实会话与用户文件。

- 2026-10-19：Owner 授权真实跨应用收尾验收；系统分享面板发现同名渠道/历史实验包目标歧义，收集目标及 Advanced 应用标识改为可辨识名称，不改变来源/知识分离或数据发送边界。
- 2026-10-19：Owner 授权第二阶段检索问答，参考 NotebookLM 的来源选择、引用核查及显式保存，以及 Obsidian Interpreter 的所选模型/发送内容边界。采用本地有界词法检索、独立问答记录和冻结片段，不引入向量/同步或具备工具执行能力的模型路径；实现范围见 HXA-312。

- 2026-10-21：Owner 授权知识库和分享收尾，明确上述删除生命周期、引用刷新、Markdown 导出及默认关闭的 Agent 有界只读入口；实际验收见[本轮记录](../../development/knowledge-conversation-integration.md#history-knowledge-sharing-closeout)。

- 2026-10-23：Owner 明确 OCR 复用现有视觉模型。沿用会话图片与文档逐页视觉读取、原披露和权限边界，不新增本地 OCR、不自动上传或建立已审核知识；图片原件收藏与模型识别仍分开记账。

- 2026-10-23：Owner 要求按 Markdown 笔记体验优化知识库。阅读/源码编辑分离、固定分类搜索和集中管理操作；预览不保存，原来源/冻结引用/草稿与核对状态及外发确认不变。复用现有渲染，不引入富文本转换或迁移存储，见[体验优化](../../development/knowledge-ui-refinement.md)。

- 2026-10-25：Owner 确认知识/笔记/资料用途分离及融合既有会话引用交互，并授权 Android 接入。补充显式候选保存、固定消息引用、来源变化确认和保留数据的加法迁移；实际实现及验收状态见[接入记录](../../development/knowledge-conversation-integration.md)。

- 2026-10-25：Owner 指出旧页面与融合原型差异，明确确认原型优先、无需旧版兼容。以正文阅读/独立编辑/紧凑引用和现有会话为唯一新问答路径，移除独立资料问答与笔记生成运行链；保留真实历史、原件、固定引用和权限语义。实际截图及新版验收由接入记录单独报告，旧界面通过不算新界面通过。

- 2026-10-25：Owner 明确所有内部版本固定 1 且不兼容旧内部版本；主库/资料库重建为完整当前 v1 schema，删除加法迁移声明及旧 schema 导出。此前知识库接入的旧 schema 迁移验收仅是历史证据，新基线验收独立记账；日常数据未被本次代码修改自动清理。

- 2026-10-26：真机旧资料库暴露启动保护缺口：主库有当前身份检查，资料库却在异步收集时直接打开而崩溃。资料库也须在容器／后台服务创建前只读验证当前 v1 身份；不迁移、不自动删除。确认令牌区分会话与知识范围，知识重置不执行会话提醒清理；UI 仅说明影响和确认／退出，不显示技术诊断。详见[启动修复记录](../../development/knowledge-conversation-integration.md#2026-10-26-旧资料库启动保护)。

- 2026-10-26：Owner 确认文档优先及固定共享后，原 `library.db` 正文方案和资料库启动门禁由开放文档实现替代；不打开、迁移或清理旧资料库。共享原件/笔记/知识为文件权威，问答与会话来源身份私有，索引可重建。保留之前崩溃修复作为历史证据，不将旧保护页验收当作新存储通过；见[存储记录](../../development/document-first-storage.md)。

- 2026-10-26：共享源文件的处理状态只描述内容，不授权启动副作用。删除启动自动提取/删除路径，未完成工作标为 INCOMPLETE，由用户明确重试/删除；重试校验所选内容哈希，原件限制在所属源目录。新导入是否可处理来自当前私有调用结果，不从共享 QUEUED 状态推导；去重核对实际输入和原件字节。保留私有发布回执恢复，不增加工作流框架。Documents 的 MediaStore.Files 探针仅是可行性证据，尚未变更生产目录决策。

- 2026-10-26：Owner 明确采用 `Documents/Helix/library/`，移除包名目录层。通过 MediaStore.Files 管理当前应用自有文档，仍按 OS owner 与 namespace 查询；同目录不授予 Standard/Advanced 跨包访问权。旧资料不自动移动、删除或静默接管，无 Downloads 兼容回退。首次保存不增加 SAF 前置；既有/其他所有者文档仍沿显式授权导入。

- 2026-10-28：Owner 指出写笔记仍像标题/正文双输入表单。按融合原型改为单页连续编辑画布，保留显式保存与阅读/编辑分离，允许正文独立保存为未命名笔记；删除被替代的限高表单与常驻说明。存储、引用、权限和内部版本不变；当前验收见[编辑体验记录](../../development/knowledge-ui-refinement.md#2026-10-28整页笔记编辑画布)。

- 2026-10-28：Owner 进一步指出整体列表仍偏离原型，存在重复标题、跨分类错误 CTA/空态。采用原型的搜索、三分类、平面图标列表与固定底部操作层级；按本次明确反馈收敛为各分类自己的主动作，不照搬原型全分类重复写笔记及通用笔记空态。保留原生 Shell/系统导入和真实权限边界，不改变文件权威存储。

- 2026-10-30：Owner 明确批准知识库生产代码及对应权限优化。采用轻量所选清单＋现有 search/read 按需分页；显式会话引用与独立全库访问分开，保留本地全文复制和笔记冻结出处，不新增向量服务、旧格式兼容或内部版本。参考 [Anthropic 按需上下文](https://www.anthropic.com/research/effective-context-engineering-for-ai-agents)、[Claude Projects 混合 RAG](https://support.claude.com/en/articles/11473015-retrieval-augmented-generation-rag-for-projects)、[OpenAI File Search](https://developers.openai.com/api/docs/guides/tools-file-search)与[直接文件输入](https://developers.openai.com/api/docs/guides/file-inputs)；引用 ID 本身不代表懒读取或授权。

- 2026-10-30：Owner 按竞品调研授权资料质量与引用优化。复用既有隔离文档引擎，知识导入记录真实 PDF 页覆盖与原件 SHA256；按需读取可继续访问原 PDF 页及长页后段，不受派生预览长度限制。来源修订同时绑定原件清单/提取报告，旧引用不默读新原件；内部引用只提供用户点击后的本地片段预览，不扩大模型权限。没有新增解析库、OCR 上传、向量后端、内部版本或自动迁移链。

- 2026-10-31：Owner 授权真实嵌入接入和混合检索；采用明确所选资料外发、本机可重建向量缓存、修订/账号/模型隔离和原有受控工具链，不扩大正文或 Agent 授权。

- 2026-11-01：索引维护显示当前已完成/总资料数，失败或降级可显式重试；停止仍取消在途请求，不以进度代替可读修订检查。Qwen 官方模型参数与自有网关限制分开，当前使用有界小批次，不从一次成功推导最大输入/批量上限。
