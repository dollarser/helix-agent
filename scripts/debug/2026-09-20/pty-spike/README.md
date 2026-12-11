# HXA-197 私有进程 PTY 可行性探针

历史探针与当时未完成边界保留如下；后续生产实现和验收查[终端规范](../../../../docs/architecture/terminal.md)及[HXA-197](../../../../docs/completion-records/HXA-197.md)，不把本文“待生产”恢复为当前任务。

本目录是 Helix 自写的诊断源码，不参与生产构建。父目录的 `prepare-termlib-build-spike.py` 将探针源码复制到构建目录，同时复制工程当前的 proot-core、Android 安装器、锁定资产和已包内 loader。组件编译探针与本 PTY 探针在同一 APK 中，但 PTY 测试不调用 termlib，不证明渲染或产品已接线。

使用 `posix_openpt`、`fork`、`setsid`、`TIOCSCTTY`、`dup2` 与 `execve` 启动 shell（早期为系统 shell，当前为锁定 PRoot 内的 Alpine shell）。child 的 fork/exec 之间不调用 JVM；Service 非导出、运行于 `:pty`，测试校验 PID 与 instrumentation 主进程不同。失败路径终止并回收直接子进程/进程组，关闭 master。它不是生产会话管理器，不接受任意命令参数，也不暴露 Agent 工具。

## 执行

先运行父级准备脚本；在工程根通过 `scripts/with-host-slot.py` 包装以下 Gradle 命令：

```sh
./gradlew --project-dir build/hxa197-termlib-build-spike assembleDebug assembleDebugAndroidTest
```

再通过同一 slot 包装 `python3 scripts/run-owned-acceptance-emulator.py`，参数如下（每次换未使用输出目录和空闲偶数端口，范围 5554～5682）：

```sh
--avd Helix191_API29 --port 5618 \
--apk build/hxa197-termlib-build-spike/build/outputs/apk/debug/termlib-compatibility-probe-debug.apk \
--test-apk build/hxa197-termlib-build-spike/build/outputs/apk/androidTest/debug/termlib-compatibility-probe-debug-androidTest.apk \
--classes com.helix.spike.termlib.PtyProbeTest \
--runner com.helix.spike.termlib.test/android.test.InstrumentationTestRunner \
--output build/hxa197-pty-api29-v5
```

runner 拒绝现有设备并在 finally 关闭自己启动的进程；证据保存 APK 哈希、instrumentation 文本和 closed.json。

## 证据与限制

系统 mksh 配置会覆盖 PS1。探针在启动后显式设置 PS1 并关闭 shell 行编辑模式，等待命令输出后的提示符才发送下一项。这是**规范模式的内核 PTY 探针**，不能据此声称默认交互编辑已验收。

## Ctrl-C 补验（v8）

新增 `sleep 30` 前台命令，先通过 `tcgetpgrp` 确认终端前台已离开 shell，才发送字节 `0x03`。随后等待 shell 提示符，检查 `$?=130`、原环境变量仍在、前台命令 PID 已不存在，再执行 EOF 并回收 shell。不是直接向命令 PID 发送 SIGINT 来替代键盘输入。

读取预算使用 CLOCK_MONOTONIC 的 10 秒期限，避免逐字符回显提前耗尽读取次数。在 fork 后、exec 前清空子进程信号屏蔽集合，并将 INT/QUIT/TERM/HUP/CHLD/PIPE/TSTP/TTIN/TTOU 恢复默认。父 JVM 不改动信号状态。

## 锁定 PRoot 补验（proot-v3）

`PtyRuntime` 使用当前生产 RootFsInstaller、RuntimeLock 与 ProotRuntimeInstaller 在探针自己的数据目录安装资产，校验 APK 中可执行 loader 与安装后锁定 loader 的哈希一致。没有 adb 代解包、借用另一个应用的安装状态或 Root 权限。JNI 在 fork 前构造有限长度的路径，复用 `/system/bin/linker64`、PRoot、LD_LIBRARY_PATH、PROOT_LOADER、PROOT_TMP_DIR 启动链，并映射探针私有临时目录和 Workspace；不证明产品真实 Workspace 映射。

