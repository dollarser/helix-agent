# Bug Fix: Connector OAuth 合并前缺陷修复

Status: fixed
Date: 2026-09-21
Related HXA: HXA-126
Affected modules: app Connector/MCP, extensions/mcp

日期：2026-09-21。所有者明确要求修复候选分支并合入 main。原候选 `7c618e0e`、main 同步 `dd40563d` 及失败探针 `a80bf832` 的事实见[合并前复核](../evidence/development/hxa-126-merge-review-2026-09-21.md)。本记录只覆盖当前切片，HXA-126 仍开放。

## Problem

早期候选直接使用外部 state 作为文件路径，已复现删除 attempt 目录外的 JSON；同时缺少回调/资源绑定、机密 verifier 存储及真实刷新接线。

## Impact

已安装候选存在私有 JSON 被破坏和凭据误绑风险，过期登录无法可靠恢复。未合入 main 的旧代码不构成当前主分支事故。

## Root cause

普通原子文件写入不等于一次性消费；UI 登录成功不等于 OAuth 凭据生命周期完成。旧 fixture 只覆盖顺序成功和简单失败，未覆盖路径、进程与并发边界。

## Fix and invariants

- 外部 state 先限定 ASCII 字符集和长度，再访问文件；拒绝 symlink 和内容 state 不一致。原子移动到独占 claimed 文件后消费，防止并发兑换；解析失败不会删除目录外的 JSON。
- code verifier 进入 SecretStore；普通 journal 使用版本 1 codec，只含元数据。回调校验安装包专属 scheme、authority、完整路径、重复参数及返回的 issuer；取消/替换登录通过持久 generation 拒绝迟到结果。
- OAuth token 与绑定及过期资料写入加密记录；MCP 实际 handshake 和 tools/call 前执行绑定验证与刷新。同一 owner 的并发请求重新读持久状态，成功只刷新一次；刷新前标记不明结果窗口，进程死亡/错误后不自动重试 rotation。原有 bearer 路径保留。
- 厂商识别采用精确 HTTPS 主机，移除未知归属的默认 Client ID。泛用 metadata 校验 resource/issuer，每个网络端点继续经过现有 SSRF/DNS gate；禁用重定向并有界读取响应。浏览器登录与 Device Flow 都是用户动作。
- 撤销结果与本地清除分开显示；取消保留取消语义；错误不回显原始 token response，成功事件不携带 token。i18n、精确 manifest 路径与 Compose 资源/URI lint 一并修复。

Slack 特有规则采用[官方 PKCE 说明](https://docs.slack.dev/authentication/using-pkce/)与 [auth.revoke](https://docs.slack.dev/reference/methods/auth.revoke/)，并没有把 `auth.test` 当撤销或把当前 App 注册配置当作已验。设计范围见 [ADR-CONNECTORS-002](../adr/connectors/002-oauth.md)。

## Alternatives considered

不通过关闭检查、禁用整个 OAuth 能力或增加后端代持来绕过问题；沿用现有 SecretStore、MCP transport 和 Policy。无需改变 Room、CLI Runtime 或模型工具权限。

## Regression verification

用 `run-oauth-boundary-probe.py` 对实际编译类检查消费返回 null 和无关 JSON 保留。`accept-hxa-126-oauth.py` 通过真实 Android Keystore 验证杀进程后新 PID 恢复与一次性消费。扩展回归将 seed/recover 分批运行，逐批使用独立端口，检查各渠道 loopback 条件。

[本次完整 CI](https://github.com/dollarser/helix-agent/actions/runs/35592414406)

## Residual risk

两家真实服务、动态注册、App Link、自有 client metadata document 和发行项未完成。自定义回调必须与当前安装包的 URI 一致；早期试验分支的通用 `helix://` 和未绑定凭据不作为可自动迁移的授权，需重新登录。设备码登录进程死亡不自动重启网络轮询。OEM/Doze/热压仍不计通过。

## Related records

[HXA-126](../development/tasks/HXA-126.md)、[OAuth ADR](../adr/connectors/002-oauth.md)、[合并前复核](../evidence/development/hxa-126-merge-review-2026-09-21.md)。
