# 真机、真实模型与交互整理

日期：2026-10-15。Owner 在 APK 体积优化之后明确要求真机、真实模型测试、修复和减少非必要界面打扰。本轮不提交、发布或推进 HXA-286～294 架构重组。

## 环境与隔离

- 当前源码基线为 `348632a8` 加保留的未提交工作；开始时记录分支、HEAD、状态和既有 diff。本轮只整理相关 UI、测试与运行器，未覆盖并行架构文档工作。
- 指定 OnePlus 6T，Android 14 / API34、ARM64；未操作另一台已连接模拟器。原日常 Standard/Developer 数据库仍为开发期版本 1，但 identity 与当前源码不同，覆盖安装有数据重建风险，因此使用独立 applicationId 的两渠道测试包，未更新日常包。
- 真实服务由 Owner 指定，模型目录返回 `Qwen3.8-27B`，使用 OpenAI Chat Completions。凭据不写入源码、报告或应用长期配置；测试使用本机回环转发和指定真机的 ADB reverse，限定上游地址与路径，临时凭据文件在转发启动后移除。此方式验证真实推理与 Helix 协议/工具回填，但不证明 Android 直连上游域名的 TLS/鉴权路径。
- 对外只发送生成的文件、文档与合成测试页面，不使用真实账号或日常应用数据。权限、插件选择和无障碍设置按夹具范围恢复。Release 隔离候选采用本机测试签名、启用 R8、关闭 debuggable；不是正式发行身份。

## 交互改动与设计依据

