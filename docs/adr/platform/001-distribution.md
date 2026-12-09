# ADR-PLATFORM-001: 产品完整性与渠道分发

Status: accepted
Date: 2026-09-16
HXA: HXA-120, HXA-121, HXA-122, HXA-123
Deciders: Project owner（当前有效决定；授权按需求合并重编，不新增功能接受范围）

## Context

能力优先的单设备产品需要最小渠道差异，同时如实表达当前制品与发布证据。

## Decision

恢复事务先完成文件替换／回滚协调，再读取引导完成状态和进行数据兼容性预检。旧数据库消费者及任务恢复在预检通过之后启动。不兼容数据的独立确认／退出界面和初始化／恢复失败优先展示。

预检通过后，首次用户进入可跳过的精简系统权限列表，初始化完成不会打断阅读。通知、关闭电池优化和 Developer 悬浮预览入口以当前安装制品实际声明及系统版本为准；返回应用刷新真实状态，不自动启动服务或申请权限。通知和电池优化不能保证后台永驻，继续使用已有任务服务生命周期。电池优化使用系统列表入口，不新增直接豁免声明。权限引导完成状态持久化；未完成时进程重建继续显示，完成后再次启动直接进入主界面。

Standard 是完整产品体验，不是只读或聊天试用版。consumer/developer 是构建能力集合，不能与审批模式混为一谈；会话授权预设两变体均可提供，实际能力仍以制品和系统授权为准。

能力只由构建渠道决定，不再提供应用内 Standard/Pro 运行档位或“权限模式”选择。Developer 固定为 Pro，包含该渠道的全部能力；Consumer 固定为 Standard，保留渠道允许的完整产品能力。渠道身份不从偏好、备份、模型或扩展元数据读取，不存在切换确认、退出 Pro 或先切换再使用的前置步骤。

“全部能力”指可用的能力集合，不是授权全放行：会话审批预设、目录/文件范围、LAN origin、Android 权限、Root/Shizuku 授权、执行域准备及物理容量仍分别检查；不自动创建授权、安装运行环境、连接服务或消费账号。运行环境继续按已接受的首次使用准备流程执行。

Standard 与 Developer 使用同一套共享存储权限查询、申请、卷枚举和原生文件工具实现。API 29 分别查询或申请 `READ_EXTERNAL_STORAGE` 和 `WRITE_EXTERNAL_STORAGE`；API 30 及以上使用 `MANAGE_EXTERNAL_STORAGE` 系统设置。卷与路径在执行时按挂载状态和实际读写能力复核。文件工具继续按具体目标经过 Policy 与 Approval。

developer 单 APK 包含私有进程 Runtime，consumer 排除对应组件。其他能力原则上保留在渠道允许范围，不因笼统“风险较高”删除。渠道差异落在 manifest、依赖、Capability 和 listing，不分叉 Agent Core、用户数据或主要 UI。

Google Play、国内商店与直接分发是产品目标；上架仅以真实审核/可下载证据声明。限制能力必须记录目标渠道、具体约束、受影响组件与不能通过披露/授权保留的理由；优先完成合法声明和审核，必要时保留 SAF/MediaStore 或确定性自动化替代。

脚本解释不等于可以下载 DEX/JAR/native 自更新或绕过渠道政策。applicationId 与数据升级由发布契约维护，不要求用户为切换会话权限重新安装应用。依赖版本可以为兼容性更新，须固定可复现版本并同步许可、锁文件与验证，不由 ADR 中的过期版本阻止修复。

Release 使用 R8 代码和资源优化，保留实际反射、JNI、组件与序列化契约；不以全包 keep 掩盖缺失规则。制品门禁结合该次构建的 mapping 与最终 DEX 定义核对渠道边界。默认开发包包含 arm64-v8a/x86_64，直接分发可分别构建单 ABI 包；不携带本地核心库不支持的 32 位 ABI。x86_64 包不宣称具有仅 ARM64 可用的 PRoot/FFmpeg 执行能力。

Developer 的 RootFS 随 APK 离线交付，以单流 XZ 存储；锁定身份仍是原始 tar。构建端验证往返一致性，安装器约束压缩输入、解压输出与解码内存，验证流尾及原始 SHA-256 后才激活，失败保留原安装。保留原生可执行文件的安装提取方式、语言切换资源和既有 Runtime 软件包。下载式 Runtime 不由体积优化自动引入。

