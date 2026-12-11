# 扩展、Provider 与 UI 的 SHA-256 使用判断

位置为本次工作树的 Kotlin 文件名与行号。每行列出产生或消费摘要的具体行为。同一契约透传到数据类、日志或 JSON，不增加一次扫描。下文的测试证据指仓库已有相应测试代码；只有执行记录能证明某次候选通过。未据此推断线上事故、故障率或耗时。

## 扩展

| 调用位置 | 摘要在当前代码中做什么 | 省掉后的影响及场景是否成立 | 判断 |
|---|---|---|---|
| `SkillLoader.kt:128,333` | 将解析的 SKILL.md 原始字节标记为单文档版本 | 单文件内容变化时仍须区分两个版本。若同一次加载随即用整包摘要覆盖此字段，中间单文件摘要在该分支没有最终消费者 | 单文件版本保留，组合加载的中间计算可按调用分支消除 |
| `SkillLoader.kt:78–85` | 按路径排序，把路径、长度和内容纳入内置 Skill 的整包身份 | 两份 SKILL.md 相同但引用章节不同，是可以正常构造的输入。只凭入口文本会把两个包视作同一版 | 保留整包身份 |
| `BuiltInSkills.helpRevision` | 取帮助修订号时遍历内置章节，用于入口和 manifest | 更改章节后需要同步更新标识；同一 APK 进程的内置静态内容在两次取值间没有更新路径。重复遍历不会发现新变化 | 保留修订号，可按内置只读资源生命周期计算一次 |
| `SkillSnapshotInspector.kt:29,113,119,131` | 单文件摘要用于库存，整树摘要绑定安装，两次分别打开同一批文件 | 去掉任一事实会失去逐文件对照或整包身份。分开读反而可能见到不同版本。可以按已排序的目录逐文件一次读取、同步更新两个摘要。重构需保持路径排序、长度头和拒绝符号链接的逻辑 | 双摘要必要，第二遍 I/O 可合并 |
| `SkillRepository.kt:161,218` | 内置资源列举显示大小和哈希；读取时对实际返回的字节算摘要，磁盘分支对照安装库存 | 目录里的同名文件可被重新写入，旧 key 的失效路径有 `SkillRepositoryTest.changedHostContentInvalidatesOldKeyWithoutOverwritingSameNameContent`。内置资源列举用于描述内容；重复编码或对同一个已读数组求相同摘要不会增加保障 | 已合并一次读取中的相同计算；磁盘快照检查保留 |
| `SignedConnectorIndexVerifier.kt:140`，`SignedConnectorIndexParser.kt:277–286` | 前者以 SHA256withECDSA 验证签名；后者只校验清单提供的 archiveSha256 字段格式 | 签名验证绑定可信签发者与原文，单字节修改见 `SignedConnectorIndexVerifierTest.tamperedPayloadByOneByte_failsSignatureVerification`。格式检查能拒绝畸形索引，本身不能证明压缩包字节正确 | 保留签名和消费方的归档比对，格式检查不计哈希开销 |
| `PluginPackage.kt:411`，`PluginRegistry.kt:217` | 前者按路径和字节标识整包；后者按来源、所有者、名字和快照定位 Skill | 用户可在预览和安装之间改包，或替换同名贡献。移除绑定会允许旧预览/选择匹配新内容 | 保留 |
| `PluginRegistry.kt:286,345,374` | 注册/恢复时比较插件声明及工具契约指纹并发布 implementationRevision | 同一个插件可保留名字和版本而变更所提供的工具。只比较名字和版本会漏判。该指纹能区分纳入计算的字段，不证明所有字节码都一致 | 保留其描述的注册身份 |
| `PluginExecutionContext.kt:72`，`NativeContentSnapshot.kt:60` | 两条内容贡献路径都给必需指令文本附摘要 | 去掉字段会失去指令内容版本；两个入口有相似实现，单凭这点不能推断同一次调用重复。若同一份冻结文本被重复贡献，可缓存其摘要 | 保留版本，跨调用复用取决于内容生命周期 |
| `A2aAgentCardParser.kt:44,92,230` | 分别计算规范化 Agent Card 和单个 Skill 的内容标识 | 同一服务器可更新整卡或只更新一项 Skill。整卡和单项摘要输入不同；抹掉两者会让发现和绑定只依赖名字/地址 | 保留当前版本语义；是否可去掉一个需看具体消费者 |
| `A2aDynamicToolBridge.kt:147`，`McpDynamicToolBridge.kt:146–149` | 将具体接口地址和工具契约绑定到实现版本 | 同一契约可被路由到另一接口，包括同源的另一条路径。删掉端点绑定会使旧实现标识继续匹配 | 保留 |
| `A2aDynamicToolBridge.kt:182,227`，`McpDynamicToolBridge.kt:189,278` | 对规范参数计算出站摘要中的 argumentHash；MCP 宿主短期保存发送摘要 | 字段能区分同大小的不同参数。仓内未找到按此字段决定准入的生产读取；删除会损失回执关联，不能据此声称会绕过执行授权。A2A 与 MCP 的记录消费者还应分别评估 | 诊断/摘要字段，可精简候选，优先于授权绑定 |
| `McpStdioProtocol.kt:24`，Developer `McpStdioJobBridge.kt:87,168` | 写入/读回命令参数证明，含每个参数的长度，区分归档对应的命令 | 同一个运行目录可以遇到配置已改变的命令。去掉证明会失去复用前的命令匹配。该值无法单独认证外部作者 | 保留匹配 |
| `McpMetadataHash.kt:11` | 单一 ToolSchema 的规范指纹辅助方法 | 生产映射当前用 `SdkMcpMetadataMapper.kt:19` 将输入与输出 Schema 一起计算。仓内未定位前者的生产调用；若删除前者，实际映射仍保留 | 独立辅助函数为清理候选 |
| `McpMetadataHash.kt:24`；`SdkMcpMetadataMapper.kt:19,44,86`，`McpResourceTools.kt:59` | 分别标记工具输入输出契约、资源/模板元数据和资源工具绑定 | 服务端在两次发现间可修改 schema、URI 或元数据。删掉后缓存/绑定无法用当前字段判断其是否变化；字段范围决定它能检测什么 | 保留变化检测 |
| `McpResourcePagination.kt:15,19,34,45,89` | 游标绑定来源/列表类型，并链式累计已扫描页。新连接重放时核对前页 | 服务端排序可在翻页间变化，删除页验证会漏项或重复项。对同一次调用中同一对来源/列表类型求哈希两遍则结果确定相同；末页没有下一游标时，该末页的链值没有返回消费者 | 保留来源和前页比对，可复用来源值并按需计算末页 |
| `SdkMcpResources.kt:87,110`；`McpResultMedia.kt:41,69,94` | 文本的字段摘要标记返回内容；二进制按解码字节建制品，回执和图片准备沿用；`McpResourceArtifactPublisher.kt:50` 比较实际写入回执 | 远端同 URI 可以返回不同内容。取消标识会丢失版本或制品对照。内容自算摘要无法单独认证远端来源；文本的字段摘要也不能当作原始文件字节哈希 | 保留制品/读取绑定，分别解释文本与二进制的输入 |
| `McpOAuthPkce.kt:26,36–40,48` | 用 verifier 计算 OAuth PKCE S256 challenge | 删除会使正常 S256 登录互操作失败，具有 RFC 7636 附录 B 测试向量。verify 端是否为生产路径可与客户端生成步骤分开看 | 协议要求，必须保留生成 |
| `AutomationSnapshot.kt:179`；`AutomationPrivilegedDevice.kt:91,122` | 在交互前重新核对目标节点语义和几何指纹 | 页面更新可让同一路径指向不同按钮；`AutomationActionsTest` 覆盖节点、窗口或指纹变更时拒绝动作。去掉比对会丢失此保护 | 保留目标内容匹配 |
| `AutomationPrivilegedDevice.kt:94,109` | 为每个字段算一次 SHA-256 并截取 64 位，用来说明哪个字段变了 | 去掉只损失诊断粒度。决定是否执行的整体节点比对在第 122 行，不依赖逐字段值；诊断本身不阻止误点击 | 可选开销，单独决定是否保留故障定位能力 |
| `AutomationPermissionCenter.kt:209`；`MobileUseGrantStore.kt:36` | 前者生成会话/授权范围内的后台资源键；后者生成包含当前选择和全局授权配置的身份 | 两个会话同时存在或用户变更后台设置均为普通路径。丢失区分会混用资源或认错配置。固定长度标识便利，密码学强度没有独立协议要求 | 保留身份区分，算法可替代 |
| `ShizukuUiBridge.kt:202` | 哈希 PackageManager 给出的安装路径，截断为服务标签 | 覆盖安装可更换 APK 路径。去掉安装区分可能复用上一安装的服务。这里仅哈希路径字符串，没有读取 APK | 保留安装区分，算法可替代 |

