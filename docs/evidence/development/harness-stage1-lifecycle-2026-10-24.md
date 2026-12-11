# Harness 阶段 1 C：中立 Turn 生命周期

日期：2026-10-24。源码起点为 `9fe88ca5`。

## 实施边界

- `core/agent/runtime` 统一持有 TurnEngine、driver、live registry、取消信号、启动门和观察接口；Core 只接生命周期与 round 原子端口，不接 App、Room entity、Android、工具 Framework 或 UI。
- `core/agent/turn/TurnLifecycleStore` 是闭合准入、停止、review、恢复与结算命令。普通提交、Queue 与 inspection 共用同一准入；移除任意 `freshGuard`/`resolveGoal` 事务回调。
- `app/infrastructure/agent` 唯一实现真实 Room 原子命令。事务内重验会话原始 nullable model、Provider、Queue revision/head/完整配置、恢复前驱及 Goal 意图；重复 receipt 仍先返回，不提前创建 Goal。
- StopTurnCommandHandler 真实迁入 Core，复用同一 engine gate/store/live owner；应用只提供原 Goal 交接和审批取消端口。先持久停止事实再 signal，不把取消当执行退出或副作用回滚。
- 执行异常与结算异常分开处理。提交拒绝/异常不改写成第二次 FAILED 提交、不重启模型；终态已提交但收尾失败时保留终态，队列单独停泊，本地交接撤销。
- Goal edit、迟到 Steer 与 inspection 收尾由真实 Room 实现统一提交，返回 typed receipt；ChatService 仅消费丢弃的 Goal 交接事实并展示/通知。Goal ownership 与 edit 只有一份 writer，原有效手动服务复用它。
- Goal deadline 是中立能力，原 lease 的分配/交接/记账仍为 App 适配；没有第二份计时器或权限状态。共享审批等待取消异常迁入 core:model，旧 App 子类和旧 engine 转发路径删除。

目录迁移随职责完成，不改变应用 ID、签名或用户数据。Room Android 模块不因目录名含 core 就被称为纯 JVM；本阶段没有新增模块、常驻服务或 RPC 框架。

原有指南修改和未采纳知识库前端提案继续排除；无真机、真实账号或外部分享操作。

旧 App Engine、stop handler、重复 lifecycle/review DTO 和平台取消子类均已删除，无旧包 alias。核心权限/原序结算/UNKNOWN、真实资源退出与副作用事实不因目录调整改变。状态与配置仍各有单一权威，没有新业务恢复状态机、执行进程或 RPC。

本片不替换 Memory 默认策略，不增加日志搜索、远端宿主、知识库同步或未采纳的 UI 原型。未完成能力/策略实验继续由原 HXA 管理，不把结构通过当模型必然找回正文或日志。

### 最后复核：恢复提示按当前语言发出

Root 发现新增 Room composition 将恢复失败文案过早解析为容器创建时的字符串，且直接使用 application Context 会忽略应用自选语言。现改为窄文案 resolver，在实际写入时调用既有 `resolveLocalized` / strings；它只提供本地显示文本，不是准入谓词或事务写入 hook。新增真实 Room 回归验证切换 resolver 后发出的提示使用当前值、重复收尾不改写历史。

本片源码与测试固定为本地 `f7de1dfbfa6e77d66cb2882a6bdda672ef84e70b`；未推送。文档跟随下一独立本地提交。原有指南两行改动、未采纳知识库原型未纳入本片。

### 后续语义复核更正

后续复核发现 Goal continuation 资格查询会间接调用持久 budget blocking，因而终态 hook 的职责超出本地交接。后续修正保持 Core 无 App/Room 依赖。
