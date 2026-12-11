# 自动化搜索、暂停恢复与滑块修复

日期：2026-09-28。承接[首次系统设置授权](automation-settings-authorization-2026-09-28.md)，所有者要求查明并解决亮度复测失败。仍在隔离分支 `codex/tool-discovery-eval`，不覆盖主目录的 Plugin 工作。

## 根因与修复

1. 独占 API36 诊断实际点击 Settings 搜索，前台节点包与 Activity 都属于 `com.google.android.settings.intelligence`；不是 `com.android.settings`。原授权只包含 Settings/SystemUI，搜索跳转正确触发越界拒绝。该脚本只定位问题，不作为任务成功证据。
2. 权限中心已有恢复 API，但没有正式恢复控件；模型看到重复失败后继续消耗预算。现增加明确恢复目标与确认按钮，确认绑定当前暂停 session 的已授权包。返回目标时重新核对 live snapshot/锁屏/敏感限制，停止/到期/恢复后清除确认。没有自动授权未知目标。
3. 授权选项明确展示系统 Settings/SystemUI/Settings Intelligence 的已安装系统包，勾选并启动时纳入 allowlist；仅精确四个候选包、系统应用标志、enabled 检查，没有包名前缀通配。
4. snapshot/find/wait 返回暂停原因、被拒绝目标包与用户恢复提示；wait 遇授权阻塞立即返回。描述明确每次 snapshot/find 会替换此前 token，暂停时应停止重复调用。
5. 修复以上问题后，第二轮两项都已到达滑块，但现有 click/set_text/container-scroll 都不支持该节点。新增 `ui.set_progress(token,value)`：只调用节点原生 `ACTION_SET_PROGRESS`，要求节点声明能力、有限 range 内数值，range/能力绑定 fingerprint，执行前重新检查。L2 EXTERNAL_ACTION、既有 capability/scope/审批/敏感语义/独占 effect 调度保持，不增加坐标或系统 settings 写 API。

新增工具仅在已有自动化会话时默认曝光；默认工具上界从30到31，组合上界从62到63，硬上限仍64，普通会话默认21不变。未改 Dispatcher 或 effect owner。

本次 fixture 逐次确认 `CHECKPOINT`，只对当前仍被授权且可成功 snapshot 的目标调用正式恢复 API，记录确认 package，不恢复 `TARGET_CHANGED`。原版任务文本、初始化、oracle、32模型调用/32步/240秒观察窗均保持。该轮不是最终验收，也没有将增大预算作为修复。

- min轨迹开头有7次空工具搜索。base提示补充通用规则：优先现有可用工具，仅在确切缺能力时搜索，不重复等价空查询或遍历无关Skill。不包含亮度答案、导航步骤或fixture标识。
- 当时产品 `TurnBudgetBounds.DEFAULT.maxModelCalls` 为48；原fixture覆盖成32。随后候选轮引用当时产品48次默认调用预算，其余32步、输入/输出/总token、240秒观察窗与oracle保持，该候选未改变生产预算。它与原32调用轮不是严格A/B，不归因性能变化。

- 所有者进一步明确长程任务需要数百/上千次默认预算。撤回未验收的64/65短程候选，普通新Turn改为512工具轮/1024模型调用/3200万累计token，高级上界10000/20000/10亿；单次输入/输出与Goal默认不变。v3历史32/48及其他显式预算保留。

- 预算审查另发现Plan审阅执行入口写死32模型/64工具/10万token，与Goal设置不一致。已改为点击执行时读取当前会话Goal预算，并在实际UI执行闭环测试断言持久Goal预算与该配置一致。
