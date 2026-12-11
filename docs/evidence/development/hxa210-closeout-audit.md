# HXA-210 收口审查

清理设备切点采用精确预置的测试库状态后真实杀进程，不冒称每个生产 CAS 被精确打断。创建中断由 host 注入验证，不宣称真断电。SAF 按系统授权及 Provider document identity 工作，不承诺识别提供者任意复用/伪造标识，也不将系统 Provider 验证推广至全部 OEM/云服务。

主机实现见[存储与清理设计](hxa210-host-verification-2026-09-27.md)，Android 目录身份修复见[模拟器专项](hxa210-emulator-verification-2026-09-27.md)。

## Diff ownership

Dispatcher、tools/framework 的执行 owner、core/policy 主实现没有生产代码 diff。SessionToolEffectClassifier 仍是原有分类 owner；HXA-210 仅将当前 Workspace 判断从 scopeId 扩展为 resource + 子目录边界，并保留当前权限复检。ChatToolCalls 先 strip presentation intent，再固定 business args 的请求目录，随后沿原 hash/approval/dispatch 路径执行。

Runtime 的生产 diff 仅为既有 ProotTerminalLaunch 私有目录 allowlist 增加 managed Workspace 根；没有新执行域。应用层清理借用 ExecutionOwnership，不修改它的持久 owner、settlement 或取消语义。FileManagerService monitor 只串行化用户手动文件入口与显式清理。

设备追加审查修复 `DetachedJobOutput` 的旧式 scope ID 比较：复用 `SessionToolEffectClassifier.isWorkspacePath` 的资源/子目录判断，当前 DENY 和工具禁用仍由原权限服务处理。没有新增分类 owner 或绕过授权；Job 回归用例分别覆盖目录内 DENY、切换后的目录外 DENY、恢复授权及原工具禁用。
