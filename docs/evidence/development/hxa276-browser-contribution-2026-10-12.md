# HXA-276 Browser 单一原生贡献验收

## 实现及边界

`:extensions:browser` 保存标准 manifest、原生贡献及网页任务 Skill，composition root 注入现有 BrowserToolBridge/ToolVisualPreparation。12 个 `browser.*` 工具只有 PluginOrigin 发布；删除旧 built-in 注册及各工具 register 助手。公开工具语义复用原实现，不转换旧执行/审批身份。插件不持有 Activity/WebView，手动页面继续由原宿主负责。

首次发布的新安装以 Browser 为新会话默认选择，用户修改后重新发布不重置默认值，已有会话不追溯改动。目录与管理页使用已有组件/host 投影；选择不拉起页面、不授权网站。作者样例经生产包读取验证，本地导入 native manifest 不创建宿主或发布代码。

截图夹具在 Activity-owned WebView 加载离线 data 页面，经 Browser executor 截图并持久化工具步骤。披露前检查读取被拒绝，披露后解码图像、采样页面颜色，并检查请求编码中的 `input_image`。共享引擎用例另覆盖 DOM 操作、敏感输入拒绝、旧 token、owner 替换与失败路径。

相关方法见[插件文件工作流夹具](plugin-closeout-2026-10-12.md)。
