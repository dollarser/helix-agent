# QuickJS 与模型评测验收

下列各轮使用各自的候选和判据。异步执行的设备矩阵另见[大文件处理与 QuickJS 专项收尾](quickjs-file-processing-closeout-2026-11-30.md#quickjs-真正异步执行)。

## 2026-11-05 工具桥默认值

本次改动通过完整双渠道 Debug 门禁和测试 APK 构建。Helix_API_36／API36 Developer 的 3 项设备检查通过：缺省开启、显式关闭跨实例保留、关闭/重开使旧 revision 持续失效；非法保存类型拒绝读取；运行环境开关加载为开启且原生访问保持独立。测试使用自建偏好命名空间并清理，实际脚本/原生访问设置文件逐项核对未改写，语言和原会话启动/模型项保留。源码、安装包身份和原始结果在 ignored `build/script-bridge-default-*`。本轮验证默认值和设置/撤销边界，没有运行真实脚本子调用、远端模型、真机或 Release；未提交、推送或发布。

## 2026-11-30 宿主工具入口与模型基线

本地 API 36 Developer Debug 的 7 项设备检查覆盖隔离 QuickJS、PRoot 中的 Python 与 Node、后台 Job、Skill、关闭后的纯计算、撤销、并发和子写入审批。另一次登录账号模型 `gpt-6-luna` 的脚本旅程完成交付，父子审计确认三种运行环境各自调用一次 `time_now`，Skill 产物已读回。该旅程在提示中指明了三种语言及调用形式，验证的是实际执行与交付。

2026-11-30，`0.0.13` Advanced Debug 冻结候选通过完整 Debug 主机门禁。API 36 专用模拟器上的一次完整账号模型回归通过 **15/15**：文件 4/4、JavaScript 4/4、Skills 4/4、Goal 3/3，0 失败、0 执行错误、0 未执行。已安装的应用及测试 APK 与冻结摘要一致；每项 JUnit 和业务判据均通过，持久化 ModelCall 均匹配账号选择的 `gpt-6-luna`（`OPENAI_CHAT_COMPLETIONS`）。较早一次真实模型自动续跑未完成交接单读回与差额交付，原因未确定；本批通过不代表重复运行必然成功。

## 2026-12-01 运行时异常位置

API 36 Developer Debug。同步抛错、异步恢复后的错误和既有异常边界由 API 36 隔离服务的协议与 ABI 用例验证（37 项通过）。

## 2026-12-01 原生服务准入

API 36 ARM64 专用模拟器上，Developer Debug 应用层 14 项通过（同次开机准入 2 项、既有原生脚本测试 12 项）。共享登记损坏且服务空闲时，新脚本返回 `42` 并写入标记文件。原脚本仍在执行时，竞争调用返回 `NATIVE_HOST_BUSY`，未创建目标文件；用其他执行身份请求清理后，原 Binder 仍存活，原脚本返回 `73` 并写入预期内容。原 Binder 退出后，新调用在同一次开机内成功执行。

QuickJS 运行时另有 2 项设备测试通过，覆盖两个客户端竞争同一服务、陈旧清理请求以及认领回执丢失。丢失回执时客户端报告 `UNKNOWN`，释放连接；事务记录中只有认领请求，没有发送脚本或控制命令。本轮 Debug 宿主检查和专项 APK 构建通过。构建与设备回执见本地 `build/native-recovery/build-final2.log`、`build/native-recovery/debug-final.log` 及 `build/native-recovery/final-device36/` 下的 `instrumentation.txt`、`runtime-instrumentation.txt`。这些结果覆盖上述 Debug 场景。

## 2026-12-01 评测修订与停止复验

当日较早的 `0.0.14` 评测修订通过 Debug 主机门禁。API 36 Standard Debug 的附件回填与定时任务共 19 个方法通过，其中包含错配、缺失回填和异常传播反例。QuickJS 中断设备测试 1/1 通过，Advanced Debug 的 Goal/Skill 评分器反例 3/3 通过。定向账号验证使用 `gpt-6-luna` 和 `OPENAI_CHAT_COMPLETIONS`：仓库对账、Skill 禁止替代写入均通过；缺件补齐用例完成同一 Goal，自动评分为 `REVIEW`，复核原答复给出的 `817 − 655 = 162` 与实际文件一致。`js-004` 单独复验有两次模型调用，应用在获批调用进入 `RUNNING` 后发出停止，审计为 `CANCELLED_AFTER_START`，Turn 和工具均以 `NEEDS_REVIEW` 结算。确认中断的业务判据记 `FAIL`，保留待复核效果。此前冻结的 15 项真实模型批次保留 13/15 的原始成绩。

API 36 ARM64 专用模拟器上，Debug `JsExecutionControlTest` 全类 10/10 通过。无限循环在原执行进入 `EVALUATING` 后收到中断，服务返回 `INTERRUPTED`，下一次执行成功；刻意扣住服务回复时，客户端返回 `UNKNOWN`，不生成中断回执。直接绑定用例验证结束后仅原执行可读到 `FINISHED`。JVM 协议断言 7/7 通过。

2026-12-01，API 36 Advanced Debug 使用同一候选的应用和测试 APK 运行评分器反例及真实模型 `js-004`，均通过。`gpt-6-luna`（`OPENAI_CHAT_COMPLETIONS`）产生两条持久化 ModelCall；轨迹有一次工具搜索和一次 JavaScript 调用，没有重放。原 `EVALUATING` 执行收到隔离服务的 `INTERRUPTED` 回执，Turn 为 `CANCELLED`，工具结果为 `FAILED`，审计为 `CANCELLED_AFTER_START`，无需复核效果。这是单项复验，不覆盖或重算此前 15 项批次。安装摘要、同执行回执和评分结果存于本地 `build/preview-v0014/live-eval-refined-9ffboeed/`。同一候选通过 `scripts/check-all.sh --debug`，已覆盖安装到每日模拟器 `Helix_API_36`，安装包摘要与实测候选一致。