开发预览版不承诺保留旧数据，不以旧会话/配置迁移或无损覆盖升级作为发布前置。不兼容数据库继续按现行开发 baseline 重建，数据库外文件按现有范围保留；发布说明和随包帮助必须明确这一限制。此决定不授权删除任意日常安装、用户文件或其他应用数据，也不等于正式发行身份和长期升级契约已经确定。

首次正式发行使用独立 Android 安装身份。Standard 为 `com.hilex.agent`，Hilex Pro 为 `com.hilex.agent.pro`。用户可保留已安装的 `0.0.15` 预览版并独立安装正式版，正式版从自己的应用私有数据目录开始使用。长期签名及正式版之间的升级承诺由 [HXA-122](../../development/tasks/HXA-122.md) 维护。

### ModelScope 更新发现

两渠道在手机本地自然日首次进入前台主界面时异步读取 ModelScope 公开更新清单。检查不阻塞启动，只有发现匹配本包名和 ABI 的更高版本才显示提示。自动检查失败时当天仍可在「设置 → 关于 Hilex」手动重试；应用关闭时不定时唤醒。关于页「下载」直接打开清单中匹配当前包名和设备 ABI 的最新 APK，即使当前已安装同一版本也可下载。发现新版本后仍需用户另一次点击才交给浏览器下载；浏览器下载完成和 Android 安装器的确认、包名/签名校验属于独立步骤，Helix 不声称已经验证 APK 或完成升级。

固定仓库为 `https://modelscope.cn/datasets/dollars/Helix`，正式版清单入口为该仓库的 `resolve/master/releases/update-manifest.json`。`0.0.15` 固定读取根 `resolve/master/update-manifest.json`：迁移时该清单只列真实旧包名的 `0.0.16` APK。修订版 `0.0.16` 读取正式清单，以预览包名选择同渠道正式包（`com.helix.agent` → `com.hilex.agent`；`com.helix.agent.developer` → `com.hilex.agent.pro`）。最初发布的 `0.0.16` 遇到正式 Pro 包名会拒绝整份清单，两个渠道的用户均可手动安装修订预览版或直接下载正式版。正式版与预览版独立安装。`0.1.0` 及以后仅按自身正式包名选择，不回退到根入口。入口与实际发布可用性须在每次发布时独立验证；404 记录清单未发布的诊断日志。读取最多 64 KiB、5 次 HTTPS 请求，总请求预算 20 秒，连接、读取超时各为 10 秒，协程取消时调用当前 OkHttp `Call.cancel()`；重定向仅限 ModelScope 自有域名。取消/关闭或离开界面后旧请求不得重新打开对话框或覆盖新结果。手动检查时，清单未发布、没有匹配制品及当前无需更新均显示「暂无可用更新」。网络或清单格式错误保留失败提示和重试入口。

清单格式固定 `schemaVersion: 1`，`releases` 为 1–32 项数组。每项包含：

- `versionName`：语义版本（主/次/补丁与可选预发布、构建标签）；检测按其优先级比较，忽略构建标签，不以字符串字典序或固定的 Android versionCode 代替。
- `versionCode`：APK 的真实正整数版本号，当前仍为 1；清单和实现不得擅自递增。新版本名而 versionCode 不大于当前安装时，提示系统可能拒绝覆盖，不引导卸载/清除数据。
- `packageName`：当前支持的 `com.hilex.agent`（Standard）或 `com.hilex.agent.pro`（Pro），只匹配本机安装身份。正式清单出现预览或未知包名时整份无效。
- `abis`：非空且不重复的 `arm64-v8a` / `x86_64` 列表，按本机支持的 ABI 选择。包名、版本名和 ABI 不允许重复歧义制品；优先最高版本，再按设备 ABI 优先级选择。
- `apkUrl`：固定仓库 `resolve/master/releases/v<versionName>/<filename>.apk` 的 HTTPS 直链；禁止其他仓库、查询/片段、用户信息、编码路径、路径穿越或非 APK 目标。发布使用 `releases/v<versionName>/` 下不可覆盖的制品路径，清单只在 APK 上传并核验后最后发布。入口不锁定某个版本，不把 README 等非 APK 文件的上传时间作为更新依据。
- `sha256` / `sizeBytes`：从最终 APK 计算 SHA-256（64 个小写十六进制字符）和字节大小，用于发布校验。客户端校验摘要格式和大小范围，更新弹窗显示文件大小；清单本身不是 APK 签名证明，当前浏览器下载方案不冒充应用内哈希/签名验证。

