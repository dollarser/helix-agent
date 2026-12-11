# Bug Fix: 覆盖安装旧状态与插件导入

Status: fixed
Date: 2026-10-27
Related HXA: HXA-302, HXA-244
Affected modules: app, core/storage, extensions/mobile-use, runtime/proot

## Problem

真机覆盖安装后，终端和 Mobile Use 被遗留状态阻挡，普通失败提示无法指向恢复动作；系统 ZIP 选择器也不能交付输入。

## Impact

只清主库无法解除主库外的格式冲突，用户反复重试仍无法进入业务。

## Root cause

PLC110 的覆盖安装保留了主数据库之外的终端控制文件和 Mobile Use 配置。此前应用内清空只处理主库；格式读取异常又被合并成普通失败，提示没有指向重置。现场三个旧控制文件均为空记录，Mobile Use 的字段结构未变；经单次外部转换核实后恢复，不引入历史格式读取或迁移链。

运行环境还存在独立误判：组件字节未变，仅下载 URL／来源说明变化就要求更新。现按 ABI、组件集合、版本、大小、哈希和包清单核验；实际损坏、制品变化仍需要修复／更新。

## Fix and invariants

现在启动统一检测主库及不兼容插件／终端控制状态，确认页列出实际影响项目。读取和取消不清理；确认时再次校验目标内容及运行进程。非空或不可读执行身份须有严格更晚的系统启动证明，原始记录私有保留，不将 UNKNOWN 改成成功。部分失败重新核对剩余项目，不宣称全部完成。共享文档、模型、Linux 环境、账号凭据和有效插件配置保留。

插件导入新增复用现有文件管理器的只读选择入口，与系统选择器共享有界输入捕获和包解析。只使用已有授权来源，不展示 Root／授权／文件变更操作。取消传播，输入变化拒绝，错误区分格式、访问、冲突和存储，不显示原始响应或诊断详情。

## Alternatives considered

不添加历史格式兼容读取链，不在覆盖安装或启动时静默清数据；不为导入申请全盘权限。保留系统选择器并复用已有文件管理器，不另建文件系统。

## Regression verification

- 用空与非空旧状态、主库已清、晚到进程、目标变化及部分失败检查重置，验证安全重试与无关文件保留。
- 用真实 shell 检查回显、退出后新建及 `/workspace`。
- 在内置文件管理器选择合成 ZIP，预览并明确安装，再读取安装后的 SKILL.md 标记；检查取消选择不会导入。
- 系统选择器在交付 URI 前就可能报错。分别检查源 ZIP 是否存在、选择器是否交付 URI，再检查 Helix 解析。

## Follow-up: stable terminal numbering

用户随后报告每次新建都显示“终端 1”。原选择器按当前列表索引命名，新终端置于首位导致重复。改为应用私有的显示编号登记，按真实 session identity 同步持久分配；关闭、结算、列表排序和进程重启不回收编号，容量明确拒绝不分配编号；已受理的终端即使后来停止，也不回收编号。只读回同一身份不会递增，应用进程内多实例共享同步锁；未改 IPC、数据库版本或其他命名配置。当前没有用户自定义终端名称入口。

本次没有删除实际资源边界：最多四个手动 PTY，与 Job 共用六个活跃名额；低内存／温度压力会降低新准入额度。列表未按此裁剪，历史 UNKNOWN 不作为创建数量门禁。新增五项纯主机回归覆盖重复分配、关闭后新建、重启、并发、存储失败及无关设置保留。容量拒绝在原页给出简短提示并保留原连接、选中项和正文，不新建空白页。每个列表项显示正在运行、启动中、关闭中、已停止或待确认状态，历史 UNKNOWN 不用于预先拒绝新建。实际 START 在创建 PTY 和运行记录前由 Runtime 原子准入，环境维护中与容量满分别报告；界面不以旧列表计数替代此判定。初次进入优先选择仍可连接的终端，而非列表首条停止历史；明确选择历史后不暗中切换。新增原页保持、退出后恢复、并发争夺最后名额、初始选择及维护错误分类回归。

