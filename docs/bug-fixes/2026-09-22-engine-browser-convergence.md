# Bug Fix: 执行引擎与浏览器本地收敛

Status: fixed
Date: 2026-09-22
Related HXA: HXA-037, HXA-060, HXA-208
Affected modules: app, core/storage, tools/framework, provider/api, provider/openai-chat, feature/browser

## Problem

工具调度可能越过排队写屏障或丢失槽位唤醒；工具结果部分落盘后父Turn终态可能遮蔽未结算调用；Chat协议DONE后可能仍等待连接关闭。候选浏览器分支另有满额新建抛异常、隐私文案失真、同步非原子保存及宿主设置恢复缺口。

## Impact

影响批次顺序、跨批次等待、失败恢复和浏览器操作可靠性。本轮以受控探针、真实Room故障注入及独占模拟器验证，不声称已发生用户数据损坏或真实服务延迟故障。

## Root cause

排队前项未参与冲突判断，等待信号读取晚于准入检查；结果/状态/预算各自提交且恢复仅扫描活动父Turn；Provider将业务完成与传输结束混用。浏览器初版缺少异步持久化成功回执和延迟宿主配置缓存。

## Fix and invariants

### 引擎

- R2：准入同时检查排队中的冲突前项；后置读不越过等待中的写，独立读仍可并行。回归验证后置读得到写入后的值，保留原有并行、取消和批次顺序测试。
- R3：在准入检查前捕获共享槽位信号，释放发生在检查/订阅之间时也能唤醒。新增受控交错测试经过真实scheduleBatch等待路径；槽位释放由反射注入，另有原有真实跨批次测试，不冒充压力测试。
- R6：正文先物化；结果索引、验证状态、ToolCall终态和Goal用量在同一Room事务提交，随后投影UI。重复结算校验既有结果并复用幂等预算。拒绝路径也原子提交；单槽结算/协调失败后继续结算其余已执行槽位，最终传播失败。启动对账覆盖终态父Turn下的未结算子调用：确认未开始的PENDING/AWAITING_APPROVAL结算为CANCELLED并补结果，执行结果不明者标记NEEDS_REVIEW；绝不自动重放外部效果。
- R7：区分Chat协议结束和Completed事件；完整`[DONE]`后停止读取并关闭响应，保留finish之后、DONE之前的usage。覆盖分块DONE和不结束的transport；Responses/Anthropic保留各自语义并回归。

R4的旧Stop竞态已被前序修正，未找到当前写者的同等复现，本轮不新增CAS。R8原“成功被二次改失败”的断言不成立；本轮强化工具结果提交/投影边界和重复结算，整条Turn通知/队列drain的故障注入仍是后续P2验证项，不宣称全部覆盖。Room不回滚正文文件；事务失败可能留下未引用内容对象，本轮不引入通用文件journal或全盘GC。

`ToolSettlementRecoveryDeviceTest` 在真实 Room 上覆盖正文失败、结果insert/verified/调用state/Goal预算写入故障回滚、重复结算、数据库关闭重开、终态父级下子调用对账和预算只计一次。没有用主进程SIGKILL冒充此次数据库重开。

### 浏览器

原`80c62295`、`39985854`经同步main和`ca2ccf07`修复后整合：

- 新建标签使用非抛异常准入，普通/不记录历史模式共用容量；满额按钮禁用。
- 明确“不记录历史（共享站点数据）”，不声称Cookie/DOM/cache隔离；用户脚本不声称Tampermonkey API兼容。
- 串行后台IO读写，保存成功后才发布新状态；失败显示错误并保留旧数据。使用同目录原子替换及文件sync，取消非原子的覆盖复制回退；存储读写上限2MiB，脚本正文上限256KiB。
- 延迟创建及重建WebView时应用无图/桌面设置。
- 下载菜单接入实际下载列表及空状态，替换占位Toast；修复10处硬编码中文，补齐三套资源。

`BrowserRedesignDeviceTest`、`BrowserOwnerDeviceTest`、`BrowserSecurityDeviceTest` 检查满额准入、延迟创建或替换宿主设置、超限保存失败和原内容保留。使用 JVM 故障注入检查原子提交失败。

## Alternatives considered

未引入通用journal、第二套执行框架、全局严格FIFO或盲目重放。未以删除Spike测试绕开构建检查，也未通过伪称WebView站点隔离解决隐私文案问题。R4没有当前生产竞态证据，不预先增加CAS。

## Regression verification

诊断探针保留为 `.kt.txt` 模板，由 prepare 按原字节复制到 build 内，避免 Detekt 将模板视为普通源码。设备回归覆盖工具结算恢复、浏览器 Activity 生命周期、页面导航、Goal 用量预留、停泊 Turn 取消与会话停止一致性。用稳定 testTag 断言按钮禁用，以子串断言验证带图标的按钮文案。

```sh
python3 scripts/with-host-slot.py -- env ANDROID_HOME="$ANDROID_HOME" python3 scripts/debug/2026-09-22/accept-engine-browser-convergence.py --output build/local-engine-convergence/device-integration-r4
```

```sh
python3 scripts/with-host-slot.py -- env JAVA_HOME="$JAVA_HOME" ANDROID_HOME="$ANDROID_HOME" ./scripts/check-all.sh --all
```

## Residual risk

R8完整Turn通知/队列drain故障注入仍为P2后续验证。Room不会回滚已物化的正文文件；失败可能留下未引用对象，未实现全盘GC。尚无真机OEM/Doze/热压、真实服务账号或远端CI结论。浏览器不记录历史模式共享站点数据，用户脚本在页面上下文执行，不提供Tampermonkey API或隔离世界。

## Related records

- [引擎复审](../evidence/research-history/execution-engine-deep-review-2026-09-22.md)
- [原分支审查](../evidence/development/branch-convergence-2026-09-22.md)
- [构建整理](../evidence/development/test-script-maintenance-2026-10-10.md#前序2026-09-22-稳定入口与-spike-构建)
