# P1 Memory + Workspace 增量设备验收（2026-09-28）

最终固定测试集合：

- `MemoryProcessRecoveryDeviceTest`
- `MemoryPromptDeviceTest`
- `MemoryDialogDeviceTest`
- `SessionForkDeviceTest`
- `WorkspaceLayoutDeviceTest`

每轮都通过 `scripts/run-owned-emulator.py` 启动独占 read-only AVD，先以 `MemoryProcessRecoveryDeviceTest` setup instrumentation 写入 durable state 并 `Process.killProcess`，确认旧 PID 后再运行正式测试。

## Memory 核查条件

- enabled=false 时不注入；允许读取的 session 才能得到 Memory context。
- Prompt 中 `memory.context` 的 trust 为 `UNTRUSTED`；Memory 不获得工具权限或事实权威。
- 手动保存、重读并确认删除 Markdown。
- 外部修改与 UI draft 冲突时 expected-hash 检查拒绝覆盖，外部内容保留，错误对用户可见。
- actual process death：setup 保存 Global `memory_summary.md`、`enabled=true` 和 FULL_ACCESS session permission 后杀死 app process；恢复 instrumentation 验证 PID 已变化、Markdown 与 SharedPreferences 仍在，并重新构建 Prompt 验证内容和 `UNTRUSTED` trust。
- Workspace UI 同轮覆盖 320/360/412dp、中文/英文与 fontScale=2.0。

## Workspace 增量核查条件

- fork 复用来源 Workspace，但权限使用新 Session 默认值；后续双方绑定独立。
- Path/SAF subdirectory 绑定被 fork 快照，来源 Session 后续切换不改写 fork。
- 来源 Workspace 已 unavailable 时 fork 得到新的空私有目录并保留 recovery notice，不改写来源 Session。
- 原 subdirectory 消失时 recovery 只给 future work 建立新 Workspace；原文件保留，旧 model request 继续引用原 workspaceId + relative path。
- fresh-directory 分配失败回滚 Session binding；用户显式重新选择目录可清除 recovery notice。
- 目录选择失败保持 dialog，并允许 private-directory retry。
