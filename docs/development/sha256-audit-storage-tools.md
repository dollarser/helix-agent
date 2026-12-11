# SHA-256 生产调用与消费者审查

审查对象为当前工作树中的 `infrastructure/`、`core/`、`feature/`、`tools/`。行号指向审查时源码。下文的可达表示有静态调用证据；测试引用表示源码中存在相应检查。本次没有执行产品或测试，也没有读取用户数据、凭据或运行日志。删除后果均按现有其他消费者继续工作的条件推断。

## infrastructure/ 存储层

以下生产路径省略 `infrastructure/storage/src/main/kotlin/com/hilex/core/storage/`。`R/`、`C/`、`E/`、`B/`、`K/` 分别指 `repository/`、`content/`、`export/`、`backup/`、`knowledge/`。表中「源码」指生产路径和消费者，「宿主」「设备」指相应测试源码。只有另列的历史记录支持对过去行为的判断。

### 正文、文件与会话

| 文件、行、符号 | 输入 → 消费者；删除后果 | 证据 |
|---|---|---|
| `C/ContentStore.kt:188,201 FileContentStore.sha256Hex(File/ByteArray)` | 流式文件或完整字节生成同一小写十六进制值。除下列存储调用外，应用的 `OfficeTextExport.kt:154` 比较源版本，`A2aTaskArtifacts.kt:96`、`A2aTaskRunner.kt:346` 生成或核对产物，`JobObservationJournal.kt:17` 生成观察记录 ID。移除包装需分别保留摘要格式、流式读取和失败传播。 | 宿主 `FileContentStoreTest.kt:127,133,145` 已知向量、分块、缺失文件。 |
| `C/ContentStore.kt:49,63,64,75,168 writeContent/readHashOrNull`；`C/ContentRef.kt:20,28,35,44 expectedPath/parse`；`C/StorageGarbageCollector.kt:142` | 正文 UTF-8 → 内容地址、分片路径、Room 引用；临时文件、发布竞争的胜者、已存在文件分别复验。GC 从磁盘名和长度重建同格式引用。删地址摘要会拆散寻址、去重、引用与回收；只删发布验证则可复用错误字节。 | 宿主 `FileContentStoreTest.kt:26,80,114`；`BinaryContentStoreTest.kt:60`。 |
| `C/ContentStore.kt:132,154 readBounded`；`C/BinaryContentStaging.kt:30,38,54,61 copyFrom/publish`；`C/ContentStore.kt:83,96,107,127 writeBinary/verifiedBinary/verifyBinaryFile` | 文本回读以实际字节对 ref；二进制拷贝边读边算，发布时复用已有目标要复验，交付文件前再次核对。去掉读取阶段的比较会漏过发布后同长度替换。 | 宿主 `FileContentStoreTest.kt:48`；`BinaryContentStoreTest.kt:24,41,50`。 |
| `R/ArtifactRepository.kt:38,44,57 registerOrRefreshStream`、`:93,123,166 verifyBeforeRegistration`；`dao/ArtifactDao.kt:28 refreshBySessionAndPath` | `ToolArtifactRegistrationSink.kt:41`、Developer `ProotLiveArtifacts.kt:73` 打开 scope 流；普通注册/刷新读实际文件。两条路径均在写行前核对大小和声称的摘要，按会话和路径刷新版本。删比较会把已改变的文件登记为旧版，稳定 artifact ID 仍可指向新字节。 | 源码；设备 `AttachmentNormalizationBindingDeviceTest.kt:472,488,505` 分别核对登记、导入与实际请求。 |
| `R/MessageAttachmentRepository.kt:54,64`；`R/SessionInputValidation.kt:38`；`R/SessionInputRepository.kt:490,530,569,587` | 发送绑定时捕获 `boundSha256`，队列校验格式并核对 artifact 会话、ID、当前摘要，按序持久化和回映；消息保存绑定版本。删除后，同路径刷新仍留下原 ID，发送/恢复无法用旧绑定识别内容变化。 | 设备 `AttachmentE2eDeviceTest.kt:936,971,993`；历史依据见下。 |
| `R/SessionHistoryRepository.kt:60,71,102 captureReference`、`:108,145 referenceAccess/validateReference` | 引用选择器 `ConversationReferenceResolver.kt:22,35` 捕获截至指定 sequence 的行；按分页顺序把每行 ID、序号、角色、原 contentRef 编成 JSON 数组并累加摘要。访问/复核时重建同一边界。删掉行摘要，仅计数或字节总量看不出旧消息等长替换。 | 源码；宿主 `ConversationReferenceLoopTest.kt:66`；设备 `SessionInputStorageDeviceTest.kt:429`。 |
| `R/MessageReferenceSnapshotRepository.kt:36,46,56`；`R/SessionHistoryRepository.kt:118,120,153,247,264`；`R/SessionInputModels.kt:20`、`SessionInputValidation.kt:42,128`、`SessionInputRecordMapping.kt:60,67`、`SessionInputRepository.kt:202,265`（均 `R/`） | 引用快照本身的 UTF-8 内容另有 `contentSha256`。保存时同内容库的 ref 对齐，读时核对 Room 字段、ref 和长度；后续访问绑定来源会话及版本。删掉比较会接受被错配的引用；删持久化字段会影响排队、回映和恢复。 | 设备 `SessionInputStorageDeviceTest.kt:429,463`。 |
| `input/ComposerInputCache.kt:107,136,168,176 fileFor` | 哈希输入为 sessionId 的 UTF-8，输出 `<hex>.json`，供草稿读写删除共享。这里需要稳定且路径安全的映射，换成可注入分隔符的原 ID 会跨目录；换映射还会使原草稿不可寻。 | 宿主 `ComposerInputCacheTest.kt:42,140,155`。 |
| `PreviewDatabaseGate.kt:46,55,58,62,107,115 requireCompatible/files` | 仅在 Room schema 不匹配后，为 DB 本体和 WAL 的实际字节连同文件身份、大小留证。确认删除时和清理回调后各复核一次；删摘要可能让同大小原地修改沿用旧删除授权。 | 设备 `PreviewDatabaseGateDeviceTest.kt:45,59,68`，含仅 WAL 改变。 |

### 知识文档与媒体

| 文件、行、符号 | 输入 → 消费者；删除后果 | 证据 |
|---|---|---|
| `C/DocumentStorage.kt:53 hash`；`C/PrivateDocumentStorage.kt:51,74,77,84 read/save/delete`；`C/MediaStoreDocuments.kt:108,123,131,255 readFile/save/delete` | 文件字节 → 打开时的修订。私有文件把已观察摘要也传给 `AtomicFileWriter.writeAtomic`；共享文档核对原版本并读回新字节。取消比较，外部编辑可能被过时保存或删除覆盖。 | 宿主 `KnowledgeDocumentsTest.kt:35,264,283`；设备 `SharedKnowledgeDocumentsDeviceTest`。 |
| `C/MediaStoreDocuments.kt:136,138,320,338,354,359,422,470,479,504,509,513,528,555` 的恢复、草稿完成与归档 | 发布记录存新 `hash` 与 `oldHash`；恢复区分外改、原件、候选和归档副本，复核后才认领、移动或删除。仅凭文件名或行存在会把另一版本当作已成功归档。 | 设备 `SharedKnowledgeDocumentsDeviceTest.kt:257` 核对恢复归档内容。 |
| `K/KnowledgeStore.kt:160,217,228,274,310,337,356,364,371,413,443,501,531,550,569`；`K/KnowledgeNotes.kt:19`、`K/KnowledgeAnswer.kt:13` | 打开时把文件摘要投影成来源、笔记、回答的 `documentHash`，保存/删除、关联回答与待恢复草稿以该修订做前置条件。去掉会让过期 UI 操作作用于新版文档。`:622,631` 另按文件摘要复用 Markdown 解析结果；该缓存可取消，代价是重新解析。 | 宿主 `KnowledgeDocumentsTest.kt:35,231,273,293`。 |
| `K/KnowledgePostMedia.kt:22,25,41,56,61,72,75,86,101,112`；`K/KnowledgeDocumentCodec.kt:66,107` | 图片原始字节算 `DocumentStorage.hash`，`post-<hash>` 用于写入去重、按附件清单定位和校验；视频清单同样持久化版本。删摘要会破坏寻址及对原件替换的检测。 | 宿主 `KnowledgeLibraryRestoreTest.kt:94,223`。 |
| `C/DocumentVideoAccess.kt:27,31 copyVideo`；`C/MediaStoreDocuments.kt:184,192,195,199,208,220,234,242,248 saveVideo/verifiedVideoUri/deleteVideo` | 视频流复制时生成摘要，`video-<hash>` 标识目标；写入、公开前回读、复用/分享/删除分别检查实际内容。直接信文件名可能发布、分享或删掉同名替换件。 | 宿主 `KnowledgeLibraryRestoreTest.kt:124` 覆盖流拷贝摘要；MediaStore 复验见生产源码。 |
| `K/KnowledgeLibraryRestore.kt:85,193,227,304`；应用 `RestoreLibraryDocuments.kt:61,94,173` | 恢复开始/复查来源、已有目标冲突、原附件清单及备份 blob 的实际字节各有比较；恢复新文档时清掉旧 `documentHash`。删比较会混入在恢复期间改变的来源或误用同名目标。 | 宿主 `KnowledgeLibraryRestoreTest`、`RestoreLibraryDocumentsTest`。 |
| `K/KnowledgeDocumentCodec.kt:75,95,146,182`；`K/KnowledgeStore.kt:259,344,587,674`；`R/KnowledgeOrigin.kt:30,46,87` | 采集指纹供 `duplicate` 查重；笔记/来源保存 `contentHash`、私有来源引用校验并编解码 `sourceHash`。删除依次影响重复提示、原文版本溯源和恢复；这些位置只消费上游值。 | 源码；宿主 `KnowledgeDocumentsTest.kt:87,177,215`。 |

