> 证据快照：本页的状态、分工、命令结果和设备仅对应记录时点，不作为当前开发指令；当前入口为[实施状态](../../development/status.md)。

# main 合并后全量验证

初始验证：2026-09-05～2026-09-06；后续阶段记录追加至 2026-09-08。初始基线：`61bad35`，工作分支 `main`。本轮由所有者授权验证
当前 main 的 M0～M10 并收尾实际失败；物理真机不在本轮范围。

下表记录 M0～M10 的初始基线。9 月 8 日私有产物删除修复后的宿主门禁为 **2,713/2,713**，对应设备定向复验 **30/30**；此前 App 矩阵 **946/946** 属于另一快照。阶段结果不可合并成当前候选全量通过；HXA-102 的收口索引见[完成记录](../../completion-records/HXA-102.md)，当前权限与版本纪律见 [AGENTS.md](../../../AGENTS.md)。

## 验证范围

覆盖全仓 JVM、全部 Android 库 Lint、consumer/developer Debug 与 Release Lint、
四个应用 Debug/Release 构建、所有已有 Android instrumentation source set、
MCP/A2A 字节码 Spike、供应链/文档/国际化/脚本门禁，以及模拟器 host lifecycle。
官方 A2A SDK 仅在 JVM/R8 中作预期拒绝 Spike，没有 Android instrumentation source set；
不把无测试 source set 的自动生成 APK 当作产品验收目标。

M13 的真实账号与用户来源样本仍按 HXA-125 记录管理，本轮全仓常规测试会覆盖已合并代码，
不把环境门控跳过当作真实服务通过。签名发布、商店提交、物理设备和真实多 Provider
完整评测保持各自验收边界。

## 结果与证据

完整命令日志、首次失败和 XML 快照保留在本地 `build/main-verification/`。
通过统计仅使用最终复测；Gradle 的 console 会把 assumption case 重复计入 Finished，
因此 Gradle instrumentation 数量采用 XML 的 `tests/failures/errors/skipped`，不直接抄 console 总数。
最终 consumer/developer 在两台设备直接运行完整 AndroidJUnitRunner，无 class 过滤；
按逐 case status 分别统计 145/204 个唯一结果，并检查最终 OK 与无 crash/failure。
最终应用日志与 JSON 为 `app-*-api*-settled.*`，JVM 快照为 `jvm-settled-results/`，
构建和静态检查日志为 `host-settled.log`。

| 验证项 | 初始合并基线结果 |
| --- | --- |
| 全仓 JVM（强制执行，禁用 Test up-to-date/cache） | 258 suites，2,421 tests，0 failures/errors/skipped |
| Spotless / detekt | 通过 |
| 全部 Android 库 Debug/Release Lint、App 双 flavor Debug/Release Lint | 通过 |
| consumer、developer、PRoot、CLI 的 Debug/Release APK | 8 个构建通过；Release 未签名不等于发布 |
| MCP / A2A minimal / A2A SDK Android Spike | 三脚本 exit 0；SDK 的 java.net.http 拒绝是预期的 negative gate |
| 依赖锁/Secret/ADR/文档/i18n/CLI lock/variant boundaries | 全部通过；35 个依赖锁 |
| Python 脚本测试 | 2/2 |
| PRoot 资产 | 当前 RootFS 字节数与 SHA-256 对锁一致；360 个 ELF，最小 PT_LOAD 16,384，arm64 ABI gate 通过 |
| API 34、35 资源/前后台/旋转 | App 各 7/7，WebView resource 各 2/2，0 skipped |
| API 35 / 16 KiB arm64 | QuickJS 75/75，浏览器 27/27，0 skipped |
| consumer 应用完整回归 | API 29：145 tests / 6 skipped；API 36：145 / 5；均 0 failures/errors，host 项另跑 |
| developer 应用完整回归 | API 29：204 tests / 15 skipped；API 36：204 / 14；均 0 failures/errors，host 项另跑 |

常规应用 suite 的跳过项为：两种 flavor 各 5 个 Connector host 阶段；developer
另有 8 个 PRoot host 阶段及 1 个 All-files 授权前提。API 29 两种 flavor 还各有
1 个 API 33 语言同步不适用项。Host 阶段和 API 36 All-files 已授权路径另行执行，
不将这些 assumption 计作普通 suite 的通过 case。

### API 29/36 全部库 instrumentation

All-files 的 API 36 已授权 happy path 另以真实 appops 授权执行通过；测试后恢复原默认状态。
API 29 不存在该系统 grant，按 API 不适用处理。

以下每格是 `tests / skipped`，全部 0 failures/errors。PRoot 与 automation 的常规
suite 跳过项随后通过宿主脚本实际执行；Root 的物理设备项不在本轮范围。

| 模块 | API 29 | API 36 |
| --- | --- | --- |
| core:storage | 45 / 0 | 45 / 0 |
| feature:files | 38 / 0 | 38 / 0 |
| feature:browser | 27 / 0 | 27 / 0 |
| runtime:quickjs | 75 / 0 | 75 / 0 |
| runtime:proot-app | 57 / 1 | 57 / 4 |
| runtime:cli-app | 3 / 0 | 3 / 0 |
| tools:android | 30 / 0 | 30 / 0 |
| tools:automation | 3 / 2 | 3 / 2 |
| tools:root | 6 / 1 | 6 / 1 |
| spikes:a2a-minimal | 3 / 0 | 3 / 0 |
| spikes:bounded-orchestration | 2 / 0 | 2 / 0 |

