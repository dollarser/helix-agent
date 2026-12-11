# Mobile Use 插件优化验证（2026-10-04）

## 范围

所有者在插件标准/隔离分析后要求“帮我优化”。本次修复标准根与宿主清单共存、补工作区目录导入，按完整工具契约提供 Mobile Use 调用上下文，并澄清后端能力说明。沿用 [Connector 包契约](../../adr/connectors/001-portable-bundles.md)和[插件归属契约](../../adr/connectors/003-ownership-and-installation.md)，保留 Root → Shizuku → Accessibility 优先级与两个模块职责。

目录入口经过既有 Workspace 范围校验及私有快照；不允许模型传任意绝对路径。安装仍绑定内容 hash，不连接 MCP、不执行 hooks、不据 manifest 加载宿主代码。测试覆盖标准清单优先/无效根拒绝回退、目录与 ZIP 身份一致、变更后拒绝安装、符号链接、资源限额、取消清理，以及同名不同来源/契约不能获得 Mobile Use 路由。

运行任务：`:extensions:plugin:test`、`:extensions:mobile-use:testDebugUnitTest`、`:extensions:skills:test`、`:tools:automation:testDebugUnitTest`，以及两个 flavor 的 `:app:test*DebugUnitTest --tests com.helix.app.connector.ConnectorInstallationServiceTest`。

## 边界

Mobile Use 仍是 APK 内可信原生插件，主体不具备独立 OS 身份隔离。App 设置接线和具体后端适配器尚未整体移入插件；目录支持限定工作区工具入口，文件选择器仍是 ZIP/JSON。没有宣称通过完整 Agent Plugins 标准认证、真机/OEM 验收或发布验证。未提交、推送。
