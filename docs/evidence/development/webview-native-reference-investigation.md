# WebView 原生弱引用表溢出调查

Date: 2026-09-06
Related HXA: HXA-103
Status: open

## 已确认的现象

故障特征为 JNI 弱全局引用表溢出。
所有原生对照均不使用 Helix host、WebViewClient 或业务回调，不强制 GC。
独立 Activity 每个实例销毁后延迟 5ms 投递下一次创建，让主线程处理异步清理；只存在于测试 APK。

## 归因边界

Chromium 当前 [AwContents 源码](https://chromium.googlesource.com/chromium/src/+/refs/heads/main/android_webview/java/src/org/chromium/android_webview/AwContents.java)
包含异步 native 销毁及 CleanupReference 清理路径。当前主干源码与已安装旧版不同，仅用于调查线索，
不能直接当作旧版本根因或修复证据。还需定位 native/Binder 资源所有者。
不通过增加资源阈值、周期重启或强制 GC 将失败改写为通过。

## 2026-09-08：HXA-152 短时拆分归因

新增测试 APK 对照 `autofillOnly=true`：每轮仅调用 Android `AutofillManager.isAutofillSupported` 与 `getAutofillServiceComponentName`，不创建 WebView，不用 Helix host 或 instrumentation。主线程每轮间隔 5ms，不强制 GC，每 100 轮记录应用本地 Binder、代理与实际 GC 次数。
Android 10 的 [AutofillManager 源码](https://android.googlesource.com/platform/frameworks/base/+/android-10.0.0_r1/core/java/android/view/autofill/AutofillManager.java) 显示这两个查询分别创建 SyncResultReceiver；[SyncResultReceiver](https://android.googlesource.com/platform/frameworks/base/+/android-10.0.0_r1/core/java/com/android/internal/util/SyncResultReceiver.java) 实现 IResultReceiver.Stub，与观察到的 descriptor 一致。Chromium 133 的 [AutofillManagerWrapper](https://chromium.googlesource.com/chromium/src/+/133.0.6943.137/components/android_autofill/browser/java/src/org/chromium/components/autofill/AutofillManagerWrapper.java) 仅在相应启用条件下查询服务组件，故不把两个查询对照等同于所有 WebView 实际调用序列。以上仅引用机制，不复制第三方代码。

复现命令（仅专用模拟器，目标次数显式给定）：

```bash
./gradlew :feature:browser:assembleDebugAndroidTest spotlessCheck detekt --max-workers=1
adb -s "$serial" install -r feature/browser/build/outputs/apk/androidTest/debug/browser-debug-androidTest.apk
adb -s "$serial" shell am force-stop com.helix.feature.browser.test
adb -s "$serial" shell am start -n com.helix.feature.browser.test/com.helix.feature.browser.webview.RawWebViewControlActivity --ei iterations 30000 --ez autofillOnly true
adb -s "$serial" logcat -d -v threadtime
```

省略 `autofillOnly` 即原生 WebView 创建/销毁路径。`created` 是最近一次日志批次，不是精确崩溃轮数。

生产代码保留 Autofill、原 Context 和资源门限。应用 GC 次数无法证明 system_server 已回收代理。

## 2026-09-08：HXA-153 释放路径追踪

[后续追踪记录](native-reference-release-trace.md) 分析弱引用创建与删除配对、AwContentsIoThreadClient 身份、RFH 映射清理及 system_server 代理回收。

## HXA-158 应用规避

[应用层规避](native-reference-mitigation.md) 采用未使用宿主延迟分配，平台引用生命周期仍须独立分析。
