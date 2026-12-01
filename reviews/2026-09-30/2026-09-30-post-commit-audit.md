# 提交后独立复审：取消、执行退出与结果确认

## 2026-09-30 继续优化：F1～F6 实施记录

以 `d9bac501` 为复审基线，六项修复及其主机回归如下。

### 已实现的修复与后置条件

| ID | 修复 | 回归与约束 |
| --- | --- | --- |
| F1 | 每个 Job 在 worker 启动前持有 `SubscriptionCancellation`；模型对象和实际 HTTP Call 的迟到登记都继承停止意图，停止后不再进入新模型请求。删除全局 `activeModel`/旧 `cancelExecution` 取消入口，生产与测试复用同一登记路径。 | 原 `PostCommitCancellationAuditTest` 的取消后请求数仍断言为 0；PENDING 取消、流式输出/编码时取消、资源只关闭一次和下一任务不继承旧取消均保留。 |
| F2 | `ProotJobAwaiter` 将用户 Stop 与纯等待超时分开；轮询前后、休眠中断和查询抛中断时向原 Job 投递一次取消。控制绑定前暂时清除中断标记，结束后恢复；取消失败返回未确认而不是已退出。 | 原身份查询/取消、晚到回包、查询异常、普通完成、纯预算耗尽和非法参数；Linux 工具继续核验 job/execution/input 哈希，未证明退出不释放持久占用。 |
| F3 | `ProotProcessOwner` 在 `Process` 创建后立即接管，不依赖 PID、日志线程或 watchdog 初始化成功；终态发布读取这个实际 owner。失败清理等待真实退出，进程组停止失败仍尝试原 Process 停止。 | 无 PID、启动后初始化失败、group kill 失败、底层 destroy 返回但仍存活，以及启动被拒绝；不能把发送停止当成退出证明。 |
| F4 | 本地输出与 Runtime ACK 分开。`CliResultAckQueue` 在首次 ACK 前原子保存待确认身份；`SubscriptionAcknowledgements` 在应用重开及新确认请求时驱动有界重试，独立于聊天页面是否显示输出。完整终态身份和确认时间戳匹配后才删除待确认项。 | 实际 Runtime Store/Runner 与 host queue 组合测试覆盖 ACK 已落盘但回包丢失、队列重新打开、不重新生成输出，以及 128 条满 Journal 的确认清理后恢复容量；异任务、异输出、缺确认戳与损坏/错命名文件都不能清除证据。 |
| F5 | CLI Store 改用同目录临时文件、文件刷盘与 `ATOMIC_MOVE`，移除 rename 失败后的原地覆盖复制。 | 原子替换失败保持旧字节不变，新目标保持不存在；正常替换可重新读取。未提交请求的已知临时记录可回收，未知文件仍保留。 |
| F6 | CLI journal 在读前检查文件类型/长度，打开时不跟随符号链接，最多读取现有 8 KiB 上限加一字节，再进行严格 UTF-8 和 Codec 结构校验。 | 精确上限、读取期间增长、超大稀疏文件、无效 UTF-8、目录与符号链接。此限制只针对小型记录，不重新引入模型输出大小配额。 |

### 补齐的跨层问题

取消只在任务状态锁内提交停止意图并捕获原资源，实际 `close()` 在锁外执行，避免关闭过程等待 worker、worker 又等待状态锁的死锁。关闭 Runner 后拒绝新提交，旧取消完成不能关闭后续任务的资源。

恢复 UI 不再把 `output != null` 当成 ACK 成功；确认失败可以重试，Runtime 暂时不可用时仍展示已经验证的本地输出，不同时标成输出丢失。ACK 文件中合法但与文件名不一致的 jobId 在传输前拒绝。

PRoot 的执行占用检查复用同一辅助函数，资源退出清理和日志结束独立；确认恢复独立于 Provider 创建/能力探测。修复不修改全局 detekt 阈值，不新增依赖、不放宽审批、不重放原命令或模型请求。

