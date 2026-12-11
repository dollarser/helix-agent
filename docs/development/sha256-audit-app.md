# Android 应用中的 SHA-256 逐处审查

审查对象为 2026-12-09 工作树的 `app/`。判断一处摘要能否删除，要看谁在什么时间比较哪两份输入。例如，文件详情显示摘要、翻页前后比较文件版本、从文件描述符重读即将交给 JNI 的字节，三者的删除后果不同。

**读表约定**　位置写作 `文件.kt:行`，同一文件的多个行号用逗号并列。默认源根为 `app/src/main/kotlin/com/hilex/app/`，各渠道另标；跨模块文件用于说明算法或核验方。每行给出符号或字段、从入口到消费者的路径，以及单独取消该步骤的后果。测试列是可查的用例源码，标作“流程”的用例只为调用路径提供依据。**可达**指有静态产品调用路径，需要授权、可选功能、特定文件或恢复状态的地方另列条件。**事故**一栏适用于全表：本审查没有用户事故样本、现场日志、发生率或耗时测量。下列失配、错绑、覆盖等后果是控制流分析或测试构造。未启动设备、执行测试、访问账户或读取凭据和用户数据。总览另记的历史探针有各自的验证范围。[审查总览](sha256-audit.md)

## 文件浏览、传输与发布

| 位置与符号 | 入口、输入与消费者 | 必要性及删除后果 | 测试定位 |
|---|---|---|---|
| `FileManagerPreview.kt:198,211,229,259,380` `fileInfo/safFileInfo/sha256Hex`；`FileManagerService.kt:606,671` `FileMeta`；`RootFileOperations.kt:58`；Developer `RootFileModule.kt:92,109,112,118` | 工作区在上限内读文件计算摘要，默认 64 MiB。SAF 还受 8 MiB 窗口限制，非空且完整读回才算。Developer Root 有权限时对限额内非空文件调用 `RootFileAccessor.sha256`，下层执行 `sha256sum`。Consumer 同名 `RootFileModule.kt:42` 返回无摘要。 | 可空值用于详情、翻页、产物变更判定。超限、省略或读取失败不能作为内容相等的依据。Root 委托的摘要不参与提权。 | `FileManagerServiceSafTest.kt:89,117`；`FileManagerServiceRootTest.kt:247` 使用替身 |
| `FileManagerService.kt:554,562,564,579` `viewerContent`；`FilesScreenEffects.kt:227`；`FilesViewer.kt:304,324,326`；`FileLibraryHome.kt:204` | 打开或翻页时将上页、读前、读后的 `FileMeta` 比较；详情另行展示。最近/收藏入口调用 `fileInfo` 后只取大小、修改时间。 | 对符合上限的文本，读一页前后可能全量散列两次。删详情文本省不了这两次；从元数据比较去掉摘要会漏掉大小和时间也未变的替换。最近/收藏处单独改取轻量元数据可以保留该回调所用信息。 | `FileManagerServiceTest.kt:279` 测源变化，未定位散列次数断言 |
| `ArtifactRowUi.kt:26,111`；`ArtifactAvailability.kt:88,93,112,120,133`；`ArtifactsScreen.kt:206,315,325`；`ConversationArtifacts.kt:109,121,129` | 产物中心或会话产物将登记摘要与当前 `FileMeta.sha256` 对照，双方均有值时可发现等长替换；预览另显示登记值。 | 删比较会漏报等长替换；删文字减少人工核对信息。大小不等仍能判变化。 | `ArtifactAvailabilityTest.kt:49,60,70,81` |
| `ManualFileTree.kt:11,26,39,44,83,92,113,118` `copyTree/sameTree/fingerprint/hash`；`ManualFileOperations.kt:88,114,144,150,168,175,178,186,195,200,208` | 手动复制、移动、覆盖。源流和重开目标流核对复制结果；类型标记、文件字节摘要或有序子项名/指纹形成树指纹，用于确认覆盖、比较候选、移动前检查源。 | 删重读会放过目标写坏；删覆盖比较会让旧确认继续生效；删移除源前的检查可能丢失复制期间的修改。 | `ManualFileOperationsTest.kt:161,172,193,203,235` |
| `ManualTransferJournal.kt:15,27,28,39,55,56,85,86` `newHash/oldHash`；`ManualTransferRecovery.kt:19,31,50,61`；`FileManagerService.kt:490,493`；`FilesRecoveryPanel.kt:72` | 传输中断后使用日志中的新旧树指纹辨认目标、临时件及备份。 | 缺少相应证据时无法安全自动清理或还原；仅凭路径清理可能影响后来修改的文件。 | `ManualTransferRecoveryTest.kt:63,76,85,96,149,160` |
| `DirectorySyncPlan.kt:19,38,83,109,123,125,131` `SyncNode.hash/scan`；`DirectorySyncCodec.kt:38,58`；`DirectorySyncService.kt:96,134,165,186`；`DirectorySyncWork.kt:84,90` | 手动及已启用的定时目录同步使用 `SHA256(0x00 ‖ SHA256(bytes))` 表示文件，目录节点另用 `directory`。两端与持久基线比较，向手动传输传入期望版本。 | 去外层会与 `ManualFileTree.fingerprint` 的类型编码不符；去基线会丢双向冲突信息；去提交前比较会漏掉扫描后的修改。 | `DirectorySyncTest.kt:19,47,86,128` |
| `FileManagerBatchOperations.kt:25,61`；`FileManagerService.kt:771,781,1052,1057` `moveOrCopy`；`FilesScreenActions.kt:290`；`FileManagerTrash.kt:101,114`；`FileManagerImports.kt:186,188`；`FileManagerService.kt:935` | 批次逐项复用手动传输；`AppFileServices.kt:208` 正常注入 `manual`，缺少注入时才用 store 复制/移动。工作区文件的可恢复删除和还原经 `WorkspaceTrashOperations.kt:31,56,102`、`WorkspaceBackupTrash.kt:32,35,57,66`。 | 备用分支的摘要不能算成每次复制的额外成本；回收路径的内容身份仍用于登记、恢复及备份清理。 | `FileManagerServiceTest.kt:509,525,610,631,677,694` |
| `FileManagerImports.kt:39,98,110,213,260,272,287` `importSingleDocument/importTree`；`FileManagerServiceTransfers.kt:61,67,120,127`；`FileManagerService.kt:179,208` | SAF 流经 `SafImportPipeline` 边写边算，写入 `TransferItem.sha256` 及可选产物记录。服务已装配；只定位到测试调用这两个服务入口。 | 删返回字段丢导入回执内容身份；去计算另影响登记。这里的源流摘要没有证明外部目的端重读成功。 | `SafImportPipelineTest.kt:82,90,344`；`FileManagerServiceTransferTest.kt:176,192,228` |
| `FileManagerExports.kt:62,87,379,391,394,409` `exportDocument/mapExportOutcome`；`FileManagerServiceTransfers.kt:67,69,71,139`；`FilesScreenActions.kt:156`；`ArtifactAvailability.kt:208,224` | 文件页或产物导出时对写出流散列，`SafExportVerifier` 重开目的 URI 检查长度、EOF、摘要，结果分别投影到 `verified/sizeVerified`。 | 删回执文本只影响展示；去期望值或重开校验将失去声明内容已验证的依据。 | `FileManagerServiceTransferTest.kt:393,410,423,447`；`SafExportVerifierTest.kt:38,51,80` |
| `SharedStorageAccess.kt:39,75,81,89` `volumeScope` | 枚举可识别的次要卷时，从 UUID 或 MediaStore 卷名生成截取前 16 字节的作用域键，解析根目录时复用。主卷用固定 ID。 | 要保留卷身份映射；换算法会改变路径归属或使原作用域失去解析。此处不读文件内容。 | `LegacySharedVolumeDeviceTest.kt:80` |
| `ToolArtifactRegistrationSink.kt:31,41,48,57,67` `registerAndGetId`；`ToolVisionServices.kt:48`；`AppWorkspaceTools.kt:35` | 文件工具、截图、资源发布等把写入摘要交给 Artifact 仓库，重新打开流核对再登记稳定 ID。当前生产装配注入 `workspace::openRead`；普通文件回退只在未注入时执行，未定位产品入口。 | 去复验会让同尺寸替换文件获原记录；稳定 ID 与内容版本分别使用。 | `McpResourceArtifactDeviceTest.kt:34` 流分支 |

