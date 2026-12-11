# runtime/ 的 SHA-256 调用与消费清单

审查基线为 `6a63a7f84` 的工作树。最容易混淆的三种输入是原始 RootFS tar、描述它的 lock JSON、执行时实际打开的文件。**构建时两次核对 tar 内容；已准备好的环境启动时会重新计算 lock 的文档指纹；若随包提供媒体，普通 Job 和手动 PTY 启动还会逐个读媒体程序和库计算摘要。** 这三类检查的成本、比较对象和失效后果各不相同。

下文的“可达”指从当前生产入口可沿源码到达，频率按调用条件描述。测试名说明仓库中有对应断言。历史设备观察单列在末节。行号以仓库根为基准，Kotlin 用唯一文件名和行号定位，可用 `git ls-files '*/文件名.kt'` 展开路径。`proot-core`、`proot-ipc`、`proot-client`、`proot-app` 分别包含安装与归档、协议、宿主客户端和服务端。CLI 两个模块同理。渠道接线见 `app/build.gradle.kts:130,177,194–203`，QuickJS 为共同依赖，本文所述 PRoot、订阅 CLI 和终端渲染器接在 Developer。

## 构建和自带包

| 文件、行与符号 | 输入 → 消费者、可达条件 | 必要性与删除后果 |
|---|---|---|
| `runtime/proot-app/src/main/assets/runtime/runtime-lock.json:11,30,49,68,87` 组件 `sha256`；`scripts/build-proot-assets.sh:40,96,104,118–130,344,361–373,390,427` | PRoot 与 loader 对应同一上游 deb，另有两个库的 deb 和原始 RootFS tar。`sha256_of`、`fetch_locked` 以及 `scripts/ci/fetch_locked_asset.py:13–36` 对照预期长度和摘要，缓存按摘要寻址并复核内容。构建脚本还固定 Alpine 镜像 digest；显式生成锁时写入新 tar 摘要；gzip 摘要只输出到日志。 | 上游字节固定与可复现输入。去掉比较会放过等长的错误包；删除 gzip 日志只损失追溯。deb 指纹不能拿来与拆出的单个 loader 比较。 |
| `runtime/proot-app/build.gradle.kts:27,45,82–89` `prepareRootfsPayload`；`scripts/prepare-rootfs-payload.py:35–52` | 压缩时累计输入 tar 的 SHA-256 和长度，再解码生成的 XZ 并对照同一 tar 锁值；`preBuild` 依赖该任务，Gradle 输入未变时可复用输出。 | 前一道发现错误源，后一道发现编码产物读回不一致。删除任一道都会失去该阶段的独立证据。设备端消费打包好的 XZ。 |
| `runtime/proot-app/build.gradle.kts:12,23` `prepareFfmpeg`；`scripts/prepare-ffmpeg-proot.py:13,24–31,44,53,90` | 固定候选归档摘要 → 校验归档、文件记录、最终部署程序/库的大小和摘要，输出归档身份及随包清单。 | 限定可进包的具体候选和成员。删除外层会丢失独立的候选锚点；删除内层会丢失成员或映射核验。设备端另有逐文件消费。 |
| `runtime/proot-app/build.gradle.kts:62–79` `prepareAlpineTools`；`runtime/proot-app/vendor/alpine/inputs.lock.json:7,25,48,71` 包，`:12,30,53,76` notice，`:17,35,40,58,63,81` 成员；`scripts/prepare-alpine-tools.py:13,23,24,34` `verify` | 构建读取 vendored APK 包、声明文本、选定的提取成员；分别与锁比较。 | 包、声明、部署文件分别可追溯。删除某层比较，会允许该层输入与列明版本脱节。 |
| `build.gradle.kts:710–739` `verifyPackagedRuntimeElf` / `assetGate`；`AssetGateMain.kt:30–55,99–105,156–166,210` `checkPackagedRuntime` / `scanOne` / `sha256Hex`；`scripts/build-proot-assets.sh:278` | 显式 `--expect-sha256 <值> <文件>` 才会读取该文件全体字节并比较。常规 `--packaged-runtime` 从 lock 取 ABI，以空摘要表检查 ELF；资产脚本的常规 `assetGate` 调用也只传对齐、机器类型和路径。 | 可选宿主校验门。删除会破坏带预期摘要的调用；不能把常规 ELF 扫描计为一次 SHA-256 校验。 |
| `runtime/terminal-renderer/build.gradle.kts:29–47,114–115,146,149–151` `PrepareTerminal.prepare` | 源码 JAR 与原生制品分别取固定预期值，读整个制品比较后才解包并应用源码补丁；由 `preBuild` 接入。`src/main/assets/terminal-licenses/NOTICE.txt:6` 描述该步骤。 | 防止未审查的上游内容进入生成目录；删除后补丁锚点检查只能约束局部文本。手机打开终端不执行 Gradle。 |
| `CliRuntimeLock.kt:16`、`CliRuntimeLockCodec.kt:26–27,75,83–86,103,112`、`runtime/cli-app/src/main/assets/cli/cli-runtime-lock.json:1` | 每个 artifact 的摘要必须是 64 位小写 hex，参与规范编码；`sha256(lock)` 计算整个规范 JSON 的 UTF-8 指纹。`CliEmbeddedBaseline.kt:17,19,34` 读 APK 资产，状态字段 `lockSha256` 经 `CliRuntimeServiceBinder.kt:97` 返回；`CliRuntimeStatus.kt:12,18,23,30,37` 解码并检查格式。 | CLI 状态协议与版本追溯。移除字段会使严格解码失败；这里没有逐项打开 node 或各 CLI 上游包再哈希，也未见客户端把状态字段与独立 artifact 字节比较。 |

