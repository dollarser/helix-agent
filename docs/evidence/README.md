# 历史研究与诊断方法

本目录保留竞品研究、外部来源、设计取舍和可复用的验证方法，不存放逐次测试成绩、日志、截图或设备回执。历史基线用于解释当时的选择，不是当前契约或执行授权。

- [开发资料](development/README.md)：专题设计、实现边界、生产缺陷与诊断方法。
- [历史研究](research-history/README.md)：竞品对照、版本化来源和后续决定。
- [验证计划](development/verification-plans/README.md)：设备、长稳和公共 Benchmark 的方法与判据。
- [Connector 导入材料](connectors/import-materials.md)：样本来源和离线、联网验证的区别。
- [HXA-185 设备诊断协议](diagnostics/hxa185-device-protocol.md)：Goal、Autofill 与文件描述符的受控检查。

当前契约查 [ADR](../adr/README.md)。选择验证范围时查[验证矩阵](../development/verification-matrix.md)或[评测指南](../development/agent-eval.md)。

## 本地原始输出的保留边界

运行输出放在忽略的 `build/`；不要把源码、基准输入、黄金夹具、许可证或第三方来源误当作运行输出。