### 会话导出与整包恢复

| 文件、行、符号 | 输入 → 消费者；删除后果 | 证据 |
|---|---|---|
| `E/SessionExportContent.kt:45,78,81,91 verifiedText/descriptor`；`E/SessionExportProjection.kt:96,101,115,130 text` | 前者把回读文本再编码为 UTF-8，对来源 ref 验证（也捕获有损解码）；后者对内联原文计算来源摘要。两者对实际导出的脱敏文本另算 `exportedSha256`。删来源检查可能导出错误正文；删导出摘要会丢失对交付版本的独立核对。 | 宿主 `SessionExportContentTest.kt:35,54`、`SessionExportProjectionTest`。 |
| `E/SessionExportContentRefs.kt:20,29`；`E/SessionExportProjection.kt:35`、`E/SessionExportSnapshot.kt:105`、`E/SessionExportCompaction.kt:24`；`E/SessionExportQuery.kt:95,119,152,158,174` | 从消息/工具结果/快照 ref 按摘要分组，拒绝同摘要不同描述；导出记录用 `content:<sha>` 解析交叉引用。查询投影另外保留 prompt、参数、产物、附件绑定和引用版本字段。删 ID 会产生悬空引用；删投影列会丢审计上下文。 | 源码；宿主 `SessionExportReferencesTest`；设备 `SessionExportSnapshotDeviceTest`。 |
| `E/SessionExportRepository.kt:26,48,55,71 prepare/stage`；`E/PreparedSessionExport.kt:16,23,38 deliver` | 写暂存流时算整份导出摘要，交付时边拷贝边算并在结尾核对长度和摘要。删末次比较会误报暂存件替换后的交付成功；比较发生在目标写入之后。 | 宿主 `PreparedSessionExportTest.kt:37`。 |
| `B/AppBackupArchive.kt:38,53,55,60,79,82 write`、`:91,110,123,146,167,175 read/validateManifest`、`:191,197,223 copy/hash` | `AppBackupService.kt:86` 输出，`AppBackupRestore.kt:93` 导入。写清单先扫每个文件，再对入 ZIP 的流复验，blob 名必须与摘要相同。读时 `copy` 也算摘要，但第 110 行调用方只取长度；随后对落盘文件重新计算才与清单比较。可单独省去解包复制阶段未消费的摘要，保留字节限额和落盘验证。删清单比较会接纳损坏或错配条目。 | 宿主 `AppBackupArchiveTest.kt:83`、`PortableBackupFoundationsTest.kt:101`。 |
| `B/RestoreFileTransaction.kt:34,52 queue`、`:62,117,124 recover/validatePrepared`、`:251,265 digestFile/seal` | `ProfileRestoreCoordinator.kt:249` 建事务；按排序的相对路径、类型、长度和文件字节封存待恢复树，恢复时与 journal 中的 seal 对比。删复验后，准备与应用间的同大小文件替换可混入正式数据。 | 源码；宿主 `PortableBackupFoundationsTest.kt:132,158` 覆盖移动中断与回滚。 |
| `B/CredentialBackupCipher.kt:23,40,49,60,64,75,78,89 encrypt/decrypt/header/crypt` | `AppBackupCapture.kt:104,298` 传上下文摘要；恢复 `AppBackupRestore.kt:188` 传预期值。头部比较并作为 GCM AAD 认证，剥离后密文失去对所属上下文的绑定。`:89` 另用 PBKDF2-HMAC-SHA256 从口令与盐派生加密密钥，不能当普通校验和删掉。 | 宿主 `PortableBackupFoundationsTest.kt:18,52,59,71`，覆盖改密文、换上下文及改头。 |

### 工具、授权与其他 Room 字段

| 文件、行、符号 | 输入 → 消费者；删除后果 | 证据 |
|---|---|---|
| `R/ToolCallRepository.kt:39,64 append`；`entity/ConversationEntities.kt:233 argsHash` | 与入库的 `argsJson` 完全相同的 UTF-8 字节 → 工具调用行。应用 `ToolImageDisclosurePolicy.kt:117` 从实际参数重算核对；删除会失去图像披露的参数一致性检查。 | 源码；宿主 `ToolImageDisclosurePolicyTest.kt:66`。 |
| `R/ApprovalRepository.kt:46,51,52,64,122,141,157 create/recordImageSnapshot/mint/consume/refund`；`dao/ApprovalDao.kt:21,23,59,79` | `ApprovalBinding.hash` 间接使用 `core/policy/ApprovalBinding.kt:120`，绑定值随 proof 入原子 SQL 消费/退还条件。图像操作另存接收者、参数、源图和产物摘要，只有已批准、已消费且参数匹配的调用可首次登记快照。删 binding 比较会接受错配凭证；删图像字段会失去已批准发送范围及版本证据。 | 设备 `ApprovalProofLifecycleTest`；历史 `docs/completion-records/HXA-034.md:25,39`。 |
| `mapping/EntityMappers.kt:55 planEntityFor`；`R/PlanRepository.kt:21,45,57 save/resolveArtifact`；`R/PlanGoalRepositories.kt:73`、`dao/PlanGoalDaos.kt:81` | `PlanArtifact.sha256()` 调 `core/model/Plan.kt:105` 哈希规范存储字节，保存到 `PlanEntity.hash`；打开时和文档重算值比较。Goal 同时保存 planId/planHash。删掉会把同 ID 的变更计划当原计划继续使用。 | 源码；宿主 `PlanDocumentStorageTest`。 |
| `R/TurnRepository.kt:18,32 inputFingerprint`；`R/TurnReviewReceiptRepository.kt:15,22,30,49 claim/requireSame` | 提交入口 `TurnSubmissionCommandHandler.kt:268,279` 按请求 ID 和输入指纹取回执，`TurnAdmission.kt:328` 区分同请求不同输入。复核回执另对 clientActionId 和动作指纹判等。删比较会把冲突重送识别为原动作。 | 宿主 `TurnReviewReceiptRepositoryTest.kt:14,26,36`；设备 `ChatSubmissionReceiptDeviceTest`。 |
| `R/ModelCallRepository.kt:101 recordPrompt`、`dao/ModelCallDao.kt:76`；`R/InteractionReceiptRepository.kt:76,81,83 answer`、`dao/InteractionReceiptDao.kt:46` | 前者接受上游 prompt 指纹供模型调用记录/导出；后者仅要求答案摘要非空，将其随 ANSWERED 状态保存和返回。删除分别损失提示版本与答复回执的审计关联；这两处均不重算正文。 | 源码，字段见 `entity/ConversationEntities.kt:188,324`。 |
| `R/SessionInputValidation.kt:26,132`、`R/SessionInputRecordMapping.kt`、`R/SessionInputRepository.kt:70` | 前者持久化配置指纹（只检查非空与长度），后者还以来源、名称、owner 和 `snapshotHash` 区分 Skill 激活。删字段会丢失排队时配置或合并不同快照；此处无法单靠字段名证明配置指纹算法。 | 源码；设备 `SessionInputStorageDeviceTest.kt:37,61,178`。 |
| `R/ConfigRepositories.kt:123,138`、`R/McpCapabilityRepository.kt:14,32,53 replaceSnapshot/register` | 输入经发现层计算的内容摘要，持久化为 `schemaHash`。`McpStorageBridge.kt:24` 接入；快照替换比较新旧值决定能否承接旧能力设置。删比较会让变化的能力沿用旧状态。单条注册只查长度。 | 源码。 |
| `R/A2aRepositories.kt:45,89,107,113,118,129,134 replaceSnapshot`；`R/A2aTaskRepository.kt:33,49,62,197 begin` | Card/Skill 摘要供发现快照比较，Card 改变会禁用 agent，技能变化影响能力启用状态。发任务另存卡、技能和输入三份摘要。删除会使发现变更无法撤回旧状态或使任务无法追溯提交版本。 | 宿主 `A2aRepositoriesTest`、`A2aTaskRepositoryTest`。 |
| `R/SkillRepository.kt:21`、`R/SkillSnapshotRepository.kt:17,19,24`、`R/RuntimeInstallRepository.kt:20,22` | Room 接口接受已有 `contentHash` 或 `manifestHash`，仅校验长度，写安装行或按 run 保存目录快照。`HelixStorage.kt:275,304` 暴露仓储；本次未定位这些写接口的现行应用生产调用。删除列会改变存储/备份契约，尚无依据认定每个接口都在实际安装时执行。 | 源码，实体 `entity/McpSkillEntities.kt:52,77`、`entity/ConfigEntities.kt:34`。 |
| `scheduled/ScheduledAgentStore.kt:26 scopeHash`、`scheduled/ScheduledRuleSnapshot.kt:12,28`；`B/AuxiliaryBackupRepository.kt:34,165,213` | 应用 `ScheduledAgentService.kt:91,202` 将范围摘要与规则 revision 一同复核。快照编解码携带该值，可移植备份明确置空本地绑定。删执行比较会允许旧作用域快照继续使用；直接恢复旧摘要会带入旧设备的范围绑定。 | 源码。 |
| `B/PortableTables.kt:15,91,107,144,155,167,186,220,233,307,314,323,375,379,404` | 可移植表白名单运送动作、提交、提示、产物、附件、引用、参数、计划、Goal、Skill、A2A 卡及输入配置等既有摘要。这里没有重新计算或验证文件。删除具体列会让恢复丢失相应版本关联，或因必需列缺失而失败。 | 源码；设备 `AppBackupRestoreDeviceTest.kt:880` 对恢复产物逐字节核对。 |

