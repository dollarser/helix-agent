# HXA-227 设备轨迹与当前类基线补充验收

## 轨迹契约

`evals/trajectory/core-device.json` 的八类 case 对应十个精确 `class#method` selector。Queue、Steer、Cancel/UNKNOWN、Review、Room reopen recovery、Goal、Compaction 与工具失败换路分别报告。Room reopen 不冒充 OS SIGKILL；Workspace 的实际进程杀死证据属于 HXA-210，不合并为本次轨迹数。

使用 `scripts/run-owned-emulator.py --raw-results` 保存 Android 原始逐测试状态；`scripts/instrumentation_junit.py` 拒绝空结果、缺 start/terminal、重复 test、未知 code、缺最终 runner 结算。原始失败/错误/skip 保留，不能由总数推导每个方法 PASS。`summarize-hxa227-device.py` 校验十个 selector 精确相等，再输出 JUnit、context、envelopes 和 JSON/Markdown 汇总。未知 trajectory/cost 保留 null，不制造时长、token 或 first-pass 指标。

## 已发现的 fixture 漂移

- Goal 队列测试在会话创建后修改全局 Goal 默认预算，无法改变 HXA-228 已冻结的 per-Session 配置；改为等待 durable mode/turn budget，然后在 fixture 内设置该 Session 的 Goal budget。原预算继承/队列/取消断言不变。
- 工具恢复 fixture 用模型 call ID 查询内部主键结果，且把实际历史回填 `[TOOL_FAILED] ...` 当 JSON 解析。改用内部 id 并精确校验失败标记/目标名及 Room FAILED，再要求后续 time 工具成功、恰好三次请求、无失败工具重试。捕获脚本 verifier 异常后重新抛出，避免服务线程错误只表现为网络超时。

沿用 single-writer、逐类隔离、精确失败签名与 crash health probe。新增 WorkspaceProcessRecoveryDeviceTest/WorkspaceBackupRecoveryDeviceTest 必须分阶段执行，登记 PHASE_RUNNER_REQUIRED，不按普通无 seed 运行的断言失败归为产品回归，也不算 PASS。全量运行仅清理本次新建只读 emulator 中的 fixture 应用数据；wrapper 每次设备调用前重新确认模拟器归属。

## 夹具、驱动与产品修复

直接 dispatch 的安装测试明确传入 PLAN/ACT；真实 ChatService 测试等待 per-Session mode/budget 与打开状态；fork 验证独立 managed Workspace；文件旅程/Git fixture 位于真实绑定目录；草稿验证 canonical Workspace identity 和相同 submission receipt 幂等；分享/缺 Provider/权限恢复使用当前 UI 入口。旧“发送即抢占”Goal 用例改为明确 STEER，验证同一 Turn/GoalRun 和累计用量。附件恢复 scope 在关闭数据库前 cancel-and-join，原持久化/内容断言保留。

runner 解码 TimeoutExpired 携带的部分 bytes 输出，保留 NO_VERDICT，失败时附加诊断 logcat。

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

回执恢复先切换到新草稿并确认旧附件控件消失。遇到 `files-saf-empty` 时检查 registry/liveSources 和 ContentResolver 对当前授权的实时验证；单次无法复现不足以判断修复。[SAF 有界诊断](p2-saf-bounded-diagnosis-2026-09-28.md)

SessionDraft 在前台关闭后会自动恢复草稿，临时 null 无法稳定观察。夹具先将 Activity 移至 CREATED，检查关闭与发送前未落库，再恢复 RESUMED，保留重开元数据、单次发送去重和 Turn 数断言。

## 复现方法

在独占只读 API 29 / API 36 模拟器上分别验证 consumer 和 developer。使用当前源码的类清单与对应渠道 APK；每次运行选择新输出目录。

使用 `scripts/run-owned-emulator.py --raw-results` 收集逐方法状态。用 `--classes` 选择当前类或 `class#method`，`--runner` 与安装的测试 APK 匹配。进程恢复类交给对应的分阶段驱动，再对照清单审计缺项、跳过和未知终态。

wrapper 保存当前类清单、source manifest、runner 源码副本及 SHA；owned runner 保存原 APK 及 SHA。按清单检查逐类汇总和原始逐方法状态，区分运行器退出与任务断言。不提交机器路径、模型密钥或用户数据。

## 复跑入口

- `./scripts/check-all.sh --all`
- `./scripts/check-all.sh --source`
