# HXA-278：渐进内容装载与固定模型对照

## 实现和身份边界

`PluginRegistry.instructions` 不再自动拼接所有 bundled Skill 正文。请求包含当前选择/资格下的元数据、宿主必需短操作规则，以及本次持久显式激活的准确身份正文/用户参数；重复快照及相同参数去重。取消、撤销、停用、目录替换后按原Repository事实重验，历史和已发送请求不改写。

Mobile Use/Browser 的短入口分别引用 `references/android-ui-reference.md` / `references/browser-workflow.md`。原生UTF-8参考资料复用文件快照的路径、长度framing和SHA-256，参考资料改变也改变SkillKey；普通`skills.read_resource`检查准确快照、来源选择、调用资格和512 KiB读上限。无新内容数据库、无原生正文专用执行接口、无旧策略开关。

请求就绪信息将重复组件事实按kind/state/requestState/saved/loaded汇总，保留诊断与省略组件数量，优先已选择插件，JSON限制8 KiB UTF-8，并报告被省略的插件/其中已选择数量。完整诊断、账号引用和配置目标仍在设置中；输出摘要不授予权限、不改变发现16项窗口/64工具hard cap或Dispatcher路径。

采用[Claude Code Skills](https://code.claude.com/docs/en/skills)按需正文与支持文件思路，保留Android短操作规则和准确身份边界；不采用命令/子Agent扩展，无参考代码复制。对应[技能ADR](../../adr/skills/001-authoring-and-installation.md)。

- 新回归覆盖准确激活/重复装载、停用与来源撤销、快照/目录变化、原生参考路径/字节读边界/不可变副本/文件hash一致性、必需规则及准确引用的压缩保留/容量失败、Unicode和大量组件的请求大小与省略事实。原有ToolCall配对、权限、取消、恢复测试保留。

## 冻结模型对照

三类任务各2轮，成功由独立成果核查，模型、任务、预算相同。纯流程读取chat-reply准确快照并生成指定合成回复；Mobile Use在真实Helix无障碍服务上填写、滚动、一次完成表单，通过fixture provider核对文本及完成计数；Browser在Activity-owned离线WebView上点击唯一按钮，独立DOM核对结果及一次点击计数。没有人手导航或模型假造成功的替代。

对照组固定可用内存、制品、模型与任务预算，按独立计数器核验业务效果。

## 复跑入口

- `./gradlew spotlessApply spotlessCheck test detekt :app:lintConsumerDebug :app:lintDeveloperDebug :app:assembleConsumerDebug :app:assembleDeveloperDebug :app:assembleConsumerDebugAndroidTest :app:assembleDeveloperDebugAndroidTest`
- `./scripts/check-all.sh --source`