## PRoot 安装、启动、维护

| 文件、行与符号 | 输入 → 消费者、可达条件 | 必要性与删除后果 |
|---|---|---|
| `RuntimeLock.kt:38,62,118`、`JsonSchemaSupport.kt:23,157–164`、`RuntimeLockCodec.kt:58,79–83,147,166,214,237,262–265` | 组件与源补丁摘要解析时验格式，编码时原样写入。`sha256Hex → digestHex` 对规范编码的字节计算完整 lock 指纹。`sameInstalledArtifacts` 比较安装相关组件字段（含组件摘要），忽略 URL、来源和许可证差异。 | 前者支持文档身份，后者决定已安装内容是否需要更新。混用会把仅来源变动当成制品变动；删除组件摘要比较会漏掉同版本、同大小的换包。补丁摘要有模式与编码消费者，其存在不代表设备执行补丁。 |
| `ProotRuntimeInstaller.kt:32–46,53,72,82–91` `prepareForUse`；`RuntimePreparation.kt:9–35`；`RootFsInstaller.kt:94,117–130,175–188` | 首次执行遇 `NOT_PREPARED` 才安装，解码 tar、提取、放置二进制、检查结构、写安装清单并激活。`writeManifest` 对请求 lock 求指纹。`RootFsCompression.kt:32` 检查编码流结尾；`TarStream.kt:357` 检查 tar 头校验和。 | 清单标识此次安装声明的输入；移除会破坏后续读取与握手。当前提取链上没有对全 tar 或完整已展开目录再算 SHA-256。XZ 校验、tar 头校验和与该指纹覆盖的字节不同。 |
| `RuntimeInstallManifest.kt:18,24`、`RuntimeManifestCodec.kt:43,59,111–120,160`、`RuntimeInstallation.kt:93,114–122,172,177–192` | 读激活目录的 `manifest.json` 时，解析器比较 `lockSha256` 与重编码 lock；构造对象又检查同一等式。随后比制品身份、必需路径及已存 smoke 状态。普通 Job `ProotJobRunner.kt:418` 与 PTY `ProotTerminalLaunch.kt:28` 都走此检查；已准备直接复用，损坏或需更新抛出维护状态。 | 解析检查拒绝失配文档；构造器也保护直接构造和 `copy`。单删一处在解析路径可能被另一处兜住，双删会使不自洽清单可用。自洽校验本身不能证明磁盘上每个文件未变。 |
| `ProotRepairActivity.kt:77,99,129–171,183` `loadPage` / `perform`；`RuntimeInstallation.kt:30–43,48–87`；`InstallSmoke.kt:12–35,90,119` | 手动 PREPARE、UPDATE、REPAIR 重装，RESET 清理后重装；CHECK 对已有安装做显式结构和 ELF 诊断并写 smoke；RECOVER 核实候选并恢复激活记录；ROLLBACK 切换已存指针，REMOVE 删除。入口会重查预期状态。 | 安装/清单路径会间接计算上述 lock 指纹。CHECK 的完整 ELF 扫描不等于对每个 ELF 计算 SHA。把维护逻辑等同日常启动会高估启动工作，并误以为损坏安装会自动重放。 |
| `ProotHandshakeManifest.kt:23–38`、`ProotRuntimeService.kt:27`、`RuntimeTargetDescriptor.kt:29,37,64,83,92,102`、`ProotRuntimeSupervisor.kt:169–190`、`ProotHandshakeClient.kt:106,121` | 握手时服务从 APK 重新解析 lock 并计算指纹；客户端验证已准备安装，把持久清单的 `lockSha256` 作为预期，与描述符比较，非空且不同则拒绝。描述符本身另有 `RuntimeTargetDescriptor.kt:114–118` 的整文档 `sha256Hex`，全仓只发现 `RuntimeTargetDescriptorCodecTest.kt:42,45` 调用。 | 前者绑定服务声明与安装，删除比较会漏报身份不一致；后者移除影响测试/API，未找到它参与生产握手的依据。 |
| `ProotLegalPage.kt:40–58,91`、`ProotLegalContent.kt:60–70,74–85,112–120,134` | 打开许可页时计算并展示完整 lock 指纹；组件行展示资产锁中摘要前 16 位。`proot-app/src/main/res/values/strings.xml:50`、`values-en/strings.xml:47`、`values-zh-rCN/strings.xml:47` 为展示文本。`RuntimeInstallQueries.kt:18–22` 与 `ProotLegalContent.kt:154–161` 的 `updateStateFor` 是另外一组按完整指纹分类的辅助 API，调用见 `ProotUpdateLifecycleDeviceTest.kt:193`、`ProotLegalContentTest.kt:186,193,207`。 | 展示用于人工追溯，去除丢失诊断信息；只发现测试使用后一组辅助 API。生产维护按钮依 `RuntimeInstallation.state`，见 `ProotRepairScreen.kt:93–114`。 |
| `ProotJobRunner.kt:512,1056–1076,1082–1092` `executableLoader` / `sha256OfFile`；`ProotTerminalLaunch.kt:28–31` | 比较 APK native 目录的 loader 与活动安装 `bin/loader` 的实际字节。Job 缓存命中（文件仍在且安装规范路径的 `hashCode` 相同）跳过重读；首次或失配重新流读。手动 PTY 每次创建启动配置均读两个文件。`PtyNativeJourney.kt:232–233` 是 debug 探针。 | 一致性契约：删除会允许执行副本与安装副本分歧。缓存键只代表路径，不能发现原地等路径改写。路径的 `hashCode` 本身不属于 SHA-256。 |
| `ProotGuestMedia.kt:28,34–37,59–70,73–101` `prepare → verify → hash`；`ProotJobRunner.kt:433`、`ProotTerminalLaunch.kt:34` | 有 `libhelix_ffmpeg.so` 时读取打包 `candidate.json`，比对成员集合、每项长度、每项实际 native 文件的 SHA；程序名映射到 `.so`。缺少入口文件则返回媒体不可用。只要进入这条准备分支，即使命令没有调用 FFmpeg，也会读全套文件，未见进程缓存。 | 属于包内已部署文件复验。删除后构建验证仍在，设备不能在此处发现部署映射错或等长文件变化。这是日常启动中的整文件 I/O，不能归入手动修复；其耗时需另行实测。 |
| `AndroidTerminalCommands.kt:18,34–43,69–81` `resolve/rish/extractLoader` | 可选 Shizuku 管理器存在时，系统 `hasSigningCertificate(...CERT_INPUT_SHA256)` 对官方签名锚点核验；通过后从其 APK 取 dex，SHA-256 作 `rish-<digest>.dex` 名，再原子发布只读文件。 | 前者承担外部软件身份判断；删除会信任同包名的不同签名。后者用于区分内容版本；删除要另行处理更换版本和并发命名。文件名摘要不提供独立发布者认证。 |
| `ProotRuntimeProbe.kt:62–76`、`ProotLocalStateCheck.kt:23`；`ProotCallerVerifier.kt:25–45,72–75`、`ProotRuntimeService.kt:28`、`ProotTerminalEndpoint.kt:28`、`ProotDetachedJobService.kt:117`；`CliRuntimeSupervisor.kt:172,203–206,234`、`CliCallerVerifier.kt:12–22,46–49`、`CliRuntimeService.kt:144` | 宿主绑定前取当前签名证书字节 → 摘要集合，要求自身非空且与目标有交集；服务端按调用 UID、包名和签名摘要检查来者。当前产品服务随宿主打包，常规比较两侧可为同一包。 | 防止元数据、调用者归属异常时继续。删除会减少一层显式拒绝条件；同 UID、非导出等 Android 边界另行生效，散列本身不隔离同 UID。 |

