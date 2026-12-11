# 2026-11-30 大文件处理与 QuickJS 专项收尾

## 大文件处理效率

`data-transform` 先取样估算记录大小和 JSON 转义开销，再按桥接消息预算分页，保留跨页记录并合并写入。[Skill 设计与对照条件](../../adr/skills/001-authoring-and-installation.md)

工具与 Skill 的脚本内读取示例使用 `r.output`，并按桥预算分页。[分页与返回值设计依据](../../adr/runtime/003-quickjs.md#2026-12-01-脚本内读取的返回值与分页示例)

## QuickJS 真正异步执行

正式工具 `code_javascript_run` 支持函数体内 `await`、直接返回 Promise 和 `helix.callAsync()`。引擎在所属线程驱动 Promise；脚本可以并发发起独立子工具调用，每项继续经过宿主审批并按原调用 ID 记录结果。等待沿用原截止时间，同步 `helix.call()` 和工具参数保持可用。[运行时契约与同层设计依据](../../adr/runtime/003-quickjs.md)

冷启动 ANR 诊断需关联同一进程的主线程栈、调度轨迹与系统超时事件。[探针、采样方法与复跑入口](../../../scripts/experiments/quickjs-cold-start/README.md)
