# 历史入口与复杂边界复核

日期：2026-10-10。范围：[HXA-260](../../completion-records/HXA-260.md)，承接系统/测试维护审查；仅主机维护与既有证据复核，没有设备、真实模型或账号操作。

## 路径级清理

历史脚本 `scripts/debug/2026-09-09/extract-chat-responsibilities.py` 按旧 ChatService 的字符串位置改写源码。删除前核对调用入口与 Git 原文；当前代码不再包含它依赖的完整片段。

需要溯源时可直接查看 Git 中的脚本文本：

```sh
git show 193de8e9:scripts/debug/2026-09-09/extract-chat-responsibilities.py
```

当时保留 `2026-09-09/run-owned-emulator.py`，供历史命令和 host 导入测试委托 `scripts/run-owned-emulator.py`。composer/revision 协议需要模拟真实进程死亡并验证恢复。AttachmentE2e 分别检查附件、协议、Goal 和安全边界，按断言职责判断有无重复。

## 构建与复杂类：有依据的保留

CodeGraph有界context定位后核对当前源码；图候选不能证明所有动态调用。

| 范围 | 当前实证与处理 |
| --- | --- |
| root build.gradle.kts | 已用androidLibraries/jvmLibraries集中通用配置，模块特例对应Android/native/运行域与公开API依赖；版本目录与相关注释一致。没有证明需新增convention框架或升级依赖，保留现有接线及锁/校验门禁 |
| ToolDispatcher | 保留schema、capability/policy、会话授权、审批、limits及审计的单一链；已有ToolExecutionPools/activity等协作者。仅修正timeout注释：best-effort interrupt不释放真实容量，直到executor退出。无代码语义更改、无全局写锁 |
| ProotJobRunner | 已有capacity、processOwner及durable store；finally先awaitExit，再释放owners/capacity。输出pump、lease、真实子进程退出需要同一生命周期，不按步骤拆成多个权威owner |
| WorkspaceArtifactStore | scope/root、symlink/quota、document backend与ArtifactSink有现成边界；先文件后登记，登记失败文件仍保留。不能用Room回滚假设文件回滚，保留一致的文件操作facade |
| ProviderService | 探测/状态存储、ProviderConnectionProbe、模型/上下文设置及managed accountSync已分离；剩余服务承担配置/可选性/渠道仲裁，未证明再按每个方法增加use case有收益 |
| ChatService | HXA-257/258已移出完整状态owner与元数据事务；剩余输入身份、动作门禁、模型设置重验、Goal应用仲裁及页面投影有共享原身份。继续因真实重复/瓶颈收敛，不用“最终空壳”或行数作为验收条件 |

参考选择沿用[HXA-259](../../completion-records/HXA-259.md)中的OpenCode职责与Android分层；没有复制参考实现、引入框架或修改运行契约。

当时的生产默认值为每次 16,384 token。输出受本地请求上限和 provider 的 `finishReason=length` 约束，输入占用上下文，累计用量不阻止普通 Turn。复现时保留同一请求身份、实际 `max_tokens`、`finishReason` 以及分列的 input/output/reasoning 计数和来源。累计量无法还原缺失的单次计数；截断的工具参数须拒绝。

## 复跑入口

- `python3 scripts/with-host-slot.py -- ./gradlew :tools:framework:test detekt spotlessCheck`
