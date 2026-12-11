# HXA-217 请求来源记录格式与成本预评估

日期：2026-09-22。本文是 HXA-217 格式切片的主机预评估，不接受 ADR-AGENT-005，不修改任务状态，也不代表 Android Room 或设备成本已经通过。

## 现有边界

- `ModelRequest.MAX_MESSAGES` 当前为 **512**；请求消息必须非空，末条只能是 `USER` 或 `TOOL`。[`ModelRequest.kt`](../../../core/model/src/main/kotlin/com/hilex/core/model/ModelRequest.kt#L229-L234) [`ModelRequest.kt`](../../../core/model/src/main/kotlin/com/hilex/core/model/ModelRequest.kt#L256-L262)
- 生产 `RandomIdGenerator` 产生 **32 个小写十六进制字符**；`ChatSubmission.clientRequestId` 只是非空字符串，实际路径还会使用常见的 **36 字符 UUID**。[`Identifier.kt`](../../../core/model/src/main/kotlin/com/hilex/core/model/Identifier.kt#L30-L46) [`ChatSubmission.kt`](../../../feature/conversation/src/main/kotlin/com/hilex/feature/conversation/input/ChatSubmission.kt)
- `SessionInputValidation` 对 `inputId` 等输入标识允许最多 **256 个字符**；本次没有把 256 字符当成生产典型，而是额外用 64 字符做通用标识压力场景。[`SessionInputValidation.kt`](../../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/repository/SessionInputValidation.kt#L6-L16) [`SessionInputValidation.kt`](../../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/repository/SessionInputValidation.kt#L71-L73)
- 既有 JSONL 是 `helix.session-export` 版本 1；单行上限 **256 KiB**，文件上限 **128 MiB**。[`SessionExportFormat.kt`](../../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/export/SessionExportFormat.kt#L8-L14)
- 现有导出行包含 `format`、`formatVersion`、`sequence`、`type`、`recordId`、`sessionId` 和 `data`，并要求 record id 带类型前缀。[`SessionExportFormat.kt`](../../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/export/SessionExportFormat.kt#L55-L64) [`SessionExportFormat.kt`](../../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/export/SessionExportFormat.kt#L88-L95)
- 消息本身还可能携带工具调用 ID、工具名、附件引用等结构，因此本测量只估算来源 ID、角色和检查点元数据；它没有把正文、工具参数或附件字节复制进清单。[`ModelRequest.kt`](../../../core/model/src/main/kotlin/com/hilex/core/model/ModelRequest.kt#L112-L150)

## 测量方法

脚本已先落盘，再执行：[`measure-hxa217-request-context-cost.py`](../../../scripts/debug/2026-09-22/measure-hxa217-request-context-cost.py)。

```bash
python3 scripts/debug/2026-09-22/measure-hxa217-request-context-cost.py \
  --output build/hxa217-preparation/request-context-cost.json \
  --model-request core/model/src/main/kotlin/com/helix/core/model/ModelRequest.kt \
  --identifiers core/model/src/main/kotlin/com/helix/core/model/Identifier.kt \
  --session-input-validation core/storage/src/main/kotlin/com/helix/core/storage/repository/SessionInputValidation.kt \
  --export-format core/storage/src/main/kotlin/com/helix/core/storage/export/SessionExportFormat.kt
```

脚本使用合成 ID（ASCII ID 与 `é` Unicode 压力值），不读取会话正文、Room、Provider 或附件。每个场景编码和解析 100 次，统计 Python 主机 `json.dumps/json.loads` 的中位数与 P95；行字节数包含现有 JSONL 外层记录和换行。

候选编码如下：

- `verbose`：每条消息为 `{id, role}`，顶层字段使用完整名称。
- `compact`：每条消息为 `[id, roleCode]`，使用短顶层键；角色码为 `s/u/a/t`，分别代表 `SYSTEM/USER/ASSISTANT/TOOL`。

`SessionInputRepository.appendedForMessages` 明确按 `ModelRequest.MAX_MESSAGES` 接受最多 512 个来源消息，并按 32 条分块查询；因此这次最大场景使用 512 条消息和 512 个 input ID，而不是把 216 的 pending 队列容量误当作请求来源上限。[`SessionInputRepository.kt`](../../../infrastructure/storage/src/main/kotlin/com/hilex/core/storage/repository/SessionInputRepository.kt#L55-L65)

## 最小格式建议（候选）

若 ADR-AGENT-005 后续接受，建议先把清单作为现有 `model_call` 记录的紧凑嵌套元数据候选，不新增独立大制品或正文副本。测量中的 `verbose` 版本只作为可读性对照，不把 session/turn/modelCall 冗余字段当作推荐持久格式：

```json
{
  "v": 1,
  "p": "generation",
  "m": [["<messageId>", "u"]],
  "i": ["<inputId>"],
  "k": ["<checkpointId>", "<coveredThrough>", ["<preservedMessageId>"]],
  "q": "complete"
}
```

`m` 保留请求顺序和角色，`i` 保留实际使用的输入 ID，`k` 表示压缩 checkpoint、覆盖边界和保留消息，`q` 记录采集时的 `complete/incomplete/omitted`。旧版未采集由记录缺失及版本判断，源内容不可用由读取时解析判断，不把二者伪装成采集时状态。session/turn/modelCall 关联优先复用外层 ModelCall 或 JSONL 记录，避免再次存储。Unicode 标识编码为 UTF-8 后可能超出单行上限，必须明确省略状态，不能因为用了短键就取消字节边界。

这只是编码候选：角色码映射、checkpoint 字段、未知版本行为、缺失源语义和是否嵌入 `model_call` 仍需 ADR/实现评审确认。清单只表示本地逻辑请求选用了哪些来源，不表示 Provider 收到、模型理解或最终 wire 字节等价。

## 仍需 Android/实现验证

1. 在最终来源组装、压缩、附件物化和准入之后、Provider 调用之前采集；用真实 Queue/Steer、修订、fork、工具批、附件和摘要检查点核对顺序，不用合成 ID 冒充交付证据。来源列表最多按 `ModelRequest.MAX_MESSAGES=512` 评估，不能把 pending 队列 32 条当成请求来源上限。
2. 用 Kotlin JSON 实现和 Room 事务测量单行、100 次重复历史及长期累计成本；后续 [主机存储成本模拟](../development/hxa-217-kotlin-room-cost-measurement-2026-09-23.md) 使用 Python sqlite3/json 与简化 schema，同时写入两份清单；10 MiB 仅为脚本比较线，不能据此宣称 Kotlin/Android Room 已实测或产品安全预算通过。
3. 在 API29/36 × consumer/developer 四象限验证普通进程中断：采集前、落盘后、Provider 前、Provider 返回后分别核对 ModelCall 终局；清单落盘不能被解释为远端已收到，也不能触发重放。
4. 复用既有 JSONL parser 做旧版无清单、未知版本、缺失消息/checkpoint/附件和导出中删除/取消的兼容测试；不导出正文副本、认证头、Secret、含凭据 URL 或附件字节。
5. Provider 对照仍需按 OpenAI Responses、Chat Completions、Anthropic 的真实序列验证；逻辑来源清单不要求与三类 wire JSON 字节相同，但不能丢消息、工具结果或 input ID 的顺序关系。

本页记录上述 Python 主机格式脚本；2026-09-23 的 Python/SQLite 模拟是后续独立证据。这里的待验列表属于当时研究阶段，后续实现与验收查 HXA-217 完成记录，不能将这些模拟扩写为设备端中断或导出集成通过。