### 宿主分阶段与真实服务

以下脚本在 `emulator-5590`（API 29）及 `emulator-5592`（API 36）分别 exit 0：

- `scripts/accept-hxa-083-lifecycle.sh`：8 个跨 APK 冷绑定、进程死、force-stop、卸载与修复阶段。
- `scripts/accept-hxa-086-lifecycle.sh`：安装/冷绑定、空闲/熄屏回收、主进程与 companion
  在途死亡、同 jobId ORPHANED 对账、wake-lock/FGS 采样、重复 jobId、smoke/isolation/通知停止。
- `scripts/accept-hxa-087-updates.sh`：7 项 companion + 1 项 anchor + 4 项 App update/legal。
- `tools/automation/scripts/run-hxa093-force-stop-matrix.sh`：实际强停和新进程后 session/token/通知不恢复。
- `scripts/accept-hxa-124-connectors.sh`：6 项常规/UI 与 seed/recover 两个不同 PID 阶段。
- `scripts/accept-hxa-125-connectors.sh`：匿名真实 Cloudflare 文档服务调用与跨进程连接恢复。
- `scripts/accept-hxa-125-sample.sh`：交接目录中的用户 ZIP 经真实 Reader/Importer 导入；不执行依赖。

上述 Connector 脚本覆盖 consumer；developer 也在两台设备各实际执行 5 个
seed/recover、真实服务与原包导入阶段，全部通过且无 assumption。日志为
`developer-connectors-api29.log` / `developer-connectors-api36.log`。

JVM 的公开来源与原包测试本次均显式启用并实际通过，不再记为缺失输入。
HXA-125 的独立账号、OAuth/订阅凭据和未提供的真实来源仍属于该任务的外部验收。
本地 Ollama 和现有 SGLang 仅作真实服务 smoke，不替代多协议/多模型逐 case 的完整评测。

## 可复跑命令

环境为 JDK 17、项目固定 SDK/Gradle/依赖；所有设备命令都显式绑定专用 emulator serial。
API 34/35/16 KiB 额外 AVD 由本轮启动、测试后关闭；其他工作线设备未操作。

```bash
# 本轮用本地 init script 为所有 Test task 设置 outputs.upToDateWhen { false }
# 及 outputs.cacheIf { false }，防止以历史缓存充当本次执行。
HELIX_CONNECTOR_ACCEPTANCE_DIR="$PWD/app/build/outputs/hxa-125-samples" \
HELIX_CONNECTOR_SAMPLE_ZIP="$PWD/app/build/outputs/connector-handoff-672dc5a/inputs/connector-参考包.zip" \
./gradlew test spotlessCheck detekt lintDebug lintRelease \
  lintConsumerDebug lintDeveloperDebug lintConsumerRelease lintDeveloperRelease \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerRelease :app:assembleDeveloperRelease \
  :runtime:proot-app:assembleDebug :runtime:proot-app:assembleRelease \
  :runtime:cli-app:assembleDebug :runtime:cli-app:assembleRelease \
  --init-script build/main-verification/force-tests.gradle --continue --no-configuration-cache

# 对 API 29、36 分别执行。按真实 source set 枚举，不生成无测试模块的 phantom APK。
ANDROID_SERIAL=emulator-5590 ./gradlew \
  :core:storage:connectedDebugAndroidTest :feature:files:connectedDebugAndroidTest \
  :feature:browser:connectedDebugAndroidTest :runtime:quickjs:connectedDebugAndroidTest \
  :runtime:proot-app:connectedDebugAndroidTest :runtime:cli-app:connectedDebugAndroidTest \
  :tools:android:connectedDebugAndroidTest :tools:automation:connectedDebugAndroidTest \
  :tools:root:connectedDebugAndroidTest :spikes:a2a-minimal:connectedDebugAndroidTest \
  :spikes:bounded-orchestration:connectedDebugAndroidTest --continue --no-parallel --no-configuration-cache

# 每个 serial 的 consumer/developer 分别完整执行；真实模型明确选择。
ANDROID_SERIAL=emulator-5590 ./gradlew :app:connectedConsumerDebugAndroidTest \
  :app:connectedDeveloperDebugAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.helix.smoke.model=qwen2.5:3b-instruct \
  -Pandroid.testInstrumentationRunnerArguments.helix.smoke.ollamaUiModel=qwen3-vl:2b-instruct \
  --no-parallel --no-configuration-cache

# 本轮两种 flavor 最终完整复测使用无 class 过滤的等价 instrumentation（两台均执行）。
# consumer 对应 package 为 com.helix.agent.test。
# 先安装上方构建的 developer APK 与 AndroidTest APK。
adb -s emulator-5590 shell am instrument -w -r \
  -e helix.smoke.model qwen2.5:3b-instruct \
  -e helix.smoke.ollamaUiModel qwen3-vl:2b-instruct \
  com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner

python3 -B -m unittest discover -s scripts/tests
bash scripts/check-lockfiles.sh
bash scripts/check-secrets.sh
bash scripts/verify-adr.sh
bash scripts/check-docs.sh
bash scripts/check-i18n.sh
bash scripts/check-cli-runtime-lock.sh
bash scripts/check-mcp-android-spike.sh
bash scripts/check-a2a-sdk-android-spike.sh
bash scripts/check-a2a-minimal-android-spike.sh
bash scripts/verify-variant-boundaries.sh
git diff --check
```

