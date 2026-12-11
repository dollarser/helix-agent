# HXA-197 会话记录与 PRoot 关闭路径

日期：2026-09-20。范围为终端持久记录、原生关闭请求及设备检查；产品会话 owner、Binder、租期计时、Workspace 入口和终端 UI 尚未接线，不关闭 197。

## 持久记录

`PtySessionOrigin` 保存手动 Session/generation/execution、Runtime generation、原目录和时间/开机观察，不伪造 Agent Turn/ToolCall，也不授予目录权限。`PtySessionRecord` 把执行阶段、停止原因、停止证明、退出码和宿主已对账标志分开。

- STARTING 必须在 fork 前落盘；恢复遇到 STARTING，即使没有 PID，也按可能已启动处理。`runtimeLost` 变为 UNKNOWN，不自动启动 shell、不自动证明停止。
- PID 与 start ticks 一起记录。取消先到、fork 随后成功时，补记 PID 保留 CLOSING 与原取消原因，不回退 RUNNING；原目录、身份和已保存 PID 身份不能被覆盖。
- NEVER_STARTED 只供仍掌握启动事实的 live launcher 使用；进程树退出证明不能由 EOF、leader 退出或信号发送成功替代。
- 明确设备重启时保存严格增加的开机次数，UNKNOWN 继续保留，不捏造退出码。缺失、相同或倒退的开机观察不产生停止证明。没有停止证明不能确认结算；停止事实一旦保存，只能追加已对账标志。

`PtySessionStore` 是 Runtime 进程内唯一写入面，跨 wrapper 共用锁并执行完整记录 CAS。采用版本化二进制记录、临时文件/fsync/原子替换；不提供非原子 copy 回退。最多 128 个记录、单个最多 32 KiB；读入与解码均有界，未知版本、非法布尔/枚举、截断、尾随内容、错误身份或损坏目录抛错，不按“无记录/空闲”处理。容量耗尽不淘汰未知或未对账记录；只能删除完全匹配且已对账的记录。

记录中不保存输入/终端输出、凭据或 shell 内存。跨进程只有 Runtime 写入，应用占用仍由既有 `ExecutionOwnership` 独立持有；本存储本身不释放它。记录里的 deadline 只是已有启动契约的字段，**不是已实现租期计时器或已选择产品默认租期**。 `PtySessionStoreTest` 覆盖缺少 PID、重启证明、取消与启动竞争、旧 CAS、记录损坏和并发写入。

## 复用锁定 PRoot 的关闭机制

[Termux 包构建](https://github.com/termux/termux-packages/blob/master/packages/proot/build.sh)当前版本为 `5.1.107.92`，对应上游 tag `v5.1.107.92`，解引用 commit `7266fb3e8516535682f5a9c8f3a7e70f6506eddb`，与包内锁定版本一致。APK 内二进制包含 `--kill-on-exit` 选项；实际行为另由下列设备证据验证，不仅凭字符串推定。

该固定源码的 [event.c](https://github.com/termux/proot/blob/7266fb3e8516535682f5a9c8f3a7e70f6506eddb/src/tracee/event.c) 为 SIGQUIT 安装清理 tracee 的处理路径，并继续通过事件循环退出；[tracee.c](https://github.com/termux/proot/blob/7266fb3e8516535682f5a9c8f3a7e70f6506eddb/src/tracee/tracee.c) 实现所跟踪进程的清理及 kill-on-exit 行为。源码仅用于阅读，不复制进 Helix。

- 设备启动参数加入 `--kill-on-exit`，验证 shell 正常退出时结束其后台 tracee。
- 新增生产内部 `requestProotExit()`，向原未回收的 tracer PID 发送 SIGQUIT。仍由现有同步包装避免使用已回收 PID，**返回仅代表请求已发出**，不能据此更新停止证明。
- 新测试同时创建普通后台 `sleep`、经 fork/setsid 进入其他 session 的 Python 子进程，以及与 PRoot 无关的系统进程哨兵。正常 Ctrl-D 与前台命令运行时的 SIGQUIT 分别验证 tracer 正常退出、所建作业 PID 消失、哨兵存活。

这替代此前“扫描 session 的各进程组”探针作为后续关闭实现方向；不把杀 tracer 初始组当成完整关闭。尚需在生产 owner 中处理启动早期尚未就绪、I/O 故障、tracer 被强杀、租期到期和真正进程死亡。缺乏停止证明时保留 UNKNOWN/占用；不声称 PRoot 是隔离边界或任意恶意共享 UID 程序均可完整回收。

## Runtime 会话工作线程接线

新增 `ProotPtySession`，将持久记录、单写输入连接、有界输出和原生进程接到同一个后台工作线程。创建时先保存 STARTING；启动前取消产生 NEVER_STARTED；fork 后保存 PID/start ticks；部分写保留当前块未写后缀。detach 不终止 shell，输出持续 drain，resize 合并为最新尺寸。deadline 到期请求停止，不自动续期；产品默认租期与空闲策略仍待服务接线确定。

主动关闭先保存原因并关闭输入，观察原 PRoot PID 的 SIGQUIT handler 已安装后请求清理。仅锁定 PRoot `--kill-on-exit` 的正常事件循环退出可用于进程树停止证明；退出后继续读取到 EOF，防止末尾输出丢失。异常或关闭超时保留 UNKNOWN，fallback 杀初始组不产生停止证明，也不释放宿主执行占用。调用方必须提供该固定 PRoot 启动路径；本内部 worker 不是任意 executable 的通用退出证明器。

## 复跑入口

- `./gradlew spotlessCheck`
- `./scripts/check-all.sh --all`
- `./gradlew :app:assembleDeveloperDebugAndroidTest`
- `python3 scripts/verify-integrated-runtime-apks.py --build-type release`
- `./gradlew detekt :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest`
