# Connector 导入材料与复跑方法

本页保留历史交接来源；当前可复用入口为[外部样本说明](../../../scripts/fixtures/connectors/README.md)。2026-10-16 的 [HXA-299](../../completion-records/HXA-299.md) 已将 QwenWork 原包、WorkBuddy 两个市场包与六份固定公开配置集中到忽略的 `scripts/local/fixtures/connectors/`，由本地 manifest 校验，不受 `gradlew clean` 影响。原件与旧证据保留，不提交第三方内容或凭据；真实账号验收不由导入通过推导。

样本包含用户提供的 QwenWork ZIP、技术调研原件、固定公开配置和来源 manifest。第三方内容只作不可信输入，不随仓库分发；由本地 manifest 核对相对路径、大小和散列。不要把凭据放入样本或输出。

## 当前复跑入口

以下在仓库根执行。先按样本说明 prepare；每轮使用新的输出目录，错误/改变的输入或跳过不能成为 pass：

```bash
python3 scripts/connector-samples.py test offline --output build/connector-samples-offline
python3 scripts/connector-samples.py test public-mcp --output build/connector-samples-public
```

第二条是独立显式联网的匿名文档 MCP 服务验收，不需要样本路径、账号或真实模型。直接 Gradle 执行时，`HELIX_CONNECTOR_ACCEPTANCE_DIR` 现在只启用离线解析；联网另需 `HELIX_PUBLIC_MCP_ACCEPTANCE=true`。设备入口与实际参数见样本说明，不能盲用历史 serial/包名；按当前 [AGENTS 设备范围](../../../AGENTS.md#verification-and-device-authorization)区分项目模拟器预授权与真机明确授权，复跑入口本身不授予外部服务或设备权限。