## 未计作本轮通过的边界

物理 rooted grant/revoke/loss、RootService crash 和高阶读取仍按 HXA-094/095 保留；
不使用 emulator root 替代物理 Root 验收。物理低内存、OEM 热限制、secure keyguard/Doze、
x86_64 实际运行（当前 arm64 主机仅有静态 ABI/ELF 证据）、
24 小时长稳、真实 crash/ANR 联合诊断、HXA-105 的 30 分钟真机收益对照、签名与商店发布
也没有因本轮短时测试而关闭。M0～M10 的实现/模拟器门禁与 release acceptance 是不同结论。


## 已发现并修复的合并收尾项

- 库 Lint 未进 CI，漏掉 All-files `Path.of` 的 API 34 依赖、图片 WebP API 30 常量、
  平台 EXIF、QuickJS Bundle loader 以及 WebView renderer 退出处理。
- 图片编码 quality ladder 首次失败后以 scale=1 计算同尺寸立即退出，无法实际缩图；
  修复为基于原图有界比例重试，并在所有路径释放中间 bitmap。
- PRoot developer 专用资源留在 main，consumer Lint 报 unused；资源连同三语言移动到 developer。
- PRoot 法律页测试硬编码中文，英文系统下失败；断言当前 locale 的完整离线声明。
- QuickJS in-flight 取消夹具从测试线程启动后计时，实际可能仍在冷绑定；
  改为观察真实 EXECUTE Binder 事务后取消。超时测试使用含冷绑定的常规 10 秒预算，
  继续断言 TIMEOUT、时间上界、进程回收与下一次新实例成功。
- HXA-083/087 脚本仍引用旧 instrumentation runner；与当前 App runner 对齐。
- M10 bounded-orchestration Spike 漏交依赖锁，锁检查未枚举该模块；补齐后检查 35 个锁。
- `HelixApplication` 的语言/诊断初始化进入 QuickJS isolated UID，导致应用级 Binder 启动失败；
  两个初始化入口均隔离主应用存储与恢复逻辑。详见 [集成回归修复](../../bug-fixes/2026-09-05-main-integration-regressions.md)。
- 无 Provider 的会话/分享草稿继承旧 Provider badge，隐藏显式绑定入口；
  以当前持久会话的 null 为准清除 badge。详见 [分享草稿修复](../../bug-fixes/2026-09-05-share-draft-stale-provider-badge.md)。
- Connector recovery 两个方法需要不同进程，普通 suite 不具备该前提；明确 host phase marker，
  并在两台设备实际跑 seed/recover，防止把 assumption 的 OK 当作执行成功。
- PRoot descriptor 测试硬编码历史 lock hash，改为独立读取已安装 companion asset 并计算 canonical hash。
- Provider UI 保存需要等待 IO 提交后 dialog 关闭；`waitForIdle()` 不保证 Room/Keystore 完成。
- Ollama smoke 显式选模型；UI 连接失败立即报告阶段/类型，不再空等 180 秒。
  文本 smoke 的原 32-token 与实际 TextDelta 断言保留，不能用 reasoning-only completion 冒充文本成功。

- 工具能力探测的 64-token 默认预算会被思考内容耗尽；提升为有界 256，截断仍失败。
  详见 [探测预算回归](../../bug-fixes/2026-09-05-provider-probe-token-budget.md)。
- 短 Turn 停止不能取消未确认的 foreground 启动；以 startId 确认后停止。
  详见 [前台服务回归](../../bug-fixes/2026-09-05-data-sync-cold-start-promotion.md)。
- 文件正文与 metadata 改为完整读取后统一发布、共用滚动容器。
  详见 [文件预览回归](../../bug-fixes/2026-09-05-file-preview-metadata-scroll.md)。

## M11 合入后的功能与设备覆盖

所有者将 M11 纳入功能回归。下列专项分别核对安装 APK，计数按设备、发行包和测试选择保留，不跨快照累加。本地汇总文件均位于 `build/main-verification/`。

