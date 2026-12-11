# JNI 弱引用与系统 Binder 释放路径追踪

本页记录 JNI 引用配对与 Binder 释放链的诊断方法。

## JNI：实际创建/删除配对

诊断 agent 通过 JVMTI 替换测试进程的 `NewWeakGlobalRef` / `DeleteWeakGlobalRef` 函数入口，原调用保持执行；按弱引用句柄配对，记录 Java 类签名、native 模块相对地址及调用栈。只观察附加后的调用，不代表进程启动以来全部引用。两台设备均先延迟 10 秒供附加，再执行 400 轮，不主动触发 GC。

从实际安装 APK 的 DEX 确认，API29 的 `LG8;` 和 API36 的 `LWV/T6;` 都继承 `org.chromium.android_webview.AwContentsIoThreadClient`，并持有外部 `AwContents` 字段。因此这次记录的是具体残留对象类型，不是根据崩溃时最后一次分配猜测。

### 源码所支持的机制

对应版本的 [Chromium 91 IoThreadClient 源码](https://chromium.googlesource.com/chromium/src/+/91.0.4472.114/android_webview/browser/aw_contents_io_thread_client.cc) 与 [Chromium 133 IoThreadClient 源码](https://chromium.googlesource.com/chromium/src/+/133.0.6943.137/android_webview/browser/aw_contents_io_thread_client.cc) 均在 updater 初始化时按存在的 main frame 登记 client；`RfhToIoThreadClientMap::Set` 向 frame-tree-node 与 render-frame-host 两张映射复制弱引用，`Erase` 由 `RenderFrameDeleted` 回调驱动。

[Chromium 133 RenderFrameHostImpl](https://chromium.googlesource.com/chromium/src/+/133.0.6943.137/content/browser/renderer_host/render_frame_host_impl.cc) 的销毁路径仅在 renderer frame 曾创建时发送该删除通知。IoThreadClient 的 `WebContentsDestroyed` 不遍历清理上述两张 RFH 映射。

尚未构建修补后的 Chromium，也没有完整符号化该发行库；最终源码级修复仍需验证。不能直接把“销毁前强制导航”变成产品补丁：它可能增加网络、生命周期和取消行为；简单跳过未 live frame 的登记也需要验证首个请求拦截语义。下一步应审查两张映射的所有权与销毁清理，再在修补版和生产关闭/取消路径验证。

## Binder：系统代理回收决定客户端引用释放

ART 的 [Android 10 SignalCatcher](https://android.googlesource.com/platform/art/+/android-10.0.0_r1/runtime/signal_catcher.cc)、[Android 16 SignalCatcher](https://android.googlesource.com/platform/art/+/android-16.0.0_r1/runtime/signal_catcher.cc) 说明 SIGUSR1 会触发 GC。系统侧强制 GC 仅用于独立干预实验。

### 释放链

1. [AutofillManager](https://android.googlesource.com/platform/frameworks/base/+/android-10.0.0_r1/core/java/android/view/autofill/AutofillManager.java) 为查询构造 `SyncResultReceiver`，它是本地 `IResultReceiver.Stub`；系统服务向该回调返回结果。
2. system_server 的 [BinderProxy](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/java/android/os/BinderProxy.java) 使用弱引用代理表及 native allocation 注册清理。native 数据中的 `sp<IBinder>` 在清理前仍持有 Binder 代理。
3. [BinderProxy_destroy / JavaBBinder](https://android.googlesource.com/platform/frameworks/base/+/android-16.0.0_r1/core/jni/android_util_Binder.cpp) 删除代理 native 数据并 `flushCommands()`；[BpBinder 析构](https://android.googlesource.com/platform/frameworks/native/+/android-16.0.0_r1/libs/binder/BpBinder.cpp) 更新跟踪计数、释放 handle，经驱动引用释放，使客户端 JavaBBinder 得以析构。
4. JavaBBinder 构造时持有 Java 回调的 `NewGlobalRef`，析构时执行 `DeleteGlobalRef`。因此系统代理仍持有它时，应用自身 GC 无法解除这项 native 强引用。Android 10 对应实现亦核对同一路径。

## 复跑与证据

前提：专用 API29/36 arm64 模拟器；安装 Android NDK 28.2.13676358、JDK17，设置 `ANDROID_HOME`、`ANDROID_NDK_HOME`、`JAVA_HOME`。Binder 信号实验还要求模拟器可用 `su 0`；脚本验证设备及信号权限，不改变 SELinux。

```bash
./gradlew :feature:browser:assembleDebugAndroidTest spotlessCheck detekt --max-workers=1
bash scripts/diagnostics/build-jni-reference-trace.sh
python3 scripts/diagnostics/run-jni-reference-trace.py emulator-5596 --count 400
python3 scripts/diagnostics/run-jni-reference-trace.py emulator-5596 --count 400 --navigate
python3 scripts/diagnostics/run-jni-reference-trace.py emulator-5598 --count 400
python3 scripts/diagnostics/run-jni-reference-trace.py emulator-5598 --count 400 --navigate
python3 scripts/diagnostics/trace-binder-release.py emulator-5596
python3 scripts/diagnostics/trace-binder-release.py emulator-5598
```

设备序号只对应本次专用实例，复跑必须改成实际专用模拟器。NDK 编译启用 `-Wall -Wextra -Werror`；agent 不链接进 APK。复跑会覆盖同名忽略目录，保留旧证据时先复制输出。

- agent 初版 JNI 替换表使用栈生命周期，造成附加后 SIGSEGV/SIGBUS；已改为静态进程生命周期，初版日志标记 invalid，不归因于产品。
- 未挂载 WebView 的导航对照会超时；最终对照挂载到 Activity，完成后移除再销毁。
- 安装更新 APK 会清空 agent 的 code_cache 副本；早期一次运行只有对照、没有 agent。最终脚本每次安装后复制，并要求附加成功及引用 dump。