## PRoot 作业、文件与恢复

| 文件、行与符号 | 输入 → 消费者、可达条件 | 必要性与删除后果 |
|---|---|---|
| `JobArchive.kt:41` `JobManifestEntry.sha256`；`JobManifestCodec.kt:41,94–113`；`JobZipWriter.kt:44,60,77–81,92,106–107`；`ZipJobExtractor.kt:41,71,94,110–112,124,132–135` | 逐文件记录路径/摘要/大小；写 ZIP 边拷贝边算，关闭时比较实际列表与声明；提取时独立计算成员摘要并核对清单。另外对收到的 manifest 文本 UTF-8 算摘要（包括空成员列表路径）。 | 文件摘要防同路径、同大小内容替换，manifest 摘要绑定整个交付。删写侧会漏掉生成期间变化，删读侧会信任未经接收端复核的 ZIP。清单散列的输入不含 ZIP 压缩字节。 |
| `ProotJobWire.kt:40,166,218,258`、`ProotJobRunner.kt:292,303,319,400`、`ProotJobRecord.kt:60,81,149,214,271,335` | 宿主 `LinuxJobExecution.kt:183`、`McpStdioJobBridge.kt:102` 写入 `inputManifestSha256`；服务持久化、检查重复提交/执行身份，并把解包返回的实际 manifest 摘要与 spec 比较。 | 去掉实际比较会让传入档案与承诺脱节；去掉重复提交绑定会混同同一标识下的不同输入。新的用户请求仍依独立执行身份区分。 |
| `DetachedJobBinding.kt:13,21,25,41`、`DetachedJobStore.kt:35,90,114–154`、`ProotDetachedJobService.kt:149–169`、`DetachedJobClient.kt:139` | 后台作业绑定包含 session、turn、tool call、job、execution 和输入清单摘要。另算 `requestHash(spec)`，带长度编码的命令、环境、工作区/脚本、限制、输入清单等，持久化并在重复准入时连同 binding 比较。 | 同一清单也可能有不同命令或执行限制。删请求指纹会接受不等价重投，删 binding 比较会丢失原调用归属。 |
| `ProotJobClient.kt:183,189`、`ProotLogConnections.kt:13–30`、`ProotLogClient.kt:14–24`、`ProotLogWire.kt:57`、`ProotJobRunner.kt:103–107` | 日志 Binder 缓存以 job 和输入摘要配对，日志请求携带该摘要，服务与记录再比。宿主日志与展示见 `CommandLogReader.kt:19`、`ProotLogTool.kt:246`、`CommandResultDetailScreen.kt:294`。 | 去掉配对可能读到其他执行的日志；只去掉详情字段影响追溯。日志内容本身没有在这些点计算 SHA。 |
| `ProotJobWire.kt:53,66–68,178,228,266`、`ProotJobRunner.kt:427`、`ScriptBundleTree.kt:11–18,42–49` `copyVerified` | 带脚本目录的作业携带 `scriptSnapshotHash`；按定义顺序将成员名长度、名称、字节长度、内容送入摘要，在复制出的脚本用于执行前与预期快照比对。`DetachedJobStore.kt:139` 附近也把该值纳入请求身份。 | 把执行材料绑定到已选快照。删除比较会允许选择后变更的脚本进入执行；目录路径相同不能证明内容相同。 |
| `LiveJobWorkspace.kt:49,58–74,77` `observe/observeAvailable`、`ProotLiveWorkspace.kt:40`；`ProotOutputArchive.kt:20,35,41–45`、`ProotJobRunner.kt:746,760,795,830,1006–1009` | 直接工作区按请求观察可交付文件，流读形成 `JobManifestEntry`，超时/缺失可单独导致产物不可用；目录 witness 另有身份语义。归档路径用 `sha256OfFile` 对收集文件制表，再经 ZIP writer 对实际写入重算。终态记录存最终 manifest 文本摘要。 | 去掉观察摘要会失去后续读文件时的内容版本；去掉输出清单摘要会使独立取回的归档无法和该次终态关联。`ProotLiveArtifacts.kt:67–80,127,178`、`ProotArtifactReferences.kt:28`、`ProotEvidenceContent.kt:39`、`ProotProducedFiles.kt:69,153` 分别登记、展示或重读核对该版本。 |
| `ProotJobRecord.kt:68,88–92,119,133–138,149–167,263–271,296–300,335–350` `outputManifestSha256/terminalCommit`；`ProotResultArchiveStore.kt:18`、`ProotResultClient.kt:17,48–53`、`ProotJobStore.kt:118` | 输出摘要可用性决定能否取档；接收侧 `LinuxJobExecution.kt:322–357`、`McpStdioJobBridge.kt:159–162`、`ProotResultStore.kt:35–43` 比实际解出的清单。`terminalCommit` 另外对规范终态正文求 SHA，编解码重算，ACK 及记录回收要对上同一终态；见 `ProotJobRunner.kt:837–843`、`ProotResultCommitter.kt:33–40`、`DetachedJobCollection.kt:59,86,135–143`。 | 输入摘要回答原请求、输出摘要回答原产物、commit 回答原终态。去除对应比较可能把别次结果恢复、确认或回收；缺失或过期证据不能凭摘要重建输出。 |

