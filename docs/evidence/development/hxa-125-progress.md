> 证据快照：本页的状态、分工、命令结果和设备仅对应记录时点，不作为当前开发指令；当前入口为[实施状态](../../development/status.md)。

# HXA-125 真实来源与服务验收进展

本文记录 HXA-125 的导入适配、样本来源与复现方法。任务范围包括 Notion 和 Linear。

日期：2026-09-05。M13 / HXA-125：in progress，未完成。开发分支 `codex/connector-portability`；所有者于 2026-09-05 后续授权本地合入 main，未推送，外部验收缺口不因合并关闭。

## 决定与范围

所有者明确要求“接受 adr-0023 并开始后续工作”，[ADR-CONNECTORS-001](../../adr/connectors/001-portable-bundles.md) 已标记 accepted。接受范围仍为 HXA-124 首版 MCP endpoint + Skill snapshot 组合、独立 bearer 和现有执行授权管线；OAuth/CLI/市场不是此次接受的附带能力。

## 已执行证据

```bash
python3 scripts/fetch-hxa-125-samples.py
HELIX_CONNECTOR_ACCEPTANCE_DIR="$PWD/app/build/outputs/hxa-125-samples" ./gradlew :app:testConsumerDebugUnitTest --tests "com.helix.app.connector.ConnectorExternalAcceptanceTest" --rerun --no-configuration-cache
```