**事故证据边界。** `docs/bug-fixes/2026-09-13-main-audit-followup.md:45` 记录图片发送/恢复复验的授权要求；`docs/completion-records/HXA-203.md:9` 记录产物内容变化的用户可见处理，该处实际修复的是 SAF 引用展示。两者都不能证明线上发生过 SHA-256 漏检。上述缓存、备份、草稿名和文件修订的删除后果来自调用关系或受控测试，未找到可归因于这些调用缺失的真实事故记录。

## core/ 的计算点与字段消费者

当前 `src/main` 有 14 处创建 SHA-256 摘要器。下表按实际用途拆开同一实现的调用。文件名省略模块源码目录及 `.kt`；行号可按文件名定位。「源码」指已追到的生产调用或字段读写，「测试」指测试源码中的断言，「历史」指已归档的缺陷或验收记录。返回值被丢弃和返回值参与比较分别列出。

### 工作区读写、转移与恢复

| 位置与入口 | 输入和实际消费者 | 必要性、删除后果与证据 |
|---|---|---|
| `FileReadHash:13,35,41`，`ReadWindow:60,73,80`，`WorkspaceArtifactStore.readWindow:342`，`DocumentWorkspaceOperations.readWindow:31` | `ReadTool:283,360` 将 `includeSha256` 传给本地路径或文档流。开启时前缀、窗口和余下字节来自同一次打开，读至 EOF，校验声明长度，最多 32 MiB；关闭时只读窗口。`ReadWindow.sha256:38` 可空。 | 部分读取也可提供整文件版本。去掉摘要后，这类读取无法支撑 `replaceAll` 或覆盖写的版本凭据。`ModelStreamState:281` → `ApplicationToolGateway:344` → `EditTool:190,222`、`WriteTool:215,226`。测试 `FileReadIdentityTest:37,108,193,206,218,226`、`FileEditObservationTest:245,303`、`ReadWindowProgressTest:12`。历史见下文 HXA-042/296。 |
| `AtomicFileWriter.writeAtomic:45,52` → `sha256HexOf:223` | 对待写 `ByteArray` 求值，成功发布后返回。`WorkspaceArtifactStore.writeArtifact:170,196` 填 `ArtifactRecord.sha256:59`，`WorkspaceBackupTrash.move:31` 保存备份摘要。`WriteTool:414`、`EditTool:467` 返回结果，`McpResourceArtifactPublisher:50`、`ToolImagePreparer:129` 比对已知摘要。 | 这些调用需要新内容的标识。单独计算传入数组不能证明落盘内容一致。测试 `WorkspaceFileOpsTest:139,154`。 |
| 同一 `writeAtomic:52` 的弃值调用 | 布局 `WorkspaceArtifactStore.ensureLayout:105`，回收凭据 `WorkspaceBackupTrash.phase:91`，恢复 `RestoreFileTransaction:234`、`RestoreLibraryDocuments:53,133`、`ProfileRestoreCoordinator:73,109,169,189`，文档 `MediaStoreDocuments:142,531`、`PrivateDocumentStorage:77`，授权 `SafGrantStore:160`，诊断 `DiagnosticArchive:493`、`DiagnosticSegmentLookup:132`。 | 源码：这些入口只要原子写入；计算**新字节的返回摘要**没有下游读取者。`PrivateDocumentStorage` 仍传旧版本做前置检查；诊断索引中随 payload 写入的校验值也另有生产者。若优化，可仅绕开弃值路径的新字节散列。 |
| `AtomicFileWriter.writeAtomicStream:101` → `verifyPreviousHash:125,131` → `sha256Hex(Path):206` | 发布前读当前目标全文，与 `expectedPreviousSha256` 比较，缺失或不同抛 `PreconditionHashMismatch:260`。`WorkspaceArtifactStore:171` 转交前置条件，有 `beforeReplace` 时 `:180` 另读已发布目标比较新摘要。 | 前者阻止已观察到的版本漂移，后者发现发布后读回不符。最后一次检查与重命名之间仍有竞争窗口。测试 `AtomicFileWriterStreamTest:80,89`、`WorkspaceFileOpsTest:209,215,250`、`FileReadIdentityTest:127,137,148`。 |
| `AtomicFileWriter.sha256Hex:206` 的附件入口 | `AttachmentMaterializer:63` 读原快照比绑定值；`ImageNormalizer:258` 标识归一化输出，`AttachmentSendGate:180` 重读归一化文件；`ToolImagePreparer:101` 标识工具图片源；`CopiedCameraSource:36` 只删除仍匹配复制摘要的源。 | 移除对应比较会使被改写文件进入发送或清理路径。原图、归一化图各自绑定自己的字节。测试 `AttachmentMaterializerTest:156,191,230`；图片取用另见 HXA-244 历史验收。 |
| `WorkspaceArtifactStore.writeArtifactStream:234,258,265,276`，`CappedDigestOutputStream:820,827,834` | 浏览器下载 `BrowserDownloader:89,103`、文档导出 `DocumentArtifactExport:120` 边写边对实际提交的字节更新摘要，成功后交给产物记录与可选 sink。 | 保留有界流式发布时的内容身份；删去会丢失下载或导出结果的产物摘要。此处没有发布后重读。测试 `WorkspaceFileOpsTest:630,670`。 |
| `DocumentWorkspaceOperations.write:121,133,148,149,162` → `sha256:178` | `WorkspaceArtifactStore.writeArtifact:155` 分派文档提供方。先按可选旧摘要读原文档，再对输入字节求新摘要，写后重读提供方的字节比较，成功后构造记录。 | 前置检查防过期覆盖，后置检查防提供方部分写入却报告成功。测试 `DocumentWorkspaceTest:27,87`、`FileReadIdentityTest:164`。 |
| `WorkspaceArtifactStore.copyFile:517,543,546`、`moveFile:591,620,626,645` → `streamCopyAndHash:795,799,811` | 本地同文件操作读取源作回执；同 scope 重命名前读取源；实际复制及跨 scope 移动对复制流求值。`CopyMoveOutcome.sha256:969` → `FilesCopyTool:53`、`FilesMoveTool:53` 共用 `CopyMoveRequest:56,62` 返回模型。`FileManagerService:800,807,809` 仅取目标路径和覆盖标志。 | 工具结果需要完整摘要；单独走文件管理器时该返回字段未消费。本地移动成功还依赖发布及源删除结果，回执摘要本身不证明删除。测试 `WorkspaceFileOpsTest:80,82`、`WorkspaceMutateOpsTest:108,210,245,279`。 |
| `WorkspaceArtifactStore.copyDocument:551,566,567,572`、`moveDocument:657,665,668` | 复制对首次源字节求值，重读源比较，覆盖前读取目的版本传给 `writeArtifact`；同目录文档改名在提供方返回后验证源已消失且目的内容与旧源相符。均可交付 `CopyMoveOutcome`。 | 此处即使 UI 丢弃回执，比较仍决定是否允许覆盖或报告完成。删除比较将漏掉源变化、目标变化或错误改名。源码及 `DocumentWorkspaceTest:27,87`（文档写分支）。 |
| `WorkspaceTrashOperations.retireAttachment:19,31`、`moveToTrash:49,56`，`TrashEntry.sha256:979` | 文件/附件改名前扫描源，填回执。入口 `FilesDeleteTool:125–131` 只取名称、大小等字段，`FileManagerService:935`、`PrivacyDeletionService:60`、`StorageAttachmentAdapter:63`、`AttachmentOrphanRecovery:49` 亦未见读取该摘要。 | 普通改名路径有额外整文件 I/O；删除这个**返回字段及其专用计算**未见破坏生产比较。测试 `WorkspaceMutateOpsTest:335` 明确要求回执摘要；备份型回收和恢复比较另见下两行。 |
| `WorkspaceTrashOperations.restoreFromTrash:72` → `restoreRegularFile:93,102,105` | `CREATE_NEW` 复制、同步，分别对恢复目标与回收站原件读全文，两者相等才删原件。 | 删比较可能在恢复目标损坏时清掉最后一份正确内容。历史设备事实：API 29 应用进程在 SELinux Enforcing 下私有目录硬链接被拒，现有恢复路径采用独占创建、复制和双端验证。[手动文件与恢复 ADR](../adr/workspace/002-manual-files-and-recovery.md) |
| `WorkspaceBackupTrash.move:31,32,34,35,41`、`restore:56,57,64,66,69`、`phase:85,91`、`receipt:96,100` | `WorkspaceArtifactStore:684,689` 分派备份型工作区。删除前校验备份读回值与源当前值，阶段凭据持久化同一摘要。恢复时验备份，按空文件摘要保护刚创建的目标，重读恢复结果再清备份。 | 分别防止保存坏备份、误删变化的源、恢复被改备份、覆盖非空目标、丢失最后副本。摘要不能单独证明删除是否已发生，恢复仍依赖阶段。测试 `DocumentWorkspaceTest:96,109,128,139`。 |
| `memory/MemoryDocument.MemoryMarkdown.hash:64`，`MarkdownMemoryStore:56,77,97,104,124,140` | 完整 Markdown 的 UTF-8（含 frontmatter）→ `MemoryEntry.hash:26`。`MemoryService:86,95,101` 写、改、删时比较调用方版本；写入在发布前复查。`MemoryTools:239` 返回版本，`MemoryContext:42` 给裁剪摘要附原文 `sourceHash:7` → `SystemPromptContext:141,146`。 | 删除比较会覆盖或删除人工新改的文件；去掉提示中的版本会失去摘要与完整原文的对应。测试 `MarkdownMemoryStoreTest:24,46,96`。 |

