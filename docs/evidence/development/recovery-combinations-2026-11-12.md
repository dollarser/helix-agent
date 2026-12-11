# 取消、撤权、恢复与清理组合补验

## 范围与选择

承接 HXA-232、235、236、238、239、248 的既有实现，优先验证实际相邻边界，不重做恢复、插件或 Job 子系统。不把有限组合扩展为全部 API/OEM、低内存/Doze、第三方生产服务或真实模型验收。

- 观察等待：停止一个观察者、撤销另一个观察者的读取权限、物理查询仍阻塞；不得提前腾出查询槽或披露迟到结果。重新创建观察服务不能接纳已失效绑定。
- Runtime：取消后真实进程退出、scratch 清理、原收据、重复 ACK 与下一执行；长期历史清理不得删除未知/仍物理运行任务或已打开的结果 reader。
- 插件：请求已发送且 executor 未返回时取消并卸载；引用/凭据需保留至实际返回，旧捕获 executor 不得再次发送。安装的 preparing、before-commit、after-commit 三个切点分别在保留选择和已撤销选择下真实杀进程，核对恢复内容、原身份、凭据、选择及 Skill 读取门禁。
- 会话权限：两个会话分别配置权限，再撤销第一个会话写权限，真实杀进程后验证不会恢复成 FULL_ACCESS，也不修改另一会话。
- 既有自动恢复、持久结算与 J1/AUTO 原执行身份套件作为邻近回归；Room 重开、服务重建与真实进程死亡分别记录。

## 首跑发现与修正原则

1. Connector 取消核验 NOT_SENT、audit.requestSent=false、requiresReview=false，并核对实际连接、发送及物理返回。
2. 归档导入使用 `workspaceMode=snapshot`。
3. 归档导入旅程暴露真实错误分类：START 尚未落原绑定时，随后 COLLECT 在只读 binding 解析阶段抛异常，被上层保守标为 NEEDS_REVIEW。这个阶段尚未取得控制许可、查询 Runtime、导入输出或结算预算。修复限定在可信原句柄准入，后续执行/导入异常仍保守处理，未知实际效果不被抹去。

4. 失败命令也可有日志归档。回归核验原 FAILED/exit7、实际 stdout/stderr 字节、归档中无用户文件、无 artifactDirectory 且 resultAvailable=false。

## 2026-11-15 原位目录与 Runtime 死亡代表性交叉

`InPlaceRuntimeDeathDeviceTest` 在 managed 原目录单次写入后切换目录，终止原 Runtime Binder，核对原 job/execution/hash 的 ORPHANED 与空 exitCode。重开 Room 后检查原绑定、跨会话拒绝和无重放。

独立 Room 的 managed 工作区须位于其 files/workspaces/app 子树。