| 专项 | 已验证范围 | 汇总或限制 |
| --- | --- | --- |
| 固定评测 | API 34 本地 SGLang，11 组 45 个固定 ID。Provider 的调用 ID 与本地执行 ID 分开后，同一主包和测试包首轮 45/45。 | `local-id-fixed45-summary.json`；MCP/A2A 远端为合成服务，Root 验证负向授权边界。 |
| App 矩阵 | API 29 consumer 235、developer 237；API 36 consumer 236、developer 238。核心、Goal、操作共 12 组 **946/946**，零失败或意外跳过。API 29 无 API 35+ 的前台服务超时回调。 | `final-app-matrix-result.json`。包含通知删除修复后的持久检查点夹具及 Provider 托管行修复后的选择器。 |
| 库与 Runtime | API 29/36 各 storage 47、CLI client 16；浏览器 27、文件 38、QuickJS 75、系统桥接 30，四模块合计 340。SAF 导入夹具改为每例独立目录，两台各重复 38 项通过。PRoot 模块每台 56/56，主 App 跨 APK 专项每台 17/17。 | `post-evidence-storage-cli-result.json`、`post-evidence-platform-summary.json`、`current-proot-api29/`、`current-proot-api36/`、`current-proot-main-remaining/`。 |
| 语言与共享存储 | 38 项通过，4 项因 API 或授权前提不满足而跳过。API 36 实际授权组 6/6。 | `current-language-allfiles/`。 |
| M11 | API 29/36 各 35/35，双 API 双发行包入口共 8/8。新 Job ID 验证首次对账只改变确认时间，重启或重复对账不再执行。四平台完整 Chat 另有 8 个方法、32 个平台场景，覆盖预算拒绝、Stop、Runtime 死亡与会话切换，检查实际 Job 的平台绑定。 | `final-m11-fixed-result.json`、`final-entry-result.json`、`subscription-chat-routing-result.json`。使用 debug fixture；真实登录、付费调用和完整 Chat 上的真实 HTTP 429 不在覆盖内。 |

QuickJS 的 JSON 校验改用显式容器栈，保留 512 层上限；300 层实际往返在 API 29/34/36 的套件各 75/75。Accessibility 窗口代次修复后，快照与实际动作使用同一有效窗口。工具回填保留完整有界 payload，文件发布后失败、已执行动作超时或输出校验失败均保留待核查的副作用。[M10 收尾跟进](m10-closure-followup.md)

### 中断、恢复与原调用身份

- 三协议分别在收到响应头前、部分正文后强杀。审批等待、文件发布、QuickJS、CLI、PRoot 及 A2A 发送/查询分别检查原调用、预算和审计；已知 A2A Task ID 允许显式查询，未知 ID 不盲目重发。[后端阶段对应表](hxa102-boundary-audit.md)
- 浏览器与 Accessibility 在实际导航/点击后、结果返回前强杀。API 29/36 四组共 4 次强杀、8 次恢复；每组实际动作 1 次，模型回填 0 次。`action-unsettled-result.json`。
- MCP 进入远端 `tools/call` 后强杀，双 API 共 2 次强杀、4 次恢复。服务层显式 Continue 被拒，原审批和调用不变，远端执行数保持 1。`mcp-continue-result.json`。
- CLI 读取与 ACK 分开。App 先持久保存结果，Runtime 重启后按原 Job 取回，显式 ACK 后才删除 payload；本地结果可离线打开。四平台成功交接双 API 共 8 次强杀、16 次恢复，另有运行中断专项。`cli-goal-success-summary.json`、`post-evidence-cli-recovery-fixed-result.json`。

## PRoot 结果持久化与恢复

以下小节保留恢复缺口对应的修复与设备证据。非破坏性取回、私有保存、精确确认、只读展示四项的验收对应关系见[专项记录](proot-result-durable-recovery-gap.md)。

### 2026-09-07：PRoot 大归档登记的流式校验前置修复

制品登记原先通过 `file.readBytes()` 校验 SHA-256，会为整个归档分配内存；现在复用新增的流式文件哈希重载，校验失败仍抛出异常。storage JVM 75/75 通过（含空文件、缓冲区边界及缺失文件测试）。

### 2026-09-07：PRoot 私有结果保存组件

新增 `ProotResultStore`：核对原 Turn/ToolCall 与 job/execution/input manifest 绑定，限量接收归档，使用既有严格 ZIP 提取校验核对输出 manifest，原子写入会话私有制品并流式回读校验。重复保存核对既有登记，不覆盖已登记的不同结果；组件不发送 ACK、不执行归档内容、不导入用户工作区文件。

API29/36 各 2/2 通过，覆盖真实 Room 登记、重复保存、内容损坏、错误 execution/manifest、已有结果保留和会话删除返回制品清理路径。这里使用生成的合法 ZIP 与绑定夹具；未证明 Runtime 跨 UID 获取/ACK、进程终止恢复或隐私删除服务实际删除文件。Developer 与测试 APK 构建、根级 lintDebug、Spotless、Detekt 通过。

### 2026-09-07：PRoot 恢复协调器的保存/确认顺序

新增 `ProotResultRecovery`，提供生产 Client 工厂和原调用恢复入口：仅允许 INTERRUPTED Turn，校验结果并持久保存/回读后才调用精确 ACK；已有本地归档也重新核对当前记录的 manifest 后才确认。`localOnly` 只读取已验证本地制品，不查询或唤起 Runtime。确认不可用时不会将其标为已确认，组件不提交新 Job、不完成 Goal。