### 授权、计划、提示及输入绑定

| 位置与入口 | 输入和实际消费者 | 必要性、删除后果与证据 |
|---|---|---|
| `policy/ApprovalBinding:36–45,64,95,120`，`ApprovalProof:20,24` | 规范 JSON 纳入 schema、完整契约、规范参数摘要、调用/会话/工具/目标/scope/UI/实现身份，以及可选文件版本和图片接收方摘要。`ToolDispatcher:685,1248,1252`、`ApprovalUiMapper:455` 使用绑定；`ApprovalRepository:46,51,122,141,157` 存储、铸造、按 id 与绑定值消费/退回。 | 对已批准调用的精确匹配依赖这些字段；遗漏一项，就无法通过这项区别两次绑定。64 位小写十六进制检查只保证形状。测试 `ApprovalBindingTest:31,39,61,98,120`。历史 HXA-042 记录上游能力集合顺序曾令等值契约产生不同摘要。 |
| `policy/UserScope.AutomationSessionScope.buildRef:157,162,167` | 对全应用标志、grantId、排序后的允许/禁止包名、操作预算、到期时间生成规范串，仅超长时改为 `automation:sha256:…`。`ToolDispatcher:1092,1248` 携带 scope，`AutomationPrivilegedAdmission:16` 同时匹配引用和包范围。 | 使大包集合仍能通过有界引用保存、比较，授权继续检查实际包集合。直接截断会混同不同授权，直接保留超长全文会触发长度约束。测试 `UserScopeTest:130,141,167,179`。 |
| `model/Plan.PlanArtifact.sha256:105,107`、`PlanExecutionBinding.planHash:150` | 完整规范存储串 UTF-8（含版本）→ `EntityMappers:55` 存储、`PlanRepository:57` 读回验、`PlanTools:139,146,156` 返回；`PlanReviewService:26,46,112,125,133` 审批及启动 Goal 时复核。`Goal:48,97`、`GoalEvent:29`、`GoalReducer:141,169`、`GoalEffect:15`、`PlanGoalRepositories:73` 传递此绑定。 | 防止已审计划在同一 id 下被替换后启动或复用错误 Goal。测试 `PlanArtifactTest:26,47,64`、`PlanReviewServiceTest:115,164,190,206`。 |
| `agent/PromptRegistry.resolveAll:212,222`、`resolveAndAssemble:238`、`assemblePromptSnapshot:251,260` → `sha256Hex:265` | 分段对 provider 产出的最终段文本（按 verbatim 或 trim）求值；总指纹对纳入段排序后以双换行拼合的实际内容求值。`ContextCompiler:168,174,192` 裁剪时重组；`PromptSnapshotRecord:36,46,59,72`、`TurnRoundStore:25` → `RoomTurnRoundStore:137` 记每次模型调用。来源版本/插件身份见 `PromptContent:12,29`、`PromptContentContributions:80,244`、`PromptSnapshotRecord:112`。 | 删分段摘要失去定位变化段的依据，删总指纹失去整次装配的审计键；文本发送本身不靠摘要解码。来源版本和最终发送内容可分别变化。测试 `PromptRegistryTest:11,147,188,213`。 |
| `agent/SessionInputConfiguration.hash:9,15,17`、`matches:22,28`，`model/input/SessionInputSpec:16` | provider 配置事实、排除未来消息默认值 `immediateMessages` 的运行控制、选中模式 → 配置摘要。`SessionInputBinding:27,35` 拼接独立的输入意图摘要；`ConversationComposition:373` 建配置，`TurnSubmissionCommandHandler:238`、`SessionInputDeliveryCoordinator:157` 核对配置部分。 | 缺配置绑定会让已接单输入在不同 provider、模式或预算下交付；把未来消息默认值纳入会误拒已接单输入。测试 `TurnSubmissionCommandsTest:44,52,63`。 |
| `model/input/ConversationReferenceSnapshotInput.contentSha256:26`，`agent/AgentRuntime:86,92` | 对引用快照 `content` 的 UTF-8 求值。`ConversationReferenceResolver:24` 构造清单快照；`SessionInputRepository:202,265`、`SessionInputRecordMapping:67` 与内容引用比较，`TurnAdmission:231`、`RoomTurnRoundStore:414` 重验；`ContextHistoryContent:69,77` 生成读取引用，`SessionHistoryRepository:118,153,247` 匹配身份、核对内容。 | 删除会使模型取证与当时选择的快照脱节；绑定对象是快照正文，来源会话及选择范围另有字段。测试 `ConversationReferenceLoopTest:174,297,311`。 |
| `model/input/KnowledgeReferences.hash:10,12`、`message:22,33`，`KnowledgeReference.sourceHash:8,16`、`KnowledgeReferenceCodec:21,36,48` | 单项 `sourceHash` 标识所选资源版本，`KnowledgeReferenceService:133,136` 比对；集合摘要覆盖有序、编码后的条目（含版本等元数据）。`AttachmentSendAdmission:87` 可对单项列表求值，`SessionInputAttachments:29` 将集合引用交给模型，`KnowledgeToolBackend:73` 对该 input 的选择重算。 | 删除前者会漏检单项版本漂移，删除后者会丢失本次选择集合的校验。测试 `KnowledgeReferenceToolsTest:150,161,193`。 |

### 跨模块输入的摘要字段

