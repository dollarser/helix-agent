# HXA-126：客户端注册与 OAuth 回调绑定增量

2026-10-01，基于 `05e91003` 的客户端注册与回调绑定设计。

## 实现

按 MCP 2026-07-28 规范，保留预注册公共客户端，增加支持时的 HTTPS Client ID Metadata Document（CIMD），动态注册只作为显式确认后的兼容后备。界面展示 issuer、注册目标与精确 redirect；发现配置不自动 POST，不启用工具或提交用户账号。CIMD 精确校验 client_id、公共认证方式和 redirect，禁用重定向，复用受控 DNS/端点检查、有界响应和超时。

注册写前状态、issuer/redirect 归属、配置选择和发布代数保存在现有 SecretStore；未知结果不自动重注册。显式忘记不会声称远端注销。晚到的 GET/POST 不得覆盖新选择或恢复已忘记配置；已选 CIMD 在登录前重新校验。

修复了元数据声明必需的 `iss` 未持久化的问题：包括错误回调在内均精确校验，缺失、不同大小写/端口/尾斜杠不当作相同 issuer。短期 attempt codec v2 必须带布尔规则；旧 attempt 重新登录，不降级为 false。刷新、设备码申请/轮询携带原 resource，OAuth POST 不透明重试。

追加修复登录准备竞争：在元数据/设备码 I/O 前持久预留准备身份；取消、新请求或清理后旧准备不可创建有效 attempt。UI 在启动协程前标记忙碌，取消同时取消准备与轮询 Job；持久代数而非 UI 标志决定旧结果能否发布。

## 官方依据

- [MCP 2026-07-28 客户端注册](https://modelcontextprotocol.io/specification/2026-07-28/basic/authorization/client-registration)：预注册、CIMD 与 DCR 后备。
- [MCP 2026-07-28 授权](https://modelcontextprotocol.io/specification/2026-07-28/basic/authorization)：issuer 精确匹配及 resource 绑定。

2026-10-01 读取官方正文；未复制外部代码、添加框架或升级依赖。App 单测显式依赖项目已锁定的 OkHttp 5.5.0，以验证现有传输；仅修改测试配置锁，不新增生产依赖。

## 主机检查命令

```bash
python3 scripts/with-host-slot.py -- ./gradlew test detekt spotlessCheck \
  :app:lintConsumerDebug :app:lintDeveloperDebug \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest \
  :runtime:cli-client:assembleDebugAndroidTest --continue --console=plain
```

CIMD 消费端校验已发布的元数据。托管文档、自有 HTTPS 域名、App Link 关联和签名身份需要发行方提供。Device Flow 在进程死亡后由用户重新发起。
