# 文件、执行与时间工具的模型输入对照

2026-12-09。左栏列模型工具，参数后的 `?` 表示可省略。上游列使用该工具的实际字段名。DSH 为 Agent 自有工具；Filesystem、Time 为 MCP 官方参考服务；zip-mcp、mcp-v8 和 mark3labs 是独立 MCP 实现，其字段属于该服务的具体做法。

## 文件

| 工具 | Hilex 输入 | 同类工具怎样设计 |
| --- | --- | --- |
| `read` | `path, offset?, maxBytes?, maxEntries?, includeSha256?` | DSH `read(file_path, offset?, limit?)` 读取文本，offset 从第 1 行计，limit 也是行数；Hilex 文件 offset 是从零开始的字节位置，目录 offset 是条目位置。两种窗口不能直接换名。[DSH read][read] |
| `write` | `path, content, append?, overwrite?` | DSH `write(file_path, content)` 写完整文本，沙箱支持提权时另加权限字段。它的业务参数没有 append 或 overwrite 开关。[DSH write][write] |
| `edit` | `path, oldText, newText, replaceAll?` | DSH `edit(file_path, old_string, new_string, replace_all?)`。前三项必填，默认要求一次匹配，`replace_all=true` 才全量替换，空新文本可删除匹配。属于同一操作的直接先例。[DSH edit][edit] |
| `glob` | `path, pattern?, ignoreCase?, exclude?, offset?, maxResults?` | DSH `glob(pattern, path?)` 要求模式，路径默认工作目录。Hilex 则要求目录，模式默认 `**/*`；排除和分页没有对应输入。[DSH glob][glob] |
| `grep` | `path, query, pattern?, ignoreCase?, exclude?, offset?, maxResults?` | DSH `grep(pattern, path?, include?)` 的 `pattern` 是 ripgrep 正则，`include` 是文件名 glob；Hilex `query` 是单行文本，`pattern` 筛选文件。两处同名 `pattern` 的含义不同。[DSH grep][grep] |
| `view_image` | `path` | Filesystem `read_media_file(path)` 同样只要求路径，读图可返回图像内容块，还支持音频等其他输入。[Filesystem 声明][fs] |
| `files_stat` | `path` | Filesystem `get_file_info(path)` 用单一路径查询文件或目录元数据，大小、类型、时间属于结果。[Filesystem 声明][fs] |
| `files_mkdir` | `path` | Filesystem `create_directory(path)` 用单一路径，可创建父目录；已存在的目录无需额外参数。[Filesystem 声明][fs] |
| `files_copy` | `source, destination, overwrite?` | Filesystem `copy_file(source, destination)` 两项必填；目标已存在即失败，其声明没有覆盖开关。[Filesystem 声明][fs] |
| `files_move` | `source, destination, overwrite?` | Filesystem `move_file(source, destination)` 同时表达移动和改名，要求目的路径不存在。[Filesystem 声明][fs] |
| `files_delete` | `path` | mark3labs `delete_file(path, recursive?)` 要求路径，额外布尔参数控制递归删除目录，默认 false。它给出了路径字段的先例，递归属于额外能力。[删除工具注册][delete] |
| `files_archive` | `source, destination, format?, overwrite?` | zip-mcp `compress(input, output, options?)`。input 可为一路径或路径数组，output 为 ZIP 路径；覆盖和压缩级别位于 options。该工具专做 ZIP，未提供 TAR 枚举。[压缩声明][zip] |
| `files_extract` | `source, destination` | zip-mcp `decompress(input, output, options?)` 要求源 ZIP 路径和目的目录；options 可设置覆盖、创建目录等。[解压声明][unzip] |

Hilex 注册与声明见[文件注册](../../../app/src/main/kotlin/com/hilex/app/AppWorkspaceTools.kt)、[搜索输入](../../../tools/files/src/main/kotlin/com/hilex/tools/files/SearchToolContract.kt)和[图像输入](../../../tools/files/src/main/kotlin/com/hilex/tools/files/ViewImageTool.kt)。