## Follow-up: Mobile Use setup navigation

原新会话入口把三个相近操作送到通用插件选择器；缺后端的分支关闭临时选择器后直接打开系统授权，因此返回时只有聊天页。插件管理内嵌设置的保存回调又仅处理非空的返回会话，独立进入保存后没有退出。顶部“返回权限”也没有反映实际来源。

改为唯一手机操作入口和带固定会话参数的专属路由，授权管理和范围设置压在其上，返回只查询事实。后端未就绪时先展示简短说明与去授权／取消，授权后仍由用户明确选用；普通插件保留通用选择器。全局范围设置统一使用导航路由，成功保存返回来源，失败留页；顶部返回使用通用返回文案。保存、授权和返回回调检查来源导航条目，旧页面的重复／晚到点击不能再弹出新页面。草稿保存失败不跳转，旧会话的晚到准备不能导航或选用新会话。快速重复启用、读写、取消与恢复由一个页面操作锁和已有应用服务核验，不引入业务恢复流程或自动启用队列。

回归覆盖提示与取消、权限往返不自动选用、保存范围不启用、插件重新加载、切换会话、并发点击、部分后端、撤权、持久化失败及取消后的真实读回。

## Residual risk

实际破坏性重置与 OEM 系统选择器故障仍未真机验证；共享存储不可访问时仍需合法授权，内置选择器不绕过权限。Skill 快照按既有契约保留。

## Related records

相关契约：[存储编码](../adr/platform/003-storage-encoding.md)、[终端](../adr/runtime/002-terminal-and-jobs.md)、[Skill 安装](../adr/skills/001-authoring-and-installation.md)。

## Follow-up: navigation return contract

本轮统一交互职责，不替换业务服务或引入兼容路由：

- 抽屉属于切换功能区，清掉上一个功能区的详情栈，以会话为稳定首页；功能内跳转仍压入来源页。来源标记由实际导航入口设置，嵌套打开 Models 等页面显示返回键，直接从抽屉进入显示菜单键。
- 顶栏返回继续走系统返回分发器。知识编辑、文件选择／搜索／目录、系统权限的内部文件页先处理自身层级；终端返回仅退出界面，不终止 shell。
- 异步完成绑定原 Nav entry，只消费一次；离开／暂停后失效，不能在回到同一页后重放。保存失败留页，取消不提交；知识引用仍固定目标会话并经过原应用命令校验。
- 抽屉切页与外部打开请求先执行当前页面的离开处理：会话草稿成功落盘才离开，知识编辑复用保存／放弃／继续编辑，Mobile Use 复用原未保存范围确认。外部请求取消后不因旋转重新弹出或导航；它不产生授权。
- Provider 表单及进行中的保存由页面 ViewModel 持有，旋转不重提保存；密钥不写入 SavedState。普通浏览位置、搜索、技能编辑、提醒编辑和终端设置子页恢复必要 UI 状态；文件权限、实际内容和删除意图不作为恢复事实，重新加载服务状态。

保留差异：账号密码表单仍为短生命周期、不持久化；文件选择取消不导入；系统授权返回只刷新真实状态，Mobile Use 仍需明确会话启用；提醒的明确放弃返回不保存或安排任务。未改 Agent、权限、存储版本或应用安装身份。

主机回归覆盖来源失效／一次消费、重复点击、取消／失败后重试、页面替换、文件恢复后的失联来源与破坏性意图排除、Provider 保存去重／失败保留／迟到结果。

## Owner revision: stopped terminals and Mobile Use dialog

手动终端以实际退出证明过滤展示。停止／异步退出关闭当前 viewport 并选取仍运行项；最后一个退出回到新建入口，不自动启动替代 shell。STOPPING 和未确认的 UNKNOWN 不当作已停止。所选停止并关闭不再自动删除 Runtime 控制记录或 Agent 审计，持久编号继续递增。主机回归覆盖最后退出、其他运行项接续、异步退出和未知身份保留。

