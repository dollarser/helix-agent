# Mobile Use 独立导航和通知弹窗回归

## 实现与回归中的修复

- ui.launch、ui.back、ui.home、ui.system 接入封闭高权限后端，仍按原调用授权及实际操作就绪能力选择，不在未知结果后重放。
- 初次设备回归发现隐式 Launcher Intent 无法解析 Helix 入口，改为 PackageManager 解析显式 component；动画期间窗口变化被拒绝，测试在界面稳定后继续，未取消目标校验。
- 测试 APK 独立进程缺少目标 APK Kotlin runtime，新增权限回调触发 Intrinsics 类缺失；回调移至无 Kotlin 运行时依赖的 Java 测试 Activity 基类。
- 工具反馈与内置技能解释新观察失效旧 token、受保护节点和最终文本的执行含义。没有硬编码通知答案、固定业务流程或强制关键词续跑。
