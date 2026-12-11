# 外部插件市场复用与工具发现指导

HXA-281。Owner明确要求参考两条会话并优化工具/插件逻辑，选择先支持导入、市场、Skill及可运行MCP，其他组件显示限制。参考会话只用于识别安装/加载/当前绑定、工具成功/UI显示、MCP OAuth/平台账户的分层；不使用其远程服务、账号、权限或私有源代码。

## 研究与选择

- [OpenAI包规范](https://developers.openai.com/plugins/build/plugins)：标准根及Codex兼容入口、Skill与MCP配置分工；沿原标准根权威规则，不混拼两个清单。
- [Claude Code清单](https://code.claude.com/docs/en/plugins-reference)：Skill路径数组/根目录及MCP有序合并。采用受支持的JSON/inline子集，MCP bundles、脚本和桌面运行时不执行。
- [Claude市场来源](https://code.claude.com/docs/en/plugin-marketplaces)：发现源与安装分开、相对来源按市场根解析、名称一致和真实内容检查。Helix采用显式本地/下载快照，移除目录保留已安装记录；不复制其自动卸载或远程执行行为。
- [CodeBuddy官方市场](https://cnb.cool/codebuddy/marketplace)、[清单参考](https://cnb.cool/codebuddy/marketplace/-/blob/main/plugins-reference.md)、[市场参考](https://cnb.cool/codebuddy/marketplace/-/blob/main/plugin-marketplaces.md)：核对.codebuddy-plugin与同类包结构；本机既有github/kling-ai-plugin样本沿原opt-in host fixture复验。另识别同结构.workbuddy-plugin作为兼容入口，不宣称新厂商标准。
- [GitHub官方远端MCP](https://github.com/github/github-mcp-server#remote-github-mcp-server)：精选GitHub地址修正到官方api.githubcopilot.com/mcp/；未连接真实账号。

参考行为不改变Android权限、稳定安装身份、Room提交、原binding或UNKNOWN语义。没有复制参考实现或增加执行域。

## 实现

工具名引用仅作发现线索，base/Browser描述就近提醒核对本请求schema；当时 tools.search 版本4返回schemaAvailability=next_request（内部工具版本后续统一为1，当前声明以源码为准）。外部mcp__限定名只在搜索中提取动作部分，不注册Dispatcher别名，撤销和当前身份仍过滤。

外部包增加实际路径数组及有序MCP声明；标准根权威和安全归档检查保持。市场目录与插件分开，内含包逐项预览/安装，只有索引时可选择对应原包。稳定市场/条目身份进入原PluginService，当前目录hash与安装revision双重检查；目录添加/更新/移除不连接服务、不更改实际安装/会话选择。所有磁盘读取/安装/卸载从市场UI迁到IO，取消传播；没有新增全局执行锁。

市场源保存准备后的投影而非原MCP配置，认证值不落发现缓存；根Skill排除已知MCP配置和宿主清单，保留普通引用资源。checksum检测损坏而非签名。全局插件启停按钮从市场移除，已安装与选中版本分开展示；支持范围可展开。无服务的Web Research占位项从精选发现移除，不删除既有记录。旧“至少9项”测试改为逐项真实契约/唯一身份/非占位端点验证，未删除有效测试。
