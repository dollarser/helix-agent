# ADR-CONNECTORS-002: Connector public-client OAuth

Status: accepted
Date: 2026-09-21
HXA: HXA-126
Deciders: project owner (2026-09-21 merge and bug-fix authorization)

## Context

所有者在合并前复核发现缺陷后，明确授权修复并合入 OAuth 分支。此决定接受端侧 public-client 登录设计，不把本地合并与真实服务账号验收混为一谈，也不改变既有工具授权边界。

## Decision

在现有 HTTP MCP 服务层增加独立 public-client 登录；保留原有 bearer。已支持预注册、CIMD 与用户显式确认的 DCR 后备。自有 HTTPS 元数据托管、App Link 关联与签名仍需相应输入，见 [HXA-126](../../development/tasks/HXA-126.md)。

- 登录仅由用户在 Connector 原生页面主动发起，打开外部系统浏览器，不使用内置 WebView 登录、不读取第三方 Cookie、CLI 或其他 App token。
- 发现 resource metadata 和 authorization-server metadata，分别校验 endpoint/resource/issuer 绑定。元数据与重定向的网络请求复用现有 SSRF、响应大小、超时和重定向限制；发现不能扩大允许的网络域或工具权限。
- 客户端身份优先使用已配置预注册 public client；否则服务器声明支持时使用用户/构建者已托管的 HTTPS client metadata document（CIMD），精确核对 client_id、redirect_uris 与 public-client 模式。DCR 仅为兼容的显式后备：展示 issuer/注册目标/redirect，用户确认才发送，声明 native application_type，禁用透明 POST 重试，结果按 issuer+redirect 持久绑定；未知交换不悄悄重注册。client secret 不编进 App；不虚构域名或自动发布元数据/App Link。
- 服务同时声明CIMD与DCR、但用户没有自有元数据文档时，初始仍只显示CIMD；用户明确选择“使用兼容注册”后才显示注册入口，再次确认精确目标才发送POST。默认调用仍拒绝在CIMD可用时注册，只有本次显式后备选择可放行；读取文档失败不自动降级，不覆盖已有/未知注册、不改变现有账号授权或工具选择。
- 服务明确支持时可使用 Device Authorization；设备码存 SecretStore，轮询受服务有效期、间隔和取消约束，token 仍绑定本地 server/resource/client。进程死亡不自动重放登录或恢复后台轮询。
- 使用 PKCE S256 和每次新的高熵 state。回调 URI 与实际 applicationId/登录 attempt 精确绑定；优先使用发行方已验证 App Link，尚无域名时只在服务接受的场景使用包名派生的私有 scheme，本轮为 `${applicationId}://oauth/mcp/callback`（同包也可配置 `/callback`）；Standard 和 Pro 的回调 scheme 分别为 `com.hilex.agent` 和 `com.hilex.agent.pro`。拒绝缺 state、重复回调、错误 issuer/resource、回调 URI 不一致和过期 attempt。
- attempt 保存 serverId、issuer、resource、clientId、精确 redirect、scope、截止时间及 authorization_response_iss_parameter_supported。声明为 true 时回调必须带 iss；任何存在的 iss（包括错误响应）都与已验证 issuer 作解码后精确字符串比较，不折叠大小写/端口/斜杠。新尝试使用包含该字段的新版本，旧短期尝试缺契约时重新登录，不按 false 降级。code verifier/token 进入 SecretStore，普通 journal 只存别名及非敏感状态。10 分钟 TTL，一次性消费，取消/失效清理临时 Secret。
- 授权、换 token、刷新和 Device token 使用原 resource。refresh 为相同 issuer/resource/client 绑定上的 single-flight 操作，结果先安全落盘再切换引用。token 交换/刷新中崩溃且远端结果不明确时显示重新登录，不假设重放一定安全；禁用 HTTP 客户端透明 POST 重试。回调重放不得二次兑换 code。
- access token 只发送给绑定的 MCP resource，refresh token 只发送给绑定的 token endpoint；不进入模型参数、日志、安装包、Skill 或 Connector 导出。撤销分别显示本地清除与厂商 revoke 是否成功，不能把删本地 token 冒充厂商撤销。
- MCP 传输将凭据视为不透明值，接受1～4096字节无空白的可见ASCII并原样置于Authorization请求头；拒绝空值、超长、控制字符、空白及非ASCII。该兼容选择覆盖实际服务返回的冒号分隔token，是超出RFC6750 `b64token`字母表的部署兼容，不宣称冒号属于该ABNF，也不编码/截断/修饰凭据。长度、resource/issuer绑定、SSRF及拒绝跨源重定向保持。凭据格式失败用固定类别呈现，不把异常正文或凭据显示给用户；OAuth已授权与MCP连接就绪分开。
- OAuth 成功仍不自动启用工具；回到原有 testConnection、用户工具选择、MCP bridge、Dispatcher/Approval。运行中遇到需要新 scope 的响应只呈现登录动作，不让远端响应替用户增加 scope 或重放有副作用调用。
- 常规入口为“连接账号”：用户点击后发现元数据并复用当前服务已保存的客户端身份，再打开系统浏览器。Client ID、scope与精确回调默认收于高级连接设置；无可复用身份时显示CIMD/显式兼容注册或手动配置指引，不自动创建客户端。手动身份与注册身份均独立于账号token保存，断开账号不删除客户端；复用必须匹配server、issuer与redirect，显式服务选择优先于共享注册记录。Linear官方主端点默认请求read；其他服务不通过枚举全部scope扩大权限。
- 连接发现的单个工具Schema默认上限128 KiB，整体元数据仍为512 KiB；完整保留Schema，不截断或删除校验字段。超限单独提示为本地兼容限制，不误报需要重新授权；连接测试不调用业务工具。
- MCP适配层对精确声明默认2020-12方言的Schema按其format-annotation语义归一化，仅在Schema位置移除字符串format注解；保留原始哈希和其他校验字段。属性名及enum字面量不作为Schema关键字遍历；未知方言、嵌套方言、显式$vocabulary/format-assertion和不支持约束继续拒绝。内置工具子集不扩大。

