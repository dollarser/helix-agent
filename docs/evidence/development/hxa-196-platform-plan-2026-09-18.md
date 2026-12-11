# HXA-196 平台验证与核心实现计划

## 已确认的接缝

当前 `ProotJobClient.submit` 提交进程 Binder owner；`ProotJobOwners` 在其死亡时取消执行。现有普通通知不提供前台服务所有权。复用现有 Job journal、进程组终止、结果档案、哈希对账与有界日志，不改变同步 v2 工具语义。

## 本轮切片

1. 验证 developer 私有 `:proot` 进程的有界 `specialUse` 前台服务路径：前台启动、退后台、启动拒绝、owner 丢失、租期结束与正常停止。
2. 实现独立 detached 提交协议、持久 owner/租期绑定、单调时间限制、停止与完成竞态结算，以及原 Job 查询恢复。默认五分钟，最大三十分钟，剩余执行预算只能收紧。
3. 平台接线通过后才接入应用授权与任务投影；新启动不得改变同步 `bash`/`code.linux.run` 的最终结果语义，不自动唤醒模型。候选名称固定为 `code.linux.start`、`code.linux.status`、`code.linux.cancel`，仅在各自正式 schema 和授权接线完整后注册。

这次用户要求先推进平台与核心；HXA-196 整体完成仍须覆盖任务规定的产品接线与真机验收，不能用内核通过关闭整个任务。

## 核心实现边界

新增私有 `DetachedJob.v1` Binder 协议及 developer `:proot` 前台服务。提交前写入完整 session/turn/toolCall/job/execution/inputHash 绑定与不可续期租期；查询、取消要求原绑定，不提供枚举。重复提交复用原 Job，不延长租期。服务持有执行所有权，主进程死亡不直接取消 detached Job；Runtime 死亡仍按原 journal 标记 ORPHANED，禁止重放。

同一 Runtime 当前只接纳一个独立后台执行，已有普通 Job 或后台 Job 时拒绝并行启动。保留原同步工具及 Binder owner 语义。启动与取消共用原子接纳边界，取消和终态发布共用结算边界；租期使用单调时钟，剩余预算只能缩短租期。前台服务拒绝时不执行命令、不返回 accepted。

此层是应用内部执行契约，不是模型授权入口。`code.linux.start/status/cancel` 尚未注册；任务页投影、会话授权与预算适配、审批有效期、结果导入交互留到生产接线切片。日志与完成事件不自动唤醒模型。

调试验收 Activity 仅存在于 developerDebug，必须匹配 instrumentation 写入的单次私有令牌，只运行固定测试命令。它在宿主确认 Runtime PID 后仅对自身主进程发送 SIGKILL，避免 instrumentation 结束导致整包 force-stop。consumer 与 developerRelease 的 manifest/dex 均须排除此探针。

## 平台约束

Android 14+ 要求声明匹配的 FGS 类型；通用开发命令使用 `specialUse` 候选并说明用途，不借 `dataSync` 为任意计算保活。`shortService` 约三分钟的限制不满足已接受的五分钟默认租期。Android 12+ 后台启动仍受系统限制；禁止绕过拒绝或自动重试启动。

- [Android FGS 类型](https://developer.android.com/develop/background-work/services/fgs/service-types)
- [后台启动限制](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start)

核实日期：2026-09-18。平台可运行不等于渠道审核通过。只进入 developer；consumer 的最终 manifest/dex 排除必须验证。暂未连接真机，HOME/锁屏/Doze 的真机证据单列，不由模拟器替代。

## 验证要求

使用 HXA-196 的 G1～G4，新增 `ProotDetachedJobDeviceTest`，API29/36 各自新建独占模拟器。覆盖租期、重复提交、取消、启动拒绝、主进程/Runtime 死亡、结果读取不重放；保存制品哈希与退出记录。生产工具完整接线前不宣称模型可启动后台命令。

```sh
bash scripts/debug/2026-09-18/run-196-device.sh 29 5638 build/hxa196-core-api29-03
bash scripts/debug/2026-09-18/run-196-device.sh 36 5640 build/hxa196-core-api36-01
bash scripts/debug/2026-09-18/run-196-runtime-regression.sh
```

七项行为覆盖 HOME 后继续及结果哈希、重复不续期/跨绑定拒绝、剩余预算收紧至三秒、幂等取消、预算不足/并发拒绝、实际 START_FOREGROUND app-op 拒绝和 Runtime 死亡不重放。探针准备本身不算进程死亡通过；必须同时核对宿主 follow-up 的 `owner-death.json` 和 `closed.json`。两台主进程死亡后的原执行均生成非空输出哈希与 terminalCommit，exitCode=0。

## 提交前取消的持久化补修

核心切片 `01209bee` 后复核发现：取消先于实际提交时，内存 gate 已阻止启动，但清理尚未提交的 owner 后，同一身份重试仍可能被当作新请求。现改为先预留 journal 容量，取消胜出时写入无进程的 CANCELLED 终态，保留绑定和 terminalCommit；清理不删除该结果，后续重试只返回原终态。新增 JVM 用例从新建 store 重新读取并检查幂等取消，租期/取消专项合计 6 项。

```sh
./gradlew :runtime:proot-app:testDebugUnitTest :runtime:proot-core:test detekt :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest
bash scripts/debug/2026-09-18/run-196-cancel-regression.sh
bash scripts/debug/2026-09-18/run-196-runtime-regression.sh hxa196-cancel-regression
./scripts/check-all.sh --all
python3 scripts/verify-integrated-runtime-apks.py --build-type release
```

产品工具注册、会话授权/预算接线、任务投影以及真机 HOME/锁屏/Doze 仍未关闭。模拟器成功不证明 Android force-stop 后继续执行，也不改变 Runtime 死亡不重放的契约。
