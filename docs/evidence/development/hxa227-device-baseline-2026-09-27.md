# HXA-227 设备轨迹与当前类基线补充验收

状态：本次受控模拟器轨迹与普通全量基线已完成；保留专用 runner、条件跳过及历史 SAF 间歇问题边界。所有者于 2026-09-27 明确要求按模拟器路线继续。使用 API29/API36 × consumer/developer 的受控 fixture，在独占 API36 consumer 模拟器执行当前类清单；不使用物理设备、真实 Provider/账号或付费额度。此前 HXA-227 完成记录证明的 host 范围不改写为历史设备通过。

**本机产物清理（2026-10-12）：** `build/hxa227/` 中的旧 APK、逐轮设备输出及原始日志已退役删除。本文保留当时记录的测试范围、结果和哈希作为历史报告，不表示这些原始文件仍可在本机读取。

## 轨迹契约

`evals/trajectory/core-device.json` 的八类 case 对应十个精确 `class#method` selector。Queue、Steer、Cancel/UNKNOWN、Review、Room reopen recovery、Goal、Compaction 与工具失败换路分别报告。Room reopen 不冒充 OS SIGKILL；Workspace 的实际进程杀死证据属于 HXA-210，不合并为本次轨迹数。

使用 `scripts/run-owned-emulator.py --raw-results` 保存 Android 原始逐测试状态；`scripts/instrumentation_junit.py` 拒绝空结果、缺 start/terminal、重复 test、未知 code、缺最终 runner 结算。原始失败/错误/skip 保留，不能由总数推导每个方法 PASS。`summarize-hxa227-device.py` 校验十个 selector 精确相等，再输出 JUnit、context、envelopes 和 JSON/Markdown 汇总。未知 trajectory/cost 保留 null，不制造时长、token 或 first-pass 指标。

## 已发现的 fixture 漂移

- Goal 队列测试在会话创建后修改全局 Goal 默认预算，无法改变 HXA-228 已冻结的 per-Session 配置；改为等待 durable mode/turn budget，然后在 fixture 内设置该 Session 的 Goal budget。原预算继承/队列/取消断言不变。
- 工具恢复 fixture 用模型 call ID 查询内部主键结果，且把实际历史回填 `[TOOL_FAILED] ...` 当 JSON 解析。改用内部 id 并精确校验失败标记/目标名及 Room FAILED，再要求后续 time 工具成功、恰好三次请求、无失败工具重试。捕获脚本 verifier 异常后重新抛出，避免服务线程错误只表现为网络超时。

## 全量清单

主机原始状态转换器 3 项、当时 baseline runner 分类/锁 5 项及 eval 18 项 Python 检查通过。

当前源码发现 198 个 consumer 公共 androidTest 类；历史 183 类仅作为历史范围。清单为 `build/hxa227/current-consumer-manifest.json`，SHA-256 `cae86e52df5dfd8d6d6ac72894e2af58d3f3a9f05ce56fdf6ee38c0043736b4f`。

沿用 single-writer、逐类隔离、精确失败签名与 crash health probe。新增 WorkspaceProcessRecoveryDeviceTest/WorkspaceBackupRecoveryDeviceTest 必须分阶段执行，登记 PHASE_RUNNER_REQUIRED，不按普通无 seed 运行的断言失败归为产品回归，也不算 PASS。全量运行仅清理本次新建只读 emulator 中的 fixture 应用数据；wrapper 每个设备调用前检查 owned PID，不使用用户设备。

## 夹具、驱动与产品修复

直接 dispatch 的安装测试明确传入 PLAN/ACT；真实 ChatService 测试等待 per-Session mode/budget 与打开状态；fork 验证独立 managed Workspace；文件旅程/Git fixture 位于真实绑定目录；草稿验证 canonical Workspace identity 和相同 submission receipt 幂等；分享/缺 Provider/权限恢复使用当前 UI 入口。旧“发送即抢占”Goal 用例改为明确 STEER，验证同一 Turn/GoalRun 和累计用量。附件恢复 scope 在关闭数据库前 cancel-and-join，原持久化/内容断言保留。

runner 补上 TimeoutExpired 部分 bytes 输出的解码并保留 NO_VERDICT，失败追加 logcat。Python baseline 分类/锁/超时测试 7/7 通过；两渠道 AndroidTest APK 与 detekt 编译通过，设备结果见下文。

附件回填的授权与执行器须共用夹具 Workspace registry，并经过真实 ReadTool。市场页测试容器补 safeDrawingPadding，避免系统栏遮挡按钮。文件旅程先等待 stopTurn 再删除夹具，避免异步读取已删除的 Turn。初次图像 probe 崩溃缺少逐方法记录，根因未定。

额外审计发现 `MainAppCombinedSoakDeviceTest` 的 JUnit 返回不代表任务成功，其源码契约要求专用 runner 读取 `soak-done.json` 等证据。普通全量 runner 的原始 PASS 不作为 soak 功能验收；后续汇总必须明确这个边界。

