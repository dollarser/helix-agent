# Mobile Use观察闭环优化

## 竞品参考与取舍

| 参考 | 公开证据 | Helix采纳及边界 |
| --- | --- | --- |
| Codex本机Computer Use Skill | 一个或多个动作后get_app_state，重新读取元素索引，通常以差异返回 | 采用及时提供新状态和减少重复读取；只代表本机安装版本指导，不推断闭源服务如何判旧节点，也不移植其批量权限行为。 |
| [OpenAI Computer use](https://developers.openai.com/api/docs/guides/tools-computer-use) | 宿主顺序执行动作组后回送截图，让模型判断结果 | 动作回执与业务核验分离，必要的新观察随结果返回；不声称API具有Helix节点token失效规则。 |
| [Claude Computer use](https://platform.claude.com/docs/en/agents-and-tools/tool-use/computer-use-tool)与[公开执行器](https://github.com/anthropics/anthropic-quickstarts/blob/main/computer-use-demo/computer_use_demo/tools/computer.py) | 支持短动作组，失败则停止后续动作，并可附带截图减少一轮请求 | 采纳将状态附在结果后的闭环；继续只执行原模型动作，不复现其桌面xdotool执行或把短确认当成功核验。 |
| [Playwright locators](https://playwright.dev/docs/locators)、[actionability](https://playwright.dev/docs/actionability)、[MCP](https://github.com/microsoft/playwright-mcp) | locator按动作重新定位；不同动作采用不同可见/稳定/接收事件等检查；支持定向快照查询 | 采纳按目标查询与重新核对，find/wait可筛选scrollable；Android路径/指纹不等于稳定DOM locator，尚不据此放开跨动作复用旧token。 |
| [DroidRun](https://github.com/droidrun/droidrun) | 移动端结合无障碍树和截图，经Portal控制设备 | 保持Android语义观察与授权内像素补充；README没有证明其token寿命或重试策略，不据此复制设备授权、依赖或执行引擎。 |

仅设计参考，未复制参考代码。公开动态main文件于UTC06:11缓存并记录URL/完整SHA256及大小在忽略的references/provenance.json；没有将动态分支当不可变上游revision。Codex安装Skill来源只记包内相对位置computer-use/skills/computer-use/SKILL.md，SHA256 e6a2b212bacad8d16a9a07e2fef5d428ea00c7b9a8f8529bec1bd2ba48a49c4f；不记录机器绝对路径或账号内容。

## 本次实现

- ui.set_text与ui.scroll在已知DISPATCHED后，经同一原调用绑定端口做一次新语义观察。成功则observationStatus=ATTACHED，最多32节点/12KiB节点载荷；截短、保护字段、目标和授权状态如实保留。模型读取observation中的新token即可继续，缺失、加载中或不足时再观察，不把“附带状态”写成VERIFIED。
- 观察取消/过期时SKIPPED_CANCELLED/SKIPPED_DEADLINE；读取拒绝/异常时UNAVAILABLE。已知输入回执保持，未决/失败动作不触发这次读取或动作重放。读取前后检查取消与deadline；底层原授权、资源占用及退出规则保持，不新建后台等待器或延长调用。异常不伪造状态、不回传异常正文；拒绝/损坏观察不发布节点。
- 仅上述两种常见动作增加附带观察。点击、全局动作和坐标流程保持原有观察要求；旧token仍失效，附带的新token也不能绕过generation、窗口、节点指纹、敏感/范围、取消或授权校验。
- ui.find/ui.wait支持scrollable=true/false，可只返回当前容器，避免为找一个容器拉整棵树；查询仍会替换旧token。TOKEN_UNKNOWN补明确执行前拒绝、旧观察/旧动作或错误标识的可能性、获取并原样复制新token的指引，不伪造具体失效原因。
- 已知非目标窗口的普通点击、焦点、滚动、文字和内容事件不推进目标generation；窗口状态/层级变化、未知事件或未知目标仍保守失效。目标观察器继续后台有界查询，实际窗口改变仍会识别；自有浮窗排除和隐藏确认保持。
- 描述、输入/输出schema与Skill同步。set_text/scroll版本4→5，find/wait9→10；back/home描述更正为宿主选择就绪后端，版本2→3，其他版本保持。无新增用户配置、数据库schema或全局策略。

当前源码时序：平台node.setText/performAction的布尔值经toToolOutcome成为DISPATCHED → helper立即snapshot → 控制器只检查采样期间generation一致并至多丢弃重读3次 → 附带结果返回 → 外层MobileUsePresentedExecutor退出hidden.use → MobileUseOverlay.release安排150ms后render，另有500ms tick。采样期间不变不等于动作后效果已经出现，亦不等于下一动作前不变。无障碍overlay可使用TYPE_ACCESSIBILITY_OVERLAY，不以SYSTEM_ALERT_WINDOW未另授就推断浮窗从未出现。

## Owner追加有界稳定观察修正

修正复用现有AutomationWaiter的STABLE条件：最大1秒、50ms轮询，公开完整节点内容/几何连续200ms不变才发布最后一份新状态。这是只读轮询的1秒预算，不是中断单个Binder读取的硬时限；底层既有返回/物理容量退出规则保持，取消不提前释放未退出的读取。原deadline更短则服从原deadline；持续变化/截断为UNSETTLED且不附节点，原动作仍DISPATCHED/UNVERIFIED。稳定条件不等于业务效果已验证，也不能保证模型下一次调用前不变；原generation/指纹/范围/暂停校验保持。没有新引擎、权限扩张或动作重放。工具set_text/scroll版本6及UNSETTLED schema同步。

[ADR-AGENT-001](../../adr/agent/001-turn-coordination.md)。