参考 [Claude Code 交互说明](https://code.claude.com/docs/en/interactive-mode)、[权限模式](https://code.claude.com/docs/en/permission-modes)及 [Codex App](https://openai.com/index/introducing-the-codex-app/)：常用操作保持直接可见，详细状态按需展开，执行权限仍由用户明确选择。借鉴信息呈现方式，不复制实现，也不把桌面交互照搬到手机。

| 发现 | 实施与边界 |
| --- | --- |
| 尚无上下文用量时，输入栏问号像持续警告 | `ConversationComposer` 在未知时收起环形指标；“更多”中仍可查看上下文详情。已有用量仍显示，估算/未知语义不变 |
| Provider 常用操作与上下文容量、能力探测、手动视觉声明混排 | `ProviderRow` 将后三项放入默认收起的高级选项；模型选择、连接测试、编辑和删除仍直接可用；展开不会触发请求或改变能力，明确执行的探测结果仍可见 |
| 用户已点击插件配置，还要确认一次进入设置 | `ConnectorSessionPanel` 直接导航到明确的配置入口；保存后返回原会话，仍需明确勾选插件，不产生授权；异步选择失败的解释仍保留 |
| 展开已处理工具记录时，历史审批仍以“允许此操作？”开头；批准文案又固定附带“执行中” | `ApprovalCardScreen` 只有 PENDING 使用询问标题，已处理记录使用操作标题；中英文“已批准”只表示授权事实，执行状态继续由工具结果提供。审批按钮和作用域不变 |
| 设备基线运行器可能在恢复失败后清空应用数据，且失败汇总仍退出 0 | 改为进程重启和只读健康探测，保留数据；只有非空、无缺失、全 PASS 才退出 0。增加隔离 applicationId 参数及失败/恢复回归 |

Mobile Use 保持插件边界；本轮未改变会话授权、运行时凭据、撤销或恢复契约。

1. 旧布局断言依赖未知上下文环；改用明确用量夹具保留宽度/布局断言，新增未知时可从更多查看的独立检查。Provider 上下文测试先展开高级选项，不删除原保存和按模型隔离断言。
2. 隔离测试 APK 的两个 Provider authority 原先写死日常包名；改用 applicationId。Mobile Use UI 旧夹具仍期待禁用复选框或额外确认，按当前可导航的交互契约修正，仍断言未选择和未授权。
3. instrumentation 启动会强停目标并断开无障碍；在启动后重新连接自有测试服务，恢复原系统设置。首次使用须知未完成也曾阻挡真实旅程；完成隔离安装的须知后再测，模型尚未执行的失败不记作模型结果。
4. 测试 Kotlin sourceSet 由 AGP 接线，临时夹具不进入产品实现。
5. 并行 R8/lint 可能耗尽 Gradle 堆。可对相应任务使用 `--no-parallel --max-workers=2` 并配置合适的 JVM 堆。
6. 完整现有 AndroidTest 源集依赖 Debug 专用 Activity/Service，无法原样编译为 Release 测试 APK。本轮采用 Release 外部 UI 检查，不向 Release 加入调试夹具或扩大 keep 规则；Debug instrumentation 与 Release 运行证据分开。
7. 文档真实模型测试原先对所有 API 强制要求 `documents.read`。API34 PDF 无原生文本提取，应验证两页 `documents.view`；已修正平台分支，保留独立答案及源文件不变断言。超时另由图像发送告知未响应造成：普通工具图片继续要求内容/目的地绑定的告知，FULL_ACCESS 不代替这项许可。夹具仅响应自己生成文档的会话，修复后真实视觉复测通过；不是服务延迟的证据，也未扩大产品授权。
8. Release 外部 UI 检查实际展开 QuickJS 已完成记录，发现审批标题仍是请求式文案。补中英文四种已处理状态检查，不将批准误称为执行事实。真实模型/Runtime Release 证据与最后的文案构建分开记录，最终候选复验已有历史记录展示。

## 改动与剩余边界

后续审查更正：本轮运行器只移除了崩溃恢复中的清库，每个测试类前仍残留 `pm clear`；后续[预览优化](preview-polish-2026-10-15.md)移除该路径并统一保留数据的进程停止准备。此前执行针对自有隔离包，不能据恢复路径修复声称当时运行器所有路径均不清库；日常应用未覆盖的证据不变。

生产改动在 `ConversationComposer.kt`、`ContextWindowIndicator.kt`、`ProviderRow.kt`、`ConnectorSessionPanel.kt`、`ApprovalCardScreen.kt` 及三份语言资源。相应 AndroidTest 覆盖未知上下文、Provider 展开、配置导航和历史审批；测试 Manifest、Mobile Use 后端夹具及文档平台/图片告知流程单独修正。维护的运行器、Python 回归和说明位于 `scripts/device_baseline/`、`scripts/tests/test_device_baseline_runner.py`。

具体审查入口：

- 生产 UI：[输入栏](../../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/ConversationComposer.kt)、[上下文详情](../../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/ContextWindowIndicator.kt)、[Provider 行](../../../app/src/main/kotlin/com/hilex/app/provider/ui/ProviderRow.kt)、[插件会话面板](../../../app/src/main/kotlin/com/hilex/app/connector/ConnectorSessionPanel.kt)、[审批卡](../../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/presentation/ApprovalCardScreen.kt)；语言资源为 `app/src/main/res/values{,-en,-zh-rCN}/strings.xml`。
- 共有设备测试：`ComposerInteractionsDeviceTest.kt`、`ConversationComposerDeviceTest.kt`、`ProviderContextDeviceTest.kt`、`ProviderModelPickerDeviceTest.kt`、`ApprovalLayoutDeviceTest.kt`，均在 `app/src/androidTest/kotlin/com/helix/app/ui/`。
- Developer 测试：[Manifest](../../../app/src/androidTestDeveloper/AndroidManifest.xml)、`plugin/` 下的 `MobileUseBackendFixture.kt`、`MobileUsePluginRegistrationDeviceTest.kt`、`MobileUseSelectionSetupDeviceTest.kt`，以及 `provider/SglangUiSmokeTest.kt`、`documents/DocumentModelDeviceTest.kt`；其中旧 `SglangUiSmokeTest` 仅更新高级选项导航并编译，其旧 Ollama/HTTP 配置旅程未运行，不计为通过；本轮真实模型使用上表专用旅程。
- 维护脚本：[运行器](../../../scripts/device_baseline/run.py)、[说明](../../../scripts/device_baseline/README.md)、[Python 回归](../../../scripts/tests/test_device_baseline_runner.py)。其余 APK 优化和架构规划脏文件沿用既有任务，不作为本轮新修改。
