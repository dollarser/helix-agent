# Bug Fix: 输入缓存不应阻塞发送

Status: fixed
Date: 2026-09-29
Related HXA: HXA-214, HXA-215
Affected modules: app composer/chat, core/storage input cache

## Problem

用户报告输入框显示“草稿未保存，请重试”且无法发送，并明确要求不显示草稿相关状态、当前输入覆盖旧内容、每个会话独立缓存、发送后清除。

## Impact

普通发送和部分导航依赖自动保存成功；旧缓存冲突或写入错误可能使用户不断重试而无法提交当前输入。仅有通用状态文字，不能判断现场的具体失败分支。

## Root cause

旧 `ConversationDraftBuffer.persist` 将数据库 expectedRevision/已知快照冲突作为失败；ChatScreen 必须等待 persist 成功才调用 sendSubmission。不同失败统一显示保存失败，重试可能重复同一冲突。以上来自源码，不声称取得用户手机的异常堆栈或复现其唯一触发条件。

另外，部分旧 Turn 回执校验使用草稿相等作为依据；草稿改成可覆盖、可删除文件后必须改为核查已接受历史，不能将可变缓存当发送证明。

## Fix and invariants

- 普通输入框和编辑重发框移除保存中/已保存/未保存及重试保存控件；附件无效、模型未就绪、真实消息接收失败仍保留准确提示。
- 每会话一份当前输入文件，目录为应用私有 `noBackupFilesDir/composer-input`，以会话 ID 哈希命名。串行写入、同目录原子替换，不保存版本链；文件缺失/损坏作为缓存未命中，写失败保留当前进程内输入。
- 用户点击即冻结当前文本、附件与请求身份，直接进入原提交路径，不要求缓存写入成功。当前输入覆盖旧缓存，仅阻止旧页面晚到写入逆转之后的编辑。
- 消息 Accepted/Enqueued 后清理该输入及更旧缓存，不删除下一条新输入；等待确认、取消确认和拒绝不清输入。正式消息、队列和发送回执继续使用 Room，真实存储不可用不能报发送成功。
- 旧 Turn 的重复提交核查改用已接受历史、附件/引用绑定与输入指纹，不依赖已删除缓存。附件和出网批准、Turn/Goal 权限与执行状态不变。
- 非空新会话保留必要元数据，便于切换回来找到输入；仅输入正文移到文件。清空输入/接收消息/删除会话后清理当前文件，不建立额外草稿页面。
- 所有者随后明确要求删除无用表：移除 `composer_drafts`、`ComposerDraftDao`、`ComposerDraftEntity` 和数据库注册入口，更新单一开发期 v1 baseline。文件缓存改为独立 `input/ComposerInputCache` 与 `ComposerInputSnapshot`，不保留旧数据库草稿路径或注解。

主要接线：`ConversationDraftBuffer` 管当前输入/发送快照；`ChatScreen` 直接提交并静默缓存；`MessageRevisionDialog` 在编辑时即捕获快照；`ChatService` 做正式准入与回执核查；`ComposerInputCache` 管文件与最新编辑顺序；`HelixStorage` 提供私有目录和会话删除清理。

## Alternatives considered

没有直接删除 `if(saved)` 后继续信任旧数据库草稿，也没有采用无条件后台写覆盖，因为迟到的旧保存会覆盖用户新输入。没有把草稿变成长期消息表、版本冲突UI或独立工作流；普通缓存失败不得触发模型重试。第一切片曾为现有安装暂留旧表；本轮按用户新要求删除结构，而不是建立长期兼容壳。没有增加启动时无条件 deleteDatabase、fallbackToDestructiveMigration 或 pm clear，也没有操作未指定的用户数据库实例。

## Regression verification

用 `input/ComposerInputCacheTest` 检查独立会话、覆盖、迟到写、接收后删除但不删新输入、损坏缓存、写失败时内存保留、清空和路径边界，以及引用、附件和修订恢复。`ConversationDraftBufferTest` 检查缓存失败仍可提交、初始化晚到、拒绝不清输入、保存与回执竞争及附件/修订归属。设备夹具从直接发送入口检查旧缓存不阻塞、删除缓存后回执去重，并检查新数据库的表结构。

```bash
python3 scripts/with-host-slot.py -- ./gradlew spotlessApply detekt \
  :core:storage:testDebugUnitTest :app:testConsumerDebugUnitTest :app:testDeveloperDebugUnitTest \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest \
  :app:lintConsumerDebug :app:lintDeveloperDebug
./scripts/check-all.sh --source
git diff --check
```

```bash
python3 scripts/with-host-slot.py -- ./gradlew -PincludeSpikes=true \
  spotlessApply detekt test lintDebug \
  :app:lintConsumerDebug :app:lintDeveloperDebug \
  :app:assembleConsumerDebug :app:assembleDeveloperDebug \
  :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest \
  :core:storage:assembleDebugAndroidTest
./scripts/check-all.sh --source
```

`ComposerPresentationContractTest` 检查展示，`DatabaseContractTest` 和 `FreshSchemaDeviceTest` 核对新库结构，包含没有声明索引的表。旧 `ComposerDraftFileStoreTest` 的文件缓存场景迁入 `input/ComposerInputCacheTest`。

## Residual risk

保留 51-table 旧开发库直接覆盖此新 v1 制品可能遇到 Room identity/schema 不匹配，需要在指定开发安装上明确重建；这不是支持旧库无损升级的声明，也没有默认擦除任何数据库、模型文件或 Workspace。文件缓存是尽力保留，突然终止发生在最近一次写入之前仍可能丢失最近编辑；它不是正式消息账本。进程重启、OEM低空间和真实输入法交互须用授权设备补充验收，不能以 JVM 测试代替。

## Related records

[Turn 与输入契约 第 16 节](../adr/agent/001-turn-coordination.md)、[HXA-214 历史交付](../completion-records/HXA-214.md)、[HXA-215 历史交付](../completion-records/HXA-215.md)。本次为所有者新增反馈的独立修复，不重新打开历史任务，也不启动 R1 架构重构。