| core 字段或比较点 | 真正生产者、消费者与删除后果 | 证据 |
|---|---|---|
| `model/Sha256:11,15,27`、`ToolExecutionEnvelope:79,81,105,107,150,152` | `Sha256` 检查 64 位小写 hex，`fromHex` 接受大小写再规范化。信封序列化和解析描述符、输入摘要；仓库生产源码中仅定位到信封自身构造/解析，未找到实际执行器调用其编解码。删字段会改变已测试的格式，缺乏据此声称阻断当前执行入口的证据。 | 源码、`ToolExecutionEnvelopeTest:61,72,86`。 |
| `model/ToolBindingRef.contractHash:7,14`、`RequestContextManifest:95,101`；`policy/ToolCallSource:31,37,38,44`、`PolicyInput:42` | 请求清单记录暴露工具的确切契约；`ModelStreamState:279` 保留绑定。`DispatchPolicyInput:44,48` 从注册来源给 MCP/A2A 填入 schema、Card、Skill 摘要。`A2aTaskRunner:127` 在恢复处直接比较保存的 Card/Skill。仅找到 `ToolCallSource.Skill.snapshotHash` 的类型声明；来源结构体单独存在不能证明策略引擎在此重算或比较每个字段。删除实际比较会漏掉来源变化，删除清单字段会丢失历史绑定信息。 | 源码；契约顺序历史见 HXA-042。 |
| `model/input/InputSkillActivation.snapshotHash:14,21,62,70,98` | 对接受的 Skill 内容身份做格式检查，按来源、名称、摘要和 owner 判重及存取。`PluginRegistry:217` 以完整键匹配已安装内容，`PromptContentContributions:104,129,246` 投影请求来源身份。删版本会使同名但已更改的内容与旧选择混同。 | `InputSkillActivationsTest:8,17,31`。 |
| `model/attachment/AttachmentMaterialization:32,50,51,64`、`agent/AgentRuntime:151,155`、`TurnRoundStore:31`、`model/input/SessionInputSpec:8` | `AttachmentSendGate:83` 经 `AttachmentMaterializer:63,65` 核对原文件并返回 Text/Image 或 Tampered(expected, actual)。图片归一化后重新绑定。`SessionInputRepository:530,569` 比对并保存，`TurnAdmission:220`、`RoomTurnRoundStore:398` → `MessageAttachmentRepository:54,64` 绑定到消息。删校验会使同一路径换内容后仍能作为原附件发送或重试。 | `AttachmentMaterializerTest:93,156,191,230`。 |
| `model/VisualArtifact.sha256:6,16`、`ImageBinding.sha256:27,35` | 工具产物发布及取图 `ToolImagePreparer:101,129`、`WorkspaceToolImagePublisher:60,68`；`ToolVisualFeedback:184`、`BoundImageAccess:23`、`ImageReferenceVerifier:74,86` 结合持久附件关系核对消息、产物及实际字节。去掉摘要会失去同一产物引用下的字节变化检测。 | 源码；历史 `HXA-244:19` 记录 API 36 合成截图摘要或接收方失配时拒读，未覆盖真实模型识图。 |
| `agent/TurnLifecycleStore.inputFingerprint:19`、`TurnEngine:64,65` | `TurnInputFingerprint.of:17,25` 汇总正文、按序附件 id/绑定摘要、引用与修订/重新生成/恢复事实；`TurnRepository:32` 持久化，`TurnAdmission:328`、`RoomConversationSubmissionHistory:90` 校验同请求身份重投。删除会失去识别同 id 异载荷的依据；相同内容的新请求仍有各自身份。 | 源码。 |
| `model/ToolOutcome.BoundToolResult.outputHash:50` | `ToolDispatcher:1152,845,1219` 保存完整输出摘要，截断展示仍携带原值；`ChatToolMessageEncoder:194`、`ScriptBridgeResults:61`、`ToolFailureContent:37` 输出执行器回执。删除会丢失对完整结果的对应依据；它不能代替文件版本检查。 | 源码。 |
| `model/ModelFailureDiagnostic.requestIdHash:12,78` | `WireFailureEvidence:207,208` 对长度合格的上游请求 id 求值，`ModelFailureDiagnostics:49` 仅在有值时编码。去掉该可选值会损失跨失败记录的关联线索，未见它决定重试授权。 | 源码，`ModelFailureDiagnosticsTest:14,41,60` 覆盖诊断投影。 |
| `model/ToolTextDelivery.SnapshotObservation.fingerprint:14`、`agent/RepeatedSnapshots:49`；`ToolLoopProgress.Fact:34,46` | `SnapshotHistoryText:45,49` 对规范化 UI 状态求 SHA-256，历史重放结合观察时间识别重复；删比较会失去重复快照判定。独立的循环检测 `DurableToolLoopProgress:58,65,69` 把持久 `argsHash` 等字段组合成 JSON，`JobObservationEvidence:84` 也返回规范文本，不能把这两处重复计成 SHA-256。 | `SnapshotHistoryTextTest:21,36`、`DurableToolLoopProgressTest`。 |

**事故与证据边界。** HXA-042 同时记录两件不同的事：旧 `read` 没有整文件版本，调用方难以提供覆盖前置条件；另有相等能力集合因顺序不同生成不同契约摘要的已修缺陷。HXA-296 后续补齐显式整文件凭据和编辑前后失败语义，当时记录的是主机验收。普通恢复的硬链接限制和工具图片取用的设备证据已分别标在相应行。其余条目的删除后果来自当前源码或测试断言，未定位到可归因于那些调用点的独立生产事故。[HXA-042](../completion-records/HXA-042.md) · [HXA-296](../completion-records/HXA-296.md) · [HXA-244](../completion-records/HXA-244.md)

## feature/ 逐处清单

以下按用户入口分组。文件名省略模块内包路径，行号定位计算、比较或消费字段的位置。每行均有生产源码证据；「JVM」「设备用例」指已核对的测试源码，「历史」指仓库已有的缺陷或验收记录。

### files：导入、发送、导出与目录授权

| 入口与定位 | 输入、消费者 | 必要性与删除后果 | 补充证据 |
|---|---|---|---|
| 文件管理器或聊天选附件 → `SafImportPipeline.kt:130 importDocument`、`:206 streamToTarget`、`:250 copyInto`、`:339 finish`；`AttachmentImporter.kt:45 importAttachment`、`:125 from` | 一次性 SAF 输入流每个实际写出的分块同时进入摘要。原子发布后，`:357` 交给可选 `ArtifactSink`，`:373` 交给导入结果，再由 importer 交给暂存处理。`writeAtomicStream` 此处未传旧版摘要，没有第二次全文件校验。 | 导入时为**完整原件**建立后续比较基准。只留下名称、URI 或长度则同长替换无从识别。流式计算本身也不能证明目标已回读。 | JVM `SafImportPipelineTest.kt:82,323` 检查真实字节及发布后登记；历史 [HXA-049](../completion-records/HXA-049.md)。 |
| 暂存图片 → `ImageNormalizer.kt:98 normalize`、`:226 encodeWithinBudget`、`:258 sha256Hex`、`:267`；`StagedAttachmentProcessor.kt:116,174` | 对成功编码的输出文件计算 SHA，连同 MIME、尺寸、路径组成归一化结果；与原件分开登记，暂存和恢复保留两份绑定。工具图像准备也消费该值（`ToolImagePreparer.kt:129`）。 | 输入照片与最终出网图像的字节不同。删去派生文件的基准后，原件通过校验也不能说明待传图片仍是同一份。 | 设备用例 `ImageNormalizerDeviceTest.kt:171,179,226,257` 核对原件和已发布派生文件；历史 [HXA-055](../completion-records/HXA-055.md)。 |
| 发送、确认、重试 → `AttachmentSendGate.kt:74 evaluate`、`:83` → `AttachmentMaterializer.kt:54 materialize`、`:63` | 重读完整原件与 `boundSha256` 比较；不同返回 `Tampered(expected,actual)`，读取失败返回 `Unavailable`。匹配值随原图、文本、文档结果传递（`:74,89,103,174,186,197`），即使只解析前缀或提取文字也使用整文件摘要。 | 删除比较会接纳被替换的快照。比较和随后的分类、提取是不同读取步骤，此处没有把后续每次打开文件都锁定在同一版本。 | JVM `AttachmentMaterializerTest.kt:191,230`、`AttachmentSendGateTest.kt:77,123,136`；历史 [HXA-049](../completion-records/HXA-049.md)。 |
| 同一发送门的图片分支 → `AttachmentSendGate.kt:165 verifyNormalizedImage`、`:170,180,192` | 暂存的派生路径、`normalizedSha256` 与实际归一化文件；再次调用 `AtomicFileWriter.sha256Hex`，成功才返回带该 SHA 的图像。原件与派生图任意一侧漂移均可挡住发送。 | 与上行涵盖不同文件，删去此处比较会漏掉只替换派生图的情况。 | JVM `AttachmentSendGateTest.kt:188,219,243` 分别覆盖可用、篡改和缺失。 |
| 文件管理器导出 → `SafExportPipeline.kt:93 exportFile`、`:159 copyAndVerify`、`:178,201,220` | Workspace 源 → 目标输出流；逐块累计已写数据的 SHA，随 `SafExportOutcome.sha256`（`:65`）返回。provider 自报大小单独判定。 | 给目的端回读提供预期值；单有源摘要或 provider 长度均不足以声称字节相同。 | JVM `SafExportPipelineTest`；历史 [HXA-058](../completion-records/HXA-058.md)。 |
| 同一导出的目标复验 → `FileManagerExports.kt:391` → `SafExportVerifier.kt:29 reReadVerified`、`:46 readExactly`、`:65,75 verifyStream` | 重新打开目的 URI，读满预期长度，探测额外一字节，再对回读字节计算 SHA 并与上行比较。缺少期望值、截断、多字节、读取异常或同长内容不同都不能给出 `verified`。 | 去掉回读或比较，会失去区分「平台确认」与「字节一致」的依据，尤其是同长错写。 | JVM `SafExportVerifierTest.kt:34,47,53,62,69,76,84`；历史 [HXA-058 §取舍 4](../completion-records/HXA-058.md)。 |
| 用户授予目录 → `SafGrantStore.kt:73 grant`、`:129 deriveScopeId`、`:176 loadExisting` | 对 tree URI 字符串算 SHA，取前 12 个十六进制字符加 `saf-`；用作注册表键，加载时重新派生，`SafTreeScope.kt:122` 再核对，`PublicHelixRoot.kt:44,61` 据此构造、查找根引用。 | 必要的是稳定映射和授予记录与 URI 一致；直接换算法会改变引用。48 位短标识没有认证能力，Android 的实际授权仍另查。 | JVM `SafGrantStoreTest.kt:56,85,121`；历史 [HXA-044](../completion-records/HXA-044.md)。 |
| 授权表持久化 → `SafGrantStore.kt:138 persist`、`:160` → `AtomicFileWriter.kt:52 writeAtomic` | 整份注册表 JSON 的 UTF-8 字节经写入器算 SHA 后原子写；调用方丢弃返回的摘要，加载时只重算上一行的 URI 标识。 | 此调用可省整表摘要计算，前提是仍执行同样的原子写入、同步及失败传播。删除整个写调用会丢失授权表。 | 源码；`SafGrantStoreTest` 覆盖表的持久化和损坏行为，没有用整表摘要验真的消费点。 |

