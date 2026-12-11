# 引用上下文与压缩一致性收尾

日期：2026-10-14。任务：[HXA-285](../../completion-records/HXA-285.md)。起点：`14824251`；工作区已有并行研究/架构文档及历史脚本，未覆盖、删除或将其全部归入本次修改。Owner要求先收尾；设备、真实模型、提前结束排查与长稳均未启动。

## 缺陷与修复

原请求把输入接受时保存的跨会话引用追加到消息正文，压缩源仅读取原正文，严格一致性检查因此拒绝计划。此前JVM探针已经复现；本次修复生产物化路径，不放宽比较，也不将引用提升为权限。

`ContextHistoryContent`统一原正文与引用边界；`ContextHistory.load`一次读取并缓存有界规范正文，引用正文/标记也计入8 MiB上限。正常发送/backfill/retry/恢复的模型投影与压缩源共用该文本。`TurnContextRequest.historySnapshot`仅携带本请求的瞬时Core快照，模型协议不编码它，不新建持久历史；压缩规划复用原快照。checkpoint发生变化时规划拒绝；摘要原事务发布前再次核对checkpoint，防止旧摘要覆盖新边界。使用原ContentStore的hash校验，未改变附件披露、工具配对、取消与UNKNOWN语义。

上下文占用的增量投影同样读取缓存的规范内容。没有修改窗口阈值、输出上限、Memory检索、Skill选择或生产模型策略；没有声明token/完成率/性能收益。

- 格式化使用根任务`spotlessKotlinApply`，只改本轮Kotlin路径；最终全仓与测试APK结果待下方补充。

新增快照构建使`persistedHistory`达到62行并被LongMethod拒绝；将规范快照构造提取为独立纯装配步骤。