## 备份、文档与诊断

| 位置与符号 | 输入、消费者及删除后果 | 可达条件与测试定位 |
|---|---|---|
| `AppBackupCapture.kt:69,83,116,137,141,157,170,190,217,252,276`；`PortableFileSet.kt:41,52,76,86,105,119` `add/copyBlob` | 捕获正文、附件、私有文件、工作区及指令的字节，生成大小和 `blobs/<sha256>` 描述符并去重；有原摘要时核对 `expectedHash`。删摘要破坏内容寻址；仅去原值比对会备份错误版本。 | 用户选择对应备份内容；`AppBackupArchiveTest.kt:26,83`，`WorkspaceBackupDirectoriesTest.kt:15,25` |
| `AppBackupCapture.kt:339,351` `overview`；`PortableFileSet.kt:165,179,182` `validate`；`AppBackupRestore.kt:87,93,103,112,114`；`AppBackupProfileFiles.kt:25,131,141,166,184`；`AppBackupService.kt:30,57,74,96,129` | 摘要字段存在性用于文件计数；格式、名称、尺寸与成员集合用于预检，按 hash 寻址恢复。`AppBackupArchive.read/write` 还核对实际成员字节。去预览计数只影响展示，去成员复核可能接纳同名等长损坏数据。 | 用户导出/预览/排队恢复；`AppBackupArchiveTest.kt:43,83`，`AppBackupRestoreDeviceTest.kt:105` |
| `AppBackupCapture.kt:104,284,298` `credentialFile`；`AppBackupRestore.kt:26,42,183,188,201` `decrypt/contextHash` | 对 `state.json` 字节求摘要，作为 `CredentialBackupCipher` 认证附加数据输入。删除此绑定会失去密文与该份状态的关联。 | 选择凭据备份或恢复；`PortableBackupFoundationsTest.kt:22,52,59,71` |
| `AppBackupProfileFiles.kt:65,75,82` `stageAttachments`；`RestoreLibraryDocuments.kt:151,155,164,169` `RestoreLibrarySource.read` | 同目标附件重新核对暂存文件，失配报 `BACKUP_ATTACHMENT_CONFLICT`；知识库从描述符定位 blob，读取时再算字节摘要交给文档存储。删前者会合并不一致附件，删后者会漏掉归档验证之后的暂存变化。 | 含附件或知识库的恢复；`AppBackupRestoreDeviceTest.kt:105,537` 为流程，`RestoreLibraryDocumentsTest.kt:21,65` |
| `RestoreLibraryDocuments.kt:22,54,61,67,78,82,89,94,107,116,136` `save/rollback/rollbackCandidate`；`ProfileRestoreCoordinator.kt:49,64,84,119,149,158,249` | 保存发布摘要、旧引用及旧摘要；回滚用实际当前版本决定可否撤销，并核对还原字节。排队和启动恢复另经 `RestoreFileTransaction` 核对整个暂存树。去比较可能撤销用户后续编辑，或安装预检后已改变的树。 | 失败、中断或启动恢复；`RestoreLibraryDocumentsTest.kt:96,116,133`，`AppBackupRestoreDeviceTest.kt:434,447,475` |
| `PortableRestoreRecords.kt:56,108,111` `unbindConnectorEndpoints` | 恢复时清除来自导出环境的 `authBindingHash`；去掉清除会沿用旧端点绑定标记。 | 含相关连接器的恢复；`PortableRestoreRecordsTest.kt:87,101` 为重新绑定流程 |
| `RoomDocumentSnapshots.kt:26,31,39,52,64,65`；`AndroidDocumentParser.kt:57,80`；`OfficeTextExport.kt:34,40,44,72,96,100,114,123,139,154` | 已授权源字节进入快照，`ContentRef.sha256` 投影为 `sourceSha256`。Office 编辑比较实际输入，原位写入又传 `expectedPreviousSha256`，最后返回新内容摘要。删投影破坏工具版本契约；删两次比对分别漏掉打开前和编辑期间的变更。 | 文档 inspect/read/view、DOCX/PPTX 编辑；`DocumentSnapshotRepositoryTest.kt:53,67,78`，`OfficeTextExportTest.kt:98,120,143,209,224` |
| `DocumentArtifactExport.kt:31,99,120,143,148` `execute/publish/register`；`HtmlPdfExport.kt:45`；`OfficeTextExport.kt:40` | 输出流经工作区发布，记录摘要供登记器复验与工具回执使用；删回执字段影响结果，去核验会把失败的发布认作成功。 | HTML 转 PDF、Office 另存；`HtmlPdfExportTest.kt:105,142,226` |
| `ProcessDiagnostics.kt:19,50,52,56,81,89,111,134,161` `crashFingerprint/recordCrash`；`DiagnosticBundlePreview.kt:17,31,59,73,93` | 对有界堆栈帧字符串按行编码取摘要，存入进程证据和预览。删掉会失去跨报告关联相同栈的键，类型、时间仍独立保存。 | 安装处理器后发生未捕获异常；`ProcessDiagnosticsDeviceTest.kt:27,78` 是测试构造的崩溃 |
| `DiagnosticArchiveCodec.kt:16,41,44,58,89` `record/readRecord/hash`；`DiagnosticArchive.kt:74,89,211,224,266,272`；`DiagnosticSegments.kt:79,115,192,203` | 对不含校验字段的 JSON 序列化文本求 SHA-256，以 Base64 随行写入，读回重算，详情去掉该字段。只去写端将使新记录无效；两端都去则失去检测仍可解析的内容损坏的能力。 | 归档追加、读取、导出；`DiagnosticArchiveTest.kt:32,303,404` |
| `DiagnosticSegmentLookup.kt:82,97,99,115,132,160` `load/verifyPayload/save`；`DiagnosticSegments.kt:20`；`DiagnosticArchive.kt:412,428,447` | 索引版本、段戳、时间和位图的二进制 payload 附 32 字节校验。坏索引可回退扫描；保留索引却删验证可能漏查事件。位图选位用普通 `hashCode()`。 | 有段索引的筛选查询；`DiagnosticArchiveTest.kt:531` |
| `DiagnosticReportService.kt:82,84` `turnTrace`；`TurnTrace.kt:58,64,83`；`TurnLogBrowser.kt:50` | 有界读取持久化内容引用，成功后从结果 envelope 提取证据；绕过下层内容核验会把损坏事实带入回合日志。 | 诊断页；`TurnTraceTest.kt:44,64,89` 为投影测试 |

## 会话、工具、审批和计划