API29/36 各 4/4 通过（含上一轮保存回归）：新增测试在 ACK 回调中验证落盘制品可读、错误 manifest 的 ACK 次数为零、本地读取不调用任一 Runtime 接口。使用真实 Room、合法 ZIP 和 PFD，query/fetch/ACK 为注入夹具；不冒充跨 UID Binder 验收。Developer/测试 APK、Spotless、Detekt、根级 lintDebug 通过。

### 2026-09-07：真实 PRoot 归档保存与跨 UID 确认

跨 APK 回归发现生产执行只写调用方 PFD、未生成 Runtime `output.zip`，导致成功后 fetch 返回空；现已先构建、同步并原子保存 Runtime 归档，再传给调用方。相同用例在 API29/36 从失败转为通过：重复 fetch、错误 ACK 拒绝、App 持久保存后精确 ACK、回执保持、ACK 后 Runtime 无归档、本地仍可读。真实命令运行于 PRoot，只有 INTERRUPTED Turn 的归属为夹具，不是完整 Goal/进程终止验收。

跨 UID 2/2 和 Runtime 执行/取消/超时/确认/归档回归 28/28 通过，Runtime/测试构建、根级 lintDebug、Spotless、Detekt 通过。

### 2026-09-07：PRoot 只读结果预览数据

新增 `ProotResultPreview` 与跨分发共享的展示数据类型，严格校验并在临时目录提取已恢复归档，分别读取 stdout/stderr（各最多 65536 个 UTF-16 code units），截断时不拆分代理对，并保留显式截断标记；文件列表包含原路径、大小和 SHA-256。预览不执行内容，不导入工作区，完整归档保持不变。Developer 的恢复模块提供恢复并生成预览的入口；Consumer 保持能力不可用。

新增 JVM 4/4 通过：输出/文件元数据与归档保持、代理对截断、恰好达到限制、坏归档拒绝及临时提取清理。Developer/Consumer 编译、根级 lintDebug、Spotless、Detekt 通过。

### 2026-09-07：聊天卡片接入 PRoot 结果查看

聊天恢复卡片增加查看入口，ChatService 先尝试本地已验证归档，再按需获取原作业结果、保存并确认；加载期间禁用重复操作，失败显示不可用提示，取消不吞掉协程取消。timeline 保留预览状态，显示 stdout/stderr、归档清单及截断提示，支持分页和选择复制，未执行任何恢复内容或完成 Goal。三组中英文资源已补齐。

API29/36 各 6/6 通过：Compose 原调用身份路由、分页/末页禁用，以及四项保存和 ACK 顺序回归。Developer/Consumer APK、Developer 测试 APK、Spotless、Detekt、根级 lintDebug 通过。

### 2026-09-07：调用方死亡后的 Runtime 冻结诊断

API 36 强杀 App 后，Runtime 仍存活但被冻结，原 journal 保持 RUNNING，重连后 Job 超时。已有 stdout 无法证明命令成功。

按 ADR-RUNTIME-001，在没有有效 FGS 继续路径时，调用方死亡应终止原 Job。成功结果恢复另在 Runtime 已提交终态、App 尚未消费结果的窗口验证。

### 2026-09-07：修复 PRoot 排队取消失效

为调用方死亡处理核查取消路径时，发现 PENDING 作业取消没有传到执行线程。API29 新测试复现取消后仍 SUCCEEDED；现已共享每个 Job 的取消标记，并在 live process 登记后补查取消。API29/36 各 11/11 Runtime 回归通过，验证排队作业 CANCELLED 且未执行写文件命令；Runtime/测试构建、Spotless、Detekt 通过。

### 2026-09-07：已接入 PRoot 调用方死亡取消

生产 Client 通过新增 owned-submit 事务发送进程 Binder，Runtime 为新接收的 Job 监听死亡并取消原 Job，终态释放监听；重复提交不替换 owner，普通 query/unbind 不触发取消，旧 Runtime 不支持时不回退 legacy submit。未增加 FGS、后台常驻或 freezer 绕过。

API29/36 共 2 次运行中 SIGKILL，主机在 App 重启前核实原 journal 已 CANCELLED；随后 4 次恢复通过且模型请求数未增长。正常跨 UID 成功执行、重复 fetch、保存后 ACK 回归 2/2 通过。

### 2026-09-07：PRoot 终态提交后、App 消费前的真实恢复

`--successful` 已改为合法终态窗口：测试主机确认原 guest 开始后 SIGSTOP App（PID 归属核实），等待 Runtime SUCCEEDED/terminalCommit，再 SIGKILL 同一 PID。失败路径恢复 SIGCONT，避免遗留暂停进程；不会用“App 死亡后任意 Shell 继续执行”作为验收条件。旧诊断结果不追溯改成通过。

API29/36 共 2 次终态后 SIGKILL、4 次重启恢复通过：生产 Goal/Chat/Dispatcher/审批/PRoot 执行，点击生产恢复卡片，经 ChatService 保存并确认结果，断言实际文本节点含原输出；第二次重启仍可查看，Turn 保持 INTERRUPTED，模型请求计数未增加。终止前后 terminalCommit 一致。

### 2026-09-07：Runtime 禁用后的本地结果查看

