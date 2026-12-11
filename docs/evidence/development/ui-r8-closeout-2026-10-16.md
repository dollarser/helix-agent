# HXA-302：最新 UI 的 R8 本地收尾

日期：2026-10-16。Owner 追加授权本地提交、另冻两渠道/两 ABI 候选，并在模拟器完成最新插件、终端与图片交互及指定 Qwen 的有界验收。保持 v0.0.6/code 1 和既有开发证书；不推送、运行远端 CI 或发布。前序实现与 OCR 限制见[原记录](ui-experience-2026-10-16.md)。

## 实际阻塞与修复

非 debuggable Runtime 启动时，fork 与 exec 之间的 /proc 可见性会影响执行身份读取。
诊断方法是控制 fork/exec 时序、dumpable 和附加组，使用应用 UID 检查 procfs 可见性。
修复仅在原已 fork、未 reap 的子进程上有界等待身份可见，最长 5 秒，每次检查退出；不重新执行命令、不改变 dumpability/设备安全配置、不伪造 PID 身份或停止证明。持续不可见、提前退出、其他 I/O 失败、错误身份和中断继续失败并保留原有 UNKNOWN/清理语义。

## 发布材料、清理与剩余边界

最终候选附 `BUILDINFO.json`、`SHA256SUMS`、`RELEASE_NOTES.md`、混淆映射和签名报告；`supply-chain/` 附 LICENSE、第三方归属、依赖锁/校验元数据、两渠道依赖报告及 APK 内许可证清单。它是可核对的本地分发材料，不声称完整 SBOM 或正式发行签名决策。后续证据提交仅修改文档，APK 的生产来源仍为 `89e8ffe7`。

### ARM64 预览范围确认

Owner 随后明确本版预览只使用 ARM64，x86_64 暂不验证。当前分发选择为 Standard/consumer 与 Advanced/developer 两个 ARM64 包，引用上方已验收的原 APK，不重新构建或更换来源。

x86_64 已有资产和原四包构建档案原样保留，**不属于本版分发和验收范围，也不是本版验收缺口**；该决定不改变项目全局 ABI 支持。ARM64 清单是本轮分发范围入口，前文两 ABI 只记录实际构建历史。不推送、不运行远端 CI、不发布。

### 预览后文档复核

ARM64 范围阶段提交为 `4b09357c`。随后按 Owner 要求，基于当前源码和 [Codex/Claude Code/OpenHands/MCP/移动端/终端一手研究](../../research/topics/tool-and-plugin-competitive-review-2026-10-15.md#10-2026-10-16-预览后重构与能力复核)优化原 [Harness 第 23 节](../../architecture/harness-refactor-plan.md#23-2026-10-14-执行边界重构提案)、HXA-286～295、Agent/Context/Plugin/MCP/Runtime 原 ADR 以及 status/roadmap/候选索引，没有新增重复总计划或生产实现。

主要裁决：286 前置身份/完成/取消/恢复与原子存储事实；287-A/288-A 分别验收后共同接真实 Room 和受控副作用，不能只读成功便宣布恢复正确；近期 Mobile Use、检索、Resources、预算按稳定接缝交付；常驻 stdio、CLI/账号服务和模型 PTY 仍按目标包/生命周期/凭据条件单独选择。285、295 A、296～302 的已实现能力列为迁移基线，纠正 295 首版后续运行证据未同步的过时状态，保留各历史批次范围。

[Linux procfs 文档](https://www.kernel.org/doc/html/latest/filesystems/proc.html) · [PR_SET_DUMPABLE 手册](https://man7.org/linux/man-pages/man2/PR_SET_DUMPABLE.2const.html)
