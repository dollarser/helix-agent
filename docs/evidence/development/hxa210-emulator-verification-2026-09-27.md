# HXA-210 模拟器专项

## 发现与修复

1. 目录身份曾误失效：NIO `creationTime()` 在 Android 无 birth time 支持时回退为 mtime，写入子文件后会被误判为不同目录。依据 [Android API 契约](https://developer.android.com/reference/java/nio/file/attribute/BasicFileAttributes)，不能将该回退值作为不可变身份。最终实现使用只读 fd + device/inode/allocation generation，不写用户目录；不支持该能力时明确拒绝。
2. API29 的 seccomp 会以 SIGSYS 终止 statx 调用，最终实现移除了该调用。
3. fixture 修正：提交可合法返回 Enqueued，测试等待实际请求与 durable Turn；异步来源加载需要等到状态出现后再断言布局。
4. 真进程恢复 fixture 初版误拼测试专用 Workspace 路径，修正为数据库隔离目录。产品没有自动删除隔离文件。
5. 实际 Job 补测发现旧输出导入权限代码直接比较 scope ID 与完整 binding reference；改为复用现有分类器的资源/子目录判断。测试显式区分 workspace DENY/external ALLOW 与 external DENY/workspace ALLOW，避免其他拒绝掩盖错误。新目录没有预设布局，Job fixture 须先创建选定的 output 父目录。

## 可复现入口

每组调用 `scripts/run-owned-emulator.py`，参数为 `--avd Helix_HXA210_API{29|36} --density-dpi 400 --port <独占偶数端口>`，应用路径 `app/build/outputs/apk/<flavor>/debug/app-<flavor>-debug.apk`，测试路径 `app/build/outputs/apk/androidTest/<flavor>/debug/app-<flavor>-debug-androidTest.apk`。consumer runner 为 `com.helix.agent.test/com.helix.app.HelixAndroidJUnitRunner`，developer runner 为 `com.helix.agent.developer.test/com.helix.app.HelixAndroidJUnitRunner`。

四组合使用 `--recovery-setup-class com.helix.app.chat.WorkspaceProcessRecoveryDeviceTest --timeout 900`；`--classes` 为以下逗号连接的完整类名：

- `com.helix.app.chat.WorkspaceBindingDeviceTest`
- `com.helix.app.chat.WorkspaceRequestBindingDeviceTest`
- `com.helix.app.files.ManualSafFileDeviceTest`
- `com.helix.app.ui.WorkspaceLayoutDeviceTest`
- `com.helix.app.chat.WorkspaceProcessRecoveryDeviceTest`
- developer 额外 `com.helix.app.proot.ProotMultiSessionDeviceTest#workspaceSwitchAndCleanupRespectRunningTerminal`

Job 专项不带 recovery setup，`--timeout 600`，classes 为 `com.helix.app.proot.WorkspaceJobDeviceTest` 和 `com.helix.app.proot.DetachedJobCollectionDeviceTest` 的 `realOutputImportHonorsNewDenialAndRetriesTheOriginalTarget`、`disabledOriginalToolCannotApplyDeferredOutput` 两个方法，各以 `类名#方法` 指定。每组 `--output` 必须为未存在的独立目录。

输出保存 `instrumentation.txt`、`recovery-setup.txt`（适用时）、`device-properties.json`、`artifacts.json` 与 `closed.json`；失败轮次另存 logcat/UI hierarchy。汇总入口为 `scripts/debug/2026-09-27/summarize-hxa210-devices.py`，要求每轮成功退出并验证相同 flavor 的最终 APK 身份一致。