### 本次验证

**最终联合门禁退出码 0，BUILD SUCCESSFUL（2m 43s；1013 个任务，104 executed / 909 up-to-date）。** 四个 Runtime 模块曾单独强制重跑，86 个任务全部 executed；随后增加查询中断与 App ACK 组合回归，最终联合命令重新执行受影响套件，其余兼容结果由 Gradle 复用。不是全部用例在最后一次命令中强制重跑。

```bash
python3 scripts/with-host-slot.py -- ./gradlew \
  test detekt spotlessCheck \
  :app:lintConsumerDebug :app:lintDeveloperDebug \
  :app:compileConsumerDebugAndroidTestKotlin :app:compileDeveloperDebugAndroidTestKotlin \
  :runtime:quickjs:compileDebugAndroidTestKotlin :runtime:cli-client:compileDebugAndroidTestKotlin \
  :runtime:proot-app:compileDebugAndroidTestKotlin \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest \
  --continue --configure-on-demand --no-configuration-cache --console=plain
./scripts/check-all.sh --source
```

源码门禁退出码 0：654 Markdown、215 HXA、35 当前 ADR；835 个生产源码参与 i18n 检查，base/en/zh-rCN 1850 资源键一致，secret scan 通过。`git diff --check` 通过。可选 Spike 集合未启用，未运行 release 门禁。

| 精确测试报告范围 | tests（含 skipped） | failures / errors | skipped |
| --- | ---: | ---: | ---: |
| App Consumer Debug | 993 | 0 / 0 | 4 |
| App Developer Debug | 1045 | 0 / 0 | 4 |
| CLI App | 141 | 0 / 0 | 0 |
| CLI Client | 54 | 0 / 0 | 0 |
| PRoot App | 12 | 0 / 0 | 0 |
| PRoot Client | 31 | 0 / 0 | 0 |

本次聚焦 **8 个测试类、27 个独立主机回归用例，全部通过且无跳过**：PostCommitCancellationAuditTest（3）、SubscriptionCancellationTest（2）、SubscriptionAckIntegrationTest（2）、CliJobRecordFileTest（4）、CliResultAckQueueTest（3）、ProotProcessOwnerTest（3）、ProotJobAwaiterTest（8）、SubscriptionAckCollectionTest（2）。最后一个在 App 两渠道共享运行，只计一次。原取消反例由红变绿，关键断言仍是取消后请求数 0；还保留了旧的取消/编码/结果清理回归。

统计入口：`scripts/debug/2026-09-30/summarize-post-commit-fixes.py`，读取精确 `build/test-results/<task>`，报告保存在忽略目录 `build/post-commit-fixes-2026-09-30/host-summary.json`。历史测试缓存与最终增量复验分别记账，不把 App 两渠道共享用例相加为独立场景。

双渠道 Debug APK 与 AndroidTest APK 构建目标通过，制品位于 `app/build/outputs/apk/` 的 consumer/developer 对应目录；未安装或执行设备用例。所有本次验证 Job 已正常结束，代码和文档未提交/未推送。

### 未验收的环境边界

设备、真实模型/订阅账户均为 **not requested**。本次没有启动模拟器、使用真机、运行 instrumentation 或消耗真实服务额度；AndroidTest 编译与 APK 构建不是设备通过。实际 Binder 阻塞、主进程骤停、断电/OEM/Doze、未受控子进程与远端已受理动作仍需各自证据。

已持久化的 ORPHANED 不因随后某个 Process 退出而改成成功；同启动周期内缺少完整退出证明仍保留物理占用与 UNKNOWN。ACK 重试有界，持续不可用时保留待确认项，待后续恢复触发或应用重开再观察；不承诺永久故障下无限重试或固定时间恢复。

同步 Binder 调用在原生层极端阻塞时，外层轮询期限无法保证单次 IPC 及时返回。该条件仍待设备故障注入验证。