直接子 PID 是 tracer，不能用它判断 shell 前台组是否切换。在提示符后以 `tcgetpgrp` 记录 shell 的真实组，再等待命令的不同前台组。

构建命令同上；安装器首次增加 serialization 依赖时仅在独立探针内生成锁/校验 metadata，生产文件未改变。

## 行编辑与真实 Python REPL（repl-v1）

当前探针已撤掉 `set +o emacs; set +o vi`，保留 Alpine shell 的正常行编辑，只设置可识别提示符。输入含实际 DEL 字节的命令，将 `oX` 编辑为 `ok` 后执行，检查最终输出。随后真正启动包内 `python3 -q`，等待 Python 提示符，分次输入赋值和带中文的打印命令；验证变量保持与结果 42，Ctrl-D 离开 Python 后验证原 shell 的环境变量，再 Ctrl-D 退出 shell。没有以 `python -c` 或 mock REPL 代替。

这证明 PTY 字节输入和真实程序交互，不证明 Android IME、可视终端和屏幕重建。

## 后台作业与显式关闭（close-v3）

新增独立用例：在交互 shell 提示符启动 `sleep 30 &`，核验 PID 属于该 PTY 的内核 session，但作业进程组与 tracer 不同；另 fork 一个独立 session 的哨兵，关闭终端后它必须仍活着。它是内核进程隔离检查，不是完整生产 Job owner 交叉验收。

- close-v3 保留 tracer，枚举当前内核 session 中的作业组，发送信号前重查 PID 的 session/group；跳过 tracer 自身组，终止作业后等待 tracer 退出，再验证后台 PID 不存在。独立哨兵必须仍存活，由测试 finally 另行终止并 waitpid。

**生产接线限制：**只杀最初进程组不能证明交互终端无后台执行；异常 tracer/服务死亡必须保留未知执行与占用，直到可信对账。探针的枚举是活 tracer、受控单个后台作业的可行性证据，不是完整生产清理算法；仍需稳定身份/start-time 绑定、扫描/并发派生边界、超时升级、异常死亡及独立真实 owner 回归。主动另建 session 的任意程序未覆盖，不作“任意后代全部回收”承诺。不要扩写这段同步探针作为生产 Binder 会话服务。

## 组件 native 解析与 OSC（renderer-v3）

新增 `RendererProbeTest`：真实创建固定版 termlib emulator，逐字节输入含中文的 OSC 133 命令输出，读取最终内容核对 UTF-8；在有焦点的 Activity 中设置非敏感剪贴板哨兵，输入 OSC 52 写入和查询，等待实际主线程队列处理后确认剪贴板未改变；核对 resize 的公开尺寸。Activity 只是获得系统剪贴板访问所需焦点，不是终端 Compose 界面。

组件工厂签名包含 Compose `Color`，但 Maven 将 graphics 发布为 runtime-only；缺少编译类型时，探针会生成 boxed `create$default` 调用，与 AAR 中实际 `create-0quPzfM$default` 不符。显式加入同 BOM 的 graphics 编译依赖。独立探针的 Kotlin 编译器由 AGP 提供（锁记录 2.2.10），不将它冒充主工程 Kotlin 2.3.21/Compose 完整迁移验收。

## 组件释放是接入前待修项

固定源码 `TerminalEmulator` 无公开 close/dispose；实现以 `TerminalNative(this)` 建立 native 实例，C++ `NewGlobalRef(callbacks)` 持有 emulator，析构时才 DeleteGlobalRef。内部 TerminalNative 有 close/finalize，但公开调用方无法按会话关闭；Compose 的 DisposableEffect 只隐藏 IME。此引用链不能靠公开 API 或默认 GC 实现可核验的会话释放。当前测试仅创建一个 emulator，结束 owned 进程不等于证明会话资源回收；尚未做堆增长量测。

