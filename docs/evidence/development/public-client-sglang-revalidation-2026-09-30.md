# Antigravity 公开客户端恢复与 SGLang 复验

## 授权与范围

所有者明确接受恢复 Developer 实验性 Antigravity 的上游公开客户端参数、保留自定义覆盖，并仅对固定参数申请 GitHub 误报放行；另授权 API36 与本机 SGLang 真实服务测试。不使用真实订阅账号，不将客户端参数视为用户访问令牌，也不声称 Google 已授权 Helix 使用该身份。

## 实现

- Runtime 仍只进入 Developer 包，默认参数来自已核对的 `V1ki/dsh-plugin-subscriptions`；环境变量必须成对提供，同时空值可禁用。PKCE、state、loopback 和私有进程不变。
- 本地扫描仅豁免 `runtime/cli-app/build.gradle.kts` 中两个指定变量声明的精确 SHA-256 匹配；其他路径、变量、参数变化或其他凭据继续拒绝。全工作树和暂存区共用该规则，错误 fail closed，不输出命中内容。不是关闭 Google 格式检测。
- 原缺配置及零网络请求测试保留，设备夹具调整为默认配置可用但不自动登录。
- 方案与限制记入[Provider ADR](../../adr/provider/002-subscription-adapters.md)，先前清理历史和显式配置的验收仍属当时版本，不改写其结果。

## 来源

- [上游公开客户端配置](https://github.com/V1ki/dsh-plugin-subscriptions/blob/main/src/providers/antigravity-oauth-client.ts)：两参数与本地恢复值逐项比对一致，不运行上游代码。
- [GitHub 官方针对性放行 API](https://docs.github.com/en/rest/secret-scanning/secret-scanning#create-a-push-protection-bypass)：使用实际命中的 placeholder 与明确原因，不关闭保护。
