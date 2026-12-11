# 悬浮窗观察保留与隐藏确认：实现与有界验证

## 当前实现

注册期根据受信任工具名允许ui.snapshot/find/wait/device/apps保留浮窗，其余工具默认仍隐藏。保留原许可、取消、deadline、原任务及资源租约检查；窗口选择排除自有浮窗，后台只读取缓存的窗口ID，不创建主线程节点查询。三次有界快照重新采集继续保留。

截图及动作继续移除浮窗、等待两帧，并在主线程确认自有View均已脱离窗口；失败/超时拒绝执行。恢复显示采用150毫秒合并窗口，减少紧邻操作之间闪现；审批绕过显示延迟，但不能绕过真实物理操作的隐藏租约。实际手势仍持有隐藏租约至Android最终回调，不因等待取消提前释放。

对照[agent-device观察/截图分层](https://github.com/callstack/agent-device)和[AOSP AccessibilityWindowInfo](https://android.googlesource.com/platform/frameworks/base/+/master/core/java/android/view/accessibility/AccessibilityWindowInfo.java)的无障碍覆盖窗及窗口焦点语义，采用按实际观察/物理操作需求分类、验证目标窗口和独立核验结果的原则。读取日期2026-10-12；独立实现，不复制竞品代码、不引入框架。Root/Shizuku观察仍服从其原物理资源约束，不承诺所有后端永不隐藏。

两帧及View脱离确认不等于Android公开API提供了所有OEM的合成器/输入队列全局完成证明；不能从本次截图/短按成功外推永不出现延迟。后续若有新的像素残留，保留合成截图和窗口时间线再定位，不放宽安全准入。