### browser：观察页面、附加文件和发布产物

| 入口与定位 | 输入、消费者 | 必要性与删除后果 | 补充证据 |
|---|---|---|---|
| `browser_snapshot` → `BrowserController.kt:464` → `SnapshotBinder.kt:77,96,209,246 fingerprintOf` | 宿主按节点顺序、字段的存在性及长度、节点数和截断位编码，再算整树 SHA；正文预览独立。`BrowserSnapshot.kt:19` 保存，`BrowserToolResultMapper.kt:27,59` 映射成功值或失败空值，`BrowserInspectionTools.kt:172` 提供给模型。 | 提供可比较的页面结构版本。`SnapshotToken.kt:12,28,35` 另发随机 token，并在核对 tab、origin、导航代、节点与 TTL 后把树指纹交回调用者。删指纹会破坏模型结果及上传的树比较；普通 token 查找另有上述条件。 | JVM `SnapshotBinderTest.kt:41,100`、`SnapshotTokenTest.kt:18,34,55`。 |
| `browser_upload` → `BrowserToolBridgeImpl.kt:74 upload` → `BrowserUploadSupport.kt:35 upload`、`:53,54` | 限量读入源文件，对即将交给页面的同一字节数组算 SHA，对比工具请求的 `sha256`；漂移返回 `source-version-changed`，通过后才能继续。`BrowserUploadTool.kt:51,95` 声明版本条件并回传该值。 | 此处绑定待披露字节。同路径、同长度的替换仍应拒绝，删除比较会把替换后的内容交给页面。 | 设备用例 `BrowserUploadDeviceTest.kt:110,125,140`。 |
| 上传页面预检 → `BrowserUploadSupport.kt:91 matchesSnapshot`、`:105,107,141,161` | `SnapshotToken.resolve` 带回旧树指纹；宿主重新 `SnapshotBinder.bind` 页面预检返回的树并比较。 | 此处绑定页面目标；即使源文件校验成功，同一 URL 中 DOM 变序也应使旧目标失效。删比较会失去这次预检的结构漂移判定。 | 设备用例 `BrowserUploadDeviceTest.kt:150`。 |
| `browser_screenshot` → `BrowserToolBridgeImpl.kt:467 screenshot`、`:477,482` | WebView PNG → `WorkspaceArtifactStore.writeArtifact` → `record.sha256`；`BrowserOutputTools.kt:90,101,110` 用于视觉准备及工具结果。 | 绑定已发布图片与后续视觉输入；仅删结果字段也会改变工具输出协议。 | 源码、历史 [HXA-062](../completion-records/HXA-062.md)。 |
| `browser_download` → `BrowserToolBridgeImpl.kt:499 download` → `BrowserDownloader.kt:44,89,103` | 最终 HTTP 响应体经 `writeArtifactStream` 边写边算，成功才从产物记录取 SHA；`BrowserOutputTools.kt:247,256` 发布下载结果。 | 表示保存内容的版本。这里没有远端可信预期 SHA，不能证明发布者身份；删除会丢失产物收据的内容标识。 | JVM `BrowserDownloaderTest.kt:70,88,97,109` 含重定向后的真实字节；历史 [HXA-063](../completion-records/HXA-063.md)。 |

### conversation：请求身份、附件绑定、披露与展示