Owner 随后要求将 Mobile Use 专属页面改为弹窗。当前实现以原会话／来源 entry／request identity 维护授权往返，删除旧会话页路由和 URI builder。全局设置仅保留系统授权主入口及单一折叠高级范围配置，移除重复的后端详情／连接操作及第三步说明；系统授权页的真实 Root／Shizuku／无障碍检查继续使用原实现。被移除 UI 的专属展示映射与过时测试随之删除，权限策略与其失败检查未放宽。

## 弹窗、终端与返回操作的检查方法

- 在会话内打开手机操作弹窗，覆盖缺后端、取消、授权管理顶部及系统返回、横屏重建，检查不会自动启用或授予权限。
- 打开独立设置，检查系统授权入口、折叠的高级配置和保存后返回的来源页。
- 新建真实终端直到容量上限，用 echo 检查每个 shell，再检查新建被拒时保持原页面及登记。
- 逐个 exit，检查选中项切换和最后一个退出后的新建入口；单独检查未确认的旧身份。
- 知识编辑从顶部和系统返回均须确认未保存修改；检查继续编辑、保存返回及跨功能区切换的返回栈。
- 取消系统文件选择器后检查会话草稿，文件管理器返回时检查先退出搜索再回首页。

## Owner revision: four reusable manual windows

用户改为最多四个窗口，显示号复用 1～4，替代上一节持续递增策略。已删除递增编号实现与对应旧行为测试，新增独立窗口槽位登记；当前消费者统一使用槽位，不读取旧编号格式。窗口号不参与 PTY 或进程寻址。

PLC110 旧窗口 1～3 的宿主身份仍在，但三份对应 PTY journal 均不存在；旧实现将缺失记录映射为 UNKNOWN 并要求退出证明才能移除，形成不可用且无法关闭的入口。新列表只呈现可恢复的实际窗口，缺失记录不再占展示槽位；内部原身份与未知执行结果保留，未删除记录或猜测 PID 杀进程。已存在的正常 shell 优先保留和重连。关闭仍存活窗口需停止其准确身份，停止中不提前释放物理容量；未连接窗口退出展示不等于宣称底层命令成功或终止。

新增槽位重启／重排稳定、释放复用、四槽拒绝不改登记、并发包装器一致、未知记录排除与启动／停止占位回归；现有原子容量、取消、进程身份和已退出展示测试继续保留。

### 覆盖安装中断的检查方法

安装前记录应用、PRoot 宿主和两个 shell 的 PID、父进程及内核启动时间；同签名覆盖安装后比较这些身份。另用普通离开页面再返回作为保留 shell 的对照。

## Proven-ended manual state reclamation

Owner approved implementation and host validation, not deletion of existing phone data. New reclamation waits for exact exit proof and all attached views, including read-only observers. A durable short retry bridges host settlement and Runtime removal; successful cleanup removes the pending entry. Metadata quarantines are deterministic and recoverable after interruption. Native fd-relative operations do not traverse guest links; partial failure preserves the original proof and can retry. The same C implementation runs in host fixtures and the private Android Runtime. No new execution domain or migration chain.

Triggers are manual-terminal entry/refresh and detachment of ended windows. Reclaim matching manual owner/journal/temporary directories; preserve workspace files, shell history, runtime/model installations, credentials and Agent results. UNKNOWN without independent exit proof remains retained privately.

### Agent path audit — separate from manual windows

Agent `bash`/Linux execution uses `LinuxJobExecution`, `ProotJobRunner` and detached Job services, not the manual PTY window registry. Physical job capacity is released in the executor's cleanup `finally`; releasing a service reservation or retaining historical results does not masquerade as physical exit. `ProotJobStore.reconcile` removes collected payloads while keeping metadata and detached ownership. Its existing retention policy keeps reconciled tombstones for seven days and expires uncollected payloads after thirty days; results needed by read/wait/audit must not be treated as manual-window scratch data.

