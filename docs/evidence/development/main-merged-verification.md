# main 合并后的验证方法

本文保留 M0～M11 合并时的验证设计。涉及 Runtime 的跨 APK 场景描述当时的部署方式。复跑时按当前执行域选择进程与安装包，设备和真实服务的授权按项目规则执行。[实施状态](../../development/status.md) · [Runtime 执行域](../../adr/runtime/001-execution-domains.md) · [项目规则](../../../AGENTS.md)

## 宿主与设备门禁

在仓库根目录执行。日常迭代使用 Debug 门禁，全量合并检查使用含 Release 的门禁。

```bash
# Debug
./scripts/check-all.sh --debug

# 全量宿主检查
./scripts/check-all.sh --all
```

- JVM 验证需要本次执行时，用 `./gradlew test --rerun-tasks --no-build-cache`。构建与静态检查覆盖双 flavor、库 Lint、依赖锁、字节码与 ABI 边界。A2A SDK 的 Android 拒绝场景以预期失败原因为判据。
- 在本地 API 29、36 项目模拟器分别执行有 instrumentation 源集的模块与应用双 flavor。核对候选应用与测试 APK，按 API、flavor 和测试选择区分结果。读取 XML 的 failures、errors、skipped；直接运行 runner 时检查逐例状态、进程崩溃与最终状态。跨进程 Connector 恢复分别核对 seed 与 recover 的 PID。
- 以下为单台设备的应用全套入口。先将 `ANDROID_SERIAL` 设为已核实的专用模拟器序列号。真实账号、Connector 原包及模型服务按各自前提单独验证。物理 Root、OEM 生命周期、长稳和签名发布各有独立验收条件。

```bash
ANDROID_SERIAL="${ANDROID_SERIAL:?请指定已核实的模拟器}" ./gradlew \
  :app:connectedConsumerDebugAndroidTest :app:connectedDeveloperDebugAndroidTest \
  --no-parallel --no-configuration-cache
```

## 合并回归的观察点

- 用库 Lint 核查平台 API、WebView renderer 退出与资源归属。图片编码按原图有界缩放重试并释放中间 bitmap；法律声明按当前 locale 断言。QuickJS 在观察到 EXECUTE Binder 事务后取消，超时后检查进程回收与新实例。应用初始化按进程隔离主应用存储。[集成回归修复](../../bug-fixes/2026-09-05-main-integration-regressions.md)
- 会话切换按持久记录刷新 Provider，包括未绑定状态。Provider 设置保存后等待实际提交。模型 smoke 显式选择模型，文本探测检查 TextDelta，工具探测区分预算截断与有效响应。[分享草稿修复](../../bug-fixes/2026-09-05-share-draft-stale-provider-badge.md) · [探测预算回归](../../bug-fixes/2026-09-05-provider-probe-token-budget.md)
- 短 Turn 按 startId 确认前台启动后再停止。文件预览完整读取正文和 metadata 后统一发布，用同一滚动容器检查可见性。[前台服务回归](../../bug-fixes/2026-09-05-data-sync-cold-start-promotion.md) · [文件预览回归](../../bug-fixes/2026-09-05-file-preview-metadata-scroll.md)
- 深层 JSON 校验用显式容器栈检查嵌套上限；Accessibility 快照与动作核对同一有效窗口；模型回填检查完整有界载荷。写入已发布、执行后超时或输出校验失败时，核对待复核的副作用状态。[M10 收尾跟进](m10-closure-followup.md)

## 中断、恢复与原调用身份

三种模型协议分别覆盖收到响应头前和收到部分正文后进程终止。按审批等待、文件发布、QuickJS、CLI、PRoot、A2A 发送与查询的实际阶段，核对原调用、预算和审计。A2A 已知 Task ID 可显式查询，未知时保留未决状态。[后端阶段对应表](hxa102-boundary-audit.md)

浏览器与 Accessibility 在导航或点击生效后、返回前终止调用方，分别检查实际动作次数和模型回填。MCP 在远端进入 `tools/call` 后中断，检查 Continue 拒绝未核清的调用，原审批保持且远端无重复执行。CLI 按原 Job 非破坏性取回结果，App 持久保存后精确 ACK，再检查 Runtime 清理及离线回读。[CLI 恢复设计](cli-result-durable-recovery-gap.md)

## PRoot 结果持久化与恢复

- **提交与归属。** 判重、登记 PENDING、安装取消标记和 owner 死亡监听后才入队。用占队作业验证排队取消未执行命令，重复提交保持原 owner。检查终态释放监听与死亡回调并发时只解绑一次。在无有效前台继续路径时，调用方死亡取消原 Job。已有 stdout 只证明产生过输出。[Runtime 执行域](../../adr/runtime/001-execution-domains.md)
- **保存与传输。** Runtime 原子保存输出归档后再写调用方 PFD。分别注入归档写入中断、原子发布目标冲突和管道部分传输失败，检查临时文件清理、原目标内容与终态。首次传输失败时，按原 Job 取回已保存归档。
- **校验与确认。** 按原 Turn、ToolCall、Job、execution 和输入 manifest 核对归属，限量接收并严格校验 ZIP，以流式 SHA-256 回读私有归档。正常路径在工作区导入前保存，恢复路径重验已有登记。验证或保存失败时保留待核查状态，精确 ACK 只在回读成功后发送。ACK 响应丢失时保留可读结果与未确认状态，显式重试核对原 terminal commit。[PRoot 恢复专项](proot-result-durable-recovery-gap.md)
- **进程终止窗口。** 在 Runtime 已提交成功终态而 App 尚未消费时终止 App。恢复时分别在本地回读后、ACK 前，以及 ACK 已返回但 UI 尚未消费时再次终止。先从原 journal 核实确认时间，再从完整 ChatScreen 打开原会话检查结果。另以 RemoteException 注入 ACK 响应丢失。核对原 Job、输入、预算与模型请求数，防止重放。
- **只读查看。** 按原会话和调用定位卡片，检查 stdout、stderr、截断提示及文件路径、大小和哈希。区分尚未核查、确认未完成和已确认。Runtime 离线时从本地读取；查看及重试确认保持 Turn 与 Goal 状态。另覆盖正常完成和输出丢失待复核两条入口。

## Goal 完成证据与真实模型

条件绑定支持 SHA-256、UTF-8 字面包含、本地工具成功与人工复核。核对同一 Goal/run/Turn 的来源、条件绑定与内容完整性，显式 Continue 时重新验证，再在事务中结算。候选记录、暂存复核与模型自述均须经过该完成判定。[Goal 生命周期与完成条件](../../adr/goal/001-lifecycle-and-completion.md) · [HXA-102 完成记录](../../completion-records/HXA-102.md)

- 从 UI 创建 Goal、绑定条件、Continue 并审批 write、edit 或 PRoot 调用。核对实际字节、私有快照、模型收到的工具结果及 Goal/run 状态。Anthropic Messages 单独核对缓存输入计量。[计账修复](../../bug-fixes/2026-09-08-anthropic-cached-input-accounting.md)
- 在快照实际开始读取后取消或终止进程，重启检查暂停状态、调用、预算与快照可读性。分别覆盖复核暂存、录入和完成事务提交前后。[阻塞读取修复](../../bug-fixes/2026-09-08-goal-evidence-blocking-read-cancellation.md)
- 删除会话后逐文件核对内部订阅结果及 Goal 证据目录已移除。[私有产物删除修复](../../bug-fixes/2026-09-08-private-artifact-session-deletion.md)
