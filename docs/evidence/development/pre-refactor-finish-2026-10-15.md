# 重构前收尾与内置插件分层复核

## 范围与实际改动

- GitLab 精选条目原先引导使用旧式 `api` scope PAT，与[官方认证契约](https://docs.gitlab.com/user/model_context_protocol/mcp_server/#authentication)不符。改成 OAuth 类型，三语言提示说明 OAuth 或具有 MCP Execute 权限的细粒度 PAT，并加入现有目录测试。没有真实 GitLab 登录或业务调用，也没有迁移用户凭据。
- 独立 Release 测试宿主增加 Mobile Use 配置、会话选择与进程重启检查；目标保持 non-debuggable R8，宿主不引用生产内部类，不加宽 keep 规则。运行器增加显式 `--suite mobile-use`，仅允许 Developer 隔离包，启用自有无障碍服务前保存设置，结束移除自有服务、保留其他服务并清理测试安装。
- 最终审查补齐清理失败的结果语义：即使方法已通过，自有安装清理不完整也必须将 `result.json` 标为 failed，保留原始失败原因和逐包状态；新增 Python 反例验证，不让调用方误读成完整通过。
- 插件分层与逐项理由已合入原[工具/插件评审 第 6.2 节](../../research/topics/tool-and-plugin-competitive-review-2026-10-15.md#62-直接内置与内置市场的重新划分)，同步原 ADR 与导航。没有新增第二份重构方案，也没有迁移插件或删除既有能力。
- 完整门禁复现继承的 Detekt/lint 并发故障：Detekt 从仓库根遍历，在排除 `build` 前已遇到 lint 正在替换的 SARIF 文件。将扫描入口限定为 Kotlin 源码目录及既有脚本夹具目录，保留原受检文件、规则和报告，不通过关闭并发或跳过检查掩盖问题。

追加发现并修复了一处产品缺陷：`ui.wait` 已进入读取循环后按 Stop，插件返回通用 `Cancelled`，Dispatcher 无从确认效果，最终错误地留下 `NEEDS_REVIEW`。改为插件通过已有 `CancelledWithEffectTruth` 明确报告 `AUTOMATION_WAIT_CANCELLED`、无副作用、无需核查，没有修改 Dispatcher 的保守默认，也没有按工具标签推断所有操作都安全。新增 JVM 回归在第一次实际观察后触发取消，检查没有节点或全局动作。

验证语义按现有 ADR：运行中 Stop 的只读等待属于无副作用取消，调用结果保留执行开始后的失败事实，Turn 正常取消；进程死亡中的手势则关闭旧调用/Turn 为 `INTERRUPTED`，不伪造结果或人工核查，这仍属于未解决的 effect uncertainty。它不同于进程存活时的 `NEEDS_REVIEW`，不能为了断言统一而修改恢复实现。

中断场景在真实手势进入后终止目标进程。旧节点场景用系统前台状态、键盘输入和真实触摸发送核验。

## 竞品对照追加收尾

设计核对及一手链接见[插件评审 第 5.4 节](../../research/topics/tool-and-plugin-competitive-review-2026-10-15.md#54-追加竞品核对与取消事实)：采纳按需装载完整可用能力及执行器终态事实，继续使用单一 Dispatcher。没有引入兼容层、第二个执行引擎或远程部署。

- 将语义工具入口、浮窗准备、等待及点击匹配观察阶段的确定性取消/超时改成带 `sideEffectFree` 的既有效果结果；统一插件内的派发前检查并复用设备工具已有的错误码。未派发时不误报待核查，实际动作回执与 watchdog 的未知状态保持。既有动作后观察断言继续核查“已派发不被取消抹除”。
- 默认曝光加入 `ui.device`；单独发现截图时补齐同来源 frame 工具。新增回归覆盖请求会话隔离、禁用/撤销、当前请求准入范围及插件/版本/runtime 来源不匹配；依赖不会授权或执行工具。HXA-286 的声明式贡献重组仍未实施。
- 修正 `ui.system` 中锁屏撤销授权的旧提示，明确暂停执行、保留会话许可及解锁后重新观察；未改权限存储或 Android 锁屏边界。

设备夹具在原两项真实模型旅程上增加可选 `helixRequireScreenshot=true`：必须存在成功截图且完整结果包含 `pixelsAttached=true`，并继续通过独立测试页面查询验证 `TEST_DONE:你好 Helix`、按钮恰好点击一次、原会话身份、实际窗口焦点与对话标题。

本切片改动入口：[取消/截止事实](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/AutomationTermination.kt)、语义/设备/点击匹配执行器及浮窗包装器；[默认工具](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/MobileUsePlugin.kt)、[发现配套](../../../app/src/main/kotlin/com/hilex/app/mcp/ToolDiscoveryWorkset.kt)、[插件必要指导](../../../extensions/mobile-use/src/main/assets/plugins/mobile-use/required.md)。回归入口为新增 `AutomationTerminationTest`、`MobileUseToolDiscoveryTest`、既有 `MobileUsePresentedExecutorTest`/`AutomationPostActionObservationTest` 以及 [真实模型旅程](https://github.com/dollarser/helix-agent/blob/ef6adcdab36f20c0fe82fdcc273025ac731f3f68/app/src/androidTestDeveloper/kotlin/com/hilex/app/eval/MobileUseReturnModelDeviceTest.kt)。审查确认这些路径继续使用原会话与完整来源绑定，未改变授权存储、任务恢复或 Dispatcher 默认未知语义。

watchdog 已抢先结束时，插件迟到的结果不自动覆盖原调用的未知事实；本次不宣称解决全部取消竞态或恢复矩阵。发行身份/签名、HXA-286～294 及暂停专项边界保持。

## 审查结论与后续边界

直接内置、默认选入会话、得到授权是三个独立决定。Mobile Use 在当前支持它的 Developer 渠道保持独立原生插件；Browser、Documents 在两渠道随包提供。基础帮助和安装指导直接可用，第三方账号连接、专项工作流适合市场选装；Chat Reply 与重复文件整理指导是后续收敛候选，不在旧结构里再建依赖兼容层。

不建议为“重构前补齐”增加远程执行、子 Agent、定时循环、OCR 或新的执行域。APK 中的原生运行时不能通过移动市场卡片变成按需下载，移动仍随包保存的 Skill 文本也不等于明显缩小 APK。

正式 v0.0.6 的候选源码冻结、发行身份、签名及发布仍按[发行条件](../../development/release-readiness.md)处理，不能用隔离测试签名包宣称发布完成。当轮预览不保留旧数据的决定不扩展当轮日常模拟器操作范围；后续模拟器操作授权以当前 [AGENTS.md](../../../AGENTS.md#verification-and-device-authorization) 为准，本记录不沿用旧限制或授予额外权限。

主要文件：[市场目录](../../../app/src/main/kotlin/com/hilex/app/marketplace/MarketplaceCatalog.kt)、三语言资源与目录测试；[等待工具修复](../../../extensions/mobile-use/src/main/kotlin/com/hilex/extensions/mobileuse/tools/AutomationTools.kt)与对应 JVM 测试；[配置旅程](../../../tests/release-smoke/src/androidTest/kotlin/com/hilex/smoke/MobileUseReleaseTest.kt)、[执行边界宿主](../../../tests/release-smoke/src/androidTest/kotlin/com/hilex/smoke/MobileUseExecutionReleaseTest.kt)及独立回环/Activity/只读探针；[运行器](../../../scripts/run-release-smoke.py)及 Python 回归；[Detekt 构建规则](../../../build.gradle.kts)、原插件评审、ADR-CONNECTORS-005、status 与本记录。

插件必要指导按“验证业务 → 返回 → 观察原对话 → 回复”排列，保留停留、持续前台活动、手动步骤和取消例外。
