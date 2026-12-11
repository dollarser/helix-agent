# HXA-235：Plugin 生命周期生产接线与主机验证

## 实现范围

- 包解析、不可变内容和安装目录归入 `extensions:plugin` / `app.plugin`；Marketplace、本地导入与模型安装入口共用原安装事务。MCP 协议、Skill 快照和唯一 ToolRegistry 保留各自职责，未增加另一套数据库或 Dispatcher。
- Agent Plugins v1 使用固定 `plugin.json` / `mcp.json` / `skills/<name>/SKILL.md`。与 Claude/Qwen 导出适配分开；无效组件局部报告，归档安全/身份错误整体拒绝。外部元数据不加载原生代码、不导入凭据、不授予审批。
- Mobile Use 的宿主工厂接同一 Room 安装事实；停用、重开、修复、重新启用保留用户选择，已撤销 BindingRef 不复活。缺失注册投影不能仅凭安装记录或版本相同显示就绪。
- 部分可用与全部就绪分开；无效 MCP 不妨碍有效 Skill 使用，但不能把包显示成全部就绪。内置代码随 APK 更新，界面只提供停用/修复，不声称可单独删除 APK 内代码。
- 更新按完整命名端点绑定复用身份，不按相同 URL 共享账号。独立 Skill、其他包引用、在途 MCP 调用及历史继续保护；停用不是卸载或撤销已发送效果。

主要入口：`PluginService`、`PluginCatalog`、`PluginInstaller`、`PluginRegistry`、`RoomNativePluginCatalog`、`PluginEndpointBindings`、`PluginComponentReadiness`、`ConnectorSection`、`ConnectorSessionPanel`。

## 构建与验证

包解析迁移后，`mobile-use` 的 `debugRuntimeClasspath` 也需要依赖锁。用 `:extensions:mobile-use:dependencies --write-locks` 生成对应配置的锁，保留固定依赖版本。

```sh
python3 scripts/with-host-slot.py -- ./gradlew \
  :extensions:plugin:test :extensions:skills:test \
  :extensions:mobile-use:testDebugUnitTest :tools:framework:test \
  :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest \
  :app:compileConsumerDebugAndroidTestKotlin :app:compileDeveloperDebugAndroidTestKotlin \
  --console=plain --continue
```

## 官方实践依据

当日核对 [Agent Plugins 加载规范](https://agent-plugins.org/client-implementers/loading-and-discovery) 与 [Claude 插件参考](https://code.claude.com/docs/en/plugins-reference)：严格区分不同格式的目录/组件规则、局部失败、版本内容及用户配置。对后续 Job 工作核对 [Codex App Server](https://developers.openai.com/codex/app-server) 和 [Claude 后台命令](https://code.claude.com/docs/en/interactive-mode#background-bash-commands)：沿用原执行身份、分离观察和执行；Helix 继续保留原预算和 Android 生命周期限制，不复制桌面进程或超时策略。
