# HXA-197 输入、压力与进程恢复收口

日期：2026-09-20。本记录补齐单手动终端的生产页面压力、运行中租期及实际进程死亡对账；交付范围见[完成记录](../../completion-records/HXA-197.md)。

## 发现与修复

普通应用页面通过真实逐键事件输入 `. recover.sh` 时，原 UI `Channel<ByteArray>(4)` 把容量绑定到了事件数量，短命令也会拥塞。截图显示命令被截为 `. recove.`，页面同时提示输入拒绝。此前一次 `InputConnection.commitText` 提交整段文本的测试没有暴露此问题。

新增 `TerminalInputQueue`：32 KiB 固定字节环、合并小事件、单写者每批最多 8 KiB，另有一个在途批次。单次超过 8 KiB 或超过剩余容量整块拒绝；关闭丢弃尚未提交的 UI 输入；失败/未知输入不重发。两个主机测试覆盖逐字节中文/命令顺序、环绕、容量、复制隔离、大粘贴及关闭。Runtime 原有 32 KiB/64 块输入边界不变。

## 页面压力与恢复方法

- 退出终端页面后持续输出超过环形缓冲容量的中文文本，重连时检查缺口提示、尾部标记和原环境。用 InputConnection 提交超限输入，再用 Ctrl-C 中断前台命令并检查退出状态。
- 等待长命令进入 RUNNING 后让租期到期，检查进程退出、停止原因和显式结算前保留的 owner。
- 从 Files 页面启动终端，单独终止应用主进程，再连接原 shell，核对 Runtime 身份、启动周期、环境及启动次数。单独终止 Runtime 后检查 UNKNOWN 和同一启动周期内的结算限制，重启设备后显式结算并检查命令未重放。

## 复跑入口

- `./gradlew spotlessCheck`
- `./gradlew :app:assembleDeveloperDebugAndroidTest :app:testDeveloperDebugUnitTest detekt`
- `./gradlew :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest`
- `./scripts/check-all.sh --all`
- `python3 scripts/with-host-slot.py -- python3 scripts/debug/2026-09-20/run-terminal-page-gates.py "hxa197-pressure-$(date +%s)" --runtime-only`