正式商店渠道必须在上架前按该商店更新政策审查/接入其更新机制，不能把当前直接分发入口视为 Google Play 已合规的证明；不为预览功能提前引入新的构建渠道或 `REQUEST_INSTALL_PACKAGES` 权限。

## Alternatives considered

把 Standard 人为裁成弱产品不能满足目标；为所有渠道统一删除一个渠道不允许的能力扩大了限制；独立 Runtime 安装包增加使用成本。

## Consequences

同一主题使用一份有效契约，避免并行实现各自解释权限和生命周期。代价是实现、UI、数据与恢复需要一起验证；accepted 表示决定，不代表相关任务全部完成。

## Verification

本次为现行决策整理，不新增功能通过结论。实现范围与实际命令结果以[实施状态](../../development/status.md)、对应 HXA 及完成记录为准；修改本契约后须覆盖成功、失败、取消、边界和恢复，不能用文档门禁代替设备/功能验收。

本次渠道固定能力改动已通过双渠道 Debug 门禁及 Helix_API_36（API 36、Developer）8 项本地检查：固定 Advanced、设置/侧栏移除档位入口、运行环境按渠道显示、权限页不申请系统授权，以及真实待审批调用在活动重建后仍可拒绝。仅 Developer 进行了本轮设备检查；Consumer 的证据为主机测试、测试源码编译和 APK 渠道边界检查。没有运行 Release、真机、真实 Root/LAN/账号授权或全套执行域设备回归。详细源码/制品绑定与原始输出保留于 ignored 本地收据。

## Reconsider when

产品所需能力超出本决定边界，或平台、依赖、资源和设备证据证明当前方案不可行时重新评审；普通实现修复不另造一套决策。

