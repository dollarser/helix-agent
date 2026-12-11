# HXA-228 API 36 Simulator Verification

## Targeted app acceptance

执行 consumer debug instrumentation，目标类：

- `SessionRunControlDeviceTest`
- `SessionSettingsDeviceTest`
- `ConversationComposerDeviceTest`
- `ConversationReferenceDeviceTest`
- `ExpertAdmissionDeviceTest`
- `ConnectorSessionPanelDeviceTest`
- `SkillSessionPanelDeviceTest`
- `CameraFileProviderDeviceTest`

## Reference storage acceptance

新增契约包括：

- accepted Reference body 在 Queue 中为 content-addressed frozen bytes；
- 源会话后续追加消息不会改变 frozen snapshot；
- 删除源会话后目标输入仍可读取同一 snapshot；
- `message_reference_snapshots` 的 ContentStore body 受 GC reference accounting 保护；
- 删除目标会话后 frozen body 可回收。

## Export acceptance

验证：

- target conversation export 包含 `conversation_reference` record；
- frozen reference content 被纳入 content records；
- target message edge 标记 included；
- source Session / source Message 不在 selected snapshot 时明确标记 `not_in_selected_snapshot`；
- Session Expert 作为 configuration 不进入 conversation export。

## Parked Reference resume 补强

parked SessionInput 恢复时重新携带冻结的 conversation Reference。`SessionInputQueueDeviceTest` 验证仅含 Reference 的排队输入在 Stop 后进入 `NEEDS_ATTENTION`，用户恢复时返回 `PendingConfirmation`，再次触发 `HIGH_SENSITIVE_CONVERSATION_REFERENCE` 的逐次发送披露。纯 JVM 测试检查冻结 Reference 中的 credential shape 会被拒绝。
