# 长任务的稳定缓存前缀与用量计量

缓存与计量设计接续[网页与客户端交付](continue-delivery-2026-11-08.md)。运行时 stderr 的诊断修复另见该记录。

## 诊断与选择

- 发现可避免的变化：工具曝光在同一优先级按发现顺序排序；语义相同 schema 的对象键沿来源插入顺序发送；长固定工具说明位于插件动态内容之后，文件说明开头含目录事实。
- 改为同优先级按工具名排序、最终 schema 使用已有规范化器（仅对象键排序，数组和历史参数不改）；固定说明前移，目录独立为每次请求新读的 section。工具成员、模式、权限、版本、选择预算保持现行逻辑。
- 工作目录、项目/Memory/Skill 变动、Job 最新观察、工具撤权、图片披露/窗口与压缩仍会改变模型输入。当前恢复身份与安全优先，不以缓存为理由保留过期能力或改写原历史。新增工具本身也可能导致服务端 tools 前缀失效，本轮不冒充原生 deferred tools，也不把全部工具常驻。
- ModelEvent 与原有 ModelCall usage JSON 保存可选缓存读取/写入数。缺失、非法和明确 0 分开；OpenAI 不重复加缓存输入，Anthropic 聚合只计一次。服务端数值本身不是独立计费账单。

## 主流方案与协议差异

资料于本日核验，设计参考而非复制实现：

- [OpenAI Prompt caching](https://developers.openai.com/api/docs/guides/prompt-caching)：早期模型的隐式缓存与新模型 Responses 的 `prompt_cache_options`、显式断点不同；缓存读写和不同 TTL 的成本也不同。只读官方 usage 的 `cached_tokens` 与 `cache_write_tokens`，此次不注入请求参数或改变留存策略。
- [Anthropic Prompt caching](https://platform.claude.com/docs/en/build-with-claude/prompt-caching)：tools → system → messages 的前缀、显式块/自动移动断点、最低长度与有效期均有模型/服务边界。兼容 Messages 不证明支持其缓存参数；此次保留完整输入聚合并支持服务端累计字段更新。
- [Codex agent loop](https://openai.com/index/unrolling-the-codex-agent-loop/) 与 [Claude Code caching](https://code.claude.com/docs/en/prompt-caching)：确定性工具顺序、稳定指令层、追加历史与阈值压缩是可借鉴基础；不能直接迁移各自服务端专用机制。
- [Manus 上下文工程](https://manus.im/blog/Context-Engineering-for-AI-Agents-Lessons-from-Building-Manus)：稳定前缀、确定性序列化和追加结果；其工具 masking 依赖运行环境能力，不用于绕开 Helix 撤权或模式过滤。
- [vLLM 自动前缀缓存](https://github.com/vllm-project/vllm/blob/main/docs/features/automatic_prefix_caching.md) 与 [SGLang session radix cache](https://github.com/sgl-project/sglang/blob/main/docs/docs/advanced_features/session_radix_cache.mdx)：引擎缓存由实际部署决定；兼容端点的会话标签、统计开关或专用参数不能通用发送，session 标签也不替代完整请求历史。