A bounded local probe reproduced a separate admission limitation: 128 expired unreconciled markers, with zero active jobs, still reject a fresh journal entry. `prune` skips already-expired markers and `pruneAndBudgetAvailable` counts all metadata toward its 128-entry budget. A second probe verifies physical completion releases the independent execution slot. These are host fixtures, not real model or device runs. That probe describes the pre-fix baseline. The subsequent host-only implementation separates outstanding results from short-lived receipts, removes expired identity markers after the bounded retention window, and preserves active/unknown jobs and unread results. Physical limits remain unchanged. Launch scratch is reclaimed only after confirmed completion; collection and expiry commit only after payload deletion succeeds. Output descriptor acquisition is serialized with collection. Host-persisted execution results and audit are untouched. No existing device records were changed.

For the JNI entry, inspect the Advanced ARM64 R8 APK for the exact native class/method descriptor and matching exported ELF symbol. Exercise the same bounded fd-relative C implementation on the host and Android.

### Agent journal lifecycle

Coverage includes 128 expired markers, retained recent receipts, unread-result backpressure, active/unknown preservation, cancellation/failure/timeout scratch, restart retention, open output descriptors, lost-ACK retry, cleanup failure/retry and concurrent journal access.

Capacity release still uses the original executor exit boundary; no physical limit was raised. Historical receipts no longer consume outstanding-result admission, while host-persisted results/audit remain untouched. Known-ended launch scratch is reclaimed after exit or on a later eligible sweep; unknown outcomes remain retained. Tests model interruption and restart in isolated host fixtures; they do not prove Android process-death, OEM behavior or real-device reclamation. No phone/emulator operation, real Agent execution, existing-data deletion, commit, push or release was performed for this fix. The earlier manual-window device results do not validate the new manual or Agent reclamation implementation.

### Runtime and manual-window regression methods

After filling the journal with expired markers, run a real command. Check unread archives, open descriptors after ACK, exact and failed acknowledgements, cancellation before input and during execution, ownership release and orphan identity safety. On the manual-window page, check four live PTYs, capacity rejection without a new identity, natural exit and slot reuse, close/reopen and workspace preservation.

Device validation found one additional production defect: capacity rejection left an 8-byte empty owner control file. Reclamation now compares/removes only the empty current-format header and resumes an interrupted empty-header quarantine. A host regression preserves a nonempty active identity while testing repeated and interrupted empty-header removal. Workspaces, history and results remain outside this cleanup scope.

Use ordinary UI for the package-update exit proof. Instrumentation teardown can force-stop the Runtime and mask the package-update reason. Compare `.pty`, `.owner` and per-terminal temporary directories before and after exit, preserving unrelated identities.

### Cross-feature fixture design

Use the accepted 330dp/86% drawer dimensions and identify validation packages by flavor. Wait for Mobile Use settings to load and exercise the collapsed advanced section and BackHandler. Drive system-picker cancellation outside Espresso. Save a synthetic application scope before the missing-backend journey. Give artifact cases independent identities and a verified settled result; wait for data readiness and scroll the actual lazy lists.

Use loopback Provider responses for model selection and connection failure, isolated SAF documents for file return paths, and MediaStore for external edits and recovery. Open the real chooser to check cancellation. For voice, exercise synthetic PCM/ASR transport, consent, download and permission denial.

Preview and install synthetic ZIP and loopback-only MCP JSON through the normal importer. Check that a standalone Skill starts disabled, its marker can be read back, and malformed JSON is reported. Edit a synthetic Markdown note, confirm unsaved return, save and read it back, then add and remove a reference without sending. Open and cancel Mobile Use and check that the draft survives.

## Internal format baseline and replacement installation

