# R2-B观察提示有界成本对照

范围：[HXA-282](../../completion-records/HXA-282.md)。对照复用 source_manifest/provenance 及 HXA-227 envelope/compare。

## 对照方法

同一设备、模型、预算和夹具按 AB、AB、AB 顺序执行，每臂每轮运行两个 mobileSyntheticForm 业务。两臂均启用 postObservation，页面、ATTACHED 和后台返回判据一致，仅切换 pluginSkillObservationHint。分别统计服务 usage 和任务耗时，另行核验 HOME/返回。固定顺序未控制缓存和服务负载，不能据此推广额外提示。
