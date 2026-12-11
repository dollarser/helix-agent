# 重构前有界验收收尾

上下文模型夹具改为退出实际执行后删除自己的合成会话，不再把已完成测试永久归档到日常库。引用变体沿现有Room快照与同一压缩入口，不新增生产模型策略、第二套上下文或更改窗口/预算。

NativePluginRepairDeviceTest 使用 OwnedAccessibilityBackend 准备真实后端，在 finally 恢复原选择、授权与配置。

文档夹具先走真实 Provider 连接测试，再创建合成会话。用 `documents.inspect/read` 读取两页 PDF 和含段落、表格的 DOCX，独立比对内容与原文件字节；finally 清理自有 Provider。