### 顺序竞态与启动恢复

- SessionInputApproval fixture 强转首条回执为 Accepted；契约允许 Enqueued 后再创建 Turn。改为校验两种合法回执并等待唯一 durable Turn，等待 ACT 落盘；审批拒绝、零执行与 wire 顺序断言保留。
- GoalModelCancellation fixture 的 mode/budget 未等待落盘；补等待后暴露其 10,000 总 token 预算不足以容纳当前工具目录。socket 取消测试改用 100,000 总 token，原 2 秒 wake limit、停止/断网、恰好一次模型调用与结算断言不变，不冒充 token-limit 边界测试。
- UI reset 等待 Compose idle，并在同一 UI turn 内 close/new，避免 Conversation 的空会话 effect 插入两步之间。启动恢复测试在前台 Conversation 页面关闭会话会触发自动草稿，改为停至 CREATED 后关闭并重建 Activity。手动压缩的 durable 结果先于 UI 投影，等待相同投影断言而非立即读取。
- SAF 后运行的图像 probe 在方法开始前退出。系统日志明确记录 `Destroy timeout of remove-task`、`Killing ... remove task` 与 signal 9：上一轮 task 清理延迟杀死新 instrumentation，非图片解码异常。AOSP [ActivityTaskSupervisor](https://android.googlesource.com/platform/frameworks/base/+/be9dd94ecf18/services/core/java/com/android/server/wm/ActivityTaskSupervisor.java) 定义该超时为 1000ms。逐类 package reset 后加入与原 recovery reset 相同的 2 秒隔离等待，不自动重试失败类；再次验证前序 SAF→图像顺序。

RecoveryJourney 初始 openSessionId 可为空，重置在同一 UI turn 内完成。

启动恢复的生产竞态在于 MainActivity 的 `restoreConversationLaunchTarget()` 异步读取启动目标，ChatScreen 在临时 null screen 上直接 `newSessionDraft()`，会先把持久启动目标覆盖为 NewDraft。修复 ChatScreen 空状态使用同一个 `restoreConversationLaunchTarget()` 入口；显式新建按钮仍直接新建，不修改导航 IA 或持久化契约。

新增测试 helper `awaitAdmittedTurn` 接受两种合法回执，但必须等待**相同 input ID** 的 durable consumedTurnId，并校验 Turn 所属 Session 和 Accepted 回执中的 ID；不把尚未消费的队列输入算为执行成功。Queue/Goal/Stop/去重/三 Provider fixture 中相同的同步强转一并改为该等待，保持真正待排队的 Enqueued 断言。既有持久消费后的 Composer recovery Accepted 断言保留。停止 UI 等待 durable config 与 projection；回执恢复先离开旧页面再重开，并等待旧会话控件消失，原回执清理、附件零重复、修订内容及 Turn 数断言保留。

回执恢复改为切换到新草稿并确认旧附件控件消失。SAF 移除失败时语义树为 `files-saf-empty`；新增 registry/liveSources 诊断。三轮独立 package reset 均未复现，间歇失败根因未定。

SessionDraft 在前台关闭后会自动恢复草稿，临时 null 无法稳定观察。夹具先将 Activity 移至 CREATED，检查关闭与发送前未落库，再恢复 RESUMED，保留重开元数据、单次发送去重和 Turn 数断言。

## 最终固定制品全量结果

`full-consumer-api36-r7` 从头完成 198 类。原始方法审计确认：172 类 PASS、10 类 PHASE_RUNNER_REQUIRED、16 类 SKIP / ASSUMPTION；633 方法 pass、32 skip，0 fail、0 crash、0 missing、0 duplicate。专用 runner 类不生成虚构方法 PASS。SAF 移除在该轮通过，但历史间歇空来源列表仍未定根因。

`build/hxa227/full-consumer-api36-r7/audited-summary.json` 与 `baseline-methods.xml` 校验实际逐方法状态；source manifest 在运行期间未变、保存 APK hash 一致、owned emulator 已关闭。consumer app SHA-256 `61428682d5189db543b4edc7f7d5e82d80e10787a0438b33caedac1c794bcc88`，test SHA-256 `213e3c67594934c09c09c3b981a7c75b73dbc7c49757f2b2f819961440d2945c`。失败轮次和专项结果不与此轮累加。

随后使用相同最终源码执行 `--run-id r2`：API29/API36 × consumer/developer 四组均 10/10 方法、8/8 case，合计 40/40 方法、32/32 case，0 failure/skip。`build/hxa227/device-trajectory-r2.json` 保存四组报告；每组保留 raw instrumentation、JUnit、context、envelopes、source manifest 和 closed.json。consumer 使用上述与全量完全相同制品；developer app SHA-256 `074ac20414fcce8b5420502da51d85865e9baf381c4aeead732ff0644d394475`，test SHA-256 `5db6f032db0baaa53c450ae9a01c8af8bd6d91c6610a08bb4b4254bc7df1a107`。各 flavor 跨 API 制品相同，四台 owned emulator 均已关闭。

最终 diff ownership review：相对基点 `c70c44403ff7f78e5347833159723f6d03f585a0`，唯一生产源码修改是 ChatScreen 空状态改用启动恢复入口；未修改 Dispatcher、permission/effect owner、Harness 状态机、Room schema 或 Workspace 契约。其余 Kotlin 为 androidTest fixture/回归；脚本负责严格证据与运行隔离。本次补充变更尚未提交或推送，旧基点推送不代表本次变更已推送。

最终完整主机门禁 `./scripts/check-all.sh --all` exit 0，日志 `build/hxa227/final-host-gate.log`：source checks、全部 JVM/unit、spotlessCheck、detekt、双渠道 debug/release lint 与 APK、36 个 dependency lock、debug/release variant/Runtime 边界通过。两渠道 AndroidTest APK 在 `baseline-fixes-build-r11.log` 编译 exit 0，并用于上述实际设备执行。新增原始状态解析测试 3/3、baseline 分类/锁/超时测试 7/7、eval 测试 18/18 通过。Gradle 使用正常增量执行；未宣称每个未变化的 host task 强制重跑。

完成记录与 status 更新后，`./scripts/check-all.sh --source` exit 0（`build/hxa227/final-source-gate.log`），文档/ADR/i18n/secret scan 均通过；`git diff --check` exit 0。未新增或重开 HXA 任务，完成索引标题未变。

验收仅证明本次固定源码/制品与受控 fixture。10 类专用 runner 与16 类条件跳过仍未在普通基线验收；32 个方法跳过不计 pass。SAF 空来源列表历史间歇失败仍未定根因，后续若复现应读取已新增的 registry/liveSources 诊断，不能因最终轮次通过关闭其稳定性问题。未执行真实 Provider/账号、物理设备、长稳发行专项、远端 CI 或发布；Memory/本地模型继续暂缓。

### 2026-09-28 P2 有界 SAF 复现补充

后续剩余工作计划将该历史问题单独列为 P2。固定在 post-refactor / P1 基点 `0e5c5f80`，使用 API36 consumer 当前 APK/Test APK，先直接执行 `FilesImportExportUiTest` 1 次，再调用既有 `diagnose-saf-repetition.py` 做 3 次独立 package-reset；4 次均为 4/4 methods passed。该结果只说明当前限定窗口未复现，不覆盖本页 r7 的真实 `files-saf-empty` 失败，也不证明 defect 已修复。生产 `SafGrantStore → SafTreeScopeService.liveSources() → ContentResolverSafTreeCheck.query()` 仍保持每次实时验证、任一不可验证状态 fail closed；没有为了 UI 稳定而缓存上一次成功或放宽验证。完整当前证据见 [P2 bounded diagnosis](p2-saf-bounded-diagnosis-2026-09-28.md)。

## 复现入口与证据身份

所有运行位于独占、headless、read-only 的 arm64 AVD：`Helix_HXA210_API29` / `Helix_HXA210_API36`，1080×2400、density 400，2048 MiB / 2 cores。owned runner 拒绝借用已有 serial，结束后保留 `closed.json`。debug APK 不等于发行制品。

```sh
# 新的 run-id；已有目录会拒绝覆盖。依次执行四组合，不并行启动模拟器。
python3 scripts/debug/2026-09-27/run-hxa227-final-trajectories.py --run-id r2

# API36 consumer 全量；先按当前源码生成 current-consumer-classes.txt。
ANDROID_HOME="$HOME/Library/Android/sdk" python3 scripts/run-owned-emulator.py \
  --avd Helix_HXA210_API36 --port 5682 --density-dpi 400 \
  --apk app/build/outputs/apk/consumer/debug/app-consumer-debug.apk \
  --test-apk app/build/outputs/apk/androidTest/consumer/debug/app-consumer-debug-androidTest.apk \
  --runner com.helix.agent.test/com.helix.app.HelixAndroidJUnitRunner \
  --classes com.helix.app.engine.TurnReviewResolutionDeviceTest#deterministicReviewClosesOldTurnAndGoalRunWithoutOpeningAnotherModelCall \
  --after-script scripts/debug/2026-09-27/verify-hxa227-full-baseline.py \
  --output build/hxa227/full-consumer-api36-r7 --timeout 20000
python3 scripts/debug/2026-09-27/audit-hxa227-baseline.py build/hxa227/full-consumer-api36-r7
```

wrapper 保存当前类清单、source manifest、runner 源码副本及 SHA；owned runner 保存原 APK 及 SHA。不能仅以 wrapper exit 0 判断通过，必须检查逐类汇总及原始逐方法审计。日志和 APK 位于忽略的 `build/hxa227/`，不提交机器路径、模型密钥或用户数据。