## Provider、界面和实验

| 位置 | 删除后的具体影响、现实条件与判断 |
|---|---|
| `ModelAssetStore.kt:56` | 下载时边写边对照给定模型摘要。同大小的错文件可通过大小检查。删除会接受与配置不符的模型。保留；该值只绑定预期内容，预期值本身的信任来自配置。 |
| `ModelAssetStore.kt:125`，`LocalModelDownloader.kt:171`，`LocalInferenceRuntimeClient.kt:139` | 对已发布文件进行全量复验；测试 `ModelAssetStoreTest.verifiedPublishReopenTamperAndDelete` 主动修改文件可触发。它证明检测能力，未证明 App 私有目录日常运行中经常发生同长度替换。本次另用生产 ModelAssetStore 做了同长度探针，保留 GGUF 文件头和长度，仅改变一个正文字节，verifiedFile 命中内容摘要检查并拒绝。复验发生在下载复用和 load；使用已加载句柄的 generate 没有这次全扫。首次 load 的宿主先扫路径，随后 `LocalModelRuntimeService.kt:35–50` 在实际收到的文件描述符上再扫并对照同一预期值，后者直接保护交给 native 的对象。可考虑保留实际描述符上的验证，消除打开描述符之前的整文件扫描；须保留宿主路径/类型检查、取消和 `MODEL_ASSET_INVALID` 错误归因。相同请求且服务存活时会复用已加载句柄。大模型文件的加载频率与耗时尚未测量。 |
| `WireFailureEvidence.kt:207–210` | 对不超过 1024 字符的上游请求 ID 算指纹，供失败记录关联。删后仍可报告和处理失败，只失去跨记录关联；直接写原 ID 会改变日志披露范围。诊断功能可选，不承担协议安全。 |
| `InlineDiagramState.kt:21–25,55,75`，`InlineDiagramBlock.kt:64,74` | 缓存和 Compose 状态用到图源、主题、尺寸及密度组成的同一键。删除键会影响失效/复用；若保留精确输入相等性，可以替换 SHA-256。切主题、改宽度是正常触发，不涉及内容防篡改。 |
| `BoundedOrchestrationSpike.kt:69,139,243–246` | 实验中给输入、任务和工作快照记录身份。删除改变实验记录的对照能力，未见 Android 产品运行路径。 |
| `evals/m10/run-metadata.template.json:4,10`，`evals/trajectory/evidence-v1.schema.json:32–33` | 模板或 Schema 声明数据集、提示与制品的预期摘要。字段本身不扫描文件；删除会减弱不同评估运行的可比性，真正校验发生在评估脚本。历史 `reviews/` 和 `docs/` 对这些事实的文字引用不属于执行位置。 |

`A2aTaskModels`/`A2aTaskPayloads`、`DocumentContract`/`DocumentTools`/`HtmlPdfTool`/`OfficeTextTool`、`SkillImportModels`/`SkillTools`、`LocalInferenceRuntimePort` 等携带输入版本、生产制品或回执的摘要字段。单删透传字段会改变工具、存储或 IPC 契约，不会省去一次文件读取；若要优化开销，应沿上表或对应存储/运行时生产链定位真正的计算点。
