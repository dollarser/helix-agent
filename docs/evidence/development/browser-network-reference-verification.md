# HXA-155：浏览器网络与 Activity 引用验证

生产 BrowserController / WebViewTabHost 保持不变，测试 APK 允许明文 HTTP 并使用宿主 loopback 慢响应服务，经模拟器 10.0.2.2 访问。服务器收到带唯一 iteration 的真实请求后，脚本广播给测试 Activity 执行关闭、停止后关闭、移到后台并恢复后关闭、Activity recreate。服务器延迟 3 秒响应；广播只用于测试 APK，生产无此接收器。

固定延时无法保证请求已经抵达服务器。测试等待带当前 iteration 的请求抵达，再触发生命周期操作。

复跑：先按 HXA-154 构建测试 APK；`python3 scripts/diagnostics/run-jni-reference-trace.py <dedicated-serial> --count 100 --scenario <scenario>`，scenario 为 network-close、network-stop、network-background、network-recreate。每个场景分别记录配对日志、服务端请求及运行元数据。
