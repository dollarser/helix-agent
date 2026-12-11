# HXA-277 原生资源归属与在途释放验收

## 实现与原有 owner

Mobile Use 构造不再写全局 presentation 工厂；只有真实持有资源的 trusted native contribution 提供 registration。PluginRegistry 撤下工具新准入后退休句柄，NativeResource 保留原调用/物理回调引用至实际退出，最后引用后清理；ACTIVE、DRAINING、CLEANING、CLOSED、CLEANUP_FAILED 是资源事实，不是第二份 Turn/Job 状态。窗口移除在主线程执行，调用方有限等待确认；失败记录并传播，没有失败后报 CLOSED 或隐式重试。原服务连接/授权继续由宿主负责，不因单个引用关闭而断开共享后端。

真实截图存在“等待返回、Android 回调未结束、抑制先关闭”的原路径，改为物理 ticket 保留抑制及准确呈现实例直到回调。关闭旧 registration、迟到/重复回调均不能修改替代实例；通知停止携带原 conversation/Turn，旧通知不能停止新任务。正常 ToolDispatcher、scope、授权及 UNKNOWN 语义保持，取消不重放动作。

Browser 贡献不创建 Activity/WebView，也不制造空 resource；手动页面及实际 WebView 继续由 BrowserViewOwner 所有。修正后独立观察各持有自己的回调/超时注册，第二次观察不取消第一次的超时注册；销毁时原观察明确结算一次。Controller 校验原 owner、host 和 navigation，旧结果不更新新页面，已派发动作失去结果时仍按未知效果处理。观察等待结束不等于渲染器执行退出，真实 View 在其 Activity owner 生命周期内继续存在。

| 事实 | 既有 owner | 释放依据与本次验证 |
| --- | --- | --- |
| 整轮 live driver、持久终态 | TurnEngine / Room / TurnCoordinator | 原事务结算；新 Room fixture 验证 CANCELLED 不能释放仍运行 executor |
| 调度与 Job 观察槽位 | ToolScheduler / JobObservationService | 原观察结算释放；全仓既有等待/取消/原序回填回归保持，不新建等待注册表 |
| 实际 executor/Runtime 容量与原身份 | ExecutionOwnership / ToolExecutionPools / Runtime；Android gesture physical ticket | executor 或实际平台 callback 退出；原 ID/ generation 保留，Future.isDone 不当退出证明 |
| 原生呈现与共享 View 引用 | Native registration / NativeResource；Activity BrowserViewOwner | 最后实际使用引用退出才清理呈现，另一消费者仍在时不关闭；浏览器 Agent 停用不关闭手动标签 |

NativeResource、注册与物理槽位测试覆盖两个消费者、取消等待而原回调仍运行、并发最后释放、重复退休、替代实例、部分初始化失败、清理失败和错误传播。原 ExecutionOwnership/JobObservation/Scheduler 回归复用原 fixture，未删除/跳过或弱化原断言。

## 2026-10-14 优先级收尾：覆盖去重与清理双重失败

| 风险 | 唯一主要回归入口 | 本次处理 |
| --- | --- | --- |
| 撤下准入但原回调尚在使用；共享消费者释放 | NativeResourceTest | 原用例保留，取消不冒充物理退出 |
| 旧回调在替代实例已发布后再借用呈现 | AutomationPresentationRegistrationTest | 新增真实Factory.withUsage/borrow链路断言：仍指向旧实例且不恢复准入，不关闭替代实例 |
| hide与cleanup同时失败 | AutomationPresentationRegistrationTest | 修复finally覆盖首个异常；首个失败原样传播，清理异常作为suppressed保留，NativeResource的CLEANUP_FAILED/failure仍真实记录 |
| hide失败但cleanup成功，或二者抛同一异常对象 | 同上 | 新增清理仍完成/首个异常不丢、自抑制保护及fatal Error传播 |
| 工具隐藏期间撤权/取消与执行失败 | MobileUsePresentedExecutorTest | 原前置拒绝、准确身份与释放断言保留，不另造重复fixture |
| 执行取消/超时但executor未退出 | ExecutionOwnershipCancellationTest | 原物理容量断言保留，不以插件引用取代执行owner |
| 安装/选择/凭据与持久恢复 | PluginLifecycleDeviceTest及NativePluginRepairDeviceTest | 复用原Room/生产安装链路；本阶段只编译，不声称重新执行设备矩阵 |

修复位于AutomationRuntimePresentationFactory.register注销路径：先撤下当前实例，尝试hide；hide失败仍尝试资源close并保留双方失败，再抛原失败。未改准入/授权、回调身份、释放时机或NativeResource状态机。
