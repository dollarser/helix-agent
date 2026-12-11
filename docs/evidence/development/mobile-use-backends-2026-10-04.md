# Mobile Use 安装器：无障碍复验与 Shizuku shell 路径

## Shizuku 修复与实测

原桥接收裸 x/y，`input` 返回非零也可能被上层写成 `PASS`，绑定超时不经过 unbind，结果固定文件名没有运行身份。本轮修复为：

- 固定 typed `CLICK_MATCH(packageName, resourceId, text)` Binder 操作，不提供任意 shell 字符串接口，移除旧 raw tap transaction。
- UserService 使用固定 `uiautomator dump` 命令获取有界 XML；唯一目标须包名、资源 ID、文本一致且 enabled/clickable，拒绝 password、非法 bounds、DTD/ENTITY、过大 XML 和重复目标。
- 再获取一次层级，复核目标 bounds/rotation 一致后，才根据节点中心派发 `input tap`；坐标不是 host 写死或模型猜测。
- 命令等待有界，超时终止进程并等待退出；绑定等待也置于 finally/unbind 内，Binder/权限丢失不自动重放。
- 保留 `android.permission.DUMP` 入口保护，增加 debuggable、显式 `enabled=true` 和受限 `runId`；同一 Service 不并发启动动作。
- 每次运行独立证据文件，带 runId、时间、UID、两次 hierarchy SHA。退出码 0 只写 `DISPATCHED`，非零为 `OUTCOME_UNKNOWN`；顶层仍为 `DIAGNOSTIC_ONLY`，真实安装结果另验。

官方 [Shizuku API 指南](https://github.com/RikkaApps/Shizuku-API#userservice)区分 shell/root UserService，并规定 unbind/destroy 生命周期；本轮使用现有锁定 `13.1.5`，补齐 Debug AndroidTest 与 UnitTest 的依赖锁配置，没有升级依赖。

调试脚本在 `scripts/debug/2026-10-04/`，不会自行卸载微信。

当前桥仍位于 Developer `eval`，未注册成生产 Tool、未实现通用会话 target/frame/token 与 Dispatcher 接线。两次 XML 复核缩小变化窗口，不能保证观察到注入间 UI 永不变化；取消/进程死亡/权限撤销后的完整 UNKNOWN 恢复、任意多窗口和全新安装仍未验收。后续正式后端必须复用既有授权/作用域/审计，不能将该 DUMP 诊断入口直接暴露给模型。
