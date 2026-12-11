# HXA-217 请求来源记录主机存储成本模拟

日期：2026-09-23。 设计依据见 [ADR-AGENT-005](../../adr/agent/005-session-jsonl-export.md) 与 [HXA-217 完成记录](../../completion-records/HXA-217.md)。
关联基线评估：[主机格式预评估](../research-history/hxa-217-request-context-cost-evaluation-2026-09-22.md)。

## 测量目标与方法

脚本在主机使用 Python `sqlite3`、`json` 和简化 schema，同时写入 `model_calls.requestManifest` 与 `request_manifests`。

### 测量参数
- **模拟引擎参数**：脚本显式设置（`page_size = 4096`，`journal_mode = WAL`，`synchronous = NORMAL`，`foreign_keys = ON`）。
- **编码参照**：生产 Kotlin 类型为 [`CompactManifestCodec`](../../../core/model/src/main/kotlin/com/hilex/core/model/RequestContextManifest.kt)；测量脚本独立实现 Python 紧凑元组与截断逻辑，不能用其输出证明 Kotlin 守卫或性能。
- **长任务模拟**：单会话内连续执行 **100 次模型调用**（每次调用保存当前完整请求来源上下文，包含随轮次累积的历史消息引用与 input IDs）。 对照典型输入、最大合法引用集合及长 ASCII/Unicode 标识，统计单行字节、数据库与 WAL 占用和事务耗时。
- **执行脚本与测试**：
  - 当时的测试套件：[`RequestContextManifestBenchmarkTest.kt`](https://github.com/dollarser/helix-agent/blob/832020703108d6fad79fc1ccf55fc24bb1d554db/core/model/src/test/kotlin/com/helix/core/model/RequestContextManifestBenchmarkTest.kt)；重复基准在后续 CI 精简中移除，当前边界回归为 `RequestContextManifestTest`。
  - 测量脚本：[`measure-hxa217-kotlin-room-cost.py`](../../../scripts/debug/2026-09-23/measure-hxa217-kotlin-room-cost.py)

## 测量限制

- 事务包含两份清单，不能据此区分单一生产表的成本。
- 256 KiB 截断属于 Python 模拟，生产 Kotlin 上限和畸形输入由 `RequestContextManifestTest` 等回归检查。
- 10 MiB/64 MiB 是脚本选用的比较线，不是已接受的产品配额或普遍安全线。
- 级联删除使用自建 schema。`VACUUM` 后还需合计 WAL 才能判断完整磁盘回收。
- Android 端侧性能、生产 Room 生命周期及长稳需要独立测量。