新增 `--successful --offline-final`：真实 Goal 的原 PRoot Job 终态后终止 App，首次重启通过生产恢复链保存并确认；随后核实测试 Runtime 被 disable-user，第二次重启只点击查看入口，不先查询 Runtime。实际文本节点继续显示原 stdout，Turn 仍 INTERRUPTED，模型请求数未增加。API29/36 共 2 次终止、4 次恢复通过，其中 2 次为 Runtime 禁用时的本地结果查看。

### 2026-09-07：PRoot 保存及 ACK 边界进程终止

新增恢复协调器确认回调的测试暂停点：真实 Goal/Job 终态后先终止 App；恢复使用真实 ZIP、Room 持久保存和 Binder Client，在“回读完成、ACK 前”或“精确 ACK 后”再 SIGKILL。主机在第二次终止前读取原 Runtime journal，分别核实无回执/有回执，避免只靠暂停标记宣称命中窗口。

API29/36 × persisted/acknowledged 四组全通过，共 8 次 SIGKILL、8 次后续 UI 恢复，文本节点显示原输出，Turn 保持 INTERRUPTED，模型请求数未增加。

### 2026-09-07：正常 PRoot 执行接入持久制品

`ProductionLinuxExecutor` 在输出 manifest 验证后、工作区导入和返回成功前调用必填持久保存回调；生产 `ProotToolModule` 使用原 Turn/ToolCall 的 `ProotResultStore` 保存会话私有归档。保存失败返回 `OUTPUT_PERSIST_FAILED` 并要求核查原 Job，不伪造成功或重放。直接 IPC 测试没有会话归属时显式提供测试回调，生产装配不使用空实现。

API29/36 各 6/6 LinuxRunTool 执行回归通过；新增 Room 归属夹具围绕真实正常执行器，确认 execute 返回、scratch 清理后仍能读取登记归档和原 stdout，同时保留工作区输出导入验证。该夹具并非完整 Goal 新增验收。

### 2026-09-07：正常路径精确 ACK 与失败证据

新增 `ProotResultCommitter`，生产装配在保存与回读成功后调用精确 ACK，并写 `proot.result_ack` 审计。ACK 不可用或 RemoteException 时记录 acknowledged=false，保留已验证本地结果，不因此重放成功命令；无效回执仍拒绝。持久保存失败在调用 ACK 前退出，执行器沿既有 OUTPUT_PERSIST_FAILED 核查路径处理。

API29/36 各 12/12 通过：正常 ProductionLinuxExecutor 执行及 Room 归属夹具验证 ACK 后 Runtime fetch 不再提供归档、本地 stdout 仍可读；新失败测试验证不可写目标下 ACK 次数为零，RemoteException 下结果保留且审计明确未确认。还包括现有执行/保存/恢复回归。

### 2026-09-07：修复 owner 监听晚于作业启动的竞态

发现 owned submit 先调用普通 submit 入队，再 linkToDeath；已死 owner 的注册异常到达前命令可能已成功。API29 用延迟注册并报 RemoteException 的 Binder 夹具复现 SUCCEEDED（期望 CANCELLED）。现已共享同步提交路径：判重/预算、PENDING、取消标记、owner 监听全部完成后才入队，重复提交不替换 owner。

API29/36 各 12/12 runner 回归通过，新测试同时断言 CANCELLED 与未生成命令文件。真实生产 Goal 运行中 owner SIGKILL 又完成 2 次、后续 4 次恢复通过，App 重启前 journal 已取消且模型请求未增加。

### 2026-09-07：首次结果传输失败保留 Runtime 成功证据

真实 runner 配合只读输出 PFD 复现：原命令成功且 Runtime 已保存 ZIP，但初次写失败使终态变为 FAILED，fetch 因而拒绝。现已分离持久归档和瞬时传输结果：仅传输 IOException 写独立诊断，保留原执行状态及 manifest；归档构建/保存失败仍走失败路径，不重放命令。

API29/36 各 13/13 runner 测试通过，新用例核实初次目标为空、重新 fetch 的记录完全一致、ZIP manifest 校验及 stdout 原文。

### 2026-09-07：输出验证失败进入待核查并开放原结果恢复

`ProductionLinuxExecutor` 的输出缺失、manifest 缺失、归档校验失败、hash 不符均设置 requiresReview。继续追踪确认生产结算为 FAILED Turn / NEEDS_REVIEW ToolCall；新增共享资格判断，Chat timeline、query/stop 和结果恢复一致支持该组合及既有 INTERRUPTED 组合，运行中的调用不开放。读取恢复不更改失败 Turn，不完成 Goal、不重发命令。

API29/36 各 15/15 通过（执行器、结果存储、UI 组件）；新增用例真实跨 UID 执行后将 App 暂存输出清空或损坏，断言待核查，然后按原 Job 恢复 stdout、登记一个制品、精确 ACK 且提交次数始终为一。恢复阶段 FAILED/NEEDS_REVIEW 由夹具建立，不冒充完整 Goal 结算/导航验收。资格 JVM 测试遍历全部 Turn/ToolCall 状态组合，1/1 通过。

### 2026-09-07：完整 Goal 输出丢失与生产恢复动作验证

