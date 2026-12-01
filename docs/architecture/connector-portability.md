# Connector 能力包与迁移设计

日期：2026-09-05。里程碑：M13。任务：[HXA-124](../development/roadmap.md)。决策：[ADR-CONNECTORS-001](../adr/connectors/001-portable-bundles.md)（accepted）。本页区分公开格式、用户调研观察、当前实现与后续产品方向；不把第三方平台登录态、许可证或服务权益当作可导出资产。

## 1. 设计结论

Connector 是用户管理外部能力的产品单元，包中组合多个 MCP endpoint 与多个 Skill；执行仍归既有 MCP/Tool Dispatcher，知识仍归已有 Skill snapshot。Provider 是模型后端，不需要为每个 connector 新建 Provider。Connector 也不是远程 Worker 或 child Agent。

```mermaid
flowchart TD
    ZIP[插件 ZIP / MCP JSON] --> Preview[本地解析与迁移预览]
    Preview --> Package[连接器记录与内容 hash]
    Package --> Skills[固定 Skill snapshots]
    Package --> MCP[禁用的 MCP 端点]
    Skills --> Read[skills_list / read / read_resource]
    MCP --> Test[用户测试连接与选择工具]
    Test --> Registry[现有动态 Tool Registry]
    Registry --> Dispatcher[Policy / Approval / 执行 / 审计]
    Secret[Helix SecretStore] --> Test
```

采用“文件格式适配 → Helix 内部数据 → 既有运行时”，避免实现四套 host。兼容承诺必须分开：包能解析、组件能安装、端点能登录、工具能调用、整个 Skill 能完成任务。最后一项还受工具命名、脚本依赖、文件路径、服务权益影响。

## 2. 调研材料中需要修正的结论

- **MCP 不要求全量 schema 永久常驻。** `tools/list` 发现与模型上下文装配是不同接口。可先给 catalog、再搜索和加载工具；把 MCP 全部转成 bash 不是节省上下文的必要条件。Helix 仍使用用户选择工具后的注册方式；HXA-127 已实现 tools_search，从当前启用 registry 搜索并向下一次模型请求加载最多16个匹配 schema；2026-09-28 经所有者授权将同一发现窗口扩展到内置/A2A，默认基础工具与有效自动化会话工具单独保留，不扩大执行权限。现行契约见[ADR-MCP-001](../adr/mcp/001-client-and-discovery.md)。
- **远程 MCP OAuth 不要求平台后端代持。** HXA-071 的首版握手历史上只支持手工 bearer；当前 OAuth 核心已按 [ADR-CONNECTORS-002](../adr/connectors/002-oauth.md) 交付，使用 Android public client、浏览器授权、PKCE 与本机 SecretStore。预注册、CIMD 和显式 DCR 后备已实现；Notion、Linear 的登录、指定对象读取、审批拒绝与厂商撤销结果见[厂商验收记录](../development/mcp-oauth-acceptance.md)。其他服务仍取决于各自的注册和回调条件。
- **把 schema 编译成 CLI 不会自动消除 MCP 运行时依赖。** 如果 wrapper 最终仍调用 MCP server，就仍依赖协议与会话。只有重新实现业务 HTTP API 才可能不再走 MCP，那属于新的 adapter。
- **模型能加 `--yes` 时，CLI flag 本身不证明用户批准。** 同样，隐藏工具列表不等于撤销已经排队的调用。宿主必须在执行边界检查当前 enablement；已发出的远端副作用不能靠关开关撤回。
- 环境变量 pop、凭据文件加密、目录 0700 是进程/文件管理措施，不自动隔离同 UID 任意 shell。文档对 QwenWork/WorkBuddy token 位置的观察保留为特定沙箱样本，不能由“没搜到 headers”推导平台绝不会把凭据下发到其他路径。