## CLI 订阅、登录和重放

| 文件、行与符号 | 输入 → 消费者、可达条件 | 必要性与删除后果 |
|---|---|---|
| `AntigravityOAuth.kt:32,51` `attempt`、`ClaudeOAuth.kt:45,52` 和 `CodexOAuth.kt:52,59` `createAttempt`；`CodexDeviceOAuth.kt:87–96,166` `decodePoll` | 浏览器登录为一次性 verifier 生成 Base64URL(SHA-256(verifier)) 的 S256 challenge，入口 `AntigravityLoginActivity.kt:102`、`ClaudeLoginActivity.kt:85`、`CodexLoginActivity.kt:43,143`。Codex 设备码入口 `CodexLoginActivity.kt:44,107` 在成功轮询时重算返回 verifier 的 challenge，用 `MessageDigest.isEqual` 比较。 | PKCE 协议绑定。删生成会使授权或交换失去约定参数；删设备码比较会接受内部不一致的回应。触发条件是登录流程，普通推理不重复创建 challenge。 |
| `CliModelJobClient.kt:65,75`、`CliModelJobWire.kt:23,33,54,101–104` `cliPayloadSha256`；`CliRuntimeServiceBinder.kt:175–186`、`CodexPayloadJob.kt:166–182,396–399` | 序列化模型请求（含选定 provider 等）→ 客户端摘要、Binder、服务端去重；新请求还重算实际 payload 并与声明比较，再持久化 pending。`CliJobIdentity.kt:10` 比对 job 与提供的请求身份，`CliModelJobAwaiter.kt:45,80` 防轮询或恢复串单。 | 删除服务端内容检查会信任调用方声明，删身份比较会将不同请求的状态拼接起来。相同内容不会自行产生相同 job ID。 |
| `CodexPayloadJob.kt:64–73,78–89,270,290,318,355–368` `writeEvents/openVerifiedOutput/acknowledgeResult`；`CliModelEventStream.kt:27–37`、`CliModelJobWire.kt:77` | 对实际写入的事件编码流算输出 SHA；服务交付前读存档复算，宿主从 PFD 解码并独立复算，再验证事件终止条件。ACK 使用 `request:output` 配对，生成于 `CliModelJobClient.kt:115`。 | 分别覆盖持久化内容、跨进程接收和回收对象。删其中一个检查会失去该边界证据；仅有 SUCCEEDED 记录不能证明宿主收到对应输出。 |
| `CliModelJobRecord.kt:26–48,63–86`、`CodexPayloadJob.kt:98–107`、`CodexEvidenceExpiry.kt:19`、`CliResultAckQueue.kt:11,38,52` | 请求摘要必有；成功状态必须含输出摘要及模型，其余状态禁带输出摘要。JSON 编解码承载二者；确认前重新核对当前记录，过期清除输出摘要，延迟 ACK 基于同一记录。 | 格式和状态不变量保护重启恢复。删除字段会破坏持久记录/协议，留下过期输出摘要则会虚报证据。 |
| `CliRuntimeServiceBinder.kt:133–140`、`CliModelProgressClient.kt:34`；`CliEventPrefix.kt:12–26`、`CliModelJobClient.kt:78–94` | 每个进度页对编码字节求 SHA，客户端用 `cliPayloadSha256` 复核；已交付事件另按 `上一摘要 + 编码事件` 滚动计算，终态 Completed 时重放终态事件的对应前缀比较。 | 删页比对会漏掉进度传递错误；删前缀比对会允许最终完整事件与先前已交付的不同。相同总文本不代表相同事件边界。 |
| `CodexModelJob.kt:154–166,217,237–240`、`CodexSmokeJobProbe.kt:7–24`、`CliRuntimeProtocol.kt:34` | 独立 smoke runner 比对已有请求摘要并对 `smoke.text` 算输出摘要；固定 smoke 摘要常量用于记录测试。可见调用 `CodexModelJobTest.kt:148`、`CliModelJobRecordTest.kt:12`；生产任务 Binder 调用的是上述 payload runner。 | 移除影响 smoke/测试契约。未找到该 runner 在普通订阅作业中创建的证据，不能把 smoke 文本摘要当作生产事件流的第二次计算。 |
| `AntigravityReplayStore.kt:27–54,72–102,134–149,168–171`、`AntigravityReplayFiles.kt:45–49` | 重放首个 tool call ID 的摘要命名文件；模型、修订、调用序列形成 binding；原始 parts JSON 形成 `partsHash`。保存时防覆盖，读取时由共享 `CliReplayMaintenance.hash(String)` 重算 parts，并以还原的原始参数复核 binding。`CliRuntimeService.kt:72,171` 接入。 | 文件名、上下文身份和内容完整性各有消费者。删除分别会影响定位、防跨调用复用、对存档变更的检测。这里的无密钥摘要不能代替上游签名。 |
| `CliReplayMaintenance.kt:18–24,55–65,75,94–99` `hash(String/ByteArray)`；`AntigravityReplayMaintenance.kt:17–19,48,79–87`、`CliReplayMaintenanceBinder.kt:30`、`CodexPayloadJob.kt:221` | 清理页携带 key、owner、整份文件的 fingerprint；宿主 `CodexSubscriptionProvider.kt:230`、`SubscriptionReplayRetention.kt:38,70` 计算 owner/引用身份，服务清理时再次检查候选与现状。损坏或无法读取的证据没有可用指纹。 | 约束删除操作的目标和内容版本；去掉复核可能误删仍引用或列举后已变化的文件。这是留存维护入口，普通读取只校验所需 parts。 |