新增 `scripts/run-proot-goal-delivery-failure.py` 及专用 fixture phase：真实创建 Goal、显式 Continue、模型 ToolCall、精确审批、生产 Dispatcher 与跨 UID PRoot 执行。先确认原 Job RUNNING，再仅 unlink 本次新建 scratch 下的 output.zip；Runtime 持有已打开 PFD，保留独立归档。未改生产代码或注入伪终态。

API29/36 两组均通过：生产结算为 INPUT_REQUIRED Goal、FAILED Turn、NEEDS_REVIEW ToolCall，run outcome 为 INPUT_REQUIRED(NEEDS_REVIEW)，待结算 reservation 为空。生产 ChatService timeline 显示恢复入口，Compose 中渲染生产 query/view 动作，点击后文本节点显示原 PROOT_RESULT_READY；精确 ACK 已写回原 Job。读取前后 Goal（含预算）、Turn、ToolCall 完全一致，prepared audit 始终一条；每台模型请求 4 次（含连接探测），没有重放。测试结束恢复本 fixture 设置并清理拥有的 Goal/Provider。

### 2026-09-07：owner 排队、重复归属与释放边界回归

新增可控 Binder owner 夹具与三组验证：真实 runner 首个 Job 占队时，第二个 owned Job 保持 PENDING，重复提交不注册替代 owner；原 owner 死亡使其 CANCELLED，命令文件没有创建。正常成功作业完成后仅解绑一次，后续 owner death 不改变终态。另以两个线程同步起跑，100 次交错检查已排队 death callback 和 terminal release 并发时仅 unlink 一次，重复 release 保持幂等。

API29/36 各 16/16 通过，共 200 次并发交错，已核对两台安装 Runtime hash 与本地构建一致。

### 2026-09-07：恢复 ACK 响应丢失不再隐藏本地结果

发现恢复协调器在私有 ZIP 保存/回读后直接传播 ACK RemoteException，ChatService 因而显示结果不可用；API29 红测复现。现将 ACK 不可用与归档读取分离，RemoteException 返回已验证文件及 acknowledged=false，非空回执要求原 terminalCommit 和确认时间均有效。

API29/36 各 14/14 通过。新增夹具模拟 ACK 已生效但响应丢失：首次返回本地结果未确认，localOnly 不调用 Runtime；随后显式协调器恢复查询到原记录已有回执，重验本地 ZIP 后重试 ACK，fetch 始终一次、制品仅一个、hash 和 INTERRUPTED Turn 不变。

### 2026-09-07：结果确认状态与显式重试入口

结果预览增加三态确认信息：本地读取尚未核查（null）、确认未完成（false）、已确认（true）。结果卡新增“确认结果已保存”动作，等待期间禁用，确认后隐藏；独立 ChatService 入口调用原记录重验/精确 ACK，失败保留当前结果。普通“查看”仍优先 localOnly，不为显示已保存内容被动绑定 Runtime。

API29/36 各 17/17 执行器/存储/UI 组件回归通过；确认按钮原 turn/call 绑定、忙碌禁用、确认后消失均已测。资格 JVM 状态组合 1/1 通过。完整 Goal 输出丢失场景又通过两台：首次恢复后重复本地查看产生“尚未核查”，再点击生产确认按钮，经真实 Binder 幂等 ACK 回到已确认，原 Goal/Turn/Call 和预算不变，每台模型请求保持 4 次（含探测）。

### 2026-09-07：正常 Goal 结果验收发现并修复状态域混淆

修复成功态判断混淆：App ToolCall 的成功态为 COMPLETED，Runtime Job 的成功态为 SUCCEEDED。API29/36 × 正常完成/初始输出丢失，共四组真实 Goal 场景通过。正常路径模型收到 ToolResult 后结束回复，Turn/Call 均 COMPLETED，Goal 保持 PAUSED / RUN_FINISHED；生产 ChatService 结果动作可显示持久 stdout，重复本地读取后点击确认，经 Binder 精确 ACK 成功。Goal（含预算）、Turn、Call 前后完全相同，每台请求 5 次（含探测）。输出丢失回归仍为 INPUT_REQUIRED / NEEDS_REVIEW，每台 4 请求，无重发。两组皆完成本 fixture 清理。

### 2026-09-07：归档保存与部分传输失败边界

新增三项 Runtime 设备故障验证：构建回调写部分内容后 IOException，最终归档不发布且 pending 清理；原子发布目标被本测试的非空目录占据，原内容保留且调用方未收到任何字节；真实 pipe 读到前缀后关闭，后续写失败明确 delivered=false，而 1 MiB 完整 Runtime 副本逐字节不变、诊断存在且 pending 不残留。

API 29/36 各 18/18 通过。合成字节用于验证归档发布及部分传输失败，ZIP 格式和 manifest 另由真实归档测试验证。汇总见 `proot-output-failures-summary.json`。

### 2026-09-07：PRoot 完整 ChatScreen 结果导航

恢复验证改为生产 ChatScreen：关闭会话返回列表，按本次唯一标题点击原会话，核对 sessionId 与原 call 的恢复资格，滚动到 query/view/确认按钮并实际点击，显示原结果文本。原组件容器验证仍是历史证据，本轮补上完整会话页面布局与导航。测试标题增加 UUID，避免与保留的历史归档会话重名；首轮选择器歧义与本 fixture abort 清理日志保留，没有删除其他历史会话。

