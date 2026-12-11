# 工作区目标、容量与开发指导精简

实际验收日期为 2026-10-18 UTC；指定设备时区 Asia/Shanghai（UTC+8），本地日期 2026-10-19，文件沿用本地任务日期。

## 范围与实现

Owner 在终端布局验收后追加本轮范围：改写工作区重构目标、交付重构前小优化、报告并调整固定并发，以及精简开发约束。终端布局已由 `ef8fd10c` 交付，原结果见[终端记录](../../bug-fixes/2026-10-19-terminal-package-replacement.md#regression-verification)，不替代本轮候选验收。

- **目标契约**：默认操作选定真实工作区，独立终端无需聊天；URI-native 消费者直接使用 Provider，具体消费者需要 POSIX 才物化。worktree/snapshot 显式选择，远程不固有复制。Harness 第 23.3.1 节、第 23.7.3 节、HXA-286/287/288 和原 WORKSPACE-004/RUNTIME-002 同步；联合验收包含原位与显式快照。当前 `code.linux.run` 仍复制输入到独立 Job，完整契约落地前不切默认模式，不增加全局文件/结果锁或任意 Shell CAS 承诺。
- **小优化**：目录列表显示本地/系统文档来源；Linux 同步结果及后台 accepted 回执报告真实 snapshot 模式、环境、guest cwd、既有输入命名映射、输出目录/原批准导入目标及不自动回写。映射有字节上限并明确截断，不新建 manifest 或变更输入命名。文件 edit/write 复用原 hash 失败，给出 expected/observed 或 missing/unknown，要求重新读取，不新增读写或绕过。现有会话 Git 入口与 staged/unstaged diff 继续复用，没有复制 Git 页面或实现逐调用 diff/变更账本。
- **容量**：源码确认固定两个手动绑定与 Scheduler 默认两个调用是不同限制；PRoot Job 原本最多四个，没有另设每会话两个 Job。方案先向 Owner 报告再实现：应用工具健康前台按 CPU 最多四个普通调用，后台/低内存/热压降一；手动终端按 CPU 最多四个，Job 最多四个，共享原 4+2 合计六槽。预留计入容量，取消不提前释放，资源压力只影响新准入。旧文件名和所有高位绑定保留；新建仅按原退出证明、ACK、ownership/CAS 退休已停记录，UNKNOWN 无证明继续占位。PTY 退出证明移至输出、reap、清理完成后公布，原单次关闭边界保持。

容量取舍参考 [VS Code 终端管理](https://code.visualstudio.com/docs/terminal/basics)、[TermuxService 原始源码](https://github.com/termux/termux-app/blob/master/app/src/main/java/com/termux/app/TermuxService.java) 的交互终端/后台任务分离，以及 Android [MemoryInfo](https://developer.android.com/reference/android/app/ActivityManager.MemoryInfo)/[热状态](https://developer.android.com/reference/android/os/PowerManager#getCurrentThermalStatus())。采用多独立实例和资源事实，不据文档缺少数字推导竞品无限并发；四核、约 2.4 GiB 模拟器不是手机容量或长稳实测。未复制参考源码。

## 指导精简与只读复核

删除/收窄固定文件阅读顺序、每次接续盘点/查史、机械切片步骤、重复交接字段及 status 页首历史流水；status 改为实施事实、当前工作、开放条件和未启动设计依赖，修复旧锚点入链。指南、两个开发 Skill 和直接引用参考沿用这一边界。当前用户请求和本次压缩摘要承接未完成工作，新指令只调整变化范围，不由旧历史或队列重选任务。

保留真实授权、用户数据、原执行身份/UNKNOWN、进程隔离、host-only CI、owner-explicit 设备/账号/发布和真实性要求；反复有效的主机/设备/结果模板、候选构建绑定、契约五类问题、发布推送核对仍为按需参考。具体测试事故经验缩为相关不变量并保留 HXA-281/282 原证据入口，没有机械按字数删除流程。

参考 [Claude Code 最佳实践](https://code.claude.com/docs/en/best-practices) 的精简项目指令、按需专业内容与小任务无需完整计划；采用减少冗余，未套用其固定执行步骤。文档噪声与歧义是可证明的风险，**未据此声称定位或修复了平台压缩因果**。

独立只读审查报告了旧 status 入链/选活措辞、navigation 接续固定盘点、旧仅只读并发规则、调试清理等待及发布参考遗漏，已逐项修正。审查未发现项目权限/数据/设备/发布边界被误删；保留完整 completion index 生成校验、任务库存与每份 HXA 决策记录检查，替换 check-docs 对旧 status 标题和指南固定字面的过时断言。

三场景为文档语义推理，非平台故障实验：A 历史写任务后最新只读要求限制当前操作，不恢复写入；B 明确继续同一任务则保留有效许可并续做；C 无新消息、摘要 A 剩余测试而 status 有旧 B，继续 A 测试，不选 B。没有把这三例再写成根指导的固定恢复流程。