## QuickJS 执行与审计

| 文件、行与符号 | 输入 → 消费者、可达条件 | 必要性与删除后果 |
|---|---|---|
| `JsInstanceName.kt:27–34` `forExecution`；`JsExecutionClient.kt:214,278` | 对 execution ID 的 UTF-8 求 SHA，截取前 128 位并加 `js_`，用作 Android 隔离实例名及绑定诊断。 | 产生有界、合法且稳定的名称；删除需替代映射，否则影响按执行绑定。名称不是授权凭证。 |
| `JsHash.kt:8–11` `sha256Hex/sha256Utf8`；`JsExecutionClient.kt:115,150–151,164–194,376–381,519–553` | 宿主以原始输入 JSON 字节求摘要，缺省使用空标记；预检、绑定、取消、异常、未知结果用它标记输入。 | 用于失败审计和关联，移除会损失失败输入证据。没有将它当成执行许可。 |
| `JsExecutionService.kt:131,253,262–276,367,381,416,445,501–502,518,556`；`JsExecutionResult.kt:26–27,42–43,55–63,74–84,99–100` | 服务对读到的输入字节求摘要，经执行成功、错误、限制和回复分支传入 Parcelable；未取得输入的路径可留空。成功交付对编码后的输出字节另算 SHA。第 253 行调用 `replyWith` 时还会求值其输入摘要参数，即使已有 `executed` 结果。 | 输入字段用于结果描述；输出摘要承担跨进程内容核对。单删重复输入计算与删输出摘要的影响不同；空输入标记也不能用作成功证据。 |
| `JsExecutionClient.kt:602,625–652`、`JsOutputArtifact.kt:33–41`、`JsExecutionStatus.kt:8` | 成功回包由宿主读取实际输出，以 `JsHash.sha256Hex(bytes)` 对比声明，并检查大小与 JSON 输出契约，随后复制输出/输入摘要字段。未见同样比较服务自报输入摘要的步骤。 | 删除输出比较会让等长但已变的合法 JSON 有机会作为原结果发布；输入摘要透传不具有同等验证强度。 |
| `CodeJavascriptRunTool.kt:293,328,357,428–447` `executionDetail` | 工具审计重新对源码 UTF-8、调用方输入字节求 SHA，输出字段取执行结果的 `outputSha256Hex`；成功与失败的详情共用这一构造。 | 允许在不保存正文时识别执行材料。删源码/输入字段损失审计关联；删此处输出展示不等于取消上游 `JsOutputArtifact.verify`。 |

