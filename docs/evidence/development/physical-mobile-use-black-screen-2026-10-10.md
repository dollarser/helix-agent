# 真机 Mobile Use 后台返回黑屏诊断与修复

每组普通后台返回均采用Home、等待2秒、显式启动MainActivity，保留约0.3秒及随后2秒的截图、窗口状态、PID和gfxinfo。命令耗时不等于首帧耗时。

## 已证实的故障线索与性能边界

原 `HelixAccessibilityService.onAccessibilityEvent` 在主线程调用 `observeActiveTarget` 并同步等待无障碍节点；修复移除了回调中的节点查询。

[Android官方诊断文档](https://developer.android.com/topic/performance/anrs/diagnose-and-fix-anrs#no-focused-window)将此类ANR与首帧过慢或主窗口不可聚焦关联。原包MainActivity在首次setContent前同步取得appContainer；当前实现先显示启动页面，再等待初始化。这是合理候选及已有改进，**此次取得的故障堆栈指向无障碍事件查询，而非该启动路径，不将初始化改进作为本次ANR根因**。Mobile Use小型悬浮窗的NOT_FOCUSABLE是控件设计属性，不等于MainActivity不可聚焦。

本轮命令包括显式实体serial的`adb devices -l`、`dumpsys package/window/accessibility/activity exit-info/gfxinfo`、`exec-out screencap`、Home/MainActivity切换、Owner授权的相关secure设置调整与恢复、签名校验和`adb install -r`。

## Owner追加授权后的最终修复与验证

参考[Android无障碍服务](https://developer.android.com/guide/topics/ui/accessibility/service)、[AOSP服务实现](https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/accessibilityservice/AccessibilityService.java)的回调/同步查询边界及[agent-device](https://github.com/callstack/agent-device)的显式观察、动作、证据分离方式；采用Helix现有快照/token/授权链，不复制竞品代码或引入其框架。Android事件对象不跨回调持有，工作线程仅查询新根、复制package/window标量并回收节点。

`onAccessibilityEvent`现在仅检查锁屏/自有悬浮窗，立即更新快照generation并提交观察请求。`AccessibilityTargetObserver`共享一个后台线程、至多一个排队任务，同一实例合并事件风暴；旧服务查询未退出时不会因取消新建并行查询线程。结果回到服务主Looper，只有revision及生命周期仍匹配才发布安全目标观察；unbind/destroy关闭观察器，重新连接建立新观察器。已知无关窗口内容保留generation，未知窗口保守失效；后台发现内容事件对应的新窗口或失效窗口时补失效，首次观察/相同窗口重验不再重复使新快照失效。查询失败返回不可用，不报告验证成功，不恢复目标授权。现有动作执行仍使用新根、原许可及token验证。