## 执行、作业和时间

| 工具 | Hilex 输入 | 同类工具怎样设计 |
| --- | --- | --- |
| `bash` | `script, workspace?, cwd?, environment?, files?, artifacts?, timeoutSeconds?, run_in_background?, waitMode?, waitMillis?, leaseSeconds?, description?`（展示参数） | DSH `bash(command, description, timeoutMs?, workdir?)` 要求命令和界面说明，后台能力启用时才加入 `run_in_background?`，沙箱启用时还可加入权限及理由。时间单位为毫秒。[DSH bash][bash] |
| `code_javascript_run` | `code, input?, access?` | mcp-v8 无状态 `run_js` 接收 `code` 或 `file` 二选一，另可填 `heap_memory_max_mb` 和 `execution_timeout_secs`。它直接返回控制台输出；其工具清单没有与 Hilex `access` 同义的入参。[mcp-v8 注册表导出][js] |
| `code_linux_job_status` | `originalCallId` | DSH `job_list()` 无参数，返回一组状态；mcp-v8 `get_execution(execution_id)` 则以单个执行 ID 查询。后者是单项状态查询的直接字段对照。[DSH jobs][jobs] · [mcp-v8 查询][query] |
| `code_linux_job_cancel` | `originalCallId` | DSH `job_kill(job_id, reason?)` 要求启动时返回的 ID，取消原因可省略。mcp-v8 `cancel_execution(execution_id)` 只需要 ID。[DSH jobs][jobs] · [mcp-v8 注册表][query] |
| `code_linux_job_collect` | `originalCallId` | DSH `job_output(job_id, wait?, timeout_ms?)` 读取增量输出或最终结果。它支持读取结果；该输入没有 Hilex 结算、产物登记的参数。[DSH jobs][jobs] |
| `code_linux_job_read_log` | `logRef, source, stream, cursor?` | mcp-v8 `get_execution_output(execution_id, line_offset?, line_limit?, byte_offset?, byte_limit?)` 读取分页控制台日志。它用行或字节坐标续读，未提供 Hilex 的 saved/live 与 stdout/stderr 两个选择器。[日志输入][logs] |
| `jobs_await` | `handles, condition?`，条件 ANY/ALL | DSH `job_output(job_id, wait?, timeout_ms?)` 对一个句柄等待。它给出等待、超时和句柄来源的先例，不能佐证多句柄 ANY/ALL。[DSH jobs][jobs] |
| `time_now` | `{}` | MCP Time `get_current_time(timezone?)` 允许传 IANA 时区，省略时使用服务器本地时区。无参调用在两者中均可表达。[Time 服务][time] |

Hilex 声明见[Bash](../../../app/src/developer/kotlin/com/hilex/app/proot/LinuxRunTool.kt)、[后台控制](../../../app/src/developer/kotlin/com/hilex/app/proot/DetachedJobTools.kt)、[日志](../../../app/src/developer/kotlin/com/hilex/app/proot/ProotLogTool.kt)、[JavaScript](../../../runtime/quickjs/src/main/kotlin/com/hilex/runtime/quickjs/tool/CodeJavascriptRunTool.kt)和[当前时间](../../../tools/framework/src/main/kotlin/com/hilex/tools/framework/TimeNowTool.kt)。

## 普通函数模型声明的逐项取舍（待审）

