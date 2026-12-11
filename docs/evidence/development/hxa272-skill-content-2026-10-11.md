# HXA-272：统一 Skill 内容与零工具插件

## 实现与参考

原生贡献改用经过SkillLoader校验的不可变SkillDocument，不再保留PluginBundledSkill正文类型。SkillRepository统一管理目录、inspect、正文读取及资源入口；来源选择、独立启停和工具发布分别检查。原生内容每次请求按当前目录/hash和已提交插件fingerprint重新核验，内容变更导致旧key失效。管理预览不代表执行可用；原生包内内容不出现在独立Skill开关中。相同名称不同hash保留独立身份，共享内容仅由当前有效owner提供。Native原型当前只声明正文，没有额外外部资源；导入包的references/assets继续走原有有界读取与路径校验。

PluginRegistry的选择不再依赖工具数量，零工具原生内容也可激活；ChatRequestAssembler通过同一Repository读取当前选择的指导，保留SKILL/EXTERNAL_CONTENT来源。Mobile Use与Chat Reply已迁移；删除只返回指导的chat.assist占位工具，聊天操作仍使用原Mobile Use授权链，不增加聊天提取、后台监控或自动发送。纯流程作者样例位于[生产解析器fixture](../../../extensions/plugin/src/test/resources/samples/pure-workflow/plugin.json)，配套[Skill](../../../extensions/plugin/src/test/resources/samples/pure-workflow/skills/pure-workflow/SKILL.md)；原生示例见[Chat Reply](../../../extensions/chat-reply/README.md)。

核对[Claude Code Skills官方文档](https://code.claude.com/docs/en/skills)和[Codex Skills官方文档](https://learn.chatgpt.com/docs/build-skills)，采用内容贡献独立于工具以及共享目录/读取身份的设计；未复制参考代码。调用资格将在273实现，渐进装载在278承接，本阶段不宣称节省token或提高普遍任务完成率。