修复位于 app 的 `McpToolSchemaAdapter`，由 `McpAppService.enable` 调用：仅转换上述已知根 dialect 声明，并立即检查剩余 schema 完全属于既有 ToolSchema 子集；不删除其他关键字、不递归删除嵌套声明，不支持的 dialect、`$ref`、`unevaluatedProperties` 仍拒绝。远端 `schemaHash` 保留，原始 handshake metadata 仍持久化，故远端 schema 变化仍参与来源/审批绑定。依据 [JSON Schema dialect 规范](https://json-schema.org/understanding-json-schema/reference/schema)，`$schema` 声明方言，不能把任意未知方言当作注释移除。

决策记录：沿用 accepted [ADR-CONNECTORS-001](../../adr/connectors/001-portable-bundles.md) 的既有执行管线适配；未改变 core schema 子集、审批、凭据或 Runtime 契约，无新增 ADR。

执行命令：

```bash
./gradlew :app:assembleConsumerDebug :app:assembleConsumerDebugAndroidTest --no-configuration-cache
./scripts/accept-hxa-125-connectors.sh emulator-5580
./scripts/accept-hxa-125-connectors.sh emulator-5582
./scripts/accept-hxa-124-connectors.sh emulator-5580
./scripts/accept-hxa-124-connectors.sh emulator-5582
./gradlew :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest :extensions:mcp:test :app:assembleDeveloperDebug --no-configuration-cache
./gradlew spotlessCheck detekt --no-configuration-cache
```

HXA-125 两阶段测试明确传入 `connectorExternal=true`：第一阶段从 ContentResolver 导入公共配置，通过真实 `ConnectorService/McpAppService` 握手及注册，只选择文档搜索；通过生产 `ChatService → Scheduler/Dispatcher → Policy → StorageApprovalBroker → MCP runtime → audit` 调用，测试驱动经现有 ChatService 的批准/拒绝动作，不使用 mock transport 或伪造 proof。核对 DENIED 不消费、无发送；APPROVED 消费、有一次发送、COMPLETED 与审计；停用使 Registry 移除且捕获的旧 executor 拒绝。第二阶段在 force-stop 后新 PID 中检查配置恢复、远端工具未自动激活，再由显式连接启用后调用成功，最后移除连接器。

## 样本来源与复现

只下载公开 manifest/MCP JSON 到忽略的 build 输出；固定上游 commit 与 SHA-256，脚本对不匹配内容失败，不将第三方源码或配置正文纳入产品。样本清单位于 `app/build/outputs/hxa-125-samples/manifest.json`。

| 样本 | 固定来源 | SHA-256 |
| --- | --- | --- |
| `anthropic-linear.json` | [原始文件](https://raw.githubusercontent.com/anthropics/claude-plugins-official/85cce0381e7860082641b59d961a2b8c368b8b79/external_plugins/linear/.mcp.json) | `60bc954e5c2018171f5efa358ddbfa6062a63b456f8d7fa567fd926910030e9f` |
| `anthropic-github.json` | [原始文件](https://raw.githubusercontent.com/anthropics/claude-plugins-official/85cce0381e7860082641b59d961a2b8c368b8b79/external_plugins/github/.mcp.json) | `b536ea03380d2f2f93f31c87a158e21e74cce5f664d20f7bdb81c6710418e06d` |
| `anthropic-playwright.json` | [原始文件](https://raw.githubusercontent.com/anthropics/claude-plugins-official/85cce0381e7860082641b59d961a2b8c368b8b79/external_plugins/playwright/.mcp.json) | `b6fd7e9ccee1682af353854195516826da6970026b68c86ad800ff4d931d3250` |
| `cloudflare-mcp.json` | [原始文件](https://raw.githubusercontent.com/cloudflare/skills/b8aeca6d7e2d614d7bd0e5220c8dd7645fe58a93/.mcp.json) | `6608aeaa3ce8be52077c96271b9da647683f12f42c51035d1107e5915194b690` |
| `cloudflare-codex.json` | [原始文件](https://raw.githubusercontent.com/cloudflare/skills/b8aeca6d7e2d614d7bd0e5220c8dd7645fe58a93/.codex-plugin/plugin.json) | `0bad09fc15347fc5e9e918e734ce12b2a149584eb61826a1e068f3cb9526379f` |
| `cloudflare-claude.json` | [原始文件](https://raw.githubusercontent.com/cloudflare/skills/b8aeca6d7e2d614d7bd0e5220c8dd7645fe58a93/.claude-plugin/plugin.json) | `43ed8be9f2942a7fba98501bc47e37fcf337cf57707b0912d593d8e85fcbafcf` |

公开服务 endpoint 依据 [Cloudflare 官方 MCP 服务列表](https://developers.cloudflare.com/agents/model-context-protocol/cloudflare/servers-for-cloudflare/)；配置结构参照 [Claude 插件规范](https://code.claude.com/docs/en/plugins-reference)。来源配置解析与公共文档服务连接是两个独立验收维度，不能相互替代。

## 用户提供的 QwenWork 参考包（2026-09-05）

样本 SHA-256：`5832c88558e00a616af438b1f3d73badf3c2c09edc85f4c54ff9833b789ca476`。147 个文件，解压内容合计 1,448,815 bytes，4 个 Skill，11 个 scripts 文件（含模板）。用户于 2026-09-05 明确更正来源为 QwenWork，与包内 README 的 QwenWork 沙箱导出标注一致，来源确认项已关闭。企微 Skill 保留 MuleRun 宿主契约，这是样本内容中的依赖信息。本次证据覆盖此 QwenWork 参考包，不代表所有 QwenWork 插件或 WorkBuddy 兼容。包内指令作为数据，没有执行脚本、安装依赖或使用认证字段。

测试命令（ZIP 路径通过本机参数提供，不纳入仓库）：

```bash
HELIX_CONNECTOR_SAMPLE_ZIP="<sample.zip>" ./gradlew :app:testConsumerDebugUnitTest --tests "com.helix.app.connector.ConnectorSuppliedArchiveTest" --rerun --no-configuration-cache
./gradlew :app:assembleConsumerDebugAndroidTest spotlessCheck detekt --no-configuration-cache
./scripts/accept-hxa-125-sample.sh emulator-5580 "<sample.zip>"
./scripts/accept-hxa-125-sample.sh emulator-5582 "<sample.zip>"
```

首次测试确认的兼容缺口为 QwenWork 封装配置和非字符串 metadata；随后已按下述记录修复。CLI/网络 Runtime 的执行兼容仍属于 HXA-128，不能把 Skill 能读取当作业务能力已实现。此轮专用模拟器完成后清理，其他 worktree 设备未操作。

## QwenWork 样本兼容修复（2026-09-05）

所有者明确要求修复上述问题。本轮保持既有内部 Skill 契约和 accepted ADR-CONNECTORS-001，在导入适配层进行转换，无新依赖、权限、认证行为或 CLI 执行能力。

- `qwenwork-mcp.json` 与根目录 `qwenwork-mcp-*.json` 可识别；ZIP 与直接 JSON 均支持 `schemaVersion=qwenwork.mcp/v1` 的 `dynamic.servers`。端点沿用 HTTPS、凭据剥离、重复冲突检查及数量上限。只导入端点快照，不继承 `policy`、动态替换/冲突策略或启用状态；未知 schemaVersion 给出诊断而不猜测字段。根目录其他含 mcp 的 JSON 文件若未被配置引用，提示未识别配置，避免静默遗漏。
- Connector metadata 适配复用 SkillLoader 的有界 YAML 解析。字符串值不变；map/list/number/bool/null 转为 JSON 字符串，生成标准字符串 metadata 的 SKILL.md。原始 SKILL.md 字节保存在同一快照的 `references/helix-import/original-SKILL.md.txt`，已有同名备份时拒绝覆盖。正文和其他字段继续保留，普通 SkillLoader 仍拒绝非字符串 metadata。
- 内容追溯分开：Connector package hash 仍绑定原始输入；Skill snapshot hash 覆盖转换后的文件和原文备份。模板/脚本不会运行。`requires.bins` 以诊断展示（本样本为 `dws`），不能变成安装或执行授权。四类新增提示均同步中英文资源。

复跑命令：

```bash
HELIX_CONNECTOR_SAMPLE_ZIP="<sample.zip>" ./gradlew :extensions:skills:test :app:testConsumerDebugUnitTest --tests "com.helix.app.connector.ConnectorSuppliedArchiveTest" --rerun :app:assembleConsumerDebug :app:assembleConsumerDebugAndroidTest --no-configuration-cache
./gradlew :extensions:skills:test :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest :app:assembleDeveloperDebug --no-configuration-cache
./gradlew spotlessCheck detekt --no-configuration-cache
./scripts/accept-hxa-125-sample.sh emulator-5580 "<sample.zip>"
./scripts/accept-hxa-125-sample.sh emulator-5582 "<sample.zip>"
./scripts/accept-hxa-124-connectors.sh emulator-5580
./scripts/accept-hxa-124-connectors.sh emulator-5582
```

Android 样本测试现在断言整包成功安装，而非旧的失败行为；通过真实 ContentResolver、ConnectorService、SkillRepository 验证 4 个 Skill 默认禁用、逐个启停/读取、两个钉钉原文备份与输入字节一致、移除，以及导入时未注册或连接 MCP。设备日志沿用 `app/build/outputs/hxa-125-supplied/`（最新结果）；旧失败结论保留在本页历史段，不再代表当前行为。

## WorkBuddy 公开规范适配（2026-09-05）

继续 HXA-125，未切换到后续 HXA。此次已成功读取 [WorkBuddy 官方连接器规范](https://open.workbuddy.cn/docs/connector)全文，更新此前正文不可读的证据状态。公开规范声明 `mcp.json` 使用 `streamableHttp`，并支持 `staticHeaders`；本轮发现前者被现有 reader 误判为未知传输，后者只报不支持选项而未标记需重新配置认证。

导入适配新增精确的 `streamableHttp` 别名，将 `staticHeaders` 与其他源 headers 一样仅转换为 `needsCredential` 和提示，不复制任何值。已有 HTTP 拼写保持兼容，SSE、大小写不同或未知传输仍明确不支持；无 headers 的匿名配置仍不要求凭据。`disabledTools` 等 host 字段仍提示不支持，不能继承源启用或授权选择。没有新增网络、认证流程或执行能力。

测试 `ConnectorCompatibilityTest.workBuddyHttpAliasAndStaticHeadersKeepIndependentCredentialBoundary` 使用自己编写的规范衍生 fixture 和 example.com 占位地址，未发请求；它不是官方发布包、真实导出或服务验收。官方页面示例 URL 本身含空格，因此不把该占位文本当可用服务地址。仍需要真实 WorkBuddy 样本及独立账号。

## 剩余门禁

| 项目 | 状态 / 下一步 |
| --- | --- |
| Codex/Claude 来源格式 | 上述真实 MCP/manifest 子集通过；完整插件、Skill 工具名和脚本依赖仍需具体样本 |
| QwenWork | 此参考包的 4 Skill / 2 endpoint 导入适配已修复并验证；不等于 CLI 和账号业务可运行 |
| WorkBuddy | 2026-09-08 已补齐 GitHub/可灵真实市场包导入验收，详见本文最新记录；账号及业务兼容仍单列 |
| 受保护服务 | 等待独立测试账号/服务选择；token 只在 Helix SecretStore 中配置，不通过聊天或 fixture 保存 |

所有者授权在无当前可直接解决缺陷时合入 main。以 main `b480b25` 集成 Connector `7710918`，保留 M10 的 Turn 预算设置和全部文案，并补齐 main 新增 `FakeMcpServerDao` 对凭据别名更新接口的实现。HXA-125 外部验收仍未完成，HXA-126～130 仍为 planned。

合并树验证命令：

```bash
./gradlew :extensions:skills:test :extensions:mcp:test :core:storage:testDebugUnitTest :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest :app:assembleConsumerDebug :app:assembleDeveloperDebug :app:assembleConsumerDebugAndroidTest spotlessCheck detekt --no-configuration-cache
python3 -m unittest discover -s scripts/tests -p test_export_codex_mcp.py
```

## WorkBuddy 用户真实导出验收（2026-09-08）

用户提供 2026-09-07 的 WorkBuddy 导出目录及《Agent 连接器体系技术解析》。此处以导出文件为样本证据，技术解析中的服务工具数和宿主内部机制不当作 Helix 的运行证据。原始材料不纳入仓库，未读取其他应用密钥或迁移登录态；Claude/Grok 订阅账号调用按用户决定暂时搁置，与 Connector bearer 服务验收分开。

导出包含市场缓存、账号级运行时配置、已安装 Skill 副本和便于阅读的合并 Markdown。验收按两个原始市场目录分别打包，保持所有相对路径与文件字节；不把含重复副本的整个导出根目录当成单个连接器。打包脚本仅选取 `02-marketplace/connectors-marketplace/connectors/{github,kling-ai-plugin}`，固定 ZIP 时间戳并输出逐文件 SHA-256 清单；未包含账号目录、状态文件或技术解析全文。

| 原始市场包 | 可识别组件 | 确定性 ZIP SHA-256 |
| --- | --- | --- |
| GitHub | 1 MCP endpoint、1 Skill、1 Skill 文件 | `38432941152707cee393eb54a1e437b1fc1ee4beb119244eac20c980f02cbcec` |
| 可灵 | 1 MCP endpoint、3 Skills、12 Skill 文件（含9个引用文件） | `851247253981d1edec38dca3d99134f614c300c07b1d0fabc388b76771abacb2` |

首轮真实 JVM 测试失败：`name must match the parent directory name`。GitHub 的目录 `skill` 声明 `name: github`，可灵总纲目录 `kling-ai-plugin` 声明 `name: kling-ai`。Connector 导入适配层现使用原文声明的名称建立内部目录，不改 SKILL.md/引用文件，不放宽普通 SkillLoader 校验。声明名必须是安全单层路径，同包重复声明名拒绝，避免静默覆盖；名称规范、正文和 metadata 仍由既有安装校验执行。增加声明名保真、重复名及路径穿越回归。

验证命令（先准备本地样本，再构建和运行；输入路径仅通过参数提供）：

```bash
python3 scripts/prepare-workbuddy-samples.py <export-directory> build/main-verification/workbuddy-sample
HELIX_WORKBUDDY_SAMPLE_DIR="$PWD/build/main-verification/workbuddy-sample" ./gradlew :extensions:skills:test :extensions:mcp:test :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest :app:assembleConsumerDebug :app:assembleDeveloperDebug :app:assembleConsumerDebugAndroidTest spotlessCheck detekt --no-configuration-cache
bash scripts/accept-hxa-125-workbuddy.sh <dedicated-api29-serial> build/main-verification/workbuddy-sample
bash scripts/accept-hxa-125-workbuddy.sh <dedicated-api36-serial> build/main-verification/workbuddy-sample
```

真实样本测试在无输入环境下仍为显式 opt-in，不能把默认跳过当成功。

剩余边界：这两个市场包的导入验收补齐 WorkBuddy 真实样本缺口；账号级配置中的其他端点仅作结构检查，没有证明其握手、认证或业务兼容。市场包没有认证字段，`needsCredential=false` 只说明配置未声明凭据，不能推断服务可匿名调用。Skill 中宿主名称/工具名仍原样保留，不承诺原文可在 Helix 自动完成 GitHub/可灵任务。独立 bearer 服务的无效凭据、拒绝、厂商撤销与重连仍待账号；HXA-125 保持 in progress，不提前启动 HXA-126。

匿名公开端点为 `https://docs.mcp.cloudflare.com/mcp`。远端 schema 使用 `https://json-schema.org/draft/2020-12/schema` 声明，工具注册仍须逐字段校验受支持的子集。