## 跨模块消费者与最终制品

| 入口及位置 | 核对的对象与去除后的影响 |
|---|---|
| `scripts/verify-integrated-runtime-apks.py:152,182,210–233,375–383`，由 `scripts/verify-variant-boundaries.sh:148`、`scripts/build-release-apks.sh:22`、`scripts/check-all.sh:88` 等入口调用 | 对最终 APK 按渠道和 ABI 检查媒体成员、解码后 RootFS tar、Alpine 工具成员。这里能发现准备任务成功之后的打包错误；删去只剩打包前验证。运行发布或边界门禁时，除 `prepareRootfsPayload` 的两次检查，还会发生这次最终制品读回。 |
| `scripts/verify-codex-android-spike.sh:11,18`、`scripts/verify-claude-android-spike.sh:12,19`、`scripts/verify-copilot-sdk-android-spike.sh:15,19,25–27` | 显式开发探针确实读取 CLI lock 的 artifact 摘要，核对下载存档。删除会使探针样本失去版本依据。用户日常订阅状态链为 `CliRuntimeService.kt:143` → `CliEmbeddedBaseline.status` → `CliStatusHandshakeClient.kt:73`。 |
| `ProotToolModule.kt:462`、`ProotTerminalHost.kt:215`、`ProotTerminalLaunch.kt:37` | 分别接入生产的显式运行时验证与 PTY 新建。PTY 准备时解析 Android 终端命令，因此 Shizuku 已安装时签名判断及 dex 命名也可在打开终端时发生。 |
| `LinuxJobInput.kt:11`、`DetachedJobLaunch.kt:60–81,155`、`McpStdioJobBridge.kt:200–214` | 常规 Linux 输入可以只有 manifest；后台提交也保存其身份。MCP 路径对每个输入成员调用 proot-core 的 `sha256Hex(MessageDigest)`，经 `JobZipWriter` 写出，再对文档本身算摘要供协议比较。仅检索 runtime 内的函数调用会漏掉这个共享帮助函数的宿主消费者。 |
| `SkillSnapshotInspector.kt:29`、`LinuxJobExecution.kt:189` | 上游生成 `treeHash` 并作为已选脚本的 `scriptSnapshotHash` 交给 PRoot；删除服务端对实际复制字节的核对后，只剩宿主提交时的身份声明。 |
| `SubscriptionJobBindingStore.kt:30–40`、`SubscriptionJobRecovery.kt:26,46`、`SubscriptionResultStore.kt:27,61,90` | 宿主也从同一编码请求独立生成持久绑定，恢复时比对原 job、请求 SHA；结果持久化核对字节与 `outputSha256`，重读时对制品身份及摘要。去除会在客户端已收到正确 PFD 之后，失去跨重启确认原调用及原结果的依据。 |

