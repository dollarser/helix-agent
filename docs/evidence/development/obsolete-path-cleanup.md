# 历史路径清理与诊断收尾

> 历史验收记录：以下范围、授权、命令与状态只描述原批次，不是当前执行指令；当前状态见 [实施状态](../../development/status.md)。

承接 `0f69bdd2`，Owner 授权处理可修遗留并删除方案变更后的无效代码/文档；只做主机、模拟器和既有授权测试模型，不操作真机/生产部署、不推送。原有 `implementation-guide.md` 改动保留，不纳入本轮。

## 清理裁决

| 对象 | 无效证据 | 当前替代与边界 |
| --- | --- | --- |
| GoalEffect.RetryWake 与旧注释 | 无构造/消费、无序列化/注册；Goal ADR 已撤销异常自动新 wake | WakeFailed 精确结算 GoalFailed + ReminderCancelled；保留安全技术恢复与持久旧数据字段 |
| LinuxInputSnapshot 可空返回及两调用方 null 分支 | 实现只返回完整 hash 或抛异常 | String/异常契约；仍保留取消、输入限额、显式 snapshot 与原位空 manifest |
| Provider 旧草稿/UI 展示字段与能力徽章状态 | 生产无消费，当前 UI 直接读取 endpoint/模板说明、Provider rows 与选中身份；普通 Kotlin 状态，无 Room/序列化/Manifest/JNI 注册 | 删除重复投影，保留实际表单警示、能力 chips、历史绑定校验和两变体调用者 |
| 一次性宿主改写器 | README 明确禁止源码重放，非当前构建/测试入口 | 从 Git 移除；有复查价值者放忽略本地目录，不保留兼容入口，不删除正式 runner |
| 帮助 Debug 预览交接页 | 过时 APK 哈希与重复发行步骤，仅专题记录入链 | 独有早期失败与非发行边界合入帮助专题，当前发行要求统一到 release-readiness |
| status/ADR 旧阶段措辞 | 与已交付原位执行、失败补读及 Plugin 现行事实冲突 | status 只留能力/开放边界/唯一入口；ADR 正文维护当前规则，历史可追溯，不再维护第二份实时队列 |

UI、Provider、Runtime、工具/扩展、知识库/分享均按实际入口审查，不以 grep 无引用作为唯一依据。Provider 字段核对 main/developer、测试、Manifest/资源/keep/JNI；Goal 死类型无持久协议。未删除反射/JNI 入口或 native 资源，不因此增加本轮 R8 要求。

## 保留而非误删

- PRoot ZIP/PFD 日志/清单、collect/ACK、显式 snapshot 与持久记录读取仍在使用；它们不是旧的整份工作副本强制归档。
- ProviderBindingValidation、独立知识库问答与 Agent 只读工具、KnowledgeCaptureActivity 均有不同有效职责；分享 Activity 持有临时 URI 授权。
- HelixUserGuide/中文资源是 BuiltInSkills 动态注册/资源读取；MCP 协商传输仍为当前锁定 SDK 服务；PluginExecutionContext/TaskHost/NativePluginCatalog 有真实消费者。
- 必要 Android API 分支、外部 Skill 输入格式兼容及既有用户数据保留。没有确认无效的业务模块不为删减数量裁掉。

### 核心审查域结论