The owner requested necessary App-owned format versions remain 1 and redundant versions be removed. Subscription request envelopes (previously 1–5), encrypted subscription credential payloads (previously written as 3 and accepting 1–3), pending MCP OAuth attempts (2), and redacted prompt audit payloads (3) no longer carry a version field. Single-package request/credential/attempt readers validate their actual current structure and reject replaced formats instead of maintaining numbered branches. Pure request-budget and context-compaction diagnostic payloads also drop redundant version fields. Product versionName remains 0.0.8, versionCode and database baselines remain 1. External protocols, dependency releases, content revisions and rejection-test samples are not renumbered. The obsolete database comment describing an additive version-2 migration was corrected; no database shape or migration was added.

Retained version-1 boundaries have specific consumers: Room requires database versions; PRoot/QuickJS/CLI IPC checks independently decoded component messages; terminal ownership, execution/job journals and grant/config stores reject incompatible safety-relevant persistent records; retained model output and session exports have independent read/verification consumers; plugin manifests and native tool descriptors participate in the extension/discovery contracts. Diagnostic bundle exports retain their explicit external file format. No replacement schema number or compatibility alias was added to the versionless payloads.

The audit was expanded to all production source sets (`main`, `consumer`, `developer`), packaged assets/resources, native sources and build/asset generators, not just numeric values greater than 1. Marker searches included version/schema/protocol/format/magic, JSON/properties keys, binary reads/writes and versioned filenames/namespaces. Test-only invalid versions, historical reports, generated build copies and dependency versions were separated from live contracts. The following is the coverage/disposition checklist, not a claim that every feature was device-tested:

