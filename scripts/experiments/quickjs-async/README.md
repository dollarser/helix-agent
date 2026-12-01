# QuickJS Promise continuation 宿主实验

```bash
bash scripts/experiments/quickjs-async/run.sh
```

需要 JDK 17+、Clang/Clang++、Python 3 和网络。脚本校验桌面 Maven 产物与 Zipline 1.27.0 源码归档的 SHA-256。先运行发布版 JNI，再从同一版本的源码编译含 `PendingJob.cpp` 的实验库，用原版 JVM 类运行同一探针。它通过实验 JVM 的 classpath 选择库。所有编译和加载产物留在临时目录，退出时清理。已在 macOS arm64 运行。

两个 Java worker 同时在途。owner 线程先交付 B 再交付 A，所有解释器调用都留在此线程。发布版连续执行 32 次空求值后，仍只有两条交付记录。实验 JNI 每次调用 `JS_ExecutePendingJob` 至多执行一个 job。断言覆盖以下边界。

- 第一轮 `.then` 在 I/O 完成前运行。B 已交付且队列已空时，根 Promise 仍为 pending。
- A 交付后，`await Promise.all` 恢复，根 Promise 兑现为 `{"values":["A","B"]}`，结果保留提交顺序。
- 宿主拒绝 Promise 后，异步函数的 `catch` 得到拒绝原因。
- 单个 continuation 内的无限循环由引擎中断处理器结束。无限微任务链在 32 个 job 后将控制权交还 owner。32 是测试批量，不是产品超时。每个探针 JVM 另有 30 秒的外部保护。

Playwright 的 `browser_evaluate` 等待脚本结果兑现再返回。QuickJS-NG 的宿主循环显式执行 pending jobs。这分别提供工具完成判据和引擎驱动的对照。[Playwright 工具实现](https://github.com/microsoft/playwright/blob/a804c193562095b0da20e5d4679fa87e4c8e5563/packages/playwright-core/src/tools/backend/evaluate.ts#L49-L64) · [QuickJS-NG 执行循环](https://github.com/quickjs-ng/quickjs/blob/19e32e1061a940afcd130005da7fa21c6e8458ef/quickjs-libc.c#L4878-L4904) · [固定 Zipline JNI 源码](https://github.com/cashapp/zipline/blob/48bbe69e9a9841ab206eb2dc13f9e566890f367b/zipline/native/quickjs-jni.cpp)

## Android ART 与 JNI 对照

设置 `ANDROID_HOME`，使用项目固定的 NDK 28.2.13676358、build-tools 36.0.0、platform 36 和 JDK 17+。独立脚本构建两个 64 位 Android ABI 的实验共享库，并以 D8 打包同一个 Java 探针和官方 AAR 中实际执行的 Zipline 类。原版 JNI 直接取自校验过的 AAR。构建结束会打印产物目录。

```bash
bash scripts/experiments/quickjs-async/build-android.sh
```

在已明确分配的 API 36+ 项目模拟器上，传入其 serial、AVD 名和上述产物目录。runner 核对身份、ABI 和传输后的 SHA-256，在 `/data/local/tmp` 的独立目录以两个有外部超时的 `app_process64` 分别运行原版和实验 JNI，退出后清理本次目录。

```bash
bash scripts/experiments/quickjs-async/run-android.sh "$serial" "$avd" "$probe_build_dir"
```

2026-11-30：两个 ABI 的 ELF 均通过架构、JNI 导出、16 KiB LOAD 对齐与依赖检查，动态依赖只有 `libc.so`、`libdl.so`、`libm.so`。API 36 的 arm64 专用项目模拟器实际通过发布版和实验版对照，观察到上述根结果、拒绝与中断边界。x86_64 本轮只验证构建和 ELF。产物及设备输出位于 ignored `build/quickjs-async/`。

此实验复用固定版本内部的 context 访问器与 C++ 类型，在同一实验库中联编。Android 产品集成仍需受维护的宿主入口、原会话绑定的异步子调用、撤销与执行退出、根结果有界结算，以及应用隔离／原生两个进程的设备验证。实验的可观察状态和错误处理供断言使用。应用公开的同步函数体契约继续生效。
