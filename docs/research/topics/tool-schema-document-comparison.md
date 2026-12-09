# `documents_*` 工具输入 schema 对照

当前注册表有 5 个工具。对 `documents_html_to_pdf`，三个独立 MCP 实现都接收内联 HTML，其中一个也接收本地文件路径。三个样本均未给 HTML 字符串声明 `maxLength`，均未用根对象 `minProperties` / `maxProperties` 表达来源二选一。两个手写 `tools/list` 清单省略 `additionalProperties`，一个 Zod 实现的转换器生成 `additionalProperties: false`。后者可以证明对外 schema 有这个值，但不能证明工具作者显式选择了拒绝额外字段。[本地注册表](../../../extensions/documents/src/main/kotlin/com/hilex/extensions/documents/DocumentTools.kt#L39-L48) · [手写清单一](https://github.com/jesamkim/html2pdf/blob/6a7aacb59d63ad55280004187c93ad22b394e030/src/index.ts#L15-L88) · [手写清单二](https://github.com/iamsalt/mcp-html2pdf/blob/c3cccbe751be2ef5e29327bb9ea93c1c7e38326a/src/mcp-server.ts#L28-L63) · [生成清单](https://github.com/4kk11/mcp-html2pdf/blob/9763b57087c5227fafb3c8290cd1fded8bb53eb3/src/index.ts#L26-L82)

## Helix 当前输入

各行根均为 `object`，根上均无 `maxLength`。`?` 表示未列入根的 `required`。`maxLength` 一列列全带该关键字的属性，其余属性均未声明。五个工具均无对象类型的输入属性，三个对象关键字只出现在表列的根位置。

| 工具 | 参数与形状 | 属性 `maxLength` | 根 `minProperties` | 根 `maxProperties` | 根 `additionalProperties` |
|---|---|---|---|---|---|
| `documents_inspect` | `path` 字符串，指向已授权的 PDF、DOCX、PPT 或 PPTX | `path` 4096 | 无 | 无 | `false` |
| `documents_read` | `documentRef` 字符串；可选整数 `page?`、`offset?`、`limit?`（PDF），`startBlock?`（DOCX），`startSlide?`（PPT/PPTX） | `documentRef` 4096 | 无 | 无 | `false` |
| `documents_view` | `documentRef` 字符串；PDF 使用整数 `page?` 与 `region?`，后者是恰好 4 个 0–1 数值组成的数组；DOCX 使用字符串 `imageId?`，该格式查看图片时需要它 | `documentRef` 4096，`imageId` 128 | 无 | 无 | `false` |
| `documents_html_to_pdf` | `filename` 字符串必填，`html?`、`path?` 均为字符串，恰选一个 | `html` 2097152，`path` 4096，`filename` 100 | 2 | 2 | `false` |
| `documents_edit` | `path`、`sourceSha256`、`oldText`、`newText` 均为必填字符串，`location` 为从 1 起的必填整数，`filename?` 为字符串 | `path`、`filename`、`oldText`、`newText` 各 4096；`sourceSha256` 仅以 `pattern` 规定 64 位小写十六进制 | 无 | 无 | `false` |

`read.limit` 的 20000 是单次读取的码点上限，声明为整数的 `maximum`。`view.region` 用 `minItems` 和 `maxItems` 表达坐标个数。两者都不属于本次比较的对象属性数量或字符串长度限制。[读取与查看定义](../../../extensions/documents/src/main/kotlin/com/hilex/extensions/documents/DocumentTools.kt#L320-L385) · [区域定义](../../../extensions/documents/src/main/kotlin/com/hilex/extensions/documents/DocumentTools.kt#L434) · [读取限额](../../../extensions/documents/src/main/kotlin/com/hilex/extensions/documents/DocumentContract.kt#L46)

HTML 导出同时依赖 `required: [filename]`、仅允许三个已知键以及根对象恰有两个键，三者共同表达二选一。模型输入保留这四个关键字，省略执行描述符上的 `filename.pattern`。执行时仍校验 `.pdf` 文件名，并分别检查内联 HTML 的 UTF-8 字节数或源文件字节数。JSON Schema 的字符串长度和 UTF-8 字节数在非 ASCII 输入上可以不同。[导出定义](../../../extensions/documents/src/main/kotlin/com/hilex/extensions/documents/HtmlPdfTool.kt#L18-L67) · [模型输入投影](../../../app/src/main/kotlin/com/hilex/app/application/tools/FileToolArguments.kt#L132-L158) · [执行检查](../../../app/src/main/kotlin/com/hilex/app/documents/HtmlPdfExport.kt#L40-L57)

## HTML 转 PDF 的三个独立 MCP 样本

以下检查工具注册和 `ListToolsRequestSchema` 处理器。前两行的“无”指处理器返回的手写 JSON 中没有该键。第三行沿处理器使用的转换函数和锁定版本追踪结果。三行根均无 `maxLength`，字符串属性上的存在性另列。

| MCP 工具与证据层 | 实际参数与必填关系 | 字符串属性 `maxLength` | 对象 `minProperties` | 对象 `maxProperties` | 对象 `additionalProperties` |
|---|---|---|---|---|---|
| jesamkim `convert_html_to_pdf`，手写 JSON | 平铺对象，无 `required`。字符串 `htmlPath`、`htmlContent`、`outputPath`、`format`（枚举）、`marginTop/Bottom/Left/Right`（四个独立字段）、`headerTemplate`、`footerTemplate`；布尔 `landscape`、`printBackground`、`displayHeaderFooter`、`waitForNetworkIdle`；数值 `scale`、`timeout` | 所有字符串均无 | 根无 | 根无 | 根无 |
| iamsalt `convert_html_to_pdf`，手写 JSON | 必填 `html:string`，可选 `options:object`。其内有字符串枚举 `format`、`orientation`，布尔 `printBackground`、`saveToFile`，数值 `scale`，字符串 `filename`，对象 `margins` 内含 `top/bottom/left/right` 四个字符串。两层子对象均无必填键 | 含 `html`、`options.filename`、各边距在内均无 | 根、`options`、`options.margins` 均无 | 三处均无 | 三处均无 |
| 4kk11 `convert_to_pdf`，Zod → `zodToJsonSchema` | 必填 `html:string`，可选 `options:object`，其 `format` 为有默认值的字符串枚举，`margin` 为有默认值的对象，内含有默认值的 `top/bottom/left/right` 字符串。未暴露路径或文件名输入 | 含 `html` 在内均无 | 根、`options`、`options.margin` 均无 | 三处均无 | 工具源三处均未显式声明；转换器三处均生成 `false` |

**本地路径与内联 HTML。** jesamkim 的 `tools/list` 直接返回常量。执行器在两个来源都为空时失败；两者均有值时先取 `htmlPath`。因此该样本证明两种输入形式均有真实用途，却没有“必须恰选一个”的 schema 或执行语义。`outputPath` 可省略，也不同于 Helix 必填的输出文件名。[声明与列表处理器](https://github.com/jesamkim/html2pdf/blob/6a7aacb59d63ad55280004187c93ad22b394e030/src/index.ts#L15-L131) · [执行分支](https://github.com/jesamkim/html2pdf/blob/6a7aacb59d63ad55280004187c93ad22b394e030/src/pdf-converter.ts#L44-L73)

**手写嵌套对象。** iamsalt 把输出文件名放在 `options.filename`，只要求 `html`。同一清单另设 `convert_url_to_pdf` 接受 URL。表中采用 HTML 工具自己的输入，没有把相邻 URL 工具的参数计入。处理器直接返回 `tools` 数组。[输入及列表处理器](https://github.com/iamsalt/mcp-html2pdf/blob/c3cccbe751be2ef5e29327bb9ea93c1c7e38326a/src/mcp-server.ts#L28-L105)

**生成的对象策略。** 4kk11 的列表处理器直接调用 `zodToJsonSchema(ConvertToPdfSchema)`。锁文件解析为 Zod 3.24.2 和 zod-to-json-schema 3.24.5。三个普通 `z.object` 均使用 Zod 的默认 `strip`；转换器默认 `removeAdditionalStrategy: "passthrough"`、`rejectedAdditionalProperties: false`，其对象解析器在 `strip` 分支写入 `false`。调用处理器另用 Zod `.parse(args)`，所以清单的封闭对象与 Zod 剥离未知键的执行行为应分别记录。本行是根据固定版本代码复核的生成结果，未采集在线服务的运行报文。[工具及调用处理器](https://github.com/4kk11/mcp-html2pdf/blob/9763b57087c5227fafb3c8290cd1fded8bb53eb3/src/index.ts#L26-L91) · [依赖锁](https://github.com/4kk11/mcp-html2pdf/blob/9763b57087c5227fafb3c8290cd1fded8bb53eb3/package-lock.json) · [Zod 对象默认值](https://unpkg.com/zod@3.24.2/lib/types.js) · [转换器默认选项](https://unpkg.com/zod-to-json-schema@3.24.5/dist/esm/Options.js) · [对象转换分支](https://unpkg.com/zod-to-json-schema@3.24.5/dist/esm/parsers/object.js)

## 检查、读取、查看与编辑

本表记录上游实际注册为工具的参数声明。每行都是平铺对象，根无显式 `maxLength`。后三列分别检查根的三个对象关键字。“无”仅指所引工具源码无显式约束；这些 Python 装饰器或 Go SDK 构造调用的最终 `tools/list` 未实测，不能据此声称 SDK 也省略了该键。

| Helix 工具 | 上游工具与真实输入 | 字符串 `maxLength` | 根 `minProperties` | 根 `maxProperties` | 根 `additionalProperties` | 能对应的行为与边界 |
|---|---|---|---|---|---|---|
| `documents_inspect` | Ida-PDF `pdf_info(name: str)`，必填 | `name` 无 | 无 | 无 | 无 | 以已上传文档名取页数、页面尺寸等元数据。Helix 接受路径并创建会话快照引用。[注册与实现](https://github.com/L8teNever/Ida-PDF/blob/3ebb59ef30e7be45b9db4607b417d9743f17028e/app/server.py#L128-L140) |
| `documents_inspect` | go-docs-mcp `get_document_metadata(filename: string)`，必填 | `filename` 无 | 无 | 无 | 无 | 直接按文件名检查元数据。`WithOutputSchema` 作用于结果。[工具注册](https://github.com/drolosoft/go-docs-mcp/blob/725525c6d65abfa9c24b22ae43652c6e54700575/main.go#L442-L454) |
| `documents_read` | Loupe `read_result(jobId: string, document: string, pageStart?: integer, pageCount?: integer)`，两个整数若传入均至少为 1 | `jobId`、`document` 均无 | 无 | 无 | 无 | 单份文档处理成功即可从指定页读一段，此时所属作业仍可运行；Helix 还支持页内码点、块和幻灯片定位。[Zod 注册](https://github.com/coreprocess/loupe-mcp/blob/3ced38383072b4e0d997f143d4b635c583d7671b/src/tools/tools.ts#L240-L255) |
| `documents_read` | pdf-reader-mcp `read_local_pdf(path: str)`，必填 | `path` 无 | 无 | 无 | 无 | 按路径抽取整份 PDF 文本，没有分页输入。[注册与实现](https://github.com/trafflux/pdf-reader-mcp/blob/9a23576374488832dda8790accab805be5e9356c/src/server.py#L50-L73) |
| `documents_view` | Ida-PDF `pdf_seite_als_bild(name: str, seite: int, dpi: int = 150)`，前两项必填 | `name` 无 | 无 | 无 | 无 | 把指定 PDF 页渲染为 PNG；运行时限制 DPI，未声明矩形裁区。[注册与实现](https://github.com/L8teNever/Ida-PDF/blob/3ebb59ef30e7be45b9db4607b417d9743f17028e/app/server.py#L142-L155) |
| `documents_view` | go-docs-mcp `extract_images(filename: string, page?: number, max_images?: integer)`，`filename` 必填 | `filename` 无 | 无 | 无 | 无 | 抽取 PDF 内嵌图像，可按页筛选；与 Helix 的 DOCX 内嵌图像查看部分对应，但定位方式不同。`max_images` 限返回图数。[工具注册](https://github.com/drolosoft/go-docs-mcp/blob/725525c6d65abfa9c24b22ae43652c6e54700575/main.go#L469-L489) |
| `documents_edit` | Office-Word-MCP `search_and_replace(filename: str, find_text: str, replace_text: str)`，三项均必填 | 三个字符串均无 | 无 | 无 | 无 | DOCX 文本替换是直接同类。上游声明替换全部匹配；Helix 限定版本哈希和 DOCX 块或 PPTX 幻灯片位置，要求旧文本在目标内唯一，允许空 `newText` 表示删除。[注册](https://github.com/GongRzhe/Office-Word-MCP-Server/blob/a3bbbb6d6167e68cf855d73ef7dc6cd8cfbfedba/word_document_server/main.py#L275-L283) · [执行函数](https://github.com/GongRzhe/Office-Word-MCP-Server/blob/a3bbbb6d6167e68cf855d73ef7dc6cd8cfbfedba/word_document_server/tools/content_tools.py#L431-L470) · [Helix 编辑定义](../../../extensions/documents/src/main/kotlin/com/hilex/extensions/documents/OfficeTextTool.kt#L10-L61) |

## 五个工具的普通模型输入 Schema（待审）

以下审查输入 Schema 的关键词。`required` 回答模型必须提交哪些**现有业务参数**；调整业务操作本身（例如改为由宿主绑定文档版本）另需对应操作的先例与审核。字段解释使用 `description` 标明来源、单位和省略语义。`default` 不用来代替执行器取默认值。普通根对象采用 `type: object`、`properties`、`required`；省略根 `additionalProperties` 的直接主流实例是 Gemini CLI 明确支持 PDF 的 `read_file` 默认声明，两个 HTML→PDF 手写清单也采用这个形状。OpenAI strict 的协议编码另见 ADR。[Gemini CLI 实际 JSON Schema](https://github.com/google-gemini/gemini-cli/blob/47337ee168e88a99efc7a3f88fefcb539156d9e6/packages/core/src/tools/definitions/model-family-sets/default-legacy.ts#L84-L108)

| 工具 | 普通模型声明保留的关键词及位置 | 省略的关键词及理由（业务校验仍执行） |
| --- | --- | --- |
| `documents_inspect` | `path` 保留 `type: string`、`description` 并列入根 `required`。Gemini 文件读取路径和 go-docs 元数据文件名都有直接字段依据。 | `path.minLength/maxLength` 省略，Gemini 的路径只声明类型与用途；接口处理空路径、授权和存在性。 |
| `documents_read` | `documentRef` 为必填字符串，五个可选位置或窗口字段为整数，用 `description` 分别标明格式和单位。PDF 页号从 1 起，写入字段说明。 | 省略引用的 `minLength/maxLength`、各整数的 `maximum`。PDF `page.minimum` 也省略。社区 Loupe 明确声明一基页号下界，所查主流 Gemini 声明的下界用于文本行号；尚无主流同用途页号下界的依据。`offset`（页内码点）、`limit`（码点数）、`startBlock`、`startSlide` 的 `minimum` 也省略：查到的上游分页或行号声明没有这些同单位边界。服务端继续执行窗口限制，默认值写在说明中。 |
| `documents_view` | 必填 `documentRef:string`，可选 `page:integer`、`imageId:string`、`region:array`；`region.items.type: number` 说明每个坐标的类型。字段 `description` 指明页号从 1 起、DOCX 图像 ID 的来源、裁区顺序及单位。社区 PDF MCP 的 `pdf_render_pages` 直接注册 可省略且可空的 `clip: list[float]`，说明使用相同顺序及 0–1 页面分数，参数类型未附数组长度或数值界。其执行器对越界值的处理与 Hilex 分别核对。[注册及字段说明](https://github.com/jztan/pdf-mcp/blob/88d3d4543591e7f3cf2bf67c81f379995c3ca577/src/pdf_mcp/tools/render.py#L30-L62) · [裁区类型](https://github.com/jztan/pdf-mcp/blob/88d3d4543591e7f3cf2bf67c81f379995c3ca577/src/pdf_mcp/tools/_render.py#L280-L282) | 省略 `documentRef/imageId.minLength/maxLength`、`page.minimum/maximum`、`region.minItems/maxItems` 和 `region.items.minimum/maximum`。查看工具样本未声明这些约束；实际裁区须经四坐标、边界和顺序检查。 |
| `documents_html_to_pdf` | 三个字符串以 `type` 和 `description` 说明 HTML 内容、输入路径和输出名。当前 `required: [filename]` 缺少同类依据。待审目标将 `filename` 改为可选，省略时由导出器生成未占用的文件名并返回实际路径。仅在导出器同时支持省略时才移除这一必填项。Playwright MCP 的页面导出源码使用 `z.string().optional().describe(...)`，可复核文件名层的做法。[Playwright PDF 定义](https://github.com/microsoft/playwright/blob/01d957d00167a1b8c6f43c90299e804747facca1/packages/playwright-core/src/tools/backend/pdf.ts#L21-L38) | 省略 `html/path.minLength`、三个字符串的 `maxLength` 和 `filename.pattern`；根省略 `minProperties/maxProperties/additionalProperties`。三个 HTML 输入、两个输出名和根对象的证据见上方逐实现表。Playwright 从当前页打印，仅为输出字段提供主流佐证。 |
| `documents_edit` | 根 `required` 对应现有接口的 `path,sourceSha256,location,oldText,newText`；`filename` 可选。`location` 为整数，其他字段为字符串。`description` 说明 `sourceSha256` 来自 inspect、位置起点与空新文本的含义。Office-Word-MCP 和 DSH 对路径、旧文本与新文本有直接依据。所查上游未要求模型提供哈希。[DSH 输入声明](https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/tool-fs/src/edit.ts#L90-L99) | 省略 `sourceSha256.pattern`、`filename.pattern`、`path/filename/oldText/newText.minLength/maxLength`、`location.minimum/maximum`。所查编辑声明没有这些同字段约束，空新文本的删除语义已有主流说明先例。运行时继续检查哈希、唯一匹配、位置和输出文件名。 |

这些样本支持按文档标识检查、按页读取或渲染、按旧文本和新文本编辑，以及把 HTML 文本或文件转换为 PDF。样本中没有与 Helix 的 4096、128、100 或 2097152 字符上限逐字段对应的声明，也没有以对象键数编码 HTML 来源互斥的先例。这些值的证据来自 Helix 当前实现；同类工具的存在本身不能确立具体阈值或主流采用程度。
