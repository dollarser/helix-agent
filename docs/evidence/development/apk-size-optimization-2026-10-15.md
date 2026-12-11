# APK 体积优化与主机验证

日期：2026-10-15。范围：Owner 要求落实 APK 优化并测试；本轮不提交、发布或安装应用。遵循 [分发契约](../../adr/platform/001-distribution.md)，不推进并行的 HXA-286～294 架构重组。

## 实现与取舍

- [应用构建](../../../app/build.gradle.kts)启用当前 AGP 的 Release R8 代码和资源优化；规则放在 `app/src/*/keepRules/`，保留平台默认规则，只对已核实的可选 TLS、桌面 JMX 和未提供的 ZIP 解码器精确处理。
- 默认构建保留 arm64-v8a/x86_64 开发覆盖；[分发脚本](../../../scripts/build-release-apks.sh)分别生成两个 ABI、两个渠道的 unsigned Release APK，保存各自 mapping、元数据及校验值，并逐包运行制品门禁。x86_64 的 PRoot/FFmpeg 限制保持，不能把打包通过解释为这些能力可执行。
- [构建编码器](../../../scripts/prepare-rootfs-payload.py)校验锁定 tar，生成确定性单流 XZ 并验证往返；APK 只携带压缩资产。[运行时解码器](../../../runtime/proot-core/src/main/kotlin/com/hilex/runtime/proot/core/RootFsCompression.kt)限制输入、输出及字典内存，拒绝损坏、截断、拼接流和尾随数据，响应线程中断并关闭流。安装器继续校验原 tar 身份、原子激活与失败清理。
- XZ for Java 固定版本及校验元数据已纳入依赖管理，来源和许可补入随包说明。未删除 Python、Node、Git、媒体能力或许可证材料，未引入下载式 Runtime。RootFS 包裁剪的收益较小且会改变已锁定运行环境，本轮保留。
- [最终 APK 门禁](../../../scripts/verify-integrated-runtime-apks.py)验证实际 ABI、必需 native 库、R8 mapping 对应的 DEX 定义、进程/权限/渠道以及解码后的 RootFS。门禁不靠保留无用类获得可扫描名称。

## 回归与修复记录

- 初次接线遇到 AGP 新资源目录 API 和 R8 首次解析的未缓存依赖；修正目录生成接线并刷新固定依赖锁与验证元数据。
- R8 发现 JGit 桌面 JMX 与 Commons Compress 可选 codec 引用。Android 不启用 JMX；Skill/Connector ZIP 入口对未提供的 Zstandard/XZ 方法明确返回验证失败，避免类链接错误，普通 ZIP 路径保持测试覆盖。
- 完整 Skill 测试暴露已有 `helix-docs` 加入后两个目录/分页断言仍按八项计算；按当前九项目录修正，保留完整目录、schema、权限与分页断言。
- 原 PRoot 设备测试改为验证解码后的锁定 tar，保留结构、哈希与损坏测试；本轮仅编译。

基线为修改构建参数前重新生成的两个 Release APK；比较分别报告默认和单 ABI 产物，是三项配置及必要解码接线的组合效果，不宣称 R8 单变量收益，也不把旧发布包或 Debug 与 Release 混比。并行的文档/归档提交不改变该轮生产源码基线。