实现模块：extensions/mcp 的协议/状态机与 transport，app/mcp 的 SecretStore/attempt 协调与回调 Activity、原生 UI；不变更 CLI Runtime、核心 Tool Approval 或 Room schema。持久 attempt 使用 app-private 原子文件；若实现中证明需要跨库事务，须回到本记录补充设计。

## Alternatives considered

- 继续手填 bearer：保留作为兼容路径，但不能接仅支持 OAuth 的服务。
- 复制源宿主 token/client identity：不选择，无法形成 Helix 自有身份、生命周期与撤销保证。
- 后端代持 OAuth：引入项目后端、用户凭据托管和额外运维，不在本次 Android 单机范围。
- 无差别 loopback HTTP 回调：需额外监听端口和存活管理，不作为 Android 首选；仅在明确服务约束与独立设计下再评估。

## Consequences

新增一个 OAuth 状态机和回调入口，需控制配置/后台恢复成本；用户保留现有 bearer 用法。MCP OAuth 不赋予 Android 权限或 Tool Approval，也不改订阅凭据归属。服务不支持 public client、redirect 或组织未准入时明确不可连接，不能以 Web 登录成功代替 MCP 调用。

## Verification

已核实当前实现、合并前文件删除复现及Slack public-client PKCE官方说明。测试数字与状态见HXA-126及其证据。Notion、Linear 的真实登录、指定对象读取及 Dispatcher 审批拒绝已验证，两家厂商撤销后使用原凭据独立探测均由 HTTP 200 变为 401。Notion 自然刷新和重启复用已验证，Linear 自然刷新未单独验证，最近一次 Notion 撤销后重连未确认。详见[厂商验收记录](../../development/mcp-oauth-acceptance.md)。

实现与合并门禁：运行 `:extensions:mcp:test`、双 flavor App JVM/构建、spotless/detekt/lintDebug/lintRelease、i18n/docs/ADR/secrets 门禁；建立 `accept-hxa-126-oauth` 专项测试，API29/36 验证错误 state/issuer/resource、取消、过期、进程死亡、重复回调、刷新竞争和断网。2026-10-15 Owner 已结束 Notion、Linear 指定服务测试，未执行的刷新、拒绝回调或重连场景保留各自记录。

