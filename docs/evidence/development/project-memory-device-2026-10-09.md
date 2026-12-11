# 项目与 Memory：2026-10-09 本地设备收尾

## 复现与修复

随后稳定复现实际应用崩溃：项目“文件”页带有指定 Workspace，但 FilesScreenState 初始 sources 只有默认来源；异步 FilesScopeEffects 尚未加载对应来源，FileDirectoryTask 的 currentSource.first 查找抛出 NoSuchElementException。修复在来源确认前呈现加载状态；加载失败显示原错误与重试，来源出现后再显示操作和预览。没有用默认目录冒充原项目目录，也没有新增授权。来源被移除仍走既有回首页/关闭过期操作路径。新增状态回归证明初始目标保持、加载后仍是原 scope/path。

真正进程死亡夹具在已开放 Room、Markdown 和设置后执行 Process.killProcess。下一 instrumentation 核查 PID 变化、原 projectId/成员关系、Global/Project 摘要、enabled 设置、项目指令及提示 UNTRUSTED 都保留。只清理隔离 AVD 的测试目录/设置，绝不在日常模拟器执行该夹具。

[项目 ADR](../../adr/workspace/005-projects.md)。
