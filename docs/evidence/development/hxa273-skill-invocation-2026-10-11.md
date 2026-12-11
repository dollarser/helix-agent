# HXA-273：Skill 调用资格与本次用户激活

## 实现

SkillLoader严格读取`user-invocable`和`disable-model-invocation`布尔值，缺省用户和模型均可调用。管理预览独立；模型目录、正文和resource入口检查同一资格。`context`、`agent`、`hooks`等未实现执行字段保留用于检查，但不展平执行。`allowed-tools`不导入授权。

会话Skill面板新增“使用一次”和可选参数；它修改输入草稿，不直接发送、不修改全局资格。输入框旁显示当前技能并可移除。缓存与Activity恢复保存准确source/name/hash及参数；旧发送回执不会清除用户随后修改的激活。正常接受路径把有界激活元数据写入现有SessionInput，准确输入指纹和队列容量包含参数，没有新状态库。

实际读取依据宿主接受的Room事实查询原session/turn；工具参数不提供`userInvoked`通道。普通Turn仅使用本次输入，连续Goal沿原Goal绑定使用；独立任务和fork不继承。取消持久撤销，保留原接受元数据作审计。持久激活查询在内容锁之外完成，队列Room准入事务不重复进入内容锁；并发回归证明持久查询期间其他线程仍能读取内容目录。排队和Steer交付重验当前来源、启停、资格及准确版本；失效输入停在需处理状态，不自动替换为同名最新内容。旧消息编辑/显式重试路径不能静默丢弃附带激活。

参考[Claude Code Skill调用资格](https://code.claude.com/docs/en/skills)和[Codex Skill指引](https://learn.chatgpt.com/docs/build-skills)，采用明确调用方和内容发现/读取分离；Helix将本次调用绑定到既有持久输入与Goal，而不是新增命令解释器或临时激活服务。未复制参考实现。

开发期 Room 使用单一 v1 baseline。SessionInput 字段与 core 导出的 schema 同步更新。开发数据处理见 [AGENTS](../../../AGENTS.md#verification-and-device-authorization)。
