# Mobile Use 返回原对话：2026-10-09

2026-10-10 知识说明：UiAutomation 的服务抑制与自动化连接占用是两种不同机制，见[平台能力 5.1.1～5.1.3](../../architecture/android-platform-capabilities.md#511-android-无障碍底层与应用服务的区别)。

范围：[HXA-250](../../completion-records/HXA-250.md)。用户报告任务完成后仍停留第三方 App。源码确认现有 Skill 只要求验证后结束；悬浮窗返回交互仅在用户点击时调用宿主 openConversation，并会停止自动任务，不适合提示模型点击它收尾。保留该手动接管行为。

修改 Skill 首段、详细收尾流程、Skill 摘要及 ui.launch 工具描述：验证业务结果→发现原宿主包→授权内启动→确认原对话→最终回复。尊重显式停留、前台活动和手动接管；返回未知/拒绝不影响已有业务成功事实，不猜包/对话、不扩大权限、不重放或循环导航。沿用现有工具，不声称提示就是可靠的强制导航实现。

新 `MobileUseReturnModelDeviceTest` 两项分别提交无显式返回指令的任务、完成后明确停留指令；都要求填写合成输入、滚动后只点击一次完成并核查独立 fixture 结果。返回同时验原 Activity 焦点、实际 chat-title 和原 session；测试期间不代模型导航或收尾。