API29/36 × 正常完成/输出丢失，四组均通过。正常路径请求数每台 5 次（含连接探测），输出丢失每台 4 次；Goal/Turn/Call、结算预算和原 Job 不变，查看后精确确认正常。

### 2026-09-07：PRoot 收尾后的合并宿主全量刷新

在 main 记录 1,122 项源码/配置指纹，核对全部 33 个含 test 源码模块对应的 34 个 JVM 任务（App 两 flavor 分别执行），使用 force-tests.gradle 禁用测试 up-to-date/cache 与 max-workers=1 强制重跑。逐任务核实实际执行行、当前生成 XML 和测试总数：2,637/2,637，零失败/错误/跳过。指纹在 Debug/Release 验证后均一致，没有用跨源码快照拼接通过。

### 2026-09-08：确认交接进程终止与 PRoot 缺口收口

确认前（本地已回读，未 ACK）和确认后（真实 Runtime ACK 已返回给测试暂停回调，但尚未返回恢复协调器/UI）各在 API29/36 SIGKILL App。主机在终止前读取原 journal，分别证明无/有确认时间。四组共 8 次 SIGKILL、8 次后续完整 ChatScreen 页面恢复；本地查看后点击显式确认，结果状态变为已确认，Turn 保持 INTERRUPTED，原 Job/输入/预算不变，每组模型请求固定 4 次，无重发。

真实进程终止验证了 ACK 已返回但恢复协调器/UI 尚未消费的窗口；响应丢失另用 RemoteException 注入。两种证据的故障点不同。最终汇总为 `proot-ack-kill-navigation-summary.json`。

## Goal 完成证据与真实模型

2026-09-08 所有者接受 ADR-GOAL-001。条件绑定支持 SHA-256、UTF-8 字面包含、本地工具成功与人工复核。宿主校验同一 Goal/run/Turn 的来源、条件绑定和内容完整性，显式 Continue 前重新核验，在事务中结算。候选记录、人工复核暂存或模型自述均不能单独完成 Goal。[HXA-102 完成记录](../../completion-records/HXA-102.md)

- API 29/36 × 三个兼容协议上，write、edit、Developer PRoot 归档各完成 6/6 次真实本地模型流程。每例经界面创建、绑定哈希、Continue、审批及一次工具执行，核对实际内容、持久快照和 Goal/run COMPLETED。write 首轮暴露 Anthropic 缓存输入漏记，修复后双 API 各 1/1 复验，计账为 19,067/19,107 tokens。证据为 `goal-real-completion/`、`goal-real-edit/`、`goal-real-proot/`。[计账修复](../../bug-fixes/2026-09-08-anthropic-cached-input-accounting.md)
- 证据读取改为可中断 IO。双 API 设备 Goal/证据 UI 78/78；实际读取快照一块后强杀，重启仍为 PAUSED，原调用及预算不变，快照可回读。复核暂存、录入及完成事务提交前后另有强杀验证。汇总为 `evidence-read-kill-result.json`，复跑入口为 `scripts/accept-goal-evidence-process-death.py`。[阻塞读取修复](../../bug-fixes/2026-09-08-goal-evidence-blocking-read-cancellation.md)

## 私有产物删除修复后完整门禁刷新

会话隐私删除原先拒绝内部订阅结果路径。修复订阅结果与 Goal 证据目录删除，新增三项 Workspace 回归，逐文件核对已移除；六条 Developer 专用 PRoot 文案移回对应发行包，三语言一致性检查通过。[缺陷记录](../../bug-fixes/2026-09-08-private-artifact-session-deletion.md)

| 最终快照（2026-09-08） | 结果 | 证据 |
| --- | --- | --- |
| 宿主 | 34 个实际 JVM 任务强制执行，**2,713/2,713**，零失败、错误或跳过。1,162 项源码/配置指纹前后一致；根 Debug/Release Lint、Spotless、Detekt 通过。 | `post-private-delete-host-result.json`、`post-private-delete-host-command.json` |
| 构建 | consumer/developer 与 CLI/PRoot Runtime 的 Debug/Release 共八个主 APK；双 App 测试 APK 构建通过，Release 未签名。 | `post-private-delete-release-result.json` |
| 受影响设备路径 | API 29/36 × consumer/developer 重装核对 APK hash，覆盖 Goal 删除、写入产物及 Developer 归档/复核/结果 UI，共 **30/30**。946 项 App 全矩阵及强杀专项各自保留原快照。 | `post-private-delete-device-result.json`、`post-private-delete-source-changes.json` |

该时点已覆盖前后台资源/FGS 18 项、实际旋转 4 项、流连接断开 4 项、PRoot 宿主生命周期与显式 forced idle，以及 WebView/QuickJS 常规资源回归。真实模拟器内存压力和当时所选 API 35 边界待补。长目标、会话头和回复滚动仍待统一 UI 验收。物理设备、自然 Doze、OEM 热限制、24 小时长稳及签名发布保留各自边界。[当前实施状态](../../development/status.md)
