# 当前模型自主解题实测与修复

日期：2026-10-05。所有者明确授权本轮模拟器、当前真实模型评测及修复后复测；未授权提交或推送，本轮未执行。

## 方法与边界

日常 `Helix_API_36` / `emulator-5554`、API36 arm64、Developer debug，当前配置模型 `Qwen3.8-27B`（OpenAI Chat Completions）。实际 UI 观察与节点动作使用 Shizuku，Root 不可用。本轮不代表 API29/34、普通无障碍单后端、Root、真实手机或其他模型通过。

借鉴 [AndroidWorld](https://github.com/google-research/android_world) 的任务初始化、真实状态评分和清理方法，以及 [MobileWorld](https://github.com/Tongyi-MAI/MobileWorld) 的多步骤组合任务思路。这里是自建的小规模诊断集，并非运行其官方数据集、排行榜成绩，亦未与豆包手机硬件同场比较。[豆包手机助手](https://o.doubao.com/) 的跨应用任务体验只作为产品方向参照。

每个任务创建独立会话、工作目录与合成订单数据，仅允许测试应用和 Helix 包。模型经正式 ChatService/Harness 自行选择工具并执行；测试没有代点目标按钮、代写输出或提供逐步动作脚本。未发送消息、下单或操作真实账号。中文测试验证 `ui.set_text` 的中文内容，不是拼音输入法组成回归；没有截图视觉推理基准或真实第三方 App 完成率结论。

评分同时要求 turn 完成、原始数据不变及目标状态匹配。GUI 的独立只读测试 ContentProvider 验证结果为 `TEST_DONE:你好 Helix` 且完成按钮只点击一次；文件内容由宿主测试代码核对，不采用模型最终回复自报成功。Provider 仅存在于测试 APK，不是产品自动化入口。

## 实测发现和最终修复

1. **屏幕外元素被建议点击。** Shizuku 树中可存在倒置或空的裁剪边界，仍标记 clickable。现在输出 `offscreen`，不生成该节点或其父节点的点击建议，并明确提示先滚动、重新观察。
2. **输入法透明区域误判为遮挡。** API36 Gboard 窗口边界几乎覆盖整个屏幕，但实际可触摸区域只是若干小块。原矩形检查使节点滚动和后续点击返回 `TARGET_CHANGED`，模型随后反复尝试点击、返回、猜坐标。最终对输入法窗口使用平台 `getRegionInScreen` 的真实可触摸区域；其他覆盖窗口继续按矩形保守检查，API29 维持旧边界回退。语义滚动可检查容器内有限的候选可见点，不要求容器中心可用。窗口身份、旋转、节点指纹、范围和 live guard 保持，失败/UNKNOWN 不跨后端重放。没有保留中途试验的“忽略输入法窗口”实现。平台依据：[AccessibilityWindowInfo](https://developer.android.com/reference/android/view/accessibility/AccessibilityWindowInfo#getRegionInScreen(android.graphics.Region))。
3. **文件前置条件没有到达模型。** 原始 write 工具说明补充父目录要求后仍反复失败，追查发现会话层 `FileToolArguments` 覆盖了 read/write 描述。现在保留原始执行契约，再追加会话层使用说明，避免两套说明分叉；明确可直接读取已知路径、缺目录先发现并调用 `files.mkdir`。不偷偷创建目录，不改变写入或覆盖权限。
4. **减少无意义动作。** Mobile Use 内置技能与工具说明明确可直接 `ui.set_text`，无需先点击打开键盘；屏幕外节点先滚动，不因重复 `TARGET_CHANGED` 猜坐标。模型仍控制流程，没有新增固定多 Agent 编排或按任务关键词强制续跑。

- GUI 核验应从动作使用的后端获取实际观察，避免混用无障碍与 Shizuku 的节点投影。
- 改用 instrumentation UiAutomation 读取时与 Shizuku 的 UiAutomation 连接冲突；撤销该方式。
- 测试 APK 独立进程没有目标 APK 的 Kotlin runtime，新加可变闭包与 Kotlin Provider 引发测试夹具崩溃；改为原生数组计数和 Java 只读 Provider 后验证正常。这是测试设施失败，不计为模型解题失败。

## 验证与复现

入口：`CurrentModelCapabilityDeviceTest#solveOwnedTask`。必须明确 `helixRealModel=true`、本地 Provider ID、模型、trial 和 case；默认不会调用真实服务。主机驱动为 `scripts/debug/2026-10-05/run-capability-eval.py`，Provider/模型由 `HELIX_EVAL_PROVIDER` / `HELIX_EVAL_MODEL` 输入，不保存凭据；复跑权限以当前 [AGENTS](../../../AGENTS.md#verification-and-device-authorization) 为准：项目模拟器和已配置模型开发测试遵循已有授权范围，真机及范围外外部服务另行明确授权。

后续审查已加固该驱动：还需 `--allow-real-model`，默认五项含 keyboard；拒绝复用 trial 和未知/重复 case。使用共用 instrumentation 解析器核对唯一指定测试通过，再校验本次 JSON 身份、COMPLETED 和独立评分；失败非零退出。超时先停止被测进程，避免后台模型任务继续运行；缺失统计字段保留 null。确认目标、配置和权限落在当前授权范围内后才能复跑；以下保留原入口示例，不授权复用历史 serial 或扩展服务范围：

```text
HELIX_EVAL_PROVIDER='<local-provider-id>' HELIX_EVAL_MODEL='<model-name>' \
  python3 scripts/debug/2026-10-05/run-capability-eval.py fresh-trial --allow-real-model --serial emulator-5554
```

关键主机命令：

```text
./gradlew detekt spotlessCheck :extensions:mobile-use:testDebugUnitTest :tools:files:test \
  :app:testDeveloperDebugUnitTest --tests com.helix.app.chat.FileToolArgumentsTest \
  :app:assembleDeveloperDebug :app:assembleConsumerDebug :app:assembleDeveloperDebugAndroidTest
```

JSON 包含工具参数、结果、durable 调用统计及 usage；不提交设备数据库、配置备份或完整模型日志。

下一轮最有价值的是增加真实 App 的可重复无账号任务、页面/数据变体与更多随机重复；分别验证视觉路径、普通无障碍、Root 和 OEM，并单独测量上下文/缓存成本及不可用工具的恢复提示。

本次针对绕路优化：默认文件工具用 `files.mkdir` 替换 `files.stat`，保持工具总量和发现窗口预算；`files.stat` 仍可按需发现，所有工具仍经过可用性和准入过滤；精确工具名搜索只返回该工具，明确下一轮使用其参数定义；JavaScript native 未开启时提示未执行及文件工具替代路径；不支持的 UI 动作提示重新观察和选择支持动作的目标。UNKNOWN/可能已执行的错误仍要求核查，不建议重放。