| Production area / current source | Disposition and reason |
|---|---|
| App/build configuration and generated manifests: `app/build.gradle.kts`, `settings.gradle.kts` | Keep owner-assigned product 0.0.8 and Android-required code 1. Channel/validation suffixes are package identities, not format versions. No release operation. |
| Core storage: `HelixDatabase`, `ReminderStore`, `ScheduledAgentStore`, exported Room schema resources | Keep all three DB baselines at 1: Room consumes schema version and identity. No migration readers or schema bump introduced. |
| Model/domain, Turn/session state: `SessionInputValidation`, `TurnRuntimeRecordRepository`, `SessionRunControlRepository`, `ExecutionTarget`, `ToolExecutionEnvelope` | Keep current format/config/protocol 1 for durable admitted-input and recovery/dispatch contracts. Generic value types still represent external descriptors; actual content revisions/sequences/generations are not release versions. |
| Permissions/identity: `UserScopeCodec`, `SessionPermissionConfig`, `SessionPermissionEditService`, `SessionPermissionAuditPayload`, `MobileUseGrantStore`, `MobileUseScreenConsent` | Keep current 1/`v1` discriminators. Their decoders distinguish persisted scope/approval/consent forms; malformed data must not become a grant. No new version branches. |
| Runtime IPC and output: `JsProtocol`, `ProotRuntimeProtocol`, `ProotLogWire`, `CliRuntimeProtocol`, `CliModelEventCodec`, `CliModelProgressCodec` | Keep 1 at independently decoded private-process/wire and retained-output boundaries. Subscription request-body numbering is removed because one exact current body schema sits inside that IPC. |
| Runtime/PTY/Agent journals: `RuntimeManifestCodec`, `RuntimeLockCodec`, `CliRuntimeLockCodec`, `PtySessionRecordCodec`, `ExecutionOwnershipStore`, `ProotJobRecord`, `ProotJobBindingStore`, `DetachedJobStore`, `DetachedJobObservationStore`, `SubscriptionJobBindingStore` | Keep 1 for durable runtime identity/admission/result ownership, installation activation and recovery. Binary PTY record writer/reader both use 1. Their PID/start/generation identities and outcome facts remain truthful. No terminal-capacity or collection semantics changed. |
| Native/JNI and bundled components: `proot_native.c`, `proot_pty.c`, `proot_state_files.c`, `workspace_identity.c`, `helix_model.cpp`, runtime asset locks/builders | No hidden Helix format increment found. JNI/OS constants, inode generation, ELF/TAR formats and upstream RootFS/CLI/model versions are not Helix release counters. Asset lock formats stay 1; upstream pinned versions/hashes remain unchanged. |
| Knowledge/memory/plans: `KnowledgeDocumentCodec`, `MarkdownMemoryStore`, `PlanRepository`, document snapshots | Keep shared document `format=1` as the discriminator for independently edited/imported Markdown metadata. Memory bodies do not gain a version field. Plan approvals/content revisions and immutable document hashes remain real content identities, not reset to 1. |
| Files/workspace: `SafGrantStore`, `AllFilesRootsStore`, `ManualTransferJournal`, `FileLibraryCodec` | Keep current format 1 for persisted grant/root and write-ahead recovery decoding; FileLibrary's current navigation-metadata codec rejects unsupported records before overwriting favorites. Canonical path/size/duplicate checks remain. No new or renamed preference namespace or automatic reset. |
| Browser: `BrowserSnapshotScript`, `BrowserActionScript`, `SnapshotToken` | Keep script/token 1: Kotlin, untrusted-page JS and snapshot/action readers check the actual boundary identity. Android/WebView package versions and browser content changes are external/runtime facts. |
| Extensions/Skills/plugins/connectors: bundled `plugin.json`, `PluginManifest`, `InstalledPlugin`, `SignedConnectorIndex`, `HelixUserGuide` | Built-in plugin versions and installed-record format stay 1. Signed index `/v1` and external Agent Plugins schema IDs remain valid interface discriminators. External imported plugin versions are not normalized. Remove unused formatVersion from the derived help manifest; its content revision remains a hash. |
| Tools across files/android/browser/root/device/framework, code/memory/plan/plugin tools | Keep native descriptor ToolVersion 1: registry identity, discovery, binding and authorization consume it. Short aliases keep the same contracts. Imported MCP/A2A/extension tool metadata is not rewritten as an App release version. |
| Provider/network/account/voice: API/OpenAI/Anthropic/MCP/A2A adapters, account/session and speech settings | External protocol dates, JSON-RPC 2.0, A2A 1.0, HTTP versions and OAuth endpoint paths are unchanged. Existing cryptographic key aliases, notification channel IDs, preference keys and hash-domain prefixes containing `v1` are stable identities, not independently incrementing versions; renaming them would detach valid state or keys. No version-only key renaming. |
| OAuth and admitted snapshots: `OAuthCredentialCodec`, `OAuthClientRegistrations`, `ExpertProfileSnapshotCodec`, `GoalDetachedBudget` | Keep current 1 where the persisted decoder guards bound issuer/client/generation, frozen admitted configuration or transferred execution-budget facts. These have no multi-version fallback. Remove numbered branches only from the subscription vault and pending attempt body identified above; never clear credentials to pass a test. |
| Exports/diagnostics/audit: `SessionExportFormat`, `DiagnosticBundlePreview`, `PromptSnapshotRecord`, `RequestBudgetDiagnostics`, `ContextCompactionRound`, `SessionFork` | Keep externally consumed export/bundle schema 1. Remove redundant versions from prompt/budget/compaction diagnostics and the write-only fork-origin audit; historical audit bytes remain unchanged. |

Remove write-only help/fork fields. Current prefixed identities remain fixed at 1; no alternative marker replaces a removed field.

The `Cli*` names belong to the existing Advanced subscription service boundary, not a command-line executable invocation. `SubscriptionProvider` calls `CliModelJobClient`, the non-exported `CliRuntimeService` decodes the request, and subscription adapters use HTTP transports. Its private encrypted credential vault is still used by those login/controllers and adapters. The module was not deleted or renamed during this format correction.