“当前”指 Hilex 的 `ModelToolSchema`，位于 Provider 编码前。以下数值均为 Hilex 声明实值。建议省略的关键词只涉及普通模型声明，原有参数、校验、默认行为和执行限额继续适用。[模型投影](../../../app/src/main/kotlin/com/hilex/app/application/tools/ToolModelSchemaProjection.kt) · [待审 ADR](../../adr/tools/001-descriptor-contract.md#schema-proposal)

**根对象与描述的位置。** 当前 21 项根均有 `type:object`、`additionalProperties:false`。保留对象类型。除 `time_now` 外，每项保留根 `properties` 和 `required`，成员与必填项见前两表，无 `?` 即必填。字段保留原有类型与说明；JS 的自由输入另列。13 个文件工具及 `bash` 当前还在 Schema 根 `description` 加路径提示，`edit/write` 同处说明何时须先读目标。建议这 14 项省略根 `description`：Filesystem 将路径规则放入参数说明，DSH 将调用条件放入工具或字段说明，均未在 Schema 根重复。路径、版本和工作目录指引应保留在相应字段或工具说明。`bash.properties.description` 是模型填写的展示参数，有 DSH 同位置先例。

| 根 `additionalProperties` 的待审取舍 | 工具与证据 |
| --- | --- |
| 保留 `false` | `view_image`。Codex 同名工具 `parameters` 明确设置 `false`。[Codex][codex-image] |
| 省略 | `read/write/edit/glob/grep/bash` 及 `code_linux_job_cancel/collect`。DSH 对应工具使用参数简写，根不写此键；`job_kill/job_output` 分别对应取消与取结果。[DSH 编译][dsl] · [取消][kill] · [取结果][jobs] |
| 省略 | `files_stat/mkdir/copy/move`。Filesystem 以 `jsonSchema2020(shape)` 注册 Zod 对象，根元数据显式指定方言；作者未指定封闭性。这里仅核实服务注册层，未将 SDK 生成结果作为 Hilex 普通函数的依据。[官方注册][fs] |
| 省略 | `files_delete/archive/extract`、`code_javascript_run`、`code_linux_job_status/read_log`、`jobs_await`、`time_now`。未核实主流 Agent 对这些相同操作显式封闭根对象。Codex 的 `wait_agent` 操作子 Agent，其 `false` 不外推到 Linux 作业；Time 为 FastMCP 形参声明，社区参考表也不证明根对象封闭。此选择仅影响模型声明，执行入口继续拒绝未知字段。[Codex 等待][codex-wait] · [官方 Time][time] · [社区查询][query] |

本地及上游声明入口见以下来源。[Codex 图像][codex-image] · [Codex 等待][codex-wait] · [DSH 作者定义与编译][dsl] · [路径投影](../../../app/src/main/kotlin/com/hilex/app/application/tools/FileToolArguments.kt) · [展示投影](../../../app/src/main/kotlin/com/hilex/app/application/tools/ToolPresentationMetadata.kt)

表中字段从根 `properties` 起算。字符串长度区间表示 `minLength/maxLength`，数值区间表示 `minimum/maximum`，仅写上限时只有相应的 `max*`。`default` 专指结构化注解。DSH 与 Codex 提供 Agent 自有声明；Filesystem 与 Time 提供官方 MCP 服务注册声明；社区样本仅用于核对其自身输入。没有同义字段的行明确标出证据边界。

| 工具 | 当前关键词与位置 | 模型声明取舍及上游依据 |
| --- | --- | --- |
| `read` | `path` 字符串上限 512；`offset/maxBytes/maxEntries` 整数范围分别为 0…2⁶³−1、1…1048576、1…1000，`default` 分别为 0、1048576、200；`includeSha256` 布尔 `default:false`。 | 省略路径长度、三个数值范围和四个 `default`，描述保留窗口单位、缺省行为与页大小。DSH 的 `file_path` 为字符串，`offset/limit` 为 number，缺省行数写在描述；Filesystem `head/tail` 的下界 0 约束行数，不能佐证字节或目录窗口。[DSH][read] · [Filesystem][fs] |
| `write` | `path/content` 字符串上限 512、4194304；`append/overwrite` 为布尔，仅 `overwrite.default=false`。 | 省略两个 `maxLength` 和 `overwrite.default`，描述保留覆盖条件。DSH 两项必填字符串均无长度关键词，未声明这两个开关。[DSH][write] |
| `edit` | `path/oldText/newText` 字符串上限 512、1048576、1048576；`replaceAll` 布尔 `default:false`。 | 省略三个 `maxLength` 和 `default`。DSH 的三个字符串均无限长关键词，`replace_all` 的缺省值在说明中。保留空替换串和匹配次数的说明。[DSH][edit] |
| `glob` | `path` 长度上限 512；`pattern` 长度 1…256、`default:"**/*"`；`ignoreCase.default=false`；`exclude` 为数组，`maxItems:8`，`items.type:string`；`offset/maxResults` 整数范围 0…20000、1…100，`default` 为 0、40。 | 保留 `exclude.items`，官方 Filesystem `search_files.excludePatterns` 注册为 `z.array(z.string())`，无数量上限。[Filesystem][fs] 其余长度、数量、数值界限和四个 `default` 省略，默认 glob 与续页方式在说明中给出。DSH 使用必填字符串 `pattern` 和可选字符串 `path`，没有分页字段或同值上限。[DSH][glob] |
| `grep` | 与 `glob` 的同名字段完全相同；另有必填字符串 `query`，长度 1…256，`query.pattern` 限制为非空单行。 | 共享字段按 `glob` 处理；省略 `query.minLength/maxLength/pattern`，保留单行字面文本说明。DSH `properties.pattern` 是调用者填写的 ripgrep 正则字符串，`include` 是文件 glob。两项声明均未给字符串设置 Schema 关键词 `pattern`。Hilex 的 `properties.pattern` 同样是业务字段，筛选文件。[DSH][grep] · [Hilex 输入](../../../tools/files/src/main/kotlin/com/hilex/tools/files/SearchToolContract.kt) |
| `view_image` | `path` 字符串长度 1…4096。 | 省略两个长度键。Codex 自有 `view_image.path` 明确为必填字符串加描述，无长度键；官方 Filesystem 也用 `z.string().describe(...)`。[Codex][codex-image] · [Filesystem][fs] |
| `files_stat` | `path` 字符串上限 512。 | 省略 `maxLength`。官方 Filesystem `get_file_info.path` 通过 `pathArg` 声明字符串和说明。[Filesystem][fs] |
| `files_mkdir` | `path` 字符串上限 512。 | 省略 `maxLength`。官方 Filesystem `create_directory.path` 使用同一 `pathArg`，已有目录的行为在说明中。[Filesystem][fs] |
| `files_copy` | `source/destination` 字符串上限各 512；`overwrite` 布尔 `default:false`。 | 省略两个长度键及结构化 `default`。官方 Filesystem 对应两个字符串均无长度键，目的路径说明给出已存在时的行为；本地仍支持显式覆盖。[Filesystem][fs] |
| `files_move` | `source/destination` 字符串上限各 512；`overwrite` 布尔 `default:false`。 | 省略两个长度键和 `default`。官方 Filesystem 的两个 `pathArg` 仅声明字符串和路径说明，目的地冲突条件写在说明。[Filesystem][fs] |
| `files_delete` | `path` 字符串上限 512。 | 省略 `maxLength`。未核实主流 Agent 专用删除工具的同义限制。社区 mark3labs 用 `WithString` 和必填标记注册路径；不据此加入递归参数。[社区注册][delete] |
| `files_archive` | `source/destination` 字符串上限各 512；`format` 字符串 `enum:[zip,tar]`；`overwrite` 布尔 `default:false`。 | 省略两个长度键和 `default`。省略结构化 `enum`，在 `format.description` 明列 `zip/tar` 与缺省 ZIP，本地归档器继续校验。社区 zip-mcp 仅生成 ZIP，不能佐证 TAR 或枚举值；未核实主流 Agent 同义格式声明，不增添格式或限制。[社区压缩][zip] · [本地格式声明](../../../tools/files/src/main/kotlin/com/hilex/tools/files/FilesArchiveTool.kt) |
| `files_extract` | `source/destination` 字符串上限各 512。 | 省略两个 `maxLength`。社区 zip-mcp 解压输入与输出均声明为字符串；没有主流同义长度限制依据，省略额外格式、覆盖选项。[社区解压][unzip] |

| 执行、作业和时间工具 | 当前关键词与位置 | 模型声明取舍及上游依据 |
| --- | --- | --- |
| `bash` | `script` 长度 1…8192，`cwd` 长度上限 128，展示用 `description` 长度上限 160，`workspace` 为字符串；`files/artifacts` 的 `maxItems:64`、`items.type:string`；`environment.maxProperties:64`，其 `additionalProperties.type` 为 `[string,number,boolean]`。`timeoutSeconds/waitMillis/leaseSeconds` 整数范围分别为 1…60、250…15000、1…1800；`run_in_background` 为布尔，`waitMode.enum=[BACKGROUND,AUTO]`。 | 保留两个数组的 `items.type:string` 表达路径列表，官方 Filesystem 的 `read_multiple_files.paths` 同样注册字符串路径数组；该先例只支持元素类型。`environment` 保留对象类型，省略值级 `additionalProperties` 联合类型，在字段说明列出可转为文本的值。省略三个字符串的长度约束、数组上限、映射数量和三个时间范围；省略 `waitMode.enum`，在说明中列模式、适用条件与时间单位。DSH `command/workdir/description` 均无长度键，`timeoutMs` 描述配置上限，`run_in_background` 条件注册。它没有这两个数组、环境映射、租约或等待模式，不能为本地数值或枚举背书。[DSH][bash] |
| `code_javascript_run` | `code` 字符串 `maxLength:262144`；`input` 仅有 `description`，可为任意 JSON；`access` 字符串 `enum:[isolated,native]`。 | 省略 `code.maxLength`；说明保留源码大小的执行限制及单位。保留 `input` 的自由值，省略 `access.enum`，在说明列出两种模式和省略时的设置来源。社区 mcp-v8 无状态 `run_js` 的清单列 `code/file` 均为可选字符串或 null，二选一见工具说明；未核实主流直接对应的 UID 模式声明，不引入 `oneOf`、时间或堆大小参数。[社区导出][js] |
| `code_linux_job_status` | 必填 `originalCallId` 字符串长度 1…128。 | 省略 `minLength/maxLength`。DSH `job_list` 无参；社区 `get_execution` 才提供单项状态的必填字符串 ID。DSH 的其他作业工具可佐证从启动结果取得句柄，不能佐证状态查询 ID 长度。[DSH][jobs] · [社区查询][query] |
| `code_linux_job_cancel` | 必填 `originalCallId` 字符串长度 1…128。 | 省略两个长度键。DSH `job_kill.job_id` 是必填字符串，有句柄来源说明，未声明长度；取消原因是该工具的可选字段。[DSH 取消][kill] · [社区取消][cancel] |
| `code_linux_job_collect` | 继承取消工具的输入声明，必填 `originalCallId` 字符串长度 1…128。 | 省略两个长度键。DSH `job_output.job_id` 为必填字符串，无长度关键词；`wait/timeout_ms` 是 DSH 取输出选项，本地结算继续使用原调用 ID。[DSH][jobs] |
| `code_linux_job_read_log` | `logRef` 字符串长度 3…260；`source.enum=[saved,live]`、`stream.enum=[stdout,stderr]`；`cursor` 为可选字符串，`maxLength:75`，`pattern` 为 `^[1-9][0-9]{0,9}[.][0-9a-f]{64}$`。 | 省略引用长度、两个枚举键、游标长度和正则；说明列出两组选项，并指示原样回传 `nextCursor`。社区 `get_execution_output` 用整数行或字节坐标。DSH `job_output` 用 `job_id`；两者均无同义游标或两组选项的声明，日志解析与绑定仍在执行侧。[DSH][jobs] · [社区分页][logs] |
| `jobs_await` | `handles` 为数组，`minItems:1/maxItems:8`，`items.type:string`，元素长度 1…128；`condition` 字符串 `enum:[ANY,ALL]`。 | 保留 `items.type:string`。Codex v1 `wait_agent.targets` 是必填字符串数组，多 ID 等任一个完成，无数量或元素长度键。省略四个界限和 `condition.enum`，在说明中列出本地 ANY/ALL。Codex 观察的是子 Agent，DSH `job_output` 只等一个作业，两者均无 ALL 参数。[Codex 参数][codex-wait] · [DSH][jobs] |
| `time_now` | 根仅有 `type:object`、`additionalProperties:false`。 | 保留 `type:object`，省略 `additionalProperties`；继续省略 `properties/required/default/format`。工具说明指明无参数，执行入口仍检查实参。官方 MCP Time 用 FastMCP 函数形参声明可选 `timezone` 并默认本地时区；Hilex 固定读取设备时间，时区出现在结果层。[官方 Time][time] |

[dsL]: https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/core/tools/src/schema.ts
[codex-image]: https://github.com/openai/codex/blob/4e8df8d58161997ccf46374e5537efa0ec9a0e7d/codex-rs/core/src/tools/handlers/view_image_spec.rs#L16-L47
[codex-wait]: https://github.com/openai/codex/blob/4e8df8d58161997ccf46374e5537efa0ec9a0e7d/codex-rs/core/src/tools/handlers/multi_agents_spec.rs#L933-L959
[kill]: https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/jobs/tool-jobs/src/index.ts#L574-L577
[cancel]: https://github.com/r33drichards/mcp-js/blob/37030285ddb4531368004f8dc4f8e58e1d6be830/site-docs/reference/mcp-tools.md#L42-L52
[read]: https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/tool-fs/src/read.ts#L81
[write]: https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/tool-fs/src/write.ts#L77
[edit]: https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/tool-fs/src/edit.ts
[glob]: https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/tool-fs-search/src/glob.ts#L327
[grep]: https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/fs/tool-fs-search/src/grep.ts#L291
[bash]: https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/shell/tool-bash/src/index.ts#L417
[jobs]: https://github.com/deepseek-ai/deepseek-harness/blob/4b399c39a6d1479cd84ca591b4d7c88e24d38a96/packages/jobs/tool-jobs/src/index.ts#L435
[fs]: https://github.com/modelcontextprotocol/servers/blob/e849e7cd19678b358ec1cd0465a74e122b6443c1/src/filesystem/server.ts
[time]: https://github.com/modelcontextprotocol/servers/blob/e849e7cd19678b358ec1cd0465a74e122b6443c1/src/time/src/mcp_server_time/server.py
[zip]: https://github.com/7gugu/zip-mcp/blob/f182c63fefb939b5daecc321b459b4433fb20b6f/src/index.ts#L67
[unzip]: https://github.com/7gugu/zip-mcp/blob/f182c63fefb939b5daecc321b459b4433fb20b6f/src/index.ts#L172
[delete]: https://github.com/mark3labs/mcp-filesystem-server/blob/ba3f07f22c309d932fa9b1cebe1eb7c55fcbb83b/filesystemserver/server.go#L151
[js]: https://github.com/r33drichards/mcp-js/blob/37030285ddb4531368004f8dc4f8e58e1d6be830/site-docs/reference/mcp-tools.md#stateless-run-js
[query]: https://github.com/r33drichards/mcp-js/blob/37030285ddb4531368004f8dc4f8e58e1d6be830/site-docs/reference/mcp-tools.md#heap+fs-get-execution
[logs]: https://github.com/r33drichards/mcp-js/blob/37030285ddb4531368004f8dc4f8e58e1d6be830/site-docs/reference/mcp-tools.md#heap+fs-get-execution-output
