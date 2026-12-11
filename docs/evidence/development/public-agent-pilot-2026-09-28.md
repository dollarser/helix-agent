# BFCL 诊断与 AndroidWorld 小规模试跑

后续变更：所有者随后明确要求增加正式系统设置授权入口；契约见[系统设置会话授权](automation-settings-authorization-2026-09-28.md)。下文固定拒绝 Settings/SystemUI 的描述保留为本轮历史边界，不代表新授权会话。

固定默认工具数量上界后来已在 [HXA-280 工作集优化](tool-discovery-workset-2026-10-12.md) 移除；以下计数与旧累计预算均只属于原候选，不是当前协议。

## BFCL：模型直连诊断

引用 [Gorilla/BFCL 官方仓库](https://github.com/ShishirPatil/gorilla/tree/main/berkeley-function-call-leaderboard)，固定 revision `6ea57973c7a6097fd7c5915698c54c17c5b1b6c8`，Apache-2.0。未复制进产品代码。

调用前固定数据集前缀：`simple_python_0..9`、`multiple_0..4`、`irrelevance_0..4`，各重复三次。使用原始问题、官方 `convert_to_tool` / AST checker；只新增模型名字归一化配置。irrelevance 按无 native tool call 判定。temperature=0、max_tokens=4096、每请求 timeout=120s，不执行工具；截断计 FAIL，传输/解析异常独立记 ERROR。

这是顺序前缀小样本，不是随机代表性抽样；temperature=0 的三次重复不视为独立样本。未覆盖 parallel、多轮、执行结果、权限、恢复等；直接 native-call 协议也不是完整官方 runner。

复现脚本：`scripts/debug/2026-09-28/run-bfcl-diagnostic.py`，在安装官方 BFCL 包及 `soundfile==0.13.1` 的 Python3.11 环境执行，传入新的输出目录。数据/答案 SHA、选题、配置在运行前写入 manifest。

## AndroidWorld：适配试跑

引用 [AndroidWorld 官方仓库](https://github.com/google-research/android_world)，固定 revision `e3fea3ccc69787570e282c99573298f1c3019a34`，Apache-2.0。通过官方 requirements 建 Python3.11 环境并生成 protobuf。导入原版 `SystemBrightnessMin` / `SystemBrightnessMax` 初始化及 oracle，host 只负责夹具与判分。

Agent 路径为正式 Provider → ChatService → AgentLoop → Dispatcher/Policy → Accessibility。原始任务文本不加入答案或操作步骤。前七轮为32 model calls、16 tool steps、单次输出4096 tokens、累计131072 tokens、240s任务观察窗；第九轮将tool steps增至32、累计tokens增至产品已有上界1000000，其余保持。这是试跑边界，不改产品默认预算。仅允许本次授权的 Settings/SystemUI/Launcher/Helix UI 范围，test driver 可批准 UI 操作，其他待审批行为拒绝，生产敏感UI/token/包检查仍生效。ADB/root 仅用于独占设备初始化和判分，模型不通过 host 执行任务。

所有者随后明确要求优化工具数量。首个精简候选保留64上限，默认19个基础工具，有效自动化会话加9个UI工具，其余内置/MCP/A2A通过原有搜索窗口按需发现；小MCP目录保留直接曝光。版本替换、禁用、模式/功能过滤与执行授权继续独立。

进一步定位到既有 `ui.scroll` schema 只描述string，没有公开executor仅支持的 `forward/backward`。将这两个合法值写入enum与说明、scroll契约升为v2；未增加坐标、手势或系统写能力。

此选题与现有系统界面保护不兼容，只作为负向边界诊断，不代表一般 Android 应用任务成功率。后续正向样本应先核对允许的应用/动作范围，不能通过解除保护获取分数。

据此仅给files提示增加通用精确内容约束：用户指定exact/approved content时保留空白与末尾换行，不自动追加换行、格式或说明。未把固定答案写入提示，未修改审批/输出核验或Goal预算。

根据基础操作额外发现成本，将Skill读取与enable/disable成对纳入默认组，候选默认上界21、有自动化会话30，叠加小MCP与搜索窗口上界62。安装/预览/移除仍按需发现。没有为某个case改变预算、搜索算法、审批或判分

File 取证记录 canonical args、审批决定和预期路径/内容，Goal 记录工具参数。分别保存数据集协议与实际请求协议。