| State carried over by installation | Current treatment |
|---|---|
| Subscription request | One structural schema always includes providerId, images and per-message images; replayOwner is optional and validated for its provider. Any old numbered schema, including implicit-Codex 1, is rejected, not guessed or replayed. App/client and service are packaged in the same APK. Interrupted jobs retain the existing terminal/recovery/result contracts; installation is not uninterrupted model execution. |
| Subscription credential | Current fields require the existing login revision. Old numbered blobs and revisionless payloads fail closed as CREDENTIAL_ERROR; the existing UI asks the user to sign in again. Reading does not rewrite, remove or regenerate login identity. A valid current blob reopens normally. AES/Keystore ownership and key alias are unchanged. No real credential was read, transformed or deleted. |
| Pending MCP OAuth | Current attempts retain issuer/resource/PKCE binding and require the exact metadata fields. Old numbered and inline-codeVerifier attempts are rejected. A callback cannot exchange tokens from an unreadable attempt; the existing concise failure directs the user to retry plugin login. Stored credentials and unrelated attempts are not reset by this change. |
| Prompt snapshot | New redacted audit payloads have no version field. Historical audit bytes are not rewritten and are not used as a live request or startup migration. No prompt body is added to storage. |

Exercise request/provider/image/replay codecs, credential ownership and revision, issuer binding and prompt snapshots. Check that rejected versioned or revisionless credentials remain unchanged, late refresh after logout cannot resurrect another login, and current credentials reopen.

In an independent package, seed old request-1, OAuth-2, audit-3 and a content sentinel in its private fixture directory before replacing the application with `adb install -r`.

Final correction found during the full-scope review: `McpOAuthAttemptStore.cleanupExpired` previously treated unreadable records as expired. It now removes only records it can parse and positively establish as expired; replaced/corrupt attempt metadata and its verifier remain untouched. This does not accept an old schema or allow its token exchange. A new host fixture verifies unchanged bytes and verifier aliases for both an old numbered attempt and malformed JSON, alongside the retained normal expiry/one-time consumption tests.

Read the seeded request and OAuth attempt through the original production readers before replacement. After replacement, check that old live bodies are rejected while the original files and sentinel remain unchanged. Exercise provider-local fixture jobs and acknowledge only their own results.

An old Advanced subscription-vault blob requires signing in again, and an unfinished MCP authorization requires restarting the authorization. Helix account login and stored MCP credentials use separate stores.

## PLC110 one-time credential conversion

The device-local helper checked the old-v3 structure, original login revision and existing Keystore key. Running in the target UID with the existing debug signer, it retained private encrypted backups, removed only the redundant version field, re-encrypted with the unchanged AES-GCM envelope and atomically replaced each file. It compared remaining plaintext fields in device memory and checked local readability through the production vault. It did not export tokens, contact a service, replace a key or add an App compatibility reader.

## Task-scoped interruption notices (2026-10-28)

Owner requested short, accurate interruption feedback below the original failing message, without warning on every later message. Source review found three causes: an unbound `RECOVERY_NOTICE` appended to the session timeline, inspection-admission refusal setting a persistent session banner, and model context directing subsequent requests to report old uncertainty and stop. Original/inspection settlement could also generate separate notices after restart.

- Lifecycle closure remains per attempt; notification ownership resolves to the original task in the same session. The transaction writes one `TURN_INTERRUPTION_NOTICE` under a stable original-task identity. Lookup includes retained/superseded rows so editing history cannot break deduplication. No message or execution audit is deleted; no old-format reader or migration is added.
- Stored notices contain a presentation-neutral category, not a localized UI string. Projection rechecks current original-task facts: user stop/pause and inspection children do not receive warnings; known interruption, unresolved operation results and unavailable inspection stay distinct. Existing interrupted tasks are projected from their current facts without parsing old warning text. Input-recovery notices use their own kind.
- A notice attaches once to the original task's last visible assistant reply, or original question when no reply exists. Loading a different page cannot attach it to a later task. A detail action opens that original task's read-only result dialog, including review-pending results; it cannot collect or replay execution. Related recovery controls remain available without duplicating their generic reason.
- Recovery refusal no longer sets the session banner. Model context retains bounded old execution facts and prohibits replay of those calls, while explicitly allowing unrelated new requests under ordinary permissions and avoiding repeated warnings.

Projection and notification-ownership tests check attachment to the original task, deduplication and the recovery panel.