## 证据、覆盖与限制

- **发生过的情况。** `docs/completion-records/HXA-082.md:21` 记录旧构建链因 AGP 处理 gzip 而必须澄清锁定对象是原始 tar；`docs/completion-records/HXA-084.md:23–24,35–41` 记录指定设备上的 SELinux 执行拒绝，解释为何存在 APK 可执行 loader 副本。后者是执行位置问题，不能据此推断曾发生 loader 摘要错配。`docs/architecture/terminal.md:113` 和 `scripts/prepare-rootfs-payload.py:38` 仍有设备端核对完整 tar 的文字，与当前 `ProotRuntimeInstaller.kt:82`、`RootFsInstaller.kt:117` 的调用链有出入。
- **测试证据。** 锁与安装可查 `RuntimeLockCodecTest`、`RuntimeManifestCodecTest`、`RootFsInstallerTest`、`ProotInstallerDeviceTest`、`ProotUpdateLifecycleDeviceTest`；IPC/作业可查 `ProotHandshakeCheckTest`、`JobArchiveTest`、`ProotJobRecordTest`、`DetachedJobStoreTest`、`ProotResultArchiveDeviceTest`；订阅可查 `CodexDeviceOAuthTest`、`CodexPayloadJobTest`、`CliModelEventStreamTest`、`CliEventPrefixTest`、`AntigravityProtocolTest`；QuickJS 可查 `JsInstanceNameTest`、`JsOutputArtifactTest`、`JsVerifiedArtifactE2eTest`。这些是测试源码或故障注入入口。表中删除后果是根据消费者推导，未找到事故材料的分支没有标成线上事故。
- **范围。** 检索了 `runtime/` 八个模块的生产 Kotlin、native 源、资源、锁和构建入口，再按符号追踪包装器、函数字面引用、Parcel/PFD、持久记录、宿主使用点及测试。`proot-app/src/main/assets/runtime/licenses/ALPINE-README.md:12–15`、`TERMUX-README.md:4,14` 是来源说明。许可、日志和格式正则只在其实际作用下列入；未把外部二进制内部实现、整个仓库的无关 SHA 调用或系统包管理器内的算法实现计入清单。
- **验证边界。** 本次为源码审查，未执行构建、测试、登录或设备操作，设备状态为 `not requested`。没有读取凭据、用户数据或私有运行记录；没有测量启动耗时、实际调用频率或故障发生率。表中“删除”均假设不另加等价校验，也不代表已经修改产品或决定废弃契约。