## References

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)
- [Android 版本规则](https://developer.android.com/studio/publish/versioning)
- [Android 应用签名与更新](https://developer.android.com/studio/publish/app-signing)
- [Google Play 安装包权限政策](https://support.google.com/googleplay/android-developer/answer/12085295)
- [Google Play 自更新约束](https://support.google.com/googleplay/android-developer/answer/16559646)

## Decision history

- 2026-12-08：本批仅直接分发，`0.1.0` 是正式版本序列的起点。修订版 `0.0.16` 从更新入口选择同渠道的正式 APK，安装后与预览版共存，各自启动并保留自己的私有数据。首次正式安装无需跨包覆盖或迁移预览数据。商店分发留待单独决定。

- 2026-12-07：按用户要求移除首次使用须知确认页，首次启动直接进入可跳过的系统权限页。具体授权仍在相应操作发生时处理。

- 2026-12-04：手动检查将清单 HTTP 404、无兼容安装包及版本无需更新统一显示为「暂无可用更新」。HTTP 404 的具体原因进入日志，自动检查继续安静结束。

- 2026-12-03：Owner 将正式入口定为 `releases/update-manifest.json`。根清单从冻结 `0.0.15` 改为仅提供同旧包名的 `0.0.16` 过渡包；跨包名的渠道映射只在过渡客户端完成，不在任一清单冒用包名。

- 2026-12-03：正式版的前台检查、手动检查与关于页下载共用独立清单，按正式包名和 ABI 选择制品并显示对应渠道名。预览清单入口及其最后发布内容保持冻结。
- 2026-12-03：Owner 确定首个正式版版本名为 `0.1.0`，并为 Standard、Advanced 指定独立于开发预览的安装身份，以支持与 `0.0.15` 共存。

- 2026-12-01：关于页仅保留项目主页和源码、下载、检查更新和反馈问题。下载直接打开最新兼容 APK，具体版本的 GitHub Release 继续由更新弹窗打开。

- 2026-12-01：两渠道采用本地自然日首次打开主界面的前台检查。每天常在同一时段使用的人也能在第二天第一次打开时看到新版。发现兼容新版直接弹窗，显示版本并提供查看更新详情、下载和关闭操作。详情打开官方 GitHub 仓库对应版本标签的发布页，下载打开所选渠道和 ABI 的 ModelScope APK；无更新及自动检查失败时安静结束，手动检查随时可用。Sparkle 的默认检查间隔为 86,400 秒；按本地日期触发是 Helix 的选择。Android 的应用内更新指南也建议控制提醒频率，并让用户决定是否更新。[Sparkle 配置](https://sparkle-project.org/documentation/customization/) · [Android 应用内更新](https://developer.android.com/guide/playcore/in-app-updates/kotlin-java)

- 2026-11-13：Owner 要求增加 ModelScope 下载源与 Helix 更新检测。采用手动元数据检查、渠道/ABI 精确选择和浏览器下载交接，保留 versionName / versionCode=1 规则；不引入 APK 安装权限、静默安装、自动后台检查或数据清理。公开源可达、制品签名与发布一致性和主机/设备 UI 验证分别验收。

- 2026-10-15：Owner 明确“预览版不需要数据保留”。取消预览发布的旧数据迁移前置，保留真实数据重建说明、签名/版本校验、当前版本恢复正确性及独立测试安装边界；正式发行的升级承诺仍由 HXA-122 决定。

- 2026-10-15：Owner 要求落实 APK 体积优化及测试。采用同进程架构不变的 Release R8、独立 ABI 制品与 RootFS 存储压缩；没有改变能力目录、权限、执行域或发布身份。参考 [Android R8 配置](https://developer.android.com/topic/performance/app-optimization/enable-app-optimization)、[ABI 分发](https://developer.android.com/build/configure-apk-splits)与 [XZ for Java](https://tukaani.org/xz/java.html)。同源码基线、失败修复及实际验证边界见[实施记录](../../evidence/development/apk-size-optimization-2026-10-15.md)，不视为 HXA-122 正式发行验收。

- 2026-11-05：Owner 要求 Developer 不再区分权限模式，只保留 Advanced 全部渠道能力，并取消用户选择。将运行时可切换档位改为只读渠道身份，移除侧栏、权限设置、运行环境与手动终端的档位开关和风险确认；不更改会话审批、具体范围授权、系统授权或首次使用准备边界。Consumer 继续固定 Standard；已有偏好不参与能力决策，不增加迁移/兼容层。验证以本轮实际 Debug 结果为准，不据此宣称 Release/真机通过。

- 2026-11-06：Owner 要求首次打开期间先阅读必要说明，再自主配置可选权限，以利用初始化等待时间；数据不兼容与恢复失败始终优先，重置确认独立。保留旧已读状态，不新增保活服务。参考 [Tasker 后台运行说明](https://tasker.joaoapps.com/userguide/en/faqs/faq-problem.html)及 [Android Doze / App Standby](https://developer.android.com/training/monitoring-device-state/doze-standby)、[前台服务启动限制](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)，仅借鉴按用途引导和真实状态，不承诺绕过系统限制。

- 2026-11-22：Owner 取消 Developer 的逐目录二次勾选。目录表定义可识别的 scope，系统 grant 决定其当前可用性；移除持久开关，保留会话工具授权和路径包含性检查。

- 2026-11-27：Owner 将系统共享卷和对应 Agent 能力统一到两渠道，取代固定公共目录表。商店声明与审核仍按实际分发目标办理。[Android 所有文件访问](https://developer.android.com/training/data-storage/manage-all-files)

- 2026-12-04：正式版 developer 渠道的应用名为 Hilex Pro，渠道简称 Pro；consumer 渠道的应用名为 Hilex，渠道简称 Standard。应用界面、更新选择和现行发版说明使用对应展示名。Android 安装身份、更新清单匹配、制品 URL 和已发布预览版记录沿用原值。

- 2026-12-04：正式 Pro 安装身份定为 `com.hilex.agent.pro`，Standard 不变。最初发布的 0.0.16 逐条校验正式包名，遇到 `.pro` 两个渠道都会拒绝整份清单；已安装者需手动安装修订过渡包或直接安装正式应用。修订过渡包保持原预览安装身份与签名。Owner 仅对此次 0.0.16 明确授权：在双渠道新 APK 验签、覆盖安装与更新选择通过后，以新源码和附件替换原标签和发行制品，并同步公开清单的大小及摘要。

- 2026-12-09：关于页项目主页、反馈与版本说明共用发行构建的 GitHub 仓库名。默认 `dollarser/helix-agent`；正式更名时可指定 Gradle 属性 `hilex.githubRepository=dollarser/hilex-agent`。切换前通过 GitHub 仓库 API 核对新名对应原仓库 ID `1352044157`，保留旧链接且避免复用旧仓库名。旧客户端由 GitHub 跳转；更新清单、APK 下载地址及既有制品文件名沿用原契约。[GitHub 仓库更名规则](https://docs.github.com/en/repositories/creating-and-managing-repositories/renaming-a-repository)