| 入口与定位 | 输入、消费者 | 必要性与删除后果 | 补充证据 |
|---|---|---|---|
| 提交 → `ChatService.kt:3671` → `SessionInputBinding.kt:15 configuration`、`:27`；消费 → `SessionInputDeliveryCoordinator.kt:157,229` | 配置部分委托 `SessionInputConfiguration.kt:9 hash`，以 provider 事实、执行控制（排除只影响未来消息的即时投递偏好）、模式算 SHA。接收时与请求摘要拼成 `v1:配置:意图`；队列、恢复对照前半，steering 转交完整指纹。 | 删配置复核会失去对接受后执行配置漂移的检查；只比较 provider/model ID 覆盖不了控制参数。 | JVM `SessionInputBindingTest.kt:42`；源码 `SessionInputConfiguration.kt:22 matches`。 |
| 同一请求的收据与重投 → `SessionInputBinding.kt:30 matches`、`:37 intentHash`、`:62 hash`；`SessionInputCommands.kt:16 configurationFingerprint`；`ChatService.kt:2068,2073,2306` | 有序 JSON 包含会话、clientRequestId、正文、附件 ID 列表、投递方式、预期 Turn、修订目标、引用来源/种类、知识与 Skill 选择；UTF-8 SHA 放在最后一段。按请求身份和意图核对持久收据。 | 删去意图匹配会使同 ID 异内容误认已接受；以纯内容哈希替换独立请求 ID 则会合并同文的新提交。 | JVM `SessionInputBindingTest.kt:15`；历史 [输入缓存修复，第 28 行](../bug-fixes/2026-09-29-conversation-input-cache.md)、[HXA-215](../completion-records/HXA-215.md)。 |
| 发送/重试附件 → `StagedAttachmentCandidate.kt:10,14`、`ChatService.kt:2449,2708,2737,2751,3687` | 接收原件及可选派生 SHA；发送和确认前走附件门，构造绑定时图片优先派生 SHA，连同对应 artifact ID 写入 `AttachmentBindingIntent` / `InputAttachment`。`StorageAttachmentAdapter.kt:225,243,256` 跨层映射，`SessionInputAttachments.kt:117` 与 `ChatAttachmentRetry.kt:57` 还原供复核。 | 删这些字段会切断初次导入与延迟发送、重试、恢复间的版本关系；若替换为当前文件的新 SHA，比较将无法发现自接受时起的变化。 | JVM `ComposerInputStateTest.kt:118`、`AttachmentSendGateTest.kt:219`；历史 [HXA-049](../completion-records/HXA-049.md)、[HXA-055](../completion-records/HXA-055.md)。 |
| 消息构造 → `AttachmentContext.kt:21,26,33,47`、`:77 buildUserMessageContent`、`:116,145`；`ChatService.kt:2805` | 文本块接收完整原件 SHA，图像块接收派生图 SHA；模型可见的元数据同时给出已绑定来源。 | 仅删渲染行会减少模型可见的版本信息，不会撤销发送门或持久绑定。历史真实模型用例证明能依引用读取内容，未证明模型必须依赖 SHA 字符串才可读取。 | 历史 [HXA-049，追加真实模型验收](../completion-records/HXA-049.md)。 |
| 发送披露 → `AttachmentSendAdmission.kt:87,145,156` → `EgressDisclosure.kt:43,56,78,172,184` | 文本、图像透传已核 SHA；知识项独立调用 `KnowledgeReferences.hash(listOf(item))`，输入为单项引用的规范编码（`KnowledgeReferences.kt:10`），随后按文件项放入披露摘要。`DisclosureDialog.kt:81,110` 的可见行只读名称、类型及字节数。 | 仅去掉披露对象的 SHA 会改变披露数据和对应测试；未见此处用 SHA 决定高敏分类或显示哈希。知识读取工具另核对已接受的引用列表 SHA（`KnowledgeToolBackend.kt:73`），不能因披露字段可简化而删掉读取端绑定。 | JVM `EgressDisclosureTest.kt:52,73,120`、`KnowledgeReferencesTest`。 |
| 跨会话引用 → `AttachmentSendAdmission.kt:171,177`、`EgressDisclosure.kt:66,208`；`ChatService.kt:3312`、`SessionInputDeliveryCoordinator.kt:240` | 固定来源清单的 `contentSha256` 随引用进入发送、steering 的输入；披露分支复制它到 `ConversationReference.sha256`，`categoriesFor` 依类型触发确认，构建附件行时该类型未被列入。 | 只删披露副本未见改变判断或可见行；删除投递的版本字段则使下游失去可核对的引用绑定。 | 源码；JVM `EgressDisclosureTest` 覆盖披露分支。 |
| 语音草稿 → `ChatScreen.kt:191,650` → `VoiceDraftSession.kt:7,10,19,29 fingerprint` | 初始输入与本轮已提交草稿的 UTF-8 SHA 进入内存集合，`accepts` 在回调提交前查当前输入是否仍属该语音会话。 | 需要草稿相等性判断；可用等价的精确比较实现。直接删判定会允许迟到识别覆盖用户手动编辑。 | JVM `VoiceDraftSessionTest.kt:12,24`；[交互恢复事故](../bug-fixes/2026-09-29-interaction-recovery-audit.md)记录的是重建后丢目标会话，不能据此归因为摘要错误。 |
| 计划审批/执行 → `ConversationPlans.kt:20,27`、`ChatService.kt:1797,1829,1841` | 界面服务接收、传回完整 `PlanExecutionBinding`；实际计算在 `PlanReviewService.kt:26`，执行在 `:46` 按计划版本与内容 SHA 重验，`:112` 与持久记录复核。 | 删除 binding 会失去执行时识别已批准计划精确版本的依据；feature 无需再次散列。 | JVM `PlanReviewServiceTest`。 |
| 编辑历史消息 → `ConversationInputPersistence.kt:38 MessageEditSnapshot.contentVersion` | 审查时的仅保存路径（现行编辑契约见 [ADR-AGENT-001 §9](../adr/agent/001-turn-coordination.md#9-revise-与-regenerate)）：`UserMessageEditor.kt:52,123` 对读取到的 `row.contentRef` 字符串算 SHA（null 保留），`MessageEditDialog.kt:53` 保留该版本，保存事务 `UserMessageEditor.kt:70` 重取比对。 | 删除版本比对会让陈旧编辑覆盖后来更新。摘要的输入是内容引用的编码字符串，并未打开附件重新散列。 | 设备用例 `UserMessageEditorDeviceTest`、`MessageEditFlowDeviceTest`。 |
| 工具审批卡 → `ApprovalCardUi.kt:79 codeSha256Short`、`:117,118 bindingHash/contractHash`；`ApprovalCardScreen.kt:269` | `ApprovalUiMapper.kt:250,265,356` 对代码/脚本文本 UTF-8 取 SHA 前 8 字节，卡片配三语资源 `conversation_timeline.xml:33` 展示；`:455,456` 另把真实审批绑定与工具契约摘要放入卡片模型。 | 短串用于人工核对，删展示只失去该提示。模型内两个完整字段在 feature 未见独立读取；审批执行仍须核对自身绑定，不能用短串代替。 | JVM `LinuxRunToolTest.kt:436`（空白变化）、设备用例 `ApprovalLayoutDeviceTest.kt:91`；历史 [HXA-085](../completion-records/HXA-085.md)。 |
| Skill 选择与工具详情 → `ConversationComposer.kt:146,149`；`ToolPayloadPresentation.kt:70,76,77,81,85,186` | Composer 把 `snapshotHash` 与 source/name/owner 组成选择项身份及标签查找键。详情则按工具与 JSON 路径隐藏 Skill 根/列表的 `snapshotHash`、资源/脚本项的 `sha256` 及 UI 观察元数据中的 `sha256`。 | 移除身份部分可混同不同快照的选项；移除过滤只会改变时间线可见字段。展示映射没有重算或验签。 | 源码、JVM `ToolPayloadPresentationTest`、`ImportedSkillActivationIdentityTest`。 |
| 恢复查看 PRoot 输出 → `ProotResultPreview.kt:30` → `ProotRecoveredOutput.kt:15 ProotRecoveredFile.sha256` → `ProotResultPanel.kt:39` | 已恢复的每个输出文件的路径、长度、SHA 映射到 UI，并逐文件打印 SHA。 | 删除该消费点会丢人工核对信息；面板没有读文件，也没有承担归档验证。 | JVM `CommandResultProjectionTest.kt:173,177`；归档取回侧历史缺陷另见[运行时流式取回修复](../bug-fixes/2026-09-18-runtime-streaming-terminal-and-lease.md)。 |

事故证据的边界：输入缓存修复明确保留了删除缓存后识别重复提交的持久事实与意图指纹。SAF 同长错写、原件或归一化图被换、页面 DOM 重排均有针对性用例；所引记录没有把这些夹具情形列为已发生的用户数据泄露事故。

## tools/ 工具调用与结果

下表按 `tools/<模块>/src/main/kotlin/com/hilex/tools/<模块>/` 缩写，文件名之前的 `framework/` 等表示模块。每行给出生产调用条件。测试列引用仓库中的用例，涉及假 bridge 的断言只能证明字段映射。

### 调度、授权与执行身份

| 生产位置与符号 | 输入、消费者及删除后果 | 证据 |
|---|---|---|
| `framework/ToolDescriptor.kt:128,176,185 schemaHashOf`；`ToolSchemaCanonicalizer.kt:31` | 构造描述符时规范化输入、输出 schema，以分隔符连接，UTF-8 → `schemaHash`。嵌入完整契约、请求与审批绑定。取消此项将使 schema 的变化失去现行的独立版本标识。 | `ToolSchemaHashTest.kt:20,35,52` 覆盖键序、内容、输入输出互换。 |
| `framework/ToolDescriptor.kt:147,196,199,206,225 contractHashOf/contractIdentity`；`ToolOrigin.kt:32,36,95,118`、`ToolSource.kt:91,148,180,233`、`DispatchPolicyInput.kt:44,48` | 构造时取工具身份、schema 摘要、操作类别、时限、输出上限、有序能力集、幂等性、目标与类型化来源。MCP 原 schema、A2A Card/Skill 摘要由发现层提供，注册时验格式，并传给策略。注册引用、审批、执行均绑定契约；只留 schema 时，权限等改变仍可能匹配旧契约。来源偏好键另有用途。 | `ContractHashGateTest.kt:40,68,170,213,225`；HXA-042 记录能力集合排序修复，见 core 事故说明。 |
| `framework/RemoteToolNames.kt:10,18,26,31–38 mcp/a2a/scoped` → `ToolSource.kt:137,214` | 发现并投影远端工具时，`[kind, owner, remoteName]` 的 JSON UTF-8 摘要取前 16 字节，十六进制后缀拼入带可读前缀的模型工具名。只保留被清洗、截短的名字，会让不同来源、标点或长名产生相同注册名。 | `RemoteToolNamesTest.kt:11–33` 包含实际碰撞输入对。 |
| `framework/ToolBinding.kt:11`、`ToolRegistry.kt:14,19`、`ToolBindingStore.kt:23,37,54,80,85,89,106,113–125 create/resolve/admit` | 默认实现修订取 descriptor 契约摘要。注册时把宿主修订和候选实现修订的有序 JSON 哈希进 `ToolBindingRef.implementationRevision`，引用还另带 contractHash、owner 和实例 UUID。替换时比较实现，调度按引用解析和准入。删除组合摘要会丢失跨宿主/实现变化的修订事实；UUID 仍标识本次注册。 | `AtomicToolBindingTest.kt:49,108,165,167,217`。 |
| `framework/CanonicalArgs.kt:32 canonicalize` → `ToolDispatcher.kt:1253,1301 buildBinding/sha256Hex`；`:684,685,1243–1253`；`ApprovalBroker.kt:47,80` | 对已解析请求参数的规范 JSON 取 SHA；绑定另含 schema/契约、已观察文件版本、可选图片接收者摘要等，完整 `binding.hash` 进入凭证、持久行及审计。省去参数或接收者会混同授权意图；删除整个绑定摘要则破坏凭证匹配。Room 对已存参数的独立计算见存储节。 | `ToolDispatcherTest.kt:343–349,1353–1357`；`ApprovalProofLifecycleTest`。 |
| `framework/ToolDispatcher.kt:604,605,686–688,725,738,1275 actionFingerprint/markDenied` | 同一绑定将调用 ID、UI token 改成固定占位值后取 SHA。按 turn 查询/记录拒绝的动作，审计也携带该指纹。删判等会让同一 turn 中仅换调用实例的相同动作重复弹出；直接用完整 bindingHash 也会改变行为。 | `ToolDispatcherTest.kt:1333–1337`。 |
| `framework/ToolDispatcher.kt:845,1098,1119,1154,1217–1219 bindOutput 与审计路径`；`DispatchAudit.kt:61–63` | 通过输出校验后，对**截断前**完整规范结果求摘要，交给调用结果及审计。应用 `FileEditObservation.kt:93–95` 重新规范化可见 payload 并核对身份，才接受读到的版本。删输出摘要会失去跨边界结果证据；截断前后两份数据不能任意交换。 | `ToolDispatcherTest.kt:96,97,1219–1222`；`FailedOutputBoundaryTest.kt:51,101`。 |
| `framework/ExecutionDetailLog.kt:44,155–158`；`JobObservation.kt:11,19`、`JobObservationEvidence.kt:25,46,71,84` | 日志白名单接收 source/input/output SHA、通用 SHA/hash、A2A 来源摘要，只复制合格式字段，特定 input/output 可空。任务观察读写并检查 `bindingHash`，供任务证据及持久进度使用。删字段会丢审计关联，删校验会放入任意文本。`fingerprint` 自身返回去掉观察时间后的规范 JSON 字符串，无额外 SHA 计算。 | `ToolDispatcherTest.kt:222,246`、`JobObservationEvidenceTest.kt:52,53`。 |

### 文件工具与 Root 文件详情

| 生产位置与符号 | 输入、消费者及删除后果 | 证据 |
|---|---|---|
| `files/ReadTool.kt:99,155,262,283,327,360 executeRead/output`；`framework/ToolDispatcher.kt:91,1091`、`ToolExecution.kt:104` | `read` 请求 `includeSha256` 时经 store 对同一打开流的完整字节求摘要，再将可选 `window.sha256` 放入结果；目录拒绝该选项。无显式字段时，宿主可从可还原的完整小文件字节求版本。应用 `FileEditObservation.kt:93–95`、`ScriptReadObservations.kt:34,47–48`、`ApplicationToolGateway.kt:198,206,344` 将可信观察绑定给后续执行。取消可选整文件读取会使部分窗口无法为覆盖/追加提供版本。 | `FileReadIdentityTest.kt:43,51,222`、`ToolDispatcherTest.kt:343–349`；HXA-296。 |
| `files/WriteTool.kt:180,215,226,230,236,251,326,330,389,414–415 runWrite/versionGuard/output`；`AppendText.kt:21,35,41,46–48` | 覆盖和追加取宿主观察版本，模型自填 `expectedSha256` 被拒。追加先对刚读进合并缓冲区的**原内容前缀**求 SHA，核对后才拼新内容；发布前 writer 再对目标复核。回执含新摘要和可选旧摘要。删前者可把错版本读入追加缓冲，删发布检查可覆盖读取后的改动；两次读取保护的时间点不同。 | `WriteToolTest.kt:173–177,197,323,364`。 |
| `files/EditTool.kt:190,222,234,238,243,315,427,441–446,453,467–468 loadCurrentContent/output`；`FileVersionConflict.kt:8,11–14` | 替换全部需要已观察版本。读取并解码的原始字节先算 SHA，有宿主期望值时立刻比较；普通单处编辑也把本次实读摘要交给 writer 作发布前置条件。回执报告前后 SHA，冲突仅展示受限格式的观察值。删本次实读摘要会拆开匹配文本和发布目标的版本绑定；删冲突字段会损失诊断。 | `EditToolTest.kt:172–186,307`、`FileReadIdentityTest.kt:87,141`。 |
| `files/SearchToolContract.kt:185,202` → `WorkspaceSearch.kt:160,209,215,224,237–238 searchContent/emit` | 内容搜索对有界、完整、可解码且非二进制的文件字节求 SHA，同文件各命中共享该值。结果的 `sha256/versionKnown` 描述命中所在版本。全删会失去该关联；无命中或命中全部被翻页过滤时没有结果行消费，可延至首个实际输出时再算。 | `WorkspaceSearchTest.kt:244,375` 比较 read 与搜索版本及内容变化。 |
| `files/FilesCopyTool.kt:51,53`、`FilesMoveTool.kt:51,53` → `CopyMoveRequest.kt:47,56,62`；`FilesMutateTools.kt:121,133` | 复制和移动分别把 store 的 `copyFile/moveFile` 作为函数传入。传输的字节摘要进入结果，供模型核对备份/目标版本；删字段破坏现有结果 schema。底层分支对搬移及原件删除的判断见 core 节。 | `FilesMutateToolsTest.kt:59,74,101`。 |
| `files/FilesArchiveTool.kt:102,114,185,192 runArchive`；`FilesExtractTool.kt:187`；`FilesDeleteTool.kt:125–132` | 打包写入最终归档，返回 `out.record.sha256` 供核验。解包逐成员调用相同写接口，调用处丢弃结果，单为该回执求摘要可省。普通删除经 `moveToTrash`，回执只取回收站名和大小；不能据此取消恢复路径中决定是否可删原件的比较。 | 源码；core 工作区表给出复制、回收与恢复断言。 |
| `root/RootFileAccessor.kt:242–249 sha256` → 应用 Developer `RootFileModule.kt:90,109–118 fileInfo` | Root 文件详情仅在 `1..maxHashBytes` 对路径调用系统 `sha256sum`，成功解析首列，失败返回 null、标记省略。该摘要供用户核对文件，不参与写入前置条件。删掉会让满足大小条件的文件详情失去校验值。 | Developer 条件路径；本次没有 Root 设备实测。 |

### 浏览器、图片和网页文本

| 生产位置与符号 | 输入、消费者及删除后果 | 证据 |
|---|---|---|
| `browser/BrowserUploadTool.kt:18,51,53,60,64,79,95`；`BrowserInspectionTools.kt:86,118,172`、`BrowserToolBridge.kt:174` | 上传从先前读取得到的 `path/sha256` 和页面身份一同进入请求；验证 64 位小写 hex 后交给 feature bridge 对实际字节复核，仅成功才回显版本。删除上传比较可能交付替换后的文件。页面检查另把 tree fingerprint 传给模型；页面 token 对 DOM 版本的校验在 feature/browser，去掉显示与去掉校验后果不同。 | `BrowserToolsMappingTest.kt:548,563`；实际字节、DOM 校验见 feature 表。 |
| `browser/BrowserOutputTools.kt:50,59,90,101,110,193,210,247,256,271`、`BrowserToolBridge.kt:285,305`；`framework/ToolVisualPreparation.kt:10`、`ToolImagePublication.kt:7,16`；`files/ViewImageTool.kt:77,91,108,116` | 截图将 PNG 版本放入结果，准备像素时同时传期望 SHA；下载将保存版本传入结果，特定失败分支填空串。`view_image` 按路径请求准备，不传预期 SHA，输出准备后的图片身份。发布接口由应用 `WorkspaceToolImagePublisher.kt:37,73` 提供。删截图期望值会失去对已发布版本的检查，删回执字段会丢产物身份并破坏输出契约。`BrowserToolSchemas.kt:25` 仅说明契约。 | `BrowserToolsMappingTest.kt:1228,1285` 用假 bridge 检查映射；产物取用链见 feature、core。 |
| `android/WebFetchDocument.kt:20,25,47–58 WebFetchDocuments.extract` → `WebFetchTool.kt:81,101,161` | 对提取、去首尾空白并按 Unicode 边界截短后的**实际返回文本**取 UTF-8 摘要，发布 `contentHash`。删除会失去可复核的摘录版本并改变结果 schema；原始响应字节、HTML 和完整网页都不由此字段证明。 | `WebFetchDocumentTest.kt:27` 断言长度，输入范围由计算表达式确定。 |

## 覆盖与限制

- 以四目录生产源集为边界，搜索算法拼写、JCA 调用、流式计算、命令行及 HMAC/PBKDF2，再反查包装器、函数引用、版本/指纹字段、Room 与序列化读写。`tools/` 有 9 处直接创建 SHA-256 摘要器，另有 1 处执行 `sha256sum`；同一包装器服务多个契约时分别列出。范围外的 `app/`、运行时及扩展仅追到与这些点有关的入口或消费者。
- 持久化坐标补充：`entity/MessageReferenceSnapshotEntity.kt:33 contentSha256`、`entity/SessionInputEntity.kt:47 referenceContentSha256`、`:91 boundSha256` 分别支撑快照、队列引用与排队附件恢复。`core/model/.../attachment/AttachmentSendDecision.kt:11,15 Ready` 传递有序 materialization；图片项带发送字节版本。删除这些承载值的后果分别见存储与附件绑定两节。
- 生产路径可达依赖相应渠道、授权、输入和操作。未定位现行调用者的接口、仅用夹具证明的情形、已记录的历史修复在对应条目标注。本次未采集使用频率、设备性能、线上日志或事故样本，不能从静态路径推算节省的耗时、发生概率或证明线上从未发生事故。
