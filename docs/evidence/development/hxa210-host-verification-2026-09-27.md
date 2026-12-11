# HXA-210 Workspace 主机实现与验证

## 存储决定与实现范围

所有者明确选择开发期 Room v1 baseline，仅保留文件。schema 仍为 version 1，增加 workspace resource、session binding、model-request binding 三张表，共 51 tables；没有 v1→v2 migration。旧共享文件不迁移、不删除，也不承诺保留旧开发数据库的会话行与产物索引。

本次实现覆盖：独立默认目录、资源身份和可用状态、规范等价 Path 去重、请求绑定与 revision、文件与 Linux Job 输入/输出参数冻结、项目指令来源、绑定后的 Git/手动终端来源、SAF 原位文件后端、私有备份回收站、会话设置和目录能力说明。model intent 仍在业务边界 strip，没有更改 Dispatcher、approval proof 或 permission resolver 的所有权。

创建中断留下无 witness 目录时保留其文件，以新身份创建默认目录；观察到资源失效后拒绝旧引用，显式重新选择才登记新资源。SAF witness 使用 Provider document ID 与已登记 grant 时间，不猜测真实路径，也不证明提供者不可观察的物理文件替换。自动读取项目指令只在当前文件读取规则允许时发生。

文件后端的版本检查是乐观检查，不宣称跨 Provider 原子 CAS。已进入写入/重命名/删除阶段的失败按可能存在部分效果处理。可恢复删除仅接收可完整备份的普通文件（32 MiB 上限），记录备份哈希及阶段；恢复前重验哈希，同名冲突不覆盖，中断不自动重放删除。备份 receipt 独立于用户文件树及回收站内容列表。

## 主机检查命令

```bash
./scripts/check-all.sh --all
./gradlew spotlessApply :app:assembleConsumerDebugAndroidTest \
  :app:assembleDeveloperDebugAndroidTest detekt --console=plain
git diff --check
```

## HXA-227 baseline / candidate

指定已有基线目录 `BASELINE_DIR`、本轮候选输出目录 `CANDIDATE_DIR` 和比较输出文件 `COMPARISON_FILE`。输出放在 Git 忽略的 `build/` 下。

```bash
python3 scripts/run-agent-eval-host.py --output "${CANDIDATE_DIR}"
python3 scripts/run-agent-eval.py compare \
  --baseline "${BASELINE_DIR}"/envelopes.json \
  --baseline-root "${BASELINE_DIR}" \
  --candidate "${CANDIDATE_DIR}"/envelopes.json \
  --candidate-root "${CANDIDATE_DIR}" \
  --output "${COMPARISON_FILE}"
```

- SAF 只读 facade 回归要求在没有可恢复后端时继续明确拒绝；补能力检查，保留原断言。

## 持续 Goal：持久引用补强

补充 `WorkspaceReferences` 及 DAO 单次查询，分别统计拥有者会话、当前绑定、历史模型请求和跨会话产物。返回值明确是保留事实，不是删除许可；清理执行者仍须取得准入并在持久资源 fence 的事务内复检。历史请求在切换后保留旧资源的 JVM 反例已加入；真实 Room fixture 增加跨会话产物在原会话删除后仍保留资源的断言。

## 持续 Goal：显式清理与 UI 增量

后续增量实现应用私有目录显式清理：复用 execution ownership 准入，与手动文件操作互斥；事务内复检引用和备份，持久化 `CLEANUP_FENCED`，原子移入隔离目录，再经 `CLEANUP_QUARANTINED` / `CLEANUP_PURGING` 到 `DELETED`。排队调用的显式资源引用也参与保留判断。清理不自动重放、不跟随子符号链接、不处理外部目录；身份变化停止。

Files 增加三语言永久删除确认，确认目标固定为当时的资源，完成后移除来源；清理阶段允许显式重试。来源读取移到 IO，避免 Compose 初始化触发 Room 主线程查询。晚到的读取失败只允许将 READY 标记为 UNAVAILABLE，不能覆盖清理阶段。

## 持续 Goal：引用写入与清理 fence

集成审查补上两个入口：重新选择来源仅允许重建 UNAVAILABLE 身份，不能 retire 清理中的资源；产物新增、刷新和引用复制通过 Room 事务检查注册 Workspace 仍为 READY，再写入引用，和清理 fence 使用同一数据库串行边界。

随后增加 `WorkspaceRequestBindingDeviceTest`，通过真实 loopback provider、Dispatcher 和 Room 准备“请求挂起时切换、原路径进入审批、当前 DENY 阻止旧审批写入、成功产物仍定位旧来源”两条端到端反例。实际进程重启、Job、系统 SAF 和窄屏大字体的边界列入 [设备验收计划](hxa210-device-acceptance-plan.md)。

随后将应用清理入口的既有 owner 准入提取为 `WorkspaceCleanupAdmission`，不修改 Dispatcher、ExecutionOwnership 或 Runtime 状态机。直接测试运行中调用拒绝清理、retained Job 在调用结束及 host 对象重建后继续阻止清理、settle 后才允许、清理期间拒绝新启动、清理异常释放临时 permit。

## 持续 Goal：UI 边界与手动文件互斥

来源不可用时 Files 首页显示不可用，不把它仅描述成只读；即使旧 capability 为可写，UI 也不启用 mutation。会话设置加载来源失败显示不可用，取消继续传播；长清理说明可滚动。

`WorkspaceLayoutDeviceTest` 准备 320/360/412dp、中文/英文 fontScale 2，以及默认字号的长目录、不可用状态和选择按钮可达断言。

之后增加清理与手动读取的并发反例：清理持有 facade monitor 时读取不能完成，释放后两者均正常结束。