## 固定源码显式释放补丁（close-component-v3）

先执行父级准备脚本，再执行 `prepare-termlib-close-probe.py`。后者校验原 tar SHA，解包到忽略目录，保留 Apache-2.0 与 bundled MIT 许可证，以唯一锚点应用本地修正；不修改发布 AAR、不反射内部字段、不导入源码到生产模块。独立构建改用 `:patched-terminal`，Kotlin/Compose 插件固定 2.3.21，graphics 作为公开 API 依赖。生成锁与校验 metadata 的命令仍仅作用于独立工程。

补丁增加 public `close()`：约定调用方先停止生产者并移除视图，在 callback looper 调用；排空已接收键盘任务，在 damage lock 下关闭图片策略、清除该 Handler 的回调和图片缓存、关闭 native；后续显示快照看到 closed 即返回。重复 close 幂等，关闭后 native 输入明确拒绝。这个约定不承诺调用方继续并发输入时仍能自动建立关闭边界，生产 owner 必须履行停止/卸载顺序。

新增 `TerminalCloseProbeTest` 连续创建并关闭 20 个对象，检查两次 close、关闭后写入拒绝和全部弱引用进入 ReferenceQueue。统计队列时避免读取 referent。

原始 0.2.1 的 public API 缺口仍存在，补丁版本尚未生产采纳；补丁验证不是宣称 Maven AAR 已修复。下一步验证实际 Compose 视图、IME、detach/attach 与关闭顺序，然后完成组件/目录/租期契约及生产接线。

## Compose 视图、IME 与卸载（view-v11）

`TerminalViewProbeActivity` 使用与 Helix 相同的 `Theme.Material.Light.NoActionBar` 基础主题、系统栏/IME 边距和明确的浅色状态栏标志。`TerminalViewProbeTest` 显示真实组件和软键盘，经实际 `InputConnection.commitText` 提交中文并核对 UTF-8 回调；卸载视图后输入合成内容，再挂载核对画面保留。它不连接 PTY，中文提交不是人工拼音键盘操作，也不证明 Activity 重建或进程恢复。

仅检查 callback 会产生假绿：组件的 IME 回调表示显示/隐藏请求，不保证系统键盘已显示，dispose 后也不保证回调更新。因此测试读取真实 `WindowInsetsCompat.Type.ime()`；稳定截图检查绿色字形，并在稳定布局后核对终端不覆盖系统栏/键盘。合成输出隐藏闪烁光标，避免将正常闪烁误判为布局不稳定。截图由 `capture-terminal-probe.py` 从测试缓存归档，无用户内容。

复现：按上述固定源码 close 准备顺序构建（首次更新独立工程锁/校验 metadata），沿用 owned runner 参数，将 classes 设为 `com.helix.spike.termlib.TerminalViewProbeTest,com.helix.spike.termlib.TerminalCloseProbeTest,com.helix.spike.termlib.RendererProbeTest,com.helix.spike.termlib.PtyProbeTest`，增加 `--after-script scripts/debug/2026-09-20/capture-terminal-probe.py`，选择空闲端口和新输出目录。使用共享 host slot。

仍待生产工作：实际 renderer↔PTY 有界传输、长输出/粘贴压力、Activity 重建、会话 owner/异常死亡/关闭对账、Workspace 映射及人工租期契约。当前只是候选组件设备证据，不是 HXA-197 完成或生产 SDK/Compose 升级证明。

## 源码目录与完整门禁

探针现位于 `src/main`、`src/androidTest` 的真实包目录，准备脚本仍复制到独立忽略工程，不加入生产构建。回收诊断局部标记显式 GC 的测试用途，要求 20 个对象全部回收。
