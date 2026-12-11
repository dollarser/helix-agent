# 工具 Schema 重构计划

已按 [ADR-TOOLS-001](../adr/tools/001-descriptor-contract.md#schema-proposal) 完成实施，Standard 与 Developer 均通过 Debug 宿主门禁和 API 36 模拟器验收。交付目标是让新增工具只在所属模块定义一次参数语义，新增 Provider 只在协议出口处理已证实的方言差异。[五组研究表](../research/topics/tool-schema-projection-2026-12-09.md#逐工具对照)保留了重构前的声明和逐字段建议。

## 实施顺序与完成条件

| 阶段 | 修改入口与工作 | 完成条件 |
| --- | --- | --- |
| 1. 建立可比基线 | 从 Standard、Developer 实际启用路径取得工具名及投影，核对固定名并集 131 项。用合成 MCP 与 A2A 配置覆盖五类动态入口，单独记录 Responses 托管搜索。复用已有投影和编码器测试，在断言中区分业务属性名与 Schema 关键词。 | 能从失败用例定位到工具名、属性路径、声明层与出口。覆盖有无 Skill 候选、必填和可省略参数、数组元素、嵌套对象、字典值、无参工具。动态服务器用例可重复。 |
| 2. 用文档工具打通定义到执行 | 从 `ToolDescriptor`、`ToolModelSchemaProjection` 与文档工具作者入口接通同一份字段定义。以 HTML 转 PDF 先走通一次：删除模型投影里的文件名特殊处理，改由导出工具声明输出名可选，同时修改执行 Schema、导出器、消费者及使用说明。其余四个文档工具按表迁入。 | 内联 HTML 与输入路径分别能导出；双来源、无来源、非法指定名称和超出字节限额有明确失败。省略文件名时即使并发导出也不覆盖已有文件，成功结果指向本次实际生成的 PDF。普通请求省略已审定的正则、长度与对象成员数约束。 |
| 3. 迁入其余四组工具 | 依次处理文件/运行时/时间 21 项、会话与控制 43 项、浏览器与联网 21 项、设备/UI/Root 41 项。每组在所属模块同步迁入定义、调用者和聚焦测试，清除被替代的内部分支。文件路径与 Bash 展示说明继续在实际选中工具上可见；Skill 接收精确名称并绑定原请求目录。 | 逐组对照根、字段、数组元素、嵌套对象。五组合计 131 项，普通模型输入根封闭 21 项、其余 110 项省略该键。相同输入在执行层的默认值、校验及副作用与已审契约相符。 |
| 4. 核验动态来源与各出口 | 核对独立 MCP、插件 MCP、自有原生插件、宿主生成的 A2A/资源工具及服务托管搜索。工作集成本与 `ChatRequestAssembler` 使用相同请求上下文。对 Chat、Responses、Anthropic、Codex 订阅、Antigravity 两种实际字段分别检查最终编码。 | 合成 MCP 收到原工具名和参数；不支持的 Schema 在现有准入层报告失败。错误、输出校验、取消、撤销均可区分。托管搜索按协议发送类型声明。更换出口时，授权绑定、执行目标和来源身份正确。 |
| 5. 删除旧路径并完成验收 | 检索全部消费者，包括提示、帮助、随包 Skill 和测试，删除兼容旧内部格式的读取、别名与回退。检查执行契约变更后的审批、重投递、并发和恢复。按下述门禁验证同一候选。 | 当前消费者全部使用目标契约；原请求重投递按身份去重，新请求正常授权，未知副作用不自动重放。记录实际通过的渠道、出口、设备和服务范围。 |

各组采用“更新定义与消费者 → 跑聚焦检查 → 切换并清除旧路径”的顺序。阶段 2 的 PDF 可选输出名已随 ADR 获批，导出器与调用方同时切换。其他工具若发现需要改名、合并、删除，或改变参数的单位、必填与省略语义，先在原 ADR 补充对应依据与影响，再实施该项。每批在可独立构建和测试的边界完成；需要撤回时按整批源码回退，在途调用按已持久化的真实状态恢复。

## 验收结果

- 宿主 Debug 门禁通过，Standard 与 Developer 的应用和 AndroidTest APK 均构建成功。JUnit 报告包含 9,478 项，失败与错误均为零，12 项外部资料或服务用例按其前置条件跳过。覆盖模型声明与执行身份、注册表快照、工作集预算、协议编码、MCP 合成调用及 PDF 并发发布。

- API 36 项目模拟器在同一最终构建上通过 10 项设备验收，无跳过。Standard 注册 101 个固定工具，其中 21 个模型输入根显式封闭、80 个省略该键。Developer 注册 131 个，其中 21 个显式封闭、110 个省略。两个渠道均验证了文档插件选择、发现与撤销后的可见性，以及工具结果持久化与回灌。
- Developer 的真实 `gpt-6-luna` 服务接收了 PDF 工具声明，首次调用仅传 `html`。另一条正常 App 对话省略文件名并完成导出，持久化回执指向实际 PDF，制品大小与哈希匹配，最终模型回答包含该次生成的完整路径。设备旅程还验证了 PDF 分页和渲染、来源权限拒绝与重名不覆盖。其他模型出口由宿主编码器与合成协议测试覆盖。
- 日用模拟器 `Helix_API_36` 已覆盖安装 `com.hilex.agent.pro`。设备端 APK 的 SHA-256 与通过上述验收的 Developer Debug 候选一致。

本轮注册断言覆盖固定名集合、模型输入根和当时的声明成本。当时 Skill 声明与候选无关；按名称调用落地后，工作集估算和请求组装均使用本次请求的有效名称表，见 [Skill ADR](../adr/skills/001-authoring-and-installation.md#name-activation-proposal)。本轮合成 MCP 用例覆盖普通参数和有效结构化结果。其他数值和远端输出反例见[重构后复审](../research/topics/tool-schema-projection-2026-12-09.md#重构后复审协议运行值与验收边界)。

## 实现与验收入口

- **定义与投影。** 在现有 descriptor、投影和注册接口内演进。保留执行 Schema、输出约束和安全字段参与真实契约身份计算的语义；模型侧说明或字段投影不能作为审批凭据。优先扩展已有测试，覆盖省略参数、未知字段和原请求的会话选择。[执行契约](../../tools/framework/src/main/kotlin/com/hilex/tools/framework/ToolDescriptor.kt) · [模型投影](../../app/src/main/kotlin/com/hilex/app/application/tools/ToolModelSchemaProjection.kt) · [投影测试](../../app/src/test/kotlin/com/hilex/app/application/tools/ToolModelSchemaProjectionTest.kt)
- **发现与协议。** 用同一合成会话对照工作集、实际选集、最终请求及调用返回。区分公共投影、目标方言转换和远端作者声明。扩展现有编码器、MCP 和 A2A 测试。[工作集](../../app/src/main/kotlin/com/hilex/app/mcp/ToolDiscoveryWorkset.kt) · [请求组装](../../app/src/main/kotlin/com/hilex/app/chat/ChatRequestAssembler.kt) · [MCP 准入测试](../../app/src/test/kotlin/com/hilex/app/mcp/McpToolSchemaAdapterTest.kt) · [A2A 测试](../../extensions/a2a/src/test/kotlin/com/hilex/extensions/a2a/A2aDynamicToolBridgeTest.kt)
- **宿主与设备。** 每批先运行能观察该变更的 JVM 用例，最终运行 `scripts/check-all.sh --debug` 并显式编译受影响渠道的 AndroidTest APK。在授权的本地项目模拟器安装同一成功构建的 Debug 候选，覆盖 Standard、Developer 代表旅程，按项目约定覆盖安装日用 Developer 候选。GitHub CI 仅运行宿主门禁。[门禁脚本](../../scripts/check-all.sh) · [设备矩阵](verification-matrix.md) · [两渠道注册与工作集验收](../../app/src/androidTest/kotlin/com/hilex/app/RegisteredToolModelSchemaDeviceTest.kt) · [PDF 导出旅程](../../app/src/androidTestDeveloper/kotlin/com/hilex/app/documents/HtmlPdfExportJourneyDeviceTest.kt)
- **模型端效果。** 使用合成输入和项目已配置服务复核 PDF 已知 400；独立记录声明获接收、首次填参、执行效果、结果持久化与模型消费。在权限缺失、取消或进程恢复场景验证用户可见结果。仅对实际运行的服务和设备报告通过；原始验证产物留在本地。[声明与首次填参探针](../../app/src/androidTestDeveloper/kotlin/com/hilex/app/documents/HtmlPdfSchemaProbeDeviceTest.kt) · [执行、持久化与模型消费旅程](../../app/src/androidTestDeveloper/kotlin/com/hilex/app/documents/HtmlPdfLunaJourneyDeviceTest.kt) · [历史对照范围](../research/topics/tool-schema-projection-2026-12-09.md#已有实验回答了什么)
