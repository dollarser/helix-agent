# 同 APK isolated UID PRoot 可行性验证

HXA-209 A 的可行性研究，以 `e28f4d14` 为源码起点。

## 结论与所有者决定

所有者指示：“验证 B 的可行性，可行就 B，不可行保持现状，不强求禁止联网”。

**B 不能直接承载当前 PRoot 的文件系统与任务模型，本轮不采用。** 保留 developer 单 APK、共享 UID 的 PRoot/Subscriptions；不增加独立 Runtime APK，也不把 Shell 改成遇到禁网设置就拒绝执行。统一 Agent 工具禁网配置从本轮 HXA-209 移出，CUSTOM 不提供无法兑现的联网 DENY；具体工具禁用和仍有要求的文件/远端写权限不受此决定影响。

这不是“Android 上 isolated UID 永远不能执行代码”的结论。系统 Shell、APK 原生程序和 tracing 均可用；失败在当前 PRoot 必需的 RootFS、临时目录和工作目录路径。继续实施需要另造文件代理/虚拟文件系统或更换执行方案，而不是简单设置 isolatedProcess 或多传几个 PFD。按所有者的回退条件，本轮不扩展到这些新架构。

## 方法与对照

使用 debug-only Service，non-exported、isolatedProcess=true；每个探测操作通过 bindIsolatedService 使用独立实例。测试使用合成文件，不访问真实会话、凭据或用户文件。主进程和 isolated 进程运行同一个 APK 内的 PRoot 二进制及同一条任务命令，主进程必须先成功读取合成工作文件。

为了避免把旧启动路径 `/system/bin/linker64` 被拒绝误判为不能执行 native：另将可执行文件按 `lib*.so` 打包到 APK 的 nativeLibraryDir，直接启动它，并单独验证原生 fork/PTRACE_TRACEME。PRoot 重用项目已有锁定制品；仅在实验副本把 DT_NEEDED 的 libtalloc.so.2 字符串等长改为 libtalloc.so，使 Android 标准 native 提取能够承载依赖。原资产、hash/lock、生产启动链和许可证均不改；实验二进制不提交。

目录 FD 失败的 Binder 文案含“remote process probably died”，不能据此断言服务真的崩溃；依据是事务拒绝与 SELinux 日志。API36 的 ENOENT 也不能误判成宿主没创建文件：同一文件已在主 UID 对照和 PFD 读取中验证存在。

工作文件访问是后续任务生命周期的前置条件，未满足前不宣称完成 PRoot 执行、取消、恢复、产物导回的 isolated 全链路验收。未验证 release、其他 ABI、OEM 真机；本决定是当前支持基线下不采用现有 PRoot 的直接 isolated 迁移，不是普遍不可能性证明。

## 实验夹具与复现命令

源码与 runner 位于 [isolated-proot-spike](../../../scripts/debug/2026-09-16/isolated-proot-spike/README.md)。fixture 只在显式构建时临时进入 developerDebug/androidTestDeveloper，结束后移除；正常构建不包含 Service、探针或额外 native 库。consumer 不变。

```bash
bash scripts/debug/2026-09-16/isolated-proot-spike/build.sh
POC_AVD=Helix_API_29 python3 scripts/debug/2026-09-16/isolated-proot-spike/run.py
POC_AVD=Helix_API_36 python3 scripts/debug/2026-09-16/isolated-proot-spike/run.py
```

runner 拒绝复用既有 serial，并在 finally 中按自己启动的 emulator PID 清理实例。

生效决定已收敛到 ADR-PERMISSIONS-001、ADR-RUNTIME-001 与 HXA-209；不把研究探针接入生产，不修改已有网络策略，也不把撤销需求写成测试通过。