| 位置与符号 | 输入 → 消费者；删除后果 | 可达入口与测试定位 |
|---|---|---|
| `TurnInputFingerprint.kt:17,25,31,40` `of`；`TurnSubmissionCommandHandler.kt:74,86,268,350`；`RoomTurnRoundStore.kt:534`；`TurnAdmission.kt:328`；`RoomConversationSubmissionHistory.kt:69,75,90` | 正文、有序附件 ID/摘要、冻结引用及前驱身份 → 提交回执。按请求 ID 命中后比对指纹；删比较会接受同 ID 异输入。新 ID 单独受理。 | 提交、编辑、重新生成和重投；`TurnSubmitDedupTest.kt:87,97,133,152,157,164` |
| `RoomSessionInputCommands.kt:144`；`ConversationComposition.kt:373,378`；`TurnAdmission.kt:172`；`RoomTurnRoundStore.kt:382`，`SessionInputBinding/SessionInputConfiguration.hash` | Provider 事实、执行控制、模式及提交意图组成排队输入绑定；提升和投递时复核。去掉后排队期间的配置/意图变化可能沿用旧请求。 | 会话输入、运行中补充输入；`SessionInputBindingTest.kt:15,42` |
| `ReviewResolutionSupport.kt:42,58,64` `fingerprint/replay`；`TurnReviewResolution.kt:28,57,70` | 原 Turn、期望状态、按序整理的调用和逐项决定 → `actionFingerprint`；事务前及事务内识别同一处理回执。删除会混淆不同决定。 | 用户解决待复核执行；`TurnReviewResolutionDeviceTest.kt:48,97` 为流程 |
| `PlanReviewService.kt:23,46,112,125,133`；`PlanTools.kt:139,146,156`；`RoomGoalRunCommands.kt:50,65,67`；`GoalStorageMapping.kt:22,46` | `Plan.hash` 对计划存储文本求摘要。工具返回 hash，审批/执行比较 ID、版本及内容；Goal 用 `Sha256` 与库字符串互转、要求 ID/hash 成对。删除会失去批准内容与实际执行的绑定。独立 Goal 允许二者为空。 | 计划批准和执行；`PlanReviewServiceTest.kt:115,164,190,206` |
| `UserMessageEditor.kt:52,70,123,125` `version/save`；`MessageEditDialog.kt:53,92` | 审查时的仅保存路径（现行编辑契约见 [ADR-AGENT-001 §9](../adr/agent/001-turn-coordination.md#9-revise-与-regenerate)）：对已有 `contentRef` 字符串再散列成 `contentVersion`，编辑器保存打开时的值，事务重取对照。可替换外层表示；直接删比较会让旧草稿覆盖新消息。 | 编辑已有用户消息；`UserMessageEditorDeviceTest.kt:57` |
| `SessionToolHistory.kt:255,322,324`；`ConversationReferenceResolver.kt:24`；`ContextHistoryContent.kt:69,77`；`ConversationWorkspaceDetails.kt:51,117`；`TurnAdmission.kt:231`；`RoomTurnRoundStore.kt:414` | 消息正文 `contentHash` 供列表、搜索、按版本读取和引用跳转。另一层 `ConversationReferenceSnapshotInput.contentSha256` 来自冻结清单，提交和 `referenceAccess` 核对。去前者会读到更新的正文，去后者会失去原共享范围的绑定。 | `session_read`、引用提交与回放；`SessionToolsTest.kt:145,300,406`，`ConversationWorkspaceDetailsDeviceTest.kt:30` |
| `SessionQueryCursor.kt:33,79,86` `snapshot`；`SessionTargetTools.kt:159,165,190,201,206` `fingerprint` | 历史游标散列截止序号内的行 ID、序号、角色和内容引用；目标游标散列目标 ID、revision、权限、标题和归档时间。再次分页时比较。删对应绑定可能混读变更前后两页。 | 会话历史和授权目标翻页；`SessionTargetToolsTest.kt:157,169,212,236` |
| `FileEditObservation.kt:28,43,84,93,94,95,121` `verifiedVersion/sha256`；`RoomToolGatewayStore.kt:27,44`；`ApplicationToolGateway.kt:188,198,206,344,792`；`ScriptReadObservations.kt:19,34,49,68,92` | 先核对成功 `read` 的规范化回包与持久结果摘要，再取文件版本；完整小文本可对字节重算。`Sha256` 类型仅检查格式；脚本需确认读取后才能复用观察。去回包核对会接纳无依据的观察，去文件版本会漏掉读后变化。 | 受保护的编辑、覆盖及脚本子调用；`FileEditObservationTest.kt:96,142,198,245,303,322` |
| `ApprovalUiMapper.kt:250,265,356,357,455,456`；`NativeApprovalDisplay.kt:141`；`ApprovalCardScreen.kt:270`；`ChatRequestAssembler.kt:362`；`ApplicationToolGateway.kt:214` | 代码/脚本文本摘要前 8 字节用于审批卡人工核对。另有完整 `ApprovalBinding.hash` 绑定规范参数与工具契约，`ToolDescriptor.bindingRef` 传递 `contractHash`。去短串仅影响展示；去完整绑定会削弱旧决定与原执行的匹配。 | 需要审批的工具或代码执行；`ApprovalCardUiMapperTest.kt:350,597`，`ApprovalBindingTest.kt:61,98` |
| `ChatToolMessageEncoder.kt:194`；`ToolFailureContent.kt:37`；`ScriptBridgeResults.kt:60`；`ScriptBridgeSession.kt:127,144`；`DurableToolLoopProgress.kt:65`；`JobObservationJournal.kt:17` | 执行器 `outputHash` 进入模型/脚本结果；循环检测组合 `argsHash`、工具、状态及内容引用；观察日志剔除时间后对 JSON 求摘要作行 ID。分别删除会丢结果身份、混同不同调用、失去观察去重。`JobObservationEvidence.fingerprint` 本身返回规范 JSON。 | 工具返回、脚本返回、循环判定、后台观察；`ChatToolDeliveryFactsTest.kt:138,219`，`DurableToolLoopProgressTest.kt:37`，`JobObservationJournalDeviceTest.kt:21,49` |
| `PromptContentContributions.kt:156,226,237` `section`；`PromptSnapshotRecord.kt:30,46,72,112`；`RoomTurnRoundStore.kt:136,137`；`SystemPromptContext.kt:141,146` | 参数和来源 key 生成截 24 个 hex 的段名。Skill、插件、记忆来源另有版本；`PromptRegistry` 计算各段和整份提示摘要，写 Turn 快照。删段名影响引用，删来源版本影响追溯，删快照摘要会丢组装证据。 | 组装模型请求；`PromptContentContributionsTest.kt:48`，`PromptSnapshotRecordTest.kt:47,87`。记录本身不能证明模型已消费 |
| `SnapshotHistoryText.kt:45` `parsePage`；`ChatHistoryBuilder.kt:349` | 完整成功的 UI 页面去采集时间、规范化节点后散列。历史投影依相等性压缩重复节点。去整项优化会增大历史；无条件折叠则可能隐藏真实变化。 | 重复的设备 UI 快照；`SnapshotHistoryTextTest.kt:21,36` |

## 聊天附件、图片交付与截屏授权

| 位置与符号 | 输入、消费者及删除后果 | 可达入口与测试定位 |
|---|---|---|
| `StagedAttachmentProcessor.kt:54,85,112,116,154,161,170,174,205,236,241,271,340,342,355`；`StagedAttachmentEntry.kt:14,22`；`StorageAttachmentAdapter.kt:187,210,221,225,240,243,253,256` | 原件 `boundSha256`、规范化图片 `normalizedSha256` 各自随文件存储、复验。会话、原件 ID 和原摘要另生成派生身份。删核验会接受暂存后发生的变化；把原图和转码图的摘要互换会拒绝合法派生图。 | 导入、暂存、恢复；`AttachmentNormalizationBindingDeviceTest.kt:65,163,218,280,315,361` |
| `SessionInputAttachments.kt:62,79,114,117`；`RoomSessionInputDeliveryStore.kt:114`；`ChatAttachmentRetry.kt:54,57`；`SessionFork.kt:89`；`TurnAdmission.kt:220`；`RoomTurnRoundStore.kt:398`；`ImageReferenceVerifier.kt:74,86`；`ChatImagePreview.kt:32,37,48` | 发送、重试、分支复制绑定，读取预览和发送字节时重验。仅信任库行会漏掉磁盘替换。`CopiedCameraSource.kt:21,36` 在 `StorageAttachmentAdapter.kt:117` 清理前另核原文件，去比较可能删除复制后已被替换的文件。 | 附件投递、重试、相机清理；`CameraFileProviderDeviceTest.kt:36` 测匹配删除和失配保留 |
| `ToolImagePreparer.kt:40,47,101,102,107,119,128,129,133,140,145,147`；`WorkspaceToolImagePublisher.kt:60,68,75`；`ViewImageTool.kt:77,108,116` | 对实际原图散列；截图有写入时预期值，可发现发布后替换；普通 view_image 的预期值为空。派生图须满足规范化结果、写入记录、Artifact 三方摘要一致后才返回。删对应比较会漏掉原图替换或派生图发布错配。 | 截图、查看图像、视觉工具结果；`WorkspaceToolImagePublisherTest.kt:54,70`，`MobileScreenInheritanceTest.kt:54,62` |
| `ToolVisionServices.kt:42,81,94`；`ApprovedImageSnapshot.kt:19,31,38,40,43`；`BoundImageAccess.kt:14,23`；`ToolImageDisclosurePolicy.kt:70,92,99,105,110,117,121,128` | 审批绑定规范参数摘要、原图 SHA、派生 Artifact ID/SHA 和收件人；交付时核对已验证调用、存储参数、附件与有序视觉结果。`imageSourceHash` 在最终审批判断只校验格式，未在此重开原图。去参数、派生图或收件人比较会扩大旧许可的适用范围。 | view_image 审批、Provider 读取；`ToolImageDisclosurePolicyTest.kt:56,79,97`，`ToolVisionConsentTest.kt:91` |
| `ToolVisualFeedback.kt:184,189,252`；`ChatToolMessageEncoder.kt:86`；`RoomTurnRoundStore.kt:229,238`；`VisionImageSource.kt:89,93`；`VerifiedImageBytes.kt:13,19,35,36` | 工具结果、附件和产物登记用全值匹配；来源短串只作标识。Provider 对最终实际交付的有界字节数组重算，另查大小和 MIME。去最后一次核验会放过登记之后的同尺寸同类型替换；去短串仅损失标识。 | 工具图片随下一轮模型请求发送；`ToolVisualFeedbackTest.kt:149,161,178`，`VerifiedImageBytesTest.kt:23,61,70,75,93` |
| `ToolVisionConsent.kt:64,120,130,184,195,219,239,244` `identity/recipientHash/decisionHash` | 会话、消息、产物 SHA、媒体类型、模型和 Provider 事实绑定披露请求；目的地单独绑定审批；请求 ID 和 ALLOW/DENY 绑定 `answerHash`。去对应维度会让旧决定匹配另一内容、接收方或请求。许可仍需核对归属、状态和期限。 | 普通图片同意及持久回执；`ToolVisionConsentTest.kt:72,91,161,207,226,241` |
| `MobileScreenSources.kt:10,18,24,35,50,53,55,61` `artifactKey/contentKey`；`MobileUseScreenConsent.kt:45,48,62,69,87,90,101,114` | 对产物 ID 和“会话、内容 SHA、类型”分别建立索引，记录规范图及可选原始 PNG。重读符合内容及共享范围才能继承；交付请求再绑定 `scopeRef`。可替换索引键编码；去内容或范围比较会让其他图片继承旧共享。 | 原生截图及再次查看；`MobileScreenInheritanceTest.kt:54,62,72,87`，`MobileUseScreenConsentTest.kt:93,112,133,152,175` |

## Provider、账号、模型和语音

| 位置与符号 | 输入 → 消费者；必要性及删除后果 | 可达入口与测试定位 |
|---|---|---|
| `ProviderContextSettingsStore.kt:15,37,47,52,54` `key`；`ProviderModelMetadataStore.kt:24,31,32,48,52,147,151` `key` | 前者编码 Provider ID、端点、模型，索引用户上下文设置；后者用 Provider ID 和端点定位整张模型表，模型在表内区分。键可等价替换；少一维可能串用上下文或输出限制，单改算法会造成已有项未命中。 | 设置、刷新模型目录、组装请求；`ProviderContextSettingsTest.kt:30,33,48`，`ProviderModelMetadataStoreTest.kt:14,28,37` |
| `ConfirmedTextAnalysis.kt:20,44,46,49,51,52,54,62,67,112` `inputHash/analysisHash`；`ReminderInterpretScreen.kt:77` | 系统文本、换行、输入正文 → 披露对象和准备结果；执行闭包发送捕获的正文并复核配置。未发现发送前用 `inputHash` 重新比较正文。去字段改变披露和证据契约。 | 提醒解析可达；`ReminderInterpretLiveModelDeviceTest.kt:70` 在测试中读取该字段 |
| `ProviderTurnSnapshot.kt:40,47,72,77,84,85` `bindingHash`；`RoomSubmissionAdmissionFacts.kt:91`；`ProviderService.kt:573` | Provider ID、provisioning、认证绑定描述及请求头的 JSON 经 `analysisHash` 进入 Turn 快照，执行前比较，transport/model 另行校验。删比较会漏掉同端点同模型下的认证绑定变化。 | Turn 提交与执行；`BuiltInModelTransportTest.kt:662,691` |
| `RuntimeScheduledAgentExecution.kt:101,109,110,130,131,156,158,170,180,181,299`；`ScheduledAgentPorts.kt:20,41,61`；`ScheduledAgentService.kt:91,104,197,202,236,237,394`；`ScheduledRuleBrowser.kt:85,184`；`ScheduledRuntimeBudget.kt:23` | 规则范围包含工具 contract、配置摘要等事实；连接描述另经 `analysisHash` 生成 `connectionHash`。保存、运行和请求前比较；范围为空时 UI 要求重确认。删范围或连接核验可能沿用旧同意向新目的地执行。 | 启用的定时代理及重试；`ScheduledModelRequestGuardTest.kt:33,49` 为守卫流程 |
| `AccountNoticeSchedule.kt:24,28,40,47,52,78,79` `key`；`AccountNoticesStore.kt:23,125,149,154`；`AccountNoticeCache.kt:31,36,59,91,93` `ownerHash`；`AccountNoticesStore.kt:90,250,292` | 账号 ID 摘要作轮询时间、未读数的键；页面缓存另散列账号和本次登录身份，按 filter 读取时比所属人。删账号分区会串限频/未读数，删登录分区会显示旧登录页面。两者均可换等价键表示。 | 登录、切账号、重启；`AccountNoticeScheduleTest.kt:16,36`，`AccountNoticeCacheTest.kt:18,53,76`，`AccountNoticeCacheRestartDeviceTest.kt:39` |
| `LocalModelCatalog.kt:26,45` `sha256`；`LocalModelDialog.kt:51,59,67,74,93,226,252`；`LocalModelService.kt:50,64,88,114,126,130`；`LocalModelDownloader.kt:129,171,182` | 内置目录或手动输入给定期望摘要。`ModelAssetRef` 用它作内容 ID，断点文件按摘要命名。`ModelAssetStore.publish/verifiedFile` 复核完整字节，注册、复用、删除和恢复显示名使用内容身份。仅枚举 `.gguf` 文件未验证全文。取消发布比较会接受错误下载；去 ID 会破坏定位。 | 正常安装入口 `ProviderService.kt:462,469`；`:479` 明文下载仅测试。`LocalModelDownloaderTest.kt:25,58,92,106,188`，`ModelAssetStoreTest.kt:82,127` |
| `LocalInferenceRuntimeClient.kt:139,153`；`ILocalModelRuntime.aidl:4` `load`；`LocalModelRuntimeService.kt:24,34,36,38,46,49,50,56` | 客户端复验资产后传 FD、长度、SHA；私有服务从收到的描述符读取校验、复位偏移，再交 JNI。去服务端核验会失去对实际交接对象的检查；去客户端核验改变早期失败边界。 | 本地模型加载；`LocalModelRuntimeDeviceTest.kt:24,54,63` 注入错摘要 |
| `LocalSpeechModel.kt:33,34,47,51,59,72,83,86,204,249,254,263` `Part.sha256/matches/ready`；`OfflineAsrFactory.kt:29`；`ReadAloudService.kt:124` | ASR/TTS 锁清单给出各部件名、长度和摘要，下载完成逐件比对，使用前再次确认现有文件就绪。删首次核验会发布错误资源，删后验会漏安装后的同尺寸替换。 | 离线模型下载或使用；`LocalSpeechModelDeviceTest.kt:92`，`OfflineAsrDownloadLiveDeviceTest.kt:23` |
| `SpeechConsentStore.kt:14,23,47,52,55` `key`；`InlineVoiceInput.kt:342,354`；`ReadAloudAction.kt:103,138`；`AutomaticReplyAudioControl.kt:55,114` | 种类、目的地、登录身份 → 持久云语音同意键。可替换键表示；放宽匹配会跨方向、服务或账号复用同意。 | 云 ASR/TTS；`SpeechRoutingTest.kt:32,62,72,90` |
| `UpdateManifest.kt:40,64,81` `AppRelease.sha256`；`AppUpdateService.kt:47,58`；`AboutHelixSection.kt:62`；`AppUpdateEntry.kt:206` | 更新清单必填字段须为 64 位小写 hex；点击下载打开 `apkUrl`。应用内该链没有重算下载 APK 的消费者。连同解析检查删除会让缺字段或格式错误的清单通过。 | 检查更新、打开链接；`AppUpdateServiceTest.kt:74,165,344` 是清单流程，未确认逐项错格式断言 |

## 扩展、知识库和记忆

| 位置与符号 | 输入、消费者与删除后果 | 可达入口与测试定位 |
|---|---|---|
| `A2aStorageBridge.kt:81,85,94` `persistSnapshotCoordinated`；`A2aAppService.kt:41,66`；`A2aTaskRunner.kt:75,127,130,441` `execute/resumeOnly` | 规范化 Card/Skill 内容生成能力版本，启用选择和工具来源消费；规范调用参数另求 `inputHash`，恢复和 Card/Skill 一起比对。去前者可能沿用过期启用，去后者会漏原任务参数变化。 | A2A 连接、启用、执行与恢复；`A2aRepositoriesTest.kt:32,70`，`A2aTaskRunnerDeviceTest.kt:46,81` |
| `A2aTaskRunner.kt:346` `outboundArtifact`；`A2aTaskArtifacts.kt:96,105,133,154` | 发送前比原始字节与本地会话记录；接收时核远端字节、已有记录和磁盘内容再复用，或登记新产物并返回 SHA。删比较会错发/错复用，单删输出字段会改变引用格式。 | 含二进制产物的 A2A 请求/响应；`A2aTaskRunnerDeviceTest.kt:46` |
| `McpStorageBridge.kt:116,124,138,142,146,152` `toCapabilitySpecs`；`McpToolDiscovery.kt:308,336,337` `catalog/revision`；`PromptContentContributions.kt:156` | 握手标志、schema 和资源/提示元数据的摘要进入能力快照；排序后的工具目录事实另生成提示来源版本。去前者会失去能力变化识别，去后者会失去提示目录版本。 | MCP 握手、工具发现；`McpStorageBridgeTest.kt:21`，`McpToolDiscoveryTest.kt:568` |
| `McpResourceArtifactPublisher.kt:50,68` | 资源 `contentHash` 与实际写入结果比较，登记 SHA 返回引用；单删比较漏写出错配，单删结果字段改变引用契约。 | MCP 媒体产物；`McpResourceArtifactPublisherTest.kt:51,73,83` |
| `McpOAuthCoordinator.kt:75,76,96`；`OAuthClientRegistrations.kt:21,30,32` `hash/selectionKey`；`McpOAuthAttemptStore.kt:40,42` `aliasPrefix` | PKCE 对随机 verifier 求 SHA-256 并 Base64URL 编码，服务端依 S256 核对。注册别名取 issuer 与 redirect，选择别名取 serverId，尝试别名前缀取规范目录摘要前 8 字节。去 PKCE 运算会破坏 S256 协议；换别名会改变重连、回调和清理定位。 | MCP OAuth 启动、回调；`McpOAuthPkceTest.kt:11` RFC 向量，`OAuthClientRegistrationsTest.kt:194`，`McpOAuthAttemptStoreTest.kt:49,83` |
| `KnowledgeImporter.kt:43,74,140,159,165,200,208,214` `import/finalizeImport/matchesIncoming/copyFile`；`KnowledgeExtractor.kt:103,110,175`；`KnowledgeService.kt:443,467,484` | 文本与顺序文件摘要构成导入指纹，候选去重时重算；单文件捕获、发布及清单另有字节版本。提取媒体及原页读取复核对应原件。删集合指纹影响去重，删单文件复核会错认同路径原件。 | 分享导入、提取和读原页；`KnowledgeCollectionDeviceTest.kt:119,404,481`，`KnowledgeOriginalOfficeToolsTest.kt:95` |
| `KnowledgeHash.kt:4` `knowledgeHash`；`KnowledgeSourceRevision.kt:12`；`KnowledgeAgentAccess.kt:49,105`；`KnowledgeReadPages.kt:181,223,274,287,311`；`KnowledgeService.kt:420` | 正文 UTF-8 → `contentHash`；带原件的 `sourceRevision` 另含原件、提取信息和媒体版本。续页、引用跳转、原页打开消费各自的版本；删除会错读变更后的正文或预览相同的另一原件。 | 知识库搜索、翻页与引用；`KnowledgeSourceRevisionTest.kt:11`，`KnowledgeOriginalPdfToolsTest.kt:21`，`KnowledgeReadToolsTest.kt:109` |
| `KnowledgeToolBackend.kt:73` `references`；`KnowledgeReadTools.kt:153,169`；`KnowledgeReferenceService.kt:133`；`KnowledgeReadPages.kt:274,287,311` | 已选清单 → `referenceHash`，与查询绑定游标；另复查命中正文版本。删前者可能换选区，删后者可混读并发编辑后的内容。 | 会话限定搜索/续页；`KnowledgeReferenceToolsTest.kt:150`，`ConversationReferenceKnowledgeDeviceTest.kt:27` |
| `KnowledgeNoteService.kt:83,130,150,169`；`KnowledgeNoteMaintenance.kt:29,53`；`KnowledgeNoteEditor.kt:65,147`；`KnowledgeSourceEditor.kt:32`；`KnowledgeService.kt:311,328,355`；`KnowledgeMarkdown.kt:20,28,36`；`KnowledgeShareTitle.kt:80`；`KnowledgePostImage.kt:42`；`KnowledgePostVideo.kt:72` | 冻结正文、回复文本生成来源版本和保存身份；打开时 `documentHash` 在保存/删除时比较。导出 Markdown 展示版本，媒体/标题消费版本刷新。删编辑比较会覆盖外部修改，删来源影响追溯与重复保存识别，单删展示只减少说明。 | 蒸馏、编辑、保存回复、查看、导出；`KnowledgeNotesDeviceTest.kt:77,194`，`KnowledgeDocumentsTest.kt:35,264` |
| `KnowledgeSemanticService.kt:46,139,170,173` `fingerprint`；`SemanticIndex.kt:61,66,129,157,239` | 模型、前缀、修订、索引代次生成配置指纹，与账号和服务地址划分索引。命名空间和 key → 文件名；序列化载荷 → 校验头；文档 revision 独立比对。删除相应检查会串账号/模型、接受损坏缓存或返回旧结果。 | 启用语义索引；`SemanticIndexTest.kt:32` |
| `MarketplaceSourceStore.kt:45,55,59,93,102,106`；`MarketplaceImportService.kt:27,33,47,57,80,82,89`；`MarketplaceSnapshotCodec.kt:47,54,149`；`MarketplaceService.kt:74,81,132` | 外源目录版本约束预览、更新、删除及安装，内嵌包比较 `contentHash`；源 identity 和条目名摘要用于文件名/条目 ID；快照 JSON 有独立 checksum。内置 Skill 对 SKILL.md 原字节求摘要作合成包版本。去版本核对可能安装非预览内容；换键改变定位；去快照校验放过损坏。 | 市场源增删、安装、重开；`MarketplaceSourceStoreTest.kt:73,86,103`，`MarketplaceUpdateDeviceTest.kt:68`，`MarketplaceCatalogTest.kt:11` |
| `MemoryToolSchemas.kt:19`；`MemoryTools.kt:198,210,216,221,239`；`MemoryService.kt:87,95,101`；`MemoryDialog.kt:80,116,197,220,235,245,253,272` | Markdown 版本随读/列表/搜索返回；UI 和工具把 `expectedHash` 传入存储条件写、编辑与删除。`new` 专用于创建。去版本比较会覆盖或删除新内容。 | 记忆工具和编辑页；`MemoryDialogDeviceTest.kt:73` 测冲突，`MarkdownMemoryStoreTest.kt:46` |
| `SkillAuthoringService.kt:50,96`；`SkillAuthoringTools.kt:65,73,119`；`SkillInstallationService.kt:22,24`；`SkillInstallationTools.kt:58,85` | 草稿正文摘要约束保存；逐文件 SHA 展示给人审阅；整包 `snapshotHash` 在安装前复核。删明细只影响预览，去草稿/整包检查会覆盖新草稿或安装已变化的文件树。 | 编辑、预览、安装；`SkillAuthoringServiceTest.kt:98`，`SkillInstallationServiceTest.kt:79` |
| `SkillComposerState.kt:38,46,51,54`；`AppConversationRoute.kt:257,262,278,296,300`；`SkillUseContext.kt:9`；`SkillInvocationPanel.kt:38`；`SkillSessionPanel.kt:92`；`MainActivity.kt:1009`；`DefaultAppContainer.kt:357`；`SkillReadArguments.kt:21,91`；`AppConversationTools.kt:43` | 版本进入候选 ID、结构化激活、重建后的选区和精确读取；前 8 位另作标签。去完整版本会混淆已替换的同名 Skill，去标签只减少辨识信息。 | 选择、草稿恢复、调用；`SkillComposerStateTest.kt:33`，`SkillComposerDeviceTest.kt:43,104,152,176`，`SkillReadArgumentsTest.kt:24,102` |
| `PluginInstallationTools.kt:70,113`；`PluginInstallationService.kt:35,45`；`PluginService.kt:88`；`PluginInstaller.kt:32,55`；`PluginImportReview.kt:16,41`；`PluginImportPreview.kt:75,85`；`PluginReadinessDetails.kt:53` | 包内容摘要绑定审阅、安装前复查、本地身份、重复安装判定。删检查会破坏预览绑定和幂等；UI 显示/状态键可分别判断。 | 本地插件导入、工具和市场安装；`PluginPackageReaderTest.kt:198`，`PluginImportReviewTest.kt:50,75` |
| `InstalledPlugin.kt:80,90,101,128`；`MarketplaceSnapshotCodec.kt:88,125`；`ExpertDependencies.kt:8,11,39`；`PluginReadinessProjection.kt:48`；`RoomNativePluginCatalog.kt:30,39`；`ConnectorSection.kt:576` | 安装记录保存包版本、端点 `authBindingHash`、Skill 快照键供重开、绑定变化识别及依赖匹配。原生注册清单/工具绑定指纹进入 Room 与运行绑定；连接器 UI 只显示 `schemaHash.take(12)`。去完整键影响就绪、重建或匹配；单删显示无校验收益。 | 插件重开、专家选择、连接器详情；`PluginPackageReaderTest.kt:64`，`ExpertDependenciesTest.kt:22`，`NativePluginRevisionDeviceTest.kt:62` |

## Developer 执行、控制和恢复

本节的 Kotlin 源根为 `app/src/developer/kotlin/com/hilex/app/`，特别标出的详情和探针除外。输入清单、输出清单、整个归档、归档内单个文件、终态收据的输入都不同。一个比较通过只能证明该比较覆盖的对象。

| 位置与符号 | 输入、消费者及删除后果 | 可达入口与测试定位 |
|---|---|---|
| `LinuxJobInput.kt:9,12` `writeEmptyJobInput`；`LinuxRunTool.kt:569` `sha256Hex`；`LinuxJobExecution.kt:136,138,183,266,322,414`；`DetachedJobLaunch.kt:60,62,72,81,146,155`；`ProotJobBindingStore.kt:150,167,178,198` | 规范化空输入清单同时写入 ZIP 和散列；摘要进入前后台 Job spec、持久绑定、结果。多个普通作业的空清单可以同值，还须比较 job/execution ID。删字段破坏 IPC/恢复绑定。 | 前后台 bash；`DetachedJobBindingTest.kt:13,21,43,50` |
| `ForegroundProotOwnership.kt:36,60`；`ProotJobRecovery.kt:31,33,37`；`ProotRecoveryIdentity.kt:7,15`；`DetachedJobControl.kt:82,83`；`DetachedJobDeletion.kt:120,134`；`DetachedJobCollection.kt:51,59`；`ProotResultStore.kt:35,104` | 停止、删除、收集、恢复时将实际返回记录与原持久绑定中的输入清单核对；只删比较会漏掉执行 ID 对得上、清单不同的响应。 | 用户控制、重启恢复；`ProotRecoveryIdentityTest.kt:15,26`，`ForegroundProotOwnershipTest.kt:59`，`ProotResultStoreDeviceTest.kt:96` |
| `LinuxJobObservationPort.kt:34,40,56,64`；`DetachedJobObservationStore.kt:17,22,73,81`；`CommandLogReader.kt:11,19`；`ProotLogTool.kt:231,246`；`ProotToolModule.kt:335,347`；main `CommandResultDetail.kt:45,48`、`CommandResultDetailScreen.kt:240,265,277,294` | 观察/日志读取传原输入清单绑定，避免读入外来执行结果。详情另展示清单摘要与产物摘要前 12 位；删展示减少人工核对信息。 | 实时观察、浏览命令详情；`LinuxJobObservationPortTest.kt:99,107,152`，`CommandResultBrowseDeviceTest.kt:167` |
| `LinuxJobExecution.kt:333,344,354,361,415`；`ProotResultStore.kt:36,42,43`；`ProotResultRecovery.kt:39`；`DetachedJobCollection.kt:173,189` | 终态 `outputManifestSha256` 与解包所得清单比较，落库前复核；是否有值也参与判断归档是否存在。去比较会接受自洽但属于别次终态的归档，去存在性会改变结果状态。 | 前台交付、后台收集和恢复；`ProotResultStoreDeviceTest.kt:96,213` 测失配及拒绝 ACK |
| `ProotResultStore.kt:108,120,124,132,139,142,148,155` `publish/readLocal` | ZIP 全字节摘要和大小绑定已有记录、发布的新 Artifact 与重读结果。`:139` 原子写返回的摘要在此被丢弃；不能因此省去原子写。去本地复核会漏掉落盘后的同长度修改。 | 结果浏览、恢复、重复发布；`ProotResultStoreDeviceTest.kt:68,80,110,124,165` |
| `ProotProducedFiles.kt:27,69,86,127,143,146,153` `publish/boundedHash/matches`；`ProotEvidenceContent.kt:23,25,36,39`；`ProotResultPreview.kt:22,30`；`ProotArtifactReferences.kt:12,28`；`ProotResultStore.kt:57,62,68,174,193,199` | 文件条目摘要供复制品/现存目标限量重读、登记、证据交付和预览。去比较会接受等长改写；仅去 JSON/预览字段则丢对外版本。 | 声明产物发布、重试、浏览；`ProotProducedFilesTest.kt:66,76,89,102`，`ProotEvidenceContentTest.kt:54`，`ProotResultPreviewTest.kt:21,52` |
| `ProotResultStore.kt:60,63`；`ProotLiveArtifacts.kt:24,25,55,56,67,71,73,80,115,127,164,178` | 原 call ID、NUL、路径引用生成稳定产物 ID，重试复用；实时工作区清单的 `entry.sha256` 另交给仓库，重开实际流并匹配原 Turn、版本和大小。换 ID 算法影响幂等；去流复核会登记错误版本。 | Developer 声明产物；`ProotLiveArtifactsTest.kt:15,26,29,40`，`ProotResultStoreDeviceTest.kt:286,299` |
| `LinuxRunTool.kt:117,118`；`DetachedJobControl.kt:45`；`LinuxJobObservationPort.kt:49`；`DetachedJobObservationStore.kt:31,48,66,101`；`DetachedJobCollection.kt:86,95,114,135,143`；`ProotResultCommitter.kt:33,40`；`ProotResultRecovery.kt:52,53`；`ProotResultStore.kt:90` | `ProotJobRecord.terminalCommit` 是规范终态正文摘要，供终态 revision、收集、ACK、重读及恢复使用；删核对会失去识别不同版本终态回执的能力。 | 前后台终态确认；`ProotJobRecordTest.kt:146,160`，`JobObservationReceiptDeviceTest.kt:32,45` |
| `ProotLogTool.kt:64,72,189,262,269,273,280,286,291` `page/cursorAt`；`SkillScriptRunTool.kt:46,62,74,101,113,149`；`LinuxRunTool.kt:386`；`LinuxJobExecution.kt:189`；`ProotToolModule.kt:159` | 日志文本摘要和来源、流、位置、引用再散列以约束续页；删比较可能串页。Skill 执行将选定 `snapshotHash` 交给 runner，复制时对有序文件名、长度和字节验证整树；删传递/核对会运行变化后的脚本。 | 日志翻页或启用 Skill 脚本；`ProotLogToolTest.kt:17,32,57`，`SkillScriptRunToolTest.kt:37,54,63,83,109,119` |
| `SubscriptionJobBindingStore.kt:20,30,31,40`；`SubscriptionImageSnapshots.kt:8,16`；`CodexSubscriptionProvider.kt:222,243,252,270`；`SubscriptionJobRecovery.kt:26,29,40,46`；`SubscriptionResultStore.kt:20,25,27,32,37,43,47,53,61,65,73,79,82,90`；`SubscriptionResultRecovery.kt:31,70` | 编码请求（含图片、owner 和账号修订）→ `requestSha256`，查询、取消和恢复比对。编码事件与 Runtime `outputSha256` 比对，原子写摘要用于登记，磁盘重读再验。分别去除会漏请求错配、运行时交付错配或落盘后损坏。 | Developer 订阅 CLI 运行与离线恢复；`CliGoalProcessKillDeviceTest.kt:247,252`，`CliResultFetchDeviceTest.kt:68,97,119,125` |
| `CodexSubscriptionProvider.kt:224,233,243,252`；`SubscriptionReplayRetention.kt:23,29,38,43,59,62,68,74`；`SubscriptionProviderModule.kt:66,70`；`SubscriptionReplayCleanup.kt:23,35,44` | 会话 ID 摘要作 owner；保留历史首个工具调用 ID 摘要作 key。清理只接纳有 owner 和 fingerprint 的记录；本层检查 fingerprint 是否存在，再按 owner/key 判引用。去引用关联可误删分支历史，去门槛会清理所有权资料不全的记录。 | 订阅 replay 清理；`SubscriptionReplayRetentionTest.kt:23,39,48,56,78,85`，`SubscriptionReplayRetentionDeviceTest.kt:19,49,67` |
| `McpStdioJobBridge.kt:84,90,102,159,162,168,192,200,211,214,217,224` `exchange/buildInputArchive/sha256` | 长度前缀 argv 的指纹写入命令证明文件，返回时核对；stdin 和证明文件分别求摘要形成条目，规范清单另散列为输入绑定，输出解包比对终态清单。分别去除会失去命令、条目或归档绑定。 | **仅找到设备测试构造桥** `ProotJobE2eDeviceTest.kt:301,305,323,346,372,444`；未定位产品 MCP 注册入口 |
| developerDebug `DetachedOwnerProbeActivity.kt:23,34,38,41,49,56,58,64,67,75,80,85` `executeProbe`，对应 `AndroidManifest.xml:3` | 空清单 UTF-8 写 ZIP 并求摘要，填入 detached 绑定及 Job spec；删除会使探针无法提交匹配的作业。 | 仅 Developer Debug 探针；`verify-integrated-runtime-apks.py:308,362` 查 APK 包含性，`ProotDetachedOwnerDeathDeviceTest.kt:17` 是同类生命周期场景 |

## 覆盖与边界

- 查找范围包括 `main`、`consumer`、`developer`、`debug`、`developerDebug`、`releaseSmoke`；从 `SHA-256`、`sha256`、`MessageDigest` 追到内容版本、稳定键、指纹、校验头、游标、恢复回执、依赖注入和 IPC。表中也列出了不含这些字样的消费者。`debug` 未发现独立 SHA-256 链；检查时 `releaseSmoke` 无源码。Consumer 的 PRoot 和订阅模块替身未执行 Developer 作业链。
- `AdbLaunchTickets.kt:50`、`ScriptBridgeProtocol.kt:38` 用 `MessageDigest.isEqual` 比较 nonce/proof 字节；此处没有算 SHA-256。相反，`DiagnosticSegmentLookup.kt:99` 比较的是重算的载荷摘要。`CommandOutputSearch.kt:47` 只从内容引用解析大小作有界读取门槛；`SessionExportCredentials.kt:118` 的 `bindinghash` 用于识别要过滤的字段。这两行都不重算内容。
- `app/src/main/resources/prompts/files.md:9,13` 指导模型用整文件摘要检查持久化、取得编辑前置版本。`app/src/main/res/values/strings.xml:153,317,1063,1469` 及本地化对应项解释审批结果、文件详情、模型输入和文档快照。这些资源会影响模型或用户理解，未引入新的摘要计算。`app/src/main/cpp/CMakeLists.txt:27` 的 `URL_HASH SHA256` 在构建期核对依赖归档；删掉会失去该下载输入的固定校验。许可证和 README 的命中属于文字说明。[构建分册](sha256-audit-build.md)
- 下层内容存储、运行时、插件包和锁文件的实现只追到足以确认 app 调用的输入及消费者。行号对应审查时源码；静态链无法证明动态注册一定启用、外部 Provider 一定消费结果，或同一调用在设备上实际执行了几次。没有统计反射、第三方二进制和系统服务内部的密码学调用。[存储与工具分册](sha256-audit-storage-tools.md) · [扩展分册](sha256-audit-extensions.md)

## 同一契约的其余字段位置

上表按操作解释输入、消费者与删除后果。下面补齐同一实现中尚未单列行号的显式 SHA-256 名称，包括形参、赋值、序列化、比较及 schema 字面量；这些行沿用对应契约的可达条件和测试证据。路径相对于各源集的 `kotlin/com/hilex/app/`。不含算法名的消费者已随上表调用链列出。

### `main`

| 源根下的文件 | 符号、字段或算法常量及所在行 |
|---|---|
| `a2a/A2aTaskArtifacts.kt` | `sha256` 101,109,140,148 |
| `a2a/A2aTaskRunner.kt` | `sha256` 353；`MessageDigest` 442；`SHA-256` 443 |
| `account/AccountNoticeCache.kt` | `MessageDigest/SHA-256` 94 |
| `application/context/PromptContentContributions.kt` | `SHA-256` 239 |
| `application/tools/FileEditObservation.kt` | `Sha256` 30 |
| `backup/AppBackupCapture.kt` | `contextSha256` 288 |
| `backup/AppBackupProfileFiles.kt` | `sha256Hex` 79；`sha256` 80,185 |
| `backup/AppBackupRestore.kt` | `contextSha256` 186；`MessageDigest/SHA-256` 202 |
| `backup/PortableFileSet.kt` | `sha256` 67,183；`MessageDigest` 89 |
| `backup/RestoreLibraryDocuments.kt` | `sha256` 144 |
| `chat/SessionToolHistory.kt` | `sha256` 207,268,276 |
| `chat/ToolVisualFeedback.kt` | `sha256` 259,295 |
| `diagnostics/DiagnosticArchive.kt` | `sha256` 274 |
| `diagnostics/DiagnosticArchiveCodec.kt` | `sha256` 59；`MessageDigest` 91；`SHA-256` 92 |
| `diagnostics/ProcessDiagnostics.kt` | `MessageDigest` 112；`SHA-256` 113 |
| `documents/OfficeTextExport.kt` | `sourceSha256` 102,156 |
| `files/DirectorySyncPlan.kt` | `MessageDigest` 124 |
| `files/FileManagerPreview.kt` | `MessageDigest/SHA-256` 381 |
| `files/SharedStorageAccess.kt` | `MessageDigest` 91；`SHA-256` 92 |
| `infrastructure/agent/ReviewResolutionSupport.kt` | `SHA-256` 59 |
| `infrastructure/chat/StagedAttachmentProcessor.kt` | `sha256` 186 |
| `infrastructure/conversation/UserMessageEditor.kt` | `SHA-256` 127 |
| `knowledge/KnowledgeHash.kt` | `MessageDigest` 5；`SHA-256` 6 |
| `knowledge/KnowledgeImporter.kt` | `MessageDigest` 180,221 |
| `knowledge/KnowledgeService.kt` | `sha256` 464 |
| `knowledge/SemanticIndex.kt` | `MessageDigest/SHA-256` 240 |
| `marketplace/MarketplaceImportService.kt` | `sha256` 88 |
| `marketplace/MarketplaceService.kt` | `MessageDigest/SHA-256` 133 |
| `mcp/McpStorageBridge.kt` | `sha256` 151；`SHA-256` 153 |
| `mcp/McpToolDiscovery.kt` | `SHA-256` 338 |
| `mcp/oauth/McpOAuthAttemptStore.kt` | `SHA-256` 43 |
| `mcp/oauth/OAuthClientRegistrations.kt` | `MessageDigest` 22；`SHA-256` 23 |
| `memory/MemoryToolSchemas.kt` | `SHA-256` 100 |
| `memory/MemoryTools.kt` | `SHA-256` 93 |
| `plan/PlanReviewService.kt` | `sha256` 26 |
| `provider/ConfirmedTextAnalysis.kt` | `MessageDigest` 113；`SHA-256` 114 |
| `provider/ProviderModelMetadataStore.kt` | `MessageDigest` 148；`SHA-256` 149 |
| `skills/SkillAuthoringTools.kt` | `sha256` 120 |
| `ui/ArtifactAvailability.kt` | `sha256` 94 |
| `ui/LocalModelDialog.kt` | `SHA-256` 255 |
| `vision/MobileScreenSources.kt` | `sha256` 22,36,57,59；`MessageDigest` 62；`SHA-256` 63 |
| `vision/MobileUseScreenConsent.kt` | `capturedSha256` 39；`sourceSha256` 55；`sha256/sourceSha256` 63；`SHA-256` 115 |
| `vision/ToolImagePreparer.kt` | `expectedSha256` 43,44,50,51,56,73,95；`sha256Hex` 142 |
| `vision/ToolVisionConsent.kt` | `sha256` 206；`Sha256` 222,223；`MessageDigest` 245；`SHA-256` 246 |
| `voice/SpeechConsentStore.kt` | `MessageDigest` 53；`SHA-256` 54 |

### `developer`

| 源根下的文件 | 符号、字段或算法常量及所在行 |
|---|---|
| `mcp/McpStdioJobBridge.kt` | `fingerprintSha256` 87；`sha256Hex/MessageDigest/SHA-256` 202；`MessageDigest` 215；`SHA-256` 216 |
| `proot/LinuxJobExecution.kt` | `outputManifestSha256` 334；`manifestSha256` 357 |
| `proot/LinuxRunTool.kt` | `MessageDigest/SHA-256` 572；`SHA-256` 574 |
| `proot/ProotLiveArtifacts.kt` | `sha256Hex` 72 |
| `proot/ProotLogTool.kt` | `sha256Hex` 275 |
| `proot/ProotProducedFiles.kt` | `MessageDigest/SHA-256` 131 |
| `proot/ProotResultStore.kt` | `sha256` 195 |
| `provider/SubscriptionResultStore.kt` | `sha256Hex/sha256` 78 |

### `developerDebug`

| 源根下的文件 | 符号、字段或算法常量及所在行 |
|---|---|
| `proot/DetachedOwnerProbeActivity.kt` | `MessageDigest` 51；`SHA-256` 52 |
