# HXA-275：组件诊断与作者样例验证

日期：2026-10-11。范围：[任务](../../completion-records/HXA-275.md)、[作者指南](../../development/plugin-authoring.md)、[ADR-CONNECTORS-003](../../adr/connectors/003-ownership-and-installation.md)。

## 实现与采用的设计

根 `plugin.json` 的 Agent Plugins 1.0.0 标准入口与既有外部入口均审计不支持组件声明/默认目录及默认LSP文件。此前标准入口可以保留有效Skill/MCP，但未完整报告同包hooks/Agent/LSP等执行限制；现在明确展示。这里“标准包”不是Standard应用渠道。

`PluginDiagnostics`是包支持事实的唯一结构化投影：类型、逻辑路径、状态、现有操作、是否省略和必要/可选/运行时条件。生产预览、安装返回、readiness、模型和UI共享结果；安装工具输出契约升为版本2，输出schema同步替换。保留内部审计原始事实供归属/存储，不保留旧模型返回格式或UI字符串前缀推断。PACKAGE_SUPPORT的AVAILABLE不表示已连接、选中或授权；HXA-274实时事实和原Dispatcher继续决定请求准入。

Skill不支持的context/agent/hooks字段明确标为元数据，当前执行读取仍按273拒绝。allowed-tools/model不授予权限或改变路由。必要/可选声明只诊断，不求解、下载或创建server；optional对象不是宣称Claude的标准依赖字段。配置schema不生成外部宿主表单；stdio/桌面安装脚本不执行。标准入口的既有可隔离失败与外部Skill的完整校验拒绝、安全归档整体拒绝均保留。

参考[Claude清单](https://code.claude.com/docs/en/plugins/manifest-reference)和[排错](https://code.claude.com/docs/en/plugins/troubleshooting)区分声明、加载和组件失败；采用支持范围/修复事实，保留Android权限、账号与资源归属，不复制参考实现或扩展hooks/LSP/子Agent引擎。作者指南列出实际格式子集、三类样例及更新/卸载归属。

三类精确资源fixture由生产解析器验证；设备使用唯一命名受控实例走生产安装/选择/Dispatcher。native示例来自APK自有Chat Reply：其零工具工作流通过skills.read调用，外部同名runtime导入仍明确省略，不宣称测试了Mobile Use系统后端或新增native执行器。MCP使用既有InAppMcpServer实际loopback JSON-RPC，明确配置本地网络范围并走原审批路径，恢复原profile/scope；被动readiness不产生请求。诊断详情默认折叠，仅显示展开，无启用/授权副作用；设置和系统权限导航使用独立UI回调。

## 主机验证命令

完整命令：

```sh
./gradlew spotlessCheck detekt test \
  :app:lintConsumerDebug :app:lintDeveloperDebug \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleDeveloperDebugAndroidTest :app:assembleConsumerDebugAndroidTest \
  -PincludeSpikes=true
./scripts/check-all.sh --source
```
