# 项目与模型页面归属整理

日期：2026-10-10。范围：[HXA-259](../../completion-records/HXA-259.md)，所有者继续架构/测试维护余项；没有设备或真实模型操作。

## 改动与依据

7个项目页面/组件由app/ui迁至projects/ui，15个Provider页面/表单迁至provider/ui。MainActivity、会话设置、模型入口、存储清理入口和原JVM/AndroidTest显式导入新包；公共控件留在ui。内部可见性、路由、TestTag、渠道与原业务正文/注解保留；对22个迁移文件逐项排除package/import后比较Git原文一致。历史证据中的源码链接改为当前路径，不改历史命令或当时结果。

参考[OpenCode客户端职责](https://raw.githubusercontent.com/anomalyco/opencode/dev/AGENTS.md)及[Android分层建议](https://developer.android.com/topic/architecture/recommendations)，沿用现有功能包；没有复制代码、增加模块或框架。

HTTP 策略测试按迁移后的 ProviderFormDialog 路径执行原断言。
