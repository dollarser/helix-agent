# Mobile Use 后端、隐藏确认及恢复补验

## 实现与边界

呈现包装器在准入前、隐藏失败后及执行前检查取消/deadline，返回原生Cancelled/TimedOut；真正的隐藏失败保留OVERLAY_HIDE_NOT_CONFIRMED和无动作派发事实，提示观察到恢复后才重试，不能循环相同请求或绕过隐藏。进入执行器后的结果不改写。

首次移除、两帧及View脱离确认后，同一连续隐藏租约组可复用确认，嵌套截图/手势不重复等帧。最后租约退出/关闭清除确认；旧帧回调必须匹配仍存活的原ticket，不能授权新组。取消不能早于真实Android回调释放物理资源。[此前AOSP与agent-device对照](overlay-observation-retention-2026-10-12.md)保持；不承诺所有OEM合成器完成。新增主机回归覆盖复用、晚回调、隐藏中取消/期限和失败零派发。

Shizuku 来源为[官方13.6.0发布源](https://github.com/RikkaApps/Shizuku/releases/tag/v13.6.0)。发布 API 没有提供独立 digest。

恢复夹具在冷启动时先精确发现工具。暂停结算时保留生产 `implementationRevision`，注册仍产生新 incarnation；恢复后比对原调用身份与用量，不将失败观察当作节点。
