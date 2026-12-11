# 插件提示与统一管理验收（2026-10-16）

## 实施与审查记录

- 原生插件必要指导、Skill 目录/按需正文/参考资料、MCP 工具描述沿用既有生产链路。管理预览增加真实必要指导与原生参考资料，停用后也能检查，不改变注册、默认选择、会话选择或授权。纠正“选用后自动加载全部 Skill”及原生记录显示零技能的误述。
- 所有插件统一“配置／提示与工具／详情”。MCP 认证与连接直接放在配置区；Mobile Use 保留插件自身的专属配置。使用按钮传准确安装 ID，配置返回准确卡片及配置页；卸载展示目标与后果并确认，取消保留安装和凭据。
- Mobile Use 必要指导去重，保留观察/凭据有效期、提交语义、未知结果不重放、真实结果核验及有条件返回原会话。Documents 指导移入自身资源；Chat Reply 明确独立 Mobile Use 依赖、草稿核验、禁止发送及宿主历史/审计边界。Browser/Mobile Use 参考资料移除重复 Skill frontmatter。
- 竞品一手资料、实际源码入口与取舍见[研究](../../research/topics/plugin-guidance-and-management-2026-10-16.md)。未复制竞品代码；不把提示整理等同模型收益。原 ADR-CONNECTORS-003、ADR-SKILLS-001 与 Harness 第 23.12 节 记录接续行为，不增加兼容层或启动完整架构重组。

## 主要改动入口

| 范围 | 文件 |
| --- | --- |
| 管理与导航 | App `PluginManagementCard.kt`、`ConnectorSection.kt`、`ExtensionsScreen.kt` |
| 内容预览 | App `PluginBundledContents.kt`、`PluginService.kt`；Plugin `PluginRegistry.kt` |
| 插件指导 | Mobile Use `required.md` 与 Android 参考；Browser 参考；Documents `required.md` / `DocumentsPlugin.kt`；Chat Reply `SKILL.md` |
| 文案 | 三组语言的 `plugin_management.xml`、`strings.xml` |
| 回归 | `PluginRegistryTest`、`PluginManagementDeviceTest`、`PluginContentsDeviceTest`、`ConnectorSessionPanelDeviceTest`、`MobileUsePluginRegistrationDeviceTest`、`PluginSkillContributionDeviceTest` / `ChatReplyContributionDeviceTest`、`OwnedAccessibilityBackend` |
| 并发修复 | `SkillRepository.kt`、App `DefaultAppContainer.kt`、`SkillMetadataConcurrencyTest`、`PluginLifecycleDeviceTest` |
| 决策与导航 | 上述研究/ADR/Harness 接续、HXA-298、status/roadmap、AGENTS 输入偏好澄清 |

配置返回定位到当前插件的配置区。卸载与页面刷新原先以相反顺序获取插件和 Skill 的锁；`DefaultAppContainer` 向 `SkillRepository` 注入既有插件元数据锁，保持发布、引用与隐私清理的原子边界。测试夹具按 `mobile-use` 精确匹配工具来源，恢复无障碍设置时读完两条 shell 命令的输出再返回。
