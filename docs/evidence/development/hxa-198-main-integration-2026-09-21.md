# HXA-198 main 整合与真实主进程恢复

日期：2026-09-21。所有者授权先合并再由协调者收尾，`main` 从 `d5645774` 快进到 `14cfbb44`；小模型准备切片与双手动终端实现一并保留。本记录只覆盖本次整合，199 长稳、206 产品集成及196真机豁免不因此关闭。

## 发现与修复

首次普通应用页面测试在“新建终端”失败：页面传入当前目录，而 `DeveloperManualTerminal` 与 `ProotTerminalHost` 都拒绝已有终端使用的目录。先前不同目录的服务测试没有覆盖这个产品入口。

依 accepted ADR-RUNTIME-002，两个手动会话共享 UID/文件系统；独立 shell、cwd/env 与输出不要求目录路径互斥。移除两处同目录拒绝，保留最多两个会话、逐会话单写、Agent 执行互斥、租期、停止证明和显式结算。设备测试新增同目录两会话成功、第三会话拒绝的回归。首轮在 API29 上失败。

20次生命周期测试同时输出实际 PID、FD 与线程起止值；每个 shell 结束后检查 PID 不存在。FD 差值上限15、线程差值上限10是短测容差，不是长稳结论。

设备回归还发现测试竞态：shell重定向先创建空文件再写入，测试只等待文件存在会偶发读到空串。改为有界等待预期内容，保留最终相等断言；没有放宽产品结果要求。旧单终端测试的第二会话拒绝断言更新为第三会话拒绝，保留原重连/租期/结算检查。

## 可复现入口

重型命令均通过 `python3 scripts/with-host-slot.py --` 串行运行。

- `./gradlew spotlessCheck :app:assembleDeveloperDebug :app:assembleDeveloperDebugAndroidTest`
- `./scripts/check-all.sh --all`
- `python3 -m unittest discover -s scripts/tests -p 'test_*.py'`

在独占的 API 29 和 36 模拟器上先运行多会话与单会话服务测试，再从普通应用页面启动终端，由宿主向应用主进程发送 SIGKILL。

宿主分别经页面新建两个终端，记录两个shell PID、各自环境变量和启动计数；杀死主PID后，确认Runtime PID与boot_id不变，再从新主PID连接两个原shell。最后先结算第一个，再结算第二个，检查共享执行占用释放。无Agent PTY输入工具、Root应用授权或命令自动重放。

## 复跑入口

- `python3 scripts/debug/2026-09-20/run-terminal-page-gates.py "hxa198-runtime-$(date +%s)" --runtime-only`
- `./scripts/check-all.sh --source`
