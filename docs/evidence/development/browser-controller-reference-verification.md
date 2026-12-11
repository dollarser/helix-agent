# BrowserController 生产路径引用核实

## 真实生产路径的有界对照

测试 APK 的 `ControllerReferenceControlActivity` 使用原有 BrowserController、WebViewTabHost 和全部原始 callbacks；没有用测试 WebViewClient 替换生产行为。导航内容为本地 `data:text/html`，加载路径把返回的 WebView 挂载到 Activity，close/clearHistory 之后断言 host 已移除、View 已脱离父级、旧 tab 已消失。立即关闭/停止在同一个主线程调用内完成；加载完成路径等待生产 tab 的 navigationGeneration 和 loading 状态。

目标类身份以实际 DEX 为准，分别核对 JNI global/weak 引用与 Java 对象可达性。

## 诊断优化与复核

- 原始导航夹具以前挂载后直接 destroy；补上从父 View 移除，符合生产 disposeView 已有做法。此问题仅在测试夹具，未修改生产代码。
- 增加循环 BEGIN 与 agent END 标记，脚本拒绝观察器晚于循环开始或 dump 未结束的证据；显式拒绝观察表溢出。
- 允许真实的空观测表，不再把缺少 CLASS 行自动当成 agent 失败。
- 每组保存设备 fingerprint、WebView 状态、APK/agent SHA-256 和 PID，避免只凭可变宿主构建文件认定设备版本。

[当前 Chromium 源码快照](https://chromium.googlesource.com/chromium/src/+/7c285c4cd9f9c201a9c8e7e1cc3a578bd9886291/android_webview/browser/aw_contents_io_thread_client.cc) 仍有 main frame 初始化登记及 RenderFrameDeleted 清理两映射的结构。它不等于当前发行 APK 的实测，不能承诺“升级 WebView 就已修复”。Helix 既有架构明确使用系统 WebView、不 fork Chromium；对 native 清理的修补版验证应属于独立上游/外部诊断，不能未经架构决定变成内置 Chromium。

## 命令和产物

```bash
./gradlew :feature:browser:testDebugUnitTest :feature:browser:assembleDebugAndroidTest spotlessCheck detekt :feature:browser:lintDebug --max-workers=1
bash scripts/diagnostics/build-jni-reference-trace.sh
# serial 必须为实际专用模拟器；scenario 为表中六种路径之一。
python3 scripts/diagnostics/run-jni-reference-trace.py emulator-5596 --count 400 --scenario early-close
python3 scripts/diagnostics/run-jni-reference-trace.py emulator-5598 --count 400 --scenario early-close
# 其余 scenario：empty、denied、stop-close、settled-close、clear-history。
# 原生正/负对照各 100 轮：省略 --scenario，分别不加和加 --navigate。
adb -s emulator-5596 shell am instrument -w -r -e class com.helix.feature.browser.BrowserSecurityDeviceTest com.helix.feature.browser.test/androidx.test.runner.AndroidJUnitRunner
adb -s emulator-5598 shell am instrument -w -r -e class com.helix.feature.browser.BrowserSecurityDeviceTest com.helix.feature.browser.test/androidx.test.runner.AndroidJUnitRunner
```

执行 instrumentation 前 force-stop 诊断测试进程，使 JNI agent 随进程退出，安全回归不依赖 agent。NDK/JDK/环境变量要求沿用 HXA-153。

下一步保留为独立验证：真实网络取消/后台生命周期的引用矩阵、更多系统 WebView 发行版本及上游清理方案。系统 Binder 回收滞后的事实未改变；本轮不对 system_server 发 GC 信号，不重跑 24h 长稳或真机验收。
