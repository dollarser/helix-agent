# 移除重复消息分享并整理交付入口（2026-10-19）

## 产品决定与实施

Owner 明确决定只移除与复制重叠的单条消息分享，同时检查并保留有独立用途的结构化导出及文件/产物交付。以 `4a740b1d` 的分支确认和普通包语音收尾为基线；不增加新导出格式、云端链接或知识库，不改版本、数据结构或运行依赖，不推送/发布。

消息操作栏现在保留复制、适用的编辑/重新生成和分支确认，删除 `ShareTextButton`、专用分享图标及三语言 `chat_share_message` 资源。复制仍得到完整 Markdown 原文，不更改消息持久化或分支历史。

| 保留入口 | 实际位置与命名 | 独立用途与取舍 |
| --- | --- | --- |
| 导出会话 JSONL | 会话顶部 → 会话详情 → 导出会话 JSONL | 保存整会话结构化记录，用于诊断/评测；是会话级的次要操作，留在详情而非每条消息工具栏 |
| 分享文件 | 导航 → 文件管理器 → 选文件 → 文件详情 → 分享文件 | 把实际文件交给其他应用；与复制文本不同，保留并明确命名 |
| 产物文件交付 | 导航 → 全部成果 → 文件详情的操作区：分享文件、适用的导出、分享预览文本 | 将原来在详情正文中的“分享文件”移入同一操作区，FlowRow 可换行；实际文件与截取的预览文本分开命名 |
| 分享任务结果 | 全部成果中的任务结果详情 → 分享任务结果 | 汇总整个任务的可读结果文本，并非单条消息原文；保留，替换笼统的“分享”标签 |

没有任何入口创建或上传云端会话链接。Android 建议用系统 Sharesheet 交付内容、用具体 MIME 与临时 URI 授权分享文件；本轮沿用该现有链路，不自建接收应用列表。参考：[发送内容](https://developer.android.com/develop/ui/compose/sharing/send)、[安全分享文件](https://developer.android.com/training/secure-file-sharing/share-file)。JSONL 仍使用系统保存位置选择器，格式/内容边界沿用 [ADR-AGENT-005](../../adr/agent/005-session-jsonl-export.md)。

## 已复现并修复的文件交付问题

原文件分享直接使用工具内容探测器的保守 MIME，已识别的文本仍可能标为 `application/octet-stream`。工作区及 SAF 临时副本统一使用 `.bin`，FileProvider 按扩展名查询也会退化。

修复仅位于用户文件分享适配层：对正向识别的文本使用 `text/plain`；其余已知 magic 类型及未知二进制结果保持原判断，未修改工具侧 `ContentProbe`。临时副本保留受限 ASCII 扩展名，未知/不安全扩展名回退 `.bin`；文件详情分享通过 FileProvider 的显示名参数保留原文件名。未知 MIME 仍回退 `application/octet-stream`，不宣称推断所有格式或修正内容与扩展名不一致的文件。

两个文件分享调用点共用 `fileShareIntent`：`ACTION_SEND`、`EXTRA_STREAM`、具体 MIME、相同 URI 的 ClipData、仅 `FLAG_GRANT_READ_URI_PERMISSION`；拒绝 `file://`。不增加写授权、前缀授权或持久授权，不扩大 FileProvider 根目录。文件分享协程取消重新抛出，不把取消显示成一次普通 I/O 错误。

## 测试方法与证据边界

- 使用真实 UI 发起文件分享，在另一 UID 的接收器中核对 MIME、原件字节、临时读权限和写入拒绝。
- 使用任务汇总的 `sharePlainText` 检查系统文本分享载荷。
- 使用独立数据库、偏好、缓存与测试文档 Provider，检查 JSONL 的 `ACTION_CREATE_DOCUMENT` 的 `application/x-ndjson` 类型，取消时无暂存输出；对授权目标读回消息与 `complete` footer。
- 两渠道均不调用会话/配置重置助手；用 `helix.preserveUserSettings=true` 保留语言选择。测试前后用户偏好文件哈希、原麦克风权限和标志相同，只有正常运行的进程诊断心跳可变化。自有 UUID 会话、数据库、文件、文档、偏好、缓存和测试 APK 均清理，正式普通包保留。测试复制会使用合成文本写入系统剪贴板。
