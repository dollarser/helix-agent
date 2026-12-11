# HXA-241：历史模拟器扫描与当前主线复核（2026-10-02）

## 当前确认的产品问题

`ChatToolSettlement.persistPreDispatchDenied` 对未知/未曝光工具等框架错误持久化 `FAILED`、审计来源 `FRAMEWORK`，但实时工具时间线却一律使用“已拒绝”标签。这会把框架错误呈现成权限拒绝，且和持久化状态不一致。

现将 `PreDispatchDenialKind` 的状态、审计来源及 UI 标签统一映射：框架拒绝为 FAILED/FRAMEWORK/失败；恢复审查仍为 DENIED/POLICY/拒绝。没有放宽工具曝光、权限、审批、绑定或执行限制。新增两个 JVM 回归检查两种映射。

其余修订主要是让测试 fixture/交互与当前生产契约一致；没有证据就不把测试失败改称产品引擎故障，也不把修过测试宣称成已经修好所有设备问题。

## 确定性场景的验收范围

附件与输入测试覆盖按需工具发现、三协议回填、模型绑定、取消后的 Goal 停泊、恢复次数及原文保留。UI 测试覆盖命令详情、审批取消、模型管理、上下文设置、导航与渠道可见性。

`FixtureToolDiscovery` 只属于 androidTest，用当前生产发现接口建立受测前置；不改工具执行器、审批模式或绑定验证。新增 JVM 回归验证可选工具默认不曝光、精确发现后可见、不能泄漏到另一会话。

模型管理生产侧仅增加稳定的刷新/添加/关闭/目录说明语义标记，未借测试改动引入新的产品流程。

继续复核又补强两处端到端断言：重复 wire ID 的成功/框架失败/非默认模型场景，不仅核对数据库，还逐条检查实时工具时间线的本地 callId、中文完成/失败标签和审批卡清除；模型管理取消后先等待原对话框节点退出，避免下一次打开命中关闭中的旧窗口。

## A 类：宿主驱动前置而非普通产品失败

原报告的 12 个两阶段类必须保留专用 setup/进程死亡/recover 或外部 fixture 驱动。主线原登记已有 9 类，本轮补齐 `MemoryProcessRecoveryDeviceTest`、`ModelPublicationRecoveryDeviceTest`、`FirstSuccessJourneyDeviceTest`。既有 runner 读取同一 `KNOWN_PHASE_RUNNER_CLASSES`，普通扫描应标记 `PHASE_RUNNER_REQUIRED`，不是 PASS。

宿主回归核对两阶段类登记，并检查实际 FAIL 仍归入 NEW_REGRESSION。

## 宿主结果核验

JUnit 判定核对逐方法事件、runner 终结和退出码。汇总校验预登记清单、类身份和重复项，区分缺失和跳过。宿主回归使用合成日志或 mock 命令。

设备验收使用 owned-emulator 驱动、只读 AVD 和串行宿主槽。

## 设备阶段追加修订

写入和随后的读取存在依赖。基础提示明确同一回复中的工具可以并发，有依赖的调用须分轮等待前置成功。`PromptEnvironmentSectionsTest` 检查各模式打包的提示；设备夹具核对批次、持久结果及进程死亡后原会话、Turn、工作区和产物身份，检查写入只发生一次。

附件测试取消了“会话未选模型时回退 Provider 默认”的旧断言，改为验证未选模型时附件保留且不发送，显式选择后才发送；这与当前 HXA-239 一致。Connector 恢复测试保存并逐项核对杀进程前的完整插件选择集合，包括合法的渠道内置插件，而非硬编码只剩一个插件。编辑重发 fixture 改走当前 TurnEngine 的实际准入；输入恢复 fixture 区分旧 INTERRUPTED attempt、独立 PLAN 核查和已授权队列后继，保留原输入、版本、哈希、HTTP 次数及恢复幂等断言。
