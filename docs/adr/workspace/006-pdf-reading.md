# ADR-WORKSPACE-006: 有界文档读取与总结

Status: accepted
Date: 2026-10-14
HXA: HXA-283, HXA-284
Deciders: project owner（功能范围：按优先级推进，PDF与插件/MCP回复“都要做”）；实现Agent（记录下述范围内的原生隔离选型）

## Context

已有附件的纯JVM简单PDF文本预览（PdfTextSupport）有有界解压与长度保护，但不是带字体、扫描页或版式的完整读取。附件导入和二进制read不等于PDF页面内容理解。Owner已批准首个PDF读取/总结工作流。Android原生PdfRenderer支持渲染；API35+ 使用其文字提取，API31–34 且 S Extensions 至少为13时使用 PdfRendererPreV，其余设备走页面图像。实现与设备验收边界分别见下文。

参考[Claude PDF支持](https://platform.claude.com/docs/en/build-with-claude/pdf-support)的逐页文字/视觉组合，采用按页检索、明确未读页和截断；不照搬其云端整文上传或大小限制。[Android PdfRenderer](https://developer.android.com/reference/android/graphics/pdf/PdfRenderer)建议不可信PDF在最小权限隔离进程解析；[Page](https://developer.android.com/reference/android/graphics/pdf/PdfRenderer.Page)给出API35文字提取边界。未复制参考代码、无新增第三方依赖。

## Decision

- 两渠道随 APK 交付原生 `documents` 插件和按需加载的 `document-reading` Skill。`documents_inspect` 创建已授权文件的只读快照，`documents_read` 提取文字和位置，`documents_view` 提供 PDF 页图或 DOCX 内嵌图片。`documents_edit` 对 DOCX/PPTX 执行一次文字替换并保存，`documents_html_to_pdf` 把静态 HTML 排版为新的 PDF 成果。五项操作共用插件选择、文件权限、Dispatcher 和审计，视觉内容沿既有视觉管线交付。
- `inspect(path)`在冻结来源授权下复制最多20MiB原字节，hash针对实际快照。既有FileContentStore保存二进制，最小Room索引保存会话、原sourcePath、格式及ContentRef；生成documentRef不是Bearer授权。`read/view`先按索引将原sourcePath交回当前会话文件权限分类，再重新验证原来源后端可读和快照hash。跨会话/撤权/缺失缓存拒绝；源文件变化不替换旧快照，显式inspect才能取得新版本。复制不声称文件系统原子快照。
- 索引与Session级联删除；既有publication锁和GC保护仍被引用的正文/二进制，会话删除只回收无剩余引用的内容。不保留跨调用renderer/XML对象作为权威状态。开发期Room v1基线增加一张表和Artifact目的字段；沿现有开发库重建规则，不新增历史迁移。安装与验证状态由对应 HXA 记录，不属于永久实现限制。
- 所有实际PDF/DOCX解析在非导出、isolated UID的`:document_reader`一次性作业实例中。只传只读源FD、宿主管理的写出FD和有界参数，不传目录、凭据或网络能力，不初始化AppContainer。物理容量为一个文档作业；取消/超时终止自有实例，确认Binder死亡后才释放，未退出不消费输出。工具20秒、进程寿命30秒后备；不引入全局文件执行锁。
- PDF一次一页，1-based；inspect返回总页数，read按平台能力提取文字（API35+，或 API31–34/S Extensions 13+）；不具备接口或页面无文字时如实报告，view观察实际页面/归一化区域。文字至多20000字符，直接按区域缩放平移渲染至长边1600、总像素524288以内、PNG3MiB以内，不先渲染无界高分辨率再裁剪。复杂表格/多栏须视觉核查，不内置OCR。
- DOCX依据OPC关系和WordprocessingML实际主体结构读取段落、标题样式、表格行/列及内嵌图片关系，按真实内容块定位，不提供Word页码或高保真排版。每次最多32块/20000字符、大表按行继续，下一cursor指向第一个未返回块。单次返回至多256单元格、每块16图像引用，遗漏/截断显式标注；整个包图片关系至多2048、关系表8192项。
- DOCX最多2048成员、单XML8MiB、实际累计解压64MiB。拒绝重复/穿越成员、关系越界、错误根命名空间、DTD/实体和过深XML；外链从不请求，宏/OLE不执行。PNG/JPEG先核验字节，再在隔离进程探测/有界解码（原图至多16777216像素），再走宿主统一图像归一化。WMF/EMF、图表/SmartArt/公式、嵌入对象及正文外headers/notes等明确partial或unsupported，建议需要时提供PDF。
- 输出固定源hash、实际page/block/image及coverage、warnings、truncated和下一位置。`imagePrepared`只表示图像准备事实，不证明后续模型已接收；现有逐请求视觉窗口/能力/接收方/数据发送检查仍可拒绝或淘汰，不借用Mobile Use屏幕授权。文档内容是资料，不能授权后续操作。正文与图像不等于可任意外发。
- 附件PDF/DOCX默认只提供元数据与来源引用，不注入文本预览或声称已读正文；附上文档不自动选插件。已有文件到会话入口保留，缺少插件时提供显式选用入口；会话另列文档来源/hash，当前预览只打开原文件并提示变化，不承诺精确跳页。文档观察Artifact标为INTERNAL_OBSERVATION，不默认列入成果，仍保留真实会话/Turn/视觉引用。保存总结沿普通write及读回，读取不会隐式创建交付文件或改原文。

## Alternatives considered

- 在主进程调用PdfRenderer：实现短，但不可信输入的原生解析会影响宿主；不采用。
- 新增PDF第三方库或独立OCR/PRoot流程：增加依赖、许可证与渠道差异；当前平台文本/视觉足以支撑首个读取任务，不采用。
- 整文直接上传云模型：依赖Provider专有PDF协议且改变披露范围；当前复用本地分页和已有图片接收方校验。
- 长期缓存打开的renderer：需要跨调用可变资源身份和额外回收；首次inspect冻结源字节、随后复用不可变内容，每作业关闭自有实例，跨页hash变化明确告知。

## Consequences

两渠道使用平台PDF和标准ZIP/SAX，无新增第三方解析依赖。跨调用快照增加私有内容存储及最小Room事实，避免同名文件变化造成混读；GC、会话删除和恢复继续沿原存储生命周期。导出/分叉后旧会话documentRef不自动取得新会话授权，缺失或外来引用要求重新inspect。

DOCX是主体结构读取，不是Word分页/修订/浮动布局渲染器；复杂Office对象可能需要PDF导出。扫描PDF和API29–34需要视觉模型。预算约束输入/解压/输出与图像分配，不等于native或整个隔离进程有固定PSS；设备峰值、平台SAX和实际渲染/取消仍需当轮授权验收。

## Verification

HXA-284要求源码、JVM、静态检查、双渠道lint与Debug/Release APK、AndroidTest编译及实际APK隔离声明。设备夹具用合成两页PDF和中文DOCX验证实际文本/页面区域/内嵌图像、越界/损坏输入和源文件不变；模拟器、真机及模型调用分别遵守根目录 [AGENTS.md](../../../AGENTS.md#verification-and-device-authorization) 的当前授权及任务范围；未运行的检查不填通过。

2026-11-30，宿主使用 `textutil` 读回修改后的 Word 文档，使用 `python-pptx` 按放映顺序读回修改后的演示文稿。两个样本均保留原文件摘要和包成员集合，只有目标正文或幻灯片的 XML 内容发生变化。API 36 的 SELinux 拒绝使用硬链接发布成果，Android 改用 `renameat2(RENAME_NOREPLACE)` 原子发布，遇到同名文件保留现有内容。Consumer Release 经 R8 优化后，从最终 DEX 核实独占发布使用的 JNI 类和 `renameExclusive` 方法保留原名。

同日，统一 `documents_edit` 后通过双渠道完整 Debug 门禁。在 `Helix_API_36` 覆盖安装 Developer Debug 并核对应用和测试 APK 摘要，19 项设备用例全部通过，主界面启动成功。覆盖 PDF 阅读 4 项、HTML 排版 4 项、PDF 成果交付 3 项、Office 阅读和编辑 7 项、来源 MIME 1 项。共享 `Download` 目录用例通过生产事务同步会话目录与工作区绑定，验证授权后写回并重开实际 DOCX，以及拒绝读取时保护原件。另存用例核对原件摘要、成品内容和同名冲突。测试后共享存储 AppOp 恢复为 `default`。本轮覆盖实际工具分发；真实模型对话、Office 图形界面版式及第三方 SAF 提供方未做现场验证。

2026-11-30，API 36 双渠道普通 Debug 候选各通过 17 项文档与资料回归。隔离编辑器重开 PPTX 后核对替换值仍在第三列；Dispatcher 在同页原文重复时拒绝覆盖和另存，原件字节不变，也没有生成输出文件或成果记录。知识库引用读回保留中间空列。HTML 导出的 PDF 经 `PdfRenderer` 重绘，正文和半透明色块的像素均符合预期。[PPTX 编辑](../../../app/src/androidTest/kotlin/com/hilex/app/documents/PptxTableEditingDeviceTest.kt) · [保存行为](../../../app/src/androidTest/kotlin/com/hilex/app/documents/PresentationReadingDeviceTest.kt) · [资料引用](../../../app/src/androidTest/kotlin/com/hilex/app/knowledge/OfficeKnowledgeDeviceTest.kt) · [PDF 像素](../../../app/src/androidTest/kotlin/com/hilex/app/documents/HtmlPdfRendererDeviceTest.kt)

## Reconsider when

出现实际PDF内容质量/资源/平台兼容问题，或Owner接受OCR、区域高清读取、更多格式/生成编辑、云端原PDF协议时，基于样本和许可重新评估同一ADR，不自动加执行依赖。

## References

- [Android PdfRenderer](https://developer.android.com/reference/android/graphics/pdf/PdfRenderer)：隔离进程、FD和工作线程边界。
- [Android Page](https://developer.android.com/reference/android/graphics/pdf/PdfRenderer.Page)：API35文字及原生渲染。
- [Claude PDF支持](https://platform.claude.com/docs/en/build-with-claude/pdf-support)：文字/页面视觉结合，采用设计原则，不复制实现。
- [权限ADR](../permissions/001-session-authorization.md)：源读取、内部缓冲与视觉披露分别校验。

## Decision history

- **2026-12-09　HTML 转 PDF 的模型参数。** `documents_html_to_pdf` 在本地参数校验与输出路径解析时使用 Unicode 文件名正则，支持中文文件名。模型可见的 `filename` 保留类型和长度，工具说明要求使用 `.pdf` 文件名。内置模型 `gpt-6-luna` 的同请求对照中，带该正则时返回 HTTP 400，单独移除该正则后能收到完整工具调用。两种来源仍须恰选一个。

- **2026-11-30　一次编辑并保存。** 操作 Agent 使用 `documents_edit`，提供已读来源的路径、摘要、位置及替换文字。省略 `filename` 或提供源文件名时写回该请求绑定的来源，提供不同的同格式文件名时在会话成果目录独占创建，重名时报告冲突。`filename` 只接收文件名。源文件实际位于哪个目录由 `path` 确定，导入附件的路径只标识其副本。审批依据本次调用的实际写入目标，写入后核对结果，来源变化时需重新检查。Claude 的文本编辑器将按路径精确替换与创建放在一个公开工具内，OpenAI 的 apply patch 也通过一个工具描述具体路径上的文件操作。Word 和 PowerPoint 的文档库均以同一个 `save` 方法写入指定目标，保存到原路径就更新原件；这也符合 Owner 对移动端文档操作的要求。Helix 的写入目标限于已授权来源或会话成果目录。[Word 保存语义](https://python-docx.readthedocs.io/en/latest/user/documents.html) · [PowerPoint 保存语义](https://python-pptx.readthedocs.io/en/latest/user/presentations.html) · [Claude 文本编辑工具](https://platform.claude.com/docs/en/agents-and-tools/tool-use/text-editor-tool) · [OpenAI apply patch](https://developers.openai.com/api/docs/guides/tools-apply-patch)

- **2026-11-30　内容与视觉核对。** Claude 的演示文稿 Skill 分别读取每页文字、验证成品和渲染页面以检查溢出。Helix 的 `read` 提供已提取的文本与位置，`view` 可输出 Android 渲染的 PDF 页面或 DOCX 内嵌图片。PPT/PPTX 的版式核对需要打开成品或查看另行提供的 PDF。Claude 和 OpenAI 的视觉 PDF 输入都向模型提供逐页图像和提取文字。Helix 按需生成本地页面图像，`imagePrepared` 表示图像已就绪，实际送入模型还取决于该请求的视觉能力和授权。三个读取接口分别声明输出字段，正文块、单元格和幻灯片使用结构化结果。[Claude PDF](https://platform.claude.com/docs/en/build-with-claude/pdf-support) · [OpenAI PDF 输入](https://developers.openai.com/api/docs/guides/pdf-files) · [Claude 演示文稿 Skill](https://github.com/anthropics/skills/blob/main/skills/pptx/SKILL.md)

- **2026-11-30　按已读位置修改 Office 文字并交付副本。** Word 中的 Copilot 可按所选段落改写，PowerPoint 中的 Copilot 可按文本框改写，Claude 在会话中交付可下载的 Office 文件。Helix 的对话中没有 Office 编辑器选区，因此沿用 `documents_read` 实际返回的 Word 内容块或 PowerPoint 放映页号，用目标内的确切原文定位；如有歧义，要求提供更多原文。通过现有插件授权、隔离服务和成果列表交付新的 `.docx` 或 `.pptx`，保留用户原稿。结构化文字读回可以核对内容，视觉版式要在打开成品时检查。[Word 选区改写](https://support.microsoft.com/en-gb/word/copilot/edit-rewrite-content) · [PowerPoint 文本框改写](https://support.microsoft.com/en-us/powerpoint/copilot/elevate-your-presentation-game-with-copilot-s-text-rewrite-feature-in-powerpoint) · [Claude 文件交付](https://support.claude.com/en/articles/12111783-create-and-edit-files-with-claude)

- 编辑工具采用确切原文与替换文本。Anthropic 的文本编辑工具定义了唯一匹配，多个匹配时以更多上下文重试。Helix 将匹配范围限制在已读内容块或幻灯片；来源文件可能在读取后被用户或其他应用修改，因此对实际进入隔离服务的字节核对读取时返回的摘要。副本打开后仍能使用 Word 或 PowerPoint 继续编辑。[Anthropic 文本编辑工具](https://platform.claude.com/docs/en/agents-and-tools/tool-use/text-editor-tool)

- **2026-11-30　按幻灯片读取 PowerPoint。** Owner 要求在会话中直接阅读 `.ppt` 和 `.pptx`。PowerPoint 中的 Copilot 总结演示文稿时提供来源幻灯片引用。Helix 沿用可追溯到页的交互，通过现有文档插件检查页数，按演示顺序给出幻灯片编号、可提取的文本与备注。两种格式分别解析，沿用本地只读快照、当前会话来源授权和隔离读取服务。摘要应说明实际读到哪些页，图形或图片中的信息仅在有对应观测时引用。[Microsoft Copilot 总结演示文稿](https://support.microsoft.com/en-us/powerpoint/copilot/summarize-your-presentation-with-copilot-in-powerpoint)

- `.pptx` 按演示文稿的幻灯片 ID 列表和关系读取各页及其备注；旧版 `.ppt` 从当前编辑记录解析持久对象映射，增量保存后仍使用最终放映顺序。两种格式均返回结构化文本；仅有图片的页保留页号，复杂视觉内容需单独查看。宿主用真实格式样本验证页序、备注归属、分页边界和损坏输入，旧版另覆盖加密与增量保存。[PresentationML 文档结构](https://learn.microsoft.com/en-us/office/open-xml/presentation/structure-of-a-presentationml-document) · [Microsoft PowerPoint Binary File Format](https://learn.microsoft.com/en-us/openspecs/office_file_formats/ms-ppt/)

- **2026-11-30　从报告 HTML 生成 PDF。** 用户可在对话中要求生成 PDF，选用文档插件后，通过原有工具授权将新文件交付到成果列表。已有 HTML 走授权的文件读取路径。Claude 的文件创建功能采用对话内交付文件的方式，公开 PDF 技能用排版库生成段落和表格；Helix 沿用这一用户流程，并在设备上完成排版。[Claude 文件创建](https://support.claude.com/en/articles/12111783-create-and-edit-files-with-claude) · [Anthropic PDF skill](https://github.com/anthropics/skills/blob/main/skills/pdf/SKILL.md)
- 桌面 Chromium 的 `page.pdf()` 使用打印 CSS 输出 PDF 字节。Android 公共 WebView 打印接口将文档交给系统打印服务，会打开交互界面。为支持对话内直接生成文件，移动端使用静态报告 HTML、系统字体和 `PdfDocument` 排版；支持范围随工具说明提供。打开最终文件时继续使用原有 PDF 阅读路径。[Playwright PDF](https://playwright.dev/docs/api/class-page#page-pdf) · [Android HTML 打印](https://developer.android.com/training/printing/html-docs) · [Android PdfDocument](https://developer.android.com/reference/android/graphics/pdf/PdfDocument)

- PPTX 编辑在指定幻灯片的文本框与表格单元格中共同检查唯一原文。多处命中返回 `AMBIGUOUS_MATCH`，唯一匹配可在对应单元格内替换。读取时保留空单元格的列位置。Claude 文本编辑工具要求唯一匹配，PowerPoint Copilot 可依赖用户选中的文本框；Helix 通过已读页号和原文定位。[Claude 文本编辑工具](https://platform.claude.com/docs/en/agents-and-tools/tool-use/text-editor-tool) · [PowerPoint Copilot 文字改写](https://support.microsoft.com/en-us/powerpoint/copilot/elevate-your-presentation-game-with-copilot-s-text-rewrite-feature-in-powerpoint)
- 静态报告的十六进制颜色遵循 CSS 的 `RGB`、`RGBA`、`RRGGBB`、`RRGGBBAA` 顺序，在构造 Android 画笔颜色时转换透明度。验收将生成的 PDF 重新渲染，在白底上核对正文和半透明色块的像素。[CSS Color 4](https://www.w3.org/TR/css-color-4/#hex-notation)

- **2026-11-23**　`documents_read` 读取末页时，若本段文字被截断，返回 `eof=false` 及同页续读位置 `nextOffset`。读到末页文字末尾才返回 `eof=true`，避免模型在尚有可读文字时提前结束。

- **2026-11-18 收尾决策**：在原生隔离文档读取内采用官方扩展接口，不引入第三方解析器或 OCR 后端；缺少匹配设备时明确保留正向验收缺口。

- 2026-10-30：Owner 授权资料质量优化。知识导入复用同一隔离引擎与跨调用共享容量；工具调用和用户导入分别提供自己的来源授权，只共享取消/截止检查，不伪造工具调用身份。原生文本分段按 Unicode code point 保留换行和下一偏移，不能截断代理对；空文本不是空页/扫描页的确定证明。`SecurityException` 只说明加密或不受支持的安全方案，不能一概宣称仅需密码。平台能力、旧 Android 有限适配和原图查看保持区分；无新增 PDF 依赖、OCR 模型或内部版本。

- 2026-10-14：沿Owner已授权读取/总结范围采用原生隔离、逐页文本/视觉方案；排除编辑、生成、Office和云端PDF上传。

- 2026-10-14：Owner明确授权统一PDF/DOCX插件；采用Claude插件的组件组织和按需Skill、WordprocessingML结构读取，延续Android原生PDF与隔离边界。参考 https://code.claude.com/docs/en/plugins 、https://learn.microsoft.com/en-us/office/open-xml/word/structure-of-a-wordprocessingml-document 。无参考源码复制或新依赖。

## 文档技能调研补充（2026-11-18）

[DSH skill-office](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/skill/skill-office/README.md) 将按需技能指令与 [tool-office](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/document/tool-office/README.md) 的渲染/转换执行分开；技能加载不等于引擎可用。[OpenAI PDF skill](https://github.com/openai/skills/blob/main/skills/.curated/pdf/SKILL.md) 编排 Python 提取与 Poppler 页图；[Anthropic PDF skill](https://github.com/anthropics/skills/blob/main/skills/pdf/SKILL.md) 和 [DOCX skill](https://github.com/anthropics/skills/blob/main/skills/docx/SKILL.md) 提供按任务选择提取、结构编辑及视觉验证的指导。这些公开技能不是解析器，也不证明 Android 已有其桌面依赖。

本次复用已有 `documents` 插件和 `document-reading` Skill：原生 PDF 隔离分页、API 35+ 文本、旧版页图，以及 DOCX 结构块/内嵌图像。技能负责按需路由，插件报告实际页/块、方法、coverage、截断和错误；不新增通用文档框架，不把现有 DOCX 结构读取宣传成 Word 排版渲染。OCR、LibreOffice/Pandoc/Poppler/Python 后端没有因此成为 Android 已交付能力；只有后续实际需求、可用运行时与单独验证支持时再采用。会话附件与知识库 Documents 的导入、检索和授权语义保持独立。

Android 官方 [PdfRendererPreV](https://developer.android.com/reference/android/graphics/pdf/PdfRendererPreV) / [Page](https://developer.android.com/reference/android/graphics/pdf/PdfRendererPreV.Page) 提供 S Extensions 13 的文字读取接口，这不是 OCR。当前 compileSdk 37 的接口已核对；`DocumentReaderService` 按 API 与扩展版本同时守卫 PreV 分支，复用现有隔离、分页、Unicode 截断与错误链路；知识导入复用相同平台条件，但不改变知识条目与会话附件的独立语义。2026-11-18 收尾已实现此分支，API29 与 API34（S 扩展7）降级回归已运行；目前没有 API31–34/S 扩展13+ 的设备正向验收，不能以 API36 或低扩展设备通过替代。详细候选结果见 HXA-049。