| 审查域 | 已确认裁决 | 未确认/未覆盖边界 |
| --- | --- | --- |
| 运行引擎与技术恢复 | TurnEngine/TurnCoordinator/SessionWorkScheduler、Runtime 私有服务、原身份日志/ACK 有生产调用，保留；删除未产出的 RetryWake 和不可达 null 分支 | 续轮确认 Goal.retries 没有消费者，删除其存取链与 baseline 列；必要技术恢复和真实执行事实保留，具体数据库边界见续轮记录 |
| UI 状态与 Provider | 旧徽章负载和草稿重复字段无消费，已删；现行 SelectedModelUi、Provider rows、历史绑定校验及权限/审批状态仍使用 | 不是所有页面状态桥的全量重构；未以命名重复推断其生命周期职责相同 |
| 工具/扩展注册 | 核对内置注册、MCP 协商和动态帮助资源；有效 NativePluginCatalog/PluginTaskHost/Skill 读取保留 | 外部包、平台兼容及所有反射/JNI 路径没有全量删除证明；本轮未动这些入口 |
| 知识库与分享 | KnowledgeCaptureActivity、资料存储/检索、独立问答与 Agent 工具、分享快照/临时 URI 授权职责不同，仍使用 | 本轮没有重跑所有知识库/真实外部 App 分享；草稿隔离，不能外推真实送达 |
| 脚本和历史文档 | 从 tracked 脚本候选核对实际改写目标，五份确定一次性脚本退出 Git；旧预览页合并，现行说明去冲突 | 其余下载器、探针、运行器及历史证据不因名字相似自动删除；没有对全仓每个声明/脚本宣称不可达或残留清零 |

## 日志与语音遗留

日志结果正文与执行 stderr 是两个不同资源。`tools.read_result` 增加明确 `contentKind=tool_result` 并说明原日志引用的含义；不新增自动读取、规划或重执行。新增 Encoder → persisted TOOL → strict History 的确定性契约验证，模型测试记录同链路实际工具历史，区分保存结果和实际读到 stderr。

五份一次性源码改写器已保留到 ignored `scripts/local/debug/2026-10-22/retired-rewriters/`，逐份与 HEAD 原内容校验一致，并确认忽略生效；原跟踪路径删除，正式 runner 保留。两份另被怀疑的 `2026-10-10/local/fix-*` 经 Git 核实本来就是忽略文件，保持原处未修改、不计入删除。

正式请求装配核对：`FileToolArguments.modelSchema` 将工具描述和 inputSchema 发给模型，outputSchema 用于本地验证，不会自动教给模型结果字段含义。

本地分组提交：`1e710530`（结果/日志语义与模型历史证据）、`6426e772`（Provider/UI 负载及全部当前调用者）、`18227e89`（运行时死分支与现行目录说明）；文档/脚本清理独立提交，未 push。仍开放的是模型自主诊断未完成、ASR 字词质量与 TTS 服务端排队；本轮没有把这些服务/行为条件记为已修复，也没有通过删测试、强制工具调用或继续加模型轮次伪造成功。

## 续轮：固定上下文对照与字段裁决

承接 `3e108fe6`，不重做上一轮删除。进一步复核确认 Goal.retries 只有 Entity/DTO/DAO 自我搬运，没有现行业务、展示或审计消费者；此前仅因往返而保留的判断不足。本轮删除领域、存储映射、DAO 和当前 baseline 列，不新增证明旧计数存在的测试。Room 仍按现行 v1 baseline 演进：旧库不兼容会在前台提示确认重建，未确认不删除；本轮只验证自有独立库，不安装日常包、不触发用户库重建。新增回归验证字段不存在，以及模拟旧 baseline 时确认前数据保留、确认后仅自有库重建且文件保留。必要技术恢复的 retries 参数与真实执行计数不动。

现行 UI 身份状态、动态工具/帮助注册、知识库和分享入口仍有生产消费，没有新的高置信死模块；未证明可删的动态/平台路径不是待执行清单。Workspace ADR 仍写自动删库，与现行确认门槛冲突，已合回真实契约；旧 Decision history 留作历史，不作当前操作许可。

实验固定同一失败 PRoot 记录与同一用户任务，完整条件在实际 BuiltIn wire 前观察请求、原字节透传；最小条件仅在测试传输层保留当前用户/工具配对、相同 schema/模型参数和来源目录，移除历史与大段系统指导，用于诊断而非生产验收。两条件均走原 Agent/Dispatcher/权限，每条件最多六次模型调用或90秒；清除测试会话的发现曝光缓存以避免前一条件预加载 schema，原命令仅执行一次。仅测试包使用可恢复的 transport 观察和缓存复位，没有新增生产钩子、自动工具步骤或授权。

比较 HTTP 与 WS 时使用相同的合成 PCM，标记帧序号、offset 与哈希，保留 WS 原始 partial/final、预期和实际文本，不包含凭据。