官方依据：[OpenAI 插件打包](https://developers.openai.com/plugins/build/plugins)、[Claude 插件参考](https://code.claude.com/docs/en/plugins-reference)、[MCP Authorization](https://modelcontextprotocol.io/specification/2025-11-25/basic/authorization)。这些来源支持格式与协议机制；它们不证明用户样本的内部部署方式。

## 3. 可迁移矩阵

| 来源/组件 | HXA-124 的处理 | 不能据此承诺 |
| --- | --- | --- |
| Codex `.codex-plugin/plugin.json` | name、字符串 skills 路径、内联或文件 mcpServers；默认 skills 和 `.mcp.json` | 所有 manifest 扩展字段兼容 |
| Claude `.claude-plugin/plugin.json` | 同一适配入口；默认目录、内联 MCP 与自定义单个配置路径 | hooks、agents、commands、workflow 运行时 |
| MCP JSON | direct server map、`mcpServers`、`mcp_servers`；一个包最多 32 endpoints | `config.toml` 解析；不偷偷按正则解析完整 TOML |
| WorkBuddy/QwenWork 导出 | 用户提供的 `mcp.json` / `qwenwork-mcp.json` + 包内多个 `SKILL.md`；`.codebuddy-plugin/plugin.json` 作为样本格式适配 | 平台私有导出格式、官方市场、付费授权通用兼容 |
| HTTPS Streamable HTTP | 保存端点；用户单独配置 bearer、测试连接、选择工具 | OAuth 自动登录、legacy SSE 自动转换 |
| Skill 正文、references、assets、scripts | 固定快照，沿用 Skill validator；复杂 metadata 在 Connector 导入时转为 JSON 字符串并保存原文备份；脚本不在安装时执行 | macOS/Windows 脚本和 Linux 二进制自动适配 Android |
| Codex `.app.json` / 平台 app ID | 诊断“需新连接” | 用平台 app ID 找到通用服务 URL、复制平台凭据 |
| stdio / CLI | 显式诊断需要 Android Runtime 适配 | 把同 UID PRoot 描述为凭据或网络隔离沙箱；未核验依赖和许可证的任意安装 |
| headers、OAuth、env bearer | 不拷贝值，只记录需要配置认证 | 迁移源账号 token、Cookie 或订阅权益 |
| hooks / rules / agents / commands | 报告不支持，不执行、不作为特权指令注入 | 等价复刻源 host 的策略和角色体系 |

2026-09-05 已读取 WorkBuddy 官方[连接器规范](https://open.workbuddy.cn/docs/connector)正文：公开包使用 `connector-meta.json`、`mcp.json` / `cli.json` 和可选 Skills；这不是 Codex/Claude manifest 的统一格式。已补齐 `streamableHttp` 传输别名和 `staticHeaders` 的独立认证提示；元信息、CLI、OAuth/token 表单与 host 版本条件没有据此获得运行兼容。QwenWork 的[扩展说明](https://docs.qwenwork.ai/features/extensions)说明产品概念，未提供本任务可验证的稳定导出 schema。WorkBuddy 于 2026-09-08 补充用户提供的 GitHub/可灵真实市场包，QwenWork 另有用户提供的真实参考包；样本验收见 [HXA-125 进展](../evidence/development/hxa-125-progress.md)，均不称为官方认证。

## 4. 导入基线与当前生命周期

设置页提供 ZIP/JSON picker，内容只进本地导入流程，不作为聊天附件发给模型。ZIP 可直接装插件目录内容，也可有单一外层目录。解析不落地任意外来路径；拒绝 traversal、symlink/special Unix entry、重名路径、过深/过大配置与解压炸弹。上限：压缩输入与总内容 16 MiB、单文件 4 MiB、配置 256 KiB、1024 entries、64 Skills、32 MCP endpoints。完整包 hash 包括未执行的文件；安装身份、更新替换与会话归属按 [ADR-CONNECTORS-003](../adr/connectors/003-ownership-and-installation.md) 的当前契约处理。

MCP 原始 headers/环境变量不进入持久记录。首版仅迁移无 userinfo/query/fragment/变量占位的 HTTPS URL；不符合的端点给出需配置诊断，用户可修正导出内容后重导。query 经常混有 token，后续可在类型化编辑器明确区分参数与凭据后支持。Connector 内部 Skill 目录按原文声明名归一，文件字节保留；拒绝非单层路径及同包重名，普通 Skill 名称和内容校验不变。源 `enabled/disabled` 不授予 Helix 能力；Skill 按安装 owner 隔离副本和身份；同 hash 不跨安装去重或继承另一来源的选择。安装、启用与会话选择遵循当前归属 ADR。

安装只产生 package 记录与 Skill snapshot；测试连接时才懒注册 MCP，因此导入不联网、不激活任何服务。相同 package hash 的重复安装返回既有记录。MCP 用每次安装专属 UUID 命名空间，避免与用户已有 server 冲突。模型工具名在注册边界生成来源限定的可移植名称，远端原名保留供派发，具体规则见[工具契约 ADR](../adr/tools/001-descriptor-contract.md#可移植工具名与来源边界2026-11-16)。不静默改写 Skill 中的源平台工具名；模型通过当前工具目录发现可调用名称，必要时修改源 Skill 并重导。

用户在密码输入框提供自己的 bearer，只写 SecretStore；Room 仅有 alias。认证配置替换使 MCP disabled，再次测试与选择；空输入复用已存凭据。匿名连接同样可后续补配置 bearer。连接测试使用现有 endpoint gate，不绕过 DNS/TLS/egress 检查。开关不是 Tool Approval：所有调用仍进入原有管线。

停用移除动态工具且使旧 executor 引用在调用前拒绝执行。已经送达远端的调用可以完成，不能声称远端撤销；断线不自动重放。App 进程重启后 package 和 Skill 状态保留，MCP 显示未激活，要求重新测试，不在启动时连接第三方。停用、移除本地连接、厂商撤销 consent 是三种不同动作。

移除、更新、回滚与 owner 隔离的 Skill 内容由 [ADR-CONNECTORS-003](../adr/connectors/003-ownership-and-installation.md)统一规定；本页的首版导入基线不再定义并行安装/手动删除旧版的生命周期。保留固定内容身份、来源归属、凭据隔离和失败可恢复，不用安装成功冒充启用或执行授权。

QwenWork 用户参考包已支持 `qwenwork.mcp/v1 → dynamic.servers`；新增元数据适配保留 `references/helix-import/original-SKILL.md.txt`，普通 Skill metadata 字符串约定不变。源 policy 不转为本地授权，CLI 依赖只展示。

HXA-125 模拟器实测补充：MCP 注册适配允许已知的根 JSON Schema 2020-12 声明，剩余 schema 必须通过原有 ToolSchema 子集校验；保留原始来源 hash。API 29/36 的匿名真实服务调用与跨进程恢复已验证，详见[验收进展](../evidence/development/hxa-125-progress.md)。

## 5. 阶段追溯（2026-09-25）

以下保留截至 2026-09-25 的阶段记录，不作为当前未完成清单；后续 OAuth 真实服务与安全替换以对应 HXA/ADR 为准。当前能力入口为 [status](../development/status.md)，[roadmap](../development/roadmap.md)只索引任务。

1. **HXA-125 已结案**。公开来源与匿名服务已有验收；受保护服务采用 Notion、Linear 的真实账号结果。见[完成记录](../completion-records/HXA-125.md)。
2. **HXA-126 进行中**：预注册 public-client OAuth 核心已整合；两家真实服务注册/redirect 条件与动态注册仍未闭合。
3. **HXA-127 已交付**：大 catalog 渐进发现与 `tools_search` 已进入生产路径；见[完成记录](../completion-records/HXA-127.md)。
4. **HXA-128 已交付**：CLI/stdio 可移植运行时 Spike 已完成，保留其版本/ABI/许可边界；见[完成记录](../completion-records/HXA-128.md)。
5. **HXA-129 已交付**：Connector 安全替换、安装归属和会话启停已完成；见[完成记录](../completion-records/HXA-129.md)。
6. **HXA-130 已交付**：签名索引与来源验证已完成；市场/目录产品能力继续受当前 Connector ADR 与 roadmap 约束，不能由签名来源自动提升 ToolCall 权限；见[完成记录](../completion-records/HXA-130.md)。

## 6. 使用与导出

手机上打开设置 → 连接器 → 导入连接器，选择插件 ZIP 或 MCP JSON；展开 Skill 查看文件清单和有界正文，再安装可迁移部分。连接端点输入自己的 bearer（匿名服务留空），测试成功后选择工具；Skill 独立勾选。具体工具调用仍会按现有 Policy 请求所需批准。

已有 Codex `config.toml` 可用 Python 3.11+ 的[导出脚本](../../scripts/export-codex-mcp.py)转换，仅导出 MCP 部分并去除认证值、stdio 命令和 env。脚本不读环境变量、不联网、不修改原配置，并拒绝覆盖输出文件：

```bash
python3 scripts/export-codex-mcp.py --config path/to/config.toml --output mcp-export.json
```

插件 ZIP 应保留 `.codex-plugin/plugin.json` 或 `.claude-plugin/plugin.json`、`.mcp.json`、`skills/` 的相对结构；WorkBuddy/QwenWork 可导出同形的 `mcp.json` + Skills。不要打包整个 home 或平台凭据目录。没有独立 endpoint 的专有 app 需要向服务商申请 Helix 可用接入，不靠 token 复制解决。
