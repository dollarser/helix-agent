# P7 联合恢复的进程死亡方法

- SessionExportRecoveryDeviceTest 在导出第一块时结束进程，重开后检查不完整文档、临时文件、授权和消息，确认不会重新导出。
- WorkspaceProcessRecoveryDeviceTest 三切点：before-rename / purging / purged。先 seed cleanup 持久状态，再实际杀进程，重开核查；不把 seed 声称为生产执行过程中真实击中切点。
- WorkspaceBackupRecoveryDeviceTest 三切点：prepared / deleted / restoring，在实际备份协议边界进程死亡。检查备份和收据，冲突由显式 fixture 用户解决，恢复内容完整；启动不自动删除冲突目标或重放。

## 剩余 P7 边界

本批不关闭整个 P7。下一批仍需按当前实现核对：网络/模型/扩展/Runtime 错误的 UI 恢复与输入保留；用户主动诊断导出的预览、脱敏和缺失材料说明；会话/产物/模型/Memory/临时下载的占用与删除边界；窄屏/TalkBack/中英文新手流程。物理硬件/OEM/Doze/热稳定性及真实账号依赖仍单列，不能用模拟器恢复通过替代。P6 仍保留历史截断、额外只读调用和模型随机性，不继续无边界重试或架构重构。
