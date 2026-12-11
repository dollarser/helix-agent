# 插件诊断与外部样本验收（2026-10-16）

## 交付及边界

1. **样本入口**：`scripts/local/fixtures/connectors/` 集中保存原始 QwenWork、WorkBuddy GitHub/可灵两个市场包与六份固定公开配置。本地 manifest 记录来源/哈希；公开文件与既有固定值一致，重新下载也通过校验。原件和旧证据保留，未执行包内脚本、导入账号态或连接这些包的业务服务。维护说明在 [scripts/fixtures/connectors](../../../scripts/fixtures/connectors/README.md)，准备与运行通过 `scripts/connector-samples.py`，不受 Gradle clean 影响。
2. **独立门禁**：三个离线输入不再隐式启用真实联网 MCP；网络单独要求 `HELIX_PUBLIC_MCP_ACCEPTANCE=true`。运行器拒绝错误哈希、空/跳过/失败报告、重复输出目录，强制重跑选定测试任务并复制当次 XML。
3. **上下文诊断**：注册的提示段只求值一次，同一 PromptSnapshot 记录来源、hash、是否加入/省略原因、UTF-8 字节和估算文本 token，随模型调用及审计持久化。原模型文本与拼接顺序保持；段内估算不含消息框架或图片/工具 schema，不能求和冒充 Provider 实际计费 token。实际 usage 仍独立保留；env.plugins 仍为聚合段，完整子贡献/预算诊断归 HXA-293。
4. **插件测量与局部优化**：注册、就绪、指纹的次数、异常次数、累计/最大耗时采用单调时钟、有界单进程内存统计，通过已有诊断导出读取；不存正文、异常消息或凭据，不决定权限和持久状态。计时包含嵌套操作，不能叠加当总启动耗时，也不包含构造器外部工作。会话上下文先检查持久选择，未选插件不探测 runtime；已选项仍实时重验，不新增权限/就绪缓存。
5. **模型实测发现的请求失败**：`ask-user.md` 多段换行直接进入严格工具描述，导致请求装配报控制字符并终止为 INTERNAL。`UserQuestionTool` 现将该内置模板段落合并为单行；补实际 FileToolArguments → ModelToolSchema → 展示元数据回归及模拟器全注册工具 schema 检查。没有放宽外部 schema 校验或删除提示约束。

HXA-286/288/293 的整体贡献/依赖、资源生命周期和选择策略继续按既有顺序；不要求兼容本次内部诊断 DTO。账号/脚本运行的后续条件见[插件研究](../../research/topics/plugin-guidance-and-management-2026-10-16.md#包内账号服务与脚本运行条件)。

[插件研究追加章节](../../research/topics/plugin-guidance-and-management-2026-10-16.md#后续授权的诊断切片hxa-299)。