## Reconsider when

真实服务要求 confidential client、自有 HTTPS 域名不可用、Android 回调无法可靠恢复，或需要服务器代持/跨 UID 凭据流时，先重新评审，不能默默降级到导入第三方登录态。

## Decision history

- 2026-10-15：Owner要求优化MCP连接并完成重构前收尾。参考[Codex MCP](https://developers.openai.com/codex/mcp)的独立登录、配置身份优先与客户端复用、[Claude Code MCP](https://code.claude.com/docs/en/mcp)的自动发现/特殊服务预注册入口和[OpenCode MCP](https://opencode.ai/docs/mcp-servers/)的常规低配置连接，采用连接账号为主、高级参数折叠、手动身份持久复用。Helix继续使用Android精确私有scheme及显式注册确认，不复制桌面loopback监听、ChatGPT托管身份或自动POST策略；参考只用于行为比较，未复制代码。
- 2026-10-15：Owner要求继续收尾。真实Notion/Linear均支持CIMD及DCR，但无自有HTTPS文档，旧UI/服务层没有可达的显式后备；本轮补齐双次用户动作的兼容入口及默认拒绝/持久化/取消回归。参考[当前MCP注册规范](https://modelcontextprotocol.io/specification/draft/basic/authorization/client-registration)及[Notion官方接入指南](https://developers.notion.com/guides/mcp/build-mcp-client)；DCR已弃用，保留为无文档时用户选择的兼容方式，不作为新接入首选。自有HTTPS文档、签名与App Link不随此虚构交付。
- 2026-10-15：Owner继续Notion真实账号连接修复。原生OAuth已授权，实际tools/list后的80,556字节Schema被旧64 KiB本地上限拒绝；默认单Schema调整为128 KiB，保留总量、网络响应及授权边界。参考[MCP工具定义规范](https://modelcontextprotocol.io/specification/2025-11-25/server/tools)，未复制实现，也不把本地大小预算描述为协议限制。
- 2026-10-15：随后选择notion-search/fetch暴露2020-12日期format注解被工具子集拒绝。按[JSON Schema 2020-12 第 7.2 节](https://json-schema.org/draft/2020-12/json-schema-validation#section-7.2)仅处理默认方言注解，不移除强制约束或扩大校验引擎；超限与格式不兼容以固定类别提示。真实账号激活与读取仍按实际结果记录。
- 2026-09-21：所有者接受预注册 public-client OAuth 合并与缺陷修复，真实服务验收保持独立。
- 2026-10-01：所有者授权依次完成剩余任务；接受 HXA-126 的 CIMD 优先/显式 DCR 后备与严格 issuer/resource 增量。设计接受不表示新增实现、设备或账号已通过。
- 2026-10-14：Owner要求修复日常API36真实Linear授权后的连接失败。实际异常位于Bearer字符白名单，当前凭据含冒号；采用上述不透明、请求头安全的传输契约并补握手/实际工具调用及危险输入回归。参考[MCP Python SDK原样设置Authorization](https://github.com/modelcontextprotocol/python-sdk/blob/main/src/mcp/client/auth/oauth2.py)和[RFC6750 第 2.1 节](https://www.rfc-editor.org/rfc/rfc6750.html#section-2.1)，未复制源码；真实服务修复后验收另记，不因主机通过推断账号流程全部通过。

## References

- [MCP 2026-07-28 客户端注册](https://modelcontextprotocol.io/specification/2026-07-28/basic/authorization/client-registration)：预注册/CIMD/DCR 优先级与 issuer 绑定；DCR 已降为兼容后备。
- [MCP 授权响应要求](https://modelcontextprotocol.io/specification/2026-07-28/basic/authorization)：iss 精确匹配和 resource；2026-10-01 已读取官方正文。

- [实施状态](../../development/status.md)
- [开发路线](../../development/roadmap.md)
- [主题入口](README.md)
- [Slack PKCE](https://docs.slack.dev/authentication/using-pkce/)：公有客户端和自定义 scheme 条件，实际 App 仍须启用 PKCE。
- [Slack 撤销](https://docs.slack.dev/reference/methods/auth.revoke/)：服务结果与本地清除分开报告。
