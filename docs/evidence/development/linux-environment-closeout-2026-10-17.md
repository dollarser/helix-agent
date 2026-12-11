# 内置 Linux 环境的首次使用与删除恢复

日期：2026-10-17；任务：[HXA-305](../../completion-records/HXA-305.md)。

## 范围与来源

本篇接续 [HXA-305 主机阶段](bundled-linux-environment-2026-10-17.md)，覆盖共享安装、删除边界与面向用户的状态说明。

## 追加修复与审查

- 新增真实首次使用夹具：从缺失环境开始，Job/手动终端双向复用相同安装；两个并发 Job 只生成一份环境。破坏性起点要求显式 `hxa305OwnedEnvironment=true`，仅用于自有合成安装。
- 删除 UI 夹具新增环境外合成标记及目录链接，验证取消保留安装、确认删除不跟随链接清理标记。
- 终端初始提示和内置 helix-docs 仍要求先修复、再验证，已统一中英文为点击启动即按需准备，异常时再进入维护；连接错误说明改为当前内置版本匹配。
- 竞品补充沿原研究/ADR/任务记录：持续工作区是交互目标；Helix 已有 JGit staged/unstaged diff，逐调用有界变更记录属于后续 286/288。dots/Grok Bot/Muse 的控制界面、推理、执行与持久状态分层是设计参考，不复制其部署或账号共享范围。具体一手链接见[目录与差异研究](../../research/topics/tool-and-plugin-competitive-review-2026-10-15.md#115-同日收尾持续工作区与差异审阅)、[个人 Agent 部署研究](../../research/modules/01-architecture-and-execution-engine.md#106-2026-10-17-个人-agent-产品的部署边界复核)。

## 删除失败的诊断

界面分别显示历史维护结果与当前安装状态。

- 删除未完成时应显示 RESET_REQUIRED。若合成链接由 root 创建，核对链接与父目录的 UID、GID 和 SELinux 类别；按应用身份构造夹具，再检查删除动作及环境外标记。

## Release 构建

- `./scripts/build-release-apks.sh`
